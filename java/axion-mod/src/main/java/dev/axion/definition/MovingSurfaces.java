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
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;

/**
 * Les surfaces mobiles d'une definition (CAP-78, ADR-216 D5) : un tapis, un convoyeur, un escalator. Chacune sur un
 * node, de vitesse {@code velocity} (blocs par seconde, au repère du node) pour une commande de 1, sur les faces dont la
 * normale est à moins de {@code max_angle} du +Y du node ; sa commande, dans [−1 ; 1], lue à une source, 1 sans elle.
 * Logique pure, sans Forge : le serveur et le client qui prédit calculent la même commande.
 */
public final class MovingSurfaces {

    /** Surfaces d'une definition, au plus (ADR-216 D5). */
    public static final int MAX = 16;

    /**
     * La plus grande vitesse d'une surface pour une commande de 1, en blocs par seconde (ADR-216, précision de la
     * tranche 3) ; le miroir de {@code ax_model::dm::surfaces::MAX_SURFACE_SPEED}.
     */
    public static final double MAX_SPEED = 40.0;

    /** Octets de l'en-tête de la section du {@code DEFN} 11. */
    static final int HEADER_BYTES = 4;

    /** Octets d'une surface dans la section du {@code DEFN} 11. */
    static final int SURFACE_BYTES = 24;

    /** Le drapeau de la surface qui dit {@code ground_contact: false} (ADR-217 D5), au dernier mot de la surface. */
    static final int FLAG_GROUND_FREE = 1;

    private MovingSurfaces() {}

    /**
     * Une surface déclarée.
     *
     * @param name son nom
     * @param node le node dont elle entraîne les colliders
     * @param velocity sa vitesse pour une commande de 1, {@code x, y, z}, au repère du node
     * @param maxAngle l'angle maximal des faces qui entraînent, en radians
     * @param command la source de sa commande, ou {@code null} : commande 1
     * @param groundFree vrai si ses colliders ne tiennent pas le corps au sol, le sol étant tenu par les échantillons
     *     d'une chenille ({@code ground_contact: false}, ADR-217 D5)
     */
    public record Surface(String name, String node, float[] velocity, double maxAngle, JointMotors.Link command,
            boolean groundFree) {

        /** Copie le tableau. */
        public Surface {
            velocity = velocity.clone();
        }

        /** Une surface dont les colliders tiennent le sol, comme avant ADR-217. */
        public Surface(String name, String node, float[] velocity, double maxAngle, JointMotors.Link command) {
            this(name, node, velocity, maxAngle, command, false);
        }

        @Override
        public float[] velocity() {
            return velocity.clone();
        }

        /** {@return la norme de sa vitesse pour une commande de 1, en blocs par seconde} */
        public double speed() {
            return Math.sqrt((double) velocity[0] * velocity[0] + (double) velocity[1] * velocity[1]
                    + (double) velocity[2] * velocity[2]);
        }
    }

    /**
     * {@return vrai si la definition déclare des surfaces mobiles}
     *
     * @param root la definition
     */
    public static boolean declared(JsonObject root) {
        return root.get("moving_surfaces") instanceof JsonArray list && !list.isEmpty();
    }

    /**
     * {@return les surfaces d'une definition, dans son ordre} Vide sans {@code moving_surfaces}.
     *
     * @param root la definition, déjà jugée
     */
    public static List<Surface> of(JsonObject root) {
        if (!(root.get("moving_surfaces") instanceof JsonArray declared)) {
            return List.of();
        }
        List<Surface> surfaces = new ArrayList<>();
        for (JsonElement element : declared) {
            if (!(element instanceof JsonObject surface)) {
                continue;
            }
            float[] velocity = new float[3];
            JsonArray values = surface.getAsJsonArray("velocity");
            for (int i = 0; i < 3 && i < values.size(); i++) {
                velocity[i] = values.get(i).getAsFloat();
            }
            surfaces.add(new Surface(surface.get("name").getAsString(), surface.get("node").getAsString(), velocity,
                    surface.get("max_angle").getAsDouble(), link(surface.get("command")),
                    surface.get("ground_contact") instanceof JsonPrimitive ground && !ground.getAsBoolean()));
        }
        return List.copyOf(surfaces);
    }

    /**
     * {@return les noms des surfaces d'une definition, dans son ordre}
     *
     * @param root la definition
     */
    public static List<String> names(JsonObject root) {
        List<String> names = new ArrayList<>();
        if (root.get("moving_surfaces") instanceof JsonArray declared) {
            for (JsonElement element : declared) {
                if (element instanceof JsonObject surface && surface.get("name") instanceof JsonPrimitive name) {
                    names.add(name.getAsString());
                }
            }
        }
        return List.copyOf(names);
    }

    private static JointMotors.Link link(JsonElement element) {
        if (!(element instanceof JsonObject link)) {
            return null;
        }
        return new JointMotors.Link(link.get("source").getAsString(),
                link.get("scale") instanceof JsonPrimitive scale ? scale.getAsDouble() : 1.0,
                link.get("offset") instanceof JsonPrimitive offset ? offset.getAsDouble() : 0.0);
    }

