package dev.axion.diag;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Les erreurs {@code E-xxxx} récentes d'AXION (ADR-191 D2, R-442) — logique pure, sans Forge. Bornée à
 * {@link #CAPACITY} : les plus anciennes partent d'abord. Rien n'est écrit sur disque ni envoyé (R-440).
 */
public final class ErrorHistory {

    /** Nombre d'erreurs gardées (ADR-191 D2). */
    public static final int CAPACITY = 500;

    /** L'historique du processus, que {@link LogCapture} remplit. */
    public static final ErrorHistory GLOBAL = new ErrorHistory(CAPACITY);

    private static final Pattern CODE = Pattern.compile("\\bE-\\d{4}\\b");

    /**
     * Une erreur gardée.
     *
     * @param time son heure
     * @param code son code
     * @param message sa ligne
     * @param modId le mod en cause, s'il est connu
     */
    public record Entry(Instant time, String code, String message, Optional<String> modId) {}

    private final int capacity;
    private final ArrayDeque<Entry> entries = new ArrayDeque<>();

    ErrorHistory(int capacity) {
        this.capacity = capacity;
    }

    /** {@return le premier code {@code E-xxxx} du texte, vide s'il n'en porte pas} */
    public static Optional<String> codeIn(String text) {
        Matcher found = CODE.matcher(Objects.requireNonNull(text, "text"));
        return found.find() ? Optional.of(found.group()) : Optional.empty();
    }

    /**
     * Garde une ligne de journal si elle porte un code.
     *
     * @param time son heure
     * @param message la ligne
     * @param modId le mod en cause, {@code null} ou vide s'il n'est pas connu
     */
    public void record(Instant time, String message, String modId) {
        Optional<String> code = codeIn(message);
        if (code.isEmpty()) {
            return;
        }
        Entry entry = new Entry(time, code.get(), message,
                Optional.ofNullable(modId).filter(mod -> !mod.isBlank()));
        synchronized (this) {
            while (entries.size() >= capacity) {
                entries.removeFirst();
            }
            entries.addLast(entry);
        }
    }

    /** {@return une copie des erreurs gardées, la plus ancienne d'abord} */
    public synchronized List<Entry> recent() {
        return List.copyOf(entries);
    }
}
