package dev.axion.world;

import dev.axion.physics.SimCommandStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Le relief des chunks chargés, que le natif lit pour l'échelle des distances (ADR-207 D5, précision du 2026-12-17,
 * A178) : pour chaque chunk chargé d'une dimension où une échelle est en vigueur, une colonne, la boîte de ses 16 × 16
 * blocs du bas du monde au-dessus de son plus haut bloc qui arrête le mouvement, fluides exclus.
 *
 * <p>Les tuiles de collision ne couvrent que {@code world.tile_radius} sections autour d'une assembly : sans le relief, un
 * sol à quelques centaines de blocs sous un engin ne comptait pas, et l'échelle d'un engin proche du sol au sens de
 * {@code near} était entière. Une colonne est <b>prudente</b> : elle contient tout le sol du chunk, si bien qu'un engin la
 * juge proche plus tôt, jamais plus tard. Un chunk non chargé n'a pas de colonne : on ne sait rien de lui.
 *
 * <p>La table suit les chunks chargés de toutes les dimensions, toujours (le serveur charge ses chunks d'apparition avant
 * que la simulation ne démarre) ; elle n'envoie le relief que d'une dimension dont l'échelle est en vigueur, entier quand
 * elle le devient ou qu'une session native neuve l'attend, puis seulement ce qui change. Logique pure, sans Forge : la
 * lecture d'un chunk passe par un {@link Reader}. Synchronisée : les événements de chunk peuvent venir d'un autre thread
 * que celui qui encode.
 */
public final class TerrainColumnTable {

    /** Lit la colonne d'un chunk. */
    @FunctionalInterface
    public interface Reader {

        /**
         * {@return la colonne du chunk, {@code {bas, dessus}} en blocs, dessus exclu, un dessus qui ne dépasse pas le bas
         * pour un chunk vide ; {@code null} si le chunk n'est pas chargé}
         *
         * @param dimension la dimension ({@link DimensionId})
         * @param chunkX l'abscisse du chunk
         * @param chunkZ l'ordonnée du chunk
         */
        int[] column(long dimension, int chunkX, int chunkZ);
    }

    /** Une colonne vide, dans {@link #sent}. */
    private static final long EMPTY = Long.MIN_VALUE;

    private final Map<Long, LinkedHashSet<Long>> loaded = new HashMap<>();
    private final Map<Long, LinkedHashSet<Long>> dirty = new HashMap<>();
    private final Map<Long, Map<Long, Long>> sent = new HashMap<>();
    private final Set<Long> active = new HashSet<>();
    private final Map<Long, Integer> cursors = new HashMap<>();

