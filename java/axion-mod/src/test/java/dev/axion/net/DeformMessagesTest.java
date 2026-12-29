package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.entity.PartStates;
import dev.axion.physics.DeformNetBlock;
import dev.axion.physics.SimCommandStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-240 : les messages de la déformation et du dommage, et ce que Java en lit du natif. */
class DeformMessagesTest {

    @Test
    @DisplayName("T-1453 : chaque message se relit à l'identique")
    void allerRetour() throws MalformedPacketException {
        ImpactsMessage impacts = new ImpactsMessage(300, List.of(new ImpactsMessage.Block(7, 2, new byte[] {1, 2, 3})));
        ImpactsMessage relu = ImpactsMessage.decode(impacts.encode());
        assertEquals(300, relu.sequence());
        assertEquals(7, relu.blocks().get(0).handle());
        assertEquals(2, relu.blocks().get(0).impacts());
        assertArrayEquals(new byte[] {1, 2, 3}, relu.blocks().get(0).bytes());

        byte[] blob = new DeformFixtures().region(5, 1, 4, 9, 12).snapshot(5);
        DeformSnapshotMessage instantane = DeformSnapshotMessage.decode(new DeformSnapshotMessage(8, 5, blob).encode());
        assertEquals(8, instantane.sequence());
        assertEquals(5, instantane.handle());
        assertArrayEquals(blob, instantane.blob());

        DamageStateMessage dommage = new DamageStateMessage(List.of(new DamageStateMessage.Entry(5,
                List.of(new DamageStateMessage.Part(3, 5, 0), new DamageStateMessage.Part(200, 1, 254)))));
        assertEquals(dommage, DamageStateMessage.decode(dommage.encode()));

        byte[] empreintes = new DeformFixtures().region(5, 1, 4, 9, 0).region(5, 9, 0xFFFFFFFFL, -1, 0).digests(5);
        AckMessage lu = AckMessage.decode(new AckMessage(12, List.of(4), new AckMessage.Digests(8,
                List.of(new AckMessage.EngineDigests(5, true, empreintes)))).encode());
        assertEquals(12, lu.lastSequence());
        assertEquals(8, lu.digests().sequence());
        assertTrue(lu.digests().engines().get(0).resend());
        assertArrayEquals(empreintes, lu.digests().engines().get(0).digests());
        assertEquals(0xFFFFFFFFL, DeformDigests.read(empreintes).get(9).lastSeq());
    }

    @Test
    @DisplayName("T-1454, R-1650 : un message tronqué ou allongé d'un octet est refusé ; des octets au hasard ne lèvent rien d'autre")
    void malFormes() {
        byte[] blob = new DeformFixtures().region(5, 1, 4, 9, 12).snapshot(5);
        List<byte[]> sains = List.of(
                new ImpactsMessage(3, List.of(new ImpactsMessage.Block(7, 2, new byte[] {1, 2, 3}))).encode(),
                new DeformSnapshotMessage(8, 5, blob).encode(),
                new DamageStateMessage(List.of(new DamageStateMessage.Entry(5,
                        List.of(new DamageStateMessage.Part(3, 5, 0))))).encode(),
                new AckMessage(1, List.of(), new AckMessage.Digests(8, List.of(new AckMessage.EngineDigests(5, false,
                        new DeformFixtures().region(5, 1, 4, 9, 0).digests(5))))).encode());
        for (byte[] sain : sains) {
            for (int longueur = 1; longueur < sain.length; longueur++) {
                byte[] court = Arrays.copyOf(sain, longueur);
                assertThrows(MalformedPacketException.class, () -> decode(court), "genre " + sain[0] + ", " + longueur);
            }
            byte[] long1 = Arrays.copyOf(sain, sain.length + 1);
            assertThrows(MalformedPacketException.class, () -> decode(long1));
        }
        Random hasard = new Random(1440);
        for (int essai = 0; essai < 20_000; essai++) {
            byte[] message = sains.get(essai % sains.size()).clone();
            for (int coups = 1 + hasard.nextInt(4); coups > 0; coups--) {
                message[1 + hasard.nextInt(message.length - 1)] = (byte) hasard.nextInt();
            }
            try {
                decode(message);
            } catch (MalformedPacketException refuse) {
                assertTrue(refuse.getMessage() != null);
            }
        }
    }

