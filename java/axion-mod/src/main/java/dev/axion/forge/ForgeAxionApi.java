package dev.axion.forge;

import dev.axion.api.ApiVersion;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.AnimationControl;
import dev.axion.api.assembly.AssemblyService;
import dev.axion.api.assembly.CustomData;
import dev.axion.api.assembly.Modifier;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.assembly.Transform;
import dev.axion.api.assembly.Variables;
import dev.axion.api.content.ContentQuery;
import dev.axion.api.content.DefinitionRef;
import dev.axion.definition.DefinitionRegistry;
import dev.axion.entity.AssemblySpawns;
import dev.axion.lifecycle.AxionRuntime;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * Le fournisseur d'{@link AxionApi} (ADR-162 D1), déclaré à {@code ServiceLoader} par
 * {@code META-INF/services/dev.axion.api.AxionApi}.
 *
 * <p>Il ne rend que ce que le moteur fait vraiment : la version de l'API, le service des assemblies, qui passe
 * par le même chemin que {@code /axion spawn} (definition vérifiée, entité créée, liée, ajoutée au monde), et la lecture
 * du contenu chargé (ADR-166 D2).
 */
public final class ForgeAxionApi implements AxionApi {

    private final AssemblyService assemblies = new Assemblies();
    private final ContentQuery content = new Content();

    /** Constructeur public, exigé par {@code ServiceLoader}. */
    public ForgeAxionApi() {}

    @Override
    public ApiVersion version() {
        return ApiVersion.CURRENT;
    }

    @Override
    public AssemblyService assemblies() {
        return assemblies;
    }

    @Override
    public ContentQuery content() {
        return content;
    }

    @Override
    public Optional<ItemStack> vehicleItem(String definitionId) {
        java.util.Objects.requireNonNull(definitionId, "definitionId");
        return dev.axion.content.VehicleCatalog.find(AxionEntities.definitions(), definitionId)
                .map(entry -> VehicleItem.stack(entry.id()));
    }

    @Override
    public dev.axion.api.RuntimeState state() {
        return dev.axion.diag.RuntimeStates.of(RuntimeAccess.get()).state();
    }

    @Override
    public java.util.List<dev.axion.api.StateCause> stateCauses() {
        return dev.axion.diag.RuntimeStates.of(RuntimeAccess.get()).causes();
    }

    @Override
    public dev.axion.api.physics.PhysicsService physics() {
        return AssemblyRays.SERVICE;
    }

    @Override
    public dev.axion.api.damage.DamageService damage() {
        return ForgeDamageService.INSTANCE;
    }

    @Override
    public dev.axion.api.quality.QualityProfile quality() {
        return QualityNotices.profile();
    }

    @Override
    public dev.axion.api.quality.QualityForceResult forceQuality(String modId, String subsystem, int level) {
        return QualityNotices.force(modId, subsystem, level);
    }

    @Override
    public dev.axion.api.diag.Diagnostics diagnostics() {
        return DIAGNOSTICS;
    }

    /** ADR-191 D2 : l'historique des erreurs du processus et l'export des métriques, lus à l'appel. */
    private static final dev.axion.api.diag.Diagnostics DIAGNOSTICS = new dev.axion.api.diag.Diagnostics() {
        @Override
        public java.util.List<dev.axion.api.diag.ErrorReport> recentErrors() {
            return dev.axion.diag.ErrorHistory.GLOBAL.recent().stream()
                    .map(entry -> new dev.axion.api.diag.ErrorReport(entry.time(), entry.code(), entry.message(),
                            entry.modId()))
                    .toList();
        }

        @Override
        public Optional<dev.axion.api.diag.MetricReading> metric(String name) {
            java.util.Objects.requireNonNull(name, "name");
            AxionRuntime runtime = RuntimeAccess.get();
            return runtime == null ? Optional.empty()
                    : dev.axion.diag.MetricsReport.read(runtime.metricsJson(), name);
        }
    };

    /**
     * ADR-166 D2 : le registre effectif des definitions — celles que leur compilation a refusées en sont retirées —,
     * lu tel qu'il est à l'appel. Avant le chargement d'un monde, il est vide.
     */
    private static final class Content implements ContentQuery {

        private static DefinitionRegistry registry() {
            AxionRuntime runtime = RuntimeAccess.get();
            return runtime == null ? DefinitionRegistry.empty() : runtime.definitions();
        }

        @Override
        public boolean isLoaded(String definitionId) {
            return registry().get(definitionId).isPresent();
        }

        @Override
        public Optional<String> refusal(String definitionId) {
            return registry().refusal(definitionId);
        }

        @Override
        public Set<String> definitions() {
            return Set.copyOf(registry().ids());
        }

        @Override
        public Optional<dev.axion.api.content.DefinitionDescription> describe(String definitionId) {
            AxionRuntime runtime = RuntimeAccess.get();
            return registry().get(definitionId).map(definition -> dev.axion.definition.ContentDescriptions.describe(
                    definition, dev.axion.definition.ContentDescriptions.presence(
                            runtime == null || runtime.assets() == null
                                    ? null : runtime.assets().entry(definition.assetKey()))));
        }

        @Override
        public java.util.List<dev.axion.api.content.RegistryEntry> materials() {
            return dev.axion.definition.ContentDescriptions.materials(registry().physicsMaterials());
        }

        @Override
        public java.util.List<dev.axion.api.content.RegistryEntry> tires() {
            return dev.axion.definition.ContentDescriptions.tires(registry().tires());
        }

        @Override
        public java.util.List<dev.axion.api.content.CollisionGroup> collisionGroups() {
            return dev.axion.definition.ContentDescriptions.collisionGroups(registry().collisionGroups());
        }

        @Override
        public java.util.List<dev.axion.api.content.DefinitionSection> sections(String definitionId, String modId) {
            java.util.Objects.requireNonNull(modId, "modId");
            return registry().get(definitionId)
                    .map(definition -> dev.axion.definition.DefinitionSections.of(definition, modId))
                    .orElse(java.util.List.of());
        }
    }

    /** Le service des assemblies. */
    private static final class Assemblies implements AssemblyService {

