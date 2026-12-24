package dev.axion.net;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Les poses de pattes qu'un client a reçues d'un marcheur, interpolées au temps de rendu comme son état (ADR-219 D8) :
 * les points de chaque chaîne se lient en ligne droite entre les deux poses qui encadrent l'image. Ils sont au repère du
 * corps porteur, qui, lui, est déjà interpolé. Hors de ce qu'on a reçu, la pose la plus proche est tenue : on
 * n'extrapole pas un pas.
 *
 * <p>Une instance par marcheur, sur le thread du client.
 */
public final class LegTrack {

    /** Poses gardées, au plus. */
    static final int MAX_SAMPLES = 32;

    private record Sample(long tick, List<LegsMessage.Leg> legs) {}

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();

    /**
     * Note une pose reçue. Une pose du même tick que la dernière la remplace ; une plus ancienne — le temps du serveur a
     * reculé — fait repartir le tampon.
     *
     * @param serverTick son tick du serveur
     * @param legs les pattes ; copie
     */
    public void add(long serverTick, List<LegsMessage.Leg> legs) {
        Sample last = samples.peekLast();
        if (last != null && serverTick == last.tick()) {
            samples.removeLast();
        } else if (last != null && serverTick < last.tick()) {
            samples.clear();
        }
        samples.addLast(new Sample(serverTick, List.copyOf(legs)));
        while (samples.size() > MAX_SAMPLES) {
            samples.removeFirst();
        }
    }

    /**
     * {@return les pattes au tick de rendu, fraction comprise ; vide avant la première pose reçue}
     *
     * @param renderTick tick de rendu de l'image
     */
    public List<LegsMessage.Leg> at(double renderTick) {
        // Ce qui précède la pose qui encadre le temps de rendu ne servira plus.
        while (samples.size() > 1) {
            Iterator<Sample> it = samples.iterator();
            it.next();
            if (it.next().tick() <= renderTick) {
                samples.removeFirst();
            } else {
                break;
            }
        }
        Iterator<Sample> it = samples.iterator();
        if (!it.hasNext()) {
            return List.of();
        }
        Sample before = it.next();
        if (!it.hasNext() || renderTick <= before.tick()) {
            return before.legs();
        }
        Sample after = it.next();
        return between(before.legs(), after.legs(),
                (float) ((renderTick - before.tick()) / (after.tick() - before.tick())));
    }

    /** {@return les pattes de la pose la plus récente reçue ; vide avant la première} */
    public List<LegsMessage.Leg> latest() {
        Sample last = samples.peekLast();
        return last == null ? List.of() : last.legs();
    }

    /**
     * {@return les pattes de {@code to}, leurs points liés à ceux de {@code from} à la fraction donnée} Une patte que
     * {@code from} n'a pas, ou dont la chaîne a changé, est prise telle quelle.
     *
     * @param from les pattes de départ
     * @param to les pattes d'arrivée
     * @param fraction de 0, le départ, à 1, l'arrivée ; bornée
     */
    public static List<LegsMessage.Leg> between(List<LegsMessage.Leg> from, List<LegsMessage.Leg> to, float fraction) {
        float t = Math.max(0f, Math.min(1f, fraction));
        List<LegsMessage.Leg> legs = new ArrayList<>(to.size());
        for (LegsMessage.Leg end : to) {
            LegsMessage.Leg start = null;
            for (LegsMessage.Leg candidate : from) {
                if (candidate.index() == end.index()) {
                    start = candidate;
                    break;
                }
            }
            float[] points = end.points();
            float[] origin = start == null ? null : start.points();
            if (origin == null || origin.length != points.length) {
                legs.add(end);
                continue;
            }
            for (int value = 0; value < points.length; value++) {
                points[value] = origin[value] + (points[value] - origin[value]) * t;
            }
            legs.add(new LegsMessage.Leg(end.index(), end.flags(), end.phase(), end.gait(), points,
                    end.target(), end.material()));
        }
        return legs;
    }
}
