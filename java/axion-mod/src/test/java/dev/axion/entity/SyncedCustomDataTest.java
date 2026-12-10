package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190 D3 : la table d'une assembly vue par un mod quand certains espaces de noms partent aux clients. */
class SyncedCustomDataTest {

    private final List<String> changes = new ArrayList<>();
    private final CustomTable table = CustomTable.read(null, () -> 65_536, false);
    private final SyncedCustomData seen =
            new SyncedCustomData(table, Set.of("garage")::contains, () -> 4, changes::add);

    @Test
    @DisplayName("D3 : au-delà du plafond d'envoi, l'écriture d'un espace envoyé est refusée sans rien changer")
    void plafond() {
        assertTrue(seen.put("garage", new byte[] {1, 2, 3, 4}));
        assertFalse(seen.put("garage", new byte[] {1, 2, 3, 4, 5}));
        assertArrayEquals(new byte[] {1, 2, 3, 4}, seen.get("garage").orElseThrow());
        assertTrue(seen.put("autre", new byte[100]), "un espace non envoyé n'a que le plafond de la sauvegarde");
        assertEquals(List.of("garage"), changes);
    }

    @Test
    @DisplayName("D3 : une écriture et un retrait d'un espace envoyé se signalent ; un refus ne signale rien")
    void changements() {
        seen.remove("autre");
        seen.put("garage", new byte[] {1});
        seen.remove("garage");
        assertEquals(List.of("garage", "garage"), changes);
        SyncedCustomData lecture = new SyncedCustomData(CustomTable.read(null, () -> 100, true),
                Set.of("garage")::contains, () -> 4, changes::add);
        assertFalse(lecture.put("garage", new byte[] {1}));
        assertEquals(2, changes.size());
        assertThrows(IllegalArgumentException.class, () -> seen.put("Garage", new byte[0]));
    }

    @Test
    @DisplayName("D3 : un retrait ne se signale que s'il retire quelque chose d'un espace envoyé")
    void retraitSansEffet() {
        seen.remove("garage");
        assertEquals(List.of(), changes, "un espace envoyé absent : rien n'a changé");
        assertTrue(seen.put("autre", new byte[] {1}));
        seen.remove("autre");
        assertTrue(seen.get("autre").isEmpty());
        assertEquals(List.of(), changes, "un espace non envoyé, même retiré, ne part pas");
    }

    @Test
    @DisplayName("D3 : un nom d'espace invalide est refusé par une exception avant le plafond d'envoi, quels que "
            + "soient les espaces envoyés")
    void nomInvalideAvantLePlafond() {
        SyncedCustomData tout = new SyncedCustomData(table, namespace -> true, () -> 4, changes::add);
        assertThrows(IllegalArgumentException.class, () -> tout.put("Garage", new byte[5]),
                "un nom invalide n'est pas une valeur trop grosse");
        assertTrue(table.namespaces().isEmpty());
        assertEquals(List.of(), changes);
    }

    @Test
    @DisplayName("D3 : ce qui part est la valeur présente, si elle tient sous le plafond ; une table relue trop grosse "
            + "ne part pas")
    void ceQuiPart() {
        table.put("garage", new byte[] {1, 2, 3, 4, 5});
        assertTrue(SyncedCustomData.sendable(table, "garage", 4).isEmpty());
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5}, SyncedCustomData.sendable(table, "garage", 5).orElseThrow());
        assertTrue(SyncedCustomData.sendable(table, "absent", 5).isEmpty());
    }

    @Test
    @DisplayName("D3 : au client, ce qui a été reçu se lit en lecture seule ; un reçu identique ne change rien")
    void auClient() {
        ReceivedCustomData received = new ReceivedCustomData();
        assertTrue(received.namespaces().isEmpty());
        assertTrue(received.receive("garage", new byte[] {7}));
        assertFalse(received.receive("garage", new byte[] {7}), "le même état");
        byte[] lu = received.get("garage").orElseThrow();
        lu[0] = 0;
        assertArrayEquals(new byte[] {7}, received.get("garage").orElseThrow(), "une copie");
        assertFalse(received.put("garage", new byte[] {1}));
        received.remove("garage");
        assertEquals(Set.of("garage"), received.namespaces());
        assertTrue(received.receive("garage", null));
        assertFalse(received.receive("garage", null));
        assertTrue(received.get("garage").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> received.get("Garage"));
    }
}
