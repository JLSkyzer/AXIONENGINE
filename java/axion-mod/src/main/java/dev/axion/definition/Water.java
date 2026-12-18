package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.assembly.Parameters;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.ToDoubleFunction;

/**
 * Le bloc {@code water} d'une definition (CAP-18, ADR-213 D2) : ses flotteurs, des boîtes posées chacune à un node, qui
 * prennent la place des octants du corps de ce node dans l'eau ; sa traînée dans l'eau, une surface {@code Cd·A} par axe
 * du corps ; son amortissement linéaire. Logique pure, sans Forge.
 */
public final class Water {

    /** Flotteurs d'une definition, au plus ({@code MAX_FLOAT_ENTRIES} du natif). */
    public static final int MAX_FLOATS = 64;

    /** Le plus grand volume d'un flotteur, en m³ ({@code MAX_FLOAT_VOLUME} du natif). */
    public static final double MAX_FLOAT_VOLUME = 1.0e6;

    /** La plus grande surface {@code Cd·A} sur un axe, en m² ({@code MAX_WATER_DRAG} du natif). */
    public static final double MAX_DRAG = 1.0e4;

    /** Le plus grand amortissement linéaire, en s⁻¹ ({@code MAX_WATER_DAMPING} du natif). */
    public static final double MAX_DAMPING = 100.0;

    /** Drapeau de {@code SET_WATER} : la traînée est déclarée. */
    public static final int FLAG_DRAG = 1;

    /** Drapeau de {@code SET_WATER} : l'amortissement est déclaré. */
    public static final int FLAG_DAMPING = 2;

    private static final String[] DRAG_AXES = {"side", "vertical", "forward"};

    private static final String[] DRAG_PARAMETERS =
            {Parameters.WATER_DRAG_SIDE, Parameters.WATER_DRAG_VERTICAL, Parameters.WATER_DRAG_FORWARD};

    private Water() {}

    /**
     * Un flotteur déclaré.
     *
     * @param node le node qui le porte
     * @param size ses côtés, {@code x, y, z}, en blocs, dans le repère du node
     * @param volume son volume, en m³ : celui que la definition déclare, sinon celui de sa boîte
     */
    public record Floater(String node, float[] size, float volume) {

        /** Copie le tableau. */
        public Floater {
            size = size.clone();
        }

        @Override
        public float[] size() {
            return size.clone();
        }
    }

    /**
     * L'air qu'un occupant d'un siège étanche gagne à chaque tick (ADR-213 D8), en plus du tick de Minecraft qui lui en
     * retire un sous l'eau : il se recharge comme hors de l'eau, de quatre par tick.
     */
    public static final int SEALED_AIR_PER_TICK = 5;

    /**
     * {@return pour chaque siège, dans l'ordre de {@code seats}, vrai s'il est étanche ({@code sealed}, ADR-213 D8)}
     *
     * @param root la definition
     */
    public static boolean[] sealedSeats(JsonObject root) {
        if (!(root.get("seats") instanceof JsonArray seats)) {
            return new boolean[0];
        }
        boolean[] sealed = new boolean[seats.size()];
        for (int rank = 0; rank < sealed.length; rank++) {
            sealed[rank] = seats.get(rank) instanceof JsonObject seat && seat.get("sealed") instanceof JsonPrimitive flag
                    && flag.isBoolean() && flag.getAsBoolean();
        }
        return sealed;
    }

    /**
     * {@return l'air d'un occupant de siège étanche après ce tick, posé avant que Minecraft ne lui en retire un sous l'eau}
     * Au plus son maximum : il ne se noie jamais, et se recharge.
     *
     * @param air son air
     * @param max son air maximal
     */
    public static int sealedAir(int air, int max) {
        return Math.min(max, Math.max(air, 0) + SEALED_AIR_PER_TICK);
    }

    /** {@return vrai si la definition déclare un bloc {@code water}} */
    public static boolean declared(JsonObject root) {
        return root.get("water") instanceof JsonObject;
    }

