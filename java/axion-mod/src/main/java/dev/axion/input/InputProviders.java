package dev.axion.input;

import dev.axion.api.input.InputAction;
import dev.axion.api.input.InputFrame;
import dev.axion.api.input.InputProvider;
import dev.axion.definition.VehicleExtensions;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Les sources d'entrées que les mods ont enregistrées, questionnées une fois par tick du client : AXION ne fournit aucune
 * touche, ce sont les mods qui rapportent ce que le joueur assis commande ({@link InputProvider}).
 *
 * <p>Chaque fournisseur remplit sa propre trame, que le moteur fusionne dans celle du tick ({@link InputFrame#merge}) une
 * fois qu'il est revenu : un fournisseur qui lève n'y laisse rien. Isolé comme un écouteur de mod : une exception compte une
 * faute, consignée avec le nom du mod ; {@code content.listener_strikes} fautes de suite désactivent le fournisseur pour
 * la session ({@code E-1012}). Une nouvelle liste ({@link #publish}) — un rechargement du contenu — remplace tout : ce que
 * le moteur retenait d'un fournisseur disparu, fautes comprises, disparaît avec lui.
 *
 * <p>Logique pure, sans Forge, sur le thread du client seul. La trame courante ({@link #current()}) est celle du dernier
 * {@link #poll()} : les consommateurs du tick la lisent, aucun n'y consomme rien, de sorte qu'un appui n'est compté qu'une
 * fois, au tick où le fournisseur l'a rapporté.
 */
public final class InputProviders {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION");

    /** Les fautes de suite par défaut ({@code content.listener_strikes}) avant que le serveur n'ait réglé la limite. */
    static final int DEFAULT_STRIKES = 20;

    private static volatile int limit = DEFAULT_STRIKES;
    private static volatile InputProviders client = new InputProviders(List.of(), 0);

    private final List<VehicleExtensions.InputProviderEntry> entries;
    /** Les fautes de suite fixées à la construction ; 0 pour suivre {@link #limit(int)}, réglé après la publication. */
    private final int fixedStrikes;
    private final Map<String, Integer> strikes = new HashMap<>();
    private final Set<String> disabled = new HashSet<>();
    private InputFrame current = new InputFrame();

    /**
     * @param entries les fournisseurs, dans l'ordre où ils sont questionnés
     * @param strikesBeforeDisable les fautes de suite qui désactivent un fournisseur, au moins 1 ; 0 pour suivre
     *     {@link #limit(int)}
     */
    public InputProviders(List<VehicleExtensions.InputProviderEntry> entries, int strikesBeforeDisable) {
        this.entries = List.copyOf(entries);
        this.fixedStrikes = Math.max(0, strikesBeforeDisable);
    }

    private int strikesBeforeDisable() {
        return fixedStrikes > 0 ? fixedStrikes : limit;
    }

    /**
     * Règle le nombre de fautes de suite qui désactivent un fournisseur publié.
     *
     * @param strikesBeforeDisable {@code content.listener_strikes}
     */
    public static void limit(int strikesBeforeDisable) {
        limit = Math.max(1, strikesBeforeDisable);
    }

    /**
     * Publie les fournisseurs que l'enregistrement vient de rendre : ils remplacent les précédents, sans rien garder
     * d'eux.
     *
     * @param entries les fournisseurs, dans l'ordre de leur identifiant
     */
    public static void publish(List<VehicleExtensions.InputProviderEntry> entries) {
        client = new InputProviders(entries, 0);
    }

    /** {@return les fournisseurs du client : ce que les mods ont enregistré en dernier} */
    public static InputProviders client() {
        return client;
    }

    /** {@return la trame que le dernier {@link #poll()} du client a rendue, neutre avant le premier} */
    public static InputFrame frame() {
        return client.current;
    }

    /**
     * Questionne chaque fournisseur actif, dans l'ordre, et fusionne leurs trames. À appeler une fois par tick du client.
     *
     * @return la trame de ce tick, qui devient {@link #current()} ; neutre sans fournisseur
     */
    public InputFrame poll() {
        InputFrame merged = new InputFrame();
        InputFrame own = new InputFrame();
        for (VehicleExtensions.InputProviderEntry entry : entries) {
            if (disabled.contains(entry.id())) {
                continue;
            }
            own.clear();
            if (guarded(entry, true, provider -> {
                provider.read(own);
                return Boolean.TRUE;
            }) != null) {
                merged.merge(own);
            }
        }
        current = merged;
        return merged;
    }

    /** {@return la trame du dernier {@link #poll()}, neutre avant le premier} */
    public InputFrame current() {
        return current;
    }

    /**
     * {@return le nom de la touche d'une commande générique, tel que le premier fournisseur qui en a une le dit}
     *
     * @param command le numéro de la commande, de 1 à 16
     */
    public Optional<Component> commandKey(int command) {
        return key(provider -> provider.commandKey(command));
    }

    /**
     * {@return le nom de la touche d'une action à appui, tel que le premier fournisseur qui en a une le dit}
     *
     * @param action l'action
     */
    public Optional<Component> actionKey(InputAction action) {
        Objects.requireNonNull(action, "action");
        return key(provider -> provider.actionKey(action));
    }

    /** {@return le nom de la touche du regard libre, tel que le premier fournisseur qui en a une le dit} */
    public Optional<Component> freeLookKey() {
        return key(InputProvider::freeLookKey);
    }

    /** {@return vrai si ce fournisseur est désactivé pour la session} */
    boolean disabled(String id) {
        return disabled.contains(id);
    }

    /** {@return les fautes de suite de ce fournisseur} */
    int strikes(String id) {
        return strikes.getOrDefault(id, 0);
    }

    private Optional<Component> key(Function<InputProvider, Optional<Component>> name) {
        for (VehicleExtensions.InputProviderEntry entry : entries) {
            if (disabled.contains(entry.id())) {
                continue;
            }
            Optional<Component> found = guarded(entry, false, name);
            if (found != null && found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    /**
     * Appelle un fournisseur sous garde : {@code null} s'il a levé, ce qui compte une faute. Seule une lecture réussie
     * remet les fautes à zéro : la lecture d'un nom ne rachète pas une trame qui échoue.
     */
    private <T> T guarded(VehicleExtensions.InputProviderEntry entry, boolean reading,
            Function<InputProvider, T> call) {
        try {
            T result = Objects.requireNonNull(call.apply(entry.provider()), "le fournisseur a rendu null");
            if (reading) {
                strikes.remove(entry.id());
            }
            return result;
        } catch (RuntimeException | LinkageError | StackOverflowError failure) {
            int count = strikes.merge(entry.id(), 1, Integer::sum);
            if (count >= strikesBeforeDisable()) {
                disabled.add(entry.id());
                try (var ignored = dev.axion.diag.LogCapture.blaming(entry.owner())) {
                    LOGGER.error("AXION : E-1012 la source d'entrées {} de {} est désactivée pour la session :"
                            + " {} faute(s) de suite, la dernière : {}", entry.id(), entry.owner(), count,
                            failure.toString());
                }
            } else if (count == 1) {
                LOGGER.error("AXION : la source d'entrées {} de {} a levé (faute {} sur {})", entry.id(),
                        entry.owner(), count, strikesBeforeDisable(), failure);
            }
            return null;
        }
    }
}