    /**
     * Juge ce que la forme ne dit pas (ADR-216 D5, D6) : une vitesse finie, de norme au plus {@link #MAX_SPEED} ; une
     * variable lue comme commande est répliquée, et par siège, nommée avec son siège — le client qui prédit doit poser la
     * même vitesse.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("moving_surfaces") instanceof JsonArray declared)) {
            return;
        }
        Variables variables = Variables.of(root);
        List<String> seats = Variables.seatNames(root);
        for (int i = 0; i < declared.size(); i++) {
            if (!(declared.get(i) instanceof JsonObject surface)) {
                continue;
            }
            String path = "$.moving_surfaces[" + i + "]";
            // ADR-217 D5 : retirer le contact du sol de ces colliders ne tient que si des chenilles le tiennent à leur place.
            if (surface.get("ground_contact") instanceof JsonPrimitive ground && !ground.getAsBoolean()
                    && !(root.get("vehicle") instanceof JsonObject vehicle && vehicle.get("tracks") != null)) {
                fault.accept(path + ".ground_contact", "ground_contact: false sans chenilles (vehicle.tracks) : rien ne"
                        + " tiendrait la machine au sol");
            }
            if (surface.get("velocity") instanceof JsonArray velocity) {
                double sum = 0.0;
                for (JsonElement value : velocity) {
                    sum += value.getAsDouble() * value.getAsDouble();
                }
                if (!(Math.sqrt(sum) <= MAX_SPEED)) {
                    fault.accept(path + ".velocity", "vitesse d'une surface mobile au-delà de " + MAX_SPEED
                            + " blocs/s pour une commande de 1");
                }
            }
            if (surface.get("command") instanceof JsonObject command
                    && command.get("source") instanceof JsonPrimitive primitive
                    && primitive.getAsString().startsWith("var.")) {
                String source = primitive.getAsString();
                Variables.Reading reading = variables.resolve(source.substring("var.".length()), seats);
                if (reading == null) {
                    continue;
                }
                Variables.Variable variable = variables.get(reading.variable());
                String at = path + ".command.source";
                if (variable.replicate() == Variables.Replicate.NONE) {
                    fault.accept(at, "variable « " + variable.name() + " » non répliquée (replicate: none) : un client"
                            + " ne poserait pas la même vitesse de surface");
                } else if (variable.perSeat() && reading.seat() == Variables.Reading.READER) {
                    fault.accept(at, "variable par siège « " + variable.name() + " » : nommer son siège, var."
                            + variable.name() + ".<siège>");
                }
            }
        }
    }

    /**
     * {@return la commande d'une surface, dans [−1 ; 1]} Sans source, 1 : la surface tourne dès sa création. Une valeur
     * illisible ou non finie est ignorée et sa source rapportée : la commande garde {@code previous}.
     *
     * @param surface la surface
     * @param previous sa commande précédente
     * @param sources lit une source par son nom
     * @param ignored reçoit le nom de chaque source ignorée
     */
    public static float command(Surface surface, float previous, ToDoubleFunction<String> sources,
            Consumer<String> ignored) {
        if (surface.command() == null) {
            return 1f;
        }
        double value;
        try {
            value = sources.applyAsDouble(surface.command().source()) * surface.command().scale()
                    + surface.command().offset();
        } catch (IllegalArgumentException | IllegalStateException unreadable) {
            value = Double.NaN;
        }
        if (!Double.isFinite(value)) {
            ignored.accept(surface.command().source());
            return previous;
        }
        return (float) Math.max(-1.0, Math.min(1.0, value));
    }

    /**
     * {@return la commande de chaque surface d'une assembly à cet instant, dans l'ordre de {@code surfaces}}
     *
     * @param surfaces ses surfaces
     * @param previous leurs commandes précédentes, ou {@code null} : chacune part de 0
     * @param sources construit le lecteur des sources, à la première lecture
     * @param ignored reçoit le nom de chaque source ignorée
     */
    public static float[] commands(List<Surface> surfaces, float[] previous,
            java.util.function.Supplier<ToDoubleFunction<String>> sources, Consumer<String> ignored) {
        float[] commands = new float[surfaces.size()];
        ToDoubleFunction<String> read = null;
        for (int i = 0; i < commands.length; i++) {
            Surface surface = surfaces.get(i);
            float before = previous != null && previous.length == commands.length ? previous[i] : 0f;
            if (surface.command() != null && read == null) {
                read = sources.get();
            }
            commands[i] = command(surface, before, read, ignored);
        }
        return commands;
    }

    /**
     * {@return la vitesse commandée d'une surface, en blocs par seconde, signée par sa commande} Ce que lit la source
     * {@code surface.<nom>.speed}.
     *
     * @param surface la surface
     * @param command sa commande
     */
    public static double speed(Surface surface, float command) {
        return surface.speed() * command;
    }

    /** {@return la taille de la section du {@code DEFN}, 0 sans surface} */
    static int size(JsonObject root) {
        int count = names(root).size();
        return count == 0 ? 0 : HEADER_BYTES + count * SURFACE_BYTES;
    }

    /**
     * Écrit la section des surfaces du {@code DEFN} 11 : leur nombre, puis pour chacune la référence de son node, sa
     * vitesse et l'angle de ses faces.
     *
     * @param root la definition
     * @param references le rang de chaque référence à l'asset, par chemin JSON
     * @param out le {@code DEFN} en cours
     */
    static void write(JsonObject root, Map<String, Integer> references, ByteBuffer out) {
        List<Surface> surfaces = of(root);
        out.putShort((short) surfaces.size());
        out.putShort((short) 0);
        for (int i = 0; i < surfaces.size(); i++) {
            Surface surface = surfaces.get(i);
            Integer reference = references.get("$.moving_surfaces[" + i + "].node");
            if (reference == null) {
                throw new IllegalStateException("$.moving_surfaces[" + i + "].node sans référence à l'asset");
            }
            out.putInt(reference);
            for (float value : surface.velocity()) {
                out.putFloat(value);
            }
            out.putFloat((float) surface.maxAngle());
            out.putInt(surface.groundFree() ? FLAG_GROUND_FREE : 0);
        }
    }
}
