package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DistanceScale;
import dev.axion.physics.ClientDistanceScale;
import dev.axion.physics.EnvironmentTable;
import dev.axion.physics.SimCommandStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-207 D5 : ce que le client sait de l'échelle des distances, et ce qu'il en règle dans son monde prédit. */
class ClientDistanceScaleTest {

    /** L'environnement d'une dimension que personne ne règle (ADR-214 D1). */
    private static final EnvironmentTable.Resolved STANDARD = EnvironmentTable.Resolved.standard(-9.81);

    private static final long NATIVE = 0x1234_5678_9abc_def0L;

    private static float scaleOf(SimCommandStream stream) {
        return ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN).getFloat(24);
    }

    @Test
    @DisplayName("Sans annonce, rien n'est réglé ; l'annonce vaut pour la dimension qu'elle nomme, et pour elle seule")
    void seulementPourSaDimension() {
        ClientDistanceScale client = new ClientDistanceScale();
        assertEquals(0, client.takeIfChanged("minecraft:overworld", NATIVE).count());
        client.announce(new DimensionScaleMessage("monmod:ciel", DistanceScale.of(10), STANDARD));
        assertEquals(DistanceScale.of(10), client.effective("monmod:ciel"));
        assertTrue(client.effective("minecraft:overworld").isNone(), "l'échelle d'une autre dimension ne vaut pas ici");
        assertEquals(0, client.takeIfChanged("minecraft:overworld", NATIVE).count(), "rien à régler ni à retirer");
        SimCommandStream regle = client.takeIfChanged("monmod:ciel", NATIVE);
        assertEquals(1, regle.count());
        assertEquals(10f, scaleOf(regle));
        assertEquals(0, client.takeIfChanged("monmod:ciel", NATIVE).count(), "une fois");
    }

    @Test
    @DisplayName("Quitter la dimension retire l'échelle du monde prédit ; un monde prédit neuf repart de ce qui est dit")
    void retraitEtMondeNeuf() {
        ClientDistanceScale client = new ClientDistanceScale();
        client.announce(new DimensionScaleMessage("monmod:ciel", DistanceScale.of(10), STANDARD));
        client.takeIfChanged("monmod:ciel", NATIVE);
        SimCommandStream retrait = client.takeIfChanged("minecraft:overworld", NATIVE);
        assertEquals(1, retrait.count());
        assertEquals(1f, scaleOf(retrait), "l'échelle 1 retire le réglage");
        assertEquals(0, client.takeIfChanged("minecraft:overworld", NATIVE).count());
        // Il revient : l'échelle repart.
        assertEquals(10f, scaleOf(client.takeIfChanged("monmod:ciel", NATIVE)));
        // Un monde prédit recréé n'a rien reçu.
        client.markChanged();
        assertEquals(10f, scaleOf(client.takeIfChanged("monmod:ciel", NATIVE)));
    }

    @Test
    @DisplayName("Un changement d'échelle ou d'axes dit par le serveur est réglé ; la déconnexion oublie tout")
    void changementEtReinitialisation() {
        ClientDistanceScale client = new ClientDistanceScale();
        client.announce(new DimensionScaleMessage("monmod:ciel", DistanceScale.of(10), STANDARD));
        client.takeIfChanged("monmod:ciel", NATIVE);
        client.announce(new DimensionScaleMessage("monmod:ciel", new DistanceScale(10, DistanceScale.Axes.ALL, 16, 64), STANDARD));
        SimCommandStream axes = client.takeIfChanged("monmod:ciel", NATIVE);
        assertEquals(1, axes.count());
        assertEquals(1, ByteBuffer.wrap(axes.toBytes()).order(ByteOrder.LITTLE_ENDIAN).getInt(36), "tous les axes");
        client.reset();
        assertTrue(client.effective("monmod:ciel").isNone());
        assertEquals(0, client.takeIfChanged("monmod:ciel", NATIVE).count());
    }
}
