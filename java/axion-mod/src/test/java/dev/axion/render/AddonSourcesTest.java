package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.vehicle.AddonSource;
import dev.axion.definition.VehicleExtensions;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190 D1 : les sources d'un mod, lues sur la vue qu'une trame donne. */
class AddonSourcesTest {

    private static final JsonObject VEHICULE = JsonParser.parseString("""
            { "schema": 10,
              "wheels": [ { "node": "roue_avant" } ],
              "variables": { "charge": { "type": "float", "default": 2.0, "min": 0, "max": 10 } } }
            """).getAsJsonObject();

    private VehicleExtensions avant;

    @BeforeEach
    void garder() {
        avant = VehicleExtensions.current();
        AddonReads.reset();
        AddonReads.limit(3);
    }

    @AfterEach
    void rendre() {
        VehicleExtensions.publish(avant);
        AddonReads.reset();
        AddonReads.limit(20);
    }

    private static void publier(Map<String, AddonSource> sources) {
        Map<String, VehicleExtensions.SourceEntry> entries = new java.util.HashMap<>();
        sources.forEach((id, source) -> entries.put(id,
                new VehicleExtensions.SourceEntry(id, id.substring(0, id.indexOf(':')), source)));
        VehicleExtensions.publish(VehicleExtensions.NONE.withAddonSources(entries));
    }

    private static ProceduralTracks.Frame trame() {
        Interpolation.VehiclePose vehicule = new Interpolation.VehiclePose(1500f, 0.5f, 2, 0, 0.8f, 0.1f, -0.2f, 1f,
                6f, -6f, 0f, 0f, 0f, 0f, 0.5f);
        return new ProceduralTracks.Frame(
                List.of(new Interpolation.WheelPose(0.25f, 4f, 0.1f, true, 0.5f)), new double[] {0.0}, vehicule,
                new AssemblyState.VariableValues(1, 1L, new float[] {7f}), new boolean[0], 3.0, 0f, 0f, 0f)
                .withParameters(() -> new ProceduralTracks.ParameterValues(List.of("mass"), new double[] {900.0}));
    }

    private static double lire(String source) {
        ProceduralTracks.Probe probe = ProceduralTracks.probe(VEHICULE, source);
        return probe.read(trame());
    }

    @Test
    @DisplayName("D1 : la source d'un mod lit la vue de la trame : vitesse, entrée, roues, mouillé, variables, paramètres,"
            + " A.4")
    void laVueEstCelleDeLaTrame() {
        List<String> vu = new ArrayList<>();
        publier(Map.of("monmod:tout", view -> {
            vu.add("v=" + view.speed() + " rpm=" + view.rpm() + " g=" + view.gear());
            vu.add("acc=" + view.input().throttle() + " dir=" + view.input().steer());
            vu.add("roue=" + view.wheels().get(0).node() + " c=" + view.wheels().get(0).compression() + " sol="
                    + view.wheels().get(0).grounded() + " u=" + view.wheels().get(0).wear() + " mouillé="
                    + view.wet());
            vu.add("var=" + view.variable("charge") + " m=" + view.parameter("mass") + " a="
                    + view.hasParameter("mass") + " b=" + view.hasParameter("drag"));
            vu.add("t=" + view.source("time.seconds"));
            return 42.0;
        }));
        assertEquals(42.0, lire("monmod:tout"));
        assertEquals(List.of("v=-6.0 rpm=1500.0 g=2", "acc=" + (double) 0.8f + " dir=" + (double) -0.2f,
                "roue=roue_avant c=0.25 sol=true u=0.5 mouillé=0.5", "var=7.0 m=900.0 a=true b=false", "t=3.0"), vu);
    }

    @Test
    @DisplayName("D1 : une source que rien n'enregistre n'a pas de sonde")
    void inconnueSansSonde() {
        publier(Map.of());
        assertNull(ProceduralTracks.probe(VEHICULE, "monmod:absente"));
        IllegalArgumentException refus = assertThrows(IllegalArgumentException.class,
                () -> new SourceReader(VEHICULE).read("monmod:absente", trame()));
        assertTrue(refus.getMessage().contains("monmod:absente"), refus.getMessage());
    }

