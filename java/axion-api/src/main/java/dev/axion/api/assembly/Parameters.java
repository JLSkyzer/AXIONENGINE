package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import java.util.List;

/**
 * Les paramètres réglables d'une assembly (ADR-167) : des grandeurs de sa definition — sa masse, le couple de son
 * moteur, ses freins, l'adhérence de ses pneus… — qu'une instance règle à chaud, sans toucher aux autres instances.
 *
 * <p>Chaque paramètre a une <strong>base</strong>, la valeur de la definition, et une <strong>valeur</strong>
 * effective : la base composée avec les {@link Modifier modificateurs} de toutes ses causes. Un mod d'améliorations
 * pose les siens sous son espace de noms, et les retire cause par cause.
 *
 * <p><strong>Les bornes.</strong> Une valeur effective reste une valeur que la definition aurait pu déclarer (la
 * limite de son schéma), et dans la plage que la definition se donne ({@code tuning.ranges}). Un modificateur qui en
 * ferait sortir son paramètre est refusé et nommé, jamais tronqué. Retirer une cause réussit toujours : un
 * modificateur que ce retrait mettrait hors bornes est gardé <em>inactif</em>, avec sa raison, et redevient actif
 * quand il rentre dans ses bornes.
 *
 * <p><strong>Ce qui existe.</strong> Un paramètre n'existe que si la definition déclare ce qu'il règle : {@link #MASS}
 * si elle déclare {@code physics.mass}, ceux d'un véhicule s'il en est un (ceux des roues s'il en a, ADR-204 D1),
 * la poussée de chaque propulseur ({@link #thrusterMaxThrust}), ceux de l'eau qu'elle déclare ({@link #WATER_DRAG_SIDE},
 * {@link #WATER_DAMPING}…), ceux de l'équilibre s'il en déclare un
 * ({@link #BALANCE_ASSIST}, {@link #BALANCE_MAX_TORQUE}), ceux de la boîte s'il a un groupe
 * motopropulseur, et un rapport par rang de {@code gears}. {@link #names()} les donne.
 *
 * <p>Le réglage est sauvegardé avec l'assembly, et part aux joueurs qui la suivent : chacun le recompose sur la
 * definition qu'il a reçue, si bien qu'au client les lectures donnent les valeurs du serveur, au bit près, à la
 * fraîcheur du dernier snapshot. Thread : autoritatif ; au client, les lectures seulement. {@link #modify} et
 * {@code remove} lèvent {@link IllegalStateException} au client et hors du thread autoritatif (R-1755).
 */
@Experimental
public interface Parameters {

    /** La masse de l'assembly, en kg ; chaque corps est mis à l'échelle, centre de masse gardé. */
    String MASS = "mass";

    /** Le couple maximal du moteur, en N·m ; la courbe de couple est mise à l'échelle, sa forme gardée. */
    String ENGINE_TORQUE = "engine.torque";

    /** Le régime du limiteur, en tr/min ; en boîte automatique, les seuils de passage suivent. */
    String ENGINE_MAX_RPM = "engine.max_rpm";

    /** Le rapport de pont. */
    String FINAL_DRIVE = "transmission.final_drive";

    /** La durée d'un passage de rapport, en secondes. */
    String SHIFT_TIME = "transmission.shift_time";

    /** Le couple de freinage des roues avant, en N·m. */
    String BRAKES_FRONT = "brakes.front";

    /** Le couple de freinage des roues arrière, en N·m. */
    String BRAKES_REAR = "brakes.rear";

    /** Le couple du frein à main, en N·m. */
    String BRAKES_HANDBRAKE = "brakes.handbrake";

    /** Un facteur de l'adhérence de chaque pneu ({@code mu_long} et {@code mu_lat}) ; 1 : celle qu'il déclare. */
    String TIRES_GRIP = "tires.grip";

    /** Un facteur de la raideur de chaque suspension ; 1 : celle qu'elle déclare. */
    String SUSPENSION_STIFFNESS = "suspension.stiffness";

    /** Un facteur de l'amortissement de chaque suspension, en compression et en détente ; 1 : celui qu'elle déclare. */
    String SUSPENSION_DAMPING = "suspension.damping";

