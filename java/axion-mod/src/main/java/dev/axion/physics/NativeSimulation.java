package dev.axion.physics;

import dev.axion.bridge.BufferKinds;
import dev.axion.bridge.NativeBridge;
import dev.axion.entity.FollowBlock;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Pilote du cycle de simulation (IF-03) côté Java, adossé au runtime natif.
 *
 * <p>Analogue de {@code NativeAssetCompiler} pour la physique : il traduit un
 * tick en {@code submit} → {@code collect} → lecture de {@code SIM_OUT}/{@code
 * EVENTS}, sans jamais conserver de vue d'un tampon (R-270) — chaque tampon est
 * ré-acquis puis relâché, et le bilan d'allocations reste équilibré à chaque
 * tick (R-322). À appeler sur le <strong>thread autoritatif</strong> (INV-03).
 *
 * <p>Chaque {@code collect} fait déposer par le natif ses charges dans
 * {@code SIM_OUT} et {@code EVENTS} : on les acquiert et relâche donc à chaque
 * tick, y compris à zéro état, pour ne rien laisser vivant. Les relâcher plutôt
 * que les garder réalloue un petit tampon par tick — négligeable tant qu'aucun
 * corps n'existe (C-32) ; l'optimisation « garder et réutiliser » viendra avec
 * une mesure, si elle se justifie.
 */
public final class NativeSimulation {

    /** Durée du dernier {@code submit} natif, en nanosecondes. */
    private long lastSubmitNanos;

    /** Position de la génération dans l'en-tête d'un tampon (IF-02). */
    private static final int GENERATION_OFFSET = 8;

    /** Position de la version de schéma dans l'en-tête d'un tampon (IF-02, R-271). */
    private static final int SCHEMA_OFFSET = 12;

    /**
     * Premier schéma de {@code SIM_OUT} où les emprises suivent les états (ADR-120). Fixe :
     * un schéma ultérieur n'ajoute qu'en fin, et garde ce préfixe.
     */
    private static final int BOUNDS_SINCE_SCHEMA = 1;

    /** Premier schéma de {@code SIM_OUT} où la section des joints suit les emprises (ADR-151 D7). */
    private static final int JOINTS_SINCE_SCHEMA = 2;

    /** Premier schéma de {@code SIM_OUT} où la section des roues suit celle des joints (ADR-159 D9). */
    private static final int WHEELS_SINCE_SCHEMA = 3;

    /** Premier schéma de {@code SIM_OUT} où la section des véhicules suit celle des roues (ADR-163 D1). */
    private static final int VEHICLES_SINCE_SCHEMA = 4;

    /** Premier schéma de {@code SIM_OUT} où l'état complet des assemblies exportées suit les véhicules (ADR-168 D1). */
    private static final int STATES_SINCE_SCHEMA = 6;

    /** Schéma de {@code SIM_OUT} depuis lequel les attaches suivent les états complets (ADR-171 D6). */
    private static final int ATTACHMENTS_SINCE_SCHEMA = 7;

    /** Premier schéma de {@code SIM_OUT} qui porte la section des couplages, après les attaches (ADR-201 D2). */
    private static final int COUPLINGS_SINCE_SCHEMA = 11;

    /** Premier schéma de {@code SIM_OUT} où la section des propulseurs suit celle des couplages (ADR-204 D3). */
    private static final int THRUSTERS_SINCE_SCHEMA = 12;

    /** Premier schéma de {@code SIM_OUT} où l'environnement de chaque corps suit les propulseurs (ADR-204 D5). */
    private static final int ENVIRONMENT_SINCE_SCHEMA = 13;

    /** Schéma de {@code SIM_OUT} à partir duquel la section des bogies suit les environnements (ADR-218 D10). */
    private static final int BOGIES_SINCE_SCHEMA = 17;
    /** Schéma de {@code SIM_OUT} depuis lequel la pose des pattes suit l'environnement des corps (ADR-219 D5). */
    private static final int LEGS_SINCE_SCHEMA = 17;

    /** Schéma de {@code SIM_OUT} depuis lequel la section des surfaces à incidence suit les pattes (ADR-214 D4). */
    private static final int SURFACES_SINCE_SCHEMA = 18;

