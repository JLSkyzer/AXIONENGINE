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
 * Le rendu d'un occupant réglé par son siège (ADR-177 D1, ADR-209 D3), chez le client : sa taille, sa pose, son
 * inclinaison, et le lacet de son siège.
 *
 * <p>Avant que Minecraft ne dessine un passager d'assembly, {@link RenderLivingEvent.Pre} met le dessin à l'échelle
 * du siège et l'y assoit, face à son avant et penché avec lui ({@link OccupantTilt#seated}), <b>autour du point du
 * siège</b>, et dit à {@link AxionEntity#shouldRiderSit()} si l'occupant est debout ; {@link RenderLivingEvent.Post}
 * défait l'un et l'autre.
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
        /** L'inclinaison du buste vers l'avant, en degrés. */
        final float lean;
        /** L'écart du lacet du corps de Minecraft à celui du siège, en degrés, 0 sans siège connu. */
        final float gap;
        /** L'inclinaison posée, {@code null} sans ; {@code null} aussi une fois remplacée pour le nom. */
        Quaternionf tilt;
        /** Le déplacement qui l'a remplacée pour le nom, {@code null} sans. */
        Vector3f shift;

        Drawing(LivingEntity entity, double anchor, float scale, Quaternionf tilt, boolean ride, float lean, float gap) {
            this.entity = entity;
            this.anchor = anchor;
            this.scale = scale;
            this.tilt = tilt;
            this.ride = ride;
            this.lean = lean;
            this.gap = gap;
        }
    }

    /** Les bras vers l'avant, de 66°, rapprochés de 11° chacun vers un guidon. */
    public static final float RIDE_ARM_PITCH = -1.15f;
    public static final float RIDE_ARM_YAW = 0.2f;
    /**
     * Les jambes à 52° vers l'avant du siège, vers des repose-pieds (la pose assise : 81°, à l'horizontale), ouvertes
     * de 7° et de 13° : de part et d'autre de la selle et du réservoir, les pieds sous les hanches et devant. À 74° et
     * ouvertes de 20°, elles passaient à l'horizontale au-dessus du réservoir, et de dos l'une sortait sur le côté (film
     * d'ADR-215, 2026-12-17). Le buste ne les rabat pas : {@link #ride} en retire l'inclinaison.
     */
    public static final float RIDE_LEG_PITCH = -0.9f;
    public static final float RIDE_LEG_YAW = 0.12f;
    public static final float RIDE_LEG_ROLL = 0.22f;
    /** Le lacet de la tête d'un occupant au plus, de chaque côté de l'avant du siège : celui d'une monture vivante. */
    static final float HEAD_YAW_LIMIT = 85f;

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
        float bodyYaw = Mth.rotLerp(event.getPartialTick(), entity.yBodyRotO, entity.yBodyRot);
        float[] seat = screen ? null : seatRotation(entity, event.getPartialTick());
        // Assis, le corps regarde l'avant du siège ; debout, il se tourne où il veut, comme à pied.
        boolean seated = occupant.pose() != Seating.Pose.STAND;
        Quaternionf tilt = drawing(seat, occupant.lean(), bodyYaw, seated);
        if (tilt != null) {
            turn(stack, anchor, tilt);
        }
        drawing = new Drawing(entity, anchor, occupant.scale(), tilt, occupant.pose() == Seating.Pose.RIDE,
                occupant.lean(), seat == null || !seated ? 0f : Mth.wrapDegrees(bodyYaw - SeatPlacement.yaw(seat)));
    }

    /**
     * {@return ce que {@code Pre} pose sur le dessin d'un occupant, autour du point de son siège, {@code null} rien} Le
     * siège, puis le buste. Assis, lacet du siège compris : le corps regarde l'avant du siège quel que soit le lacet que
     * Minecraft lui donne (ADR-209, tranche 5) ; debout, le corps garde son écart au siège (D3).
     *
     * @param seat la rotation monde du siège à cette image, {@code [x, y, z, w]}, {@code null} inconnue ou dans un écran
     * @param lean l'inclinaison du buste vers l'avant, en degrés
     * @param bodyYaw le lacet du corps que Minecraft dessine, en degrés
     * @param seated vrai si l'occupant est assis ({@code sit}, {@code ride})
     */
    static Quaternionf drawing(float[] seat, float lean, float bodyYaw, boolean seated) {
        Quaternionf tilt = null;
        if (seat != null) {
            float[] q = seated ? OccupantTilt.seated(seat, bodyYaw) : OccupantTilt.of(seat);
            tilt = OccupantTilt.level(q) ? null : new Quaternionf(q[0], q[1], q[2], q[3]);
        }
        return turned(tilt, lean, bodyYaw);
    }

    /**
     * La tête et la posture d'un occupant (ADR-209 D4, tranche 5), à la fin de {@code HumanoidModel.setupAnim}
     * ({@code HumanoidModelPostureMixin}) : la tête au lacet du regard dans le repère du siège, et en {@code ride} les
     * bras tendus vers un guidon, les jambes de part et d'autre de la selle. Rien hors du dessin d'un occupant : ni le
     * bras à la première personne, ni un autre être.
     *
     * @param entity l'être dont le modèle s'anime
     * @param model son modèle
     */
    public static void pose(LivingEntity entity, HumanoidModel<?> model) {
        Drawing shown = drawing;
        if (shown == null || shown.entity != entity) {
            return;
        }
        posture(model, shown.ride, shown.lean, shown.gap);
    }

    /**
     * La posture d'un occupant dessiné, sur ce que Minecraft a posé.
     *
     * @param model son modèle
     * @param ride vrai en posture de pilote
     * @param lean l'inclinaison du buste vers l'avant, en degrés
     * @param gap l'écart du lacet de son corps à celui du siège, en degrés
     */
    static void posture(HumanoidModel<?> model, boolean ride, float lean, float gap) {
        // Minecraft tourne la tête de l'écart du regard au corps ; le dessin a mis le corps au lacet du siège : la tête y
        // reçoit l'écart du corps au siège, et regarde où le joueur regarde, bornée comme sur une monture vivante.
        float head = Mth.wrapDegrees((float) Math.toDegrees(model.head.yRot) + gap);
        model.head.yRot = (float) Math.toRadians(Mth.clamp(head, -HEAD_YAW_LIMIT, HEAD_YAW_LIMIT));
        model.hat.copyFrom(model.head);
        if (ride) {
            ride(model, lean);
        }
    }

    /**
     * Pose bras et jambes en posture de pilote, sur ce que Minecraft a déjà posé (la tête et le buste restent). Le buste
     * penche le dessin entier : les jambes, posées sur le véhicule, en retirent l'inclinaison ; les bras la gardent.
     */
    static void ride(HumanoidModel<?> model, float lean) {
        float legPitch = RIDE_LEG_PITCH - (float) Math.toRadians(lean);
        model.rightArm.xRot = RIDE_ARM_PITCH;
        model.rightArm.yRot = -RIDE_ARM_YAW;
        model.rightArm.zRot = 0f;
        model.leftArm.xRot = RIDE_ARM_PITCH;
        model.leftArm.yRot = RIDE_ARM_YAW;
        model.leftArm.zRot = 0f;
        model.rightLeg.xRot = legPitch;
        model.rightLeg.yRot = RIDE_LEG_YAW;
        model.rightLeg.zRot = RIDE_LEG_ROLL;
        model.leftLeg.xRot = legPitch;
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
     * {@return la rotation monde de son siège à la pose dessinée de cette image, {@code null} inconnue} Celle-là même où
     * {@code SeatedPassengers} l'a posé.
     */
    static float[] seatRotation(LivingEntity entity, float partialTick) {
        if (!(entity.getVehicle() instanceof AxionEntity assembly) || !assembly.interpolating()) {
            return null;
        }
        SeatPlacement.Pose seat = assembly.seatPoseAt(assembly.seatOf(entity), assembly.renderPose(partialTick));
        return seat == null ? null : seat.rotation();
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
