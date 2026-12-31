package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.physics.SimCommandStream;
import dev.axion.physics.SimulationTrace.Tile;
import dev.axion.world.WorldCollisionSource.CollisionShape;
import dev.axion.world.WorldCollisionSource.SectionTile;
import dev.axion.world.WorldTilePlanner.Footprint;
import dev.axion.world.WorldTilePlanner.SectionKey;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Épingle la traduction du plan de tuiles en commandes de frontière (C-38, ADR-117).
 *
 * <p>Tests d'acceptance (ADR-125) : T-371 — tuiles émises par lot, collision puis fluide ;
 * T-373 — une section libérée retire ses deux tuiles.
 */
class WorldTileServiceTest {

    /** Source factice : rend la même tuile pour toute section. */
    private static WorldCollisionSource constant(SectionTile tile) {
        return (dim, x, y, z) -> tile;
    }

    private static int opcodeAt(byte[] bytes, int commandOffset) {
        // en-tête flux (8) puis, par commande, en-tête (8) + payload.
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(commandOffset);
    }

    @Test
    void uneSectionSolideEmetCollisionPuisFluide() {
        SectionTile tile =
                new SectionTile(
                        new CollisionShape.Boxes(
                                new float[][] {{0f, 0f, 0f, 16f, 1f, 16f}}, 3),
                        new float[0][]);
        WorldTileService service =
                new WorldTileService(new WorldTilePlanner(0, 8), constant(tile));

        SimCommandStream stream = service.tick(abri(0, 0, 0));
        assertEquals(2, stream.count(), "une collision et un fluide (vide = retrait)");
        assertEquals(
                SimCommandStream.OP_SET_WORLD_COLLISION, opcodeAt(stream.toBytes(), 8), "collision d'abord");
    }

    @Test
    void unFluideEstEmis() {
        SectionTile tile =
                new SectionTile(
                        new CollisionShape.Boxes(new float[0][], 3),
                        new float[][] {{0f, 1f, 0f, 16f, 9f, 16f, 1000f}});
        WorldTileService service =
                new WorldTileService(new WorldTilePlanner(0, 8), constant(tile));

        byte[] bytes = service.tick(abri(0, 0, 0)).toBytes();
        // Collision vide (SET_WORLD_COLLISION, retrait) puis fluide (SET_WORLD_FLUID).
        assertEquals(SimCommandStream.OP_SET_WORLD_COLLISION, opcodeAt(bytes, 8));
        int second = 8 + (8 + 32); // en-tête flux + première commande (en-tête 8 + payload 32)
        assertEquals(SimCommandStream.OP_SET_WORLD_FLUID, opcodeAt(bytes, second));
    }

    @Test
    void unChampDeHauteursEstEmis() {
        SectionTile tile =
                new SectionTile(
                        new CollisionShape.Heightfield(
                                2, 2, new float[] {1f, 1f, 1f, 1f}, new float[] {16f, 1f, 16f}, 3),
                        new float[0][]);
        WorldTileService service =
                new WorldTileService(new WorldTilePlanner(0, 8), constant(tile));

        byte[] bytes = service.tick(abri(0, 0, 0)).toBytes();
        assertEquals(SimCommandStream.OP_SET_WORLD_HEIGHTFIELD, opcodeAt(bytes, 8));
        assertEquals(Tile.HEIGHTFIELD, service.lastTiles().get(0).boxes(), "tracé comme un champ");
    }

    @Test
    void uneSectionLibereeEmetLesDeuxRetraits() {
        SectionTile empty =
                new SectionTile(new CollisionShape.Boxes(new float[0][], 3), new float[0][]);
        WorldTileService service =
                new WorldTileService(new WorldTilePlanner(0, 64), constant(empty));

        service.tick(abri(0, 0, 0)); // charge l'origine
        SimCommandStream moved = service.tick(abri(50, 0, 0));
        // origine libérée : REMOVE_WORLD_COLLISION + REMOVE_WORLD_FLUID ; nouvelle section :
        // SET_WORLD_COLLISION + SET_WORLD_FLUID.
        assertEquals(4, moved.count());
        assertEquals(
                SimCommandStream.OP_REMOVE_WORLD_COLLISION,
                opcodeAt(moved.toBytes(), 8),
                "les retraits sont émis d'abord");
    }

