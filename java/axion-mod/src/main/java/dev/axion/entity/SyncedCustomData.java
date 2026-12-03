package dev.axion.entity;

import dev.axion.api.assembly.CustomData;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/**
 * La table d'une assembly vue par un mod au serveur, quand certains espaces de noms partent aux clients (ADR-190 D3) :
 * l'écriture d'un de ceux-là au-delà de {@code net.max_synced_custom_bytes} est refusée sans rien changer, et chaque
 * écriture ou retrait qui a lieu se signale. Les autres espaces de noms passent tels quels.
 *
 * <p>Sur le thread autoritatif seulement.
 */
public final class SyncedCustomData implements CustomData {

    private final CustomData table;
    private final Predicate<String> synced;
    private final IntSupplier maxBytes;
    private final Consumer<String> changed;

    /**
     * @param table la table persistée de l'assembly
     * @param synced les espaces de noms qui partent aux clients
     * @param maxBytes {@code net.max_synced_custom_bytes}, lu à chaque écriture
     * @param changed prévenu d'un espace de noms envoyé qui vient d'être écrit ou retiré
     */
    public SyncedCustomData(CustomData table, Predicate<String> synced, IntSupplier maxBytes, Consumer<String> changed) {
        this.table = Objects.requireNonNull(table, "table");
        this.synced = Objects.requireNonNull(synced, "synced");
        this.maxBytes = Objects.requireNonNull(maxBytes, "maxBytes");
        this.changed = Objects.requireNonNull(changed, "changed");
    }

    /**
     * {@return ce qui d'un espace de noms part aux clients : sa valeur, ou vide s'il n'en a pas ou si elle dépasse le
     * plafond — relue au-delà d'un plafond baissé depuis, elle reste dans la sauvegarde sans partir}
     *
     * @param table la table
     * @param namespace l'espace de noms
     * @param maxBytes le plafond d'envoi
     */
    public static Optional<byte[]> sendable(CustomData table, String namespace, int maxBytes) {
        return table.get(namespace).filter(value -> value.length <= maxBytes);
    }

    @Override
    public Set<String> namespaces() {
        return table.namespaces();
    }

    @Override
    public Optional<byte[]> get(String namespace) {
        return table.get(namespace);
    }

    @Override
    public boolean put(String namespace, byte[] value) {
        Objects.requireNonNull(value, "value");
        table.get(namespace);
        boolean sent = synced.test(namespace);
        if (sent && value.length > maxBytes.getAsInt()) {
            return false;
        }
        if (!table.put(namespace, value)) {
            return false;
        }
        if (sent) {
            changed.accept(namespace);
        }
        return true;
    }

    @Override
    public void remove(String namespace) {
        boolean present = table.get(namespace).isPresent();
        table.remove(namespace);
        if (present && synced.test(namespace) && table.get(namespace).isEmpty()) {
            changed.accept(namespace);
        }
    }
}
