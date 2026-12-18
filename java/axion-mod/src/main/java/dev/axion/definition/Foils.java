package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.function.BiConsumer;

/**
 * Les surfaces portantes à incidence d'une definition (ADR-214 D4, CAP-17, CAP-96, schéma 18) : {@code aero.surfaces[]}
 * nommées, chacune avec son profil ({@code foil}) et, si elle en a une, sa gouverne ({@code control}). Le profil se
 * déclare par ses paramètres ou par une table ; les paramètres se compilent ici en la même table, que le natif lit seule
 * (ADR-214 Q1). Logique pure, sans Forge.
 *
 * <p>Angles en degrés dans le JSON, en radians au natif. La loi : portance {@code ½·ρ·q²·A·cl(α)} perpendiculaire à
 * l'écoulement, traînée {@code ½·ρ·q²·A·cd(α)} le long de lui, au point de la surface.
 */
public final class Foils {

    /** Surfaces à incidence d'un véhicule, au plus : ce que le bloc d'état et {@code SET_SURFACES} portent. */
    public static final int MAX = 32;

    /** Le plus grand facteur d'instance de portance ou de traînée, {@code surface.<n>.lift} et {@code .drag}. */
    public static final double MAX_SCALE = 4;

    /** Points d'une table, au plus. */
    public static final int MAX_POINTS = 64;

    /** Taille d'un profil au natif avant sa table, en octets ({@code FoilDesc}). */
    static final int FOIL_BYTES = 28;

    /** Taille d'un point de table au natif, en octets. */
    static final int POINT_BYTES = 12;

    /** Taille de l'en-tête des profils dans la section véhicule ({@code DEFN} 11), en octets. */
    static final int HEADER_BYTES = 4;

    /** Ce qui braque une surface : {@code foil_control} du natif. */
    static final int CONTROL_NONE = 0;
    static final int CONTROL_PITCH = 1;
    static final int CONTROL_ROLL = 2;
    static final int CONTROL_YAW = 3;
    static final int CONTROL_COMMANDED = 4;

    /** Le pas de la grille d'incidence où un profil déclaré par paramètres prend la loi d'une plaque, en degrés. */
    static final double PLATE_STEP = 15;

    /** L'écart, au-delà du décrochage, où la portance a rejoint celle d'une plaque, en degrés. */
    static final double STALL_DROP = 2;

    private Foils() {}

    /**
     * Le profil compilé d'une surface et sa gouverne.
     *
     * @param name son nom
     * @param control ce qui la braque, {@code CONTROL_*}
     * @param source la source qui la commande, {@code null} sauf pour {@link #CONTROL_COMMANDED}
     * @param gain le gain signé de sa commande
     * @param rate la vitesse de braquage, en rad/s
     * @param maxDeflection le braquage maximal, en rad
     * @param effectiveness la part du braquage qui décale l'incidence
     * @param stallLow l'incidence de décrochage basse, en rad
     * @param stallHigh l'incidence de décrochage haute, en rad
     * @param table incidence (rad), {@code cl}, {@code cd}, par incidence croissante
     */
    public record Foil(String name, int control, String source, double gain, double rate, double maxDeflection,
            double effectiveness, double stallLow, double stallHigh, List<double[]> table) {

        /** Copie la table. */
        public Foil {
            table = table.stream().map(double[]::clone).toList();
        }

        @Override
        public List<double[]> table() {
            return table.stream().map(double[]::clone).toList();
        }
    }

    /**
     * {@return vrai si la definition déclare ses surfaces à incidence : au schéma 18, toute surface l'est}
     *
     * @param root la definition
     */
    public static boolean declared(JsonObject root) {
        return version(root) >= DefinitionRegistry.SCHEMA_EIGHTEEN && !surfaces(root).isEmpty();
    }

