package dev.axion.api.vehicle;

import dev.axion.api.Experimental;
import java.util.List;

/**
 * L'état d'un véhicule au début d'un tick (ADR-167 D9, R-651) : ce que ses contrôleurs lisent, et ce que
 * {@link VehicleControl#state()} rend. Un instantané : il ne change pas pendant qu'on le lit.
 */
@Experimental
public interface VehicleView {

    /** {@return sa vitesse le long de son avant, en m/s, négative en marche arrière} */
    double speed();

    /** {@return le régime de son moteur, en tr/min ; 0 sans moteur} */
    double rpm();

    /** {@return le rapport engagé : 0 au point mort, négatif en marche arrière} */
    int gear();

    /** {@return l'entrée qui le conduit : celle du joueur au volant, ou celle qu'un mod a posée ; aucune sinon} */
    DriverInput input();

    /** {@return ses roues, dans l'ordre de la definition} */
    List<WheelView> wheels();

    /**
     * {@return le mouillé de la route sous lui, de 0 (sec) à 1 (ADR-176 D5)} : il monte sous la pluie qui l'atteint et
     * redescend à l'abri ; l'adhérence de ses pneus le suit. Au client, celui que le serveur a envoyé. 0 pour une vue
     * qui ne le porte pas.
     */
    default double wet() {
        return 0.0;
    }

    /**
     * {@return la valeur d'une variable du véhicule}
     *
     * @param name son nom dans la definition
     * @throws IllegalArgumentException si la definition ne la déclare pas
     */
    double variable(String name);

    /**
     * {@return vrai si la definition du véhicule déclare cette variable} Un contrôleur attaché à des véhicules qui ne
     * l'ont pas tous la demande ici, plutôt que de rattraper l'exception de {@link #variable} à chaque tick : son coût
     * compte dans le budget du contrôleur (R-1770). Par défaut, essaie {@link #variable} ; la vue d'AXION répond sans
     * lever.
     *
     * @param name son nom dans la definition
     */
    default boolean hasVariable(String name) {
        try {
            variable(name);
            return true;
        } catch (IllegalArgumentException absent) {
            return false;
        }
    }

    /**
     * {@return la valeur d'un paramètre, composée sans les sorties des contrôleurs} : chaque contrôleur lit la même,
     * quel que soit leur ordre.
     *
     * @param name son nom, celui d'AXION ({@code engine.torque}) ou celui d'un addon ({@code turbo:boost_max})
     * @throws IllegalArgumentException si le véhicule n'a pas ce paramètre
     */
    double parameter(String name);

    /**
     * {@return vrai si le véhicule a ce paramètre}
     *
     * @param name son nom
     */
    boolean hasParameter(String name);

    /**
     * {@return la valeur d'une source procédurale (ANNEXE A.4, ou celle d'un mod, ADR-190 D1), au début du tick} —
     * {@code world.time}, {@code world.rain}, {@code vehicle.speed}, {@code var.phares}… Le nom et la valeur sont ceux
     * d'une piste procédurale de la definition : le même code les évalue. Au serveur, le monde se lit au point de
     * l'assembly ; au client qui prédit, dans son propre niveau (ADR-173 D1). Thread : celui du contrôleur.
     *
     * @param name le nom de la source
     * @throws IllegalArgumentException si le nom n'est ni une source de l'ANNEXE A.4 ni celle qu'un mod a
     *     enregistrée, ou nomme une roue, un siège, un socket ou une variable que la definition n'a pas
     */
    default double source(String name) {
        throw new UnsupportedOperationException("source : cette vue ne lit pas les sources procédurales");
    }

    /**
     * {@return l'environnement à sa position au début du tick (ADR-214 D3)} : vent (rafales comprises), gravité, densité et
     * température de l'air, pluie, mouillé et adhérence que les zones des mods y donnent. Au serveur, autoritatif ; au
     * client qui prédit, celui que le serveur lui a annoncé, zones comprises.
     *
     * @throws UnsupportedOperationException si cette vue ne le lit pas
     */
    default dev.axion.api.physics.EnvironmentSample environment() {
        throw new UnsupportedOperationException("environment : cette vue ne lit pas l'environnement");
    }

    /**
     * {@return son corps racine au début du tick (ADR-204 D5)} : attitude, vitesses dans le monde et dans son repère,
     * altitude, contact avec le monde et immersion. Son {@link BodyView#onGround()} ne dit que le contact du corps ; la
     * source {@code body.on_ground} compte aussi les autres corps et les roues qui portent.
     *
     * @throws UnsupportedOperationException si cette vue ne lit pas les corps
     */
    default BodyView body() {
        throw new UnsupportedOperationException("body : cette vue ne lit pas les corps");
    }

