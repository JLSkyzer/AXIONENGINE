package dev.axion.forge.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-177 D1 : la mise à l'échelle d'un occupant se fait autour du point de son siège, et se défait exactement ; ADR-209
 * D3 : son inclinaison aussi, et son nom reste droit.
 */
class OccupantRenderTest {

    private static Vector3f image(PoseStack stack, float x, float y, float z) {
        return stack.last().pose().transformPosition(new Vector3f(x, y, z));
    }

    @Test
    @DisplayName("le point du siège ne bouge pas, un point au-dessus s'éloigne de lui de l'échelle")
    void lePointDuSiegeResteEnPlace() {
        PoseStack stack = new PoseStack();
        double siege = 0.35; // le décalage de monture d'un joueur, 0,35 sous le siège
        OccupantRender.about(stack, siege, 0.5f);

        Vector3f point = image(stack, 0f, (float) siege, 0f);
        assertEquals(0f, point.x, 1e-6f);
        assertEquals(siege, point.y, 1e-6f, "le point du siège reste où il est");

        Vector3f tete = image(stack, 0f, (float) siege + 1.27f, 0f);
        assertEquals(siege + 1.27 * 0.5, tete.y, 1e-6f, "1,27 m au-dessus du siège devient 0,635 m");
        Vector3f pieds = image(stack, 0f, 0f, 0f);
        assertEquals(siege * 0.5, pieds.y, 1e-6f, "les pieds se rapprochent du siège avec le reste du corps");
    }

    @Test
    @DisplayName("l'échelle inverse défait la première : la matrice revient à elle-même")
    void l_echelleInverseLaDefait() {
        PoseStack stack = new PoseStack();
        stack.translate(3.0, 64.0, -7.0);
        Vector3f avant = image(stack, 0.2f, 1.1f, -0.4f);
        OccupantRender.about(stack, 0.35, 0.67f);
        OccupantRender.about(stack, 0.35, 1f / 0.67f);
        Vector3f apres = image(stack, 0.2f, 1.1f, -0.4f);
        assertEquals(avant.x, apres.x, 1e-5f);
        assertEquals(avant.y, apres.y, 1e-5f);
        assertEquals(avant.z, apres.z, 1e-5f);
    }

    @Test
    @DisplayName("debout, les pieds sont au siège : l'échelle les laisse en place")
    void deboutLesPiedsRestent() {
        PoseStack stack = new PoseStack();
        OccupantRender.about(stack, 0.0, 2f);
        assertEquals(0f, image(stack, 0f, 0f, 0f).y, 1e-6f);
        assertEquals(3.6f, image(stack, 0f, 1.8f, 0f).y, 1e-6f, "un joueur de 1,8 m en fait 3,6");
    }

    @Test
    @DisplayName("ADR-209 D3, T-458 : l'inclinaison tourne le dessin autour du point du siège")
    void lInclinaisonTourneAutourDuSiege() {
        PoseStack stack = new PoseStack();
        double siege = 0.35;
        // 90° de roulis autour de +Z : le haut part vers −X.
        OccupantRender.turn(stack, siege, new Quaternionf().rotationZ((float) (Math.PI / 2)));
        Vector3f point = image(stack, 0f, (float) siege, 0f);
        assertEquals(0f, point.x, 1e-6f);
        assertEquals(siege, point.y, 1e-6f, "le point du siège reste où il est");
        Vector3f tete = image(stack, 0f, (float) siege + 1f, 0f);
        assertEquals(-1f, tete.x, 1e-6f, "un mètre au-dessus du siège passe à côté de lui");
        assertEquals(siege, tete.y, 1e-6f);
    }

