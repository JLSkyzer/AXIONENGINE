package dev.axion.diag;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Les textes du diagnostic (ADR-192 D11) : une clé de la table de langue d'AXION et ses arguments. Chez le joueur,
 * l'overlay et {@code /axion render quality} lisent la langue du jeu ; les journaux, l'API et l'archive de diagnostic
 * restent en français ({@link #FRENCH}). Les arguments sont des textes ou des nombres déjà formés : seuls
 * {@code %s} et {@code %n$s} se lisent, comme dans Minecraft.
 */
@FunctionalInterface
public interface Texts {

    /** Le français, lu de la table livrée avec le mod. */
    Texts FRENCH = Texts.of("fr_fr");

    /**
     * {@return le texte d'une clé, ses arguments posés}
     *
     * @param key la clé, comme {@code axion.diag.overlay.tps}
     * @param arguments ses arguments, dans l'ordre
     */
    String get(String key, Object... arguments);

    /**
     * {@return les textes d'une table de langue livrée avec le mod} Une clé qu'elle n'a pas se refuse : mieux vaut un
     * essai rouge qu'une clé affichée au joueur.
     *
     * @param language le nom de la table, comme {@code fr_fr}
     * @throws IllegalStateException si la table manque
     */
    static Texts of(String language) {
        String path = "/assets/axion/lang/" + language + ".json";
        Map<String, String> table = new HashMap<>();
        try (InputStream stream = Texts.class.getResourceAsStream(path)) {
            if (stream == null) {
                throw new IllegalStateException("table de langue absente : " + path);
            }
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                JsonObject read = JsonParser.parseReader(reader).getAsJsonObject();
                read.entrySet().forEach(entry -> table.put(entry.getKey(), entry.getValue().getAsString()));
            }
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
        return (key, arguments) -> {
            String pattern = table.get(key);
            if (pattern == null) {
                throw new IllegalArgumentException("texte absent de " + path + " : " + key);
            }
            return String.format(Locale.ROOT, pattern, arguments);
        };
    }
}
