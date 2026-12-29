package dev.axion.bench;

import dev.axion.definition.SeatAiming;
import dev.axion.seat.AimDirection;
import dev.axion.seat.AimRegulator;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Le coût d'un pas de la visée à la souris (CAP-122, ADR-230) : ce que le client du conducteur paie une fois par tick, soit la
 * direction visée et le régulateur, ses quatre boucles réglées. Le serveur n'en paie rien.
 *
 * <p>Exécution : {@code ./gradlew :axion-mod:jmh -Pjmh.args="AimRegulatorCost"}, au calme.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class AimRegulatorCost {

    private static final int POSES = 256;

    private final AimRegulator regulator = new AimRegulator();
    private final AimDirection aim = new AimDirection();
    private final double[] velocity = {3, 0, -30};
    private final float[][] poses = new float[POSES][];
    private SeatAiming aiming;
    private int rang;

    /** Des poses qui tournent lentement, comme celles d'un engin en virage : aucune branche ne reste au repos. */
    @Setup
    public void setUp() {
        SeatAiming.Loop loop = new SeatAiming.Loop(0.05, 0.02, 60, 1);
        aiming = new SeatAiming(loop, loop, new SeatAiming.Bank(loop, 50, 1.5), new SeatAiming.Turn(loop, true), 0, -1);
        aim.set(120f, -15f);
        for (int i = 0; i < POSES; i++) {
            double half = Math.PI * i / POSES;
            poses[i] = new float[] {0f, (float) Math.sin(half), 0f, (float) Math.cos(half)};
        }
    }

    /** Un tick de visée. */
    @Benchmark
    public AimRegulator.Command unTick() {
        rang = (rang + 1) % POSES;
        return regulator.step(aiming, poses[rang], aim.vector(), velocity);
    }
}
