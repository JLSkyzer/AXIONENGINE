package dev.axion.forge.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.axion.AxionMod;
import dev.axion.config.ConfigLoader;
import dev.axion.config.ConfigSchema.Scope;
import dev.axion.debug.DebugOverlays;
import dev.axion.debug.DevMode;
import dev.axion.diag.DiagDump;
import dev.axion.diag.DiagReport;
import dev.axion.diag.ErrorHistory;
import dev.axion.diag.MetricsExport;
import dev.axion.quality.QualityCommands;
import dev.axion.quality.QualityLevel;
import dev.axion.quality.QualitySubsystem;
import dev.axion.forge.DiagInstall;
import dev.axion.forge.RuntimeAccess;
import dev.axion.lifecycle.AxionRuntime;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Commandes client d'AXION (C-71) : {@code /axion debug <overlay> on|off} (C-67, ADR-121),
 * {@code /axion metrics export client} (ADR-133 D1, ADR-144), {@code /axion render quality} (R-842, ADR-192 D8) et
 * {@code /axion diag dump client} (R-442).
 *
 * <p>L'état d'un overlay et les niveaux de qualité sont propres au client (R-800) : la commande ne quitte pas le
 * client. Sa racine {@code axion} ne porte que ces branches complètes ; Forge transmet au serveur
 * toute commande client inconnue, incomplète ou à argument inconnu, si bien que
 * {@code /axion spawn}, {@code /axion metrics} et {@code /axion metrics export} y arrivent comme
 * avant. Ne sont proposés que les overlays implémentés.
 *
 * <p>Les overlays exigent le mode développeur (§31.3, décision 2 d'ADR-121) : sans
 * {@code -Daxion.dev=true}, la commande refuse et n'allume rien (R-2270).
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class AxionClientCommands {

    private static final Logger LOGGER = LoggerFactory.getLogger("axion");

    private AxionClientCommands() {}

    /**
     * Enregistre les commandes client.
     *
     * @param event enregistrement des commandes client
     */
    @SubscribeEvent
    public static void onRegister(RegisterClientCommandsEvent event) {
        register(event.getDispatcher());
    }

    /**
     * Ajoute {@code /axion debug <overlay> on|off}, {@code /axion metrics export client},
     * {@code /axion render quality [<sous-système> [<niveau|auto>]]}, {@code /axion deform quality [<niveau|auto>]} (R-842)
     * et {@code /axion diag dump client} au répartiteur des commandes client.
     *
     * @param dispatcher répartiteur des commandes client
     */
    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> debug = Commands.literal("debug");
        for (DebugOverlays.Overlay overlay : DebugOverlays.Overlay.values()) {
            debug.then(Commands.literal(overlay.commandName())
                    .then(Commands.literal("on")
                            .executes(context -> toggle(context.getSource(), overlay, true)))
                    .then(Commands.literal("off")
                            .executes(context -> toggle(context.getSource(), overlay, false))));
        }
        // Seule la feuille `client` s'exécute ici : `metrics` et `metrics export` restent des
        // chemins incomplets côté client, que Forge transmet au serveur.
        LiteralArgumentBuilder<CommandSourceStack> metrics = Commands.literal("metrics")
                .then(Commands.literal("export")
                        .then(Commands.literal("client")
                                .executes(context -> exportClient(context.getSource()))));
        LiteralArgumentBuilder<CommandSourceStack> quality = Commands.literal("quality")
                .executes(context -> showQuality(context.getSource()));
        List<String> words = new ArrayList<>();
        for (QualityLevel level : QualityLevel.values()) {
            words.add(level.token());
        }
        words.add("auto");
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            quality.then(qualityOf(subsystem.token(), subsystem, words));
        }
        // Les autres feuilles de `deform` sont au serveur, à qui Forge les transmet.
        LiteralArgumentBuilder<CommandSourceStack> deform = Commands.literal("deform")
                .then(qualityOf("quality", QualitySubsystem.DEFORMATION, words));
        LiteralArgumentBuilder<CommandSourceStack> diag = Commands.literal("diag")
                .then(Commands.literal("dump")
                        .then(Commands.literal("client").executes(context -> dumpClient(context.getSource()))));
        dispatcher.register(Commands.literal("axion")
                .then(debug)
                .then(metrics)
                .then(diag)
                .then(deform)
                .then(Commands.literal("render").then(quality)));
    }

    /** {@return la branche qui dit le niveau d'un sous-système, et le règle} */
    private static LiteralArgumentBuilder<CommandSourceStack> qualityOf(String name, QualitySubsystem subsystem,
            List<String> words) {
        LiteralArgumentBuilder<CommandSourceStack> branch = Commands.literal(name)
                .executes(context -> say(context.getSource(),
                        List.of(QualityCommands.describe(AxionRenderPass.quality(), subsystem, I18n::get))));
        for (String word : words) {
            branch.then(Commands.literal(word)
                    .executes(context -> setQuality(context.getSource(), subsystem, word)));
        }
        return branch;
    }

    /** L'état de la qualité de ce client, et la machine qu'il décrit (ADR-192 D7, D8), dans la langue du jeu (D11). */
    private static int showQuality(CommandSourceStack source) {
        List<String> lines = new ArrayList<>(QualityCommands.report(AxionRenderPass.quality(), I18n::get));
        lines.add(RenderHardware.probe().describe(I18n::get));
        return say(source, lines);
    }

    /** Force un niveau pour la session, ou rend un sous-système au gouverneur (R-842). */
    private static int setQuality(CommandSourceStack source, QualitySubsystem subsystem, String word) {
        QualityCommands.Answer answer = QualityCommands.set(AxionRenderPass.quality(), subsystem, word, I18n::get);
        if (!answer.applied()) {
            source.sendFailure(
                    Component.translatable("axion.diag.quality.failure", String.join("\n", answer.lines())));
            return 0;
        }
        // Commande qui change un état : journalisée avec son auteur (R-810).
        LOGGER.info("AXION : qualité {} = {} demandée par {}", subsystem.token(), word, source.getTextName());
        return say(source, answer.lines());
    }

    private static int say(CommandSourceStack source, List<String> lines) {
        for (String line : lines) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    /**
     * Écrit l'export des métriques de ce client (ADR-133 D1, ADR-144). Sur un client relié à un
     * serveur distant, {@code /axion metrics export} s'exécute sur le serveur et ne voit pas le
     * rendu du client ; celle-ci écrit ce que mesure le runtime du client, par le même chemin
     * ({@link MetricsExport}). En solo, ce runtime est aussi celui du serveur intégré.
     */
    private static int exportClient(CommandSourceStack source) {
        AxionRuntime runtime = RuntimeAccess.get();
        String json = runtime == null ? null : runtime.metricsJson();
        if (json == null) {
            source.sendFailure(Component.literal("AXION : runtime natif inactif, aucune métrique à exporter"));
            return 0;
        }
        Path gameDir = runtime.gameDir();
        if (gameDir == null) {
            source.sendFailure(Component.literal("AXION : répertoire de jeu inconnu"));
            return 0;
        }
        Path target;
        try {
            target = MetricsExport.write(json, gameDir, MetricsExport.CLIENT_PREFIX, LocalDateTime.now());
        } catch (IOException failure) {
            // Un export qui n'aboutit pas se dit : le taire laisserait croire qu'un fichier existe.
            source.sendFailure(Component.literal("AXION : export impossible — " + failure.getMessage()));
            return 0;
        }
        LOGGER.info("AXION : métriques du client exportées dans {} par {}", target, source.getTextName());
        source.sendSuccess(() -> Component.literal("AXION : métriques du client exportées dans " + target), false);
        return 1;
    }

    /**
     * Écrit l'archive de diagnostic de ce client (R-442) : celle du serveur, plus ce que lui seul connaît — la machine
     * graphique, les capacités du rendu, la qualité et ses causes, sa configuration. Les noms des joueurs vus sont
     * masqués.
     */
    private static int dumpClient(CommandSourceStack source) {
        AxionRuntime runtime = RuntimeAccess.get();
        Path gameDir = runtime == null ? null : runtime.gameDir();
        if (gameDir == null) {
            source.sendFailure(Component.literal("AXION : répertoire de jeu inconnu"));
            return 0;
        }
        List<DiagDump.Section> sections = new ArrayList<>(DiagReport.sections(runtime, DiagInstall.versions(),
                DiagInstall.mods(), ErrorHistory.GLOBAL.recent()));
        List<String> graphics = new ArrayList<>();
        graphics.add(RenderHardware.probe().describe());
        if (runtime.renderCapabilities() != null) {
            graphics.addAll(runtime.renderCapabilities().describe());
        }
        sections.add(new DiagDump.Section("rendu.txt", graphics));
        sections.add(new DiagDump.Section("qualite.txt", QualityCommands.report(AxionRenderPass.quality())));
        sections.add(new DiagDump.Section("configuration-client.txt", DiagReport.configuration(
                ConfigLoader.load(Scope.CLIENT, FMLPaths.CONFIGDIR.get(), System.getProperties()))));
        Minecraft minecraft = Minecraft.getInstance();
        List<String> players = new ArrayList<>();
        players.add(minecraft.getUser().getName());
        if (minecraft.getConnection() != null) {
            minecraft.getConnection().getOnlinePlayers()
                    .forEach(info -> players.add(info.getProfile().getName()));
        }
        Path target;
        try {
            target = DiagDump.write(gameDir, "diag-client-", sections, LocalDateTime.now(),
                    new DiagDump.Redaction(players, System.getProperty("user.home", "")));
        } catch (IOException failure) {
            source.sendFailure(Component.literal("AXION : archive de diagnostic impossible — " + failure.getMessage()));
            return 0;
        }
        LOGGER.info("AXION : /axion diag dump client demandé par {} — {}", source.getTextName(), target);
        source.sendSuccess(() -> Component.literal("AXION : diagnostic du client écrit dans " + target), false);
        return 1;
    }

    /** Allume ou éteint un overlay, en mode développeur seulement. */
    private static int toggle(CommandSourceStack source, DebugOverlays.Overlay overlay, boolean on) {
        if (!DevMode.enabled()) {
            source.sendFailure(Component.literal("Les overlays de debug exigent le mode développeur (-D"
                    + DevMode.PROPERTY + "=true)."));
            return 0;
        }
        AxionRenderPass.overlays().set(overlay, on);
        // Commande qui change un état : journalisée avec son auteur (R-810).
        LOGGER.info(
                "AXION : overlay de debug {} {} par {}",
                overlay.commandName(),
                on ? "allumé" : "éteint",
                source.getTextName());
        if (!on) {
            source.sendSuccess(() -> Component.literal("Overlay " + overlay.commandName() + " éteint."), false);
            return 1;
        }
        source.sendSuccess(
                () -> Component.literal("Overlay " + overlay.commandName() + " allumé — " + legendOf(overlay) + "."),
                false);
        if (Minecraft.getInstance().getSingleplayerServer() == null) {
            // Les corps natifs vivent avec le serveur : un client distant n'en a aucun (C-51).
            source.sendSuccess(
                    () -> Component.literal("Monde distant : aucun corps natif de ce côté, l'overlay restera vide."),
                    false);
        }
        return 1;
    }

    /** {@return la légende des couleurs d'un overlay} */
    private static String legendOf(DebugOverlays.Overlay overlay) {
        return DebugOverlayRenderer.legendOf(overlay);
    }
}
