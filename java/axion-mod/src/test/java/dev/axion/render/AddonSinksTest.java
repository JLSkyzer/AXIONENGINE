package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.content.ChannelOutput;
import dev.axion.api.content.ChannelSink;
import dev.axion.definition.VehicleExtensions;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190 D2 : les pistes qui alimentent le canal d'un mod, et la remise de leurs valeurs à son puits. */
class AddonSinksTest {

    private VehicleExtensions avant;

    @BeforeEach
    void garder() {
        avant = VehicleExtensions.current();
        AddonSinks.reset();
        AddonSinks.limit(3);
        VehicleExtensions.publish(VehicleExtensions.NONE.withAddonChannels(Map.of("monmod:son",
                new VehicleExtensions.ChannelEntry("monmod:son", "monmod", output -> { }))));
    }

    @AfterEach
    void rendre() {
        VehicleExtensions.publish(avant);
        AddonSinks.reset();
        AddonSinks.limit(20);
    }

    private static ProceduralTracks pistes(String procedural) {
        JsonObject root = JsonParser.parseString("{ \"schema\": 10, \"procedural\": " + procedural + " }")
                .getAsJsonObject();
        return ProceduralTracks.of(root, List.of("caisse", "pot"), note -> { });
    }

    private static ProceduralTracks.Frame trame(double seconds, float forward) {
        Interpolation.VehiclePose vehicule = new Interpolation.VehiclePose(1500f, 0.5f, 2, 0, 0.8f, 0.1f, -0.2f, 1f,
                Math.abs(forward), forward, 0f, 0f, 0f, 0f, 0f);
        return new ProceduralTracks.Frame(List.of(), new double[0], vehicule,
                AssemblyState.VariableValues.NONE, new boolean[0], seconds, 0f, 0f, 0f);
    }

    @Test
    @DisplayName("D2 : une piste de canal d'addon ne pose aucun delta ; elle rend sa valeur et son node, porte comprise")
    void uneValeurSansDelta() {
        ProceduralTracks tracks = pistes("""
                [ { "node": "pot", "channel": "monmod:son", "source": "vehicle.speed", "scale": 2.0, "clamp": [0, 10] },
                  { "node": "caisse", "channel": "monmod:son", "source": "vehicle.speed", "gate": "vehicle.handbrake" } ]
                """);
        assertTrue(tracks.isEmpty(), "aucune piste à pousser au natif");
        assertTrue(tracks.hasSinks());
        assertNull(tracks.evaluate(trame(0.0, 6f), new ProceduralTracks.State()));
        assertEquals(List.of(new ProceduralTracks.Sent("monmod:son", 1, 10.0),
                        new ProceduralTracks.Sent("monmod:son", 0, 6.0)),
                tracks.sinks(trame(0.0, 6f), new ProceduralTracks.State()));
    }

    @Test
    @DisplayName("D2 : le lissage d'une piste de canal d'addon avance de l'image précédente, à part des deltas")
    void lissee() {
        ProceduralTracks tracks = pistes("""
                [ { "node": "pot", "channel": "monmod:son", "source": "vehicle.speed", "smoothing": 1.0 },
                  { "node": "caisse", "channel": "translation", "axis": "y", "source": "vehicle.speed",
                    "smoothing": 1.0 } ]
                """);
        ProceduralTracks.State state = new ProceduralTracks.State();
        tracks.evaluate(trame(0.0, 0f), state);
        assertEquals(0.0, tracks.sinks(trame(0.0, 0f), state).get(0).value());
        tracks.evaluate(trame(1.0, 10f), state);
        double lisse = tracks.sinks(trame(1.0, 10f), state).get(0).value();
        assertEquals(10.0 * (1.0 - Math.exp(-1.0)), lisse, 1e-9);
    }

    @Test
    @DisplayName("D2 : un canal qu'aucun mod n'enregistre n'alimente rien")
    void inconnuIgnore() {
        ProceduralTracks tracks = pistes("""
                [ { "node": "pot", "channel": "monmod:absent", "source": "vehicle.speed" } ]
                """);
        assertTrue(tracks.isEmpty() && !tracks.hasSinks());
    }

    @Test
    @DisplayName("D2 : un puits qui lève assez de fois de suite est désactivé pour la session ; un succès efface")
    void lesFautesDesactivent() {
        List<Double> recues = new ArrayList<>();
        boolean[] casse = {true};
        ChannelSink fragile = output -> {
            if (casse[0]) {
                throw new IllegalStateException("cassé");
            }
            recues.add(output.value());
        };
        VehicleExtensions.ChannelEntry entree = new VehicleExtensions.ChannelEntry("monmod:fragile", "monmod",
                fragile);
        AddonSinks.send(entree, sortie(1.0));
        AddonSinks.send(entree, sortie(2.0));
        casse[0] = false;
        AddonSinks.send(entree, sortie(3.0));
        casse[0] = true;
        AddonSinks.send(entree, sortie(4.0));
        AddonSinks.send(entree, sortie(5.0));
        AddonSinks.send(entree, sortie(6.0));
        casse[0] = false;
        AddonSinks.send(entree, sortie(7.0));
        assertEquals(List.of(3.0), recues);
    }

    @Test
    @DisplayName("D2 : un succès efface les fautes : deux avant, deux après, le puits reçoit encore")
    void unSuccesEfface() {
        List<Double> recues = new ArrayList<>();
        boolean[] casse = {true};
        VehicleExtensions.ChannelEntry entree = new VehicleExtensions.ChannelEntry("monmod:fragile", "monmod",
                output -> {
                    if (casse[0]) {
                        throw new IllegalStateException("cassé");
                    }
                    recues.add(output.value());
                });
        for (int tour = 0; tour < 2; tour++) {
            casse[0] = true;
            AddonSinks.send(entree, sortie(1.0));
            AddonSinks.send(entree, sortie(2.0));
            casse[0] = false;
            AddonSinks.send(entree, sortie(3.0 + tour));
        }
        assertEquals(List.of(3.0, 4.0), recues);
    }

    private static ChannelOutput sortie(double value) {
        return new ChannelOutput(new UUID(1L, 2L), 7, "monmod:objet", "monmod:fragile", "pot", value, 0, 0, 0,
                0f, 0f, 0f, 1f);
    }
}
