package dev.axion.forge;

import dev.axion.api.quality.QualityForceResult;
import dev.axion.api.quality.QualityListener;
import dev.axion.api.quality.QualityProfile;
import dev.axion.content.ContentRegistry.ListenerEntry;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.quality.ModQuality;
import dev.axion.quality.QualityDiff;
import dev.axion.quality.QualityViews;
import dev.axion.quality.QualityWatch;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * La qualité vue par les mods (ADR-191 D7, R-1769) : ce que rend {@code AxionApi.quality()} sur chaque thread, et les
 * écouteurs prévenus de chaque changement. Le serveur dit le palier de la simulation sur son thread, un client sa
 * qualité de rendu sur le sien : en solo, aucun changement n'est dit deux fois.
 */
public final class QualityNotices {

    private static volatile List<ListenerEntry<QualityListener>> listeners = List.of();
    private static volatile BooleanSupplier onClientThread = () -> false;
    private static volatile Supplier<QualityProfile> clientProfile;
    private static volatile ModQuality clientMods;
    /** Thread du serveur. */
    private static final QualityWatch SERVER = new QualityWatch(QualityDiff::simulation,
            QualityViews.server(0, -1, 0));
    /** Thread principal du client. */
    private static final QualityWatch CLIENT = new QualityWatch(QualityDiff::client, null);

    private QualityNotices() {}

    /**
     * Pose ce qu'un client sait de sa qualité.
     *
     * @param clientThread vrai sur le thread principal du client
     * @param profile la qualité de ce client ; lue sur ce thread seulement
     * @param mods les demandes des mods sur cette qualité
     */
    public static void installClient(BooleanSupplier clientThread, Supplier<QualityProfile> profile,
            ModQuality mods) {
        onClientThread = clientThread;
        clientProfile = profile;
        clientMods = mods;
    }

    /**
     * {@return la demande d'un mod sur la qualité de ce client ({@code AxionApi.forceQuality}, ADR-192 D10)}
     *
     * @throws IllegalStateException hors du thread principal d'un client
     */
    static QualityForceResult force(String modId, String subsystem, int level) {
        ModQuality mods = clientMods;
        if (mods == null || !onClientThread.getAsBoolean()) {
            throw new IllegalStateException("la qualité se force sur le thread principal d'un client");
        }
        return mods.force(modId, subsystem, level);
    }

    /**
     * Publie les écouteurs enregistrés.
     *
     * @param registered les écouteurs, dans l'ordre
     */
    static void publish(List<ListenerEntry<QualityListener>> registered) {
        listeners = List.copyOf(registered);
    }

    /** {@return les écouteurs de la qualité} */
    static List<ListenerEntry<QualityListener>> listeners() {
        return listeners;
    }

    /**
     * {@return la qualité telle que le thread appelant la voit}
     *
     * @throws IllegalStateException hors du thread principal d'un client et du thread du serveur
     */
    static QualityProfile profile() {
        Supplier<QualityProfile> client = clientProfile;
        if (client != null && onClientThread.getAsBoolean()) {
            return client.get();
        }
        AuthoritativeThread.require();
        return server(RuntimeAccess.get());
    }

    /**
     * Fin d'un tick du serveur : dit un changement de palier de la simulation.
     *
     * @param runtime le moteur
     */
    static void serverTick(AxionRuntime runtime) {
        if (listeners.isEmpty()) {
            return;
        }
        QualityProfile now = server(runtime);
        tell(SERVER.observe(now), now, false);
    }

    /** Le serveur s'arrête : le suivant repart du nominal. */
    static void serverStopped() {
        SERVER.reset();
    }

    /**
     * Fin d'un tick du client : dit un changement de sa qualité de rendu. Thread principal du client.
     */
    public static void clientTick() {
        Supplier<QualityProfile> client = clientProfile;
        if (client == null || listeners.isEmpty()) {
            return;
        }
        QualityProfile now = client.get();
        tell(CLIENT.observe(now), now, true);
    }

    private static QualityProfile server(AxionRuntime runtime) {
        return QualityViews.server(runtime.degradationLevel(), runtime.degradationP95Ns(),
                runtime.degradationBudgetNs());
    }

    private static void tell(Optional<String> change, QualityProfile now, boolean client) {
        if (change.isEmpty()) {
            return;
        }
        String cause = change.get();
        java.util.function.Consumer<QualityListener> notice = listener -> listener.changed(now, cause);
        if (client) {
            ContentListeners.notifyClient(listeners, notice, "un changement de qualité");
        } else {
            ContentListeners.notify(listeners, notice, "un changement de palier");
        }
    }
}
