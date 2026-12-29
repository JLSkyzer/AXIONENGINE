package dev.axion.forge;

import com.mojang.logging.LogUtils;
import dev.axion.definition.DamageSources;
import java.util.Optional;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Convertit un coup de Minecraft sur une assembly en impact (R-705, R-1120, R-1121, CAP-40) : le type de dégâts décide du
 * profil, jamais un nom de véhicule ni de mod. Le point et la normale viennent de ce que le coup sait de son origine ; le
 * reste est au profil.
 */
final class DamageIntake {

    private static final Logger LOGGER = LogUtils.getLogger();

    private DamageIntake() {}

    /**
     * Un coup converti, prêt pour le natif.
     *
     * @param explosion vrai : une explosion, que le natif échantillonne ; faux : un impact ponctuel
     * @param point le point de l'impact, ou le centre de l'explosion
     * @param normal la normale sortante de la pièce frappée (impact ponctuel)
     * @param energy l'énergie de l'impact, ou celle de l'explosion à son centre, en joules
     * @param diameter la portée de l'explosion, en blocs
     * @param sourceId le rang de la source, {@link DamageSources#NO_SOURCE} sans
     * @param origin l'origine, dans l'ordre d'{@code ImpactOrigin}
     * @param flags la nature
     * @param author l'entité auteur, 0 sans
     */
    record Hit(boolean explosion, double[] point, float[] normal, float energy, float diameter, int sourceId, int origin,
            int flags, int author) {}

    /**
     * Convertit un coup.
     *
     * @param target l'assembly frappée
     * @param source le coup
     * @param amount ses points de dégâts
     * @return l'impact à envoyer, {@code null} s'il ne porte aucune énergie
     */
    static Hit convert(AxionEntity target, DamageSource source, float amount) {
        var runtime = RuntimeAccess.get();
        if (runtime == null || !runtime.outcome().config().getBoolean("damage.enabled")) {
            return null;
        }
        String type = source.typeHolder().unwrapKey().map(key -> key.location().toString()).orElse("");
        double defaultEnergy = runtime.outcome().config().getFloat("damage.default_energy_per_point");
        DamageSources.Conversion conversion = runtime.damageSources().convert(type, amount, defaultEnergy,
                message -> LOGGER.warn("AXION : {}", message));
        if (!(conversion.energy() > 0f)) {
            return null;
        }
        AABB box = target.getBoundingBox();
        Vec3 center = box.getCenter();
        Entity attacker = source.getEntity();
        Entity direct = source.getDirectEntity();
        Vec3 origin = source.getSourcePosition();
        int author = attacker != null ? attacker.getId() : direct != null ? direct.getId() : 0;
        if (conversion.sample() == DamageSources.SampleMode.EXPLOSION || conversion.origin() == 1) {
            // R-1121 ne s'applique pas ici : un type sans profil n'est jamais une explosion pour le moteur.
            Vec3 at = origin != null ? origin : center;
            float diameter = DamageSources.explosionDiameter(at.distanceTo(center), amount);
            double perPoint = amount > 0f ? conversion.energy() / amount : 0.0;
            return new Hit(true, new double[] {at.x, at.y, at.z}, new float[] {0f, 1f, 0f},
                    DamageSources.explosionEnergy(diameter, perPoint), diameter, conversion.sourceId(),
                    conversion.origin(), conversion.flags(), author);
        }
        Vec3 point = center;
        Vec3 toward = origin;
        switch (conversion.sample()) {
            case ATTACKER_AIM -> {
                if (attacker != null) {
                    Vec3 eye = attacker.getEyePosition();
                    Vec3 end = eye.add(attacker.getViewVector(1.0f).scale(64.0));
                    Optional<Vec3> hit = box.clip(eye, end);
                    if (hit.isPresent()) {
                        point = hit.get();
                        toward = eye;
                    }
                } else if (direct != null) {
                    point = nearest(box, direct.position());
                    toward = direct.position();
                }
            }
            case DIRECT_ENTITY -> {
                if (direct != null) {
                    point = nearest(box, direct.position());
                    toward = direct.position();
                }
            }
            default -> { }
        }
        Vec3 outward = toward == null ? Vec3.ZERO : toward.subtract(point);
        if (outward.lengthSqr() < 1.0e-12) {
            outward = new Vec3(0.0, 1.0, 0.0);
        }
        outward = outward.normalize();
        return new Hit(false, new double[] {point.x, point.y, point.z},
                new float[] {(float) outward.x, (float) outward.y, (float) outward.z}, conversion.energy(), 0f,
                conversion.sourceId(), conversion.origin(), conversion.flags(), author);
    }

    private static Vec3 nearest(AABB box, Vec3 from) {
        return new Vec3(Math.max(box.minX, Math.min(box.maxX, from.x)), Math.max(box.minY, Math.min(box.maxY, from.y)),
                Math.max(box.minZ, Math.min(box.maxZ, from.z)));
    }
}
