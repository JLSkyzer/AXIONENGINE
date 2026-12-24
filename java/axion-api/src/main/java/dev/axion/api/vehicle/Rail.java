package dev.axion.api.vehicle;

import dev.axion.api.Experimental;
import java.util.List;

/**
 * Les rails d'un véhicule (ADR-218 D10) : ses bogies tels que le dernier pas les a laissés — les mêmes valeurs que les
 * sources {@code rail.on_track} et {@code bogie.<nom>.*} —, et deux gestes. Au serveur, sur le thread autoritatif.
 */
@Experimental
public interface Rail {

    /** {@return ses bogies, dans l'ordre de {@code vehicle.rail.bogies}} */
    List<Bogie> bogies();

    /** {@return vrai si chacun de ses bogies est tenu à sa voie} */
    default boolean onTrack() {
        List<Bogie> bogies = bogies();
        return !bogies.isEmpty() && bogies.stream().allMatch(Bogie::onTrack);
    }

    /**
     * Pose ses bogies sur la voie au prochain pas : l'assembly est d'abord mise à l'assiette de la voie la plus proche
     * du premier bogie (à un demi-bloc au plus : le tangage et le lacet de la voie au point de pose, d'un mouvement
     * rigide), de sorte qu'un wagon posé à plat sur une pente n'y déraille pas ; puis chaque bogie cherche, une seconde
     * durant, la voie la plus proche de ses essieux (à un demi-bloc au plus), déraillé ou non ; sans voie trouvée, il
     * déraille.
     */
    void place();

    /** Fait dérailler ses bogies au prochain pas : son corps devient libre. */
    void derail();

    /**
     * Un bogie au début d'un tick.
     *
     * @param name son nom
     * @param onTrack tenu à sa voie
     * @param derailed déraillé ; ni l'un ni l'autre : il cherche sa voie, ou le natif n'a encore rien dit
     * @param speed sa vitesse le long de la voie, en m/s, positive vers son avant
     * @param travel le chemin parcouru le long de la voie, en blocs
     * @param grade la pente vers son avant, le sinus de l'angle avec l'horizontale, positif en montée
     * @param curvature la courbure de la voie sous lui, en 1/bloc
     * @param section le genre de la section en marche sous son premier essieu — {@code lift}, {@code brake},
     *     {@code station} ou {@code boost} —, vide sans
     */
    record Bogie(String name, boolean onTrack, boolean derailed, double speed, double travel, double grade,
            double curvature, String section) {
    }
}
