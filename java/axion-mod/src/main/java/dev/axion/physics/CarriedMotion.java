package dev.axion.physics;

import dev.axion.entity.BodyFrame;

/**
 * Où est, et à quelle vitesse va, un point posé sur un corps (ADR-178 D6, R-717) : la place et la vitesse que prend le
 * proxy d'une entité portée, au serveur comme dans le monde prédit du client. Logique pure, sans Forge.
 *
 * <p>Deux poses du corps à un tick d'intervalle donnent les deux : la position sur la plus récente, la vitesse par la
 * différence. La réponse tient en six valeurs — position puis vitesse, en m et en m/s.
 *
 * <p>La vitesse est celle du <b>point d'appui</b>, pas celle des pieds (précision d'ADR-178 du 2026-12-13, le bras qui
 * oscille) : la boîte d'une entité reste droite, et sur un corps penché elle s'appuie par son coin d'amont. Un corps qui
 * tourne fait descendre ses pieds plus vite que ce coin, de {@code ω·demi-largeur} : un proxy lancé à la vitesse des pieds
 * frappait le corps quand il s'abaissait et le quittait quand il remontait, un amortissement négatif qui, sur le bras
 * d'essai, dépassait celui de son régulateur.
 */
public final class CarriedMotion {

    /** Les ticks par seconde : deux poses se suivent d'un tick. */
    private static final double TICKS_PER_SECOND = 20.0;

    private CarriedMotion() {}

    /**
     * {@return la position du point sur la pose d'aujourd'hui, et sa vitesse depuis la pose du tick d'avant}
     *
     * @param now les poses d'aujourd'hui, à la queue leu leu ({@link BodyFrame#POSE})
     * @param before les poses du tick d'avant
     * @param body le rang du corps
     * @param local le point dans le repère du corps, trois valeurs
     */
    public static double[] between(double[] now, double[] before, int body, double[] local) {
        return between(now, before, body, local, local);
    }

    /**
     * {@return la position de la place sur la pose d'aujourd'hui, et la vitesse du point d'appui depuis la pose du tick
     * d'avant}
     *
     * @param now les poses d'aujourd'hui, à la queue leu leu ({@link BodyFrame#POSE})
     * @param before les poses du tick d'avant
     * @param body le rang du corps
     * @param place la place de l'entité (ses pieds) dans le repère du corps, trois valeurs
     * @param support le point où sa boîte s'appuie, dans le repère du corps, trois valeurs
     */
    public static double[] between(double[] now, double[] before, int body, double[] place, double[] support) {
        double[] here = BodyFrame.toWorld(now, body, place);
        double[] bearing = BodyFrame.toWorld(now, body, support);
        double[] was = BodyFrame.toWorld(before, body, support);
        return new double[] {here[0], here[1], here[2], (bearing[0] - was[0]) * TICKS_PER_SECOND,
            (bearing[1] - was[1]) * TICKS_PER_SECOND, (bearing[2] - was[2]) * TICKS_PER_SECOND};
    }

    /**
     * {@return la place d'une boîte posée sur un corps — le milieu de son dessous, descendu de {@code drop} — puis le point où
     * elle s'appuie, dans le repère du corps : six valeurs}
     *
     * @param poses les poses des corps, à la queue leu leu ({@link BodyFrame#POSE})
     * @param body le rang du corps porteur
     * @param box la boîte au monde : coin minimal, coin maximal
     * @param drop de combien elle descend pour reposer sur le corps ; négatif, de combien elle remonte
     * @param normal la normale de la face où elle s'appuie ; nulle sans appui
     */
    public static double[] placeAndBearing(double[] poses, int body, double[] box, double drop, double[] normal) {
        double[] offset = supportOffset(normal, (box[3] - box[0]) / 2.0, (box[5] - box[2]) / 2.0);
        double x = (box[0] + box[3]) / 2.0;
        double z = (box[2] + box[5]) / 2.0;
        double feet = box[1] - drop;
        double[] place = BodyFrame.toLocal(poses, body, x, feet, z);
        double[] bearing = BodyFrame.toLocal(poses, body, x + offset[0], feet, z + offset[2]);
        return new double[] {place[0], place[1], place[2], bearing[0], bearing[1], bearing[2]};
    }

    /**
     * {@return où s'appuie une boîte droite posée sur une face de cette normale, par rapport au milieu de son dessous, dans les
     * axes du monde} Sur une face qui descend vers un côté, le coin du côté qui monte, sur chaque axe horizontal ; sur une face
     * plate, ou sans normale, le milieu.
     *
     * @param normal la normale de la face, du corps vers la boîte, trois valeurs ; nulle sans appui
     * @param halfX la demi-largeur de la boîte en x
     * @param halfZ sa demi-largeur en z
     */
    public static double[] supportOffset(double[] normal, double halfX, double halfZ) {
        return new double[] {-Math.signum(normal[0]) * halfX, 0.0, -Math.signum(normal[2]) * halfZ};
    }
}
