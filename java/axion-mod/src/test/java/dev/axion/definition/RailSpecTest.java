package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-218, tranche 2 : les véhicules sur rails au schéma 17 — {@code vehicle.rail}, ses refus nommés, son enregistrement
 * en fin de section du {@code DEFN} 10 (T-397).
 */
class RailSpecTest {

    private static final String MODELE = "mymod:axion/models/wagon.glb";
    private static final DefinitionRules REGLES = new DefinitionRules(true, Set.of(MODELE)::contains);

    private static final String PORTE = "{\"name\": \"avant\", \"node\": \"bogie_av\", \"axles\": [0.6, -0.6],"
            + " \"height\": 0.35, \"retention\": \"gravity\"}";

    private static final String RETENU = "{\"name\": \"arriere\", \"node\": \"bogie_ar\", \"axles\": [0.0],"
            + " \"height\": 0.35, \"retention\": \"captive\", \"break_force\": 50000}";

    private static String wagon(int schema, String rail) {
        return "{\"schema\": " + schema + ", \"asset\": \"mymod:models/wagon.glb\", \"kind\": \"vehicle\","
                + " \"vehicle\": {\"rail\": " + rail + "}}";
    }

    private static Definition lire(String json) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/wagon.json", json.getBytes(StandardCharsets.UTF_8),
                REGLES);
    }

    private static DefinitionException refus(String json) {
        return assertThrows(DefinitionException.class, () -> lire(json));
    }

    private static ByteBuffer section(Definition definition) throws DefinitionException {
        byte[] octets = DefinitionEncoder.encode(definition, true, CollisionGroupRegistry.empty(), nom -> 0).bytes();
        int debut = octets.length - VehicleSpec.size(definition.root());
        return ByteBuffer.wrap(octets, debut, octets.length - debut).slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    @DisplayName("ADR-218 D3 : au schéma 17 les bogies se déclarent, sans roue ; au schéma 16 la clé est inconnue")
    void schema() throws DefinitionException {
        lire(wagon(17, "{\"bogies\": [" + PORTE + "]}"));
        lire(wagon(17, "{\"bogies\": [" + PORTE + ", " + RETENU + "], \"powered_rail\": {\"on\": {\"speed\": 8,"
                + " \"force\": 2000}, \"off\": {\"force\": 4000}}}"));
        assertEquals("$.vehicle.rail", refus(wagon(16, "{\"bogies\": [" + PORTE + "]}")).path());
        // La retenue n'a pas de défaut (Q1).
        assertEquals("$.vehicle.rail.bogies[0].retention",
                refus(wagon(17, "{\"bogies\": [" + PORTE.replace(", \"retention\": \"gravity\"", "") + "]}")).path());
        assertEquals("$.vehicle.rail.bogies[0].axles",
                refus(wagon(17, "{\"bogies\": [" + PORTE.replace("[0.6, -0.6]", "[1, 2, 3, 4, 5]") + "]}")).path());
        assertEquals("$.vehicle.rail.bogies[0].axles",
                refus(wagon(17, "{\"bogies\": [" + PORTE.replace("[0.6, -0.6]", "[]") + "]}")).path());
        assertEquals("$.vehicle.rail.bogies",
                refus(wagon(17, "{\"bogies\": []}")).path());
        assertEquals("$.vehicle.rail.bogies[0].end",
                refus(wagon(17, "{\"bogies\": [" + PORTE.replace("}", ", \"end\": \"wall\"}") + "]}")).path());
        assertEquals("$.vehicle.rail.powered_rail.off",
                refus(wagon(17, "{\"bogies\": [" + PORTE + "], \"powered_rail\": {\"on\": {\"speed\": 8,"
                        + " \"force\": 2000}}}")).path());
        // Deux bogies du même nom.
        assertTrue(refus(wagon(17, "{\"bogies\": [" + PORTE + ", " + PORTE + "]}")).path()
                .startsWith("$.vehicle.rail.bogies[1].name"));
    }

    @Test
    @DisplayName("ADR-218 D5 : ce qu'une retenue n'a pas se refuse et se nomme ; des bogies demandent un véhicule")
    void refusNommes() {
        assertEquals("$.vehicle.rail.bogies[0].break_force",
                refus(wagon(17, "{\"bogies\": [" + PORTE.replace("}", ", \"break_force\": 10}") + "]}")).path());
        assertEquals("$.vehicle.rail.bogies[0].derail_ratio",
                refus(wagon(17, "{\"bogies\": [" + RETENU.replace("}", ", \"derail_ratio\": 1}") + "]}")).path());
        DefinitionException pasVehicule = refus("{\"schema\": 17, \"asset\": \"mymod:models/wagon.glb\", \"kind\": \"rigid_object\","
                + " \"vehicle\": {\"rail\": {\"bogies\": [" + PORTE + "]}}}");
        assertEquals("$.vehicle.rail", pasVehicule.path());
        assertTrue(pasVehicule.getMessage().contains("R-1096"), pasVehicule::getMessage);
    }

    @Test
    @DisplayName("ADR-218 : DEFN 10 — les rails terminent la section : en-tête, rails motorisés, puis 40 octets par bogie")
    void section() throws DefinitionException {
        assertEquals(14, DefinitionEncoder.VERSION);
        Definition wagon = lire(wagon(17, "{\"bogies\": [" + PORTE + ", " + RETENU + "], \"powered_rail\": {\"on\":"
                + " {\"speed\": 8, \"force\": 2000}, \"off\": {\"force\": 4000}}}"));
        ByteBuffer in = section(wagon);
        int rails = in.remaining() - VehicleSpec.RAIL_HEADER_BYTES - VehicleSpec.RAIL_POWERED_BYTES
                - 2 * VehicleSpec.RAIL_BOGIE_BYTES - Foils.HEADER_BYTES - Envelopes.HEADER_BYTES - Thermals.HEADER_BYTES - Wakes.HEADER_BYTES;
        assertEquals(2, in.get(rails));
        assertEquals(1, in.get(rails + 1), "rails motorisés");
        assertEquals(0, in.getShort(rails + 2));
        int moteur = rails + VehicleSpec.RAIL_HEADER_BYTES;
        assertEquals(8f, in.getFloat(moteur));
        assertEquals(2000f, in.getFloat(moteur + 4));
        assertEquals(4000f, in.getFloat(moteur + 8));
        assertEquals(0, in.getInt(moteur + 12));
        int porte = moteur + VehicleSpec.RAIL_POWERED_BYTES;
        assertEquals(2, in.get(porte + 4), "deux essieux");
        assertEquals(1, in.get(porte + 5), "gravity");
        assertEquals(1, in.get(porte + 6), "un bogie porté sort par le bout ouvert");
        assertEquals(0.6f, in.getFloat(porte + 8));
        assertEquals(-0.6f, in.getFloat(porte + 12));
        assertEquals(0f, in.getFloat(porte + 16));
        assertEquals(0.35f, in.getFloat(porte + 24));
        assertEquals(0f, in.getFloat(porte + 28), "pas de rupture");
        assertEquals(VehicleSpec.RAIL_DERAIL_RATIO, in.getFloat(porte + 32), "le rapport par défaut");
        assertEquals(VehicleSpec.RAIL_FLANGE, in.getFloat(porte + 36), "le boudin par défaut");
        int retenu = porte + VehicleSpec.RAIL_BOGIE_BYTES;
        assertEquals(1, in.get(retenu + 4));
        assertEquals(0, in.get(retenu + 5), "captive");
        assertEquals(0, in.get(retenu + 6), "un bogie retenu bute sur un heurtoir");
        assertEquals(50000f, in.getFloat(retenu + 28));
        assertEquals(0f, in.getFloat(retenu + 32));
        assertEquals(0f, in.getFloat(retenu + 36));

        // Sans rails, l'en-tête seul, à zéro.
        Definition voiture = lire("{\"schema\": 17, \"asset\": \"mymod:models/wagon.glb\", \"kind\": \"vehicle\","
                + " \"wheels\": [{\"node\": \"a\", \"radius\": 0.3}, {\"node\": \"b\", \"radius\": 0.3}]}");
        ByteBuffer nue = section(voiture);
        assertEquals(0, nue.getInt(nue.remaining() - VehicleSpec.RAIL_HEADER_BYTES));
    }

    private static final String MOTEUR = "{\"name\": \"moteur\", \"node\": \"bogie_mo\", \"axles\": [0.6, -0.6],"
            + " \"height\": 0.35, \"retention\": \"captive\", \"driven\": true}";

    private static final String TRACTION = "\"traction\": {\"force\": 40000, \"max_speed\": 25, \"brake_force\": 60000,"
            + " \"hold_force\": 20000}";

    @Test
    @DisplayName("T-515, ADR-218 D6, tranche 4 : un bogie moteur et la traction vont ensemble, au schéma 18 seulement")
    void traction() throws DefinitionException {
        lire(wagon(18, "{\"bogies\": [" + MOTEUR + ", " + RETENU + "], " + TRACTION + "}"));
        assertEquals("$.vehicle.rail", refus(wagon(17, "{\"bogies\": [" + MOTEUR + "], " + TRACTION + "}")).path()
                .substring(0, "$.vehicle.rail".length()));
        assertEquals("$.vehicle.rail.traction", refus(wagon(18, "{\"bogies\": [" + MOTEUR + "]}")).path());
        assertEquals("$.vehicle.rail.traction",
                refus(wagon(18, "{\"bogies\": [" + RETENU + "], " + TRACTION + "}")).path());
        assertEquals("$.vehicle.rail.traction.force",
                refus(wagon(18, "{\"bogies\": [" + MOTEUR + "], \"traction\": {\"max_speed\": 25}}")).path());
        assertEquals("$.vehicle.rail.traction.max_speed", refus(wagon(18, "{\"bogies\": [" + MOTEUR
                + "], \"traction\": {\"force\": 1, \"max_speed\": 0}}")).path());
        // L'enregistrement : drapeau 2 de l'en-tête, la traction en f32 (la marche arrière au tiers par défaut), le
        // drapeau moteur au quatrième octet du bogie.
        ByteBuffer in = section(lire(wagon(18, "{\"bogies\": [" + MOTEUR + "], " + TRACTION + "}")));
        int rails = in.remaining() - VehicleSpec.RAIL_HEADER_BYTES - VehicleSpec.RAIL_TRACTION_BYTES
                - VehicleSpec.RAIL_BOGIE_BYTES - Foils.HEADER_BYTES - Envelopes.HEADER_BYTES
                - Thermals.HEADER_BYTES - Wakes.HEADER_BYTES;
        assertEquals(1, in.get(rails));
        assertEquals(2, in.get(rails + 1), "traction");
        int t = rails + VehicleSpec.RAIL_HEADER_BYTES;
        assertEquals(40000f, in.getFloat(t));
        assertEquals(25f, in.getFloat(t + 4));
        assertEquals(25f / 3f, in.getFloat(t + 8), 1e-4f);
        assertEquals(60000f, in.getFloat(t + 12));
        assertEquals(20000f, in.getFloat(t + 16));
        assertEquals(0, in.getInt(t + 20));
        int bogie = t + VehicleSpec.RAIL_TRACTION_BYTES;
        assertEquals(1, in.get(bogie + 7), "moteur");
    }
}
