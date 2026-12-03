package dev.axion.api.content;

import dev.axion.api.Experimental;

/**
 * Le canal d'un mod (ADR-190 D2, CAP-11, {@code ContentRegistrar.registerChannel}) : au schéma 10, une piste
 * {@code procedural} le nomme en {@code channel}, sans axe. Chez le client, la valeur de la piste lui est remise une
 * fois par image dessinée, avec l'assembly, le node et sa place dans le monde. Il en fait ce qu'il veut hors d'AXION —
 * un son, des particules, un texte ; il ne modifie pas la simulation.
 *
 * <p>Une assembly qui n'est pas dessinée à une image — hors du champ, trop loin, écartée par le culling — n'appelle pas
 * ses canaux à cette image.
 *
 * <p>Le canal s'enregistre sur le serveur comme chez le client : la classe qui le porte ne doit charger aucune classe
 * du client à son initialisation. Une exception compte une faute ; {@code content.listener_strikes} fautes de suite
 * désactivent le canal pour la session.
 *
 * <p>Thread : rendu. Coût : appelé à chaque image pour chaque piste de chaque assembly dessinée.
 */
@Experimental
@FunctionalInterface
public interface ChannelSink {

    /**
     * Reçoit la valeur d'une piste à une image.
     *
     * @param output la valeur, l'assembly et le node
     */
    void accept(ChannelOutput output);
}
