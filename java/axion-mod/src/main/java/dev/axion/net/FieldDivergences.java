package dev.axion.net;

import java.util.HashMap;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Les écarts de champ qu'un client voit corriger (§31.4, overlay {@code network}) : une région dont l'instantané du serveur change
 * l'empreinte sans changer le dernier impact. Les deux côtés avaient compté les mêmes chocs et n'en tiraient pas la même tôle : c'est
 * la règle par laquelle le serveur juge lui-même ({@link DeformSync}). Une région qu'il manquait, ou en retard d'un impact, n'en est pas
 * une.
 *
 * <p>Logique pure, un seul thread. Celui qui l'appelle ne le fait que l'overlay allumé (R-2280).
 */
public final class FieldDivergences {

    /**
     * Ce qui a été corrigé sur un engin depuis que l'overlay est allumé.
     *
     * @param count les écarts vus, une région comptant à chaque fois
     * @param regions les régions touchées, rangs croissants
     */
    public record View(int count, SortedSet<Integer> regions) {}

    private final Map<Integer, View> byEngine = new HashMap<>();

    /**
     * Compare un champ avant et après un instantané du serveur.
     *
     * @param handle l'engin
     * @param before son bloc d'empreintes avant, {@code null} s'il n'en avait pas
     * @param after son bloc d'empreintes après, {@code null} s'il n'en a pas
     * @return le nombre de régions que l'instantané a démenties
     */
    public int compare(int handle, byte[] before, byte[] after) {
        if (before == null || after == null) {
            return 0;
        }
        SortedSet<Integer> wrong = new TreeSet<>();
        try {
            SortedMap<Integer, DeformDigests.Digest> held = DeformDigests.read(before);
            DeformDigests.read(after).forEach((region, told) -> {
                DeformDigests.Digest own = held.get(region);
                if (own != null && own.lastSeq() == told.lastSeq() && own.digest() != told.digest()) {
                    wrong.add(region);
                }
            });
        } catch (MalformedPacketException unreadable) {
            return 0;
        }
        if (!wrong.isEmpty()) {
            int count = wrong.size();
            View seen = byEngine.get(handle);
            if (seen != null) {
                count += seen.count();
                wrong.addAll(seen.regions());
            }
            byEngine.put(handle, new View(count, wrong));
            return seen == null ? count : count - seen.count();
        }
        return 0;
    }

    /** {@return ce qui a été corrigé sur un engin, {@code null} si rien ne l'a été} */
    public View of(int handle) {
        return byEngine.get(handle);
    }

    /** Oublie un engin. */
    public void forget(int handle) {
        byEngine.remove(handle);
    }

    /** Oublie tout : la connexion se ferme, ou l'overlay s'éteint. */
    public void clear() {
        byEngine.clear();
    }
}
