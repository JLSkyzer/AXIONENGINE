package dev.axion.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Un essai en jeu ajoute et retire ses écouteurs par {@code EcouteursDeTest}, jamais en publiant une liste entière.
 *
 * <p>Les essais d'un lot tournent ensemble : celui qui remet la liste lue à son départ efface l'écouteur qu'un voisin a ajouté
 * entre-temps, et c'est le voisin qui échoue. La règle était écrite, un essai neuf l'a oubliée : ce contrôle la tient.
 */
class EcouteursDesEssaisTest {

    private static final Pattern PUBLICATION =
            Pattern.compile("\\b(?:ContentListeners\\s*\\.\\s*publish\\w*|AttachmentRuntime\\s*\\.\\s*publishListeners)\\s*\\(");

    /** Le chemin commun, et la mesure de coût : elle compare zéro, un et dix écouteurs, donc choisit la liste entière. */
    private static final Set<String> ADMIS = Set.of("EcouteursDeTest.java", "MesureAddonsGameTests.java");

    @Test
    @DisplayName("Un essai en jeu ajoute et retire les siens, sans publier une liste entière d'écouteurs")
    void lesEssaisPassentParEcouteursDeTest() throws IOException {
        Path sources = Path.of(System.getProperty("axion.devcontent.dir"));
        List<Path> fichiers;
        try (Stream<Path> tous = Files.walk(sources)) {
            fichiers = tous.filter(fichier -> fichier.toString().endsWith(".java")).sorted().toList();
        }
        assertFalse(fichiers.isEmpty(), "aucune source d'essai sous " + sources);
        List<String> fautes = new ArrayList<>();
        for (Path fichier : fichiers) {
            if (ADMIS.contains(fichier.getFileName().toString())) {
                continue;
            }
            String texte = Files.readString(fichier, StandardCharsets.UTF_8);
            Matcher publication = PUBLICATION.matcher(texte);
            while (publication.find()) {
                long ligne = texte.substring(0, publication.start()).lines().count();
                fautes.add(fichier.getFileName() + ":" + Math.max(1, ligne));
            }
        }
        assertEquals(List.of(), fautes, "passer par EcouteursDeTest.<LISTE>.ajouter et retirer");
    }
}