    /**
     * {@return les flotteurs d'une definition, dans son ordre} Vide sans {@code water.floats}.
     *
     * @param root la definition, déjà jugée
     */
    public static List<Floater> floats(JsonObject root) {
        if (!(root.get("water") instanceof JsonObject water) || !(water.get("floats") instanceof JsonArray declared)) {
            return List.of();
        }
        List<Floater> floats = new ArrayList<>();
        for (JsonElement element : declared) {
            if (!(element instanceof JsonObject declaredFloat)) {
                continue;
            }
            float[] size = vector(declaredFloat.get("size"));
            float volume = declaredFloat.get("volume") instanceof JsonPrimitive value
                    ? value.getAsFloat() : size[0] * size[1] * size[2];
            floats.add(new Floater(declaredFloat.get("node").getAsString(), size, volume));
        }
        return List.copyOf(floats);
    }

    /**
     * {@return la traînée déclarée, {@code side, vertical, forward} en m², ou {@code null} sans {@code water.drag}}
     *
     * @param root la definition
     */
    public static double[] drag(JsonObject root) {
        if (!(root.get("water") instanceof JsonObject water) || !(water.get("drag") instanceof JsonObject drag)) {
            return null;
        }
        double[] out = new double[3];
        for (int axis = 0; axis < 3; axis++) {
            out[axis] = drag.get(DRAG_AXES[axis]).getAsDouble();
        }
        return out;
    }

    /**
     * {@return l'amortissement déclaré, en s⁻¹, ou {@code NaN} sans {@code water.damping}}
     *
     * @param root la definition
     */
    public static double damping(JsonObject root) {
        if (root.get("water") instanceof JsonObject water && water.get("damping") instanceof JsonPrimitive damping) {
            return damping.getAsDouble();
        }
        return Double.NaN;
    }

    /**
     * Ajoute les paramètres de l'eau (ADR-213 D2, R-1084) : {@code water.drag.side}, {@code water.drag.vertical},
     * {@code water.drag.forward} si la definition déclare {@code water.drag}, {@code water.damping} si elle déclare
     * {@code water.damping} ; de base la valeur déclarée, dans les bornes du schéma.
     *
     * @param root la definition
     * @param found la liste où les ajouter
     */
    static void parameters(JsonObject root, List<Tuning.Parameter> found) {
        double[] drag = drag(root);
        if (drag != null) {
            for (int axis = 0; axis < 3; axis++) {
                found.add(new Tuning.Parameter(DRAG_PARAMETERS[axis], "m²", drag[axis],
                        new Parameters.Range(0, true, MAX_DRAG, true), Tuning.unbounded()));
            }
        }
        double damping = damping(root);
        if (!Double.isNaN(damping)) {
            found.add(new Tuning.Parameter(Parameters.WATER_DAMPING, "s⁻¹", damping,
                    new Parameters.Range(0, true, MAX_DAMPING, true), Tuning.unbounded()));
        }
    }

