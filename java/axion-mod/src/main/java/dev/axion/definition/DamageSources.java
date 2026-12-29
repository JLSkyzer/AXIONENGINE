package dev.axion.definition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.asset.AssetSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Le registre des sources de dégâts (CAP-40, ADR-236 D10, D11, R-1120, R-1121) : à chaque type de dégâts de Minecraft, le
 * profil qui le convertit en impact, déclaré par des fichiers {@code axion/damage_sources/<chemin>.json} que les mods
 * enregistrent. Le moteur ne connaît aucun nom de source.
 *
 * <p>Un fichier porte {@code schema} 1, {@code type} (le type de dégâts, {@code <ns>:<chemin>}), {@code energy_per_damage_point}
 * (joules par point de dégâts, dans ]0, {@value #MAX_ENERGY_PER_POINT}]) et, facultatifs, {@code origin} ({@code contact}
 * par défaut), {@code flags} ({@code ["blunt"]}) et {@code sample_mode} ({@code center}). Une faute refuse le fichier, nommé,
 * sans toucher aux autres ; un type décrit deux fois garde le fichier de plus petit identifiant et refuse l'autre.
 *
 * <p>Le rang d'une source est sa place dans l'ordre des identifiants de fichier, celle que les impacts portent en
 * {@code source_id} ; deux serveurs qui ont lu les mêmes fichiers donnent les mêmes rangs, et l'empreinte du handshake
 * couvre ces fichiers (famille {@code damage_sources} du registre).
 */
public final class DamageSources {

    /** Préfixe des fichiers, relatif à la racine du gestionnaire de données. */
    public static final String PREFIX = "axion/damage_sources/";

    /** Extension des fichiers. */
    public static final String EXTENSION = ".json";

    /** Seule version de format lue. */
    public static final int SCHEMA = 1;

    /** La plus grande énergie par point de dégâts, en joules. */
    public static final double MAX_ENERGY_PER_POINT = 1.0e9;

    /** Un rang absent : l'impact ne vient d'aucune entrée du registre ({@code NONE_U16} du natif). */
    public static final int NO_SOURCE = 0xFFFF;

    /** Nature d'un impact, bit à bit : celle d'{@code impact_flags} du natif. */
    public static final int SHARP = 1;

    /** Nature d'un impact : contondant. */
    public static final int BLUNT = 2;

    /** Nature d'un impact : thermique. */
    public static final int THERMAL = 4;

    /** Nature d'un impact : continu. */
    public static final int CONTINUOUS = 8;

    private static final List<String> ORIGINS =
            List.of("contact", "explosion", "projectile", "fire", "api", "fall", "crush");

    private static final List<String> FLAGS = List.of("sharp", "blunt", "thermal", "continuous");

    /** L'origine d'un impact que rien ne décrit : l'API (ADR-232). */
    private static final int ORIGIN_API = ORIGINS.indexOf("api");

    private static final Set<String> KEYS =
            Set.of("schema", "type", "energy_per_damage_point", "origin", "flags", "sample_mode");

    private static final DamageSources EMPTY = new DamageSources(new TreeMap<>(), new HashMap<>(), List.of());

    /** D'où l'impact prend son point et sa normale. */
    public enum SampleMode {
        /** Le centre de masse de l'assembly. */
        CENTER("center"),
        /** La position de l'entité directe (un projectile), sinon le centre. */
        DIRECT_ENTITY("direct_entity"),
        /** Le regard de l'attaquant, sinon l'entité directe, sinon le centre. */
        ATTACKER_AIM("attacker_aim"),
        /** L'explosion est convertie au natif en impacts ponctuels (13.2), pas ici. */
        EXPLOSION("explosion");

        private final String key;

        SampleMode(String key) {
            this.key = key;
        }

        /** {@return son nom dans un fichier} */
        public String key() {
            return key;
        }

        static SampleMode of(String key) {
            for (SampleMode mode : values()) {
                if (mode.key.equals(key)) {
                    return mode;
                }
            }
            return null;
        }
    }

    /**
     * Un profil.
     *
     * @param id l'identifiant du fichier, {@code <ns>:axion/damage_sources/<chemin>.json}
     * @param type le type de dégâts qu'il décrit
     * @param rank son rang, celui que les impacts portent
     * @param origin l'origine de l'impact, dans l'ordre d'{@code ImpactOrigin}
     * @param flags la nature de l'impact, bit à bit
     * @param energyPerPoint les joules d'un point de dégâts
     * @param sample d'où l'impact prend son point
     */
    public record Profile(String id, String type, int rank, int origin, int flags, float energyPerPoint,
            SampleMode sample) {}