    /** Le braquage maximal, en radians. */
    String STEERING_MAX_ANGLE = "steering.max_angle";

    /** Le coefficient de traînée. */
    String AERO_DRAG = "aero.drag";

    /** L'appui sur l'essieu avant, dans l'unité de la definition. */
    String AERO_DOWNFORCE_FRONT = "aero.downforce_front";

    /** L'appui sur l'essieu arrière, dans l'unité de la definition. */
    String AERO_DOWNFORCE_REAR = "aero.downforce_rear";

    /**
     * Le facteur du couple de l'équilibre d'un deux-roues (ADR-215 D7), dans [0, 1] : 1 à la fiche ; à 0, plus rien ne le
     * tient debout, et un contrôleur qui pose son couple ({@code ControllerOutput.torque}) le remplace. Seulement pour une
     * definition qui déclare {@code vehicle.balance}.
     */
    String BALANCE_ASSIST = "balance.assist";

    /**
     * Le couple le plus fort de l'équilibre d'un deux-roues (ADR-215 D7) ou d'un marcheur (ADR-219 D4), en N·m.
     * Seulement avec {@code vehicle.balance} ou {@code vehicle.legs.balance}.
     */
    String BALANCE_MAX_TORQUE = "balance.max_torque";

    /**
     * La force la plus forte qu'un pied exerce, soutien et poussée (ADR-219 D9), en newtons ; 0 : aucune borne. Seulement
     * pour une definition qui déclare {@code vehicle.legs}.
     */
    String LEGS_MAX_FORCE = "legs.max_force";

    /**
     * Le facteur de la vitesse que demande un marcheur (ADR-219 D9), dans ]0 ; 100] : 1 à la fiche. Seulement pour une
     * definition qui déclare {@code vehicle.legs}.
     */
    String LEGS_SPEED_SCALE = "legs.speed_scale";

    /**
     * La traînée dans l'eau de côté, sur l'axe x du corps (ADR-213 D2), une surface {@code Cd·A} en m², de 0 à 10⁴.
     * Seulement pour une definition qui déclare {@code water.drag}.
     */
    String WATER_DRAG_SIDE = "water.drag.side";

    /** La traînée dans l'eau verticale, sur l'axe y du corps (ADR-213 D2), en m². Seulement avec {@code water.drag}. */
    String WATER_DRAG_VERTICAL = "water.drag.vertical";

    /** La traînée dans l'eau en avant, sur l'axe z du corps (ADR-213 D2), en m². Seulement avec {@code water.drag}. */
    String WATER_DRAG_FORWARD = "water.drag.forward";

    /**
     * L'amortissement linéaire dans l'eau (ADR-213 D2), en s⁻¹, de 0 à 100. Seulement pour une definition qui déclare
     * {@code water.damping}.
     */
    String WATER_DAMPING = "water.damping";

    /**
     * {@return le nom du paramètre d'un rapport de boîte}
     *
     * @param rank son rang, compté depuis le point mort comme l'entrée {@code gear} : 1 pour la première, -1 pour la
     *     marche arrière
     * @throws IllegalArgumentException pour le rang 0, le point mort, qui n'a pas de rapport à régler
     */
    static String gear(int rank) {
        if (rank == 0) {
            throw new IllegalArgumentException("le point mort n'a pas de rapport à régler");
        }
        return "transmission.gear." + rank;
    }

    /**
     * {@return le nom du paramètre du couple d'un moteur électrique (ADR-182 D4) : le pic de sa courbe, en N·m ; à 0, il
     * ne donne plus rien, sa récupération reste}
     *
     * @param motor son nom dans {@code powertrain.electric_motors}
     */
    static String motorTorque(String motor) {
        return "motor." + motor + ".torque";
    }

    /**
     * {@return le facteur de la récupération d'un moteur électrique (ADR-182) : 1 à la fiche, 0 aucune, 2 le double, au
     * lever de pied comme au frein} Seulement pour un moteur qui déclare {@code regen}.
     *
     * @param motor le nom du moteur
     */
    static String motorRegen(String motor) {
        return "motor." + motor + ".regen";
    }

