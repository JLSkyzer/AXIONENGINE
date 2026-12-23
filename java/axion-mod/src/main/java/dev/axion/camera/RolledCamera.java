package dev.axion.camera;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * L'orientation de la caméra, rendue à la matrice de vue que Minecraft dessine (ADR-209 D2, amendement A275).
 *
 * <p>{@code GameRenderer} pose le roulis de {@code ComputeCameraAngles} sur la seule matrice de vue, et ne donne à la
 * caméra que son lacet et son tangage ({@code setAnglesInternal}, qui ne refait pas l'orientation) : l'orientation de
 * {@code Camera} — celle des noms affichés, des particules et de l'écoute — reste celle du regard du joueur, sans le
 * roulis ni le lacet et le tangage qu'une vue de véhicule a posés. Sur une vue qui tonneaule ou qui suit le véhicule d'un
 * côté, un nom ou une particule se tournerait vers un autre point que l'écran, et l'écoute entendrait à gauche ce qui est
 * à droite une fois renversée. Cette orientation est refaite des trois angles de la vue, comme le fait la matrice.
 *
 * <p>Logique pure : les objets de {@code Camera} s'y passent, et la caméra reste le seul état.
 */
public final class RolledCamera {

    private RolledCamera() {}

    /**
     * Refait l'orientation d'une caméra du lacet, du tangage et du roulis de la vue. {@code Camera.setRotation} pose
     * {@code rotation = rotationYXZ(-lacet, tangage, 0)} et ses trois axes, dont l'avant est {@code +Z}, le haut
     * {@code +Y} et la gauche {@code +X} ; la vue, elle, tourne le monde de {@code Rz(roulis)} : la caméra, de
     * {@code Rz(+roulis)} autour de son propre {@code Z}. Sans roulis, c'est ce que {@code setRotation} pose.
     *
     * @param rotation l'orientation de la caméra ({@code Camera.rotation()}), refaite en place
     * @param forwards son avant, recalculé
     * @param up son haut, recalculé
     * @param left sa gauche, recalculée
     * @param yaw le lacet de la vue, en degrés, celui de {@code Camera.getYRot()}
     * @param pitch son tangage, en degrés
     * @param roll son roulis, en degrés, positif quand la caméra penche à droite
     */
    public static void orient(Quaternionf rotation, Vector3f forwards, Vector3f up, Vector3f left, float yaw, float pitch,
            float roll) {
        rotation.rotationYXZ((float) Math.toRadians(-yaw), (float) Math.toRadians(pitch), 0f);
        if (roll != 0f) {
            rotation.rotateZ((float) Math.toRadians(roll));
        }
        forwards.set(0f, 0f, 1f).rotate(rotation);
        up.set(0f, 1f, 0f).rotate(rotation);
        left.set(1f, 0f, 0f).rotate(rotation);
    }
}
