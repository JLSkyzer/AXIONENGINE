package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.asset.DefinitionCompiler;
import dev.axion.definition.DefinitionRegistry;
import dev.axion.definition.Seating;
import dev.axion.lifecycle.AxionRuntime;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Enregistrement de l'entité d'AXION (C-50, ADR-010).
 *
 * <p>Un seul {@code EntityType}, {@code axion:assembly} : le contenu d'une
 * assembly vient de sa definition, jamais d'une classe par sorte d'objet.
 */
public final class AxionEntities {

    /**
     * Côté de la hitbox, en blocs : <strong>provisoire</strong>.
     *
     * <p>R-702 veut l'AABB physique courante : depuis ADR-120, le natif rapporte
     * l'emprise de chaque corps et {@link AxionEntity#makeBoundingBox} en fait la
     * hitbox. Cette boîte d'un bloc ne sert plus que tant qu'aucune emprise n'a été
     * reçue — avant le premier tick simulé, ou pour une assembly sans corps
     * (statique, ou sans collider) — et le libellé de debug le dit.
     */
    static final float PROVISIONAL_SIZE = 1.0f;

    private static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, AxionMod.MODID);

    /**
     * Portée du suivi, en tronçons : celle de {@code net.sync_radius} par défaut (96 blocs). Le type
     * d'entité s'enregistre avant la lecture de la configuration ; une valeur plus grande que la portée
     * est bornée par elle, et par la distance de vue du serveur.
     */
    static final int SYNC_RADIUS_CHUNKS = 6;

    /** L'entité unique d'AXION. */
    public static final RegistryObject<EntityType<AxionEntity>> ASSEMBLY =
            ENTITY_TYPES.register("assembly", () -> EntityType.Builder
                    .<AxionEntity>of(AxionEntity::new, MobCategory.MISC)
                    .sized(PROVISIONAL_SIZE, PROVISIONAL_SIZE)
                    // ADR-150 D2 : le suivi de Minecraft porte la visibilité — qui voit l'assembly,
                    // son apparition, sa disparition —, sur une portée qui couvre net.sync_radius
                    // (96 blocs par défaut, six tronçons). Son suivi de position est tu : un
                    // intervalle que le compteur de ServerEntity n'atteint qu'à son premier tick.
                    // La position part dans les snapshots d'AXION.
                    .clientTrackingRange(SYNC_RADIUS_CHUNKS)
                    .updateInterval(Integer.MAX_VALUE)
                    .build(AxionMod.MODID + ":assembly"));

    /**
     * Definitions consultées au chargement d'une entité.
     *
     * <p>Une entité est construite par Minecraft, sans rien d'AXION à portée :
     * elle retrouve la registry par ce fournisseur, que le point d'entrée pose.
     */
    private static volatile Supplier<DefinitionRegistry> definitions = DefinitionRegistry::empty;

    /** Plafond des données personnalisées, que le point d'entrée relie au runtime ; nul avant. */
    private static volatile LongSupplier maxCustomBytes = () -> 0;

    /** Le plafond d'un espace de noms envoyé aux clients (ADR-190 D3), relié de même ; nul avant. */
    private static volatile LongSupplier maxSyncedCustomBytes = () -> 0;

    /** Le résumé de la compilation d'une definition (ADR-156 D4), par identifiant. */
    private static volatile Function<String, Optional<DefinitionCompiler.Summary>> summaries = id -> Optional.empty();

    /** Les sièges et les interactions d'une definition compilée (ADR-158 D1), par identifiant. */
    private static volatile Function<String, Optional<Seating>> seatings = id -> Optional.empty();
    private static volatile Function<String, Optional<List<String>>> nodeNames = id -> Optional.empty();
    private static volatile Function<String, Optional<dev.axion.definition.BodyRests>> bodyRests =
            id -> Optional.empty();
    private static volatile Function<String, Optional<dev.axion.definition.HeldDefinition>> held =
            id -> Optional.empty();
    private static volatile Function<String, Optional<String>> assetStamps = id -> Optional.empty();

    /** Prend la variante d'échelle d'une definition (ADR-189 D2) : sans runtime, elle refuse. */
    private static volatile java.util.function.BiFunction<String, Double, String> scaleAcquire = (id, factor) -> {
        throw new dev.axion.definition.DefinitionCompilation.VariantRefusal("aucune definition n'est compilée");
    };

    /** Rend une variante d'échelle (ADR-189 D2). */
    private static volatile java.util.function.Consumer<String> scaleRelease = id -> { };

    /** Les paramètres réglables d'une definition compilée (ADR-167 D1), par identifiant. */
    private static volatile Function<String, Optional<dev.axion.definition.Tuning>> tunings = id -> Optional.empty();

    /** Le rayon contre les colliders d'une assembly (ADR-158 D2) ; sans runtime, il ne touche rien. */
    private static volatile Rays rays = (index, generation, ray, out) -> -2001;

    /** La fraction de tick de l'image en cours chez le client (ADR-191 D6) ; sans client, la pose du dernier tick. */
    private static volatile java.util.function.DoubleSupplier clientPartialTick = () -> 1.0;

    /** Délai des entrées d'un siège, en millisecondes (ADR-158 D4). */
    private static volatile LongSupplier inputTimeoutMillis = () -> 0;

    /** Une boîte touche-t-elle un collider d'assembly (ADR-158 D5) ; sans runtime, aucune assembly. */
    private static volatile Boxes boxes = (dimension, box) -> false;

    /** Le balayage d'une boîte contre une definition posée (ADR-178 D1) ; sans runtime, rien n'est heurté. */
    private static volatile Collider collider = (definition, mode, poses, count, input, out) -> -1;
    private static volatile InstanceCollider instanceCollider =
            (index, generation, definition, mode, poses, count, input, out) -> -1;

    /** Les entités sont-elles arrêtées par les assemblies (ADR-178 D7) ? Faux sans runtime. */
    private static volatile java.util.function.BooleanSupplier carry = () -> false;

    /** {@code net.carry_tolerance}, {@code physics.carry_max_entities} et {@code net.interpolation_delay_ms} (ADR-178 D4). */
    private static volatile java.util.function.DoubleSupplier carryTolerance = () -> 0.25;
    private static volatile LongSupplier carryMaxEntities = () -> 0L;
    private static volatile LongSupplier interpolationDelayMillis = () -> 0L;

    /** {@code physics.player_proxy_mass}, {@code physics.push_speed_max} et le palier du gouverneur (ADR-178 D5 à D7). */
    private static volatile java.util.function.DoubleSupplier playerProxyMass = () -> 0.0;
    /** {@code physics.entity_density} (ADR-210) ; 0, un mur, sans runtime. */
    private static volatile java.util.function.DoubleSupplier entityDensity = () -> 0.0;
    private static volatile java.util.function.DoubleSupplier pushSpeedMax = () -> 0.0;
    private static volatile java.util.function.IntSupplier degradationLevel = () -> 0;
    /** {@code physics.entity_push} (R-614) ; faux sans runtime. */
    private static volatile java.util.function.BooleanSupplier entityPush = () -> false;

    /** Le balayage d'une boîte contre les colliders d'une definition posée, vu de l'entité. */
    @FunctionalInterface
    interface Collider {
        /**
         * @param definition empreinte de la definition
         * @param mode balayage ou enfoncement
         * @param poses la pose monde de chaque corps
         * @param count le nombre de corps
         * @param input la boîte, puis le déplacement
         * @param out la réponse
         * @return le code de l'ABI, négatif en cas d'erreur
         */
        int collide(long definition, int mode, double[] poses, int count, double[] input, double[] out);
    }

    /** La boîte contre les colliders des assemblies, vue de l'entité. */
    @FunctionalInterface
    interface Boxes {
        /**
         * @param dimension dimension
         * @param box coin minimal, coin maximal, en coordonnées monde absolues
         * @return vrai si elle touche un collider solide d'une assembly
         */
        boolean touch(long dimension, double[] box);
    }

    /** Le rayon contre les colliders d'une assembly, vu de l'entité. */
    @FunctionalInterface
    interface Rays {
        /**
         * @param index index du handle de l'assembly
         * @param generation génération du handle
         * @param ray origine monde, direction, portée
         * @param out l'impact ; {@code out[0]} vaut {@code -1} si rien n'est touché
         * @return 0 si l'appel a réussi
         */
        int cast(int index, int generation, double[] ray, double[] out);
    }

    private AxionEntities() {}

    /**
     * Relie la fraction de tick de l'image en cours, que seul le client connaît (ADR-191 D6).
     *
     * @param partialTick la fraction de tick de l'image
     */
    public static void installClientPartialTick(java.util.function.DoubleSupplier partialTick) {
        clientPartialTick = java.util.Objects.requireNonNull(partialTick, "partialTick");
    }

    /** {@return la fraction de tick de l'image en cours chez le client} */
    static float clientPartialTick() {
        return (float) clientPartialTick.getAsDouble();
    }

    /**
     * Enregistre l'entité et la relie au runtime.
     *
     * @param modBus bus du mod
     * @param runtime runtime dont les definitions sont consultées
     */
    static void register(IEventBus modBus, AxionRuntime runtime) {
        ENTITY_TYPES.register(modBus);
        definitions = runtime::definitions;
        maxCustomBytes = runtime::maxCustomBytes;
        FieldSaves.register(runtime::fieldIo, runtime::maxBytesPerAssembly);
        maxSyncedCustomBytes = runtime::maxSyncedCustomBytes;
        summaries = runtime::compiledDefinition;
        seatings = runtime::seating;
        nodeNames = runtime::assetNodeNames;
        bodyRests = runtime::bodyRests;
        held = runtime::heldDefinition;
        assetStamps = runtime::assetStamp;
        scaleAcquire = runtime::acquireScale;
        scaleRelease = runtime::releaseScale;
        tunings = runtime::tuning;
        rays = runtime::raycastAssembly;
        boxes = runtime::boxTouchesAssembly;
        collider = runtime::collideBox;
        instanceCollider = runtime::collideAssembly;
        carry = runtime::playerCarry;
        entityPush = runtime::entityPush;
        carryTolerance = runtime::carryTolerance;
        carryMaxEntities = runtime::carryMaxEntities;
        interpolationDelayMillis = runtime::interpolationDelayMillis;
        playerProxyMass = runtime::playerProxyMass;
        entityDensity = runtime::entityDensity;
        pushSpeedMax = runtime::pushSpeedMax;
        degradationLevel = runtime::degradationLevel;
        inputTimeoutMillis = runtime::inputTimeoutMillis;
    }

    /** {@return les definitions chargées} */
    static DefinitionRegistry definitions() {
        return definitions.get();
    }

    /** {@return le plafond des données personnalisées d'une assembly, en octets (ADR-153 D7)} */
    static long maxCustomBytes() {
        return maxCustomBytes.getAsLong();
    }

    /** {@return le plafond d'un espace de noms envoyé aux clients, en octets (ADR-190 D3)} */
    static int maxSyncedCustomBytes() {
        return (int) maxSyncedCustomBytes.getAsLong();
    }

    /**
     * {@return le résumé de la compilation d'une definition, vide tant qu'elle l'attend}
     *
     * @param id identifiant de la definition
     */
    static Optional<DefinitionCompiler.Summary> summary(String id) {
        return summaries.apply(id);
    }

    /**
     * {@return le nom de chaque node de l'asset d'une definition compilée, dans son ordre, vide tant qu'elle l'attend}
     * Ce que nomme le masque d'une couche d'animation (ADR-174 D4).
     *
     * @param id identifiant de la definition
     */
    static Optional<List<String>> nodeNames(String id) {
        return nodeNames.apply(id);
    }

    /**
     * {@return la pose de repos de chaque corps d'une definition compilée, vide tant qu'elle l'attend} Ce que prend un
     * corps que la sauvegarde ne connaissait pas (ADR-175 D2).
     *
     * @param id identifiant de la definition
     */
    static Optional<dev.axion.definition.BodyRests> bodyRests(String id) {
        return bodyRests.apply(id);
    }

    /**
     * {@return tout ce qu'une assembly lit d'une definition compilée, d'une même compilation, vide tant qu'elle l'attend}
     * L'instance le garde (ADR-175 D4).
     *
     * @param id identifiant de la definition
     */
    static Optional<dev.axion.definition.HeldDefinition> held(String id) {
        return held.apply(id);
    }

    /**
     * Prend la variante d'échelle d'une definition pour une instance (ADR-189 D2).
     *
     * @param baseId la definition de base
     * @param factor le facteur d'instance, arrondi au millième
     * @return l'identifiant à lire : la definition à 1, sinon sa variante
     * @throws dev.axion.definition.DefinitionCompilation.VariantRefusal hors bornes, definition inconnue, ou plafond
     */
    static String acquireScale(String baseId, double factor) {
        return scaleAcquire.apply(baseId, factor);
    }

    /**
     * Rend ce que {@link #acquireScale} a rendu ; sans effet pour une definition de base.
     *
     * @param id l'identifiant
     */
    static void releaseScale(String id) {
        scaleRelease.accept(id);
    }

    /**
     * {@return l'empreinte du modèle compilé d'une definition (ADR-175 D5), vide tant qu'elle l'attend}
     *
     * @param id identifiant de la definition
     */
    static Optional<String> assetStamp(String id) {
        return assetStamps.apply(id);
    }

    /**
     * {@return les sièges et les interactions d'une definition compilée, vide tant qu'elle l'attend}
     *
     * @param id identifiant de la definition
     */
    static Optional<Seating> seating(String id) {
        return seatings.apply(id);
    }

    /**
     * {@return les paramètres réglables d'une definition compilée (ADR-167 D1), vide tant qu'elle l'attend}
     *
     * @param id identifiant de la definition
     */
    static Optional<dev.axion.definition.Tuning> tuning(String id) {
        return tunings.apply(id);
    }

    /** Le coût des contrôleurs de véhicule de la session (ADR-167 D10), que le point d'entrée relie au runtime. */
    private static volatile Supplier<java.util.List<dev.axion.entity.ControllerRunner.Cost>> controllerCosts =
            java.util.List::of;

    /** {@return le coût mesuré de chaque contrôleur appelé pendant la session, et son état ; vide hors serveur} */
    static java.util.List<dev.axion.entity.ControllerRunner.Cost> controllerCosts() {
        return controllerCosts.get();
    }

    /**
     * Relie le coût des contrôleurs au runtime des assemblies de la session, ou le délie.
     *
     * @param costs le fournisseur, {@code null} à l'arrêt
     */
    static void controllerCosts(Supplier<java.util.List<dev.axion.entity.ControllerRunner.Cost>> costs) {
        controllerCosts = costs == null ? java.util.List::of : costs;
    }

    /** {@return le délai au-delà duquel les entrées d'un siège ne valent plus, en millisecondes} */
    static long inputTimeoutMillis() {
        return inputTimeoutMillis.getAsLong();
    }

    /** {@return la boîte contre les colliders des assemblies} */
    static Boxes boxes() {
        return boxes;
    }

    /** Le balayage d'une boîte contre les formes d'une assembly (ADR-238 D6), vu de l'entité. */
    @FunctionalInterface
    interface InstanceCollider {
        /**
         * @param index l'index du handle de l'assembly
         * @param generation sa génération
         * @param definition empreinte de sa definition
         * @param mode balayage ou enfoncement
         * @param poses la pose monde de chaque corps
         * @param count le nombre de corps
         * @param input la boîte, puis le déplacement
         * @param out la réponse
         * @return le code de l'ABI, négatif en cas d'erreur
         */
        int collide(int index, int generation, long definition, int mode, double[] poses, int count, double[] input,
                double[] out);

        /** {@return le balayage contre les formes de l'assembly de ce handle} */
        default Collider of(int index) {
            return (definition, mode, poses, count, input, out) ->
                    collide(index, AssemblyRuntime.GENERATION, definition, mode, poses, count, input, out);
        }
    }

    /**
     * {@return le balayage d'une boîte contre une assembly posée} (ADR-178 D1, ADR-238 D6) Contre les formes que sa déformation a
     * refaites, au serveur comme chez un client, qui tient le même champ (ADR-240 D2) ; contre celles de sa definition sans cela.
     *
     * @param assembly l'assembly
     */
    static Collider collider(AxionEntity assembly) {
        return instanceCollider.of(AssemblyRuntime.handleIndexOf(assembly));
    }

    /** {@return vrai si les entités sont arrêtées par les assemblies, {@code physics.player_carry}} */
    static boolean carry() {
        return carry.getAsBoolean();
    }

    /** {@return vrai si les assemblies poussent les entités vanilla qu'elles heurtent, {@code physics.entity_push}} */
    static boolean entityPush() {
        return entityPush.getAsBoolean();
    }

    /** {@return la tolérance de la sonde sous les pieds d'un joueur porté, en blocs} */
    public static double carryTolerance() {
        return carryTolerance.getAsDouble();
    }

    /** {@return le plafond d'entités portées par assembly} */
    static long carryMaxEntities() {
        return carryMaxEntities.getAsLong();
    }

    /** {@return le délai d'interpolation d'un client, en millisecondes} */
    static long interpolationDelayMillis() {
        return interpolationDelayMillis.getAsLong();
    }

    /** {@return la masse du proxy d'un joueur, en kg, {@code 0} : infinie} */
    static double playerProxyMass() {
        return playerProxyMass.getAsDouble();
    }

    /** {@return la masse volumique d'un être vivant, en kg/m³, {@code 0} : un mur} */
    static double entityDensity() {
        return entityDensity.getAsDouble();
    }

    /** {@return la vitesse à laquelle une assembly peut repousser un joueur, en m/s} */
    static double pushSpeedMax() {
        return pushSpeedMax.getAsDouble();
    }

    /** {@return le palier du gouverneur de la simulation, 0 normal (SM-02)} */
    static int degradationLevel() {
        return degradationLevel.getAsInt();
    }

    /** {@return le rayon contre les colliders d'une assembly} */
    static Rays rays() {
        return rays;
    }
}
