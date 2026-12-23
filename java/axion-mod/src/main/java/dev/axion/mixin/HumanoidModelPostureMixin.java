package dev.axion.mixin;

import dev.axion.forge.client.OccupantRender;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * La posture de pilote d'un occupant (ADR-209 D4, CAP-80 ; cible de §26.2 acceptée par ADR-209, amendement A135).
 *
 * <p>Minecraft réécrit les membres d'un modèle humanoïde dans {@code HumanoidModel.setupAnim}, après
 * {@code RenderLivingEvent.Pre}, et aucun évènement ne lui succède : à la fin de la méthode, {@link OccupantRender#pose}
 * tourne la tête de l'occupant que le rendu dessine vers son regard, dans le repère de son corps dessiné
 * (ADR-209, tranche 5 ; amendement A275), et pose les bras et les jambes de la pose {@code ride}. Rien n'est remplacé ni annulé (R-1921) : hors de ce dessin,
 * ou en cas d'échec de l'injection, le modèle reste celui de Minecraft. Client seul.
 */
@Mixin(HumanoidModel.class)
public abstract class HumanoidModelPostureMixin {

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void axion$posture(LivingEntity entity, float limbSwing, float limbSwingAmount, float ageInTicks,
            float netHeadYaw, float headPitch, CallbackInfo ci) {
        OccupantRender.pose(entity, (HumanoidModel<?>) (Object) this, netHeadYaw, headPitch);
    }
}
