package dev.axion.render;

import dev.axion.api.content.ChannelOutput;
import dev.axion.definition.VehicleExtensions;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * La remise des valeurs aux canaux des mods (ADR-190 D2), isolée comme un écouteur : une exception compte une faute ;
 * {@code content.listener_strikes} fautes de suite désactivent le canal pour la session. Sur le thread de rendu.
 */
public final class AddonSinks {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION");

    private static volatile int limit = 20;
    private static final Map<String, Integer> strikes = new ConcurrentHashMap<>();
    private static final Set<String> disabled = ConcurrentHashMap.newKeySet();

    private AddonSinks() {}

    /**
     * Règle le nombre de fautes de suite qui désactivent un canal.
     *
     * @param strikesBeforeDisable {@code content.listener_strikes}
     */
    public static void limit(int strikesBeforeDisable) {
        limit = Math.max(1, strikesBeforeDisable);
    }

    /** Oublie les fautes et rallume tous les canaux. */
    static void reset() {
        strikes.clear();
        disabled.clear();
    }

    /**
     * Remet une valeur au canal, sauf s'il est désactivé.
     *
     * @param entry le canal
     * @param output la valeur
     */
    public static void send(VehicleExtensions.ChannelEntry entry, ChannelOutput output) {
        if (disabled.contains(entry.id())) {
            return;
        }
        try {
            entry.sink().accept(output);
            strikes.remove(entry.id());
        } catch (RuntimeException | LinkageError | StackOverflowError failure) {
            int count = strikes.merge(entry.id(), 1, Integer::sum);
            if (count >= limit) {
                disabled.add(entry.id());
                try (var ignored = dev.axion.diag.LogCapture.blaming(entry.owner())) {
                    LOGGER.error("AXION : E-1012 le canal {} de {} est désactivé pour la session : {} faute(s) de"
                            + " suite, la dernière : {}", entry.id(), entry.owner(), count, failure.toString());
                }
            } else if (count == 1) {
                LOGGER.error("AXION : le canal {} de {} a levé (faute {} sur {})", entry.id(), entry.owner(), count,
                        limit, failure);
            }
        }
    }
}
