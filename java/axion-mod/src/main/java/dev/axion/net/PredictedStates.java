package dev.axion.net;

import dev.axion.definition.EnergySpec;
import dev.axion.physics.BodyBounds;
import dev.axion.physics.BodyState;
import dev.axion.physics.BodyStateFlags;
import dev.axion.physics.CollectResult;
import dev.axion.physics.VehicleReport;
import dev.axion.physics.WheelReport;
import dev.axion.seat.VehicleInput;
import java.util.ArrayList;
import java.util.List;

/**
 * L'état d'un pas du monde prédit, mis en {@link AssemblyState} pour le rendu (ADR-168, 6c-C) : ce que le serveur
 * envoie dans ses snapshots, tiré du même {@code SIM_OUT} et par les mêmes règles — le corps racine pose l'assembly,
 * les autres corps en poses relatives à lui (ADR-151 D8), l'union de leurs emprises (ADR-120), les roues dans l'ordre
 * de la definition (ADR-159 D9), le motopropulseur avec l'entrée tenue (ADR-163 D1).
 */
public final class PredictedStates {

    private PredictedStates() {
        throw new AssertionError("non instanciable");
    }

    /**
     * {@return l'état de l'assembly à ce pas ; {@code null} si le pas ne rapporte pas son corps racine — endormie, ou
     * collecte en échec — ou si sa pose n'est pas finie}
     *
     * @param result la collecte du pas
     * @param handle le rang du handle de l'assembly
     * @param generation sa génération
     * @param rootNode le node de son corps racine
     * @param input l'entrée tenue au pas, bornée
     * @param variables les variables de contenu à porter, celles reçues du serveur
     */
    public static AssemblyState of(CollectResult result, int handle, int generation, int rootNode, VehicleInput input,
            AssemblyState.VariableValues variables) {
        return of(result, handle, generation, rootNode, input, variables, EnergySpec.NONE);
    }

    /**
     * {@return l'état de l'assembly à ce pas, l'énergie du véhicule rapportée à ses capacités (ADR-176 D3)}
     *
     * @param result la collecte du pas
     * @param handle le rang du handle de l'assembly
     * @param generation sa génération
     * @param rootNode le node de son corps racine
     * @param input l'entrée tenue au pas, bornée
     * @param variables les variables de contenu à porter, celles reçues du serveur
     * @param energy ce que la definition déclare de réservoir et de batterie
     */
    public static AssemblyState of(CollectResult result, int handle, int generation, int rootNode, VehicleInput input,
            AssemblyState.VariableValues variables, EnergySpec energy) {
        return of(result, handle, generation, rootNode, input, variables, energy, 0f);
    }

    /**
     * {@return l'état de l'assembly à ce pas, l'énergie et le mouillé du véhicule compris (ADR-176 D3, D5)}
     *
     * @param result la collecte du pas
     * @param handle le rang du handle de l'assembly
     * @param generation sa génération
     * @param rootNode le node de son corps racine
     * @param input l'entrée tenue au pas, bornée
     * @param variables les variables de contenu à porter, celles reçues du serveur
     * @param energy ce que la definition déclare de réservoir et de batterie
     * @param wet le mouillé que le serveur a envoyé : le client ne lit pas la pluie, il le reçoit
     */
    public static AssemblyState of(CollectResult result, int handle, int generation, int rootNode, VehicleInput input,
            AssemblyState.VariableValues variables, EnergySpec energy, float wet) {
        List<BodyState> states = result.bodies();
        List<Integer> own = new ArrayList<>();
        int root = -1;
        for (int i = 0; i < states.size(); i++) {
            BodyState state = states.get(i);
            if (state.handleIndex() != handle || state.handleGeneration() != generation) {
                continue;
            }
            own.add(i);
            if (root < 0 && state.node() == rootNode) {
                root = i;
            }
        }
        if (root < 0) {
            return null;
        }
        BodyState body = states.get(root);
        double[] p = body.position();
        float[] q = body.rotation();
        List<AssemblyState.Body> others = new ArrayList<>(own.size());
        for (int rank : own) {
            if (rank != root) {
                BodyState other = states.get(rank);
                others.add(AssemblyState.Body.relative(other.node(), p, q, other.position(), other.rotation()));
            }
        }
        BodyBounds bounds = result.bounds().size() == states.size()
                ? BodyBounds.union(states, result.bounds(), own, p) : null;
        boolean bounded = bounds != null && bounds.isPlausible();
        try {
            return AssemblyState.of(p, q, body.linearVelocity(), body.angularVelocity(),
                            bounded ? bounds.min() : null, bounded ? bounds.max() : null,
                            (body.flags() & BodyStateFlags.SLEEPING) != 0)
                    .with(others, AssemblyState.JointBits.NONE)
                    .withWheels(wheels(result.wheels(), handle, generation))
                    .withVehicle(vehicle(result.vehicles(), result.thrusters(), handle, generation, input, energy, wet))
                    .withVariables(variables);
        } catch (IllegalArgumentException notFinite) {
            return null;
        }
    }