    /**
     * {@return les surfaces à incidence d'une definition, dans son ordre} Vide avant le schéma 18.
     *
     * @param root la definition, déjà jugée
     */
    public static List<Foil> of(JsonObject root) {
        if (version(root) < DefinitionRegistry.SCHEMA_EIGHTEEN) {
            return List.of();
        }
        List<Foil> foils = new ArrayList<>();
        for (JsonObject surface : surfaces(root)) {
            foils.add(compile(surface));
        }
        return List.copyOf(foils);
    }

    /**
     * {@return le nom de chaque surface à incidence, dans l'ordre de la definition}
     *
     * @param root la definition
     */
    public static List<String> names(JsonObject root) {
        if (version(root) < DefinitionRegistry.SCHEMA_EIGHTEEN) {
            return List.of();
        }
        return surfaces(root).stream().map(surface -> surface.get("name").getAsString()).toList();
    }

    /**
     * {@return la source qui commande chaque surface, {@code null} pour celle qui n'en a pas, dans l'ordre de la
     * definition}
     *
     * @param root la definition
     */
    public static List<String> commands(JsonObject root) {
        if (version(root) < DefinitionRegistry.SCHEMA_EIGHTEEN) {
            return List.of();
        }
        List<String> commands = new ArrayList<>();
        for (JsonObject surface : surfaces(root)) {
            JsonObject control = surface.get("control") instanceof JsonObject object ? object : null;
            commands.add(control != null && control.get("source") instanceof JsonPrimitive source
                    ? source.getAsString() : null);
        }
        return java.util.Collections.unmodifiableList(commands);
    }