    @Test
    void lesTuilesDuTickSontRapporteesPourLaTrace() {
        // C-71 : la trace dit quand chaque section arrive dans la simulation, avec quoi, et si un
        // corps l'occupait déjà.
        SectionTile tile =
                new SectionTile(
                        new CollisionShape.Boxes(
                                new float[][] {{0f, 0f, 0f, 16f, 1f, 16f}, {0f, 1f, 0f, 1f, 2f, 1f}}, 3),
                        new float[][] {{0f, 1f, 0f, 16f, 9f, 16f, 1000f}});
        WorldTileService service =
                new WorldTileService(new WorldTilePlanner(0, 64), constant(tile));

        service.tick(abri(0, 0, 0));
        assertEquals(List.of(Tile.built(0, 0, 0, 2, 1, true)), service.lastTiles(), "l'abri, en urgence");

        service.tick(abri(50, 0, 0));
        assertEquals(
                List.of(Tile.released(0, 0, 0), Tile.built(50, 0, 0, 2, 1, true)), service.lastTiles());
        assertEquals(0, service.pendingCount());
        assertEquals(1, service.loadedCount(), "l'origine libérée, seul l'abri est tenu");

        service.tick(abri(50, 0, 0));
        assertEquals(List.of(), service.lastTiles(), "rien de neuf, rien à tracer");
    }

    /**
     * Une section reconstruite à l'identique — une horloge de redstone, un observateur, un comparateur la font
     * invalider tous les deux ticks — n'est pas renvoyée : le natif remplacerait sa tuile en bloc, et ce
     * remplacement réveille tout corps posé dessus et tout véhicule à sa portée (ADR-159 D3).
     */
    @Test
    void uneTuileRelueIdentiqueNEstPasRenvoyee() {
        SectionTile[] courante = {sol(3)};
        WorldTileService service =
                new WorldTileService(new WorldTilePlanner(0, 8), (dim, x, y, z) -> courante[0]);
        assertEquals(2, service.tick(abri(0, 0, 0)).count(), "la première fois, collision et fluide");

        // Relue identique, construite à neuf : même contenu, autres tableaux.
        courante[0] = sol(3);
        service.invalidate(new SectionKey(0L, 0, 0, 0));
        SimCommandStream relue = service.tick(abri(0, 0, 0));
        assertEquals(0, relue.count(), "rien n'est renvoyé au natif");
        assertEquals(List.of(), service.lastTiles(), "rien n'est posé : la trace n'a rien à dire");
        assertEquals(1, service.lastUnchanged(), "la relecture est comptée");
        assertEquals(1, service.loadedCount(), "la tuile reste tenue");
    }

    /** Tout ce qu'une tuile envoie compte : un seul élément changé, et elle part. */
    @Test
    void uneTuileQuiChangeEnQuoiQueCeSoitEstRenvoyee() {
        float[][] dalle = {{0f, 0f, 0f, 16f, 1f, 16f}};
        float[][] eau = {{0f, 1f, 0f, 16f, 9f, 16f, 1000f}};
        SectionTile depart = new SectionTile(new CollisionShape.Boxes(dalle, 3), eau);
        List<SectionTile> variantes = List.of(
                new SectionTile(new CollisionShape.Boxes(new float[][] {{0f, 0f, 0f, 16f, 2f, 16f}}, 3), eau),
                new SectionTile(new CollisionShape.Boxes(dalle, 4), eau),
                new SectionTile(new CollisionShape.Boxes(dalle, 3), new float[][] {{0f, 1f, 0f, 16f, 8f, 16f, 1000f}}),
                new SectionTile(new CollisionShape.Boxes(dalle, 3), new float[][] {{0f, 1f, 0f, 16f, 9f, 16f, 1025f}}),
                new SectionTile(new CollisionShape.Boxes(dalle, 3), new float[0][]),
                new SectionTile(new CollisionShape.Heightfield(
                        2, 2, new float[] {1f, 1f, 1f, 1f}, new float[] {16f, 1f, 16f}, 3), eau),
                new SectionTile(new CollisionShape.Heightfield(
                        2, 2, new float[] {1f, 1f, 1f, 2f}, new float[] {16f, 1f, 16f}, 3), eau),
                new SectionTile(new CollisionShape.Heightfield(
                        2, 2, new float[] {1f, 1f, 1f, 2f}, new float[] {16f, 2f, 16f}, 3), eau));
        SectionTile[] courante = {depart};
        WorldTileService service =
                new WorldTileService(new WorldTilePlanner(0, 8), (dim, x, y, z) -> courante[0]);
        service.tick(abri(0, 0, 0));
        for (SectionTile variante : variantes) {
            courante[0] = variante;
            service.invalidate(new SectionKey(0L, 0, 0, 0));
            assertEquals(2, service.tick(abri(0, 0, 0)).count(), "renvoyée : " + variante);
            assertEquals(0, service.lastUnchanged());
        }
    }

