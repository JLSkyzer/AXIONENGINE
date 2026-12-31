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
     * @param area l'aire de contact, en m², 0 : au solveur de la déduire
     * @param mass la masse effective, en kg, 0 : inconnue
     * @param cause l'identifiant du type de dégâts de Minecraft, {@code axion:api} pour un impact de l'API
     * @param ticket le ticket que l'API attend, {@code null} pour un coup de Minecraft (ADR-243 D5)
     */
    record Hit(boolean explosion, double[] point, float[] normal, float energy, float diameter, int sourceId, int origin,
            int flags, int author, float area, float mass, String cause, dev.axion.damage.Tickets.Ticket ticket) {

        /** Un coup de Minecraft : sans aire ni masse, sans ticket. */
        Hit(boolean explosion, double[] point, float[] normal, float energy, float diameter, int sourceId, int origin,
                int flags, int author, String cause) {
            this(explosion, point, normal, energy, diameter, sourceId, origin, flags, author, 0f, 0f, cause, null);
        }

        /** {@return ce coup, d'une énergie multipliée par {@code factor}} */
        Hit scaled(float factor) {
            return new Hit(explosion, point, normal, energy * factor, diameter, sourceId, origin, flags, author, area,
                    mass, cause, ticket);
        }
    }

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
            // R-1121 ne s'applique pas ici : un type sans profil n'est jamais une explosion pour le moteur. Une explosion sans
            // entité source n'a pas de position : l'événement de Minecraft l'a donnée à l'assembly avant ses dégâts. À défaut,
            // et seulement alors, le coup vient du centre de la boîte.
            Vec3 at = explosionCenter(origin, target.takeExplosionCenter(target.level().getGameTime()), center);
            // Minecraft mesure la distance de l'entité (sa position) au centre, et la part de l'entité que le centre voit : la
            // portée se retrouve des mêmes mesures, que le jeu vient de faire et que l'on refait, au même état du monde.
            double exposure = net.minecraft.world.level.Explosion.getSeenPercent(at, target);
            float diameter = DamageSources.explosionDiameter(at.distanceTo(target.position()), amount, exposure);
            double perPoint = amount > 0f ? conversion.energy() / amount : 0.0;
            return new Hit(true, new double[] {at.x, at.y, at.z}, new float[] {0f, 1f, 0f},
                    DamageSources.explosionEnergy(diameter, perPoint, exposure), diameter, conversion.sourceId(),
                    conversion.origin(), conversion.flags(), author, type);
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
            default -> {
                // Un bloc chauffe ou pique la pièce qu'il touche, pas le centre de l'engin.
                BlockHarm.Contact contact = target.blockContact();
                if (contact != null) {
                    point = nearest(box, contact.at());
                    toward = point.add(contact.normal());
                }
            }
        }
        Vec3 outward = toward == null ? Vec3.ZERO : toward.subtract(point);
        if (outward.lengthSqr() < 1.0e-12) {
            outward = new Vec3(0.0, 1.0, 0.0);
        }
        outward = outward.normalize();
        return new Hit(false, new double[] {point.x, point.y, point.z},
                new float[] {(float) outward.x, (float) outward.y, (float) outward.z}, conversion.energy(), 0f,
                conversion.sourceId(), conversion.origin(), conversion.flags(), author, type);
    }

    /**
     * {@return le centre d'une explosion que {@code hurt} reçoit} La source le donne quand une entité l'a causée ; sinon
     * l'événement de Minecraft, qui part avant les dégâts, l'a annoncé à l'assembly ; à défaut seulement, le centre de sa boîte.
     * Un centre pris à la boîte met la distance à zéro, donc la portée retrouvée sous la taille de l'assembly : l'échantillonnage
     * du natif n'atteint alors aucune pièce.
     *
     * @param source {@code DamageSource.getSourcePosition()}, {@code null} sans entité source
     * @param announced le centre que {@code ExplosionEvent.Detonate} a annoncé ce tick, {@code null} sans
     * @param boxCenter le centre de la boîte de l'assembly
     */
    static Vec3 explosionCenter(Vec3 source, Vec3 announced, Vec3 boxCenter) {
        if (source != null) {
            return source;
        }
        return announced != null ? announced : boxCenter;
    }

    private static Vec3 nearest(AABB box, Vec3 from) {
        return new Vec3(Math.max(box.minX, Math.min(box.maxX, from.x)), Math.max(box.minY, Math.min(box.maxY, from.y)),
                Math.max(box.minZ, Math.min(box.maxZ, from.z)));
    }
}
