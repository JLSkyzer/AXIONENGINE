package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import dev.axion.api.content.DefinitionRef;

import java.util.Collection;
import java.util.Optional;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * Création et recherche d'assemblies (§23.2).
 */
@Experimental
public interface AssemblyService {

    /**
     * Crée une assembly depuis une definition et la fait apparaître.
     *
     * <p>Effet : instancie une {@code AxionEntity} et son assembly. Thread :
     * autoritatif (serveur) uniquement ; lève {@link IllegalStateException}
     * ailleurs (R-1755). Coût : une compilation d'asset si l'asset n'est pas en
     * cache, sinon une allocation. Échec : lève {@link IllegalArgumentException}
     * si la definition est inconnue, et {@link IllegalStateException} si la
     * dimension compte déjà {@code limits.max_assemblies_per_dimension}
     * assemblies chargées (R-2132 ; le message nomme la limite) : rien n'est créé.
     *
     * @param level monde d'apparition
     * @param def definition à instancier
     * @param pos position monde
     * @param rot orientation
     * @return l'assembly créée
     */
    Assembly spawn(Level level, DefinitionRef def, Vec3 pos, Quaternionf rot);

    /**
     * Crée une assembly depuis un porteur (ADR-214 D10, CAP-98) : comme {@link #spawn(Level, DefinitionRef, Vec3,
     * Quaternionf)}, puis elle prend la vitesse du porteur au point du {@link Launch}, plus la vitesse ajoutée, et, si le
     * lancer le demande, n'a pas de collision avec lui jusqu'à ce que leurs boîtes soient dégagées.
     *
     * <p>Effet : celui de {@code spawn}, et une vitesse imposée à l'assembly (comme
     * {@link Assembly#setLinearVelocity}) tenue jusqu'à ce que son corps existe. Thread : autoritatif (serveur) seulement.
     * Échec : celles de {@code spawn}, et {@link IllegalArgumentException} si le porteur n'est pas une assembly du même
     * monde.
     *
     * @param level monde d'apparition, celui du porteur
     * @param def definition à instancier
     * @param pos position monde
     * @param rot orientation
     * @param launch le porteur, le point, la vitesse ajoutée, la collision
     * @return l'assembly créée
     */
    default Assembly spawn(Level level, DefinitionRef def, Vec3 pos, Quaternionf rot, Launch launch) {
        throw new UnsupportedOperationException("spawn(Launch) : ce service ne lance pas depuis un porteur");
    }

    /**
     * {@return l'assembly portée par une entité, si c'en est une}
     *
     * <p>Effet : lecture. Thread : quelconque. Coût : négligeable. Échec : vide
     * si l'entité n'est pas une {@code AxionEntity}.
     *
     * @param e entité à interroger
     */
    Optional<Assembly> byEntity(Entity e);

    /**
     * {@return les assemblies d'un monde dans un rayon donné}
     *
     * <p>Effet : lecture. Thread : autoritatif. Coût : proportionnel au nombre
     * d'entités du secteur. Échec : collection vide si aucune.
     *
     * @param level monde interrogé
     * @param center centre de la recherche
     * @param radius rayon, en blocs
     */
    Collection<Assembly> inRange(Level level, Vec3 center, double radius);

    /**
     * {@return l'assembly de cet identifiant, chargée dans l'un des mondes du serveur, si elle y est (CAP-114, ADR-220
     * D2)} L'identifiant est celui de {@link Assembly#id()}, l'UUID de son entité, stable d'une sauvegarde à l'autre.
     *
     * <p>Effet : lecture. Thread : autoritatif (serveur) uniquement, {@link IllegalStateException} ailleurs (R-1755).
     * Coût : une recherche par monde chargé. Échec : vide si aucune assembly chargée ne porte cet identifiant.
     *
     * @param id l'identifiant
     */
    default Optional<Assembly> byId(java.util.UUID id) {
        throw new UnsupportedOperationException("byId : ce service ne retrouve pas une assembly par son identifiant");
    }

    /**
     * {@return toutes les assemblies chargées d'un monde (CAP-114, ADR-220 D2)}, dans un ordre non garanti.
     *
     * <p>Effet : lecture, une copie. Thread : autoritatif (serveur) uniquement, {@link IllegalStateException} ailleurs
     * (R-1755). Coût : proportionnel au nombre d'entités du monde. Échec : collection vide si aucune.
     *
     * @param level monde interrogé, au serveur
     */
    default Collection<Assembly> all(Level level) {
        throw new UnsupportedOperationException("all : ce service n'énumère pas les assemblies d'un monde");
    }
}