    private static void decode(byte[] message) throws MalformedPacketException {
        switch (message[0]) {
            case MessageKinds.IMPACTS -> ImpactsMessage.decode(message);
            case MessageKinds.DEFORM_SNAPSHOT -> DeformSnapshotMessage.decode(message);
            case MessageKinds.DAMAGE_STATE -> DamageStateMessage.decode(message);
            default -> AckMessage.decode(message);
        }
    }

    @Test
    @DisplayName("T-1454 : hors bornes — étape 6, bloc de 65 impacts, bloc vide, empreintes hors d'ordre, autre version d'instantané")
    void horsBornes() {
        assertThrows(MalformedPacketException.class, () -> DamageStateMessage.decode(new DamageStateMessage(List.of(
                new DamageStateMessage.Entry(5, List.of(new DamageStateMessage.Part(3, 6, 0))))).encode()));
        assertThrows(MalformedPacketException.class, () -> DamageStateMessage.decode(new DamageStateMessage(List.of()).encode()));
        assertThrows(MalformedPacketException.class, () -> ImpactsMessage.decode(new ImpactsMessage(1, List.of()).encode()));
        for (int impacts : new int[] {0, 65}) {
            assertThrows(MalformedPacketException.class, () -> ImpactsMessage.decode(new ImpactsMessage(1,
                    List.of(new ImpactsMessage.Block(7, impacts, new byte[1]))).encode()));
        }
        assertThrows(MalformedPacketException.class, () -> ImpactsMessage.decode(new ImpactsMessage(1,
                List.of(new ImpactsMessage.Block(7, 1, new byte[0]))).encode()));
        assertThrows(MalformedPacketException.class, () -> DeformDigests.read(new WireWriter(32).varUInt(2)
                .varUInt(4).varULong(1).i64(1).varUInt(4).varULong(1).i64(1).toByteArray()));
        byte[] blob = new DeformFixtures().region(5, 1, 4, 9, 12).snapshot(5);
        blob[0] = 1;
        assertThrows(MalformedPacketException.class, () -> DeformBlob.regions(blob));
        blob[0] = 2;
        blob[1] = 2;
        assertThrows(MalformedPacketException.class, () -> DeformBlob.regions(blob));
    }

    @Test
    @DisplayName("T-1455, T-827 : l'état des parts ne part qu'au changement, et le client le tient sans le calculer")
    void etatDesParts() throws MalformedPacketException {
        PartStates serveur = new PartStates();
        assertNull(serveur.shared());
        DamageSync sync = new DamageSync();
        assertNull(sync.message(List.of(5), engin -> serveur.shared(), octets -> true));
        serveur.set(2, 3, 0.4f);
        assertNull(sync.message(List.of(5), engin -> serveur.shared(), octets -> false), "le débit le retient");
        DamageStateMessage message = DamageStateMessage.decode(
                sync.message(List.of(5), engin -> serveur.shared(), octets -> true));
        assertEquals(List.of(new DamageStateMessage.Part(2, 3, 102)), message.entries().get(0).parts());
        assertNull(sync.message(List.of(5), engin -> serveur.shared(), octets -> true));

        PartStates client = new PartStates();
        client.receive(message.entries().get(0).parts());
        assertEquals(3, client.stage(2));
        assertEquals(0.4f, client.health(2), 1f / 255f);
        assertEquals(0, client.stage(0));
        assertEquals(1f, client.health(1));
        assertEquals(1f, client.health(40));
        int[] tenu = client.shared();
        client.receive(message.entries().get(0).parts());
        assertSame(tenu, client.shared(), "rien n'a changé : le miroir des paramètres ne se recompose pas");
        client.set(-1, 1, 0f);
        client.set(dev.axion.definition.Damage.MAX_ZONES, 1, 0f);
        assertSame(tenu, client.shared());

        sync.forget(5);
        assertEquals(1, DamageStateMessage.decode(sync.message(List.of(5), engin -> serveur.shared(), octets -> true))
                .entries().size(), "repris, il redit tout");
        serveur.set(2, 0, 1f);
        assertEquals(List.of(new DamageStateMessage.Part(2, 0, 255)), DamageStateMessage.decode(
                sync.message(List.of(5), engin -> serveur.shared(), octets -> true)).entries().get(0).parts());
    }

