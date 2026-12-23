package dev.axion.render;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.asset.Anatomy;
import dev.axion.asset.GeometryTransfer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Les maillons d'une chenille (ADR-217 D6.2, amendement A305) : le node {@code band.link} dessiné en instances, tous les
 * {@code band.pitch} blocs, le long du tracé que tend la bande autour du barbotin, des galets, du tendeur et des rouleaux
 * de retour ({@link TrackPath}). Les galets suivent leur compression, le tendeur recule dans sa course
 * {@code idler.travel} pour garder la longueur de la bande, et les maillons avancent du chemin de la bande, que la piste
 * implicite du node du maillon porte en translation z (période {@code pitch}).
 *
 * <p>Trois niveaux de détail, aux distances {@code link_distance} puis {@code scroll_distance} de la caméra : de près, les
 * maillons ; au-delà, le node de la bande à texture qui défile ; plus loin, la même bande, fixe. Rien n'est retiré, un
 * niveau en remplace un autre.
 *
 * <p>Le maillon est modélisé dans le repère de son node : {@code -Z} le long de la bande, {@code +Y} vers l'extérieur de
 * la boucle ; seul le décalage latéral de son node est gardé. Les nodes de la chenille doivent être portés par le corps
 * racine. Logique pure, sans GL ni Minecraft.
 */
public final class TrackLinks {

    /** La distance de dessin des maillons par défaut, en blocs. */
    public static final double DEFAULT_LINK_DISTANCE = 24.0;

    /** La distance où la bande qui défile devient fixe, par défaut, en blocs. */
    public static final double DEFAULT_SCROLL_DISTANCE = 64.0;

    /** Les flottants de l'apparence d'un dessin. */
    private static final int WIDTH = ProceduralTracks.LOOK_FLOATS;

    private enum Kind { SPROCKET, IDLER, WHEEL, ROLLER }

    /** Un cercle de la chenille : son node, son rayon, sa place au repos dans le profil, et ce qui le fait bouger. */
    private record Round(int node, Kind kind, double radius, double restF, double restY) {}

    /** Une chenille à maillons. */
    private record Linked(List<Round> rounds, int idler, double idlerTravel, double directionF, double directionY,
            int linkNode, int bandNode, double pitch, int count, double restLength, double lateral, double near,
            double far) {}

    private final List<Linked> tracks;

    private TrackLinks(List<Linked> tracks) {
        this.tracks = tracks;
    }

    /** Ce que l'assembly dessine à cette image. */
    public record Applied(List<GeometryTransfer.Draw> draws, float[] looks) {}

    /**
     * {@return les maillons d'une definition, ou {@code null} si aucune chenille n'en pose}
     *
     * @param root la definition
     * @param nodeNames les noms des nodes de l'asset, dans leur ordre
     * @param anatomy les nodes sous la definition compilée : leur place au repos et le corps qui les porte
     * @param journal reçoit ce qui empêche une chenille de poser ses maillons
     */
    public static TrackLinks of(JsonObject root, List<String> nodeNames, Anatomy anatomy, Consumer<String> journal) {
        if (!(root.get("vehicle") instanceof JsonObject vehicle) || !(vehicle.get("tracks") instanceof JsonObject block)
                || !(block.get("list") instanceof JsonArray list) || anatomy == null) {
            return null;
        }
        List<Linked> found = new ArrayList<>();
        for (JsonElement entry : list) {
            if (!(entry instanceof JsonObject track) || !(track.get("band") instanceof JsonObject band)
                    || text(band, "link") == null) {
                continue;
            }
            String name = text(track, "name");
            Linked linked = linked(track, band, nodeNames, anatomy, name, journal);
            if (linked != null) {
                found.add(linked);
            }
        }
        return found.isEmpty() ? null : new TrackLinks(found);
    }

