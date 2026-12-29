package dev.axion.forge;

import com.mojang.logging.LogUtils;
import dev.axion.api.assembly.InteractionListener;
import dev.axion.api.assembly.SeatListener;
import dev.axion.content.ContentRegistry.ListenerEntry;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.slf4j.Logger;

/**
 * Les écouteurs des sièges et des interactions que les mods ont enregistrés (ADR-174 D1), et leur isolement (R-1770) :
 * appelés sur le thread autoritatif, dans l'ordre ; le premier refus l'emporte ; une exception est journalisée en
 * nommant le mod et ne refuse rien ; {@code content.listener_strikes} exceptions de suite désactivent l'écouteur pour la
 * session.
 */
final class ContentListeners {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static volatile List<ListenerEntry<SeatListener>> seats = List.of();
    private static volatile List<ListenerEntry<InteractionListener>> interactions = List.of();
    private static volatile List<ListenerEntry<dev.axion.api.assembly.ContentEventListener>> events = List.of();
    private static final Map<Object, Integer> strikes = new HashMap<>();
    private static final Set<Object> disabled = new HashSet<>();
    private static volatile int maxStrikes = 20;

    private ContentListeners() {}

    /**
     * Publie les écouteurs enregistrés ; les fautes repartent de zéro.
     *
     * @param seatListeners les écouteurs des sièges, dans l'ordre
     * @param interactionListeners les écouteurs des interactions, dans l'ordre
     */
    static synchronized void publish(List<ListenerEntry<SeatListener>> seatListeners,
            List<ListenerEntry<InteractionListener>> interactionListeners) {
        seats = List.copyOf(seatListeners);
        interactions = List.copyOf(interactionListeners);
        strikes.clear();
        disabled.clear();
    }

    private static volatile List<ListenerEntry<dev.axion.api.vehicle.LegListener>> walkers = List.of();

    /**
     * Publie les écouteurs des pieds d'un marcheur (ADR-219 D9).
     *
     * @param legListeners les écouteurs, dans l'ordre
     */
    static synchronized void publishLegs(List<ListenerEntry<dev.axion.api.vehicle.LegListener>> legListeners) {
        walkers = List.copyOf(legListeners);
    }

    /** {@return les écouteurs des pieds d'un marcheur actifs} */
    static List<ListenerEntry<dev.axion.api.vehicle.LegListener>> legListeners() {
        return walkers;
    }

    private static volatile List<ListenerEntry<dev.axion.api.assembly.CarryListener>> carriers = List.of();

    /**
     * Publie les écouteurs de ce qui est porté (ADR-178).
     *
     * @param carryListeners les écouteurs, dans l'ordre
     */
    static synchronized void publishCarry(List<ListenerEntry<dev.axion.api.assembly.CarryListener>> carryListeners) {
        carriers = List.copyOf(carryListeners);
    }

    /** {@return les écouteurs de ce qui est porté actifs} */
    static List<ListenerEntry<dev.axion.api.assembly.CarryListener>> carriers() {
        return carriers;
    }

    private static volatile List<ListenerEntry<dev.axion.api.damage.DamageListener>> damages = List.of();

    /**
     * Publie les écouteurs du dommage (ADR-243 D2).
     *
     * @param listeners les écouteurs, dans l'ordre
     */
    static synchronized void publishDamage(List<ListenerEntry<dev.axion.api.damage.DamageListener>> listeners) {
        damages = List.copyOf(listeners);
    }

    private static volatile List<ListenerEntry<dev.axion.api.content.CommandAuthorizer>> authorizers = List.of();

    /**
     * Publie les autorisateurs des commandes (ADR-243 D12).
     *
     * @param commandAuthorizers les autorisateurs, dans l'ordre
     */
    static synchronized void publishAuthorizers(
            List<ListenerEntry<dev.axion.api.content.CommandAuthorizer>> commandAuthorizers) {
        authorizers = List.copyOf(commandAuthorizers);
    }

    /** {@return les autorisateurs des commandes} */
    static List<ListenerEntry<dev.axion.api.content.CommandAuthorizer>> commandAuthorizers() {
        return authorizers;
    }

    /** {@return les écouteurs du dommage} */
    static List<ListenerEntry<dev.axion.api.damage.DamageListener>> damageListeners() {
        return damages;
    }

    private static volatile List<ListenerEntry<dev.axion.api.vehicle.RailListener>> rails = List.of();

    /**
     * Publie les écouteurs des bogies sur rails (ADR-218 D10).
     *
     * @param listeners les écouteurs, dans l'ordre
     */
    static synchronized void publishRails(List<ListenerEntry<dev.axion.api.vehicle.RailListener>> listeners) {
        rails = List.copyOf(listeners);
    }

