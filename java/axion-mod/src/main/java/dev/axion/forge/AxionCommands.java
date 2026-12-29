package dev.axion.forge;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.axion.api.content.ContentKind;
import dev.axion.bridge.NativeBridge;
import dev.axion.content.RegisteredContent;
import dev.axion.definition.ContentDescriptions;
import dev.axion.definition.VehicleExtensions;
import dev.axion.diag.AssetsReport;
import dev.axion.diag.BenchRunner;
import dev.axion.diag.BuildInfo;
import dev.axion.diag.DefinitionsReport;
import dev.axion.diag.DiagDump;
import dev.axion.diag.DiagReport;
import dev.axion.diag.EntityMetrics;
import dev.axion.diag.ErrorHistory;
import dev.axion.diag.MetricsExport;
import dev.axion.diag.MetricsReport;
import dev.axion.diag.RegistriesReport;
import dev.axion.diag.SchemaTwoWriter;
import dev.axion.diag.StatusReport;
import dev.axion.entity.AssemblySpawns;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.render.DefinitionRender;
import dev.axion.render.InstanceView;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.CompoundTagArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;

/**
 * Commandes d'AXION (C-71).
 *
 * <p>Les branches existent à mesure que les composants qu'elles pilotent
 * existent : état, métriques, assets, configuration, et depuis C-50 la
 * création et le retrait d'assemblies.
 *
 * <p>La commande exige le niveau de permission des opérateurs. Elle ne divulgue
 * aucune donnée de joueur, mais décrit l'installation — chemins, versions,
 * causes de désactivation — et cela n'a pas à être visible de tous. C'est
 * l'option conservatrice, que rien n'oblige à conserver si l'usage montre le
 * contraire.
 */
