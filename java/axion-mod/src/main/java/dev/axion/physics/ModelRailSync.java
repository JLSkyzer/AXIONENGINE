package dev.axion.physics;

import dev.axion.definition.ModelRails;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * Ce qu'un monde natif a reçu des voies que portent les modèles de ses assemblies (ADR-218 D2, D6) : chaque voie se pose
 * une fois, au corps neuf ; ses commandes — les sections en marche, la branche de ses aiguillages — ne repartent que
 * lorsqu'elles changent. Les voies partent avec leur corps : le natif les retire quand il disparaît.
 *
 * <p>Le serveur s'en sert pour son monde ; le monde prédit du conducteur pour le véhicule, chaque membre de son ensemble et
 * chaque proxy d'assembly, sur les commandes que le serveur a annoncées : un véhicule y roule sur la voie d'une autre
 * assembly comme au serveur.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class ModelRailSync {

    /**
     * Le premier identifiant des voies de modèle d'une dimension : sous lui, celles du monde ({@code RailNetwork}) ; au
     * natif, toutes sous {@code 2³¹}.
     */
    public static final int TRACK_BASE = 1 << 30;

    /** Le plus grand rang de handle dont les voies se numérotent sous {@code 2³¹}. */
    public static final int MAX_HANDLE = (Integer.MAX_VALUE - TRACK_BASE) / ModelRails.MAX_TRACKS;

    /** Par corps et par voie, ses commandes envoyées en dernier ; {@code null} pour une voie qui n'a pas pu être posée. */
    private final Map<Integer, int[][]> sent = new HashMap<>();

    /**
     * {@return l'identifiant au natif d'une voie de modèle}
     *
     * @param handle rang du handle de l'assembly
     * @param rank rang de la voie dans la definition
     */
    public static int trackId(int handle, int rank) {
        return TRACK_BASE + handle * ModelRails.MAX_TRACKS + rank;
    }

    /**
     * {@return les commandes des voies d'une definition} : pour chaque voie, ses sections en marche, un bit chacune ; puis,
     * pour chaque aiguillage, le rang de sa branche.
     *
     * @param rails les voies
     * @param active dit si une section est en marche
     * @param branch donne le rang de la branche d'un aiguillage
     */
    public static int[] controls(ModelRails rails, Predicate<ModelRails.Section> active,
            ToIntFunction<ModelRails.Switch> branch) {
        int[] controls = new int[rails.tracks().size() + rails.switches().size()];
        int at = 0;
        for (ModelRails.Track track : rails.tracks()) {
            for (int rank = 0; rank < track.sections().size(); rank++) {
                if (active.test(track.sections().get(rank))) {
                    controls[at] |= 1 << rank;
                }
            }
            at++;
        }
        for (ModelRails.Switch declared : rails.switches()) {
            controls[at++] = branch.applyAsInt(declared);
        }
        return controls;
    }

    /**
     * Pose les voies d'un corps neuf, puis envoie leurs commandes si elles ont changé.
     *
     * @param out les commandes du pas
     * @param dimension la dimension de l'assembly
     * @param handle le rang de son handle
     * @param generation la génération des handles de ce monde
     * @param rails ses voies
     * @param geometry la géométrie d'une voie, {@code null} si elle ne se pose pas
     * @param controls ses commandes, dans l'ordre de {@link #controls} ; d'une autre longueur — pas encore annoncées —, les
     *     sections sans commande sont en marche et chaque aiguillage mène à sa première branche
     * @param unplaced reçoit chaque voie qui n'a pas pu être posée
     */
    public void send(SimCommandStream out, long dimension, int handle, int generation, ModelRails rails,
            Function<ModelRails.Track, ModelRails.Geometry> geometry, int[] controls, Consumer<ModelRails.Track> unplaced) {
        if (rails.isEmpty() || handle > MAX_HANDLE) {
            return;
        }
        int count = rails.tracks().size();
        int[] wanted = controls.length == count + rails.switches().size() ? controls
                : controls(rails, section -> section.command() == null, declared -> 0);
        int[][] before = sent.get(handle);
        if (before == null || before.length != count) {
            before = new int[count][];
            for (int rank = 0; rank < count; rank++) {
                ModelRails.Track track = rails.tracks().get(rank);
                ModelRails.Geometry placed = geometry.apply(track);
                if (placed == null) {
                    unplaced.accept(track);
                    continue;
                }
                List<SimCommandStream.RailSection> sections = new ArrayList<>();
                for (ModelRails.Section section : track.sections()) {
                    sections.add(new SimCommandStream.RailSection(section.from(), section.to(), section.kind(),
                            section.speed(), section.force()));
                }
                out.setModelRailTrack(dimension, trackId(handle, rank), handle, generation, placed.body(), placed.ends(),
                        track.closed(), sections);
                // Un corps neuf : ses commandes partent toutes.
                before[rank] = new int[0];
            }
            sent.put(handle, before);
        }
        for (int rank = 0; rank < count; rank++) {
            if (before[rank] == null) {
                continue;
            }
            int nextStart = SimCommandStream.NO_RAIL_TRACK;
            int nextEnd = SimCommandStream.NO_RAIL_TRACK;
            for (int at = 0; at < rails.switches().size(); at++) {
                ModelRails.Switch declared = rails.switches().get(at);
                if (declared.track() != rank) {
                    continue;
                }
                int branch = trackId(handle, declared.branches().get(
                        Math.max(0, Math.min(declared.branches().size() - 1, wanted[count + at]))));
                if (declared.far()) {
                    nextEnd = branch;
                } else {
                    nextStart = branch;
                }
            }
            int[] now = {wanted[rank], nextStart, nextEnd};
            if (!Arrays.equals(now, before[rank])) {
                out.setRailControls(dimension, trackId(handle, rank), wanted[rank], nextStart, nextEnd);
                before[rank] = now;
            }
        }
    }

    /**
     * Oublie ce qu'une assembly avait reçu : son corps est refait, ou elle a quitté le monde.
     *
     * @param handle le rang de son handle
     */
    public void forget(int handle) {
        sent.remove(handle);
    }

    /** Oublie tout : le monde est neuf. */
    public void clear() {
        sent.clear();
    }
}
