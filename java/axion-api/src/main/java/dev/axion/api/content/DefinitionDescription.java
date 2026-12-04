package dev.axion.api.content;

import dev.axion.api.Experimental;
import java.util.List;
import java.util.Objects;

/**
 * Ce qu'une definition chargée déclare (ADR-191 D3, CAP-11), tel que son document l'écrit : un mod s'y adapte sans lire
 * de fichier.
 *
 * <p>Un instantané : ses listes ne se modifient pas, et un rechargement du contenu n'y change rien.
 *
 * @param id identifiant, {@code <modId>:<chemin>}
 * @param kind son genre, comme le document l'écrit : {@code vehicle}, {@code rigid_object}…
 * @param asset le modèle qu'elle désigne, {@code <modId>:axion/<chemin>}
 * @param assetPresence ce que ce processus a de ce modèle
 * @param parts les noms de ses pièces, dans l'ordre déclaré
 * @param seats ses sièges, dans l'ordre déclaré
 * @param wheels le node de chacune de ses roues, dans l'ordre déclaré
 * @param sockets les noms de ses sockets, dans l'ordre déclaré
 * @param variables ses variables de contenu, dans l'ordre déclaré
 * @param events les noms de ses événements de contenu, ceux de ses capteurs compris
 */
@Experimental
public record DefinitionDescription(
        String id,
        String kind,
        String asset,
        AssetPresence assetPresence,
        List<String> parts,
        List<Seat> seats,
        List<String> wheels,
        List<String> sockets,
        List<Variable> variables,
        List<String> events) {

    /** Ce que le processus a du modèle d'une definition. */
    public enum AssetPresence {
        /** Compilé et utilisable. */
        LOADED,
        /** Sa compilation n'est pas finie. */
        PENDING,
        /** Refusé : le modèle de secours le remplace (R-522). */
        FALLBACK,
        /** Ce processus ne le connaît pas. */
        ABSENT
    }

    /**
     * Un siège déclaré.
     *
     * @param name son nom
     * @param driver vrai pour le siège {@code driver}
     */
    public record Seat(String name, boolean driver) {

        /**
         * Refuse un nom absent.
         *
         * @param name voir le composant
         * @param driver voir le composant
         * @throws NullPointerException si un champ ou un élément manque
         */
        public Seat {
            Objects.requireNonNull(name, "name");
        }
    }

    /**
     * Une variable de contenu déclarée.
     *
     * @param name son nom
     * @param type son type, comme le document l'écrit : {@code bool}, {@code int} ou {@code float}
     * @param min sa borne basse, {@link Double#NEGATIVE_INFINITY} sans ; 0 pour un booléen
     * @param max sa borne haute, {@link Double#POSITIVE_INFINITY} sans ; 1 pour un booléen
     * @param perSeat vrai si elle a une valeur par siège ({@code scope: "seat"})
     */
    public record Variable(String name, String type, double min, double max, boolean perSeat) {

        /**
         * Refuse un nom ou un type absent.
         *
         * @param name voir le composant
         * @param type voir le composant
         * @param min voir le composant
         * @param max voir le composant
         * @param perSeat voir le composant
         * @throws NullPointerException si un champ ou un élément manque
         */
        public Variable {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
        }
    }

    /**
     * Refuse un champ absent et fige les listes.
     *
     * @param id voir le composant
     * @param kind voir le composant
     * @param asset voir le composant
     * @param assetPresence voir le composant
     * @param parts voir le composant
     * @param seats voir le composant
     * @param wheels voir le composant
     * @param sockets voir le composant
     * @param variables voir le composant
     * @param events voir le composant
     * @throws NullPointerException si un champ ou un élément manque
     */
    public DefinitionDescription {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(asset, "asset");
        Objects.requireNonNull(assetPresence, "assetPresence");
        parts = List.copyOf(parts);
        seats = List.copyOf(seats);
        wheels = List.copyOf(wheels);
        sockets = List.copyOf(sockets);
        variables = List.copyOf(variables);
        events = List.copyOf(events);
    }
}