final class AxionCommands {

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private AxionCommands() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * Enregistre les commandes d'AXION.
     *
     * @param dispatcher répartiteur de commandes du serveur
     * @param runtime cycle de vie à interroger
     * @param devReload le rechargement en développement (ADR-162 D9)
     */
    static void register(CommandDispatcher<CommandSourceStack> dispatcher, AxionRuntime runtime,
            DevReload devReload) {
        // ADR-243 D10 : les branches du dommage et de la simulation, fondues dans la même racine par Brigadier.
        dispatcher.register(DamageCommands.root(runtime));
        dispatcher.register(
                Commands.literal("axion")
                        .requires(source -> CommandGate.allowed(source, "axion"))
                        .then(Commands.literal("status")
                                .executes(context -> {
                                    // Le rapport est composé hors de toute API
                                    // de plateforme ; ici on ne fait que
                                    // l'afficher.
                                    return send(context.getSource(), StatusReport.of(runtime));
                                }))
                        // R-442 : l'archive de diagnostic, locale.
                        .then(Commands.literal("diag")
                                .then(Commands.literal("dump")
                                        .executes(context -> dump(context.getSource(), runtime))))
                        .then(Commands.literal("metrics")
                                .executes(context -> metrics(context.getSource(), runtime))
                                .then(Commands.literal("export")
                                        .executes(context ->
                                                export(context.getSource(), runtime))))
                        .then(Commands.literal("assets")
                                .then(Commands.literal("list")
                                        .executes(context -> send(
                                                context.getSource(),
                                                AssetsReport.list(runtime.assets()))))
                                .then(Commands.literal("info")
                                        .then(Commands.argument("chemin", StringArgumentType.greedyString())
                                                .executes(context -> send(
                                                        context.getSource(),
                                                        AssetsReport.info(
                                                                runtime.assets(),
                                                                StringArgumentType.getString(
                                                                        context, "chemin"))))))
                                .then(Commands.literal("reload")
                                        .executes(context -> reloadAssets(context.getSource(), runtime))))
                        // CAP-42 : voir en jeu les definitions chargées, et pourquoi une autre a été refusée.
                        .then(Commands.literal("defs")
                                .then(Commands.literal("list")
                                        .executes(context -> send(
                                                context.getSource(),
                                                DefinitionsReport.list(runtime.definitions()))))
                                .then(Commands.literal("info")
                                        .then(Commands.argument("definition", ResourceLocationArgument.id())
                                                .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                                                        definitionsEtRefus(runtime), builder))
                                                .executes(context -> send(
                                                        context.getSource(),
                                                        DefinitionsReport.info(
                                                                runtime.definitions(),
                                                                ResourceLocationArgument.getId(context, "definition")
                                                                        .toString(),
                                                                cle -> RegisteredContent
                                                                        .entry(ContentKind.DEFINITION, cle)
                                                                        .map(entree -> entree.source()),
                                                                runtime::scaleVariantsOf))))))
                        // ADR-193 D1, R-1773 : les registres résolus, tels qu'un mod les lit.
                        .then(Commands.literal("registry")
                                .then(registry("materials", () -> ids(runtime.definitions().physicsMaterials().ids()),
                                        asked -> RegistriesReport.entries("matériaux",
                                                ContentDescriptions.materials(runtime.definitions().physicsMaterials()),
                                                asked)))
                                .then(registry("tires", () -> ids(runtime.definitions().tires().ids()),
                                        asked -> RegistriesReport.entries("pneus",
                                                ContentDescriptions.tires(runtime.definitions().tires()), asked)))
                                .then(registry("groups", () -> ids(runtime.definitions().collisionGroups().ids()),
                                        asked -> RegistriesReport.groups(ContentDescriptions
                                                .collisionGroups(runtime.definitions().collisionGroups()), asked)))
                                // ADR-190, axe Diagnostic : ce que les mods ont enregistré, et qui.
                                .then(registered("sources", "sources", () -> owned(
                                        VehicleExtensions.current().addonSources(),
                                        VehicleExtensions.SourceEntry::id, VehicleExtensions.SourceEntry::owner)))
                                .then(registered("channels", "canaux", () -> owned(
                                        VehicleExtensions.current().addonChannels(),
                                        VehicleExtensions.ChannelEntry::id, VehicleExtensions.ChannelEntry::owner)))
                                .then(registered("actions", "actions", () -> owned(
                                        VehicleExtensions.current().actions(),
                                        VehicleExtensions.Handler::id, VehicleExtensions.Handler::owner)))
                                .then(registered("interactions", "interactions", () -> owned(
                                        VehicleExtensions.current().interactions(),
                                        VehicleExtensions.Handler::id, VehicleExtensions.Handler::owner)))
                                // ADR-243 D14 : qui fournit les entrées des véhicules, le moteur n'en ayant aucune.
                                .then(registered("inputs", "fournisseurs d'entrées", () -> owned(
                                        VehicleExtensions.current().inputProviders(),
                                        VehicleExtensions.InputProviderEntry::id,
                                        VehicleExtensions.InputProviderEntry::owner)))
                                .then(Commands.literal("sections")
                                        .executes(context -> send(context.getSource(), RegistriesReport.mods(
                                                "sections de definition",
                                                VehicleExtensions.current().sectionOwners(),
                                                "valide ses sections"))))
                                .then(Commands.literal("data")
                                        .executes(context -> send(context.getSource(), RegistriesReport.mods(
                                                "données envoyées", ContentListeners.syncedNamespaces(),
                                                "envoie ses données aux clients")))))
                        // ADR-190, axe Diagnostic : l'état des nodes et les données des mods d'une assembly.
                        .then(Commands.literal("nodes")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> nodes(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))
                                        // CAP-39 : retirer une cause d'un node, celle d'un mod absent comprise.
                                        .then(Commands.literal("show")
                                                .then(Commands.argument("node", StringArgumentType.string())
                                                        .then(Commands.argument("cause",
                                                                StringArgumentType.greedyString())
                                                                .executes(context -> showNode(context.getSource(),
                                                                        EntityArgument.getEntity(context, "cible"),
                                                                        StringArgumentType.getString(context, "node"),
                                                                        StringArgumentType.getString(context,
                                                                                "cause"))))))))
                        // ADR-193, axe Diagnostic : ce que touche un rayon, et qui prend le budget.
                        .then(Commands.literal("raycast")
                                .executes(context -> raycast(context.getSource(), null, null))
                                .then(Commands.argument("de", Vec3Argument.vec3())
                                        .then(Commands.argument("a", Vec3Argument.vec3())
                                                .executes(context -> raycast(context.getSource(),
                                                        Vec3Argument.getVec3(context, "de"),
                                                        Vec3Argument.getVec3(context, "a"))))))
                        .then(Commands.literal("data")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> data(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))))
                        // ADR-201 D2 : le rapport tenu et les écarts de chaque couplage d'une assembly.
                        .then(Commands.literal("couplings")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> couplings(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))))
                        .then(Commands.literal("dev")
                                .then(Commands.literal("reload")
                                        .executes(context -> devReload.run(context.getSource()))))
                        .then(Commands.literal("spawn")
                                .then(Commands.argument("definition", ResourceLocationArgument.id())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                                                runtime.definitions().ids(), builder))
                                        .executes(context -> spawn(
                                                context.getSource(),
                                                runtime,
                                                ResourceLocationArgument.getId(context, "definition"),
                                                context.getSource().getPosition(),
                                                null))
                                        .then(Commands.argument("position", Vec3Argument.vec3())
                                                .executes(context -> spawn(
                                                        context.getSource(),
                                                        runtime,
                                                        ResourceLocationArgument.getId(context, "definition"),
                                                        Vec3Argument.getVec3(context, "position"),
                                                        null))
                                                .then(Commands.argument("nbt", CompoundTagArgument.compoundTag())
                                                        .executes(context -> spawn(
                                                                context.getSource(),
                                                                runtime,
                                                                ResourceLocationArgument.getId(
                                                                        context, "definition"),
                                                                Vec3Argument.getVec3(context, "position"),
                                                                CompoundTagArgument.getCompoundTag(
                                                                        context, "nbt")))))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("cibles", EntityArgument.entities())
                                        .executes(context -> remove(
                                                context.getSource(),
                                                EntityArgument.getEntities(context, "cibles")))))
                        // ADR-171 D4 : poser, ancrer, défaire et lister les attaches d'une assembly.
                        .then(Commands.literal("attach")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .then(Commands.argument("socket", StringArgumentType.word())
                                                .then(Commands.argument("autre", EntityArgument.entity())
                                                        .then(Commands.argument("socket_autre",
                                                                        StringArgumentType.word())
                                                                .executes(context -> attach(context.getSource(),
                                                                        EntityArgument.getEntity(context, "cible"),
                                                                        StringArgumentType.getString(context, "socket"),
                                                                        EntityArgument.getEntity(context, "autre"),
                                                                        StringArgumentType.getString(context,
                                                                                "socket_autre"))))))))
                        .then(Commands.literal("anchor")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .then(Commands.argument("socket", StringArgumentType.word())
                                                .then(Commands.argument("bloc",
                                                                net.minecraft.commands.arguments.coordinates
                                                                        .BlockPosArgument.blockPos())
                                                        .executes(context -> anchor(context.getSource(),
                                                                EntityArgument.getEntity(context, "cible"),
                                                                StringArgumentType.getString(context, "socket"),
                                                                net.minecraft.commands.arguments.coordinates
                                                                        .BlockPosArgument.getLoadedBlockPos(context,
                                                                                "bloc")))))))
                        .then(Commands.literal("detach")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .then(Commands.argument("socket", StringArgumentType.word())
                                                .executes(context -> detach(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"),
                                                        StringArgumentType.getString(context, "socket"))))))
                        // ADR-174, axe Diagnostic : les derniers événements de contenu, de toutes ou d'une assembly.
                        .then(Commands.literal("events")
                                .executes(context -> events(context.getSource(), null))
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> events(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))))
                        .then(Commands.literal("attaches")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> attaches(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))))
                        .then(Commands.literal("variables")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> variables(
                                                context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))))
                        // ADR-207 D6 : l'échelle des distances d'une dimension, ses sources et ses grappes.
                        .then(Commands.literal("dimension")
                                .executes(context -> dimension(context.getSource(), runtime,
                                        context.getSource().getLevel().dimension().location().toString()))
                                .then(Commands.argument("dimension", ResourceLocationArgument.id())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                                                context.getSource().getServer().levelKeys().stream()
                                                        .map(key -> key.location().toString()), builder))
                                        .executes(context -> dimension(context.getSource(), runtime,
                                                ResourceLocationArgument.getId(context, "dimension").toString()))))
                        // ADR-214 D3 : l'environnement en un point, et ce que chaque zone y fait.
                        .then(Commands.literal("env")
                                .executes(context -> environment(context.getSource(), runtime,
                                        context.getSource().getPosition()))
                                .then(Commands.argument("position", Vec3Argument.vec3())
                                        .executes(context -> environment(context.getSource(), runtime,
                                                Vec3Argument.getVec3(context, "position")))))
                        // ADR-207 D6 : la grappe et l'échelle effective d'une assembly.
                        .then(Commands.literal("info")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> info(context.getSource(), runtime,
                                                EntityArgument.getEntity(context, "cible")))))
                        // ADR-204 D10 : les sources qu'une assembly sait lire, et leur valeur au serveur.
                        .then(Commands.literal("sources")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> sources(context.getSource(),
                                                EntityArgument.getEntity(context, "cible"), null))
                                        .then(Commands.argument("prefixe", StringArgumentType.greedyString())
                                                .executes(context -> sources(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"),
                                                        StringArgumentType.getString(context, "prefixe"))))))
                        // ADR-167 D10 : voir, poser et retirer les modificateurs d'une instance.
                        .then(Commands.literal("params")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> params(
                                                context.getSource(), EntityArgument.getEntity(context, "cible"), null))
                                        .then(Commands.literal("set")
                                                .then(Commands.argument("cause", ResourceLocationArgument.id())
                                                        .then(Commands.argument("parametre", StringArgumentType.word())
                                                                .suggests((context, builder) ->
                                                                        SharedSuggestionProvider.suggest(
                                                                                parameterNames(context), builder))
                                                                .then(Commands.argument("operation",
                                                                                StringArgumentType.word())
                                                                        .suggests((context, builder) ->
                                                                                SharedSuggestionProvider.suggest(
                                                                                        OPERATIONS, builder))
                                                                        .then(Commands.argument("quantite",
                                                                                        DoubleArgumentType.doubleArg())
                                                                                .executes(context -> paramsSet(
                                                                                        context.getSource(),
                                                                                        EntityArgument.getEntity(
                                                                                                context, "cible"),
                                                                                        ResourceLocationArgument.getId(
                                                                                                context, "cause"),
                                                                                        StringArgumentType.getString(
                                                                                                context, "parametre"),
                                                                                        StringArgumentType.getString(
                                                                                                context, "operation"),
                                                                                        DoubleArgumentType.getDouble(
                                                                                                context,
                                                                                                "quantite"))))))))
                                        .then(Commands.literal("remove")
                                                .then(Commands.argument("cause", ResourceLocationArgument.id())
                                                        .executes(context -> paramsRemove(
                                                                context.getSource(),
                                                                EntityArgument.getEntity(context, "cible"),
                                                                ResourceLocationArgument.getId(context, "cause"),
                                                                null))
                                                        .then(Commands.argument("parametre", StringArgumentType.word())
                                                                .suggests((context, builder) ->
                                                                        SharedSuggestionProvider.suggest(
                                                                                parameterNames(context), builder))
                                                                .executes(context -> paramsRemove(
                                                                        context.getSource(),
                                                                        EntityArgument.getEntity(context, "cible"),
                                                                        ResourceLocationArgument.getId(
                                                                                context, "cause"),
                                                                        StringArgumentType.getString(
                                                                                context, "parametre"))))))
                                        .then(Commands.argument("parametre", StringArgumentType.word())
                                                .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                                                        parameterNames(context), builder))
                                                .executes(context -> params(
                                                        context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"),
                                                        StringArgumentType.getString(context, "parametre"))))))
                        // ADR-176 D3 : voir, remplir et décharger l'énergie d'un véhicule.
                        .then(Commands.literal("energy")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> energy(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))
                                        .then(Commands.literal("refuel")
                                                .then(Commands.argument("quantite", DoubleArgumentType.doubleArg(0.0))
                                                        .executes(context -> energyRefuel(context.getSource(),
                                                                EntityArgument.getEntity(context, "cible"),
                                                                DoubleArgumentType.getDouble(context, "quantite"), null))
                                                        // ADR-182 D2 : une quantité d'un type, dans la première réserve
                                                        // qui l'accepte.
                                                        .then(Commands.argument("type", ResourceLocationArgument.id())
                                                                .suggests((context, builder) ->
                                                                        SharedSuggestionProvider.suggest(
                                                                                carriers(context), builder))
                                                                .executes(context -> energyRefuel(context.getSource(),
                                                                        EntityArgument.getEntity(context, "cible"),
                                                                        DoubleArgumentType.getDouble(context,
                                                                                "quantite"),
                                                                        ResourceLocationArgument.getId(context, "type")
                                                                                .toString())))))
                                        .then(Commands.literal("battery")
                                                .then(Commands.argument("charge", DoubleArgumentType.doubleArg(0.0))
                                                        .executes(context -> energyBattery(context.getSource(),
                                                                EntityArgument.getEntity(context, "cible"),
                                                                DoubleArgumentType.getDouble(context, "charge")))))))
                        // ADR-217 D6 (A306) : ce que le natif rapporte de chaque chenille d'un véhicule.
                        .then(Commands.literal("tracks")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> tracks(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))))
                        // ADR-176 D4 : voir et poser l'usure des pneus d'un véhicule.
                        .then(Commands.literal("wear")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> wear(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))
                                        .then(Commands.literal("set")
                                                .then(Commands.argument("roue", StringArgumentType.word())
                                                        .suggests((context, builder) ->
                                                                SharedSuggestionProvider.suggest(wheelNames(context),
                                                                        builder))
                                                        .then(Commands.argument("usure",
                                                                        DoubleArgumentType.doubleArg(0.0, 1.0))
                                                                .executes(context -> wearSet(context.getSource(),
                                                                        EntityArgument.getEntity(context, "cible"),
                                                                        StringArgumentType.getString(context, "roue"),
                                                                        DoubleArgumentType.getDouble(context,
                                                                                "usure"))))))
                                        .then(Commands.literal("reset")
                                                .executes(context -> wearSet(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"), null, 0.0)))))
                        // ADR-183 D2 : téléporter une assembly et ce qui lui est attaché.
                        .then(Commands.literal("tp")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .then(Commands.argument("position", Vec3Argument.vec3())
                                                .executes(context -> teleport(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"),
                                                        Vec3Argument.getVec3(context, "position"), Float.NaN))
                                                .then(Commands.argument("lacet",
                                                                com.mojang.brigadier.arguments.FloatArgumentType
                                                                        .floatArg())
                                                        .executes(context -> teleport(context.getSource(),
                                                                EntityArgument.getEntity(context, "cible"),
                                                                Vec3Argument.getVec3(context, "position"),
                                                                com.mojang.brigadier.arguments.FloatArgumentType
                                                                        .getFloat(context, "lacet")))))))
                        // ADR-189 D3, D5 : l'échelle d'une instance, qui multiplie celle de sa definition.
                        .then(Commands.literal("scale")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> scaleShow(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))
                                        .then(Commands.argument("facteur", DoubleArgumentType.doubleArg(0.1, 10.0))
                                                .executes(context -> scale(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"),
                                                        DoubleArgumentType.getDouble(context, "facteur"))))))
                        // ADR-194 D6 : la distance de dessin et le biais de LOD d'une instance.
                        .then(Commands.literal("view")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> viewShow(context.getSource(),
                                                EntityArgument.getEntity(context, "cible")))
                                        .then(Commands.literal("distance")
                                                .then(Commands.argument("blocs",
                                                                DoubleArgumentType.doubleArg(0.0, InstanceView.MAX_DISTANCE))
                                                        .executes(context -> view(context.getSource(),
                                                                EntityArgument.getEntity(context, "cible"),
                                                                view -> view.withRenderDistance(OptionalDouble.of(
                                                                        DoubleArgumentType.getDouble(context, "blocs")))))))
                                        .then(Commands.literal("lod")
                                                .then(Commands.argument("biais",
                                                                IntegerArgumentType.integer(InstanceView.MIN_BIAS,
                                                                        InstanceView.MAX_BIAS))
                                                        .executes(context -> view(context.getSource(),
                                                                EntityArgument.getEntity(context, "cible"),
                                                                view -> view.withLodBias(OptionalInt.of(
                                                                        IntegerArgumentType.getInteger(context, "biais")))))))
                                        .then(Commands.literal("reset")
                                                .executes(context -> view(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"),
                                                        view -> InstanceView.NONE)))))
                        // ADR-183 D3 : figer une assembly, ou la rendre au moteur.
                        .then(Commands.literal("freeze")
                                // ADR-183, axe Diagnostic : toutes les figées des mondes chargés, et qui les tient.
                                .then(Commands.literal("list")
                                        .executes(context -> frozenList(context.getSource())))
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .executes(context -> freeze(context.getSource(),
                                                EntityArgument.getEntity(context, "cible"), true))
                                        .then(Commands.literal("on")
                                                .executes(context -> freeze(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"), true)))
                                        .then(Commands.literal("off")
                                                .executes(context -> freeze(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"), false))
                                                // CAP-39 : retirer une cause nommée, celle d'un mod absent comprise.
                                                .then(Commands.argument("cause", StringArgumentType.greedyString())
                                                        .executes(context -> unfreeze(context.getSource(),
                                                                EntityArgument.getEntity(context, "cible"),
                                                                StringArgumentType.getString(context, "cause")))))
                                        // ADR-183, question K : qui tient le gel.
                                        .then(Commands.literal("causes")
                                                .executes(context -> freezeCauses(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"))))))
                        // ADR-183 D5 : le nom d'une assembly, celui de toute entité de Minecraft.
                        .then(Commands.literal("rename")
                                .then(Commands.argument("cible", EntityArgument.entity())
                                        .then(Commands.argument("nom", StringArgumentType.greedyString())
                                                .executes(context -> rename(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"),
                                                        StringArgumentType.getString(context, "nom"))))))
                        // ADR-178 : qui porte qui, au serveur.
                        .then(Commands.literal("carry")
                                .executes(context -> carried(context.getSource())))
                        .then(Commands.literal("debug")
                                .then(Commands.literal("trace")
                                        .then(Commands.literal("on")
                                                .executes(context -> traceOn(context.getSource(), runtime)))
                                        .then(Commands.literal("off")
                                                .executes(context -> traceOff(context.getSource(), runtime)))))
                        .then(Commands.literal("config")
                                .then(Commands.literal("get")
                                        .then(Commands.argument("clé", StringArgumentType.greedyString())
                                                .executes(context -> configGet(
                                                        context.getSource(),
                                                        runtime,
                                                        StringArgumentType.getString(
                                                                context, "clé"))))))
                        .then(Commands.literal("bench")
                                .then(Commands.argument("scénario", StringArgumentType.word())
                                        .suggests((context, builder) -> SharedSuggestionProvider.suggest(
                                                List.of("ffi"), builder))
                                        .executes(context -> bench(
                                                context.getSource(),
                                                runtime,
                                                StringArgumentType.getString(context, "scénario"),
                                                null))
                                        .then(Commands.literal("--json")
                                                .then(Commands.argument("fichier", StringArgumentType.greedyString())
                                                        .executes(context -> bench(
                                                                context.getSource(),
                                                                runtime,
                                                                StringArgumentType.getString(context, "scénario"),
                                                                StringArgumentType.getString(
                                                                        context, "fichier"))))))));
    }

    /**
     * Exécute un scénario de benchmark en jeu (C-72) et affiche ses statistiques.
     *
     * <p>Refuse si le runtime natif n'est pas prêt : le scénario {@code ffi}
     * mesure un aller-retour natif, qui n'aboutirait pas sinon. La mesure est
     * par lot, donc juste même sous la résolution de {@code nanoTime} (voir
     * {@link BenchRunner}) — contrairement à la calibration de démarrage.
     */
    private static int bench(
            CommandSourceStack source, AxionRuntime runtime, String scenario, String jsonPath) {
        if (!"ffi".equals(scenario)) {
            source.sendFailure(Component.literal(
                    "AXION : scénario inconnu — " + scenario + " (connus : ffi)"));
            return 0;
        }
        var outcome = runtime.outcome();
        if (outcome == null || !outcome.isReady()) {
            source.sendFailure(Component.literal("AXION : runtime natif non prêt"));
            return 0;
        }
        BenchRunner.Result result = BenchRunner.ffi(NativeBridge::nativeAbiVersion);
        LOGGER.info("AXION : /axion bench {} demandé par {} — p50 {} ns/appel",
                scenario, source.getTextName(), String.format(java.util.Locale.ROOT, "%.1f", result.p50Ns()));

        List<String> lines = new ArrayList<>();
        lines.add("AXION ENGINE — benchmark ffi (aller-retour FFI, mesuré par lot)");
        lines.add(String.format(java.util.Locale.ROOT,
                "  p50=%.1f p95=%.1f p99=%.1f ns/appel (min %.1f, max %.1f)",
                result.p50Ns(), result.p95Ns(), result.p99Ns(), result.minNs(), result.maxNs()));
        lines.add("  " + result.calls() + " appels mesurés");

        if (jsonPath != null) {
            Path gameDir = runtime.gameDir();
            if (gameDir == null) {
                source.sendFailure(Component.literal("AXION : répertoire de jeu inconnu"));
                return send(source, lines);
            }
            try {
                // Sous le répertoire de jeu, jamais au chemin reçu : la commande
                // est au niveau 2, et un chemin libre écraserait n'importe quoi.
                Path out = SchemaTwoWriter.targetIn(gameDir, jsonPath);
                // R-2231 : le commit que le build a compilé, pas un marqueur.
                SchemaTwoWriter.write("B-07", scenario, BuildInfo.commit(), result, out);
                // R-810 : une écriture sur le disque se journalise avec son auteur.
                LOGGER.info("AXION : /axion bench {} — résultat schéma 2 écrit dans {} pour {}",
                        scenario, out, source.getTextName());
                lines.add("  résultat schéma 2 écrit dans " + out);
            } catch (IOException | RuntimeException error) {
                source.sendFailure(Component.literal(
                        "AXION : écriture du JSON refusée ou échouée — " + error.getMessage()));
            }
        }
        return send(source, lines);
    }

    /**
     * Force la recompilation de tous les assets (C-71).
     *
     * <p>Commande mutante : R-810 veut qu'elle soit journalisée avec son auteur
     * et ses paramètres. Une recompilation complète se remarque sur un serveur,
     * et savoir qui l'a demandée évite d'en chercher la cause ailleurs.
     */
    private static int reloadAssets(CommandSourceStack source, AxionRuntime runtime) {
        if (runtime.assets() == null) {
            source.sendFailure(Component.literal("AXION : aucun asset découvert"));
            return 0;
        }

        int count = runtime.assets().forceRecompile();
        LOGGER.info("AXION : /axion assets reload demandé par {} — {} asset(s) à recompiler",
                source.getTextName(), count);
        source.sendSuccess(
                () -> Component.literal("AXION : " + count + " asset(s) à recompiler"), true);
        return 1;
    }

    /**
     * Crée une assembly (C-50, C-71).
     *
     * <p>L'entité est construite comme {@code /summon} le fait, pour que le NBT
     * donné s'applique de la même façon, puis liée à sa definition. Commande
     * mutante : journalisée avec son auteur et ses paramètres (R-810).
     */
    private static int spawn(
            CommandSourceStack source,
            AxionRuntime runtime,
            ResourceLocation definition,
            Vec3 position,
            CompoundTag nbt) {
        AuthoritativeThread.require();
        var outcome = runtime.outcome();
        if (outcome == null) {
            source.sendFailure(Component.literal("AXION : configuration non chargée"));
            return 0;
        }
        AssemblySpawns.Decision decision = AssemblySpawns.check(
                runtime.definitions(),
                definition.toString(),
                1,
                outcome.config().getInt("limits.max_spawn_per_command"));
        if (!decision.accepted()) {
            EntityMetrics.GLOBAL.spawnRefused();
            source.sendFailure(Component.literal("AXION : " + decision.refusal()));
            return 0;
        }

        ServerLevel level = source.getLevel();
        CompoundTag tag = nbt == null ? new CompoundTag() : nbt.copy();
        tag.putString("id", AxionEntities.ASSEMBLY.getId().toString());
        Entity entity = EntityType.loadEntityRecursive(tag, level, created -> {
            // Rappel synchrone, mais le bytecode ne le dit pas : il vérifie lui aussi (T-011).
            AuthoritativeThread.require();
            created.moveTo(position.x, position.y, position.z, created.getYRot(), created.getXRot());
            return created;
        });
        if (!(entity instanceof AxionEntity assembly)) {
            EntityMetrics.GLOBAL.spawnRefused();
            source.sendFailure(Component.literal("AXION : l'entité n'a pas pu être construite"));
            return 0;
        }
        // R-2132 : le NBT peut porter d'autres assemblies en passagers, toutes comptées, et rien n'entre à moitié.
        long requested = assembly.getSelfAndPassengers().filter(AxionEntity.class::isInstance).count();
        Optional<String> full = AssemblyCeiling.refusal(level, requested, AssemblyCeiling.limit(runtime));
        if (full.isPresent()) {
            EntityMetrics.GLOBAL.spawnRefused();
            source.sendFailure(Component.literal("AXION : " + full.get()));
            return 0;
        }
        assembly.bind(decision.definition());
        if (source.getEntity() instanceof net.minecraft.server.level.ServerPlayer placer) {
            // ADR-241 D7 : le poseur, rien d'autre.
            assembly.placedBy(placer.getUUID());
        }
        if (!level.tryAddFreshEntityWithPassengers(assembly)) {
            // Même refus que `/summon` : un UUID déjà présent dans le monde.
            EntityMetrics.GLOBAL.spawnRefused();
            source.sendFailure(Component.literal("AXION : UUID déjà présent dans le monde"));
            return 0;
        }

        LOGGER.info("AXION : /axion spawn {} en {} demandé par {}",
                definition, position, source.getTextName());
        source.sendSuccess(() -> Component.literal("AXION : assembly " + definition + " créée"), true);
        return 1;
    }

    /**
     * Retire des assemblies (C-71).
     *
     * <p>Seules les AxionEntity parmi les cibles sont retirées : un sélecteur trop
     * large ne supprime rien d'autre. Journalisée avec son auteur (R-810).
     */
    private static int remove(CommandSourceStack source, Collection<? extends Entity> targets) {
        AuthoritativeThread.require();
        int removed = 0;
        for (Entity target : targets) {
            if (target instanceof AxionEntity) {
                target.discard();
                removed++;
            }
        }
        LOGGER.info("AXION : /axion remove demandé par {} — {} assembly(s) retirée(s)",
                source.getTextName(), removed);
        if (removed == 0) {
            source.sendFailure(Component.literal("AXION : aucune assembly parmi les cibles"));
            return 0;
        }
        int count = removed;
        source.sendSuccess(() -> Component.literal("AXION : " + count + " assembly(s) retirée(s)"), true);
        return count;
    }

    /**
     * Montre les variables d'une assembly (C-71, ADR-163 D2) : pour chacune, sa valeur, son type et ses bornes, ses
     * règles, et ce qui l'a posée en dernier. Lecture seule.
     */
    private static int attach(CommandSourceStack source, Entity target, String socket, Entity other,
            String otherSocket) {
        AttachmentRuntime runtime = AttachmentRuntime.current();
        if (!(target instanceof AxionEntity a) || !(other instanceof AxionEntity b) || runtime == null) {
            source.sendFailure(Component.literal("AXION : les deux cibles ne sont pas des assemblies"));
            return 0;
        }
        return report(source, AttachmentRuntime.acting(source.getEntity(),
                () -> runtime.attach(a, socket, b, otherSocket, java.util.Set.of(), "axion")));
    }

    private static int anchor(CommandSourceStack source, Entity target, String socket,
            net.minecraft.core.BlockPos block) {
        AttachmentRuntime runtime = AttachmentRuntime.current();
        if (!(target instanceof AxionEntity a) || runtime == null) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        return report(source, AttachmentRuntime.acting(source.getEntity(),
                () -> runtime.anchor(a, socket, block, java.util.Set.of(), "axion")));
    }

    private static int report(CommandSourceStack source, dev.axion.api.attach.AttachResult result) {
        if (result.attached()) {
            source.sendSuccess(() -> Component.literal("AXION : attache posée"), true);
            return 1;
        }
        source.sendFailure(Component.literal("AXION : attache refusée — " + result.status() + " : " + result.message()));
        return 0;
    }

    private static int detach(CommandSourceStack source, Entity target, String socket) {
        AttachmentRuntime runtime = AttachmentRuntime.current();
        if (!(target instanceof AxionEntity a) || runtime == null) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        if (!AttachmentRuntime.acting(source.getEntity(), () -> runtime.detach(a, socket, "detached"))) {
            source.sendFailure(Component.literal("AXION : rien n'est attaché au socket " + socket
                    + ", ou un écouteur refuse de le défaire"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("AXION : socket " + socket + " détaché"), true);
        return 1;
    }

    private static int attaches(CommandSourceStack source, Entity target) {
        AttachmentRuntime runtime = AttachmentRuntime.current();
        if (!(target instanceof AxionEntity a) || runtime == null) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        List<dev.axion.api.attach.Attachments.Attachment> list = runtime.list(a);
        List<String> lines = new ArrayList<>();
        lines.add("AXION ENGINE — attaches de " + a.definitionId() + " : " + list.size());
        for (dev.axion.api.attach.Attachments.Attachment attachment : list) {
            String other = attachment.anchor().map(p -> "bloc " + p[0] + " " + p[1] + " " + p[2])
                    .orElse(attachment.other().map(id -> id + " « " + attachment.otherSocket() + " »").orElse("?"));
            lines.add(String.format(java.util.Locale.ROOT, "  %s → %s : %s, longueur %.2f, écart %.3f, tension %.0f N"
                    + " (%s)", attachment.socket(), other, attachment.kind(), attachment.length(), attachment.distance(),
                    attachment.tension(), attachment.owner()));
        }
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), false);
        return list.size();
    }

    private static int events(CommandSourceStack source, Entity target) {
        if (target != null && !(target instanceof AxionEntity)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        List<ContentEventLog.Entry> last = ContentEventLog.last(target == null ? null : target.getUUID());
        List<String> lines = new ArrayList<>();
        lines.add("AXION ENGINE — derniers événements de contenu" + (target == null ? "" : " de "
                + ((AxionEntity) target).definitionId()) + " : " + last.size() + " (au plus " + ContentEventLog.KEPT
                + ")");
        last.forEach(entry -> lines.add(entry.line()));
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), false);
        return last.size();
    }

    /** L'énergie d'une assembly, en lignes lisibles (ADR-176 D3, ADR-182 D2). */
    private static List<String> energyLines(AxionEntity assembly) {
        dev.axion.definition.EnergySpec spec = assembly.energySpec();
        List<String> lines = new java.util.ArrayList<>();
        lines.add("AXION : énergie de " + assembly.definitionId());
        if (!spec.declared()) {
            lines.add("  aucune : la definition ne déclare ni réservoir ni batterie");
            return lines;
        }
        // Un réservoir sans type et une batterie, ceux du schéma 7 : les lignes d'avant.
        boolean plain = spec.stores().stream().allMatch(store -> store.carrier() == null && store.maxFillRate() == 0f
                && store.feed() == null
                && (store.name().equals("fuel") || store.name().equals(dev.axion.definition.EnergySpec.BATTERY)));
        if (!plain) {
            for (int slot = 0; slot < spec.stores().size(); slot++) {
                dev.axion.definition.EnergySpec.Store store = spec.stores().get(slot);
                String role = slot == spec.fuelStore() ? ", brûlée par le moteur"
                        : slot == spec.batteryStore() ? ", celle du démarreur" : "";
                role += assembly.motorsDrawing(store.name()).stream().map(motor -> ", tirée par le moteur " + motor)
                        .collect(java.util.stream.Collectors.joining());
                String rate = store.maxFillRate() > 0f ? String.format(java.util.Locale.ROOT, ", %.4f par seconde au plus",
                        store.maxFillRate()) : "";
                lines.add(String.format(java.util.Locale.ROOT, "  %s (%s%s%s) : %.3f / %.3f (%.1f %%)", store.name(),
                        store.carrier() == null ? "tout" : store.carrier(), role, rate, assembly.storeAmount(slot),
                        store.capacity(), 100.0 * assembly.storeAmount(slot) / store.capacity()));
                if (store.feed() != null) {
                    // ADR-229, CAP-102 : par où elle se vide, à quel débit, et si quelqu'un y est attaché.
                    String socket = store.feed().socket();
                    AttachmentRuntime attachments = AttachmentRuntime.current();
                    boolean held = attachments != null && attachments.list(assembly).stream()
                            .anyMatch(one -> one.socket().equals(socket) && one.other().isPresent());
                    lines.add(String.format(java.util.Locale.ROOT, "    se verse par le socket %s : %.4f par seconde, %s",
                            socket, dev.axion.definition.EnergyFeeds.rate(store,
                                    AttachmentRuntime.effective(assembly.parameters())),
                            held ? "une assembly y est attachée" : "rien n'y est attaché"));
                }
            }
            if (spec.massDeclared()) {
                lines.add(String.format(java.util.Locale.ROOT, "  masse des réserves : %.2f kg",
                        spec.mass(storeAmounts(assembly, spec))));
            }
            return lines;
        }
        if (spec.fuelCapacity() > 0f) {
            lines.add(String.format(java.util.Locale.ROOT, "  carburant : %.3f / %.3f l (%.1f %%)", assembly.fuel(),
                    spec.fuelCapacity(), 100.0 * assembly.fuel() / spec.fuelCapacity()));
            lines.add(String.format(java.util.Locale.ROOT, "  masse du carburant : %.2f kg (%.3f kg par litre)",
                    spec.fuelMass(assembly.fuel()), spec.unitMass()));
        }
        if (spec.batteryCapacity() > 0f) {
            lines.add(String.format(java.util.Locale.ROOT, "  batterie : %.3f / %.3f", assembly.battery(),
                    spec.batteryCapacity()));
        }
        return lines;
    }

    private static double[] storeAmounts(AxionEntity assembly, dev.axion.definition.EnergySpec spec) {
        double[] amounts = new double[spec.stores().size()];
        for (int slot = 0; slot < amounts.length; slot++) {
            amounts[slot] = assembly.storeAmount(slot);
        }
        return amounts;
    }

    /** {@return les types des réserves de la cible, pour la complétion} */
    private static List<String> carriers(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) {
        try {
            return EntityArgument.getEntity(context, "cible") instanceof AxionEntity assembly
                    ? assembly.energySpec().stores().stream().map(dev.axion.definition.EnergySpec.Store::carrier)
                            .filter(java.util.Objects::nonNull).distinct().toList()
                    : List.of();
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException unresolved) {
            return List.of();
        }
    }

    private static AxionEntity energyTarget(CommandSourceStack source, Entity target) {
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return null;
        }
        if (assembly.held() == null) {
            source.sendFailure(Component.literal("AXION : definition " + assembly.definitionId()
                    + " pas encore compilée"));
            return null;
        }
        return assembly;
    }

    private static int energy(CommandSourceStack source, Entity target) {
        AxionEntity assembly = energyTarget(source, target);
        if (assembly == null) {
            return 0;
        }
        List<String> lines = energyLines(assembly);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), false);
        return 1;
    }

    /** Remplit une réserve : commande d'administration, mutante, journalisée avec son auteur (R-810). */
    private static int energyRefuel(CommandSourceStack source, Entity target, double amount, String carrier) {
        AxionEntity assembly = energyTarget(source, target);
        if (assembly == null) {
            return 0;
        }
        dev.axion.definition.EnergySpec spec = assembly.energySpec();
        if (carrier == null && !(spec.fuelCapacity() > 0f)) {
            source.sendFailure(Component.literal("AXION : " + assembly.definitionId() + " n'a pas de réservoir"
                    + (spec.declared() ? " brûlé par un moteur : indiquer le type" : "")));
            return 0;
        }
        if (carrier == null && spec.stores().get(spec.fuelStore()).carrier() != null) {
            source.sendFailure(Component.literal("AXION : le réservoir de " + assembly.definitionId() + " n'accepte que "
                    + spec.stores().get(spec.fuelStore()).carrier() + " : indiquer le type"));
            return 0;
        }
        if (carrier != null && spec.stores().stream().noneMatch(store -> store.accepts(carrier))) {
            source.sendFailure(Component.literal("AXION : aucune réserve de " + assembly.definitionId() + " n'accepte "
                    + carrier));
            return 0;
        }
        double entered = carrier == null ? assembly.refuel(amount) : assembly.fillAny(null, carrier, amount);
        LOGGER.info("AXION : /axion energy refuel {} {} sur {} ({}) demandé par {} : {} entrés", amount,
                carrier == null ? "" : carrier, target.getUUID(), assembly.definitionId(), source.getTextName(), entered);
        List<String> lines = energyLines(assembly);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), true);
        return 1;
    }

    /** Pose la charge de la batterie : commande d'administration, journalisée avec son auteur (R-810). */
    private static int energyBattery(CommandSourceStack source, Entity target, double charge) {
        AxionEntity assembly = energyTarget(source, target);
        if (assembly == null) {
            return 0;
        }
        if (!(assembly.energySpec().batteryCapacity() > 0f)) {
            source.sendFailure(Component.literal("AXION : " + assembly.definitionId() + " n'a pas de batterie"));
            return 0;
        }
        assembly.setBattery(charge);
        LOGGER.info("AXION : /axion energy battery {} sur {} ({}) demandé par {}", charge, target.getUUID(),
                assembly.definitionId(), source.getTextName());
        List<String> lines = energyLines(assembly);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), true);
        return 1;
    }

    /** {@return les roues de la cible, pour la complétion ; aucune si elle n'est pas un véhicule compilé} */
    private static List<String> wheelNames(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) {
        try {
            return EntityArgument.getEntity(context, "cible") instanceof AxionEntity assembly ? assembly.wheelNodes()
                    : List.of();
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException absente) {
            return List.of();
        }
    }

    /** L'usure des pneus d'un véhicule, une ligne par roue (ADR-176 D4). */
    private static List<String> wearLines(AxionEntity assembly) {
        List<String> lines = new java.util.ArrayList<>();
        lines.add("AXION : pneus de " + assembly.definitionId());
        List<String> wheels = assembly.wheelNodes();
        if (wheels.isEmpty()) {
            lines.add("  aucune roue : la definition n'est pas un véhicule");
            return lines;
        }
        for (int rank = 0; rank < wheels.size(); rank++) {
            // ADR-181 D4 : ce que chaque roue touche, tel que le natif l'a rapporté.
            String surface = assembly.wheelSurface(rank);
            String sol = !assembly.wheelGrounded(rank) ? "en l'air"
                    : surface == null ? "sur un sol sans matériau" : "sur " + surface;
            // CAP-100 : où en est une roue escamotable, ce qu'on lui demande, et pourquoi elle attend.
            float order = assembly.wheelRetractionOrder(rank);
            float position = assembly.wheelRetraction(rank);
            String train = Float.isNaN(order) ? "" : String.format(java.util.Locale.ROOT,
                    ", rangée à %.0f %% (demandé : %.0f %%)", 100.0 * position, 100.0 * order);
            lines.add(String.format(java.util.Locale.ROOT, "  %s : %.1f %% d'usure, %s%s", wheels.get(rank),
                    100.0 * assembly.wheelWear(rank), sol, train));
        }
        lines.add(String.format(java.util.Locale.ROOT, "  route : mouillée à %.0f %%", 100.0 * assembly.wetness()));
        return lines;
    }

    /**
     * Les chenilles d'un véhicule, une ligne chacune (ADR-217 D6, A306) : la vitesse de la bande, son chemin, ce que le sol
     * porte (la charge et la part des échantillons qui touchent), ses glissements, et la compression de chaque galet — de
     * quoi lire une chenille comme {@code /axion wear} lit une roue.
     */
    static List<String> tracksLines(AxionEntity assembly) {
        List<String> lines = new java.util.ArrayList<>();
        lines.add("AXION : chenilles de " + assembly.definitionId());
        List<String> names = assembly.trackNames();
        if (names.isEmpty()) {
            lines.add("  aucune chenille : la definition n'en déclare pas");
            return lines;
        }
        List<dev.axion.physics.TrackReport> reports = assembly.trackReports();
        for (int rank = 0; rank < names.size(); rank++) {
            if (rank >= reports.size()) {
                lines.add("  " + names.get(rank) + " : pas encore rapportée par le natif");
                continue;
            }
            dev.axion.physics.TrackReport report = reports.get(rank);
            StringBuilder wheels = new StringBuilder();
            for (int wheel = 0; wheel < dev.axion.physics.TrackReport.MAX_ROAD_WHEELS; wheel++) {
                float compression = report.compression(wheel);
                if (compression != 0f || wheel < 3) {
                    wheels.append(String.format(java.util.Locale.ROOT, "%s%.2f", wheels.length() == 0 ? "" : " ", compression));
                }
            }
            lines.add(String.format(java.util.Locale.ROOT,
                    "  %s : bande %.2f m/s, chemin %.2f m, %s (%.0f %% des échantillons), charge %.0f N, glissement %.3f"
                            + " en long et %.3f de côté, galets %s",
                    names.get(rank), report.speed(), report.travel(),
                    (report.flags() & dev.axion.physics.TrackReport.ON_GROUND) != 0 ? "au sol" : "en l'air",
                    100.0 * report.grounded(), report.load(), report.slipLong(), report.slipLat(), wheels));
        }
        return lines;
    }

    private static int tracks(CommandSourceStack source, Entity target) {
        AxionEntity assembly = energyTarget(source, target);
        if (assembly == null) {
            return 0;
        }
        List<String> lines = tracksLines(assembly);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), false);
        return assembly.trackNames().size();
    }

    private static int wear(CommandSourceStack source, Entity target) {
        AxionEntity assembly = energyTarget(source, target);
        if (assembly == null) {
            return 0;
        }
        List<String> lines = wearLines(assembly);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), false);
        return assembly.wheelNodes().size();
    }

    /**
     * Ce que l'instance tient comme échelle (ADR-189) : son facteur, ce qu'elle a demandé, et l'échelle de sa definition.
     */
    private static int scaleShow(CommandSourceStack source, Entity target) {
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        double own = AxionEntities.definitions().get(assembly.definitionId())
                .map(dev.axion.definition.Definition::scale).orElse(1.0);
        double wanted = assembly.scale();
        String pending = wanted == assembly.heldScale() ? "" : " (demandé : " + wanted + ", la reliure suit)";
        // ADR-201 D3 : qui a demandé le facteur, s'il a été changé.
        String cause = assembly.scaleCause() == null ? "" : ", demandé par " + assembly.scaleCause();
        source.sendSuccess(() -> Component.literal("AXION : " + assembly.definitionId() + " : facteur d'instance "
                + assembly.heldScale() + pending + cause + ", échelle de la definition " + own + ", échelle effective "
                + Math.round(own * assembly.heldScale() * 10000.0) / 10000.0 + ", lit " + assembly.compiledId()), false);
        return 1;
    }

    /**
     * Change l'échelle d'une assembly (ADR-189 D3, D5) : l'instance est reliée à la variante de sa definition au tick suivant.
     */
    private static int scale(CommandSourceStack source, Entity target, double factor) {
        AuthoritativeThread.require();
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        try {
            assembly.setScale(factor, dev.axion.entity.Causes.ADMIN);
        } catch (IllegalArgumentException | IllegalStateException refused) {
            source.sendFailure(Component.literal("AXION : " + refused.getMessage()));
            return 0;
        }
        LOGGER.info("AXION : /axion scale {} ({}) à {} demandé par {}", target.getUUID(), assembly.definitionId(),
                assembly.scale(), source.getTextName());
        source.sendSuccess(() -> Component.literal("AXION : " + assembly.definitionId() + " à l'échelle " + assembly.scale()
                + " (reliée à sa variante au tick suivant)"), true);
        return 1;
    }

    /** Ce que l'instance règle de son dessin, ce que sa definition écrit et ce qui vaut (ADR-194 D6). */
    private static int viewShow(CommandSourceStack source, Entity target) {
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        DefinitionRender written = AxionEntities.definitions().get(assembly.definitionId())
                .map(definition -> DefinitionRender.of(definition.root())).orElse(DefinitionRender.NONE);
        source.sendSuccess(() -> Component.literal("AXION : " + assembly.definitionId() + " : "
                + assembly.view().describe(written)), false);
        return 1;
    }

    /**
     * Règle la distance de dessin ou le biais de LOD d'une assembly (ADR-194 D6). Commande d'administration, mutante,
     * journalisée avec son auteur (R-810).
     */
    private static int view(CommandSourceStack source, Entity target, UnaryOperator<InstanceView> change) {
        AuthoritativeThread.require();
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        assembly.setView(change.apply(assembly.view()));
        LOGGER.info("AXION : /axion view {} ({}) à {} demandé par {}", target.getUUID(), assembly.definitionId(),
                assembly.view(), source.getTextName());
        return viewShow(source, target);
    }

    /**
     * Téléporte une assembly et son ensemble (ADR-183 D2), arrêtés ; avec un lacet de Minecraft, droite et tournée vers
     * lui, sinon dans son orientation. Dans son monde seulement. Commande d'administration, mutante, journalisée avec son
     * auteur (R-810).
     */
    private static int teleport(CommandSourceStack source, Entity target, net.minecraft.world.phys.Vec3 position,
            float yaw) {
        AuthoritativeThread.require();
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        if (assembly.level() != source.getLevel()) {
            source.sendFailure(Component.literal("AXION : une assembly se téléporte dans son monde seulement"));
            return 0;
        }
        // Les bornes de /tp de Minecraft : au-delà, ni chunk ni physique.
        if (!net.minecraft.world.level.Level.isInSpawnableBounds(net.minecraft.core.BlockPos.containing(position))) {
            source.sendFailure(Component.literal("AXION : position hors du monde"));
            return 0;
        }
        org.joml.Quaternionf rotation = Float.isNaN(yaw) ? assembly.orientation() : AxionEntity.upright(yaw);
        assembly.teleportAssembly(position, rotation, true);
        String where = String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", position.x, position.y, position.z);
        LOGGER.info("AXION : /axion tp {} ({}) vers {} demandé par {}", target.getUUID(), assembly.definitionId(), where,
                source.getTextName());
        source.sendSuccess(() -> Component.literal("AXION : " + assembly.definitionId() + " téléportée en " + where),
                true);
        return 1;
    }

    /**
     * Fige une assembly par la cause {@code axion:admin}, ou retire cette cause (ADR-183 D3, question K) : l'assembly que
     * le gel d'un mod tient encore reste figée, et la réponse le dit. Commande d'administration, mutante, journalisée
     * avec son auteur (R-810).
     */
    private static int freeze(CommandSourceStack source, Entity target, boolean frozen) {
        AuthoritativeThread.require();
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        if (frozen) {
            assembly.addFreezeCause(dev.axion.entity.FreezeCauses.ADMIN);
        } else {
            assembly.removeFreezeCause(dev.axion.entity.FreezeCauses.ADMIN);
        }
        java.util.List<String> causes = assembly.freezeCauses();
        LOGGER.info("AXION : /axion freeze {} {} ({}) demandé par {}", frozen ? "on" : "off", target.getUUID(),
                assembly.definitionId(), source.getTextName());
        String reply = causes.isEmpty() ? assembly.definitionId() + " rendue au moteur"
                : assembly.definitionId() + (frozen ? " figée" : " : gel de l'administrateur retiré, toujours figée")
                        + " par : " + String.join(", ", causes);
        source.sendSuccess(() -> Component.literal("AXION : " + reply), true);
        return 1;
    }

    /**
     * Retire une cause de gel nommée (ADR-183, question K ; CAP-39) : celle d'un mod absent n'a pas d'autre moyen de
     * partir. Commande d'administration, mutante, journalisée avec son auteur (R-810).
     */
    private static int unfreeze(CommandSourceStack source, Entity target, String cause) {
        AuthoritativeThread.require();
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        if (!assembly.removeFreezeCause(cause)) {
            source.sendFailure(Component.literal("AXION : " + assembly.definitionId() + " n'est pas tenue par « " + cause
                    + " » ; causes : " + (assembly.freezeCauses().isEmpty() ? "aucune"
                            : String.join(", ", assembly.freezeCauses()))));
            return 0;
        }
        LOGGER.info("AXION : /axion freeze off {} {} ({}) demandé par {}", cause, target.getUUID(),
                assembly.definitionId(), source.getTextName());
        java.util.List<String> causes = assembly.freezeCauses();
        String reply = causes.isEmpty() ? assembly.definitionId() + " rendue au moteur"
                : assembly.definitionId() + " : cause retirée, toujours figée par : " + String.join(", ", causes);
        source.sendSuccess(() -> Component.literal("AXION : " + reply), true);
        return 1;
    }

    /** Dit qui tient le gel d'une assembly (ADR-183, question K). Lecture seule. */
    /** Lignes de {@code /axion freeze list} au plus : au-delà, le chat ne se relit plus. */
    private static final int MAX_FROZEN_LINES = 50;

    /**
     * Dit chaque assembly figée des mondes chargés (ADR-183, axe Diagnostic) : sa definition, son UUID, sa position, sa
     * dimension et les causes qui la tiennent. Lecture seule.
     */
    private static int frozenList(CommandSourceStack source) {
        AuthoritativeThread.require();
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (net.minecraft.server.level.ServerLevel level : source.getServer().getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof AxionEntity assembly && !assembly.freezeCauses().isEmpty()) {
                    lines.add(String.format(java.util.Locale.ROOT, "  %s %s à (%.1f, %.1f, %.1f) dans %s : %s",
                            assembly.definitionId(), assembly.getUUID(), assembly.getX(), assembly.getY(),
                            assembly.getZ(), level.dimension().location(), String.join(", ",
                                    assembly.freezeCauses())));
                }
            }
        }
        int count = lines.size();
        source.sendSuccess(() -> Component.literal("AXION : " + count + " assembly(s) figée(s) dans les mondes chargés"),
                false);
        for (String line : lines.subList(0, Math.min(MAX_FROZEN_LINES, count))) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        if (count > MAX_FROZEN_LINES) {
            source.sendSuccess(() -> Component.literal("  … et " + (count - MAX_FROZEN_LINES) + " autre(s)"), false);
        }
        return count;
    }

    private static int freezeCauses(CommandSourceStack source, Entity target) {
        AuthoritativeThread.require();
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        java.util.List<String> causes = assembly.freezeCauses();
        source.sendSuccess(() -> Component.literal("AXION : " + assembly.definitionId()
                + (causes.isEmpty() ? " n'est pas figée" : " figée par : " + String.join(", ", causes))), false);
        return causes.size();
    }

    /**
     * Nomme une assembly (ADR-183 D5) : le nom personnalisé de Minecraft, affiché au-dessus d'elle et sauvegardé avec
     * elle. Commande d'administration, mutante, journalisée avec son auteur (R-810).
     */
    private static int rename(CommandSourceStack source, Entity target, String name) {
        AuthoritativeThread.require();
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        assembly.setCustomName(Component.literal(name));
        assembly.setCustomNameVisible(true);
        LOGGER.info("AXION : /axion rename « {} » sur {} ({}) demandé par {}", name, target.getUUID(),
                assembly.definitionId(), source.getTextName());
        source.sendSuccess(() -> Component.literal("AXION : " + assembly.definitionId() + " nommée « " + name + " »"),
                true);
        return 1;
    }

    /** Les entités que les assemblies portent au serveur (ADR-178) : lecture seule. */
    private static int carried(CommandSourceStack source) {
        AuthoritativeThread.require();
        List<String> lines = new ArrayList<>();
        for (var entry : CarrySupports.serverEntries()) {
            CarrySupports.Support support = entry.getValue();
            lines.add(entry.getKey().getName().getString() + " : sur l'assembly " + support.assembly().getUUID()
                    + ", corps " + support.body() + (support.lag() >= 0 ? ", retard " + support.lag() + " tick(s)" : "")
                    + surface(support));
        }
        String report = (lines.isEmpty() ? "AXION : aucune entité portée" : "AXION : " + lines.size()
                + " entité(s) portée(s)\n" + String.join("\n", lines))
                + "\nplaces envoyées par des joueurs et non confirmées, depuis le lancement : "
                + ServerCarry.refusedPlaces();
        source.sendSuccess(() -> Component.literal(report), false);
        return lines.size();
    }

    /**
     * {@return ce que la surface mobile sous une entité portée a fait d'elle au dernier tick (ADR-216 D7) : rien sans surface
     * sous elle ; sinon son nom, et sa vitesse ou ce qui ne l'entraîne pas}
     */
    private static String surface(CarrySupports.Support support) {
        dev.axion.physics.SurfaceCarry.Drive drive = support.drive();
        if (drive.surface() < 0) {
            return "";
        }
        List<dev.axion.definition.MovingSurfaces.Surface> surfaces = support.assembly().declaredSurfaces();
        String name = drive.surface() < surfaces.size() ? surfaces.get(drive.surface()).name() : "#" + drive.surface();
        if (!drive.driven()) {
            return ", surface « " + name + " » : non entraînée, " + drive.reason().said();
        }
        double[] driven = support.driven();
        return String.format(java.util.Locale.ROOT, ", surface « %s » : entraînée, %.2f bloc/s parcourus", name,
                Math.sqrt(driven[0] * driven[0] + driven[1] * driven[1] + driven[2] * driven[2]));
    }

    /** Change un pneu, ou tous : commande d'administration, mutante, journalisée avec son auteur (R-810). */
    private static int wearSet(CommandSourceStack source, Entity target, String wheel, double wear) {
        AxionEntity assembly = energyTarget(source, target);
        if (assembly == null) {
            return 0;
        }
        try {
            assembly.setWearByName(wheel, wear);
        } catch (IllegalArgumentException refus) {
            source.sendFailure(Component.literal("AXION : refusé — " + refus.getMessage()));
            return 0;
        }
        LOGGER.info("AXION : /axion wear set {} {} sur {} ({}) demandé par {}", wheel == null ? "(toutes)" : wheel, wear,
                target.getUUID(), assembly.definitionId(), source.getTextName());
        List<String> lines = wearLines(assembly);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), true);
        return 1;
    }

    private static int variables(CommandSourceStack source, Entity target) {
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        dev.axion.entity.AssemblyVariables held = assembly.variables();
        if (held == null) {
            source.sendFailure(Component.literal("AXION : definition " + assembly.definitionId()
                    + " pas encore compilée"));
            return 0;
        }
        List<String> lines = variableLines(assembly.definitionId(), held);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), false);
        return held.size();
    }

    /** Les opérations d'un modificateur, telles qu'une commande les écrit. */
    private static final List<String> OPERATIONS = java.util.Arrays.stream(
            dev.axion.api.assembly.Modifier.Operation.values()).map(dev.axion.api.assembly.Modifier.Operation::key)
            .toList();

    /** {@return les paramètres de la cible, pour la complétion ; aucun si elle n'en est pas une assembly compilée} */
    private static List<String> parameterNames(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) {
        try {
            if (EntityArgument.getEntity(context, "cible") instanceof AxionEntity assembly
                    && assembly.parameters() != null) {
                return assembly.parameters().tuning().names();
            }
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException introuvable) {
            // La cible n'est pas encore résolue : rien à proposer.
        }
        return List.of();
    }

    /** {@return les paramètres d'une cible, ou {@code null} après avoir dit pourquoi il n'y en a pas} */
    private static dev.axion.entity.AssemblyParameters parametersOf(CommandSourceStack source, Entity target) {
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return null;
        }
        dev.axion.entity.AssemblyParameters table = assembly.parameters();
        if (table == null) {
            source.sendFailure(Component.literal("AXION : definition " + assembly.definitionId()
                    + " pas encore compilée"));
        }
        return table;
    }

    /**
     * Montre les paramètres d'une assembly (C-71, ADR-167 D10) : valeur, base, et chaque modificateur avec son origine
     * et, s'il est inactif, sa raison. Lecture seule.
     */
    /**
     * Les sources qu'une assembly sait lire et leur valeur au serveur (ADR-204 D10) : la lecture même
     * d'{@code Assembly.source}. Commande de lecture.
     */
    private static int dimension(CommandSourceStack source, AxionRuntime runtime, String dimension) {
        List<String> lines = new java.util.ArrayList<>(dev.axion.diag.DimensionReport.lines(dimension,
                runtime.distanceScales().setting(dimension), runtime.distanceScales().layersOf(dimension),
                runtime.clusters(dimension)));
        // ADR-214 D1 : l'environnement, chaque champ avec sa source, et ce que dit chaque source.
        lines.addAll(dev.axion.diag.DimensionReport.environment(runtime.environments().setting(dimension),
                runtime.environments().layersOf(dimension), runtime.defaultGravity()));
        // ADR-211 D8 : le plafond de vitesse de la dimension, et ce qu'en dit chaque source.
        lines.addAll(dev.axion.diag.DimensionReport.speedCap(runtime.speedCaps().cap(dimension),
                runtime.speedCaps().layersOf(dimension)));
        // ADR-212 D8 : le terrain de la dimension, et ce qu'en dit chaque source.
        lines.addAll(dev.axion.diag.DimensionReport.terrain(runtime.terrains().terrain(dimension),
                runtime.terrains().layersOf(dimension)));
        return send(source, lines);
    }

    /** {@code /axion env} (ADR-214 D3) : l'environnement au point, puis chaque zone qui le couvre, avec son poids. */
    private static int environment(CommandSourceStack source, AxionRuntime runtime, net.minecraft.world.phys.Vec3 at) {
        String dimension = source.getLevel().dimension().location().toString();
        return send(source, dev.axion.diag.DimensionReport.environmentAt(dimension, runtime.environmentOf(dimension),
                at.x, at.y, at.z, source.getServer().getTickCount()));
    }

    private static int info(CommandSourceStack source, AxionRuntime runtime, Entity target) {
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        String dimension = assembly.level().dimension().location().toString();
        List<String> lines = new java.util.ArrayList<>(dev.axion.diag.DimensionReport.info(assembly.definitionId(),
                dimension, assembly.distanceScale(), runtime.distanceScales().setting(dimension),
                runtime.clusters(dimension).clusterOf(AssemblyRuntime.handleIndexOf(assembly),
                        AssemblyRuntime.GENERATION)));
        // A181 : son échelle des distances propre, et ce que chaque cause pose.
        lines.addAll(dev.axion.diag.DimensionReport.ownScale(assembly.distanceScaleCauses(),
                assembly.ownDistanceScale()));
        // ADR-211 D8 : sa vitesse maximale effective, sa source et ses causes.
        lines.addAll(dev.axion.diag.DimensionReport.speed(assembly.speedLimit(runtime.vehicleSpeeds(),
                runtime.speedCaps().cap(dimension).metresPerSecond()), assembly.speedCategory()));
        // ADR-212 D8 : le chargement de sa trajectoire, horizon, colonnes et palier.
        TrajectoryRuntime trajectory = TrajectoryRuntime.current();
        if (trajectory != null) {
            lines.addAll(dev.axion.diag.DimensionReport.trajectory(trajectory.report(assembly.getUUID()),
                    trajectory.applied(), runtime.degradationLevel()));
        }
        return send(source, lines);
    }

    private static int sources(CommandSourceStack source, Entity target, String prefix) {
        if (!(target instanceof AxionEntity assembly) || assembly.readDefinition() == null) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly à definition chargée"));
            return 0;
        }
        List<String> names = dev.axion.render.ProceduralTracks.available(assembly.readDefinition().root());
        java.util.function.ToDoubleFunction<String> read = assembly.sources();
        List<String> lines = dev.axion.diag.SourcesReport.lines(assembly.definitionId(), names, prefix, read);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), false);
        return lines.size() - 1;
    }

    private static int params(CommandSourceStack source, Entity target, String only) {
        dev.axion.entity.AssemblyParameters table = parametersOf(source, target);
        if (table == null) {
            return 0;
        }
        if (only != null && table.tuning().indexOf(only) < 0
                && table.applied().stream().noneMatch(entry -> entry.modifier().parameter().equals(only))) {
            source.sendFailure(Component.literal("AXION : paramètre « " + only + " » inconnu de cette assembly ; elle a : "
                    + String.join(", ", table.tuning().names())));
            return 0;
        }
        AxionEntity assembly = (AxionEntity) target;
        List<String> lines = dev.axion.diag.ParametersReport.lines(assembly.definitionId(), table, only,
                assembly.controllers(), AxionEntities.controllerCosts(),
                dev.axion.definition.VehicleExtensions.current());
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), false);
        return table.tuning().size();
    }

    /**
     * Pose un modificateur sur une assembly (ADR-167 D10, CAP-34) : commande d'administration, mutante, journalisée
     * avec son auteur et ses paramètres (R-810). Un modificateur hors bornes est refusé et nommé.
     */
    private static int paramsSet(CommandSourceStack source, Entity target, ResourceLocation cause, String parameter,
            String operation, double amount) {
        dev.axion.entity.AssemblyParameters table = parametersOf(source, target);
        if (table == null) {
            return 0;
        }
        dev.axion.api.assembly.Modifier.Operation op;
        try {
            op = dev.axion.api.assembly.Modifier.Operation.valueOf(operation.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException inconnue) {
            source.sendFailure(Component.literal("AXION : opération « " + operation + " » inconnue ; admises : "
                    + String.join(", ", OPERATIONS)));
            return 0;
        }
        try {
            table.modify(new dev.axion.api.assembly.Modifier(cause.toString(), parameter, op, amount),
                    dev.axion.entity.AssemblyParameters.COMMAND);
        } catch (IllegalArgumentException refus) {
            source.sendFailure(Component.literal("AXION : refusé — " + refus.getMessage()));
            return 0;
        }
        LOGGER.info("AXION : /axion params set {} {} {} {} sur {} ({}) demandé par {}", cause, parameter,
                op.key(), amount, target.getUUID(), ((AxionEntity) target).definitionId(), source.getTextName());
        List<String> lines = dev.axion.diag.ParametersReport.lines(((AxionEntity) target).definitionId(), table,
                parameter);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), true);
        return 1;
    }

    /**
     * Retire les modificateurs d'une cause, sur un paramètre ou sur tous (ADR-167 D10) : réussit toujours, journalisé
     * avec son auteur (R-810).
     */
    private static int paramsRemove(CommandSourceStack source, Entity target, ResourceLocation cause,
            String parameter) {
        dev.axion.entity.AssemblyParameters table = parametersOf(source, target);
        if (table == null) {
            return 0;
        }
        boolean removed = parameter == null ? table.remove(cause.toString()) : table.remove(cause.toString(), parameter);
        if (!removed) {
            source.sendFailure(Component.literal("AXION : « " + cause + " » ne porte aucun modificateur"
                    + (parameter == null ? "" : " sur « " + parameter + " »")));
            return 0;
        }
        LOGGER.info("AXION : /axion params remove {} {} sur {} ({}) demandé par {}", cause,
                parameter == null ? "(tous)" : parameter, target.getUUID(), ((AxionEntity) target).definitionId(),
                source.getTextName());
        List<String> lines = dev.axion.diag.ParametersReport.lines(((AxionEntity) target).definitionId(), table,
                parameter);
        source.sendSuccess(() -> Component.literal(String.join("\n", lines)), true);
        return 1;
    }

    /** {@return les lignes de {@code /axion variables} : un en-tête, puis une ligne par variable} */
    static List<String> variableLines(String definition, dev.axion.entity.AssemblyVariables held) {
        List<String> lines = new java.util.ArrayList<>();
        lines.add("AXION : " + definition + " — " + held.size() + " variable(s)");
        for (int i = 0; i < held.size(); i++) {
            dev.axion.definition.Variables.Variable variable = held.declared().get(i);
            String bounds = variable.type() == dev.axion.definition.Variables.Type.BOOL
                    || (Double.isInfinite(variable.min()) && Double.isInfinite(variable.max()))
                    ? ""
                    : " dans [" + number(variable.min()) + ", " + number(variable.max()) + "]";
            // ADR-174 D2 : une variable par siège dit la valeur de chacun.
            String shown = number(held.get(i));
            if (variable.perSeat()) {
                List<String> seats = new ArrayList<>();
                double[] values = held.seatValues(i);
                for (int seat = 0; seat < values.length; seat++) {
                    seats.add(held.seats().get(seat) + " " + number(values[seat]));
                }
                shown = "{" + String.join(", ", seats) + "} par siège";
            }
            lines.add("  " + variable.name() + " = " + shown + " (" + variable.type().key() + bounds
                    + ") — posée par " + held.writer(i) + " ; persist " + variable.persist()
                    + ", replicate " + variable.replicate().name().toLowerCase(java.util.Locale.ROOT)
                    + ", write " + variable.write().name().toLowerCase(java.util.Locale.ROOT));
        }
        return lines;
    }

    private static String number(double value) {
        if (Double.isInfinite(value)) {
            return value > 0 ? "+∞" : "-∞";
        }
        return value == Math.rint(value) && Math.abs(value) < 1e15
                ? Long.toString((long) value)
                : Double.toString(value);
    }

    /** Affiche la valeur effective d'une option de configuration (C-71). */
    private static int configGet(CommandSourceStack source, AxionRuntime runtime, String key) {
        var outcome = runtime.outcome();
        if (outcome == null) {
            source.sendFailure(Component.literal("AXION : configuration non chargée"));
            return 0;
        }

        Object value = outcome.config().values().get(key);
        if (value == null) {
            // Dire que l'option est inconnue, et non rendre une valeur vide :
            // les deux se ressemblent, et seule la première se corrige.
            source.sendFailure(Component.literal("AXION : option inconnue — " + key));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(key + " = " + value), false);
        return 1;
    }

    /** Affiche le résumé des métriques natives (R-502). */
    private static int metrics(CommandSourceStack source, AxionRuntime runtime) {
        String json = runtime.metricsJson();
        if (json == null) {
            source.sendFailure(Component.literal(
                    "AXION : runtime natif inactif, aucune métrique à lire"));
            return 0;
        }
        return send(source, MetricsReport.summary(json));
    }

    /**
     * Écrit l'archive de diagnostic du serveur dans {@code <gameDir>/axion/diag/} (R-442) : rien n'est envoyé, et les
     * noms des joueurs connectés sont masqués.
     */
    private static int dump(CommandSourceStack source, AxionRuntime runtime) {
        Path gameDir = runtime.gameDir();
        if (gameDir == null) {
            source.sendFailure(Component.literal("AXION : répertoire de jeu inconnu"));
            return 0;
        }
        Path target;
        try {
            target = DiagDump.write(gameDir, "diag-",
                    DiagReport.sections(runtime, DiagInstall.versions(), DiagInstall.mods(),
                            ErrorHistory.GLOBAL.recent()),
                    LocalDateTime.now(),
                    new DiagDump.Redaction(List.of(source.getServer().getPlayerList().getPlayerNamesArray()),
                            System.getProperty("user.home", "")));
        } catch (IOException failure) {
            source.sendFailure(Component.literal("AXION : archive de diagnostic impossible — " + failure.getMessage()));
            return 0;
        }
        LOGGER.info("AXION : /axion diag dump demandé par {} — {}", source.getTextName(), target);
        source.sendSuccess(() -> Component.literal("AXION : diagnostic écrit dans " + target), true);
        return 1;
    }

    /**
     * Écrit l'export complet dans un fichier et en donne le chemin (R-502), par
     * {@link MetricsExport}, le chemin que partage l'export du client.
     */
    private static int export(CommandSourceStack source, AxionRuntime runtime) {
        String json = runtime.metricsJson();
        if (json == null) {
            source.sendFailure(Component.literal(
                    "AXION : runtime natif inactif, aucune métrique à exporter"));
            return 0;
        }

        Path gameDir = runtime.gameDir();
        if (gameDir == null) {
            source.sendFailure(Component.literal("AXION : répertoire de jeu inconnu"));
            return 0;
        }

        Path target;
        try {
            target = MetricsExport.write(
                    json, gameDir, MetricsExport.SERVER_PREFIX, LocalDateTime.now());
        } catch (IOException failure) {
            // Un export qui n'aboutit pas se dit : le taire laisserait croire
            // qu'un fichier existe quelque part.
            source.sendFailure(Component.literal(
                    "AXION : export impossible — " + failure.getMessage()));
            return 0;
        }

        source.sendSuccess(
                () -> Component.literal("AXION : métriques exportées dans " + target), true);
        return 1;
    }

    /**
     * Ouvre une trace de la simulation (C-71, {@code /axion debug trace on}) : chaque corps et
     * chaque événement, à chaque tick, dans un CSV horodaté sous {@code <gameDir>/axion/traces/}.
     * La commande est journalisée avec son auteur (R-810).
     */
    private static int traceOn(CommandSourceStack source, AxionRuntime runtime) {
        Path gameDir = runtime.gameDir();
        if (gameDir == null) {
            source.sendFailure(Component.literal("AXION : répertoire de jeu inconnu"));
            return 0;
        }
        String stamp = LocalDateTime.now().format(FILE_STAMP);
        Path target = gameDir.resolve("axion").resolve("traces").resolve("trace-" + stamp + ".csv");
        try {
            runtime.startTrace(target);
        } catch (IOException failure) {
            source.sendFailure(Component.literal(
                    "AXION : trace impossible — " + failure.getMessage()));
            return 0;
        }
        LOGGER.info("AXION : /axion debug trace on demandé par {} — {}", source.getTextName(), target);
        source.sendSuccess(() -> Component.literal("AXION : trace de la simulation dans " + target
                + " — /axion debug trace off pour l'arrêter"), true);
        return 1;
    }

    /** Ferme la trace de la simulation en cours (C-71, {@code /axion debug trace off}). */
    private static int traceOff(CommandSourceStack source, AxionRuntime runtime) {
        long lines = runtime.stopTrace();
        if (lines < 0) {
            source.sendFailure(Component.literal("AXION : aucune trace en cours"));
            return 0;
        }
        LOGGER.info("AXION : /axion debug trace off demandé par {}", source.getTextName());
        source.sendSuccess(
                () -> Component.literal("AXION : trace arrêtée, " + lines + " ligne(s) écrites"), true);
        return 1;
    }

    /** {@return les definitions chargées puis refusées, pour la suggestion de {@code /axion defs info}} */
    private static List<String> definitionsEtRefus(AxionRuntime runtime) {
        List<String> ids = new ArrayList<>(runtime.definitions().ids());
        ids.addAll(runtime.definitions().refusedIds());
        return ids;
    }

    /** {@return la branche d'un registre : tout, ou l'entrée de l'identifiant donné (ADR-193 D1)} */
    private static LiteralArgumentBuilder<CommandSourceStack> registry(String name, Supplier<List<String>> ids,
            Function<Optional<String>, List<String>> report) {
        return Commands.literal(name)
                .executes(context -> send(context.getSource(), report.apply(Optional.empty())))
                .then(Commands.argument("id", ResourceLocationArgument.id())
                        .suggests((context, builder) -> SharedSuggestionProvider.suggest(ids.get(), builder))
                        .executes(context -> send(context.getSource(), report.apply(
                                Optional.of(ResourceLocationArgument.getId(context, "id").toString())))));
    }

    /** Un registre d'extensions de mods (ADR-190, axe Diagnostic) : chaque entrée avec le mod qui l'a posée. */
    private static LiteralArgumentBuilder<CommandSourceStack> registered(String name, String title,
            Supplier<List<RegistriesReport.Registered>> entries) {
        return registry(name, () -> ids(entries.get().stream().map(RegistriesReport.Registered::id).toList()),
                asked -> RegistriesReport.registered(title, entries.get(), asked));
    }

    private static <T> List<RegistriesReport.Registered> owned(Collection<T> entries, Function<T, String> id,
            Function<T, String> owner) {
        return entries.stream().map(entry -> new RegistriesReport.Registered(id.apply(entry), owner.apply(entry)))
                .toList();
    }

    /** {@return l'assembly compilée d'une cible, ou {@code null} après avoir dit pourquoi elle ne l'est pas} */
    private static AxionEntity compiled(CommandSourceStack source, Entity target) {
        if (!(target instanceof AxionEntity assembly)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return null;
        }
        if (assembly.variables() == null) {
            source.sendFailure(Component.literal("AXION : definition " + assembly.definitionId()
                    + " pas encore compilée"));
            return null;
        }
        return assembly;
    }

    private static int nodes(CommandSourceStack source, Entity target) {
        AxionEntity assembly = compiled(source, target);
        if (assembly == null) {
            return 0;
        }
        java.util.Map<String, Integer> named = assembly.namedNodes();
        return send(source, dev.axion.diag.AssemblyStateReport.nodes(assembly.definitionId(),
                ForgeAxionApi.view(assembly).nodes(), node -> assembly.nodeAuthor(named.get(node))));
    }

    /**
     * Retire une cause qui cache un node (CAP-39) : la sortie d'une cause qu'aucun mod présent ne retirera. Commande
     * d'administration, mutante, journalisée avec son auteur (R-810). Les autres causes tiennent.
     */
    private static int showNode(CommandSourceStack source, Entity target, String node, String cause) {
        AxionEntity assembly = compiled(source, target);
        if (assembly == null) {
            return 0;
        }
        dev.axion.api.assembly.Nodes nodes = ForgeAxionApi.view(assembly).nodes();
        if (!nodes.names().contains(node)) {
            source.sendFailure(Component.literal(
                    "AXION : " + assembly.definitionId() + " n'a pas de node « " + node + " »"));
            return 0;
        }
        List<String> before = nodes.hiddenBy(node);
        if (!before.contains(cause)) {
            source.sendFailure(Component.literal("AXION : " + node + " n'est pas caché par " + cause + " ; causes : "
                    + (before.isEmpty() ? "aucune" : String.join(", ", before))));
            return 0;
        }
        nodes.show(node, cause);
        List<String> rest = nodes.hiddenBy(node);
        LOGGER.info("AXION : /axion nodes {} show {} {} ({}) demandé par {}", target.getUUID(), node, cause,
                assembly.definitionId(), source.getTextName());
        String reply = rest.isEmpty() ? node + " montré, " + cause + " retirée"
                : cause + " retirée ; " + node + " reste caché par : " + String.join(", ", rest);
        source.sendSuccess(() -> Component.literal("AXION : " + reply), true);
        return 1;
    }

    /** La portée de {@code /axion raycast} sans points, en blocs. */
    private static final double RAYCAST_REACH = 64.0;

    /**
     * Ce que touche un rayon des assemblies, et ce que les rayons des mods ont pris du budget (ADR-193). Sans points :
     * depuis les yeux de l'appelant, droit devant ; ce qu'il conduit et ce qui y est attaché sont traversés. Lecture
     * seule, hors budget.
     */
    private static int raycast(CommandSourceStack source, Vec3 from, Vec3 to) {
        AuthoritativeThread.require();
        Entity caller = source.getEntity();
        if (from == null) {
            from = caller != null ? caller.getEyePosition() : source.getPosition();
            Vec3 look = caller != null ? caller.getLookAngle() : Vec3.directionFromRotation(source.getRotation());
            to = from.add(look.scale(RAYCAST_REACH));
        }
        dev.axion.api.assembly.Assembly ridden = caller != null && caller.getRootVehicle() instanceof AxionEntity seat
                ? ForgeAxionApi.view(seat) : null;
        java.util.Optional<dev.axion.diag.RayReport.Hit> hit = AssemblyRays.probe(source.getLevel(), from, to, ridden)
                .map(found -> new dev.axion.diag.RayReport.Hit(
                        found.assembly().definition().id().toString(), found.assembly().id(),
                        found.distance(), found.point(), found.normal(), found.node(), found.part()));
        dev.axion.physics.QueryBudget server = AssemblyRays.budgetOf(false);
        return send(source, dev.axion.diag.RayReport.lines(from, to, hit,
                server.spent(AssemblyRays.budgetTick(source.getLevel())), AssemblyRays.limit(), server.usage(),
                AssemblyRays.budgetOf(true).usage()));
    }

    private static int data(CommandSourceStack source, Entity target) {
        AxionEntity assembly = compiled(source, target);
        if (assembly == null) {
            return 0;
        }
        return send(source, dev.axion.diag.AssemblyStateReport.data(assembly.definitionId(),
                ForgeAxionApi.view(assembly).customData(), ContentListeners.syncedNamespaces()::contains,
                AxionEntities.maxSyncedCustomBytes()));
    }

    private static int couplings(CommandSourceStack source, Entity target) {
        AxionEntity assembly = compiled(source, target);
        if (assembly == null) {
            return 0;
        }
        return send(source, dev.axion.diag.AssemblyStateReport.couplings(assembly.definitionId(),
                assembly.parameters() == null ? List.of() : assembly.parameters().couplingNames(),
                assembly.couplingStates()));
    }

    private static List<String> ids(Collection<String> ids) {
        return ids.stream().sorted().toList();
    }

    private static int send(CommandSourceStack source, List<String> lines) {
        for (String line : lines) {
            source.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    /** Horodatage du nom de fichier : trié par ordre alphabétique comme par date. */
    private static final DateTimeFormatter FILE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
}
