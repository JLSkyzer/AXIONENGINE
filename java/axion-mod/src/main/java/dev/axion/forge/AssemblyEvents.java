package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.AssemblyListener;
import dev.axion.api.assembly.Contact;
import dev.axion.api.assembly.ContactListener;
import dev.axion.api.assembly.FluidContact;
import dev.axion.content.ContentRegistry.ListenerEntry;
import dev.axion.physics.PhysicsEvent;
import dev.axion.physics.PhysicsEventCodes;
import dev.axion.seat.VehicleInput;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Ce que les mods apprennent d'une assembly (ADR-187, CAP-11) : son apparition et sa disparition, ses chocs, et ce que
 * son conducteur commande. Au serveur, sur le thread autoritatif ; chaque écouteur est isolé (R-1770) par
 * {@link ContentListeners}.
 */
final class AssemblyEvents {

    /**
     * Les assemblies du serveur dont l'entrée est dite et pas encore la sortie : une sortie ne se dit qu'une fois, par
     * quelque voie qu'elle vienne (R-1777), et à la fermeture d'un monde ce sont elles qui restent à dire. Thread du
     * serveur.
     */
    private static final Set<AxionEntity> PRESENT = new LinkedHashSet<>();

    private AssemblyEvents() {}

    /**
     * Une assembly entre dans un monde (ADR-187 D1).
     *
     * @param assembly l'assembly
     * @param loaded vrai si elle est relue d'une sauvegarde, faux si elle apparaît
     */
    static void added(AxionEntity assembly, boolean loaded) {
        // La copie d'une assembly d'un autre monde : par un portail, Minecraft l'ajoute avant de retirer l'originale,
        // dont le départ se dit d'abord.
        AxionEntity left = assembly.takeOriginalElsewhere();
        if (left != null) {
            gone(left, AssemblyListener.Cause.LEFT_DIMENSION);
        }
        if (!PRESENT.add(assembly)) {
            return;
        }
        var listeners = ContentListeners.assemblyListeners();
        if (listeners.isEmpty()) {
            return;
        }
        Assembly view = ForgeAxionApi.view(assembly);
        AssemblyListener.Cause cause = loaded ? AssemblyListener.Cause.LOADED : AssemblyListener.Cause.CREATED;
        ContentListeners.notify(listeners, listener -> listener.added(view, cause), "l'apparition d'une assembly");
    }

    /**
     * Minecraft retire une assembly d'un monde (ADR-187 D1) : tronçon déchargé, tuée, retirée, partie.
     *
     * @param assembly l'assembly, sa raison de retrait posée, encore lisible
     */
    static void removed(AxionEntity assembly) {
        Entity.RemovalReason reason = assembly.getRemovalReason();
        if (reason != null) {
            gone(assembly, removalCause(reason));
        }
    }

    /**
     * Un monde se ferme sans que Minecraft en retire les entités : ses assemblies sont dites déchargées.
     *
     * @param level le monde
     */
    static void closed(Level level) {
        for (AxionEntity assembly : List.copyOf(PRESENT)) {
            if (assembly.level() == level) {
                gone(assembly, AssemblyListener.Cause.UNLOADED);
            }
        }
    }

    /**
     * Le serveur s'arrête : ses assemblies sont dites déchargées tant qu'elles se lisent entières, avant la dernière
     * sauvegarde du monde.
     */
    static void serverStopping() {
        for (AxionEntity assembly : List.copyOf(PRESENT)) {
            gone(assembly, AssemblyListener.Cause.UNLOADED);
        }
    }

    /** Le serveur est arrêté : rien n'en reste pour le suivant. */
    static void serverStopped() {
        PRESENT.clear();
    }

    private static void gone(AxionEntity assembly, AssemblyListener.Cause cause) {
        // Retirée avant l'appel : un écouteur qui retire l'assembly qu'on lui dit partie ne la fait pas redire.
        if (!PRESENT.remove(assembly)) {
            return;
        }
        var listeners = ContentListeners.assemblyListeners();
        if (listeners.isEmpty()) {
            return;
        }
        Assembly view = ForgeAxionApi.view(assembly);
        ContentListeners.notify(listeners, listener -> listener.removed(view, cause), "la disparition d'une assembly");
    }