    /**
     * {@return les pattes d'une assembly à ce pas du monde prédit (ADR-219 D8), vide si le pas n'en rapporte pas} Le
     * véhicule prédit se dessine avec les siennes, sans attendre le serveur.
     *
     * @param result la collecte du pas
     * @param handle le rang du handle de l'assembly
     * @param generation sa génération
     * @param material le rang du matériau d'un index que le natif rapporte ({@code AxionRuntime.physicsMaterialRank})
     */
    public static List<LegsMessage.Leg> legs(CollectResult result, int handle, int generation,
            java.util.function.IntUnaryOperator material) {
        List<LegsMessage.Leg> legs = new ArrayList<>();
        for (dev.axion.physics.LegReport leg : result.legs()) {
            if (leg.handleIndex() == handle && leg.handleGeneration() == generation
                    && leg.index() < LegsMessage.MAX_LEGS) {
                legs.add(new LegsMessage.Leg(leg.index(), leg.flags(), leg.phase(), leg.gait(), leg.points(),
                        leg.target(), material.applyAsInt(leg.material())));
            }
        }
        return legs;
    }

    /**
     * {@return les corps et les joints d'une assembly à ce pas du monde prédit (ADR-204 D5)} : ce que le natif prédit en
     * rapporte, comme au serveur — pose, vitesses, contact avec le monde et immersion de chaque corps, position, vitesse,
     * force, couple et bits de chaque joint. Un corps que le pas ne rapporte pas manque ; un joint non rapporté (son
     * assembly dort) est inconnu.
     *
     * @param result la collecte du pas
     * @param handle le rang du handle de l'assembly
     * @param generation sa génération
     * @param rootNode le node de son corps racine
     * @param bodyNodes le node de chaque corps déclaré ({@code Motion.bodyNodes})
     * @param jointCount le nombre de joints déclarés
     */
    public static dev.axion.render.Motion motion(CollectResult result, int handle, int generation, int rootNode,
            int[] bodyNodes, int jointCount) {
        List<dev.axion.render.Motion.Body> bodies = new ArrayList<>(bodyNodes.length);
        float ground = 0f;
        float fluid = 0f;
        for (int rank = 0; rank < bodyNodes.length; rank++) {
            bodies.add(null);
        }
        for (BodyState state : result.bodies()) {
            if (state.handleIndex() != handle || state.handleGeneration() != generation) {
                continue;
            }
            boolean grounded = (state.flags() & BodyStateFlags.TOUCHING_GROUND) != 0;
            boolean wet = (state.flags() & BodyStateFlags.IN_FLUID) != 0;
            ground = Math.max(ground, grounded ? 1f : 0f);
            fluid = Math.max(fluid, wet ? 1f : 0f);
            for (int rank = 0; rank < bodyNodes.length; rank++) {
                boolean match = rank == 0 ? state.node() == rootNode : state.node() == bodyNodes[rank];
                if (match && bodies.get(rank) == null) {
                    bodies.set(rank, new dev.axion.render.Motion.Body(state.position().clone(),
                            state.rotation().clone(), state.linearVelocity().clone(), state.angularVelocity().clone(),
                            grounded ? 1f : 0f, wet ? 1f : 0f, state.immersion()));
                }
            }
        }
        List<dev.axion.render.Motion.Joint> joints = new ArrayList<>(jointCount);
        for (int rank = 0; rank < jointCount; rank++) {
            joints.add(null);
        }
        for (dev.axion.physics.JointState joint : result.joints()) {
            if (joint.handleIndex() == handle && joint.handleGeneration() == generation && joint.index() < jointCount) {
                joints.set(joint.index(), new dev.axion.render.Motion.Joint(joint.position(), joint.velocity(),
                        joint.force(), joint.torque(), joint.flags() & (AssemblyState.JointBits.BROKEN
                                | AssemblyState.JointBits.JAMMED)));
            }
        }
        return new dev.axion.render.Motion(bodies, joints, ground, fluid);
    }

