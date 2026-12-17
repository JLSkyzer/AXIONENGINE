package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DimensionEnvironment.Gusts;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import dev.axion.api.physics.EnvironmentSample;
import dev.axion.api.physics.EnvironmentZone;
import dev.axion.api.physics.EnvironmentZone.Operation;
import dev.axion.net.EnvironmentZonesMessage;
import dev.axion.net.Fragments;
import dev.axion.net.MalformedPacketException;
import dev.axion.net.PlayerSync;
import dev.axion.net.SnapshotSender;
import dev.axion.world.DimensionId;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-214 D3, ADR-220 D1 : les zones d'environnement d'un mod, de l'API au natif et au monde prédit. */
class EnvironmentZonesTest {

    private static final EnvironmentTable.Resolved BASE = EnvironmentTable.Resolved.standard(-9.81);

    private static EnvironmentZone orage() {
        return EnvironmentZone.box("monmod:orage", new Vector(0, 0, 0), new Vector(100, 100, 100)).fade(10)
                .wind(new Vector(5, 0, 0), Operation.ADD).airDensity(0.5, Operation.MULTIPLY)
                .airTemperature(278, Operation.REPLACE).rain(1).wet(0.8).grip(0.8, Operation.MULTIPLY);
    }

    private static ByteBuffer wrap(SimCommandStream stream) {
        return ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    @DisplayName("ADR-214 D3 : une zone se compose au point, son fondu pondère, et chaque borne refuse en nommant son mod")
    void echantillon() {
        EnvironmentTable.Resolved avec = BASE.withZones(List.of(orage()));
        EnvironmentSample coeur = avec.sample(50, 50, 50, -1);
        assertEquals(5.0, coeur.wind().x(), 1e-12, "ajouté");
        assertEquals(1.225 * 0.5, coeur.airDensity(), 1e-12, "multiplié");
        assertEquals(278.0, coeur.airTemperature(), 1e-12, "remplacé");
        assertEquals(1.0, coeur.rain());
        assertEquals(0.8, coeur.wet(), 1e-12);
        assertEquals(0.8, coeur.grip(), 1e-12);
        EnvironmentSample bord = avec.sample(5, 50, 50, -1);
        assertEquals(2.5, bord.wind().x(), 1e-12, "à mi-fondu, la moitié");
        assertEquals(0.5, bord.rain(), 1e-12);
        EnvironmentSample dehors = avec.sample(-5, 50, 50, -1);
        assertEquals(BASE.sample(-5, 50, 50, -1), dehors, "hors de la zone, l'environnement de la dimension");

        // ADR-220 D1 : la gravité d'une zone, au fondu près ; une sphère et toute la dimension.
        EnvironmentZone lune = EnvironmentZone.sphere("monmod:lune", new Vector(0, 64, 0), 20).fade(10)
                .gravity(new Vector(0, -1.62, 0), Operation.REPLACE);
        assertEquals(-1.62, BASE.withZones(List.of(lune)).sample(0, 64, 0, -1).gravity().y(), 1e-12);
        assertEquals((-9.81 - 1.62) / 2, BASE.withZones(List.of(lune)).sample(15, 64, 0, -1).gravity().y(), 1e-12);
        EnvironmentZone partout = EnvironmentZone.dimension("monmod:hiver").airTemperature(-20, Operation.ADD);
        assertEquals(288.15 - 20, BASE.withZones(List.of(partout)).sample(1e6, 0, -1e6, -1).airTemperature(), 1e-9);

        // L'ordre : priorité, puis identifiant.
        EnvironmentZone remplace = EnvironmentZone.box("monmod:calme", new Vector(0, 0, 0), new Vector(100, 100, 100))
                .wind(Vector.ZERO, Operation.REPLACE).priority(1);
        List<EnvironmentZone> ordre = new ArrayList<>(List.of(remplace, orage()));
        ordre.sort(ZoneTable.ORDER);
        assertEquals("monmod:orage", ordre.get(0).id(), "la priorité 0 d'abord");
        assertEquals(0.0, BASE.withZones(ordre).sample(50, 50, 50, -1).wind().x(), 1e-12, "le calme l'emporte, après");

        // Les bornes, nommées avec le mod.
        IllegalArgumentException refus = assertThrows(IllegalArgumentException.class, () -> orage()
                .gravity(new Vector(0, -80, 0), Operation.REPLACE));
        assertTrue(refus.getMessage().contains("du mod monmod") && refus.getMessage().contains("gravity"),
                refus.getMessage());
        assertThrows(IllegalArgumentException.class, () -> orage().wind(new Vector(2e4, 0, 0), Operation.ADD));
        assertThrows(IllegalArgumentException.class, () -> orage().airDensity(-1, Operation.REPLACE));
        assertThrows(IllegalArgumentException.class, () -> orage().airTemperature(0, Operation.REPLACE));
        assertThrows(IllegalArgumentException.class, () -> orage().grip(5, Operation.MULTIPLY));
        assertThrows(IllegalArgumentException.class, () -> orage().rain(1.5));
        assertThrows(IllegalArgumentException.class, () -> orage().fade(-1));
        assertThrows(IllegalArgumentException.class, () -> EnvironmentZone.box("pas un id", Vector.ZERO, Vector.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> EnvironmentZone.box("m:z", new Vector(5, 0, 0), new Vector(0, 1, 1)));
        assertThrows(IllegalArgumentException.class, () -> EnvironmentZone.sphere("m:z", Vector.ZERO, 0));
    }

    @Test
    @DisplayName("ADR-214 D3 : la table plafonne, ordonne, et le natif reçoit SET_ENV_ZONES une fois par changement")
    void table() {
        int[] plafond = {2};
        ZoneTable table = new ZoneTable(() -> plafond[0]);
        table.put("m:d", orage());
        table.put("m:d", orage().priority(-1).fade(2));
        assertEquals(1, table.zones("m:d").size(), "le même identifiant remplace");
        table.put("m:d", EnvironmentZone.dimension("autre:hiver"));
        IllegalStateException trop = assertThrows(IllegalStateException.class,
                () -> table.put("m:d", EnvironmentZone.dimension("tiers:z")));
        assertTrue(trop.getMessage().contains("du mod tiers") && trop.getMessage().contains("environment_max_zones"),
                trop.getMessage());
        assertEquals(List.of("monmod:orage", "autre:hiver"),
                table.zones("m:d").stream().map(EnvironmentZone::id).toList(), "priorité -1 d'abord");

        assertTrue(table.pending());
        SimCommandStream envoi = new SimCommandStream();
        table.encodeChanges(envoi);
        assertFalse(table.pending());
        ByteBuffer b = wrap(envoi);
        assertEquals(SimCommandStream.OP_SET_ENV_ZONES, b.getInt(8));
        assertEquals(16 + 2 * 128, b.getInt(12));
        assertEquals(DimensionId.of("m:d"), b.getLong(16));
        assertEquals(2, b.getInt(24));
        int zone = 32;
        assertEquals(0, b.getInt(zone), "une boîte");
        assertEquals(1 | 4 | 8 | 16, b.getInt(zone + 4), "vent, densité, température, adhérence");
        assertEquals(1 | (2 << 4) | (0 << 6) | (2 << 8), b.getInt(zone + 8), "ajouter, multiplier, remplacer, multiplier");
        assertEquals(2f, b.getFloat(zone + 12), "fondu");
        assertEquals(100.0, b.getDouble(zone + 40 + 16), "max.z");
        assertEquals(5f, b.getFloat(zone + 64), "vent x");
        assertEquals(0.5f, b.getFloat(zone + 88));
        assertEquals(278f, b.getFloat(zone + 92));
        assertEquals(0.8f, b.getFloat(zone + 96));
        assertEquals(2, b.getInt(zone + 128), "la seconde zone couvre toute la dimension");

        SimCommandStream rien = new SimCommandStream();
        table.encodeChanges(rien);
        assertEquals(0, rien.count(), "une fois");
        assertTrue(table.remove("m:d", "autre:hiver"));
        assertFalse(table.remove("m:d", "autre:hiver"));
        table.markChanged();
        SimCommandStream neuve = new SimCommandStream();
        table.encodeChanges(neuve);
        assertEquals(1, wrap(neuve).getInt(24), "une session neuve reçoit ce qui reste");
        plafond[0] = 0;
        assertThrows(IllegalStateException.class, () -> table.view("m:e").put(orage()), "plafond nul : aucune zone");
    }

    private static List<EnvironmentZonesMessage> envoyer(PlayerSync joueur) throws MalformedPacketException {
        List<EnvironmentZonesMessage> recus = new ArrayList<>();
        Fragments.Reassembler fragments = new Fragments.Reassembler();
        for (byte[] trame : joueur.environmentZonesFrames(1)) {
            byte[] message = fragments.accept(trame);
            if (message != null) {
                recus.add(EnvironmentZonesMessage.decode(message));
            }
        }
        return recus;
    }

    @Test
    @DisplayName("ADR-214 D3 : les zones partent aux joueurs de la dimension et au monde prédit, sans le mod chez le client")
    void replication() throws MalformedPacketException {
        EnvironmentZone rafales = EnvironmentZone.sphere("monmod:grain", new Vector(10, 64, -3), 30).priority(-2)
                .gusts(new Gusts(6, 32, 4, 0.5, -7)).gravity(new Vector(0, -3, 0), Operation.MULTIPLY).wet(0.25);
        EnvironmentZonesMessage lu = EnvironmentZonesMessage.decode(
                new EnvironmentZonesMessage("m:d", List.of(orage(), rafales)).encode());
        assertEquals("m:d", lu.dimension());
        assertEquals(2, lu.zones().size());
        assertEquals(orage().wind(), lu.zones().get(0).wind());
        assertEquals(0.8, lu.zones().get(0).grip().value(), 1e-7);
        assertEquals(-7, lu.zones().get(1).gusts().seed());
        assertEquals(-2, lu.zones().get(1).priority());
        assertEquals(EnvironmentZone.Shape.SPHERE, lu.zones().get(1).shape());

        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, 32_768), 1000);
        joueur.environmentZones("minecraft:overworld", 0, List.of());
        assertTrue(envoyer(joueur).isEmpty(), "aucune zone, jamais : rien à dire");
        joueur.environmentZones("m:d", 3, List.of(orage()));
        assertEquals(1, envoyer(joueur).size());
        joueur.environmentZones("m:d", 3, List.of(orage()));
        assertTrue(envoyer(joueur).isEmpty(), "inchangé");
        joueur.environmentZones("minecraft:overworld", 0, List.of());
        List<EnvironmentZonesMessage> retrait = envoyer(joueur);
        assertEquals(1, retrait.size(), "quitter la dimension se dit : le monde prédit les retire");
        assertTrue(retrait.get(0).zones().isEmpty());

        ClientEnvironment client = new ClientEnvironment();
        client.serverGravity(-9.81);
        long natif = DimensionId.of("m:d");
        SimCommandStream neuf = client.takeIfChanged("m:d", natif, -9.81);
        assertEquals(1, neuf.count(), "l'environnement seul : aucune zone à poser dans un monde neuf");
        client.announceZones(lu);
        assertEquals(2, client.effective("m:d").zones().size());
        assertTrue(client.effective("m:autre").zones().isEmpty());
        SimCommandStream zones = client.takeIfChanged("m:d", natif, -9.81);
        assertEquals(1, zones.count());
        assertEquals(SimCommandStream.OP_SET_ENV_ZONES, wrap(zones).getInt(8));
        assertEquals(0, client.takeIfChanged("m:d", natif, -9.81).count(), "une fois");
        assertEquals(1, client.clock("m:d", natif, 50L).count(), "les rafales d'une zone demandent l'horloge");
        SimCommandStream ailleurs = client.takeIfChanged("m:autre", natif, -9.81);
        assertEquals(1, ailleurs.count());
        assertEquals(SimCommandStream.OP_SET_ENV_ZONES, wrap(ailleurs).getInt(8));
        assertEquals(0, wrap(ailleurs).getInt(24), "ailleurs, les zones se retirent du monde prédit");
    }
}
