package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.axion.bridge.NativeBridge;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

/**
 * ADR-178 D6, précision du 2026-12-13 : la place d'une entité portée est posée sur le corps qui la porte, ni au-dessus, ni
 * dedans. Le balayage natif est remplacé par des réponses écrites, une par mode ; ce qui est jugé, c'est ce que
 * {@link CarrySupports#settle} en garde, au serveur comme dans le monde prédit du client.
 */
class CarrySupportsSettleTest {

    private static final double[] DEUX_CORPS = new double[2 * NativeBridge.COLLIDE_POSE];

    private static final AABB PIEDS = new AABB(0.7, 1.02, -0.3, 1.3, 2.82, 0.3);

    private static final double PORTEE = 0.35;

    /** Rien d'enfoncé : le natif dit « aucun enfoncement ». */
    private static final double[] LIBRE = {0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0};

    /** Une réponse : touché, corps, part ou profondeur, normale y. */
    private static double[] reponse(double touche, double corps, double valeur, double ny) {
        return reponse(touche, corps, valeur, 0.0, ny, 0.0);
    }

    /** Une réponse : touché, corps, part ou profondeur, normale. */
    private static double[] reponse(double touche, double corps, double valeur, double nx, double ny, double nz) {
        return new double[] {touche, corps, valeur, nx, ny, nz, 0.0, 0.0};
    }

    /** Un balayage qui rend une réponse écrite par mode, et retient les questions. */
    private static final class Natif implements AxionEntities.Collider {
        private final int code;
        private final double[] enfoncement;
        private final double[] balayage;
        double[] questionEnfoncement;
        double[] questionBalayage;
        int count;

        Natif(int code, double[] enfoncement, double[] balayage) {
            this.code = code;
            this.enfoncement = enfoncement;
            this.balayage = balayage;
        }

        @Override
        public int collide(long definition, int mode, double[] poses, int count, double[] input, double[] out) {
            this.count = count;
            if (mode == NativeBridge.COLLIDE_PENETRATION) {
                questionEnfoncement = input.clone();
                System.arraycopy(enfoncement, 0, out, 0, enfoncement.length);
            } else {
                assertEquals(NativeBridge.COLLIDE_SWEEP, mode);
                questionBalayage = input.clone();
                System.arraycopy(balayage, 0, out, 0, balayage.length);
            }
            return code;
        }
    }

    @Test
    void uneBoiteQuiFlotteDescendJusquAuCorpsPorteur() {
        Natif bras = new Natif(NativeBridge.OK, LIBRE, reponse(1.0, 1.0, 0.0566, 1.0));
        assertEquals(0.0566 * PORTEE, CarrySupports.settle(bras, 7L, DEUX_CORPS, 1, PIEDS, PORTEE), 1e-12);
        // D'abord l'enfoncement de la boîte telle quelle, puis le balayage vers le bas de la portée, contre les deux corps.
        assertArrayEquals(new double[] {0.7, 1.02, -0.3, 1.3, 2.82, 0.3, 0.0, 0.0, 0.0}, bras.questionEnfoncement, 1e-12);
        assertArrayEquals(new double[] {0.7, 1.02, -0.3, 1.3, 2.82, 0.3, 0.0, -PORTEE, 0.0}, bras.questionBalayage, 1e-12);
        assertEquals(2, bras.count);
    }

    @Test
    void uneBoiteEnfonceeDansLeCorpsPorteurEnSortVersLeHaut() {
        // Le coin amont d'une boîte droite sur un corps qui penche (normale à 0,8 de la verticale) : 0,02 de profondeur.
        Natif bras = new Natif(NativeBridge.OK, reponse(1.0, 1.0, 0.02, 0.8), reponse(1.0, 1.0, 0.5, 1.0));
        assertEquals(-0.02 / 0.8, CarrySupports.settle(bras, 7L, DEUX_CORPS, 1, PIEDS, PORTEE), 1e-12);
        assertNull(bras.questionBalayage, "enfoncée, elle ne se balaie pas");
        // Bornée à la portée.
        Natif profond = new Natif(NativeBridge.OK, reponse(1.0, 1.0, 0.5, 1.0), LIBRE);
        assertEquals(-PORTEE, CarrySupports.settle(profond, 7L, DEUX_CORPS, 1, PIEDS, PORTEE), 1e-12);
    }

    @Test
    void enfonceeDansAutreChoseQueSonSupportElleResteOuElleEst() {
        assertEquals(0.0, CarrySupports.settle(new Natif(NativeBridge.OK, reponse(1.0, 0.0, 0.02, 1.0),
                reponse(1.0, 1.0, 0.5, 1.0)), 7L, DEUX_CORPS, 1, PIEDS, PORTEE));
        // Contre une paroi du corps porteur : rien à monter.
        assertEquals(0.0, CarrySupports.settle(new Natif(NativeBridge.OK, reponse(1.0, 1.0, 0.02, 0.5),
                reponse(1.0, 1.0, 0.5, 1.0)), 7L, DEUX_CORPS, 1, PIEDS, PORTEE));
    }

    @Test
    void uneBoiteDejaPoseeNeBougePas() {
        assertEquals(0.0, CarrySupports.settle(new Natif(NativeBridge.OK, LIBRE, reponse(1.0, 1.0, 0.0, 1.0)), 7L,
                DEUX_CORPS, 1, PIEDS, PORTEE));
    }

