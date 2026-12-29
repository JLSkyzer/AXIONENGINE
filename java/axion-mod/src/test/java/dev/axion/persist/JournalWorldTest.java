package dev.axion.persist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Le journal de secours vit dans le dossier du monde (ADR-241 D10, 22.5.2) : copier, sauvegarder ou restaurer le monde
 * emporte son journal. Restaurer une sauvegarde <strong>plus ancienne</strong> ne ressuscite donc aucun véhicule posé après
 * elle, et ne crée aucun doublon (R-1748).
 */
class JournalWorldTest {

    private static final String JETON = "monde-42";

    @TempDir
    Path racine;

    private final List<String> messages = new ArrayList<>();

    private static UUID uuid(int n) {
        return new UUID(0x241L, n);
    }

    private static JournalRecord.Put put(int n) {
        return new JournalRecord.Put(uuid(n), "minecraft:overworld", 16.0 * n + 3, 70, 5, n, new byte[] {(byte) n});
    }

    /** Le journal d'un monde : {@code <monde>/axion/journal}, comme le range {@code JournalBridge}. */
    private static Path journalDe(Path monde) {
        return monde.resolve("axion").resolve("journal");
    }

    /** Copie un dossier tel quel, comme une sauvegarde du monde. */
    private static void copier(Path source, Path cible) throws IOException {
        try (Stream<Path> chemins = Files.walk(source)) {
            for (Path chemin : (Iterable<Path>) chemins::iterator) {
                Path vers = cible.resolve(source.relativize(chemin).toString());
                if (Files.isDirectory(chemin)) {
                    Files.createDirectories(vers);
                } else {
                    Files.copy(chemin, vers);
                }
            }
        }
    }

    private static Set<UUID> vivants(Path journal, List<String> messages) throws IOException {
        try (JournalStore store = JournalStore.open(journal, Long.MAX_VALUE, Long.MAX_VALUE, messages::add)) {
            Set<UUID> uuids = new HashSet<>();
            store.live().forEach(put -> uuids.add(put.uuid()));
            return uuids;
        }
    }

    /** Un monde factice : ce qui existe, et ce qui a été recréé. */
    private static final class Monde implements RestorePlanner.World {
        final Set<UUID> presentes = new HashSet<>();
        final List<UUID> recreees = new ArrayList<>();

        @Override
        public boolean exists(UUID uuid) {
            return presentes.contains(uuid);
        }

        @Override
        public boolean entitiesLoaded(String dimension, double x, double z) {
            return true;
        }

        @Override
        public boolean restore(JournalRecord.Put put) {
            recreees.add(put.uuid());
            presentes.add(put.uuid());
            return true;
        }
    }

    @Test
    @DisplayName("T-1479 : une sauvegarde plus ancienne du monde porte son journal d'alors : rien de plus récent n'y revient")
    void uneSauvegardePlusAncienneNeRessuscitePasLesVehiculesPlusRecents() throws IOException {
        Path monde = racine.resolve("monde");
        JournalToken.reconcile(journalDe(monde), JETON, 1L, messages::add);
        try (JournalStore store = JournalStore.open(journalDe(monde), Long.MAX_VALUE, Long.MAX_VALUE, messages::add)) {
            store.apply(List.of(put(1)));
        }
        // Le joueur sauvegarde son monde : le dossier entier, journal compris.
        Path ancienne = racine.resolve("sauvegarde");
        copier(monde, ancienne);
        // Il joue encore : un second véhicule est posé, le journal du monde le garde.
        try (JournalStore store = JournalStore.open(journalDe(monde), Long.MAX_VALUE, Long.MAX_VALUE, messages::add)) {
            store.apply(List.of(put(2)));
        }
        assertEquals(Set.of(uuid(1), uuid(2)), vivants(journalDe(monde), messages));
        // Il restaure la sauvegarde : son journal est celui d'alors, le véhicule posé après n'y est pas.
        assertEquals(Set.of(uuid(1)), vivants(journalDe(ancienne), messages));
        // Le jeton suit le monde : le journal restauré n'est pas pris pour celui d'un autre monde, ni mis de côté.
        JournalToken.reconcile(journalDe(ancienne), JETON, 2L, messages::add);
        assertTrue(Files.isDirectory(journalDe(ancienne)));
        try (Stream<Path> freres = Files.list(journalDe(ancienne).getParent())) {
            assertEquals(List.of("journal"), freres.map(chemin -> chemin.getFileName().toString()).toList());
        }
        assertEquals(List.of(), messages, "rien à dire");
    }

    @Test
    @DisplayName("T-1479, R-1748 : restaurer depuis le journal d'une sauvegarde plus ancienne ne crée aucun doublon")
    void restaurerDepuisUneSauvegardePlusAncienneNeCreeAucunDoublon() throws IOException {
        Path monde = racine.resolve("monde");
        JournalToken.reconcile(journalDe(monde), JETON, 1L, messages::add);
        try (JournalStore store = JournalStore.open(journalDe(monde), Long.MAX_VALUE, Long.MAX_VALUE, messages::add)) {
            store.apply(List.of(put(1), put(2)));
        }
        Path ancienne = racine.resolve("sauvegarde");
        copier(monde, ancienne);
        // Dans la sauvegarde restaurée, le premier véhicule a sa place ; le second a été perdu par vanilla.
        Monde cible = new Monde();
        cible.presentes.add(uuid(1));
        RestorePlanner planner = new RestorePlanner();
        try (JournalStore store = JournalStore.open(journalDe(ancienne), Long.MAX_VALUE, Long.MAX_VALUE, messages::add)) {
            planner.offer(store.live());
            planner.tick(cible, 10);
            assertEquals(List.of(uuid(2)), cible.recreees, "seul le véhicule perdu revient, celui qui est là reste seul");
            // Le journal relu une seconde fois (autre session) : ni l'un ni l'autre ne revient deux fois.
            planner.offer(store.live());
            planner.tick(cible, 10);
        }
        assertEquals(List.of(uuid(2)), cible.recreees);
        assertFalse(cible.recreees.contains(uuid(1)));
    }
}
