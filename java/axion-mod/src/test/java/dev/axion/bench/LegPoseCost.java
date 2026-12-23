package dev.axion.bench;

import dev.axion.net.LegsMessage;
import dev.axion.render.LegPoses;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Le coût, au client, de la pose des nodes d'un marcheur (ADR-219 D5, D10) : ce que {@code LegPoseLod} épargne en la
 * refaisant moins souvent quand le marcheur est loin. Un marcheur de {@code legs} pattes de trois nodes, la hanche, le genou
 * et le pied : {@code posed} calcule le delta de chaque node mené (la rotation du plus court arc de chaque segment), puis
 * {@code merge} le pose sur les pistes. C'est le geste d'un niveau de détail, refait à chaque image près de la caméra, au plus
 * tous les quarts, les demis ou une fois par tick plus loin.
 *
 * <p>Exécution : {@code ./gradlew :axion-mod:jmh -Pjmh.args="LegPoseCost"} (aucun natif n'est nécessaire), au calme
 * (« sensible : oui » au lanceur). Le coût par image d'un niveau est le coût d'une pose multiplié par le nombre de poses que
 * ce niveau refait par seconde ; le tableau est dans ADR-219 (mesures du 2026-12-23, suite).
 */
@State(Scope.Benchmark)
@BenchmarkMode({Mode.SampleTime, Mode.AverageTime})
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class LegPoseCost {

    /** Le nombre de pattes : un bipède, un quadrupède, un hexapode, une araignée de huit, et la borne (R-1105). */
    @Param({"2", "4", "6", "8", "32"})
    public int legs;

    private List<LegPoses.Chain> chains;
    private List<LegsMessage.Leg> posed;
    private Map<Integer, float[]> driven;

    /** Un marcheur au repos, pattes un peu pliées : chaque segment a une direction que la pose fait tourner. */
    @Setup
    public void setUp() {
        chains = new ArrayList<>(legs);
        posed = new ArrayList<>(legs);
        for (int leg = 0; leg < legs; leg++) {
            int base = leg * 3;
            float x = 0.35f * (leg % 2 == 0 ? -1f : 1f);
            float z = 0.25f * (leg / 2) - 0.5f;
            chains.add(new LegPoses.Chain(new int[] {base + 1, base + 2, base + 3},
                    new float[][] {{x, -0.1f, z}, {x, -0.45f, z + 0.28f}, {x, -0.8f, z}},
                    new float[][] {{0f, 0f, 0f, 1f}, {0f, 0f, 0f, 1f}, {0f, 0f, 0f, 1f}}));
            posed.add(new LegsMessage.Leg(leg, 0, 0.25f, 0,
                    new float[] {x, -0.1f, z, x, -0.42f, z + 0.3f, x + 0.03f, -0.8f, z - 0.05f}));
        }
        driven = LegPoses.posed(chains, posed);
    }

    /** {@return le delta de chaque node mené : le geste que le niveau de détail refait moins souvent} */
    @Benchmark
    public Map<Integer, float[]> posed() {
        return LegPoses.posed(chains, posed);
    }

    /** {@return la pose des pistes augmentée de celle des pattes, tout le geste d'une pose refaite} */
    @Benchmark
    public Object merge() {
        return LegPoses.merge(null, chains, posed);
    }

    /** {@return la pose gardée, reposée sur les pistes : ce qu'une image sans pose neuve paie} */
    @Benchmark
    public Object mergeGardee() {
        return LegPoses.merge(null, driven);
    }
}
