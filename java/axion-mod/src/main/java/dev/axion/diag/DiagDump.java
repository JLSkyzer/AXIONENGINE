package dev.axion.diag;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * L'archive de {@code /axion diag dump} (R-442) — logique pure, sans Forge : un zip local dans
 * {@code <gameDir>/axion/diag/}, un fichier texte par section, rien d'envoyé (R-440).
 *
 * <p>Chaque ligne passe par un masquage : les identifiants d'entités et de joueurs (UUID), les noms des joueurs connus et
 * le dossier personnel, qui porte souvent le nom de la personne, n'entrent pas dans l'archive.
 */
public final class DiagDump {

    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]*");

    private DiagDump() {}

    /**
     * Un fichier de l'archive.
     *
     * @param file son nom, sans dossier
     * @param lines son texte
     */
    public record Section(String file, List<String> lines) {

        /** Refuse un nom qui porterait un dossier, et copie les lignes. */
        public Section {
            if (!FILE_NAME.matcher(Objects.requireNonNull(file, "file")).matches()) {
                throw new IllegalArgumentException("nom de section refusé : « " + file + " »");
            }
            lines = List.copyOf(lines);
        }
    }

    /**
     * Ce qui est masqué.
     *
     * @param players les noms des joueurs connus
     * @param home le dossier personnel ; vide : rien
     */
    public record Redaction(List<String> players, String home) {

        /** Copie les noms. */
        public Redaction {
            players = List.copyOf(players);
            Objects.requireNonNull(home, "home");
        }

        /** {@return la ligne masquée} */
        String apply(String line) {
            String masked = line;
            if (!home.isEmpty()) {
                masked = masked.replace(home.replace('/', '\\'), "~").replace(home.replace('\\', '/'), "~");
            }
            masked = UUID_TEXT.matcher(masked).replaceAll("<uuid>");
            for (String player : players) {
                if (!player.isEmpty()) {
                    masked = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(player) + "(?![A-Za-z0-9_])")
                            .matcher(masked)
                            .replaceAll("<joueur>");
                }
            }
            return masked;
        }
    }

    /**
     * Écrit une archive ; une archive de la même seconde n'est pas écrasée.
     *
     * @param gameDir répertoire de jeu
     * @param prefix début du nom de fichier
     * @param sections ses fichiers, dans l'ordre
     * @param when instant de la demande, qui nomme le fichier
     * @param redaction ce qui est masqué
     * @return l'archive écrite
     * @throws IOException si le répertoire ou le fichier ne peut pas être écrit
     * @throws IllegalArgumentException si deux sections portent le même nom
     */
    public static Path write(Path gameDir, String prefix, List<Section> sections, LocalDateTime when,
            Redaction redaction) throws IOException {
        Set<String> names = new HashSet<>();
        for (Section section : sections) {
            if (!names.add(section.file())) {
                throw new IllegalArgumentException("section en double : " + section.file());
            }
        }
        Path directory = gameDir.resolve("axion").resolve("diag");
        Files.createDirectories(directory);
        String stem = prefix + when.format(FILE_STAMP);
        Path target = directory.resolve(stem + ".zip");
        for (int copy = 2; ; copy++) {
            try (OutputStream file = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE);
                    ZipOutputStream zip = new ZipOutputStream(file, StandardCharsets.UTF_8)) {
                for (Section section : sections) {
                    List<String> masked = new ArrayList<>(section.lines().size());
                    section.lines().forEach(line -> masked.add(redaction.apply(line)));
                    zip.putNextEntry(new ZipEntry(section.file()));
                    zip.write((masked.isEmpty() ? "" : String.join("\n", masked) + "\n")
                            .getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
                return target;
            } catch (FileAlreadyExistsException taken) {
                target = directory.resolve(stem + "-" + copy + ".zip");
            }
        }
    }
}
