package dev.axion.forge;

import com.mojang.logging.LogUtils;
import dev.axion.definition.Damage;
import dev.axion.physics.EntityImpacts;
import dev.axion.physics.ImpactReport;
import java.util.ArrayList;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.Logger;

/**
 * Ce qu'un impact fait à ceux que l'assembly porte (CAP-21, ADR-236 D12) : rien tant que la definition ne déclare pas
 * {@code damage.occupants}, pour l'engin ou pour la part frappée (A432). Au-dessus de sa vitesse seuil, chaque occupant vivant subit la courbe de chute de la vitesse
 * relative, multipliée par le facteur de la definition, sous le type de dégâts de collision d'AXION.
 */
final class OccupantImpacts {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static boolean collisionTypeMissing;

    private OccupantImpacts() {}

    /**
     * Applique un impact aux occupants de l'assembly frappée.
     *
     * @param assembly l'assembly
     * @param impact l'impact de ce tick
     */
    static void apply(AxionEntity assembly, ImpactReport impact) {
        Damage.OccupantRule rule = assembly.damageOccupants(impact.part());
        // Une entité heurtée relève de EntityImpactEffects ; une charge tenue n'a pas de vitesse (ADR-235 D4).
        if (rule == null || impact.otherEntity() != 0 || !(impact.speed() > rule.thresholdSpeed())) {
            return;
        }
        float amount = (float) (EntityImpacts.fallDamage(impact.speed()) * rule.multiplier());
        if (!(amount > 0f) || assembly.getPassengers().isEmpty()) {
            return;
        }
        Optional<Holder.Reference<DamageType>> type = assembly.level().registryAccess()
                .registryOrThrow(Registries.DAMAGE_TYPE).getHolder(EntityImpactEffects.COLLISION);
        if (type.isEmpty()) {
            if (!collisionTypeMissing) {
                collisionTypeMissing = true;
                LOGGER.warn("AXION : type de dégâts {} absent des données ; les occupants ne sont pas blessés",
                        EntityImpactEffects.COLLISION.location());
            }
            return;
        }
        for (Entity passenger : new ArrayList<>(assembly.getPassengers())) {
            if (passenger instanceof LivingEntity living && living.isAlive()) {
                try {
                    living.hurt(new DamageSource(type.get()), amount);
                } catch (RuntimeException failure) {
                    // Un gestionnaire d'un autre mod qui lève ne doit pas faire désactiver le hook du tick (E-1010).
                    LOGGER.warn("AXION : dégâts à un occupant impossibles — {}", failure.toString());
                }
            }
        }
    }
}