    /** ADR-213 D3 : une densité qui change fait relire les tuiles tenues ; seules celles qui changent repartent. */
    @Test
    void uneDensiteQuiChangeFaitRelireLesTuilesTenues() {
        float[] densite = {1000f};
        WorldTileService service = new WorldTileService(new WorldTilePlanner(0, 8), (dim, x, y, z) -> new SectionTile(
                new CollisionShape.Boxes(new float[0][], 3),
                new float[][] {{0f, 1f, 0f, 16f, 9f, 16f, x == 0 ? densite[0] : 1000f}}));
        List<Footprint> deux = List.of(Footprint.at(new SectionKey(0L, 0, 0, 0)),
                Footprint.at(new SectionKey(0L, 1, 0, 0)));
        service.tick(deux);
        assertEquals(2, service.loadedCount());
        // Rien n'a changé : relues, rien ne part.
        service.invalidateHeld();
        assertEquals(0, service.tick(deux).count());
        assertEquals(2, service.lastUnchanged(), "les deux tuiles tenues sont relues");
        // La densité de la première change : elle seule repart, collision et fluide.
        densite[0] = 3000f;
        service.invalidateHeld();
        SimCommandStream stream = service.tick(deux);
        assertEquals(2, stream.count());
        assertEquals(1, service.lastUnchanged());
        // Sans invalidation, une densité qui change n'est pas vue : c'est le pont qui appelle invalidateHeld.
        densite[0] = 1000f;
        assertEquals(0, service.tick(deux).count());
    }

    /** Une section libérée a quitté le natif : redemandée, elle repart, même identique. */
    @Test
    void uneSectionLibereePuisRedemandeeEstRenvoyee() {
        WorldTileService service =
                new WorldTileService(new WorldTilePlanner(0, 64), constant(sol(3)));
        service.tick(abri(0, 0, 0));
        service.tick(abri(50, 0, 0));
        SimCommandStream retour = service.tick(abri(0, 0, 0));
        assertEquals(List.of(Tile.released(50, 0, 0), Tile.built(0, 0, 0, 1, 0, true)), service.lastTiles());
        assertEquals(4, retour.count(), "deux retraits, puis la collision et le fluide de l'origine");
        assertEquals(0, service.lastUnchanged());
    }

    /**
     * R-640 : une section posée pleine faute de chunk se reconstruit dès que le chunk répond, sans attendre
     * d'événement — un chunk resté en mémoire dont le ticket revient n'en publie aucun.
     */
    @Test
    void uneSectionPoseeSansSonChunkEstRebatieDesQueLeChunkRepond() {
        SourceAChunks source = new SourceAChunks();
        WorldTileService service = new WorldTileService(new WorldTilePlanner(0, 8), source);
        service.tick(abri(0, 0, 0));
        assertEquals(1, source.lectures, "posée une fois, faute de chunk");

        service.tick(abri(0, 0, 0));
        assertEquals(1, source.lectures, "tant que le chunk manque, rien n'est relu");

        source.chargee = true;
        SimCommandStream apres = service.tick(abri(0, 0, 0));
        assertEquals(2, source.lectures, "relue dès que le chunk répond, sans invalidation");
        assertEquals(2, apres.count(), "la vraie tuile est envoyée : collision et fluide");

        service.tick(abri(0, 0, 0));
        assertEquals(2, source.lectures, "une fois rebâtie, elle n'est plus surveillée");
    }