    /**
     * {@return l'état de chaque surface à incidence de l'assembly que le pas a rapporté, au rang de sa definition (ADR-214
     * D4)} ; un rang sans rapport est nul.
     *
     * @param result le résultat du pas
     * @param handle l'index du handle de l'assembly
     * @param generation la génération de son handle
     */
    public static List<dev.axion.physics.SurfaceReport> surfaceReports(CollectResult result, int handle,
            int generation) {
        List<dev.axion.physics.SurfaceReport> placed = new java.util.ArrayList<>();
        for (dev.axion.physics.SurfaceReport report : result.surfaces()) {
            if (report.handleIndex() == handle && report.handleGeneration() == generation
                    && report.index() < dev.axion.render.Motion.MAX_SURFACES) {
                while (placed.size() <= report.index()) {
                    placed.add(null);
                }
                placed.set(report.index(), report);
            }
        }
        return placed;
    }

    /**
     * {@return l'état de chaque enveloppe plus légère que l'air de l'assembly que le pas a rapporté, au rang de sa
     * definition (ADR-214 D7)} ; un rang sans rapport est nul.
     *
     * @param result le résultat du pas
     * @param handle l'index du handle de l'assembly
     * @param generation la génération de son handle
     */
    public static List<dev.axion.physics.EnvelopeReport> envelopeReports(CollectResult result, int handle,
            int generation) {
        List<dev.axion.physics.EnvelopeReport> placed = new java.util.ArrayList<>();
        for (dev.axion.physics.EnvelopeReport report : result.envelopes()) {
            if (report.handleIndex() == handle && report.handleGeneration() == generation
                    && report.index() < dev.axion.render.Motion.MAX_ENVELOPES) {
                while (placed.size() <= report.index()) {
                    placed.add(null);
                }
                placed.set(report.index(), report);
            }
        }
        return placed;
    }

    /**
     * {@return la température du moteur et de chaque propulseur de l'assembly que le pas a rapportée, au rang : 0 le
     * moteur, {@code 1 + n} le propulseur {@code n} (ADR-214 D6)} ; un rang sans rapport est nul.
     *
     * @param result le résultat du pas
     * @param handle l'index du handle de l'assembly
     * @param generation la génération de son handle
     */
    public static List<dev.axion.physics.ThermalReport> thermalReports(CollectResult result, int handle,
            int generation) {
        List<dev.axion.physics.ThermalReport> placed = new java.util.ArrayList<>();
        for (dev.axion.physics.ThermalReport report : result.thermals()) {
            if (report.handleIndex() == handle && report.handleGeneration() == generation
                    && report.index() < dev.axion.render.Motion.MAX_THERMALS) {
                while (placed.size() <= report.index()) {
                    placed.add(null);
                }
                placed.set(report.index(), report);
            }
        }
        return placed;
    }

    /**
     * {@return la réduction de traînée que le pas a rapportée pour l'assembly (ADR-214 D8), de 0 à 1 ; {@code NaN} sans
     * rapport}
     *
     * @param result le résultat du pas
     * @param handle l'index du handle de l'assembly
     * @param generation la génération de son handle
     */
    public static float wakeReduction(CollectResult result, int handle, int generation) {
        for (dev.axion.physics.WakeReport report : result.wakes()) {
            if (report.handleIndex() == handle && report.handleGeneration() == generation) {
                return report.reduction();
            }
        }
        return Float.NaN;
    }

    /**
     * {@return les rapports des bogies d'une assembly dans une collecte, au rang de la definition} ; un rang sans rapport
     * est nul (ADR-218 D10).
     *
     * @param result la collecte du monde prédit
     * @param handle le rang du handle de l'assembly
     * @param generation sa génération
     */
    public static List<dev.axion.physics.BogieReport> bogieReports(CollectResult result, int handle, int generation) {
        List<dev.axion.physics.BogieReport> placed = new java.util.ArrayList<>();
        for (dev.axion.physics.BogieReport report : result.bogies()) {
            if (report.handleIndex() == handle && report.handleGeneration() == generation
                    && report.index() < dev.axion.render.Motion.MAX_BOGIES) {
                while (placed.size() <= report.index()) {
                    placed.add(null);
                }
                placed.set(report.index(), report);
            }
        }
        return placed;
    }

