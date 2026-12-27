package dev.axion.forge;

/**
 * Le verdict GEL (ADR-183 D3), sa part de rejeux : tant que le véhicule est figé, la prédiction est fermée et ne corrige
 * rien ; au dégel, la première correction rouvre le monde prédit et y compte un rejeu.
 *
 * <p>Deux corrections que la gigue fait arriver dans le même tick du client comptent chacune le leur à la réouverture : la
 * seconde acquitte une entrée d'avant elle, que le monde rouvert n'a pas prédite. Le verdict les prenait pour des rejeux
 * du gel, et rougissait une passe sur quatre (2026-12-27). Il compte désormais les deux temps à part : aucun rejeu tant
 * que la prédiction est fermée, et pas plus d'un par correction reçue au tick qui la rouvre.
 */
public final class RejeuxDuGel {

    private long aLaFermeture = -1;
    private long rejeuxVus;
    private long correctionsVues;
    private long rejeuxRouverts = -1;
    private long correctionsRouvertes;

    /**
     * Relève un tick où la prédiction est fermée.
     *
     * @param rejeux les corrections rejouées depuis le début de la connexion
     * @param corrections les corrections reçues depuis le début de la connexion
     */
    public void ferme(long rejeux, long corrections) {
        if (aLaFermeture < 0) {
            aLaFermeture = rejeux;
        }
        rejeuxVus = rejeux;
        correctionsVues = corrections;
    }

    /**
     * Relève le premier tick où la prédiction est rouverte.
     *
     * @param rejeux les corrections rejouées depuis le début de la connexion
     * @param corrections les corrections reçues depuis le début de la connexion
     */
    public void rouvre(long rejeux, long corrections) {
        rejeuxRouverts = rejeux - rejeuxVus;
        correctionsRouvertes = corrections - correctionsVues;
    }

    /** {@return les corrections rejouées tant que la prédiction était fermée ; -1 si elle ne l'a pas été} */
    public long pendant() {
        return aLaFermeture < 0 ? -1 : rejeuxVus - aLaFermeture;
    }

    /** {@return les corrections rejouées au tick de la réouverture ; -1 avant} */
    public long aLaReouverture() {
        return rejeuxRouverts;
    }

    /** {@return les corrections reçues au tick de la réouverture} */
    public long recuesALaReouverture() {
        return correctionsRouvertes;
    }

    /** {@return vrai si rien n'a été rejoué pendant le gel, et au plus un rejeu par correction reçue à la réouverture} */
    public boolean tenu() {
        return pendant() == 0 && rejeuxRouverts >= 0 && rejeuxRouverts <= correctionsRouvertes;
    }
}
