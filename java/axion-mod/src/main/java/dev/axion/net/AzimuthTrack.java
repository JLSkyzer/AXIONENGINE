package dev.axion.net;

import dev.axion.seat.StandingAzimuth;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Les azimuts des occupants debout d'une assembly, chez le client (ADR-209, tranche 7) : ceux des snapshots, datés, et
 * l'azimut de chacun au temps de rendu, le même que celui du siège où il se tient. Entre deux snapshots, le corps tourne par
 * le plus court chemin ; un occupant qui paraît prend l'azimut d'après ; au-delà du dernier, il le garde.
 *
 * <p>Une instance par assembly, sur le thread du client. Logique pure.
 */
public final class AzimuthTrack {

    /** Snapshots gardés, au plus : de quoi couvrir largement le retard d'interpolation. */
    static final int MAX_SAMPLES = 64;

    private record Sample(long tick, AssemblyState.Azimuths azimuths) {

        double millis() {
            return tick * ServerClock.TICK_MILLIS;
        }
    }

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();

    /**
     * Reçoit les azimuts d'un snapshot ; un tick déjà reçu, ou plus ancien, est ignoré.
     *
     * @param serverTick tick du serveur dont ils sont l'état
     * @param azimuths les azimuts
     */
    public void push(long serverTick, AssemblyState.Azimuths azimuths) {
        if (!samples.isEmpty() && serverTick <= samples.peekLast().tick()) {
            return;
        }
        samples.addLast(new Sample(serverTick, azimuths));
        while (samples.size() > MAX_SAMPLES) {
            samples.removeFirst();
        }
    }

    /**
     * {@return l'azimut de l'occupant d'un siège à un temps de rendu, en degrés, {@code NaN} inconnu} Ce qui précède ce
     * temps s'oublie.
     *
     * @param seat rang du siège
     * @param renderMillis temps de rendu, en millisecondes du serveur
     */
    public float at(int seat, double renderMillis) {
        while (samples.size() > 1) {
            Iterator<Sample> it = samples.iterator();
            it.next();
            if (it.next().millis() > renderMillis) {
                break;
            }
            samples.removeFirst();
        }
        if (samples.isEmpty()) {
            return Float.NaN;
        }
        Iterator<Sample> it = samples.iterator();
        Sample before = it.next();
        Sample after = renderMillis > before.millis() && it.hasNext() ? it.next() : before;
        AssemblyState.SeatAzimuth to = after.azimuths().of(seat);
        if (to == null) {
            return Float.NaN;
        }
        AssemblyState.SeatAzimuth from = before.azimuths().of(seat);
        if (after == before || from == null) {
            return StandingAzimuth.degrees(to.steps());
        }
        float part = (float) ((renderMillis - before.millis()) / (after.millis() - before.millis()));
        return StandingAzimuth.between(StandingAzimuth.degrees(from.steps()), StandingAzimuth.degrees(to.steps()), part);
    }
}
