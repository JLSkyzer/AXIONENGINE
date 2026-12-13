package dev.axion.content;

import dev.axion.definition.AssemblyKind;
import dev.axion.definition.Definition;
import dev.axion.definition.DefinitionRegistry;
import dev.axion.definition.VehicleItemSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Les véhicules d'une registry de definitions, tels que leur objet les montre (CAP-111, ADR-206) : ce que l'onglet
 * créatif énumère, et ce qu'une pile d'objet lit pour se nommer et se dessiner. Logique pure, sans Forge.
 *
 * <p>Deux catalogues égaux montrent la même chose : le client ne reconstruit ses onglets que quand le sien change.
 *
 * @param entries les véhicules, dans l'ordre de leurs identifiants
 */
public record VehicleCatalog(List<Entry> entries) {

    /** Dossier des modèles d'icône, sous {@code assets/<ns>/models/}. */
    public static final String ICON_FOLDER = "axion_icon";

    /** Préfixe de la clé de traduction qu'un véhicule a sans en déclarer. */
    private static final String DEFAULT_NAME_PREFIX = "axion.vehicle.";

    /**
     * Un véhicule.
     *
     * @param id identifiant de sa definition
     * @param nameKey clé de traduction de son nom
     * @param fallbackName nom écrit quand la clé n'est pas traduite
     * @param icon modèle de son icône, {@code <ns>:<chemin>} ; vide : l'icône d'AXION
     */
    public record Entry(String id, String nameKey, String fallbackName, Optional<String> icon) {

        /** Refuse un champ absent. */
        public Entry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(nameKey, "nameKey");
            Objects.requireNonNull(fallbackName, "fallbackName");
            Objects.requireNonNull(icon, "icon");
        }
    }

    /** Aucun véhicule. */
    public static final VehicleCatalog EMPTY = new VehicleCatalog(List.of());

    /** La dernière registry lue et son catalogue : une pile se nomme à chaque image, la registry change rarement. */
    private static volatile Memo memo;

    private record Memo(DefinitionRegistry registry, VehicleCatalog catalog, Map<String, Entry> byId) {}

    /** Fige la liste. */
    public VehicleCatalog {
        entries = List.copyOf(entries);
    }

    /**
     * {@return le catalogue d'une registry}
     *
     * @param registry les definitions chargées
     */
    public static VehicleCatalog of(DefinitionRegistry registry) {
        return read(registry).catalog();
    }

    /**
     * {@return le véhicule qu'une registry connaît sous un identifiant, vide s'il n'y en a pas}
     *
     * @param registry les definitions chargées
     * @param id identifiant
     */
    public static Optional<Entry> find(DefinitionRegistry registry, String id) {
        return Optional.ofNullable(read(registry).byId().get(id));
    }

    private static Memo read(DefinitionRegistry registry) {
        Memo last = memo;
        if (last != null && last.registry() == registry) {
            return last;
        }
        List<Entry> entries = new ArrayList<>();
        Map<String, Entry> byId = new LinkedHashMap<>();
        for (String id : registry.ids()) {
            Definition definition = registry.get(id).orElseThrow();
            if (definition.kind() == AssemblyKind.VEHICLE) {
                Entry entry = entry(definition);
                entries.add(entry);
                byId.put(id, entry);
            }
        }
        Memo next = new Memo(registry, new VehicleCatalog(entries), byId);
        memo = next;
        return next;
    }

    private static Entry entry(Definition definition) {
        String id = definition.id();
        return new Entry(id,
                VehicleItemSpec.name(definition.root()).orElseGet(() -> defaultNameKey(id)),
                fallbackName(id),
                VehicleItemSpec.icon(definition.root()));
    }

    /**
     * {@return le modèle d'une icône, {@code <ns>:axion_icon/<chemin>}, que Minecraft lit sous
     * {@code assets/<ns>/models/}}
     *
     * @param icon l'icône qu'une definition donne, {@code <ns>:<chemin>}
     */
    public static String iconModel(String icon) {
        int colon = icon.indexOf(':');
        return icon.substring(0, colon + 1) + ICON_FOLDER + "/" + icon.substring(colon + 1);
    }

    /**
     * {@return la clé de traduction qu'un véhicule a sans en déclarer : {@code axion.vehicle.<ns>.<chemin>}, les
     * {@code /} devenus des points}
     *
     * @param id identifiant de la definition
     */
    public static String defaultNameKey(String id) {
        return DEFAULT_NAME_PREFIX + id.replace(':', '.').replace('/', '.');
    }

    /**
     * {@return le nom lisible qu'on tire d'un identifiant : la fin de son chemin, soulignés et tirets en espaces, la
     * première lettre en majuscule ; l'identifiant entier s'il n'en reste rien}
     *
     * @param id identifiant de la definition
     */
    public static String fallbackName(String id) {
        String path = id.substring(id.indexOf(':') + 1);
        String words = path.substring(path.lastIndexOf('/') + 1).replace('_', ' ').replace('-', ' ')
                .replace('.', ' ').strip();
        if (words.isEmpty()) {
            return id;
        }
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }
}
