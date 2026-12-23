package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import dev.axion.api.attach.Release;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;

/**
 * Comment une assembly naît depuis un porteur (ADR-214 D10, CAP-98) : elle apparaît à la vitesse de son porteur en un
 * point, plus une vitesse de départ, avec ou sans collision écartée le temps de s'en dégager. Un missile qui quitte son
 * rail, une bombe qu'une soute lâche, un parachutiste qui saute.
 *
 * <p>Se passe à {@link AssemblyService#spawn(net.minecraft.world.level.Level, dev.axion.api.content.DefinitionRef,
 * Vec3, org.joml.Quaternionf, Launch)}. La trajectoire, la poussée, le guidage restent au mod (CAP-98).
 *
 * @param carrier le porteur
 * @param point le point de départ, dans le repère du porteur, en blocs ; la vitesse prise est celle du porteur en ce
 *     point, {@code v + ω × r}
 * @param boost la vitesse ajoutée, en m/s, dans le repère du monde (ce que l'on nomme ici l'impulsion, rapportée à la
 *     masse : la masse d'une assembly à naître n'est pas connue de l'appelant)
 * @param release ce qui s'applique à la collision avec le porteur
 */
@Experimental
public record Launch(Assembly carrier, Vec3 point, Vec3 boost, Release release) {

    /**
     * @param carrier le porteur
     * @param point le point de départ, dans le repère du porteur, en blocs
     * @param boost la vitesse ajoutée, en m/s, dans le repère du monde
     * @param release ce qui s'applique à la collision avec le porteur
     * @throws NullPointerException si un champ manque
     * @throws IllegalArgumentException si un vecteur n'est pas fini
     */
    public Launch {
        Objects.requireNonNull(carrier, "carrier");
        Objects.requireNonNull(point, "point");
        Objects.requireNonNull(boost, "boost");
        Objects.requireNonNull(release, "release");
        if (!finite(point) || !finite(boost)) {
            throw new IllegalArgumentException("un lancer demande un point et une vitesse finis : " + point + ", " + boost);
        }
    }

    /**
     * Part d'un porteur, en un point de son repère.
     *
     * @param carrier le porteur
     * @param point le point, dans le repère du porteur, en blocs
     * @return un lancer sans vitesse ajoutée, avec la collision écartée jusqu'au dégagement
     */
    public static Launch from(Assembly carrier, Vec3 point) {
        return new Launch(carrier, point, Vec3.ZERO, Release.noCollisionUntilClear());
    }

    /**
     * {@return le même lancer, avec cette vitesse ajoutée}
     *
     * @param blocksPerSecond la vitesse, en m/s, dans le repère du monde
     */
    public Launch impulse(Vec3 blocksPerSecond) {
        return new Launch(carrier, point, blocksPerSecond, release);
    }

    /**
     * {@return le même lancer, avec cette règle de collision}
     *
     * @param release ce qui s'applique à la collision avec le porteur
     */
    public Launch release(Release release) {
        return new Launch(carrier, point, boost, release);
    }

    private static boolean finite(Vec3 vector) {
        return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }
}