    private static Linked linked(JsonObject track, JsonObject band, List<String> names, Anatomy anatomy, String name,
            Consumer<String> journal) {
        List<Round> rounds = new ArrayList<>();
        // Le barbotin est le premier cercle de la liste, le tendeur le second.
        final int idler = 1;
        JsonObject sprocket = track.get("sprocket") instanceof JsonObject s ? s : null;
        JsonObject tensioner = track.get("idler") instanceof JsonObject i ? i : null;
        if (sprocket == null || tensioner == null) {
            return null;
        }
        if (!round(rounds, names, anatomy, sprocket, Kind.SPROCKET)
                || !round(rounds, names, anatomy, tensioner, Kind.IDLER)) {
            journal.accept("chenille « " + name + " » : barbotin ou tendeur hors du corps racine, ses maillons ne sont pas dessinés");
            return null;
        }
        double travel = number(tensioner, "travel", 0.0);
        if (track.get("road_wheels") instanceof JsonArray wheels) {
            for (JsonElement entry : wheels) {
                if (entry instanceof JsonObject wheel) {
                    if (!round(rounds, names, anatomy, wheel, Kind.WHEEL)) {
                        journal.accept("chenille « " + name + " » : un galet hors du corps racine, ses maillons ne sont pas dessinés");
                        return null;
                    }
                }
            }
        }
        if (track.get("return_rollers") instanceof JsonArray rollers) {
            for (JsonElement entry : rollers) {
                if (entry instanceof JsonObject roller
                        && !round(rounds, names, anatomy, roller, Kind.ROLLER)) {
                    journal.accept("chenille « " + name + " » : un rouleau hors du corps racine, ses maillons ne sont pas dessinés");
                    return null;
                }
            }
        }
        int link = names.indexOf(text(band, "link"));
        int bandNode = names.indexOf(text(band, "node"));
        double pitch = number(band, "pitch", 0.0);
        if (link < 0 || bandNode < 0 || !(pitch > 0.0) || anatomy.body(link) != 0) {
            journal.accept("chenille « " + name + " » : maillon ou bande introuvable, ou hors du corps racine");
            return null;
        }
        List<TrackPath.Circle> circles = circles(rounds, null, 0.0, 0.0);
        TrackPath path = TrackPath.wrap(circles);
        if (path == null) {
            return null;
        }
        int count = (int) Math.max(3, Math.min(dev.axion.definition.Tracks.MAX_LINKS, Math.round(path.length() / pitch)));
        // La course du tendeur : vers l'extérieur, depuis le centre des autres cercles.
        double sumF = 0;
        double sumY = 0;
        int others = 0;
        for (int i = 0; i < rounds.size(); i++) {
            if (i != idler) {
                sumF += rounds.get(i).restF();
                sumY += rounds.get(i).restY();
                others++;
            }
        }
        double directionF = rounds.get(idler).restF() - sumF / others;
        double directionY = rounds.get(idler).restY() - sumY / others;
        double norm = Math.hypot(directionF, directionY);
        // La course se fait à l'horizontale du profil : la direction du tendeur, ramenée à l'axe de la chenille.
        directionF = norm < 1e-9 ? 1.0 : directionF / norm;
        directionY = norm < 1e-9 ? 0.0 : directionY / norm;
        double near = number(band, "link_distance", DEFAULT_LINK_DISTANCE);
        double far = number(band, "scroll_distance", Math.max(DEFAULT_SCROLL_DISTANCE, near * 2.0));
        return new Linked(rounds, idler, travel, directionF, directionY, link, bandNode, pitch, count, path.length(),
                anatomy.translation(link)[0], near, far);
    }

    private static boolean round(List<Round> rounds, List<String> names, Anatomy anatomy, JsonObject roller, Kind kind) {
        int node = names.indexOf(text(roller, "node"));
        if (node < 0 || anatomy.body(node) != 0) {
            return false;
        }
        float[] at = anatomy.translation(node);
        rounds.add(new Round(node, kind, number(roller, "radius", 0.0), -at[2], at[1]));
        return true;
    }

    /** Les cercles du profil, à leur place du moment : les galets montés de leur compression, le tendeur reculé. */
    private static List<TrackPath.Circle> circles(List<Round> rounds, double[] lifted, double idlerF, double idlerY) {
        List<TrackPath.Circle> circles = new ArrayList<>(rounds.size());
        for (int i = 0; i < rounds.size(); i++) {
            Round round = rounds.get(i);
            double f = round.restF();
            double y = round.restY();
            if (lifted != null) {
                y += lifted[i];
            }
            if (round.kind() == Kind.IDLER) {
                f += idlerF;
                y += idlerY;
            }
            circles.add(new TrackPath.Circle(f, y, round.radius()));
        }
        return circles;
    }

    /**
     * Ce que les maillons font des dessins de l'assembly à cette image.
     *
     * @param draws ses dessins
     * @param looks l'apparence de chacun, {@link ProceduralTracks#LOOK_FLOATS} flottants, ou {@code null}
     * @param pose les deltas des pistes de l'image, ou {@code null}
     * @param distance la distance de la caméra à l'assembly, en blocs
     * @return les dessins et l'apparence à dessiner ; {@code null} si rien ne change
     */
    public Applied apply(List<GeometryTransfer.Draw> draws, float[] looks, ProceduralTracks.Pose pose, double distance) {
        List<GeometryTransfer.Draw> out = new ArrayList<>(draws);
        List<float[]> extraLooks = new ArrayList<>();
        float[] changed = looks == null ? defaultLooks(draws.size()) : looks.clone();
        boolean any = false;
        for (Linked linked : tracks) {
            any |= place(linked, out, extraLooks, changed, pose, distance, draws.size());
        }
        if (!any) {
            return null;
        }
        float[] all = java.util.Arrays.copyOf(changed, out.size() * WIDTH);
        for (int i = 0; i < extraLooks.size(); i++) {
            System.arraycopy(extraLooks.get(i), 0, all, (draws.size() + i) * WIDTH, WIDTH);
        }
        return new Applied(out, all);
    }