    /** Une section libérée faute de corps n'est plus attendue : le chunk qui arrive ne la concerne plus. */
    @Test
    void uneSectionLibereeNEstPlusAttendue() {
        SourceAChunks source = new SourceAChunks();
        WorldTileService service = new WorldTileService(new WorldTilePlanner(0, 8), source);
        service.tick(abri(0, 0, 0));
        service.tick(abri(50, 0, 0)); // libère l'origine, pose la section 50, sans chunk elle aussi
        source.demandes.clear();
        service.tick(abri(50, 0, 0));
        assertEquals(List.of(50), source.demandes, "seule la section tenue est encore attendue");
    }

    /** Le chunk est celui d'une colonne : ses sections ne coûtent ensemble qu'une question par tick. */
    @Test
    void uneColonneAttendueNEstDemandeeQuUneFoisParTick() {
        SourceAChunks source = new SourceAChunks();
        WorldTileService service = new WorldTileService(new WorldTilePlanner(1, 64), source);
        service.tick(abri(0, 0, 0)); // 27 sections en 9 colonnes, toutes sans chunk
        source.demandes.clear();
        service.tick(abri(0, 0, 0));
        assertEquals(9, source.demandes.size(), "une question par colonne attendue");

        source.chargee = true;
        service.tick(abri(0, 0, 0));
        assertEquals(54, source.lectures, "les trois sections de chaque colonne sont rebâties");
    }

    /** Un corps attend que ce qu'il occupe ne soit plus un mur posé faute de chunk, même si rien ne le demande (R-644, T-1753). */
    @Test
    void unCorpsNeNaitPasDansUnMurSansChunk() {
        boolean[] voisin = {false};
        WorldCollisionSource source = new WorldCollisionSource() {
            @Override
            public boolean available(long dimension, int sectionX, int sectionZ) {
                return sectionX == 0 || voisin[0];
            }

            @Override
            public boolean blind(long dimension, int sectionX, int sectionY, int sectionZ) {
                return !available(dimension, sectionX, sectionZ);
            }

            @Override
            public SectionTile tileOf(long dimension, int sectionX, int sectionY, int sectionZ) {
                return blind(dimension, sectionX, sectionY, sectionZ) ? new SectionTile(
                        new CollisionShape.Boxes(new float[][] {{0f, 0f, 0f, 16f, 16f, 16f}}, 3), new float[0][]) : sol(3);
            }
        };
        WorldTileService service = new WorldTileService(new WorldTilePlanner(1, 64), source);
        SectionKey abri = new SectionKey(0L, 0, 0, 0);
        Footprint court = new Footprint(abri, new double[] {11.0, 4.0, 7.0, 13.0, 5.0, 9.0}, 0.0);
        Footprint capot = new Footprint(abri, new double[] {11.0, 4.0, 7.0, 16.5, 5.0, 9.0}, 0.0);
        service.tick(List.of(capot));
        assertTrue(service.ready(court), "rien de lui n'est dans la section du voisin");
        assertFalse(service.ready(capot), "son capot naîtrait dans le mur");

        voisin[0] = true;
        assertFalse(service.ready(capot), "le chunk est là, le natif tient encore le mur");
        service.tick(List.of(capot));
        assertTrue(service.ready(capot), "la vraie tuile a remplacé le mur");
    }

    /** Un corps attend le chunk que Minecraft fait arriver, même si sa section est vide sans lui (R-644, R-647). */
    @Test
    void unCorpsAttendLeChunkQuiArrive() {
        SourceAChunks source = new SourceAChunks();
        WorldTileService service = new WorldTileService(new WorldTilePlanner(0, 8), source);
        Footprint corps = abri(0, 0, 0).get(0);
        service.tick(abri(0, 0, 0));
        assertTrue(service.ready(corps), "une section vide sans son chunk, que rien ne demande, ne le retient pas");

        source.enRoute = true;
        assertFalse(service.ready(corps), "son chunk arrive : il attend");

        source.enRoute = false;
        source.chargee = true;
        service.tick(abri(0, 0, 0));
        assertTrue(service.ready(corps), "la vraie tuile est là");
    }

