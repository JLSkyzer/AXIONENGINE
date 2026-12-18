package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.physics.SimCommandStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-213 D6, D7, D8 : les ballasts d'une definition, leur forme, leur niveau, leur masse ; le siège étanche. */
class BallastsTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/sousmarin.glb")::contains);

    /** Un sous-marin au schéma 18 : deux ballasts que deux variables commandent, un siège étanche. */
    private static JsonObject sousMarin() {
        return JsonParser.parseString("""
                {
                  "schema": 18,
                  "asset": "mymod:models/sousmarin.glb",
                  "kind": "rigid_object",
                  "physics": { "mass": 2000.0, "collides_with": ["world"] },
                  "variables": {
                    "avant": { "type": "float", "min": 0, "max": 1, "write": "seat" },
                    "arriere": { "type": "float", "min": 0, "max": 1, "write": "seat" }
                  },
                  "seats": [ { "name": "pilote", "node": "siege", "sealed": true },
                             { "name": "passager", "node": "siege_passager" } ],
                  "water": {
                    "floats": [ { "node": "coque", "size": [1.6, 1.6, 6.0] } ],
                    "ballasts": [
                      { "name": "avant", "node": "caisse_avant", "capacity": 1.5, "rate": 0.1,
                        "command": { "source": "var.avant" } },
                      { "name": "arriere", "node": "caisse_arriere", "capacity": 1.0, "rate": 0.25,
                        "size": [0.8, 0.6, 1.2], "command": { "source": "var.arriere", "scale": 0.5, "offset": 0.1 } }
                    ]
                  },
                  "procedural": [ { "node": "jauge", "channel": "rotation", "axis": "z",
                                    "source": "ballast.avant.level" } ]
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/sousmarin.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = sousMarin();
        mutation.accept(root);
        return assertThrows(DefinitionException.class, () -> read(root)).path();
    }

    private static JsonArray ballasts(JsonObject root) {
        return root.getAsJsonObject("water").getAsJsonArray("ballasts");
    }

    private static JsonObject premier(JsonObject root) {
        return ballasts(root).get(0).getAsJsonObject();
    }

    @Test
    @DisplayName("ADR-213 D6 : un sous-marin se lit ; une caisse sans côtés est un cube de sa capacité")
    void seLit() {
        Definition definition = assertDoesNotThrow(() -> read(sousMarin()));
        List<Ballasts.Ballast> ballasts = Ballasts.of(definition.root());
        assertEquals(List.of("avant", "arriere"), Ballasts.names(definition.root()));
        Ballasts.Ballast avant = ballasts.get(0);
        assertEquals("caisse_avant", avant.node());
        assertEquals(1.5, avant.capacity());
        assertEquals(0.1, avant.rate());
        float cote = (float) Math.cbrt(1.5);
        assertArrayEquals(new float[] {cote, cote, cote}, avant.size());
        assertEquals("var.avant", avant.command().source());
        Ballasts.Ballast arriere = ballasts.get(1);
        assertArrayEquals(new float[] {0.8f, 0.6f, 1.2f}, arriere.size());
        assertEquals(0.5, arriere.command().scale());
        assertEquals(0.1, arriere.command().offset());
    }

    @Test
    @DisplayName("ADR-213 D6 : les ballasts hors de leurs bornes se refusent, avec leur chemin")
    void bornes() {
        assertEquals("$.water.ballasts[0].capacity", refus(root -> premier(root).addProperty("capacity", 0)));
        assertEquals("$.water.ballasts[0].capacity",
                refus(root -> premier(root).addProperty("capacity", Ballasts.MAX_CAPACITY * 2)));
        assertEquals("$.water.ballasts[0].rate", refus(root -> premier(root).addProperty("rate", 0)));
        assertEquals("$.water.ballasts[0].rate",
                refus(root -> premier(root).addProperty("rate", Ballasts.MAX_RATE * 2)));
        assertEquals("$.water.ballasts[0].command", refus(root -> premier(root).remove("command")));
        assertEquals("$.water.ballasts[1].size", refus(root -> {
            JsonArray size = new JsonArray();
            size.add(0.8);
            size.add(0.0);
            size.add(1.2);
            ballasts(root).get(1).getAsJsonObject().add("size", size);
        }));
        assertTrue(refus(root -> {
            for (int i = 0; i < Ballasts.MAX; i++) {
                JsonObject copie = premier(root).deepCopy();
                copie.addProperty("name", "b" + i);
                ballasts(root).add(copie);
            }
        }).startsWith("$.water.ballasts"));
        // Deux ballasts du même nom, et une source qui nomme un ballast absent.
        assertTrue(refus(root -> ballasts(root).get(1).getAsJsonObject().addProperty("name", "avant"))
                .startsWith("$.water.ballasts[1].name"));
        assertEquals("$.procedural[0].source", refus(root -> root.getAsJsonArray("procedural").get(0)
                .getAsJsonObject().addProperty("source", "ballast.inconnu.level")));
        // Une variable non répliquée ne commande pas un ballast : le client ne pèserait pas la même eau.
        assertEquals("$.water.ballasts[0].command.source", refus(root -> root.getAsJsonObject("variables")
                .getAsJsonObject("avant").addProperty("replicate", "none")));
    }

    @Test
    @DisplayName("ADR-213 D6 : le schéma 17 ne connaît ni les ballasts ni leur source")
    void schemaDixSept() {
        assertTrue(refus(root -> root.addProperty("schema", 17)).startsWith("$."));
    }

    @Test
    @DisplayName("ADR-213 D6 : le niveau suit sa commande au plus à son débit, et l'atteint exactement")
    void niveau() {
        assertEquals(0.005, Ballasts.step(0.0, 1.0, 0.1, 0.05), 1e-12);
        assertEquals(0.495, Ballasts.step(0.5, 0.0, 0.1, 0.05), 1e-12);
        assertEquals(0.3, Ballasts.step(0.299, 0.3, 0.1, 0.05));
        double niveau = 0.0;
        int ticks = 0;
        while (niveau < 1.0) {
            niveau = Ballasts.step(niveau, 1.0, 0.25, 0.05);
            ticks++;
        }
        assertEquals(1.0, niveau);
        assertEquals(80, ticks, 1, "4 s à 0,25 par seconde, à l'arrondi du dernier pas près");
        Ballasts.Ballast arriere = Ballasts.of(sousMarin()).get(1);
        List<String> ignorees = new ArrayList<>();
        assertEquals(0.6, Ballasts.target(arriere, 0.0, Map.of("var.arriere", 1.0)::get, ignorees::add), 1e-12);
        assertEquals(1.0, Ballasts.target(arriere, 0.0, Map.of("var.arriere", 9.0)::get, ignorees::add));
        assertEquals(0.0, Ballasts.target(arriere, 0.0, Map.of("var.arriere", -9.0)::get, ignorees::add));
        assertTrue(ignorees.isEmpty());
        assertEquals(0.4, Ballasts.target(arriere, 0.4, name -> Double.NaN, ignorees::add),
                "illisible : le niveau voulu reste");
        assertEquals(List.of("var.arriere"), ignorees);
    }

    @Test
    @DisplayName("ADR-213 D6 : l'eau embarquée pèse niveau × capacité × densité autour, celle de l'eau hors fluide")
    void masse() {
        assertEquals(750.0, Ballasts.mass(0.5, 1.5, 1000.0, 1000.0), 1e-9);
        assertEquals(1537.5, Ballasts.mass(1.0, 1.5, 1025.0, 1000.0), 1e-9);
        assertEquals(1500.0, Ballasts.mass(1.0, 1.5, 0.0, 1000.0), 1e-9, "hors de l'eau, la densité de l'eau");
        assertEquals(0.0, Ballasts.mass(0.0, 1.5, 3000.0, 1000.0));
        assertEquals(Ballasts.MAX_MASS, Ballasts.mass(1.0, Ballasts.MAX_CAPACITY, 1.0e5, 1000.0),
                "borné à la plus grande masse d'une charge du natif");
    }

    @Test
    @DisplayName("ADR-213 D6 : un ballast pèse au natif comme une charge, sa caisse centrée au node ; vide, rien")
    void entrees() {
        List<Ballasts.Ballast> ballasts = Ballasts.of(sousMarin());
        List<Loads.Mount> montures = new ArrayList<>();
        montures.add(new Loads.Mount(0, new float[] {0f, -0.4f, -2f}, new float[] {0f, 0f, 0f, 1f}));
        montures.add(null);
        List<SimCommandStream.Load> charges =
                Ballasts.entries(ballasts, montures, new float[] {750f, 500f});
        assertEquals(1, charges.size(), "un ballast sans corps ne pèse pas");
        SimCommandStream.Load avant = charges.get(0);
        assertEquals(0, avant.body());
        assertEquals(750f, avant.mass());
        assertArrayEquals(new float[] {0f, -0.4f, -2f}, avant.center());
        assertTrue(Ballasts.entries(ballasts, montures, new float[] {0f, 0f}).isEmpty(), "vides : rien");
    }

    @Test
    @DisplayName("ADR-213 D8 : un siège étanche fait respirer son occupant sous l'eau ; les autres non")
    void siegeEtanche() {
        boolean[] etanches = Water.sealedSeats(sousMarin());
        assertTrue(etanches[0]);
        assertFalse(etanches[1]);
        // Minecraft retire un d'air par tick sous l'eau, après le tick de l'assembly : l'occupant regagne quatre par tick.
        int air = 0;
        for (int tick = 0; tick < 200; tick++) {
            air = Water.sealedAir(air, 300) - 1;
        }
        assertEquals(299, air, "plein, au tick de Minecraft près");
        assertEquals(9, Water.sealedAir(4, 300), "il se recharge");
        assertEquals(5, Water.sealedAir(-20, 300), "un occupant qui se noyait reprend de l'air");
        assertEquals("$.seats[0].sealed", refus(root -> root.getAsJsonArray("seats").get(0).getAsJsonObject()
                .addProperty("sealed", "oui")));
    }
}
