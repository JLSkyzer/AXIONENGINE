package dev.axion.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-209 D2, amendement A275 : l'orientation de la caméra de Minecraft prend le roulis que la matrice de vue pose. */
class RolledCameraTest {

    /** La matrice de vue de {@code GameRenderer.renderLevel} : le roulis, puis le tangage, puis le lacet plus 180°. */
    private static Matrix4f vue(float lacet, float tangage, float roulis) {
        return new Matrix4f().rotateZ((float) Math.toRadians(roulis)).rotateX((float) Math.toRadians(tangage))
                .rotateY((float) Math.toRadians(lacet + 180f));
    }

    private static void proche(Vector3f voulu, Vector3f obtenu, String quoi) {
        assertEquals(0.0, voulu.distance(obtenu), 1e-4, quoi + " : " + obtenu + " au lieu de " + voulu);
    }

    @Test
    @DisplayName("ADR-209 A275, T-1102 : après le roulis, l'orientation de la caméra est celle de la matrice de vue — le haut"
            + " de l'écran, la droite de l'écran et l'avant, dans le monde — au-delà de la verticale et sur le dos")
    void l_orientationSuitLaMatriceDeVue() {
        for (float lacet : new float[] {0f, 40f, -135f, 200f}) {
            for (float tangage : new float[] {0f, 30f, -60f, 89f, -89f}) {
                for (float roulis : new float[] {0f, 20f, -75f, 90f, 135f, 180f, -170f}) {
                    // Ce que Camera garde d'avant la vue : le regard du joueur, un tout autre lacet et tangage, sans roulis.
                    Quaternionf rotation = new Quaternionf().rotationYXZ((float) Math.toRadians(-lacet + 70f),
                            (float) Math.toRadians(-tangage / 2f + 15f), 0f);
                    Vector3f avant = new Vector3f(0f, 0f, 1f).rotate(rotation);
                    Vector3f haut = new Vector3f(0f, 1f, 0f).rotate(rotation);
                    Vector3f gauche = new Vector3f(1f, 0f, 0f).rotate(rotation);
                    RolledCamera.orient(rotation, avant, haut, gauche, lacet, tangage, roulis);
                    // Le monde vu depuis l'écran : la matrice inverse envoie l'écran dans le monde.
                    Matrix4f monde = new Matrix4f(vue(lacet, tangage, roulis)).invert();
                    String cas = "lacet " + lacet + ", tangage " + tangage + ", roulis " + roulis;
                    proche(monde.transformDirection(new Vector3f(0f, 0f, -1f)), avant, cas + " : l'avant");
                    proche(monde.transformDirection(new Vector3f(0f, 1f, 0f)), haut, cas + " : le haut de l'écran");
                    proche(monde.transformDirection(new Vector3f(-1f, 0f, 0f)), gauche, cas + " : la gauche de l'écran");
                    // Les trois axes restent ceux de l'orientation : un nom ou une particule la lit comme eux.
                    proche(new Vector3f(0f, 1f, 0f).rotate(rotation), haut, cas + " : le haut, par l'orientation");
                    proche(new Vector3f(1f, 0f, 0f).rotate(rotation), gauche, cas + " : la gauche, par l'orientation");
                }
            }
        }
    }

    @Test
    @DisplayName("ADR-209 A275, T-1102 : sans roulis, c'est l'orientation que Camera.setRotation pose du lacet et du tangage")
    void sansRoulisC_estCeQueMinecraftPose() {
        Quaternionf rotation = new Quaternionf().rotationYXZ(1.1f, 0.4f, 0f);
        Quaternionf voulue = new Quaternionf().rotationYXZ((float) Math.toRadians(-25.0), (float) Math.toRadians(-40.0), 0f);
        RolledCamera.orient(rotation, new Vector3f(), new Vector3f(), new Vector3f(), 25f, -40f, 0f);
        assertEquals(0.0, 1.0 - Math.abs(voulue.dot(rotation)), 1e-6);
    }
}
