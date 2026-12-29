package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1509 : qui peut lancer les commandes d'AXION : le premier avis d'un autorisateur, sinon Forge (ADR-243 D12). */
class CommandGateTest {

    private static Supplier<Optional<Boolean>> avis(Boolean answer, List<String> demandes, String nom) {
        return () -> {
            demandes.add(nom);
            return answer == null ? Optional.empty() : Optional.of(answer);
        };
    }

    @Test
    @DisplayName("T-1509 : sans autorisateur, ce sont les permissions de Forge qui décident, dans les deux sens")
    void sansAutorisateur() {
        assertTrue(CommandGate.decide(List.of(), () -> true));
        assertFalse(CommandGate.decide(List.of(), () -> false));
    }

    @Test
    @DisplayName("T-1509 : un avis l'emporte sur Forge, pour autoriser comme pour refuser, et Forge n'est pas interrogée")
    void unAvis() {
        List<String> demandes = new ArrayList<>();
        Supplier<Boolean> forge = () -> {
            demandes.add("forge");
            return false;
        };
        assertTrue(CommandGate.decide(List.of(avis(true, demandes, "rangs")), forge));
        assertFalse(CommandGate.decide(List.of(avis(false, demandes, "rangs")), () -> true));
        assertFalse(demandes.contains("forge"));
    }

    @Test
    @DisplayName("T-1509 : le premier avis donné l'emporte, les suivants ne sont pas demandés ; « pas d'avis » passe au suivant")
    void lePremierAvis() {
        List<String> demandes = new ArrayList<>();
        boolean permis = CommandGate.decide(List.of(avis(null, demandes, "a"), avis(false, demandes, "b"),
                avis(true, demandes, "c")), () -> true);
        assertFalse(permis);
        assertTrue(demandes.equals(List.of("a", "b")), "demandés : " + demandes);
    }

    @Test
    @DisplayName("T-1509 : tous sans avis, ou un avis nul, retombent sur Forge")
    void toutSansAvis() {
        List<String> demandes = new ArrayList<>();
        assertTrue(CommandGate.decide(List.of(avis(null, demandes, "a"), () -> null), () -> true));
        assertFalse(CommandGate.decide(List.of(avis(null, demandes, "a"), () -> null), () -> false));
    }
}
