package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Les voies qu'un modèle porte (ADR-218 D2, tranche 3, schéma 17) : {@code rail_tracks}, des voies dont chaque point est
 * un node — sa position, son −Z la tangente, son +Y le haut —, ouvertes ou fermées, avec leurs sections commandées ; et
 * {@code rail_switches}, les aiguillages au bout d'une voie, qui choisissent la branche où un essieu continue.
 *
 * <p>Une section va d'un point de sa voie à un autre, dans l'ordre de la voie si le premier vient avant, à rebours sinon ;
 * sur une voie fermée, toujours dans son sens. Sa commande est une source : en marche au-dessus de 0,5 ; sans commande,
 * toujours en marche. La commande d'un aiguillage donne le rang de sa branche, arrondi et borné ; sans commande, la
 * première. Toute assembly peut en déclarer : un module de grand huit, un pont tournant, des rails sur un navire.
 */
public final class ModelRails {

    /** Le plus de voies d'une definition. */
    public static final int MAX_TRACKS = 64;

    /** Le plus de points d'une voie : 4096 segments ouverts, comme une voie du monde. */
    public static final int MAX_POINTS = 4097;

    /** Le plus de sections d'une voie : un bit chacune dans les commandes au natif. */
    public static final int MAX_SECTIONS = 32;

    /** Le plus d'aiguillages d'une definition. */
    public static final int MAX_SWITCHES = 32;

    /** Le plus de branches d'un aiguillage. */
    public static final int MAX_BRANCHES = 8;

    /** La vitesse la plus forte d'une section, en m/s. */
    public static final float MAX_SPEED = 100f;

    /** L'effort le plus fort d'une section, par essieu, en newtons. */
    public static final float MAX_FORCE = 1.0e7f;

    /** Le genre d'une section au natif ({@code rail_section_kind}) : la chaîne. */
    public static final int LIFT = 1;

    /** Le frein. */
    public static final int BRAKE = 2;

    /** La gare. */
    public static final int STATION = 3;

    /** Le lanceur. */
    public static final int BOOST = 4;

    /** Les genres, dans l'ordre de leur code (1 à 4). */
    public static final List<String> KINDS = List.of("lift", "brake", "station", "boost");

    /**
     * Une section d'une voie.
     *
     * @param name son nom
     * @param from le rang du point où elle commence
     * @param to le rang du point où elle finit
     * @param kind son genre, de {@link #LIFT} à {@link #BOOST}
     * @param speed la vitesse visée, en m/s
     * @param force l'effort par essieu, en newtons
     * @param command la source qui la commande, ou {@code null} : toujours en marche
     */
    public record Section(String name, int from, int to, int kind, float speed, float force, String command) {}

    /**
     * Une voie.
     *
     * @param name son nom
     * @param points les noms de ses nodes, dans l'ordre de parcours
     * @param closed elle se referme
     * @param sections ses sections
     */
    public record Track(String name, List<String> points, boolean closed, List<Section> sections) {
        public Track {
            points = List.copyOf(points);
            sections = List.copyOf(sections);
        }
    }

    /**
     * Un aiguillage.
     *
     * @param name son nom
     * @param track le rang de sa voie
     * @param far au dernier bout de sa voie ; sinon au premier
     * @param branches les rangs des voies où il mène, dans l'ordre de leur rang de commande
     * @param command la source qui le commande, ou {@code null} : la première branche
     */
    public record Switch(String name, int track, boolean far, List<Integer> branches, String command) {
        public Switch {
            branches = List.copyOf(branches);
        }
    }

    /**
     * La géométrie d'une voie, telle que le natif la reçoit : le corps qui la porte, et ses bouts au repère de ce corps.
     *
     * @param body le rang du corps porteur dans l'assembly
     * @param ends chaque bout : {@code [x, y, z, tx, ty, tz, ux, uy, uz]}, la tangente le −Z du node, le haut son +Y
     */
    public record Geometry(int body, List<float[]> ends) {
        public Geometry {
            ends = List.copyOf(ends);
        }
    }