    /**
     * {@return les rapports des chenilles d'une assembly dans une collecte, au rang de la definition} ; un rang sans
     * rapport est nul (ADR-217 D6).
     *
     * @param result la collecte du monde prédit
     * @param handle le rang du handle de l'assembly
     * @param generation sa génération
     */
    public static List<dev.axion.physics.TrackReport> trackReports(CollectResult result, int handle, int generation) {
        List<dev.axion.physics.TrackReport> placed = new java.util.ArrayList<>();
        for (dev.axion.physics.TrackReport report : result.tracks()) {
            if (report.handleIndex() == handle && report.handleGeneration() == generation
                    && report.index() < dev.axion.render.Motion.MAX_TRACKS) {
                while (placed.size() <= report.index()) {
                    placed.add(null);
                }
                placed.set(report.index(), report);
            }
        }
        return placed;
    }

    /**
     * {@return le rapport du véhicule d'une assembly dans une collecte, {@code null} sans} : un véhicule endormi n'en a
     * pas (ADR-215 D7).
     *
     * @param result la collecte du monde prédit
     * @param handle le rang du handle de l'assembly
     * @param generation sa génération
     */
    public static VehicleReport vehicleReport(CollectResult result, int handle, int generation) {
        for (VehicleReport report : result.vehicles()) {
            if (report.handleIndex() == handle && report.handleGeneration() == generation) {
                return report;
            }
        }
        return null;
    }

    private static AssemblyState.Wheels wheels(List<WheelReport> reports, int handle, int generation) {
        int count = 0;
        for (WheelReport wheel : reports) {
            if (wheel.handleIndex() == handle && wheel.handleGeneration() == generation && wheel.index() >= 0
                    && wheel.index() < AssemblyState.Wheels.MAX_WHEELS) {
                count = Math.max(count, wheel.index() + 1);
            }
        }
        if (count == 0) {
            return AssemblyState.Wheels.NONE;
        }
        float[] compression = new float[count];
        float[] spin = new float[count];
        float[] steer = new float[count];
        boolean[] ground = new boolean[count];
        float[] wear = new float[count];
        float[] retraction = new float[count];
        for (WheelReport wheel : reports) {
            if (wheel.handleIndex() == handle && wheel.handleGeneration() == generation && wheel.index() >= 0
                    && wheel.index() < count) {
                compression[wheel.index()] = wheel.compression();
                spin[wheel.index()] = wheel.spinSpeed();
                steer[wheel.index()] = wheel.steerAngle();
                ground[wheel.index()] = wheel.onGround();
                wear[wheel.index()] = wheel.wear();
                retraction[wheel.index()] = wheel.retraction();
            }
        }
        return AssemblyState.Wheels.of(compression, spin, steer, ground, wear, retraction);
    }

    private static AssemblyState.Vehicle vehicle(List<VehicleReport> reports,
            List<dev.axion.physics.ThrusterReport> thrusters, int handle, int generation, VehicleInput input,
            EnergySpec energy, float wet) {
        for (VehicleReport report : reports) {
            if (report.handleIndex() == handle && report.handleGeneration() == generation) {
                float[] ratios = new float[EnergySpec.MAX_STORES];
                for (int slot = 0; slot < ratios.length; slot++) {
                    ratios[slot] = ratio(report.store(slot), energy.capacity(slot));
                }
                // ADR-204 D6 : le niveau signé de chaque propulseur que la prédiction a fait pousser.
                int count = 0;
                for (dev.axion.physics.ThrusterReport thruster : thrusters) {
                    if (thruster.handleIndex() == handle && thruster.handleGeneration() == generation) {
                        count = Math.max(count, Math.min(thruster.index() + 1, AssemblyState.Vehicle.MAX_THRUSTERS));
                    }
                }
                float[] levels = new float[count];
                float[] rpms = new float[count];
                for (dev.axion.physics.ThrusterReport thruster : thrusters) {
                    if (thruster.handleIndex() == handle && thruster.handleGeneration() == generation
                            && thruster.index() < count) {
                        levels[thruster.index()] = thruster.thrust() < 0f ? -thruster.level() : thruster.level();
                        rpms[thruster.index()] = thruster.rpm();
                    }
                }
                return AssemblyState.Vehicle.of(report.rpm(), report.load(), report.gear(), report.flags(),
                        input.throttle(), input.brake(), report.steer(), input.handbrake(), ratios, wet,
                        report.motors(), levels, input.pitch(), input.roll(), input.yaw(),
                        dev.axion.physics.ThrusterReport.shaftRpm(rpms));
            }
        }
        return AssemblyState.Vehicle.NONE;
    }

    /** {@return une quantité sur sa capacité, dans [0, 1] ; 0 sans capacité (ADR-176 D3)} */
    public static float ratio(float amount, float capacity) {
        return capacity > 0f ? Math.max(0f, Math.min(1f, amount / capacity)) : 0f;
    }
}
