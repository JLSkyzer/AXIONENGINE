package dev.axion.forge.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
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

    // ----------------------------------------------------------------------------------------------------------------
    // Le pilote dessiné, de bout en bout : Pre, puis ce que LivingEntityRenderer et PlayerRenderer posent, puis le modèle
    // ----------------------------------------------------------------------------------------------------------------

    /** Le point du siège au-dessus des pieds d'un joueur : l'opposé de son décalage de monture. */
    private static final float ANCRE = 0.35f;

    /** Un siège droit tourné de son lacet de Minecraft : son avant (−Z) regarde (−sin lacet, 0, cos lacet). */
    private static float[] siege(float lacet) {
        return new float[] {0f, (float) Math.sin(Math.toRadians(180 - lacet) / 2), 0f,
            (float) Math.cos(Math.toRadians(180 - lacet) / 2)};
    }

    private static PlayerModel<LivingEntity> joueur() {
        return new PlayerModel<>(LayerDefinition.create(PlayerModel.createMesh(CubeDeformation.NONE, false), 64, 64)
                .bakeRoot(), false);
    }

    /** La pile du dessin, jusqu'au modèle : ce que {@code Pre} pose, puis le rendu de Minecraft pour un joueur. */
    private static PoseStack pile(float[] siege, float buste, float corps) {
        PoseStack stack = new PoseStack();
        Quaternionf pose = OccupantRender.drawing(siege, buste, corps, true);
        if (pose != null) {
            OccupantRender.turn(stack, ANCRE, pose);
        }
        stack.mulPose(new Quaternionf().rotationY((float) Math.toRadians(180 - corps)));
        stack.scale(-1f, -1f, 1f);
        stack.scale(0.9375f, 0.9375f, 0.9375f);
        stack.translate(0f, -1.501f, 0f);
        return stack;
    }

    /** {@return où le point {@code (x, y, z)} d'une partie, en pixels du modèle, se dessine} */
    private static Vector3f dessine(PoseStack stack, ModelPart partie, float x, float y, float z) {
        stack.pushPose();
        partie.translateAndRotate(stack);
        Vector3f point = image(stack, x / 16f, y / 16f, z / 16f);
        stack.popPose();
        return point;
    }

    @Test
    @DisplayName("ADR-209 D4, T-466 : le pilote enfourche la selle — jambes symétriques, de part et d'autre, pieds sous les"
            + " hanches et devant, quel que soit le lacet de son corps et son buste")
    void lePiloteEnfourcheLaSelle() {
        for (float lacet : new float[] {0f, 90f, -135f}) {
            float[] siege = siege(lacet);
            Vector3f avant = new Vector3f((float) -Math.sin(Math.toRadians(lacet)), 0f,
                    (float) Math.cos(Math.toRadians(lacet)));
            // La droite d'un corps tourné vers l'avant, le haut en +Y.
            Vector3f droite = new Vector3f(avant).cross(0f, 1f, 0f);
            // L'écart du corps au siège : le joueur monte en regardant le flanc, ou plus loin (le film du 2026-12-17 : 165°).
            for (float ecart : new float[] {0f, 75f, 165f, -100f}) {
                for (float buste : new float[] {0f, 30f, -30f}) {
                    String cas = "siège " + lacet + "°, corps à " + ecart + "°, buste " + buste + "°";
                    PlayerModel<LivingEntity> modele = joueur();
                    OccupantRender.posture(modele, true, buste, ecart);
                    PoseStack stack = pile(siege, buste, lacet + ecart);
                    Vector3f hancheD = dessine(stack, modele.rightLeg, 0f, 0f, 0f);
                    Vector3f hancheG = dessine(stack, modele.leftLeg, 0f, 0f, 0f);
                    Vector3f piedD = dessine(stack, modele.rightLeg, 0f, 12f, 0f);
                    Vector3f piedG = dessine(stack, modele.leftLeg, 0f, 12f, 0f);
                    Vector3f milieu = new Vector3f(0f, ANCRE, 0f);
                    float coteD = new Vector3f(piedD).sub(milieu).dot(droite);
                    float coteG = new Vector3f(piedG).sub(milieu).dot(droite);
                    assertTrue(coteD > 0.15f, cas + " : le pied droit à droite de la selle, " + coteD);
                    assertTrue(coteG < -0.15f, cas + " : le pied gauche à gauche de la selle, " + coteG);
                    assertEquals(coteD, -coteG, 1e-4f, cas + " : symétriques de côté");
                    assertEquals(piedD.dot(avant), piedG.dot(avant), 1e-4f, cas + " : symétriques en avant");
                    assertEquals(piedD.y, piedG.y, 1e-4f, cas + " : symétriques en hauteur");
                    for (Vector3f[] jambe : new Vector3f[][] {{hancheD, piedD}, {hancheG, piedG}}) {
                        Vector3f cuisse = new Vector3f(jambe[1]).sub(jambe[0]);
                        assertTrue(cuisse.y < -0.1f, cas + " : le pied sous la hanche, " + cuisse.y);
                        assertTrue(cuisse.dot(avant) > 0.3f, cas + " : le pied devant la hanche, " + cuisse.dot(avant));
                    }
                }
            }
        }
    }

    @Test
    @DisplayName("ADR-209 D4, T-466 : les mains du pilote vont devant lui, vers le guidon, symétriques")
    void lesMainsAuGuidon() {
        float[] siege = siege(30f);
        Vector3f avant = new Vector3f((float) -Math.sin(Math.toRadians(30)), 0f, (float) Math.cos(Math.toRadians(30)));
        for (float ecart : new float[] {0f, 120f}) {
            PlayerModel<LivingEntity> modele = joueur();
            OccupantRender.posture(modele, true, 0f, ecart);
            PoseStack stack = pile(siege, 0f, 30f + ecart);
            Vector3f epauleD = dessine(stack, modele.rightArm, 0f, 0f, 0f);
            Vector3f mainD = dessine(stack, modele.rightArm, -1f, 10f, 0f);
            Vector3f mainG = dessine(stack, modele.leftArm, 1f, 10f, 0f);
            assertTrue(new Vector3f(mainD).sub(epauleD).dot(avant) > 0.4f, "écart " + ecart + " : la main devant");
            assertEquals(mainD.dot(avant), mainG.dot(avant), 1e-4f, "écart " + ecart + " : symétriques");
        }
    }

    @Test
    @DisplayName("ADR-209 tranche 5, T-458 : debout, le corps garde son écart au siège ; assis, il regarde son avant")
    void deboutLeCorpsGardeSonEcart() {
        float[] siege = siege(20f);
        for (float corps : new float[] {20f, 110f, -150f}) {
            Quaternionf debout = OccupantRender.drawing(siege, 0f, corps, false);
            assertEquals(null, debout, "debout sur un siège droit, rien n'est posé : corps à " + corps);
            Quaternionf assis = OccupantRender.drawing(siege, 0f, corps, true);
            Quaternionf dessin = (assis == null ? new Quaternionf() : new Quaternionf(assis))
                    .rotateY((float) Math.toRadians(180 - corps));
            Vector3f avant = dessin.transform(new Vector3f(0f, 0f, -1f));
            assertEquals(-Math.sin(Math.toRadians(20)), avant.x, 1e-5, "assis, corps à " + corps);
            assertEquals(Math.cos(Math.toRadians(20)), avant.z, 1e-5, "assis, corps à " + corps);
        }
    }

    @Test
    @DisplayName("ADR-209 D4, T-466 : la tête regarde où le joueur regarde, bornée à 85° du siège, quel que soit son corps")
    void laTeteRegardeOuLeJoueurRegarde() {
        float lacet = -40f;
        for (boolean pilote : new boolean[] {true, false}) {
            for (float ecart : new float[] {0f, 60f, 165f, -110f}) {
                for (float regard : new float[] {0f, 50f, -80f, 120f}) {
                    PlayerModel<LivingEntity> modele = joueur();
                    // Minecraft : la tête tournée de l'écart du regard au corps.
                    float corps = lacet + ecart;
                    modele.head.yRot = (float) Math.toRadians(lacet + regard - corps);
                    modele.hat.copyFrom(modele.head);
                    OccupantRender.posture(modele, pilote, 0f, ecart);
                    PoseStack stack = pile(siege(lacet), 0f, corps);
                    Vector3f nuque = dessine(stack, modele.head, 0f, -4f, 0f);
                    Vector3f nez = dessine(stack, modele.head, 0f, -4f, -4f);
                    Vector3f vise = nez.sub(nuque);
                    float attendu = lacet + Math.max(-85f, Math.min(85f, regard));
                    float vu = (float) Math.toDegrees(Math.atan2(-vise.x, vise.z));
                    String cas = (pilote ? "pilote" : "assis") + ", corps à " + ecart + "°, regard " + regard + "°";
                    assertEquals(0f, Mth.wrapDegrees(vu - attendu), 1e-2f, cas);
                    assertEquals(modele.head.yRot, modele.hat.yRot, 0f, cas + " : le chapeau suit la tête");
                }
            }
        }
    }
}
