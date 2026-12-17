package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DistanceScale;
import dev.axion.physics.EnvironmentTable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-207 D5 : l'échelle des distances sur le fil — le snapshot, le message de dimension, la file du joueur. */
class DistanceScaleNetTest {

    /** L'environnement d'une dimension que personne ne règle (ADR-214 D1). */
    private static final EnvironmentTable.Resolved STANDARD = EnvironmentTable.Resolved.standard(-9.81);

    private static AssemblyState etat(long x) {
        return new AssemblyState(x, 64, 0, 0x4000_0000, new AssemblyState.Velocity((short) 1, (short) 2, (short) 3,
                (short) 4, (short) 5, (short) 6), new AssemblyState.Bounds((short) -128, (short) -128, (short) -128,
                (short) 128, (short) 128, (short) 128), false);
    }

    private static SnapshotMessage relu(SnapshotMessage message) {
        try {
            return SnapshotMessage.decode(message.encode());
        } catch (MalformedPacketException error) {
            throw new AssertionError(error.getMessage(), error);
        }
    }

    // --- La quantification.

    @Test
    @DisplayName("Quantization : l'échelle 1 n'a pas de code ; le code est monotone et la précision de 0,02 % sur toute la plage")
    void quantification() {
        assertEquals(0, Quantization.distanceScaleCode(1f));
        assertEquals(0, Quantization.distanceScaleCode(0.2f), "sous 1 : aucune échelle");
        assertEquals(0, Quantization.distanceScaleCode(Float.NaN));
        assertEquals(1f, Quantization.distanceScale(0));
        assertEquals(65535, Quantization.distanceScaleCode(10_000f));
        assertEquals(65535, Quantization.distanceScaleCode(5_000_000f), "au-delà de la borne, la borne");
        assertEquals(10_000f, Quantization.distanceScale(65535), 0.5f);
        int precedent = 0;
        for (float scale : new float[] {1.001f, 1.5f, 2f, 7.3f, 10f, 37.5f, 250f, 1999f, 10_000f}) {
            int code = Quantization.distanceScaleCode(scale);
            assertTrue(code > precedent, scale + " : code " + code + " après " + precedent);
            precedent = code;
            float lu = Quantization.distanceScale(code);
            assertEquals(scale, lu, scale * 2e-4f, scale + " relu " + lu);
        }
    }

    // --- Le snapshot.

