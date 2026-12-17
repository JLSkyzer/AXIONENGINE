package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DimensionEnvironment.Air;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import dev.axion.api.physics.DimensionEnvironmentSetting;
import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import dev.axion.net.DimensionScaleMessage;
import dev.axion.net.Fragments;
import dev.axion.net.MalformedPacketException;
import dev.axion.net.PlayerSync;
import dev.axion.world.DimensionId;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-214 D1, CAP-83 : l'environnement d'une dimension, de ses trois sources au natif et au monde prédit. */
class EnvironmentTableTest {

    private static final double G = -9.81;
    private static final Air MINCE = new Air(0.5, 0, 8500, 250);

    private static ByteBuffer wrap(SimCommandStream stream) {
        return ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    @DisplayName("ADR-214 D1 : les sources se composent champ par champ, la plus forte d'abord, chacune nommée")
    void prioriteParChamp() {
        EnvironmentTable table = new EnvironmentTable();
        assertEquals(DimensionEnvironmentSetting.NONE, table.setting("monmod:ciel"));
        table.replace(Source.CONTENT, Map.of("monmod:ciel",
                new DimensionEnvironment(new Vector(0, -3, 0), new Vector(1, 0, 0), MINCE)));
        table.setApi("monmod:ciel", new DimensionEnvironment(null, new Vector(2, 0, 0), null));
        table.replace(Source.SERVER, Map.of("monmod:ciel", new DimensionEnvironment(null, new Vector(3, 0, 0), null)));
        DimensionEnvironmentSetting lu = table.setting("monmod:ciel");
        assertEquals(new DimensionEnvironment(new Vector(0, -3, 0), new Vector(3, 0, 0), MINCE), lu.environment());
        assertEquals(Source.CONTENT, lu.gravity());
        assertEquals(Source.SERVER, lu.wind());
        assertEquals(Source.CONTENT, lu.air());
        assertEquals(3, table.layersOf("monmod:ciel").size());

        // Le serveur se retire : l'API reprend le vent ; l'API se retire : le contenu.
        table.replace(Source.SERVER, Map.of());
        assertEquals(new Vector(2, 0, 0), table.setting("monmod:ciel").environment().wind());
        assertEquals(Source.API, table.setting("monmod:ciel").wind());
        table.setApi("monmod:ciel", DimensionEnvironment.NONE);
        assertEquals(new Vector(1, 0, 0), table.setting("monmod:ciel").environment().wind());

        // Résolu : ce qui n'est pas dit prend la valeur par défaut.
        EnvironmentTable seul = new EnvironmentTable();
        seul.setApi("m:d", new DimensionEnvironment(null, new Vector(4, 0, 0), null));
        EnvironmentTable.Resolved resolu = seul.resolved("m:d", G);
        assertEquals(new Vector(0, G, 0), resolu.gravity());
        assertNull(resolu.air());
        assertEquals(Air.STANDARD_DENSITY, resolu.airDensityAt(5000));
        assertEquals(Air.DEFAULT_TEMPERATURE, resolu.airTemperature());
        assertThrows(IllegalArgumentException.class, () -> seul.replace(Source.NONE, Map.of()));
    }

    @Test
    @DisplayName("ADR-214 D1 : le natif reçoit l'environnement résolu une fois par changement, l'air au drapeau AIR_PRESENT")
    void versLeNatif() {
        EnvironmentTable table = new EnvironmentTable();
        SimCommandStream rien = new SimCommandStream();
        table.encodeChanges(rien, G);
        assertEquals(0, rien.count(), "une dimension que personne ne règle n'envoie rien : le natif a physics.gravity");
        assertFalse(table.pending(G));

        table.setApi("monmod:ciel", new DimensionEnvironment(new Vector(0, -1.62, 0), new Vector(5, 0, 0), MINCE));
        assertTrue(table.pending(G));
        SimCommandStream envoi = new SimCommandStream();
        table.encodeChanges(envoi, G);
        assertEquals(1, envoi.count());
        ByteBuffer b = wrap(envoi);
        assertEquals(SimCommandStream.OP_SET_DIMENSION_ENV, b.getInt(8));
        assertEquals(DimensionId.of("monmod:ciel"), b.getLong(16));
        assertEquals(-1.62f, b.getFloat(28), "gravity.y");
        assertEquals(5f, b.getFloat(36), "wind.x");
        assertEquals(SimCommandStream.AIR_PRESENT, b.getInt(56));
        assertEquals(0.5f, b.getFloat(60), "air_density");
        assertEquals(250f, b.getFloat(72), "air_temperature");
        assertFalse(table.pending(G));
        SimCommandStream encore = new SimCommandStream();
        table.encodeChanges(encore, G);
        assertEquals(0, encore.count(), "une fois");

        // physics.gravity change : une dimension qui ne dit pas sa gravité la reçoit de nouveau.
        table.setApi("m:vent", new DimensionEnvironment(null, new Vector(1, 0, 0), null));
        table.encodeChanges(new SimCommandStream(), G);
        SimCommandStream gravite = new SimCommandStream();
        table.encodeChanges(gravite, -3.0);
        assertEquals(1, gravite.count(), "seule m:vent suit physics.gravity");
        assertEquals(-3f, wrap(gravite).getFloat(28));
        assertEquals(0, wrap(gravite).getInt(56), "sans air");

        // Retiré : part une fois aux valeurs par défaut, puis s'oublie.
        table.setApi("monmod:ciel", DimensionEnvironment.NONE);
        SimCommandStream retrait = new SimCommandStream();
        table.encodeChanges(retrait, -3.0);
        assertEquals(1, retrait.count());
        assertEquals(-3f, wrap(retrait).getFloat(28));
        assertEquals(0f, wrap(retrait).getFloat(36), "vent nul");
        assertEquals(0, wrap(retrait).getInt(56), "air standard");
        assertFalse(table.pending(-3.0));

        // Une session native neuve reçoit tout de nouveau.
        table.markChanged();
        SimCommandStream neuve = new SimCommandStream();
        table.encodeChanges(neuve, -3.0);
        assertEquals(1, neuve.count(), "m:vent seule est encore réglée");
    }

    private static List<DimensionScaleMessage> envoyer(PlayerSync joueur) throws MalformedPacketException {
        List<DimensionScaleMessage> recus = new ArrayList<>();
        Fragments.Reassembler fragments = new Fragments.Reassembler();
        for (byte[] trame : joueur.dimensionScaleFrames(1)) {
            byte[] message = fragments.accept(trame);
            if (message != null) {
                recus.add(DimensionScaleMessage.decode(message));
            }
        }
        return recus;
    }

    @Test
    @DisplayName("ADR-214 D1 : S2C_DimensionScale porte l'environnement ; un joueur sans réglage n'en reçoit pas")
    void replication() throws MalformedPacketException {
        // La gravité part en simple précision : la valeur que le natif reçoit.
        EnvironmentTable.Resolved standard = EnvironmentTable.Resolved.standard((float) G);
        EnvironmentTable.Resolved ciel = new EnvironmentTable.Resolved(new Vector(0, -1.5, 0), new Vector(3, 0, -2),
                MINCE);
        DimensionScaleMessage lu = DimensionScaleMessage.decode(
                new DimensionScaleMessage("monmod:ciel", DistanceScale.NONE, ciel).encode());
        assertEquals(ciel, lu.environment(), "valeurs exactes en simple précision");

        PlayerSync joueur = new PlayerSync(new dev.axion.net.SnapshotSender(10, 32_768), 1000);
        joueur.dimensionScale("minecraft:overworld", DistanceScale.NONE, standard, standard);
        assertTrue(envoyer(joueur).isEmpty(), "rien de réglé : le client applique le défaut de lui-même");
        joueur.dimensionScale("monmod:ciel", DistanceScale.NONE, ciel, standard);
        List<DimensionScaleMessage> recus = envoyer(joueur);
        assertEquals(1, recus.size());
        assertEquals(ciel, recus.get(0).environment());
        joueur.dimensionScale("monmod:ciel", DistanceScale.NONE, ciel, standard);
        assertTrue(envoyer(joueur).isEmpty(), "inchangé");
        joueur.dimensionScale("minecraft:overworld", DistanceScale.NONE, standard, standard);
        recus = envoyer(joueur);
        assertEquals(1, recus.size(), "revenir au défaut se dit, le client ayant un réglage");
        assertEquals(standard, recus.get(0).environment());
    }

    @Test
    @DisplayName("ADR-214 D1 : le monde prédit reçoit l'environnement du serveur, sinon le défaut de la gravité du handshake")
    void mondePredit() {
        long natif = DimensionId.of("monmod:ciel");
        ClientEnvironment client = new ClientEnvironment();
        assertNull(client.effective("monmod:ciel"), "avant le handshake, inconnu");
        SimCommandStream defaut = client.takeIfChanged("monmod:ciel", natif, -5.0);
        assertEquals(1, defaut.count(), "un monde prédit neuf reçoit l'environnement avant son premier pas");
        assertEquals(-5f, wrap(defaut).getFloat(28), "la gravité du serveur, non celle du client");
        assertEquals(0, client.takeIfChanged("monmod:ciel", natif, -5.0).count(), "une fois");

        EnvironmentTable.Resolved ciel = new EnvironmentTable.Resolved(new Vector(0, -1.5, 0), Vector.ZERO, MINCE);
        client.announce(new DimensionScaleMessage("monmod:ciel", DistanceScale.NONE, ciel));
        assertEquals(ciel, client.effective("monmod:ciel", -5.0));
        assertEquals(EnvironmentTable.Resolved.standard(-5.0), client.effective("minecraft:overworld", -5.0),
                "l'annonce ne vaut que pour sa dimension");
        SimCommandStream regle = client.takeIfChanged("monmod:ciel", natif, -5.0);
        assertEquals(1, regle.count());
        assertEquals(SimCommandStream.AIR_PRESENT, wrap(regle).getInt(56));
        assertEquals(Source.NONE, client.announced("monmod:ciel").air(), "les sources ne voyagent pas");
        assertEquals(MINCE, client.announced("monmod:ciel").environment().air());
        assertEquals(DimensionEnvironmentSetting.NONE, client.announced("minecraft:overworld"));

        client.markChanged();
        assertEquals(1, client.takeIfChanged("monmod:ciel", natif, -5.0).count(), "monde prédit neuf");
        client.serverGravity(-5.0);
        assertEquals(ciel, client.effective("monmod:ciel"));
        client.reset();
        assertNull(client.effective("monmod:ciel"));
    }
}
