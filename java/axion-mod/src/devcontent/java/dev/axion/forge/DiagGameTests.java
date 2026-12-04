package dev.axion.forge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** R-442 : {@code /axion diag dump} écrit son archive dans le jeu, sur le serveur. */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class DiagGameTests {

    private DiagGameTests() {}

    /** La commande écrit une archive neuve, avec les versions, l'état, la configuration et les mods. */
    @GameTest(template = "test/plancher")
    public static void r442_LeDiagnosticSecritDansUneArchive(GameTestHelper helper) {
        Path directory = RuntimeAccess.get().gameDir().resolve("axion").resolve("diag");
        Set<Path> before = archives(directory);
        MinecraftServer server = helper.getLevel().getServer();
        int result = server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "axion diag dump");
        helper.assertTrue(result == 1, "la commande rend " + result);
        List<Path> written = archives(directory).stream().filter(path -> !before.contains(path)).toList();
        helper.assertTrue(written.size() == 1, "une archive neuve : " + written);
        String versions = read(written.get(0), "versions.txt");
        String mods = read(written.get(0), "mods.txt");
        helper.assertTrue(versions.contains("minecraft : 1.20.1") && versions.contains("forge : 47."), versions);
        helper.assertTrue(mods.lines().anyMatch(line -> line.startsWith("axion ")), mods);
        helper.assertTrue(read(written.get(0), "etat.txt").startsWith("AXION ENGINE — actif"), "l'état");
        helper.assertTrue(read(written.get(0), "configuration.txt").contains("physics."), "la configuration");
        helper.assertTrue(read(written.get(0), "metriques.json").startsWith("{")
                && read(written.get(0), "metriques.json").length() > 100, "les métriques");
        helper.succeed();
    }

    private static Set<Path> archives(Path directory) {
        if (!Files.isDirectory(directory)) {
            return Set.of();
        }
        try (Stream<Path> files = Files.list(directory)) {
            return files.collect(Collectors.toSet());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static String read(Path archive, String name) {
        try (ZipFile zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            return new String(zip.getInputStream(zip.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
