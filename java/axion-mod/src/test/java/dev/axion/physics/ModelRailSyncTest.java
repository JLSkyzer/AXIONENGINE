package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonParser;
import dev.axion.definition.ModelRails;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1039, ADR-218 D9 : les voies d'un modèle et leurs commandes, posées de même au serveur et au monde prédit. */
class ModelRailSyncTest {

    private static final ModelRails MODULE = ModelRails.of(JsonParser.parseString("""
            {"rail_tracks": [
               {"name": "tronc", "points": ["a", "b"], "sections": [
                 {"name": "lanceur", "from": "a", "to": "b", "kind": "boost", "speed": 6, "force": 10, "command": "var.d"},
                 {"name": "frein", "from": "a", "to": "b", "kind": "brake", "speed": 1, "force": 10}]},
               {"name": "droite", "points": ["b", "c"]},
               {"name": "gauche", "points": ["b", "d"]}],
             "rail_switches": [{"name": "aiguille", "track": "tronc", "end": "end", "branches": ["droite", "gauche"],
                                "command": "var.a"}]}
            """).getAsJsonObject());

    private static final ModelRails.Geometry TOUT_DROIT = new ModelRails.Geometry(0,
            List.of(new float[] {0, 0, 0, 0, 0, -1, 0, 1, 0}, new float[] {0, 0, -5, 0, 0, -1, 0, 1, 0}));

    private static int envoyer(ModelRailSync sync, int handle, int... commandes) {
        SimCommandStream out = new SimCommandStream();
        sync.send(out, 7L, handle, 1, MODULE, track -> TOUT_DROIT, commandes, track -> {});
        return out.count();
    }

    @Test
    @DisplayName("T-1039 : les voies partent une fois, leurs commandes quand elles changent, tout repart pour un corps neuf")
    void nEnvoieQueCeQuiChange() {
        ModelRailSync sync = new ModelRailSync();
        assertEquals(6, envoyer(sync, 3, 0b10, 0, 0, 0), "trois voies et leurs trois commandes");
        assertEquals(0, envoyer(sync, 3, 0b10, 0, 0, 0), "rien n'a changé");
        assertEquals(1, envoyer(sync, 3, 0b11, 0, 0, 0), "le lanceur se met en marche : le tronc seul");
        assertEquals(1, envoyer(sync, 3, 0b11, 0, 0, 1), "l'aiguillage tourne : le tronc seul");
        assertEquals(6, envoyer(sync, 4, 0b11, 0, 0, 1), "une autre assembly");
        sync.forget(3);
        assertEquals(6, envoyer(sync, 3, 0b11, 0, 0, 1), "le corps refait");
        sync.clear();
        assertEquals(6, envoyer(sync, 4, 0b11, 0, 0, 1), "le monde neuf");
    }

    @Test
    @DisplayName("T-1039 : sans annonce, les sections sans commande marchent et l'aiguillage mène à sa première branche")
    void sansAnnonceLesDefauts() {
        assertArrayEquals(new int[] {0b10, 0, 0, 1},
                ModelRailSync.controls(MODULE, section -> section.command() == null, declared -> 1));
        ModelRailSync sync = new ModelRailSync();
        assertEquals(6, envoyer(sync, 3), "pas encore annoncées : les voies se posent quand même");
        assertEquals(0, envoyer(sync, 3, 0b10, 0, 0, 0), "l'annonce des mêmes valeurs ne change rien");
    }

    @Test
    @DisplayName("T-1039 : une voie sans géométrie n'est pas posée, se dit une fois et n'empêche pas les autres")
    void uneVoieSansGeometrie() {
        ModelRailSync sync = new ModelRailSync();
        List<String> dites = new ArrayList<>();
        for (int tick = 0; tick < 3; tick++) {
            SimCommandStream out = new SimCommandStream();
            sync.send(out, 7L, 3, 1, MODULE, track -> "gauche".equals(track.name()) ? null : TOUT_DROIT,
                    new int[] {0, 0, 0, 0}, track -> dites.add(track.name()));
            assertEquals(tick == 0 ? 4 : 0, out.count());
        }
        assertEquals(List.of("gauche"), dites);
    }
}
