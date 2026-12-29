package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.api.physics.PhysicsService;
import dev.axion.api.physics.RayExclusion;
import dev.axion.api.physics.RayHit;
import dev.axion.asset.DefinitionCompiler;
import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.bridge.NativeBridge;
import dev.axion.definition.Definition;
import dev.axion.definition.PartNodes;
import dev.axion.diag.JavaMetrics;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.physics.BoxRay;
import dev.axion.physics.QueryBudget;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Le rayon d'un mod contre les assemblies (ADR-191 D5, {@code AxionApi.physics()}) : au serveur, contre les colliders
 * simulés de chaque assembly que le segment peut atteindre ({@code axion_assembly_raycast}) ; au client, qui n'a pas de
 * simulation des autres, contre les colliders de leur definition posés là où il les connaît, une boîte de 0,2 mm jouant
 * le rayon ({@code axion_collide_box_definition}).
 */
final class AssemblyRays {

    /** Demi-côté de la boîte qui joue le rayon chez le client, en blocs : 0,1 mm. */
    private static final double HALF = 1.0e-4;

    /** La marge autour d'une emprise, celle de la collision. */
    private static final double MARGIN = 0.25;

    /** Le service que {@code AxionApi.physics()} rend. */
    static final PhysicsService SERVICE = new PhysicsService() {
        @Override
        public Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded) {
            return cast(level, from, to, excluded, RayExclusion.ASSEMBLY);
        }