    /**
     * T-1105 : le monde prédit d'un client ne naît pas dans une section pleine faute de chunk. Sous le véhicule comme
     * juste à côté, une telle section retient la prédiction ; le chunk arrivé, ou la section vide sans lui, elle ne la
     * retient plus.
     */
    @Test
    void unCorpsQuiToucheUneSectionSansSonChunkEstAveugle() {
        java.util.Set<Integer> sansChunk = new java.util.HashSet<>();
        WorldCollisionSource source = new WorldCollisionSource() {
            @Override
            public SectionTile tileOf(long dimension, int sectionX, int sectionY, int sectionZ) {
                return sol(3);
            }

            @Override
            public boolean blind(long dimension, int sectionX, int sectionY, int sectionZ) {
                return sectionY == 0 && sansChunk.contains(sectionX);
            }
        };
        WorldTileService service = new WorldTileService(new WorldTilePlanner(3, 8), source);
        // Un corps de quatre blocs, dans la section 0, à deux blocs de la section 1.
        Footprint loin = new Footprint(new SectionKey(0L, 0, 0, 0), new double[] {4, 1, 4, 8, 3, 8}, 0.0);
        Footprint auBord = new Footprint(new SectionKey(0L, 0, 0, 0), new double[] {11.5, 1, 4, 15.5, 3, 8}, 0.0);
        Footprint auDessus = new Footprint(new SectionKey(0L, 0, 2, 0), new double[] {4, 40, 4, 8, 42, 8}, 0.0);
        assertFalse(service.blind(loin), "tous les chunks sont là");

        sansChunk.add(1);
        assertFalse(service.blind(loin), "la section sans chunk est hors de portée");
        assertTrue(service.blind(auBord), "à moins d'un bloc de la section sans chunk");

        sansChunk.add(0);
        assertTrue(service.blind(loin), "sa propre section n'a pas son chunk");
        assertFalse(service.blind(auDessus), "au-dessus, la section est vide sans son chunk (R-647)");

        sansChunk.clear();
        assertFalse(service.blind(auBord), "les chunks sont arrivés");
    }

    /** Une source dont les colonnes au-delà de {@code premiere} sur z n'ont pas leur chunk ; pleines sous {@code vide}. */
    private static WorldCollisionSource sansChunkAPartirDe(int[] premiere, int[] vide) {
        return new WorldCollisionSource() {
            @Override
            public SectionTile tileOf(long dimension, int sectionX, int sectionY, int sectionZ) {
                return blind(dimension, sectionX, sectionY, sectionZ) ? sol(16)
                        : new SectionTile(new CollisionShape.Boxes(new float[0][], 0), new float[0][]);
            }

            @Override
            public boolean available(long dimension, int sectionX, int sectionZ) {
                return sectionZ < premiere[0];
            }

            @Override
            public boolean blind(long dimension, int sectionX, int sectionY, int sectionZ) {
                return sectionZ >= premiere[0] && sectionY < vide[0];
            }
        };
    }

    /**
     * T-1610 (A414, R-1683) : la course se regarde jusqu'au bout. À 350 m/s et 370 ms, le présent du client est à 130 blocs
     * de l'état du serveur ; la garde s'arrêtait à {@code world.tile_radius} sections (48 blocs), et l'engin prédit heurtait
     * un mur que le serveur n'a pas.
     */
    @Test
    void laCourseSeRegardeAuDelaDuRayonDesTuiles() {
        int[] premiere = {8};
        WorldTileService service = new WorldTileService(new WorldTilePlanner(3, 8),
                sansChunkAPartirDe(premiere, new int[] {20}));
        Footprint engin = new Footprint(new SectionKey(0L, 0, 18, 0), new double[] {7, 290, 2, 10, 292, 5}, 0.0);
        assertTrue(service.blindAlong(engin, 0, 0, 130), "la section 8 commence à 128 blocs, dans la course");
        assertFalse(service.blindAlong(engin, 0, 0, 100), "la course s'arrête avant elle");
        assertTrue(service.blindAlong(engin, 0, 0, 5000), "une course démesurée se regarde aussi, d'un bout à l'autre");
        assertFalse(service.blindAlong(engin, 0, 0, -5000), "derrière, tout est là");

        premiere[0] = 40;
        assertFalse(service.blindAlong(engin, 0, 0, 130), "les chunks sont arrivés");
        premiere[0] = 0;
        assertTrue(service.blindAlong(engin, 0, 0, 0), "sans course, ce que le corps occupe");
    }

