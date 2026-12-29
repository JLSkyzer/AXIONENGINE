package dev.axion.physics;

import dev.axion.bridge.NativeBridge;
import java.util.List;

/**
 * Résultat d'un {@code collect} d'IF-03 : les compteurs du tick et les données
 * décodées de {@code SIM_OUT}/{@code EVENTS}.
 *
 * <p>{@code code} est le code de retour natif : {@link NativeBridge#OK} en
 * succès, un code négatif sinon (les listes sont alors vides). {@code flags}
 * porte {@link NativeBridge#SIM_INCOMPLETE} / {@link NativeBridge#SIM_DEGRADED} —
 * un collect incomplet (R-281) reste un succès, pas un abandon.
 *
 * @param code code de retour natif du collect
 * @param stateCount nombre de {@link BodyState} déposés
 * @param eventCount nombre de {@link PhysicsEvent} déposés
 * @param deformPageCount pages de déformation modifiées (M6)
 * @param refitCount colliders refités ce tick (M6)
 * @param detachCount détachements décidés (M7)
 * @param netBytes octets réseau prêts à émettre (M4)
 * @param flags drapeaux du collect
 * @param bodies états décodés, dans l'ordre déterministe du natif (R-1020)
 * @param bounds emprises des mêmes corps (ADR-120) : {@code bounds.get(i)} est celle de
 *     {@code bodies.get(i)} ; liste vide si le {@code SIM_OUT} du natif précède le schéma 1
 *     — l'appelant garde alors ses boîtes provisoires
 * @param joints états des joints des assemblies éveillées (ADR-151 D7), dans l'ordre du natif ;
 *     liste vide si le {@code SIM_OUT} du natif précède le schéma 2
 * @param wheels états des roues des véhicules éveillés (ADR-159 D9), dans l'ordre du natif ; liste vide
 *     si le {@code SIM_OUT} du natif précède le schéma 3
 * @param vehicles états des motopropulseurs des véhicules éveillés (ADR-163 D1), dans l'ordre du natif ; liste vide
 *     si le {@code SIM_OUT} du natif précède le schéma 4
 * @param states états complets des assemblies exportées (ADR-168 D1), dans l'ordre du natif ; liste vide si le
 *     {@code SIM_OUT} du natif précède le schéma 6
 * @param attachments états des attaches (ADR-171 D6), dans l'ordre de leurs identifiants ; liste vide si le
 *     {@code SIM_OUT} du natif précède le schéma 7
 * @param couplings états des couplages des assemblies éveillées (ADR-201 D2), dans l'ordre de leur création ; liste vide
 *     si le {@code SIM_OUT} du natif précède le schéma 11
 * @param thrusters états des propulseurs des véhicules éveillés (ADR-204 D3), dans l'ordre du natif ; liste vide si le
 *     {@code SIM_OUT} du natif précède le schéma 12
 * @param bogies états des bogies des véhicules sur rails (ADR-218 D10), dans l'ordre du natif ; liste vide si le
 *     {@code SIM_OUT} du natif précède le schéma 17
 * @param legs pose des pattes des marcheurs éveillés (ADR-219 D5), dans l'ordre du natif ; liste vide si le
 *     {@code SIM_OUT} du natif précède le schéma 17
 * @param surfaces surfaces portantes à incidence des véhicules éveillés (ADR-214 D4), dans l'ordre du natif ; liste
 *     vide si le {@code SIM_OUT} du natif précède le schéma 18
 * @param envelopes enveloppes plus légères que l'air des véhicules éveillés (ADR-214 D7), dans l'ordre du natif ; liste
 *     vide si le {@code SIM_OUT} du natif n'en porte pas la section
 * @param tracks chenilles des véhicules éveillés (ADR-217 D6), dans l'ordre du natif ; liste vide si le
 *     {@code SIM_OUT} du natif précède le schéma 20
 * @param thermals températures du moteur et des propulseurs des véhicules éveillés (ADR-214 D6), dans l'ordre du natif ;
 *     liste vide si le {@code SIM_OUT} du natif précède le schéma 21
 * @param wakes réduction de traînée des véhicules éveillés qui laissent un sillage (ADR-214 D8), dans l'ordre du natif ;
 *     liste vide si le {@code SIM_OUT} du natif précède le schéma 22
 * @param walkers état de marche de chaque marcheur éveillé (ADR-219 D8), ce que sa sauvegarde garde, dans l'ordre du
 *     natif ; liste vide si le {@code SIM_OUT} du natif précède le schéma 23
 * @param impacts impacts résolus du tick et compteurs du solveur (C-41, ADR-235) ; section vide si le {@code SIM_OUT} du natif
 *     précède le schéma 25
 * @param damage la santé des parts que C-35 a changées et ses compteurs (ADR-236) ; section vide si le {@code SIM_OUT} du
 *     natif précède le schéma 26
 * @param events événements décodés, dans l'ordre d'émission
 */
