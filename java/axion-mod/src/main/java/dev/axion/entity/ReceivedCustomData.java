package dev.axion.entity;

import dev.axion.api.assembly.CustomData;
import java.util.Arrays;
import java.util.Collections;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Les données d'une assembly chez le client (ADR-190 D3) : celles que le serveur a envoyées, telles que le dernier
 * message les donne, en lecture seule. Elles vivent avec l'entité : qui recommence à la suivre les reçoit de nouveau.
 *
 * <p>Sur le thread principal du client seulement.
 */
public final class ReceivedCustomData implements CustomData {

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]+");

    private final TreeMap<String, byte[]> entries = new TreeMap<>();

    /**
     * Prend ce que le serveur annonce d'un espace de noms.
     *
     * @param namespace l'espace de noms
     * @param value ses octets, gardés tels quels, ou {@code null} : il n'en a plus
     * @return vrai si cela change ce qui se lit
     */
    public boolean receive(String namespace, byte[] value) {
        checkNamespace(namespace);
        if (value == null) {
            return entries.remove(namespace) != null;
        }
        return !Arrays.equals(entries.put(namespace, value), value);
    }

    @Override
    public Set<String> namespaces() {
        return Collections.unmodifiableSortedSet(new TreeSet<>(entries.keySet()));
    }

    @Override
    public Optional<byte[]> get(String namespace) {
        checkNamespace(namespace);
        return Optional.ofNullable(entries.get(namespace)).map(byte[]::clone);
    }

    @Override
    public boolean put(String namespace, byte[] value) {
        checkNamespace(namespace);
        Objects.requireNonNull(value, "value");
        return false;
    }

    @Override
    public void remove(String namespace) {
        checkNamespace(namespace);
    }

    private static void checkNamespace(String namespace) {
        Objects.requireNonNull(namespace, "namespace");
        if (!NAMESPACE.matcher(namespace).matches()) {
            throw new IllegalArgumentException("espace de noms invalide, attendu [a-z0-9_.-]+ : " + namespace);
        }
    }
}