    /** {@return les écouteurs des bogies sur rails} */
    static List<ListenerEntry<dev.axion.api.vehicle.RailListener>> railListeners() {
        return rails;
    }

    private static volatile List<ListenerEntry<dev.axion.api.assembly.ThrusterIngestListener>> ingests = List.of();

    /**
     * Publie les écouteurs de ce qu'avale un propulseur (ADR-214 D9).
     *
     * @param listeners les écouteurs, dans l'ordre
     */
    static synchronized void publishIngests(
            List<ListenerEntry<dev.axion.api.assembly.ThrusterIngestListener>> listeners) {
        ingests = List.copyOf(listeners);
    }

    /** {@return les écouteurs de ce qu'avale un propulseur} */
    static List<ListenerEntry<dev.axion.api.assembly.ThrusterIngestListener>> ingestListeners() {
        return ingests;
    }

    private static volatile List<ListenerEntry<dev.axion.api.assembly.AssemblyListener>> lives = List.of();
    private static volatile List<ListenerEntry<dev.axion.api.assembly.ContactListener>> contacts = List.of();
    private static volatile List<ListenerEntry<dev.axion.api.assembly.DriverInputListener>> drivers = List.of();

    /**
     * Publie les écouteurs de la vie des assemblies (ADR-187 D1).
     *
     * @param listeners les écouteurs, dans l'ordre
     */
    static synchronized void publishAssembly(List<ListenerEntry<dev.axion.api.assembly.AssemblyListener>> listeners) {
        lives = List.copyOf(listeners);
    }

    /** {@return les écouteurs de la vie des assemblies} */
    static List<ListenerEntry<dev.axion.api.assembly.AssemblyListener>> assemblyListeners() {
        return lives;
    }

    /**
     * Publie les écouteurs des chocs (ADR-187 D2).
     *
     * @param listeners les écouteurs, dans l'ordre
     */
    static synchronized void publishContacts(List<ListenerEntry<dev.axion.api.assembly.ContactListener>> listeners) {
        contacts = List.copyOf(listeners);
    }

    /** {@return les écouteurs des chocs} */
    static List<ListenerEntry<dev.axion.api.assembly.ContactListener>> contactListeners() {
        return contacts;
    }

    /**
     * Publie les écouteurs des commandes du conducteur (ADR-187 D3).
     *
     * @param listeners les écouteurs, dans l'ordre
     */
    static synchronized void publishDriverInputs(
            List<ListenerEntry<dev.axion.api.assembly.DriverInputListener>> listeners) {
        drivers = List.copyOf(listeners);
    }

    /** {@return les écouteurs des commandes du conducteur} */
    static List<ListenerEntry<dev.axion.api.assembly.DriverInputListener>> driverInputListeners() {
        return drivers;
    }

    /**
     * Publie les écouteurs des événements de contenu (ADR-174 D2).
     *
     * @param eventListeners les écouteurs, dans l'ordre
     */
    static synchronized void publishEvents(List<ListenerEntry<dev.axion.api.assembly.ContentEventListener>> eventListeners) {
        events = List.copyOf(eventListeners);
    }

    /** {@return les écouteurs des événements de contenu} */
    static List<ListenerEntry<dev.axion.api.assembly.ContentEventListener>> events() {
        return events;
    }

    private static volatile List<ListenerEntry<dev.axion.api.assembly.SyncedDataListener>> syncedData = List.of();
    private static volatile Set<String> syncedNamespaces = Set.of();

