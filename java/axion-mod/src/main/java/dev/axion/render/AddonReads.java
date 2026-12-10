package dev.axion.render;

import dev.axion.api.vehicle.VehicleView;
import dev.axion.definition.VehicleExtensions;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Les lectures des sources d'addon (ADR-190 D1), isolées comme un écouteur : une exception, une valeur non finie ou
 * une boucle de sources qui se lisent entre elles compte une faute et vaut 0 ; {@code content.listener_strikes}
 * fautes de suite désactivent la source pour la session. Lues de tous les threads qui lisent des sources : autoritatif,
 * rendu et prédiction.
 */
public final class AddonReads {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION");

    private static volatile int limit = 20;
    private static final Map<String, Integer> strikes = new ConcurrentHashMap<>();
    private static final Set<String> disabled = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<Reading> current = ThreadLocal.withInitial(Reading::new);

    /** Les sources en cours de lecture sur ce thread, la plus ancienne d'abord, et celles prises dans une boucle. */
    private static final class Reading {
        private final List<String> active = new ArrayList<>();
        private final Set<String> looped = new HashSet<>();
    }

    private AddonReads() {}

    /**
     * Règle le nombre de fautes de suite qui désactivent une source.
     *
     * @param strikesBeforeDisable {@code content.listener_strikes}
     */
    public static void limit(int strikesBeforeDisable) {
        limit = Math.max(1, strikesBeforeDisable);
    }

    /** Oublie les fautes et rallume toutes les sources. */
    static void reset() {
        strikes.clear();
        disabled.clear();
    }

    /** {@return la valeur d'une source d'addon sur cette vue, 0 en faute ou désactivée} */
    static double read(VehicleExtensions.SourceEntry entry, VehicleView view) {
        if (disabled.contains(entry.id())) {
            return 0.0;
        }
        Reading reading = current.get();
        int first = reading.active.indexOf(entry.id());
        if (first >= 0) {
            // La boucle va de cette source à la dernière lue : celles d'avant ne font que la lire, sans faute.
            reading.looped.addAll(reading.active.subList(first, reading.active.size()));
            return 0.0;
        }
        reading.active.add(entry.id());
        try {
            double value = entry.source().value(view);
            if (reading.looped.contains(entry.id())) {
                return fault(entry, "une boucle de sources qui se lisent entre elles");
            }
            if (!Double.isFinite(value)) {
                return fault(entry, "la valeur " + value);
            }
            strikes.remove(entry.id());
            return value;
        } catch (RuntimeException | LinkageError | StackOverflowError failure) {
            return fault(entry, failure.toString());
        } finally {
            reading.active.remove(reading.active.size() - 1);
            reading.looped.remove(entry.id());
        }
    }

    private static double fault(VehicleExtensions.SourceEntry entry, String what) {
        int count = strikes.merge(entry.id(), 1, Integer::sum);
        if (count >= limit) {
            disabled.add(entry.id());
            try (var ignored = dev.axion.diag.LogCapture.blaming(entry.owner())) {
                LOGGER.error("AXION : E-1012 la source {} de {} est désactivée pour la session et vaut 0 : {} faute(s)"
                        + " de suite, la dernière : {}", entry.id(), entry.owner(), count, what);
            }
        } else if (count == 1) {
            LOGGER.error("AXION : la source {} de {} vaut 0 : {} (faute {} sur {})", entry.id(), entry.owner(), what,
                    count, limit);
        }
        return 0.0;
    }
}
