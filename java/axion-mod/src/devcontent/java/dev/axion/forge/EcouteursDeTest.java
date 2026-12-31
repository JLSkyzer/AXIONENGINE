package dev.axion.forge;

import dev.axion.api.assembly.AssemblyListener;
import dev.axion.api.assembly.CarryListener;
import dev.axion.api.assembly.ContactListener;
import dev.axion.api.assembly.ContentEventListener;
import dev.axion.api.assembly.DriverInputListener;
import dev.axion.api.assembly.InteractionListener;
import dev.axion.api.assembly.SeatListener;
import dev.axion.api.attach.AttachmentListener;
import dev.axion.api.damage.DamageListener;
import dev.axion.api.vehicle.LegListener;
import dev.axion.api.vehicle.RailListener;
import dev.axion.content.ContentRegistry.AttachmentListenerEntry;
import dev.axion.content.ContentRegistry.ListenerEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Les listes d'écouteurs où un essai ajoute les siens le temps de sa séquence. Les essais d'un lot tournent ensemble : celui
 * qui remet la liste lue à son départ efface l'écouteur qu'un autre a ajouté entre-temps. Chacun ajoute et retire donc les
 * siens, et eux seuls, sur la liste du moment ; {@code EcouteursDesEssaisTest} refuse tout autre chemin.
 */
final class EcouteursDeTest {

    static final Liste<ContentEventListener> EVENEMENTS = new Liste<>(ContentListeners::events, ContentListeners::publishEvents);
    static final Liste<SeatListener> SIEGES = new Liste<>(ContentListeners::seats,
            sieges -> ContentListeners.publish(sieges, ContentListeners.interactions()));
    static final Liste<InteractionListener> INTERACTIONS = new Liste<>(ContentListeners::interactions,
            interactions -> ContentListeners.publish(ContentListeners.seats(), interactions));
    static final Liste<AssemblyListener> ASSEMBLIES =
            new Liste<>(ContentListeners::assemblyListeners, ContentListeners::publishAssembly);
    static final Liste<ContactListener> CHOCS = new Liste<>(ContentListeners::contactListeners, ContentListeners::publishContacts);
    static final Liste<DriverInputListener> CONDUITE =
            new Liste<>(ContentListeners::driverInputListeners, ContentListeners::publishDriverInputs);
    static final Liste<CarryListener> PORTAGE = new Liste<>(ContentListeners::carriers, ContentListeners::publishCarry);
    static final Liste<DamageListener> DOMMAGES = new Liste<>(ContentListeners::damageListeners, ContentListeners::publishDamage);
    static final Liste<LegListener> PATTES = new Liste<>(ContentListeners::legListeners, ContentListeners::publishLegs);
    static final Liste<RailListener> RAILS = new Liste<>(ContentListeners::railListeners, ContentListeners::publishRails);
    static final Liste<AttachmentListener> ATTACHES = new Liste<>(
            () -> AttachmentRuntime.publishedListeners().stream()
                    .map(entree -> new ListenerEntry<>(entree.modId(), entree.listener())).toList(),
            attaches -> AttachmentRuntime.publishListeners(attaches.stream()
                    .map(entree -> new AttachmentListenerEntry(entree.modId(), entree.listener())).toList()));

    private EcouteursDeTest() {}

    /**
     * Une liste d'écouteurs publiée. Lire, changer et publier se font d'un bloc, sous le verrou de {@link ContentListeners}.
     *
     * @param <L> la sorte d'écouteur
     * @param duMoment la liste publiée à cet instant
     * @param publier ce qui la remplace
     */
    record Liste<L>(Supplier<List<ListenerEntry<L>>> duMoment, Consumer<List<ListenerEntry<L>>> publier) {

        /**
         * Ajoute ces écouteurs après ceux que la liste tient à cet instant.
         *
         * @param miens les écouteurs de l'essai, dans l'ordre
         */
        @SafeVarargs
        final void ajouter(L... miens) {
            synchronized (ContentListeners.class) {
                List<ListenerEntry<L>> avec = new ArrayList<>(duMoment.get());
                for (L mien : miens) {
                    avec.add(new ListenerEntry<>("essai", mien));
                }
                publier.accept(avec);
            }
        }

        /**
         * Retire ces écouteurs, et eux seuls, de la liste du moment.
         *
         * @param miens les écouteurs de l'essai qui finit
         */
        @SafeVarargs
        final void retirer(L... miens) {
            synchronized (ContentListeners.class) {
                List<ListenerEntry<L>> sans = new ArrayList<>(duMoment.get());
                for (L mien : miens) {
                    sans.removeIf(entree -> entree.listener() == mien);
                }
                publier.accept(sans);
            }
        }
    }
}
