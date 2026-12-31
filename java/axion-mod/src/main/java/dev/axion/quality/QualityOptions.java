package dev.axion.quality;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Function;

/** Les options {@code quality.*} du client (ADR-192 D8) : le niveau que chacune force, ou {@code auto}. */
public final class QualityOptions {

    private QualityOptions() {}

    /**
     * {@return les niveaux que les options forcent, les {@code auto} écartés}
     *
     * @param value la valeur d'une option, par son chemin
     */
    public static Map<QualitySubsystem, QualityLevel> forced(Function<String, String> value) {
        Map<QualitySubsystem, QualityLevel> forced = new EnumMap<>(QualitySubsystem.class);
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            subsystem.option()
                    .flatMap(key -> QualityLevel.parse(value.apply(key)))
                    .ifPresent(level -> forced.put(subsystem, level));
        }
        return forced;
    }

    /**
     * {@return les mêmes niveaux, celui que l'installation propose pour la déformation ({@code deformation.quality}, option
     * commune) compris quand le joueur laisse {@code quality.deformation} en {@code auto} (A418)}
     *
     * @param value la valeur d'une option du client, par son chemin
     * @param installation la valeur de {@code deformation.quality}
     */
    public static Map<QualitySubsystem, QualityLevel> forced(Function<String, String> value, String installation) {
        Map<QualitySubsystem, QualityLevel> forced = forced(value);
        QualityLevel.parse(installation).ifPresent(level -> forced.putIfAbsent(QualitySubsystem.DEFORMATION, level));
        return forced;
    }
}