    /**
     * Ce qu'un coup devient.
     *
     * @param sourceId le rang du profil, {@link #NO_SOURCE} sans
     * @param origin l'origine de l'impact
     * @param flags sa nature
     * @param energy son énergie, en joules
     * @param sample d'où il prend son point
     * @param mapped vrai si un profil décrit ce type ; faux : l'impact contondant au centre de masse de R-1121
     */
    public record Conversion(int sourceId, int origin, int flags, float energy, SampleMode sample, boolean mapped) {}

    private final TreeMap<String, Profile> byId;
    private final Map<String, Profile> byType;
    private final List<String> refusals;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    private DamageSources(TreeMap<String, Profile> byId, Map<String, Profile> byType, List<String> refusals) {
        this.byId = byId;
        this.byType = byType;
        this.refusals = List.copyOf(refusals);
    }

    /** {@return un registre vide, avant tout rechargement} */
    public static DamageSources empty() {
        return EMPTY;
    }

    /**
     * Charge les sources d'une source de ressources.
     *
     * @param source ressources sous {@link #PREFIX}
     * @return le registre
     */
    public static DamageSources load(AssetSource source) {
        TreeMap<String, Parsed> parsed = new TreeMap<>();
        List<String> refusals = new ArrayList<>();
        for (String location : source.list()) {
            try {
                parsed.put(location, parse(location, source.read(location)));
            } catch (DefinitionException refusal) {
                refusals.add(refusal.codeName() + " " + location + " — " + refusal.path() + " : " + refusal.getMessage());
            } catch (IOException failure) {
                refusals.add("E-7001 " + location + " — illisible : " + failure.getMessage());
            }
        }
        return of(parsed, refusals);
    }

    /**
     * Range les fichiers lus : le rang d'une source est sa place dans l'ordre des identifiants, un type décrit deux fois
     * garde le premier.
     */
    private static DamageSources of(TreeMap<String, Parsed> parsed, List<String> refusals) {
        TreeMap<String, Profile> byId = new TreeMap<>();
        Map<String, Profile> byType = new HashMap<>();
        int rank = 0;
        for (Map.Entry<String, Parsed> entry : parsed.entrySet()) {
            Parsed file = entry.getValue();
            Profile earlier = byType.get(file.type());
            if (earlier != null) {
                refusals.add("E-7001 " + entry.getKey() + " — $.type : « " + file.type() + " » est déjà décrit par "
                        + earlier.id());
                continue;
            }
            Profile profile = new Profile(entry.getKey(), file.type(), rank++, file.origin(), file.flags(),
                    file.energyPerPoint(), file.sample());
            byId.put(entry.getKey(), profile);
            byType.put(file.type(), profile);
        }
        return new DamageSources(byId, byType, refusals);
    }

    /** {@return les profils, par identifiant de fichier, dans l'ordre des rangs} */
    public Map<String, Profile> profiles() {
        return Collections.unmodifiableMap(byId);
    }

    /** {@return les fichiers refusés, nommés} */
    public List<String> refusals() {
        return refusals;
    }

    /** {@return le nombre de profils} */
    public int size() {
        return byId.size();
    }

    /**
     * {@return le profil qui décrit un type de dégâts, ou {@code null}}
     *
     * @param type le type, {@code <ns>:<chemin>}
     */
    public Profile profile(String type) {
        return byType.get(type);
    }

    /**
     * Convertit un coup (R-705, R-1120, R-1121).
     *
     * <p>L'énergie est celle du profil par point de dégâts. Un type que rien ne décrit donne l'impact contondant de R-1121 :
     * {@code dégâts × defaultEnergyPerPoint} au centre de masse, d'origine API, sans rang ; il est signalé une fois par type.
     *
     * @param type le type de dégâts du coup
     * @param damage les points de dégâts, jamais négatifs ni non finis (sinon 0)
     * @param defaultEnergyPerPoint {@code damage.default_energy_per_point}, en joules
     * @param warn reçoit l'avertissement d'un type sans profil, la première fois seulement
     * @return la conversion
     */
    public Conversion convert(String type, float damage, double defaultEnergyPerPoint, Consumer<String> warn) {
        float points = Float.isFinite(damage) && damage > 0f ? damage : 0f;
        Profile profile = byType.get(type);
        if (profile == null) {
            if (warned.add(type)) {
                warn.accept("le type de dégâts « " + type + " » n'a pas de profil dans axion/damage_sources : il devient un "
                        + "impact contondant de damage.default_energy_per_point au centre de masse (R-1121)");
            }
            return new Conversion(NO_SOURCE, ORIGIN_API, BLUNT, (float) (points * defaultEnergyPerPoint),
                    SampleMode.CENTER, false);
        }
        return new Conversion(profile.rank(), profile.origin(), profile.flags(), points * profile.energyPerPoint(),
                profile.sample(), true);
    }