        @Override
        public Assembly spawn(Level level, DefinitionRef def, Vec3 pos, Quaternionf rot) {
            AuthoritativeThread.require();
            if (!(level instanceof ServerLevel server)) {
                throw new IllegalStateException("une assembly n'apparaît que dans un monde du serveur");
            }
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null || runtime.outcome() == null) {
                throw new IllegalStateException("AXION n'est pas chargé");
            }
            AssemblySpawns.Decision decision = AssemblySpawns.check(
                    runtime.definitions(),
                    def.id().toString(),
                    1,
                    runtime.outcome().config().getInt("limits.max_spawn_per_command"));
            if (!decision.accepted()) {
                throw new IllegalArgumentException("definition " + def.id() + " : " + decision.refusal());
            }
            AssemblyCeiling.refusal(server, 1, AssemblyCeiling.limit(runtime)).ifPresent(full -> {
                throw new IllegalStateException("definition " + def.id() + " : " + full);
            });
            AxionEntity entity = AxionEntities.ASSEMBLY.get().create(server);
            if (entity == null) {
                throw new IllegalStateException("l'entité d'assembly n'a pas pu être construite");
            }
            entity.moveTo(pos.x, pos.y, pos.z, 0f, 0f);
            entity.setBodyRotation(rot.x, rot.y, rot.z, rot.w);
            entity.bind(decision.definition());
            if (!server.addFreshEntity(entity)) {
                throw new IllegalStateException("le monde refuse l'entité de " + def.id());
            }
            return new View(entity);
        }

        @Override
        public Assembly spawn(Level level, DefinitionRef def, Vec3 pos, Quaternionf rot,
                dev.axion.api.assembly.Launch launch) {
            AuthoritativeThread.require();
            java.util.Objects.requireNonNull(launch, "launch");
            if (!(launch.carrier().entity() instanceof AxionEntity carrier) || carrier.isRemoved()
                    || carrier.level() != level) {
                throw new IllegalArgumentException("le porteur d'un lancer est une assembly de ce monde");
            }
            Assembly spawned = spawn(level, def, pos, rot);
            AxionEntity born = (AxionEntity) spawned.entity();
            dev.axion.api.assembly.Transform at = launch.carrier().transform();
            org.joml.Vector3f local = new org.joml.Vector3f((float) launch.point().x, (float) launch.point().y,
                    (float) launch.point().z).rotate(at.rotation());
            double[] velocity = dev.axion.physics.PointVelocity.at(
                    components(launch.carrier().linearVelocity()), components(launch.carrier().angularVelocity()),
                    new double[] {0.0, 0.0, 0.0}, new double[] {local.x, local.y, local.z});
            born.imposeVelocity(
                    new float[] {(float) (velocity[0] + launch.boost().x), (float) (velocity[1] + launch.boost().y),
                            (float) (velocity[2] + launch.boost().z)},
                    new float[] {(float) launch.carrier().angularVelocity().x,
                            (float) launch.carrier().angularVelocity().y, (float) launch.carrier().angularVelocity().z});
            if (launch.release().excludesCollision()) {
                born.requestPairExclusion(carrier, launch.release());
            }
            return spawned;
        }

        private static double[] components(Vec3 vector) {
            return new double[] {vector.x, vector.y, vector.z};
        }

        @Override
        public Optional<Assembly> byEntity(Entity e) {
            return e instanceof AxionEntity entity ? Optional.of(new View(entity)) : Optional.empty();
        }

        @Override
        public Collection<Assembly> inRange(Level level, Vec3 center, double radius) {
            AABB box = new AABB(center, center).inflate(radius);
            double squared = radius * radius;
            List<Assembly> found = level.getEntitiesOfClass(AxionEntity.class, box,
                            entity -> entity.position().distanceToSqr(center) <= squared)
                    .stream().map(entity -> (Assembly) new View(entity)).toList();
            return found;
        }

