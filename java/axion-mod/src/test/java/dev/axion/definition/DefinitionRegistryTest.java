package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.asset.AssetSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-281 — C-27 : schéma versionné, champs obligatoires, refus individuel. */
class DefinitionRegistryTest {

    private static final String PICKUP = "mymod:axion/models/pickup.glb";

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of(PICKUP)::contains);

    /** Sources simulées, dans l'ordre où le test les ajoute. */
    private static final class FakeSource implements AssetSource {
        private final Map<String, byte[]> files = new LinkedHashMap<>();

        FakeSource put(String path, String content) {
            files.put(path, content.getBytes(StandardCharsets.UTF_8));
            return this;
        }

        @Override
        public List<String> list() {
            return List.copyOf(files.keySet());
        }

        @Override
        public byte[] read(String path) throws IOException {
            return files.get(path);
        }
    }

    private static Definition read(String json) throws DefinitionException {
        return DefinitionRegistry.read(
                "mymod:axion/definitions/pickup.json",
                json.getBytes(StandardCharsets.UTF_8),
                RULES);
    }

    private static DefinitionException refus(String json) {
        return assertThrows(DefinitionException.class, () -> read(json));
    }

    @Test
    @DisplayName("T-281 : asset et kind suffisent (R-1781)")
    void assetEtKindSuffisent() throws DefinitionException {
        Definition definition = read(
                "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"vehicle\"}");
        assertEquals("mymod:pickup", definition.id());
        assertEquals(PICKUP, definition.asset());
        assertEquals(AssemblyKind.VEHICLE, definition.kind());
        assertEquals(64, definition.sha256().length());
    }

    @Test
    @DisplayName("T-281 : schema absent ou mal typé → E-7001, version inconnue → E-7003")
    void versionDeSchema() {
        String suite = ", \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"vehicle\"}";

        assertEquals(DefinitionException.INVALID,
                refus("{\"asset\": \"mymod:models/pickup.glb\", \"kind\": \"vehicle\"}").code());
        assertEquals(DefinitionException.INVALID, refus("{\"schema\": \"1\"" + suite).code());
        assertEquals(DefinitionException.INVALID, refus("{\"schema\": 1.5" + suite).code());

        DefinitionException inconnu = refus("{\"schema\": 23" + suite);
        assertEquals(DefinitionException.UNKNOWN_SCHEMA, inconnu.code());
        assertEquals("E-7003", inconnu.codeName());
        assertEquals("$.schema", inconnu.path());
    }

    @Test
    @DisplayName("T-281 : asset désigne un modèle découvert, espace de noms explicite")
    void referenceAuModele() {
        String debut = "{\"schema\": 1, \"kind\": \"vehicle\", \"asset\": ";
        assertTrue(refus(debut + "\"mymod:models/absent.glb\"}").getMessage()
                .contains("mymod:axion/models/absent.glb"));
        assertEquals("$.asset", refus(debut + "\"models/pickup.glb\"}").path());
        assertTrue(refus(debut + "\"mymod:axion/models/pickup.glb\"}").getMessage()
                .contains("mymod:models/pickup.glb"));
        assertEquals("$.asset", refus(debut + "\"MyMod:models/pickup.glb\"}").path());
        assertEquals("$.asset", refus(debut + "42}").path());
    }

    @Test
    @DisplayName("T-281 : kind connu, en minuscules, et module véhicules actif")
    void genreDAssembly() throws DefinitionException {
        String debut = "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": ";

        assertEquals("$.kind", refus(debut + "\"tank\"}").path());
        // ADR-109 : la graphie du DM n'est pas celle du JSON.
        assertEquals("$.kind", refus(debut + "\"VEHICLE\"}").path());
        assertEquals(AssemblyKind.RIGID_OBJECT, read(debut + "\"rigid_object\"}").kind());

        DefinitionRules sansVehicules = new DefinitionRules(false, RULES.assetExists());
        DefinitionException refus = assertThrows(DefinitionException.class,
                () -> DefinitionRegistry.read(
                        "mymod:axion/definitions/pickup.json",
                        (debut + "\"vehicle\"}").getBytes(StandardCharsets.UTF_8),
                        sansVehicules));
        assertTrue(refus.getMessage().contains("modules.vehicles"));
    }

    @Test
    @DisplayName("T-281 : une definition refusée n'empêche pas les autres (R-580)")
    void refusIndividuel() {
        FakeSource source = new FakeSource()
                .put("mymod:axion/definitions/a.json",
                        "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"visual\"}")
                .put("mymod:axion/definitions/b.json", "{\"schema\": 23}")
                .put("mymod:axion/definitions/c.json",
                        "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"static\"}");

        DefinitionRegistry registry = DefinitionRegistry.load(source, RULES);

        assertEquals(List.of("mymod:a", "mymod:c"), registry.ids());
        assertEquals(1, registry.refusals().size());
        assertTrue(registry.refusals().get(0).startsWith("E-7003 mymod:axion/definitions/b.json"),
                registry.refusals().get(0));
    }

    @Test
    @DisplayName("ADR-166 D2 : la cause d'un refus se lit par l'identifiant de la definition, compilation comprise")
    void refusParIdentifiant() {
        FakeSource source = new FakeSource()
                .put("mymod:axion/definitions/a.json",
                        "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"visual\"}")
                .put("mymod:axion/definitions/b.json", "{\"schema\": 9}");

        DefinitionRegistry registry = DefinitionRegistry.load(source, RULES);

        assertEquals(registry.refusals().get(0), registry.refusal("mymod:b").orElseThrow());
        assertTrue(registry.refusal("mymod:a").isEmpty(), "une definition chargée n'a pas de refus");
        assertTrue(registry.refusal("mymod:inconnue").isEmpty(), "une definition inconnue n'a pas de refus");

        // Refusée ensuite par sa compilation (ADR-156 D5) : elle quitte le registre, et sa cause s'y lit.
        DefinitionRegistry effectif = registry.without(new java.util.TreeMap<>(
                Map.of("mymod:a", "E-3002 mymod:a — noeud « roue » absent du modèle")));
        assertTrue(effectif.get("mymod:a").isEmpty());
        assertEquals("E-3002 mymod:a — noeud « roue » absent du modèle", effectif.refusal("mymod:a").orElseThrow());
        assertEquals(registry.refusals().get(0), effectif.refusal("mymod:b").orElseThrow());
    }

    @Test
    @DisplayName("T-281 : l'empreinte ne dépend que du contenu, pas de l'ordre des packs")
    void empreinteDeRegistry() {
        String a = "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"visual\"}";
        String b = "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"static\"}";

        DefinitionRegistry une = DefinitionRegistry.load(new FakeSource()
                .put("mymod:axion/definitions/a.json", a)
                .put("mymod:axion/definitions/b.json", b), RULES);
        DefinitionRegistry deux = DefinitionRegistry.load(new FakeSource()
                .put("mymod:axion/definitions/b.json", b)
                .put("mymod:axion/definitions/a.json", a), RULES);
        DefinitionRegistry modifiee = DefinitionRegistry.load(new FakeSource()
                .put("mymod:axion/definitions/a.json", a.replace("visual", "character"))
                .put("mymod:axion/definitions/b.json", b), RULES);

        assertEquals(une.fingerprint(), deux.fingerprint());
        assertNotEquals(une.fingerprint(), modifiee.fingerprint());
        assertNotEquals(une.fingerprint(), DefinitionRegistry.empty().fingerprint());
    }

    @Test
    @DisplayName("T-281 : une ressource hors d'axion/definitions n'est pas une definition")
    void identifiant() throws DefinitionException {
        assertEquals("mymod:vehicles/pickup",
                DefinitionRegistry.idOf("mymod:axion/definitions/vehicles/pickup.json"));
        assertThrows(DefinitionException.class,
                () -> DefinitionRegistry.idOf("mymod:axion/models/pickup.json"));
        assertThrows(DefinitionException.class,
                () -> DefinitionRegistry.idOf("mymod:axion/definitions/.json"));
    }

    @Test
    @DisplayName("T-281 : la definition acceptée ne se modifie pas de l'extérieur")
    void documentImmuable() throws DefinitionException {
        Definition definition = read(
                "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"visual\"}");
        definition.root().addProperty("kind", "vehicle");
        assertEquals("visual", definition.root().get("kind").getAsString());
    }

    @Test
    @DisplayName("ADR-134 : une definition de démonstration ne se charge que si content.examples est vrai")
    void lesExemplesSuiventContentExamples() {
        String caisse = "axion:axion/models/example/crate.glb";
        java.util.function.Predicate<String> modeles = Set.of(PICKUP, caisse)::contains;
        FakeSource source = new FakeSource()
                .put("mymod:axion/definitions/pickup.json",
                        "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"vehicle\"}")
                .put("axion:axion/definitions/example/crate.json",
                        "{\"schema\": 1, \"asset\": \"axion:models/example/crate.glb\", \"kind\": \"vehicle\"}")
                // Un pack tiers peut ranger les siennes dans un dossier example/ : elles
                // ne sont pas celles du mod, l'option ne les touche pas.
                .put("mymod:axion/definitions/example/pickup.json",
                        "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"vehicle\"}");

        DefinitionRegistry sans = DefinitionRegistry.load(source, new DefinitionRules(true, modeles));
        assertEquals(2, sans.size(), "défaut de la release : sans les exemples");
        assertTrue(sans.refusals().isEmpty(), "désactivée, une definition n'est pas fautive");

        DefinitionRegistry avec =
                DefinitionRegistry.load(source, new DefinitionRules(true, modeles, true));
        assertEquals(3, avec.size());
        assertTrue(avec.refusals().isEmpty(), avec.refusals().toString());
    }

    @Test
    @DisplayName("ADR-174 D6 : une action ou une interaction d'un mod se nomme ; absente, elle avertit sans refuser,"
            + " et son mod devient exigé")
    void lesActionsEtInteractionsDesMods() {
        VehicleExtensions extensions = new VehicleExtensions(java.util.Map.of(), java.util.Map.of()).withHandlers(
                java.util.Map.of("cadrans:bip", new VehicleExtensions.Handler("cadrans:bip", "cadrans",
                        (dev.axion.api.assembly.ActionHandler) (a, p, j) -> {})),
                java.util.Map.of("coffres:open_container", new VehicleExtensions.Handler("coffres:open_container",
                        "coffres", (dev.axion.api.assembly.InteractionHandler) (a, n, j, p) -> true)));
        DefinitionRules regles = new DefinitionRules(true, Set.of(PICKUP)::contains, false,
                CollisionGroupRegistry.empty(), PhysicsMaterials.empty(), TireProfiles.empty(), extensions);
        FakeSource source = new FakeSource().put("mymod:axion/definitions/pickup.json",
                "{\"schema\": 7, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"rigid_object\","
                        + " \"interaction\": [{\"node\": \"d\", \"action\": \"open_container\", \"actions\":"
                        + " [{\"cadrans:bip\": {\"fort\": true}}, {\"cadrans:absente\": {}}]},"
                        + " {\"node\": \"e\", \"action\": \"leviers:levier\", \"parameters\": {\"course\": 3}}]}");
        DefinitionRegistry registry = DefinitionRegistry.load(source, regles);
        assertEquals(1, registry.size(), registry.refusals().toString());
        assertEquals(List.of("mymod:axion/definitions/pickup.json — $.interaction[0].actions[1] : action"
                + " « cadrans:absente » : aucun mod ne l'enregistre, elle ne fera rien (ADR-174 D6)",
                "mymod:axion/definitions/pickup.json — $.interaction[1].action : interaction « leviers:levier » :"
                + " aucun mod ne l'enregistre, elle ne fera rien (ADR-174 D6)"), registry.warnings());
        assertEquals(new java.util.TreeSet<>(List.of("cadrans", "coffres")), registry.controllerOwners(),
                "les mods de l'action et du conteneur délégué sont exigés");
        Seating.Interaction levier = DefinitionRegistry.load(source, regles).get("mymod:pickup").map(definition ->
                Seating.of(definition.root(), DefinitionChecker.assetReferences(definition.root()), new int[] {0, 1}))
                .orElseThrow().interactions().get(1);
        assertEquals(Seating.Action.ADDON, levier.action());
        assertEquals("leviers:levier", levier.handler());
        assertEquals(java.util.Map.of("course", 3.0), levier.parameters());
    }

    @Test
    @DisplayName("R-1785 : render.shadow et render.decals sont acceptés, et avertis tant qu'ils ne sont pas livrés")
    void lesOmbresEtDecalsPasEncoreLivres() {
        FakeSource source = new FakeSource()
                .put("mymod:axion/definitions/ombre.json", "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\","
                        + " \"kind\": \"vehicle\", \"render\": {\"shadow\": \"map\", \"decals\": true,"
                        + " \"lod_bias\": 1, \"max_distance\": 40}}")
                .put("mymod:axion/definitions/pickup.json", "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\","
                        + " \"kind\": \"vehicle\", \"render\": {\"shadow\": \"contact\", \"decals\": false}}")
                .put("mymod:axion/definitions/sans.json", "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\","
                        + " \"kind\": \"vehicle\", \"render\": {\"shadow\": \"none\"}}");

        DefinitionRegistry registry = DefinitionRegistry.load(source, RULES);

        assertEquals(3, registry.size(), registry.refusals().toString());
        assertEquals(List.of(
                "mymod:axion/definitions/ombre.json — $.render.shadow : « map » : pas encore livré (M9), sans effet",
                "mymod:axion/definitions/ombre.json — $.render.decals : pas encore livré (M9), sans effet",
                "mymod:axion/definitions/pickup.json — $.render.shadow : « contact » : pas encore livré (M9), sans effet"),
                registry.warnings());
    }

    @Test
    @DisplayName("ADR-216, Q2 : avant le schéma 21, animations.drives_joint est accepté et averti : rien ne l'exécute (R-932)")
    void drivesJointNEstPasExecuteAvantLeSchemaVingtEtUn() {
        FakeSource source = new FakeSource().put("mymod:axion/definitions/porte.json",
                "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"articulated\","
                        + " \"joints\": [{\"name\": \"gond\", \"type\": \"revolute\", \"a\": \"c\","
                        + " \"b_node\": \"porte\", \"axis\": [0, 1, 0]}],"
                        + " \"bodies\": [{\"name\": \"c\", \"root_node\": \"c\"}],"
                        + " \"parts\": [{\"name\": \"porte\", \"root_node\": \"porte\"}],"
                        + " \"animations\": {\"ouvrir\": {\"clip\": \"ouvrir\", \"drives_joint\": \"gond\"}}}");

        DefinitionRegistry registry = DefinitionRegistry.load(source, RULES);

        assertEquals(1, registry.size(), registry.refusals().toString());
        assertEquals(List.of("mymod:axion/definitions/porte.json — $.animations.ouvrir.drives_joint : « gond » :"
                + " le schéma 21 l'exécute (R-932) ; à ce schéma, l'animation ne mène pas le joint"), registry.warnings());
    }

    @Test
    @DisplayName("R-1032 : un matériau non déclaré avertit, avec son chemin ; la definition reste acceptée")
    void unMateriauNonDeclareAvertit() {
        PhysicsMaterials materiaux = PhysicsMaterials.load(new FakeSource()
                .put("mymod:axion/physics_materials/steel.json", "{\"density\": 7850}"));
        DefinitionRules regles = new DefinitionRules(true, Set.of(PICKUP)::contains, false,
                CollisionGroupRegistry.empty(), materiaux);
        FakeSource source = new FakeSource().put("mymod:axion/definitions/pickup.json",
                "{\"schema\": 1, \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"rigid_object\","
                        + " \"parts\": [{\"name\": \"a\", \"root_node\": \"a\", \"material\": \"mymod:steel\"},"
                        + " {\"name\": \"b\", \"root_node\": \"b\", \"material\": \"mymod:titane\"}]}");

        DefinitionRegistry registry = DefinitionRegistry.load(source, regles);
        assertEquals(1, registry.size(), registry.refusals().toString());
        assertEquals(List.of("mymod:axion/definitions/pickup.json — $.parts[1].material : matériau"
                + " « mymod:titane » non déclaré ; l'acier générique en tient lieu (R-1032)"),
                registry.warnings());
        assertTrue(DefinitionRegistry.load(source, new DefinitionRules(true, Set.of(PICKUP)::contains, false,
                CollisionGroupRegistry.empty(), PhysicsMaterials.load(new FakeSource()
                        .put("mymod:axion/physics_materials/steel.json", "{}")
                        .put("mymod:axion/physics_materials/titane.json", "{}")))).warnings().isEmpty());
    }
}
