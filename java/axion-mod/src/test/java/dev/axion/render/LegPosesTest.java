package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.gson.JsonParser;
import dev.axion.asset.Anatomy;
import dev.axion.net.LegsMessage;
import java.util.List;
import org.junit.jupiter.api.Test;

/** La pose des nodes d'une patte (ADR-219 D5) : la mathématique des deltas et leur jonction aux pistes. */
class LegPosesTest {

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /** Une chaîne droite de deux segments d'un demi-bloc, vers le bas, sans rotation de repos. */
    private static LegPoses.Chain droite() {
        return new LegPoses.Chain(new int[] {1, 2, 3},
                new float[][] {{0f, 1f, 0f}, {0f, 0.5f, 0f}, {0f, 0f, 0f}},
                new float[][] {IDENTITE, IDENTITE, IDENTITE});
    }

    private static float[] autourDeZ(double degres) {
        double demi = Math.toRadians(degres) / 2;
        return new float[] {0f, 0f, (float) Math.sin(demi), (float) Math.cos(demi)};
    }

    private static float[] delta(float[] deltas, int k) {
        return new float[] {deltas[k * 4], deltas[k * 4 + 1], deltas[k * 4 + 2], deltas[k * 4 + 3]};
    }

    @Test
    void unePatteAuReposNeTourneRien() {
        float[] deltas = LegPoses.rotations(droite(), new float[] {0f, 1f, 0f, 0f, 0.5f, 0f, 0f, 0f, 0f});
        for (int k = 0; k < 3; k++) {
            assertArrayEquals(IDENTITE, delta(deltas, k), 1e-6f);
        }
    }

    @Test
    void unGenouPlieDonneLesRotationsAttendues() {
        // La cuisse tournée de +30° autour de Z, le tibia de -30° : le genou avance de 0,25, le pied revient dessous.
        float x = 0.5f * (float) Math.sin(Math.toRadians(30));
        float y = 0.5f * (float) Math.cos(Math.toRadians(30));
        float[] deltas = LegPoses.rotations(droite(),
                new float[] {0f, 1f, 0f, x, 1f - y, 0f, 0f, 1f - 2 * y, 0f});

        assertArrayEquals(autourDeZ(30), delta(deltas, 0), 1e-5f);
        assertArrayEquals(autourDeZ(-60), delta(deltas, 1), 1e-5f);
        // Le pied garde son orientation de repos : il défait la rotation du tibia.
        assertArrayEquals(autourDeZ(30), delta(deltas, 2), 1e-5f);
    }

    @Test
    void avecDesRotationsDeReposLesNodesComposesCommeAuNatifTombentSurLesPoints() {
        float[][] repos = {{0f, 1f, 0f}, {0.1f, 0.5f, 0.05f}, {0f, 0f, 0f}};
        float demi = (float) Math.sqrt(0.5);
        float[][] rotations = {{demi, 0f, 0f, demi}, {0f, demi, 0f, demi}, {0f, 0f, demi, demi}};
        LegPoses.Chain chaine = new LegPoses.Chain(new int[] {0, 1, 2}, repos, rotations);
        // Des points posés aux longueurs de la chaîne, hors de tout plan commode.
        float[] premier = vers(repos[0], new float[] {0.3f, -0.4f, 0.2f}, longueur(repos[0], repos[1]));
        float[] second = vers(premier, new float[] {-0.2f, -0.5f, -0.3f}, longueur(repos[1], repos[2]));
        float[] deltas = LegPoses.rotations(chaine, new float[] {repos[0][0], repos[0][1], repos[0][2],
            premier[0], premier[1], premier[2], second[0], second[1], second[2]});

        // La composition du natif : la rotation de repos locale, puis le delta ; la position locale sous le parent.
        float[] monde = Motion.multiply(rotations[0], delta(deltas, 0));
        float[] position = repos[0];
        float[][] attendus = {premier, second};
        for (int k = 1; k < 3; k++) {
            float[] inverse = {-rotations[k - 1][0], -rotations[k - 1][1], -rotations[k - 1][2], rotations[k - 1][3]};
            float[] locale = Motion.multiply(inverse, rotations[k]);
            float[] ecart = tourne(inverse, new float[] {repos[k][0] - repos[k - 1][0],
                repos[k][1] - repos[k - 1][1], repos[k][2] - repos[k - 1][2]});
            float[] pose = tourne(monde, ecart);
            position = new float[] {position[0] + pose[0], position[1] + pose[1], position[2] + pose[2]};
            monde = Motion.multiply(monde, Motion.multiply(locale, delta(deltas, k)));
            assertArrayEquals(attendus[k - 1], position, 1e-5f, "le node " + k);
        }
        // Le pied garde son orientation de repos au repère du corps.
        float signe = Math.signum(monde[0] * rotations[2][0] + monde[1] * rotations[2][1]
                + monde[2] * rotations[2][2] + monde[3] * rotations[2][3]);
        assertArrayEquals(rotations[2],
                new float[] {monde[0] * signe, monde[1] * signe, monde[2] * signe, monde[3] * signe}, 1e-5f);
    }

