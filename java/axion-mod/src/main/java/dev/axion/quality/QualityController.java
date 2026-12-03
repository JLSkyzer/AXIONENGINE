package dev.axion.quality;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Le gouverneur de qualité du client (C-77, ADR-192 D1, D2, D7) : le niveau de chaque sous-système livré,
 * d'après le backend, les options {@code quality.*}, les commandes de la session et le budget de la
 * préparation de rendu. Logique pure, horloge injectée.
 *
 * <p>Deux sous-systèmes ont des niveaux. L'éclairage est celui du backend : Q-0 en vanilla, Q-1 en natif ; le
 * forcer choisit le backend, et le gouverneur ne le change jamais en route. Le skinning part de Q-2 sous le
 * backend natif et le gouverneur le fait descendre jusqu'à Q-1 ou monter jusqu'au plus haut niveau utile sous
 * {@code render.max_skinned_instances} ; le backend vanilla ne skinne qu'au CPU (Q-0). Un niveau forcé n'est
 * jamais changé (R-840) ; quand il ne peut pas être tenu tel quel, {@link #constraint} le dit.
 *
 * <p>Fil de rendu seul.
 */
public final class QualityController {

    /** Le plafond d'instances skinnées avant toute configuration. */
    private static final int DEFAULT_CEILING = 128;

    private final Map<QualitySubsystem, QualityLevel> configured = new EnumMap<>(QualitySubsystem.class);
    /** Ce que les commandes de la session imposent ; une valeur vide : « auto », option comprise. */
    private final Map<QualitySubsystem, Optional<QualityLevel>> session = new EnumMap<>(QualitySubsystem.class);
    private final Map<QualitySubsystem, QualityChange> changes = new EnumMap<>(QualitySubsystem.class);
    private int ceiling = DEFAULT_CEILING;
    private BudgetWatch watch = new BudgetWatch(0);
    private boolean nativeBackend;
    private QualityLevel skinning = QualityLevel.MEDIUM;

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
     * Le backend en place ; en changer repart du profil initial.
     *
     * @param isNative vrai pour le backend natif
     */
    public void backend(boolean isNative) {
        if (isNative != nativeBackend) {
            nativeBackend = isNative;
            skinning = QualityLevel.MEDIUM;
            changes.clear();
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
     * {@return le niveau forcé, par la session ou à défaut par l'option, ou vide}
     *
     * @param subsystem le sous-système
     */
    public Optional<QualityLevel> forced(QualitySubsystem subsystem) {
        Optional<QualityLevel> command = session.get(subsystem);
        return command != null ? command : Optional.ofNullable(configured.get(subsystem));
    }

    /**
     * {@return le niveau en vigueur ; {@code OFF} pour un sous-système sans niveaux}
     *
     * @param subsystem le sous-système
     */
    public QualityLevel level(QualitySubsystem subsystem) {
        return switch (subsystem) {
            case LIGHTING -> nativeBackend ? QualityLevel.LOW : QualityLevel.OFF;
            case SKINNING -> nativeBackend
                    ? forced(QualitySubsystem.SKINNING).orElseGet(this::automaticSkinning)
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
        Optional<QualityLevel> wanted = forced(subsystem);
        if (wanted.isEmpty()) {
            return Optional.empty();
        }
        if (subsystem == QualitySubsystem.SKINNING) {
            if (!nativeBackend) {
                return wanted.get() == QualityLevel.OFF
                        ? Optional.empty()
                        : Optional.of("le backend vanilla ne skinne qu'au CPU (Q-0)");
            }
            if (wanted.get() != QualityLevel.OFF && instances(wanted.get()) > ceiling) {
                return Optional.of("plafonné à " + ceiling + " instances par render.max_skinned_instances");
            }
            return Optional.empty();
        }
        if (subsystem == QualitySubsystem.LIGHTING && level(subsystem) != wanted.get()) {
            return Optional.of(nativeBackend
                    ? "le backend natif reste en place jusqu'à la prochaine sélection"
                    : "le backend natif n'est pas en place (shaderpack, render.backend ou OpenGL)");
        }
        return Optional.empty();
    }

    /** {@return le backend que l'éclairage forcé demande — vrai : le natif —, ou vide} */
    public Optional<Boolean> requestedNative() {
        return forced(QualitySubsystem.LIGHTING).map(level -> level != QualityLevel.OFF);
    }

    /**
     * Prend en compte la préparation de rendu d'une frame.
     *
     * @param renderPrepNanos sa durée
     * @param nowNanos horloge monotone
     * @return le changement de niveau qu'elle provoque, déjà appliqué
     */
    public Optional<QualityChange> observe(long renderPrepNanos, long nowNanos) {
        Optional<BudgetWatch.Decision> decision = watch.observe(renderPrepNanos, nowNanos);
        if (decision.isEmpty() || !nativeBackend || forced(QualitySubsystem.SKINNING).isPresent()) {
            return Optional.empty();
        }
        QualityLevel from = automaticSkinning();
        boolean lower = decision.get().verdict() == BudgetWatch.Verdict.LOWER;
        if (lower ? from.value() <= QualityLevel.LOW.value() : from.value() >= highestUseful().value()) {
            return Optional.empty();
        }
        skinning = QualityLevel.values()[from.ordinal() + (lower ? -1 : 1)];
        watch.changed(nowNanos);
        QualityChange change = new QualityChange(QualitySubsystem.SKINNING, from, skinning,
                decision.get().p95Nanos(), decision.get().budgetNanos());
        changes.put(QualitySubsystem.SKINNING, change);
        return Optional.of(change);
    }

    /**
     * {@return le dernier changement qu'a décidé le gouverneur pour ce sous-système, ou vide}
     *
     * @param subsystem le sous-système
     */
    public Optional<QualityChange> lastChange(QualitySubsystem subsystem) {
        return Optional.ofNullable(changes.get(subsystem));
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
}
