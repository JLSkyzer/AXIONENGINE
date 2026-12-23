package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.definition.Intakes;
import dev.axion.seat.SeatPlacement;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * L'aspiration des propulseurs (ADR-214 D9, CAP-92) : au serveur, à chaque tick, les entités et les items du cône d'un
 * {@code intake} sont tirés vers son entrée ; ce qui atteint le disque d'entrée est avalé, si aucun écouteur
 * ({@link dev.axion.api.assembly.ThrusterIngestListener}) ne le refuse. Pas encore de dégâts (CAP-94, jalon M7) : un item
 * avalé traverse et ressort derrière à la vitesse du jet ; un être vivant est retenu à l'entrée, sans dommage.
 *
 * <p>Ce n'est pas prédit : ce sont des entités de Minecraft, que seul le serveur déplace ; le client les voit bouger au
 * rythme du réseau. Le nombre d'entités examinées par tick est plafonné par {@code physics.intake_max_entities} ; ce qui
 * dépasse n'est ni tiré ni avalé ce tick-là, et le journal le dit à débit limité.
 */
final class ThrusterIntakes {

    private static final Logger LOGGER = LoggerFactory.getLogger(ThrusterIntakes.class);

    /** Une seconde de tick, en secondes, et les ticks par seconde. */
    private static final double DT = 0.05;
    private static final double TICKS_PER_SECOND = 20.0;

    /** Un item ressort derrière le node du propulseur à cette distance, en blocs. */
    private static final double EXIT_OFFSET = 0.6;

    /** Au plus un journal de dépassement par minute (R-1011). */
    private static final long JOURNAL_INTERVAL_TICKS = 1200L;

    private static volatile int maxEntities = 64;
    private static long lastJournal = Long.MIN_VALUE;

    private ThrusterIntakes() {}

    /**
     * Règle le plafond d'entités examinées par tick et par assembly.
     *
     * @param value {@code physics.intake_max_entities}
     */
    static void limit(int value) {
        maxEntities = Math.max(1, value);
    }

    /**
     * Tire et avale pour une assembly, un tick.
     *
     * @param assembly l'assembly, au serveur
     */
    static void pull(AxionEntity assembly) {
        if (!(assembly.level() instanceof ServerLevel level)) {
            return;
        }
        List<Intakes.Intake> intakes = assembly.intakes();
        if (intakes.isEmpty()) {
            return;
        }
        float[] levels = assembly.thrusterLevels();
        float[] counts = new float[Math.max(levels.length, assembly.thrusterNames().size())];
        List<String> nodes = assembly.assetNodeNames();
        Assembly view = null;
        for (Intakes.Intake intake : intakes) {
            double thrust = intake.thruster() < levels.length ? Math.abs(levels[intake.thruster()]) : 0.0;
            if (!(thrust > 0.0)) {
                continue;
            }
            SeatPlacement.Pose entrance = assembly.nodePose(nodes.indexOf(intake.node()));
            if (entrance == null) {
                continue;
            }
            Quaternionf rotation = new Quaternionf(entrance.rotation()[0], entrance.rotation()[1],
                    entrance.rotation()[2], entrance.rotation()[3]);
            Vector3d axis = rotation.transform(new Vector3d(intake.axis()[0], intake.axis()[1], intake.axis()[2]));
            if (axis.lengthSquared() < 1.0e-9) {
                continue;
            }
            axis.normalize();
            Vec3 at = new Vec3(entrance.x(), entrance.y(), entrance.z());
            double reach = intake.length() * (1.0 + intake.tanHalfAngle()) + intake.radius();
            AABB box = new AABB(at.x - reach, at.y - reach, at.z - reach, at.x + reach, at.y + reach, at.z + reach);
            List<Entity> found = level.getEntities(assembly, box, entity -> candidate(assembly, entity));
            if (found.size() > maxEntities) {
                journal(level.getGameTime(), assembly, found.size());
                found = found.subList(0, maxEntities);
            }
            for (Entity entity : found) {
                Vec3 centre = entity.getBoundingBox().getCenter();
                Vector3d relative = new Vector3d(centre.x - at.x, centre.y - at.y, centre.z - at.z);
                double along = relative.dot(axis);
                double distance = relative.length();
                boolean inside = distance <= intake.radius();
                if (!inside) {
                    if (along <= 0.0 || along > intake.length()) {
                        continue;
                    }
                    Vector3d across = new Vector3d(relative).fma(-along, axis);
                    if (across.length() > along * intake.tanHalfAngle() + intake.radius()) {
                        continue;
                    }
                    double strength = intake.pull() * thrust * (1.0 - along / intake.length());
                    Vec3 step = new Vec3(-relative.x / distance, -relative.y / distance, -relative.z / distance)
                            .scale(strength * DT / TICKS_PER_SECOND);
                    push(entity, entity.getDeltaMovement().add(step));
                    continue;
                }
                if (view == null) {
                    view = ForgeAxionApi.view(assembly);
                }
                if (refused(view, intake.name(), entity)) {
                    continue;
                }
                counts[intake.thruster()] += 1f;
                swallow(assembly, intake, entity, at, axis, nodes);
            }
        }
        assembly.setIngested(counts);
    }

