package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-209 D4, T-459 : les poses d'un occupant, l'inclinaison de leur buste, et la variable qui dit la pose prise. */
class OccupantPosesTest {

    /** Une voiture dont le conducteur déclare cet occupant, au schéma donné, avec ces variables. */
    private static JsonObject voiture(int schema, String occupant, String variables) {
        return JsonParser.parseString("""
                { "schema": %d, "asset": "mymod:models/voiture.glb", "kind": "rigid_object",
                  "variables": { %s },
                  "seats": [
                    { "name": "conducteur", "node": "siege_g", "role": "driver", "occupant": %s,
                      "bindings": [ { "command": 1, "variable": "posture", "mode": "cycle", "values": [0, 1, 2] } ] },
                    { "name": "passager", "node": "siege_d" } ] }
                """.formatted(schema, variables, occupant)).getAsJsonObject();
    }

    private static final String POSTURE =
            "\"posture\": { \"type\": \"int\", \"min\": 0, \"max\": 2, \"scope\": \"seat\", \"write\": \"seat\" }";

    private static final String TROIS_POSES = """
            { "scale": 0.9, "pose_variable": "posture", "poses": [
                { "pose": "sit" }, { "pose": "sit", "lean": 20 }, { "pose": "stand", "lean": -10 } ] }""";

    private static List<String> fautes(JsonObject root) {
        return DefinitionChecker.check(root).stream().map(i -> i.path() + " : " + i.message()).toList();
    }

    private static Seating.Occupant conducteur(JsonObject root) {
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        int[] nodes = new int[references.size()];
        for (int rank = 0; rank < nodes.length; rank++) {
            nodes[rank] = references.get(rank).category() == NameCategory.NODE ? 10 + rank : -1;
        }
        return Seating.of(root, references, nodes).seats().get(0).occupant();
    }

    @Test
    @DisplayName("T-459 : trois poses et leur variable sont acceptées au schéma 16 et compilées dans l'ordre")
    void posesCompilees() {
        JsonObject root = voiture(16, TROIS_POSES, POSTURE);
        assertEquals(List.of(), fautes(root));
        Seating.Occupant occupant = conducteur(root);
        assertEquals(3, occupant.poses().size());
        assertEquals(new Seating.Choice(Seating.Pose.SIT, 20f), occupant.poses().get(1));
        assertEquals(new Seating.Choice(Seating.Pose.STAND, -10f), occupant.poses().get(2));
        assertEquals(Seating.Pose.SIT, occupant.pose(), "sans choix, la première pose");
        assertEquals(0f, occupant.lean());
        assertEquals(0.9f, occupant.scale(), 1e-6f);
        assertTrue(occupant.poseVariable() >= 0);
    }

    @Test
    @DisplayName("T-459 : la valeur de la variable choisit la pose, arrondie et bornée ; inconnue, la première")
    void laVariableChoisit() {
        Seating.Occupant occupant = conducteur(voiture(16, TROIS_POSES, POSTURE));
        assertEquals(Seating.Pose.STAND, occupant.at(2).pose());
        assertEquals(-10f, occupant.at(2).lean());
        assertEquals(0.9f, occupant.at(2).scale(), 1e-6f, "l'échelle reste celle du siège");
        assertEquals(20f, occupant.at(1.2).lean(), "arrondie");
        assertEquals(Seating.Pose.STAND, occupant.at(7).pose(), "bornée à la dernière");
        assertEquals(Seating.Pose.SIT, occupant.at(-3).pose(), "bornée à la première");
        assertSame(occupant, occupant.at(Double.NaN), "inconnue : la première, c'est-à-dire l'occupant lui-même");
    }

    @Test
    @DisplayName("T-459 : une seule pose se déclare sans variable ; son buste penche")
    void unePoseSansVariable() {
        JsonObject root = voiture(16, "{ \"poses\": [ { \"pose\": \"stand\", \"lean\": 15 } ] }",
                POSTURE);
        assertEquals(List.of(), fautes(root));
        Seating.Occupant occupant = conducteur(root);
        assertEquals(Seating.Pose.STAND, occupant.pose());
        assertEquals(15f, occupant.lean());
        assertEquals(-1, occupant.poseVariable());
    }

    @Test
    @DisplayName("T-459 : pose et poses ensemble, plusieurs poses sans variable, une variable qui ne convient pas, un"
            + " buste au-delà de 60°, une liste vide ou une pose inconnue sont refusés et nommés")
    void refus() {
        String[][] cas = {
            {"{ \"pose\": \"sit\", \"poses\": [ { \"pose\": \"sit\" } ], \"pose_variable\": \"posture\" }",
                POSTURE},
            {"{ \"poses\": [ { \"pose\": \"sit\" }, { \"pose\": \"stand\" } ] }", POSTURE},
            {"{ \"poses\": [ { \"pose\": \"sit\" } ], \"pose_variable\": \"posture\" }",
                "\"posture\": { \"type\": \"int\", \"min\": 0, \"max\": 2, \"write\": \"seat\" }"},
            {"{ \"poses\": [ { \"pose\": \"sit\" } ], \"pose_variable\": \"posture\" }",
                "\"posture\": { \"type\": \"float\", \"scope\": \"seat\", \"write\": \"seat\" }"},
            {"{ \"poses\": [ { \"pose\": \"sit\" } ], \"pose_variable\": \"posture\" }",
                "\"posture\": { \"type\": \"int\", \"scope\": \"seat\", \"write\": \"seat\", \"replicate\": \"driver\" }"},
            {"{ \"poses\": [ { \"pose\": \"sit\", \"lean\": 61 } ] }", POSTURE},
            {"{ \"poses\": [ ] }", POSTURE},
            {"{ \"pose_variable\": \"posture\" }", POSTURE},
            {"{ \"poses\": [ { \"pose\": \"lie\" } ] }", POSTURE},
        };
        for (String[] each : cas) {
            List<String> fautes = fautes(voiture(16, each[0], each[1]));
            assertTrue(fautes.stream().anyMatch(f -> f.startsWith("$.seats[0].occupant")
                    || f.startsWith("$.variables")), each[0] + " / " + each[1] + " : " + fautes);
        }
    }

    @Test
    @DisplayName("T-459 : avant le schéma 16, poses n'existe pas")
    void avantLeSchemaSeize() {
        List<String> fautes = fautes(voiture(15, TROIS_POSES, POSTURE));
        assertTrue(fautes.stream().anyMatch(f -> f.startsWith("$.seats[0].occupant.poses")), fautes.toString());
    }

    @Test
    @DisplayName("T-466 : la posture de pilote ride se déclare au schéma 16, en pose comme dans les poses ; au 15, non")
    void ride() {
        JsonObject seule = voiture(16, "{ \"pose\": \"ride\" }", POSTURE);
        assertEquals(List.of(), fautes(seule));
        assertEquals(Seating.Pose.RIDE, conducteur(seule).pose());
        JsonObject choisie = voiture(16, "{ \"pose_variable\": \"posture\", \"poses\": ["
                + " { \"pose\": \"sit\" }, { \"pose\": \"ride\", \"lean\": 25 } ] }", POSTURE);
        assertEquals(List.of(), fautes(choisie));
        assertEquals(Seating.Pose.RIDE, conducteur(choisie).at(1).pose());
        assertEquals(25f, conducteur(choisie).at(1).lean());
        List<String> avant = fautes(voiture(15, "{ \"pose\": \"ride\" }", POSTURE));
        assertTrue(avant.stream().anyMatch(f -> f.startsWith("$.seats[0].occupant.pose")), avant.toString());
    }
}