    @Test
    @DisplayName("T-1455 : au-delà de 4 096 parts, le reste part au tick suivant")
    void etatDeBeaucoupDEngins() throws MalformedPacketException {
        int[] abimees = new int[1000];
        java.util.Arrays.fill(abimees, 1 << 8 | 9);
        DamageSync sync = new DamageSync();
        List<Integer> engins = List.of(1, 2, 3, 4, 5);
        assertEquals(4, DamageStateMessage.decode(sync.message(engins, engin -> abimees, octets -> true)).entries().size());
        assertEquals(List.of(5), DamageStateMessage.decode(sync.message(engins, engin -> abimees, octets -> true)).entries()
                .stream().map(DamageStateMessage.Entry::handle).toList());
        List<DamageStateMessage.Part> parts = java.util.stream.IntStream.range(0, 2049)
                .mapToObj(rang -> new DamageStateMessage.Part(rang, 1, 9)).toList();
        assertThrows(MalformedPacketException.class, () -> DamageStateMessage.decode(new DamageStateMessage(List.of(
                new DamageStateMessage.Entry(1, parts), new DamageStateMessage.Entry(2, parts))).encode()));
    }

    @Test
    @DisplayName("T-1455 : une part entamée ne s'arrondit jamais à intacte, une part vivante jamais à morte")
    void santeArrondie() {
        assertEquals(255, DamageSync.pack(0, 1f));
        assertEquals(254, DamageSync.pack(0, 0.9999f));
        assertEquals(1, DamageSync.pack(0, 0.0001f));
        assertEquals(0, DamageSync.pack(0, 0f));
        assertEquals(5 << 8, DamageSync.pack(5, Float.NaN));
        assertEquals(5 << 8, DamageSync.pack(5, Float.POSITIVE_INFINITY));
        assertEquals(255, DamageSync.pack(0, 7f));
    }