    /** Schéma de {@code SIM_OUT} depuis lequel la section des chenilles suit celle des enveloppes (ADR-217 D6). */
    private static final int TRACKS_SINCE_SCHEMA = 20;
    /** Le schéma de {@code SIM_OUT} qui porte la section des températures, après les chenilles (ADR-214 D6). */
    private static final int THERMALS_SINCE_SCHEMA = 21;
    /** Le schéma de {@code SIM_OUT} où la section des sillages apparaît, après les températures (ADR-214 D8). */
    private static final int WAKES_SINCE_SCHEMA = 22;
    /** Le schéma de {@code SIM_OUT} où la section de l'état des marcheurs apparaît, après les sillages (ADR-219 D8). */
    private static final int WALKERS_SINCE_SCHEMA = 23;
    /** Le schéma de {@code SIM_OUT} où la section des impacts apparaît, après les marcheurs (ADR-235 D9). */
    private static final int IMPACTS_SINCE_SCHEMA = 25;

    /** Le schéma de {@code SIM_OUT} où la section de dommage apparaît, après celle des impacts (ADR-236 D7). */
    private static final int DAMAGE_SINCE_SCHEMA = 26;

    private final long context;

    /** Réutilisé à chaque {@code collect} : aucune allocation par tick. */
    private final long[] collectScratch = new long[NativeBridge.SIM_COLLECT_SLOTS];

    /**
     * Crée un pilote adossé à un contexte natif.
     *
     * @param context jeton de contexte
     */
    public NativeSimulation(long context) {
        this.context = context;
    }

    /**
     * Déroule un tick complet : soumet les commandes puis récolte.
     *
     * <p>Si {@code submit} échoue, le cycle ouvert est refermé par {@code cancel}
     * et le résultat porte le code d'échec.
     *
     * @param tick numéro de tick du serveur autoritatif
     * @param commands commandes à appliquer (peut être vide)
     * @param deadlineNs délai du collect en nanosecondes, {@code 0} pour sans limite
     * @return le résultat du collect
     */
    public CollectResult tick(long tick, SimCommandStream commands, long deadlineNs) {
        int submitCode = submit(tick, commands);
        if (submitCode != NativeBridge.OK) {
            cancel();
            return CollectResult.failed(submitCode);
        }
        return collect(deadlineNs);
    }

    /**
     * Demande au contexte s'il sert encore, après un cycle refusé (ADR-191 D1) : un cycle vide, aussitôt annulé. Un
     * contexte empoisonné par une panic (R-311) ou fermé refuse même celui-là ; un refus passager d'une commande ou
     * d'un tampon, non.
     *
     * @param tick numéro de tick
     * @return vrai si le contexte ne répond plus
     */
    public boolean contextRefused(long tick) {
        int code = NativeBridge.submit(context, tick, 0, 0);
        if (code == NativeBridge.OK) {
            cancel();
            return false;
        }
        return code == NativeBridge.E_INVALID_HANDLE || code == NativeBridge.E_PANIC;
    }

    /**
     * Écrit les commandes dans {@code SIM_IN} et les soumet (IF-03).
     *
     * <p>Sans commande, aucun tampon n'est touché : {@code submit} ouvre le cycle
     * et le natif avancera la simulation au {@code collect}. Avec commandes, le
     * tampon est acquis, la charge écrite après l'en-tête (que le natif a
     * pré-rempli), puis relâché aussitôt — le natif a copié la tranche.
     *
     * @param tick numéro de tick
     * @param commands commandes à appliquer
     * @return le code de {@code submit}
     */
    public int submit(long tick, SimCommandStream commands) {
        int count = commands.count();
        int impactCount = commands.impactCount();
        if (count == 0 && impactCount == 0) {
            long start = System.nanoTime();
            int code = NativeBridge.submit(context, tick, 0, 0);
            lastSubmitNanos = System.nanoTime() - start;
            return code;
        }
        if (impactCount > 0) {
            int written = writeImpacts(commands);
            if (written != NativeBridge.OK) {
                return written;
            }
            if (count == 0) {
                long start = System.nanoTime();
                int code = NativeBridge.submit(context, tick, 0, impactCount);
                lastSubmitNanos = System.nanoTime() - start;
                releaseImpacts();
                return code;
            }
        }

        byte[] stream = commands.toBytes();
        ByteBuffer buffer = NativeBridge.acquire(context, BufferKinds.SIM_IN, stream.length);
        if (buffer == null) {
            return NativeBridge.E_INVALID_BUFFER;
        }
        int generation = buffer.getInt(GENERATION_OFFSET);
        buffer.position(BufferKinds.HEADER_BYTES);
        if (buffer.remaining() < stream.length) {
            NativeBridge.release(context, BufferKinds.SIM_IN, generation);
            return NativeBridge.E_INVALID_BUFFER;
        }
        buffer.put(stream);

        long start = System.nanoTime();
        int code = NativeBridge.submit(context, tick, count, impactCount);
        lastSubmitNanos = System.nanoTime() - start;
        NativeBridge.release(context, BufferKinds.SIM_IN, generation);
        releaseImpacts();
        return code;
    }

