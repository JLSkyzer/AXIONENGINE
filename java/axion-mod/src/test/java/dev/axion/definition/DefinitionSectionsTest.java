package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.content.DefinitionSection;
import dev.axion.api.content.SectionValidator;
import dev.axion.asset.AssetSource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190 D4 : les sections d'extension d'une definition, à la racine et dans les pièces, jugées par leur mod. */
class DefinitionSectionsTest {

    private static final String MODELE = "mymod:axion/models/pickup.glb";

    private static final String LOCATION = "mymod:axion/definitions/pickup.json";

    private static final String CORPS = "\"asset\": \"mymod:models/pickup.glb\", \"kind\": \"rigid_object\"";

    /** Une definition au schéma 10 : sections de « garage » à la racine et sur la deuxième pièce, et une libre. */
    private static final String PORTES = "{\"schema\": 10, " + CORPS + ", \"parts\": ["
            + "{\"name\": \"capot\"},"
            + "{\"name\": \"porte\", \"custom\": {\"garage:serrure\": {\"niveau\": 2}, \"autre\": true}}],"
            + " \"custom\": {\"garage\": [1, \"a\", null], \"libre\": 3}}";

    private static DefinitionRules regles(VehicleExtensions extensions) {
        return new DefinitionRules(true, Set.of(MODELE)::contains, false, CollisionGroupRegistry.empty(),
                PhysicsMaterials.empty(), TireProfiles.empty(), extensions);
    }

    private static VehicleExtensions garage(SectionValidator validator) {
        return VehicleExtensions.NONE.withSections(Map.of("garage", validator));
    }

    private static Definition lire(String json, VehicleExtensions extensions) throws DefinitionException {
        return DefinitionRegistry.read(LOCATION, json.getBytes(StandardCharsets.UTF_8), regles(extensions));
    }

    private static AssetSource source(String location, String json) {
        return new AssetSource() {
            @Override
            public List<String> list() {
                return List.of(location);
            }

            @Override
            public byte[] read(String path) {
                return json.getBytes(StandardCharsets.UTF_8);
            }
        };
    }

    @Test
    @DisplayName("D4 : au schéma 10 une pièce porte custom ; au schéma 9, la clé est refusée")
    void customDePieceAuSchemaDix() throws DefinitionException {
        lire(PORTES, VehicleExtensions.NONE);
        DefinitionException refus = assertThrows(DefinitionException.class,
                () -> lire(PORTES.replace("\"schema\": 10", "\"schema\": 9"), VehicleExtensions.NONE));
        assertEquals("$.parts[1].custom", refus.path());
    }

    @Test
    @DisplayName("D4 : le validateur d'un mod juge ses sections, racine puis pièces, et aucune autre")
    void leValidateurJugeSesSections() throws DefinitionException {
        List<DefinitionSection> vues = new ArrayList<>();
        lire(PORTES, garage(section -> {
            vues.add(section);
            return Optional.empty();
        }));
        assertEquals(2, vues.size(), vues.toString());
        assertEquals("mymod:pickup", vues.get(0).definitionId());
        assertEquals(Optional.empty(), vues.get(0).part());
        assertEquals("garage", vues.get(0).key());
        assertEquals(java.util.Arrays.asList(1.0, "a", null), vues.get(0).value());
        assertEquals(Optional.of("porte"), vues.get(1).part());
        assertEquals("garage:serrure", vues.get(1).key());
        assertEquals(Map.of("niveau", 2.0), vues.get(1).value());
    }

    @Test
    @DisplayName("D4 : une section refusée refuse la definition, en nommant le chemin, le mod et sa cause")
    void leValidateurRefuse() {
        DefinitionException refus = assertThrows(DefinitionException.class, () -> lire(PORTES,
                garage(section -> section.part().isPresent() ? Optional.of("niveau trop haut") : Optional.empty())));
        assertEquals("$.parts[1].custom[\"garage:serrure\"]", refus.path());
        assertTrue(refus.getMessage().contains("garage") && refus.getMessage().contains("niveau trop haut"),
                refus.getMessage());
    }

    @Test
    @DisplayName("D4 : les sections de la racine se jugent à tout schéma")
    void laRacineSeJugeAToutSchema() {
        DefinitionException refus = assertThrows(DefinitionException.class,
                () -> lire("{\"schema\": 1, " + CORPS + ", \"custom\": {\"garage\": 1}}",
                        garage(section -> Optional.of("non"))));
        assertEquals("$.custom.garage", refus.path());
    }

    @Test
    @DisplayName("D4 : un validateur qui lève ou ne répond rien refuse la definition sans arrêter le chargement")
    void unValidateurFautifRefuse() {
        DefinitionException leve = assertThrows(DefinitionException.class, () -> lire(PORTES, garage(section -> {
            throw new IllegalStateException("cassé");
        })));
        assertTrue(leve.getMessage().contains("garage") && leve.getMessage().contains("cassé"), leve.getMessage());
        DefinitionException rien = assertThrows(DefinitionException.class, () -> lire(PORTES, garage(section -> null)));
        assertTrue(rien.getMessage().contains("garage"), rien.getMessage());
        // Quelle que soit l'exception, et le lien qui casse ou la pile qui déborde d'un mod compilé contre une autre
        // version : le chargement des definitions continue.
        for (Throwable panne : new Throwable[] {new NullPointerException("vide"), new NoSuchMethodError("absente"),
                new StackOverflowError("récursion")}) {
            DefinitionException refus = assertThrows(DefinitionException.class, () -> lire(PORTES, garage(section -> {
                if (panne instanceof Error erreur) {
                    throw erreur;
                }
                throw (RuntimeException) panne;
            })), panne.toString());
            assertTrue(refus.getMessage().contains(panne.getMessage()), refus.getMessage());
        }
    }

    @Test
    @DisplayName("D4 : les sections d'un mod se relisent sur une definition acceptée, racine puis pièces")
    void lesSectionsSeRelisent() throws DefinitionException {
        Definition definition = lire(PORTES, VehicleExtensions.NONE);
        List<DefinitionSection> sections = DefinitionSections.of(definition, "garage");
        assertEquals(List.of("garage", "garage:serrure"), sections.stream().map(DefinitionSection::key).toList());
        assertEquals(List.of("autre"), DefinitionSections.of(definition, "autre").stream()
                .map(DefinitionSection::key).toList());
        assertEquals(List.of(), DefinitionSections.of(definition, "absent"));
    }

    @Test
    @DisplayName("CAP-42 : hors jeu, une section est dite non vérifiée, avec son chemin")
    void horsJeuAvertit() throws DefinitionException {
        DefinitionRegistry registry = DefinitionRegistry.load(source(LOCATION, PORTES),
                regles(VehicleExtensions.withoutCode()));
        assertTrue(registry.warnings().stream()
                .anyMatch(ligne -> ligne.contains("$.custom.garage") && ligne.contains("non vérifié")),
                registry.warnings().toString());
    }
}
