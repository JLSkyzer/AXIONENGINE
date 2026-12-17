package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import java.util.List;

/**
 * Les charges portées d'une assembly (CAP-34, ADR-217 D7) : ce que le jeu représente autrement que par un corps — la terre
 * d'un godet, le contenu d'une benne, un inventaire — et qui doit peser. Chaque charge est déclarée par la definition
 * ({@code loads}) sur un node : un pavé plein, ajouté à la masse, au centre de masse et à l'inertie du corps qui porte ce
 * node. Sa masse vaut {@code niveau × max_mass} ; le niveau vient de la source que la definition nomme, ou de
 * {@link #set}, qui l'emporte jusqu'à {@link #release}.
 *
 * <p>Une charge enfonce la suspension : les ressorts gardent la raideur du véhicule à vide (ADR-217 D8). AXION ne pèse
 * pas lui-même ce qui est posé dans une benne : un corps y pèse déjà par ses contacts, le reste se déclare.
 *
 * <p>Thread : autoritatif uniquement, en lecture comme en écriture ; ailleurs, {@link IllegalStateException} (R-1755).
 */
@Experimental
public interface Loads {

    /** Aucune charge : l'assembly d'une definition qui n'en déclare pas. */
    Loads NONE = new Loads() {
        @Override
        public List<String> names() {
            return List.of();
        }

        @Override
        public double mass(String name) {
            throw unknown(name);
        }

        @Override
        public double maxMass(String name) {
            throw unknown(name);
        }

        @Override
        public void set(String name, double kilograms) {
            throw unknown(name);
        }

        @Override
        public boolean release(String name) {
            throw unknown(name);
        }

        private IllegalArgumentException unknown(String name) {
            return new IllegalArgumentException("charge « " + name + " » : la definition n'en déclare aucune");
        }
    };

    /** {@return les noms des charges de la definition, dans son ordre} */
    List<String> names();

    /**
     * {@return la masse que porte cette charge, en kg : celle que l'API a posée, sinon celle de sa source}
     *
     * @param name son nom
     * @throws IllegalArgumentException si la definition ne la déclare pas
     */
    double mass(String name);

    /**
     * {@return sa masse au niveau 1, en kg : {@code max_mass} de la definition}
     *
     * @param name son nom
     * @throws IllegalArgumentException si la definition ne la déclare pas
     */
    double maxMass(String name);

    /**
     * {@return son niveau, de 0 à 1 : {@code mass / max_mass}}
     *
     * @param name son nom
     * @throws IllegalArgumentException si la definition ne la déclare pas
     */
    default double level(String name) {
        double max = maxMass(name);
        return max > 0.0 ? mass(name) / max : 0.0;
    }

    /**
     * Pose sa masse, qui l'emporte sur sa source jusqu'à {@link #release}. Elle est sauvegardée avec l'assembly, par le
     * nom de la charge, et réveille l'assembly.
     *
     * @param name son nom
     * @param kilograms de 0 à {@link #maxMass}
     * @throws IllegalArgumentException si la definition ne la déclare pas, ou si la masse n'est pas finie ou sort de
     *     ces bornes : elle est refusée, jamais tronquée
     */
    void set(String name, double kilograms);

    /**
     * Rend la charge à sa source : sans source, elle ne pèse plus rien.
     *
     * @param name son nom
     * @return vrai si l'API la tenait
     * @throws IllegalArgumentException si la definition ne la déclare pas
     */
    boolean release(String name);
}
