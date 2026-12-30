package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.api.vehicle.VehicleView;
import dev.axion.api.vehicle.WheelView;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.net.MotorStates;
import dev.axion.render.ProceduralTracks;
import dev.axion.render.SourceReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalDouble;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A412 : la source {@code thruster.<n>.rpm} et {@link VehicleView#thrusterRpm}, là où l'arbre mène le propulseur. */
class ShaftRpmSourceTest {

    private static final JsonObject AVION = JsonParser.parseString("""
            { "schema": 22, "kind": "vehicle", "propulsion": { "thrusters": [
                { "name": "tuyere", "node": "t", "drive": "direct", "max_thrust": 100 },
                { "name": "helice", "node": "h", "drive": "shaft", "max_thrust": 4000 } ] } }
            """).getAsJsonObject();

    private static ProceduralTracks.Frame trame(float regime) {
        Interpolation.VehiclePose pose = new Interpolation.VehiclePose(0f, 0f, 0, 0, 0f, 0f, 0f, 0f, 3f, 3f, 0f, 0f,
                0f, 0f, 0f, MotorStates.NONE, new float[] {1f, 0f}, 0f, 0f, 0f, regime);
        return new ProceduralTracks.Frame(List.of(), new double[0], pose, AssemblyState.VariableValues.NONE,
                new boolean[0], 0.0, 0f, 15f, 0f, new double[0]);
    }

    @Test
    @DisplayName("T-1598 : thruster.<n>.rpm est le régime de l'arbre, moteur coupé compris ; un propulseur direct n'en a pas")
    void laSource() {
        assertEquals(1850.0, ProceduralTracks.probe(AVION, "thruster.helice.rpm").read(trame(1850f)), 1e-3,
                "poussée nulle et moteur arrêté : l'autorotation se lit");
        assertEquals(-600.0, ProceduralTracks.probe(AVION, "thruster.helice.rpm").read(trame(-600f)), 1e-3);
        assertNull(ProceduralTracks.probe(AVION, "thruster.tuyere.rpm"), "direct");
        assertNull(ProceduralTracks.probe(AVION, "thruster.inconnu.rpm"));
        List<String> sues = ProceduralTracks.available(AVION);
        assertTrue(sues.contains("thruster.helice.rpm"));
        assertFalse(sues.contains("thruster.tuyere.rpm"));
        JsonObject lue = AVION.deepCopy();
        lue.add("procedural", JsonParser.parseString("[{ \"node\": \"h\", \"channel\": \"rotation\", \"axis\": \"z\","
                + " \"source\": \"thruster.helice.rpm\" }]"));
        assertEquals(List.of(), ProceduralTracks.replicated(lue), "il voyage dans l'état du véhicule, pas en plus");
    }

    @Test
    @DisplayName("T-1599 : la source s'ouvre au schéma 22 ; au schéma 21, la definition est refusée")
    void leSchema() throws IOException {
        JsonObject sousMarin = JsonParser.parseString(Files.readString(Path.of(System.getProperty("axion.repo.dir"),
                "content", "examples", "axion", "definitions", "example", "submarine.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        sousMarin.getAsJsonArray("procedural").get(0).getAsJsonObject().addProperty("source", "thruster.helice.rpm");
        sousMarin.addProperty("schema", 22);
        assertEquals(List.of(), DefinitionChecker.check(sousMarin).stream().map(Object::toString).toList());
        sousMarin.addProperty("schema", 21);
        List<String> refus = DefinitionChecker.check(sousMarin).stream().map(Object::toString).toList();
        assertEquals(2, refus.size(), "la piste et la jauge : " + refus);
        assertTrue(refus.stream().allMatch(motif -> motif.contains("« rpm » inconnu pour thruster")), refus.toString());
    }

    @Test
    @DisplayName("T-1599 : VehicleView.thrusterRpm lit la même valeur que la source ; vide pour un direct ou un inconnu")
    void lApi() {
        SourceReader lecteur = new SourceReader(AVION);
        VehicleView vue = new Vue(lecteur.at(() -> trame(1850f)));
        assertEquals(OptionalDouble.of(1850.0), vue.thrusterRpm("helice"));
        assertEquals(OptionalDouble.of(0.0), new Vue(lecteur.at(() -> trame(0f))).thrusterRpm("helice"), "arrêté");
        assertEquals(OptionalDouble.empty(), vue.thrusterRpm("tuyere"));
        assertEquals(OptionalDouble.empty(), vue.thrusterRpm("inconnu"));
        assertEquals(OptionalDouble.empty(), new Vue(nom -> Double.NaN).thrusterRpm("helice"), "inconnu de ce côté");
    }

    /** Une vue qui ne lit que ses sources. */
    private record Vue(java.util.function.ToDoubleFunction<String> sources) implements VehicleView {
        @Override
        public double source(String name) {
            return sources.applyAsDouble(name);
        }

        @Override
        public double speed() {
            return 0;
        }

        @Override
        public double rpm() {
            return 0;
        }

        @Override
        public int gear() {
            return 0;
        }

        @Override
        public DriverInput input() {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<WheelView> wheels() {
            return List.of();
        }

        @Override
        public double variable(String name) {
            throw new IllegalArgumentException(name);
        }

        @Override
        public double parameter(String name) {
            throw new IllegalArgumentException(name);
        }

        @Override
        public boolean hasParameter(String name) {
            return false;
        }
    }
}
