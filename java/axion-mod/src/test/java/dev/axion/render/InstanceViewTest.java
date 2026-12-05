package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalDouble;
import java.util.OptionalInt;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** La distance de dessin et le biais de LOD d'une assembly (ADR-194). */
class InstanceViewTest {

    private static final DefinitionRender DEFINITION = new DefinitionRender(48.0, 1);

    @Test
    @DisplayName("ADR-194 D1 et D2 : chaque valeur de l'assembly remplace la sienne dans la definition, l'une sans l'autre")
    void chaqueValeurRemplaceLaSienne() {
        assertSame(DEFINITION, InstanceView.NONE.over(DEFINITION));
        assertEquals(new DefinitionRender(200.0, 1),
                InstanceView.NONE.withRenderDistance(OptionalDouble.of(200.0)).over(DEFINITION));
        assertEquals(new DefinitionRender(48.0, -2),
                InstanceView.NONE.withLodBias(OptionalInt.of(-2)).over(DEFINITION));
        InstanceView both = new InstanceView(OptionalDouble.of(0.0), OptionalInt.of(3));
        assertEquals(new DefinitionRender(0.0, 3), both.over(DefinitionRender.NONE));
        assertTrue(both.over(DEFINITION).hides(0.25), "à 0 bloc, rien ne se dessine hors de la boîte");
        assertSame(DEFINITION, both.withRenderDistance(OptionalDouble.empty()).withLodBias(OptionalInt.empty())
                .over(DEFINITION));
    }

    @Test
    @DisplayName("ADR-194 D1 : distance de 0 à 100 000, biais de -2 à 3, le reste est refusé en le nommant")
    void lesBornes() {
        for (double refused : new double[] {-0.001, 100_000.5, Double.NaN, Double.POSITIVE_INFINITY}) {
            IllegalArgumentException refusal = assertThrows(IllegalArgumentException.class,
                    () -> InstanceView.NONE.withRenderDistance(OptionalDouble.of(refused)));
            assertTrue(refusal.getMessage().contains("100000"), refusal.getMessage());
        }
        for (int refused : new int[] {-3, 4, 127}) {
            IllegalArgumentException refusal = assertThrows(IllegalArgumentException.class,
                    () -> InstanceView.NONE.withLodBias(OptionalInt.of(refused)));
            assertTrue(refusal.getMessage().contains("-2"), refusal.getMessage());
        }
        InstanceView.NONE.withRenderDistance(OptionalDouble.of(100_000.0)).withLodBias(OptionalInt.of(-2));
    }

    @Test
    @DisplayName("ADR-194 D3 : -1 et 127 disent l'absence sur le réseau ; une valeur hors bornes reçue ne vaut rien")
    void surLeReseau() {
        assertEquals(-1.0f, InstanceView.NONE.distanceData());
        assertEquals((byte) 127, InstanceView.NONE.biasData());
        InstanceView view = new InstanceView(OptionalDouble.of(64.5), OptionalInt.of(-1));
        assertEquals(view, InstanceView.ofData(view.distanceData(), view.biasData()));
        assertSame(InstanceView.NONE, InstanceView.ofData(-1.0f, (byte) 127));
        assertSame(InstanceView.NONE, InstanceView.ofData(Float.NaN, (byte) 9));
        assertEquals(new InstanceView(OptionalDouble.empty(), OptionalInt.of(0)), InstanceView.ofData(2.0e9f, (byte) 0));
    }

    @Test
    @DisplayName("ADR-194 D6 : la commande dit les valeurs de l'assembly, celles de la definition et celles qui valent")
    void ceQueDitLaCommande() {
        assertEquals("distance de dessin : assembly absente, definition 48, vaut 48 ; "
                        + "biais de LOD : assembly absent, definition 1, vaut 1",
                InstanceView.NONE.describe(DEFINITION));
        assertEquals("distance de dessin : assembly 12.5, definition sans limite, vaut 12.5 ; "
                        + "biais de LOD : assembly -2, definition 0, vaut -2",
                new InstanceView(OptionalDouble.of(12.5), OptionalInt.of(-2)).describe(DefinitionRender.NONE));
    }
}
