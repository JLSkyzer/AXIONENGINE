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
 * Les enveloppes plus légères que l'air d'une definition (ADR-214 D7, CAP-63, schéma 18) : {@code envelopes[]}, seize
 * au plus, chacune nommée, à un node, d'un volume, d'un gaz porteur ({@code gas_density}) ou d'air chaud
 * ({@code hot_air} : la source qui commande le brûleur, sa chauffe, son refroidissement, sa température maximale).
 * Logique pure, sans Forge.
 *
 * <p>La loi, au natif : une poussée {@code (ρ_air − ρ_gaz)·V·|g|} opposée à la gravité, au node, avec la densité de l'air
 * à son altitude et des zones ; pour l'air chaud, {@code ρ_gaz = ρ_air·T_air/T}, la température suivant le brûleur.
 * Seulement sur un véhicule ({@code kind: vehicle}, sans siège exigé) : l'état de chaque enveloppe vit dans celui du
 * véhicule.
 */
public final class Envelopes {

    /** Enveloppes d'une definition, au plus : ce que le bloc d'état et {@code SET_ENVELOPES} portent. */
    public static final int MAX = 16;

    /** Le plus grand volume d'une enveloppe, en m³ ({@code MAX_ENVELOPE_VOLUME} du natif). */
    public static final double MAX_VOLUME = 1.0e6;

    /**
     * La plus grande densité d'un gaz porteur (kg/m³), la chauffe la plus forte (K/s), le refroidissement le plus lent (s)
     * et la température la plus haute (K) d'une enveloppe ({@code MAX_ENVELOPE_VALUE} du natif).
     */
    public static final double MAX_VALUE = 1.0e4;

    /** Taille d'une enveloppe au natif, en octets ({@code EnvelopeDesc}). */
    static final int ENVELOPE_BYTES = 28;

    /** Taille de l'en-tête des enveloppes dans la section véhicule ({@code DEFN} 11), en octets. */
    static final int HEADER_BYTES = 4;

    /** Le gaz d'une enveloppe : {@code envelope_kind} du natif. */
    static final int KIND_GAS = 0;
    static final int KIND_HOT_AIR = 1;

    private Envelopes() {}

    /**
     * Une enveloppe jugée.
     *
     * @param name son nom
     * @param hotAir vrai pour l'air chaud
     * @param volume son volume, en m³
     * @param gasDensity la densité de son gaz porteur, 0 pour l'air chaud
     * @param command la source qui commande le brûleur, {@code null} pour un gaz porteur
     * @param heat la chauffe à pleine commande, en K/s, 0 pour un gaz porteur
     * @param cooling le temps de retour vers l'air, en s, 0 pour un gaz porteur
     * @param maxTemperature la température maximale, en K, 0 pour un gaz porteur
     */
    public record Envelope(String name, boolean hotAir, double volume, double gasDensity, String command, double heat,
            double cooling, double maxTemperature) {}

    /**
     * {@return les enveloppes d'une definition, dans son ordre} Vide avant le schéma 18.
     *
     * @param root la definition, déjà jugée
     */
    public static List<Envelope> of(JsonObject root) {
        List<Envelope> out = new ArrayList<>();
        for (JsonObject envelope : envelopes(root)) {
            JsonObject hot = envelope.get("hot_air") instanceof JsonObject object ? object : null;
            out.add(new Envelope(envelope.get("name").getAsString(), hot != null,
                    envelope.get("volume").getAsDouble(), hot != null ? 0 : number(envelope, "gas_density", 0),
                    hot != null && hot.get("command") instanceof JsonPrimitive text ? text.getAsString() : null,
                    number(hot, "heat", 0), number(hot, "cooling", 0), number(hot, "max_temperature", 0)));
        }
        return List.copyOf(out);
    }

    /**
     * {@return le nom de chaque enveloppe, dans l'ordre de la definition}
     *
     * @param root la definition
     */
    public static List<String> names(JsonObject root) {
        return envelopes(root).stream().map(envelope -> envelope.get("name").getAsString()).toList();
    }

