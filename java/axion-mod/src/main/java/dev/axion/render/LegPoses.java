package dev.axion.render;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.axion.asset.Anatomy;
import dev.axion.net.LegsMessage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * La pose des nodes d'une patte, tirée des points que le natif a posés (ADR-219 D5). Logique pure.
 *
 * <p>Pour les nodes {@code n_0..n_m} d'une chaîne, chacun parent du suivant, de repos {@code P_k} (position) et
 * {@code W_k} (rotation) au repère du corps porteur, et les points posés {@code Q_k} : {@code D_k} est la rotation du
 * plus court arc de {@code P_{k+1} − P_k} à {@code Q_{k+1} − Q_k}, {@code D_m} et {@code D_{−1}} l'identité — le pied
 * garde son orientation de repos au repère du corps —, et le delta de {@code n_k}, composé par le natif après sa rotation
 * de repos, est {@code W_k⁻¹ · D_{k−1}⁻¹ · D_k · W_k}, sans translation.
 */
public final class LegPoses {

    /** Une longueur en deçà de laquelle un segment n'a pas de direction, au carré. */
    private static final float DEGENERATE = 1e-12f;

    private static final float[] IDENTITY = {0f, 0f, 0f, 1f};

    /**
     * La chaîne d'une patte dans l'asset.
     *
     * @param nodes le rang de chaque node, de la hanche au pied
     * @param positions la position de repos de chacun au repère du corps porteur, en blocs
     * @param rotations sa rotation de repos au repère du corps porteur, {@code x, y, z, w}
     */
    public record Chain(int[] nodes, float[][] positions, float[][] rotations) {}

    private LegPoses() {
        throw new AssertionError("non instanciable");
    }

    /**
     * {@return la chaîne de chaque patte de {@code vehicle.legs.list}, à son rang ; {@code null} à celui d'une patte que
     * l'asset ne porte pas — un node absent, sans corps, ou dont le parent n'est pas le précédent ; vide sans pattes}
     *
     * @param root la definition
     * @param nodeNames le nom de chaque node de l'asset, à son rang
     * @param anatomy les nodes de l'asset sous la definition compilée
     */
    public static List<Chain> chains(JsonObject root, List<String> nodeNames, Anatomy anatomy) {
        if (!(root.get("vehicle") instanceof JsonObject vehicle) || !(vehicle.get("legs") instanceof JsonObject legs)
                || !(legs.get("list") instanceof JsonArray list)) {
            return List.of();
        }
        List<Chain> chains = new ArrayList<>(list.size());
        for (JsonElement leg : list) {
            chains.add(chain(leg.getAsJsonObject().getAsJsonArray("chain"), nodeNames, anatomy));
        }
        return chains;
    }

    private static Chain chain(JsonArray names, List<String> nodeNames, Anatomy anatomy) {
        int count = names.size();
        if (count < LegsMessage.MIN_POINTS) {
            return null;
        }
        int[] nodes = new int[count];
        float[][] positions = new float[count][];
        float[][] rotations = new float[count][];
        for (int k = 0; k < count; k++) {
            int node = nodeNames.indexOf(names.get(k).getAsString());
            if (node < 0 || node >= anatomy.size() || anatomy.body(node) < 0
                    || (k > 0 && anatomy.parent(node) != nodes[k - 1])) {
                return null;
            }
            nodes[k] = node;
            positions[k] = anatomy.translation(node);
            rotations[k] = anatomy.rotation(node);
        }
        return new Chain(nodes, positions, rotations);
    }

    /**
     * {@return le delta de rotation de chaque node d'une chaîne, quatre valeurs {@code x, y, z, w} à la suite}
     *
     * @param chain la chaîne au repos
     * @param posed les points posés, {@code x, y, z} à la suite, un par node
     * @throws IllegalArgumentException si leur nombre n'est pas celui des nodes
     */
    public static float[] rotations(Chain chain, float[] posed) {
        int count = chain.nodes().length;
        if (posed.length != count * 3) {
            throw new IllegalArgumentException(posed.length + " valeurs pour " + count + " nodes");
        }
        float[] deltas = new float[count * 4];
        float[] parent = IDENTITY;
        for (int k = 0; k < count; k++) {
            float[] turn = k + 1 < count ? arc(chain.positions()[k], chain.positions()[k + 1], posed, k, parent)
                    : IDENTITY;
            float[] rest = chain.rotations()[k];
            float[] delta = Motion.multiply(Motion.multiply(conjugate(rest), conjugate(parent)),
                    Motion.multiply(turn, rest));
            float norm = (float) Math.sqrt(delta[0] * delta[0] + delta[1] * delta[1] + delta[2] * delta[2]
                    + delta[3] * delta[3]);
            for (int value = 0; value < 4; value++) {
                deltas[k * 4 + value] = delta[value] / norm;
            }
            parent = turn;
        }
        return deltas;
    }

