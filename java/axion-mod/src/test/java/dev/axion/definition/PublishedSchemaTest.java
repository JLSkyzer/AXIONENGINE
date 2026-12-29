package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.asset.AssetSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T-284 — R-1783 : le schéma publié est celui du validateur, et les definitions
 * du dépôt le respectent.
 */
class PublishedSchemaTest {

    /** L'espace de noms du contenu du dépôt : celui d'AXION, qui l'enregistre (ADR-162 D3). */
    private static final String NAMESPACE = "axion";

    /**
     * Les contrôleurs de véhicule que le contenu de développement enregistre ({@code ControleursDeTest}, ADR-167 D9),
     * et la source du mod témoin : du code, qu'aucun fichier ne déclare. Le serveur les tient de leur
     * enregistrement ; ce parcours, qui ne lit que des fichiers, les reçoit d'ici. Une fiche du dépôt qui en nommerait
     * un autre est refusée, comme en jeu.
     */
    private static final VehicleExtensions CODE_DE_TEST = new VehicleExtensions(Map.of(
            "axion:test/propulsion", new VehicleExtensions.Controller("axion:test/propulsion", NAMESPACE,
                    (vue, sortie) -> { }),
            "axion:test/compteur", new VehicleExtensions.Controller("axion:test/compteur", NAMESPACE,
                    (vue, sortie) -> { }),
            "axion:test/adherence", new VehicleExtensions.Controller("axion:test/adherence", NAMESPACE,
                    (vue, sortie) -> { }),
            // ADR-204 D7 : le contrôleur qui tient le bras de test/bras_tenu.
            "axion:test/maintien", new VehicleExtensions.Controller("axion:test/maintien", NAMESPACE,
                    (vue, sortie) -> { }),
            // ADR-204, tranche 5 : celui qui tient l'altitude de test/engin_volant.
            "axion:test/stationnaire", new VehicleExtensions.Controller("axion:test/stationnaire", NAMESPACE,
                    (vue, sortie) -> { })),
            Map.of())
            // La source que le mod temoin enregistre et que sa buggy electrique nomme (ADR-190 D1).
            .withAddonSources(Map.of("example_addon:kinetic_energy", new VehicleExtensions.SourceEntry(
                    "example_addon:kinetic_energy", "example_addon", vue -> 0.0)))
            // Les canaux du contenu de test et du mod témoin (ADR-190 D2).
            .withAddonChannels(Map.of("axion:test/canal",
                    new VehicleExtensions.ChannelEntry("axion:test/canal", "axion", sortie -> { }),
                    "example_addon:exhaust",
                    new VehicleExtensions.ChannelEntry("example_addon:exhaust", "example_addon", sortie -> { })));

    /** Répertoires sans definition, dont le parcours ne ferait que coûter. */
    private static final Set<String> SKIPPED =
            Set.of(".git", ".gradle", ".idea", "build", "target", ".runs", "local", "node_modules");

