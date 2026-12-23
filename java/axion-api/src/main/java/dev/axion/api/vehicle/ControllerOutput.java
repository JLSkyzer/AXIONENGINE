package dev.axion.api.vehicle;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Modifier;

/**
 * Ce qu'un contrôleur écrit pour un tick (ADR-167 D9) : valable pendant son appel seulement. Ce qu'il n'écrit pas ne
 * vaut pas : un modificateur ou un couple d'un tick ne reste pas au suivant.
 */
@Experimental
public interface ControllerOutput {

    /**
     * Pose, pour ce tick, un modificateur au nom du contrôleur. Il se compose avec les autres causes, comme un
     * modificateur de l'API ; s'il ferait sortir le paramètre de ses bornes, il est écarté pour ce tick et le journal le
     * dit, à débit limité. En reposer un sur le même paramètre remplace le précédent.
     *
     * @param parameter le paramètre, celui d'AXION ou celui d'un addon
     * @param operation l'opération
     * @param amount la quantité, finie
     * @throws IllegalArgumentException si le véhicule n'a pas ce paramètre, ou si la quantité n'est pas finie
     */
    void modify(String parameter, Modifier.Operation operation, double amount);

    /**
     * Pose, pour ce tick, le couple moteur d'une roue (R-1082). Il s'ajoute à celui du motopropulseur ; sans
     * {@code powertrain}, c'est tout le couple de la roue. Les couples de plusieurs contrôleurs sur une même roue
     * s'additionnent.
     *
     * @param wheel le rang de la roue, dans l'ordre de la definition
     * @param torque le couple, en N·m, positif vers l'avant ; fini, et dans ce qu'un {@code float} porte
     * @throws IndexOutOfBoundsException si le véhicule n'a pas cette roue
     * @throws IllegalArgumentException si le couple n'est pas fini ou dépasse ce qu'un {@code float} porte
     */
    void wheelTorque(int wheel, double torque);

    /**
     * Pose, pour ce tick, le couple moteur sur le barbotin d'une chenille (ADR-217 D3, CAP-61), comme {@link #wheelTorque}
     * le fait d'une roue : il s'ajoute à celui du motopropulseur et de la direction de la chenille, et les couples de
     * plusieurs contrôleurs sur une même chenille s'additionnent. Prédit : le client qui conduit le véhicule le pose aussi
     * dans son monde prédit.
     *
     * @param track le nom de la chenille dans {@code vehicle.tracks.list}
     * @param torque le couple, en N·m, positif vers l'avant ; fini, et dans ce qu'un {@code float} porte
     * @throws IllegalArgumentException si le véhicule n'a pas cette chenille (le message cite celles qu'il a), ou si le
     *     couple n'est pas fini ou dépasse ce qu'un {@code float} porte
     * @throws UnsupportedOperationException si cette sortie ne commande pas de chenille
     */
    default void trackTorque(String track, double torque) {
        throw new UnsupportedOperationException("trackTorque : cette sortie ne commande pas de chenille");
    }

    /**
     * Écrit une variable du véhicule, dans ses bornes : c'est là que vit l'état d'un contrôleur. Une valeur que la
     * variable refuse, ou que ce qu'elle règle refuse, est écartée et dite au journal, à débit limité.
     *
     * @param name son nom dans la definition
     * @param value la valeur
     * @throws IllegalArgumentException si la definition ne la déclare pas
     */
    void variable(String name, double value);

    /** Le repère d'une force ou d'un couple de contrôleur (ADR-204 D7). */
    enum Frame {
        /**
         * Le repère du corps, celui de son node racine : la force, le couple et le point tournent avec lui à chaque
         * sous-pas du tick. Ce que raisonne un stabilisateur ou une tuyère orientable.
         */
        LOCAL,
        /**
         * Le monde : la force et le couple restent fixes pendant le tick ; le point est un point du monde au début du
         * tick, qui suit ensuite le corps.
         */
        WORLD
    }