    /** T-1610 : une course en biais ne regarde que ce qu'elle traverse, non toute la boîte qui l'entoure. */
    @Test
    void uneCourseEnBiaisNeRegardePasSesCoins() {
        WorldCollisionSource coin = new WorldCollisionSource() {
            @Override
            public SectionTile tileOf(long dimension, int sectionX, int sectionY, int sectionZ) {
                return sol(3);
            }

            @Override
            public boolean blind(long dimension, int sectionX, int sectionY, int sectionZ) {
                return sectionX >= 6 && sectionZ <= 1;
            }
        };
        WorldTileService service = new WorldTileService(new WorldTilePlanner(3, 8), coin);
        Footprint engin = new Footprint(new SectionKey(0L, 0, 0, 0), new double[] {4, 4, 4, 8, 8, 8}, 0.0);
        assertFalse(service.blindAlong(engin, 128, 0, 128), "la diagonale passe loin du coin sans chunk");
        assertTrue(service.blindAlong(engin, 128, 0, 0), "tout droit, elle y entre");
    }

    /** T-1610 : une course ou une emprise qui n'est pas un nombre fini ne fait rien énumérer de plus que l'abri. */
    @Test
    void uneCourseNonFinieNeRegardeQueLeCorps() {
        WorldTileService service = new WorldTileService(new WorldTilePlanner(3, 8),
                sansChunkAPartirDe(new int[] {1}, new int[] {20}));
        Footprint engin = new Footprint(new SectionKey(0L, 0, 0, 0), new double[] {4, 4, 4, 8, 8, 8}, 0.0);
        assertFalse(service.blindAlong(engin, 0, 0, Double.NaN));
        assertFalse(service.blindAlong(engin, 0, Double.POSITIVE_INFINITY, 40));
        Footprint inconnu = new Footprint(new SectionKey(0L, 0, 0, 0), new double[] {4, 4, Double.NaN, 8, 8, 8}, 0.0);
        assertFalse(service.blindAlong(inconnu, 0, 0, 40));
    }

    /**
     * T-1611 (A414) : un mur posé faute de chunk reste un mur tant que le natif le tient, même si la source le dirait vide
     * depuis (le sol estimé des voisines a baissé) : sans cela, la garde laisserait passer un corps que le natif arrête.
     */
    @Test
    void unMurTenuParLeNatifResteAveugle() {
        int[] premiere = {1};
        int[] vide = {5};
        WorldTileService service = new WorldTileService(new WorldTilePlanner(1, 64), sansChunkAPartirDe(premiere, vide));
        Footprint engin = new Footprint(new SectionKey(0L, 0, 4, 0), new double[] {4, 66, 10, 8, 70, 15.5}, 0.0);
        service.tick(List.of(engin));
        assertTrue(service.blind(engin), "la section 1 est un mur, à moins d'un bloc");

        vide[0] = 0;
        assertTrue(service.blind(engin), "la source la dit vide, le natif tient encore le mur");

        premiere[0] = 9;
        assertFalse(service.blind(engin), "son chunk est là : elle se rebâtit au prochain tick, avant le pas");
        service.tick(List.of(engin));
        premiere[0] = 1;
        assertFalse(service.blind(engin), "rebâtie : le mur n'est plus au natif");
    }

