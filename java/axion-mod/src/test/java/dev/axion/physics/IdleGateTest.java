package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.bridge.NativeBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-192 D9, R-1850 : un tick sans rien à simuler n'appelle ni les fournisseurs ni le natif. */
class IdleGateTest {

    private final AtomicBoolean calme = new AtomicBoolean(true);

    private final SimCommandProvider fournisseur = new SimCommandProvider() {
        @Override
        public SimCommandStream commandsForTick(long tick) {
            return new SimCommandStream();
        }

        @Override
        public boolean quiet() {
            return calme.get();
        }
    };

    private static CollectResult recolte(List<PhysicsEvent> events) {
        return new CollectResult(NativeBridge.OK, 0, events.size(), 0, 0, 0, 0, 0,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), events);
    }

    @Test
    @DisplayName("Avant la première récolte, le tick se fait : le natif n'a encore rien reçu")
    void premierTick() {
        assertFalse(new IdleGate(50_000).skippable(List.of(fournisseur), false));
    }

    @Test
    @DisplayName("Après une récolte vide, fournisseurs calmes et hôte sans travail, le tick se passe de la simulation")
    void recolteVide() {
        IdleGate porte = new IdleGate(50_000);
        porte.collected(recolte(List.of()));
        assertTrue(porte.skippable(List.of(fournisseur), false));
        assertTrue(porte.skippable(List.of(fournisseur), false), "tant que rien ne change");
    }

    @Test
    @DisplayName("Un fournisseur qui a quelque chose à dire, ou un travail de l'hôte, rend le tick")
    void travail() {
        IdleGate porte = new IdleGate(50_000);
        porte.collected(recolte(List.of()));
        calme.set(false);
        assertFalse(porte.skippable(List.of(fournisseur), false));
        calme.set(true);
        assertFalse(porte.skippable(List.of(fournisseur), true));
    }

    @Test
    @DisplayName("Un fournisseur qui ne dit rien de lui n'est jamais calme")
    void parDefaut() {
        IdleGate porte = new IdleGate(50_000);
        porte.collected(recolte(List.of()));
        SimCommandProvider muet = tick -> new SimCommandStream();
        assertFalse(porte.skippable(List.of(fournisseur, muet), false));
    }

    @Test
    @DisplayName("R-1870 : un tick à vide trop long au p95 se dit une fois, et un budget nul jamais")
    void depassementDitUneFois() {
        IdleGate porte = new IdleGate(50_000);
        List<String> dits = new ArrayList<>();
        for (int tick = 0; tick < 900; tick++) {
            porte.idleTick(120_000, tick * 50_000_000L).ifPresent(dits::add);
        }
        assertEquals(1, dits.size(), dits::toString);
        assertTrue(dits.get(0).contains("budgets.idle_hook_ns"), dits.get(0));
        assertTrue(dits.get(0).contains("120000"), dits.get(0));
        IdleGate sansLimite = new IdleGate(0);
        for (int tick = 0; tick < 900; tick++) {
            assertTrue(sansLimite.idleTick(120_000, tick * 50_000_000L).isEmpty());
        }
    }

    @Test
    @DisplayName("Un pic isolé ne se dit pas")
    void picIsole() {
        IdleGate porte = new IdleGate(50_000);
        for (int tick = 0; tick < 900; tick++) {
            assertTrue(porte.idleTick(tick % 100 == 0 ? 5_000_000 : 20_000, tick * 50_000_000L).isEmpty());
        }
    }

    @Test
    @DisplayName("Une récolte qui porte un événement, ou refusée, rend le tick suivant")
    void recolteNonVide() {
        IdleGate porte = new IdleGate(50_000);
        porte.collected(recolte(List.of()));
        porte.collected(recolte(List.of(new PhysicsEvent(0, 0, 0, 0, 0, 0, 0, new double[3], new float[3], 0f, 0f, 0f, 0f, 0, 0, 0))));
        assertFalse(porte.skippable(List.of(fournisseur), false));
        porte.collected(recolte(List.of()));
        porte.collected(CollectResult.failed(NativeBridge.E_PANIC));
        assertFalse(porte.skippable(List.of(fournisseur), false));
    }
}
