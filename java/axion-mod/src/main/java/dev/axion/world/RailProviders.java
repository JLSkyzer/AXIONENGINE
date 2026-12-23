package dev.axion.world;

import dev.axion.api.vehicle.RailProvider;
import dev.axion.definition.VehicleExtensions.RailProviderEntry;
import dev.axion.world.RailBlockPaths.End;
import dev.axion.world.RailBlockPaths.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Les sources de voie que les mods fournissent (ADR-218 D2, tranche 4) : ce que {@link RailProvider#tracksIn} rend pour une
 * section, vérifié et converti en voies natives. Logique <b>sans Forge</b>, partagée par le serveur et par le client qui
 * prédit : les mêmes voies, point pour point, des mêmes appels (D9).
 *
 * <p>Une exception, une voie invalide ou une clé en double sont journalisées en nommant le mod ; l'exception ne donne
 * aucune voie, et {@link #limit} exceptions de suite désactivent la source pour la session (R-1770).
 */
public final class RailProviders {

    private static final Logger LOGGER = LoggerFactory.getLogger(RailProviders.class);

    /** Le nombre de voies qu'une source rend pour une section, au plus. */
    public static final int MAX_TRACKS_PER_SECTION = 256;

    /** Le nombre de points d'une voie, au plus : celui de la frontière. */
    public static final int MAX_POINTS = dev.axion.physics.SimCommandStream.MAX_RAIL_TRACK_ENDS;

    /** La longueur d'une clé, au plus. */
    public static final int MAX_KEY = 64;

    private static volatile List<RailProviderEntry> providers = List.of();
    private static final Map<String, Integer> strikes = new HashMap<>();
    private static final Set<String> disabled = new HashSet<>();
    private static final Set<String> refused = new HashSet<>();
    private static volatile int maxStrikes = 20;

    private RailProviders() {}

    /**
     * Publie les sources enregistrées ; les fautes repartent de zéro.
     *
     * @param registered les sources, dans l'ordre de leur nom
     */
    public static synchronized void publish(List<RailProviderEntry> registered) {
        providers = List.copyOf(registered);
        strikes.clear();
        disabled.clear();
        refused.clear();
    }

    /**
     * Règle le nombre d'exceptions de suite qui désactivent une source.
     *
     * @param strikesBeforeDisable {@code content.listener_strikes}
     */
    public static void limit(int strikesBeforeDisable) {
        maxStrikes = Math.max(1, strikesBeforeDisable);
    }

    /** {@return vrai si au moins une source est enregistrée} */
    public static boolean any() {
        return !providers.isEmpty();
    }

    /** Une voie fournie : sa clé, qualifiée par sa source, et sa géométrie native. */
    public record Provided(String key, Path path) {}

    /**
     * Les voies que les sources fournissent pour un cube de la dimension, dans l'ordre des sources puis des voies, sans clé en
     * double.
     *
     * @param dimension l'identifiant de la dimension
     * @param minX le coin du cube, en blocs
     * @param minY le coin du cube, en blocs
     * @param minZ le coin du cube, en blocs
     * @param size le côté du cube
     * @return les voies, jamais {@code null}
     */
    public static List<Provided> tracksIn(String dimension, int minX, int minY, int minZ, int size) {
        List<RailProviderEntry> held = providers;
        if (held.isEmpty()) {
            return List.of();
        }
        List<Provided> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (RailProviderEntry entry : held) {
            List<RailProvider.Track> tracks;
            synchronized (RailProviders.class) {
                if (disabled.contains(entry.id())) {
                    continue;
                }
            }
            try {
                tracks = entry.provider().tracksIn(dimension, minX, minY, minZ, size);
                if (tracks == null) {
                    throw new IllegalStateException("tracksIn a rendu null");
                }
                synchronized (RailProviders.class) {
                    strikes.remove(entry.id());
                }
            } catch (RuntimeException | LinkageError failure) {
                fault(entry, failure);
                continue;
            }
            int taken = 0;
            for (RailProvider.Track track : tracks) {
                if (taken++ >= MAX_TRACKS_PER_SECTION) {
                    refuse(entry, "?", "plus de " + MAX_TRACKS_PER_SECTION + " voies pour une section");
                    break;
                }
                String qualified = entry.id() + "/" + track.key();
                Path path = convert(entry, track);
                if (path == null) {
                    continue;
                }
                if (!seen.add(qualified)) {
                    refuse(entry, track.key(), "clé en double dans une même réponse");
                    continue;
                }
                out.add(new Provided(qualified, path));
            }
        }
        return out;
    }

    private static Path convert(RailProviderEntry entry, RailProvider.Track track) {
        String key = track.key();
        if (key.isEmpty() || key.length() > MAX_KEY || !key.chars().allMatch(c -> c >= 0x20 && c < 0x7F)) {
            refuse(entry, key, "clé vide, de plus de " + MAX_KEY + " caractères ou non imprimable");
            return null;
        }
        List<RailProvider.Point> points = track.points();
        if (points.size() < 2 || points.size() > MAX_POINTS) {
            refuse(entry, key, points.size() + " points, de 2 à " + MAX_POINTS + " attendus");
            return null;
        }
        List<End> ends = new ArrayList<>(points.size());
        for (RailProvider.Point point : points) {
            End end = end(point);
            if (end == null) {
                refuse(entry, key, "point non fini, tangente nulle ou haut colinéaire à la tangente");
                return null;
            }
            ends.add(end);
        }
        return new Path(ends, track.closed());
    }

    private static End end(RailProvider.Point p) {
        double[] values = {p.x(), p.y(), p.z(), p.tx(), p.ty(), p.tz(), p.ux(), p.uy(), p.uz()};
        for (double value : values) {
            if (!Double.isFinite(value)) {
                return null;
            }
        }
        double tl = Math.sqrt(p.tx() * p.tx() + p.ty() * p.ty() + p.tz() * p.tz());
        if (tl < 1e-9) {
            return null;
        }
        double tx = p.tx() / tl;
        double ty = p.ty() / tl;
        double tz = p.tz() / tl;
        // Le haut, débarrassé de ce qu'il a le long de la tangente, puis unitaire.
        double along = p.ux() * tx + p.uy() * ty + p.uz() * tz;
        double ux = p.ux() - along * tx;
        double uy = p.uy() - along * ty;
        double uz = p.uz() - along * tz;
        double ul = Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (ul < 1e-6) {
            return null;
        }
        return new End(p.x(), p.y(), p.z(), tx, ty, tz, ux / ul, uy / ul, uz / ul, RailBlockPaths.PLAIN);
    }

    private static synchronized void refuse(RailProviderEntry entry, String key, String reason) {
        if (refused.add(entry.id() + "/" + key + "/" + reason)) {
            LOGGER.warn("AXION : la source de voie {} (mod {}) refuse la voie « {} » : {}", entry.id(), entry.owner(), key,
                    reason);
        }
    }

    private static synchronized void fault(RailProviderEntry entry, Throwable failure) {
        int count = strikes.merge(entry.id(), 1, Integer::sum);
        LOGGER.error("AXION : la source de voie {} (mod {}) a échoué ({}/{}) : {}", entry.id(), entry.owner(), count,
                maxStrikes, failure.toString());
        if (count >= maxStrikes) {
            disabled.add(entry.id());
            LOGGER.error("AXION : la source de voie {} est désactivée pour la session (E-1012)", entry.id());
        }
    }
}
