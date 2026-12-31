package dev.axion.quality;

import dev.axion.diag.Texts;
import java.util.Locale;
import java.util.Optional;

/**
 * Les sous-systèmes de la table 24.2, dans l'ordre des champs du {@code QualityProfile} de DM-18.
 *
 * <p>Un sous-système n'a de niveaux que lorsque son composant est livré (R-1810, ADR-144 §1) : d'ici là il
 * n'en a aucun, et le demander se refuse en nommant le jalon qui l'apporte. {@link #COLLIDER_REFIT} est livré mais ne
 * se règle pas ici : la collision est au serveur, une option commune la règle pour tous (R-1812, A418).
 */
public enum QualitySubsystem {
    /** Les cinq niveaux du champ que ce client montre (C-68, A418). */
    DEFORMATION(QualityLevel.ULTRA, null),
    PARTICLES(null, "M8"),
    SHADOWS(null, "M9"),
    DECALS(null, "M9"),
    OCCLUSION(null, "M9"),
    /** Les deux niveaux du backend : Q-0 vanilla-compat, Q-1 PBR sans sonde (ADR-192 D1). */
    LIGHTING(QualityLevel.LOW, "M9"),
    /** Les cinq niveaux (ADR-192 D1). */
    SKINNING(QualityLevel.ULTRA, null),
    COLLIDER_REFIT(null, null),
    REFLECTIONS(null, "M9"),
    PARALLAX(null, "M9");

    private final QualityLevel highest;
    private final String later;

    QualitySubsystem(QualityLevel highest, String later) {
        this.highest = highest;
        this.later = later;
    }

    /** {@return le nom des options et des commandes} */
    public String token() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** {@return l'option qui force son niveau, ou vide : le refit n'en a pas} */
    public Optional<String> option() {
        return this == COLLIDER_REFIT ? Optional.empty() : Optional.of("quality." + token());
    }

    /** {@return l'option commune qui le règle au serveur, pour tous, ou vide : il se règle chez chaque joueur} */
    public Optional<String> serverOption() {
        return this == COLLIDER_REFIT ? Optional.of("deformation.collider_refit_threshold") : Optional.empty();
    }

    /** {@return vrai si ce sous-système a des niveaux} */
    public boolean delivered() {
        return highest != null;
    }

    /** {@return son niveau le plus haut livré, ou vide} */
    public Optional<QualityLevel> highest() {
        return Optional.ofNullable(highest);
    }

    /**
     * {@return pourquoi ce niveau ne se demande pas encore, ou vide s'il existe}
     *
     * @param level le niveau demandé
     */
    public Optional<String> refusal(QualityLevel level) {
        return refusal(level, Texts.FRENCH);
    }

    /**
     * {@return le même refus, dans la langue demandée}
     *
     * @param level le niveau demandé
     * @param texts la langue
     */
    public Optional<String> refusal(QualityLevel level, Texts texts) {
        if (serverOption().isPresent()) {
            return Optional.of(texts.get("axion.diag.quality.server_side", token(), serverOption().get()));
        }
        if (highest == null) {
            return Optional.of(texts.get("axion.diag.quality.arrives", token(), later));
        }
        if (level.value() > highest.value()) {
            return Optional.of(texts.get("axion.diag.quality.level_arrives", token(), level.describe(), later));
        }
        return Optional.empty();
    }

    /**
     * {@return le sous-système nommé, ou vide}
     *
     * @param token le mot d'une commande
     */
    public static Optional<QualitySubsystem> parse(String token) {
        for (QualitySubsystem subsystem : values()) {
            if (subsystem.token().equals(token)) {
                return Optional.of(subsystem);
            }
        }
        return Optional.empty();
    }
}