    /**
     * Publie les mods qui font envoyer leurs données aux clients (ADR-190 D3).
     *
     * @param listeners leurs écouteurs
     */
    static synchronized void publishSyncedData(
            List<ListenerEntry<dev.axion.api.assembly.SyncedDataListener>> listeners) {
        syncedData = List.copyOf(listeners);
        syncedNamespaces = listeners.stream().map(ListenerEntry::modId)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** {@return les écouteurs des données envoyées aux clients} */
    static List<ListenerEntry<dev.axion.api.assembly.SyncedDataListener>> syncedDataListeners() {
        return syncedData;
    }

    /** {@return les espaces de noms dont les données partent aux clients} */
    static Set<String> syncedNamespaces() {
        return syncedNamespaces;
    }

    /**
     * Prévient chaque écouteur d'un fait arrivé chez le client, sur son thread principal (ADR-174 D2).
     *
     * @param entries les écouteurs
     * @param notice ce qu'on leur dit
     * @param what ce qui a eu lieu, pour le journal
     * @param <T> leur type
     */
    static <T> void notifyClient(List<ListenerEntry<T>> entries, java.util.function.Consumer<T> notice, String what) {
        AuthoritativeThread.requireClient();
        for (ListenerEntry<T> entry : entries) {
            if (disabled.contains(entry.listener())) {
                continue;
            }
            try {
                notice.accept(entry.listener());
                strikes.remove(entry.listener());
            } catch (RuntimeException | LinkageError failure) {
                fault(entry, what, failure);
            }
        }
    }

    /**
     * Règle le nombre d'exceptions de suite qui désactivent un écouteur.
     *
     * @param strikesBeforeDisable {@code content.listener_strikes}
     */
    static void limit(int strikesBeforeDisable) {
        maxStrikes = Math.max(1, strikesBeforeDisable);
    }

    /** {@return les écouteurs des sièges actifs} */
    static List<ListenerEntry<SeatListener>> seats() {
        return seats;
    }

    /** {@return les écouteurs des interactions actifs} */
    static List<ListenerEntry<InteractionListener>> interactions() {
        return interactions;
    }

    /**
     * {@return la raison du premier refus, ou {@code null} si tous laissent faire}
     *
     * @param entries les écouteurs
     * @param question ce qu'on demande à chacun : {@code null} pour laisser faire, une clé de traduction sinon
     * @param what ce qui est jugé, pour le journal
     * @param <T> leur type
     */
    static <T> Refusal firstRefusal(List<ListenerEntry<T>> entries, Function<T, String> question, String what) {
        AuthoritativeThread.require();
        for (ListenerEntry<T> entry : entries) {
            if (disabled.contains(entry.listener())) {
                continue;
            }
            try {
                String reason = question.apply(entry.listener());
                strikes.remove(entry.listener());
                if (reason != null) {
                    return new Refusal(entry.modId(), reason);
                }
            } catch (RuntimeException | LinkageError failure) {
                fault(entry, what, failure);
            }
        }
        return null;
    }

    /**
     * Prévient chaque écouteur d'un fait accompli.
     *
     * @param entries les écouteurs
     * @param notice ce qu'on leur dit
     * @param what ce qui a eu lieu, pour le journal
     * @param <T> leur type
     */
    static <T> void notify(List<ListenerEntry<T>> entries, java.util.function.Consumer<T> notice, String what) {
        AuthoritativeThread.require();
        for (ListenerEntry<T> entry : entries) {
            if (disabled.contains(entry.listener())) {
                continue;
            }
            try {
                notice.accept(entry.listener());
                strikes.remove(entry.listener());
            } catch (RuntimeException | LinkageError failure) {
                fault(entry, what, failure);
            }
        }
    }

    /**
     * Appelle une action ou une interaction d'un mod (ADR-174 D6), isolée comme un écouteur : une exception rend
     * {@code fallback}, et {@code content.listener_strikes} de suite la désactivent pour la session ({@code E-1012}).
     *
     * @param handler ce qui est appelé
     * @param modId le mod qui le livre
     * @param what ce qui est fait, pour le journal
     * @param body l'appel
     * @param fallback ce que vaut un appel désactivé ou en faute
     * @param <R> ce que l'appel rend
     * @return ce que rend l'appel, ou {@code fallback}
     */
    static <R> R call(Object handler, String modId, String what, java.util.function.Supplier<R> body, R fallback) {
        AuthoritativeThread.require();
        if (disabled.contains(handler)) {
            return fallback;
        }
        try {
            R result = body.get();
            strikes.remove(handler);
            return result;
        } catch (RuntimeException | LinkageError failure) {
            fault(new ListenerEntry<>(modId, handler), what, failure);
            return fallback;
        }
    }

    /** {@return vrai si cet écouteur a été désactivé pour la session} */
    static boolean disabled(Object listener) {
        return disabled.contains(listener);
    }

    private static <T> void fault(ListenerEntry<T> entry, String what, Throwable failure) {
        int count = strikes.merge(entry.listener(), 1, Integer::sum);
        if (count >= maxStrikes) {
            disabled.add(entry.listener());
            try (var ignored = dev.axion.diag.LogCapture.blaming(entry.modId())) {
                LOGGER.error("AXION : E-1012 l'écouteur {} de {} est désactivé pour la session : {} exception(s) de"
                        + " suite, la dernière sur {}", entry.listener().getClass().getName(), entry.modId(), count,
                        what, failure);
            }
        } else {
            LOGGER.error("AXION : l'écouteur {} de {} a levé sur {} ; rien n'est refusé (faute {} sur {})",
                    entry.listener().getClass().getName(), entry.modId(), what, count, maxStrikes, failure);
        }
    }

    /**
     * Un refus : le mod qui l'a dit, et sa raison.
     *
     * @param modId le mod
     * @param reason la clé de traduction de la raison
     */
    record Refusal(String modId, String reason) {}
}