    private static float[] defaultLooks(int count) {
        float[] looks = new float[count * WIDTH];
        for (int i = 0; i < count; i++) {
            for (int k = 0; k < NodeLooks.SCROLL_U; k++) {
                looks[i * WIDTH + k] = 1f;
            }
        }
        return looks;
    }

    private boolean place(Linked linked, List<GeometryTransfer.Draw> out, List<float[]> extraLooks, float[] looks,
            ProceduralTracks.Pose pose, double distance, int baseCount) {
        boolean linksShown = distance <= linked.near();
        boolean scrolled = distance <= linked.far();
        double phase = 0.0;
        double[] lifted = new double[linked.rounds().size()];
        if (pose != null) {
            for (int slot = 0; slot < pose.nodes().length; slot++) {
                int node = pose.nodes()[slot];
                if (node == linked.linkNode()) {
                    phase = pose.deltas()[slot * ProceduralTracks.DELTA_FLOATS + 2];
                }
                for (int i = 0; i < lifted.length; i++) {
                    if (linked.rounds().get(i).node() == node) {
                        lifted[i] = pose.deltas()[slot * ProceduralTracks.DELTA_FLOATS + 1];
                    }
                }
            }
        }
        // Le tendeur recule pour que la bande garde sa longueur du repos.
        List<TrackPath.Circle> now = circles(linked.rounds(), lifted, 0.0, 0.0);
        double back = TrackPath.tension(now, linked.idler(), linked.directionF(), linked.directionY(),
                linked.idlerTravel(), linked.restLength());
        double idlerF = linked.directionF() * back;
        double idlerY = linked.directionY() * back;
        boolean changed = false;
        Round idlerRound = linked.rounds().get(linked.idler());
        // Le tendeur dessiné, et ses galets : le tendeur recule de `back` le long de sa course.
        if (back != 0.0) {
            for (int rank = 0; rank < out.size() && rank < baseCount; rank++) {
                GeometryTransfer.Draw draw = out.get(rank);
                if (draw.node() == idlerRound.node()) {
                    float[] model = draw.model().clone();
                    model[10] += (float) idlerY;
                    model[11] += (float) -idlerF;
                    out.set(rank, new GeometryTransfer.Draw(draw.mesh(), draw.node(), draw.nodeFlags(), model));
                    changed = true;
                }
            }
        }
        // Le node du maillon et celui de la bande : l'un ou l'autre se dessine, jamais les deux, ni le maillon au repos.
        for (int rank = 0; rank < baseCount; rank++) {
            int node = out.get(rank).node();
            if (node == linked.linkNode()) {
                looks[rank * WIDTH] = 0f;
                changed = true;
            } else if (node == linked.bandNode()) {
                if (linksShown) {
                    looks[rank * WIDTH] = 0f;
                } else if (!scrolled) {
                    looks[rank * WIDTH + NodeLooks.SCROLL_U] = 0f;
                    looks[rank * WIDTH + NodeLooks.SCROLL_V] = 0f;
                }
                changed = true;
            }
        }
        if (!linksShown) {
            return changed;
        }
        TrackPath path = TrackPath.wrap(circles(linked.rounds(), lifted, idlerF, idlerY));
        if (path == null) {
            return changed;
        }
        double step = path.length() / linked.count();
        double offset = (phase / linked.pitch()) * step;
        float[][] models = new float[linked.count()][];
        for (int k = 0; k < linked.count(); k++) {
            TrackPath.Point point = path.at(offset + k * step);
            double c = Math.cos(point.angle());
            double s = Math.sin(point.angle());
            models[k] = new float[] {1f, 0f, 0f, 0f, (float) c, (float) s, 0f, (float) -s, (float) c,
                    (float) linked.lateral(), (float) point.y(), (float) -point.f()};
        }
        for (int rank = 0; rank < baseCount; rank++) {
            GeometryTransfer.Draw draw = out.get(rank);
            if (draw.node() != linked.linkNode()) {
                continue;
            }
            float[] look = new float[WIDTH];
            System.arraycopy(looks, rank * WIDTH, look, 0, WIDTH);
            // Le maillon au repos est caché ; ses copies, elles, se dessinent, de la teinte que ses pistes lui donnent.
            look[0] = 1f;
            for (float[] model : models) {
                out.add(new GeometryTransfer.Draw(draw.mesh(), draw.node(), draw.nodeFlags(), model));
                extraLooks.add(look);
            }
            changed = true;
        }
        return changed;
    }

    private static String text(JsonObject object, String key) {
        return object != null && object.get(key) instanceof JsonPrimitive primitive ? primitive.getAsString() : null;
    }

    private static double number(JsonObject object, String key, double fallback) {
        return object != null && object.get(key) instanceof JsonPrimitive primitive && primitive.isNumber()
                ? primitive.getAsDouble()
                : fallback;
    }
}
