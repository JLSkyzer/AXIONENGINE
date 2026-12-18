package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import dev.axion.world.DimensionId;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-207 D5, Q3 : les trois sources d'échelle des distances, leur priorité, et ce que le natif en reçoit. */
class DistanceScaleTableTest {

    private static final String OVERWORLD = "minecraft:overworld";
    private static final DistanceScale DIX = DistanceScale.of(10);
    private static final DistanceScale CENT = DistanceScale.of(100);
    private static final DistanceScale MILLE = DistanceScale.of(1000);

    @Test
    @DisplayName("ADR-207 Q3 : le serveur l'emporte, puis l'API, puis le contenu des mods")
    void priorite() {
        DistanceScaleTable table = new DistanceScaleTable();
        assertEquals(new DistanceScaleSetting(DistanceScale.NONE, Source.NONE), table.setting(OVERWORLD));
        table.replace(Source.CONTENT, Map.of(OVERWORLD, DIX));
        assertEquals(new DistanceScaleSetting(DIX, Source.CONTENT), table.setting(OVERWORLD));
        table.setApi(OVERWORLD, CENT);
        assertEquals(new DistanceScaleSetting(CENT, Source.API), table.setting(OVERWORLD));
        table.replace(Source.SERVER, Map.of(OVERWORLD, MILLE));
        assertEquals(new DistanceScaleSetting(MILLE, Source.SERVER), table.setting(OVERWORLD));
        assertEquals(Map.of(Source.SERVER, MILLE, Source.API, CENT, Source.CONTENT, DIX), table.layersOf(OVERWORLD));
        // Retirer une source laisse parler la suivante.
        table.replace(Source.SERVER, Map.of());
        assertEquals(new DistanceScaleSetting(CENT, Source.API), table.setting(OVERWORLD));
        table.setApi(OVERWORLD, DistanceScale.NONE);
        assertEquals(new DistanceScaleSetting(DIX, Source.CONTENT), table.setting(OVERWORLD));
        table.replace(Source.CONTENT, Map.of());
        assertEquals(new DistanceScaleSetting(DistanceScale.NONE, Source.NONE), table.setting(OVERWORLD));
        assertTrue(table.settings().isEmpty());
    }

    @Test
    @DisplayName("Une source qui dit l'échelle 1 ne dit rien : la suivante parle")
    void uneEchelleDeUnNeDitRien() {
        DistanceScaleTable table = new DistanceScaleTable();
        table.replace(Source.CONTENT, Map.of(OVERWORLD, DIX));
        table.replace(Source.SERVER, Map.of(OVERWORLD, DistanceScale.NONE));
        assertEquals(new DistanceScaleSetting(DIX, Source.CONTENT), table.setting(OVERWORLD));
    }

    @Test
    @DisplayName("Le natif ne reçoit que ce qui a changé ; une session neuve reçoit tout ; un réglage retiré part à 1")
    void envoi() {
        DistanceScaleTable table = new DistanceScaleTable();
        assertFalse(table.pending());
        assertEquals(0, envoyer(table).count());
        table.setApi(OVERWORLD, DIX);
        assertTrue(table.pending());
        SimCommandStream premier = envoyer(table);
        assertEquals(1, premier.count());
        ByteBuffer b = ByteBuffer.wrap(premier.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.OP_SET_DISTANCE_SCALE, b.getInt(8));
        assertEquals(DimensionId.of(OVERWORLD), b.getLong(16));
        assertEquals(10f, b.getFloat(24));
        assertEquals(16f, b.getFloat(28));
        assertEquals(64f, b.getFloat(32));
        assertEquals(SimCommandStream.DISTANCE_AXES_HORIZONTAL, b.getInt(36));
        assertFalse(table.pending());
        assertEquals(0, envoyer(table).count(), "rien n'a changé");
        // Une session native neuve n'a rien reçu.
        table.markChanged();
        assertTrue(table.pending());
        assertEquals(1, envoyer(table).count());
        // Un réglage retiré part avec l'échelle 1.
        table.setApi(OVERWORLD, DistanceScale.NONE);
        assertTrue(table.pending());
        ByteBuffer retrait = ByteBuffer.wrap(envoyer(table).toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(1f, retrait.getFloat(24));
        assertFalse(table.pending());
        assertEquals(0, envoyer(table).count());
        // Un réglage qui change d'échelle repart, sur ses trois axes.
        table.setApi(OVERWORLD, new DistanceScale(50, DistanceScale.Axes.ALL, 4, 20));
        ByteBuffer tout = ByteBuffer.wrap(envoyer(table).toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(50f, tout.getFloat(24));
        assertEquals(SimCommandStream.DISTANCE_AXES_ALL, tout.getInt(36));
    }

    @Test
    @DisplayName("Le numéro de version change à chaque changement d'une source, pas quand rien ne change")
    void version() {
        DistanceScaleTable table = new DistanceScaleTable();
        long v0 = table.version();
        table.setApi(OVERWORLD, DIX);
        long v1 = table.version();
        assertTrue(v1 > v0);
        table.setApi(OVERWORLD, DIX);
        assertEquals(v1, table.version(), "même réglage");
        table.replace(Source.SERVER, Map.of(OVERWORLD, CENT));
        assertTrue(table.version() > v1);
        assertThrows(IllegalArgumentException.class, () -> table.replace(Source.NONE, Map.of()));
    }

    @Test
    @DisplayName("ADR-207 D5 : une échelle hors de 1 à 10 000, ou une bande qui n'est pas 0 ≤ near < far, est refusée et nommée")
    void bornes() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> DistanceScale.of(0.5)).getMessage()
                .startsWith("scale : "));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> DistanceScale.of(10_001)).getMessage()
                .startsWith("scale : "));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> DistanceScale.of(Double.NaN)).getMessage()
                .startsWith("scale : "));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> new DistanceScale(10, DistanceScale.Axes.ALL, 64, 64)).getMessage().startsWith("near, far : "));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> new DistanceScale(10, DistanceScale.Axes.ALL, -1, 64)).getMessage().startsWith("near, far : "));
        assertTrue(DistanceScale.of(1).isNone());
        assertFalse(DistanceScale.of(1.5).isNone());
        assertEquals(DistanceScale.NONE, DistanceScale.of(1));
        // Les bornes elles-mêmes sont permises.
        DistanceScale.of(10_000);
        new DistanceScale(1, DistanceScale.Axes.ALL, 0, 1);
    }

    @Test
    @DisplayName("A181 : une dimension compte à l'échelle pour son relief dès qu'une de ses assemblies a la sienne")
    void dimensionsALEchelle() {
        DistanceScaleTable table = new DistanceScaleTable();
        assertEquals(java.util.Set.of(), table.scaledDimensions());
        table.replace(Source.CONTENT, Map.of(OVERWORLD, DIX, "minecraft:the_end", DistanceScale.NONE));
        assertEquals(java.util.Set.of(OVERWORLD), table.scaledDimensions());
        table.assemblyScaled(java.util.Set.of("minecraft:the_nether"));
        assertEquals(java.util.Set.of(OVERWORLD, "minecraft:the_nether"), table.scaledDimensions());
        assertEquals(new DistanceScaleSetting(DistanceScale.NONE, Source.NONE), table.setting("minecraft:the_nether"),
                "le réglage de la dimension n'en change pas");
        table.assemblyScaled(java.util.Set.of());
        assertEquals(java.util.Set.of(OVERWORLD), table.scaledDimensions());
    }

    private static SimCommandStream envoyer(DistanceScaleTable table) {
        SimCommandStream stream = new SimCommandStream();
        table.encodeChanges(stream);
        return stream;
    }
}
