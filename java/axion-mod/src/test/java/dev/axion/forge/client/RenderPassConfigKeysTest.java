package dev.axion.forge.client;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.config.ConfigSchema;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Le rendu ne lit que {@code axion-client.toml} : toute option qu'il demande par son chemin doit y être déclarée, sans quoi le
 * client plante à la première image ({@code option non déclarée}), ce que les essais sans jeu ne voient pas.
 */
class RenderPassConfigKeysTest {

    private static final Pattern READ =
            Pattern.compile("config\\.get(?:String|Int|Float|Boolean|Long|Double)\\(\"([a-z0-9_.]+)\"\\)");

    @Test
    void toutes_les_options_lues_par_le_rendu_sont_declarees_cote_client() throws IOException {
        Path source = Path.of("src/main/java/dev/axion/forge/client/AxionRenderPass.java");
        String text = Files.readString(source);
        Set<String> declared = ConfigSchema.CLIENT_OPTIONS.stream()
                .map(ConfigSchema.Option::path)
                .collect(Collectors.toSet());
        List<String> missing = new ArrayList<>();
        Matcher matcher = READ.matcher(text);
        int reads = 0;
        while (matcher.find()) {
            reads++;
            if (!declared.contains(matcher.group(1))) {
                missing.add(matcher.group(1));
            }
        }
        assertTrue(reads > 10, "le motif de lecture ne trouve plus les options du rendu : " + reads);
        assertTrue(missing.isEmpty(), "options lues par le rendu mais absentes de axion-client.toml : " + missing);
    }
}