    @Test
    @DisplayName("Snapshot 20 : l'échelle des assemblies où elle n'est pas de 1 suit les entrées, les autres n'y sont pas")
    void snapshotAllerRetour() {
        SnapshotMessage message = new SnapshotMessage(3, 77, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(4, etat(1)), SnapshotMessage.Entry.full(9, etat(2)),
                        SnapshotMessage.Entry.full(300, etat(3))),
                Map.of(4, 10f, 300, 1234.5f, 9, 1f));
        SnapshotMessage lu = relu(message);
        assertEquals(Map.of(4, Quantization.distanceScale(Quantization.distanceScaleCode(10f)), 300,
                Quantization.distanceScale(Quantization.distanceScaleCode(1234.5f))), lu.distanceScales());
        assertEquals(10f, lu.distanceScales().get(4), 10f * 2e-4f);
        assertFalse(lu.distanceScales().containsKey(9), "l'échelle 1 ne s'envoie pas");
        assertEquals(3, lu.entries().size());
    }

    @Test
    @DisplayName("Snapshot 20 : une échelle pour une assembly absente du snapshot ne part pas ; sans échelle, un octet de fin")
    void snapshotSansEchelle() {
        SnapshotMessage sans = new SnapshotMessage(3, 77, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(4, etat(1))));
        SnapshotMessage etrangere = new SnapshotMessage(3, 77, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(4, etat(1))), Map.of(55, 10f));
        assertArrayEquals(sans.encode(), etrangere.encode());
        assertTrue(relu(sans).distanceScales().isEmpty());
        assertEquals(sans.encode().length, SnapshotMessage.headerSize(3, 77, 1)
                + SnapshotMessage.encodedSize(SnapshotMessage.Entry.full(4, etat(1))));
        SnapshotMessage avec = new SnapshotMessage(3, 77, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(4, etat(1))), Map.of(4, 10f));
        assertEquals(sans.encode().length + SnapshotMessage.distanceScaleSize(4), avec.encode().length);
    }

    @Test
    @DisplayName("Snapshot 20 : une échelle mal formée est refusée — code 0, entité absente, doublon, trop nombreuses")
    void snapshotMalForme() {
        int v = SnapshotMessage.DESCRIPTOR_VERSION;
        byte[] corps = new SnapshotMessage(1, 1, v, List.of(SnapshotMessage.Entry.full(4, etat(1)))).encode();
        // Sans le compte de fin : un octet de moins.
        byte[] sansFin = java.util.Arrays.copyOf(corps, corps.length - 1);
        assertRefuse(sansFin, "compte des échelles manquant");
        byte[] debut = java.util.Arrays.copyOf(corps, corps.length - 1);
        assertRefuse(concat(debut, new WireWriter().varUInt(1).varUInt(4).u16(0).toByteArray()), "code 0");
        assertRefuse(concat(debut, new WireWriter().varUInt(1).varUInt(5).u16(900).toByteArray()), "entité absente");
        assertRefuse(concat(debut, new WireWriter().varUInt(2).varUInt(4).u16(900).varUInt(4).u16(901).toByteArray()),
                "plus d'échelles que d'entrées");
        assertRefuse(concat(debut, new WireWriter().varUInt(1).varUInt(4).u16(900).varUInt(0).toByteArray()),
                "octets après la fin");
        // Le bon : une échelle.
        try {
            assertEquals(1, SnapshotMessage.decode(concat(debut, new WireWriter().varUInt(1).varUInt(4).u16(900)
                    .toByteArray())).distanceScales().size());
        } catch (MalformedPacketException error) {
            throw new AssertionError(error.getMessage(), error);
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static void assertRefuse(byte[] message, String pourquoi) {
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(message), pourquoi);
    }

    @Test
    @DisplayName("Émetteur et récepteur : l'échelle d'un candidat arrive à l'état reçu ; sans échelle, 1")
    void emetteurEtRecepteur() throws MalformedPacketException {
        SnapshotSender emetteur = new SnapshotSender(10, 32_768);
        SnapshotReceiver recepteur = new SnapshotReceiver();
        AssemblyState a = etat(1);
        AssemblyState b = etat(2);
        byte[] message = emetteur.tick(1, List.of(
                new SnapshotSender.Candidate(4, a, SnapshotSender.Frequency.of(a), 1.0, 10f),
                new SnapshotSender.Candidate(9, b, SnapshotSender.Frequency.of(b), 2.0)));
        List<SnapshotReceiver.Applied> recus = recepteur.onSnapshot(message);
        assertEquals(2, recus.size());
        for (SnapshotReceiver.Applied recu : recus) {
            if (recu.handle() == 4) {
                assertEquals(10f, recu.distanceScale(), 10f * 2e-4f);
            } else {
                assertEquals(1f, recu.distanceScale());
            }
        }
    }

    // --- Le message de dimension.

    @Test
    @DisplayName("S2C_DimensionScale : l'échelle, les axes et la bande font l'aller-retour en simple précision")
    void messageDeDimension() throws MalformedPacketException {
        DistanceScale reglage = new DistanceScale(10, DistanceScale.Axes.ALL, 8, 40);
        DimensionScaleMessage lu = DimensionScaleMessage.decode(new DimensionScaleMessage("monmod:ciel", reglage, STANDARD).encode());
        assertEquals("monmod:ciel", lu.dimension());
        assertEquals(reglage, lu.scale());
        DistanceScale hasard = new DistanceScale(12.34567, DistanceScale.Axes.HORIZONTAL, 16.5, 64.25);
        assertEquals((float) hasard.scale(),
                (float) DimensionScaleMessage.decode(new DimensionScaleMessage("minecraft:overworld", hasard, STANDARD).encode())
                        .scale().scale());
        assertEquals(DistanceScale.NONE, DimensionScaleMessage.decode(
                new DimensionScaleMessage("minecraft:overworld", DistanceScale.NONE, STANDARD).encode()).scale());
    }

    @Test
    @DisplayName("S2C_DimensionScale : un genre, une dimension, des axes, une échelle ou une bande hors des règles sont refusés")
    void messageDeDimensionMalForme() {
        byte[] bon = new DimensionScaleMessage("m:d", DistanceScale.of(10), STANDARD).encode();
        byte[] mauvaisGenre = bon.clone();
        mauvaisGenre[0] = (byte) MessageKinds.CUSTOM_DATA;
        assertThrows(MalformedPacketException.class, () -> DimensionScaleMessage.decode(mauvaisGenre));
        assertThrows(MalformedPacketException.class, () -> DimensionScaleMessage.decode(concat(bon, new byte[] {0})));
        assertThrows(MalformedPacketException.class, () -> DimensionScaleMessage.decode(
                new WireWriter().u8(MessageKinds.DIMENSION_SCALE).utf8("m:d").f32(10f).u8(2).f32(16f).f32(64f)
                        .f32(0f).f32(-9.81f).f32(0f).f32(0f).f32(0f).f32(0f).u8(0).toByteArray()), "axes 2");
        assertThrows(MalformedPacketException.class, () -> DimensionScaleMessage.decode(
                new WireWriter().u8(MessageKinds.DIMENSION_SCALE).utf8("m:d").f32(0.5f).u8(0).f32(16f).f32(64f)
                        .f32(0f).f32(-9.81f).f32(0f).f32(0f).f32(0f).f32(0f).u8(0).toByteArray()), "échelle sous 1");
        assertThrows(MalformedPacketException.class, () -> DimensionScaleMessage.decode(
                new WireWriter().u8(MessageKinds.DIMENSION_SCALE).utf8("m:d").f32(Float.NaN).u8(0).f32(16f).f32(64f)
                        .f32(0f).f32(-9.81f).f32(0f).f32(0f).f32(0f).f32(0f).u8(0).toByteArray()), "échelle NaN");
        assertThrows(MalformedPacketException.class, () -> DimensionScaleMessage.decode(
                new WireWriter().u8(MessageKinds.DIMENSION_SCALE).utf8("m:d").f32(10f).u8(0).f32(64f).f32(16f)
                        .f32(0f).f32(-9.81f).f32(0f).f32(0f).f32(0f).f32(0f).u8(0).toByteArray()), "bande inversée");
        assertThrows(MalformedPacketException.class, () -> DimensionScaleMessage.decode(
                new WireWriter().u8(MessageKinds.DIMENSION_SCALE).utf8("pas un id").f32(10f).u8(0).f32(16f).f32(64f)
                        .f32(0f).f32(-9.81f).f32(0f).f32(0f).f32(0f).f32(0f).u8(0).toByteArray()), "dimension invalide");
        assertThrows(IllegalArgumentException.class, () -> new DimensionScaleMessage("PAS", DistanceScale.NONE, STANDARD));
    }

    @Test
    @DisplayName("T-469, ADR-212 D7 : S2C_DimensionScale porte le terrain de la dimension ; un octet inconnu est refusé")
    void messageDuTerrain() throws MalformedPacketException {
        DimensionScaleMessage vide = DimensionScaleMessage.decode(
                new DimensionScaleMessage("monmod:vide", DistanceScale.NONE, STANDARD, dev.axion.api.physics.DimensionTerrain.Terrain.NONE).encode());
        assertEquals(dev.axion.api.physics.DimensionTerrain.Terrain.NONE, vide.terrain());
        assertEquals(dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL, DimensionScaleMessage.decode(
                new DimensionScaleMessage("monmod:ciel", DistanceScale.of(10), STANDARD).encode()).terrain());
        byte[] bon = new DimensionScaleMessage("m:d", DistanceScale.of(10), STANDARD).encode();
        byte[] inconnu = bon.clone();
        inconnu[inconnu.length - 1] = 2;
        assertThrows(MalformedPacketException.class, () -> DimensionScaleMessage.decode(inconnu));
        assertThrows(MalformedPacketException.class,
                () -> DimensionScaleMessage.decode(java.util.Arrays.copyOf(bon, bon.length - 1)), "sans terrain");
    }

    @Test
    @DisplayName("T-469, ADR-212 D7 : une dimension sans terrain se dit au joueur, sans échelle ni environnement")
    void fileDuTerrain() throws MalformedPacketException {
        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, 32_768), 1000);
        joueur.dimensionScale("minecraft:overworld", DistanceScale.NONE, STANDARD, STANDARD, dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL);
        assertTrue(envoyer(joueur).isEmpty(), "rien à dire d'une dimension ordinaire");
        joueur.dimensionScale("monmod:vide", DistanceScale.NONE, STANDARD, STANDARD, dev.axion.api.physics.DimensionTerrain.Terrain.NONE);
        List<DimensionScaleMessage> vide = envoyer(joueur);
        assertEquals(1, vide.size());
        assertEquals(dev.axion.api.physics.DimensionTerrain.Terrain.NONE, vide.get(0).terrain());
        joueur.dimensionScale("monmod:vide", DistanceScale.NONE, STANDARD, STANDARD, dev.axion.api.physics.DimensionTerrain.Terrain.NONE);
        assertTrue(envoyer(joueur).isEmpty(), "rien n'a changé");
        joueur.dimensionScale("minecraft:overworld", DistanceScale.NONE, STANDARD, STANDARD, dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL);
        List<DimensionScaleMessage> retour = envoyer(joueur);
        assertEquals(1, retour.size(), "le client apprend qu'il y a de nouveau du terrain");
        assertEquals(dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL, retour.get(0).terrain());
    }

    // --- La file d'un joueur.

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
    @DisplayName("PlayerSync : un joueur sans échelle n'en reçoit pas ; l'échelle, le changement de dimension et le retrait partent une fois")
    void file() throws MalformedPacketException {
        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, 32_768), 1000);
        joueur.dimensionScale("minecraft:overworld", DistanceScale.NONE, STANDARD, STANDARD);
        assertTrue(envoyer(joueur).isEmpty(), "rien à dire à un client sans échelle");
        joueur.dimensionScale("minecraft:the_nether", DistanceScale.NONE, STANDARD, STANDARD);
        assertTrue(envoyer(joueur).isEmpty(), "ni en changeant de dimension");
        joueur.dimensionScale("monmod:ciel", DistanceScale.of(10), STANDARD, STANDARD);
        List<DimensionScaleMessage> premier = envoyer(joueur);
        assertEquals(1, premier.size());
        assertEquals("monmod:ciel", premier.get(0).dimension());
        assertEquals(DistanceScale.of(10), premier.get(0).scale());
        joueur.dimensionScale("monmod:ciel", DistanceScale.of(10), STANDARD, STANDARD);
        assertTrue(envoyer(joueur).isEmpty(), "rien n'a changé");
        joueur.dimensionScale("monmod:ciel", DistanceScale.of(20), STANDARD, STANDARD);
        assertEquals(DistanceScale.of(20), envoyer(joueur).get(0).scale());
        // Il quitte la dimension : le client doit apprendre qu'il n'y a plus d'échelle.
        joueur.dimensionScale("minecraft:overworld", DistanceScale.NONE, STANDARD, STANDARD);
        List<DimensionScaleMessage> retrait = envoyer(joueur);
        assertEquals(1, retrait.size());
        assertEquals("minecraft:overworld", retrait.get(0).dimension());
        assertTrue(retrait.get(0).scale().isNone());
        joueur.dimensionScale("minecraft:the_end", DistanceScale.NONE, STANDARD, STANDARD);
        assertTrue(envoyer(joueur).isEmpty(), "plus d'échelle à retirer");
    }

    @Test
    @DisplayName("PlayerSync : deux dimensions de même échelle : en changer renomme la dimension chez le client")
    void memeEchelleAutreDimension() throws MalformedPacketException {
        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, 32_768), 1000);
        joueur.dimensionScale("monmod:ciel", DistanceScale.of(10), STANDARD, STANDARD);
        envoyer(joueur);
        joueur.dimensionScale("monmod:espace", DistanceScale.of(10), STANDARD, STANDARD);
        List<DimensionScaleMessage> recus = envoyer(joueur);
        assertEquals(1, recus.size());
        assertEquals("monmod:espace", recus.get(0).dimension());
    }

    @Test
    @DisplayName("PlayerSync : le dernier réglage dit remplace celui qui attendait ; sans débit il attend sans se perdre")
    void remplaceEtAttend() throws MalformedPacketException {
        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, 1), 1000);
        joueur.dimensionScale("monmod:ciel", DistanceScale.of(10), STANDARD, STANDARD);
        joueur.dimensionScale("monmod:ciel", DistanceScale.of(30), STANDARD, STANDARD);
        List<DimensionScaleMessage> recus = envoyer(joueur);
        assertEquals(1, recus.size(), "la première passe, quitte à creuser le débit");
        assertEquals(DistanceScale.of(30), recus.get(0).scale());
        joueur.dimensionScale("monmod:ciel", DistanceScale.of(40), STANDARD, STANDARD);
        assertTrue(envoyer(joueur).isEmpty(), "plus de débit : le message attend");
        joueur.dimensionScale("monmod:ciel", DistanceScale.of(50), STANDARD, STANDARD);
        assertTrue(envoyer(joueur).isEmpty(), "il attend toujours, remplacé par le plus récent");
    }

    @Test
    @DisplayName("Les versions : le protocole est 26 au moins et le descripteur 20 au moins (ADR-208 les monte à 27 et 21)")
    void versions() {
        assertTrue(NetProtocol.PROTOCOL_VERSION >= 26, "26 depuis l'échelle des distances");
        assertTrue(NetProtocol.accepts(NetProtocol.VERSION));
        assertTrue(SnapshotMessage.DESCRIPTOR_VERSION >= 20, "20 depuis l'échelle effective en fin de message");
        assertNotEquals(MessageKinds.CUSTOM_DATA, MessageKinds.DIMENSION_SCALE);
        assertEquals(12, MessageKinds.DIMENSION_SCALE);
    }
}
