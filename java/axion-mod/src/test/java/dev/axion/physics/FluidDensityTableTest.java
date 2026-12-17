package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.FluidDensitySetting;
import dev.axion.api.physics.FluidDensitySetting.Source;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-213 D3 : la densité d'un fluide, de ses trois sources. */
class FluidDensityTableTest {

    @Test
    @DisplayName("ADR-213 D3 : le serveur l'emporte sur l'API, l'API sur le contenu, le contenu sur le type du fluide")
    void priorite() {
        FluidDensityTable table = new FluidDensityTable();
        assertEquals(new FluidDensitySetting(1000, Source.FLUID_TYPE), table.setting("minecraft:water", 1000));
        assertEquals(1000f, table.densityOf("minecraft:water", 1000f));
        table.replace(Source.CONTENT, Map.of("minecraft:water", 1025f));
        assertEquals(new FluidDensitySetting(1025, Source.CONTENT), table.setting("minecraft:water", 1000));
        table.set(Source.API, "minecraft:water", 1030.0);
        assertEquals(new FluidDensitySetting(1030, Source.API), table.setting("minecraft:water", 1000));
        table.replace(Source.SERVER, Map.of("minecraft:water", 990f));
        assertEquals(new FluidDensitySetting(990, Source.SERVER), table.setting("minecraft:water", 1000));
        assertEquals(990f, table.densityOf("minecraft:water", 1000f));
        assertEquals(Map.of("minecraft:water", 990f), table.effective());
        // Retirée, une source laisse parler la suivante.
        table.replace(Source.SERVER, Map.of());
        assertEquals(1030f, table.densityOf("minecraft:water", 1000f));
        table.set(Source.API, "minecraft:water", null);
        assertEquals(1025f, table.densityOf("minecraft:water", 1000f));
        // Un autre type garde la sienne.
        assertEquals(3000f, table.densityOf("minecraft:lava", 3000f));
    }

    @Test
    @DisplayName("ADR-213 D3 : la version ne change que si ce qui est en vigueur change")
    void version() {
        FluidDensityTable table = new FluidDensityTable();
        int depart = table.version();
        table.replace(Source.CONTENT, Map.of());
        assertEquals(depart, table.version(), "rien n'a changé");
        table.replace(Source.CONTENT, Map.of("minecraft:lava", 3100f));
        int apres = table.version();
        assertNotEquals(depart, apres);
        // Une source plus faible, recouverte, ne change rien à ce qui est en vigueur.
        table.replace(Source.SERVER, Map.of("minecraft:lava", 2900f));
        int recouverte = table.version();
        assertNotEquals(apres, recouverte);
        table.replace(Source.CONTENT, Map.of("minecraft:lava", 3200f));
        assertEquals(recouverte, table.version(), "recouverte par le serveur");
    }

    @Test
    @DisplayName("ADR-213 D3 : une densité non finie ou hors bornes est refusée, nommée ; nulle ou négative, elle vaut")
    void bornes() {
        FluidDensityTable table = new FluidDensityTable();
        for (double faute : new double[] {Double.NaN, Double.POSITIVE_INFINITY, 100_001, -100_001}) {
            IllegalArgumentException refus = assertThrows(IllegalArgumentException.class,
                    () -> table.set(Source.API, "minecraft:water", faute));
            assertTrue(refus.getMessage().startsWith("density"), refus.getMessage());
        }
        assertThrows(IllegalArgumentException.class, () -> table.replace(Source.FLUID_TYPE, Map.of()));
        table.set(Source.API, "monmod:gaz", -5.0);
        assertEquals(-5f, table.densityOf("monmod:gaz", 0f), "une densité négative ne porte pas, mais se règle");
        assertTrue(table.effective().containsKey("monmod:gaz"));
    }
}
