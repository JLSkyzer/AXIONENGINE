package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Les chenilles d'un véhicule (CAP-61, ADR-217 D1, D4, tranche 3) : {@code vehicle.tracks} au schéma 17, et leur section
 * de {@code DEFN}, la disposition d'{@code ax_model::dm::tracks}. Logique pure, sans Forge.
 *
 * <pre>
 * en-tête  16 o : chenilles u16 ; mode u8 (0 differential, 1 clutch_brake) ; pivot u8 ; max_torque f32 ;
 *                 pivot_speed f32 ; 4 o à 0
 * chenille 68 o : barbotin (référence u32, rayon f32) ; tendeur (référence u32, rayon f32) ; inertie f32 ;
 *                 galets u16 ; échantillons entre deux galets u8 ; drapeaux u8 (1 : motrice) ; pneu 11 f32
 * galet    36 o : référence u32 ; rayon f32 ; suspension 7 f32
 * </pre>
 */
public final class Tracks {

    /** Chenilles d'un véhicule, au plus. */
    public static final int MAX = 8;

    /** Galets d'une chenille, au plus. */
    public static final int MAX_ROAD_WHEELS = 16;

    /** Rouleaux de retour d'une chenille, au plus (ADR-217 D6, schéma 18). */
    public static final int MAX_RETURN_ROLLERS = 8;

    /** La course du tendeur, au plus, en blocs (ADR-217 D6.2, schéma 18). */
    public static final double MAX_IDLER_TRAVEL = 2.0;

    /** Le pas des maillons, au plus, en blocs. */
    public static final double MAX_LINK_PITCH = 4.0;

    /** Les distances de dessin des maillons et de la bande qui défile, au plus, en blocs. */
    public static final double MAX_LOD_DISTANCE = 1024.0;

    /** Les maillons d'une chenille, au plus : au-delà, le pas est trop fin pour la longueur de la bande. */
    public static final int MAX_LINKS = 512;

    /** Échantillons entre deux galets, au plus ; 1 par défaut. */
    public static final int MAX_SAMPLES_PER_GAP = 4;

    /** Couple de direction et inertie, au plus : la borne d'un couple de frein. */
    static final double MAX_TORQUE = 1.0e6;

    /** Taille de l'en-tête de la section, en octets. */
    static final int HEADER_BYTES = 16;

    /** Taille d'une chenille sans ses galets, en octets. */
    static final int TRACK_BYTES = 68;

    /** Taille d'un galet, en octets. */
    static final int ROAD_WHEEL_BYTES = 36;

    private Tracks() {}

    /** {@return le bloc {@code vehicle.tracks} d'une definition, {@code null} sans} */
    static JsonObject block(JsonObject root) {
        return root.get("vehicle") instanceof JsonObject vehicle && vehicle.get("tracks") instanceof JsonObject tracks
                ? tracks
                : null;
    }

    /**
     * {@return vrai si la definition déclare des chenilles}
     *
     * @param root la definition
     */
    public static boolean declared(JsonObject root) {
        return block(root) != null;
    }

    /** {@return les chenilles, dans leur ordre} */
    static List<JsonObject> list(JsonObject root) {
        List<JsonObject> found = new ArrayList<>();
        if (block(root) != null && block(root).get("list") instanceof JsonArray list) {
            for (JsonElement element : list) {
                if (element instanceof JsonObject track) {
                    found.add(track);
                }
            }
        }
        return found;
    }

    /**
     * {@return les noms des chenilles, dans leur ordre}
     *
     * @param root la definition
     */
    public static List<String> names(JsonObject root) {
        return list(root).stream().map(track -> track.get("name").getAsString()).toList();
    }