    /**
     * Une assembly vient de changer d'échelle (ADR-189).
     *
     * @param assembly l'assembly, reliée à sa nouvelle variante
     * @param from le facteur d'instance qu'elle tenait
     * @param to le facteur d'instance qu'elle tient
     */
    static void scaled(AxionEntity assembly, double from, double to) {
        var listeners = ContentListeners.assemblyListeners();
        if (listeners.isEmpty()) {
            return;
        }
        Assembly view = ForgeAxionApi.view(assembly);
        ContentListeners.notify(listeners, listener -> listener.scaled(view, from, to),
                "le changement d'échelle d'une assembly");
    }

    /**
     * {@return ce qu'un corps fait du fluide entre deux ticks : {@link FluidContact.Kind#ENTERED} quand sa part immergée
     * passe de 0 à plus de 0, {@link FluidContact.Kind#LEFT} quand elle retombe à 0, {@code null} sinon} Une part inconnue
     * ({@code NaN}) compte pour 0.
     *
     * @param before la part immergée du tick d'avant
     * @param after la part immergée de ce tick
     */
    static FluidContact.Kind fluidEdge(float before, float after) {
        boolean wasWet = before > 0f;
        boolean isWet = after > 0f;
        return wasWet == isWet ? null : isWet ? FluidContact.Kind.ENTERED : FluidContact.Kind.LEFT;
    }

    /**
     * Un corps de l'assembly a touché un fluide ou l'a quitté (ADR-213 tranche 6, CAP-84) ; sans écouteur, ou sans
     * changement, rien n'est lu.
     *
     * @param assembly l'assembly
     * @param node le node racine du corps
     * @param before la part immergée du tick d'avant
     * @param after la part immergée de ce tick
     * @param position l'origine du corps, dans le monde
     * @param velocity sa vitesse, en m/s
     */
    static void fluidContact(AxionEntity assembly, int node, float before, float after, double[] position,
            float[] velocity) {
        FluidContact.Kind kind = fluidEdge(before, after);
        if (kind == null) {
            return;
        }
        var listeners = ContentListeners.assemblyListeners();
        if (listeners.isEmpty()) {
            return;
        }
        double speed = Math.sqrt((double) velocity[0] * velocity[0] + (double) velocity[1] * velocity[1]
                + (double) velocity[2] * velocity[2]);
        double density = assembly.fluidProbe().density(position[0], position[1], position[2]);
        FluidContact contact = new FluidContact(kind, node, new Vec3(position[0], position[1], position[2]), speed,
                velocity[1], kind == FluidContact.Kind.ENTERED ? after : 0.0, Double.isNaN(density) ? 0.0 : density);
        Assembly view = ForgeAxionApi.view(assembly);
        ContentListeners.notify(listeners, listener -> listener.fluidContact(view, contact),
                "le contact d'une assembly avec un fluide");
    }

    /**
     * {@return la cause de disparition que dit une raison de retrait de Minecraft}
     *
     * @param reason la raison
     */
    static AssemblyListener.Cause removalCause(Entity.RemovalReason reason) {
        return switch (reason) {
            case KILLED, DISCARDED -> AssemblyListener.Cause.DESTROYED;
            case UNLOADED_TO_CHUNK, UNLOADED_WITH_PLAYER -> AssemblyListener.Cause.UNLOADED;
            case CHANGED_DIMENSION -> AssemblyListener.Cause.LEFT_DIMENSION;
        };
    }

