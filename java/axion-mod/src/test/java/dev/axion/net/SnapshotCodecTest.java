package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.assembly.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Le codec des snapshots (21.5, ADR-150 D6) : chaque champ quantifié selon son échelle déclarée
 * (R-1660), un delta qui redonne sa cible au bit près, et tout message mal formé refusé (T-422).
 */
class SnapshotCodecTest {

    private static AssemblyState etat(double x, double y, double z, float vy, boolean dort) {
        return AssemblyState.of(new double[] {x, y, z}, new float[] {0f, 0.38268343f, 0f, 0.9238795f},
                new float[] {0f, vy, 0f}, new float[] {0f, 0.5f, 0f},
                new float[] {-0.5f, -0.5f, -0.5f}, new float[] {0.5f, 0.5f, 0.5f}, dort);
    }

    private static AssemblyState hasard(Random random) {
        float[] q = {random.nextFloat() * 2 - 1, random.nextFloat() * 2 - 1, random.nextFloat() * 2 - 1,
            random.nextFloat() * 2 - 1};
        return AssemblyState.of(
                new double[] {random.nextDouble() * 6e7 - 3e7, random.nextDouble() * 400 - 64, random.nextDouble() * 6e7 - 3e7},
                q,
                new float[] {random.nextFloat() * 80 - 40, random.nextFloat() * 80 - 40, random.nextFloat() * 80 - 40},
                new float[] {random.nextFloat() * 20 - 10, random.nextFloat() * 20 - 10, random.nextFloat() * 20 - 10},
                random.nextBoolean() ? null : new float[] {-random.nextFloat() * 3, -random.nextFloat(), -random.nextFloat() * 3},
                new float[] {random.nextFloat() * 3, random.nextFloat(), random.nextFloat() * 3},
                random.nextBoolean())
                .with(corps(random), joints(random));
    }

    /** Aucun à trois corps secondaires, parfois les 63, à des nodes distincts. */
    private static List<AssemblyState.Body> corps(Random random) {
        List<AssemblyState.Body> corps = new ArrayList<>();
        int nombre = random.nextInt(8) == 0 ? AssemblyState.MAX_BODIES : random.nextInt(4);
        for (int index = 0; index < nombre; index++) {
            corps.add(new AssemblyState.Body(index * 3 + random.nextInt(3), random.nextInt(), random.nextInt(),
                    random.nextInt(), rotation(random)));
        }
        return corps;
    }

    /** Un motif quelconque de rotation, sur ses 48 bits. */
    private static long rotation(Random random) {
        return random.nextLong() >>> 16;
    }

    /** Aucun à neuf joints, aux drapeaux tirés au hasard. */
    private static AssemblyState.JointBits joints(Random random) {
        int[] drapeaux = new int[random.nextInt(10)];
        for (int index = 0; index < drapeaux.length; index++) {
            drapeaux[index] = random.nextInt(4);
        }
        return AssemblyState.JointBits.of(drapeaux);
    }

    @Test
    @DisplayName("R-1660 : chaque champ a son échelle déclarée, et la vitesse est bornée comme le natif la borne")
    void chaqueChampASonEchelle() {
        assertEquals(1024L, Quantization.position(1.0));
        assertEquals(-1L, Quantization.position(-1.0 / 1024));
        assertEquals(1.5, Quantization.position(Quantization.position(1.5)));
        assertEquals(Short.MAX_VALUE, Quantization.linear(300f));
        assertEquals(Short.MAX_VALUE, Quantization.linear(1e9f), "au-delà de la pleine échelle, le pas est borné");
        assertEquals(-Short.MAX_VALUE, Quantization.angular(-1e9f));
        assertEquals(Short.MAX_VALUE, Quantization.angular(100f));
        assertEquals(12.5f, Quantization.linear(Quantization.linear(12.5f)), 300f / Short.MAX_VALUE);
        // L'emprise quantifiée ne rétrécit jamais : le minimum descend, le maximum monte.
        // ±0,3010 tombe à 77,06 pas : l'arrondi au plus proche rétrécirait l'emprise d'un pas.
        assertTrue(Quantization.bounds(Quantization.boundsMin(-0.3010f)) <= -0.3010f);
        assertTrue(Quantization.bounds(Quantization.boundsMax(0.3010f)) >= 0.3010f);
        assertEquals(-78, Quantization.boundsMin(-0.3010f));
        assertEquals(78, Quantization.boundsMax(0.3010f));
    }

    @Test
    @DisplayName("Smallest three : rotation unitaire, opposée identique, erreur angulaire sous sa borne théorique de 0,0087°")
    void smallestThreeEstFidele() {
        Random random = new Random(150);
        double pire = 0;
        for (int index = 0; index < 200_000; index++) {
            float[] q = {(float) random.nextGaussian(), (float) random.nextGaussian(), (float) random.nextGaussian(),
                (float) random.nextGaussian()};
            double n = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
            for (int c = 0; c < 4; c++) {
                q[c] /= n;
            }
            long code = SmallestThree.encode(q[0], q[1], q[2], q[3]);
            assertEquals(code, SmallestThree.encode(-q[0], -q[1], -q[2], -q[3]), "q et -q sont la même rotation");
            float[] lu = SmallestThree.decode(code);
            // Par la corde, et non par le cosinus : près de 1, l'arrondi des flottants y pèserait plus que l'erreur mesurée.
            double signe = q[0] * lu[0] + q[1] * lu[1] + q[2] * lu[2] + q[3] * lu[3] < 0 ? -1 : 1;
            double corde = 0;
            for (int c = 0; c < 4; c++) {
                corde += Math.pow(q[c] - signe * lu[c], 2);
            }
            pire = Math.max(pire, Math.toDegrees(4 * Math.asin(Math.sqrt(corde) / 2)));
        }
        System.out.printf("smallest three : erreur angulaire maximale mesurée %.5f° sur 200 000 rotations%n", pire);
        // Borne théorique : trois composantes à un demi-pas (√0,5/32766) près, la quatrième reconstituée par
        // la norme, qui amplifie leur erreur d'au plus √0,75/0,5 — soit 0,0086°.
        assertTrue(pire < 0.0087, "erreur angulaire " + pire + "°");

        assertArrayEquals(new float[] {0f, 0f, 0f, 1f}, SmallestThree.decode(SmallestThree.encode(0f, 0f, 0f, 1f)), 1e-3f);
        assertArrayEquals(new float[] {0f, 0f, 0f, 1f},
                SmallestThree.decode(SmallestThree.encode(Float.NaN, 0f, 0f, 0f)), 1e-3f, "non fini : l'identité");
        assertArrayEquals(new float[] {0f, 0f, 0f, 1f}, SmallestThree.decode(SmallestThree.encode(0f, 0f, 0f, 0f)), 1e-3f);
        // Tout motif de 48 bits se décode en quaternion unitaire, même hors de ce qu'un émetteur produit.
        for (long motif : new long[] {0xFFFF_FFFF_FFFFL, 0, 0x1FFF_FFFF_FFFFL, 0x6000_0000_0000L, 0x8000_0000_0000L,
            0x4000_2000_1000L}) {
            float[] lu = SmallestThree.decode(motif);
            double norme = Math.sqrt(lu[0] * lu[0] + lu[1] * lu[1] + lu[2] * lu[2] + lu[3] * lu[3]);
            assertEquals(1.0, norme, 1e-5, Long.toHexString(motif));
        }
    }

    @Test
    @DisplayName("T-1036 : à 40 blocs de l'origine d'une longue assembly, la pose reçue est celle du serveur à 1 cm près")
    void t1036UneLongueAssemblyGardeSonPlancher() {
        // Une rame à plat : ses corps ne tournent pas. Le plancher que le client voit doit être celui du serveur — un
        // joueur debout y pose les pieds, et le serveur les juge contre le sien.
        float[] reste = SmallestThree.decode(SmallestThree.encode(0f, 0f, 0f, 1f));
        assertArrayEquals(new float[] {0f, 0f, 0f, 1f}, reste, 0f, "aucune rotation se rend sans aucune erreur");
        Random random = new Random(1035);
        double pire = 0;
        for (int index = 0; index < 20_000; index++) {
            // Un cap quelconque, une pente et un dévers de voie jusqu'à 15 degrés.
            float[] cap = tour(1, random.nextDouble() * 2 * Math.PI);
            float[] pente = tour(0, (random.nextDouble() - 0.5) * Math.PI / 6);
            float[] devers = tour(2, (random.nextDouble() - 0.5) * Math.PI / 6);
            float[] q = Interpolation.Quaternions.multiply(
                    Interpolation.Quaternions.multiply(cap, pente), devers);
            float[] lu = SmallestThree.decode(SmallestThree.encode(q[0], q[1], q[2], q[3]));
            double[] vrai = auBout(q);
            double[] vu = auBout(lu);
            pire = Math.max(pire, Math.sqrt(Math.pow(vrai[0] - vu[0], 2) + Math.pow(vrai[1] - vu[1], 2)
                    + Math.pow(vrai[2] - vu[2], 2)));
        }
        System.out.printf("T-1036 : écart maximal mesuré à 40 blocs : %.4f bloc%n", pire);
        assertTrue(pire < 0.01, "écart à 40 blocs : " + pire + " bloc");
    }

    /** Où ce tour mène le point (0, 0, 40). */
    private static double[] auBout(float[] q) {
        double x = q[0];
        double y = q[1];
        double z = q[2];
        double w = q[3];
        return new double[] {80 * (x * z + w * y), 80 * (y * z - w * x), 40 * (1 - 2 * (x * x + y * y))};
    }

    /** Un tour autour d'un axe du repère : 0 pour x, 1 pour y, 2 pour z. */
    private static float[] tour(int axe, double radians) {
        float[] q = {0f, 0f, 0f, (float) Math.cos(radians / 2)};
        q[axe] = (float) Math.sin(radians / 2);
        return q;
    }

    @Test
    @DisplayName("Un delta redonne sa cible au bit près, le long d'une chaîne de bases, après aller-retour sur le fil")
    void unDeltaRedonneSaCible() throws MalformedPacketException {
        Random random = new Random(1661);
        AssemblyState base = hasard(random);
        int sequenceBase = 1;
        SnapshotMessage premier = new SnapshotMessage(1, 100, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(7, base)));
        AssemblyState tenu = SnapshotMessage.decode(premier.encode()).entries().get(0).resolve(null);
        assertEquals(base, tenu);

