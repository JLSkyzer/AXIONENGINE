package dev.axion.api.vehicle;

import dev.axion.api.Experimental;
import java.util.List;
import java.util.Objects;

/**
 * Une source de voie qu'un mod fournit (ADR-218 D2, tranche 4, CAP-19) : un câble, un monorail, une voie générée, ce qu'aucun
 * bloc de rail ne dit. Un mod l'enregistre avec {@link dev.axion.api.content.ContentRegistrar#registerRailProvider} ; les
 * véhicules sur rails la suivent comme les rails de Minecraft, bogies et sections comprises.
 *
 * <p>AXION demande ses voies au fournisseur, section de 16 blocs par section, quand la simulation tient cette section : il ne
 * charge aucun chunk. La réponse est <strong>pure et déterministe</strong> : pour les mêmes arguments et le même état du mod,
 * les mêmes voies, point pour point, au serveur comme chez le client, qui construit les mêmes segments pour prédire (D9). Un
 * fournisseur dont les voies dépendent d'un état doit donc le répliquer chez le client avant de les rendre ; le mod qui le
 * fournit est exigé du client à la connexion (R-1640).
 *
 * <p>Une exception est journalisée en nommant le mod et ne donne aucune voie ; {@code content.listener_strikes} exceptions de
 * suite désactivent le fournisseur pour la session. Une voie invalide (moins de deux points, une valeur non finie, une
 * tangente nulle) est refusée seule, avec sa clé.
 */
@Experimental
public interface RailProvider {

    /**
     * Un point d'une voie : sa position monde, en blocs ; sa tangente, dans le sens de parcours ; son haut. La tangente et le
     * haut n'ont pas besoin d'être unitaires, AXION les normalise ; le haut peut être quelconque tant qu'il n'est pas
     * colinéaire à la tangente.
     *
     * @param x position, en blocs
     * @param y position, en blocs
     * @param z position, en blocs
     * @param tx tangente
     * @param ty tangente
     * @param tz tangente
     * @param ux haut
     * @param uy haut
     * @param uz haut
     */
    record Point(double x, double y, double z, double tx, double ty, double tz, double ux, double uy, double uz) {

        /**
         * Un point dont le haut est +Y.
         *
         * @param x position, en blocs
         * @param y position, en blocs
         * @param z position, en blocs
         * @param tx tangente
         * @param ty tangente
         * @param tz tangente
         */
        public Point(double x, double y, double z, double tx, double ty, double tz) {
            this(x, y, z, tx, ty, tz, 0, 1, 0);
        }
    }

    /**
     * Une voie : sa clé, stable d'un appel à l'autre et d'une session à l'autre, qui l'identifie dans toutes les sections
     * qu'elle traverse ; ses points dans l'ordre de parcours ; si elle se referme. Ouverte, {@code n} segments ont
     * {@code n + 1} points ; fermée, le dernier segment revient au premier point.
     *
     * @param key la clé, de 1 à 64 caractères imprimables
     * @param points les points
     * @param closed vrai si la voie est une boucle
     */
    record Track(String key, List<Point> points, boolean closed) {

        /**
         * Refuse un champ absent.
         *
         * @param key la clé, de 1 à 64 caractères imprimables
         * @param points les points
         * @param closed vrai si la voie est une boucle
         */
        public Track {
            Objects.requireNonNull(key, "key");
            points = List.copyOf(points);
        }
    }

    /**
     * Les voies qui ont au moins un point dans le cube {@code [min, min + size)} de la dimension : AXION l'appelle pour chaque
     * section de 16 blocs que la simulation tient. Une voie qui traverse plusieurs sections est rendue pour chacune, sous la
     * même clé et avec les mêmes points.
     *
     * @param dimension l'identifiant de la dimension, {@code minecraft:overworld}
     * @param minX le coin du cube, en blocs
     * @param minY le coin du cube, en blocs
     * @param minZ le coin du cube, en blocs
     * @param size le côté du cube, 16
     * @return les voies, jamais {@code null}
     */
    List<Track> tracksIn(String dimension, int minX, int minY, int minZ, int size);
}