    /**
     * {@return les pistes procédurales que la déclaration des chenilles fait naître (ADR-217 D6)} : le barbotin, le
     * tendeur et chaque galet tournent d'un angle {@code chemin de la bande / rayon} autour de l'axe X de leur node (celui
     * d'une roue, {@code scale} -1 pour qu'une marche avant fasse rouler vers l'avant), et chaque galet monte avec sa
     * compression, de son débattement, le long de l'axe Y. Une piste que la definition déclare déjà sur le même node et le
     * même canal prime : le contenu qui veut un autre axe ou un autre sens l'écrit, et rien n'est doublé.
     *
     * @param root la definition
     * @param declared les pistes {@code procedural} de la definition, dans l'ordre
     */
    public static List<JsonObject> implicitPistes(JsonObject root, List<JsonObject> declared) {
        List<JsonObject> pistes = new java.util.ArrayList<>();
        java.util.Set<String> taken = new java.util.HashSet<>();
        for (JsonObject piste : declared) {
            String node = text(piste, "node");
            if (node != null) {
                taken.add(node + "/" + text(piste, "channel"));
            }
        }
        for (JsonObject track : list(root)) {
            String name = text(track, "name");
            if (name == null) {
                continue;
            }
            String travel = "track." + name + ".travel";
            for (String roller : List.of("sprocket", "idler")) {
                if (track.get(roller) instanceof JsonObject declaredRoller) {
                    spin(pistes, taken, travel, text(declaredRoller, "node"), number(declaredRoller, "radius", 0f));
                }
            }
            // Les rouleaux de retour tournent avec la bande, comme le barbotin.
            if (track.get("return_rollers") instanceof JsonArray rollers) {
                for (JsonElement entry : rollers) {
                    if (entry instanceof JsonObject roller) {
                        spin(pistes, taken, travel, text(roller, "node"), number(roller, "radius", 0f));
                    }
                }
            }
            // La texture de la bande défile de son chemin : `repeat` mètres de bande font un tour de texture, et la
            // période garde le décalage exact après des heures de route.
            if (track.get("band") instanceof JsonObject band && text(band, "node") != null) {
                String channel = "u".equals(text(band, "axis")) ? "texture_u" : "texture_v";
                float repeat = number(band, "repeat", 0f);
                if (repeat > 0f && taken.add(text(band, "node") + "/" + channel)) {
                    JsonObject scroll = new JsonObject();
                    scroll.addProperty("node", text(band, "node"));
                    scroll.addProperty("channel", channel);
                    scroll.addProperty("source", travel);
                    scroll.addProperty("period", repeat);
                    boolean reverse = band.get("reverse") instanceof JsonPrimitive r && r.getAsBoolean();
                    scroll.addProperty("scale", (reverse ? -1.0 : 1.0) / repeat);
                    pistes.add(scroll);
                }
            }
            // Les maillons : leur phase, le chemin de la bande modulo le pas, que le rendu lit en translation du node du
            // maillon (ADR-217 D6.2). Le même chemin que la texture : le serveur le répète aux autres clients.
            if (track.get("band") instanceof JsonObject band && text(band, "link") != null
                    && number(band, "pitch", 0f) > 0f && taken.add(text(band, "link") + "/translation")) {
                JsonObject phase = new JsonObject();
                phase.addProperty("node", text(band, "link"));
                phase.addProperty("channel", "translation");
                phase.addProperty("axis", "z");
                phase.addProperty("source", travel);
                phase.addProperty("period", number(band, "pitch", 0f));
                phase.addProperty("scale", 1.0);
                pistes.add(phase);
            }
            if (track.get("road_wheels") instanceof JsonArray wheels) {
                for (JsonElement entry : wheels) {
                    if (!(entry instanceof JsonObject wheel) || text(wheel, "node") == null) {
                        continue;
                    }
                    String node = text(wheel, "node");
                    spin(pistes, taken, travel, node, number(wheel, "radius", 0f));
                    if (taken.add(node + "/translation")) {
                        JsonObject rise = new JsonObject();
                        rise.addProperty("node", node);
                        rise.addProperty("channel", "translation");
                        rise.addProperty("axis", "y");
                        rise.addProperty("source", "road_wheel." + node + ".compression");
                        JsonObject suspension = wheel.get("suspension") instanceof JsonObject s ? s : null;
                        rise.addProperty("scale", number(suspension, "max_travel", 0.25f));
                        pistes.add(rise);
                    }
                }
            }
        }
        return pistes;
    }