    /**
     * T-1613 (A414, ADR-197 D4) : l'essai qui aurait vu la régression. Un engin à 350 m/s, 291 blocs, dont chaque chunk
     * arrive chez le client au tick même où il y entre : le sol estimé des voisines chargées fait que la section d'en face
     * est vide, aucun mur n'est posé et la prédiction n'est pas coupée. Le même engin à 60 blocs d'altitude, sous la marge :
     * la garde coupe avant qu'un mur ne soit sur sa course.
     */
    @Test
    void aGrandeVitesseUnChunkEnRetardNEstPasUnMur() {
        for (int altitude : new int[] {291, 60}) {
            int[] arrives = {1};
            NeighbourGround.Heights hauteurs = (x, z) -> z < arrives[0] ? 70 : UnloadedSections.NO_GROUND;
            WorldCollisionSource client = new WorldCollisionSource() {
                @Override
                public SectionTile tileOf(long dimension, int sectionX, int sectionY, int sectionZ) {
                    return blind(dimension, sectionX, sectionY, sectionZ) ? sol(16)
                            : new SectionTile(new CollisionShape.Boxes(new float[0][], 0), new float[0][]);
                }

                @Override
                public boolean available(long dimension, int sectionX, int sectionZ) {
                    return sectionZ < arrives[0];
                }

                @Override
                public boolean blind(long dimension, int sectionX, int sectionY, int sectionZ) {
                    return !available(dimension, sectionX, sectionZ) && UnloadedSections.section(
                            new UnloadedSections.Column(-4, 20, false,
                                    NeighbourGround.estimate(hauteurs, sectionX, sectionZ, 4), 96), sectionY)
                            == UnloadedSections.Reason.SOLID;
                }
            };
            WorldTileService service = new WorldTileService(new WorldTilePlanner(3, 8), client);
            double pas = 350.0 / 20.0;
            int murs = 0;
            int coupes = 0;
            for (int tick = 0; tick < 200; tick++) {
                double z = tick * pas;
                arrives[0] = WorldTileGeometry.sectionOfWorld(z + 1.2) + 1;
                Footprint engin = new Footprint(new SectionKey(0L, 0, WorldTileGeometry.sectionOfWorld(altitude),
                        WorldTileGeometry.sectionOfWorld(z)),
                        new double[] {7, altitude - 0.5, z - 1.2, 10, altitude + 0.5, z + 1.2}, 350.0);
                if (service.blindAlong(engin, 0, 0, pas)) {
                    coupes++;
                    continue;
                }
                service.tick(List.of(engin));
                murs += (int) service.lastTiles().stream()
                        .filter(tile -> tile.boxes() > 0 && tile.y() == WorldTileGeometry.sectionOfWorld(altitude)).count();
            }
            if (altitude == 291) {
                assertEquals(0, murs, "en altitude, aucun mur");
                assertEquals(0, coupes, "ni aucune coupure");
            } else {
                assertTrue(coupes > 100, "sous la marge, la garde coupe : " + coupes);
            }
        }
    }

    /** T-1105 : le flux où un corps naît porte toutes les tuiles qu'il occupe, même au-delà du budget d'un tick. */
    @Test
    void leFluxDUneNaissancePorteToutLeSolDuCorps() {
        Footprint long3 = new Footprint(new SectionKey(0L, 0, 0, 0), new double[] {-10, 4, 4, 26, 8, 8}, 0.0);
        WorldTileService service = new WorldTileService(new WorldTilePlanner(1, 1), constant(sol(3)));
        SimCommandStream un = service.tick(List.of(long3));
        assertEquals(2, un.count(), "un tick ordinaire : une tuile, sa collision et son fluide");
        assertFalse(service.ready(long3), "deux sections sur trois sans sol");

        service = new WorldTileService(new WorldTilePlanner(1, 1), constant(sol(3)));
        SimCommandStream naissance = service.tickUntilReady(long3);
        assertEquals(6, naissance.count(), "les trois sections que le corps occupe, dans le même flux");
        assertTrue(service.ready(long3));
        assertTrue(service.pendingCount() > 0, "le reste du voisinage garde le budget d'un tick");
    }

    /** Une source dont le chunk manque puis arrive : pleine tant qu'il manque, une dalle ensuite. */
    private static final class SourceAChunks implements WorldCollisionSource {
        private boolean chargee;
        private boolean enRoute;
        private int lectures;
        private final List<Integer> demandes = new java.util.ArrayList<>();

        @Override
        public boolean available(long dimension, int sectionX, int sectionZ) {
            demandes.add(sectionX);
            return chargee;
        }

        @Override
        public boolean arriving(long dimension, int sectionX, int sectionZ) {
            return enRoute;
        }

        @Override
        public SectionTile tileOf(long dimension, int sectionX, int sectionY, int sectionZ) {
            lectures++;
            return chargee ? sol(3) : new SectionTile(
                    new CollisionShape.Boxes(new float[][] {{0f, 0f, 0f, 16f, 16f, 16f}}, 3), new float[0][]);
        }
    }

    /** {@return une dalle d'un bloc au fond de la section, du matériau {@code material}, sans fluide} */
    private static SectionTile sol(int material) {
        return new SectionTile(
                new CollisionShape.Boxes(new float[][] {{0f, 0f, 0f, 16f, 1f, 16f}}, material), new float[0][]);
    }

    /** {@return un corps réduit à la section {@code (x, y, z)}} */
    private static List<Footprint> abri(int x, int y, int z) {
        return List.of(Footprint.at(new SectionKey(0L, x, y, z)));
    }
}
