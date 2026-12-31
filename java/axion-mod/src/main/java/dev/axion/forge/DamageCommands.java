package dev.axion.forge;

import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.damage.DamageOutcome;
import dev.axion.api.damage.DamageRecord;
import dev.axion.api.damage.ImpactFlag;
import dev.axion.api.damage.ImpactSpec;
import dev.axion.api.damage.PartView;
import dev.axion.bridge.NativeBridge;
import dev.axion.lifecycle.AxionRuntime;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Les commandes du dommage et de la simulation (ADR-243 D10, D12) : {@code /axion sim} (pause, pas à pas, budget), {@code
 * /axion damage} (un impact, la santé des parts, le journal des gros dégâts), {@code /axion repair} et {@code /axion deform}.
 *
 * <p>Elles ne décident aucune règle de jeu : réparer ne coûte rien ici, un mod qui veut un prix appelle l'API (ou cette
 * commande) après avoir fait payer à sa façon. Qui peut les lancer se règle par {@link CommandGate}.
 */
final class DamageCommands {

    private DamageCommands() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * {@return la racine {@code /axion} qui porte ces branches} Brigadier la fond avec celle d'{@link AxionCommands}.
     *
     * @param runtime le cycle de vie
     */
    static LiteralArgumentBuilder<CommandSourceStack> root(AxionRuntime runtime) {
        // La même exigence que la racine d'AxionCommands : Brigadier garde celle de la première racine enregistrée.
        return Commands.literal("axion")
                .requires(source -> CommandGate.allowed(source, "axion"))
                .then(sim(runtime))
                .then(damage())
                .then(repair())
                .then(deform(runtime));
    }

    // /axion sim

    private static LiteralArgumentBuilder<CommandSourceStack> sim(AxionRuntime runtime) {
        return Commands.literal("sim")
                .requires(source -> CommandGate.allowed(source, "sim"))
                .then(Commands.literal("status").executes(context -> simStatus(context.getSource(), runtime)))
                .then(Commands.literal("pause").executes(context -> {
                    runtime.pauseSimulation();
                    return say(context.getSource(), "simulation en pause : le natif n'avance plus");
                }))
                .then(Commands.literal("resume").executes(context -> {
                    runtime.resumeSimulation();
                    return say(context.getSource(), "simulation reprise");
                }))
                .then(Commands.literal("step")
                        .executes(context -> step(context.getSource(), runtime, 1))
                        .then(Commands.argument("pas", IntegerArgumentType.integer(1, 10_000))
                                .executes(context -> step(context.getSource(), runtime,
                                        IntegerArgumentType.getInteger(context, "pas")))))
                .then(Commands.literal("budget")
                        .then(Commands.literal("reset").executes(context -> {
                            runtime.clearSimulationBudget();
                            return say(context.getSource(), "budget du tick rendu à la configuration : "
                                    + runtime.degradationBudgetNs() + " ns");
                        }))
                        .then(Commands.argument("ns", LongArgumentType.longArg(0))
                                .executes(context -> {
                                    long ns = LongArgumentType.getLong(context, "ns");
                                    runtime.overrideSimulationBudget(ns);
                                    return say(context.getSource(), "budget du tick jugé : " + ns
                                            + " ns (le natif garde celui de la configuration)");
                                })));
    }

    private static int step(CommandSourceStack source, AxionRuntime runtime, int count) {
        runtime.stepSimulation(count);
        return say(source, count + " pas natif(s) laissé(s) passer, puis pause");
    }

    private static int simStatus(CommandSourceStack source, AxionRuntime runtime) {
        return say(source, (runtime.simulationPaused() ? "en pause" : "en marche") + ", pas en attente "
                + runtime.simulationStepsPending() + ", budget jugé " + runtime.degradationBudgetNs() + " ns, palier "
                + runtime.degradationLevel());
    }

    // /axion damage