    /** La génération du tampon {@code IMPACT_IN} acquis pour ce tick, {@code -1} sans. */
    private int impactGeneration = -1;

    /**
     * Écrit les impacts de Minecraft dans {@code IMPACT_IN} (ADR-236 D9) : le tampon est acquis, la charge écrite après
     * l'en-tête que le natif a pré-rempli ; il est relâché après {@code submit}, qui en copie la tranche.
     *
     * @return {@link NativeBridge#OK}, ou {@link NativeBridge#E_INVALID_BUFFER} si le tampon manque ou est trop court
     */
    private int writeImpacts(SimCommandStream commands) {
        byte[] bytes = commands.impactBytes();
        ByteBuffer buffer = NativeBridge.acquire(context, BufferKinds.IMPACT_IN, bytes.length);
        if (buffer == null) {
            return NativeBridge.E_INVALID_BUFFER;
        }
        impactGeneration = buffer.getInt(GENERATION_OFFSET);
        buffer.position(BufferKinds.HEADER_BYTES);
        if (buffer.remaining() < bytes.length) {
            releaseImpacts();
            return NativeBridge.E_INVALID_BUFFER;
        }
        buffer.put(bytes);
        return NativeBridge.OK;
    }

    private void releaseImpacts() {
        if (impactGeneration >= 0) {
            NativeBridge.release(context, BufferKinds.IMPACT_IN, impactGeneration);
            impactGeneration = -1;
        }
    }

    /**
     * {@return la durée du dernier {@code submit} natif, en nanosecondes} Le natif y applique les
     * commandes du tick, créations d'assemblies comprises (R-1730, ADR-153 D4).
     */
    public long lastSubmitNanos() {
        return lastSubmitNanos;
    }

    /**
     * Récolte le résultat d'un tick : avance la simulation, lit les états et les
     * événements déposés, et renvoie les compteurs (IF-03).
     *
     * @param deadlineNs délai en nanosecondes, {@code 0} pour sans limite
     * @return le résultat, en échec si le natif refuse le collect
     */
    public CollectResult collect(long deadlineNs) {
        int code = NativeBridge.collect(context, deadlineNs, collectScratch);
        if (code != NativeBridge.OK) {
            // Le collect a échoué avant de déposer quoi que ce soit : rien à lire
            // ni à relâcher.
            return CollectResult.failed(code);
        }

        int stateCount = (int) collectScratch[NativeBridge.SIM_STATE_COUNT];
        int eventCount = (int) collectScratch[NativeBridge.SIM_EVENT_COUNT];
        SimOut simOut = readSimOut(stateCount);
        List<PhysicsEvent> events = readEvents(eventCount);
        deformNet = readDeformNet((int) collectScratch[NativeBridge.SIM_NET_BYTES]);

        return new CollectResult(
                NativeBridge.OK,
                stateCount,
                eventCount,
                (int) collectScratch[NativeBridge.SIM_DEFORM_PAGE_COUNT],
                (int) collectScratch[NativeBridge.SIM_REFIT_COUNT],
                (int) collectScratch[NativeBridge.SIM_DETACH_COUNT],
                (int) collectScratch[NativeBridge.SIM_NET_BYTES],
                (int) collectScratch[NativeBridge.SIM_FLAGS],
                simOut.bodies(),
                simOut.bounds(),
                simOut.joints(),
                simOut.wheels(),
                simOut.vehicles(),
                simOut.states(),
                simOut.attachments(),
                simOut.couplings(),
                simOut.thrusters(),
                simOut.bogies(),
                simOut.legs(),
                simOut.surfaces(),
                simOut.envelopes(),
                simOut.tracks(),
                simOut.thermals(),
                simOut.wakes(),
                simOut.walkers(),
                simOut.impacts(),
                simOut.damage(),
                events);
    }

    /** Les impacts appliqués au dernier {@code collect}, à transmettre (ADR-240 D3). */
    private List<DeformNetBlock> deformNet = List.of();