public record CollectResult(
        int code,
        int stateCount,
        int eventCount,
        int deformPageCount,
        int refitCount,
        int detachCount,
        int netBytes,
        int flags,
        List<BodyState> bodies,
        List<BodyBounds> bounds,
        List<JointState> joints,
        List<WheelReport> wheels,
        List<VehicleReport> vehicles,
        List<AssemblyStateReport> states,
        List<AttachmentReport> attachments,
        List<CouplingState> couplings,
        List<ThrusterReport> thrusters,
        List<BogieReport> bogies,
        List<LegReport> legs,
        List<SurfaceReport> surfaces,
        List<EnvelopeReport> envelopes,
        List<TrackReport> tracks,
        List<ThermalReport> thermals,
        List<WakeReport> wakes,
        List<AssemblyStateReport> walkers,
        ImpactReport.Section impacts,
        PartDamageReport.Section damage,
        List<PhysicsEvent> events) {

    /** Un résultat sans dommage : ce que rendent les sources qui n'en simulent pas, et les natifs d'avant le schéma 26. */
    public CollectResult(int code, int stateCount, int eventCount, int deformPageCount, int refitCount,
            int detachCount, int netBytes, int flags, List<BodyState> bodies, List<BodyBounds> bounds,
            List<JointState> joints, List<WheelReport> wheels, List<VehicleReport> vehicles,
            List<AssemblyStateReport> states, List<AttachmentReport> attachments, List<CouplingState> couplings,
            List<ThrusterReport> thrusters, List<BogieReport> bogies, List<LegReport> legs,
            List<SurfaceReport> surfaces, List<EnvelopeReport> envelopes, List<TrackReport> tracks,
            List<ThermalReport> thermals, List<WakeReport> wakes, List<AssemblyStateReport> walkers,
            ImpactReport.Section impacts, List<PhysicsEvent> events) {
        this(code, stateCount, eventCount, deformPageCount, refitCount, detachCount, netBytes, flags, bodies, bounds,
                joints, wheels, vehicles, states, attachments, couplings, thrusters, bogies, legs, surfaces, envelopes,
                tracks, thermals, wakes, walkers, impacts, PartDamageReport.Section.EMPTY, events);
    }

    /** Un résultat sans sillages : ce que rendent les sources qui n'en simulent pas. */
    public CollectResult(int code, int stateCount, int eventCount, int deformPageCount, int refitCount,
            int detachCount, int netBytes, int flags, List<BodyState> bodies, List<BodyBounds> bounds,
            List<JointState> joints, List<WheelReport> wheels, List<VehicleReport> vehicles,
            List<AssemblyStateReport> states, List<AttachmentReport> attachments, List<CouplingState> couplings,
            List<ThrusterReport> thrusters, List<BogieReport> bogies, List<LegReport> legs,
            List<SurfaceReport> surfaces, List<EnvelopeReport> envelopes, List<TrackReport> tracks,
            List<ThermalReport> thermals, List<PhysicsEvent> events) {
        this(code, stateCount, eventCount, deformPageCount, refitCount, detachCount, netBytes, flags, bodies, bounds,
                joints, wheels, vehicles, states, attachments, couplings, thrusters, bogies, legs, surfaces, envelopes,
                tracks, thermals, List.of(), List.of(), ImpactReport.Section.EMPTY, events);
    }

    /** Un résultat sans températures ni sillages : ce que rendent les sources qui n'en simulent pas. */
    public CollectResult(int code, int stateCount, int eventCount, int deformPageCount, int refitCount,
            int detachCount, int netBytes, int flags, List<BodyState> bodies, List<BodyBounds> bounds,
            List<JointState> joints, List<WheelReport> wheels, List<VehicleReport> vehicles,
            List<AssemblyStateReport> states, List<AttachmentReport> attachments, List<CouplingState> couplings,
            List<ThrusterReport> thrusters, List<BogieReport> bogies, List<LegReport> legs,
            List<SurfaceReport> surfaces, List<EnvelopeReport> envelopes, List<TrackReport> tracks,
            List<PhysicsEvent> events) {
        this(code, stateCount, eventCount, deformPageCount, refitCount, detachCount, netBytes, flags, bodies, bounds,
                joints, wheels, vehicles, states, attachments, couplings, thrusters, bogies, legs, surfaces, envelopes,
                tracks, List.of(), List.of(), List.of(), ImpactReport.Section.EMPTY, events);
    }

    /** Un résultat sans chenilles : ce que rendent les sources qui n'en simulent pas (amorce de la prédiction, essais). */
    public CollectResult(int code, int stateCount, int eventCount, int deformPageCount, int refitCount,
            int detachCount, int netBytes, int flags, List<BodyState> bodies, List<BodyBounds> bounds,
            List<JointState> joints, List<WheelReport> wheels, List<VehicleReport> vehicles,
            List<AssemblyStateReport> states, List<AttachmentReport> attachments, List<CouplingState> couplings,
            List<ThrusterReport> thrusters, List<BogieReport> bogies, List<LegReport> legs,
            List<SurfaceReport> surfaces, List<EnvelopeReport> envelopes, List<PhysicsEvent> events) {
        this(code, stateCount, eventCount, deformPageCount, refitCount, detachCount, netBytes, flags, bodies, bounds,
                joints, wheels, vehicles, states, attachments, couplings, thrusters, bogies, legs, surfaces, envelopes,
                List.of(), List.of(), List.of(), List.of(), ImpactReport.Section.EMPTY, events);
    }

    /**
     * Un résultat sans enveloppes : ce que rendent les sources qui n'en simulent pas (amorce de la prédiction, essais).
     */
    public CollectResult(int code, int stateCount, int eventCount, int deformPageCount, int refitCount,
            int detachCount, int netBytes, int flags, List<BodyState> bodies, List<BodyBounds> bounds,
            List<JointState> joints, List<WheelReport> wheels, List<VehicleReport> vehicles,
            List<AssemblyStateReport> states, List<AttachmentReport> attachments, List<CouplingState> couplings,
            List<ThrusterReport> thrusters, List<BogieReport> bogies, List<LegReport> legs,
            List<SurfaceReport> surfaces, List<PhysicsEvent> events) {
        this(code, stateCount, eventCount, deformPageCount, refitCount, detachCount, netBytes, flags, bodies, bounds,
                joints, wheels, vehicles, states, attachments, couplings, thrusters, bogies, legs, surfaces, List.of(),
                List.of(), events);
    }

    /**
     * Un résultat sans surfaces à incidence : ce que rendent les sources qui n'en simulent pas (amorce de la prédiction,
     * essais).
     */
    public CollectResult(int code, int stateCount, int eventCount, int deformPageCount, int refitCount,
            int detachCount, int netBytes, int flags, List<BodyState> bodies, List<BodyBounds> bounds,
            List<JointState> joints, List<WheelReport> wheels, List<VehicleReport> vehicles,
            List<AssemblyStateReport> states, List<AttachmentReport> attachments, List<CouplingState> couplings,
            List<ThrusterReport> thrusters, List<BogieReport> bogies, List<LegReport> legs,
            List<PhysicsEvent> events) {
        this(code, stateCount, eventCount, deformPageCount, refitCount, detachCount, netBytes, flags, bodies, bounds,
                joints, wheels, vehicles, states, attachments, couplings, thrusters, bogies, legs, List.of(), events);
    }

    /**
     * Un résultat sans bogies ni pattes : ce que rendent les sources qui n'en simulent pas (amorce de la prédiction,
     * essais).
     */
    public CollectResult(int code, int stateCount, int eventCount, int deformPageCount, int refitCount,
            int detachCount, int netBytes, int flags, List<BodyState> bodies, List<BodyBounds> bounds,
            List<JointState> joints, List<WheelReport> wheels, List<VehicleReport> vehicles,
            List<AssemblyStateReport> states, List<AttachmentReport> attachments, List<CouplingState> couplings,
            List<ThrusterReport> thrusters, List<PhysicsEvent> events) {
        this(code, stateCount, eventCount, deformPageCount, refitCount, detachCount, netBytes, flags, bodies, bounds,
                joints, wheels, vehicles, states, attachments, couplings, thrusters, List.of(), List.of(), events);
    }

    /**
     * Un résultat sans propulseurs : ce que rendent les sources qui n'en simulent pas (amorce de la prédiction, essais).
     */
    public CollectResult(int code, int stateCount, int eventCount, int deformPageCount, int refitCount,
            int detachCount, int netBytes, int flags, List<BodyState> bodies, List<BodyBounds> bounds,
            List<JointState> joints, List<WheelReport> wheels, List<VehicleReport> vehicles,
            List<AssemblyStateReport> states, List<AttachmentReport> attachments, List<CouplingState> couplings,
            List<PhysicsEvent> events) {
        this(code, stateCount, eventCount, deformPageCount, refitCount, detachCount, netBytes, flags, bodies, bounds,
                joints, wheels, vehicles, states, attachments, couplings, List.of(), events);
    }

    /** Un résultat sans couplages : ce que rendent les sources qui n'en simulent pas (amorce de la prédiction, essais). */
    public CollectResult(int code, int stateCount, int eventCount, int deformPageCount, int refitCount,
            int detachCount, int netBytes, int flags, List<BodyState> bodies, List<BodyBounds> bounds,
            List<JointState> joints, List<WheelReport> wheels, List<VehicleReport> vehicles,
            List<AssemblyStateReport> states, List<AttachmentReport> attachments, List<PhysicsEvent> events) {
        this(code, stateCount, eventCount, deformPageCount, refitCount, detachCount, netBytes, flags, bodies, bounds,
                joints, wheels, vehicles, states, attachments, List.of(), List.of(), events);
    }

    /** Résultat d'un collect en échec (code négatif), sans donnée. */
    static CollectResult failed(int code) {
        return new CollectResult(
                code, 0, 0, 0, 0, 0, 0, 0, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of());
    }

    /** {@return vrai si le collect a abouti} */
    public boolean ok() {
        return code == NativeBridge.OK;
    }

    /** {@return vrai si tout n'a pas été produit dans le délai (R-281)} */
    public boolean incomplete() {
        return (flags & NativeBridge.SIM_INCOMPLETE) != 0;
    }

    /** {@return vrai si la simulation tourne en qualité dégradée} */
    public boolean degraded() {
        return (flags & NativeBridge.SIM_DEGRADED) != 0;
    }
}
