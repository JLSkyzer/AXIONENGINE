package dev.axion.forge;

import dev.axion.api.assembly.ContentEventListener;
import dev.axion.api.assembly.SeatListener;
import dev.axion.content.ContentRegistry.ListenerEntry;
import java.util.ArrayList;
import java.util.List;

/**
 * Les écouteurs d'événements de contenu qu'un essai ajoute le temps de sa séquence. Les essais tournent ensemble : un
 * essai qui republie la liste qu'il avait lue à son départ efface l'écouteur qu'un autre a ajouté entre-temps. Ajout et
 * retrait se font donc sur la liste du moment, sous le verrou de {@link ContentListeners}.
 */
final class EcouteursDeTest {

    private EcouteursDeTest() {}

    /**
     * {@return la liste donnée sans les écouteurs nommés} Un essai qui finit publie cela, de la liste du moment : la liste
     * lue à son départ effacerait les écouteurs que ses voisins ont ajoutés depuis.
     *
     * @param <L> la sorte d'écouteur
     * @param duMoment la liste publiée à cet instant
     * @param miens les écouteurs de l'essai qui finit
     */
    @SafeVarargs
    static <L> List<ListenerEntry<L>> sans(List<ListenerEntry<L>> duMoment, L... miens) {
        List<ListenerEntry<L>> restants = new ArrayList<>(duMoment);
        restants.removeIf(entree -> {
            for (L mien : miens) {
                if (entree.listener() == mien) {
                    return true;
                }
            }
            return false;
        });
        return restants;
    }

    /**
     * Ajoute un écouteur à ceux que la liste tient à cet instant.
     *
     * @param ecoute l'écouteur
     */
    static void ecouter(ContentEventListener ecoute) {
        synchronized (ContentListeners.class) {
            List<ListenerEntry<ContentEventListener>> avec = new ArrayList<>(ContentListeners.events());
            avec.add(new ListenerEntry<>("essai", ecoute));
            ContentListeners.publishEvents(avec);
        }
    }

    /**
     * Retire cet écouteur, et lui seul, de la liste du moment.
     *
     * @param ecoute l'écouteur
     */
    static void oublier(ContentEventListener ecoute) {
        synchronized (ContentListeners.class) {
            List<ListenerEntry<ContentEventListener>> sans = new ArrayList<>(ContentListeners.events());
            sans.removeIf(entree -> entree.listener() == ecoute);
            ContentListeners.publishEvents(sans);
        }
    }

    /**
     * Ajoute un écouteur de sièges à ceux que la liste tient à cet instant ; les écouteurs d'interactions restent.
     *
     * @param ecoute l'écouteur
     */
    static void ecouterSieges(SeatListener ecoute) {
        synchronized (ContentListeners.class) {
            List<ListenerEntry<SeatListener>> avec = new ArrayList<>(ContentListeners.seats());
            avec.add(new ListenerEntry<>("essai", ecoute));
            ContentListeners.publish(avec, ContentListeners.interactions());
        }
    }

    /**
     * Retire cet écouteur de sièges, et lui seul, de la liste du moment.
     *
     * @param ecoute l'écouteur
     */
    static void oublierSieges(SeatListener ecoute) {
        synchronized (ContentListeners.class) {
            List<ListenerEntry<SeatListener>> sans = new ArrayList<>(ContentListeners.seats());
            sans.removeIf(entree -> entree.listener() == ecoute);
            ContentListeners.publish(sans, ContentListeners.interactions());
        }
    }

    /**
     * Ajoute un écouteur de pattes à ceux que la liste tient à cet instant.
     *
     * @param ecoute l'écouteur
     */
    static void ecouterPattes(dev.axion.api.vehicle.LegListener ecoute) {
        synchronized (ContentListeners.class) {
            List<ListenerEntry<dev.axion.api.vehicle.LegListener>> avec = new ArrayList<>(ContentListeners.legListeners());
            avec.add(new ListenerEntry<>("essai", ecoute));
            ContentListeners.publishLegs(avec);
        }
    }

    /**
     * Retire cet écouteur de pattes, et lui seul, de la liste du moment.
     *
     * @param ecoute l'écouteur
     */
    static void oublierPattes(dev.axion.api.vehicle.LegListener ecoute) {
        synchronized (ContentListeners.class) {
            List<ListenerEntry<dev.axion.api.vehicle.LegListener>> sans = new ArrayList<>(ContentListeners.legListeners());
            sans.removeIf(entree -> entree.listener() == ecoute);
            ContentListeners.publishLegs(sans);
        }
    }
}
