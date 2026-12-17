package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.assembly.JointView;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-216 D4 : la source {@code joint.<nom>.command} et la vue typée d'un joint, lues sur une trame. */
class JointCommandSourcesTest {

    private static final JsonObject PELLE = JsonParser.parseString("""
            {"schema": 17, "asset": "t:pelle",
             "joints": [ {"name": "bras", "type": "revolute",
                          "motor": {"target": 0.0, "stiffness": 5.0, "max_force": 500.0, "max_speed": 1.0}},
                         {"name": "roue", "type": "revolute",
                          "motor": {"speed": 0.0, "max_force": 50.0, "max_speed": 2.0}},
                         {"name": "gond", "type": "revolute"} ]}
            """).getAsJsonObject();

    private static Motion mouvement() {
        Motion.Joint sans = new Motion.Joint(0.1f, 0.2f, 3f, 4f, Motion.Joint.JAMMED);
        Motion motion = new Motion(List.of(), List.of(sans, sans, sans), 0f, 0f);
        return motion.withSetpoints(Map.of(0, new Motion.Setpoint(0.8f, 0.5f, 500f),
                1, new Motion.Setpoint(Float.NaN, -1.5f, 50f)));
    }

    private static ProceduralTracks.Frame trame(Motion motion, Map<String, Float> recues) {
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> motion, recues);
    }

    @Test
    @DisplayName("ADR-216 D4 : la consigne appliquée, la cible d'un servo, la vitesse d'un moteur en vitesse")
    void commande() {
        SourceReader lecteur = new SourceReader(PELLE);
        ProceduralTracks.Frame trame = trame(mouvement(), Map.of());
        assertEquals(0.8f, (float) lecteur.read("joint.bras.command", trame));
        assertEquals(-1.5f, (float) lecteur.read("joint.roue.command", trame));
        assertTrue(Double.isNaN(lecteur.read("joint.gond.command", trame)), "sans consigne, pas d'état");
        Motion rompu = new Motion(List.of(), List.of(new Motion.Joint(0f, 0f, 0f, 0f, Motion.Joint.BROKEN)), 0f, 0f)
                .withSetpoints(Map.of(0, new Motion.Setpoint(0.8f, 0.5f, 500f)));
        assertTrue(Double.isNaN(lecteur.read("joint.bras.command", trame(rompu, Map.of()))),
                "rompu, le moteur n'applique plus rien");
        List<String> sources = ProceduralTracks.available(PELLE);
        assertTrue(sources.contains("joint.bras.command") && sources.contains("joint.roue.command"), sources::toString);
        assertTrue(!sources.contains("joint.gond.command"), sources::toString);
    }

    @Test
    @DisplayName("ADR-204 D6 : un passager qui ne prédit pas lit la consigne que le serveur lui envoie")
    void recue() {
        SourceReader lecteur = new SourceReader(PELLE);
        assertEquals(0.25, lecteur.read("joint.bras.command",
                trame(Motion.NONE, Map.of("joint.bras.command", 0.25f))), 0.0);
        JsonObject tableau = PELLE.deepCopy();
        tableau.add("dashboard", JsonParser.parseString(
                "{\"gauges\": [ {\"source\": \"joint.bras.command\"} ]}"));
        assertEquals(List.of("joint.bras.command"), ProceduralTracks.replicated(tableau),
                "les snapshots ne portent pas la consigne : le serveur l'envoie");
    }

    @Test
    @DisplayName("ADR-216 D2 : la vue d'un joint porte son type, ses grandeurs, ses drapeaux et sa consigne")
    void vue() {
        SourceReader lecteur = new SourceReader(PELLE);
        JointView bras = lecteur.joint("bras", trame(mouvement(), Map.of()));
        assertEquals(JointView.Type.REVOLUTE, bras.type());
        assertEquals(0.1, bras.position(), 1e-6);
        assertEquals(4.0, bras.torque(), 1e-6);
        assertTrue(bras.jammed() && !bras.broken());
        JointView.Setpoint consigne = bras.setpoint().orElseThrow();
        assertEquals(OptionalDouble.of(0.8f), consigne.target());
        assertEquals(500.0, consigne.maxForce(), 1e-6);
        assertTrue(lecteur.joint("roue", trame(mouvement(), Map.of())).setpoint().orElseThrow().target().isEmpty());
        assertTrue(lecteur.joint("gond", trame(mouvement(), Map.of())).setpoint().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> lecteur.joint("grappin", trame(mouvement(), Map.of())));
    }

    private static void assertThrows(Class<? extends Throwable> type, org.junit.jupiter.api.function.Executable run) {
        org.junit.jupiter.api.Assertions.assertThrows(type, run);
    }
}