    @Test
    void unAutreCorpsUnMurOuRienNeLaFontPasDescendre() {
        // Le premier contact est le corps racine : la boîte n'est pas au-dessus de son support.
        assertEquals(0.0, CarrySupports.settle(new Natif(NativeBridge.OK, LIBRE, reponse(1.0, 0.0, 0.5, 1.0)), 7L,
                DEUX_CORPS, 1, PIEDS, PORTEE));
        // Une face trop raide pour s'y tenir.
        assertEquals(0.0, CarrySupports.settle(new Natif(NativeBridge.OK, LIBRE, reponse(1.0, 1.0, 0.5, 0.5)), 7L,
                DEUX_CORPS, 1, PIEDS, PORTEE));
        // Aucun contact dans la portée.
        assertEquals(0.0, CarrySupports.settle(new Natif(NativeBridge.OK, LIBRE, reponse(0.0, 1.0, 0.5, 1.0)), 7L,
                DEUX_CORPS, 1, PIEDS, PORTEE));
        // La definition n'est pas compilée de ce côté.
        assertEquals(0.0, CarrySupports.settle(new Natif(-1, reponse(1.0, 1.0, 0.02, 1.0), reponse(1.0, 1.0, 0.5, 1.0)),
                7L, DEUX_CORPS, 1, PIEDS, PORTEE));
    }

    @Test
    void sansPosesNiDefinitionRienNeSeDemande() {
        Natif jamais = new Natif(NativeBridge.OK, reponse(1.0, 1.0, 0.02, 1.0), reponse(1.0, 1.0, 0.5, 1.0));
        assertEquals(0.0, CarrySupports.settle(jamais, 0L, DEUX_CORPS, 1, PIEDS, PORTEE));
        assertEquals(0.0, CarrySupports.settle(jamais, 7L, null, 1, PIEDS, PORTEE));
        assertNull(jamais.questionEnfoncement, "le natif n'est pas appelé");
    }

    @Test
    void laNormaleDuCorpsPorteurEstRendueAvecLaPose() {
        // Posée par le balayage : la normale de la face où la boîte s'appuie (2026-12-13, le point d'appui).
        double[] normale = {9.0, 9.0, 9.0};
        Natif penche = new Natif(NativeBridge.OK, LIBRE, reponse(1.0, 1.0, 0.0, 0.2, 0.98, -0.01));
        assertEquals(0.0, CarrySupports.settle(penche, 7L, DEUX_CORPS, 1, PIEDS, PORTEE, normale));
        assertArrayEquals(new double[] {0.2, 0.98, -0.01}, normale, 1e-12);
        // Sortie d'un enfoncement : la normale de l'enfoncement.
        Natif enfonce = new Natif(NativeBridge.OK, reponse(1.0, 1.0, 0.02, -0.6, 0.8, 0.0), LIBRE);
        assertEquals(-0.02 / 0.8, CarrySupports.settle(enfonce, 7L, DEUX_CORPS, 1, PIEDS, PORTEE, normale), 1e-12);
        assertArrayEquals(new double[] {-0.6, 0.8, 0.0}, normale, 1e-12);
    }

    @Test
    void sansAppuiSurLeCorpsPorteurLaNormaleEstNulle() {
        double[] normale = {9.0, 9.0, 9.0};
        // Un autre corps, une face trop raide, rien dans la portée, pas de definition : aucun appui, aucune normale.
        CarrySupports.settle(new Natif(NativeBridge.OK, LIBRE, reponse(1.0, 0.0, 0.5, 0.2, 0.98, 0.0)), 7L,
                DEUX_CORPS, 1, PIEDS, PORTEE, normale);
        assertArrayEquals(new double[] {0.0, 0.0, 0.0}, normale);
        normale[0] = 9.0;
        CarrySupports.settle(new Natif(NativeBridge.OK, LIBRE, reponse(1.0, 1.0, 0.5, 0.86, 0.5, 0.0)), 7L,
                DEUX_CORPS, 1, PIEDS, PORTEE, normale);
        assertArrayEquals(new double[] {0.0, 0.0, 0.0}, normale);
        normale[0] = 9.0;
        CarrySupports.settle(new Natif(NativeBridge.OK, LIBRE, reponse(0.0, 1.0, 0.5, 0.2, 0.98, 0.0)), 7L,
                DEUX_CORPS, 1, PIEDS, PORTEE, normale);
        assertArrayEquals(new double[] {0.0, 0.0, 0.0}, normale);
        normale[0] = 9.0;
        CarrySupports.settle(new Natif(NativeBridge.OK, reponse(1.0, 0.0, 0.02, 0.2, 0.98, 0.0),
                reponse(1.0, 1.0, 0.5, 0.2, 0.98, 0.0)), 7L, DEUX_CORPS, 1, PIEDS, PORTEE, normale);
        assertArrayEquals(new double[] {0.0, 0.0, 0.0}, normale, "enfoncée dans un autre corps");
        normale[0] = 9.0;
        CarrySupports.settle(new Natif(NativeBridge.OK, LIBRE, LIBRE), 0L, DEUX_CORPS, 1, PIEDS, PORTEE, normale);
        assertArrayEquals(new double[] {0.0, 0.0, 0.0}, normale);
    }
}
