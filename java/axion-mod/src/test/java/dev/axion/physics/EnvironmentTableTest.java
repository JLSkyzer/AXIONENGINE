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

    private static final DimensionEnvironment.Gusts RAFALES = new DimensionEnvironment.Gusts(4, 48, 6, 0.3, 7);

    @Test
    @DisplayName("ADR-214 D2 : les rafales suivent la référence du natif, se composent par source et ont leur horloge")
    void rafales() throws MalformedPacketException {
        // Les valeurs de référence du natif (forces.rs, adr214_rafales_conformes_a_la_reference).
        Vector a = RAFALES.sample(10.5, 70.25, -33.0, 12.35);
        assertEquals(1.1475905065869143, a.x(), 1e-12);
        assertEquals(0.39539149572275806, a.y(), 1e-12);
        assertEquals(-0.6156326365194059, a.z(), 1e-12);
        Vector b = RAFALES.sample(-1000.0, 64.0, 2500.5, 1234.5);
        assertEquals(-0.381279776758399, b.x(), 1e-12);
        assertEquals(-0.5400916554396604, b.y(), 1e-12);
        assertEquals(0.9847655248394128, b.z(), 1e-12);
        assertEquals(Vector.ZERO, new DimensionEnvironment.Gusts(0, 48, 6, 0.3, 7).sample(1, 2, 3, 4));
        assertThrows(IllegalArgumentException.class, () -> new DimensionEnvironment.Gusts(4, 0, 6, 0.3, 7));
        assertThrows(IllegalArgumentException.class, () -> new DimensionEnvironment.Gusts(4, 48, 6, 1.5, 7));

        // Par source, comme les autres champs ; le natif reçoit les rafales au drapeau GUSTS_PRESENT, puis l'horloge.
        EnvironmentTable table = new EnvironmentTable();
        table.replace(Source.CONTENT, Map.of("m:ciel", new DimensionEnvironment(null, null, null, RAFALES)));
        table.setApi("m:ciel", new DimensionEnvironment(null, new Vector(2, 0, 0), null));
        assertEquals(Source.CONTENT, table.setting("m:ciel").gusts());
        assertEquals(RAFALES, table.resolved("m:ciel", G).gusts());
        SimCommandStream envoi = new SimCommandStream();
        table.encodeChanges(envoi, G);
        assertEquals(SimCommandStream.GUSTS_PRESENT, wrap(envoi).getInt(56));
        assertEquals(4f, wrap(envoi).getFloat(76));
        assertEquals(7, wrap(envoi).getInt(92));
        SimCommandStream horloge = new SimCommandStream();
        table.encodeClock(horloge, 4_321L, G);
        assertEquals(1, horloge.count());
        assertEquals(SimCommandStream.OP_SET_ENV_CLOCK, wrap(horloge).getInt(8));
        assertEquals(4_321L, wrap(horloge).getLong(24));
        table.setApi("m:sans", new DimensionEnvironment(null, new Vector(1, 0, 0), null));
        SimCommandStream seule = new SimCommandStream();
        table.encodeClock(seule, 1L, G);
        assertEquals(1, seule.count(), "une dimension sans rafales n'a pas d'horloge");

        // Le vent au point, rafale comprise, au tick du serveur.
        EnvironmentTable.Resolved resolu = table.resolved("m:ciel", G);
        Vector vent = resolu.windAt(10.5, 70.25, -33.0, 247L);
        assertEquals(2 + RAFALES.sample(10.5, 70.25, -33.0, 247 / 20.0).x(), vent.x(), 1e-12);

        // Le message les porte (AXION-32) ; le monde prédit recale son horloge au tick de chaque pas.
        DimensionScaleMessage lu = DimensionScaleMessage.decode(
                new DimensionScaleMessage("m:ciel", DistanceScale.NONE, resolu).encode());
        DimensionEnvironment.Gusts recues = lu.environment().gusts();
        assertEquals(48.0, recues.length());
        assertEquals(0.3, recues.vertical(), 1e-7, "en simple précision, comme le natif la reçoit");
        assertEquals(7, recues.seed());
        ClientEnvironment client = new ClientEnvironment();
        assertEquals(0, client.clock("m:ciel", 9L, 100L).count(), "sans annonce, aucune horloge");
        client.announce(lu);
        SimCommandStream pas = client.clock("m:ciel", 9L, 100L);
        assertEquals(1, pas.count());
        assertEquals(100L, wrap(pas).getLong(24));
        assertEquals(0, client.clock("m:autre", 9L, 100L).count(), "l'annonce ne vaut que pour sa dimension");
        assertEquals(0, client.clock("m:ciel", 9L, -1L).count(), "avant la première correction, aucune");
    }
}