    /**
     * Juge les surfaces d'une definition au schéma 18 : un profil par surface, par ses paramètres ou par une table, pas
     * les deux ; une table d'incidence strictement croissante dans [−180 ; 180], de traînée positive ou nulle ; une
     * gouverne par une entrée ou par une source, pas les deux, de vitesse et de braquage maximal déclarés.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le motif de chaque refus
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (version(root) < DefinitionRegistry.SCHEMA_EIGHTEEN) {
            return;
        }
        List<JsonObject> surfaces = surfaces(root);
        for (int i = 0; i < surfaces.size(); i++) {
            JsonObject surface = surfaces.get(i);
            String at = "$.aero.surfaces[" + i + "]";
            if (!(surface.get("foil") instanceof JsonObject foil)) {
                fault.accept(at, "une surface du schéma 18 déclare son profil, foil (ADR-214 D4)");
                continue;
            }
            checkFoil(foil, at + ".foil", fault);
            if (surface.get("control") instanceof JsonObject control) {
                checkControl(control, at + ".control", fault);
            }
        }
    }

    private static void checkFoil(JsonObject foil, String at, BiConsumer<String, String> fault) {
        boolean table = foil.has("table");
        boolean parameters = foil.has("cl_alpha") || foil.has("stall_angle") || foil.has("cd0")
                || foil.has("alpha_zero") || foil.has("induced_drag");
        if (table && parameters) {
            fault.accept(at, "un profil se déclare par sa table ou par ses paramètres, pas les deux");
            return;
        }
        if (table) {
            JsonArray points = foil.getAsJsonArray("table");
            double previous = Double.NEGATIVE_INFINITY;
            for (int p = 0; p < points.size(); p++) {
                JsonArray point = points.get(p).getAsJsonArray();
                double alpha = point.get(0).getAsDouble();
                if (alpha < -180 || alpha > 180) {
                    fault.accept(at + ".table[" + p + "]", "une incidence est dans [−180 ; 180] degrés");
                }
                if (alpha <= previous) {
                    fault.accept(at + ".table[" + p + "]", "les incidences d'une table croissent strictement");
                }
                if (point.get(2).getAsDouble() < 0) {
                    fault.accept(at + ".table[" + p + "]", "une traînée est positive ou nulle");
                }
                previous = alpha;
            }
            return;
        }
        for (String key : List.of("cl_alpha", "stall_angle", "cd0")) {
            if (!foil.has(key)) {
                fault.accept(at, "un profil sans table déclare " + key);
            }
        }
        if (foil.has("stall_angle") && foil.has("alpha_zero")
                && Math.abs(foil.get("alpha_zero").getAsDouble()) + foil.get("stall_angle").getAsDouble()
                        + STALL_DROP >= 180 - PLATE_STEP) {
            fault.accept(at, "alpha_zero et stall_angle laissent la plaque hors de la table");
        }
    }

    private static void checkControl(JsonObject control, String at, BiConsumer<String, String> fault) {
        if (control.has("input") == control.has("source")) {
            fault.accept(at, "une gouverne suit une entrée (input) ou une source (source), une seule");
        }
        for (String key : List.of("rate", "max_deflection")) {
            if (!control.has(key)) {
                fault.accept(at, "une gouverne déclare " + key);
            }
        }
    }

    /** {@return le profil compilé d'une surface jugée} */
    static Foil compile(JsonObject surface) {
        String name = surface.get("name").getAsString();
        JsonObject foil = surface.getAsJsonObject("foil");
        List<double[]> table = new ArrayList<>();
        double stallLow;
        double stallHigh;
        if (foil.has("table")) {
            for (JsonElement element : foil.getAsJsonArray("table")) {
                JsonArray point = element.getAsJsonArray();
                table.add(new double[] {Math.toRadians(point.get(0).getAsDouble()), point.get(1).getAsDouble(),
                        point.get(2).getAsDouble()});
            }
            // Le décrochage d'une table : les incidences de son plus petit et de son plus grand cl.
            int low = 0;
            int high = 0;
            for (int i = 1; i < table.size(); i++) {
                if (table.get(i)[1] < table.get(low)[1]) {
                    low = i;
                }
                if (table.get(i)[1] > table.get(high)[1]) {
                    high = i;
                }
            }
            stallLow = Math.min(table.get(low)[0], table.get(high)[0]);
            stallHigh = Math.max(table.get(low)[0], table.get(high)[0]);
        } else {
            double clAlpha = foil.get("cl_alpha").getAsDouble();
            double alphaZero = number(foil, "alpha_zero", 0);
            double stall = foil.get("stall_angle").getAsDouble();
            double cd0 = foil.get("cd0").getAsDouble();
            double induced = number(foil, "induced_drag", 0);
            table = parameterTable(clAlpha, alphaZero, stall, cd0, induced);
            stallLow = Math.toRadians(alphaZero - stall);
            stallHigh = Math.toRadians(alphaZero + stall);
        }
        JsonObject control = surface.get("control") instanceof JsonObject object ? object : null;
        int kind = CONTROL_NONE;
        String source = null;
        if (control != null) {
            if (control.get("source") instanceof JsonPrimitive text) {
                kind = CONTROL_COMMANDED;
                source = text.getAsString();
            } else {
                kind = switch (control.get("input").getAsString()) {
                    case "pitch" -> CONTROL_PITCH;
                    case "roll" -> CONTROL_ROLL;
                    default -> CONTROL_YAW;
                };
            }
        }
        return new Foil(name, kind, source, control == null ? 0 : number(control, "gain", 1),
                control == null ? 0 : Math.toRadians(control.get("rate").getAsDouble()),
                control == null ? 0 : Math.toRadians(control.get("max_deflection").getAsDouble()),
                number(control, "effectiveness", 1), stallLow, stallHigh, table);
    }