    /**
     * {@return le nom du paramètre du rapport d'un couplage (ADR-188 D5)} C'est la <strong>valeur absolue</strong> du
     * rapport, de 0,001 à 1000 : le signe, qui dit le sens d'un engrenage ou d'une crémaillère, reste celui de la
     * definition. Seulement pour une definition qui déclare ce couplage.
     *
     * @param coupling le nom du couplage dans {@code couplings}
     */
    static String couplingRatio(String coupling) {
        return "coupling." + coupling + ".ratio";
    }

    /**
     * {@return le nom du paramètre de la poussée maximale d'un propulseur (ADR-204 D2), en newtons} Seulement pour une
     * definition qui déclare ce propulseur ({@code propulsion.thrusters}).
     *
     * @param thruster le nom du propulseur
     */
    static String thrusterMaxThrust(String thruster) {
        return "thruster." + thruster + ".max_thrust";
    }

    /**
     * {@return le nom du paramètre de la masse d'une charge portée au niveau 1 (ADR-217 D7), en kilogrammes, de 0 exclu à
     * 10⁶} Seulement pour une definition qui déclare cette charge ({@code loads}).
     *
     * @param load le nom de la charge
     */
    static String loadMaxMass(String load) {
        return "load." + load + ".max_mass";
    }

    /**
     * {@return le nom du facteur de portance d'une surface portante (ADR-214 D4, CAP-96), de 0 à 4, 1 à la fiche}
     * Seulement pour une definition du schéma 18 qui déclare cette surface ({@code aero.surfaces}) : le givre d'un mod de
     * météo, les volets d'une amélioration, un dommage.
     *
     * @param surface le nom de la surface
     */
    static String surfaceLift(String surface) {
        return "surface." + surface + ".lift";
    }

    /**
     * {@return le nom du facteur de traînée d'une surface portante (ADR-214 D4, CAP-96), de 0 à 4, 1 à la fiche}
     *
     * @param surface le nom de la surface
     */
    static String surfaceDrag(String surface) {
        return "surface." + surface + ".drag";
    }

    /**
     * {@return le nom du volume d'une enveloppe plus légère que l'air (ADR-214 D7, CAP-03), en m³, de 0 à 10⁶, celui de
     * la fiche par défaut} Une enveloppe percée, un ballonnet : sa poussée suit ce volume.
     *
     * @param envelope le nom de l'enveloppe dans {@code envelopes}
     */
    static String envelopeVolume(String envelope) {
        return "envelope." + envelope + ".volume";
    }

    /**
     * {@return le nom du débit d'une réserve qui se vide, par un socket, dans l'assembly attachée (ADR-229, CAP-102), en
     * unités par seconde, de 0 à 10⁵, celui de la fiche par défaut} À 0, le robinet est fermé. Seulement pour une réserve qui
     * déclare {@code feed}.
     *
     * @param store le nom de la réserve dans {@code energy.stores}
     */
    static String storeFeed(String store) {
        return "energy." + store + ".feed";
    }

    /**
     * {@return le nom du paramètre de la force maximale d'un moteur de joint commandé (ADR-216 D4) : le couple en N·m
     * d'une rotation, la force en N d'une coulisse ; à la base, {@code max_force} de la definition} Il borne la consigne
     * du moteur, d'où qu'elle vienne.
     *
     * @param joint le nom du joint dans {@code joints}
     */
    static String jointMaxForce(String joint) {
        return "joint." + joint + ".max_force";
    }

    /**
     * {@return le nom du paramètre de la vitesse maximale d'un moteur de joint commandé (ADR-216 D4), en rad/s ou en
     * blocs/s ; à la base, {@code max_speed} de la definition} Il borne la vitesse commandée et la rampe d'un servo.
     *
     * @param joint le nom du joint dans {@code joints}
     */
    static String jointMaxSpeed(String joint) {
        return "joint." + joint + ".max_speed";
    }

