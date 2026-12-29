package dev.axion.physics;

import java.util.List;

/**
 * Reçoit les états de corps collectés à la fin d'un tick (IF-03, C-40).
 *
 * <p>Couture symétrique de {@link SimCommandProvider} : le cycle de simulation
 * ({@code AxionRuntime.driveSimulation}) remet les {@link BodyState} du tick et leurs
 * {@link BodyBounds} à cette couture, que la couche Forge implémente pour repositionner les
 * entités liées et caler leur hitbox (boucle C-40 ↔ C-50, R-702). Le runtime, agnostique de
 * Forge, ne connaît que cette méthode.
 */
@FunctionalInterface
public interface SimStateSink {

    /**
     * Applique les états collectés au tick donné (routés par handle vers les entités).
     *
     * @param tick numéro du tick
     * @param states états de corps décodés, dans l'ordre déterministe du natif (R-1020)
     * @param bounds emprises des mêmes corps (ADR-120) : {@code bounds.get(i)} est celle de
     *     {@code states.get(i)} ; liste vide si le natif ne les rapporte pas
     * @param joints états des joints des assemblies éveillées (ADR-151 D7) ; ceux d'une assembly
     *     endormie n'y sont pas, et restent tels que rapportés en dernier
     * @param wheels états des roues des véhicules éveillés (ADR-159 D9) ; ceux d'un véhicule endormi n'y
     *     sont pas, et restent tels que rapportés en dernier
     * @param vehicles états des motopropulseurs des véhicules éveillés (ADR-163 D1) ; comme les roues
     */
    void applyStates(long tick, List<BodyState> states, List<BodyBounds> bounds, List<JointState> joints,
            List<WheelReport> wheels, List<VehicleReport> vehicles);

    /**
     * Reçoit l'état complet des assemblies exportées au tick donné (ADR-168 D1), après {@link #applyStates} : celles
     * dont l'export a été demandé, avec le statut de leur dernière restauration. Par défaut, rien.
     *
     * @param tick tick serveur du collect
     * @param exported les états exportés, dans l'ordre du natif
     */
    default void applyAssemblyStates(long tick, List<AssemblyStateReport> exported) {}

    /**
     * Reçoit l'état des couplages des assemblies éveillées au tick donné (ADR-201 D2), après {@link #applyStates}. Par
     * défaut, rien.
     *
     * @param tick tick serveur du collect
     * @param couplings les états, dans l'ordre du natif
     */
    default void applyCouplings(long tick, List<CouplingState> couplings) {}

    /**
     * Reçoit l'état des propulseurs des véhicules éveillés au tick donné (ADR-204 D3), <strong>avant</strong>
     * {@link #applyStates}, qui calcule l'état réseau. Par défaut, rien.
     *
     * @param tick tick serveur du collect
     * @param thrusters les rapports, dans l'ordre du natif
     */
    default void applyThrusters(long tick, List<ThrusterReport> thrusters) {}

    /**
     * Reçoit l'état des bogies au tick donné (ADR-218 D10), <strong>avant</strong> {@link #applyStates}. Par défaut, rien.
     *
     * @param tick tick serveur du collect
     * @param bogies les rapports, dans l'ordre du natif
     */
    default void applyBogies(long tick, List<BogieReport> bogies) {}

    /**
     * Reçoit l'état des chenilles des véhicules éveillés au tick donné (ADR-217 D6), <strong>avant</strong>
     * {@link #applyStates}. Par défaut, rien.
     *
     * @param tick tick serveur du collect
     * @param tracks les chenilles, dans l'ordre du natif
     */
    default void applyTracks(long tick, List<TrackReport> tracks) {}

    /**
     * Reçoit la pose des pattes des marcheurs éveillés au tick donné (ADR-219 D5). Par défaut, rien.
     *
     * @param tick tick serveur du collect
     * @param legs les pattes, dans l'ordre du natif
     */
    default void applyLegs(long tick, List<LegReport> legs) {}

    /**
     * Reçoit l'état des surfaces à incidence des véhicules éveillés au tick donné (ADR-214 D4), <strong>avant</strong>
     * {@link #applyStates}. Par défaut, rien.
     *
     * @param tick tick serveur du collect
     * @param surfaces les surfaces, dans l'ordre du natif
     */
    default void applySurfaces(long tick, List<SurfaceReport> surfaces) {}

    /**
     * Reçoit l'état des enveloppes plus légères que l'air des véhicules éveillés au tick donné (ADR-214 D7),
     * <strong>avant</strong> {@link #applyStates}. Par défaut, rien.
     *
     * @param tick tick serveur du collect
     * @param envelopes les enveloppes, dans l'ordre du natif
     */
    default void applyEnvelopes(long tick, List<EnvelopeReport> envelopes) {}

    /**
     * Reçoit la température du moteur et des propulseurs des véhicules éveillés au tick donné (ADR-214 D6),
     * <strong>avant</strong> {@link #applyStates}. Par défaut, rien.
     *
     * @param tick tick serveur du collect
     * @param thermals les températures, dans l'ordre du natif
     */
    default void applyThermals(long tick, List<ThermalReport> thermals) {}

    /**
     * Reçoit la réduction de traînée des véhicules éveillés qui laissent un sillage (ADR-214 D8), avant les états ; appelée
     * seulement s'il y en a.
     *
     * @param tick le tick
     * @param wakes les rapports, dans l'ordre du natif
     */
    default void applyWakes(long tick, List<WakeReport> wakes) {}

    /**
     * Reçoit l'état de marche des marcheurs éveillés (ADR-219 D8), ce que leur sauvegarde garde, avant les états ; appelée
     * seulement s'il y en a.
     *
     * @param tick le tick
     * @param walkers un bloc par marcheur, dans l'ordre du natif
     */
    default void applyWalkers(long tick, List<AssemblyStateReport> walkers) {}

    /**
     * Reçoit ce que l'étape de dommage a changé (C-35, ADR-236 D7) : la santé et l'étape des parts touchées, et les impacts du
     * tick, d'où viennent les dégâts aux occupants ; appelée seulement si l'un des deux n'est pas vide, ou si {@link
     * #hasPendingDamage()} est vrai.
     *
     * @param tick le tick
     * @param damage les parts dont la santé a changé
     * @param impacts les impacts que l'étape 7 a résolus
     */
    default void applyDamage(long tick, PartDamageReport.Section damage, ImpactReport.Section impacts) {}

    /**
     * Reçoit les impacts que les champs de déformation viennent d'appliquer, à transmettre aux clients (ADR-240 D3) ; appelée
     * seulement s'il y en a.
     *
     * @param tick le tick
     * @param blocks un bloc par assembly et par région, dans l'ordre du natif
     */
    default void applyDeformNet(long tick, List<DeformNetBlock> blocks) {}

    /**
     * {@return vrai si des tickets d'impact attendent le dommage de ce tick (ADR-243 D5)} {@link #applyDamage} est alors
     * appelé même sans rapport, pour les résoudre.
     */
    default boolean hasPendingDamage() {
        return false;
    }

    /**
     * Relit ce que la tôle emporte (CAP-124, ADR-242 D3), <strong>avant</strong> {@link #applyStates} : les décalages des
     * nodes que la déformation a déplacés, que les poses de sièges, de vues et de sockets composent ensuite. Par défaut,
     * rien.
     *
     * @param tick tick serveur du collect
     * @param source d'où relire, assembly par assembly
     */
    default void applyFollow(long tick, FollowSource source) {}
}