        @Override
        public Optional<Assembly> byId(java.util.UUID id) {
            java.util.Objects.requireNonNull(id, "id");
            AuthoritativeThread.require();
            net.minecraft.server.MinecraftServer server =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (server == null) {
                throw new IllegalStateException("byId : pas de serveur (R-1755)");
            }
            for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
                if (level.getEntity(id) instanceof AxionEntity entity && !entity.isRemoved()) {
                    return Optional.of(new View(entity));
                }
            }
            return Optional.empty();
        }

        @Override
        public Collection<Assembly> all(Level level) {
            java.util.Objects.requireNonNull(level, "level");
            if (!(level instanceof net.minecraft.server.level.ServerLevel server)) {
                throw new IllegalStateException("all : les assemblies s'énumèrent au serveur (R-1755)");
            }
            AuthoritativeThread.require();
            List<Assembly> found = new java.util.ArrayList<>();
            for (net.minecraft.world.entity.Entity entity : server.getAllEntities()) {
                if (entity instanceof AxionEntity assembly && !assembly.isRemoved()) {
                    found.add(new View(assembly));
                }
            }
            return found;
        }
    }

    /**
     * Les variables d'une assembly vues par l'API (ADR-163 D2) : une fenêtre sur celles de son entité, lues et écrites
     * sur le thread autoritatif ; une écriture se signe « API ».
     */
    /** L'état des nodes d'une assembly vu par un mod (ADR-190 D5) : les actions d'ADR-174 D3, par nom. */
    private record NodesView(AxionEntity entity) implements dev.axion.api.assembly.Nodes {

        private java.util.Map<String, Integer> named() {
            AuthoritativeThread.require();
            return entity.namedNodes();
        }

        private int index(String node) {
            Integer index = named().get(java.util.Objects.requireNonNull(node, "node"));
            if (index == null) {
                throw new IllegalArgumentException("node « " + node + " » que le modèle de " + entity.definitionId()
                        + " n'a pas" + (entity.namedNodes().isEmpty() ? ", ou pas encore compilé" : ""));
            }
            return index;
        }

        private dev.axion.net.NodeStates.State state(String node) {
            int index = index(node);
            return entity.nodeStates().of(index);
        }

        private void change(java.util.function.Function<dev.axion.net.NodeStates, dev.axion.net.NodeStates> change,
                int... nodes) {
            dev.axion.net.NodeStates current = entity.nodeStates();
            dev.axion.net.NodeStates changed;
            try {
                changed = change.apply(current);
            } catch (IllegalArgumentException full) {
                // Les arguments sont vérifiés avant : ne reste que le plafond, des nodes ou des causes d'un node.
                throw new IllegalStateException("au plus " + dev.axion.net.NodeStates.MAX
                        + " nodes d'une assembly portent un état changé, et " + dev.axion.entity.NodeCauses.MAX
                        + " causes par node : " + full.getMessage(), full);
            }
            entity.setNodeStates(changed);
            java.util.Optional<String> author = CallingMod.id();
            for (int node : nodes) {
                if (node >= 0) {
                    entity.noteNodeAuthor(node, author);
                }
            }
        }

        @Override
        public java.util.List<String> names() {
            return java.util.List.copyOf(named().keySet());
        }

        @Override
        public boolean isHidden(String node) {
            dev.axion.net.NodeStates.State state = state(node);
            return state != null && state.hidden();
        }

        @Override
        public java.util.OptionalDouble emissive(String node) {
            dev.axion.net.NodeStates.State state = state(node);
            return state == null || Float.isNaN(state.emissive()) ? java.util.OptionalDouble.empty()
                    : java.util.OptionalDouble.of(state.emissive());
        }

        @Override
        public java.util.Optional<Vec3> color(String node) {
            dev.axion.net.NodeStates.State state = state(node);
            float[] color = state == null ? null : state.color();
            return color == null ? java.util.Optional.empty()
                    : java.util.Optional.of(new Vec3(color[0], color[1], color[2]));
        }

        @Override
        public java.util.Optional<String> swappedWith(String node) {
            dev.axion.net.NodeStates.State state = state(node);
            if (state == null || state.swapped() < 0) {
                return java.util.Optional.empty();
            }
            return named().entrySet().stream().filter(entry -> entry.getValue() == state.swapped())
                    .map(java.util.Map.Entry::getKey).findFirst();
        }

        @Override
        public void hide(String node) {
            hide(node, CallingMod.cause());
        }

        @Override
        public void show(String node) {
            int index = index(node);
            String cause = CallingMod.cause();
            change(states -> states.show(index, cause), index);
        }

        @Override
        public void hide(String node, String cause) {
            int index = index(node);
            dev.axion.entity.NodeCauses.check(cause);
            change(states -> states.hide(index, cause), index);
        }

        @Override
        public void show(String node, String cause) {
            int index = index(node);
            dev.axion.entity.NodeCauses.check(cause);
            change(states -> states.release(index, cause), index);
        }

        @Override
        public java.util.List<String> hiddenBy(String node) {
            int index = index(node);
            return entity.nodeStates().causes(index);
        }

        @Override
        public void swapMesh(String node, String with) {
            int index = index(node);
            int replacement = with == null ? -1 : index(with);
            if (replacement == index) {
                throw new IllegalArgumentException("un node ne se remplace pas par lui-même ; sans remplaçant,"
                        + " l'original revient");
            }
            String cause = CallingMod.cause();
            change(states -> states.swapped(index, replacement, cause), index, replacement);
        }

        @Override
        public void setEmissive(String node, double value) {
            int index = index(node);
            if (!(value >= 0.0 && value <= dev.axion.net.NodeStates.MAX_EMISSIVE)) {
                throw new IllegalArgumentException("l'émission est un nombre de 0 à "
                        + dev.axion.net.NodeStates.MAX_EMISSIVE + " : " + value);
            }
            change(states -> states.material(index, (float) value, null), index);
        }

        @Override
        public void setColor(String node, Vec3 rgb) {
            int index = index(node);
            java.util.Objects.requireNonNull(rgb, "rgb");
            for (double channel : new double[] {rgb.x, rgb.y, rgb.z}) {
                if (!(channel >= 0.0 && channel <= dev.axion.net.NodeStates.MAX_TINT)) {
                    throw new IllegalArgumentException("chaque composante de la teinte va de 0 à "
                            + dev.axion.net.NodeStates.MAX_TINT + " : " + rgb);
                }
            }
            float[] color = {(float) rgb.x, (float) rgb.y, (float) rgb.z};
            change(states -> states.material(index, Float.NaN, color), index);
        }
    }

    private record VariablesView(AxionEntity entity) implements Variables {

        private dev.axion.entity.AssemblyVariables held() {
            AuthoritativeThread.require();
            return entity.variables();
        }

        private int index(String name) {
            dev.axion.entity.AssemblyVariables held = held();
            int index = held == null ? -1 : held.declared().indexOf(name);
            if (index < 0) {
                throw new IllegalArgumentException("variable « " + name + " » que la definition "
                        + entity.definitionId() + " ne déclare pas" + (held == null ? ", ou pas encore compilée" : ""));
            }
            return index;
        }

        @Override
        public java.util.List<String> names() {
            dev.axion.entity.AssemblyVariables held = held();
            return held == null ? java.util.List.of()
                    : held.declared().declared().stream().map(dev.axion.definition.Variables.Variable::name).toList();
        }

        @Override
        public boolean has(String name) {
            dev.axion.entity.AssemblyVariables held = held();
            return held != null && held.declared().indexOf(name) >= 0;
        }

        @Override
        public double get(String name) {
            int index = index(name);
            requireAssembly(index, name);
            return held().get(index);
        }

        @Override
        public boolean perSeat(String name) {
            return held().declared().get(index(name)).perSeat();
        }

        @Override
        public double get(String name, String seat) {
            int index = index(name);
            return held().get(index, seat(index, name, seat));
        }

        @Override
        public void set(String name, String seat, double value) {
            int index = index(name);
            held().set(index, seat(index, name, seat), value, "API");
        }

        /** ADR-174 D2 : une variable par siège se lit et s'écrit à un siège nommé. */
        private void requireAssembly(int index, String name) {
            if (held().declared().get(index).perSeat()) {
                throw new IllegalArgumentException("variable par siège « " + name + " » : nommer le siège");
            }
        }

        private int seat(int index, String name, String seat) {
            dev.axion.entity.AssemblyVariables held = held();
            if (!held.declared().get(index).perSeat()) {
                throw new IllegalArgumentException("variable « " + name + " » : de l'assembly, pas par siège");
            }
            int rank = held.seats().indexOf(seat);
            if (rank < 0) {
                throw new IllegalArgumentException("siège « " + seat + " » que la definition " + entity.definitionId()
                        + " ne déclare pas");
            }
            return rank;
        }

        @Override
        public boolean getBoolean(String name) {
            return get(name) != 0.0;
        }

        @Override
        public void set(String name, double value) {
            int index = index(name);
            requireAssembly(index, name);
            held().set(index, value, "API");
        }

        @Override
        public void setBoolean(String name, boolean value) {
            set(name, value ? 1.0 : 0.0);
        }
    }

    /**
     * Les paramètres d'une assembly vus par l'API (ADR-167) : une fenêtre sur ceux de son entité, lus et écrits sur le
     * thread autoritatif ; un modificateur posé se signe « api ».
     */
    private record ParametersView(AxionEntity entity) implements Parameters {

        /** Au serveur, sur le thread autoritatif ; au client, le miroir des snapshots (ADR-167 D8). */
        private dev.axion.entity.AssemblyParameters table() {
            if (!entity.level().isClientSide()) {
                AuthoritativeThread.require();
            }
            return entity.parameters();
        }

        /** Ce qui écrit : au serveur seulement, sur le thread autoritatif (R-1755). */
        private dev.axion.entity.AssemblyParameters writable() {
            if (entity.level().isClientSide()) {
                throw new IllegalStateException("R-1755 : au client, les paramètres d'une assembly se lisent sans"
                        + " s'écrire ; le serveur les règle");
            }
            return table();
        }

        private dev.axion.definition.Tuning.Parameter parameter(String name) {
            dev.axion.entity.AssemblyParameters table = table();
            int index = table == null ? -1 : table.tuning().indexOf(name);
            if (index < 0) {
                throw new IllegalArgumentException("paramètre « " + name + " » que l'assembly de "
                        + entity.definitionId() + " n'a pas" + (table == null ? ", ou pas encore compilée" : ""));
            }
            return table.tuning().get(index);
        }

        @Override
        public java.util.List<String> names() {
            dev.axion.entity.AssemblyParameters table = table();
            return table == null ? java.util.List.of() : table.tuning().names();
        }

        @Override
        public boolean has(String name) {
            dev.axion.entity.AssemblyParameters table = table();
            return table != null && table.tuning().indexOf(name) >= 0;
        }

        @Override
        public double base(String name) {
            return parameter(name).base();
        }

        @Override
        public double value(String name) {
            parameter(name);
            dev.axion.entity.AssemblyParameters table = table();
            return table.value(table.tuning().indexOf(name));
        }

        @Override
        public Range range(String name) {
            return parameter(name).bounds();
        }

        @Override
        public String unit(String name) {
            return parameter(name).unit();
        }

        @Override
        public void modify(Modifier modifier) {
            writable();
            parameter(modifier.parameter());
            table().modify(modifier, dev.axion.entity.AssemblyParameters.API);
        }

        @Override
        public boolean remove(String cause) {
            dev.axion.entity.AssemblyParameters table = writable();
            return table != null && table.remove(cause);
        }

        @Override
        public boolean remove(String cause, String parameter) {
            dev.axion.entity.AssemblyParameters table = writable();
            return table != null && table.remove(cause, parameter);
        }

        @Override
        public java.util.List<Applied> modifiers() {
            dev.axion.entity.AssemblyParameters table = table();
            return table == null ? java.util.List.of() : table.applied();
        }

        @Override
        public java.util.List<Applied> modifiers(String parameter) {
            return modifiers().stream().filter(applied -> applied.modifier().parameter().equals(parameter)).toList();
        }
    }

    /**
     * Le véhicule d'une assembly vu par l'API (ADR-159 D11, ADR-167 D9) : une fenêtre sur son entité. Au serveur, sur
     * le thread autoritatif ; au client, ses contrôleurs se lisent, le reste attend la prédiction (C-33).
     */
    /** Une réserve d'une assembly, vue par l'API (ADR-182 D1) : son rang tient pour la definition qu'elle a. */
    private record StoreView(AxionEntity entity, int slot, dev.axion.definition.EnergySpec.Store declared)
            implements dev.axion.api.assembly.EnergyStore {

        @Override
        public String name() {
            return declared.name();
        }

        @Override
        public Optional<net.minecraft.resources.ResourceLocation> carrier() {
            return Optional.ofNullable(declared.carrier()).map(net.minecraft.resources.ResourceLocation::tryParse);
        }

        @Override
        public double capacity() {
            return declared.capacity();
        }

        @Override
        public double amount() {
            AuthoritativeThread.require();
            return entity.storeAmount(slot);
        }

        @Override
        public double fill(net.minecraft.resources.ResourceLocation carrier, double amount) {
            AuthoritativeThread.require();
            return entity.fillStore(slot, carrier == null ? null : carrier.toString(), amount);
        }

        @Override
        public void set(double amount) {
            AuthoritativeThread.require();
            entity.setStore(slot, amount);
        }
    }

    private record VehicleView(AxionEntity entity) implements dev.axion.api.vehicle.VehicleControl {

        /** Ce qui lit l'état ou écrit : au serveur seulement, sur le thread autoritatif (R-1755). */
        private void authoritative() {
            if (entity.level().isClientSide()) {
                throw new IllegalStateException("R-1755 : au client, l'état d'un véhicule ne se lit pas encore et ne"
                        + " s'écrit pas ; le serveur le tient");
            }
            AuthoritativeThread.require();
        }

        @Override
        public dev.axion.api.vehicle.VehicleView state() {
            if (entity.level().isClientSide()) {
                // ADR-168 D6 : au client, l'état du véhicule que le joueur conduit et prédit, au début de son tick.
                dev.axion.entity.VehicleSnapshot predicted = entity.predictedView();
                if (predicted == null) {
                    throw new IllegalStateException("R-1755 : au client, seul l'état du véhicule que le joueur conduit"
                            + " et prédit se lit ; le serveur tient celui des autres");
                }
                return predicted;
            }
            authoritative();
            dev.axion.entity.VehicleSnapshot state = entity.vehicleSnapshot();
            if (state == null) {
                throw new IllegalStateException("l'assembly de " + entity.definitionId()
                        + " n'est pas encore compilée");
            }
            return state;
        }

        @Override
        public java.util.List<String> controllers() {
            if (!entity.level().isClientSide()) {
                AuthoritativeThread.require();
            }
            return entity.controllers();
        }

        @Override
        public void setWear(String wheel, double wear) {
            authoritative();
            entity.setWearByName(java.util.Objects.requireNonNull(wheel, "wheel"), wear);
        }

        @Override
        public void attach(String controller) {
            authoritative();
            entity.attachController(java.util.Objects.requireNonNull(controller, "controller"));
        }

        @Override
        public boolean detach(String controller) {
            authoritative();
            return entity.detachController(java.util.Objects.requireNonNull(controller, "controller"));
        }

        @Override
        public void drive(dev.axion.api.vehicle.DriverInput input) {
            authoritative();
            entity.drive(java.util.Objects.requireNonNull(input, "input"));
        }
    }

    /**
     * {@return la vue de l'API sur une assembly} Celle que reçoivent les écouteurs des attaches (ADR-171 D4).
     *
     * @param entity l'entité de l'assembly
     */
    static Assembly view(AxionEntity entity) {
        return new View(entity);
    }

    /** Les attaches d'une assembly (ADR-171 D4) : au serveur, sur le thread autoritatif. */
    private record AttachmentsView(AxionEntity entity) implements dev.axion.api.attach.Attachments {

        private AttachmentRuntime runtime() {
            if (entity.level().isClientSide()) {
                throw new IllegalStateException("R-1755 : les attaches se posent et se lisent au serveur");
            }
            AuthoritativeThread.require();
            AttachmentRuntime runtime = AttachmentRuntime.current();
            if (runtime == null) {
                throw new IllegalStateException("aucun serveur AXION ne tourne");
            }
            return runtime;
        }

        private static AxionEntity entityOf(Assembly other) {
            if (other.entity() instanceof AxionEntity found) {
                return found;
            }
            throw new IllegalArgumentException("l'assembly " + other.id() + " n'est pas une AxionEntity");
        }

        @Override
        public dev.axion.api.attach.AttachResult attach(String socket, Assembly other, String otherSocket,
                String kind) {
            java.util.Set<String> allowed = kind == null ? java.util.Set.of() : java.util.Set.of(kind);
            return runtime().attach(entity, socket, entityOf(other), otherSocket, allowed, ownerOf());
        }

        @Override
        public dev.axion.api.attach.AttachResult anchor(String socket, int x, int y, int z) {
            return runtime().anchor(entity, socket, new net.minecraft.core.BlockPos(x, y, z), java.util.Set.of(),
                    ownerOf());
        }

        @Override
        public boolean detach(String socket) {
            return runtime().detach(entity, socket, "detached");
        }

        @Override
        public boolean detach(String socket, dev.axion.api.attach.Release release) {
            java.util.Objects.requireNonNull(release, "release");
            return runtime().detach(entity, socket, "detached", release);
        }

        @Override
        public java.util.List<dev.axion.api.attach.Attachments.Attachment> list() {
            return runtime().list(entity);
        }

        @Override
        public boolean setWinchLength(String socket, double length) {
            return runtime().setWinchLength(entity, socket, length);
        }

        /** Le mod qui appelle n'est pas connu de l'API : « api », distinct d'un geste du joueur. */
        private static String ownerOf() {
            return "api";
        }
    }

    /** INV-03 : l'état d'une entité se lit sur le thread qui le tient. */
    private static void requireSide(AxionEntity entity) {
        if (entity.level().isClientSide()) {
            AuthoritativeThread.requireClient();
        } else {
            AuthoritativeThread.require();
        }
    }

    /** Un socket tel qu'il était à l'appel (ADR-191 D6, R-941) ; seule sa validité se relit. */
    private record SocketView(AxionEntity entity, String name, int node, dev.axion.seat.SeatPlacement.Pose pose,
            float misalignment) implements dev.axion.api.assembly.Socket {

        @Override
        public org.joml.Matrix4f worldTransform() {
            float[] r = pose.rotation();
            return new org.joml.Matrix4f()
                    .translationRotate((float) pose.x(), (float) pose.y(), (float) pose.z(),
                            new org.joml.Quaternionf(r[0], r[1], r[2], r[3]));
        }

        @Override
        public org.joml.Vector3d worldPosition() {
            return new org.joml.Vector3d(pose.x(), pose.y(), pose.z());
        }

        @Override
        public boolean isValid() {
            // R-940 : la pièce qui porte le socket détruite, ou sa tôle rompue, il n'est plus.
            return !entity.isRemoved() && !entity.carrierLost(node);
        }
    }

    /** Une assembly vue par l'API : une fenêtre sur son entité, sans état propre. */
    private record View(AxionEntity entity) implements Assembly {

        @Override
        public UUID id() {
            return entity.getUUID();
        }

        @Override
        public DefinitionRef definition() {
            return new DefinitionRef(ResourceLocation.tryParse(entity.definitionId()));
        }

        @Override
        public int revision() {
            return entity.definitionRevision();
        }

        @Override
        public double scale() {
            return entity.scale();
        }

        @Override
        public double distanceScale() {
            return entity.distanceScale();
        }

        @Override
        public void setDistanceScale(dev.axion.api.physics.DistanceScale scale, String cause) {
            entity.setOwnDistanceScale(scale, cause);
        }

        @Override
        public boolean clearDistanceScale(String cause) {
            return entity.clearOwnDistanceScale(cause);
        }

        @Override
        public java.util.Optional<dev.axion.api.physics.DistanceScale> ownDistanceScale() {
            if (!entity.level().isClientSide()) {
                AuthoritativeThread.require();
            }
            return entity.ownDistanceScale();
        }

        @Override
        public java.util.Map<String, dev.axion.api.physics.DistanceScale> distanceScaleCauses() {
            if (entity.level().isClientSide()) {
                return java.util.Map.of();
            }
            AuthoritativeThread.require();
            return java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(entity.distanceScaleCauses()));
        }

        @Override
        public dev.axion.api.physics.SpeedLimit speedLimit() {
            AxionRuntime runtime = RuntimeAccess.get();
            if (!entity.level().isClientSide()) {
                // Au serveur, la composition lit les causes et les caches de l'instance : sur le thread autoritatif.
                AuthoritativeThread.require();
            }
            if (entity.level().isClientSide() || runtime == null) {
                return new dev.axion.api.physics.SpeedLimit(entity.announcedSpeedLimit(),
                        dev.axion.api.physics.SpeedLimit.Source.DEFAULT, java.util.Map.of());
            }
            return entity.speedLimit(runtime.vehicleSpeeds(),
                    runtime.speedCaps().cap(entity.level().dimension().location().toString()).metresPerSecond());
        }

        @Override
        public void setLinearVelocity(Vec3 velocity) {
            serverSide().imposeVelocity(finiteVector(velocity, "setLinearVelocity"), null);
        }

        @Override
        public void setAngularVelocity(Vec3 velocity) {
            serverSide().imposeVelocity(null, finiteVector(velocity, "setAngularVelocity"));
        }

        @Override
        public boolean requestTrajectoryLoading(int ticks) {
            if (ticks < 1 || ticks > MAX_TRAJECTORY_LOADING_TICKS) {
                throw new IllegalArgumentException("requestTrajectoryLoading : " + ticks + " ticks, de 1 à "
                        + MAX_TRAJECTORY_LOADING_TICKS + " attendus");
            }
            AxionEntity assembly = serverSide();
            TrajectoryRuntime trajectory = TrajectoryRuntime.current();
            if (trajectory == null || !trajectory.grantsApi()) {
                return false;
            }
            assembly.leaseTrajectory(assembly.level().getGameTime() + ticks);
            return true;
        }

        @Override
        public void cancelTrajectoryLoading() {
            serverSide().releaseTrajectory();
        }

        @Override
        public boolean heldByTerrain() {
            return entity.heldByTerrain();
        }

        @Override
        public dev.axion.api.assembly.TerrainAhead terrainAhead(double horizonBlocks) {
            AxionEntity assembly = serverSide();
            if (!(horizonBlocks > 0) || horizonBlocks > MAX_TERRAIN_HORIZON) {
                throw new IllegalArgumentException("terrainAhead : " + horizonBlocks + " blocs, dans ]0 ; "
                        + MAX_TERRAIN_HORIZON + "] attendus");
            }
            TrajectoryRuntime trajectory = TrajectoryRuntime.current();
            if (trajectory == null) {
                throw new IllegalStateException("terrainAhead : le serveur ne tient pas encore ses trajectoires");
            }
            return trajectory.terrainAhead(assembly, horizonBlocks);
        }

        private static float[] finiteVector(Vec3 velocity, String what) {
            java.util.Objects.requireNonNull(velocity, what);
            return dev.axion.physics.FiniteVelocity.floats(velocity.x, velocity.y, velocity.z, what);
        }

        @Override
        public java.util.Optional<dev.axion.api.physics.MassProperties> massProperties() {
            AxionEntity assembly = serverSide();
            AxionRuntime runtime = RuntimeAccess.get();
            if (runtime == null) {
                return java.util.Optional.empty();
            }
            return runtime.assemblyMass(AssemblyRuntime.handleIndexOf(assembly), AssemblyRuntime.GENERATION)
                    .map(v -> new dev.axion.api.physics.MassProperties(v[0], new Vec3(v[1], v[2], v[3]),
                            new org.joml.Matrix3d(v[4], v[7], v[10], v[5], v[8], v[11], v[6], v[9], v[12])));
        }

        @Override
        public void forceMaxSpeed(String cause, double metresPerSecond) {
            entity.forceMaxSpeed(cause, metresPerSecond);
        }

        @Override
        public void releaseMaxSpeed(String cause) {
            entity.releaseMaxSpeed(cause);
        }

        @Override
        public void setScale(double factor) {
            serverSide().setScale(factor);
        }

        @Override
        public void setScale(double factor, String cause) {
            serverSide().setScale(factor, cause);
        }

        @Override
        public java.util.Optional<String> scaleCause() {
            return entity.level().isClientSide() ? java.util.Optional.empty()
                    : java.util.Optional.ofNullable(entity.scaleCause());
        }

        @Override
        public java.util.OptionalDouble renderDistance() {
            return entity.view().renderDistance();
        }

        @Override
        public java.util.OptionalInt lodBias() {
            return entity.view().lodBias();
        }

        @Override
        public void setRenderDistance(java.util.OptionalDouble blocks) {
            AxionEntity assembly = serverSide();
            assembly.setView(assembly.view().withRenderDistance(blocks));
        }

        @Override
        public void setLodBias(java.util.OptionalInt bias) {
            AxionEntity assembly = serverSide();
            assembly.setView(assembly.view().withLodBias(bias));
        }

        @Override
        public Transform transform() {
            return new Transform(entity.position(), entity.orientation(), new Vec3(1, 1, 1));
        }

        @Override
        public AnimationControl animation() {
            return entity.animation();
        }

        @Override
        public CustomData customData() {
            return entity.customData();
        }

        @Override
        public dev.axion.api.assembly.Nodes nodes() {
            return new NodesView(entity);
        }

        @Override
        public java.util.Collection<String> socketNames() {
            requireSide(entity);
            return entity.sockets().sockets().stream().map(dev.axion.definition.SocketTable.Spec::name).toList();
        }

        @Override
        public java.util.Optional<dev.axion.api.assembly.Socket> socket(String name) {
            java.util.Objects.requireNonNull(name, "name");
            requireSide(entity);
            return entity.sockets().named(name).flatMap(spec -> {
                dev.axion.seat.SeatPlacement.Pose pose = entity.level().isClientSide()
                        ? entity.nodePoseAt(spec.node(), entity.renderPose(AxionEntities.clientPartialTick()))
                        : entity.nodePose(spec.node());
                return java.util.Optional.ofNullable(pose)
                        .map(found -> new SocketView(entity, spec.name(), spec.node(), found,
                                entity.socketMisalignment(spec.node())));
            });
        }

        @Override
        public Variables variables() {
            return new VariablesView(entity);
        }

        @Override
        public Parameters parameters() {
            return new ParametersView(entity);
        }

        @Override
        public Vec3 linearVelocity() {
            return serverSide().currentVelocity(false);
        }

        @Override
        public Vec3 angularVelocity() {
            return serverSide().currentVelocity(true);
        }

        @Override
        public void applyImpulse(Vec3 impulse, Vec3 worldPoint) {
            java.util.Objects.requireNonNull(impulse, "impulse");
            if (!finite(impulse) || worldPoint != null && !finite(worldPoint)) {
                throw new IllegalArgumentException("impulsion ou point non fini : " + impulse + ", " + worldPoint);
            }
            serverSide().addImpulse(impulse, worldPoint);
        }

        @Override
        public void applyForce(Vec3 force, Vec3 worldPoint) {
            java.util.Objects.requireNonNull(force, "force");
            if (!finite(force) || worldPoint != null && !finite(worldPoint)) {
                throw new IllegalArgumentException("force ou point non fini : " + force + ", " + worldPoint);
            }
            serverSide().addForce(force, worldPoint);
        }

        @Override
        public boolean touchingGround() {
            return serverSide().touchingGround();
        }

        @Override
        public dev.axion.api.damage.DeformationView deformation() {
            return ForgeDeformationView.of(entity);
        }

        @Override
        public java.util.Optional<java.util.UUID> placer() {
            return serverSide().placer();
        }

        @Override
        public java.util.List<String> bodies() {
            AuthoritativeThread.require();
            return entity.declaredBodyNames().stream().filter(java.util.Objects::nonNull).toList();
        }

        @Override
        public void applyImpulse(String body, Vec3 impulse, Vec3 worldPoint) {
            java.util.Objects.requireNonNull(impulse, "impulse");
            AxionEntity server = serverSide();
            int rank = server.bodyRank(body);
            if (!finite(impulse) || worldPoint != null && !finite(worldPoint)) {
                throw new IllegalArgumentException("impulsion ou point non fini : " + impulse + ", " + worldPoint);
            }
            server.addImpulse(rank, impulse, worldPoint);
        }

        @Override
        public void applyForce(String body, Vec3 force, Vec3 worldPoint) {
            java.util.Objects.requireNonNull(force, "force");
            AxionEntity server = serverSide();
            int rank = server.bodyRank(body);
            if (!finite(force) || worldPoint != null && !finite(worldPoint)) {
                throw new IllegalArgumentException("force ou point non fini : " + force + ", " + worldPoint);
            }
            server.addForce(rank, force, worldPoint);
        }

        @Override
        public void applyTorque(String body, Vec3 torque) {
            java.util.Objects.requireNonNull(torque, "torque");
            AxionEntity server = serverSide();
            int rank = server.bodyRank(body);
            if (!finite(torque)) {
                throw new IllegalArgumentException("couple non fini : " + torque);
            }
            server.addTorque(rank, torque);
        }

        @Override
        public void setKinematicTransform(String body, Transform transform) {
            AxionEntity server = serverSide();
            int rank = server.bodyRank(body);
            org.joml.Quaternionf turn = checkedPose(transform);
            server.driveFrozen(rank, transform.position(), turn);
        }

        @Override
        public void teleport(Transform transform, boolean reset) {
            org.joml.Quaternionf turn = checkedPose(transform);
            serverSide().teleportAssembly(transform.position(), turn, reset);
        }

        @Override
        public void setFrozen(boolean frozen) {
            serverSide().setFrozen(frozen);
        }

        @Override
        public void freeze(String cause) {
            serverSide().addFreezeCause(cause);
        }

        @Override
        public boolean unfreeze(String cause) {
            return serverSide().removeFreezeCause(cause);
        }

        @Override
        public java.util.List<String> freezeCauses() {
            AuthoritativeThread.require();
            return entity.freezeCauses();
        }

        @Override
        public boolean isFrozen() {
            AuthoritativeThread.require();
            return entity.isFrozen();
        }

        @Override
        public void setKinematicTransform(Transform transform) {
            org.joml.Quaternionf turn = checkedPose(transform);
            serverSide().driveFrozen(transform.position(), turn);
        }

        /** La rotation d'une pose demandée, sa position et elle vérifiées : finies, et dans le monde de Minecraft. */
        private org.joml.Quaternionf checkedPose(Transform transform) {
            java.util.Objects.requireNonNull(transform, "transform");
            org.joml.Quaternionf turn = transform.rotation();
            if (!finite(transform.position()) || !turn.isFinite() || turn.lengthSquared() < 1.0e-6f) {
                throw new IllegalArgumentException("pose non finie ou rotation nulle : " + transform);
            }
            if (!net.minecraft.world.level.Level.isInSpawnableBounds(
                    net.minecraft.core.BlockPos.containing(transform.position()))) {
                throw new IllegalArgumentException("pose hors du monde : " + transform.position());
            }
            return turn;
        }

        @Override
        public void applyTorque(Vec3 torque) {
            java.util.Objects.requireNonNull(torque, "torque");
            if (!finite(torque)) {
                throw new IllegalArgumentException("couple non fini : " + torque);
            }
            serverSide().addTorque(torque);
        }

        private AxionEntity serverSide() {
            if (entity.level().isClientSide()) {
                throw new IllegalStateException("R-1755 : la vitesse et les impulsions sont au serveur");
            }
            AuthoritativeThread.require();
            return entity;
        }

        private static boolean finite(Vec3 v) {
            return Double.isFinite(v.x) && Double.isFinite(v.y) && Double.isFinite(v.z);
        }

        @Override
        public java.util.List<dev.axion.api.assembly.Seat> seats() {
            AuthoritativeThread.require();
            dev.axion.definition.Seating seating = entity.declaredSeating();
            return seating == null ? java.util.List.of() : seating.apiSeats();
        }

        @Override
        public java.util.Optional<net.minecraft.world.entity.Entity> occupant(String seat) {
            AuthoritativeThread.require();
            return entity.occupantOf(seat);
        }

        @Override
        public java.util.Optional<dev.axion.api.assembly.SeatLook> look(String seat) {
            AuthoritativeThread.require();
            return entity.lookOf(seat);
        }

        @Override
        public dev.axion.api.assembly.SeatResult seat(String seat, net.minecraft.world.entity.Entity passenger) {
            AuthoritativeThread.require();
            return entity.seatNamed(seat, java.util.Objects.requireNonNull(passenger, "passenger"));
        }

        @Override
        public boolean eject(String seat) {
            AuthoritativeThread.require();
            return entity.ejectSeat(seat);
        }

        @Override
        public dev.axion.api.assembly.Energy energy() {
            return new dev.axion.api.assembly.Energy() {
                @Override
                public double fuel() {
                    AuthoritativeThread.require();
                    return entity.fuel();
                }

                @Override
                public double fuelCapacity() {
                    AuthoritativeThread.require();
                    return entity.energySpec().fuelCapacity();
                }

                @Override
                public double battery() {
                    AuthoritativeThread.require();
                    return entity.battery();
                }

                @Override
                public double batteryCapacity() {
                    AuthoritativeThread.require();
                    return entity.energySpec().batteryCapacity();
                }

                @Override
                public double refuel(double litres) {
                    AuthoritativeThread.require();
                    return entity.refuel(litres);
                }

                @Override
                public void setBattery(double charge) {
                    AuthoritativeThread.require();
                    entity.setBattery(charge);
                }

                @Override
                public java.util.List<dev.axion.api.assembly.EnergyStore> stores() {
                    AuthoritativeThread.require();
                    java.util.List<dev.axion.definition.EnergySpec.Store> declared = entity.energySpec().stores();
                    java.util.List<dev.axion.api.assembly.EnergyStore> views = new java.util.ArrayList<>(declared.size());
                    for (int slot = 0; slot < declared.size(); slot++) {
                        views.add(new StoreView(entity, slot, declared.get(slot)));
                    }
                    return java.util.List.copyOf(views);
                }
            };
        }

        @Override
        public dev.axion.api.assembly.Loads loads() {
            return new dev.axion.api.assembly.Loads() {
                @Override
                public java.util.List<String> names() {
                    AuthoritativeThread.require();
                    return entity.loadNames();
                }

                @Override
                public double mass(String name) {
                    AuthoritativeThread.require();
                    return entity.loadMass(name);
                }

                @Override
                public double maxMass(String name) {
                    AuthoritativeThread.require();
                    return entity.loadMaxMass(name);
                }

                @Override
                public void set(String name, double kilograms) {
                    AuthoritativeThread.require();
                    entity.setLoad(name, kilograms);
                }

                @Override
                public boolean release(String name) {
                    AuthoritativeThread.require();
                    return entity.releaseLoad(name);
                }
            };
        }

        @Override
        public dev.axion.api.assembly.Joints joints() {
            return new dev.axion.api.assembly.Joints() {
                @Override
                public java.util.List<String> names() {
                    AuthoritativeThread.require();
                    return entity.jointTable().names();
                }

                @Override
                public Optional<dev.axion.api.assembly.JointView> view(String name) {
                    AuthoritativeThread.require();
                    return entity.jointView(Objects.requireNonNull(name, "name"));
                }

                @Override
                public dev.axion.api.assembly.JointResult drive(String name,
                        dev.axion.api.assembly.JointCommand command) {
                    AuthoritativeThread.require();
                    return entity.driveJoint(Objects.requireNonNull(name, "name"),
                            Objects.requireNonNull(command, "command"));
                }

                @Override
                public dev.axion.api.assembly.JointResult release(String name) {
                    AuthoritativeThread.require();
                    return entity.releaseJoint(Objects.requireNonNull(name, "name"));
                }
            };
        }

        @Override
        public Optional<dev.axion.api.vehicle.Rail> rail() {
            // ADR-218 D10 : un véhicule sur rails l'est par ses bogies déclarés.
            java.util.List<String> names = entity.bogieNames();
            if (names.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new dev.axion.api.vehicle.Rail() {
                @Override
                public java.util.List<dev.axion.api.vehicle.Rail.Bogie> bogies() {
                    java.util.List<dev.axion.physics.BogieReport> reports = entity.bogieReports();
                    java.util.List<dev.axion.api.vehicle.Rail.Bogie> bogies = new java.util.ArrayList<>();
                    for (int i = 0; i < names.size(); i++) {
                        dev.axion.physics.BogieReport report = i < reports.size() ? reports.get(i) : null;
                        bogies.add(report == null
                                ? new dev.axion.api.vehicle.Rail.Bogie(names.get(i), false, false, 0, 0, 0, 0, "")
                                : new dev.axion.api.vehicle.Rail.Bogie(names.get(i), report.onTrack(),
                                        report.derailed(), report.speed(), report.travel(), report.grade(),
                                        report.curvature(), report.section() == 0 ? ""
                                                : dev.axion.definition.ModelRails.KINDS.get(report.section() - 1)));
                    }
                    return java.util.List.copyOf(bogies);
                }

                @Override
                public void place() {
                    AuthoritativeThread.require();
                    entity.requestRail(true);
                }

                @Override
                public void derail() {
                    AuthoritativeThread.require();
                    entity.requestRail(false);
                }
            });
        }

        @Override
        public Optional<dev.axion.api.vehicle.RailTracks> railTracks() {
            // ADR-218 D2, D10 : les voies que la definition porte.
            dev.axion.definition.ModelRails rails = entity.modelRails();
            if (rails.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new dev.axion.api.vehicle.RailTracks() {
                @Override
                public java.util.List<String> tracks() {
                    return rails.tracks().stream().map(dev.axion.definition.ModelRails.Track::name).toList();
                }

                @Override
                public java.util.List<String> sections() {
                    return rails.tracks().stream().flatMap(track -> track.sections().stream())
                            .map(dev.axion.definition.ModelRails.Section::name).toList();
                }

                @Override
                public java.util.List<String> switches() {
                    return rails.switches().stream().map(dev.axion.definition.ModelRails.Switch::name).toList();
                }

                @Override
                public boolean sectionActive(String name) {
                    AuthoritativeThread.require();
                    return rails.tracks().stream().flatMap(track -> track.sections().stream())
                            .filter(section -> section.name().equals(name)).findFirst()
                            .map(section -> entity.railSectionActive(section, entity.sources()))
                            .orElseThrow(() -> new IllegalArgumentException("aucune section « " + name + " »"));
                }

                @Override
                public int switchBranch(String name) {
                    AuthoritativeThread.require();
                    return rails.switches().stream().filter(declared -> declared.name().equals(name)).findFirst()
                            .map(declared -> entity.railSwitchBranch(declared, entity.sources()))
                            .orElseThrow(() -> new IllegalArgumentException("aucun aiguillage « " + name + " »"));
                }

                @Override
                public boolean setSection(String name, boolean active) {
                    return entity.setRailSection(java.util.Objects.requireNonNull(name, "name"), active);
                }

                @Override
                public boolean setSwitch(String name, int branch) {
                    return entity.setRailSwitch(java.util.Objects.requireNonNull(name, "name"), branch);
                }
            });
        }

        @Override
        public Optional<dev.axion.api.vehicle.VehicleControl> vehicle() {
            // ADR-204 D4 : un véhicule l'est par sa definition, roues ou non.
            return entity.declaresVehicle() ? Optional.of(new VehicleView(entity)) : Optional.empty();
        }

        @Override
        public dev.axion.api.attach.Attachments attachments() {
            return new AttachmentsView(entity);
        }

        @Override
        public boolean isValid() {
            return !entity.isRemoved();
        }

        @Override
        public void remove() {
            AuthoritativeThread.require();
            if (!entity.isRemoved()) {
                entity.discard();
            }
        }

        @Override
        public double source(String name) {
            AuthoritativeThread.require();
            return entity.sources().applyAsDouble(name);
        }

        @Override
        public void emit(String event, double value) {
            AuthoritativeThread.require();
            entity.emitEvent(java.util.Objects.requireNonNull(event, "event"), value, "API");
        }

        @Override
        public java.util.List<net.minecraft.world.entity.Entity> sensorOccupants(String sensor) {
            AuthoritativeThread.require();
            return entity.sensorOccupants(java.util.Objects.requireNonNull(sensor, "sensor"));
        }

        @Override
        public java.util.List<net.minecraft.world.entity.Entity> carried() {
            AuthoritativeThread.require();
            return CarrySupports.carriedBy(entity);
        }
    }
}
