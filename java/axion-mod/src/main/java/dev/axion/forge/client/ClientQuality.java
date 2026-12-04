package dev.axion.forge.client;

import dev.axion.AxionMod;
import dev.axion.api.quality.QualityProfile;
import dev.axion.forge.QualityNotices;
import dev.axion.forge.RuntimeAccess;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.quality.QualityController;
import dev.axion.quality.QualityViews;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * La qualité de ce client pour les mods (ADR-191 D7, R-1769) : les niveaux et les crans du gouverneur, et le palier de
 * la simulation de ce processus. Ses changements sont dits à la fin du tick du client.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientQuality {

    private ClientQuality() {}

    /** Pose cette vue pour {@code AxionApi.quality()}. */
    static void install() {
        QualityNotices.installClient(() -> Minecraft.getInstance().isSameThread(), ClientQuality::profile);
    }

    private static QualityProfile profile() {
        QualityController quality = AxionRenderPass.quality();
        AxionRuntime runtime = RuntimeAccess.get();
        return new QualityProfile(QualityViews.subsystems(quality), Optional.of(QualityViews.render(quality)),
                QualityViews.simulation(runtime.degradationLevel(), runtime.degradationP95Ns(),
                        runtime.degradationBudgetNs()));
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            QualityNotices.clientTick();
        }
    }
}
