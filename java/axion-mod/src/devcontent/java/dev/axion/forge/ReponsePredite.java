package dev.axion.forge;

/**
 * T-415, « prédiction : réponse immédiate du véhicule piloté » : ce qui dit, à l'essai à deux processus, que le véhicule
 * prédit a répondu à l'appui sur l'accélérateur.
 *
 * <p>La réponse se juge au déplacement <b>horizontal</b> seul (amendement A76) : au tick qui suit l'appui, la conduite
 * avance le véhicule de 0,5 à 0,6 mm, quand le réveil d'un véhicule endormi le soulève de 1,9 mm sans que l'entrée y
 * soit pour rien. Au repos, la position horizontale prédite bouge de 0,1 mm au plus.
 */
public final class ReponsePredite {

    /** La réponse attendue, en ticks après l'appui : le pas même de l'appui, visible au suivant. */
    public static final int TICKS_MAX = 1;

    /**
     * La réponse attendue d'un marcheur dont la commande se lit à une source de la definition : les sources lisent l'état
     * du début du tick (ADR-173 D1), le serveur ne voit l'appui qu'un tick plus tard, et le monde prédit fait comme lui
     * (A335). C'est encore avant l'aller-retour, que le verdict écrit.
     */
    public static final int TICKS_MAX_PAR_SOURCE = TICKS_MAX + 1;

    /** Le déplacement horizontal qui compte, en blocs : au-dessus du bruit au repos, sous la réponse d'un tick. */
    public static final double SEUIL_M = 0.00025;

    /**
     * Le seuil d'un engin sans roue, en blocs le long de sa poussée (ADR-204, tranche 5). La luge d'exemple sur la glace,
     * au tick qui suit l'appui : son propulseur n'a fait que trois pas de sa réponse de 0,4 s, et le frottement retient
     * presque toute cette poussée — 0,09 à 0,11 mm relevés le 2026-12-13, sous le seuil d'un véhicule à roues.
     */
    public static final double SEUIL_POUSSEE_M = 0.00004;

    private ReponsePredite() {}

    /**
     * {@return si un engin sans roue a répondu} Son premier propulseur est prédit allumé, et lui a avancé vers son avant,
     * la seule direction que la poussée produit : ni le rebond d'un réveil ni un glissement de côté n'en font une réponse.
     *
     * @param appui la position prédite au tick de l'appui : x, y, z, en blocs
     * @param pose la position prédite à un tick d'après
     * @param rotation l'orientation à l'appui, quaternion {@code [x, y, z, w]} ; l'avant du modèle est son -Z
     * @param niveau le niveau prédit du premier propulseur à ce tick
     */
    public static boolean aPousse(double[] appui, double[] pose, float[] rotation, float niveau) {
        return niveau > 0 && selonLAvant(appui, pose, rotation) >= SEUIL_POUSSEE_M;
    }

    /**
     * {@return si un engin sur rails a répondu} Ses bogies le tirent, sans roue ni propulseur : il a avancé vers son avant,
     * d'autant qu'on en demande à un véhicule à roues.
     *
     * @param appui la position prédite au tick de l'appui : x, y, z, en blocs
     * @param pose la position prédite à un tick d'après
     * @param rotation l'orientation à l'appui
     */
    public static boolean aAvance(double[] appui, double[] pose, float[] rotation) {
        return selonLAvant(appui, pose, rotation) >= SEUIL_M;
    }

    /** {@return le déplacement d'une position à l'autre le long de l'avant horizontal de l'engin, en blocs} */
    public static double selonLAvant(double[] appui, double[] pose, float[] rotation) {
        double x = rotation[0];
        double y = rotation[1];
        double z = rotation[2];
        double w = rotation[3];
        // -Z tourné par le quaternion, ramené au plan horizontal.
        double avantX = -2.0 * (x * z + w * y);
        double avantZ = -(1.0 - 2.0 * (x * x + y * y));
        double norme = Math.hypot(avantX, avantZ);
        return norme < 1e-6 ? 0.0 : ((pose[0] - appui[0]) * avantX + (pose[2] - appui[2]) * avantZ) / norme;
    }

    /**
     * {@return si le véhicule a répondu, d'après sa position prédite à l'appui et celle d'un tick d'après}
     *
     * @param appui la position prédite au tick de l'appui : x, y, z, en blocs
     * @param pose la position prédite à un tick d'après
     */
    public static boolean aRepondu(double[] appui, double[] pose) {
        return horizontal(appui, pose) >= SEUIL_M;
    }

    /** {@return le déplacement horizontal d'une position à l'autre, en blocs} */
    public static double horizontal(double[] appui, double[] pose) {
        return Math.hypot(pose[0] - appui[0], pose[2] - appui[2]);
    }
}
