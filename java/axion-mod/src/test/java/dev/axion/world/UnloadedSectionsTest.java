package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DimensionTerrain;
import dev.axion.api.physics.DimensionTerrain.Terrain;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import dev.axion.world.UnloadedSections.Column;
import dev.axion.world.UnloadedSections.Reason;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** T-467 : quand une section non chargée est vide (ADR-212 D6, R-647, CAP-112). */
class UnloadedSectionsTest {

    /** L'Overworld : de -64 à 319, sections -4 à 19. */
    private static Column overworld(boolean none, int ground, int margin) {
        return new Column(-4, 20, none, ground, margin);
    }

    @Test
    void horsDeLaHauteurDeConstructionVide() {
        Column column = overworld(false, UnloadedSections.NO_GROUND, 0);
        assertEquals(Reason.OUTSIDE_BUILD_HEIGHT, UnloadedSections.section(column, 20), "au-dessus de 319");
        assertEquals(Reason.OUTSIDE_BUILD_HEIGHT, UnloadedSections.section(column, -5), "au-dessous de -64");
        assertEquals(Reason.SOLID, UnloadedSections.section(column, 19), "la plus haute section bâtissable");
        assertEquals(Reason.SOLID, UnloadedSections.section(column, -4), "la plus basse");
    }

    @Test
    void uneDimensionSansTerrainEstVidePartout() {
        Column column = overworld(true, UnloadedSections.NO_GROUND, 0);
        assertEquals(Reason.DECLARED_NONE, UnloadedSections.section(column, 0));
        assertEquals(Reason.OUTSIDE_BUILD_HEIGHT, UnloadedSections.section(column, 25));
        assertTrue(UnloadedSections.voidSpan(column, -100, 400));
    }

    /** Sol estimé à 70, marge 32 : la première section vide commence au-dessus de 102, soit la section 7 (112). */
    @Test
    void auDessusDuSolEstimePlusLaMarge() {
        Column column = overworld(false, 70, 32);
        assertEquals(Reason.SOLID, UnloadedSections.section(column, 6), "96..111 touche 102");
        assertEquals(Reason.ABOVE_GROUND, UnloadedSections.section(column, 7), "112..127");
        assertEquals(Reason.ABOVE_GROUND, UnloadedSections.section(column, 19));
        // Le bord exact : sol 79, marge 32, premier bloc libre 112 : la section 7 est vide.
        assertEquals(Reason.ABOVE_GROUND, UnloadedSections.section(overworld(false, 79, 32), 7));
        assertEquals(Reason.SOLID, UnloadedSections.section(overworld(false, 80, 32), 7), "113 > 112 : pleine");
    }

    @Test
    void sansSolEstimeLeCasTroisNeSAppliquePas() {
        Column column = overworld(false, UnloadedSections.NO_GROUND, 32);
        assertEquals(Reason.SOLID, UnloadedSections.section(column, 19));
        assertFalse(UnloadedSections.voidSpan(column, 250, 260));
    }

    @Test
    void unCouloirEstVideSeulementSIlNeToucheAucuneSectionPleine() {
        Column column = overworld(false, 70, 32);
        assertTrue(UnloadedSections.voidSpan(column, 112, 200), "au-dessus de la marge");
        assertFalse(UnloadedSections.voidSpan(column, 100, 200), "il entre dans la section 6");
        assertTrue(UnloadedSections.voidSpan(column, -200, -70), "sous le monde");
        assertTrue(UnloadedSections.voidSpan(column, 320, 400), "au-dessus de la hauteur de construction");
        assertFalse(UnloadedSections.voidSpan(column, Double.NaN, 400), "une hauteur inconnue n'est pas du vide");
    }

    /** T-469 : les trois sources du terrain d'une dimension, la plus forte d'abord. */
    @Test
    void laTableDuTerrainSuitLesPrioritesDesDimensions() {
        TerrainTable table = new TerrainTable();
        assertEquals(DimensionTerrain.DEFAULT, table.terrain("axion:vide"));
        long version = table.version();
        table.replace(Source.CONTENT, Map.of("axion:vide", Terrain.NONE));
        assertEquals(new DimensionTerrain(Terrain.NONE, Source.CONTENT), table.terrain("axion:vide"));
        assertTrue(table.version() > version);
        table.setApi("axion:vide", Terrain.NORMAL);
        assertEquals(new DimensionTerrain(Terrain.NORMAL, Source.API), table.terrain("axion:vide"));
        table.replace(Source.SERVER, Map.of("axion:vide", Terrain.NONE));
        assertTrue(table.none("axion:vide"));
        table.replace(Source.SERVER, Map.of());
        table.setApi("axion:vide", null);
        assertEquals(new DimensionTerrain(Terrain.NONE, Source.CONTENT), table.terrain("axion:vide"));
        long stable = table.version();
        table.replace(Source.CONTENT, Map.of("axion:vide", Terrain.NONE));
        assertEquals(stable, table.version(), "rien ne change, le numéro non plus");
        assertThrows(IllegalArgumentException.class, () -> table.replace(Source.NONE, Map.of()));
    }
}
