package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-168 D5, précision 6c-B : l'écart entre deux blocs d'état, au format de {@code world::state}. */
class AssemblyStateViewTest {

    /** L'en-tête du bloc, miroir de {@code world::state::HEADER_BYTES}. */
    private static final int HEADER = NativeStateLayout.bytes("HEADER_BYTES");

    /** Un bloc de deux corps ; la queue (joints, véhicule) reste opaque et ne compte pas. */
    private static byte[] bloc(double[][] positions, float[][] rotations, float[][] vitesses) {
        int corps = positions.length;
        ByteBuffer b = ByteBuffer.allocate(HEADER + corps * 64 + 24).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 1).putShort((short) 0).putShort((short) corps).putShort((short) 0).putShort((short) 0);
        b.position(HEADER);
        for (int i = 0; i < corps; i++) {
            for (double v : positions[i]) {
                b.putDouble(v);
            }
            for (float v : rotations[i]) {
                b.putFloat(v);
            }
            for (float v : vitesses[i]) {
                b.putFloat(v);
            }
            b.putFloat(0f).putFloat(0f).putFloat(0f);
        }
        return b.array();
    }

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};
    /** Les octets du véhicule, roues à part, comme le natif les écrit. */
    private static final int VEHICULE = NativeStateLayout.bytes("VEHICLE_BYTES");

    @Test
    @DisplayName("l'écart se lit au pire des corps : position, angle entre rotations, vitesse")
    void ecarts() {
        byte[] a = bloc(new double[][] {{100, 64, -2000}, {101, 64, -2000}}, new float[][] {IDENTITE, IDENTITE},
                new float[][] {{0, 0, -5}, {0, 0, -5}});
        // Le second corps décalé de 3-4-0 cm, tourné de 0,01 rad autour de Y, sa vitesse changée de 0,1 m/s.
        float demi = (float) Math.sin(0.005);
        byte[] b = bloc(new double[][] {{100, 64, -2000}, {101.03, 64.04, -2000}},
                new float[][] {IDENTITE, {0f, demi, 0f, (float) Math.cos(0.005)}},
                new float[][] {{0, 0, -5}, {0, 0, -5.1f}});
        AssemblyStateView.Errors e = AssemblyStateView.errors(a, b);
        assertEquals(0.05, e.position(), 1e-9);
        assertEquals(0.01, e.rotation(), 1e-6);
        assertEquals(0.1, e.velocity(), 1e-6);
        assertTrue(e.within(0.05 + 1e-9, 0.01 + 1e-6, 0.1 + 1e-6), "seuils atteints, pas dépassés");
        assertFalse(e.within(0.049, 1, 1), "position au-delà");
        assertFalse(e.within(1, 0.009, 1), "rotation au-delà");
        assertFalse(e.within(1, 1, 0.09), "vitesse au-delà");
        // Une rotation et son opposée sont la même : l'angle est nul.
        byte[] oppose = bloc(new double[][] {{100, 64, -2000}, {101, 64, -2000}},
                new float[][] {IDENTITE, {0f, 0f, 0f, -1f}}, new float[][] {{0, 0, -5}, {0, 0, -5}});
        assertEquals(0.0, AssemblyStateView.errors(a, oppose).rotation(), 1e-9);
    }

    @Test
    @DisplayName("T-1105 : la position du corps racine se lit d'un bloc ; tronqué, absent ou sans corps, rien")
    void positionDeLaRacine() {
        byte[] deux = bloc(new double[][] {{4104.5, 201, -164.25}, {1, 0, 0}}, new float[][] {IDENTITE, IDENTITE},
                new float[][] {{0, 0, 0}, {0, 0, 0}});
        assertArrayEquals(new double[] {4104.5, 201, -164.25}, AssemblyStateView.position(deux));
        assertNull(AssemblyStateView.position(Arrays.copyOf(deux, HEADER + 64)));
        assertNull(AssemblyStateView.position(null));
        assertNull(AssemblyStateView.position(bloc(new double[0][], new float[0][], new float[0][])));
    }

    @Test
    @DisplayName("des blocs aux corps différents, tronqués ou absents ne se comparent pas")
    void illisibles() {
        byte[] deux = bloc(new double[][] {{0, 0, 0}, {1, 0, 0}}, new float[][] {IDENTITE, IDENTITE},
                new float[][] {{0, 0, 0}, {0, 0, 0}});
        byte[] un = bloc(new double[][] {{0, 0, 0}}, new float[][] {IDENTITE}, new float[][] {{0, 0, 0}});
        assertNull(AssemblyStateView.errors(deux, un));
        assertNull(AssemblyStateView.errors(deux, Arrays.copyOf(deux, HEADER + 64)));
        assertNull(AssemblyStateView.errors(deux, null));
        assertNull(AssemblyStateView.errors(new byte[3], new byte[3]));
        assertEquals(0.0, AssemblyStateView.errors(deux, deux.clone()).position());
    }

    /** Un bloc d'un corps et d'un véhicule sans roue, au format v6 d'{@code world::state} : réserves, mouillé. */
    private static byte[] blocDeVehicule(double fuel, double battery) {
        ByteBuffer b = ByteBuffer.allocate(HEADER + 64 + VEHICULE).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 6).putShort((short) 1).putShort((short) 1).putShort((short) 0).putShort((short) 0);
        b.position(HEADER + 64 + 56);
        b.putDouble(fuel).putDouble(battery);
        return b.array();
    }

    @Test
    @DisplayName("ADR-176 D5 : l'écart du mouillé force une correction au-delà de son seuil, pas en deçà")
    void ecartDuMouille() {
        byte[] sec = blocDeVehicule(0, 0);
        byte[] humide = blocDeVehicule(0, 0);
        ByteBuffer.wrap(humide).order(ByteOrder.LITTLE_ENDIAN).putDouble(HEADER + 64 + 88, 0.5);
        byte[] presque = blocDeVehicule(0, 0);
        ByteBuffer.wrap(presque).order(ByteOrder.LITTLE_ENDIAN).putDouble(HEADER + 64 + 88, 0.004);
        AssemblyStateView.Errors ecart = AssemblyStateView.errors(sec, humide);
        assertEquals(0.5, ecart.wet(), 1e-12);
        assertFalse(ecart.within(1, 1, 1, 1, 1, 0.05), "un véhicule mouillé par le serveur se corrige");
        assertTrue(AssemblyStateView.errors(sec, presque).within(1, 1, 1, 1, 1, 0.05), "un cran ne corrige pas");
    }

    @Test
    @DisplayName("ADR-176 D5 : le bloc de véhicule porte le mouillé, un f64 après les réserves")
    void mouille() {
        byte[] bloc = blocDeVehicule(0, 0);
        ByteBuffer.wrap(bloc).order(ByteOrder.LITTLE_ENDIAN).putDouble(HEADER + 64 + 88, 0.625);
        assertEquals(0.625, AssemblyStateView.vehicle(bloc).wet());
        assertEquals(0.0, AssemblyStateView.vehicle(blocDeVehicule(0, 0)).wet());
    }

    @Test
    @DisplayName("ADR-176 D3, ADR-182 : le bloc de véhicule porte ses réserves ; l'écart est relatif, avec un plancher")
    void energie() {
        AssemblyStateView.Vehicle v = AssemblyStateView.vehicle(blocDeVehicule(12.5, 0.75));
        assertEquals(12.5, v.store(0));
        assertEquals(0.75, v.store(1));
        byte[] quatrieme = blocDeVehicule(12.5, 0.75);
        ByteBuffer.wrap(quatrieme).order(ByteOrder.LITTLE_ENDIAN).putDouble(HEADER + 64 + 80, 5.0);
        assertEquals(5.0, AssemblyStateView.vehicle(quatrieme).store(3));
        assertEquals(1.0, AssemblyStateView.errors(blocDeVehicule(12.5, 0.75), quatrieme).energy(), 1e-12,
                "chaque réserve compte à l'écart");
        assertEquals(0.0, AssemblyStateView.errors(blocDeVehicule(12.5, 0.75), blocDeVehicule(12.5, 0.75)).energy());
        // Un plein fait par le serveur : 0 contre 40 litres, l'écart est entier ; le seuil de la prédiction le voit.
        AssemblyStateView.Errors plein = AssemblyStateView.errors(blocDeVehicule(0, 1), blocDeVehicule(40, 1));
        assertEquals(1.0, plein.energy(), 1e-12);
        assertFalse(plein.within(1, 1, 1, 0.01));
        assertTrue(plein.within(1, 1, 1, 1.0));
        // Une dérive d'un ulp ne se corrige pas, et deux réservoirs vides se valent.
        assertTrue(AssemblyStateView.errors(blocDeVehicule(12.5, 1), blocDeVehicule(12.5 + 1e-9, 1))
                .within(1, 1, 1, 0.01));
        assertEquals(0.0, AssemblyStateView.errors(blocDeVehicule(0, 0), blocDeVehicule(1e-12, 0)).energy(), 1e-8,
                "sous le plancher, le bruit ne compte pas");
    }

    /** Un bloc d'un corps et d'un véhicule à une roue, au format v6 d'{@code world::state} : l'usure de la roue. */
    private static byte[] blocAUneRoue(double usure) {
        ByteBuffer b = ByteBuffer.allocate(HEADER + 64 + VEHICULE + 40).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 6).putShort((short) 1).putShort((short) 1).putShort((short) 0).putShort((short) 1);
        b.position(HEADER + 64 + VEHICULE + 32);
        b.putDouble(usure);
        return b.array();
    }

    @Test
    @DisplayName("ADR-176 D4 : le bloc porte l'usure de chaque pneu ; l'écart est le plus grand écart absolu")
    void usure() {
        AssemblyStateView.Vehicle v = AssemblyStateView.vehicle(blocAUneRoue(0.375));
        assertEquals(1, v.wheels().size());
        assertEquals(0.375, v.wheels().get(0).wear());
        AssemblyStateView.Errors e = AssemblyStateView.errors(blocAUneRoue(0.1), blocAUneRoue(0.4));
        assertEquals(0.3, e.wear(), 1e-12);
        assertFalse(e.within(1, 1, 1, 1, 0.01), "une usure posée par le serveur force une correction");
        assertTrue(e.within(1, 1, 1, 1, 0.5));
        assertTrue(AssemblyStateView.errors(blocAUneRoue(0.1), blocAUneRoue(0.1 + 0.003)).within(1, 1, 1, 1, 0.01),
                "un cran d'écart ne corrige pas");
    }
    /** Les octets d'un joint, comme le natif les écrit : 24 depuis les moteurs de joints (ADR-216 D3). */
    private static final int JOINT = NativeStateLayout.bytes("JOINT_BYTES");

    /** Un bloc d'un corps, d'un joint, de deux couplages et d'un véhicule à une roue (ADR-201 D1). */
    private static byte[] blocCouple(double usure) {
        ByteBuffer b = ByteBuffer.allocate(HEADER + 64 + JOINT + 2 * 8 + VEHICULE + 40).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 7).putShort((short) 1).putShort((short) 1).putShort((short) 1).putShort((short) 1)
                .putShort((short) 2);
        b.putFloat(HEADER + 64 + JOINT, 0.25f).putFloat(HEADER + 64 + JOINT + 8, -0.5f);
        int vehicule = HEADER + 64 + JOINT + 16;
        b.putDouble(vehicule + 56, 30.0).putDouble(vehicule + 88, 0.25);
        b.putDouble(vehicule + VEHICULE + 32, usure);
        return b.array();
    }

    @Test
    @DisplayName("ADR-201 D1 : le véhicule se lit après les couplages du bloc v7")
    void vehiculeApresLesCouplages() {
        AssemblyStateView.Vehicle v = AssemblyStateView.vehicle(blocCouple(0.375));
        assertEquals(30.0, v.store(0));
        assertEquals(0.25, v.wet());
        assertEquals(1, v.wheels().size());
        assertEquals(0.375, v.wheels().get(0).wear());
        assertEquals(0.25, AssemblyStateView.errors(blocCouple(0.125), blocCouple(0.375)).wear(), 1e-12);
    }

    private static final int WALKER = NativeStateLayout.bytes("WALKER_BYTES");
    private static final int LEG = NativeStateLayout.bytes("LEG_BYTES");

    /**
     * Un bloc de marcheur à deux pattes, un joint et deux roues avant lui : un corps, un joint, un véhicule, deux roues, une
     * chenille, le marcheur, ses pattes. La phase, le rang de l'allure, l'avance commandée et le pied de chaque patte
     * s'écrivent aux places que le natif donne.
     */
    private static byte[] blocDeMarcheur(float phase, float avance, float piedZ) {
        int roues = 2;
        int pattes = 2;
        int taille = HEADER + 64 + JOINT + VEHICULE + roues * 40 + 8 + WALKER + pattes * LEG;
        ByteBuffer b = ByteBuffer.allocate(taille).order(ByteOrder.LITTLE_ENDIAN);
        // version, drapeaux (véhicule + marcheur), corps, joints, roues, couplages, propulseurs, chenilles, bogies, pattes
        b.putShort((short) 15).putShort((short) 3).putShort((short) 1).putShort((short) 1).putShort((short) roues)
                .putShort((short) 0).putShort((short) 0).putShort((short) 1).putShort((short) 0).putShort((short) pattes);
        int marcheur = HEADER + 64 + JOINT + VEHICULE + roues * 40 + 8;
        b.put(marcheur, (byte) 1).put(marcheur + 1, (byte) 0).put(marcheur + 2, (byte) 0);
        b.putFloat(marcheur + 4, phase).putFloat(marcheur + 28, 0.5f).putFloat(marcheur + 36, 0.02f);
        b.putFloat(marcheur + 44, avance).putFloat(marcheur + 48, Float.NaN);
        for (int i = 0; i < pattes; i++) {
            int l = marcheur + WALKER + i * LEG;
            b.put(l, (byte) (i == 0 ? 3 : 0));
            b.putFloat(l + 4, 0.25f * i).putFloat(l + 8, -0.75f).putFloat(l + 12, piedZ);
            b.putFloat(l + 16, 0.25f * i).putFloat(l + 20, -0.75f).putFloat(l + 24, piedZ - 0.1f);
        }
        return b.array();
    }

    @Test
    @DisplayName("ADR-219 D8 : le marcheur se lit après le joint, les roues et la chenille du bloc")
    void marcheur() {
        AssemblyStateView.Walker m = AssemblyStateView.walker(blocDeMarcheur(0.375f, 0.5f, -0.25f));
        assertEquals(1, m.gait());
        assertFalse(m.resting());
        assertFalse(m.fallen());
        assertEquals(0.375f, m.phase());
        assertEquals(0.5f, m.forward());
        assertTrue(Float.isNaN(m.turn()), "un virage absent s'écrit NaN : celui du conducteur");
        assertEquals(0.5f, m.heightCommand());
        assertEquals(0.02f, m.bodyHeight());
        assertEquals(2, m.legs().size());
        assertTrue(m.legs().get(0).stance() && m.legs().get(0).onGround(), "étape 3 : en appui et au sol");
        assertFalse(m.legs().get(1).stance());
        assertEquals(-0.25f, m.legs().get(1).foot()[2]);
        assertEquals(-0.35f, m.legs().get(1).target()[2], 1e-6);
        assertNull(AssemblyStateView.walker(blocCouple(0.1)), "sans drapeau de marcheur : aucun");
        assertNull(AssemblyStateView.walker(Arrays.copyOf(blocDeMarcheur(0f, 0f, 0f), HEADER + 70)), "tronqué : aucun");
    }

    /**
     * Le bloc du marcheur, ses pattes suivies d'une surface à incidence, d'une enveloppe, de deux températures puis de
     * l'escamotage de ses deux roues, aux places que le natif donne.
     */
    private static byte[] blocEscamotable(float gauche, float droite) {
        byte[] marcheur = blocDeMarcheur(0f, 0f, 0f);
        ByteBuffer b = ByteBuffer.wrap(Arrays.copyOf(marcheur, marcheur.length + 4 * 8 + 2 * RETRACTION))
                .order(ByteOrder.LITTLE_ENDIAN);
        b.putShort(20, (short) 1).putShort(22, (short) 1).putShort(26, (short) 2).putShort(30, (short) 2);
        int at = marcheur.length + 4 * 8;
        b.putFloat(at, gauche).putFloat(at + 4, 1f).putFloat(at + RETRACTION, droite).putFloat(at + RETRACTION + 4, 0f);
        return b.array();
    }

    private static final int RETRACTION = NativeStateLayout.bytes("RETRACTION_BYTES");

    @Test
    @DisplayName("CAP-100 : l'escamotage de chaque roue se lit après tout ce que le véhicule porte, au pas du rapport")
    void escamotage() {
        AssemblyStateView.Vehicle v = AssemblyStateView.vehicle(blocEscamotable(0.5f, 1f));
        assertEquals(32768 / 65535f, v.wheels().get(0).retraction());
        assertEquals(1f, v.wheels().get(1).retraction());
        assertEquals(0f, AssemblyStateView.vehicle(blocDeMarcheur(0f, 0f, 0f)).wheels().get(0).retraction(),
                "un bloc sans escamotage dit les roues sorties");
        byte[] court = blocEscamotable(0.5f, 1f);
        assertNull(AssemblyStateView.vehicle(Arrays.copyOf(court, court.length - 1)), "tronqué : aucun");
        // En vol, deux roues qui n'en sont pas au même point n'écartent ni la pose ni la vitesse : l'écart se dit quand même.
        AssemblyStateView.Errors e = AssemblyStateView.errors(blocEscamotable(0.5f, 1f), blocEscamotable(0.55f, 1f));
        assertEquals(0.05, e.retraction(), 1e-4);
        assertFalse(e.within(1, 1, 1, 1, 1, 1));
        assertTrue(AssemblyStateView.errors(blocEscamotable(0.5f, 1f), blocEscamotable(0.505f, 1f))
                .within(1, 1, 1, 1, 1, 1));
    }
}
