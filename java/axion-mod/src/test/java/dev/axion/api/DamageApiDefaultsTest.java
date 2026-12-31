package dev.axion.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.attach.AttachmentListener;
import dev.axion.api.damage.DamageEvent;
import dev.axion.api.damage.DamageListener;
import dev.axion.api.damage.DamageOutcome;
import dev.axion.api.damage.DamageService;
import dev.axion.api.damage.DamageTicket;
import dev.axion.api.damage.DeformationView;
import dev.axion.api.damage.RegionView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1511 : les défauts de l'API du dommage et des attaches : un mod ne redéfinit que ce qui l'intéresse (ADR-243 D2, D9). */
class DamageApiDefaultsTest {

    private static final Assembly VUE = new dev.axion.damage.StubAssembly();

    @Test
    @DisplayName("T-1511 : un écouteur du dommage vide ne juge rien : les chocs physiques passent entiers")
    void ecouteurVide() {
        DamageListener listener = new DamageListener() {};
        assertFalse(listener.judgesPhysicalImpacts());
        assertEquals(1.0f, listener.physicalFactor(VUE));
        listener.impact((DamageEvent) null);
        listener.stageChanged(VUE, null);
        listener.deformed(VUE);
    }

    @Test
    @DisplayName("T-1747 : une assembly qui ne montre pas sa tôle le dit ; les défauts d'une vue se tirent de ses régions")
    void vueDeLaTole() {
        assertThrows(UnsupportedOperationException.class, VUE::deformation);
        assertThrows(UnsupportedOperationException.class, VUE::placer);
        assertFalse(vue(List.of()).isDeformed());
        RegionView intacte = new RegionView("a", "capot", 2, 3, 4, 0f, 0f, 0f, 0, false);
        assertEquals(24, intacte.nodes());
        assertFalse(vue(List.of(intacte)).isDeformed());
        RegionView dechiree = new RegionView("b", "capot", 2, 2, 2, 0f, 0f, 0f, 1, false);
        assertTrue(vue(List.of(intacte, dechiree)).isDeformed(), "une cellule déchirée suffit");
        assertEquals(2, vue(List.of(intacte, dechiree)).regionCount());
    }

    private static DeformationView vue(List<RegionView> regions) {
        return (DeformationView) java.lang.reflect.Proxy.newProxyInstance(DeformationView.class.getClassLoader(),
                new Class<?>[] {DeformationView.class}, (proxy, method, args) -> method.isDefault()
                        ? java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args) : regions);
    }

    @Test
    @DisplayName("T-1511 : le service NONE perd l'impact et le dit : ticket résolu LOST, aucune part, journal vide")
    void serviceNone() {
        DamageTicket ticket = DamageService.NONE.apply(VUE, null);
        assertTrue(ticket.isDone());
        assertEquals(DamageOutcome.Status.LOST, ticket.outcome().orElseThrow().status());
        List<DamageOutcome> vus = new ArrayList<>();
        ticket.whenDone(vus::add);
        assertEquals(1, vus.size());
        assertTrue(DamageService.NONE.recent(10).isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> DamageService.NONE.parts(VUE));
    }

    @Test
    @DisplayName("T-1511 : un écouteur d'attaches qui ne connaît que les anciennes méthodes reçoit encore tout, acteur ignoré")
    void ancienEcouteurDAttaches() {
        List<String> vus = new ArrayList<>();
        AttachmentListener ancien = new AttachmentListener() {
            @Override
            public boolean allow(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket,
                    String kind) {
                vus.add("allow " + kind);
                return false;
            }

            @Override
            public void attached(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket,
                    String kind) {
                vus.add("attached " + kind);
            }

            @Override
            public void detached(Assembly assembly, String socket, Optional<Assembly> other, String otherSocket,
                    String cause) {
                vus.add("detached " + cause);
            }
        };
        assertFalse(ancien.allow(VUE, "s", Optional.empty(), null, "rope", Optional.empty()));
        ancien.attached(VUE, "s", Optional.empty(), null, "rope", Optional.empty());
        ancien.restored(VUE, "s", Optional.empty(), null, "rope");
        ancien.detached(VUE, "s", Optional.empty(), null, "broken", Optional.empty());
        assertEquals(List.of("allow rope", "attached rope", "detached broken"), vus);
        assertTrue(ancien.allowDetach(VUE, "s", Optional.empty(), null, Optional.empty()),
                "sans avis, une détache voulue est permise");
    }
}