    /**
     * {@return la géométrie d'une voie, ou {@code null}} si un de ses points manque à l'asset, n'a pas de corps, ou n'est
     * pas sur le corps des autres : une voie ne court pas d'un corps à l'autre.
     *
     * @param track la voie
     * @param names le nom de chaque node de l'asset, à son rang
     * @param bodyOf le rang du corps d'un node, négatif sans corps
     * @param translation la position de repos d'un node au repère de son corps
     * @param rotation sa rotation de repos, {@code (x, y, z, w)}
     */
    public static Geometry geometry(Track track, List<String> names, java.util.function.IntUnaryOperator bodyOf,
            java.util.function.IntFunction<float[]> translation, java.util.function.IntFunction<float[]> rotation) {
        int body = -1;
        List<float[]> ends = new ArrayList<>(track.points().size());
        for (String point : track.points()) {
            int node = names.indexOf(point);
            if (node < 0) {
                return null;
            }
            int carrier = bodyOf.applyAsInt(node);
            if (carrier < 0 || body >= 0 && carrier != body) {
                return null;
            }
            body = carrier;
            float[] t = translation.apply(node);
            float[] q = rotation.apply(node);
            float[] tangent = rotate(q, 0f, 0f, -1f);
            float[] up = rotate(q, 0f, 1f, 0f);
            ends.add(new float[] {t[0], t[1], t[2], tangent[0], tangent[1], tangent[2], up[0], up[1], up[2]});
        }
        return new Geometry(body, ends);
    }

    /** Tourne {@code (x, y, z)} par le quaternion {@code q = (x, y, z, w)}. */
    private static float[] rotate(float[] q, float x, float y, float z) {
        float qx = q[0];
        float qy = q[1];
        float qz = q[2];
        float qw = q[3];
        // v + 2 w (q × v) + 2 q × (q × v)
        float cx = qy * z - qz * y;
        float cy = qz * x - qx * z;
        float cz = qx * y - qy * x;
        float ccx = qy * cz - qz * cy;
        float ccy = qz * cx - qx * cz;
        float ccz = qx * cy - qy * cx;
        return new float[] {x + 2f * (qw * cx + ccx), y + 2f * (qw * cy + ccy), z + 2f * (qw * cz + ccz)};
    }

    /** Aucune voie. */
    public static final ModelRails NONE = new ModelRails(List.of(), List.of());

    private final List<Track> tracks;
    private final List<Switch> switches;

    private ModelRails(List<Track> tracks, List<Switch> switches) {
        this.tracks = List.copyOf(tracks);
        this.switches = List.copyOf(switches);
    }

    /** {@return les voies, dans l'ordre de la definition} */
    public List<Track> tracks() {
        return tracks;
    }

    /** {@return les aiguillages, dans l'ordre de la definition} */
    public List<Switch> switches() {
        return switches;
    }

    /** {@return vrai sans voie} */
    public boolean isEmpty() {
        return tracks.isEmpty();
    }

    /**
     * {@return le rang de la branche qu'une commande choisit} : arrondie, bornée à ses branches.
     *
     * @param value la valeur de la source ; non finie, la première
     * @param branches le nombre de branches
     */
    public static int branch(double value, int branches) {
        if (!Double.isFinite(value)) {
            return 0;
        }
        return (int) Math.max(0, Math.min(branches - 1, Math.round(value)));
    }

    /**
     * {@return une section est-elle en marche pour la valeur de sa commande} : au-dessus de 0,5.
     *
     * @param value la valeur de la source
     */
    public static boolean active(double value) {
        return Double.isFinite(value) && value > 0.5;
    }

