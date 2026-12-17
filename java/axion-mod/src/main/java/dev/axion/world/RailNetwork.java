package dev.axion.world;

import dev.axion.physics.SimCommandStream;
import dev.axion.world.RailBlockPaths.Path;
import dev.axion.world.RailBlockPaths.Placed;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Les voies du monde que le natif tient (ADR-218 D2) : les rails des sections tenues, raccordés en voies
 * ({@link RailBlockPaths}), et ce qui en part à chaque tick.
 *
 * <p>Logique <b>pure</b>, sans Forge : la source des rails et le pilotage du tick viennent de
 * {@link WorldTileService}. Une section relue avec d'autres rails rend sa dimension à recalculer ; au
 * {@link #emit}, ses voies se recalculent entières, et seules celles qui ont changé partent : chaque voie disparue est
 * retirée ({@code REMOVE_RAIL_TRACK}) avant que les nouvelles soient posées ({@code SET_RAIL_TRACK}), sous un
 * identifiant neuf. Une voie identique garde le sien : le bogie qui y roule n'en sait rien. Les identifiants ne
 * reviennent jamais dans une dimension ; chaque côté numérote les siens, le natif retrouve une voie par sa géométrie.
 *
 * <p>La voie ne charge aucun chunk (R-640) : une section non tenue n'apporte rien, et une voie s'arrête à son bord.
 */
public final class RailNetwork {

    /** Les rails tenus de chaque section, par dimension puis section. */
    private final Map<Long, Map<WorldTilePlanner.SectionKey, List<Placed>>> sections = new HashMap<>();

    /** Les voies envoyées de chaque dimension, par identifiant. */
    private final Map<Long, Map<Integer, Path>> sent = new HashMap<>();

    /** Le prochain identifiant de chaque dimension. */
    private final Map<Long, Integer> next = new HashMap<>();

    /** Les dimensions à recalculer au prochain {@link #emit}, dans leur ordre. */
    private final TreeMap<Long, Boolean> dirty = new TreeMap<>();

    /**
     * Les rails d'une section tenue ; une liste vide l'oublie. Rien ne change si ce sont les mêmes.
     *
     * @param dimension la dimension
     * @param sectionX la section, en x
     * @param sectionY la section, en y
     * @param sectionZ la section, en z
     * @param rails ses blocs de rail
     */
    public void setSection(long dimension, int sectionX, int sectionY, int sectionZ, List<Placed> rails) {
        WorldTilePlanner.SectionKey key = new WorldTilePlanner.SectionKey(dimension, sectionX, sectionY, sectionZ);
        Map<WorldTilePlanner.SectionKey, List<Placed>> held = sections.computeIfAbsent(dimension, d -> new HashMap<>());
        List<Placed> sorted = new ArrayList<>(rails);
        sorted.sort(Comparator.comparingInt(Placed::x).thenComparingInt(Placed::y).thenComparingInt(Placed::z));
        List<Placed> before = held.get(key);
        if (sorted.isEmpty()) {
            if (before != null) {
                held.remove(key);
                dirty.put(dimension, true);
            }
            return;
        }
        if (!sorted.equals(before)) {
            held.put(key, List.copyOf(sorted));
            dirty.put(dimension, true);
        }
    }

    /**
     * Oublie les rails d'une section libérée.
     *
     * @param dimension la dimension
     * @param sectionX la section, en x
     * @param sectionY la section, en y
     * @param sectionZ la section, en z
     */
    public void removeSection(long dimension, int sectionX, int sectionY, int sectionZ) {
        setSection(dimension, sectionX, sectionY, sectionZ, List.of());
    }

    /**
     * Recalcule les voies des dimensions changées et écrit ce qui a changé : les retraits, puis les poses.
     *
     * @param stream le flux de commandes du tick
     */
    public void emit(SimCommandStream stream) {
        while (!dirty.isEmpty()) {
            long dimension = dirty.pollFirstEntry().getKey();
            List<Placed> rails = new ArrayList<>();
            sections.getOrDefault(dimension, Map.of()).values().forEach(rails::addAll);
            List<Path> paths = RailBlockPaths.paths(rails);
            Map<Integer, Path> before = sent.computeIfAbsent(dimension, d -> new LinkedHashMap<>());
            Map<Path, Integer> kept = new HashMap<>();
            before.forEach((id, path) -> kept.put(path, id));
            Map<Integer, Path> after = new LinkedHashMap<>();
            List<Path> added = new ArrayList<>();
            for (Path path : paths) {
                Integer id = kept.remove(path);
                if (id != null) {
                    after.put(id, path);
                } else {
                    added.add(path);
                }
            }
            kept.values().stream().sorted().forEach(id -> stream.removeRailTrack(dimension, id));
            for (Path path : added) {
                int id = next.merge(dimension, 1, Integer::sum);
                stream.setRailTrack(dimension, id, path);
                after.put(id, path);
            }
            if (after.isEmpty()) {
                sent.remove(dimension);
            } else {
                sent.put(dimension, after);
            }
        }
    }

    /**
     * {@return le nombre de voies que le natif tient pour une dimension}
     *
     * @param dimension la dimension
     */
    public int trackCount(long dimension) {
        return sent.getOrDefault(dimension, Map.of()).size();
    }

    /**
     * {@return les voies que le natif tient pour une dimension, par identifiant} Pour le diagnostic et la pose d'un
     * véhicule sur un rail.
     *
     * @param dimension la dimension
     */
    public Map<Integer, Path> tracks(long dimension) {
        return Map.copyOf(sent.getOrDefault(dimension, Map.of()));
    }
}
