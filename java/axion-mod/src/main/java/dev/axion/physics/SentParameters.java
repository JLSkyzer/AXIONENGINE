package dev.axion.physics;

import java.util.Arrays;

/**
 * Les paramètres qu'un corps du monde prédit a reçus en dernier (ADR-167 D6) : ce que ce pas doit lui envoyer. La
 * règle est celle du serveur : un corps à sa base ne reçoit rien à sa naissance, puis seulement ce qui change, le
 * retour à la base compris. Un corps refait repart d'une mémoire neuve.
 */
public final class SentParameters {

    private float[] fields;
    private float[] gears;

    /**
     * Ajoute à {@code out} la commande {@code SET_PARAMETERS} de ce pas, s'il en faut une.
     *
     * @param out le flux du pas
     * @param handleIndex le rang du corps dans le monde prédit
     * @param handleGeneration sa génération
     * @param fields une valeur par paramètre de {@link SimCommandStream#PARAMETER_FIELDS}, NaN sans base
     * @param gears la table des rapports, vide sans boîte
     * @param tuned vrai si une valeur effective s'écarte de sa base
     */
    public void send(SimCommandStream out, int handleIndex, int handleGeneration, float[] fields, float[] gears,
            boolean tuned) {
        boolean due = this.fields == null ? tuned
                : !Arrays.equals(fields, this.fields) || !Arrays.equals(gears, this.gears);
        if (due) {
            out.setParameters(handleIndex, handleGeneration, fields, gears);
            this.fields = fields.clone();
            this.gears = gears.clone();
        }
    }
}