    /**
     * Lit les voies d'une definition conforme au schéma.
     *
     * @param root la definition
     * @return ses voies, {@link #NONE} sans
     */
    public static ModelRails of(JsonObject root) {
        if (!(root.get("rail_tracks") instanceof JsonArray declared)) {
            return NONE;
        }
        List<Track> tracks = new ArrayList<>();
        Map<String, Integer> byName = new HashMap<>();
        for (JsonElement element : declared) {
            JsonObject track = element.getAsJsonObject();
            List<String> points = new ArrayList<>();
            for (JsonElement point : track.getAsJsonArray("points")) {
                points.add(point.getAsString());
            }
            List<Section> sections = new ArrayList<>();
            if (track.get("sections") instanceof JsonArray listed) {
                for (JsonElement entry : listed) {
                    JsonObject section = entry.getAsJsonObject();
                    sections.add(new Section(
                            section.get("name").getAsString(),
                            points.indexOf(section.get("from").getAsString()),
                            points.indexOf(section.get("to").getAsString()),
                            KINDS.indexOf(section.get("kind").getAsString()) + 1,
                            section.get("speed").getAsFloat(),
                            section.get("force").getAsFloat(),
                            section.has("command") ? section.get("command").getAsString() : null));
                }
            }
            String name = track.get("name").getAsString();
            byName.put(name, tracks.size());
            tracks.add(new Track(name, points, track.has("closed") && track.get("closed").getAsBoolean(), sections));
        }
        List<Switch> switches = new ArrayList<>();
        if (root.get("rail_switches") instanceof JsonArray listed) {
            for (JsonElement element : listed) {
                JsonObject declaredSwitch = element.getAsJsonObject();
                List<Integer> branches = new ArrayList<>();
                for (JsonElement branch : declaredSwitch.getAsJsonArray("branches")) {
                    branches.add(byName.get(branch.getAsString()));
                }
                switches.add(new Switch(
                        declaredSwitch.get("name").getAsString(),
                        byName.get(declaredSwitch.get("track").getAsString()),
                        "end".equals(declaredSwitch.get("end").getAsString()),
                        branches,
                        declaredSwitch.has("command") ? declaredSwitch.get("command").getAsString() : null));
            }
        }
        return new ModelRails(tracks, switches);
    }

    /**
     * Juge les voies d'une definition dont la structure est déjà conforme au schéma : une section va d'un point de sa
     * voie à un autre ; un aiguillage est au bout d'une voie ouverte, un seul par bout, et ne mène pas à sa propre voie.
     *
     * @param root la definition
     * @param fault reçoit le chemin JSON et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("rail_tracks") instanceof JsonArray declared)) {
            if (root.has("rail_switches")) {
                fault.accept("$.rail_switches", "un aiguillage est au bout d'une voie déclarée par rail_tracks");
            }
            return;
        }
        Map<String, Boolean> closedByName = new HashMap<>();
        for (int i = 0; i < declared.size(); i++) {
            JsonObject track = declared.get(i).getAsJsonObject();
            boolean closed = track.has("closed") && track.get("closed").getAsBoolean();
            closedByName.put(track.get("name").getAsString(), closed);
            List<String> points = new ArrayList<>();
            for (JsonElement point : track.getAsJsonArray("points")) {
                points.add(point.getAsString());
            }
            if (new HashSet<>(points).size() != points.size()) {
                fault.accept("$.rail_tracks[" + i + "].points", "un node ne donne qu'un point d'une voie");
            }
            if (!(track.get("sections") instanceof JsonArray sections)) {
                continue;
            }
            for (int j = 0; j < sections.size(); j++) {
                JsonObject section = sections.get(j).getAsJsonObject();
                String at = "$.rail_tracks[" + i + "].sections[" + j + "]";
                int from = points.indexOf(section.get("from").getAsString());
                int to = points.indexOf(section.get("to").getAsString());
                if (from < 0) {
                    fault.accept(at + ".from", "une section va d'un point de sa voie à un autre");
                } else if (to < 0) {
                    fault.accept(at + ".to", "une section va d'un point de sa voie à un autre");
                } else if (from == to) {
                    fault.accept(at + ".to", "une section va d'un point de sa voie à un autre point");
                }
            }
        }
        if (!(root.get("rail_switches") instanceof JsonArray switches)) {
            return;
        }
        Set<String> ends = new HashSet<>();
        for (int i = 0; i < switches.size(); i++) {
            JsonObject declaredSwitch = switches.get(i).getAsJsonObject();
            String at = "$.rail_switches[" + i + "]";
            String track = declaredSwitch.get("track").getAsString();
            if (Boolean.TRUE.equals(closedByName.get(track))) {
                fault.accept(at + ".track", "une voie fermée n'a pas de bout où poser un aiguillage");
            }
            if (!ends.add(track + '\u0000' + declaredSwitch.get("end").getAsString())) {
                fault.accept(at + ".end", "un seul aiguillage par bout de voie");
            }
            JsonArray branches = declaredSwitch.getAsJsonArray("branches");
            for (int j = 0; j < branches.size(); j++) {
                if (track.equals(branches.get(j).getAsString())) {
                    fault.accept(at + ".branches[" + j + "]", "un aiguillage mène à une autre voie que la sienne");
                }
            }
        }
    }
}