    private static void spin(List<JsonObject> pistes, java.util.Set<String> taken, String travel, String node,
            float radius) {
        if (node == null || !(radius > 0f) || !taken.add(node + "/rotation")) {
            return;
        }
        JsonObject turn = new JsonObject();
        turn.addProperty("node", node);
        turn.addProperty("channel", "rotation");
        turn.addProperty("axis", "x");
        turn.addProperty("source", travel);
        // Le chemin revient à zéro à chaque tour : l'angle reste exact après des heures de route.
        turn.addProperty("period", 2.0 * Math.PI * radius);
        turn.addProperty("scale", -1.0 / radius);
        pistes.add(turn);
    }

    /** {@return vrai si une chenille au moins reçoit le couple du groupe motopropulseur} */
    static boolean driven(JsonObject root) {
        return list(root).stream().anyMatch(Tracks::drivenTrack);
    }

    private static boolean drivenTrack(JsonObject track) {
        return !(track.get("driven") instanceof JsonPrimitive driven) || driven.getAsBoolean();
    }

    /**
     * Juge ce que la forme ne dit pas (ADR-217 D1) : des chenilles demandent {@code kind} « vehicle ».
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (block(root) == null) {
            return;
        }
        if (!(root.get("kind") instanceof JsonPrimitive kind) || !"vehicle".equals(kind.getAsString())) {
            fault.accept("$.vehicle.tracks", "des chenilles n'existent que sur une definition de kind « vehicle »");
        }
        List<JsonObject> tracks = list(root);
        for (int i = 0; i < tracks.size(); i++) {
            for (String roller : List.of("sprocket", "idler", "road_wheels")) {
                if (tracks.get(i).get(roller) == null) {
                    fault.accept("$.vehicle.tracks.list[" + i + "]." + roller, "champ obligatoire d'une chenille");
                }
            }
            checkLinks(tracks.get(i), "$.vehicle.tracks.list[" + i + "].band", fault);
        }
    }

    /**
     * Juge les maillons d'une bande (ADR-217 D6.2) : {@code link} et {@code pitch} vont ensemble, le maillon n'est pas
     * le node de la bande, et la bande qui défile ne laisse pas la place à la bande fixe avant les maillons.
     */
    private static void checkLinks(JsonObject track, String path, BiConsumer<String, String> fault) {
        if (!(track.get("band") instanceof JsonObject band)) {
            return;
        }
        boolean link = text(band, "link") != null;
        boolean pitch = band.get("pitch") instanceof JsonPrimitive;
        if (link != pitch) {
            fault.accept(path + (link ? ".pitch" : ".link"),
                    "`link` et `pitch` vont ensemble : le maillon se pose tous les `pitch` blocs de la bande");
        }
        if (link && text(band, "link").equals(text(band, "node"))) {
            fault.accept(path + ".link", "le maillon n'est pas le node de la bande, qui le remplace de loin");
        }
        float near = number(band, "link_distance", 0f);
        float far = number(band, "scroll_distance", 0f);
        if ((band.get("link_distance") instanceof JsonPrimitive || band.get("scroll_distance") instanceof JsonPrimitive)
                && !link) {
            fault.accept(path + (band.get("link_distance") instanceof JsonPrimitive ? ".link_distance"
                    : ".scroll_distance"), "les distances de dessin ne servent qu'avec des maillons (`link`, `pitch`)");
        }
        if (near > 0f && far > 0f && near >= far) {
            fault.accept(path + ".scroll_distance",
                    "la bande qui défile prend la suite des maillons : `scroll_distance` dépasse `link_distance`");
        }
    }