    /**
     * {@return la portée d'une explosion de Minecraft, retrouvée des dégâts qu'elle a faits à une distance} Le jeu inflige
     * {@code (v² + v) / 2 × 7 × D + 1} points, avec {@code v = 1 − distance / D} et {@code D} le double du rayon de
     * l'explosion, que ni l'événement ni la source ne donnent ; l'exposition de l'entité, inconnue, vaut 1, ce qui fait de
     * {@code D} une borne basse. Les dégâts croissent avec {@code D} à distance fixée : une bissection la retrouve, la même
     * partout (C-16). Sans dégât à expliquer ({@code damage ≤ 1}), la portée est la distance : l'énergie à ce point est nulle.
     *
     * @param distance la distance de l'entité au centre, en blocs
     * @param damage les points de dégâts que le jeu a infligés
     */
    public static float explosionDiameter(double distance, double damage) {
        return explosionDiameter(distance, damage, 1.0);
    }

    /**
     * Comme {@link #explosionDiameter(double, double)}, avec l'exposition que Minecraft a mesurée pour l'entité (la part de
     * ses points que le centre voit, {@code Explosion.getSeenPercent}) : le jeu inflige alors
     * {@code ((v·e)² + v·e) / 2 × 7 × D + 1}, et c'est cette exposition qui fait « petits dégâts » d'une assembly derrière un coin
     * de mur, non une explosion plus faible. Sans elle, la portée retrouvée serait une borne basse que l'échantillonnage du
     * natif ne ferait pas atteindre aux pièces éloignées de la position de l'entité.
     *
     * @param distance la distance de la position de l'entité au centre, en blocs
     * @param damage les points de dégâts que le jeu a infligés
     * @param exposure l'exposition de l'entité, dans {@code [0, 1]} ; hors de cet intervalle, ramenée dedans
     */
    public static float explosionDiameter(double distance, double damage, double exposure) {
        double reach = Math.max(distance, 0.0);
        double seen = Double.isFinite(exposure) ? Math.max(0.0, Math.min(1.0, exposure)) : 1.0;
        if (!(damage > 1.0) || !(seen > 0.0) || !Double.isFinite(damage) || !Double.isFinite(reach)) {
            return (float) Math.max(reach, 1.0e-3);
        }
        double low = reach;
        double high = Math.max(reach, 1.0) * 2.0 + 2.0;
        while (points(reach, high, seen) < damage && high < 4096.0) {
            low = high;
            high *= 2.0;
        }
        for (int step = 0; step < 48; step++) {
            double middle = 0.5 * (low + high);
            if (points(reach, middle, seen) < damage) {
                low = middle;
            } else {
                high = middle;
            }
        }
        return (float) high;
    }

    /** Les points de dégâts d'une explosion de portée {@code diameter} à {@code distance}, pour l'exposition {@code seen}. */
    private static double points(double distance, double diameter, double seen) {
        double v = Math.max(0.0, 1.0 - distance / diameter) * seen;
        return (v * v + v) / 2.0 * 7.0 * diameter + 1.0;
    }

    /**
     * {@return l'énergie, en joules, au centre d'une explosion de portée {@code diameter}} Les dégâts de Minecraft au centre
     * sont {@code 7 × D + 1} : l'énergie de l'impact les suit, au profil du type de dégâts.
     *
     * @param diameter la portée
     * @param energyPerPoint les joules d'un point de dégâts
     */
    public static float explosionEnergy(double diameter, double energyPerPoint) {
        return explosionEnergy(diameter, energyPerPoint, 1.0);
    }

    /**
     * {@return l'énergie, en joules, au centre d'une explosion de portée {@code diameter} que l'entité voit à
     * {@code exposure}} Les dégâts de Minecraft au centre sont {@code ((e² + e) / 2) × 7 × D + 1} : l'exposition d'une assembly
     * en partie derrière un mur retire à l'énergie ce que le mur arrête.
     *
     * @param diameter la portée
     * @param energyPerPoint les joules d'un point de dégâts
     * @param exposure l'exposition de l'entité, dans {@code [0, 1]}
     */
    public static float explosionEnergy(double diameter, double energyPerPoint, double exposure) {
        double seen = Double.isFinite(exposure) ? Math.max(0.0, Math.min(1.0, exposure)) : 1.0;
        return (float) (((seen * seen + seen) / 2.0 * 7.0 * diameter + 1.0) * energyPerPoint);
    }