    /**
     * {@return la source qui commande le brûleur de chaque enveloppe, {@code null} pour un gaz porteur, dans l'ordre de la
     * definition}
     *
     * @param root la definition
     */
    public static List<String> commands(JsonObject root) {
        List<String> commands = new ArrayList<>();
        for (Envelope envelope : of(root)) {
            commands.add(envelope.command());
        }
        return java.util.Collections.unmodifiableList(commands);
    }

    /**
     * {@return le volume déclaré de chaque enveloppe, en m³, dans l'ordre de la definition}
     *
     * @param root la definition
     */
    public static double[] volumes(JsonObject root) {
        return of(root).stream().mapToDouble(Envelope::volume).toArray();
    }

    /**
     * Juge les enveloppes d'une definition au schéma 18 : sur un véhicule seulement ; un gaz porteur
     * ({@code gas_density}) ou de l'air chaud ({@code hot_air}), un seul ; l'air chaud déclare la source de son brûleur,
     * sa chauffe, son refroidissement et sa température maximale.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le motif de chaque refus
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        List<JsonObject> envelopes = envelopes(root);
        if (!envelopes.isEmpty() && !VehicleSpec.declared(root)) {
            fault.accept("$.envelopes", "une enveloppe se déclare sur un véhicule, kind: vehicle (ADR-214 D7)");
        }
        for (int i = 0; i < envelopes.size(); i++) {
            JsonObject envelope = envelopes.get(i);
            String at = "$.envelopes[" + i + "]";
            boolean gas = envelope.has("gas_density");
            boolean hot = envelope.get("hot_air") instanceof JsonObject;
            if (gas == hot) {
                fault.accept(at, "une enveloppe porte un gaz (gas_density) ou de l'air chaud (hot_air), un seul");
            }
            if (hot) {
                JsonObject air = envelope.getAsJsonObject("hot_air");
                for (String key : List.of("command", "heat", "cooling", "max_temperature")) {
                    if (!air.has(key)) {
                        fault.accept(at + ".hot_air", "un air chaud déclare " + key);
                    }
                }
            }
        }
    }

    /** {@return la taille des enveloppes dans la section véhicule ({@code DEFN} 11)} */
    static int size(JsonObject root) {
        return HEADER_BYTES + envelopes(root).size() * ENVELOPE_BYTES;
    }

    /**
     * Écrit les enveloppes à la fin de la section véhicule, après les profils ({@code DEFN} 11) : leur nombre
     * ({@code u16}), deux octets à zéro, puis chaque {@code EnvelopeDesc} du natif.
     *
     * @param root la definition
     * @param references le rang de chaque référence à l'asset, par chemin JSON
     * @param out tampon little-endian
     */
    static void write(JsonObject root, Map<String, Integer> references, ByteBuffer out) {
        List<Envelope> envelopes = of(root);
        out.putShort((short) envelopes.size());
        out.putShort((short) 0);
        for (int i = 0; i < envelopes.size(); i++) {
            Envelope envelope = envelopes.get(i);
            out.putInt(references.get("$.envelopes[" + i + "].node"));
            out.put((byte) (envelope.hotAir() ? KIND_HOT_AIR : KIND_GAS));
            out.put((byte) 0);
            out.putShort((short) 0);
            out.putFloat((float) envelope.volume());
            out.putFloat((float) envelope.gasDensity());
            out.putFloat((float) envelope.heat());
            out.putFloat((float) envelope.cooling());
            out.putFloat((float) envelope.maxTemperature());
        }
    }

    private static List<JsonObject> envelopes(JsonObject root) {
        if (version(root) < DefinitionRegistry.SCHEMA_EIGHTEEN || !(root.get("envelopes") instanceof JsonArray list)) {
            return List.of();
        }
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement element : list) {
            if (element instanceof JsonObject envelope) {
                out.add(envelope);
            }
        }
        return out;
    }

    private static int version(JsonObject root) {
        return root.get("schema") instanceof JsonPrimitive schema && schema.isNumber() ? schema.getAsInt() : 1;
    }

    private static double number(JsonObject object, String key, double fallback) {
        return object != null && object.get(key) instanceof JsonPrimitive value && value.isNumber()
                ? value.getAsDouble() : fallback;
    }
}
