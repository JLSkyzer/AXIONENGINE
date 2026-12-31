package dev.axion.physics;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Ce que le rendu dit au natif du champ de déformation (ADR-246, C-68) : le niveau qu'il a calculé pour chaque assembly
 * (R-1250) et sa distance à la caméra (R-481). Le rendu écrit à chaque image, sur son fil ; le tick du serveur lit, sur le
 * sien, et en fait des commandes {@code SET_DEFORM_LEVEL} et {@code OBSERVE_DEFORM} : une boîte aux lettres, sans autre
 * partage.
 *
 * <p>Le niveau part quand il change, et se redit toutes les {@link #LEVEL_RESEND_TICKS} ticks : le natif ignore un niveau
 * dit avant que l'assembly ait ses régions (création, rechargement), et ne le garde pas. La distance part tous les
 * {@link #OBSERVE_TICKS} ticks. Ces deux cadences sont des choix, pas des mesures : l'ordre de cession des champs ne dépend
 * que du plus récemment vu, et un niveau perdu se retrouve en une seconde.
 *
 * <p>Une assembly que le rendu découvre, ou retrouve après l'avoir oubliée, passe d'abord par le niveau 0 : le natif n'envoie
 * que ce qui change, et ce passage lui fait réécrire tout le champ (amendement A415). Sans lui, une bosse faite pendant que
 * personne ne regardait ne se verrait jamais.
 *
 * <p>Sans rendu (serveur dédié), la boîte reste vide et ne coûte rien. Bornée par les assemblies du monde que le rendu
 * retient ({@link #retainOnly}).
 */
public final class DeformCommands {

    /** Ticks entre deux envois du même niveau. */
    public static final int LEVEL_RESEND_TICKS = 20;

    /** Ticks entre deux envois de la distance. */
    public static final int OBSERVE_TICKS = 5;

    private static final DeformCommands SHARED = new DeformCommands();

    private final Map<Integer, Entry> entries = new TreeMap<>();

    /** Ce que le rendu a demandé d'une assembly, et ce qui en est parti. */
    private static final class Entry {
        int level;
        float distance;
        int sentLevel = -2;
        long levelAt = Long.MIN_VALUE / 2;
        long observeAt = Long.MIN_VALUE / 2;
        /** Vrai tant que le natif n'a pas été prié de réécrire tout son champ. */
        boolean discovered = true;
    }

    /** {@return la boîte que le rendu et le serveur d'une même JVM partagent} */
    public static DeformCommands shared() {
        return SHARED;
    }

    /**
     * Le rendu dit où en est une assembly à cette image.
     *
     * @param index rang de son handle
     * @param level son niveau effectif, de 0 à 4
     * @param distance sa distance à la caméra, en mètres
     */
    public synchronized void request(int index, int level, float distance) {
        Entry entry = entries.computeIfAbsent(index, unused -> new Entry());
        entry.level = level;
        entry.distance = distance;
    }

    /**
     * Oublie les assemblies que le rendu ne retient plus.
     *
     * @param live les rangs de handle des assemblies du monde, hors de l'image comprises
     */
    public synchronized void retainOnly(Set<Integer> live) {
        entries.keySet().retainAll(live);
    }

    /** Oublie tout : le monde se ferme. */
    public synchronized void clear() {
        entries.clear();
    }

    /** {@return le nombre d'assemblies que la boîte suit} */
    public synchronized int size() {
        return entries.size();
    }

    /**
     * Écrit dans {@code out} ce qui doit partir à ce tick, par rang de handle croissant.
     *
     * @param tick numéro du tick
     * @param out le flux du tick
     * @param generation génération des handles d'assembly
     * @return le nombre de commandes écrites
     */
    public synchronized int drain(long tick, SimCommandStream out, int generation) {
        int written = 0;
        for (Map.Entry<Integer, Entry> each : entries.entrySet()) {
            Entry entry = each.getValue();
            if (entry.discovered && entry.level > 0) {
                out.setDeformLevel(each.getKey(), generation, 0);
                entry.discovered = false;
                written++;
            }
            if (entry.level != entry.sentLevel || tick - entry.levelAt >= LEVEL_RESEND_TICKS) {
                out.setDeformLevel(each.getKey(), generation, entry.level);
                entry.sentLevel = entry.level;
                entry.levelAt = tick;
                written++;
            }
            if (tick - entry.observeAt >= OBSERVE_TICKS) {
                out.observeDeform(each.getKey(), generation, entry.distance);
                entry.observeAt = tick;
                written++;
            }
        }
        return written;
    }
}