    private record Parsed(String type, int origin, int flags, float energyPerPoint, SampleMode sample) {}

    private static Parsed parse(String location, byte[] content) throws DefinitionException {
        idOf(location);
        JsonElement parsed = StrictJson.parse(content);
        if (!parsed.isJsonObject()) {
            throw DefinitionException.invalid("$", "une source de dégâts est un objet JSON");
        }
        JsonObject root = parsed.getAsJsonObject();
        for (Map.Entry<String, JsonElement> member : root.entrySet()) {
            if (!KEYS.contains(member.getKey())) {
                throw DefinitionException.invalid(StrictJson.member("$", member.getKey()),
                        "champ inconnu ; admis : " + String.join(", ", new java.util.TreeSet<>(KEYS)));
            }
        }
        JsonElement schema = root.get("schema");
        if (schema == null) {
            throw DefinitionException.invalid("$.schema", "champ obligatoire");
        }
        if (!(schema instanceof JsonPrimitive primitive) || !primitive.isNumber()
                || primitive.getAsBigDecimal().compareTo(BigDecimal.valueOf(SCHEMA)) != 0) {
            throw DefinitionException.unknownSchema("$.schema", "version " + schema + " inconnue, seule " + SCHEMA
                    + " est lue");
        }
        String type = text(root, "type");
        if (type == null) {
            throw DefinitionException.invalid("$.type", "champ obligatoire : le type de dégâts, <ns>:<chemin>");
        }
        if (!DefinitionRegistry.isId(type)) {
            throw DefinitionException.invalid("$.type", "« " + type + " » n'est pas un identifiant <ns>:<chemin>");
        }
        if (!(root.get("energy_per_damage_point") instanceof JsonPrimitive energy) || !energy.isNumber()) {
            throw DefinitionException.invalid("$.energy_per_damage_point", "nombre obligatoire, en joules par point de dégâts");
        }
        double joules = energy.getAsDouble();
        if (!(joules > 0.0 && joules <= MAX_ENERGY_PER_POINT)) {
            throw DefinitionException.invalid("$.energy_per_damage_point",
                    "dans ]0, " + MAX_ENERGY_PER_POINT + "] joules (ici " + joules + ")");
        }
        String originName = root.has("origin") ? text(root, "origin") : "contact";
        int origin = originName == null ? -1 : ORIGINS.indexOf(originName);
        if (origin < 0) {
            throw DefinitionException.invalid("$.origin", "l'une de " + String.join(", ", ORIGINS));
        }
        int flags = 0;
        if (root.has("flags")) {
            if (!(root.get("flags") instanceof com.google.gson.JsonArray list) || list.isEmpty()) {
                throw DefinitionException.invalid("$.flags", "une liste non vide parmi " + String.join(", ", FLAGS));
            }
            for (int i = 0; i < list.size(); i++) {
                int bit = list.get(i) instanceof JsonPrimitive name && name.isString() ? FLAGS.indexOf(name.getAsString()) : -1;
                if (bit < 0) {
                    throw DefinitionException.invalid("$.flags[" + i + "]", "l'un de " + String.join(", ", FLAGS));
                }
                flags |= 1 << bit;
            }
        } else {
            flags = BLUNT;
        }
        SampleMode sample = SampleMode.CENTER;
        if (root.has("sample_mode")) {
            String name = text(root, "sample_mode");
            sample = name == null ? null : SampleMode.of(name);
            if (sample == null) {
                throw DefinitionException.invalid("$.sample_mode", "l'un de center, direct_entity, attacker_aim, explosion");
            }
        }
        return new Parsed(type, origin, flags, (float) joules, sample);
    }

    private static String text(JsonObject root, String name) {
        return root.get(name) instanceof JsonPrimitive value && value.isString() ? value.getAsString() : null;
    }

    private static void idOf(String location) throws DefinitionException {
        int colon = location.indexOf(':');
        String path = colon < 0 ? "" : location.substring(colon + 1);
        if (!path.startsWith(PREFIX) || !path.endsWith(EXTENSION)
                || path.length() <= PREFIX.length() + EXTENSION.length()) {
            throw DefinitionException.invalid("$", "ressource hors de <ns>:" + PREFIX + "<nom>" + EXTENSION);
        }
    }
}
