package dev.axion.api.vehicle;

import dev.axion.api.Experimental;

/**
 * Ce qui conduit un véhicule (12.8) : celle d'un joueur au volant, ou celle qu'un mod pose
 * ({@link VehicleControl#drive}). Les valeurs sont bornées à leur application : une valeur hors de sa plage compte pour
 * sa borne, une valeur non finie pour zéro.
 *
 * <p>Tangage, roulis et lacet (ADR-208 D3) réveillent un véhicule endormi et se lisent par les sources
 * {@code vehicle.pitch}, {@code vehicle.roll} et {@code vehicle.yaw} ; le moteur ne les exécute pas de lui-même : un
 * propulseur s'y branche par sa commande. Les signes, ceux des touches du client : tangage positif nez en haut, roulis
 * positif côté droit vers le bas, lacet positif vers la droite, comme la direction.
 *
 * @param throttle accélérateur, dans [0, 1]
 * @param brake frein, dans [0, 1]
 * @param steer direction, dans [-1, 1], positive à droite
 * @param clutch embrayage, dans [0, 1] : 1 débraye
 * @param handbrake frein à main, dans [0, 1]
 * @param gear rapport demandé à une boîte manuelle : 0 au point mort, négatif en marche arrière ; ignoré d'une boîte
 *     automatique
 * @param pitch tangage, dans [-1, 1]
 * @param roll roulis, dans [-1, 1]
 * @param yaw lacet, dans [-1, 1]
 */
@Experimental
public record DriverInput(double throttle, double brake, double steer, double clutch, double handbrake, int gear,
        double pitch, double roll, double yaw) {

    /** Aucune entrée : rien n'accélère, rien ne freine. */
    public static final DriverInput NONE = new DriverInput(0, 0, 0, 0, 0, 0);

    /**
     * Une entrée sans tangage, roulis ni lacet : celle d'un véhicule terrestre.
     *
     * @param throttle accélérateur, dans [0, 1]
     * @param brake frein, dans [0, 1]
     * @param steer direction, dans [-1, 1], positive à droite
     * @param clutch embrayage, dans [0, 1] : 1 débraye
     * @param handbrake frein à main, dans [0, 1]
     * @param gear rapport demandé à une boîte manuelle
     */
    public DriverInput(double throttle, double brake, double steer, double clutch, double handbrake, int gear) {
        this(throttle, brake, steer, clutch, handbrake, gear, 0, 0, 0);
    }
}
