package dev.axion.api.physics;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Assembly;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Les requêtes physiques d'un mod contre les assemblies (23.2, C-39, ADR-191 D5) : ce que Minecraft ne sait pas voir,
 * leur collision étant faite de leurs formes et non d'une boîte.
 *
 * <p>Les rayons d'un tick ont un budget, {@code budgets.query_ns_per_tick} : au-delà, les suivants ne testent que les
 * boîtes englobantes et se disent {@linkplain RayHit#approximate() approchés} (ADR-193 D3).
 *
 * <p>Les blocs ne comptent pas : {@link Level#clip} les lance. Un mod qui veut le plus proche des deux compare les
 * distances.
 */
@Experimental
public interface PhysicsService {

    /** Un service qui ne touche rien : celui d'un double de test. */
    PhysicsService NONE = new PhysicsService() {
        @Override
        public Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded) {
            return Optional.empty();
        }

        @Override
        public Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded, RayExclusion exclusion) {
            return Optional.empty();
        }

        @Override
        public java.util.List<BoxHit> overlap(Level level, net.minecraft.world.phys.AABB box, Assembly excluded) {
            return java.util.List.of();
        }

        @Override
        public Optional<BoxHit> sweep(Level level, net.minecraft.world.phys.AABB box, Vec3 motion,
                Assembly excluded) {
            return Optional.empty();
        }
    };

    /**
     * {@return la première assembly que le segment touche, ou vide}
     *
     * <p>Seules les formes solides comptent : ni les capteurs, ni les roues, qui ne sont pas des colliders. Une origine
     * à l'intérieur d'une forme touche à la distance 0, la normale opposée au rayon. Lecture seule.
     *
     * <p><strong>Côtés.</strong> Au serveur, le rayon voit la simulation au début du tick (R-651), formes animées
     * comprises ; au client, les formes de la definition posées là où l'assembly est connue à ce tick — une forme portée
     * par un node animé y est à sa place de repos — et à moins de 0,2 mm près.
     *
     * <p>Thread : le thread du serveur sur un niveau du serveur, le thread principal du client sinon.
     *
     * @param level le monde
     * @param from le départ, en coordonnées monde
     * @param to l'arrivée ; le rayon s'arrête là
     * @param excluded une assembly que le rayon traverse, par exemple celle où l'on est assis ; {@code null} sans
     * @throws IllegalArgumentException si un point n'est pas fini
     * @throws IllegalStateException sur un mauvais thread
     */
    Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded);

    /**
     * {@return la première assembly que le segment touche, ou vide} Comme {@link #raycast(Level, Vec3, Vec3, Assembly)},
     * en disant ce que le rayon traverse avec l'assembly exclue (ADR-193 D2) : lancé d'un tracteur,
     * {@link RayExclusion#ENSEMBLE} traverse aussi sa remorque. Au client, l'ensemble se lit des attaches reçues.
     *
     * @param level le monde
     * @param from le départ
     * @param to l'arrivée
     * @param excluded l'assembly que le rayon traverse ; {@code null} sans
     * @param exclusion ce qu'il traverse avec elle
     * @throws IllegalArgumentException si un point n'est pas fini
     * @throws IllegalStateException sur un mauvais thread
     * @throws UnsupportedOperationException si ce service ne sait pas traverser un ensemble
     */
    default Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded, RayExclusion exclusion) {
        Objects.requireNonNull(exclusion, "exclusion");
        if (excluded == null || exclusion == RayExclusion.ASSEMBLY) {
            return raycast(level, from, to, excluded);
        }
        throw new UnsupportedOperationException("raycast : ce service ne traverse pas un ensemble");
    }

    /**
     * {@return le réglage de l'échelle des distances en vigueur dans la dimension de ce monde, et sa source} Sans
     * réglage, {@link DistanceScale#NONE} de source {@link DistanceScaleSetting.Source#NONE} (ADR-207 D6). Ce que dit
     * chaque source se lit à {@code /axion dimension}.
     *
     * <p>Thread : autoritatif (R-1755), au serveur ; au client, le réglage que le serveur lui a annoncé.
     *
     * @param level le monde
     */
    default DistanceScaleSetting distanceScale(Level level) {
        Objects.requireNonNull(level, "level");
        return new DistanceScaleSetting(DistanceScale.NONE, DistanceScaleSetting.Source.NONE);
    }

    /**
     * Règle l'échelle des distances d'une dimension, au nom de son mod (ADR-207 D5) : la source « API ». Le fichier de
     * surcharges du serveur l'emporte sur elle, et elle sur le contenu qu'un mod enregistre ; {@link DistanceScale#NONE}
     * retire ce que l'API avait posé. Le réglage part aux joueurs, et vaut pour tous les ensembles d'assemblies de la
     * dimension.
     *
     * <p>Thread : autoritatif (R-1755), au serveur seulement.
     *
     * @param dimension la dimension
     * @param scale le réglage
     * @throws IllegalStateException sur un mauvais thread ou hors du serveur
     * @throws UnsupportedOperationException si ce service ne règle rien
     */
    default void setDistanceScale(ResourceKey<Level> dimension, DistanceScale scale) {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(scale, "scale");
        throw new UnsupportedOperationException("setDistanceScale : ce service ne règle pas l'échelle des distances");
    }

    /**
     * {@return l'environnement en vigueur dans la dimension de ce monde, et la source de chaque champ} Sans réglage,
     * {@link DimensionEnvironmentSetting#NONE} (ADR-214 D1). Ce que dit chaque source se lit à {@code /axion dimension}.
     *
     * <p>Thread : autoritatif (R-1755), au serveur ; au client, l'environnement résolu que le serveur lui a annoncé, chaque
     * champ dit et de source {@link DistanceScaleSetting.Source#NONE} (les sources ne voyagent pas), ou
     * {@link DimensionEnvironmentSetting#NONE} si le serveur ne règle rien dans cette dimension.
     *
     * @param level le monde
     */
    default DimensionEnvironmentSetting environment(Level level) {
        Objects.requireNonNull(level, "level");
        return DimensionEnvironmentSetting.NONE;
    }

    /**
     * Règle l'environnement d'une dimension, au nom de son mod (ADR-214 D1) : la source « API », champ par champ. Le
     * fichier de surcharges du serveur l'emporte sur elle, et elle sur le contenu qu'un mod enregistre ; un champ
     * {@code null} laisse parler les autres sources, {@link DimensionEnvironment#NONE} retire tout ce que l'API avait
     * posé. L'environnement part aux joueurs, que le monde prédit applique comme le serveur, et vaut pour toutes les
     * assemblies de la dimension.
     *
     * <p>Thread : autoritatif (R-1755), au serveur seulement.
     *
     * @param dimension la dimension
     * @param environment l'environnement
     * @throws IllegalStateException sur un mauvais thread ou hors du serveur
     * @throws UnsupportedOperationException si ce service ne règle rien
     */
    default void setEnvironment(ResourceKey<Level> dimension, DimensionEnvironment environment) {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(environment, "environment");
        throw new UnsupportedOperationException("setEnvironment : ce service ne règle pas l'environnement");
    }

    /**
     * {@return la masse volumique en vigueur d'un type de fluide, et sa source} (ADR-213 D3) Sans réglage, celle que le
     * type déclare, de source {@link FluidDensitySetting.Source#FLUID_TYPE}. La flottaison, la traînée et l'amortissement
     * de tout corps dans ce fluide la prennent.
     *
     * <p>Thread : autoritatif (R-1755), au serveur ; au client, la densité que le serveur lui a annoncée.
     *
     * @param fluidType l'identifiant du type de fluide, {@code minecraft:water} pour l'eau calme comme pour celle qui
     *     s'écoule
     * @throws IllegalArgumentException si ce type n'existe pas
     * @throws UnsupportedOperationException si ce service ne lit pas les densités
     */
    default FluidDensitySetting fluidDensity(ResourceLocation fluidType) {
        Objects.requireNonNull(fluidType, "fluidType");
        throw new UnsupportedOperationException("fluidDensity : ce service ne lit pas les densités des fluides");
    }

    /**
     * Règle la masse volumique d'un type de fluide, au nom d'un mod (ADR-213 D3) : la source « API ». Le fichier de
     * surcharges du serveur l'emporte sur elle, et elle sur le contenu qu'un mod enregistre ; {@link OptionalDouble#empty()}
     * retire ce que l'API avait posé. Une densité nulle ou négative ne porte pas. Elle part aux joueurs, et les volumes de
     * fluide autour des assemblies se relisent.
     *
     * <p>Thread : autoritatif (R-1755), au serveur seulement.
     *
     * @param fluidType l'identifiant du type de fluide
     * @param density la masse volumique, en kg/m³, finie, de valeur absolue au plus
     *     {@link FluidDensitySetting#MAX_DENSITY} ; vide pour retirer le réglage de l'API
     * @throws IllegalArgumentException pour une densité hors de ces bornes, nommée {@code density}
     * @throws IllegalStateException sur un mauvais thread ou hors du serveur
     * @throws UnsupportedOperationException si ce service ne règle rien
     */
    default void setFluidDensity(ResourceLocation fluidType, OptionalDouble density) {
        Objects.requireNonNull(fluidType, "fluidType");
        Objects.requireNonNull(density, "density");
        throw new UnsupportedOperationException("setFluidDensity : ce service ne règle pas les densités des fluides");
    }

    /**
     * {@return le plafond de vitesse en vigueur dans la dimension de ce monde, et sa source (CAP-107, ADR-211 D5)} Sans
     * réglage, {@link DimensionSpeedCap#DEFAULT} : {@value SpeedLimit#DEFAULT_DIMENSION_CAP} m/s.
     *
     * <p>Thread : autoritatif (R-1755), au serveur.
     *
     * @param level le monde
     */
    default DimensionSpeedCap dimensionSpeedCap(Level level) {
        Objects.requireNonNull(level, "level");
        return DimensionSpeedCap.DEFAULT;
    }

    /**
     * Règle le plafond de vitesse d'une dimension, au nom de son mod (ADR-211 D5) : la source « API ». Le fichier de
     * surcharges du serveur l'emporte sur elle, et elle sur le fichier {@code axion/dimensions/<chemin>.json} qu'un mod
     * enregistre. Une dimension spatiale déclare ainsi un plafond bien au-delà du défaut de
     * {@value SpeedLimit#DEFAULT_DIMENSION_CAP} m/s. Le plafond s'applique au tick suivant à chaque assembly de la
     * dimension.
     *
     * <p>Thread : autoritatif (R-1755), au serveur seulement.
     *
     * @param dimension la dimension
     * @param metresPerSecond le plafond, en m/s, dans ]0 ; {@value SpeedLimit#MAX}] ; vide : retirer ce que l'API avait
     *     posé
     * @throws IllegalArgumentException hors domaine
     * @throws IllegalStateException sur un mauvais thread ou hors du serveur
     * @throws UnsupportedOperationException si ce service ne règle rien
     */
    default void setDimensionSpeedCap(ResourceKey<Level> dimension, java.util.OptionalDouble metresPerSecond) {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(metresPerSecond, "metresPerSecond");
        throw new UnsupportedOperationException("setDimensionSpeedCap : ce service ne règle pas le plafond de vitesse");
    }

    /**
     * {@return ce que la dimension de ce monde a de terrain, et la source qui l'a dit (CAP-112, ADR-212 D6)} Sans réglage,
     * {@link DimensionTerrain#DEFAULT}.
     *
     * <p>Thread : autoritatif (R-1755), au serveur.
     *
     * @param level le monde
     */
    default DimensionTerrain dimensionTerrain(Level level) {
        Objects.requireNonNull(level, "level");
        return DimensionTerrain.DEFAULT;
    }

    /**
     * Dit qu'une dimension n'a pas de terrain, ou qu'elle en a, au nom de son mod (ADR-212 D6) : la source « API ». Le
     * fichier de surcharges du serveur l'emporte sur elle, et elle sur le fichier {@code axion/dimensions/<chemin>.json}
     * qu'un mod enregistre. Une section non chargée d'une dimension sans terrain est vide : un engin y vole sans
     * faire charger ni générer. Les tuiles se relisent au tick suivant, et le client qui prédit reçoit le réglage avec
     * l'échelle de sa dimension.
     *
     * <p>Thread : autoritatif (R-1755), au serveur seulement.
     *
     * @param dimension la dimension
     * @param terrain le terrain ; vide : retirer ce que l'API avait posé
     * @throws IllegalStateException sur un mauvais thread ou hors du serveur
     * @throws UnsupportedOperationException si ce service ne règle rien
     */
    default void setDimensionTerrain(ResourceKey<Level> dimension, Optional<DimensionTerrain.Terrain> terrain) {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(terrain, "terrain");
        throw new UnsupportedOperationException("setDimensionTerrain : ce service ne règle pas le terrain");
    }

    /**
     * {@return les zones d'environnement d'une dimension, que les mods déclarent (ADR-214 D3, CAP-95)}
     *
     * <p>Thread : autoritatif (R-1755), au serveur seulement.
     *
     * @param dimension la dimension
     * @throws IllegalStateException sur un mauvais thread ou hors du serveur
     * @throws UnsupportedOperationException si ce service ne tient pas de zones
     */
    default EnvironmentZones environmentZones(ResourceKey<Level> dimension) {
        Objects.requireNonNull(dimension, "dimension");
        throw new UnsupportedOperationException("environmentZones : ce service ne tient pas de zones");
    }

    /**
     * {@return l'environnement en un point d'un monde, à l'instant du serveur, zones comprises (ADR-214 D3)}
     *
     * <p>Thread : au serveur, autoritatif ; au client, ce que le serveur lui a annoncé.
     *
     * @param level le monde
     * @param position le point
     * @throws UnsupportedOperationException si ce service ne le sait pas
     */
    default EnvironmentSample environmentAt(Level level, Vec3 position) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(position, "position");
        throw new UnsupportedOperationException("environmentAt : ce service ne lit pas l'environnement");
    }

    /**
     * {@return la première assembly que le segment touche, ou vide} Comme {@link #raycast(Level, Vec3, Vec3, Assembly)}
     * sans exclusion.
     *
     * @param level le monde
     * @param from le départ
     * @param to l'arrivée
     */
    default Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to) {
        return raycast(level, from, to, null);
    }

    /**
     * {@return les assemblies que la boîte pénètre, avec la profondeur et la plus courte sortie pour chacune (ADR-243 D8,
     * CAP-123)} Contre les formes que la déformation a refaites, au serveur ; un client juge contre la definition posée où
     * il la dessine. Une assembly dont la boîte englobante ne touche pas la boîte n'est pas interrogée.
     *
     * <p>Effet : lecture seule. Thread : au serveur, autoritatif ; au client, son thread principal. Coût : un essai de forme
     * par assembly proche, hors du budget des rayons.
     *
     * @param level le monde
     * @param box la boîte monde, alignée sur les axes
     * @param excluded l'assembly à ne pas compter, ou {@code null}
     * @throws UnsupportedOperationException si ce service ne le sait pas
     */
    default java.util.List<BoxHit> overlap(Level level, net.minecraft.world.phys.AABB box, Assembly excluded) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(box, "box");
        throw new UnsupportedOperationException("overlap : ce service ne teste pas de boîte");
    }

    /**
     * {@return le premier contact d'une boîte qu'on déplace de {@code motion}, ou vide} Contre les mêmes formes qu'{@link
     * #overlap}. {@link BoxHit#fraction()} dit quelle part du déplacement la boîte parcourt avant de toucher.
     *
     * <p>Effet : lecture seule. Thread et coût : comme {@link #overlap}.
     *
     * @param level le monde
     * @param box la boîte monde au départ
     * @param motion le déplacement
     * @param excluded l'assembly à ne pas compter, ou {@code null}
     * @throws UnsupportedOperationException si ce service ne le sait pas
     */
    default Optional<BoxHit> sweep(Level level, net.minecraft.world.phys.AABB box, Vec3 motion, Assembly excluded) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(box, "box");
        Objects.requireNonNull(motion, "motion");
        throw new UnsupportedOperationException("sweep : ce service ne balaie pas de boîte");
    }
}