    /** {@return vrai si l'entité peut être tirée : vivante, hors spectateur, ni l'assembly, ni ce qu'elle porte} */
    private static boolean candidate(AxionEntity assembly, Entity entity) {
        return entity.isAlive() && !entity.isSpectator() && !(entity instanceof AxionEntity)
                && !entity.isPassengerOfSameVehicle(assembly) && !assembly.hasPassenger(entity)
                && !(entity instanceof ServerPlayer player && player.getAbilities().flying);
    }

    private static boolean refused(Assembly view, String thruster, Entity entity) {
        var listeners = ContentListeners.ingestListeners();
        boolean refused = false;
        for (var entry : listeners) {
            refused |= ContentListeners.call(entry.listener(), entry.modId(), "ce qu'avale un propulseur",
                    () -> entry.listener().ingesting(view, thruster, entity), Boolean.FALSE);
        }
        return refused;
    }

    /**
     * Avale : un item traverse et ressort derrière le node du propulseur, à la vitesse du jet ; tout le reste est retenu à
     * l'entrée, à la vitesse de l'assembly (ADR-214 D9, Q6).
     */
    private static void swallow(AxionEntity assembly, Intakes.Intake intake, Entity entity, Vec3 entrance,
            Vector3d axis, List<String> nodes) {
        Vec3 carried = assembly.linearVelocityBlocksPerTick();
        if (entity instanceof ItemEntity) {
            SeatPlacement.Pose thruster = assembly.nodePose(nodes.indexOf(assembly.thrusterNode(intake.thruster())));
            Vec3 exit = thruster == null ? entrance : new Vec3(thruster.x(), thruster.y(), thruster.z());
            Vec3 behind = exit.add(-axis.x * EXIT_OFFSET, -axis.y * EXIT_OFFSET, -axis.z * EXIT_OFFSET);
            double jet = intake.exhaustSpeed() / TICKS_PER_SECOND;
            entity.teleportTo(behind.x, behind.y, behind.z);
            push(entity, carried.add(-axis.x * jet, -axis.y * jet, -axis.z * jet));
        } else {
            push(entity, carried);
        }
    }

    private static void push(Entity entity, Vec3 motion) {
        entity.setDeltaMovement(motion);
        entity.hurtMarked = true;
    }

    private static void journal(long tick, AxionEntity assembly, int found) {
        if (lastJournal == Long.MIN_VALUE || tick - lastJournal >= JOURNAL_INTERVAL_TICKS) {
            lastJournal = tick;
            LOGGER.warn("AXION : aspiration de {} — {} entités dans le cône, {} examinées ce tick "
                    + "(physics.intake_max_entities)", assembly.getUUID(), found, maxEntities);
        }
    }
}