    @Test
    @DisplayName("T-1456 : DEFORM_NET se lit bloc par bloc, la région au troisième varint ; un bloc tronqué arrête la lecture")
    void blocsDuNatif() {
        ByteBuffer tampon = ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN);
        tampon.position(8);
        // Deux impacts, écart de rang 300 (deux octets), région 129 (deux octets).
        tampon.putInt(7).putInt(1).putInt(2).putInt(6).put(new byte[] {2, (byte) 0xAC, 2, (byte) 0x81, 1, 55, 0, 0});
        tampon.putInt(8).putInt(1).putInt(1).putInt(8).put(new byte[] {1, 1, 3, 9, 9, 9, 9, 9});
        List<DeformNetBlock> blocs = DeformNetBlock.decode(tampon, 8, 48);
        assertEquals(2, blocs.size());
        assertEquals(7, blocs.get(0).handleIndex());
        assertEquals(1, blocs.get(0).handleGeneration());
        assertEquals(2, blocs.get(0).impacts());
        assertEquals(129, blocs.get(0).region());
        assertEquals(6, blocs.get(0).bytes().length);
        assertEquals(3, blocs.get(1).region());
        assertEquals(1, DeformNetBlock.decode(tampon, 8, 47).size());
        assertTrue(DeformNetBlock.decode(tampon, 8, 73).isEmpty(), "plus long que le tampon");
        assertTrue(DeformNetBlock.decode(tampon, 8, 0).isEmpty());
        // Un rang de région au-delà de seize bits, puis un entier à longueur variable qui ne finit pas : rien ne part.
        for (byte[] rang : new byte[][] {{1, 1, (byte) 0x80, (byte) 0x80, 4, 0, 0, 0},
                {1, 1, (byte) 0x81, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0}}) {
            ByteBuffer faux = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
            faux.putInt(7).putInt(1).putInt(1).putInt(8).put(rang);
            assertTrue(DeformNetBlock.decode(faux, 0, 24).isEmpty());
        }
    }

    @Test
    @DisplayName("T-1456 : tenir un champ, c'est SET_DEFORM_REGIONS sans région, l'empreinte de la definition, et la déchirure du serveur")
    void champTenu() {
        ByteBuffer lu = ByteBuffer.wrap(new SimCommandStream().holdDeformation(7, 1, 0x1122334455667788L, true).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        // Les huit octets d'en-tête du flux, puis la commande.
        assertEquals(48, lu.capacity());
        int[] entiers = {153, 32, 7, 1, 0, 0, 8, 7};
        for (int i = 0; i < entiers.length; i++) {
            assertEquals(entiers[i], lu.getInt(8 + 4 * i), "entier " + i);
        }
        assertEquals(0x1122334455667788L, lu.getLong(40));
        assertEquals(3, ByteBuffer.wrap(new SimCommandStream().holdDeformation(7, 1, 0, false).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN).getInt(36));
    }

    @Test
    @DisplayName("T-1457, ADR-240 D10 : « retenu » est un bit de l'état du véhicule, qui n'en change aucun autre")
    void retenu() {
        AssemblyState.Vehicle roule = AssemblyState.Vehicle.of(3000f, 0.5f, 2, AssemblyState.Vehicle.RUNNING, 1f, 0f, 0.25f, 0f);
        AssemblyState.Vehicle tenu = roule.held(true);
        assertEquals(AssemblyState.Vehicle.RUNNING | AssemblyState.Vehicle.HELD, tenu.flags());
        assertEquals(roule.rpm(), tenu.rpm());
        assertEquals(roule, tenu.held(false));
        assertSame(tenu, tenu.held(true));
        assertEquals(AssemblyState.Vehicle.HELD, AssemblyState.Vehicle.NONE.held(true).flags());
    }

    @Test
    @DisplayName("T-1457 : ce que le client lit de la déformation vient du handshake, et le message au conducteur du fichier du client")
    void porteeDesReglages() {
        assertTrue(dev.axion.config.ConfigSchema.CLIENT_OPTIONS.stream()
                .anyMatch(option -> option.path().equals("hud.terrain_hold_message")));
        for (String cle : List.of("net.digest_interval_ticks", "deformation.tear_enabled")) {
            assertTrue(dev.axion.config.ConfigSchema.CLIENT_OPTIONS.stream().noneMatch(option -> option.path().equals(cle)),
                    cle + " n'est pas au client : le handshake la lui dit");
        }
    }

    @Test
    @DisplayName("T-1455 : la cause axion:damage d'un paramètre se pose par part et par étape, chez le client comme au serveur")
    void effetDesEtapes() {
        dev.axion.definition.Tuning reglages = new dev.axion.definition.Tuning(List.of(
                new dev.axion.definition.Tuning.Parameter("masse", "kg", 1000,
                        new dev.axion.api.assembly.Parameters.Range(0, true, 1e6, true),
                        new dev.axion.api.assembly.Parameters.Range(0, true, 1e6, true))));
        dev.axion.entity.AssemblyParameters table = new dev.axion.entity.AssemblyParameters(reglages);
        // La part « b » perd un dixième à l'étape 1 et la moitié à l'étape 3 ; « a » un cinquième dès la première.
        Map<String, Map<String, Map<Integer, Double>>> facteurs = Map.of(
                "b", Map.of("masse", Map.of(1, 0.9, 3, 0.5), "absent", Map.of(1, 0.1)),
                "a", Map.of("masse", Map.of(1, 0.8)));
        PartStates parts = new PartStates();
        parts.drive(table, facteurs, List.of("a", "b"));
        assertEquals(1000.0, table.value(0), 1e-9, "intactes");
        parts.receive(List.of(new DamageStateMessage.Part(1, 2, 100)));
        parts.drive(table, facteurs, List.of("a", "b"));
        assertEquals(900.0, table.value(0), 1e-9, "l'étape 2 garde le facteur de la 1");
        parts.receive(List.of(new DamageStateMessage.Part(1, 3, 20), new DamageStateMessage.Part(0, 1, 200)));
        parts.drive(table, facteurs, List.of("a", "b"));
        assertEquals(400.0, table.value(0), 1e-9, "1000 × 0,5 × 0,8");
    }
}
