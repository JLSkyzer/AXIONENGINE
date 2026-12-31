package dev.axion.forge.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.axion.AxionMod;
import dev.axion.config.AxionConfig;
import dev.axion.diag.OverlayReport;
import dev.axion.diag.OverlayVisibility;
import dev.axion.diag.Texts;
import dev.axion.diag.TickRate;
import dev.axion.forge.AxionEntity;
import dev.axion.forge.RuntimeAccess;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.lifecycle.HookGuard;
import dev.axion.physics.SimulationJournal;
import dev.axion.render.RenderCapabilities;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * L'overlay de diagnostic à l'écran (C-73, fiche 5.60, ADR-192 D8 et D11) : {@code overlay.enabled} le montre,
 * {@link #TOGGLE} — sans touche au départ, à lier dans le menu Contrôles du jeu — le bascule hors de tout écran. Ses
 * lignes ({@link OverlayReport}), dans la langue du jeu, se relèvent deux fois par seconde, et seulement quand il se
 * montre. F3 le masque, F1 aussi avec le reste de l'interface.
 */
public final class DiagnosticOverlay {

    private static final int BACKGROUND = 0x90000000;
    private static final int TEXT = 0xFFE0E0E0;
    private static final int LINE = 10;
    private static final long PERIOD_NANOS = 500_000_000L;

    /** Catégorie de la touche d'AXION dans les options. */
    static final String CATEGORY = "key.categories.axion";

    /**
     * La touche qui bascule l'overlay (ADR-192 D11) : la seule touche qu'AXION garde, parce qu'elle ne commande aucun
     * véhicule ; les touches de conduite sont celles des mods ({@link dev.axion.api.input.InputProvider}).
     */
    public static final KeyMapping TOGGLE = new KeyMapping(
            "key.axion.overlay", KeyConflictContext.IN_GAME, InputConstants.UNKNOWN, CATEGORY);

    private static final OverlayVisibility VISIBILITY = new OverlayVisibility();
    private static final TickRate TICK_RATE = new TickRate();
    private static List<String> lines = List.of();
    private static long collectedAt;
    private static int hidden;
    /** Ce que le banc de rendu impose ; {@code null} hors essai. */
    private static Boolean forced;

    private DiagnosticOverlay() {}

    /** L'inscription de l'overlay. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class Registration {

        private Registration() {}

        @SubscribeEvent
        public static void register(RegisterGuiOverlaysEvent event) {
            event.registerAboveAll("diagnostics", DiagnosticOverlay::render);
        }

        @SubscribeEvent
        public static void registerKey(RegisterKeyMappingsEvent event) {
            event.register(TOGGLE);
        }
    }

    /** La touche, et l'oubli à la déconnexion. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static final class Events {

        private Events() {}

        @SubscribeEvent
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            while (TOGGLE.consumeClick()) {
                VISIBILITY.toggle(DashboardOverlay.client().getBoolean("overlay.enabled"));
                collectedAt = 0;
                lines = List.of();
            }
        }

        @SubscribeEvent
        public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
            TICK_RATE.forget();
            lines = List.of();
            collectedAt = 0;
        }
    }

    /**
     * Impose que l'overlay se montre ou non (banc de rendu, C-73) ; {@code null} rend la main à l'option et à la
     * touche.
     *
     * @param shown imposé, ou {@code null}
     */
    public static void forceShown(Boolean shown) {
        forced = shown;
        lines = List.of();
    }

    /** {@return les lignes relevées au dernier dessin} */
    public static List<String> shownLines() {
        return lines;
    }

    /** {@return les lignes repliées que le dernier dessin n'a pas pu montrer} */
    public static int hiddenLines() {
        return hidden;
    }

    private static void render(ForgeGui gui, GuiGraphics graphics, float partialTick, int width, int height) {
        Minecraft minecraft = Minecraft.getInstance();
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null || minecraft.level == null || minecraft.options.renderDebug) {
            return;
        }
        boolean visible = VISIBILITY.visible(DashboardOverlay.client().getBoolean("overlay.enabled"));
        if (forced != null ? !forced : !visible) {
            return;
        }
        long now = System.nanoTime();
        if (lines.isEmpty() || now - collectedAt >= PERIOD_NANOS) {
            collectedAt = now;
            lines = collect(minecraft, runtime, now);
        }
        draw(graphics, minecraft.font, minecraft.getWindow().getGuiScale(), width, height);
    }

    private static List<String> collect(Minecraft minecraft, AxionRuntime runtime, long now) {
        Texts texts = I18n::get;
        MinecraftServer server = minecraft.getSingleplayerServer();
        OptionalDouble tps;
        if (server != null) {
            float millis = server.getAverageTickTime();
            tps = OptionalDouble.of(millis <= 50f ? 20.0 : 1000.0 / millis);
        } else {
            TICK_RATE.sample(minecraft.level.getGameTime(), now);
            tps = TICK_RATE.tps();
        }
        int assemblies = 0;
        int asleep = 0;
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof AxionEntity assembly) {
                assemblies++;
                if (assembly.asleep()) {
                    asleep++;
                }
            }
        }
        var client = new OverlayReport.Client(minecraft.getFps(), tps, server == null, assemblies, asleep);

        RenderCapabilities capabilities = runtime.renderCapabilities();
        AxionRenderPass.FrameStats frame = AxionRenderPass.lastFrame();
        var render = new OverlayReport.Render(
                capabilities == null ? texts.get("axion.diag.backend.none") : capabilities.backendLine(texts),
                capabilities == null ? List.of() : capabilities.summary(texts),
                frame == null ? 0 : frame.assemblies(), frame == null ? 0 : frame.withAsset(),
                AxionRenderPass.lastTriangles(), AxionRenderPass.nativeDrawCalls(), AxionRenderPass.textureBytes(),
                AxionRenderPass.meshBytes(), new OverlayReport.Deformed(DeformClient.shown(), AxionRenderPass.deformBytes(),
                        DeformClient.cpuVertices()[0], DeformClient.cpuVertices()[1]));

        List<String> hooks = new ArrayList<>();
        for (HookGuard guard : runtime.guards().values()) {
            if (guard.isDisabled()) {
                hooks.add(texts.get("axion.diag.overlay.hook_failures", guard.name(), guard.consecutiveFailures()));
            }
        }
        boolean operational = runtime.isOperational();
        Optional<String> simulation = operational && runtime.degradationLevel() > 0
                ? Optional.of(SimulationJournal.describe(runtime.degradationLevel(), runtime.degradationP95Ns(),
                        runtime.degradationBudgetNs(), texts))
                : Optional.empty();
        var health = new OverlayReport.Health(
                runtime.nativeFault(), hooks, simulation, AxionRenderPass.gpuDegraded(texts));

        AxionConfig common = operational ? runtime.outcome().config() : null;
        AxionConfig own = DashboardOverlay.client();
        return OverlayReport.lines(client, render, AxionRenderPass.quality(), health, runtime.metricsJson(), key -> {
            Object value = common == null ? null : common.values().get(key);
            if (value == null) {
                value = own.values().get(key);
            }
            return value instanceof Long limit ? limit : -1;
        }, texts);
    }

    /**
     * Les lignes en deux colonnes, repliées à la moitié de l'écran. Trop longues pour l'échelle de l'interface, elles
     * s'écrivent plus petit, d'un cran de pixel à la fois jusqu'à un pixel d'écran par point de police ; ce qui déborde
     * encore se compte.
     */
    private static void draw(GuiGraphics graphics, Font font, double guiScale, int width, int height) {
        int steps = Math.max(1, (int) guiScale);
        for (int pixels = steps; ; pixels--) {
            float scale = (float) pixels / steps;
            int across = (int) (width / scale);
            int rows = Math.max(1, ((int) (height / scale) - 8) / LINE);
            List<FormattedCharSequence> wrapped = new ArrayList<>();
            for (String line : lines) {
                wrapped.addAll(font.split(Component.literal(line), across / 2 - 8));
            }
            if (wrapped.size() > rows * 2 && pixels > 1) {
                continue;
            }
            graphics.pose().pushPose();
            graphics.pose().scale(scale, scale, 1f);
            columns(graphics, font, wrapped, across, rows);
            graphics.pose().popPose();
            return;
        }
    }

    private static void columns(GuiGraphics graphics, Font font, List<FormattedCharSequence> wrapped, int width,
            int rows) {
        int shown = Math.min(wrapped.size(), rows * 2);
        if (shown < wrapped.size()) {
            shown--;
        }
        for (int rank = 0; rank < shown; rank++) {
            line(graphics, font, wrapped.get(rank), 4 + (rank / rows) * (width / 2), 4 + (rank % rows) * LINE);
        }
        hidden = wrapped.size() - shown;
        if (hidden > 0) {
            line(graphics, font, Component.translatable("axion.diag.overlay.more", hidden).getVisualOrderText(),
                    4 + width / 2, 4 + (rows - 1) * LINE);
        }
    }

    private static void line(GuiGraphics graphics, Font font, FormattedCharSequence text, int x, int y) {
        graphics.fill(x - 2, y - 1, x + font.width(text) + 2, y + LINE - 1, BACKGROUND);
        graphics.drawString(font, text, x, y, TEXT, false);
    }
}
