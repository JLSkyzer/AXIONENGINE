package dev.axion.quality;

import dev.axion.diag.Texts;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Le gouverneur de qualité du client (C-77, ADR-192 D1 à D3, D7, D9) : le niveau de chaque sous-système livré et les
 * crans de dégradation du rendu, d'après le backend, les options {@code quality.*}, les commandes de la session, le
 * budget de la préparation de rendu et celui des triangles par image. Logique pure, horloge injectée.
 *
 * <p>Deux sous-systèmes ont des niveaux. L'éclairage est celui du backend : Q-0 en vanilla, Q-1 en natif ; le
 * forcer choisit le backend, et le gouverneur ne le change jamais en route. Le skinning part de Q-2 sous le
 * backend natif et monte au calme jusqu'au plus haut niveau utile sous {@code render.max_skinned_instances} ; le
 * backend vanilla ne skinne qu'au CPU (Q-0). Un niveau forcé n'est jamais changé (R-840) ; quand il ne peut pas
 * être tenu tel quel, {@link #constraint} le dit.
 *
 * <p>Au-dessus du budget de préparation ou de triangles, le gouverneur prend un cran de {@link RenderStep}, dans
 * l'ordre : biais de LOD, distance, nodes de détail, skinning jusqu'à Q-1, plafond d'instances ; contre les triangles,
 * il passe le skinning, qui n'en retire aucun. Les deux budgets au calme, il rend le dernier cran pris, puis, plus
 * rien à rendre, monte le skinning. Un levier qui ne peut rien (distance déjà au plancher, skinning forcé ou au CPU)
 * est passé.
 *
 * <p>Fil de rendu seul.
 */
public final class QualityController {

    /** Le plafond d'instances skinnées avant toute configuration. */
    private static final int DEFAULT_CEILING = 128;
    /** Étape 8 de 19.12 : deux niveaux de LOD au plus. */
    private static final int LOD_STEPS = 2;
    /** Étape 9 : le pas de la distance et son plancher, en blocs. */
    private static final double DISTANCE_STEP = 16;
    private static final double DISTANCE_FLOOR = 32;
    /** Étape 12 : le plancher du plafond d'instances. */
    private static final long INSTANCE_FLOOR = 64;

    private final Map<QualitySubsystem, QualityLevel> configured = new EnumMap<>(QualitySubsystem.class);
    /** Ce que les commandes de la session imposent ; une valeur vide : « auto », option comprise. */
    private final Map<QualitySubsystem, Optional<QualityLevel>> session = new EnumMap<>(QualitySubsystem.class);
    private final Map<QualitySubsystem, QualityChange> changes = new EnumMap<>(QualitySubsystem.class);
    /** Les prises des mods (ADR-192 D10) ; elles ne s'appliquent que sur ce que le joueur laisse en automatique. */
    private final Map<QualitySubsystem, ModForce> mods = new EnumMap<>(QualitySubsystem.class);
    /** {@code render.backend} quand il nomme un backend : le choix d'éclairage du joueur, devant tout mod. */
    private Optional<String> lightingPin = Optional.empty();
    private int ceiling = DEFAULT_CEILING;
    private BudgetWatch watch = new BudgetWatch(0);
    /** Les triangles dessinés par image ; sans limite tant qu'aucun budget n'est donné. */
    private BudgetWatch triangles = new BudgetWatch(0);
    private boolean nativeBackend;
    /** Le niveau de skinning acquis : Q-2 au départ, monté au calme ; les crans pris s'en retranchent. */
    private QualityLevel skinning = QualityLevel.MEDIUM;
    /** Crans pris par levier, lus bornés par ce que chaque levier peut encore. */
    private final Map<RenderStep, Integer> taken = new EnumMap<>(RenderStep.class);
    /** {@code render.max_distance} et {@code budgets.max_visible_instances} ; nuls : rien à réduire. */
    private double maxDistance;
    private long maxInstances;
    private QualityChange lastRenderChange;
    private QualityChange lastRenderDegradation;
    private boolean renderHeld;
    /** Vrai si la dernière image a montré un champ de déformation : sans lui, en baisser le niveau ne rendrait rien. */
    private boolean deformationShown;
    /** Vrai tant que le budget de mémoire GPU tient la déformation au plus bas (R-750, dernier levier). */
    private boolean deformationSqueezed;

    /**
     * Prend les options du client.
     *
     * @param options les niveaux que les options {@code quality.*} forcent, sans les {@code auto}
     * @param skinnedCeiling {@code render.max_skinned_instances}
     * @param renderPrepBudgetNanos {@code budgets.render_prep_ns}
     * @return une ligne par option demandée qui n'existe pas encore, à journaliser
     */
    public List<String> configure(
            Map<QualitySubsystem, QualityLevel> options, int skinnedCeiling, long renderPrepBudgetNanos) {
        List<String> refused = new ArrayList<>();
        configured.clear();
        options.forEach((subsystem, level) -> {
            Optional<String> refusal = subsystem.refusal(level);
            if (refusal.isEmpty()) {
                configured.put(subsystem, level);
                return;
            }
            Optional<QualityLevel> highest = subsystem.highest();
            highest.ifPresent(kept -> configured.put(subsystem, kept));
            refused.add("quality." + subsystem.token() + " = " + level.token() + " : " + refusal.get()
                    + highest.map(kept -> " ; " + kept.describe() + " en attendant").orElse(""));
        });
        ceiling = Math.max(0, skinnedCeiling);
        if (watch.budgetNanos() != Math.max(0, renderPrepBudgetNanos)) {
            watch = new BudgetWatch(renderPrepBudgetNanos);
        }
        return refused;
    }

    /**
     * Prend le budget de triangles par image (R-1850) : au-dessus, il fait prendre des crans comme la préparation de
     * rendu, et aucun ne se rend tant que les deux ne sont pas au calme.
     *
     * @param budget {@code budgets.max_triangles_frame} ; nul : sans limite
     */
    public void triangleBudget(long budget) {
        if (triangles.budgetNanos() != Math.max(0, budget)) {
            triangles = new BudgetWatch(budget);
        }
    }

    /**
     * Prend les limites du rendu que les crans réduisent.
     *
     * @param distance {@code render.max_distance}, en blocs
     * @param instances {@code budgets.max_visible_instances}
     */
    public void renderLimits(double distance, long instances) {
        maxDistance = distance;
        maxInstances = instances;
    }

    /**
     * Dit si la dernière image a montré un champ de déformation : le cran de l'étape 6 (19.12) ne se prend que là.
     *
     * @param shown vrai si une assembly déformée au moins s'est dessinée
     */
    public void deformationShown(boolean shown) {
        deformationShown = shown;
    }

    /**
     * Prend ou rend le dernier levier du budget de mémoire GPU (R-750) : la déformation à Q-1, sans élastique ni résidus.
     * Sans effet sur un niveau forcé, que rien ne contourne (R-840).
     *
     * @param squeezed vrai pour le tenir
     */
    public void squeezeDeformation(boolean squeezed) {
        deformationSqueezed = squeezed;
    }

    /**
     * Tient le rendu tel quel : tant que cela dure, aucun cran n'est pris ; ceux déjà pris se rendent. Les bancs de
     * rendu, qui jugent des images, s'en servent.
     *
     * @param held vrai pour le tenir
     */
    public void holdRender(boolean held) {
        renderHeld = held;
    }

    /**
     * Le backend en place ; en changer repart du profil initial.
     *
     * @param isNative vrai pour le backend natif
     */
    public void backend(boolean isNative) {
        if (isNative != nativeBackend) {
            nativeBackend = isNative;
            skinning = QualityLevel.MEDIUM;
            taken.clear();
            changes.clear();
            lastRenderChange = null;
            lastRenderDegradation = null;
        }
    }

    /**
     * Force un niveau pour la session (R-842).
     *
     * @param subsystem le sous-système
     * @param level un niveau livré
     * @throws IllegalArgumentException si le niveau n'est pas livré
     */
    public void force(QualitySubsystem subsystem, QualityLevel level) {
        subsystem.refusal(level).ifPresent(refusal -> {
            throw new IllegalArgumentException(refusal);
        });
        session.put(subsystem, Optional.of(level));
    }

    /**
     * Rend un sous-système au gouverneur pour la session, ce que son option force compris.
     *
     * @param subsystem le sous-système
     */
    public void auto(QualitySubsystem subsystem) {
        session.put(subsystem, Optional.empty());
    }

    /**
     * {@return le niveau forcé : par le joueur, sinon par le mod qui tient le sous-système, ou vide}
     *
     * @param subsystem le sous-système
     */
    public Optional<QualityLevel> forced(QualitySubsystem subsystem) {
        Optional<QualityLevel> player = playerForced(subsystem);
        return player.isPresent() ? player : activeMod(subsystem).map(ModForce::level);
    }

    /**
     * {@return le niveau que le joueur force, par la session ou à défaut par l'option, ou vide}
     *
     * @param subsystem le sous-système
     */
    public Optional<QualityLevel> playerForced(QualitySubsystem subsystem) {
        Optional<QualityLevel> command = session.get(subsystem);
        return command != null ? command : Optional.ofNullable(configured.get(subsystem));
    }

    /**
     * {@return le mod dont le niveau s'impose en ce moment, ou vide}
     *
     * @param subsystem le sous-système
     */
    public Optional<String> forcingMod(QualitySubsystem subsystem) {
        return playerForced(subsystem).isPresent() ? Optional.empty() : activeMod(subsystem).map(ModForce::owner);
    }

    /**
     * {@return le mod qui tient le sous-système sans effet, le choix du joueur passant devant, ou vide}
     *
     * @param subsystem le sous-système
     */
    public Optional<String> waitingMod(QualitySubsystem subsystem) {
        ModForce held = mods.get(subsystem);
        return held == null || forcingMod(subsystem).isPresent() ? Optional.empty() : Optional.of(held.owner());
    }

    /**
     * Prend {@code render.backend} quand il nomme un backend : aucun mod ne force alors l'éclairage.
     *
     * @param pin le réglage, comme {@code render.backend = native}, ou vide sous {@code auto}
     */
    public void pinLighting(Optional<String> pin) {
        lightingPin = pin;
    }

    /** {@return ce qui fixe le sous-système en dehors du gouverneur et des niveaux, ou vide} */
    Optional<String> pinned(QualitySubsystem subsystem) {
        return subsystem == QualitySubsystem.LIGHTING ? lightingPin : Optional.empty();
    }

    /** {@return la prise en place sur ce sous-système, appliquée ou non} */
    Optional<ModForce> holder(QualitySubsystem subsystem) {
        return Optional.ofNullable(mods.get(subsystem));
    }

    /** Pose la prise d'un mod ; l'appelant a vérifié qu'elle se peut ({@link ModQuality}). */
    ModForce take(String owner, QualitySubsystem subsystem, QualityLevel level) {
        ModForce force = new ModForce(owner, subsystem, level);
        mods.put(subsystem, force);
        return force;
    }

    /** {@return vrai si la prise était en place et ne l'est plus} */
    boolean give(ModForce force) {
        return mods.remove(force.subsystem(), force);
    }

    /** {@return les prises en place, toutes rendues par cet appel} */
    List<ModForce> giveAll() {
        List<ModForce> given = new ArrayList<>(mods.values());
        mods.clear();
        return given;
    }

    /** {@return vrai si le niveau de cette prise est celui qui s'impose} */
    boolean applies(ModForce force) {
        return mods.get(force.subsystem()) == force && playerForced(force.subsystem()).isEmpty()
                && activeMod(force.subsystem()).isPresent();
    }

    private Optional<ModForce> activeMod(QualitySubsystem subsystem) {
        return pinned(subsystem).isPresent() ? Optional.empty() : holder(subsystem);
    }

    /**
     * {@return le niveau en vigueur ; {@code OFF} pour un sous-système sans niveaux}
     *
     * @param subsystem le sous-système
     */
    public QualityLevel level(QualitySubsystem subsystem) {
        return switch (subsystem) {
            case DEFORMATION -> forced(QualitySubsystem.DEFORMATION).orElseGet(this::governedDeformation);
            case LIGHTING -> nativeBackend ? QualityLevel.LOW : QualityLevel.OFF;
            case SKINNING -> nativeBackend
                    ? forced(QualitySubsystem.SKINNING).orElseGet(this::degradedSkinning)
                    : QualityLevel.OFF;
            default -> QualityLevel.OFF;
        };
    }

    /**
     * {@return pourquoi un niveau forcé n'est pas tenu tel quel, ou vide (R-840 : jamais en silence)}
     *
     * @param subsystem le sous-système
     */
    public Optional<String> constraint(QualitySubsystem subsystem) {
        return constraint(subsystem, Texts.FRENCH);
    }

    /**
     * {@return la même contrainte, dans la langue demandée}
     *
     * @param subsystem le sous-système
     * @param texts la langue
     */
    public Optional<String> constraint(QualitySubsystem subsystem, Texts texts) {
        Optional<QualityLevel> wanted = forced(subsystem);
        if (wanted.isEmpty()) {
            return Optional.empty();
        }
        if (subsystem == QualitySubsystem.SKINNING) {
            if (!nativeBackend) {
                return wanted.get() == QualityLevel.OFF
                        ? Optional.empty()
                        : Optional.of(texts.get("axion.diag.constraint.vanilla_skinning"));
            }
            if (wanted.get() != QualityLevel.OFF && instances(wanted.get()) > ceiling) {
                return Optional.of(texts.get("axion.diag.constraint.skinned_ceiling", ceiling));
            }
            return Optional.empty();
        }
        if (subsystem == QualitySubsystem.LIGHTING && level(subsystem) != wanted.get()) {
            return Optional.of(texts.get(nativeBackend
                    ? "axion.diag.constraint.backend_native"
                    : "axion.diag.constraint.native_missing"));
        }
        return Optional.empty();
    }

    /** {@return le backend que l'éclairage forcé demande — vrai : le natif —, ou vide} */
    public Optional<Boolean> requestedNative() {
        return forced(QualitySubsystem.LIGHTING).map(level -> level != QualityLevel.OFF);
    }

    /**
     * Prend en compte une image : sa préparation de rendu et ce qu'elle a dessiné.
     *
     * @param renderPrepNanos la durée de la préparation
     * @param drawnTriangles les triangles dessinés
     * @param nowNanos horloge monotone
     * @return le cran qu'elles font prendre ou rendre, déjà appliqué
     */
    public Optional<QualityChange> observe(long renderPrepNanos, long drawnTriangles, long nowNanos) {
        Optional<BudgetWatch.Decision> prep = watch.observe(renderPrepNanos, nowNanos);
        Optional<BudgetWatch.Decision> drawn = triangles.observe(drawnTriangles, nowNanos);
        Optional<QualityChange> change;
        if (lowers(prep)) {
            change = degrade(QualityChange.Measure.RENDER_PREP, prep.get());
        } else if (lowers(drawn)) {
            change = degrade(QualityChange.Measure.TRIANGLES, drawn.get());
        } else if ((prep.isPresent() || drawn.isPresent()) && watch.calm(nowNanos) && triangles.calm(nowNanos)) {
            change = prep.isPresent()
                    ? restore(QualityChange.Measure.RENDER_PREP, prep.get())
                    : restore(QualityChange.Measure.TRIANGLES, drawn.get());
        } else {
            return Optional.empty();
        }
        change.ifPresent(applied -> {
            watch.changed(nowNanos);
            triangles.changed(nowNanos);
            lastRenderChange = applied;
            if (applied.degrades()) {
                lastRenderDegradation = applied;
            }
            if (applied.step() == RenderStep.SKINNING) {
                changes.put(QualitySubsystem.SKINNING, applied);
            } else if (applied.step() == RenderStep.DEFORMATION) {
                changes.put(QualitySubsystem.DEFORMATION, applied);
            }
        });
        return change;
    }

    private static boolean lowers(Optional<BudgetWatch.Decision> decision) {
        return decision.isPresent() && decision.get().verdict() == BudgetWatch.Verdict.LOWER;
    }

    /** Prend le premier cran encore possible, dans l'ordre du §19.12 ; contre les triangles, un cran qui en retire. */
    private Optional<QualityChange> degrade(QualityChange.Measure measure, BudgetWatch.Decision cause) {
        if (renderHeld) {
            return Optional.empty();
        }
        for (RenderStep step : RenderStep.values()) {
            if (measure == QualityChange.Measure.TRIANGLES
                    && (step == RenderStep.SKINNING || step == RenderStep.DEFORMATION)) {
                continue;
            }
            int count = count(step);
            if (count < available(step)) {
                return Optional.of(move(step, count + 1, true, measure, cause));
            }
        }
        return Optional.empty();
    }

    /** Rend le dernier cran pris ; plus aucun, monte le skinning vers le plus haut niveau utile. */
    private Optional<QualityChange> restore(QualityChange.Measure measure, BudgetWatch.Decision cause) {
        RenderStep[] steps = RenderStep.values();
        for (int rank = steps.length - 1; rank >= 0; rank--) {
            int count = count(steps[rank]);
            if (count > 0) {
                return Optional.of(move(steps[rank], count - 1, false, measure, cause));
            }
        }
        QualityLevel from = automaticSkinning();
        if (!governsSkinning() || from.value() >= highestUseful().value()) {
            return Optional.empty();
        }
        skinning = QualityLevel.values()[from.ordinal() + 1];
        return Optional.of(new QualityChange(RenderStep.SKINNING, from.value(), skinning.value(), false, measure,
                cause.p95Nanos(), cause.budgetNanos()));
    }

    private QualityChange move(RenderStep step, int count, boolean degrades, QualityChange.Measure measure,
            BudgetWatch.Decision cause) {
        long from = value(step);
        taken.put(step, count);
        return new QualityChange(step, from, value(step), degrades, measure, cause.p95Nanos(), cause.budgetNanos());
    }

    /** {@return les crans que ce levier peut prendre dans l'état présent} */
    private int available(RenderStep step) {
        return switch (step) {
            // Rien de déformé à l'image : le cran ne rendrait rien, et on le passe (R-847). Ceux déjà pris restent.
            case DEFORMATION -> governsDeformation() && (deformationShown || taken.getOrDefault(step, 0) > 0)
                    ? QualityLevel.ULTRA.value() - QualityLevel.LOW.value()
                    : 0;
            case LOD -> LOD_STEPS;
            case DISTANCE -> maxDistance > DISTANCE_FLOOR
                    ? (int) Math.ceil((maxDistance - DISTANCE_FLOOR) / DISTANCE_STEP)
                    : 0;
            case DETAILS -> 1;
            case SKINNING -> governsSkinning()
                    ? Math.max(0, automaticSkinning().value() - QualityLevel.LOW.value())
                    : 0;
            case INSTANCES -> {
                int halvings = 0;
                for (long cap = maxInstances; cap > INSTANCE_FLOOR; cap = halved(cap)) {
                    halvings++;
                }
                yield halvings;
            }
        };
    }

    private int count(RenderStep step) {
        return Math.min(taken.getOrDefault(step, 0), available(step));
    }

    private long value(RenderStep step) {
        return switch (step) {
            case DEFORMATION -> steppedDeformation().value();
            case LOD -> lodBias();
            case DISTANCE -> Math.round(renderDistance());
            case DETAILS -> count(step);
            case SKINNING -> degradedSkinning().value();
            case INSTANCES -> instanceCap();
        };
    }

    /** {@return vrai si le gouverneur choisit le niveau de skinning : backend natif, rien de forcé} */
    private boolean governsSkinning() {
        return nativeBackend && forced(QualitySubsystem.SKINNING).isEmpty();
    }

    /** {@return vrai si le gouverneur choisit le niveau de déformation : rien de forcé} */
    private boolean governsDeformation() {
        return forced(QualitySubsystem.DEFORMATION).isEmpty();
    }

    /** {@return le niveau de déformation que laissent les crans pris : Q-4 sans eux, la distance le réduit ensuite} */
    private QualityLevel steppedDeformation() {
        return QualityLevel.values()[QualityLevel.ULTRA.ordinal() - count(RenderStep.DEFORMATION)];
    }

    private QualityLevel governedDeformation() {
        return deformationSqueezed ? QualityLevel.LOW : steppedDeformation();
    }

    /** {@return les crans pris, tous leviers réunis} */
    public int renderDepth() {
        int depth = 0;
        for (RenderStep step : RenderStep.values()) {
            depth += count(step);
        }
        return depth;
    }

    /** {@return les crans que le rendu peut prendre au plus dans l'état présent} */
    public int renderSteps() {
        int steps = 0;
        for (RenderStep step : RenderStep.values()) {
            steps += available(step);
        }
        return steps;
    }

    /** {@return le biais de LOD que le budget impose, de 0 à 2} */
    public int lodBias() {
        return count(RenderStep.LOD);
    }

    /** {@return la distance de rendu en vigueur, en blocs} */
    public double renderDistance() {
        int count = count(RenderStep.DISTANCE);
        return count == 0 ? maxDistance : Math.max(DISTANCE_FLOOR, maxDistance - count * DISTANCE_STEP);
    }

    /** {@return vrai si les nodes de détail et d'intérieur sont masqués} */
    public boolean detailsHidden() {
        return count(RenderStep.DETAILS) > 0;
    }

    /** {@return le plafond d'instances rendues en vigueur} */
    public long instanceCap() {
        long cap = maxInstances;
        for (int halving = count(RenderStep.INSTANCES); halving > 0; halving--) {
            cap = halved(cap);
        }
        return cap;
    }

    private static long halved(long cap) {
        return Math.max(INSTANCE_FLOOR, cap / 2);
    }

    /**
     * {@return le dernier changement qu'a décidé le gouverneur pour ce sous-système, ou vide}
     *
     * @param subsystem le sous-système
     */
    public Optional<QualityChange> lastChange(QualitySubsystem subsystem) {
        return Optional.ofNullable(changes.get(subsystem));
    }

    /** {@return le dernier cran pris ou rendu depuis ce backend, ou vide} */
    public Optional<QualityChange> lastRenderChange() {
        return Optional.ofNullable(lastRenderChange);
    }

    /** {@return le dernier cran pris, qui explique ceux encore en place, ou vide} */
    public Optional<QualityChange> lastRenderDegradation() {
        return Optional.ofNullable(lastRenderDegradation);
    }

    /**
     * {@return les instances que le natif dote d'une palette d'os par frame} Au skinning CPU, seul
     * {@code render.max_skinned_instances} les borne ici, puis {@code render.vanilla_max_skinned_vertices}.
     * Le natif applique la même règle au profil qu'il reçoit.
     */
    public int skinnedCap() {
        QualityLevel level = level(QualitySubsystem.SKINNING);
        return level == QualityLevel.OFF ? ceiling : Math.min(instances(level), ceiling);
    }

    /** {@return vrai si les maillages skinnés se calculent au CPU (Q-0)} */
    public boolean cpuSkinning() {
        return level(QualitySubsystem.SKINNING) == QualityLevel.OFF;
    }

    /** {@return le profil de DM-18} */
    public QualityProfile profile() {
        return new QualityProfile(this::level);
    }

    /** La prise d'un mod ; comparée par identité : une prise rendue n'en rend pas une autre, même identique. */
    static final class ModForce {

        private final String owner;
        private final QualitySubsystem subsystem;
        private final QualityLevel level;

        private ModForce(String owner, QualitySubsystem subsystem, QualityLevel level) {
            this.owner = owner;
            this.subsystem = subsystem;
            this.level = level;
        }

        String owner() {
            return owner;
        }

        QualitySubsystem subsystem() {
            return subsystem;
        }

        QualityLevel level() {
            return level;
        }
    }

    /** {@return les instances en palettes GPU d'un niveau de skinning, de Q-1 à Q-4 (table 24.2)} */
    private static int instances(QualityLevel level) {
        return switch (level) {
            case OFF -> 0;
            case LOW -> 16;
            case MEDIUM -> 32;
            case HIGH -> 64;
            case ULTRA -> 128;
        };
    }

    /** {@return le plus bas niveau qui atteint le plafond de l'option : au-delà, rien de plus} */
    private QualityLevel highestUseful() {
        for (QualityLevel level : QualityLevel.values()) {
            if (level != QualityLevel.OFF && instances(level) >= ceiling) {
                return level;
            }
        }
        return QualityLevel.ULTRA;
    }

    private QualityLevel automaticSkinning() {
        return skinning.value() > highestUseful().value() ? highestUseful() : skinning;
    }

    private QualityLevel degradedSkinning() {
        return QualityLevel.values()[automaticSkinning().ordinal() - count(RenderStep.SKINNING)];
    }
}