    @Test
    void lesChainesSeResolventParLeursNomsEtLeursParents() {
        Anatomy anatomie = Anatomy.of(new int[] {-1, 0, 1, 0}, new int[] {0, 0, 0, 0},
                new float[] {0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 1, 0, 0, 0, 0, 0, 1},
                new int[0][]);
        var racine = JsonParser.parseString("{\"vehicle\":{\"legs\":{\"list\":["
                + "{\"chain\":[\"hanche\",\"pied\"]},{\"chain\":[\"hanche\",\"ailleurs\"]},"
                + "{\"chain\":[\"hanche\",\"absent\"]}]}}}").getAsJsonObject();

        List<LegPoses.Chain> chaines = LegPoses.chains(racine, List.of("corps", "hanche", "pied", "ailleurs"),
                anatomie);

        assertEquals(3, chaines.size());
        assertArrayEquals(new int[] {1, 2}, chaines.get(0).nodes());
        assertNull(chaines.get(1), "« ailleurs » n'est pas l'enfant de la hanche");
        assertNull(chaines.get(2), "un node absent de l'asset");
    }

    @Test
    void lesPattesSAjoutentAuxPistesEtLEmportentSurLeursNodes() {
        float[] pistes = new float[2 * ProceduralTracks.DELTA_FLOATS];
        pistes[0] = 5f;
        pistes[6] = 1f;
        pistes[7] = 9f;
        pistes[13] = 1f;
        float[] apparence = {0f, 2f, 1f, 1f, 1f, 0f, 0f, 1f, 1f, 1f, 1f, 1f, 0f, 0f};
        ProceduralTracks.Pose pose = new ProceduralTracks.Pose(new int[] {8, 2}, pistes, apparence);
        float y = 0.5f * (float) Math.cos(Math.toRadians(30));
        LegsMessage.Leg patte = new LegsMessage.Leg(0, 0, 0f, 255,
                new float[] {0f, 1f, 0f, 0.25f, 1f - y, 0f, 0f, 1f - 2 * y, 0f});

        ProceduralTracks.Pose jointe = LegPoses.merge(pose, List.of(droite()), List.of(patte));

        assertArrayEquals(new int[] {8, 2, 1, 3}, jointe.nodes());
        assertEquals(5f, jointe.deltas()[0], "la piste d'un autre node reste");
        assertEquals(0f, jointe.deltas()[ProceduralTracks.DELTA_FLOATS], "le node 2 est mené par la physique");
        assertEquals(autourDeZ(-60)[2], jointe.deltas()[ProceduralTracks.DELTA_FLOATS + 5], 1e-5f);
        assertEquals(0f, jointe.looks()[0], "l'apparence des pistes reste");
        assertEquals(1f, jointe.looks()[2 * ProceduralTracks.LOOK_FLOATS]);
        assertEquals(pose, LegPoses.merge(pose, List.of(), List.of(patte)), "sans chaîne, les pistes telles quelles");
    }

    private static float longueur(float[] a, float[] b) {
        return (float) Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1])
                + (a[2] - b[2]) * (a[2] - b[2]));
    }

    private static float[] vers(float[] depart, float[] direction, float longueur) {
        float norme = longueur(new float[3], direction);
        return new float[] {depart[0] + direction[0] / norme * longueur, depart[1] + direction[1] / norme * longueur,
            depart[2] + direction[2] / norme * longueur};
    }

    private static float[] tourne(float[] q, float[] v) {
        float[] inverse = {-q[0], -q[1], -q[2], q[3]};
        float[] r = Motion.multiply(Motion.multiply(q, new float[] {v[0], v[1], v[2], 0f}), inverse);
        return new float[] {r[0], r[1], r[2]};
    }
}
