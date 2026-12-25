package dev.axion.physics;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.joml.Quaternionf;

/**
 * Où étaient les corps du monde prédit après chacun de ses pas : le proxy d'une entité portée se pose, avant un pas, sur la
 * dernière de ces poses, à la vitesse que les deux dernières donnent ({@link CarriedMotion}, R-717), comme au serveur.
 *
 * <p>Une correction rend au monde prédit l'état du serveur : la suite reprend alors des poses du serveur, pas de celles
 * qui avaient été prédites (T-1206). Gardées, elles posaient le proxy là où le véhicule n'était plus, puis lui donnaient
 * l'écart corrigé divisé par un tick pour vitesse — 0,2 m/s pour un centimètre —, et le proxy poussait le véhicule qui le
 * porte : l'écart se reformait de l'autre côté, sans fin.
 *
 * <p>Logique pure, sans Forge, au seul thread du client.
 */
public final class BodyTrail {

    /** Un pas, en secondes : un tick. */
    private static final double TICK = 1.0 / 20.0;

    /** Un corps d'une assembly du monde prédit. */
    private record Body(int handle, int node) {}

    private final int kept;
    private final TreeMap<Long, Map<Body, double[]>> after = new TreeMap<>();
    /** Ce que le serveur a dit en dernier : son tick, la séquence qu'il y avait appliquée, les corps, et un tick plus tôt. */
    private long heardTick = Long.MIN_VALUE;
    private long heardSequence = Long.MIN_VALUE;
    private Map<Body, double[]> heard = new HashMap<>();
    private Map<Body, double[]> tickBefore = new HashMap<>();
    private Map<Body, double[]> earlier = new HashMap<>();

    /** @param kept le nombre de pas gardés : plus que ce qu'une correction fait rejouer */
    public BodyTrail(int kept) {
        this.kept = kept;
    }

    /** Oublie tout : le monde prédit est neuf. */
    public void clear() {
        after.clear();
        heard = new HashMap<>();
        tickBefore = new HashMap<>();
        earlier = new HashMap<>();
        heardTick = Long.MIN_VALUE;
        heardSequence = Long.MIN_VALUE;
    }

    /**
     * Garde les corps qu'un pas prédit a rendus ; un pas rejoué réécrit le sien.
     *
     * @param sequence la séquence de l'entrée du pas
     * @param generation la génération des handles du monde prédit
     * @param bodies les corps rapportés
     */
    public void stepped(long sequence, int generation, List<BodyState> bodies) {
        Map<Body, double[]> poses = new HashMap<>();
        for (BodyState state : bodies) {
            if (state.handleGeneration() == generation) {
                double[] p = state.position();
                float[] q = state.rotation();
                poses.put(new Body(state.handleIndex(), state.node()),
                        new double[] {p[0], p[1], p[2], q[0], q[1], q[2], q[3]});
            }
        }
        after.put(sequence, poses);
        while (after.size() > kept) {
            after.pollFirstEntry();
        }
    }

    /**
     * Retient ce que le serveur dit d'une assembly à la fin d'un tick, que la correction fasse rejouer ou non. Le tick, et
     * pas la séquence, dit ce qui précède : à court d'entrées, le serveur garde la même deux ticks de suite.
     *
     * @param tick le tick du serveur
     * @param sequence la séquence appliquée
     * @param handle l'assembly
     * @param nodes le node de chaque corps, au rang du bloc ; un autre compte que le bloc, et rien n'est retenu
     * @param state le bloc d'état du serveur
     */
    public void heard(long tick, long sequence, int handle, int[] nodes, byte[] state) {
        List<AssemblyStateView.Body> bodies = AssemblyStateView.bodyStates(state);
        if (bodies.size() != nodes.length) {
            return;
        }
        if (tick != heardTick) {
            tickBefore = tick == heardTick + 1 ? heard : new HashMap<>();
            heard = new HashMap<>();
            earlier = new HashMap<>();
            heardTick = tick;
        }
        heardSequence = sequence;
        for (int i = 0; i < nodes.length; i++) {
            Body body = new Body(handle, nodes[i]);
            heard.put(body, bodies.get(i).pose());
            earlier.put(body, aTickEarlier(bodies.get(i)));
        }
    }

    /**
     * Le monde prédit reprend l'état du serveur après cette entrée : sa suite reprend de là. Le tick d'avant est ce que le
     * serveur en avait dit ; s'il ne l'a pas dit, le corps y remonte de sa vitesse.
     *
     * @param sequence la séquence dont l'état est rendu ; sans effet si le serveur n'en a rien dit
     */
    public void restore(long sequence) {
        if (sequence != heardSequence) {
            return;
        }
        after.computeIfAbsent(sequence, s -> new HashMap<>()).putAll(heard);
        Map<Body, double[]> before = after.computeIfAbsent(sequence - 1, s -> new HashMap<>());
        for (Body body : heard.keySet()) {
            before.put(body, tickBefore.getOrDefault(body, earlier.get(body)));
        }
    }

    /**
     * {@return les poses d'un corps avant un pas — après le pas d'avant, puis après celui d'avant lui —, comme le serveur lit
     * ses deux derniers ticks ; {@code null} si elles ne sont pas gardées}
     *
     * @param sequence la séquence du pas à venir
     * @param handle l'assembly
     * @param node le node du corps
     */
    public double[][] before(long sequence, int handle, int node) {
        Body body = new Body(handle, node);
        double[] now = after.getOrDefault(sequence - 1, Map.of()).get(body);
        double[] then = after.getOrDefault(sequence - 2, Map.of()).get(body);
        return now == null || then == null ? null : new double[][] {now, then};
    }

    /** Un corps un tick plus tôt, à ses vitesses. */
    private static double[] aTickEarlier(AssemblyStateView.Body body) {
        double[] p = body.pose();
        float[] v = body.linear();
        float[] w = body.angular();
        Quaternionf q = new Quaternionf((float) p[3], (float) p[4], (float) p[5], (float) p[6]);
        double speed = Math.sqrt((double) w[0] * w[0] + (double) w[1] * w[1] + (double) w[2] * w[2]);
        if (speed > 0.0) {
            q.premul(new Quaternionf().rotationAxis((float) (-speed * TICK), w[0], w[1], w[2])).normalize();
        }
        return new double[] {p[0] - v[0] * TICK, p[1] - v[1] * TICK, p[2] - v[2] * TICK, q.x(), q.y(), q.z(), q.w()};
    }
}
