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

    /** Le déplacement horizontal qui compte, en blocs : au-dessus du bruit au repos, sous la réponse d'un tick. */
    public static final double SEUIL_M = 0.00025;

    private ReponsePredite() {}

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
