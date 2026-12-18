package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-213 D7 : les sources de l'eau — {@code body.depth}, {@code body.fluid_density}, {@code thruster.<n>.immersion},
 * {@code ballast.<n>.level} — se lisent par le même code partout, sur ce que la trame sait de l'eau.
 */
class WaterSourcesTest {

    private static final JsonObject SOUS_MARIN = JsonParser.parseString("{\"schema\": 18, \"asset\": \"t:sm\","
            + " \"bodies\": [{\"name\": \"coque\"}, {\"name\": \"kiosque\", \"root_node\": \"kiosque\"}],"
            + " \"propulsion\": {\"thrusters\": [{\"name\": \"helice\", \"node\": \"helice\", \"drive\": \"direct\","
            + "  \"max_thrust\": 900, \"medium\": \"water\", \"diameter\": 0.5}]},"
            + " \"water\": {\"ballasts\": [{\"name\": \"avant\", \"node\": \"caisse\", \"capacity\": 1, \"rate\": 0.1,"
            + "  \"command\": {\"source\": \"var.p\"}}]}}").getAsJsonObject();

    /** Une mer dont la surface est à y = 60, de masse volumique 1 025 kg/m³, de l'air au-dessus. */
    private static final Motion.FluidProbe MER = new Motion.FluidProbe() {
        @Override
        public double depth(double x, double y, double z) {
            return Math.max(0.0, 60.0 - y);
        }

        @Override
        public double density(double x, double y, double z) {
            return y <= 60.0 ? 1025.0 : 0.0;
        }

        @Override
        public double immersion(double x, double y, double z, double height) {
            return Math.max(0.0, Math.min(1.0, (60.0 - (y - height / 2.0)) / height));
        }
    };

    private static ProceduralTracks.Frame trame(Motion motion) {
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> motion, Map.of());
    }

    private static Motion plonge() {
        return new Motion(List.of(
                new Motion.Body(new double[] {10.0, 52.5, 3.0}, new float[] {0, 0, 0, 1}, new float[3], new float[3],
                        0f, 1f, 1f),
                new Motion.Body(new double[] {10.0, 61.0, 3.0}, new float[] {0, 0, 0, 1}, new float[3], new float[3],
                        0f, 0f, 0f)), List.of(), 0f, 1f)
                .withWater(new Motion.Water(new float[] {0.75f}, new float[] {0.4f}, MER));
    }

    @Test
    @DisplayName("ADR-213 D7 : profondeur et densité au corps, immersion d'un propulseur, niveau d'un ballast")
    void lesSources() {
        SourceReader lecteur = new SourceReader(SOUS_MARIN);
        ProceduralTracks.Frame trame = trame(plonge());
        assertEquals(7.5, lecteur.read("body.depth", trame), 1e-9, "le corps racine, 7,5 blocs sous la surface");
        assertEquals(1025.0, lecteur.read("body.fluid_density", trame), 0.0);
        assertEquals(7.5, lecteur.read("body.coque.depth", trame), 1e-9);
        assertEquals(0.0, lecteur.read("body.kiosque.depth", trame), 0.0, "hors de l'eau, 0");
        assertEquals(0.0, lecteur.read("body.kiosque.fluid_density", trame), 0.0);
        assertEquals(0.4, lecteur.read("thruster.helice.immersion", trame), 1e-6);
        assertEquals(0.75, lecteur.read("ballast.avant.level", trame), 1e-6);
        assertThrows(IllegalArgumentException.class, () -> lecteur.read("ballast.arriere.level", trame),
                "un ballast que la definition n'a pas");
        assertThrows(IllegalArgumentException.class, () -> lecteur.read("ballast.avant.mass", trame));
    }

    @Test
    @DisplayName("ADR-213 D7 : sans ce que la trame sait de l'eau, les sources restent sans état")
    void lInconnu() {
        Motion sec = new Motion(List.of(new Motion.Body(new double[] {0, 70, 0}, new float[] {0, 0, 0, 1},
                new float[3], new float[3], 0f, 0f, 0f)), List.of(), 0f, 0f);
        for (String source : List.of("body.depth", "body.fluid_density", "thruster.helice.immersion",
                "ballast.avant.level")) {
            assertTrue(Double.isNaN(ProceduralTracks.probe(SOUS_MARIN, source).read(trame(sec))), source);
        }
    }

    @Test
    @DisplayName("ADR-213 D7 : /axion sources les propose")
    void disponibles() {
        List<String> sources = ProceduralTracks.available(SOUS_MARIN);
        for (String source : List.of("body.depth", "body.fluid_density", "body.kiosque.depth",
                "thruster.helice.immersion", "ballast.avant.level")) {
            assertTrue(sources.contains(source), source);
        }
    }

    @Test
    @DisplayName("ADR-213 D7 : le point d'un node se place à la pose de son corps")
    void pointDUnNode() {
        Motion.Body tourne = new Motion.Body(new double[] {1.0, 2.0, 3.0},
                new float[] {0f, (float) Math.sin(Math.PI / 4), 0f, (float) Math.cos(Math.PI / 4)}, null, null, 0f, 0f,
                0f);
        double[] point = Motion.pointOf(tourne, new float[] {0f, 0f, -2f});
        assertEquals(1.0 - 2.0, point[0], 1e-6, "un quart de tour à gauche : l'avant regarde −X");
        assertEquals(2.0, point[1], 1e-6);
        assertEquals(3.0, point[2], 1e-6);
        assertEquals(null, Motion.pointOf(null, new float[3]));
    }
}