    /**
     * La rotation du plus court arc qui porte le segment de repos {@code from → to} sur le segment posé qui part du point
     * {@code k} ; {@code fallback} si l'un des deux n'a pas de longueur.
     */
    private static float[] arc(float[] from, float[] to, float[] posed, int k, float[] fallback) {
        float ax = to[0] - from[0];
        float ay = to[1] - from[1];
        float az = to[2] - from[2];
        float bx = posed[k * 3 + 3] - posed[k * 3];
        float by = posed[k * 3 + 4] - posed[k * 3 + 1];
        float bz = posed[k * 3 + 5] - posed[k * 3 + 2];
        float a = ax * ax + ay * ay + az * az;
        float b = bx * bx + by * by + bz * bz;
        if (!(a > DEGENERATE) || !(b > DEGENERATE)) {
            return fallback;
        }
        double scale = 1.0 / Math.sqrt((double) a * b);
        double x = (ay * bz - az * by) * scale;
        double y = (az * bx - ax * bz) * scale;
        double z = (ax * by - ay * bx) * scale;
        double w = 1.0 + (ax * bx + ay * by + az * bz) * scale;
        if (w < 1e-6) {
            // Demi-tour : un axe perpendiculaire au segment de repos, toujours le même.
            boolean alongZ = Math.abs(ax) < Math.abs(az);
            x = alongZ ? 0.0 : -ay;
            y = alongZ ? -az : ax;
            z = alongZ ? ay : 0.0;
            w = 0.0;
        }
        double norm = Math.sqrt(x * x + y * y + z * z + w * w);
        return new float[] {(float) (x / norm), (float) (y / norm), (float) (z / norm), (float) (w / norm)};
    }

    private static float[] conjugate(float[] q) {
        return new float[] {-q[0], -q[1], -q[2], q[3]};
    }

    /**
     * {@return la pose des pistes procédurales, augmentée de celle des pattes} Les nodes d'une chaîne sont menés par la
     * physique (R-930) : leur delta remplace celui qu'une piste leur donnerait, leur apparence reste celle des pistes. Une
     * patte sans chaîne ou dont le nombre de points ne concorde pas reste au repos.
     *
     * @param tracks la pose des pistes, ou {@code null}
     * @param chains la chaîne de chaque patte, à son rang
     * @param legs les pattes posées
     */
    public static ProceduralTracks.Pose merge(ProceduralTracks.Pose tracks, List<Chain> chains,
            List<LegsMessage.Leg> legs) {
        return merge(tracks, posed(chains, legs));
    }

    /**
     * {@return le delta de chaque node mené par une patte, par rang de node} Ce que {@link #merge(ProceduralTracks.Pose, Map)}
     * pose sur les pistes : calculé une fois, il sert à plusieurs images quand le marcheur est loin (niveau de détail,
     * {@link LegPoseLod}).
     *
     * @param chains la chaîne de chaque patte, à son rang
     * @param legs les pattes posées
     */
    public static Map<Integer, float[]> posed(List<Chain> chains, List<LegsMessage.Leg> legs) {
        Map<Integer, float[]> posed = new LinkedHashMap<>();
        for (LegsMessage.Leg leg : legs) {
            Chain chain = leg.index() < chains.size() ? chains.get(leg.index()) : null;
            float[] points = leg.points();
            if (chain == null || points.length != chain.nodes().length * 3) {
                continue;
            }
            float[] rotations = rotations(chain, points);
            for (int k = 0; k < chain.nodes().length; k++) {
                float[] delta = new float[ProceduralTracks.DELTA_FLOATS];
                System.arraycopy(rotations, k * 4, delta, 3, 4);
                posed.put(chain.nodes()[k], delta);
            }
        }
        return posed;
    }

    /**
     * {@return la pose des pistes, augmentée de celle des nodes que des pattes mènent} Voir
     * {@link #merge(ProceduralTracks.Pose, List, List)}.
     *
     * @param tracks la pose des pistes, ou {@code null}
     * @param driven le delta de chaque node mené, par rang de node, de {@link #posed} ; non modifié
     */
    public static ProceduralTracks.Pose merge(ProceduralTracks.Pose tracks, Map<Integer, float[]> driven) {
        if (driven.isEmpty()) {
            return tracks;
        }
        Map<Integer, float[]> posed = new LinkedHashMap<>(driven);
        int kept = tracks == null ? 0 : tracks.nodes().length;
        int added = posed.size();
        for (int slot = 0; slot < kept; slot++) {
            if (posed.containsKey(tracks.nodes()[slot])) {
                added--;
            }
        }
        int size = kept + added;
        int[] nodes = new int[size];
        float[] deltas = new float[size * ProceduralTracks.DELTA_FLOATS];
        float[] looks = null;
        if (tracks != null) {
            System.arraycopy(tracks.nodes(), 0, nodes, 0, kept);
            System.arraycopy(tracks.deltas(), 0, deltas, 0, kept * ProceduralTracks.DELTA_FLOATS);
            if (tracks.looks() != null) {
                looks = new float[size * ProceduralTracks.LOOK_FLOATS];
                java.util.Arrays.fill(looks, 1f);
                System.arraycopy(tracks.looks(), 0, looks, 0, kept * ProceduralTracks.LOOK_FLOATS);
            }
        }
        for (int slot = 0; slot < kept; slot++) {
            float[] delta = posed.remove(nodes[slot]);
            if (delta != null) {
                System.arraycopy(delta, 0, deltas, slot * ProceduralTracks.DELTA_FLOATS,
                        ProceduralTracks.DELTA_FLOATS);
            }
        }
        int slot = kept;
        for (Map.Entry<Integer, float[]> node : posed.entrySet()) {
            nodes[slot] = node.getKey();
            System.arraycopy(node.getValue(), 0, deltas, slot * ProceduralTracks.DELTA_FLOATS,
                    ProceduralTracks.DELTA_FLOATS);
            slot++;
        }
        return new ProceduralTracks.Pose(nodes, deltas, looks);
    }
}