    /**
     * Juge ce que la forme ne dit pas (ADR-213 D2) : les côtés d'un flotteur sont strictement positifs.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("water") instanceof JsonObject water) || !(water.get("floats") instanceof JsonArray declared)) {
            return;
        }
        for (int i = 0; i < declared.size(); i++) {
            if (declared.get(i) instanceof JsonObject declaredFloat
                    && declaredFloat.get("size") instanceof JsonArray size) {
                for (int axis = 0; axis < size.size(); axis++) {
                    if (!(size.get(axis).getAsDouble() > 0.0)) {
                        fault.accept("$.water.floats[" + i + "].size",
                                "les côtés d'un flotteur sont strictement positifs");
                        break;
                    }
                }
            }
        }
    }

    /**
     * {@return le node de chaque flotteur dans son corps, dans l'ordre de la definition ; {@code null} pour un flotteur
     * dont le node n'a pas de corps (une échelle non uniforme l'en sépare)}
     *
     * @param root la definition compilée
     * @param nodes le node que le natif a résolu pour chaque référence de {@link DefinitionChecker#assetReferences}
     * @param anatomy les nodes de l'asset, avec leur corps et leur pose
     */
    public static List<Loads.Mount> mounts(JsonObject root, int[] nodes, dev.axion.asset.Anatomy anatomy) {
        int count = floats(root).size();
        if (count == 0) {
            return List.of();
        }
        java.util.Map<String, Integer> byPath = new java.util.HashMap<>();
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        for (int rank = 0; rank < references.size() && rank < nodes.length; rank++) {
            byPath.put(references.get(rank).path(), nodes[rank]);
        }
        List<Loads.Mount> mounts = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Integer node = byPath.get("$.water.floats[" + i + "].node");
            int body = node == null || node < 0 || node >= anatomy.size() ? -1 : anatomy.body(node);
            mounts.add(body < 0 ? null : new Loads.Mount(body, anatomy.translation(node), anatomy.rotation(node)));
        }
        return java.util.Collections.unmodifiableList(mounts);
    }

    /**
     * Ce qu'une assembly envoie au natif ({@code SET_WATER}).
     *
     * @param flags {@link #FLAG_DRAG}, {@link #FLAG_DAMPING}
     * @param drag la traînée, {@code side, vertical, forward} en m² ; zéros sans
     * @param damping l'amortissement, en s⁻¹ ; 0 sans
     * @param floats les flotteurs posés dans le repère de leur corps
     */
    public record Wire(int flags, float[] drag, float damping, List<dev.axion.physics.SimCommandStream.FloatEntry> floats) {

        /** Copie. */
        public Wire {
            drag = drag.clone();
            floats = List.copyOf(floats);
        }

        @Override
        public float[] drag() {
            return drag.clone();
        }

        /** {@return la description à plat, pour juger d'un changement} */
        public float[] flatten() {
            float[] flat = new float[5 + floats.size() * 12];
            flat[0] = flags;
            System.arraycopy(drag, 0, flat, 1, 3);
            flat[4] = damping;
            int at = 5;
            for (dev.axion.physics.SimCommandStream.FloatEntry entry : floats) {
                flat[at++] = entry.body();
                flat[at++] = entry.volume();
                for (float[] part : List.of(entry.center(), entry.rotation(), entry.size())) {
                    for (float value : part) {
                        flat[at++] = value;
                    }
                }
            }
            return flat;
        }
    }

    /**
     * {@return ce que le bloc {@code water} d'une definition envoie au natif, ses paramètres réglés ; {@code null} sans
     * bloc} Un flotteur dont le node n'a pas de corps est omis.
     *
     * @param root la definition compilée
     * @param mounts le node de chaque flotteur dans son corps ({@link #mounts})
     * @param tuned lit la valeur réglée d'un paramètre, {@code NaN} s'il n'est pas réglable
     */
    public static Wire wire(JsonObject root, List<Loads.Mount> mounts, ToDoubleFunction<String> tuned) {
        if (!declared(root)) {
            return null;
        }
        int flags = 0;
        float[] drag = new float[3];
        double[] declaredDrag = drag(root);
        if (declaredDrag != null) {
            flags |= FLAG_DRAG;
            for (int axis = 0; axis < 3; axis++) {
                drag[axis] = (float) valueOf(DRAG_PARAMETERS[axis], declaredDrag[axis], tuned);
            }
        }
        float damping = 0f;
        double declaredDamping = damping(root);
        if (!Double.isNaN(declaredDamping)) {
            flags |= FLAG_DAMPING;
            damping = (float) valueOf(Parameters.WATER_DAMPING, declaredDamping, tuned);
        }
        List<Floater> floats = floats(root);
        List<dev.axion.physics.SimCommandStream.FloatEntry> entries = new ArrayList<>();
        for (int rank = 0; rank < floats.size() && rank < mounts.size(); rank++) {
            Loads.Mount mount = mounts.get(rank);
            if (mount == null) {
                continue;
            }
            Floater declaredFloat = floats.get(rank);
            entries.add(new dev.axion.physics.SimCommandStream.FloatEntry(mount.body(), declaredFloat.volume(),
                    mount.translation(), mount.rotation(), declaredFloat.size()));
        }
        return new Wire(flags, drag, damping, entries);
    }

    private static double valueOf(String parameter, double declared, ToDoubleFunction<String> tuned) {
        double value = tuned.applyAsDouble(parameter);
        return Double.isNaN(value) ? declared : value;
    }

    private static float[] vector(JsonElement element) {
        float[] out = new float[3];
        if (element instanceof JsonArray values) {
            for (int i = 0; i < 3 && i < values.size(); i++) {
                out[i] = values.get(i).getAsFloat();
            }
        }
        return out;
    }
}