    private static Path property(String name) {
        String value = System.getProperty(name);
        assertTrue(value != null && !value.isBlank(), name + " non fourni par le build");
        return Path.of(value);
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-1.json est le rendu exact du schéma 1")
    void schemaPublieAJour() throws IOException {
        Path file = property("axion.schema.file");
        String rendu = SchemaExport.render();

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        // Git peut convertir les fins de ligne à l'extraction : seul le contenu compte.
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-2.json est le rendu exact du schéma 2 (ADR-151 D3)")
    void schemaDeuxPublieAJour() throws IOException {
        Path file = property("axion.schema2.file");
        String rendu = SchemaExport.render(2);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 2 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-3.json est le rendu exact du schéma 3 (ADR-163 D2)")
    void schemaTroisPublieAJour() throws IOException {
        Path file = property("axion.schema3.file");
        String rendu = SchemaExport.render(3);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 3 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-4.json est le rendu exact du schéma 4 (ADR-167)")
    void schemaQuatrePublieAJour() throws IOException {
        Path file = property("axion.schema4.file");
        String rendu = SchemaExport.render(4);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 4 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-5.json est le rendu exact du schéma 5 (ADR-170)")
    void schemaCinqPublieAJour() throws IOException {
        Path file = property("axion.schema5.file");
        String rendu = SchemaExport.render(5);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 5 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-6.json est le rendu exact du schéma 6 (ADR-171)")
    void schemaSixPublieAJour() throws IOException {
        Path file = property("axion.schema6.file");
        String rendu = SchemaExport.render(6);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 6 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-7.json est le rendu exact du schéma 7 (ADR-174)")
    void schemaSeptPublieAJour() throws IOException {
        Path file = property("axion.schema7.file");
        String rendu = SchemaExport.render(7);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 7 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-8.json est le rendu exact du schéma 8 (ADR-182)")
    void schemaHuitPublieAJour() throws IOException {
        Path file = property("axion.schema8.file");
        String rendu = SchemaExport.render(8);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 8 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-9.json est le rendu exact du schéma 9 (ADR-188)")
    void schemaNeufPublieAJour() throws IOException {
        Path file = property("axion.schema9.file");
        String rendu = SchemaExport.render(9);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 9 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-10.json est le rendu exact du schéma 10 (ADR-190)")
    void schemaDixPublieAJour() throws IOException {
        Path file = property("axion.schema10.file");
        String rendu = SchemaExport.render(10);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 10 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-11.json est le rendu exact du schéma 11 (ADR-192)")
    void schemaOnzePublieAJour() throws IOException {
        Path file = property("axion.schema11.file");
        String rendu = SchemaExport.render(11);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 11 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-12.json est le rendu exact du schéma 12 (ADR-204)")
    void schemaDouzePublieAJour() throws IOException {
        Path file = property("axion.schema12.file");
        String rendu = SchemaExport.render(12);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 12 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-13.json est le rendu exact du schéma 13 (ADR-206)")
    void schemaTreizePublieAJour() throws IOException {
        Path file = property("axion.schema13.file");
        String rendu = SchemaExport.render(13);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 13 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-14.json est le rendu exact du schéma 14 (ADR-208)")
    void schemaQuatorzePublieAJour() throws IOException {
        Path file = property("axion.schema14.file");
        String rendu = SchemaExport.render(14);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 14 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
        assertTrue(rendu.contains("\"axes\"") && rendu.contains("input\\\\."),
                "le schéma 14 porte les axes d'un siège et la source input");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-15.json est le rendu exact du schéma 15 (ADR-209)")
    void schemaQuinzePublieAJour() throws IOException {
        Path file = property("axion.schema15.file");
        String rendu = SchemaExport.render(15);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 15 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
        assertTrue(rendu.contains("\"attitude\""), "le schéma 15 porte l'assiette d'une vue");
        assertFalse(SchemaExport.render(14).contains("\"attitude\""), "le schéma 14 ne la connaît pas");
        assertTrue(rendu.contains("\"max_speed\"") && rendu.contains("\"command\""),
                "le schéma 15 porte les bornes et la commande d'un moteur");
        assertFalse(SchemaExport.render(14).contains("\"max_speed\""), "le schéma 14 ne les connaît pas");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-16.json est le rendu exact du schéma 16 (ADR-209 D4, ADR-211, ADR-215)")
    void schemaSeizePublieAJour() throws IOException {
        Path file = property("axion.schema16.file");
        String rendu = SchemaExport.render(16);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 16 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
        String quinze = SchemaExport.render(15);
        assertTrue(rendu.contains("\"category\""), "le schéma 16 porte la catégorie");
        assertFalse(quinze.contains("\"category\""), "le schéma 15 ne la connaît pas");
        assertTrue(physique(rendu).has("max_speed"), "le schéma 16 porte la vitesse maximale");
        assertFalse(physique(quinze).has("max_speed"), "le schéma 15 ne la connaît pas");
        assertTrue(rendu.contains("\"rider_pitch_torque\""), "le schéma 16 porte l'équilibre d'un deux-roues");
        assertFalse(SchemaExport.render(15).contains("\"rider_pitch_torque\""), "le schéma 15 ne le connaît pas");
        assertTrue(rendu.contains("\"poses\""), "le schéma 16 porte les poses d'un occupant");
        assertFalse(SchemaExport.render(15).contains("\"poses\""), "le schéma 15 ne les connaît pas");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-17.json est le rendu exact du schéma 17 (ADR-217, ADR-218, ADR-219)")
    void schemaDixSeptPublieAJour() throws IOException {
        Path file = property("axion.schema17.file");
        String rendu = SchemaExport.render(17);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 17 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
        JsonObject dixSept = JsonParser.parseString(rendu).getAsJsonObject().getAsJsonObject("properties");
        JsonObject seize = JsonParser.parseString(SchemaExport.render(16)).getAsJsonObject()
                .getAsJsonObject("properties");
        assertTrue(dixSept.has("loads"), "le schéma 17 porte les charges");
        assertFalse(seize.has("loads"), "le schéma 16 ne les connaît pas");
        assertTrue(rendu.contains("\"powered_rail\""), "le schéma 17 porte les véhicules sur rails");
        assertFalse(SchemaExport.render(16).contains("\"powered_rail\""), "le schéma 16 ne les connaît pas");
        assertTrue(rendu.contains("\"legs\""), "le schéma 17 porte les pattes d'un marcheur");
        assertFalse(SchemaExport.render(16).contains("\"legs\""), "le schéma 16 ne les connaît pas");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-20.json est le rendu exact du schéma 20 (ADR-241)")
    void schemaVingtPublieAJour() throws IOException {
        Path file = property("axion.schema20.file");
        String rendu = SchemaExport.render(20);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 20 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
        JsonObject vingt = JsonParser.parseString(rendu).getAsJsonObject().getAsJsonObject("properties");
        assertTrue(vingt.has("initial_state"), "le schéma 20 porte l'état de départ");
        assertFalse(JsonParser.parseString(SchemaExport.render(19)).getAsJsonObject().getAsJsonObject("properties")
                .has("initial_state"), "le schéma 19 ne le connaît pas");
        assertTrue(rendu.contains("\"regions\"") && rendu.contains("\"parts\""),
                "le schéma 20 renomme les parts et les régions");
    }

    @Test
    @DisplayName("T-284 : docs/schema/definition-19.json est le rendu exact du schéma 19 (ADR-236)")
    void schemaDixNeufPublieAJour() throws IOException {
        Path file = property("axion.schema19.file");
        String rendu = SchemaExport.render(19);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 19 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
        JsonObject dixNeuf = JsonParser.parseString(rendu).getAsJsonObject().getAsJsonObject("properties");
        JsonObject dixHuit = JsonParser.parseString(SchemaExport.render(18)).getAsJsonObject()
                .getAsJsonObject("properties");
        assertTrue(dixNeuf.has("damage"), "le schéma 19 porte le dommage");
        assertFalse(dixHuit.has("damage"), "le schéma 18 ne le connaît pas");
        assertTrue(rendu.contains("\"stages\""), "le schéma 19 porte les seuils d'étape des parts");
        assertFalse(SchemaExport.render(18).contains("\"stages\""), "le schéma 18 ne les connaît pas");
    }

    @Test
    @DisplayName("T-284, T-973 : docs/schema/definition-18.json est le rendu exact du schéma 18 (ADR-213, ADR-214 D4,"
            + " ADR-216)")
    void schemaDixHuitPublieAJour() throws IOException {
        Path file = property("axion.schema18.file");
        String rendu = SchemaExport.render(18);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 18 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
        JsonObject dixHuit = JsonParser.parseString(rendu).getAsJsonObject().getAsJsonObject("properties");
        JsonObject dixSept = JsonParser.parseString(SchemaExport.render(17)).getAsJsonObject()
                .getAsJsonObject("properties");
        assertTrue(dixHuit.has("water"), "le schéma 18 porte l'eau");
        assertFalse(dixSept.has("water"), "le schéma 17 ne la connaît pas");
        assertTrue(rendu.contains("\"gravity_scale\""), "le schéma 18 porte l'échelle de gravité");
        assertFalse(SchemaExport.render(17).contains("\"gravity_scale\""), "le schéma 17 ne la connaît pas");
        assertTrue(rendu.contains("\"stall_angle\""), "le schéma 18 porte le profil d'une surface");
        assertFalse(SchemaExport.render(17).contains("\"stall_angle\""), "le schéma 17 ne le connaît pas");
        assertTrue(rendu.contains("\"max_deflection\""), "le schéma 18 porte la gouverne d'une surface");
        assertTrue(dixHuit.has("moving_surfaces"), "le schéma 18 porte les surfaces mobiles");
        assertFalse(dixSept.has("moving_surfaces"), "le schéma 17 ne les connaît pas");
    }

    @Test
    @DisplayName("T-1486 : docs/schema/definition-21.json est le rendu exact du schéma 21 (ADR-242) ; deformation.follow y est dit")
    void schemaVingtEtUnPublieAJour() throws IOException {
        Path file = property("axion.schema21.file");
        String rendu = SchemaExport.render(21);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 21 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
        JsonObject follow = JsonParser.parseString(rendu).getAsJsonObject().getAsJsonObject("properties")
                .getAsJsonObject("deformation").getAsJsonObject("properties").getAsJsonObject("follow");
        assertTrue(follow != null, "le schéma 21 dit ce que la tôle emporte");
        assertTrue(follow.getAsJsonObject("properties").has("drag"), "et la traînée");
        assertEquals(256, follow.getAsJsonObject("properties").getAsJsonObject("nodes").get("maxItems").getAsInt());
        assertFalse(deformationProperties(19).has("follow"), "le schéma 19 ne la connaît pas");
        assertTrue(deformationProperties(22).has("follow"), "le schéma 22 est cumulatif : il la porte aussi");
    }

    /** {@return les propriétés de {@code deformation} au schéma {@code version}} */
    private static JsonObject deformationProperties(int version) {
        return JsonParser.parseString(SchemaExport.render(version)).getAsJsonObject().getAsJsonObject("properties")
                .getAsJsonObject("deformation").getAsJsonObject("properties");
    }

    @Test
    @DisplayName("T-1560 : docs/schema/definition-22.json est le rendu exact du schéma 22 (ADR-246) ; les cibles de morph y"
            + " sont dites")
    void schemaVingtDeuxPublieAJour() throws IOException {
        Path file = property("axion.schema22.file");
        String rendu = SchemaExport.render(22);

        if (Boolean.getBoolean("axion.schema.update")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, rendu, StandardCharsets.UTF_8);
        }

        assertTrue(Files.isReadable(file), () -> "schéma publié absent : " + file);
        String publie = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertEquals(rendu, publie,
                "le schéma 22 publié a divergé du validateur ; le régénérer avec :\n"
                        + "  ./gradlew :axion-mod:test --tests dev.axion.definition.PublishedSchemaTest"
                        + " -Daxion.schema.update=true");
        JsonObject morphs22 = morphs(rendu);
        JsonObject morphs18 = morphs(SchemaExport.render(18));
        assertTrue(morphs22.getAsJsonObject("items").getAsJsonArray("required").size() == 2,
                "au schéma 22, la cible et sa statistique sont obligatoires (la courbe, par DeformMorphTargets)");
        assertTrue(morphs22.getAsJsonObject("items").getAsJsonObject("properties").getAsJsonObject("map")
                .get("minItems").getAsInt() == 2, "une courbe de deux points au moins");
        assertTrue(morphs18.getAsJsonObject("items").getAsJsonArray("required") == null
                || morphs18.getAsJsonObject("items").getAsJsonArray("required").isEmpty(),
                "le schéma 18 lit les cibles sans les juger");
        assertEquals(64, morphs22.get("maxItems").getAsInt(), "64 cibles au plus");
        assertTrue(JsonParser.parseString(rendu).getAsJsonObject().getAsJsonObject("properties").has("damage"),
                "le schéma 22 est cumulatif : il porte le dommage du schéma 19");
        assertTrue(rendu.contains("\"stages\""), "et les seuils d'étape des parts du schéma 19");
    }

    private static JsonObject morphs(String schema) {
        return JsonParser.parseString(schema).getAsJsonObject().getAsJsonObject("properties")
                .getAsJsonObject("deformation").getAsJsonObject("properties").getAsJsonObject("extras")
                .getAsJsonObject("properties").getAsJsonObject("morphs");
    }

    private static JsonObject physique(String schema) {
        return JsonParser.parseString(schema).getAsJsonObject().getAsJsonObject("properties")
                .getAsJsonObject("physics").getAsJsonObject("properties");
    }

    @Test
    @DisplayName("ADR-171 D2 : au schéma 6 un socket est un objet qui nomme ses types ; au schéma 5, un nom")
    void contraintesDuSchemaSix() {
        JsonObject six = JsonParser.parseString(SchemaExport.render(6)).getAsJsonObject()
                .getAsJsonObject("properties");
        JsonObject cinq = JsonParser.parseString(SchemaExport.render(5)).getAsJsonObject()
                .getAsJsonObject("properties");
        JsonObject socket = six.getAsJsonObject("sockets").getAsJsonObject("items");
        assertEquals("object", socket.get("type").getAsString());
        assertTrue(socket.getAsJsonArray("required").toString().contains("accepts"), socket::toString);
        assertEquals("string", cinq.getAsJsonObject("sockets").getAsJsonObject("items").get("type").getAsString());
    }

    @Test
    @DisplayName("ADR-170 D3 : le schéma 5 porte les vues et le tableau de bord ; le schéma 4 ne les porte pas")
    void contraintesDuSchemaCinq() {
        JsonObject cinq = JsonParser.parseString(SchemaExport.render(5)).getAsJsonObject()
                .getAsJsonObject("properties");
        JsonObject quatre = JsonParser.parseString(SchemaExport.render(4)).getAsJsonObject()
                .getAsJsonObject("properties");
        assertTrue(cinq.has("cameras") && cinq.has("dashboard"), "le schéma 5 déclare cameras et dashboard");
        assertTrue(!quatre.has("cameras") && !quatre.has("dashboard"), "le schéma 4 ne les connaît pas");
    }

    @Test
    @DisplayName("ADR-167 D2 : le schéma 4 porte les plages du réglage ; le schéma 3 ne les porte pas")
    void contraintesDuSchemaQuatre() {
        JsonObject properties = JsonParser.parseString(SchemaExport.render(4)).getAsJsonObject()
                .getAsJsonObject("properties");
        assertEquals(4, properties.getAsJsonObject("schema").get("const").getAsInt());
        assertTrue(properties.getAsJsonObject("tuning").getAsJsonObject("properties").has("ranges"));
        assertTrue(properties.has("variables"), "le schéma 4 garde les variables du schéma 3");
        JsonObject trois = JsonParser.parseString(SchemaExport.render(3)).getAsJsonObject()
                .getAsJsonObject("properties");
        assertTrue(!trois.has("tuning"), "le schéma 3 ne règle pas d'instance");
    }

    @Test
    @DisplayName("ADR-163 D2 : le schéma 3 porte les variables, les commandes liées des sièges et la variable posée")
    void contraintesDuSchemaTrois() {
        JsonObject properties = JsonParser.parseString(SchemaExport.render(3)).getAsJsonObject()
                .getAsJsonObject("properties");
        assertEquals(3, properties.getAsJsonObject("schema").get("const").getAsInt());
        assertTrue(properties.has("variables"));
        assertTrue(properties.getAsJsonObject("seats").getAsJsonObject("items").getAsJsonObject("properties")
                .has("bindings"));
        JsonObject interaction = properties.getAsJsonObject("interaction").getAsJsonObject("items")
                .getAsJsonObject("properties");
        assertTrue(interaction.has("variable") && interaction.has("value"));
        JsonObject deux = JsonParser.parseString(SchemaExport.render(2)).getAsJsonObject()
                .getAsJsonObject("properties");
        assertTrue(!deux.has("variables"), "le schéma 2 ne déclare pas de variable");
    }

    @Test
    @DisplayName("ADR-151 D3 : le schéma 2 porte les réglages de C-34, la masse d'un corps et les collisions internes")
    void contraintesDuSchemaDeux() {
        JsonObject document = JsonParser.parseString(SchemaExport.render(2)).getAsJsonObject();
        JsonObject properties = document.getAsJsonObject("properties");
        assertEquals(2, properties.getAsJsonObject("schema").get("const").getAsInt());
        assertTrue(properties.getAsJsonObject("physics").getAsJsonObject("properties").has("self_collision"));
        assertTrue(properties.getAsJsonObject("bodies").getAsJsonObject("items").getAsJsonObject("properties")
                .has("mass"));

        JsonObject joint = properties.getAsJsonObject("joints").getAsJsonObject("items")
                .getAsJsonObject("properties");
        for (String champ : new String[] {"anchor", "friction", "break", "jam", "collide", "axes",
                "max_length", "rest_length", "stiffness", "damping"}) {
            assertTrue(joint.has(champ), champ);
        }
        assertFalse(joint.has("break_force"), "le schéma 2 écrit break.force");
        assertFalse(joint.has("jam_curve"), "le schéma 2 écrit jam.curve");
        JsonObject motor = joint.getAsJsonObject("motor").getAsJsonObject("properties");
        assertTrue(motor.has("target") && motor.has("stiffness") && motor.has("damping"));
        JsonObject axes = joint.getAsJsonObject("axes");
        assertEquals(6, axes.get("minItems").getAsInt());
        assertEquals(6, axes.get("maxItems").getAsInt());

        // Le schéma 1 ne change pas.
        JsonObject un = JsonParser.parseString(SchemaExport.render(1)).getAsJsonObject()
                .getAsJsonObject("properties");
        assertFalse(un.getAsJsonObject("joints").getAsJsonObject("items").getAsJsonObject("properties")
                .has("friction"));
    }

    @Test
    @DisplayName("T-284 : le schéma publié porte les contraintes du validateur")
    void contraintesPubliees() {
        JsonObject document = JsonParser.parseString(SchemaExport.render()).getAsJsonObject();
        JsonObject properties = document.getAsJsonObject("properties");

        assertEquals(SchemaExport.DIALECT, document.get("$schema").getAsString());
        assertFalse(document.get("additionalProperties").getAsBoolean());
        assertEquals("[\"schema\",\"asset\",\"kind\"]", document.get("required").toString());
        assertEquals(1, properties.getAsJsonObject("schema").get("const").getAsInt());
        assertTrue(properties.getAsJsonObject("kind").get("enum").toString().contains("rigid_object"));

        JsonObject parts = properties.getAsJsonObject("parts");
        assertEquals(64, parts.get("maxItems").getAsInt());
        assertEquals("E-3050", parts.get("x-axion-code").getAsString());
        JsonObject mass = parts.getAsJsonObject("items").getAsJsonObject("properties")
                .getAsJsonObject("mass");
        assertEquals("0.001", mass.get("minimum").getAsString());

        JsonObject joint = properties.getAsJsonObject("joints").getAsJsonObject("items")
                .getAsJsonObject("properties");
        assertTrue(joint.getAsJsonObject("type").get("enum").toString().contains("revolute"));
        assertEquals("body", joint.getAsJsonObject("a").get("x-axion-refers").getAsString());

        // ADR-132 A1 : un groupe de collision est un nom réservé ou un identifiant, que le registre juge.
        JsonObject groupe = properties.getAsJsonObject("physics").getAsJsonObject("properties")
                .getAsJsonObject("collision_group");
        assertEquals("axion:collision_group", groupe.get("x-axion-registry").getAsString());
        assertTrue(groupe.get("anyOf").toString().contains("\"enum\":[\"world\""), groupe.toString());
        assertTrue(groupe.get("anyOf").toString().contains(SchemaExport.ID_PATTERN.replace("\\", "\\\\")),
                groupe.toString());
    }

    @Test
    @DisplayName("T-284 : l'expression des sources suit la grammaire du vérificateur")
    void expressionDesSources() {
        Pattern sources = Pattern.compile(SchemaExport.sourcePattern());
        // Mêmes cas que le vérificateur : ceux qu'il accepte, ceux qu'il refuse
        // pour une raison de grammaire (un nom non déclaré n'en est pas une).
        for (String acceptee : new String[] {"var.engine_power", "time.seconds",
                "attach.tow.length", "part.hood.integrity", "wheel.wheel_fl.spin_angle",
                "region.door_l.mean_disp", "particles.tow_rope.torn_ratio",
                "structure.connected_parts_ratio"}) {
            assertTrue(sources.matcher(acceptee).matches(), acceptee);
        }
        for (String refusee : new String[] {"moteur.rpm", "engine.torque", "wheel.health",
                "particles.x.health", "part..health", "time.seconds.extra"}) {
            assertFalse(sources.matcher(refusee).matches(), refusee);
        }
        assertTrue(Pattern.compile(SchemaExport.ASSET_PATTERN).matcher("mymod:models/pickup.glb")
                .matches());
        assertFalse(Pattern.compile(SchemaExport.ASSET_PATTERN)
                .matcher("mymod:axion/models/pickup.glb").matches());
    }

    @Test
    @DisplayName("T-284 : toutes les definitions du dépôt respectent le schéma 1")
    void definitionsDuDepot() throws IOException {
        Path depot = property("axion.repo.dir");
        List<Path> trouvees = find(depot);
        // Un parcours qui ne trouverait plus rien passerait à vide : les cinq exemples au moins (R-1790).
        assertTrue(trouvees.stream().filter(f -> f.getParent().getFileName().toString().equals("example")).count() >= 5,
                () -> "definitions du dépôt trouvées : " + trouvees);
        List<String> refus = validate(trouvees);
        assertTrue(refus.isEmpty(), () -> String.join("\n", refus));
    }

    @Test
    @DisplayName("T-284 : le parcours du dépôt trouve et juge chaque definition")
    void parcoursDuDepot(@TempDir Path depot) throws IOException {
        Path ressources = depot.resolve("content/demo");
        write(ressources.resolve("axion/models/caisse.obj"), "o caisse\n");
        write(ressources.resolve("axion/definitions/caisse.json"),
                "{\"schema\": 1, \"asset\": \"axion:models/caisse.obj\", \"kind\": \"rigid_object\"}");
        write(ressources.resolve("axion/definitions/cassee.json"),
                "{\"schema\": 1, \"asset\": \"axion:models/absente.obj\", \"kind\": \"rigid_object\"}");
        // Un groupe de collision du même contenu se nomme (ADR-132 A1).
        write(ressources.resolve("axion/collision_groups/fantome.json"), "{\"collides_with\": [\"world\"]}");
        write(ressources.resolve("axion/definitions/fantome.json"),
                "{\"schema\": 1, \"asset\": \"axion:models/caisse.obj\", \"kind\": \"rigid_object\","
                        + " \"physics\": {\"collision_group\": \"axion:fantome\"}}");
        // Un build n'est pas une source : sa copie des ressources ne compte pas.
        write(depot.resolve("java/demo/build/resources/main/axion/definitions/caisse.json"), "{}");

        List<Path> trouvees = find(depot);
        assertEquals(3, trouvees.size(), trouvees::toString);
        List<String> refus = validate(trouvees);
        assertEquals(1, refus.size(), refus::toString);
        assertTrue(refus.get(0).contains("cassee.json"), refus.get(0));
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /** Toute definition {@code <racine>/axion/definitions/**.json} du dépôt, hors des builds. */
    private static List<Path> find(Path depot) throws IOException {
        List<Path> found = new ArrayList<>();
        Files.walkFileTree(depot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                return !dir.equals(depot) && SKIPPED.contains(dir.getFileName().toString())
                        ? FileVisitResult.SKIP_SUBTREE
                        : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (resourcesRoot(file) != null) {
                    found.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        found.sort(null);
        return found;
    }

    /**
     * {@return la racine de contenu d'une definition, ou {@code null}}
     *
     * <p>{@code <racine>/axion/definitions/<chemin>.json} : le dossier qu'un mod enregistre (ADR-162 D3). Tout le
     * contenu du dépôt est celui d'AXION, enregistré dans l'espace de noms {@value #NAMESPACE}.
     */
    private static Path resourcesRoot(Path file) {
        String name = file.getFileName().toString();
        if (!name.endsWith(DefinitionRegistry.EXTENSION)) {
            return null;
        }
        for (Path dir = file.getParent(); dir != null && dir.getParent() != null;
                dir = dir.getParent()) {
            Path axion = dir.getParent();
            if (dir.getFileName().toString().equals("definitions")
                    && axion.getFileName().toString().equals("axion") && axion.getParent() != null) {
                return axion.getParent();
            }
        }
        return null;
    }

    private static List<String> validate(List<Path> definitions) throws IOException {
        List<String> refus = new ArrayList<>();
        Map<Path, CollisionGroupRegistry> groupes = new HashMap<>();
        // En développement, tout le contenu rejoint le même dossier du mod : chaque definition en voit les modèles.
        List<Path> racines = definitions.stream().map(PublishedSchemaTest::resourcesRoot).distinct().toList();
        for (Path file : definitions) {
            Path racine = resourcesRoot(file);
            String location = NAMESPACE + ":" + racine.relativize(file).toString().replace('\\', '/');

            // Les groupes de collision que déclare le même contenu (ADR-132 A1), chargés une fois par racine ; un
            // groupe refusé est une faute du dépôt comme une definition.
            CollisionGroupRegistry registre = groupes.get(racine);
            if (registre == null) {
                registre = groupes(racine);
                groupes.put(racine, registre);
                registre.refusals().forEach(groupe -> refus.add(racine + " — " + groupe));
            }

            DefinitionRules rules = new DefinitionRules(true, asset -> {
                String path = asset.substring(asset.indexOf(':') + 1);
                return racines.stream().anyMatch(r -> Files.isRegularFile(r.resolve(path)));
            }, false, registre, PhysicsMaterials.empty(), TireProfiles.empty(), CODE_DE_TEST);
            try {
                DefinitionRegistry.read(location, Files.readAllBytes(file), rules);
            } catch (DefinitionException refusal) {
                refus.add(file + " — " + refusal.codeName() + " " + refusal.path() + " : "
                        + refusal.getMessage());
            }
        }
        return refus;
    }

    /** {@return le registre des {@code <racine>/axion/collision_groups/**.json} d'une racine de contenu} */
    private static CollisionGroupRegistry groupes(Path racine) throws IOException {
        Path dossier = racine.resolve(CollisionGroupRegistry.PREFIX);
        Map<String, Path> fichiers = new TreeMap<>();
        if (Files.isDirectory(dossier)) {
            try (Stream<Path> parcours = Files.walk(dossier)) {
                for (Path fichier : parcours.filter(Files::isRegularFile).toList()) {
                    fichiers.put(NAMESPACE + ":" + racine.relativize(fichier).toString().replace('\\', '/'),
                            fichier);
                }
            }
        }
        return CollisionGroupRegistry.load(new AssetSource() {
            @Override
            public List<String> list() {
                return List.copyOf(fichiers.keySet());
            }

            @Override
            public byte[] read(String path) throws IOException {
                return Files.readAllBytes(fichiers.get(path));
            }
        });
    }
}
