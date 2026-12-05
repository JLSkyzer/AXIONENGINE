package dev.axion.forge.client;

import com.mojang.logging.LogUtils;
import dev.axion.AxionMod;
import dev.axion.api.quality.QualityProfile;
import dev.axion.forge.QualityNotices;
import dev.axion.forge.RuntimeAccess;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.quality.ModQuality;
import dev.axion.quality.QualityController;
import dev.axion.quality.QualityViews;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

/**
 * La qualité de ce client pour les mods (ADR-191 D7, R-1769) : les niveaux et les crans du gouverneur, et le palier de
 * la simulation de ce processus. Ses changements sont dits à la fin du tick du client.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientQuality {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static ModQuality mods;

    private ClientQuality() {}

    /** Pose cette vue pour {@code AxionApi.quality()} et {@code AxionApi.forceQuality()}. */
    static void install() {
        mods = new ModQuality(AxionRenderPass.quality(), ClientQuality::requireClientThread,
                line -> LOGGER.info("AXION : {}", line));
        QualityNotices.installClient(() -> Minecraft.getInstance().isSameThread(), ClientQuality::profile, mods);
    }

    private static void requireClientThread() {
        if (!Minecraft.getInstance().isSameThread()) {
            throw new IllegalStateException("la qualité se force et se rend sur le thread principal du client");
        }
    }

    private static QualityProfile profile() {
        QualityController quality = AxionRenderPass.quality();
        AxionRuntime runtime = RuntimeAccess.get();
        return new QualityProfile(QualityViews.subsystems(quality), Optional.of(QualityViews.render(quality)),
                QualityViews.simulation(runtime.degradationLevel(), runtime.degradationP95Ns(),
                        runtime.degradationBudgetNs()));
    }

    /** Quitter le monde rend les prises des mods (ADR-192 D10) : aucune ne survit à la partie qui l'a demandée. */
    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        if (mods != null) {
            mods.releaseAll();
        }
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            QualityNotices.clientTick();
        }
    }
}
