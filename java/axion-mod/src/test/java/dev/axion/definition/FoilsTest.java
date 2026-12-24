package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.assembly.Parameters;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-214 D4 (schéma 18) : les surfaces portantes à incidence — leur profil, par paramètres ou par table, compilé en une
 * seule table ; leur gouverne ; leurs refus nommés ; leurs facteurs d'instance ; leur section de {@code DEFN} 11.
 */
class FoilsTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/planeur.glb")::contains);

    /** Un planeur : une aile par paramètres, une profondeur par table au tangage, un volet que pose une variable. */
    private static JsonObject planeur() {
        return JsonParser.parseString("""
                {
                  "schema": 18,
                  "asset": "mymod:models/planeur.glb",
                  "kind": "vehicle",
                  "physics": { "mass": 300.0, "collides_with": ["world"] },
                  "aero": {
                    "drag_coefficient": 0.1, "frontal_area": 1.0,
                    "surfaces": [
                      { "name": "aile", "node": "aile", "area": 12,
                        "foil": { "cl_alpha": 5.5, "alpha_zero": -2, "stall_angle": 14, "cd0": 0.012,
                                  "induced_drag": 0.04 } },
                      { "name": "profondeur", "node": "queue", "area": 2,
                        "foil": { "table": [[-180, 0, 1.2], [-12, -1.1, 0.06], [0, 0, 0.01], [12, 1.1, 0.06],
                                            [20, 0.6, 0.5], [180, 0, 1.2]] },
                        "control": { "input": "pitch", "gain": -1, "rate": 60, "max_deflection": 20,
                                     "effectiveness": 0.4 } },
                      { "name": "volet", "node": "aile", "area": 1,
                        "foil": { "cl_alpha": 5, "stall_angle": 12, "cd0": 0.02 },
                        "control": { "source": "var.volets", "rate": 10, "max_deflection": 40 } }
                    ]
                  },
                  "variables": { "volets": { "type": "float", "min": 0, "max": 1, "replicate": "all" } }
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/planeur.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = planeur();
        mutation.accept(root);
        return assertThrows(DefinitionException.class, () -> read(root)).path();
    }

    private static JsonObject surface(JsonObject root, int rank) {
        return root.getAsJsonObject("aero").getAsJsonArray("surfaces").get(rank).getAsJsonObject();
    }

    private static double cl(List<double[]> table, double degrees) {
        double alpha = Math.toRadians(degrees);
        for (int i = 1; i < table.size(); i++) {
            double[] lo = table.get(i - 1);
            double[] hi = table.get(i);
            if (alpha <= hi[0]) {
                return lo[1] + (hi[1] - lo[1]) * (alpha - lo[0]) / (hi[0] - lo[0]);
            }
        }
        return table.get(table.size() - 1)[1];
    }

    @Test
    @DisplayName("ADR-214 D4 : un planeur se lit ; ses surfaces, leurs gouvernes et leurs sources dans l'ordre")
    void seLit() throws DefinitionException {
        Definition definition = read(planeur());
        List<Foils.Foil> foils = Foils.of(definition.root());
        assertEquals(List.of("aile", "profondeur", "volet"), Foils.names(definition.root()));
        assertEquals(Foils.CONTROL_NONE, foils.get(0).control());
        assertEquals(Foils.CONTROL_PITCH, foils.get(1).control());
        assertEquals(-1.0, foils.get(1).gain());
        assertEquals(Math.toRadians(60), foils.get(1).rate(), 1e-12);
        assertEquals(Math.toRadians(20), foils.get(1).maxDeflection(), 1e-12);
        assertEquals(0.4, foils.get(1).effectiveness());
        assertEquals(Foils.CONTROL_COMMANDED, foils.get(2).control());
        assertEquals(1.0, foils.get(2).gain(), "gain 1 sans déclaration");
        assertEquals(1.0, foils.get(2).effectiveness(), "toute la surface se braque sans déclaration");
        assertEquals(java.util.Arrays.asList(null, null, "var.volets"), Foils.commands(definition.root()));
        // Les sources surface.<nom>.* que /axion sources propose, au schéma 18.
        List<String> sources = dev.axion.render.ProceduralTracks.available(definition.root());
        for (String champ : List.of("deflection", "alpha", "lift", "stalled")) {
            assertTrue(sources.contains("surface.profondeur." + champ), champ);
        }
    }

    @Test
    @DisplayName("ADR-214 Q1 : les paramètres se compilent en une table — linéaire jusqu'au décrochage, puis une plaque")
    void parametresCompiles() throws DefinitionException {
        List<double[]> table = Foils.of(read(planeur()).root()).get(0).table();
        for (int i = 1; i < table.size(); i++) {
            assertTrue(table.get(i)[0] > table.get(i - 1)[0], "incidence strictement croissante");
        }
        assertEquals(-Math.PI, table.get(0)[0], 1e-12);
        assertEquals(Math.PI, table.get(table.size() - 1)[0], 1e-12);
        assertEquals(0.0, cl(table, -2), 1e-12, "alpha_zero : aucune portance");
        assertEquals(5.5 * Math.toRadians(2), cl(table, 0), 1e-12, "un profil cambré porte à incidence nulle");
        double max = cl(table, 12);
        assertEquals(5.5 * Math.toRadians(14), max, 1e-12, "le maximum au décrochage");
        assertTrue(cl(table, 14) < 0.7 * max, "deux degrés plus loin, la portance est tombée : " + cl(table, 14));
        Foils.Foil aile = Foils.of(read(planeur()).root()).get(0);
        assertEquals(Math.toRadians(-16), aile.stallLow(), 1e-12);
        assertEquals(Math.toRadians(12), aile.stallHigh(), 1e-12);
        assertTrue(table.size() <= Foils.MAX_POINTS);
        // Le profil d'une table : son décrochage est l'incidence de ses cl extrêmes.
        Foils.Foil profondeur = Foils.of(read(planeur()).root()).get(1);
        assertEquals(Math.toRadians(-12), profondeur.stallLow(), 1e-12);
        assertEquals(Math.toRadians(12), profondeur.stallHigh(), 1e-12);
    }

    @Test
    @DisplayName("ADR-214 D4 : refus nommés — sans profil, table et paramètres ensemble, table non croissante, gouverne"
            + " ambiguë ou incomplète, champ inconnu")
    void refus() {
        assertEquals("$.aero.surfaces[0]", refus(root -> surface(root, 0).remove("foil")));
        assertEquals("$.aero.surfaces[1].foil", refus(root ->
                surface(root, 1).getAsJsonObject("foil").addProperty("cd0", 0.01)));
        assertEquals("$.aero.surfaces[1].foil.table[2]", refus(root ->
                surface(root, 1).getAsJsonObject("foil").getAsJsonArray("table").get(2).getAsJsonArray()
                        .set(0, new com.google.gson.JsonPrimitive(-20))));
        assertEquals("$.aero.surfaces[1].foil.table[2]", refus(root ->
                surface(root, 1).getAsJsonObject("foil").getAsJsonArray("table").get(2).getAsJsonArray()
                        .set(2, new com.google.gson.JsonPrimitive(-0.01))));
        assertEquals("$.aero.surfaces[0].foil", refus(root ->
                surface(root, 0).getAsJsonObject("foil").remove("cl_alpha")));
        assertEquals("$.aero.surfaces[2].control", refus(root ->
                surface(root, 2).getAsJsonObject("control").addProperty("input", "roll")));
        assertEquals("$.aero.surfaces[1].control", refus(root ->
                surface(root, 1).getAsJsonObject("control").remove("rate")));
        assertEquals("$.aero.surfaces[1].control.gain", refus(root ->
                surface(root, 1).getAsJsonObject("control").addProperty("gain", 2)));
        assertEquals("$.aero.surfaces[0].cl", refus(root -> surface(root, 0).addProperty("cl", 0.5)));
        assertEquals("$.aero.surfaces[1].name", refus(root -> surface(root, 1).addProperty("name", "aile")));
        // Au schéma 17, une surface n'a ni nom ni profil : la loi d'avant (ADR-214 Q2).
        assertEquals("$.aero.surfaces[0].name", refus(root -> root.addProperty("schema", 17)));
    }

    @Test
    @DisplayName("ADR-214 D4, CAP-96 : la portance et la traînée de chaque surface sont des paramètres d'instance")
    void parametres() throws DefinitionException {
        Tuning tuning = Tuning.of("mymod:planeur", read(planeur()).root(), VehicleExtensions.current());
        int portance = tuning.indexOf(Parameters.surfaceLift("aile"));
        assertTrue(portance >= 0, "surface.aile.lift existe");
        assertEquals(1.0, tuning.parameters().get(portance).base());
        assertTrue(tuning.indexOf(Parameters.surfaceDrag("volet")) >= 0);
        assertEquals("axion.parameter.surface.lift", Parameters.translationKey("surface.aile.lift"));
        assertEquals("axion.parameter.surface.drag", Parameters.translationKey("surface.aile.drag"));
        Revisions revisions = Revisions.of(JsonParser.parseString("{\"schema\": 18, \"revision\": 2, \"migrations\":"
                + " [{\"from\": 1, \"rename\": {\"surfaces\": {\"aile\": \"voilure\"}}}]}").getAsJsonObject());
        assertEquals("surface.voilure.lift",
                revisions.migrations().get(0).of("parameters").get("surface.aile.lift"), "le réglage suit la surface");
        assertTrue(Revisions.kinds(18).contains("surfaces"));
        assertTrue(!Revisions.kinds(17).contains("surfaces"));
        // ADR-219 D8 : les pattes et les allures, au même schéma ; les catégories des schémas d'avant ne bougent pas.
        assertTrue(Revisions.kinds(18).containsAll(java.util.List.of("legs", "gaits")));
        assertEquals("loads", Revisions.kinds(17).get(Revisions.kinds(17).size() - 1));
        assertEquals("thrusters", Revisions.kinds(12).get(Revisions.kinds(12).size() - 1));
        assertEquals("stores", Revisions.kinds(8).get(Revisions.kinds(8).size() - 1));
        assertEquals("parameters", Revisions.kinds(7).get(Revisions.kinds(7).size() - 1));
    }

    @Test
    @DisplayName("ADR-214 D4 : la section des profils de DEFN 11 — nombre, chaque profil et sa table, au natif")
    void section() throws DefinitionException {
        JsonObject root = read(planeur()).root();
        int size = Foils.size(root);
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        Foils.write(root, out);
        assertEquals(size, out.position(), "la taille annoncée est celle écrite");
        out.flip();
        assertEquals(3, out.getShort());
        assertEquals(0, out.getShort());
        List<Foils.Foil> foils = Foils.of(root);
        for (Foils.Foil foil : foils) {
            assertEquals(foil.control(), out.get());
            int points = Byte.toUnsignedInt(out.get());
            assertEquals(foil.table().size(), points);
            assertEquals(0, out.getShort());
            float[] fields = new float[6];
            for (int i = 0; i < 6; i++) {
                fields[i] = out.getFloat();
            }
            assertArrayEquals(new float[] {(float) foil.gain(), (float) foil.rate(), (float) foil.maxDeflection(),
                    (float) foil.effectiveness(), (float) foil.stallLow(), (float) foil.stallHigh()}, fields);
            for (int p = 0; p < points; p++) {
                float alpha = out.getFloat();
                assertTrue(alpha >= -(float) Math.PI && alpha <= (float) Math.PI, "dans [−π ; π] au sens du f32");
                out.getFloat();
                assertTrue(out.getFloat() >= 0f);
            }
        }
        assertEquals(0, out.remaining());
        // Avant le schéma 18 : aucun profil, l'en-tête seul.
        JsonObject ancien = planeur();
        ancien.addProperty("schema", 17);
        assertEquals(Foils.HEADER_BYTES, Foils.size(ancien));
    }
}