    /**
     * Pose, pour ce tick, une force sur un corps du véhicule (ADR-204 D7, CAP-11) : tenue pendant les sous-pas du tick,
     * puis oubliée, comme {@link #wheelTorque}. Prédite : le client qui conduit le véhicule la pose aussi dans son monde
     * prédit. Plusieurs sur un même corps s'additionnent, celles de plusieurs contrôleurs aussi. Au-delà de 64 forces et
     * couples par véhicule et par tick, tous contrôleurs confondus, le surplus est écarté et le journal le dit, à débit
     * limité, en nommant le contrôleur et son mod.
     *
     * @param body le nom du corps dans {@code bodies} de la definition ; {@code null} pour le corps racine
     * @param force la force, en N, dans le repère {@code frame}
     * @param point son point d'application, en blocs, dans le repère {@code frame} ; {@code null} : au centre de masse,
     *     sans la faire tourner
     * @param frame le repère de la force et du point
     * @throws IllegalArgumentException si le véhicule n'a pas ce corps (le message cite ceux qu'il a), ou si une composante
     *     n'est pas finie ou dépasse ce qu'un {@code float} porte
     */
    default void force(String body, net.minecraft.world.phys.Vec3 force, net.minecraft.world.phys.Vec3 point,
            Frame frame) {
        throw new UnsupportedOperationException("force : cette sortie ne pousse pas de corps");
    }

    /**
     * Pose, pour ce tick, un couple sur un corps du véhicule (ADR-204 D7), aux conditions de
     * {@link #force(String, net.minecraft.world.phys.Vec3, net.minecraft.world.phys.Vec3, Frame)}.
     *
     * @param body le nom du corps dans {@code bodies} de la definition ; {@code null} pour le corps racine
     * @param torque le couple, en N·m, autour des axes du repère {@code frame}
     * @param frame le repère du couple
     * @throws IllegalArgumentException si le véhicule n'a pas ce corps, ou si une composante n'est pas finie ou dépasse ce
     *     qu'un {@code float} porte
     */
    default void torque(String body, net.minecraft.world.phys.Vec3 torque, Frame frame) {
        throw new UnsupportedOperationException("torque : cette sortie ne tourne pas de corps");
    }

    /**
     * Commande le moteur d'un joint du véhicule pour ce tick (CAP-77, ADR-216 D2). Grandeur par grandeur, elle
     * l'emporte sur la commande de l'API, sur la source déclarée et sur la definition ; les commandes de plusieurs
     * contrôleurs sur un joint se fusionnent, la dernière l'emportant par grandeur. Une valeur hors des bornes du moteur
     * est bornée ; un joint rompu n'en fait rien.
     *
     * @param name le nom du joint dans {@code joints}
     * @param command les grandeurs commandées
     * @throws IllegalArgumentException pour un joint inconnu, sans moteur commandable ou qui suit un couplage, une cible
     *     sur un moteur en vitesse, ou une valeur non finie
     */
    default void joint(String name, dev.axion.api.assembly.JointCommand command) {
        throw new UnsupportedOperationException("joint : cette sortie ne commande pas les joints");
    }

    /**
     * Impose, pour ce tick, le point où le pied d'une patte se pose (ADR-219 D9, CAP-64) : le marcheur met ce pied-là
     * exactement là, au lieu de le placer par son allure, et le dit au journal s'il ne l'atteint pas. Tenu un tick, puis
     * oublié, comme {@link #wheelTorque} : le contrôleur le repose à chaque tick tant qu'il le veut. Prédit : le client qui
     * conduit le marcheur la pose aussi dans son monde prédit. Les demandes de plusieurs contrôleurs sur une même patte se
     * remplacent, la dernière l'emportant.
     *
     * @param leg le nom de la patte dans {@code vehicle.legs.list}
     * @param point le point, en blocs, dans le monde
     * @throws IllegalArgumentException si le véhicule n'a pas cette patte (le message cite ce qu'il a), ou si une
     *     composante n'est pas finie
     */
    default void foot(String leg, net.minecraft.world.phys.Vec3 point) {
        throw new UnsupportedOperationException("foot : cette sortie ne place pas les pieds");
    }

    /**
     * Impose, pour ce tick, l'allure du marcheur (ADR-219 D9, CAP-64) : elle l'emporte sur la source
     * {@code legs.command.gait} et sur le choix du moteur ; tenue un tick, puis oubliée.
     *
     * @param name le nom de l'allure dans {@code vehicle.legs.gaits}
     * @throws IllegalArgumentException si le véhicule n'a pas cette allure (le message cite ce qu'il a)
     */
    default void gait(String name) {
        throw new UnsupportedOperationException("gait : cette sortie ne choisit pas l'allure");
    }
}