    /**
     * Les chocs d'un tick (ADR-187 D2) : un écouteur ne reçoit que ceux d'au moins l'impulsion qu'il déclare, jugée avant
     * qu'aucun objet soit créé ; sans écouteur, rien n'est lu.
     *
     * @param assemblies les assemblies dotées d'un corps
     * @param events les événements du tick, dans l'ordre du natif
     */
    static void contacts(AssemblyRuntime assemblies, List<PhysicsEvent> events) {
        var listeners = ContentListeners.contactListeners();
        if (listeners.isEmpty() || events.isEmpty()) {
            return;
        }
        double[] minimums = new double[listeners.size()];
        double lowest = Double.POSITIVE_INFINITY;
        for (int i = 0; i < minimums.length; i++) {
            ListenerEntry<ContactListener> entry = listeners.get(i);
            double minimum = ContentListeners.call(entry.listener(), entry.modId(), "l'impulsion minimale d'un écouteur",
                    entry.listener()::minimumImpulse, Double.POSITIVE_INFINITY);
            minimums[i] = Double.isNaN(minimum) ? Double.POSITIVE_INFINITY : Math.max(0.0, minimum);
            lowest = Math.min(lowest, minimums[i]);
        }
        for (PhysicsEvent event : events) {
            if (event.kind() != PhysicsEventCodes.Kind.CONTACT_IMPULSE || !(event.impulse() >= lowest)
                    || Float.isInfinite(event.impulse())) {
                continue;
            }
            boolean entity = (event.data() & PhysicsEventCodes.Data.CONTACT_OTHER_ENTITY) != 0
                    && event.assemblyBGeneration() == 0;
            // Le natif ordonne la paire comme le solveur : contre le décor, c'est parfois lui qui est en A. L'assembly est
            // alors en B, et le choc se dit de son côté : normale retournée — la vitesse d'approche, elle, ne change pas.
            boolean swapped = !entity && event.assemblyAGeneration() == 0 && event.assemblyBGeneration() != 0;
            int firstIndex = swapped ? event.assemblyBIndex() : event.assemblyAIndex();
            int firstGeneration = swapped ? event.assemblyBGeneration() : event.assemblyAGeneration();
            AxionEntity first = assemblies.assembly(firstIndex, firstGeneration);
            if (first == null) {
                continue;
            }
            AxionEntity second = entity || swapped ? null
                    : assemblies.assembly(event.assemblyBIndex(), event.assemblyBGeneration());
            if (!entity && !swapped && event.assemblyBGeneration() != 0 && second == null) {
                continue;
            }
            Entity touched = entity ? first.level().getEntity(event.assemblyBIndex()) : null;
            if (entity && touched == null) {
                continue;
            }
            Vec3 point = new Vec3(event.point()[0], event.point()[1], event.point()[2]);
            Vec3 normal = new Vec3(event.normal()[0], event.normal()[1], event.normal()[2]);
            if (swapped) {
                normal = normal.scale(-1.0);
            }
            Assembly viewFirst = ForgeAxionApi.view(first);
            Assembly viewSecond = second == null ? null : ForgeAxionApi.view(second);
            Contact seenByFirst = new Contact(
                    entity ? Contact.Kind.ENTITY : second == null ? Contact.Kind.WORLD : Contact.Kind.ASSEMBLY,
                    viewSecond, touched, point, normal, event.impulse(), event.relativeVelocity(),
                    swapped ? event.nodeB() : event.nodeA(), second == null ? 0 : event.nodeB());
            tell(listeners, minimums, event.impulse(), viewFirst, seenByFirst);
            if (second != null) {
                Contact seenBySecond = new Contact(Contact.Kind.ASSEMBLY, viewFirst, null, point, normal.scale(-1.0),
                        event.impulse(), event.relativeVelocity(), event.nodeB(), event.nodeA());
                tell(listeners, minimums, event.impulse(), viewSecond, seenBySecond);
            }
        }
    }

    private static void tell(List<ListenerEntry<ContactListener>> listeners, double[] minimums, double impulse,
            Assembly assembly, Contact contact) {
        List<ListenerEntry<ContactListener>> interested = new ArrayList<>(listeners.size());
        for (int i = 0; i < minimums.length; i++) {
            if (impulse >= minimums[i]) {
                interested.add(listeners.get(i));
            }
        }
        ContentListeners.notify(interested, listener -> listener.contact(assembly, contact), "un choc d'assembly");
    }

    /**
     * L'entrée que le serveur applique au siège conducteur vient de changer (ADR-187 D3).
     *
     * @param assembly l'assembly
     * @param seat le rang du siège conducteur
     * @param input la nouvelle entrée
     */
    static void driverInput(AxionEntity assembly, int seat, VehicleInput input) {
        var listeners = ContentListeners.driverInputListeners();
        if (listeners.isEmpty()) {
            return;
        }
        ServerPlayer driver = null;
        for (Entity passenger : assembly.getPassengers()) {
            if (passenger instanceof ServerPlayer player && assembly.seatOf(player) == seat) {
                driver = player;
                break;
            }
        }
        if (driver == null) {
            return;
        }
        Assembly view = ForgeAxionApi.view(assembly);
        ServerPlayer at = driver;
        dev.axion.api.vehicle.DriverInput seen = input.toApi();
        ContentListeners.notify(listeners, listener -> listener.driverInput(view, at, seen),
                "les commandes d'un conducteur");
    }
}
