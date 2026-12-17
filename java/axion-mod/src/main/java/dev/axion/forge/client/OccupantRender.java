package dev.axion.forge.client;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.axion.AxionMod;
import dev.axion.definition.Seating;
import dev.axion.forge.AxionEntity;
import dev.axion.forge.OccupantStance;
import dev.axion.seat.OccupantTilt;
import dev.axion.seat.SeatPlacement;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.client.event.RenderNameTagEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Le rendu d'un occupant réglé par son siège (ADR-177 D1, ADR-209 D3), chez le client, sans Mixin : sa taille, sa pose
 * et son inclinaison.
 *
 * <p>Avant que Minecraft ne dessine un passager d'assembly, {@link RenderLivingEvent.Pre} met le dessin à l'échelle
 * du siège et le penche avec lui ({@link OccupantTilt}), <b>autour du point du siège</b>, et dit à
 * {@link AxionEntity#shouldRiderSit()} si l'occupant est debout ; {@link RenderLivingEvent.Post} défait l'un et l'autre.
 * Seul le dessin change : la boîte de collision, la sortie sûre (R-711) et ce que le serveur lit restent ceux d'un
 * joueur droit.
 *
 * <p>{@code Pre} s'écoute le dernier ({@code LOWEST}), sans les dessins annulés : un mod qui annule le dessin avant
 * AXION n'en reçoit ni échelle ni inclinaison. La pile de matrices garde sa hauteur : l'échelle et l'inclinaison se
 * posent sur la matrice courante et se défont par leurs inverses, sans {@code pushPose} ni {@code popPose}. Si un autre
 * mod annule le dessin après AXION, {@code Post} ne vient pas, et ce qui est posé reste sur la matrice de cette entité,
 * que le répartiteur de Minecraft dépile avec elle.
 *
 * <p>Le nom affiché se dessine sur la matrice que {@code Pre} a laissée : {@link RenderNameTagEvent}, émis même sans
 * nom, y remplace l'inclinaison par le seul déplacement de la tête, et le nom reste droit au-dessus d'elle. L'aperçu
 * d'un écran (l'inventaire) ne penche pas.
 *
 * <p>Le buste d'une pose (ADR-209 D4, {@code lean}) penche le dessin entier vers l'avant du corps, autour du même point :
 * le point du siège assis, les pieds debout.
 *
 * <p>Tous les clients lisent la même definition et la même pose dessinée : un autre joueur voit l'occupant à la même
 * échelle, penché de même.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class OccupantRender {

    /** Ce que {@code Pre} a posé sur le dessin en cours. */
    private static final class Drawing {
        final LivingEntity entity;
        final double anchor;
        final float scale;
        /** Vrai si l'occupant prend la posture de pilote (ADR-209 D4, {@code ride}). */
        final boolean ride;
        /** L'inclinaison posée, {@code null} sans ; {@code null} aussi une fois remplacée pour le nom. */
        Quaternionf tilt;
        /** Le déplacement qui l'a remplacée pour le nom, {@code null} sans. */
        Vector3f shift;

        Drawing(LivingEntity entity, double anchor, float scale, Quaternionf tilt, boolean ride) {
            this.entity = entity;
            this.anchor = anchor;
            this.scale = scale;
            this.tilt = tilt;
            this.ride = ride;
        }
    }

    /** Les bras vers l'avant, de 66°, rapprochés de 11° chacun vers un guidon. */
    public static final float RIDE_ARM_PITCH = -1.15f;
    public static final float RIDE_ARM_YAW = 0.2f;
    /**
     * Les cuisses à 74° vers l'avant (la pose assise : 81°), écartées de 20° et de 6° : de part et d'autre d'une selle.
     * Moins relevées, le buste penché les faisait passer sous un plancher (film du 2026-12-17).
     */
    public static final float RIDE_LEG_PITCH = -1.3f;
    public static final float RIDE_LEG_YAW = 0.35f;
    public static final float RIDE_LEG_ROLL = 0.1f;

    /** Le dessin en cours ; {@code null} entre deux. Le rendu est d'un seul fil, et un dessin n'en contient pas d'autre. */
    private static Drawing drawing;
    /** Vrai pendant qu'un écran se dessine : un être vivant y est un aperçu. */
    private static boolean screen;

    private OccupantRender() {}

    /** Avant le dessin d'un être vivant : si c'est l'occupant réglé d'une assembly, son échelle, son inclinaison, sa pose. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPre(RenderLivingEvent.Pre<?, ?> event) {
        LivingEntity entity = event.getEntity();
        drawing = null;
        Seating.Occupant occupant = occupantOf(entity);
        OccupantStance.standing(occupant != null && occupant.pose() == Seating.Pose.STAND);
        if (occupant == null) {
            return;
        }
        PoseStack stack = event.getPoseStack();
        double anchor = anchor(entity);
        if (occupant.scale() != 1f) {
            about(stack, anchor, occupant.scale());
        }
        Quaternionf tilt = turned(screen ? null : tilt(entity, event.getPartialTick()), occupant.lean(),
                Mth.rotLerp(event.getPartialTick(), entity.yBodyRotO, entity.yBodyRot));
        if (tilt != null) {
            turn(stack, anchor, tilt);
        }
        drawing = new Drawing(entity, anchor, occupant.scale(), tilt, occupant.pose() == Seating.Pose.RIDE);
    }

    /**
     * La posture de pilote (ADR-209 D4), à la fin de {@code HumanoidModel.setupAnim} ({@code HumanoidModelPostureMixin}) :
     * les bras tendus vers un guidon, les jambes de part et d'autre de la selle. Rien hors du dessin d'un occupant que
     * son siège met en {@code ride} : ni le bras à la première personne, ni un autre être.
     *
     * @param entity l'être dont le modèle s'anime
     * @param model son modèle
     */
    public static void pose(LivingEntity entity, HumanoidModel<?> model) {
        Drawing shown = drawing;
        if (shown == null || !shown.ride || shown.entity != entity) {
            return;
        }
        ride(model);
    }

    /** Pose bras et jambes en posture de pilote, sur ce que Minecraft a déjà posé (la tête et le buste restent). */
    static void ride(HumanoidModel<?> model) {
        model.rightArm.xRot = RIDE_ARM_PITCH;
        model.rightArm.yRot = -RIDE_ARM_YAW;
        model.rightArm.zRot = 0f;
        model.leftArm.xRot = RIDE_ARM_PITCH;
        model.leftArm.yRot = RIDE_ARM_YAW;
        model.leftArm.zRot = 0f;
        model.rightLeg.xRot = RIDE_LEG_PITCH;
        model.rightLeg.yRot = RIDE_LEG_YAW;
        model.rightLeg.zRot = RIDE_LEG_ROLL;
        model.leftLeg.xRot = RIDE_LEG_PITCH;
        model.leftLeg.yRot = -RIDE_LEG_YAW;
        model.leftLeg.zRot = -RIDE_LEG_ROLL;
    }

    /** Le nom de l'occupant penché : droit, au-dessus de sa tête penchée. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onNameTag(RenderNameTagEvent event) {
        Drawing shown = drawing;
        if (shown == null || shown.tilt == null || event.getEntity() != shown.entity) {
            return;
        }
        Vector3f shift = straighten(event.getPoseStack(), shown.anchor, shown.tilt,
                shown.entity.getNameTagOffsetY());
        shown.tilt = null;
        shown.shift = shift;
    }

    /** Après le dessin : l'échelle, l'inclinaison et la pose reviennent à celles de Minecraft. */
    @SubscribeEvent
    public static void onPost(RenderLivingEvent.Post<?, ?> event) {
        Drawing shown = drawing;
        drawing = null;
        if (shown != null && shown.entity == event.getEntity()) {
            PoseStack stack = event.getPoseStack();
            if (shown.tilt != null) {
                turn(stack, shown.anchor, new Quaternionf(shown.tilt).conjugate());
            } else if (shown.shift != null) {
                stack.translate(-shown.shift.x, -shown.shift.y, -shown.shift.z);
            }
            if (shown.scale != 1f) {
                about(stack, shown.anchor, 1f / shown.scale);
            }
        }
        OccupantStance.standing(false);
    }

    /** Un écran commence à se dessiner : ses êtres vivants sont des aperçus. */
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onScreen(ScreenEvent.Render.Pre event) {
        screen = true;
    }

    /** L'écran est dessiné. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onScreenDrawn(ScreenEvent.Render.Post event) {
        screen = false;
    }

    /** {@return ce que son siège règle de cet être, {@code null} s'il n'est pas passager d'une assembly} */
    private static Seating.Occupant occupantOf(LivingEntity entity) {
        return entity.getVehicle() instanceof AxionEntity assembly ? assembly.occupantOf(entity) : null;
    }

    /**
     * {@return l'inclinaison de son siège à la pose dessinée de cette image, {@code null} droit ou inconnu} Celle-là même
     * où {@code SeatedPassengers} l'a posé.
     */
    static Quaternionf tilt(LivingEntity entity, float partialTick) {
        if (!(entity.getVehicle() instanceof AxionEntity assembly) || !assembly.interpolating()) {
            return null;
        }
        SeatPlacement.Pose seat = assembly.seatPoseAt(assembly.seatOf(entity), assembly.renderPose(partialTick));
        if (seat == null) {
            return null;
        }
        float[] tilt = OccupantTilt.of(seat.rotation());
        return OccupantTilt.level(tilt) ? null : new Quaternionf(tilt[0], tilt[1], tilt[2], tilt[3]);
    }

    /**
     * {@return l'inclinaison du siège, suivie de celle du buste (ADR-209 D4), {@code null} sans l'une ni l'autre} Le buste
     * penche vers l'avant du corps : autour de sa droite, une fois le lacet du corps posé par Minecraft, qu'elle traverse.
     *
     * @param tilt l'inclinaison du siège, {@code null} droit
     * @param lean l'inclinaison du buste vers l'avant, en degrés
     * @param bodyYaw le lacet du corps que Minecraft dessine, en degrés
     */
    static Quaternionf turned(Quaternionf tilt, float lean, float bodyYaw) {
        if (lean == 0f) {
            return tilt;
        }
        float yaw = (float) Math.toRadians(180.0 - bodyYaw);
        Quaternionf bent = new Quaternionf().rotationY(yaw).rotateX((float) Math.toRadians(-lean)).rotateY(-yaw);
        return tilt == null ? bent : new Quaternionf(tilt).mul(bent);
    }

    /**
     * {@return la hauteur du point du siège au-dessus des pieds du passager, dans le repère du dessin} Les pieds sont
     * posés au siège, décalage de monture compris : le point du siège est donc l'opposé de ce décalage.
     */
    static double anchor(LivingEntity entity) {
        return entity.getVehicle() instanceof AxionEntity assembly ? -assembly.riderOffset(entity) : 0.0;
    }

    /** Multiplie la matrice courante par une mise à l'échelle uniforme de centre {@code (0, height, 0)}. */
    static void about(PoseStack stack, double height, float factor) {
        stack.translate(0.0, height, 0.0);
        stack.scale(factor, factor, factor);
        stack.translate(0.0, -height, 0.0);
    }

    /**
     * Remplace sur la matrice courante l'inclinaison posée autour de {@code (0, height, 0)} par le seul déplacement du point
     * {@code (0, top, 0)} : ce qui se dessine ensuite autour de lui, droit, y suit ce point penché.
     *
     * @return le déplacement posé, que {@code translate} de son opposé défait
     */
    static Vector3f straighten(PoseStack stack, double height, Quaternionf tilt, double top) {
        turn(stack, height, new Quaternionf(tilt).conjugate());
        float above = (float) (top - height);
        Vector3f shift = tilt.transform(new Vector3f(0f, above, 0f)).sub(0f, above, 0f);
        stack.translate(shift.x, shift.y, shift.z);
        return shift;
    }

    /** Multiplie la matrice courante par une rotation de centre {@code (0, height, 0)}. */
    static void turn(PoseStack stack, double height, Quaternionf rotation) {
        stack.translate(0.0, height, 0.0);
        stack.mulPose(rotation);
        stack.translate(0.0, -height, 0.0);
    }
}
