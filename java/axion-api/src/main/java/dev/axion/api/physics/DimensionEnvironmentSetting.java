package dev.axion.api.physics;

import dev.axion.api.Experimental;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import java.util.Objects;

/**
 * L'environnement en vigueur dans une dimension, et la source de chacun de ses champs (ADR-214 D1). Les sources sont
 * celles de l'échelle des distances, dans le même ordre : le fichier du serveur, puis l'API d'un mod, puis le contenu
 * qu'un mod enregistre ; chaque champ vient de la plus forte qui le dit.
 *
 * <p>Les champs que personne ne dit restent {@code null} dans {@link #environment()}, de source {@link Source#NONE} :
 * la gravité vaut alors {@code physics.gravity}, le vent est nul, l'air est l'air standard partout. Au client, les
 * sources ne voyagent pas : chaque champ annoncé par le serveur y est de source {@link Source#NONE}.
 *
 * @param environment les champs dits
 * @param gravity la source de la gravité
 * @param wind la source du vent
 * @param air la source de l'air
 * @param gusts la source des rafales (ADR-214 D2)
 */
@Experimental
public record DimensionEnvironmentSetting(DimensionEnvironment environment, Source gravity, Source wind, Source air,
        Source gusts) {

    /** Personne ne dit rien. */
    public static final DimensionEnvironmentSetting NONE = new DimensionEnvironmentSetting(DimensionEnvironment.NONE,
            Source.NONE, Source.NONE, Source.NONE, Source.NONE);

    /**
     * Valide ses champs.
     *
     * @param environment les champs dits
     * @param gravity la source de la gravité
     * @param wind la source du vent
     * @param air la source de l'air
     * @param gusts la source des rafales
     */
    public DimensionEnvironmentSetting {
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(gravity, "gravity");
        Objects.requireNonNull(wind, "wind");
        Objects.requireNonNull(air, "air");
        Objects.requireNonNull(gusts, "gusts");
    }
}