    private static long pack(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    private static int chunkX(long packed) {
        return (int) (packed >> 32);
    }

    private static int chunkZ(long packed) {
        return (int) packed;
    }

    /**
     * Un chunk vient d'être chargé.
     *
     * @param dimension sa dimension
     * @param chunkX son abscisse
     * @param chunkZ son ordonnée
     */
    public synchronized void loaded(long dimension, int chunkX, int chunkZ) {
        long chunk = pack(chunkX, chunkZ);
        loaded.computeIfAbsent(dimension, d -> new LinkedHashSet<>()).add(chunk);
        markDirty(dimension, chunk);
    }

    /**
     * Un chunk vient d'être déchargé : sa colonne se retire.
     *
     * @param dimension sa dimension
     * @param chunkX son abscisse
     * @param chunkZ son ordonnée
     */
    public synchronized void unloaded(long dimension, int chunkX, int chunkZ) {
        long chunk = pack(chunkX, chunkZ);
        LinkedHashSet<Long> chunks = loaded.get(dimension);
        if (chunks != null) {
            chunks.remove(chunk);
        }
        markDirty(dimension, chunk);
    }

    /**
     * Un bloc d'un chunk a changé : sa colonne se relit au prochain encodage.
     *
     * @param dimension sa dimension
     * @param chunkX son abscisse
     * @param chunkZ son ordonnée
     */
    public synchronized void changed(long dimension, int chunkX, int chunkZ) {
        long chunk = pack(chunkX, chunkZ);
        LinkedHashSet<Long> chunks = loaded.get(dimension);
        if (chunks != null && chunks.contains(chunk)) {
            markDirty(dimension, chunk);
        }
    }

    /**
     * Fait relire, au prochain encodage, au plus {@code budget} chunks chargés d'une dimension, chacun à son tour : ce qui
     * n'avertit de rien (un client ne reçoit aucun événement de bloc) finit ainsi par se voir.
     *
     * @param dimension la dimension
     * @param budget le nombre de chunks
     */
    public synchronized void refresh(long dimension, int budget) {
        LinkedHashSet<Long> chunks = loaded.get(dimension);
        if (chunks == null || chunks.isEmpty() || !active.contains(dimension) || budget <= 0) {
            return;
        }
        int start = cursors.getOrDefault(dimension, 0) % chunks.size();
        List<Long> order = new ArrayList<>(chunks);
        int count = Math.min(budget, order.size());
        for (int i = 0; i < count; i++) {
            markDirty(dimension, order.get((start + i) % order.size()));
        }
        cursors.put(dimension, (start + count) % order.size());
    }

    /**
     * Oublie une dimension : son niveau est déchargé. Ce qui en avait été envoyé se retire au prochain encodage.
     *
     * @param dimension la dimension
     */
    public synchronized void forget(long dimension) {
        loaded.remove(dimension);
        dirty.remove(dimension);
        cursors.remove(dimension);
        Map<Long, Long> was = sent.get(dimension);
        if (was != null) {
            dirty.put(dimension, new LinkedHashSet<>(was.keySet()));
        }
    }

    /** Une session native neuve n'a rien reçu : tout le relief des dimensions à l'échelle repart, entier. */
    public synchronized void markChanged() {
        active.clear();
        sent.clear();
        dirty.clear();
    }

    /** {@return le nombre de chunks chargés suivis dans une dimension} @param dimension la dimension */
    public synchronized int loadedCount(long dimension) {
        LinkedHashSet<Long> chunks = loaded.get(dimension);
        return chunks == null ? 0 : chunks.size();
    }

    /** {@return le nombre de colonnes que le natif tient pour une dimension} @param dimension la dimension */
    public synchronized int sentCount(long dimension) {
        Map<Long, Long> was = sent.get(dimension);
        return was == null ? 0 : was.size();
    }

    /**
     * {@return vrai si un encodage aurait quelque chose à écrire : une dimension qui passe à l'échelle ou la quitte, une
     * colonne à relire}
     *
     * @param scaled les dimensions dont une échelle est en vigueur
     */
    public synchronized boolean pending(Set<Long> scaled) {
        if (!active.equals(scaled)) {
            return true;
        }
        for (Long dimension : active) {
            Set<Long> chunks = dirty.get(dimension);
            if (chunks != null && !chunks.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void markDirty(long dimension, long chunk) {
        if (active.contains(dimension)) {
            dirty.computeIfAbsent(dimension, d -> new LinkedHashSet<>()).add(chunk);
        }
    }

    /**
     * Écrit ce que le natif doit apprendre : le relief entier d'une dimension qui passe à l'échelle (son relief retiré
     * d'abord), son retrait quand elle n'y est plus, et pour les autres les colonnes qui ont changé.
     *
     * @param stream le flux du tick
     * @param scaled les dimensions dont une échelle est en vigueur
     * @param reader ce qui lit la colonne d'un chunk
     */
    public synchronized void encode(SimCommandStream stream, Set<Long> scaled, Reader reader) {
        for (Long dimension : new TreeSet<>(active)) {
            if (!scaled.contains(dimension)) {
                stream.setTerrainColumns(dimension, true, new int[0]);
                active.remove(dimension);
                sent.remove(dimension);
                dirty.remove(dimension);
            }
        }
        for (Long dimension : new TreeSet<>(scaled)) {
            boolean fresh = active.add(dimension);
            Map<Long, Long> was = sent.computeIfAbsent(dimension, d -> new HashMap<>());
            Set<Long> chunks;
            if (fresh) {
                was.clear();
                chunks = new LinkedHashSet<>(loaded.getOrDefault(dimension, new LinkedHashSet<>()));
                dirty.remove(dimension);
            } else {
                chunks = dirty.remove(dimension);
                if (chunks == null) {
                    continue;
                }
            }
            LinkedHashSet<Long> present = loaded.get(dimension);
            int[] out = new int[chunks.size() * 4];
            int written = 0;
            for (Iterator<Long> it = chunks.iterator(); it.hasNext(); ) {
                long chunk = it.next();
                int x = chunkX(chunk);
                int z = chunkZ(chunk);
                int[] column = present != null && present.contains(chunk) ? reader.column(dimension, x, z) : null;
                long value = column == null || column[1] <= column[0]
                        ? EMPTY : ((long) column[0] << 32) | (column[1] & 0xFFFFFFFFL);
                Long previous = was.get(chunk);
                if (value == EMPTY) {
                    if (previous == null) {
                        continue;
                    }
                    was.remove(chunk);
                    out[written++] = x;
                    out[written++] = z;
                    out[written++] = 0;
                    out[written++] = 0;
                } else if (previous == null || previous != value) {
                    was.put(chunk, value);
                    out[written++] = x;
                    out[written++] = z;
                    out[written++] = column[0];
                    out[written++] = column[1];
                }
            }
            if (fresh || written > 0) {
                stream.setTerrainColumns(dimension, fresh, java.util.Arrays.copyOf(out, written));
            }
        }
    }
}