    @Test
    @DisplayName("D1 : une exception ou une valeur non finie vaut 0 ; assez de fautes de suite désactivent la source")
    void lesFautesDesactivent() {
        double[] reponse = {Double.NaN};
        publier(Map.of("monmod:fragile", view -> {
            if (reponse[0] < 0) {
                throw new IllegalStateException("cassé");
            }
            return reponse[0];
        }));
        assertEquals(0.0, lire("monmod:fragile"));
        assertEquals(0.0, lire("monmod:fragile"));
        reponse[0] = 5.0;
        assertEquals(5.0, lire("monmod:fragile"), "un succès efface les fautes");
        // Deux fautes neuves puis un succès : s'il restait les deux d'avant, la troisième aurait désactivé la source.
        reponse[0] = Double.NaN;
        assertEquals(0.0, lire("monmod:fragile"));
        assertEquals(0.0, lire("monmod:fragile"));
        reponse[0] = 5.0;
        assertEquals(5.0, lire("monmod:fragile"));
        reponse[0] = -1.0;
        assertEquals(0.0, lire("monmod:fragile"));
        reponse[0] = Double.POSITIVE_INFINITY;
        assertEquals(0.0, lire("monmod:fragile"));
        assertEquals(0.0, lire("monmod:fragile"), "troisième faute de suite");
        reponse[0] = 5.0;
        assertEquals(0.0, lire("monmod:fragile"), "désactivée pour la session");
    }

    @Test
    @DisplayName("D1 : deux sources qui se lisent l'une l'autre ne débordent pas la pile : la boucle est une faute")
    void uneBoucleEstUneFaute() {
        publier(Map.of("aa:x", view -> view.source("bb:y") + 1, "bb:y", view -> view.source("aa:x") + 1,
                "cc:z", view -> 7.0));
        assertEquals(0.0, lire("aa:x"));
        assertEquals(7.0, lire("cc:z"), "après une boucle, une source sans boucle se lit");
    }

    @Test
    @DisplayName("D1 : toutes les sources d'une boucle sont fautives, la dernière lue comprise")
    void toutesLesSourcesDUneBoucle() {
        double[] recu = {Double.NaN};
        publier(Map.of("aa:x", view -> {
            recu[0] = view.source("bb:y");
            return 1.0;
        }, "bb:y", view -> view.source("aa:x") + 7));
        assertEquals(0.0, lire("aa:x"));
        assertEquals(0.0, recu[0], "la dernière de la boucle vaut 0 chez celle qui l'a lue");
    }

    @Test
    @DisplayName("D1 : une boucle passée ne compte plus : la source qui n'en fait plus partie rend sa valeur")
    void uneBouclePasseeSOublie() {
        boolean[] boucle = {true};
        publier(Map.of("aa:parfois", view -> boucle[0] ? view.source("aa:parfois") + 1 : 3.0));
        assertEquals(0.0, lire("aa:parfois"));
        boucle[0] = false;
        assertEquals(3.0, lire("aa:parfois"));
    }

    @Test
    @DisplayName("D1 : une source qui en lit une prise dans une boucle n'est pas la fautive")
    void quiLitUneBoucleNEstPasFautif() {
        publier(Map.of("aa:boucle", view -> view.source("aa:boucle") + 1,
                "bb:lectrice", view -> view.source("aa:boucle") + 5));
        for (int image = 0; image < 5; image++) {
            assertEquals(5.0, lire("bb:lectrice"), "image " + image + " : la boucle vaut 0, la lectrice sa valeur");
        }
        assertEquals(0.0, lire("aa:boucle"));
    }

    @Test
    @DisplayName("D1 : une piste procédurale lit la source d'un mod, source et porte")
    void unePisteLaLit() {
        publier(Map.of("monmod:double", view -> view.speed() * -2, "monmod:ouverte", view -> 1.0));
        JsonObject root = JsonParser.parseString("""
                { "schema": 10, "procedural": [ { "node": "aiguille", "channel": "translation", "axis": "y",
                    "source": "monmod:double", "gate": "monmod:ouverte" } ] }
                """).getAsJsonObject();
        ProceduralTracks tracks = ProceduralTracks.of(root, List.of("aiguille"), note -> {});
        ProceduralTracks.Pose pose = tracks.evaluate(trame(), new ProceduralTracks.State());
        assertEquals(12.0f, pose.deltas()[1]);
    }
}