    /** {@return les impacts que les champs ont appliqués au dernier {@code collect}, à transmettre aux clients (ADR-240 D3)} */
    public List<DeformNetBlock> deformNet() {
        return deformNet;
    }

    private List<DeformNetBlock> readDeformNet(int bytes) {
        if (bytes <= 0) {
            return List.of();
        }
        ByteBuffer buffer = NativeBridge.acquire(context, BufferKinds.DEFORM_NET, 0);
        if (buffer == null) {
            return List.of();
        }
        int generation = buffer.getInt(GENERATION_OFFSET);
        try {
            return buffer.getInt(SCHEMA_OFFSET) == BufferKinds.DEFORM_NET_SCHEMA
                    ? DeformNetBlock.decode(buffer, BufferKinds.HEADER_BYTES, bytes) : List.of();
        } finally {
            NativeBridge.release(context, BufferKinds.DEFORM_NET, generation);
        }
    }

    /**
     * Annule le cycle de simulation courant (IF-03).
     *
     * @return {@link NativeBridge#OK}, ou un code d'erreur négatif
     */
    public int cancel() {
        return NativeBridge.cancel(context);
    }

    /**
     * Ce que {@code SIM_OUT} porte : les états, et s'il les annonce leurs emprises, les états des
     * joints, ceux des roues et ceux des motopropulseurs.
     */
    private record SimOut(List<BodyState> bodies, List<BodyBounds> bounds, List<JointState> joints,
            List<WheelReport> wheels, List<VehicleReport> vehicles, List<AssemblyStateReport> states,
            List<AttachmentReport> attachments, List<CouplingState> couplings, List<ThrusterReport> thrusters,
            List<BogieReport> bogies,
            List<LegReport> legs,
            List<SurfaceReport> surfaces,
            List<EnvelopeReport> envelopes,
            List<TrackReport> tracks,
            List<ThermalReport> thermals,
            List<WakeReport> wakes,
            List<AssemblyStateReport> walkers,
            ImpactReport.Section impacts,
            PartDamageReport.Section damage) {}

