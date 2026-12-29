package dev.axion.damage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.damage.ImpactFlag;
import java.util.Optional;
import java.util.Set;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1508 : un écouteur réduit ou refuse un impact, il ne l'aggrave jamais (ADR-243 D2). */
class ImpactEventTest {

    private static final Assembly VUE = new StubAssembly();

    private static ImpactEvent event(float energy, int flags) {
        return new ImpactEvent(VUE, new Vec3(1, 2, 3), new Vec3(0, 1, 0), energy, flags, false, "minecraft:arrow",
                Optional.empty());
    }

    @Test
    @DisplayName("T-1508 : les réductions se composent par produit, l'énergie d'origine reste lisible")
    void produit() {
        ImpactEvent impact = event(1000f, 0);
        impact.scale(0.5f);
        impact.scale(0.5f);
        assertEquals(250f, impact.energy());
        assertEquals(1000f, impact.originalEnergy());
        assertEquals(0.25f, impact.factor());
        assertFalse(impact.cancelled());
    }

    @Test
    @DisplayName("T-1508 : un facteur supérieur à 1, négatif ou non fini ne change rien : on n'aggrave pas")
    void pasD_aggravation() {
        ImpactEvent impact = event(1000f, 0);
        impact.scale(2f);
        impact.scale(-1f);
        impact.scale(Float.NaN);
        impact.scale(Float.POSITIVE_INFINITY);
        assertEquals(1000f, impact.energy());
        impact.scale(1f);
        assertEquals(1000f, impact.energy());
        impact.scale(0f);
        assertEquals(0f, impact.energy());
        assertEquals(0f, impact.factor());
    }

    @Test
    @DisplayName("T-1508 : un refus est définitif : l'énergie et le facteur tombent à zéro, même si on réduit après")
    void refus() {
        ImpactEvent impact = event(1000f, 0);
        impact.cancel();
        impact.scale(0.5f);
        assertTrue(impact.cancelled());
        assertEquals(0f, impact.energy());
        assertEquals(0f, impact.factor());
        assertEquals(1000f, impact.originalEnergy());
    }

    @Test
    @DisplayName("T-1508 : la nature de l'impact se lit des bits, dans l'ordre d'ImpactFlag")
    void natures() {
        assertEquals(Set.of(), event(1f, 0).flags());
        assertEquals(Set.of(ImpactFlag.SHARP), event(1f, 1).flags());
        assertEquals(Set.of(ImpactFlag.BLUNT, ImpactFlag.CONTINUOUS), event(1f, (1 << 1) | (1 << 3)).flags());
        assertEquals(Set.of(ImpactFlag.values()), event(1f, 0b1111).flags());
        assertEquals("minecraft:arrow", event(1f, 0).cause());
    }
}