    @Test
    @DisplayName("ADR-209 D3, T-458 : le nom reste droit au-dessus de la tête penchée, et Post rend la matrice d'avant")
    void leNomResteDroit() {
        PoseStack stack = new PoseStack();
        stack.translate(3.0, 64.0, -7.0);
        Matrix4f avant = new Matrix4f(stack.last().pose());
        double siege = 0.35;
        float echelle = 0.67f;
        Quaternionf penche = new Quaternionf().rotationZ((float) Math.toRadians(25)).rotateX((float) Math.toRadians(40));
        // Pre : l'échelle, puis l'inclinaison.
        OccupantRender.about(stack, siege, echelle);
        OccupantRender.turn(stack, siege, penche);
        Vector3f sommetPenche = image(stack, 0f, 2.3f, 0f);
        // Le nom, à 2,3 au-dessus des pieds : à la même place, mais droit.
        Vector3f decale = OccupantRender.straighten(stack, siege, penche, 2.3);
        Vector3f sommetDuNom = image(stack, 0f, 2.3f, 0f);
        assertEquals(sommetPenche.x, sommetDuNom.x, 1e-5f);
        assertEquals(sommetPenche.y, sommetDuNom.y, 1e-5f);
        assertEquals(sommetPenche.z, sommetDuNom.z, 1e-5f);
        Vector3f haut = stack.last().pose().transformDirection(new Vector3f(0f, 1f, 0f));
        assertEquals(0f, haut.x, 1e-6f, "le nom est droit");
        assertEquals(echelle, haut.y, 1e-6f, "et à l'échelle");
        assertEquals(0f, haut.z, 1e-6f, "le nom est droit");
        // Post : le déplacement, puis l'échelle.
        stack.translate(-decale.x, -decale.y, -decale.z);
        OccupantRender.about(stack, siege, 1f / echelle);
        assertTrue(avant.equals(stack.last().pose(), 1e-5f), "la matrice revient à elle-même");
    }

    @Test
    @DisplayName("ADR-209 D3, T-458 : sans nom dessiné, Post défait l'inclinaison et l'échelle")
    void sansNomPostDefaitTout() {
        PoseStack stack = new PoseStack();
        stack.translate(-12.0, 70.0, 5.0);
        Matrix4f avant = new Matrix4f(stack.last().pose());
        Quaternionf penche = new Quaternionf().rotationX((float) Math.toRadians(170));
        OccupantRender.about(stack, 0.35, 1.5f);
        OccupantRender.turn(stack, 0.35, penche);
        OccupantRender.turn(stack, 0.35, new Quaternionf(penche).conjugate());
        OccupantRender.about(stack, 0.35, 1f / 1.5f);
        assertTrue(avant.equals(stack.last().pose(), 1e-5f), "la matrice revient à elle-même");
    }

    @Test
    @DisplayName("ADR-209 D4, T-459 : le buste penche vers l'avant du corps, quel que soit son lacet, après le siège")
    void leBustePencheVersLAvant() {
        assertEquals(null, OccupantRender.turned(null, 0f, 37f), "sans buste ni siège penché, rien");
        for (float lacet : new float[] {0f, 90f, -135f, 200f}) {
            Quaternionf buste = OccupantRender.turned(null, 30f, lacet);
            // Minecraft pose ensuite le lacet du corps : Ry(180° − lacet).
            Quaternionf dessin = new Quaternionf(buste).rotateY((float) Math.toRadians(180 - lacet));
            Vector3f haut = dessin.transform(new Vector3f(0f, 1f, 0f));
            double l = Math.toRadians(lacet);
            Vector3f avant = new Vector3f((float) -Math.sin(l), 0f, (float) Math.cos(l));
            assertEquals(Math.sin(Math.toRadians(30)), haut.dot(avant), 1e-5, "le haut penche vers l'avant, " + lacet);
            assertEquals(Math.cos(Math.toRadians(30)), haut.y, 1e-5, "de 30°, " + lacet);
        }
        Quaternionf siege = new Quaternionf().rotationZ(0.4f);
        Quaternionf ensemble = OccupantRender.turned(siege, 30f, 0f);
        Quaternionf attendu = new Quaternionf(siege).mul(OccupantRender.turned(null, 30f, 0f));
        assertTrue(Math.abs(ensemble.dot(attendu)) > 1 - 1e-6, "le buste penche dans le siège penché");
    }
}
