package dev.axion.forge;

import dev.axion.AxionMod;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * L'élan d'un être vivant qu'une assembly vient de pousser (ADR-210 D5). Vanilla retire au sol près de la moitié de la
 * vitesse d'une entité à chaque tick : l'assembly devait la lui rendre à chaque fois, et un animal la freinait bien plus que
 * sa masse ; un mob sans IA, dont le jeu n'applique jamais la vitesse, ne bougeait pas du tout. Tant que dure son élan,
 * l'entité le garde, freiné par le frottement d'un corps qui glisse ({@code μ·g}, {@code μ} d'après le bloc : une poussée
 * plus faible que ce frottement ne l'ébranle pas) ; un mob sans IA est déplacé ici. Sous {@value #AT_REST} bloc par tick,
 * le jeu reprend la main. Rien n'est déplacé sans avoir été poussé. Serveur seul.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class KnockedEntities {

    /** Vitesse horizontale, en blocs par tick, sous laquelle l'élan s'arrête : celle que vanilla annule. */
    private static final double AT_REST = 0.003;

    /** La gravité, en blocs par tick et par tick : 9,81 m/s². */
    private static final double GRAVITY_PER_TICK = 9.81 / 400.0;

    /** Gravité et traînée verticale de vanilla, pour le mob sans IA que le jeu ne fait pas tomber. */
    private static final double FALL_PER_TICK = 0.08;

    private static final double VERTICAL_DRAG = 0.98;

    /** L'élan horizontal, en blocs par tick. Thread du serveur seul. */
    private static final Map<LivingEntity, Vec3> MOMENTUM = new WeakHashMap<>();

    private KnockedEntities() {}

    /**
     * Donne à un être vivant la variation de vitesse d'un choc, ajoutée à l'élan qu'il garde et non à ce que le frottement de
     * vanilla en a laissé. La seule réaction d'un appui, verticale, ne fait naître aucun élan.
     *
     * @param target l'entité poussée
     * @param change la variation de vitesse, en blocs par tick
     */
    static void push(LivingEntity target, Vec3 change) {
        AuthoritativeThread.require();
        Vec3 now = target.getDeltaMovement();
        Vec3 kept = MOMENTUM.get(target);
        if (kept == null) {
            // Le jeu n'applique pas la vitesse d'un mob sans IA : arrêté, il n'en a pas, quoi qu'on y ait écrit.
            kept = target instanceof Mob mob && mob.isNoAi() ? Vec3.ZERO : new Vec3(now.x, 0.0, now.z);
        }
        Vec3 next = kept.add(change.x, 0.0, change.z);
        if (next.horizontalDistance() < AT_REST) {
            MOMENTUM.remove(target);
            target.push(change.x, change.y, change.z);
            return;
        }
        MOMENTUM.put(target, next);
        target.setDeltaMovement(next.x, now.y + change.y, next.z);
        target.hasImpulse = true;
    }

    /** @param event le début du tick d'un être vivant */
    @SubscribeEvent
    public static void onLivingTick(LivingEvent.LivingTickEvent event) {
        LivingEntity living = event.getEntity();
        if (living.level().isClientSide() || MOMENTUM.isEmpty()) {
            return;
        }
        Vec3 kept = MOMENTUM.get(living);
        if (kept == null) {
            return;
        }
        AuthoritativeThread.require();
        boolean statue = living instanceof Mob mob && mob.isNoAi();
        Vec3 now = living.getDeltaMovement();
        // Un bloc heurté au tick précédent a annulé la composante qui butait.
        if (living.horizontalCollision) {
            kept = new Vec3(now.x == 0.0 ? 0.0 : kept.x, 0.0, now.z == 0.0 ? 0.0 : kept.z);
        }
        double speed = kept.horizontalDistance();
        if (living.onGround()) {
            var under = living.blockPosition().below();
            float slip = living.level().getBlockState(under).getFriction(living.level(), under, living);
            // Un bloc ordinaire (0,6) donne μ = 0,6 ; la glace (0,98), 0,03.
            speed = Math.max(0.0, speed - Math.max(0.0, 1.0 - slip) * 1.5 * GRAVITY_PER_TICK);
        }
        if (!living.isAlive() || living.isPassenger() || speed < AT_REST) {
            MOMENTUM.remove(living);
            if (statue) {
                living.setDeltaMovement(Vec3.ZERO);
            }
            return;
        }
        Vec3 next = kept.scale(speed / kept.horizontalDistance());
        MOMENTUM.put(living, next);
        double fall = statue && !living.isNoGravity() ? (now.y - FALL_PER_TICK) * VERTICAL_DRAG : now.y;
        living.setDeltaMovement(next.x, fall, next.z);
        if (statue) {
            living.move(MoverType.SELF, living.getDeltaMovement());
        }
    }
}