    /**
     * {@return la taille de la section, en octets}
     *
     * @param root la definition, qui déclare des chenilles
     */
    static int size(JsonObject root) {
        int size = HEADER_BYTES;
        for (JsonObject track : list(root)) {
            size += TRACK_BYTES + ROAD_WHEEL_BYTES * track.getAsJsonArray("road_wheels").size();
        }
        return size;
    }

    /**
     * Écrit la section.
     *
     * @param root la definition, qui déclare des chenilles
     * @param tires les pneus nommés
     * @param references le rang de chaque référence à l'asset, par chemin JSON
     * @param out le tampon, little-endian, à la position de la section
     */
    static void write(JsonObject root, TireProfiles tires, Map<String, Integer> references, ByteBuffer out) {
        JsonObject block = block(root);
        JsonObject steering = block.get("steering") instanceof JsonObject declared ? declared : new JsonObject();
        List<JsonObject> tracks = list(root);
        out.putShort((short) tracks.size());
        out.put((byte) ("clutch_brake".equals(text(steering, "mode")) ? 1 : 0));
        out.put((byte) (steering.get("pivot") instanceof JsonPrimitive pivot && pivot.getAsBoolean() ? 1 : 0));
        out.putFloat(number(steering, "max_torque", 0f));
        out.putFloat(number(steering, "pivot_speed", 1f));
        out.putInt(0);
        for (int i = 0; i < tracks.size(); i++) {
            JsonObject track = tracks.get(i);
            String path = "$.vehicle.tracks.list[" + i + "]";
            JsonArray wheels = track.getAsJsonArray("road_wheels");
            out.putInt(references.get(path + ".sprocket.node"));
            out.putFloat(number(track.getAsJsonObject("sprocket"), "radius", 0f));
            out.putInt(references.get(path + ".idler.node"));
            out.putFloat(number(track.getAsJsonObject("idler"), "radius", 0f));
            out.putFloat(number(track, "inertia", 0f));
            out.putShort((short) wheels.size());
            out.put((byte) number(track, "samples_per_gap", 1f));
            out.put((byte) (drivenTrack(track) ? 1 : 0));
            TireProfiles.Tire tire = tires.resolve(text(track, "tire"));
            out.putFloat(tire.muLong()).putFloat(tire.muLat());
            for (TireProfiles.Curve curve : List.of(tire.longitudinal(), tire.lateral())) {
                out.putFloat(curve.peakSlip()).putFloat(curve.peakValue()).putFloat(curve.tailSlip())
                        .putFloat(curve.tailValue());
            }
            out.putFloat(tire.wetGrip());
            for (int w = 0; w < wheels.size(); w++) {
                JsonObject wheel = wheels.get(w).getAsJsonObject();
                JsonObject suspension = wheel.get("suspension") instanceof JsonObject declared ? declared : null;
                out.putInt(references.get(path + ".road_wheels[" + w + "].node"));
                out.putFloat(number(wheel, "radius", 0f));
                out.putFloat(number(suspension, "rest_length", 0.35f));
                out.putFloat(number(suspension, "max_travel", 0.25f));
                out.putFloat(number(suspension, "stiffness", 30f));
                out.putFloat(number(suspension, "damping_compression", 2.3f));
                out.putFloat(number(suspension, "damping_rebound", 2.8f));
                out.putFloat(number(suspension, "max_force", 60_000f));
                out.putFloat(number(suspension, "anti_roll", 0f));
            }
        }
    }

    private static String text(JsonObject object, String key) {
        return object != null && object.get(key) instanceof JsonPrimitive primitive ? primitive.getAsString() : null;
    }

    private static float number(JsonObject object, String key, float fallback) {
        return object != null && object.get(key) instanceof JsonPrimitive primitive && primitive.isNumber()
                ? primitive.getAsFloat()
                : fallback;
    }
}