        for (int sequence = 2; sequence < 400; sequence++) {
            AssemblyState suivant = random.nextInt(4) == 0 ? hasard(random) : new AssemblyState(
                    base.x() + random.nextInt(4096) - 2048, base.y() + random.nextInt(64), base.z() - random.nextInt(4096),
                    rotation(random), random.nextBoolean() ? base.velocity() : hasard(random).velocity(),
                    random.nextBoolean() ? base.bounds() : hasard(random).bounds(), random.nextBoolean())
                    .with(random.nextBoolean() ? base.bodies() : corps(random),
                            random.nextBoolean() ? base.joints() : joints(random));
            SnapshotMessage.Entry entree = SnapshotMessage.Entry.delta(7, sequenceBase, base, suivant);
            SnapshotMessage lu = SnapshotMessage.decode(new SnapshotMessage(sequence, 100 + sequence,
                    SnapshotMessage.DESCRIPTOR_VERSION, List.of(entree)).encode());
            SnapshotMessage.Entry relue = lu.entries().get(0);
            assertEquals(entree, relue);
            assertEquals(suivant, relue.resolve(tenu), "séquence " + sequence);
            base = suivant;
            tenu = relue.resolve(tenu);
            sequenceBase = sequence;
        }
    }

    @Test
    @DisplayName("Un delta tait ce qui n'a pas changé, et devient complet quand il ne peut pas dire l'écart")
    void unDeltaTaitCeQuiNAPasChange() {
        AssemblyState base = etat(10, 64, -10, 0f, false);
        AssemblyState bouge = etat(10.5, 64, -10, 0f, false);
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(3, 5, base, bouge);
        assertEquals(5, delta.base());
        assertEquals(512L, delta.x());
        assertNull(delta.velocity(), "vitesse inchangée : tue");
        assertNull(delta.bounds(), "emprise inchangée : tue");
        assertEquals(bouge, delta.resolve(base));

        AssemblyState loin = etat(10 + 3e6, 64, -10, 0f, false);
        assertTrue(SnapshotMessage.Entry.delta(3, 5, base, loin).full(), "un écart de plus de 32 bits : entrée complète");
        AssemblyState sansEmprise = new AssemblyState(bouge.x(), bouge.y(), bouge.z(), bouge.rotation(),
                bouge.velocity(), null, false);
        assertTrue(SnapshotMessage.Entry.delta(3, 5, base, sansEmprise).full(), "une emprise disparue : entrée complète");

        AssemblyState auRepos = new AssemblyState(0, 0, 0, 0, AssemblyState.Velocity.ZERO, null, true);
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(3, auRepos);
        assertNull(complete.velocity(), "vitesse nulle d'une entrée complète : tue");
        assertEquals(auRepos, complete.resolve(null));
    }

    @Test
    @DisplayName("Une position non finie ne se quantifie pas")
    void unePositionNonFinieEstRefusee() {
        assertThrows(IllegalArgumentException.class, () -> AssemblyState.of(new double[] {Double.NaN, 0, 0},
                new float[] {0, 0, 0, 1}, new float[3], new float[3], null, null, false));
        assertThrows(IllegalArgumentException.class, () -> AssemblyState.of(new double[] {0, Double.POSITIVE_INFINITY, 0},
                new float[] {0, 0, 0, 1}, new float[3], new float[3], null, null, false));
    }

    @Test
    @DisplayName("L'acquittement se relit, et ses demandes sont bornées")
    void lAcquittementSeRelit() throws MalformedPacketException {
        AckMessage ack = new AckMessage(42, List.of(1, 7, 300));
        assertEquals(ack, AckMessage.decode(ack.encode()));
        List<Integer> trop = new ArrayList<>();
        for (int index = 0; index <= AckMessage.MAX_FULL_REQUESTS; index++) {
            trop.add(index);
        }
        byte[] tropDeDemandes = new AckMessage(1, trop).encode();
        assertThrows(MalformedPacketException.class, () -> AckMessage.decode(tropDeDemandes));
        byte[] bon = ack.encode();
        assertThrows(MalformedPacketException.class, () -> AckMessage.decode(Arrays.copyOf(bon, bon.length - 1)));
        assertThrows(MalformedPacketException.class, () -> AckMessage.decode(Arrays.copyOf(bon, bon.length + 1)));
    }

    @Test
    @DisplayName("T-422 : un snapshot mal formé est refusé, jamais appliqué")
    void t422_unSnapshotMalFormeEstRefuse() {
        AssemblyState etat = etat(1, 2, 3, 4f, false);
        byte[] bon = new SnapshotMessage(9, 1000, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(1, etat), SnapshotMessage.Entry.delta(2, 8, etat, etat(1.5, 2, 3, 4f, false))))
                .encode();
        assertEquals(2, lu(bon).entries().size());

        int v = SnapshotMessage.DESCRIPTOR_VERSION;
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(0).varULong(1).u8(v).varUInt(0).toByteArray(),
                "séquence nulle");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(1).varUInt(0).toByteArray(),
                "descripteur 1, antérieur aux corps et aux joints");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(2).varUInt(0).toByteArray(),
                "descripteur 2, antérieur à l'animation");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(3).varUInt(0).toByteArray(),
                "descripteur 3, antérieur aux roues");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(4).varUInt(0).toByteArray(),
                "descripteur 4, antérieur au véhicule");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(5).varUInt(0).toByteArray(),
                "descripteur 5, antérieur aux modificateurs des paramètres");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(6).varUInt(0).toByteArray(),
                "descripteur 6, antérieur aux attaches");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(7).varUInt(0).toByteArray(),
                "descripteur 7, antérieur aux réglages des attaches");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(8).varUInt(0).toByteArray(),
                "descripteur 8, antérieur à l'état des nodes (ADR-174 D3)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(9).varUInt(0).toByteArray(),
                "descripteur 9, antérieur au masque des couches (ADR-174 D4)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(10).varUInt(0).toByteArray(),
                "descripteur 10, antérieur aux variables par siège (ADR-174 D2)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(11).varUInt(0).toByteArray(),
                "descripteur 11, antérieur au compte des capteurs (ADR-174 D5)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(12).varUInt(0).toByteArray(),
                "descripteur 12, antérieur à l'énergie du véhicule (ADR-176 D3)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(13).varUInt(0).toByteArray(),
                "descripteur 13, antérieur à l'usure des pneus (ADR-176 D4)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(14).varUInt(0).toByteArray(),
                "descripteur 14, antérieur au mouillé de la route (ADR-176 D5)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(15).varUInt(0).toByteArray(),
                "descripteur 15, antérieur aux 4 réserves (ADR-182)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(16).varUInt(0).toByteArray(),
                "descripteur 16, antérieur aux moteurs électriques (ADR-182 D5)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(17).varUInt(0).toByteArray(),
                "descripteur 17, antérieur aux entités portées (ADR-184)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(18).varUInt(0).toByteArray(),
                "descripteur 18, antérieur aux lectures envoyées (ADR-204 D6)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(21).varUInt(0).toByteArray(),
                "autre descripteur");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(22).varUInt(0).toByteArray(),
                "descripteur 22, antérieur à la rotation sur 48 bits (ADR-150 D6)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(23).varUInt(0).toByteArray(),
                "descripteur 23, antérieur à l'azimut des occupants debout (ADR-209, tranche 7)");
        assertRefuse(new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(1).varULong(1).u8(v)
                .varUInt(SnapshotMessage.MAX_ENTRIES + 1).toByteArray(), "trop d'entrées");
        // Sur une entrée complète, que rien d'autre ne fasse refuser.
        assertRefuse(complete(SnapshotMessage.FLAG_ANIMATION).toByteArray(), "animation annoncée, absente");
        assertRefuse(entree(9, 0, 9), "base égale à la séquence");
        assertRefuse(entree(9, 0, 0), "base nulle d'un delta");
        WireWriter enDouble = new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(9).varULong(1).u8(v).varUInt(2);
        for (int index = 0; index < 2; index++) {
            enDouble.varUInt(4).varUInt(SnapshotMessage.FLAG_FULL).i64(0).i64(0).i64(0).u48(0);
        }
        assertRefuse(enDouble.toByteArray(), "entité en double");
        assertRefuse(Arrays.copyOf(bon, bon.length - 1), "tronqué");
        assertRefuse(Arrays.copyOf(bon, bon.length + 1), "octets en trop");
        assertRefuse(new AckMessage(1, List.of()).encode(), "autre genre");

        // ADR-151 D8 : les corps et les joints d'une entrée, bornés et sans ambiguïté.
        WireWriter trop = complete(SnapshotMessage.FLAG_BODIES).varUInt(AssemblyState.MAX_BODIES + 1);
        for (int index = 0; index <= AssemblyState.MAX_BODIES; index++) {
            trop.varUInt(index).i32(0).i32(0).i32(0).u48(0);
        }
        assertRefuse(trop.toByteArray(), "plus de corps qu'une assembly n'en a");
        assertRefuse(complete(SnapshotMessage.FLAG_BODIES).varUInt(2).varUInt(5).i32(0).i32(0).i32(0).u48(0)
                .varUInt(5).i32(0).i32(0).i32(0).u48(0).toByteArray(), "un node à deux corps");
        assertRefuse(complete(SnapshotMessage.FLAG_BODIES).varUInt(1).varUInt(5).i32(0).i32(0).toByteArray(),
                "corps tronqué");
        assertRefuse(complete(SnapshotMessage.FLAG_JOINTS).varUInt(AssemblyState.JointBits.MAX_JOINTS + 1)
                .toByteArray(), "plus de joints que de rangs");
        assertRefuse(complete(SnapshotMessage.FLAG_JOINTS).varUInt(8).u8(0).toByteArray(), "bits des joints tronqués");
        assertRefuse(complete(SnapshotMessage.FLAG_JOINTS).varUInt(3).u8(0b0100_0000).toByteArray(),
                "bit au-delà du dernier joint");
        // Les mêmes, bien formés, passent : seul ce que chaque cas nomme les fait refuser.
        assertEquals(1, lu(complete(SnapshotMessage.FLAG_BODIES).varUInt(1).varUInt(5).i32(0).i32(0).i32(0).u48(0)
                .varUInt(0).toByteArray()).entries().size());
        assertEquals(1, lu(complete(SnapshotMessage.FLAG_JOINTS).varUInt(3).u8(0b0011_1001).varUInt(0).toByteArray())
                .entries().size());
    }

    /** Le début d'un snapshot à une entrée complète, aux drapeaux donnés, jusqu'à sa rotation. */
    private static WireWriter complete(int flags) {
        return new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(9).varULong(1).u8(SnapshotMessage.DESCRIPTOR_VERSION)
                .varUInt(1).varUInt(4).varUInt(flags | SnapshotMessage.FLAG_FULL).i64(0).i64(0).i64(0).u48(0);
    }

    private static byte[] entree(int sequence, int flags, int base) {
        return new WireWriter().u8(MessageKinds.SNAPSHOT).varUInt(sequence).varULong(1)
                .u8(SnapshotMessage.DESCRIPTOR_VERSION).varUInt(1)
                .varUInt(4).varUInt(flags).varUInt(base).i32(0).i32(0).i32(0).u48(0).toByteArray();
    }

    @Test
    @DisplayName("ADR-151 D8 : corps secondaires et joints font l'aller-retour, et un delta tait ceux qui n'ont pas changé")
    void lesCorpsEtLesJointsFontLAllerRetour() throws MalformedPacketException {
        List<AssemblyState.Body> corps = List.of(
                AssemblyState.Body.of(3, new double[] {2.0, -0.5, 0.25}, new float[] {0f, 0.38268343f, 0f, 0.9238795f}),
                AssemblyState.Body.of(200, new double[] {-1.0, 0.0, 4.0}, new float[] {0f, 0f, 0f, 1f}));
        AssemblyState.JointBits joints = AssemblyState.JointBits.of(new int[] {
            AssemblyState.JointBits.BROKEN, AssemblyState.JointBits.JAMMED, 0,
            AssemblyState.JointBits.BROKEN | AssemblyState.JointBits.JAMMED, AssemblyState.JointBits.JAMMED});
        AssemblyState base = etat(1, 2, 3, 4f, false).with(corps, joints);

        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, base);
        SnapshotMessage.Entry relue = SnapshotMessage.decode(
                new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode()).entries().get(0);
        assertEquals(complete, relue);
        AssemblyState tenu = relue.resolve(null);
        assertEquals(base, tenu);
        assertArrayEquals(new double[] {2.0, -0.5, 0.25}, tenu.bodies().get(0).offsetBlocks(), 1.0 / 2048);
        assertEquals(200, tenu.bodies().get(1).node());
        assertEquals(AssemblyState.JointBits.BROKEN | AssemblyState.JointBits.JAMMED, tenu.joints().flags(3));
        assertEquals(AssemblyState.JointBits.JAMMED, tenu.joints().flags(4), "le cinquième joint, dans l'octet suivant");

        // L'assembly avance d'un bloc, ses corps et ses joints restent : le delta ne les porte pas.
        AssemblyState avance = etat(2, 2, 3, 4f, false).with(corps, joints);
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(5, 1, tenu, avance);
        assertNull(delta.bodies(), "corps inchangés : tus");
        assertNull(delta.joints(), "joints inchangés : tus");
        assertEquals(avance, relire(delta).resolve(tenu));

        // Un joint rompu, un corps tombé : chacun part entier ; aucun corps, c'est une liste vide.
        AssemblyState rompu = etat(2, 2, 3, 4f, false).with(List.of(), AssemblyState.JointBits.of(new int[] {
            AssemblyState.JointBits.BROKEN, AssemblyState.JointBits.JAMMED, AssemblyState.JointBits.BROKEN,
            AssemblyState.JointBits.BROKEN | AssemblyState.JointBits.JAMMED, AssemblyState.JointBits.JAMMED}));
        SnapshotMessage.Entry change = SnapshotMessage.Entry.delta(5, 1, tenu, rompu);
        assertEquals(List.of(), change.bodies(), "les corps ont changé : partis, la liste est vide");
        assertEquals(rompu.joints(), change.joints());
        assertEquals(rompu, relire(change).resolve(tenu));
        assertTrue(SnapshotMessage.encodedSize(delta) < SnapshotMessage.encodedSize(change));
    }

    @Test
    @DisplayName("ADR-171 D7 : les attaches font l'aller-retour, ancrage compris ; un delta les tait si elles n'ont pas"
            + " changé ; un type inconnu est refusé")
    void lesAttachesFontLAllerRetour() throws MalformedPacketException {
        AssemblyState.Links attaches = new AssemblyState.Links(List.of(
                new AssemblyState.Link(0, 1, 42, 3, 0, 0, 0, 0, 12, 840,
                        new AssemblyState.Setting(7, 40000f, Float.POSITIVE_INFINITY, 0.6f, 0f, 0f, 0f, 0f)),
                new AssemblyState.Link(2, 3, -1, -1, 120.5, 64.5, -34.5, 4500, 4498, 2600,
                        new AssemblyState.Setting(9, 12000f, 800f, 0f, 4.5f, 0.5f, 30f, 1.25f))));
        AssemblyState base = etat(1, 2, 3, 4f, false).withLinks(attaches);
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, base);
        assertEquals(attaches, complete.links());
        SnapshotMessage.Entry relue = relire(complete);
        assertEquals(complete, relue);
        AssemblyState tenu = relue.resolve(null);
        assertEquals(base, tenu);
        assertTrue(tenu.links().links().get(1).anchored());
        assertEquals(-34.5, tenu.links().links().get(1).anchorZ());
        assertEquals(new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode().length,
                SnapshotMessage.headerSize(1, 10, 1) + SnapshotMessage.encodedSize(complete),
                "la taille annoncée est celle du fil");

        // Elle avance, ses attaches restent : tues ; la tension change : elles partent entières.
        assertNull(SnapshotMessage.Entry.delta(5, 1, tenu, etat(2, 2, 3, 4f, false).withLinks(attaches)).links());
        AssemblyState tendue = etat(2, 2, 3, 4f, false).withLinks(new AssemblyState.Links(List.of(
                new AssemblyState.Link(0, 1, 42, 3, 0, 0, 0, 0, 12, 900, AssemblyState.Setting.NONE))));
        SnapshotMessage.Entry change = SnapshotMessage.Entry.delta(5, 1, tenu, tendue);
        assertEquals(tendue, relire(change).resolve(tenu));
        // Détachée de tout : une liste vide, pas un silence.
        AssemblyState libre = etat(2, 2, 3, 4f, false);
        assertEquals(AssemblyState.Links.NONE, relire(SnapshotMessage.Entry.delta(5, 1, tenu, libre)).resolve(tenu)
                .links());

        // Un type d'attache au-delà de magnet ne se lit pas (R-1650).
        byte[] fautif = new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION, List.of(SnapshotMessage.Entry.full(
                5, etat(1, 2, 3, 4f, false).withLinks(new AssemblyState.Links(List.of(
                        new AssemblyState.Link(0, 9, 42, 3, 0, 0, 0, 0, 0, 0, AssemblyState.Setting.NONE))))))).encode();
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(fautif));
    }

    private static SnapshotMessage.Entry relire(SnapshotMessage.Entry entree) throws MalformedPacketException {
        return SnapshotMessage.decode(new SnapshotMessage(2, 11, SnapshotMessage.DESCRIPTOR_VERSION, List.of(entree))
                .encode()).entries().get(0);
    }

    @Test
    @DisplayName("ADR-151 D8 : deux bits par joint, et rien au-delà du dernier")
    void lesBitsDesJointsSontDeuxParJoint() {
        AssemblyState.JointBits bits = AssemblyState.JointBits.of(new int[] {1, 2, 3, 0, 2, 7});
        assertEquals(6, bits.count());
        assertArrayEquals(new byte[] {(byte) 0b0011_1001, 0b0000_1110}, bits.packed(), "joint i aux bits 2i et 2i + 1");
        assertEquals(3, bits.flags(5), "seuls rompu et grippé sont gardés");
        assertEquals(2, AssemblyState.JointBits.packedLength(5));
        assertEquals(0, AssemblyState.JointBits.NONE.count());
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.JointBits(3, new byte[] {0b0100_0000}));
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.JointBits(5, new byte[1]));
        assertThrows(IndexOutOfBoundsException.class, () -> bits.flags(6));
        byte[] copie = bits.packed();
        copie[0] = 0;
        assertEquals(1, bits.flags(0), "les bits ne se modifient pas du dehors");
        assertEquals(AssemblyState.JointBits.of(new int[] {1, 2, 3, 0, 2, 3}), bits, "égaux par valeur");
    }

    @Test
    @DisplayName("ADR-151 D8 : la pose relative est celle du corps dans le repère du corps racine")
    void laPoseRelativeEstDansLeRepereDuCorpsRacine() {
        // Racine tournée d'un quart de tour autour de y : son axe x local pointe vers −z monde.
        float s = (float) Math.sqrt(0.5);
        float[] quart = {0f, s, 0f, s};
        // Le corps à deux blocs le long de cet axe, tourné comme elle : (2, 0, 0) et l'identité.
        AssemblyState.Body corps = AssemblyState.Body.relative(4, new double[] {10, 64, -3}, quart,
                new double[] {10, 64, -5}, quart);
        assertEquals(4, corps.node());
        assertArrayEquals(new double[] {2, 0, 0}, corps.offsetBlocks(), 1.0 / 1024);
        assertArrayEquals(new float[] {0f, 0f, 0f, 1f}, corps.quaternion(), 2e-3f);
        assertEquals(corps, AssemblyState.Body.relative(4, new double[] {110, 70, 7}, quart,
                new double[] {110, 70, 5}, quart), "l'assembly entière déplacée : rien ne change");
        // Sous une racine sans rotation, la pose relative est l'écart et l'orientation du corps.
        AssemblyState.Body tourne = AssemblyState.Body.relative(4, new double[] {0, 0, 0}, new float[] {0f, 0f, 0f, 1f},
                new double[] {1, 2, 3}, quart);
        assertArrayEquals(new double[] {1, 2, 3}, tourne.offsetBlocks(), 1.0 / 1024);
        assertArrayEquals(quart, tourne.quaternion(), 2e-3f);
        // Sous la racine tournée, un corps tourné en plus d'un quart de tour autour de son x local : la
        // rotation relative est ce quart de tour en x, et non le même conjugué par la racine.
        float[] enX = {s, 0f, 0f, s};
        float[] monde = {
            quart[3] * enX[0] + quart[0] * enX[3] + quart[1] * enX[2] - quart[2] * enX[1],
            quart[3] * enX[1] - quart[0] * enX[2] + quart[1] * enX[3] + quart[2] * enX[0],
            quart[3] * enX[2] + quart[0] * enX[1] - quart[1] * enX[0] + quart[2] * enX[3],
            quart[3] * enX[3] - quart[0] * enX[0] - quart[1] * enX[1] - quart[2] * enX[2],
        };
        AssemblyState.Body compose = AssemblyState.Body.relative(4, new double[] {10, 64, -3}, quart,
                new double[] {10, 64, -5}, monde);
        assertArrayEquals(enX, compose.quaternion(), 2e-3f);
    }

    @Test
    @DisplayName("ADR-151 D8 : un corps secondaire se quantifie comme la racine, au 1/1024 de bloc")
    void unCorpsSecondaireSeQuantifie() {
        AssemblyState.Body corps = AssemblyState.Body.of(7, new double[] {1.5, -2.25, 1e10},
                new float[] {0f, 0f, 0f, 1f});
        assertEquals(1536, corps.x());
        assertEquals(-2304, corps.y());
        assertEquals(Integer.MAX_VALUE, corps.z(), "au-delà de 32 bits : ramené à la borne");
        assertArrayEquals(new float[] {0f, 0f, 0f, 1f}, corps.quaternion(), 1e-3f);
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Body(-1, 0, 0, 0, 0));
        AssemblyState.Body autre = new AssemblyState.Body(7, 0, 0, 0, 0);
        assertThrows(IllegalArgumentException.class,
                () -> etat(0, 0, 0, 0f, false).with(List.of(corps, autre), AssemblyState.JointBits.NONE),
                "deux corps au même node");
    }

    private static SnapshotMessage lu(byte[] message) {
        try {
            return SnapshotMessage.decode(message);
        } catch (MalformedPacketException error) {
            throw new AssertionError(error.getMessage(), error);
        }
    }

    private static void assertRefuse(byte[] message, String cas) {
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(message), cas);
    }

    /** Une couche qui joue le clip 2 depuis le tick 1200, à mi-chemin, deux fois plus vite. */
    private static final AnimationLayers.Layer EN_COURS = new AnimationLayers.Layer(2, 1200L, 0.5f, 2f, 0.75f, 0.25f);

    @Test
    @DisplayName("ADR-155, descripteur 3 : l'animation fait l'aller-retour, complète puis en delta")
    void lAnimationFaitLAllerRetour() {
        AssemblyState base = etat(1, 2, 3, 0f, false);
        AnimationLayers couches = AnimationLayers.NONE.with(0, EN_COURS)
                .with(3, AnimationLayers.Layer.stopped(1300L, 0.5f));
        AssemblyState anime = base.withAnimation(couches);

        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(7, anime);
        assertEquals(couches, complete.animation());
        SnapshotMessage lu = lu(new SnapshotMessage(3, 1300, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete))
                .encode());
        assertEquals(anime, lu.entries().get(0).resolve(null));

        // Inchangée depuis la base, l'animation ne part pas ; changée, elle part entière.
        AssemblyState bouge = etat(1.5, 2, 3, 0f, false).withAnimation(couches);
        assertNull(SnapshotMessage.Entry.delta(7, 3, anime, bouge).animation());
        AnimationLayers arret = couches.with(0, AnimationLayers.Layer.stopped(1400L, 1f));
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(7, 3, anime, bouge.withAnimation(arret));
        assertEquals(arret, delta.animation());
        SnapshotMessage relu = lu(new SnapshotMessage(4, 1400, SnapshotMessage.DESCRIPTOR_VERSION, List.of(delta))
                .encode());
        assertEquals(bouge.withAnimation(arret), relu.entries().get(0).resolve(anime));

        // Sans animation, une entrée complète n'en porte pas, et se relit sans.
        assertNull(SnapshotMessage.Entry.full(7, base).animation());
        assertEquals(AnimationLayers.NONE, SnapshotMessage.Entry.full(7, base).resolve(null).animation());

        // La taille annoncée est celle de l'encodage.
        SnapshotMessage un = new SnapshotMessage(5, 1, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete));
        assertEquals(un.encode().length, SnapshotMessage.headerSize(5, 1, 1) + SnapshotMessage.encodedSize(complete));
    }

    @Test
    @DisplayName("ADR-155, descripteur 3 : une animation mal formée est refusée")
    void uneAnimationMalFormeeEstRefusee() {
        AssemblyState base = etat(1, 2, 3, 0f, false);
        byte[] bon = new SnapshotMessage(1, 1, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(7, base.withAnimation(AnimationLayers.NONE.with(1, EN_COURS)))))
                .encode();
        lu(bon);
        // Le masque suit l'entrée complète : en-tête, handle, drapeaux (un octet au-dessous de 128, descripteur 24), position, rotation,
        // vitesses, emprise.
        int masque = SnapshotMessage.headerSize(1, 1, 1) - SnapshotMessage.FOOTER_BYTES + 1 + 1 + 3 * Long.BYTES + SmallestThree.BYTES
                + 2 * 6 * Short.BYTES;
        assertEquals(1 << 1, bon[masque], "masque de la couche 1");

        byte[] cinqCouches = bon.clone();
        cinqCouches[masque] = (byte) 0x10;
        assertRefuse(cinqCouches, "masque au-delà de quatre couches");

        // Le poids, après le clip (un octet), le tick (deux octets pour 1200), le temps de clip et la vitesse.
        int poids = masque + 1 + 1 + 2 + 2 * Float.BYTES;
        byte[] lourd = bon.clone();
        int nan = Float.floatToRawIntBits(Float.NaN);
        for (int i = 0; i < 4; i++) {
            lourd[poids + i] = (byte) (nan >>> (24 - 8 * i));
        }
        assertRefuse(lourd, "poids non fini");

        assertThrows(IllegalArgumentException.class, () -> new AnimationLayers.Layer(128, 0L, 0f, 1f, 1f, 0f),
                "clip au-delà de 127");
        assertThrows(IllegalArgumentException.class, () -> new AnimationLayers.Layer(0, 0L, 0f, 1f, 1.5f, 0f));
        assertThrows(IllegalArgumentException.class, () -> new AnimationLayers(List.of(EN_COURS)));
    }

    @Test
    @DisplayName("ADR-155 : une couche montre quelque chose tant qu'elle joue ou que son fondu d'arrêt dure")
    void visibiliteDesCouches() {
        AnimationLayers.Layer arret = AnimationLayers.Layer.stopped(100L, 0.5f);
        assertTrue(arret.visibleAt(109.0), "le fondu de 10 ticks dure");
        assertTrue(!arret.visibleAt(110.0), "le fondu est fini");
        assertTrue(EN_COURS.visibleAt(1e9));
        assertTrue(!AnimationLayers.NONE.visibleAt(0.0));
        assertEquals(0.5 + 2 * 2.0, EN_COURS.clipTimeAt(1240.0), 1e-9, "deux secondes à vitesse double");
    }

    private static AssemblyState.Wheels roues(float compression, float vitesse) {
        return AssemblyState.Wheels.of(new float[] {compression, 0f}, new float[] {vitesse, 0f}, new float[] {0.5f, 0f},
                new boolean[] {true, false});
    }

    private static AssemblyState avecRoues(AssemblyState.Wheels roues) {
        return new AssemblyState(1024L, 2048L, 0L, SmallestThree.encode(0f, 0f, 0f, 1f), AssemblyState.Velocity.ZERO, null,
                false).withWheels(roues);
    }

    @Test
    @DisplayName("ADR-159 D9 : les roues se quantifient à leurs pas, et se relisent à l'identique")
    void adr159RouesQuantifiees() throws MalformedPacketException {
        AssemblyState.Wheels roues = roues(0.5f, 321.25f);
        assertEquals(0.5f, roues.compression(0), 2f / 127f);
        assertEquals(321.25f, roues.spin(0), 1f / 8f, "au-delà des 100 rad/s de Quantization.angular");
        assertEquals(0.5f, roues.steer(0), 0.02f);
        assertTrue(roues.onGround(0));
        assertFalse(roues.onGround(1));
        assertEquals(2f, AssemblyState.Wheels.of(new float[] {9f}, new float[] {0f}, new float[] {0f},
                new boolean[] {false}).compression(0), 1e-6f, "borné à 2");

        AssemblyState etat = avecRoues(roues);
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, etat);
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode();
        assertEquals(SnapshotMessage.headerSize(2, 40L, 1) + SnapshotMessage.encodedSize(complete), octets.length);
        SnapshotMessage lu = SnapshotMessage.decode(octets);
        assertEquals(etat, lu.entries().get(0).resolve(null));
        assertEquals(roues, lu.entries().get(0).wheels());
    }

    @Test
    @DisplayName("CAP-100 : l'escamotage des roues suit leur état, deux octets par roue, et rien quand toutes sont sorties")
    void cap100EscamotageDesRoues() throws MalformedPacketException {
        AssemblyState.Wheels sorties = roues(0.5f, 10f);
        assertFalse(sorties.retracted());
        assertEquals(sorties, AssemblyState.Wheels.of(new float[] {0.5f, 0f}, new float[] {10f, 0f},
                new float[] {0.5f, 0f}, new boolean[] {true, false}, new float[2], new float[2]), "aucun octet de plus");
        AssemblyState.Wheels rangees = AssemblyState.Wheels.of(new float[] {0.5f, 0f}, new float[] {10f, 0f},
                new float[] {0.5f, 0f}, new boolean[] {true, false}, new float[2], new float[] {0.25f, 1f});
        assertTrue(rangees.retracted());
        assertEquals(0.25f, rangees.retraction(0), 1f / 65535f);
        assertEquals(1f, rangees.retraction(1), "rangée se lit exactement 1");
        assertEquals(0f, sorties.retraction(1));
        assertTrue(rangees.onGround(0) && !rangees.onGround(1));
        SnapshotMessage.Entry avant = SnapshotMessage.Entry.full(5, avecRoues(sorties));
        SnapshotMessage.Entry apres = SnapshotMessage.Entry.full(5, avecRoues(rangees));
        assertEquals(SnapshotMessage.encodedSize(avant) + 4, SnapshotMessage.encodedSize(apres));
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(apres)).encode();
        assertEquals(SnapshotMessage.headerSize(2, 40L, 1) + SnapshotMessage.encodedSize(apres), octets.length);
        assertEquals(rangees, SnapshotMessage.decode(octets).entries().get(0).wheels());
        byte[] vide = java.util.Arrays.copyOf(sorties.packed(), sorties.packed().length + 4);
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Wheels(2, vide),
                "un escamotage de roues toutes sorties ne s'écrit pas");
    }

    @Test
    @DisplayName("ADR-159 D9 : un delta ne porte les roues que si elles ont changé")
    void adr159RouesEnDelta() throws MalformedPacketException {
        AssemblyState base = avecRoues(roues(0.5f, 10f));
        assertNull(SnapshotMessage.Entry.delta(5, 1, base, base).wheels(), "inchangées : tues");
        AssemblyState change = avecRoues(roues(-0.5f, 20f));
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(5, 1, base, change);
        assertEquals(change.wheels(), delta.wheels());
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(delta)).encode();
        assertEquals(change, SnapshotMessage.decode(octets).entries().get(0).resolve(base));
    }

    @Test
    @DisplayName("ADR-159 D9 : des roues mal formées sont refusées à la lecture (R-1650)")
    void adr159RouesMalFormees() {
        byte[] sain = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(5, avecRoues(roues(0.5f, 10f))))).encode();
        // Les roues terminent le message : n = 2, puis 2 × 5 octets (l'usure du pneu comprise), puis un octet de bits.
        byte[] trop = sain.clone();
        trop[trop.length - 13] = (byte) (AssemblyState.Wheels.MAX_WHEELS + 1);
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(trop), "trop de roues");
        byte[] horsBorne = sain.clone();
        horsBorne[horsBorne.length - 12] = Byte.MIN_VALUE;
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(horsBorne), "compression -128");
        byte[] remplissage = sain.clone();
        remplissage[remplissage.length - 2] = (byte) 0xFF;
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(remplissage), "bits de remplissage");
        byte[] tronque = Arrays.copyOf(sain, sain.length - 1 - SnapshotMessage.FOOTER_BYTES);
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(tronque), "tronqué");
    }

    @Test
    @DisplayName("R-1662, ADR-163 D1 : un véhicule piloté part à la fréquence HIGH ; sans conducteur, NORMAL")
    void adr163Frequence() {
        AssemblyState pilote = avecRoues(roues(0f, 0f)).withVehicle(vehicule(AssemblyState.Vehicle.DRIVER));
        assertEquals(SnapshotSender.Frequency.HIGH, SnapshotSender.Frequency.of(pilote));
        assertEquals(SnapshotSender.Frequency.NORMAL, SnapshotSender.Frequency.of(avecRoues(roues(0f, 0f))
                .withVehicle(vehicule(AssemblyState.Vehicle.RUNNING))), "à roues, sans conducteur");
        AssemblyState sansRoues = new AssemblyState(0L, 0L, 0L, SmallestThree.encode(0f, 0f, 0f, 1f),
                AssemblyState.Velocity.ZERO, null, false);
        assertEquals(SnapshotSender.Frequency.NORMAL, SnapshotSender.Frequency.of(sansRoues));
        AssemblyState dort = new AssemblyState(0L, 0L, 0L, SmallestThree.encode(0f, 0f, 0f, 1f),
                AssemblyState.Velocity.ZERO, null, true).withWheels(roues(0f, 0f))
                .withVehicle(vehicule(AssemblyState.Vehicle.DRIVER));
        assertEquals(SnapshotSender.Frequency.LOW, SnapshotSender.Frequency.of(dort));
        assertEquals(SnapshotSender.Frequency.NORMAL, SnapshotSender.Frequency.of(dort.withCarried(
                AssemblyState.Carried.of(List.of(AssemblyState.CarriedEntity.of(7, 0, new double[3]))))),
                "ADR-184 D2 : endormie mais portant quelqu'un qui peut y marcher, deux descripteurs en 500 ms le saccaderaient");
    }

    private static AssemblyState.Vehicle vehicule(int drapeaux) {
        return AssemblyState.Vehicle.of(3000f, 0.5f, 2, drapeaux, 0.75f, 0f, -0.25f, 0f);
    }

    @Test
    @DisplayName("ADR-163 D1 : l'état du véhicule se quantifie à ses pas, borné, et se relit à l'identique")
    void adr163VehiculeQuantifie() throws MalformedPacketException {
        AssemblyState.Vehicle vehicule = AssemblyState.Vehicle.of(6543.2f, 0.4f, -1,
                AssemblyState.Vehicle.SHIFTING | AssemblyState.Vehicle.RUNNING | AssemblyState.Vehicle.DRIVER,
                1f, 0.25f, -0.6f, 1f);
        assertEquals(6543.2f, vehicule.rpm(), AssemblyState.Vehicle.RPM_STEP / 2f);
        assertEquals(0.4f, vehicule.load(), 0.5f / 255f);
        assertEquals(-1, vehicule.gear());
        assertEquals(7, vehicule.flags());
        assertEquals(1f, vehicule.throttle(), 1e-6f);
        assertEquals(0.25f, vehicule.brake(), 0.5f / 255f);
        assertEquals(-0.6f, vehicule.steer(), 0.5f / 127f);
        assertEquals(1f, vehicule.handbrake(), 1e-6f);

        AssemblyState.Vehicle borne = AssemblyState.Vehicle.of(1e9f, 3f, 500, 0xFF, -2f, Float.NaN, -9f, 2f);
        assertEquals(Short.MAX_VALUE * (float) AssemblyState.Vehicle.RPM_STEP, borne.rpm(), 1e-3f, "régime borné");
        assertEquals(1f, borne.load(), 1e-6f);
        assertEquals(Byte.MAX_VALUE, borne.gear(), "rapport borné à l'octet signé");
        assertEquals(15, borne.flags(), "un drapeau inconnu n'est pas émis");
        assertEquals(0f, borne.throttle(), 1e-6f);
        assertEquals(0f, borne.brake(), 1e-6f, "non fini : zéro");
        assertEquals(-1f, borne.steer(), 1e-6f);
        assertEquals(-Short.MAX_VALUE * (float) AssemblyState.Vehicle.RPM_STEP,
                AssemblyState.Vehicle.of(-1e9f, 0f, 0, 0, 0f, 0f, 0f, 0f).rpm(), 1e-3f, "un régime négatif, borné");

        AssemblyState etat = avecRoues(roues(0.5f, 10f)).withVehicle(vehicule);
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, etat);
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode();
        assertEquals(SnapshotMessage.headerSize(2, 40L, 1) + SnapshotMessage.encodedSize(complete), octets.length);
        SnapshotMessage lu = SnapshotMessage.decode(octets);
        assertEquals(etat, lu.entries().get(0).resolve(null));
        assertEquals(vehicule, lu.entries().get(0).vehicle());
        assertNull(SnapshotMessage.Entry.full(5, avecRoues(roues(0.5f, 10f))).vehicle(),
                "une assembly qui n'est pas un véhicule ne le porte pas");
    }

    @Test
    @DisplayName("ADR-211 D7 : une vitesse au-delà de 300 m/s traverse le codec entière, une vitesse ordinaire sans un octet de plus")
    void adr211VitessesLarges() throws MalformedPacketException {
        assertEquals(43, NetProtocol.PROTOCOL_VERSION,
                "ADR-219 D5 : la pose des pattes, ADR-212 D7 le terrain, A181 l'échelle propre, la phase et l'allure"
                        + " des pattes (ADR-219 tranche 6), la rotation sur 48 bits (ADR-150 D6), l'azimut des occupants"
                        + " debout (ADR-209, tranche 7), le registre des sources de dommage (ADR-236), la déformation (ADR-240) puis"
                        + " le régime de l'arbre des propulseurs (A412), montent le protocole");
        assertEquals(27, SnapshotMessage.DESCRIPTOR_VERSION, "et le descripteur d'états");
        double[] lieu = {10.0, 64.0, -3.0};
        float[] repos = {0f, 0f, 0f, 1f};
        float[] mach10 = {3400.25f, -12.5f, 0.125f};
        AssemblyState missile = AssemblyState.of(lieu, repos, mach10, new float[3], null, null, false);
        assertTrue(missile.velocity().wide());
        SnapshotMessage.Entry entree = SnapshotMessage.Entry.full(7, missile);
        SnapshotMessage lu = SnapshotMessage.decode(
                new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION, List.of(entree)).encode());
        AssemblyState relu = lu.entries().get(0).resolve(null);
        assertArrayEquals(mach10, relu.linearVelocity(), 0f, "exacte au float");
        assertEquals(missile, relu);

        // Une vitesse ordinaire : au pas de l'i16, et la section vide ne coûte qu'un octet par message.
        float[] route = {12.5f, 0f, -3f};
        AssemblyState voiture = AssemblyState.of(lieu, repos, route, new float[3], null, null, false);
        assertTrue(!voiture.velocity().wide());
        byte[] ordinaire = new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(7, voiture))).encode();
        byte[] large = new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION, List.of(entree)).encode();
        assertEquals(ordinaire.length + 3 * Float.BYTES, large.length, "trois float après les pas, rien d'autre");
        assertEquals(12.5f, SnapshotMessage.decode(ordinaire).entries().get(0).resolve(null).linearVelocity()[0],
                300f / Short.MAX_VALUE);
        assertEquals(SnapshotMessage.encodedSize(entree) - SnapshotMessage.encodedSize(SnapshotMessage.Entry.full(7,
                voiture)), 3 * Float.BYTES, "la taille dite d'une entrée compte ses trois float");

        // Le delta voit une vitesse large qui change, même quand ses pas, bornés, restent les mêmes.
        AssemblyState plusVite = AssemblyState.of(lieu, repos, new float[] {3500f, -12.5f, 0.125f}, new float[3], null,
                null, false);
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(7, 1, missile, plusVite);
        assertNotNull(delta.velocity(), "la vitesse a changé");
        SnapshotMessage deltaLu = SnapshotMessage.decode(
                new SnapshotMessage(2, 11, SnapshotMessage.DESCRIPTOR_VERSION, List.of(delta)).encode());
        assertEquals(3500f, deltaLu.entries().get(0).resolve(missile).linearVelocity()[0], 0f);
        // Redescendue sous 300 m/s, la vitesse redevient ordinaire.
        SnapshotMessage.Entry retour = SnapshotMessage.Entry.delta(7, 1, missile, voiture);
        assertArrayEquals(voiture.linearVelocity(), SnapshotMessage.decode(new SnapshotMessage(2, 11,
                SnapshotMessage.DESCRIPTOR_VERSION, List.of(retour)).encode()).entries().get(0).resolve(missile)
                .linearVelocity(), 0f);
    }

    @Test
    @DisplayName("ADR-211 D7 : une vitesse non finie ne s'écrit jamais large : le snapshot reste lisible")
    void adr211VitesseNonFinieJamaisEcrite() throws MalformedPacketException {
        for (float[] etrange : new float[][] {{Float.NaN, 400f, 0f}, {Float.POSITIVE_INFINITY, 0f, 0f},
            {500f, Float.NEGATIVE_INFINITY, 0f}}) {
            AssemblyState etat = AssemblyState.of(new double[] {0, 64, 0}, new float[] {0f, 0f, 0f, 1f}, etrange,
                    new float[3], null, null, false);
            assertFalse(etat.velocity().wide(), java.util.Arrays.toString(etrange));
            byte[] message = new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION,
                    List.of(SnapshotMessage.Entry.full(7, etat))).encode();
            assertEquals(1, SnapshotMessage.decode(message).entries().size(), java.util.Arrays.toString(etrange));
        }
    }

    @Test
    @DisplayName("ADR-211 D7 : une vitesse large non finie, ou dans la pleine échelle des pas, est refusée")
    void adr211VitesseLargeHostile() throws MalformedPacketException {
        AssemblyState missile = AssemblyState.of(new double[] {0, 64, 0}, new float[] {0f, 0f, 0f, 1f},
                new float[] {400f, 0f, 0f}, new float[3], null, null, false);
        byte[] propre = new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(7, missile))).encode();
        assertEquals(400f, SnapshotMessage.decode(propre).entries().get(0).resolve(null).linearVelocity()[0], 0f);
        // Les trois float de la vitesse large précèdent l'octet de fin : on remplace le premier (gros-boutien).
        int x = propre.length - 1 - 3 * Float.BYTES;
        for (float fautive : new float[] {12f, Float.NaN, Float.POSITIVE_INFINITY}) {
            byte[] message = propre.clone();
            java.nio.ByteBuffer.wrap(message).putFloat(x, fautive);
            assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(message), "" + fautive);
        }
        byte[] tronque = java.util.Arrays.copyOf(propre, propre.length - 5);
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(tronque), "float tronqués");
    }

    @Test
    @DisplayName("ADR-208 D3 : tangage, roulis et lacet du conducteur se répliquent au 1/127, bornés, NaN à zéro")
    void adr208TangageRoulisLacetRepliques() throws MalformedPacketException {
        assertEquals(43, NetProtocol.PROTOCOL_VERSION, "ADR-208 : D3 à 27, D4 à 28 ; ADR-214 D1 à 29 ; ADR-216 à 30, le"
                + " bloc d'état 10 ; ADR-213 D3 : 31, les densités de fluide ; ADR-211 D7 et ADR-214 D2 : 32, les vitesses larges et les rafales ; ADR-219 : 33, la pose des pattes ; ADR-212 D7 : 34, le terrain ; A181 : 35, l'échelle propre ; ADR-219 tranche 6 : 36, la phase et l'allure des pattes ; ADR-150 D6 : 37, la rotation sur 48 bits ; ADR-209 tranche 7 : 38, l'azimut des occupants debout ; ADR-219 tranche 10 : 39, la cible et le sol de chaque patte ; ADR-228 : 40, l'escamotage des roues ; ADR-236 : 41, le registre des sources de dommage ; ADR-240 : 42, la déformation ; A412 : 43, le régime de l'arbre");
        assertEquals(27, SnapshotMessage.DESCRIPTOR_VERSION, "et le descripteur d'états");
        AssemblyState.Vehicle pilote = AssemblyState.Vehicle.of(0f, 0f, 0, AssemblyState.Vehicle.DRIVER, 0f, 0f, 0f, 0f,
                new float[4], 0f, MotorStates.NONE, new float[] {0.5f}, -1f, 7f, Float.NaN);
        assertEquals(-1f, pilote.pitch(), 0f);
        assertEquals(1f, pilote.roll(), 0f, "borné");
        assertEquals(0f, pilote.yaw(), 0f, "non fini : zéro");
        assertEquals(0.5f, pilote.thrusters()[0], 0.5f / 127f, "les propulseurs restent après");
        AssemblyState.Vehicle demi = AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0f, 0f, 0f, 0f, new float[4], 0f,
                MotorStates.NONE, new float[0], 0.3f, -0.3f, 0.7f);
        assertEquals(0.3f, demi.pitch(), 0.5f / 127f);
        assertEquals(-0.3f, demi.roll(), 0.5f / 127f);
        assertEquals(0.7f, demi.yaw(), 0.5f / 127f);
        assertEquals(0f, AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0f, 0f, 0f, 0f).pitch(), 0f, "l'ancien quantificateur");
        byte[] faux = pilote.packed();
        faux[AssemblyState.Vehicle.BASE_BYTES - 3] = Byte.MIN_VALUE;
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Vehicle(faux), "-128 n'est pas un tangage");

        AssemblyState etat = avecRoues(roues(0.5f, 10f)).withVehicle(demi);
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(5, etat))).encode();
        assertEquals(demi, SnapshotMessage.decode(octets).entries().get(0).vehicle());
    }

    @Test
    @DisplayName("ADR-163 D1 : un delta ne porte l'état du véhicule que s'il a changé")
    void adr163VehiculeEnDelta() throws MalformedPacketException {
        AssemblyState base = avecRoues(roues(0.5f, 10f)).withVehicle(vehicule(AssemblyState.Vehicle.DRIVER));
        assertNull(SnapshotMessage.Entry.delta(5, 1, base, base).vehicle(), "inchangé : tu");
        AssemblyState change = base.withVehicle(AssemblyState.Vehicle.of(4000f, 0.5f, 3, AssemblyState.Vehicle.DRIVER,
                0.75f, 0f, 0.5f, 0f));
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(5, 1, base, change);
        assertEquals(change.vehicle(), delta.vehicle());
        assertNull(delta.wheels(), "les roues, inchangées, restent tues");
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(delta)).encode();
        assertEquals(change, SnapshotMessage.decode(octets).entries().get(0).resolve(base));
    }

    @Test
    @DisplayName("ADR-163 D1 : un état de véhicule mal formé est refusé à la lecture (R-1650)")
    void adr163VehiculeMalForme() {
        byte[] sain = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(5, avecRoues(roues(0.5f, 10f))
                        .withVehicle(vehicule(AssemblyState.Vehicle.DRIVER))))).encode();
        // L'état du véhicule termine le message : régime (2), charge, rapport, drapeaux, accélérateur, frein,
        // direction, frein à main.
        int debut = sain.length - AssemblyState.Vehicle.BYTES - SnapshotMessage.FOOTER_BYTES;
        byte[] regime = sain.clone();
        regime[debut] = Byte.MIN_VALUE;
        regime[debut + 1] = 0;
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(regime), "régime -32768");
        byte[] drapeau = sain.clone();
        drapeau[debut + 4] = (byte) 0x10;
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(drapeau), "drapeau inconnu");
        byte[] direction = sain.clone();
        direction[debut + 7] = Byte.MIN_VALUE;
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(direction), "direction -128");
        byte[] tronque = Arrays.copyOf(sain, sain.length - 1 - SnapshotMessage.FOOTER_BYTES);
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(tronque), "tronqué");
    }

    @Test
    @DisplayName("ADR-174 D5 : le compte des capteurs fait l'aller-retour ; un delta ne le porte que s'il a changé")
    void adr174CapteursComptes() throws MalformedPacketException {
        AssemblyState etat = avecRoues(roues(0.5f, 10f)).withSensors(AssemblyState.SensorCounts.of(new int[] {2, 0}));
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, etat);
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode();
        assertEquals(SnapshotMessage.headerSize(2, 40L, 1) + SnapshotMessage.encodedSize(complete), octets.length);
        assertEquals(etat, SnapshotMessage.decode(octets).entries().get(0).resolve(null));
        assertNull(SnapshotMessage.Entry.delta(5, 1, etat, etat).sensors(), "inchangés : tus");
        AssemblyState change = etat.withSensors(AssemblyState.SensorCounts.of(new int[] {1, 0}));
        byte[] enDelta = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.delta(5, 1, etat, change))).encode();
        assertEquals(change, SnapshotMessage.decode(enDelta).entries().get(0).resolve(etat));
        assertThrows(IllegalArgumentException.class, () -> AssemblyState.SensorCounts.of(new int[] {-1}));
    }

    @Test
    @DisplayName("ADR-174 D2 : une variable par siège fait l'aller-retour avec la valeur de chaque siège")
    void adr174VariablesParSiege() throws MalformedPacketException {
        AssemblyState.VariableValues variables = AssemblyState.VariableValues.of(new double[] {1, 0, 4},
                new double[][] {null, {2, 5.5}, null});
        assertTrue(variables.perSeat(1) && !variables.perSeat(0));
        assertEquals(5.5f, variables.seatValue(1, 1));
        assertTrue(Float.isNaN(variables.seatValue(1, 2)) && Float.isNaN(variables.seatValue(0, 0)));
        AssemblyState etat = avecRoues(roues(0.5f, 10f)).withVariables(variables);
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, etat);
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode();
        assertEquals(SnapshotMessage.headerSize(2, 40L, 1) + SnapshotMessage.encodedSize(complete), octets.length);
        assertEquals(variables, SnapshotMessage.decode(octets).entries().get(0).variables());
        AssemblyState.VariableValues retiree = variables.only(0b101L);
        assertTrue(!retiree.has(1) && !retiree.perSeat(1), "retirée du masque : ses sièges aussi");
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.VariableValues(1, 1L, new float[] {1f},
                new float[][] {{2f}}), "une variable par siège n'a pas de valeur d'assembly");
    }

    @Test
    @DisplayName("ADR-163 D2 : les variables font l'aller-retour ; un delta ne les porte que si elles ont changé")
    void adr163Variables() throws MalformedPacketException {
        AssemblyState.VariableValues variables = AssemblyState.VariableValues.of(new double[] {1, 0, 2, 0.25, 42.5})
                .only(0b10111L);
        assertTrue(!variables.has(3) && variables.value(3) == 0f, "retirée : absente, à zéro");
        AssemblyState etat = avecRoues(roues(0.5f, 10f)).withVariables(variables);
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, etat);
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode();
        assertEquals(SnapshotMessage.headerSize(2, 40L, 1) + SnapshotMessage.encodedSize(complete), octets.length);
        SnapshotMessage.Entry lue = SnapshotMessage.decode(octets).entries().get(0);
        assertEquals(variables, lue.variables());
        assertEquals(etat, lue.resolve(null));
        assertNull(SnapshotMessage.Entry.full(5, avecRoues(roues(0.5f, 10f))).variables(), "sans variables, rien");

        assertNull(SnapshotMessage.Entry.delta(5, 1, etat, etat).variables(), "inchangées : tues");
        AssemblyState change = etat.withVariables(AssemblyState.VariableValues.of(new double[] {0, 0, 2, 0.25, 42.5})
                .only(0b10111L));
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(5, 1, etat, change);
        assertEquals(change.variables(), delta.variables());
        byte[] enDelta = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(delta)).encode();
        assertEquals(change, SnapshotMessage.decode(enDelta).entries().get(0).resolve(etat));
    }

    @Test
    @DisplayName("ADR-163 D2 : des variables mal formées sont refusées à la lecture (R-1650)")
    void adr163VariablesMalFormees() {
        AssemblyState etat = avecRoues(roues(0.5f, 10f))
                .withVariables(AssemblyState.VariableValues.of(new double[] {1, 2}));
        byte[] sain = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(5, etat))).encode();
        // Les variables terminent le message : n = 2, un octet de masque, deux f32.
        int debut = sain.length - 2 * Float.BYTES - 2 - SnapshotMessage.FOOTER_BYTES;
        byte[] trop = sain.clone();
        trop[debut] = (byte) 65;
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(trop), "plus de 64 variables");
        byte[] masque = sain.clone();
        masque[debut + 1] = (byte) 0b111;
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(masque), "bit au-delà de la dernière");
        byte[] nan = sain.clone();
        int bits = Float.floatToRawIntBits(Float.NaN);
        for (int i = 0; i < 4; i++) {
            nan[debut + 2 + i] = (byte) (bits >>> (24 - 8 * i));
        }
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(nan), "valeur non finie");
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(Arrays.copyOf(sain, sain.length - 1)),
                "tronqué");
        assertThrows(IllegalArgumentException.class,
                () -> new AssemblyState.VariableValues(1, 0L, new float[] {3f}), "absente mais non nulle");
    }

    private static AssemblyState.Modifiers modificateurs(long tick) {
        return new AssemblyState.Modifiers(tick, List.of(
                new AssemblyState.Posed(new Modifier("upgrades:stage1", "engine.torque",
                        Modifier.Operation.MULTIPLY_BASE, 0.1), AssemblyState.Posed.API),
                new AssemblyState.Posed(new Modifier("garage:allegement", "mass", Modifier.Operation.ADD, -0.0),
                        AssemblyState.Posed.COMMAND),
                new AssemblyState.Posed(new Modifier("boite:courte", "transmission.gear.-1",
                        Modifier.Operation.MULTIPLY_TOTAL, Math.nextUp(0.3)), AssemblyState.Posed.SAVE)));
    }

    @Test
    @DisplayName("ADR-167 D8 : les modificateurs font l'aller-retour, datés et au bit près ; un delta ne les porte que"
            + " s'ils ont changé")
    void adr167Modificateurs() throws MalformedPacketException {
        AssemblyState sans = avecRoues(roues(0.5f, 10f));
        assertNull(SnapshotMessage.Entry.full(5, sans).parameters(), "jamais réglée : rien");
        AssemblyState etat = sans.withParameters(modificateurs(1234L));
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, etat);
        byte[] octets = new SnapshotMessage(2, 1240L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode();
        assertEquals(SnapshotMessage.headerSize(2, 1240L, 1) + SnapshotMessage.encodedSize(complete), octets.length);
        SnapshotMessage.Entry lue = SnapshotMessage.decode(octets).entries().get(0);
        assertEquals(etat, lue.resolve(null));
        assertEquals(1234L, lue.parameters().tick());
        assertEquals(Double.doubleToRawLongBits(-0.0),
                Double.doubleToRawLongBits(lue.parameters().posed().get(1).modifier().amount()), "-0 reste -0");
        assertEquals(Math.nextUp(0.3), lue.parameters().posed().get(2).modifier().amount(), "au bit près");

        assertNull(SnapshotMessage.Entry.delta(5, 1, etat, etat).parameters(), "inchangés : tus");
        AssemblyState retires = etat.withParameters(new AssemblyState.Modifiers(1300L, List.of()));
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(5, 1, etat, retires);
        assertEquals(retires.parameters(), delta.parameters(), "tous retirés : la liste vide part, datée");
        byte[] enDelta = new SnapshotMessage(2, 1300L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(delta)).encode();
        assertEquals(retires, SnapshotMessage.decode(enDelta).entries().get(0).resolve(etat));
        SnapshotMessage.Entry vide = SnapshotMessage.Entry.full(5, retires);
        assertEquals(retires, SnapshotMessage.decode(new SnapshotMessage(3, 1300L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(vide)).encode()).entries().get(0).resolve(null), "une liste vidée n'est pas une assembly vierge");
    }

    private static byte[] modificateursSurLeFil(int n, String cause, String parametre, int operation, int origine,
            double quantite) {
        WireWriter fil = complete(SnapshotMessage.FLAG_PARAMETERS).varULong(40).varUInt(n);
        for (int i = 0; i < n; i++) {
            fil.utf8(cause).utf8(parametre).u8(operation).u8(origine).f64(quantite);
        }
        return fil.varUInt(0).varUInt(0).toByteArray();
    }

    private static byte[] controleursSurLeFil(String... controleurs) {
        WireWriter fil = complete(SnapshotMessage.FLAG_PARAMETERS).varULong(40).varUInt(0).varUInt(controleurs.length);
        for (String controleur : controleurs) {
            fil.utf8(controleur);
        }
        return fil.varUInt(0).toByteArray();
    }

    @Test
    @DisplayName("ADR-167 D8, D9 : les contrôleurs attachés par l'API font l'aller-retour avec les modificateurs ; mal"
            + " formés, ils sont refusés (R-1650)")
    void adr167Controleurs() throws MalformedPacketException {
        AssemblyState etat = avecRoues(roues(0.5f, 10f)).withParameters(new AssemblyState.Modifiers(1234L,
                modificateurs(1234L).posed(), List.of("turbo:gestion", "abs:antiblocage")));
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, etat);
        byte[] octets = new SnapshotMessage(2, 1240L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode();
        assertEquals(SnapshotMessage.headerSize(2, 1240L, 1) + SnapshotMessage.encodedSize(complete), octets.length);
        AssemblyState lu = SnapshotMessage.decode(octets).entries().get(0).resolve(null);
        assertEquals(List.of("turbo:gestion", "abs:antiblocage"), lu.parameters().controllers(), "dans leur ordre");
        assertEquals(etat, lu);
        AssemblyState retire = etat.withParameters(new AssemblyState.Modifiers(1300L, modificateurs(1234L).posed()));
        assertEquals(retire.parameters(), SnapshotMessage.Entry.delta(5, 1, etat, retire).parameters(),
                "un contrôleur retiré : la liste repart");

        assertEquals(List.of("a:b"), lu(controleursSurLeFil("a:b")).entries().get(0).parameters().controllers());
        assertRefuse(controleursSurLeFil("a:1", "a:2", "a:3", "a:4", "a:5", "a:6", "a:7", "a:8", "a:9"),
                "plus de 8 contrôleurs");
        assertRefuse(controleursSurLeFil("a:b", "a:b"), "un contrôleur deux fois");
        assertRefuse(controleursSurLeFil("sansespace"), "sans espace de noms");
        assertRefuse(controleursSurLeFil("a:" + "b".repeat(Modifier.MAX_LENGTH)), "plus long que Modifier.MAX_LENGTH");
    }

    @Test
    @DisplayName("ADR-167 D8 : des modificateurs mal formés sont refusés à la lecture (R-1650)")
    void adr167ModificateursMalFormes() throws MalformedPacketException {
        assertEquals(-80.0, lu(modificateursSurLeFil(1, "a:b", "mass", 0, 0, -80.0)).entries().get(0).parameters()
                .posed().get(0).modifier().amount());
        assertRefuse(complete(SnapshotMessage.FLAG_PARAMETERS).varULong(40).varUInt(65).toByteArray(),
                "plus de 64 modificateurs");
        assertRefuse(modificateursSurLeFil(2, "a:b", "mass", 0, 0, 1.0), "une cause posée deux fois sur un paramètre");
        assertRefuse(modificateursSurLeFil(1, "a:b", "mass", 3, 0, 1.0), "opération inconnue");
        assertRefuse(modificateursSurLeFil(1, "a:b", "mass", 0, 3, 1.0), "origine inconnue");
        assertRefuse(modificateursSurLeFil(1, "a:b", "mass", 0, 0, Double.NaN), "quantité non finie");
        assertRefuse(modificateursSurLeFil(1, "a:b", "mass", 0, 0, Double.NEGATIVE_INFINITY), "quantité infinie");
        assertRefuse(modificateursSurLeFil(1, "ab", "mass", 0, 0, 1.0), "cause sans espace de noms");
        assertRefuse(modificateursSurLeFil(1, "A:b", "mass", 0, 0, 1.0), "cause en majuscules");
        assertRefuse(modificateursSurLeFil(1, "a:" + "b".repeat(SnapshotMessage.MAX_MODIFIER_TEXT_BYTES), "mass",
                0, 0, 1.0), "texte au-delà de sa borne");
        assertRefuse(modificateursSurLeFil(1, "a:b", "m".repeat(Modifier.MAX_LENGTH + 1), 0, 0, 1.0),
                "paramètre plus long que Modifier.MAX_LENGTH");
        byte[] sain = modificateursSurLeFil(1, "a:b", "mass", 0, 0, -80.0);
        assertRefuse(Arrays.copyOf(sain, sain.length - 1), "tronqué");
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Modifiers(-1L, List.of()), "tick négatif");
        assertThrows(IllegalArgumentException.class,
                () -> new Modifier("a:" + "b".repeat(Modifier.MAX_LENGTH), "mass", Modifier.Operation.ADD, 1),
                "cause trop longue refusée dès l'API");
    }

    @Test
    @DisplayName("ADR-204 D6 : le niveau de chaque propulseur fait le voyage avec l'état du véhicule, leur nombre compris")
    void adr204PropulseursDuVehicule() throws MalformedPacketException {
        AssemblyState.Vehicle luge = AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0.8f, 0f, 0f, 0f, new float[4], 0f,
                MotorStates.NONE, new float[] {0.75f, -0.5f});
        AssemblyState etat = etat(1.5, 64.0, -3.0, 0f, false).withVehicle(luge);
        AssemblyState relu = SnapshotMessage.decode(new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(7, etat))).encode()).entries().get(0).resolve(null);
        assertEquals(luge, relu.vehicle(), "l'état du véhicule, ses propulseurs compris");
        assertArrayEquals(luge.thrusters(), relu.vehicle().thrusters(), 0f);
        // Un nombre de propulseurs au-delà de seize est refusé avant d'être lu.
        byte[] fil = new SnapshotMessage(1, 10, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(7, etat))).encode();
        int compte = indexOf(fil, luge.packed()) + AssemblyState.Vehicle.BASE_BYTES;
        fil[compte] = 17;
        assertRefuse(fil, "dix-sept propulseurs");
    }

    /** {@return le rang du premier octet de {@code motif} dans {@code octets}} */
    private static int indexOf(byte[] octets, byte[] motif) {
        for (int at = 0; at + motif.length <= octets.length; at++) {
            if (Arrays.equals(Arrays.copyOfRange(octets, at, at + motif.length), motif)) {
                return at;
            }
        }
        throw new AssertionError("motif absent");
    }

    @Test
    @DisplayName("ADR-176 D5 : le mouillé du véhicule se quantifie au 1/255 et fait le voyage avec lui")
    void adr176MouilleDuVehicule() throws MalformedPacketException {
        AssemblyState.Vehicle humide = AssemblyState.Vehicle.of(3000f, 0.5f, 2, AssemblyState.Vehicle.RUNNING, 0.5f, 0f,
                0f, 0f, 0.5f, 0.75f, 0.6f);
        assertEquals(0.6f, humide.wet(), 1.0f / 255f);
        assertEquals(AssemblyState.Vehicle.BYTES, humide.packed().length);
        assertEquals(0f, AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0f, 0f, 0f, 0f).wet(), "sans mouillé donné, une route sèche");
        assertEquals(0.6f, AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f, 0.6f).wet(), 1.0f / 255f);
        AssemblyState.Vehicle sec = AssemblyState.Vehicle.of(3000f, 0.5f, 2, AssemblyState.Vehicle.RUNNING, 0.5f, 0f, 0f,
                0f, 0.5f, 0.75f, 0f);
        assertFalse(humide.equals(sec), "le mouillé fait partie de l'état");
        AssemblyState.Vehicle reserves = AssemblyState.Vehicle.of(0f, 0f, 0, 0, 0f, 0f, 0f, 0f,
                new float[] {0.25f, 0.5f, 0.75f, 1f}, 0.6f);
        for (int slot = 0; slot < 4; slot++) {
            assertEquals(0.25f * (slot + 1), reserves.storeRatio(slot), 1f / 255f, "réserve " + slot);
        }
        assertEquals(0f, reserves.storeRatio(4), "hors des 4 rangs");
        assertEquals(0.6f, reserves.wet(), 1f / 255f, "le mouillé suit les réserves");
    }

    @Test
    @DisplayName("ADR-176 D4 : l'usure du pneu de chaque roue se quantifie au 1/255, part avec les roues et ne change le bloc qu'à un cran")
    void adr176UsureDesPneus() throws MalformedPacketException {
        AssemblyState.Wheels roues = AssemblyState.Wheels.of(new float[] {0.5f, 0f}, new float[] {10f, 0f},
                new float[] {0.5f, 0f}, new boolean[] {true, false}, new float[] {0.4f, 1f});
        assertEquals(0.4f, roues.wear(0), 1.0f / 255f);
        assertEquals(1f, roues.wear(1));
        assertEquals(0f, roues(0.5f, 10f).wear(0), "sans usure donnée, des pneus neufs");
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(5, avecRoues(roues)))).encode();
        assertEquals(roues, SnapshotMessage.decode(octets).entries().get(0).wheels(), "l'usure fait le voyage");
        // Un cran de moins que le plus proche : le même octet, le même bloc.
        AssemblyState.Wheels memeCran = AssemblyState.Wheels.of(new float[] {0.5f, 0f}, new float[] {10f, 0f},
                new float[] {0.5f, 0f}, new boolean[] {true, false}, new float[] {0.4f + 0.001f, 1f});
        assertEquals(roues, memeCran, "en deçà d'un cran, rien ne change");
        AssemblyState.Wheels autreCran = AssemblyState.Wheels.of(new float[] {0.5f, 0f}, new float[] {10f, 0f},
                new float[] {0.5f, 0f}, new boolean[] {true, false}, new float[] {0.4f + 0.01f, 1f});
        assertFalse(roues.equals(autreCran), "au franchissement d'un cran, il change");
    }

    @Test
    @DisplayName("ADR-184 D1 : les entités portées font l'aller-retour au 1/256 de bloc ; un delta ne les porte que changées")
    void adr184EntitesPortees() throws MalformedPacketException {
        AssemblyState.CarriedEntity proche = AssemblyState.CarriedEntity.of(1200, 0, new double[] {0.5, 1.0, -2.25});
        AssemblyState.CarriedEntity loin = AssemblyState.CarriedEntity.of(7, 3, new double[] {-200.123, 0.001, 300.5});
        assertArrayEquals(new double[] {0.5, 1.0, -2.25}, proche.local(), 0.0, "des multiples du pas, exacts");
        assertArrayEquals(new double[] {-200.123, 0.001, 300.5}, loin.local(), 0.5 / 256, "à un demi-pas près, sans borne");
        AssemblyState.Carried portees = AssemblyState.Carried.of(List.of(proche, loin));
        assertEquals(portees, AssemblyState.Carried.of(List.of(loin, proche)), "l'ordre ne compte pas : triées par identifiant");

        AssemblyState etat = avecRoues(roues(0.5f, 10f)).withCarried(portees);
        SnapshotMessage.Entry complete = SnapshotMessage.Entry.full(5, etat);
        byte[] octets = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(complete)).encode();
        assertEquals(SnapshotMessage.headerSize(2, 40L, 1) + SnapshotMessage.encodedSize(complete), octets.length);
        assertEquals(etat, SnapshotMessage.decode(octets).entries().get(0).resolve(null));
        assertNull(SnapshotMessage.Entry.full(5, avecRoues(roues(0.5f, 10f))).carried(), "personne : rien à dire");

        assertNull(SnapshotMessage.Entry.delta(5, 1, etat, etat).carried(), "inchangées : tues");
        AssemblyState descendu = etat.withCarried(AssemblyState.Carried.NONE);
        byte[] enDelta = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.delta(5, 1, etat, descendu))).encode();
        assertEquals(descendu, SnapshotMessage.decode(enDelta).entries().get(0).resolve(etat), "retirées : dit");
    }

    @Test
    @DisplayName("ADR-184 D1 : le coût d'une entité portée, mesuré : identifiant, corps, place — 9 octets près de l'origine")
    void adr184CoutDUneEntitePortee() {
        AssemblyState nu = avecRoues(roues(0.5f, 10f));
        AssemblyState un = nu.withCarried(AssemblyState.Carried.of(List.of(
                AssemblyState.CarriedEntity.of(1200, 0, new double[] {0.5, 1.0, -2.25}))));
        int sans = SnapshotMessage.encodedSize(SnapshotMessage.Entry.full(5, nu));
        int avec = SnapshotMessage.encodedSize(SnapshotMessage.Entry.full(5, un));
        // Le nombre (1) ; l'identifiant 1200 (2) ; le corps (1) ; trois places en zigzag, 2 octets chacune.
        assertEquals(1 + 2 + 1 + 3 * 2, avec - sans);
    }

    @Test
    @DisplayName("ADR-184 D1 : des entités portées mal formées sont refusées, à la construction comme à la lecture (R-1650)")
    void adr184EntitesPorteesMalFormees() {
        double[] place = {0, 0, 0};
        assertThrows(IllegalArgumentException.class, () -> AssemblyState.CarriedEntity.of(-1, 0, place), "identifiant");
        assertThrows(IllegalArgumentException.class,
                () -> AssemblyState.CarriedEntity.of(1, AssemblyState.MAX_BODIES + 1, place), "corps");
        assertThrows(IllegalArgumentException.class,
                () -> AssemblyState.CarriedEntity.of(1, 0, new double[] {Double.NaN, 0, 0}), "place non finie");
        AssemblyState.CarriedEntity une = AssemblyState.CarriedEntity.of(3, 0, place);
        assertThrows(IllegalArgumentException.class, () -> AssemblyState.Carried.of(List.of(une, une)), "en double");

        byte[] sain = new SnapshotMessage(2, 40L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(SnapshotMessage.Entry.full(5,
                avecRoues(roues(0.5f, 10f)).withCarried(AssemblyState.Carried.of(List.of(une)))))).encode();
        // Les entités portées terminent le message : n = 1, identifiant 3, corps 0, trois places nulles.
        byte[] corps = sain.clone();
        corps[corps.length - 5] = (byte) (AssemblyState.MAX_BODIES + 1);
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(corps), "corps hors borne");
        byte[] trop = sain.clone();
        trop[trop.length - 7] = (byte) 2;
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(trop), "une annoncée de trop");
        byte[] tronque = Arrays.copyOf(sain, sain.length - 1 - SnapshotMessage.FOOTER_BYTES);
        assertThrows(MalformedPacketException.class, () -> SnapshotMessage.decode(tronque), "tronqué");
    }

    @Test
    @DisplayName("ADR-204 D6 : les lectures traversent le fil, n'en repartent pas inchangées, et un rang hors d'ordre ou"
            + " une valeur non finie sont refusés")
    void lesLecturesEnvoyees() throws MalformedPacketException {
        AssemblyState base = etat(10.0, 64.0, -3.0, 0f, false)
                .withReadings(AssemblyState.Readings.of(new float[] {1f, 5400.5f, -0.25f}));
        SnapshotMessage complet = new SnapshotMessage(1, 20L, SnapshotMessage.DESCRIPTOR_VERSION,
                List.of(SnapshotMessage.Entry.full(4, base)));
        byte[] fil = complet.encode();
        assertEquals(fil.length, SnapshotMessage.headerSize(1, 20L, 1)
                + SnapshotMessage.encodedSize(complet.entries().get(0)), "la taille annoncée est celle du fil");
        AssemblyState lu = SnapshotMessage.decode(fil).entries().get(0).resolve(null);
        assertEquals(base.readings(), lu.readings());
        assertEquals(java.util.Map.of("a", 1f, "b", 5400.5f, "c", -0.25f),
                lu.readings().named(List.of("a", "b", "c")));
        // Inchangées, elles ne repartent pas en delta ; changées, si.
        assertNull(SnapshotMessage.Entry.delta(4, 1, base, base).readings());
        AssemblyState change = base.withReadings(AssemblyState.Readings.of(new float[] {0f, 5400.5f, -0.25f}));
        SnapshotMessage.Entry delta = SnapshotMessage.Entry.delta(4, 1, base, change);
        assertEquals(change.readings(), delta.readings());
        assertEquals(change, delta.resolve(base));
        assertEquals(base.readings(), SnapshotMessage.Entry.delta(4, 1, base, etat(10.0, 64.0, -3.0, 0f, false)
                .withReadings(base.readings())).resolve(base).readings());
        // Refusés : deux rangs hors d'ordre, une valeur non finie.
        byte[] desordre = new SnapshotMessage(1, 20L, SnapshotMessage.DESCRIPTOR_VERSION, List.of(
                SnapshotMessage.Entry.full(4, base))).encode();
        // Le rang de la première lecture, ses deux octets à 5 : 1285 quel que soit l'ordre des octets, après lui 1.
        int lectures = desordre.length - 3 * 6;
        desordre[lectures] = 5;
        desordre[lectures + 1] = 5;
        assertRefuse(desordre, "rangs hors d'ordre");
        byte[] infinie = fil.clone();
        // Quatre octets à 0xFF : un NaN dans les deux ordres d'octets.
        Arrays.fill(infinie, infinie.length - 4, infinie.length, (byte) 0xFF);
        assertRefuse(infinie, "valeur non finie");
        assertThrows(IllegalArgumentException.class, () -> new AssemblyState.Readings(new int[] {2, 1},
                new float[] {0f, 0f}));
    }
}
