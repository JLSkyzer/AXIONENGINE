package dev.axion.content;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.axion.asset.AssetSource;
import dev.axion.definition.DefinitionRegistry;
import dev.axion.definition.DefinitionRules;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-111, ADR-206 : ce que l'onglet créatif énumère et ce que chaque pile y montre. */
class VehicleCatalogTest {

    private static final String MODELE = "mymod:axion/models/pickup.glb";
    private static final DefinitionRules REGLES = new DefinitionRules(true, Set.of(MODELE)::contains);

    private static String definition(String kind, String corps) {
        return "{\"schema\": 13, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"" + kind + "\""
                + (corps.isEmpty() ? "" : ", " + corps) + "}";
    }

    /** {@return une registry de ces definitions, par chemin sous {@code mymod:axion/definitions/}} */
    private static DefinitionRegistry registry(Map<String, String> definitions) {
        Map<String, byte[]> source = new LinkedHashMap<>();
        definitions.forEach((chemin, json) -> source.put("mymod:axion/definitions/" + chemin + ".json",
                json.getBytes(StandardCharsets.UTF_8)));
        DefinitionRegistry registry = DefinitionRegistry.load(new AssetSource() {
            @Override
            public List<String> list() {
                return List.copyOf(source.keySet());
            }

            @Override
            public byte[] read(String path) {
                return source.get(path);
            }
        }, REGLES);
        assertEquals(definitions.size(), registry.ids().size(), () -> "refusées : " + registry.refusals());
        return registry;
    }

    @Test
    @DisplayName("T-405 : seuls les véhicules sont au catalogue, dans l'ordre de leurs identifiants")
    void seulsLesVehicules() {
        VehicleCatalog catalog = VehicleCatalog.of(registry(Map.of(
                "zebre", definition("vehicle", ""),
                "caisse", definition("rigid_object", ""),
                "vehicules/bus", definition("vehicle", ""),
                "mur", definition("static", ""))));

        assertEquals(List.of("mymod:vehicules/bus", "mymod:zebre"),
                catalog.entries().stream().map(VehicleCatalog.Entry::id).toList());
    }

    @Test
    @DisplayName("T-405 : sans section item, le nom se tire de l'identifiant et l'icône est celle d'AXION")
    void replis() {
        VehicleCatalog.Entry entry = VehicleCatalog.find(
                registry(Map.of("vehicules/patrouille_de-nuit", definition("vehicle", ""))),
                "mymod:vehicules/patrouille_de-nuit").orElseThrow();

        assertEquals("axion.vehicle.mymod.vehicules.patrouille_de-nuit", entry.nameKey());
        assertEquals("Patrouille de nuit", entry.fallbackName());
        assertEquals(Optional.empty(), entry.icon());
    }

    @Test
    @DisplayName("T-405 : la section item donne sa clé de nom et son icône")
    void sectionItem() {
        VehicleCatalog.Entry entry = VehicleCatalog.find(registry(Map.of("pickup", definition("vehicle",
                "\"item\": {\"name\": \"vehicle.mymod.pickup\", \"icon\": \"mymod:pickup\"}"))),
                "mymod:pickup").orElseThrow();

        assertEquals("vehicle.mymod.pickup", entry.nameKey());
        assertEquals("Pickup", entry.fallbackName());
        assertEquals(Optional.of("mymod:pickup"), entry.icon());
    }

    @Test
    @DisplayName("T-405 : une icône se lit sous models/axion_icon de son espace de noms")
    void modeleDeLIcone() {
        assertEquals("mymod:axion_icon/ui/pickup", VehicleCatalog.iconModel("mymod:ui/pickup"));
    }

    @Test
    @DisplayName("T-405 : un identifiant sans mot lisible s'écrit en entier")
    void identifiantSansMot() {
        assertEquals("mymod:__", VehicleCatalog.fallbackName("mymod:__"));
        assertEquals("Pickup", VehicleCatalog.fallbackName("mymod:vehicules/pickup"));
    }

    @Test
    @DisplayName("T-405 : une definition absente ou qui n'est pas un véhicule n'a pas d'entrée")
    void inconnu() {
        DefinitionRegistry registry = registry(Map.of("caisse", definition("rigid_object", "")));

        assertEquals(Optional.empty(), VehicleCatalog.find(registry, "mymod:caisse"));
        assertEquals(Optional.empty(), VehicleCatalog.find(registry, "mymod:disparu"));
        assertEquals(VehicleCatalog.EMPTY, VehicleCatalog.of(registry));
    }

    @Test
    @DisplayName("T-405 : la même registry rend le même catalogue ; un contenu inchangé, un catalogue égal")
    void memoire() {
        DefinitionRegistry first = registry(Map.of("pickup", definition("vehicle", "")));
        DefinitionRegistry again = registry(Map.of("pickup", definition("vehicle", "")));
        DefinitionRegistry renamed = registry(Map.of("pickup",
                definition("vehicle", "\"item\": {\"name\": \"vehicle.mymod.autre\"}")));

        VehicleCatalog catalog = VehicleCatalog.of(first);
        assertSame(catalog, VehicleCatalog.of(first));
        assertEquals(catalog, VehicleCatalog.of(again));
        assertNotEquals(catalog, VehicleCatalog.of(renamed));
    }
}
