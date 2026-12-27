package dev.axion.bench;

import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.entity.ForcedSpeeds;
import dev.axion.physics.SpeedCapTable;
import dev.axion.physics.SpeedLimits;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Le coût de la composition de la vitesse maximale (CAP-107, ADR-211 D1 et D9, T-1234) : ce que {@code AssemblyRuntime.speeds}
 * paie à chaque tick pour chaque assembly dotée d'un corps, soit la lecture du plafond de la dimension
 * ({@link SpeedCapTable#cap}), celle des causes que l'API force ({@link ForcedSpeeds#asMap}) et la composition elle-même
 * ({@link SpeedLimits#resolve}).
 *
 * <p>Le scénario {@code tout} réunit les quatre sources de réglage : une vitesse déclarée par la definition, un fichier
 * d'administrateur qui règle le type et le sous-type de l'assembly (parmi une dizaine de lignes), des causes forcées par des mods
 * (de 1 à 16), et un plafond qu'une dimension doit à ses trois sources (serveur, API, contenu) parmi douze dimensions réglées.
 * Le scénario {@code rien} est celui d'une assembly que personne ne règle : 300 m/s (R-180) sous le plafond par défaut.
 *
 * <p>Exécution : {@code ./gradlew :axion-mod:jmh -Pjmh.args="SpeedLimitCost"} (aucun natif n'est nécessaire), au calme
 * (« sensible : oui » au lanceur). Le coût d'un tick pour N assemblies est N fois le coût d'une composition ; le tableau est
 * dans ADR-211 (mesures du 2026-12-26, suite).
 */
@State(Scope.Benchmark)
@BenchmarkMode({Mode.SampleTime, Mode.AverageTime})
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class SpeedLimitCost {

    /** Le nombre d'assemblies que le banc parcourt en une invocation : un tick d'un monde chargé. */
    private static final int ASSEMBLIES = 1000;

    /** {@code tout} : les quatre sources présentes ; {@code rien} : aucune. */
    @Param({"tout", "rien"})
    public String scenario;

    /** Les causes que des mods forcent sur chaque assembly, dans le scénario {@code tout}. */
    @Param({"1", "4", "16"})
    public int causes;

    private OptionalDouble declared;
    private SpeedLimits.Category category;
    private Map<String, Double> file;
    private ForcedSpeeds forced;
    private ForcedSpeeds[] forcedByAssembly;
    private SpeedCapTable caps;
    private String[] dimensions;
    private double[] sink;
    private int rang;

    /** Prépare une definition, un fichier, des causes et une table de plafonds qui ressemblent à ceux d'un serveur réglé. */
    @Setup
    public void setUp() {
        boolean all = "tout".equals(scenario);
        declared = all ? OptionalDouble.of(680.0) : OptionalDouble.empty();
        category = all ? new SpeedLimits.Category("air", "jet") : null;
        file = new TreeMap<>(all ? Map.of("land", 90.0, "land/truck", 30.0, "land/car", 60.0, "air", 680.0, "air/jet", 900.0,
                "air/plane", 450.0, "water", 25.0, "water/submarine", 20.0, "space", 30000.0, "rp:hover", 40.0)
                : Map.of());
        caps = new SpeedCapTable();
        dimensions = new String[12];
        TreeMap<String, Double> server = new TreeMap<>();
        TreeMap<String, Double> content = new TreeMap<>();
        for (int i = 0; i < dimensions.length; i++) {
            dimensions[i] = "mod" + i + ":monde_" + i;
            server.put(dimensions[i], 680.0 + i);
            content.put(dimensions[i], 3000.0 + i);
            caps.setApi(dimensions[i], OptionalDouble.of(5000.0 + i));
        }
        if (all) {
            caps.replace(DistanceScaleSetting.Source.SERVER, server);
            caps.replace(DistanceScaleSetting.Source.CONTENT, content);
        }
        forced = causesForcees();
        forcedByAssembly = new ForcedSpeeds[ASSEMBLIES];
        for (int i = 0; i < ASSEMBLIES; i++) {
            forcedByAssembly[i] = causesForcees();
        }
        sink = new double[1];
    }

    private ForcedSpeeds causesForcees() {
        ForcedSpeeds speeds = new ForcedSpeeds();
        if ("tout".equals(scenario)) {
            for (int i = 0; i < causes; i++) {
                speeds.force("mod" + i + ":cause_" + i, 3400.0 - 10.0 * i);
            }
        }
        return speeds;
    }

    /** {@return la composition seule : les quatre sources déjà lues, une assembly} */
    @Benchmark
    public Object resolve() {
        return SpeedLimits.resolve(declared, category, file, forced.asMap(), 680.0);
    }

    /** {@return ce que lit le plafond de la dimension d'une assembly : trois sources parmi douze dimensions réglées} */
    @Benchmark
    public Object dimensionCap() {
        rang = (rang + 1) % dimensions.length;
        return caps.cap(dimensions[rang]);
    }

    /**
     * {@return le geste d'une assembly à un tick : le plafond de sa dimension, ses causes, la composition} Le plus grand de ce
     * que le tick paie par assembly, hors l'envoi au natif quand la valeur change.
     */
    @Benchmark
    public double perAssembly() {
        rang = (rang + 1) % dimensions.length;
        String dimension = dimensions[rang];
        double cap = caps.cap(dimension).metresPerSecond();
        return SpeedLimits.resolve(declared, category, file, forced.asMap(), cap).metresPerSecond();
    }

    /** {@return un tick d'un monde de mille assemblies, chacune avec ses causes : le coût de la composition pour tout le monde} */
    @Benchmark
    @OperationsPerInvocation(ASSEMBLIES)
    public double worldTick() {
        double sum = 0.0;
        for (int i = 0; i < ASSEMBLIES; i++) {
            double cap = caps.cap(dimensions[i % dimensions.length]).metresPerSecond();
            sum += SpeedLimits.resolve(declared, category, file, forcedByAssembly[i].asMap(), cap).metresPerSecond();
        }
        sink[0] = sum;
        return sum;
    }
}