        @Override
        public Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded, RayExclusion exclusion) {
            return cast(level, from, to, excluded, Objects.requireNonNull(exclusion, "exclusion"));
        }

        @Override
        public java.util.List<dev.axion.api.physics.BoxHit> overlap(Level level, AABB box, Assembly excluded) {
            return AssemblyBoxQueries.overlap(level, box, excluded);
        }

        @Override
        public Optional<dev.axion.api.physics.BoxHit> sweep(Level level, AABB box, Vec3 motion, Assembly excluded) {
            return AssemblyBoxQueries.sweep(level, box, motion, excluded);
        }

        @Override
        public DistanceScaleSetting distanceScale(Level level) {
            Objects.requireNonNull(level, "level");
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                return new DistanceScaleSetting(DistanceScale.NONE, DistanceScaleSetting.Source.NONE);
            }
            return runtime.distanceScales().setting(level.dimension().location().toString());
        }

        @Override
        public void setDistanceScale(ResourceKey<Level> dimension, DistanceScale scale) {
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(scale, "scale");
            AuthoritativeThread.require();
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                throw new IllegalStateException("setDistanceScale : AXION n'est pas démarré");
            }
            runtime.distanceScales().setApi(dimension.location().toString(), scale);
        }

        @Override
        public dev.axion.api.physics.DimensionEnvironmentSetting environment(Level level) {
            Objects.requireNonNull(level, "level");
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                return dev.axion.api.physics.DimensionEnvironmentSetting.NONE;
            }
            String dimension = level.dimension().location().toString();
            if (level.isClientSide()) {
                // Au client, l'environnement que le serveur a annoncé, pour la dimension qu'il nomme.
                return runtime.clientEnvironment().announced(dimension);
            }
            return runtime.environments().setting(dimension);
        }

        @Override
        public void setEnvironment(ResourceKey<Level> dimension, dev.axion.api.physics.DimensionEnvironment environment) {
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(environment, "environment");
            AuthoritativeThread.require();
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                throw new IllegalStateException("setEnvironment : AXION n'est pas démarré");
            }
            runtime.environments().setApi(dimension.location().toString(), environment);
        }

        @Override
        public dev.axion.api.physics.FluidDensitySetting fluidDensity(
                net.minecraft.resources.ResourceLocation fluidType) {
            Objects.requireNonNull(fluidType, "fluidType");
            net.minecraftforge.fluids.FluidType type = fluidTypeOf(fluidType);
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                return new dev.axion.api.physics.FluidDensitySetting(type.getDensity(),
                        dev.axion.api.physics.FluidDensitySetting.Source.FLUID_TYPE);
            }
            dev.axion.physics.FluidDensityTable table =
                    net.minecraftforge.fml.util.thread.EffectiveSide.get().isClient()
                            ? runtime.clientFluidDensities()
                            : runtime.fluidDensities();
            return table.setting(fluidType.toString(), type.getDensity());
        }

        @Override
        public void setFluidDensity(net.minecraft.resources.ResourceLocation fluidType,
                java.util.OptionalDouble density) {
            Objects.requireNonNull(fluidType, "fluidType");
            Objects.requireNonNull(density, "density");
            if (density.isPresent()) {
                dev.axion.api.physics.FluidDensitySetting.check(density.getAsDouble());
            }
            AuthoritativeThread.require();
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                throw new IllegalStateException("setFluidDensity : AXION n'est pas démarré");
            }
            fluidTypeOf(fluidType);
            runtime.fluidDensities().set(dev.axion.api.physics.FluidDensitySetting.Source.API, fluidType.toString(),
                    density.isPresent() ? density.getAsDouble() : null);
        }

        @Override
        public dev.axion.api.physics.DimensionSpeedCap dimensionSpeedCap(Level level) {
            Objects.requireNonNull(level, "level");
            AxionRuntime runtime = RuntimeAccess.get();
            return runtime == null ? dev.axion.api.physics.DimensionSpeedCap.DEFAULT
                    : runtime.speedCaps().cap(level.dimension().location().toString());
        }

        @Override
        public void setDimensionSpeedCap(ResourceKey<Level> dimension, java.util.OptionalDouble metresPerSecond) {
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(metresPerSecond, "metresPerSecond");
            AuthoritativeThread.require();
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                throw new IllegalStateException("setDimensionSpeedCap : AXION n'est pas démarré");
            }
            runtime.speedCaps().setApi(dimension.location().toString(), metresPerSecond);
        }

        @Override
        public dev.axion.api.physics.DimensionTerrain dimensionTerrain(Level level) {
            Objects.requireNonNull(level, "level");
            AxionRuntime runtime = RuntimeAccess.get();
            return runtime == null ? dev.axion.api.physics.DimensionTerrain.DEFAULT
                    : runtime.terrains().terrain(level.dimension().location().toString());
        }

        @Override
        public void setDimensionTerrain(ResourceKey<Level> dimension,
                java.util.Optional<dev.axion.api.physics.DimensionTerrain.Terrain> terrain) {
            Objects.requireNonNull(dimension, "dimension");
            Objects.requireNonNull(terrain, "terrain");
            AuthoritativeThread.require();
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                throw new IllegalStateException("setDimensionTerrain : AXION n'est pas démarré");
            }
            runtime.terrains().setApi(dimension.location().toString(), terrain.orElse(null));
        }

        @Override
        public dev.axion.api.physics.EnvironmentZones environmentZones(ResourceKey<Level> dimension) {
            Objects.requireNonNull(dimension, "dimension");
            AuthoritativeThread.require();
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                throw new IllegalStateException("environmentZones : AXION n'est pas démarré");
            }
            dev.axion.api.physics.EnvironmentZones view = runtime.zones().view(dimension.location().toString());
            // Chaque appel de la vue se fait au fil du serveur, comme l'obtenir.
            return new dev.axion.api.physics.EnvironmentZones() {
                @Override
                public void put(dev.axion.api.physics.EnvironmentZone zone) {
                    AuthoritativeThread.require();
                    view.put(Objects.requireNonNull(zone, "zone"));
                }

                @Override
                public boolean remove(String id) {
                    AuthoritativeThread.require();
                    return view.remove(Objects.requireNonNull(id, "id"));
                }

                @Override
                public java.util.List<dev.axion.api.physics.EnvironmentZone> zones() {
                    return view.zones();
                }
            };
        }

        @Override
        public dev.axion.api.physics.EnvironmentSample environmentAt(Level level, Vec3 position) {
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(position, "position");
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                throw new UnsupportedOperationException("environmentAt : AXION n'est pas démarré");
            }
            String dimension = level.dimension().location().toString();
            dev.axion.physics.EnvironmentTable.Resolved environment;
            long tick;
            if (level.isClientSide()) {
                environment = runtime.clientEnvironment().effective(dimension);
                if (environment == null) {
                    throw new UnsupportedOperationException("environmentAt : le serveur n'a encore rien annoncé");
                }
                tick = -1;
            } else {
                environment = runtime.environmentOf(dimension);
                tick = level.getServer() == null ? -1 : level.getServer().getTickCount();
            }
            return environment.sample(position.x, position.y, position.z, tick);
        }
    };

    /** {@return le type de fluide de cet identifiant} @throws IllegalArgumentException s'il n'existe pas */
    private static net.minecraftforge.fluids.FluidType fluidTypeOf(net.minecraft.resources.ResourceLocation id) {
        net.minecraftforge.fluids.FluidType type =
                net.minecraftforge.registries.ForgeRegistries.FLUID_TYPES.get().getValue(id);
        if (type == null || !id.equals(net.minecraftforge.registries.ForgeRegistries.FLUID_TYPES.get().getKey(type))) {
            throw new IllegalArgumentException("fluidType : aucun type de fluide « " + id + " »");
        }
        return type;
    }

    /** Le budget des rayons de chaque côté, le serveur d'abord (ADR-193 D3). */
    private static final QueryBudget[] BUDGETS = {budget(), budget()};

    private AssemblyRays() {}

    private static QueryBudget budget() {
        return new QueryBudget(JavaMetrics.GLOBAL.budget("budgets.query_ns_per_tick", "ns"));
    }

    /** {@return le budget des rayons de ce côté} */
    static QueryBudget budgetOf(boolean client) {
        return BUDGETS[client ? 1 : 0];
    }

    /** {@return le tick qui compte les rayons de ce monde} */
    static long budgetTick(Level level) {
        return level instanceof ServerLevel server ? server.getServer().getTickCount() : level.getGameTime();
    }

    /** {@return {@code budgets.query_ns_per_tick}, {@code 0} sans limite ou avant que la configuration soit lue} */
    static long limit() {
        AxionRuntime runtime = RuntimeAccess.get();
        BootstrapOutcome outcome = runtime == null ? null : runtime.outcome();
        return outcome == null || !outcome.isReady() ? 0 : outcome.config().getInt("budgets.query_ns_per_tick");
    }

    /** Un impact contre une assembly : le corps, le collider dans ce corps, la distance, le point et la normale. */
    record Touch(int body, int collider, double distance, Vec3 point, Vec3 normal) {}

    /** {@link PhysicsService#raycast(Level, Vec3, Vec3, Assembly, RayExclusion)}. */
    private static Optional<RayHit> cast(Level level, Vec3 from, Vec3 to, Assembly excluded, RayExclusion exclusion) {
        Objects.requireNonNull(level, "level");
        requireFinite(from, "from");
        requireFinite(to, "to");
        boolean client = level.isClientSide();
        if (client) {
            AuthoritativeThread.requireClient();
        } else {
            AuthoritativeThread.require();
        }
        Vec3 motion = to.subtract(from);
        double length = motion.length();
        if (!(length > 0.0)) {
            return Optional.empty();
        }
        // ADR-193 D3 : le budget du tick épuisé, ce rayon ne teste que les boîtes.
        QueryBudget budget = budgetOf(client);
        long tick = budgetTick(level);
        long limit = limit();
        boolean boxes = budget.exhausted(tick, limit);
        // Qui le lance, lu avant de compter : le chercher n'est pas à sa charge.
        String caller = CallingMod.id().orElse("");
        long started = System.nanoTime();
        Optional<RayHit> hit = trace(level, from, to, excluded, exclusion, boxes);
        budget.spend(tick, System.nanoTime() - started, limit, caller, boxes);
        return hit;
    }

    /**
     * Le rayon de {@code /axion raycast} : exact, au serveur, hors du budget des mods — un diagnostic ne le consomme pas.
     */
    static Optional<RayHit> probe(ServerLevel level, Vec3 from, Vec3 to, Assembly excluded) {
        AuthoritativeThread.require();
        if (!(to.subtract(from).length() > 0.0)) {
            return Optional.empty();
        }
        return trace(level, from, to, excluded, RayExclusion.ENSEMBLE, false);
    }

    private static Optional<RayHit> trace(Level level, Vec3 from, Vec3 to, Assembly excluded, RayExclusion exclusion,
            boolean boxes) {
        boolean client = level.isClientSide();
        Vec3 motion = to.subtract(from);
        Set<UUID> through = through(level, excluded, exclusion);
        AxionEntity touched = null;
        Touch best = null;
        for (AxionEntity assembly : AssemblyIndex.near(level, new AABB(from, to).inflate(MARGIN))) {
            if (through.contains(assembly.getUUID())) {
                continue;
            }
            AABB reach = assembly.getBoundingBox().inflate(MARGIN);
            if (!reach.contains(from) && reach.clip(from, to).isEmpty()) {
                continue;
            }
            Touch touch = boxes ? boxed(assembly, from, to) : client
                    ? posed(assembly, from, motion) : simulated(assembly, from, motion);
            if (touch != null && (best == null || touch.distance() < best.distance())) {
                best = touch;
                touched = assembly;
            }
        }
        if (best == null) {
            return Optional.empty();
        }
        return Optional.of(boxes
                ? new RayHit(ForgeAxionApi.view(touched), best.point(), best.normal(), best.distance(), Optional.empty(),
                        Optional.empty(), true)
                : describe(touched, best));
    }

    /** {@return les assemblies que le rayon traverse : l'exclue, et son ensemble quand il le faut (ADR-193 D2)} */
    private static Set<UUID> through(Level level, Assembly excluded, RayExclusion exclusion) {
        if (excluded == null) {
            return Set.of();
        }
        if (exclusion == RayExclusion.ASSEMBLY) {
            return Set.of(excluded.id());
        }
        Set<UUID> through = new HashSet<>();
        through.add(excluded.id());
        for (AxionEntity assembly : AssemblyIndex.all(level)) {
            if (!assembly.getUUID().equals(excluded.id())) {
                continue;
            }
            if (level.isClientSide()) {
                assembly.clientEnsemble().forEach(member -> through.add(member.getUUID()));
            } else if (AttachmentRuntime.current() != null) {
                through.addAll(AttachmentRuntime.current().ensemble(assembly));
            }
        }
        return through;
    }

    /** {@return l'impact contre les colliders simulés d'une assembly, au serveur, ou {@code null}} */
    static Touch simulated(AxionEntity assembly, Vec3 from, Vec3 motion) {
        double length = motion.length();
        Vec3 direction = motion.scale(1.0 / length);
        double[] ray = {from.x, from.y, from.z, direction.x, direction.y, direction.z, length};
        double[] out = new double[NativeBridge.RAY_OUTPUT];
        int code = AxionEntities.rays().cast(AssemblyRuntime.handleIndexOf(assembly), AssemblyRuntime.GENERATION, ray,
                out);
        if (code != NativeBridge.OK || out[0] < 0) {
            return null;
        }
        // Parti de l'intérieur d'une forme : la même réponse des deux côtés.
        Vec3 normal = out[2] > 0.0 ? new Vec3(out[6], out[7], out[8]) : direction.reverse();
        return new Touch((int) out[0], (int) out[1], out[2], new Vec3(out[3], out[4], out[5]), normal);
    }

    /** {@return l'impact contre la boîte englobante d'une assembly, ou {@code null}} (mode approché, ADR-193 D3) */
    private static Touch boxed(AxionEntity assembly, Vec3 from, Vec3 to) {
        return BoxRay.cast(assembly.getBoundingBox(), from, to)
                .map(hit -> new Touch(-1, -1, hit.distance(), hit.point(), hit.normal()))
                .orElse(null);
    }

    /** {@return l'impact contre les colliders de l'assembly posés là où elle est connue, ou {@code null}} */
    static Touch posed(AxionEntity assembly, Vec3 from, Vec3 motion) {
        return posed(assembly, assembly.collisionPoses(), from, motion);
    }

    /** {@return l'impact contre les colliders de l'assembly à ces poses de ses corps, ou {@code null}} */
    static Touch posed(AxionEntity assembly, double[] poses, Vec3 from, Vec3 motion) {
        long key = assembly.collisionKey();
        if (key == 0L || poses == null) {
            return null;
        }
        int count = poses.length / NativeBridge.COLLIDE_POSE;
        double[] input = {from.x - HALF, from.y - HALF, from.z - HALF, from.x + HALF, from.y + HALF, from.z + HALF,
            motion.x, motion.y, motion.z};
        double[] out = new double[NativeBridge.COLLIDE_OUTPUT];
        AxionEntities.Collider collider = AxionEntities.collider(assembly);
        // Le balayage laisse sortir une boîte déjà dedans : le départ à l'intérieur se juge d'abord.
        if (collider.collide(key, NativeBridge.COLLIDE_PENETRATION, poses, count, input, out)
                == NativeBridge.OK && out[0] > 0.5) {
            return new Touch((int) out[1], (int) out[6], 0.0, from, motion.normalize().reverse());
        }
        if (collider.collide(key, NativeBridge.COLLIDE_SWEEP, poses, count, input, out)
                != NativeBridge.OK || out[0] <= 0.5) {
            return null;
        }
        Vec3 point = from.add(motion.scale(out[2]));
        return new Touch((int) out[1], (int) out[6], out[2] * motion.length(), point, new Vec3(out[3], out[4], out[5]));
    }

    /** {@return l'impact tel qu'un mod le lit : l'assembly, le node porteur et la pièce} */
    static RayHit describe(AxionEntity assembly, Touch touch) {
        Optional<String> node = Optional.empty();
        Optional<String> part = Optional.empty();
        DefinitionCompiler.Summary summary = assembly.summaryHeld();
        if (summary != null) {
            int carrier = summary.anatomy().carrier(touch.body(), touch.collider());
            List<String> names = AxionEntities.nodeNames(assembly.definitionId()).orElse(List.of());
            if (carrier >= 0 && carrier < names.size()) {
                node = Optional.of(names.get(carrier)).filter(name -> !name.isEmpty());
            }
            Definition definition = assembly.document();
            if (definition != null) {
                part = PartNodes.partOf(definition.root(), summary.anatomy(), names, carrier);
            }
        }
        return new RayHit(ForgeAxionApi.view(assembly), touch.point(), touch.normal(), touch.distance(), node, part);
    }

    private static void requireFinite(Vec3 value, String name) {
        Objects.requireNonNull(value, name);
        if (!Double.isFinite(value.x) || !Double.isFinite(value.y) || !Double.isFinite(value.z)) {
            throw new IllegalArgumentException(name + " : point non fini " + value);
        }
    }
}