    /**
     * La table d'un profil déclaré par ses paramètres : {@code cl = cl_alpha·(α − α₀)}, {@code cd = cd0 + k·cl²} de
     * {@code α₀ − stall} à {@code α₀ + stall} ; au-delà de {@code STALL_DROP} degrés de plus, la loi d'une plaque plane,
     * {@code cl = sin 2α}, {@code cd = cd0 + 2·sin²α}, sur une grille de {@code PLATE_STEP} degrés jusqu'à ±180. Entre
     * les deux, l'interpolation du natif fait la chute du décrochage. Calculée par {@link StrictMath} : la même table
     * sur toute plateforme, au serveur et au client qui prédit.
     */
    static List<double[]> parameterTable(double clAlpha, double alphaZero, double stall, double cd0, double induced) {
        TreeSet<Double> angles = new TreeSet<>();
        double low = alphaZero - stall;
        double high = alphaZero + stall;
        for (double a = -180; a <= 180; a += PLATE_STEP) {
            if (a < low - STALL_DROP || a > high + STALL_DROP) {
                angles.add(a);
            }
        }
        angles.add(low - STALL_DROP);
        angles.add(low);
        angles.add(alphaZero);
        angles.add(high);
        angles.add(high + STALL_DROP);
        List<double[]> table = new ArrayList<>();
        for (double degrees : angles) {
            double alpha = StrictMath.toRadians(degrees);
            double cl;
            double cd;
            if (degrees >= low && degrees <= high) {
                cl = clAlpha * StrictMath.toRadians(degrees - alphaZero);
                cd = cd0 + induced * cl * cl;
            } else {
                double sin = StrictMath.sin(alpha);
                cl = StrictMath.sin(2 * alpha);
                cd = cd0 + 2 * sin * sin;
            }
            table.add(new double[] {alpha, cl, cd});
        }
        return table;
    }

    /** {@return la taille des profils dans la section véhicule ({@code DEFN} 11)} */
    static int size(JsonObject root) {
        int size = HEADER_BYTES;
        for (Foil foil : of(root)) {
            size += FOIL_BYTES + foil.table().size() * POINT_BYTES;
        }
        return size;
    }

    /**
     * Écrit les profils à la fin de la section véhicule ({@code DEFN} 11) : leur nombre ({@code u16}, 0 avant le schéma
     * 18, sinon celui des surfaces), deux octets à zéro, puis chaque {@code FoilDesc} du natif et sa table.
     */
    static void write(JsonObject root, ByteBuffer out) {
        List<Foil> foils = of(root);
        out.putShort((short) foils.size());
        out.putShort((short) 0);
        for (Foil foil : foils) {
            out.put((byte) foil.control());
            out.put((byte) foil.table().size());
            out.putShort((short) 0);
            out.putFloat((float) foil.gain());
            out.putFloat((float) foil.rate());
            out.putFloat((float) foil.maxDeflection());
            out.putFloat((float) foil.effectiveness());
            out.putFloat((float) foil.stallLow());
            out.putFloat((float) foil.stallHigh());
            for (double[] point : foil.table()) {
                // L'incidence bornée à ±π en f32 : π arrondi en f32 dépasse π, que le natif refuserait.
                out.putFloat(clampAngle(point[0]));
                out.putFloat((float) point[1]);
                out.putFloat((float) point[2]);
            }
        }
    }

    /** {@return un angle en radians, en f32, dans [−π ; π] au sens du f32} */
    static float clampAngle(double radians) {
        float value = (float) radians;
        float pi = (float) Math.PI;
        // (float) π vaut 3.1415927, au-dessus de π ; le natif compare au même f32, donc ±(float) π passe.
        return Math.max(-pi, Math.min(pi, value));
    }

    private static List<JsonObject> surfaces(JsonObject root) {
        if (!(root.get("aero") instanceof JsonObject aero) || !(aero.get("surfaces") instanceof JsonArray list)) {
            return List.of();
        }
        List<JsonObject> surfaces = new ArrayList<>();
        for (JsonElement element : list) {
            if (element instanceof JsonObject surface) {
                surfaces.add(surface);
            }
        }
        return surfaces;
    }

    private static int version(JsonObject root) {
        return root.get("schema") instanceof JsonPrimitive schema && schema.isNumber() ? schema.getAsInt() : 1;
    }

    private static double number(JsonObject object, String key, double fallback) {
        return object != null && object.get(key) instanceof JsonPrimitive value && value.isNumber()
                ? value.getAsDouble() : fallback;
    }
}