    /**
     * Lit les {@code state_count} états de {@code SIM_OUT}, depuis le schéma 1 leurs emprises
     * (ADR-120), depuis le schéma 2 les états des joints (ADR-151 D7), depuis le schéma 3 ceux des
     * roues (ADR-159 D9), depuis le schéma 4 ceux des motopropulseurs (ADR-163 D1), puis relâche (R-322).
     *
     * <p>Les emprises suivent les états, au même rang, et la section des joints les emprises.
     * Chacune n'est lue que si l'en-tête annonce un schéma qui la contient <strong>et</strong> si
     * le tampon la couvre : un natif antérieur dégrade en liste vide, il ne fait pas lire au-delà
     * de sa charge.
     */
    private SimOut readSimOut(int count) {
        ByteBuffer buffer = NativeBridge.acquire(context, BufferKinds.SIM_OUT, 0);
        if (buffer == null) {
            return new SimOut(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    ImpactReport.Section.EMPTY, PartDamageReport.Section.EMPTY);
        }
        int generation = buffer.getInt(GENERATION_OFFSET);
        int schema = buffer.getInt(SCHEMA_OFFSET);
        List<BodyState> bodies = new ArrayList<>(count);
        List<BodyBounds> bounds = List.of();
        List<JointState> joints = List.of();
        List<WheelReport> wheels = List.of();
        List<VehicleReport> vehicles = List.of();
        List<AssemblyStateReport> states = List.of();
        List<AttachmentReport> attachments = List.of();
        List<CouplingState> couplings = List.of();
        List<ThrusterReport> thrusters = List.of();
        List<BogieReport> bogies = List.of();
        List<LegReport> legs = List.of();
        List<SurfaceReport> surfaces = List.of();
        List<EnvelopeReport> envelopes = List.of();
        List<TrackReport> tracks = List.of();
        List<ThermalReport> thermals = List.of();
        List<WakeReport> wakes = List.of();
        List<AssemblyStateReport> walkers = List.of();
        ImpactReport.Section impacts = ImpactReport.Section.EMPTY;
        PartDamageReport.Section damage = PartDamageReport.Section.EMPTY;
        long available = Math.max(0, buffer.capacity() - BufferKinds.HEADER_BYTES);
        if ((long) count * BodyState.BYTES <= available) {
            for (int i = 0; i < count; i++) {
                bodies.add(BodyState.decode(buffer, BufferKinds.HEADER_BYTES + i * BodyState.BYTES));
            }
            long withBounds = (long) count * (BodyState.BYTES + BodyBounds.BYTES);
            if (schema >= BOUNDS_SINCE_SCHEMA && withBounds <= available) {
                int boundsAt = BufferKinds.HEADER_BYTES + count * BodyState.BYTES;
                List<BodyBounds> read = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    read.add(BodyBounds.decode(buffer, boundsAt + i * BodyBounds.BYTES));
                }
                bounds = read;
                if (schema >= JOINTS_SINCE_SCHEMA) {
                    int jointsAt = BufferKinds.HEADER_BYTES + count * (BodyState.BYTES + BodyBounds.BYTES);
                    int jointBytes = JointState.bytes(schema);
                    joints = JointState.decodeSection(buffer, jointsAt, jointBytes);
                    if (schema >= WHEELS_SINCE_SCHEMA) {
                        int wheelsAt = jointsAt + JointState.SECTION_HEADER_BYTES + joints.size() * jointBytes;
                        int wheelBytes = WheelReport.bytes(schema);
                        wheels = WheelReport.decodeSection(buffer, wheelsAt, wheelBytes,
                                schema >= WheelReport.MATERIALS_SINCE_SCHEMA,
                                schema >= WheelReport.RETRACTIONS_SINCE_SCHEMA);
                        if (schema >= VEHICLES_SINCE_SCHEMA) {
                            int vehiclesAt = wheelsAt + WheelReport.SECTION_HEADER_BYTES + wheels.size() * wheelBytes;
                            vehicles = VehicleReport.decodeSection(buffer, vehiclesAt);
                            if (schema >= STATES_SINCE_SCHEMA) {
                                // ADR-168 D1 : l'état complet des assemblies exportées.
                                int statesAt = vehiclesAt + VehicleReport.SECTION_HEADER_BYTES
                                        + vehicles.size() * VehicleReport.BYTES;
                                states = AssemblyStateReport.decodeSection(buffer, statesAt);
                                if (schema >= ATTACHMENTS_SINCE_SCHEMA) {
                                    // ADR-171 D6 : les attaches.
                                    int attachmentsAt = statesAt + AssemblyStateReport.sectionBytes(states);
                                    attachments = AttachmentReport.decodeSection(buffer, attachmentsAt);
                                    if (schema >= COUPLINGS_SINCE_SCHEMA) {
                                        // ADR-201 D2 : les couplages.
                                        int couplingsAt = attachmentsAt + AttachmentReport.SECTION_HEADER_BYTES
                                                + attachments.size() * AttachmentReport.BYTES;
                                        couplings = CouplingState.decodeSection(buffer, couplingsAt);
                                        if (schema >= THRUSTERS_SINCE_SCHEMA) {
                                            // ADR-204 D3 : les propulseurs.
                                            int thrustersAt = couplingsAt + CouplingState.SECTION_HEADER_BYTES
                                                    + couplings.size() * CouplingState.BYTES;
                                            thrusters = ThrusterReport.decodeSection(buffer, thrustersAt);
                                            if (schema >= ENVIRONMENT_SINCE_SCHEMA) {
                                                // ADR-204 D5 : la part immergée de chaque corps, au rang de son état.
                                                int environmentAt = thrustersAt + ThrusterReport.SECTION_HEADER_BYTES
                                                        + thrusters.size() * ThrusterReport.BYTES;
                                                bodies = BodyState.withEnvironment(buffer, environmentAt, bodies);
                                                if (schema >= BOGIES_SINCE_SCHEMA) {
                                                    // ADR-218 D10 : les bogies suivent les environnements.
                                                    int bogiesAt = environmentAt + BodyState.ENVIRONMENT_HEADER_BYTES
                                                            + count * BodyState.ENVIRONMENT_BYTES;
                                                    bogies = BogieReport.decodeSection(buffer, bogiesAt);
                                                    if (schema >= LEGS_SINCE_SCHEMA) {
                                                        // ADR-219 D5 : la pose des pattes suit les bogies.
                                                        int legsAt = bogiesAt + BogieReport.SECTION_HEADER_BYTES
                                                                + bogies.size() * BogieReport.BYTES;
                                                        legs = LegReport.decodeSection(buffer, legsAt);
                                                        if (schema >= SURFACES_SINCE_SCHEMA
                                                                && (long) legsAt + LegReport.SECTION_HEADER_BYTES
                                                                        <= buffer.capacity()) {
                                                            // ADR-214 D4 : les surfaces à incidence suivent les pattes,
                                                            // au nombre que leur section annonce.
                                                            long legCount = Integer.toUnsignedLong(buffer.getInt(legsAt));
                                                            long surfacesAt = legsAt + LegReport.SECTION_HEADER_BYTES
                                                                    + legCount * LegReport.BYTES;
                                                            if (surfacesAt <= Integer.MAX_VALUE) {
                                                                surfaces = SurfaceReport.decodeSection(buffer,
                                                                        (int) surfacesAt);
                                                                envelopes = envelopesAfter(buffer, surfacesAt);
                                                                if (schema >= TRACKS_SINCE_SCHEMA) {
                                                                    tracks = tracksAfter(buffer, surfacesAt);
                                                                }
                                                                thermals = schema >= THERMALS_SINCE_SCHEMA
                                                                        ? thermalsAfter(buffer, surfacesAt) : List.of();
                                                                wakes = schema >= WAKES_SINCE_SCHEMA
                                                                        ? wakesAfter(buffer, surfacesAt) : List.of();
                                                                walkers = schema >= WALKERS_SINCE_SCHEMA
                                                                        ? walkersAfter(buffer, surfacesAt) : List.of();
                                                                if (schema >= IMPACTS_SINCE_SCHEMA) {
                                                                    impacts = impactsAfter(buffer, surfacesAt);
                                                                }
                                                                if (schema >= DAMAGE_SINCE_SCHEMA) {
                                                                    damage = damageAfter(buffer, surfacesAt);
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        NativeBridge.release(context, BufferKinds.SIM_OUT, generation);
        return new SimOut(bodies, bounds, joints, wheels, vehicles, states, attachments, couplings, thrusters, bogies,
                legs, surfaces, envelopes, tracks, thermals, wakes, walkers, impacts, damage);
    }

    /**
     * {@return les enveloppes plus légères que l'air (ADR-214 D7), dont la section suit celle des surfaces à incidence
     * au nombre que celle-ci annonce} Vide si le tampon s'arrête avant : un natif qui ne l'écrit pas n'en a pas.
     *
     * @param buffer {@code SIM_OUT}
     * @param surfacesAt l'octet où commence la section des surfaces
     */
    static List<EnvelopeReport> envelopesAfter(ByteBuffer buffer, long surfacesAt) {
        if (surfacesAt + SurfaceReport.SECTION_HEADER_BYTES > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt((int) surfacesAt));
        long at = surfacesAt + SurfaceReport.SECTION_HEADER_BYTES + count * SurfaceReport.BYTES;
        if (at + EnvelopeReport.SECTION_HEADER_BYTES > buffer.capacity() || at > Integer.MAX_VALUE) {
            return List.of();
        }
        return EnvelopeReport.decodeSection(buffer, (int) at);
    }

    /**
     * {@return les chenilles (ADR-217 D6), dont la section suit celle des enveloppes, au nombre que chaque section
     * annonce} Vide si le tampon s'arrête avant : un natif qui ne l'écrit pas n'en a pas.
     *
     * @param buffer {@code SIM_OUT}
     * @param surfacesAt l'octet où commence la section des surfaces
     */
    static List<TrackReport> tracksAfter(ByteBuffer buffer, long surfacesAt) {
        long at = tracksAt(buffer, surfacesAt);
        if (at < 0 || at + TrackReport.SECTION_HEADER_BYTES > buffer.capacity()) {
            return List.of();
        }
        return TrackReport.decodeSection(buffer, (int) at);
    }

    /**
     * {@return les températures du moteur et des propulseurs (ADR-214 D6), dont la section suit celle des chenilles}
     * Vide si le tampon s'arrête avant : un natif qui ne l'écrit pas n'en a pas (l'appelant a jugé le schéma 21).
     *
     * @param buffer {@code SIM_OUT}
     * @param surfacesAt l'octet où commence la section des surfaces
     */
    static List<ThermalReport> thermalsAfter(ByteBuffer buffer, long surfacesAt) {
        long at = thermalsAt(buffer, surfacesAt);
        if (at < 0 || at + ThermalReport.SECTION_HEADER_BYTES > buffer.capacity()) {
            return List.of();
        }
        return ThermalReport.decodeSection(buffer, (int) at);
    }

    /**
     * {@return les sillages que subissent les véhicules éveillés (ADR-214 D8), dont la section suit celle des températures}
     * Vide si le tampon s'arrête avant : un natif qui ne l'écrit pas n'en a pas (l'appelant a jugé le schéma 22).
     *
     * @param buffer {@code SIM_OUT}
     * @param surfacesAt l'octet où commence la section des surfaces
     */
    static List<WakeReport> wakesAfter(ByteBuffer buffer, long surfacesAt) {
        long at = wakesAt(buffer, surfacesAt);
        if (at < 0 || at + WakeReport.SECTION_HEADER_BYTES > buffer.capacity()) {
            return List.of();
        }
        return WakeReport.decodeSection(buffer, (int) at);
    }

    /**
     * {@return l'état de chaque marcheur éveillé (ADR-219 D8), dont la section suit celle des sillages} Vide si le tampon
     * s'arrête avant : un natif qui ne l'écrit pas n'en a pas (l'appelant a jugé le schéma 23).
     *
     * @param buffer {@code SIM_OUT}
     * @param surfacesAt l'octet où commence la section des surfaces
     */
    static List<AssemblyStateReport> walkersAfter(ByteBuffer buffer, long surfacesAt) {
        long at = walkersAt(buffer, surfacesAt);
        return at < 0 ? List.of() : AssemblyStateReport.decodeSection(buffer, (int) at);
    }

    /**
     * {@return les impacts du tick (ADR-235 D9), dont la section suit celle des marcheurs, à la taille que chaque entrée
     * annonce} Section vide si le tampon s'arrête avant (l'appelant a jugé le schéma 25).
     *
     * @param buffer {@code SIM_OUT}
     * @param surfacesAt l'octet où commence la section des surfaces
     */
    static ImpactReport.Section impactsAfter(ByteBuffer buffer, long surfacesAt) {
        long at = impactsAt(buffer, surfacesAt);
        return at < 0 ? ImpactReport.Section.EMPTY : ImpactReport.decodeSection(buffer, (int) at);
    }

    /**
     * {@return la santé des parts que C-35 a changées (ADR-236 D7), dont la section suit celle des impacts} Section vide si
     * le tampon s'arrête avant (l'appelant a jugé le schéma 26).
     *
     * @param buffer {@code SIM_OUT}
     * @param surfacesAt l'octet où commence la section des surfaces
     */
    static PartDamageReport.Section damageAfter(ByteBuffer buffer, long surfacesAt) {
        long impacts = impactsAt(buffer, surfacesAt);
        if (impacts < 0 || impacts + ImpactReport.SECTION_HEADER_BYTES > buffer.capacity()) {
            return PartDamageReport.Section.EMPTY;
        }
        long at = impacts + ImpactReport.SECTION_HEADER_BYTES
                + Integer.toUnsignedLong(buffer.getInt((int) impacts)) * ImpactReport.BYTES;
        return at > Integer.MAX_VALUE ? PartDamageReport.Section.EMPTY
                : PartDamageReport.decodeSection(buffer, (int) at);
    }

    /** {@return l'octet où commence la section des impacts, ou -1 si le tampon s'arrête avant} */
    private static long impactsAt(ByteBuffer buffer, long surfacesAt) {
        long walkersAt = walkersAt(buffer, surfacesAt);
        if (walkersAt < 0) {
            return -1;
        }
        List<AssemblyStateReport> walkers = walkersAfter(buffer, surfacesAt);
        // Une section de marcheurs illisible se rend vide : ce qui la suit n'a plus de place connue.
        if (walkersAt + AssemblyStateReport.SECTION_HEADER_BYTES > buffer.capacity()
                || walkers.size() != Integer.toUnsignedLong(buffer.getInt((int) walkersAt))) {
            return -1;
        }
        long at = walkersAt + AssemblyStateReport.sectionBytes(walkers);
        return at > Integer.MAX_VALUE ? -1 : at;
    }

    /** {@return l'octet où commence la section des marcheurs, ou -1 si le tampon s'arrête avant} */
    private static long walkersAt(ByteBuffer buffer, long surfacesAt) {
        long wakesAt = wakesAt(buffer, surfacesAt);
        if (wakesAt < 0 || wakesAt + WakeReport.SECTION_HEADER_BYTES > buffer.capacity()) {
            return -1;
        }
        long wakes = Integer.toUnsignedLong(buffer.getInt((int) wakesAt));
        long at = wakesAt + WakeReport.SECTION_HEADER_BYTES + wakes * WakeReport.BYTES;
        return at > Integer.MAX_VALUE ? -1 : at;
    }

    /** {@return l'octet où commence la section des sillages, ou -1 si le tampon s'arrête avant} */
    private static long wakesAt(ByteBuffer buffer, long surfacesAt) {
        long thermalsAt = thermalsAt(buffer, surfacesAt);
        if (thermalsAt < 0 || thermalsAt + ThermalReport.SECTION_HEADER_BYTES > buffer.capacity()) {
            return -1;
        }
        long thermals = Integer.toUnsignedLong(buffer.getInt((int) thermalsAt));
        long at = thermalsAt + ThermalReport.SECTION_HEADER_BYTES + thermals * ThermalReport.BYTES;
        return at > Integer.MAX_VALUE ? -1 : at;
    }

    /** {@return l'octet où commence la section des chenilles, ou -1 si le tampon s'arrête avant} */
    private static long tracksAt(ByteBuffer buffer, long surfacesAt) {
        if (surfacesAt + SurfaceReport.SECTION_HEADER_BYTES > buffer.capacity()) {
            return -1;
        }
        long surfaces = Integer.toUnsignedLong(buffer.getInt((int) surfacesAt));
        long envelopesAt = surfacesAt + SurfaceReport.SECTION_HEADER_BYTES + surfaces * SurfaceReport.BYTES;
        if (envelopesAt + EnvelopeReport.SECTION_HEADER_BYTES > buffer.capacity() || envelopesAt > Integer.MAX_VALUE) {
            return -1;
        }
        long envelopes = Integer.toUnsignedLong(buffer.getInt((int) envelopesAt));
        long at = envelopesAt + EnvelopeReport.SECTION_HEADER_BYTES + envelopes * EnvelopeReport.BYTES;
        return at > Integer.MAX_VALUE ? -1 : at;
    }

    /** {@return l'octet où commence la section des températures, ou -1 si le tampon s'arrête avant} */
    private static long thermalsAt(ByteBuffer buffer, long surfacesAt) {
        long tracksAt = tracksAt(buffer, surfacesAt);
        if (tracksAt < 0 || tracksAt + TrackReport.SECTION_HEADER_BYTES > buffer.capacity()) {
            return -1;
        }
        long tracks = Integer.toUnsignedLong(buffer.getInt((int) tracksAt));
        long at = tracksAt + TrackReport.SECTION_HEADER_BYTES + tracks * TrackReport.BYTES;
        return at > Integer.MAX_VALUE ? -1 : at;
    }

    /** Réutilisé à chaque lecture de la tôle : le plus grand bloc que le natif écrive. */
    private final byte[] followScratch = new byte[FollowBlock.MAX_BYTES];

    /**
     * Relit ce que la tôle d'une assembly emporte (CAP-124, ADR-242 D3) : une traversée de la frontière, qui ne rend que
     * l'en-tête quand rien n'a changé depuis {@code since}.
     *
     * @param index index du handle de l'assembly
     * @param generation génération du handle
     * @param since la version lue en dernier, ou 0
     * @return le bloc, ou {@code null} si rien ne suit la tôle de cette assembly, ou si le natif a rendu un bloc illisible
     */
    public FollowBlock followOf(int index, int generation, int since) {
        int length = NativeBridge.readFollow(
                context, NativeBridge.deformAssembly(index, generation), since, followScratch);
        return length < 0 || length > followScratch.length ? null : FollowBlock.decode(followScratch, length);
    }

    /** Lit les {@code event_count} événements d'{@code EVENTS}, puis relâche (R-322). */
    private List<PhysicsEvent> readEvents(int count) {
        ByteBuffer buffer = NativeBridge.acquire(context, BufferKinds.EVENTS, 0);
        if (buffer == null) {
            return List.of();
        }
        int generation = buffer.getInt(GENERATION_OFFSET);
        List<PhysicsEvent> events = new ArrayList<>(count);
        int available = Math.max(0, buffer.capacity() - BufferKinds.HEADER_BYTES);
        if (count * PhysicsEvent.BYTES <= available) {
            for (int i = 0; i < count; i++) {
                events.add(PhysicsEvent.decode(buffer, BufferKinds.HEADER_BYTES + i * PhysicsEvent.BYTES));
            }
        }
        NativeBridge.release(context, BufferKinds.EVENTS, generation);
        return events;
    }
}