    /**
     * {@return la clé de traduction du nom d'un paramètre (ADR-167 D10)}, pour l'écran d'un mod d'améliorations :
     * <ul>
     *   <li>{@code axion.parameter.<nom>} pour un paramètre d'AXION, traduit par AXION en français et en anglais
     *       ({@code axion.parameter.engine.torque}) ;</li>
     *   <li>{@code axion.parameter.transmission.gear} pour un rapport : son rang se passe en argument
     *       ({@code Component.translatable(clé, rang)}) ;</li>
     *   <li>{@code axion.parameter.motor.torque} pour le couple d'un moteur électrique : son nom se passe en
     *       argument ;</li>
     *   <li>{@code axion.parameter.coupling.ratio} pour le rapport d'un couplage : son nom se passe en argument ;</li>
     *   <li>{@code axion.parameter.thruster.max_thrust} pour la poussée d'un propulseur : son nom se passe en
     *       argument ;</li>
     *   <li>{@code axion.parameter.load.max_mass} pour la masse d'une charge portée : son nom se passe en argument ;</li>
     *   <li>{@code axion.parameter.surface.lift} et {@code axion.parameter.surface.drag} pour la portance et la traînée
     *       d'une surface portante : son nom se passe en argument ;</li>
     *   <li>{@code axion.parameter.envelope.volume} pour le volume d'une enveloppe : son nom se passe en argument ;</li>
     *   <li>{@code axion.parameter.energy.feed} pour le débit d'une réserve : son nom se passe en argument ;</li>
     *   <li>{@code axion.parameter.joint.max_force} et {@code axion.parameter.joint.max_speed} pour les maximums d'un
     *       moteur de joint : le nom du joint se passe en argument ;</li>
     *   <li>{@code <espace de noms>.parameter.<chemin>} pour le paramètre d'un addon, que son mod traduit
     *       ({@code turbo:boost_max} → {@code turbo.parameter.boost_max}).</li>
     * </ul>
     *
     * @param name le nom du paramètre
     */
    static String translationKey(String name) {
        // Le nom d'un joint est libre et peut porter « : » : ses maximums se reconnaissent avant les paramètres d'addon.
        if (name.startsWith("joint.") && name.endsWith(".max_force")) {
            return "axion.parameter.joint.max_force";
        }
        if (name.startsWith("joint.") && name.endsWith(".max_speed")) {
            return "axion.parameter.joint.max_speed";
        }
        int colon = name.indexOf(':');
        if (colon >= 0) {
            return name.substring(0, colon) + ".parameter." + name.substring(colon + 1);
        }
        if (name.startsWith("motor.") && name.endsWith(".regen")) {
            return "axion.parameter.motor.regen";
        }
        if (name.startsWith("coupling.") && name.endsWith(".ratio")) {
            return "axion.parameter.coupling.ratio";
        }
        if (name.startsWith("motor.") && name.endsWith(".torque")) {
            return "axion.parameter.motor.torque";
        }
        if (name.startsWith("thruster.") && name.endsWith(".max_thrust")) {
            return "axion.parameter.thruster.max_thrust";
        }
        if (name.startsWith("load.") && name.endsWith(".max_mass")) {
            return "axion.parameter.load.max_mass";
        }
        if (name.startsWith("surface.") && name.endsWith(".lift")) {
            return "axion.parameter.surface.lift";
        }
        if (name.startsWith("surface.") && name.endsWith(".drag")) {
            return "axion.parameter.surface.drag";
        }
        if (name.startsWith("envelope.") && name.endsWith(".volume")) {
            return "axion.parameter.envelope.volume";
        }
        if (name.startsWith("energy.") && name.endsWith(".feed")) {
            return "axion.parameter.energy.feed";
        }
        return "axion.parameter." + (name.startsWith("transmission.gear.") ? "transmission.gear" : name);
    }

    /**
     * Les bornes d'un paramètre : l'intersection de la limite du schéma et de la plage de la definition.
     *
     * @param min la borne basse, {@link Double#NEGATIVE_INFINITY} sans
     * @param minInclusive vrai si la borne basse est admise
     * @param max la borne haute, {@link Double#POSITIVE_INFINITY} sans
     * @param maxInclusive vrai si la borne haute est admise
     */
    record Range(double min, boolean minInclusive, double max, boolean maxInclusive) {

