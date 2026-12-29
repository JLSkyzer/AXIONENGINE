package dev.axion.content;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.axion.api.content.BlockMaterialMapping;
import dev.axion.api.content.ContentKind;
import dev.axion.asset.AssetSource;
import dev.axion.definition.BlockMaterialMappings;
import dev.axion.definition.PhysicsMaterials;
import dev.axion.world.BlockMaterials;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ADR-162 D2, D3 : le registre du contenu enregistré par les mods. */
class ContentRegistryTest {

    @TempDir
    Path temp;

    private Function<String, Path> jar(String mod, Map<String, String> files) throws IOException {
        Path root = temp.resolve(mod);
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path path = root.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue(), StandardCharsets.UTF_8);
        }
        return relative -> {
            Path path = root.resolve(relative);
            return Files.exists(path) ? path : null;
        };
    }

    private static List<String> keys(Map<ContentKind, List<ContentRegistry.Entry>> resolved, ContentKind kind) {
        return resolved.get(kind).stream().map(ContentRegistry.Entry::key).toList();
    }

    @Test
    @DisplayName("ADR-162 D3 : un dossier du JAR devient le contenu du mod, dans son espace de noms")
    void unDossierDevientLeContenuDuMod() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        Function<String, Path> police = jar("policemod", Map.of(
                "axion/definitions/vehicules/patrouille.json", "{\"d\":1}",
                "axion/models/patrouille.glb", "glb",
                "axion/models/patrouille.png", "image ignorée",
                "axion/tires/route.json", "{}",
                "axion/physics_materials/acier.json", "{}",
                "axion/autre/ignore.json", "{}",
                "axion/definitions/note.txt", "ignoré"));
        try (ContentRegistry.Session session = registry.open("policemod", police)) {
            session.registerFolder("axion/");
        }
        Map<ContentKind, List<ContentRegistry.Entry>> resolved = registry.resolve();
        assertEquals(List.of("policemod:axion/definitions/vehicules/patrouille.json"),
                keys(resolved, ContentKind.DEFINITION));
        assertEquals(List.of("policemod:axion/models/patrouille.glb"), keys(resolved, ContentKind.MODEL));
        assertEquals(List.of("policemod:axion/tires/route.json"), keys(resolved, ContentKind.TIRE));
        assertEquals(List.of("policemod:axion/physics_materials/acier.json"),
                keys(resolved, ContentKind.PHYSICS_MATERIAL));
        ContentRegistry.Entry definition = resolved.get(ContentKind.DEFINITION).get(0);
        assertEquals("policemod", definition.owner());
        assertTrue(definition.source().contains("axion/definitions/vehicules/patrouille.json"));
        assertArrayEquals("{\"d\":1}".getBytes(StandardCharsets.UTF_8), definition.bytes());
        assertEquals(List.of(), registry.errors());
    }

    @Test
    @DisplayName("ADR-180 : des correspondances écrites en Java gardent la priorité de leurs étiquettes (R-1040)")
    void desCorrespondancesJavaGardentLaPrioriteDeLeursEtiquettes() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        Function<String, Path> mod = jar("mod", Map.of(
                "axion/physics_materials/laine.json", "{\"friction\": 0.9}",
                "axion/physics_materials/bois.json", "{\"friction\": 0.7}"));
        try (ContentRegistry.Session session = registry.open("mod", mod)) {
            session.registerFolder("axion/");
            // « wool » posée avant « logs » : l'ordre posé, et non l'ordre alphabétique, décide.
            session.registerBlockMaterials("sols", BlockMaterialMapping.builder()
                    .tag("minecraft:wool", "mod:laine")
                    .tag("minecraft:logs", "mod:bois")
                    .block("minecraft:oak_log", "mod:bois")
                    .cover("minecraft:snow")
                    .defaultMaterial("mod:bois")
                    .build());
        }
        Map<ContentKind, List<ContentRegistry.Entry>> resolved = registry.resolve();
        assertEquals(List.of("mod:axion/block_materials/sols.json"), keys(resolved, ContentKind.BLOCK_MATERIAL));
        BlockMaterialMappings.Result result = BlockMaterialMappings.load(
                source(resolved.get(ContentKind.BLOCK_MATERIAL)),
                PhysicsMaterials.load(source(resolved.get(ContentKind.PHYSICS_MATERIAL))));

        assertEquals(List.of(), result.refusals());
        BlockMaterials mapping = result.mapping();
        assertEquals("mod:laine", mapping.resolve("minecraft:x", List.of("minecraft:logs", "minecraft:wool")).id());
        assertEquals("mod:bois", mapping.resolve("minecraft:oak_log", List.of("minecraft:wool")).id());
        assertEquals("mod:bois", mapping.resolve("minecraft:stone", List.of()).id());
        assertTrue(mapping.covers("minecraft:snow"));
        assertEquals(List.of(), registry.errors());
    }

    @Test
    @DisplayName("ADR-180 : les correspondances d'exemple écrites en Java disent ce que dit leur fichier")
    void lesCorrespondancesDExempleSEcriventEnJava() throws IOException {
        String fichier = Files.readString(Path.of(System.getProperty("axion.repo.dir"), "content", "examples",
                "axion", "block_materials", "base.json"), StandardCharsets.UTF_8);
        var lu = JsonParser.parseString(fichier).getAsJsonObject();
        BlockMaterialMapping.Builder builder = BlockMaterialMapping.builder()
                .defaultMaterial(lu.get("default").getAsString());
        lu.getAsJsonObject("by_tag").entrySet().forEach(e -> builder.tag(e.getKey(), e.getValue().getAsString()));
        lu.getAsJsonObject("by_block").entrySet().forEach(e -> builder.block(e.getKey(), e.getValue().getAsString()));
        lu.getAsJsonArray("cover").forEach(e -> builder.cover(e.getAsString()));

        var ecrit = JsonParser.parseString(new String(ContentRegistry.mappingBytes(builder.build()),
                StandardCharsets.UTF_8)).getAsJsonObject();

        assertEquals(lu, ecrit, "aucun champ du fichier ne manque au constructeur");
        assertEquals(List.copyOf(lu.getAsJsonObject("by_tag").keySet()),
                List.copyOf(ecrit.getAsJsonObject("by_tag").keySet()), "les étiquettes dans le même ordre");
    }

    /** {@return des entrées résolues, lues comme le runtime les lit} */
    private static AssetSource source(List<ContentRegistry.Entry> entries) {
        return new AssetSource() {
            @Override
            public List<String> list() {
                return entries.stream().map(ContentRegistry.Entry::key).toList();
            }

            @Override
            public byte[] read(String path) {
                return entries.stream().filter(e -> e.key().equals(path)).findFirst().orElseThrow().bytes();
            }
        };
    }

    @Test
    @DisplayName("ADR-162 D3 : une même clé déclarée deux fois est refusée, en nommant les deux sources")
    void unDoublonEstRefuseEnNommantLesDeuxSources() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        Function<String, Path> mod = jar("mod", Map.of(
                "a/definitions/x.json", "{\"premier\":1}",
                "b/definitions/x.json", "{\"second\":1}"));
        try (ContentRegistry.Session session = registry.open("mod", mod)) {
            session.registerFolder("a");
            session.registerFolder("b");
        }
        Map<ContentKind, List<ContentRegistry.Entry>> resolved = registry.resolve();
        assertArrayEquals("{\"premier\":1}".getBytes(StandardCharsets.UTF_8),
                resolved.get(ContentKind.DEFINITION).get(0).bytes());
        assertEquals(1, registry.errors().size());
        String error = registry.errors().get(0);
        assertTrue(error.contains("doublon") && error.contains("a/definitions/x.json")
                && error.contains("b/definitions/x.json"), error);
    }

    @Test
    @DisplayName("ADR-190 D4 : un mod valide ses sections une fois ; un second validateur est refusé et consigné")
    void unModValideSesSections() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        try (ContentRegistry.Session session = registry.open("mod", jar("mod", Map.of()))) {
            session.registerDefinitionSection(section -> java.util.Optional.empty());
            session.registerDefinitionSection(section -> java.util.Optional.of("second"));
        }
        assertEquals(java.util.Optional.empty(), registry.extensions().sectionValidator("mod").orElseThrow()
                .refusal(new dev.axion.api.content.DefinitionSection("mod:x", java.util.Optional.empty(), "mod", 1.0)));
        assertTrue(registry.extensions().sectionValidator("autre").isEmpty());
        assertEquals(1, registry.errors().size());
        assertTrue(registry.errors().get(0).contains("doublon"), registry.errors().get(0));
    }

    @Test
    @DisplayName("ADR-190 D1 : une source d'un mod porte son espace de noms ; un doublon est refusé et consigné")
    void unModEnregistreSesSources() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        try (ContentRegistry.Session session = registry.open("mod", jar("mod", Map.of()))) {
            session.registerSource("usure", view -> 1.0);
            session.registerSource("usure", view -> 2.0);
        }
        assertEquals("mod", registry.extensions().addonSource("mod:usure").orElseThrow().owner());
        assertTrue(registry.extensions().addonSource("mod:autre").isEmpty());
        assertEquals(1, registry.errors().size());
        assertTrue(registry.errors().get(0).contains("doublon"), registry.errors().get(0));
    }

    @Test
    @DisplayName("ADR-190 D2 : un canal d'un mod porte son espace de noms ; un doublon est refusé et consigné")
    void unModEnregistreSesCanaux() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        dev.axion.api.content.ChannelSink premier = output -> { };
        try (ContentRegistry.Session session = registry.open("mod", jar("mod", Map.of()))) {
            session.registerChannel("fumee", premier);
            session.registerChannel("fumee", output -> { });
            assertThrows(IllegalArgumentException.class, () -> session.registerChannel("Pas Un Nom", premier));
        }
        assertEquals(premier, registry.extensions().addonChannel("mod:fumee").orElseThrow().sink(),
                "le premier enregistrement reste");
        assertEquals("mod", registry.extensions().addonChannel("mod:fumee").orElseThrow().owner());
        assertTrue(registry.extensions().addonChannel("mod:autre").isEmpty());
        assertEquals(1, registry.errors().size());
        assertTrue(registry.errors().get(0).contains("doublon"), registry.errors().get(0));
    }

    @Test
    @DisplayName("ADR-191 D7 : les écouteurs de la qualité sont gardés avec leur mod, dans l'ordre")
    void lesEcouteursDeLaQualiteSontGardesAvecLeurMod() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        dev.axion.api.quality.QualityListener premier = (profile, cause) -> { };
        dev.axion.api.quality.QualityListener second = (profile, cause) -> { };
        try (ContentRegistry.Session session = registry.open("garage", jar("garage", Map.of()))) {
            session.registerQualityListener(premier);
            session.registerQualityListener(second);
            assertThrows(NullPointerException.class, () -> session.registerQualityListener(null));
        }
        assertEquals(List.of(new ContentRegistry.ListenerEntry<>("garage", premier),
                new ContentRegistry.ListenerEntry<>("garage", second)), registry.qualityListeners());
        assertEquals(List.of(), registry.errors());
    }

    @Test
    @DisplayName("T-1512 : les écouteurs du dommage et les autorisateurs des commandes sont gardés avec leur mod, dans l'ordre")
    void lesEcouteursDuDommageEtLesAutorisateurs() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        dev.axion.api.damage.DamageListener juge = new dev.axion.api.damage.DamageListener() { };
        dev.axion.api.damage.DamageListener suit = new dev.axion.api.damage.DamageListener() { };
        dev.axion.api.content.CommandAuthorizer rangs = (source, command) -> java.util.Optional.of(true);
        try (ContentRegistry.Session session = registry.open("armes", jar("armes", Map.of()))) {
            session.registerDamageListener(juge);
            session.registerDamageListener(suit);
            session.registerCommandAuthorizer(rangs);
            assertThrows(NullPointerException.class, () -> session.registerDamageListener(null));
            assertThrows(NullPointerException.class, () -> session.registerCommandAuthorizer(null));
        }
        assertEquals(List.of(new ContentRegistry.ListenerEntry<>("armes", juge),
                new ContentRegistry.ListenerEntry<>("armes", suit)), registry.damageListeners());
        assertEquals(List.of(new ContentRegistry.ListenerEntry<>("armes", rangs)), registry.commandAuthorizers());
        assertEquals(List.of(), registry.errors());
    }

    @Test
    @DisplayName("ADR-190 D3 : un mod fait envoyer ses données, sous son identifiant ; un second écouteur est refusé et consigné")
    void unModFaitEnvoyerSesDonnees() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        dev.axion.api.assembly.SyncedDataListener premier = (assembly, data) -> { };
        try (ContentRegistry.Session session = registry.open("garage", jar("garage", Map.of()))) {
            session.registerSyncedData(premier);
            session.registerSyncedData((assembly, data) -> { });
            assertThrows(NullPointerException.class, () -> session.registerSyncedData(null));
        }
        try (ContentRegistry.Session session = registry.open("autre", jar("autre", Map.of()))) {
            session.registerSyncedData((assembly, data) -> { });
        }
        assertEquals(List.of("autre", "garage"),
                registry.syncedDataListeners().stream().map(entree -> entree.modId()).sorted().toList());
        assertEquals(premier, registry.syncedDataListeners().stream()
                .filter(entree -> entree.modId().equals("garage")).findFirst().orElseThrow().listener(),
                "le premier enregistrement reste");
        assertEquals(1, registry.errors().size());
        assertTrue(registry.errors().get(0).contains("doublon"), registry.errors().get(0));
    }

    @Test
    @DisplayName("ADR-162 D3 : un mod remplace explicitement l'entrée d'un autre, et la trace nomme les deux")
    void unModRemplaceLEntreeDUnAutre() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        try (ContentRegistry.Session axion = registry.open("axion",
                jar("axion", Map.of("axion/definitions/example/buggy.json", "{\"original\":1}")))) {
            axion.registerFolder("axion");
        }
        try (ContentRegistry.Session pack = registry.open("monpack",
                jar("monpack", Map.of("remplace/buggy.json", "{\"nouveau\":1}")))) {
            pack.replace(ContentKind.DEFINITION, "axion:example/buggy", "remplace/buggy.json");
        }
        ContentRegistry.Entry entry = registry.resolve().get(ContentKind.DEFINITION).get(0);
        assertEquals("axion:axion/definitions/example/buggy.json", entry.key());
        assertEquals("monpack", entry.owner());
        assertTrue(entry.source().contains("remplace l'entrée de axion"), entry.source());
        assertArrayEquals("{\"nouveau\":1}".getBytes(StandardCharsets.UTF_8), entry.bytes());
        assertEquals(List.of(), registry.errors());
    }

    @Test
    @DisplayName("ADR-162 D3 : deux mods qui remplacent la même entrée sont refusés tous les deux")
    void deuxRemplacementsDeLaMemeEntreeSontRefuses() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        try (ContentRegistry.Session axion = registry.open("axion",
                jar("axion", Map.of("axion/tires/route.json", "{\"original\":1}")))) {
            axion.registerFolder("axion");
        }
        for (String mod : List.of("un", "deux")) {
            try (ContentRegistry.Session session = registry.open(mod, jar(mod, Map.of("p.json", "{\"" + mod + "\":1}")))) {
                session.replace(ContentKind.TIRE, "axion:route", "p.json");
            }
        }
        ContentRegistry.Entry entry = registry.resolve().get(ContentKind.TIRE).get(0);
        assertEquals("axion", entry.owner(), "l'original reste");
        String error = registry.errors().get(0);
        assertTrue(error.contains("plusieurs mods") && error.contains("un") && error.contains("deux"), error);
    }

    @Test
    @DisplayName("ADR-162 D3 : une cible de remplacement inconnue, ou un dossier absent, est consigné sans lever")
    void lesErreursDeContenuSontConsignees() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        try (ContentRegistry.Session session = registry.open("mod", jar("mod", Map.of("p.json", "{}")))) {
            session.registerFolder("absent/");
            session.replace(ContentKind.DEFINITION, "axion:inexistante", "p.json");
        }
        registry.resolve();
        List<String> errors = registry.errors();
        assertEquals(2, errors.size(), errors.toString());
        assertTrue(errors.get(0).contains("absent"), errors.get(0));
        assertTrue(errors.get(1).contains("axion:axion/definitions/inexistante.json"), errors.get(1));
    }

    @Test
    @DisplayName("ADR-162 D3 : un mod ne se remplace pas lui-même, ni n'écrit hors de son JAR")
    void lesAppelsInvalidesLevent() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        ContentRegistry.Session session = registry.open("mod", jar("mod", Map.of("p.json", "{}")));
        assertThrows(IllegalArgumentException.class,
                () -> session.replace(ContentKind.DEFINITION, "mod:x", "p.json"));
        assertThrows(IllegalArgumentException.class, () -> session.registerFolder("../ailleurs"));
        assertThrows(IllegalArgumentException.class, () -> session.registerFolder("/racine"));
        assertThrows(IllegalArgumentException.class, () -> session.registerFolder(""));
        assertThrows(IllegalArgumentException.class,
                () -> session.replace(ContentKind.DEFINITION, "pas-un-identifiant", "p.json"));
        assertThrows(IllegalArgumentException.class, () -> registry.open("Mod Majuscule", r -> null));
    }

    @Test
    @DisplayName("ADR-162 D3 : un registraire n'est valable que pendant l'appel de son fournisseur")
    void unRegistraireFermeLeve() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        ContentRegistry.Session session = registry.open("mod", jar("mod", Map.of("axion/tires/a.json", "{}")));
        session.close();
        assertThrows(IllegalStateException.class, () -> session.registerFolder("axion"));
        assertThrows(IllegalStateException.class,
                () -> session.replace(ContentKind.TIRE, "autre:a", "axion/tires/a.json"));
    }

    @Test
    @DisplayName("ADR-139 : un voisin de modèle au-delà de la limite est consigné, pas retenu")
    void unVoisinTropGrosEstConsigne() throws IOException {
        ContentRegistry registry = new ContentRegistry(4);
        try (ContentRegistry.Session session = registry.open("mod", jar("mod", Map.of(
                "axion/models/a.glb", "glb volumineux mais source",
                "axion/models/a.bin", "voisin trop gros")))) {
            session.registerFolder("axion");
        }
        assertEquals(List.of("mod:axion/models/a.glb"), keys(registry.resolve(), ContentKind.MODEL));
        assertTrue(registry.errors().get(0).contains("a.bin"), registry.errors().toString());
    }

    @Test
    @DisplayName("ADR-162 D2 : la source enregistrée rend les clés et le contenu aux registres")
    void laSourceEnregistreeRendLesCles() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        try (ContentRegistry.Session session = registry.open("mod",
                jar("mod", Map.of("axion/definitions/b.json", "{\"b\":1}", "axion/definitions/a.json", "{}")))) {
            session.registerFolder("axion");
        }
        RegisteredSource source = new RegisteredSource(registry.resolve().get(ContentKind.DEFINITION));
        assertEquals(List.of("mod:axion/definitions/a.json", "mod:axion/definitions/b.json"), source.list());
        assertArrayEquals("{\"b\":1}".getBytes(StandardCharsets.UTF_8), source.read("mod:axion/definitions/b.json"));
        assertTrue(source.ownerOf("mod:axion/definitions/a.json").startsWith("mod ("));
        assertThrows(IOException.class, () -> source.read("mod:axion/definitions/c.json"));
    }

    @Test
    @DisplayName("ADR-167 D1, D9 : un contrôleur et un paramètre s'enregistrent dans l'espace de noms du mod ; un doublon"
            + " est consigné ; un nom ou une base invalides lèvent")
    void controleursEtParametres() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        dev.axion.api.vehicle.VehicleController rien = (vue, sortie) -> { };
        dev.axion.api.assembly.Parameters.Range zeroATrois = new dev.axion.api.assembly.Parameters.Range(0, true, 3, true);
        try (ContentRegistry.Session session = registry.open("turbo", jar("turbo", Map.of("p.json", "{}")))) {
            session.registerController("gestion", rien);
            session.registerController("gestion", (vue, sortie) -> { });
            session.registerParameter("pression_max", "bar", 1.2, zeroATrois);
            session.registerParameter("pression_max", "bar", 1.0, zeroATrois);
            assertThrows(IllegalArgumentException.class, () -> session.registerController("Gestion", rien));
            assertThrows(IllegalArgumentException.class, () -> session.registerParameter("p", "", 4, zeroATrois),
                    "une base hors de sa limite");
            assertThrows(IllegalArgumentException.class,
                    () -> session.registerParameter("p", "", Double.NaN, zeroATrois));
        }
        dev.axion.definition.VehicleExtensions extensions = registry.extensions();
        assertTrue(extensions.controller("turbo:gestion").orElseThrow().controller() == rien, "le premier reste");
        assertEquals("turbo", extensions.controller("turbo:gestion").orElseThrow().owner());
        assertEquals(List.of(1.2), extensions.parametersFor(List.of("turbo:gestion")).stream()
                .map(dev.axion.definition.VehicleExtensions.Parameter::base).toList());
        assertEquals(2, registry.errors().size(), "deux doublons consignés : " + registry.errors());
        assertTrue(registry.errors().get(0).contains("turbo:gestion"));
    }

    @Test
    @DisplayName("ADR-170 D6 : un widget s'enregistre dans l'espace de noms du mod ; un doublon est consigné ; un nom"
            + " invalide lève")
    void widgets() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        dev.axion.api.hud.DashboardWidget rien = (toile, vue) -> { };
        try (ContentRegistry.Session session = registry.open("cadrans", jar("cadrans", Map.of("p.json", "{}")))) {
            session.registerDashboardWidget("compte_tours", rien);
            session.registerDashboardWidget("compte_tours", (toile, vue) -> { });
            assertThrows(IllegalArgumentException.class, () -> session.registerDashboardWidget("Compte", rien));
        }
        dev.axion.definition.VehicleExtensions.Widget widget =
                registry.extensions().widget("cadrans:compte_tours").orElseThrow();
        assertTrue(widget.widget() == rien, "le premier reste");
        assertEquals("cadrans", widget.owner());
        assertEquals(1, registry.errors().size(), "un doublon consigné : " + registry.errors());
        assertTrue(registry.errors().get(0).contains("cadrans:compte_tours"));
    }
}