    private static LiteralArgumentBuilder<CommandSourceStack> damage() {
        return Commands.literal("damage")
                .requires(source -> CommandGate.allowed(source, "damage"))
                .then(Commands.literal("log")
                        .executes(context -> log(context.getSource(), 10))
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, 1000))
                                .executes(context -> log(context.getSource(), IntegerArgumentType.getInteger(context, "n")))))
                .then(Commands.argument("cible", EntityArgument.entity())
                        .then(Commands.literal("parts").executes(context -> parts(context.getSource(),
                                EntityArgument.getEntity(context, "cible"))))
                        .then(Commands.literal("hit")
                                .then(Commands.argument("energie", FloatArgumentType.floatArg(0f))
                                        .executes(context -> hit(context.getSource(),
                                                EntityArgument.getEntity(context, "cible"),
                                                FloatArgumentType.getFloat(context, "energie"), null))
                                        .then(Commands.argument("point", Vec3Argument.vec3())
                                                .executes(context -> hit(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"),
                                                        FloatArgumentType.getFloat(context, "energie"),
                                                        Vec3Argument.getVec3(context, "point"))))))
                        .then(Commands.literal("health")
                                .then(Commands.argument("pièce", StringArgumentType.string())
                                        .then(Commands.argument("fraction", FloatArgumentType.floatArg(0f, 1f))
                                                .executes(context -> health(context.getSource(),
                                                        EntityArgument.getEntity(context, "cible"),
                                                        StringArgumentType.getString(context, "pièce"),
                                                        FloatArgumentType.getFloat(context, "fraction")))))));
    }

    private static int log(CommandSourceStack source, int max) {
        List<DamageRecord> recent = ForgeDamageService.INSTANCE.recent(max);
        if (recent.isEmpty()) {
            return say(source, "journal des gros dégâts vide (seuil " + DamageHub.JOURNAL.threshold() + " J)");
        }
        say(source, recent.size() + " gros dégât(s), du plus récent au plus ancien :");
        for (DamageRecord entry : recent) {
            say(source, String.format(Locale.ROOT, "  tick %d, %s : %s, %.0f J, étape %d -> %d, santé %.0f %%%s", entry.tick(),
                    entry.definition(), entry.part(), entry.energy(), entry.stageFrom(), entry.stageTo(),
                    entry.health() * 100f, entry.author().map(author -> ", auteur " + author).orElse("")));
        }
        return recent.size();
    }

    private static int parts(CommandSourceStack source, Entity target) {
        Assembly assembly = assembly(source, target);
        if (assembly == null) {
            return 0;
        }
        List<PartView> parts = ForgeDamageService.INSTANCE.parts(assembly);
        if (parts.isEmpty()) {
            return say(source, "cette assembly n'a pas de pièce dotée d'une santé");
        }
        for (PartView part : parts) {
            say(source, String.format(Locale.ROOT, "  %s : santé %.0f %%, étape %d", part.name(), part.health() * 100f,
                    part.stage()));
        }
        return parts.size();
    }

    private static int hit(CommandSourceStack source, Entity target, float energy, Vec3 point) {
        Assembly assembly = assembly(source, target);
        if (assembly == null) {
            return 0;
        }
        Vec3 at = point != null ? point : target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);
        ImpactSpec.Builder spec = ImpactSpec.builder().point(at).normal(new Vec3(0.0, 1.0, 0.0)).energy(energy)
                .flags(ImpactFlag.BLUNT);
        Entity author = source.getEntity();
        if (author != null) {
            spec.author(author);
        }
        ForgeDamageService.INSTANCE.apply(assembly, spec.build()).whenDone(outcome -> source.sendSuccess(
                () -> Component.literal("AXION : " + describe(outcome)), true));
        return 1;
    }

    private static String describe(DamageOutcome outcome) {
        return String.format(Locale.ROOT, "impact %s : %.0f J entrés, %.0f J absorbés, %.0f J restants, %d pièce(s) touchée(s)%s",
                outcome.status().name().toLowerCase(Locale.ROOT), outcome.energyIn(), outcome.energyAbsorbed(),
                outcome.energyRemaining(), outcome.parts().size(), outcome.through() ? ", traversée" : "");
    }

    private static int health(CommandSourceStack source, Entity target, String part, float fraction) {
        Assembly assembly = assembly(source, target);
        if (assembly == null) {
            return 0;
        }
        try {
            ForgeDamageService.INSTANCE.setPartHealth(assembly, part, fraction);
        } catch (IllegalArgumentException refused) {
            source.sendFailure(Component.literal("AXION : " + refused.getMessage()));
            return 0;
        }
        return say(source, "santé de « " + part + " » demandée à " + Math.round(fraction * 100f) + " %");
    }

    // /axion repair

    private static LiteralArgumentBuilder<CommandSourceStack> repair() {
        return Commands.literal("repair")
                .requires(source -> CommandGate.allowed(source, "repair"))
                .then(Commands.argument("cible", EntityArgument.entity())
                        .executes(context -> repair(context.getSource(), EntityArgument.getEntity(context, "cible"), null))
                        .then(Commands.argument("pièce", StringArgumentType.string())
                                .executes(context -> repair(context.getSource(), EntityArgument.getEntity(context, "cible"),
                                        StringArgumentType.getString(context, "pièce")))));
    }

    private static int repair(CommandSourceStack source, Entity target, String part) {
        Assembly assembly = assembly(source, target);
        if (assembly == null) {
            return 0;
        }
        if (part == null) {
            ForgeDamageService.INSTANCE.repair(assembly);
            return say(source, "toutes les pièces demandées à leur pleine santé (ce que cela coûte est l'affaire du mod)");
        }
        return health(source, target, part, 1f);
    }

    // /axion deform

    private static LiteralArgumentBuilder<CommandSourceStack> deform(AxionRuntime runtime) {
        return Commands.literal("deform")
                .requires(source -> CommandGate.allowed(source, "deform"))
                .then(Commands.argument("cible", EntityArgument.entity())
                        .then(Commands.literal("show").executes(context -> deformShow(context.getSource(),
                                EntityArgument.getEntity(context, "cible"))))
                        .then(Commands.literal("reset").executes(context -> deformReset(context.getSource(), runtime,
                                EntityArgument.getEntity(context, "cible")))));
    }

    private static int deformShow(CommandSourceStack source, Entity target) {
        if (!(target instanceof AxionEntity entity)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        int flags = entity.bodyFlags();
        for (dev.axion.api.damage.RegionView region : ForgeDeformationView.of(entity).regions()) {
            if (region.isDeformed()) {
                say(source, String.format(java.util.Locale.ROOT,
                        "%s (part %s) : %.1f cm au plus, %.1f cm en moyenne, déformation relative %.2f%s", region.name(),
                        region.part(), region.maxDisplacement() * 100f, region.meanDisplacement() * 100f,
                        region.maxStrain(), region.tornCells() == 0 ? "" : ", " + region.tornCells()
                                + " cellules déchirées" + (region.ruptured() ? ", rompue" : "")));
            }
        }
        return say(source, "déformée : " + ((flags & dev.axion.physics.BodyStateFlags.DEFORMED) != 0 ? "oui" : "non")
                + ", endommagée : " + ((flags & dev.axion.physics.BodyStateFlags.DAMAGED) != 0 ? "oui" : "non"));
    }

    private static int deformReset(CommandSourceStack source, AxionRuntime runtime, Entity target) {
        if (!(target instanceof AxionEntity entity)) {
            source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
            return 0;
        }
        if (runtime.outcome() == null || runtime.outcome().context() == 0L) {
            source.sendFailure(Component.literal("AXION : pas de simulation native"));
            return 0;
        }
        int code = ForgeDeformationView.straighten(entity, NativeBridge.ALL_PARTS, 1f);
        if (code != NativeBridge.OK) {
            source.sendFailure(Component.literal("AXION : la déformation n'a pas été effacée (code " + code
                    + ") ; l'assembly n'a peut-être pas de région déclarée"));
            return 0;
        }
        return say(source, "déformation effacée");
    }

    // Aides

    private static Assembly assembly(CommandSourceStack source, Entity target) {
        if (target instanceof AxionEntity entity) {
            return ForgeAxionApi.view(entity);
        }
        source.sendFailure(Component.literal("AXION : la cible n'est pas une assembly"));
        return null;
    }

    private static int say(CommandSourceStack source, String text) {
        Supplier<Component> message = () -> Component.literal("AXION : " + text);
        source.sendSuccess(message, true);
        return 1;
    }
}