        /**
         * {@return vrai si la valeur est dans les bornes}
         *
         * @param value la valeur
         */
        public boolean contains(double value) {
            return (minInclusive ? value >= min : value > min) && (maxInclusive ? value <= max : value < max);
        }

        @Override
        public String toString() {
            return (minInclusive ? "[" : "]") + bound(min) + ", " + bound(max) + (maxInclusive ? "]" : "[");
        }

        private static String bound(double value) {
            if (Double.isInfinite(value)) {
                return value > 0 ? "+∞" : "-∞";
            }
            return value == Math.rint(value) && Math.abs(value) < 1e15 ? Long.toString((long) value)
                    : Double.toString(value);
        }
    }

    /**
     * Un modificateur posé, et son état.
     *
     * @param modifier le modificateur
     * @param origin d'où il vient : {@code api}, {@code commande} ou {@code sauvegarde}
     * @param active vrai s'il compte dans la valeur
     * @param reason pourquoi il est inactif, {@code null} s'il est actif
     */
    record Applied(Modifier modifier, String origin, boolean active, String reason) {}

    /** {@return les paramètres de l'assembly, dans un ordre fixe} Vide tant que sa definition n'est pas compilée. */
    List<String> names();

    /**
     * {@return vrai si l'assembly a ce paramètre}
     *
     * @param parameter son nom
     */
    boolean has(String parameter);

    /**
     * {@return la valeur de la definition}
     *
     * @param parameter son nom
     * @throws IllegalArgumentException si l'assembly n'a pas ce paramètre
     */
    double base(String parameter);

    /**
     * {@return la valeur effective : la base composée avec les modificateurs actifs}
     *
     * @param parameter son nom
     * @throws IllegalArgumentException si l'assembly n'a pas ce paramètre
     */
    double value(String parameter);

    /**
     * {@return les bornes de la valeur}
     *
     * @param parameter son nom
     * @throws IllegalArgumentException si l'assembly n'a pas ce paramètre
     */
    Range range(String parameter);

    /**
     * {@return l'unité de la valeur, par exemple {@code N·m} ; vide pour un rapport ou un coefficient}
     *
     * @param parameter son nom
     * @throws IllegalArgumentException si l'assembly n'a pas ce paramètre
     */
    String unit(String parameter);

    /**
     * Pose un modificateur, ou remplace celui que sa cause portait déjà sur ce paramètre. La nouvelle valeur agit au
     * pas suivant, véhicule en mouvement.
     *
     * <p>Coût : négligeable ; la valeur part au moteur physique et aux joueurs au tick suivant.
     *
     * @param modifier le modificateur
     * @throws IllegalArgumentException si l'assembly n'a pas ce paramètre, si la cause est dans l'espace de noms
     *     {@code axion}, si l'assembly porte déjà le nombre maximal de modificateurs, ou si la valeur sortirait de ses
     *     bornes ou rendrait inactif un autre modificateur ; rien n'est changé, et le message le nomme
     * @throws IllegalStateException au client, ou hors du thread autoritatif (R-1755)
     */
    void modify(Modifier modifier);

    /**
     * Retire tous les modificateurs d'une cause. Réussit toujours ; un modificateur que ce retrait mettrait hors
     * bornes devient inactif.
     *
     * @param cause l'identifiant de la cause
     * @return vrai si elle en portait
     * @throws IllegalStateException au client, ou hors du thread autoritatif (R-1755)
     */
    boolean remove(String cause);

    /**
     * Retire le modificateur d'une cause sur un paramètre.
     *
     * @param cause l'identifiant de la cause
     * @param parameter le paramètre
     * @return vrai s'il existait
     * @throws IllegalStateException au client, ou hors du thread autoritatif (R-1755)
     */
    boolean remove(String cause, String parameter);

    /** {@return tous les modificateurs posés, dans l'ordre de leur pose, actifs ou non} */
    List<Applied> modifiers();

    /**
     * {@return les modificateurs posés sur un paramètre, dans l'ordre de leur pose, actifs ou non}
     *
     * @param parameter son nom
     */
    List<Applied> modifiers(String parameter);
}
