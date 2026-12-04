package dev.axion.forge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import net.minecraft.commands.CommandSource;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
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

    /** ADR-193 D1, R-1773 : {@code /axion registry} dit les registres que l'API rend, entrée par entrée. */
    @GameTest(template = "test/plancher")
    public static void r1773_LaCommandeMontreLesRegistresResolus(GameTestHelper helper) {
        var content = dev.axion.api.AxionApi.get().content();
        List<String> materials = say(helper, "axion registry materials");
        helper.assertTrue(content.materials().size() > 0
                        && materials.get(0).equals("AXION ENGINE — matériaux : " + content.materials().size() + " résolu(s)"),
                "matériaux : " + content.materials().size() + ", " + materials);
        var first = content.materials().get(0);
        List<String> one = say(helper, "axion registry materials " + first.id());
        helper.assertTrue(one.size() == 2 && one.get(1).startsWith("  " + first.id() + " : "), "une entrée : " + one);
        List<String> tires = say(helper, "axion registry tires");
        helper.assertTrue(tires.get(0).equals("AXION ENGINE — pneus : " + content.tires().size() + " résolu(s)"),
                "pneus : " + tires);
        List<String> groups = say(helper, "axion registry groups");
        helper.assertTrue(groups.get(0).equals("AXION ENGINE — groupes de collision : "
                + content.collisionGroups().size() + " résolu(s)"), "groupes : " + groups);
        helper.succeed();
    }

    /** Les lignes qu'une commande écrit à la console du serveur. */
    private static List<String> say(GameTestHelper helper, String command) {
        List<String> said = new ArrayList<>();
        MinecraftServer server = helper.getLevel().getServer();
        CommandSource sink = new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                said.add(message.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSource(sink), command);
        helper.assertTrue(!said.isEmpty(), "la commande « " + command + " » n'a rien dit");
        return said;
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
