package dev.axion.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.config.ConfigSchema.Option;
import dev.axion.config.ConfigSchema.Scope;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * T-1614 (A414) : le code du client ne lit que des réglages qu'un client distant a, ceux d'{@code axion-common.toml} et
 * d'{@code axion-client.toml}. Une clé d'{@code axion-server.toml} lève à la lecture ; l'erreur ne se voit qu'avec un vrai
 * client distant, que ni les GameTests ni la CI n'ouvrent (la prédiction entière en est tombée le 2026-12-30).
 */
class ClientConfigKeysTest {

    private static final Path CLIENT = Path.of("src/main/java/dev/axion/forge/client");
    /** Une lecture de configuration ; {@code Boolean.getBoolean} lit une propriété de lancement, non un réglage. */
    private static final Pattern READ =
            Pattern.compile("(?<!\\bBoolean)\\.get(?:Boolean|Int|Float|String)\\(\\s*\"([a-z0-9_.]+)\"\\s*\\)");

    private static Set<String> paths(Scope scope) {
        return scope.options().stream().map(Option::path).collect(Collectors.toSet());
    }

    @Test
    void leClientNeLitAucunReglageDuServeur() throws IOException {
        Set<String> common = paths(Scope.COMMON);
        Set<String> client = paths(Scope.CLIENT);
        List<Path> sources;
        try (Stream<Path> files = Files.walk(CLIENT)) {
            sources = files.filter(file -> file.toString().endsWith(".java")).toList();
        }
        Set<String> unknown = new TreeSet<>();
        int read = 0;
        for (Path source : sources) {
            Matcher matcher = READ.matcher(Files.readString(source));
            while (matcher.find()) {
                read++;
                String key = matcher.group(1);
                if (!common.contains(key) && !client.contains(key)) {
                    unknown.add(source.getFileName() + " : " + key);
                }
            }
        }
        assertTrue(read > 20, "l'essai ne trouve plus les lectures du client : " + read);
        assertEquals(Set.of(), unknown, "des réglages qu'un client distant n'a pas");
    }
}
