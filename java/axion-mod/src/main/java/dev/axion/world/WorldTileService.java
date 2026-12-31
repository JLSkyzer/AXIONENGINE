package dev.axion.world;

import dev.axion.physics.SimCommandStream;
import dev.axion.physics.SimulationTrace.Tile;
import dev.axion.world.WorldCollisionSource.CollisionShape;
import dev.axion.world.WorldCollisionSource.SectionTile;
import dev.axion.world.WorldTilePlanner.Footprint;
import dev.axion.world.WorldTilePlanner.SectionKey;
import dev.axion.world.WorldTilePlanner.TilePlan;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Orchestration du fournisseur de collision du monde (C-38) : à chaque tick, elle traduit
 * le plan du {@link WorldTilePlanner} en commandes de frontière sur un
 * {@link SimCommandStream}, en lisant la géométrie via une {@link WorldCollisionSource}.
 *
 * <p>Logique <b>pure</b> (sans Forge) : la source et le pilotage du tick sont fournis par
 * {@code dev.axion.forge} (R-401). Séparée ainsi, elle se teste avec une source factice.
 *
 * <p>Par tick : les sections libérées émettent un retrait des deux registres (collision et
 * fluide) ; les sections (re)construites émettent leur collision (boîtes ou champ de
 * hauteurs) puis leurs volumes de fluide. Une section de collision vide, ou un fluide vide,
 * se traduit par une commande à compte nul — le natif y retire la tuile (ADR-117).
 *
 * <p>Une section relue identique à ce que le natif tient déjà ne lui est pas renvoyée. Il en
 * remplacerait la tuile en bloc, et ce remplacement réveille tout corps posé dessus — rapier réveille
 * les corps d'un contact dont il retire le collider — et tout véhicule à sa portée (ADR-159 D3) :
 * une horloge de redstone, qui fait invalider sa section tous les deux ticks, tenait éveillé tout ce
 * qui reposait dans la section. Chaque section tenue garde l'empreinte de ce qu'elle a envoyé
 * ({@link #digestOf}) ; une section libérée l'oublie, et repart entière quand elle revient.
 *
 * <p>Une section posée sans son chunk, pleine et solide (R-640), est attendue : à chaque tick la source est
 * redemandée ({@link WorldCollisionSource#available}), et la section se reconstruit dès que le chunk répond. Un
 * événement de chargement n'y suffit pas : un chunk resté en mémoire, dont le ticket expire puis revient, n'en
 * publie aucun, et la section restait un mur (essai du 2026-12-17, frontière de chunk).
 *
 * <p>Ce qu'un tick a posé et retiré reste lisible jusqu'au suivant ({@link #lastTiles}), pour la
 * trace de la simulation (C-71) ; une section relue identique n'y figure pas, n'ayant rien posé, et
 * se compte à part ({@link #lastUnchanged}).
 */
public final class WorldTileService {

    private final WorldTilePlanner planner;
    private final WorldCollisionSource source;
    /** Les voies que les rails des sections tenues forment (ADR-218 D2). */
    private final RailNetwork rails = new RailNetwork();
    private final List<Tile> lastTiles = new ArrayList<>();
    private int lastUnchanged;

    /**
     * L'empreinte de ce que chaque section tenue a envoyé au natif. Consultée par clé, jamais
     * itérée : l'ordre des commandes ne dépend que du plan (R-1020).
     */
    private final Map<SectionKey, byte[]> sent = new HashMap<>();

    /**
     * Les sections tenues qui ont été posées sans leur chunk, par colonne : le chunk est celui de la colonne, une
     * question par tick suffit à toutes. Colonnes et sections dans leur ordre de pose (R-1020).
     */
    private final Map<Column, Set<SectionKey>> waiting = new LinkedHashMap<>();

    /** Celles de {@link #waiting} que le natif tient pleines faute de chunk (R-640) : des murs, jusqu'à leur reconstruction. */
    private final Set<SectionKey> walls = new HashSet<>();

    /** Les tronçons au plus d'une course regardée ({@link #blindAlong}) ; au-delà, chacun s'allonge et rien n'est sauté. */
    private static final int COURSE_LEGS = 256;

    /** Une colonne de sections : celle d'un chunk. */
    private record Column(long dimension, int x, int z) {

        private static Column of(SectionKey key) {
            return new Column(key.dimension(), key.x(), key.z());
        }
    }

    /**
     * @param planner planificateur (rayon et budget par tick)
     * @param source source de la géométrie de collision du monde
     */
    public WorldTileService(WorldTilePlanner planner, WorldCollisionSource source) {
        this.planner = planner;
        this.source = source;
    }

    /**
     * Marque une section à reconstruire (invalidation, un {@code BlockEvent} ou
     * {@code LevelChunkEvent} côté Forge).
     *
     * @param key section invalidée
     */
    public void invalidate(SectionKey key) {
        planner.invalidate(key);
    }

    /**
     * Marque à relire toutes les sections tenues (ADR-213 D3) : la densité d'un fluide a changé, et leurs volumes la
     * portent. Une section relue identique n'est pas renvoyée ; dans l'ordre des sections, pour un plan déterministe
     * (R-1020).
     */
    public void invalidateHeld() {
        sent.keySet().stream()
                .sorted(java.util.Comparator.comparingLong(SectionKey::dimension)
                        .thenComparingInt(SectionKey::x)
                        .thenComparingInt(SectionKey::y)
                        .thenComparingInt(SectionKey::z))
                .forEach(planner::invalidate);
    }

    /**
     * Calcule et encode les commandes de tuiles de ce tick autour des assemblies.
     *
     * @param bodies les corps : la section qui abrite chacun et ce qu'il occupe (doublons
     *     tolérés)
     * @return le flux de commandes à soumettre (peut être vide)
     */
    public SimCommandStream tick(Collection<Footprint> bodies) {
        // Avant le plan : une section dont le chunk vient d'arriver repart en file, et se bâtit dès ce tick.
        for (Iterator<Map.Entry<Column, Set<SectionKey>>> columns = waiting.entrySet().iterator(); columns.hasNext();) {
            Map.Entry<Column, Set<SectionKey>> entry = columns.next();
            Column column = entry.getKey();
            if (source.available(column.dimension(), column.x(), column.z())) {
                entry.getValue().forEach(planner::invalidate);
                columns.remove();
            }
        }
        TilePlan plan = planner.plan(bodies);
        SimCommandStream stream = new SimCommandStream();
        lastTiles.clear();
        lastUnchanged = 0;

        // Sections libérées : retrait des deux registres (une section pouvait porter
        // collision et fluide à la fois).
        for (SectionKey key : plan.toRemove()) {
            int[] section = {key.x(), key.y(), key.z()};
            stream.removeWorldCollision(key.dimension(), section);
            stream.removeWorldFluid(key.dimension(), section);
            rails.removeSection(key.dimension(), key.x(), key.y(), key.z());
            rails.setProvided(key.dimension(), key.x(), key.y(), key.z(), List.of());
            sent.remove(key);
            stopWaiting(key);
            lastTiles.add(Tile.released(key.x(), key.y(), key.z()));
        }

        // Sections (re)construites : collision puis fluide. Les urgentes, qu'un corps occupe,
        // sont en tête du plan. Une section relue identique à ce que le natif tient n'est pas
        // renvoyée : la remplacer réveillerait ce qui repose dessus.
        List<SectionKey> toBuild = plan.toBuild();
        for (int i = 0; i < toBuild.size(); i++) {
            SectionKey key = toBuild.get(i);
            int[] section = {key.x(), key.y(), key.z()};
            SectionTile tile = source.tileOf(key.dimension(), key.x(), key.y(), key.z());
            if (source.available(key.dimension(), key.x(), key.z())) {
                stopWaiting(key);
            } else {
                waiting.computeIfAbsent(Column.of(key), column -> new LinkedHashSet<>()).add(key);
                if (source.blind(key.dimension(), key.x(), key.y(), key.z())) {
                    walls.add(key);
                } else {
                    walls.remove(key);
                }
            }
            // ADR-218 D2 : les rails de la section, relus même quand sa collision n'a pas changé.
            rails.setSection(key.dimension(), key.x(), key.y(), key.z(),
                    source.railsOf(key.dimension(), key.x(), key.y(), key.z()));
            rails.setProvided(key.dimension(), key.x(), key.y(), key.z(),
                    source.providedOf(key.dimension(), key.x(), key.y(), key.z()));
            byte[] digest = digestOf(tile);
            if (Arrays.equals(digest, sent.get(key))) {
                lastUnchanged++;
                continue;
            }
            sent.put(key, digest);
            emitCollision(stream, key.dimension(), section, tile.collision());
            // Fluide : une liste vide retire les volumes (compte nul, ADR-117).
            stream.setWorldFluid(key.dimension(), section, tile.fluidBoxes());
            int boxes = tile.collision() instanceof CollisionShape.Boxes solid
                    ? solid.boxes().length
                    : Tile.HEIGHTFIELD;
            lastTiles.add(
                    Tile.built(key.x(), key.y(), key.z(), boxes, tile.fluidBoxes().length, i < plan.urgent()));
        }
        // ADR-218 D2 : les voies changées, après les tuiles.
        rails.emit(stream);

        return stream;
    }

    /** {@return les voies du monde que le natif tient (ADR-218 D2)} */
    public RailNetwork rails() {
        return rails;
    }

    /** La section n'est plus attendue ; sa colonne non plus, si elle était la dernière. */
    private void stopWaiting(SectionKey key) {
        walls.remove(key);
        waiting.computeIfPresent(Column.of(key), (column, keys) -> keys.remove(key) && keys.isEmpty() ? null : keys);
    }

    /** {@return les tuiles posées et retirées au dernier tick, dans l'ordre de leurs commandes} */
    public List<Tile> lastTiles() {
        return List.copyOf(lastTiles);
    }

    /** {@return les sections relues identiques au dernier tick, que le natif n'a pas reçues} */
    public int lastUnchanged() {
        return lastUnchanged;
    }

    /**
     * {@return vrai si l'abri d'un corps et ce qu'il occupe en tête ont leur tuile, à jour, après le dernier tick, et
     * qu'aucune n'est un mur posé faute de chunk ni n'attend un chunk qu'on fait arriver} Un corps créé dans une section
     * pleine faute de chunk en serait expulsé, que ce chunk soit en route ou que rien ne le demande encore : un engin garé à
     * cheval sur deux chunks revient avec le premier (amendement A437).
     *
     * @param body le corps à créer
     */
    public boolean ready(Footprint body) {
        return planner.ready(body) && !awaited(body.host()) && planner.occupiedBy(body).stream().noneMatch(this::awaited);
    }

    /**
     * {@return vrai si le corps occupe, ou touchera d'ici deux ticks, une section que la source rend pleine faute de son
     * chunk} Le monde prédit d'un client n'y naît pas et n'y reste pas (ADR-168, précision du 2026-12-23) : le serveur a
     * ce chunk et n'y voit que du vide, et le corps posé dans la section pleine en serait expulsé.
     *
     * @param body le corps
     */
    public boolean blind(Footprint body) {
        return blind(body.host()) || planner.occupiedBy(body).stream().anyMatch(this::blind);
    }

    /**
     * {@return vrai si le corps est aveugle ({@link #blind(Footprint)}) où il est, ou le serait le long d'une course
     * droite} C'est ce que le rejeu d'un client parcourt de l'état du serveur à son présent : à grande vitesse, bien plus que
     * les {@code world.tile_radius} sections du voisinage d'un corps (R-1683, amendement A414). La course se regarde tronçon
     * par tronçon : seules les sections qu'elle traverse comptent, non toute la boîte qui l'entoure. Une course ou une
     * emprise non finie ne fait regarder que le corps.
     *
     * @param body le corps, au départ
     * @param dx la course sur x, en blocs
     * @param dy la course sur y
     * @param dz la course sur z
     */
    public boolean blindAlong(Footprint body, double dx, double dy, double dz) {
        if (blind(body)) {
            return true;
        }
        double[] box = body.box();
        double longest = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
        // Une composante non finie rend la plus longue non finie : Math.max propage NaN.
        if (box == null || box.length != 6 || !Arrays.stream(box).allMatch(Double::isFinite) || !Double.isFinite(longest)
                || longest == 0.0) {
            return false;
        }
        int legs = (int) Math.min(COURSE_LEGS, Math.ceil(longest / WorldTileGeometry.SECTION_SIZE));
        double[] step = {dx / legs, dy / legs, dz / legs};
        Set<SectionKey> seen = new HashSet<>();
        for (int leg = 0; leg < legs; leg++) {
            int[] low = new int[3];
            int[] high = new int[3];
            for (int axis = 0; axis < 3; axis++) {
                double from = step[axis] * leg;
                double to = step[axis] * (leg + 1);
                low[axis] = WorldTileGeometry.sectionOfWorld(
                        box[axis] + Math.min(from, to) - WorldTilePlanner.MARGIN_BLOCKS);
                high[axis] = WorldTileGeometry.sectionOfWorld(
                        box[axis + 3] + Math.max(from, to) + WorldTilePlanner.MARGIN_BLOCKS);
            }
            for (int x = low[0]; x <= high[0]; x++) {
                for (int y = low[1]; y <= high[1]; y++) {
                    for (int z = low[2]; z <= high[2]; z++) {
                        SectionKey key = new SectionKey(body.host().dimension(), x, y, z);
                        if (seen.add(key) && blind(key)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /** Pleine faute de chunk pour la source, ou encore au natif : un mur dont le chunk est là se rebâtit au tick suivant. */
    private boolean blind(SectionKey key) {
        return source.blind(key.dimension(), key.x(), key.y(), key.z())
                || walls.contains(key) && !source.available(key.dimension(), key.x(), key.z());
    }

    /**
     * Les commandes d'autant de ticks qu'il en faut pour que tout ce que le corps occupe ait sa tuile : un corps créé dans
     * le même flux trouve tout son sol, même à cheval sur plus de sections qu'un tick n'en bâtit.
     *
     * @param body le corps qui naît
     * @return le flux de commandes à soumettre avec sa création
     */
    public SimCommandStream tickUntilReady(Footprint body) {
        List<Footprint> bodies = List.of(body);
        SimCommandStream stream = tick(bodies);
        while (!planner.ready(body)) {
            stream.merge(tick(bodies));
        }
        return stream;
    }

    private boolean awaited(SectionKey key) {
        return walls.contains(key)
                || waiting.containsKey(Column.of(key)) && source.arriving(key.dimension(), key.x(), key.z());
    }

    /** {@return le nombre de sections encore en file après le dernier tick} */
    public int pendingCount() {
        return planner.pendingCount();
    }

    /** {@return le nombre de tuiles tenues après le dernier tick, celles que le natif garde} */
    public int loadedCount() {
        return planner.loadedCount();
    }

    /**
     * {@return l'empreinte SHA-256 de ce que la tuile envoie au natif, bit pour bit} Sa collision — matériau, puis
     * boîtes, ou dimensions, hauteurs et échelle du champ —, puis ses volumes de fluide, chacun avec sa densité : deux
     * tuiles de même empreinte posent la même chose. Chaque tableau est précédé de sa longueur, pour que deux
     * découpages différents des mêmes nombres ne se confondent pas.
     *
     * @param tile tuile lue de la source
     */
    static byte[] digestOf(SectionTile tile) {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException absent) {
            throw new IllegalStateException("SHA-256 est exigé de toute plateforme Java", absent);
        }
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), sha)))) {
            CollisionShape shape = tile.collision();
            out.writeInt(shape.material());
            if (shape instanceof CollisionShape.Boxes boxes) {
                out.writeByte(0);
                writeRows(out, boxes.boxes());
                writePalette(out, boxes.palette(), boxes.ranks());
            } else {
                // CollisionShape est scellée : ce qui n'est pas des boîtes est un champ de hauteurs.
                CollisionShape.Heightfield field = (CollisionShape.Heightfield) shape;
                out.writeByte(1);
                out.writeInt(field.rows());
                out.writeInt(field.cols());
                writeRow(out, field.heights());
                writeRow(out, field.scale());
                writePalette(out, field.palette(), field.ranks());
            }
            writeRows(out, tile.fluidBoxes());
        } catch (IOException impossible) {
            // Le flux n'écrit nulle part : aucune entrée-sortie ne peut échouer.
            throw new UncheckedIOException(impossible);
        }
        return sha.digest();
    }

    private static void writePalette(DataOutputStream out, int[] palette, byte[] ranks) throws IOException {
        out.writeInt(palette.length);
        for (int material : palette) {
            out.writeInt(material);
        }
        out.writeInt(ranks.length);
        out.write(ranks);
    }

    private static void writeRows(DataOutputStream out, float[][] rows) throws IOException {
        out.writeInt(rows.length);
        for (float[] row : rows) {
            writeRow(out, row);
        }
    }

    private static void writeRow(DataOutputStream out, float[] row) throws IOException {
        out.writeInt(row.length);
        for (float value : row) {
            out.writeFloat(value);
        }
    }

    private static void emitCollision(
            SimCommandStream stream, long dimension, int[] section, CollisionShape shape) {
        if (shape instanceof CollisionShape.Boxes boxes) {
            stream.setWorldCollision(dimension, section, boxes.boxes(), boxes.material(), boxes.palette(),
                    boxes.ranks());
        } else if (shape instanceof CollisionShape.Heightfield hf) {
            stream.setWorldHeightfield(
                    dimension,
                    section,
                    hf.rows(),
                    hf.cols(),
                    hf.heights(),
                    hf.scale(),
                    hf.material(),
                    hf.palette(),
                    hf.ranks());
        }
    }
}