    /**
     * {@return un corps nommé de {@code bodies}, au début du tick (ADR-204 D5)}
     *
     * @param name son nom dans la definition
     * @throws IllegalArgumentException si la definition ne déclare pas de corps de ce nom
     * @throws UnsupportedOperationException si cette vue ne lit pas les corps
     */
    default BodyView body(String name) {
        throw new UnsupportedOperationException("body : cette vue ne lit pas les corps");
    }

    /**
     * {@return un joint de la definition au début du tick (CAP-77, ADR-216 D2)} : les mêmes grandeurs que les sources
     * {@code joint.<nom>.*}, et la consigne que son moteur applique.
     *
     * @param name son nom dans {@code joints}
     * @throws IllegalArgumentException si la definition ne le déclare pas
     * @throws UnsupportedOperationException si cette vue ne lit pas les joints
     */
    default dev.axion.api.assembly.JointView joint(String name) {
        throw new UnsupportedOperationException("joint : cette vue ne lit pas les joints");
    }

    /**
     * {@return ses pattes au début du tick (ADR-219 D9, CAP-64)} : l'allure tenue, la vitesse au sol, l'appui et la phase de
     * chaque patte ; vide si la definition ne déclare pas {@code vehicle.legs}, ou si ce côté ne les connaît pas (un
     * client qui ne prédit pas le marcheur, sans source {@code leg.*} affichée).
     */
    default java.util.Optional<LegsView> legs() {
        return java.util.Optional.empty();
    }

    /**
     * {@return ses chenilles au début du tick, dans l'ordre de {@code vehicle.tracks.list} (ADR-217 D6, CAP-61)} : les
     * mêmes grandeurs que les sources {@code track.<nom>.*}. Vide sans chenille, ou si ce côté ne les connaît pas.
     */
    default java.util.List<TrackView> tracks() {
        return java.util.List.of();
    }

    /**
     * {@return son équilibre au début du tick (ADR-215 D7)} ; vide si la definition ne déclare pas {@code vehicle.balance},
     * ou si ce côté ne le connaît pas (un client qui ne le prédit pas, sans source {@code balance.*} affichée). Un
     * contrôleur qui le remplace pose le paramètre {@code balance.assist} à 0 et son propre couple
     * ({@link ControllerOutput}).
     */
    default java.util.Optional<BalanceView> balance() {
        double fallen;
        double target;
        try {
            fallen = source("balance.fallen");
            target = source("balance.lean_target");
        } catch (IllegalArgumentException | UnsupportedOperationException unknown) {
            return java.util.Optional.empty();
        }
        if (Double.isNaN(fallen) || Double.isNaN(target)) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new BalanceView(fallen > 0.5, target));
    }

    /**
     * {@return la température de son moteur au début du tick, en K (ADR-214 D6, CAP-93)} ; vide si la definition ne
     * déclare pas {@code powertrain.engine.thermal}, ou si ce côté ne la connaît pas. La température d'un propulseur se lit
     * par la source {@code thruster.<nom>.temperature} ({@link #source}).
     */
    default java.util.OptionalDouble engineTemperature() {
        double kelvin;
        try {
            kelvin = source("engine.temperature");
        } catch (IllegalArgumentException | UnsupportedOperationException unknown) {
            return java.util.OptionalDouble.empty();
        }
        return Double.isNaN(kelvin) ? java.util.OptionalDouble.empty() : java.util.OptionalDouble.of(kelvin);
    }

    /**
     * {@return le régime de l'arbre qui mène ce propulseur, en tr/min, au début du tick, négatif à l'envers (A412, CAP-17)} ;
     * 0 arrêté, et la valeur qui dit qu'un rotor tourne encore en autorotation, moteur coupé. La même que la source {@code
     * thruster.<nom>.rpm}, au serveur comme chez tout client. Vide si la definition n'a pas de propulseur de ce nom, ou
     * s'il est direct : il n'a pas d'arbre.
     *
     * @param name son nom dans la definition
     */
    default java.util.OptionalDouble thrusterRpm(String name) {
        double rpm;
        try {
            rpm = source("thruster." + name + ".rpm");
        } catch (IllegalArgumentException | UnsupportedOperationException unknown) {
            return java.util.OptionalDouble.empty();
        }
        return Double.isNaN(rpm) ? java.util.OptionalDouble.empty() : java.util.OptionalDouble.of(rpm);
    }
}
