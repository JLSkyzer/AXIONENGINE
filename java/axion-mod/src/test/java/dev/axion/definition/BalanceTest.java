package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.assembly.Parameters;
import dev.axion.entity.AssemblyParameters;
import dev.axion.physics.SimCommandStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-215, tranche 2 : l'équilibre d'un deux-roues au schéma 16 — {@code vehicle.balance}, ses refus nommés, son
 * enregistrement en fin de section depuis le {@code DEFN} 9, ses deux paramètres et ses deux sources.
 */
class BalanceTest {

    private static final String MODELE = "mymod:axion/models/moto.glb";
    private static final DefinitionRules REGLES = new DefinitionRules(true, Set.of(MODELE)::contains);

    private static final String ROUES = "\"wheels\": [{\"node\": \"avant\", \"radius\": 0.3},"
            + " {\"node\": \"arriere\", \"radius\": 0.3, \"powered\": true}]";

    private static final String EQUILIBRE = "\"max_lean\": 0.8, \"fall_angle\": 1.0, \"response\": 8,"
            + " \"damping\": 1, \"max_torque\": 3000, \"rest_speed\": 1";

    private static String moto(int schema, String corps) {
        return "{\"schema\": " + schema + ", \"asset\": \"mymod:models/moto.glb\", \"kind\": \"vehicle\", " + corps
                + "}";
    }

    private static String equilibre(String champs) {
        return "\"vehicle\": {\"balance\": {" + champs + "}}";
    }

    private static Definition lire(String json) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/moto.json", json.getBytes(StandardCharsets.UTF_8),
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
    @DisplayName("ADR-215 D1 : au schéma 16 l'équilibre se déclare ; au schéma 15 la clé est inconnue")
    void schema() throws DefinitionException {
        lire(moto(16, ROUES + ", " + equilibre(EQUILIBRE)));
        lire(moto(16, ROUES + ", " + equilibre(EQUILIBRE + ", \"parked\": \"free\", \"rider_pitch_torque\": 400")));
        assertEquals("$.vehicle.balance", refus(moto(15, ROUES + ", " + equilibre(EQUILIBRE))).path());
        // Aucune valeur par défaut avant la calibration en jeu (tranche 3) : chaque champ de la loi se déclare.
        assertEquals("$.vehicle.balance.rest_speed", refus(moto(16, ROUES + ", "
                + equilibre(EQUILIBRE.replace(", \"rest_speed\": 1", "")))).path());
        assertEquals("$.vehicle.balance.parked", refus(moto(16, ROUES + ", "
                + equilibre(EQUILIBRE + ", \"parked\": \"lying\""))).path());
        assertEquals("$.vehicle.balance.max_lean", refus(moto(16, ROUES + ", "
                + equilibre(EQUILIBRE.replace("\"max_lean\": 0.8", "\"max_lean\": 1.5")))).path());
        assertEquals("$.vehicle.balance.max_torque", refus(moto(16, ROUES + ", "
                + equilibre(EQUILIBRE.replace("\"max_torque\": 3000", "\"max_torque\": -1")))).path());
    }

    @Test
    @DisplayName("ADR-215 D1, R-1096 : sans roue, ou l'angle de chute sous l'inclinaison la plus forte, refusé et nommé")
    void refusNommes() {
        DefinitionException sansRoue = refus(moto(16, equilibre(EQUILIBRE)));
        assertEquals("$.vehicle.balance", sansRoue.path());
        assertTrue(sansRoue.getMessage().contains("R-1096"), sansRoue::getMessage);
        assertEquals("$.vehicle.balance.fall_angle", refus(moto(16, ROUES + ", "
                + equilibre(EQUILIBRE.replace("\"fall_angle\": 1.0", "\"fall_angle\": 0.8")))).path());
    }

    @Test
    @DisplayName("ADR-215 : depuis le DEFN 9, l'en-tête le dit au rang 174, l'enregistrement de 32 octets termine la section")
    void section() throws DefinitionException {
        assertEquals(14, DefinitionEncoder.VERSION, "14 depuis le sillage (ADR-214 D8), 13 depuis les températures (D6), 12 depuis la commande et l'énergie des pattes (ADR-219 tranche 6), 11 depuis les profils des surfaces (ADR-214) et les surfaces mobiles"
                + " (ADR-216), 10 depuis les chenilles, les rails et les pattes");
        assertEquals(32, VehicleSpec.BALANCE_BYTES);
        Definition sans = lire(moto(16, ROUES));
        Definition avec = lire(moto(16, ROUES + ", "
                + equilibre(EQUILIBRE + ", \"parked\": \"free\", \"rider_pitch_torque\": 400")));
        ByteBuffer in = section(avec);
        assertEquals(VehicleSpec.size(sans.root()) + VehicleSpec.BALANCE_BYTES, in.remaining());
        assertEquals(0, section(sans).get(174));
        assertEquals(1, in.get(174));
        assertEquals(0, in.get(175));
        // ADR-218 : l'en-tête des rails, toujours présent, le suit (DEFN 10).
        int fin = in.remaining() - VehicleSpec.BALANCE_BYTES - VehicleSpec.RAIL_HEADER_BYTES - Foils.HEADER_BYTES - Envelopes.HEADER_BYTES - Thermals.HEADER_BYTES - Wakes.HEADER_BYTES;
        float[] attendus = {0.8f, 1.0f, 8f, 1f, 3000f, 1f, 400f};
        for (int rang = 0; rang < attendus.length; rang++) {
            assertEquals(attendus[rang], in.getFloat(fin + 4 * rang), "champ " + rang);
        }
        assertEquals(1, in.get(fin + 28), "free");
        assertEquals(0, in.get(fin + 29) | in.get(fin + 30) | in.get(fin + 31));
        // La béquille par défaut, upright ; le poids du pilote par défaut, nul.
        ByteBuffer defaut = section(lire(moto(16, ROUES + ", " + equilibre(EQUILIBRE))));
        int fin2 = defaut.remaining() - VehicleSpec.BALANCE_BYTES - VehicleSpec.RAIL_HEADER_BYTES;
        assertEquals(0f, defaut.getFloat(fin2 + 24));
        assertEquals(0, defaut.get(fin2 + 28));
    }

    @Test
    @DisplayName("ADR-215 D7 : l'assistance et le couple sont des paramètres, que le natif reçoit en fin d'en-tête")
    void parametres() throws DefinitionException {
        Definition moto = lire(moto(16, ROUES + ", " + equilibre(EQUILIBRE)));
        Tuning table = Tuning.of("mymod:moto", moto.root());
        assertTrue(table.names().containsAll(List.of(Parameters.BALANCE_ASSIST, Parameters.BALANCE_MAX_TORQUE)),
                table.names()::toString);
        Tuning.Parameter assistance = table.get(table.names().indexOf(Parameters.BALANCE_ASSIST));
        assertEquals(1, assistance.base());
        assertTrue(assistance.limit().contains(0) && assistance.limit().contains(1));
        assertFalse(assistance.limit().contains(1.0001));
        Tuning.Parameter couple = table.get(table.names().indexOf(Parameters.BALANCE_MAX_TORQUE));
        assertEquals(3000, couple.base());
        assertTrue(couple.limit().contains(0) && couple.limit().contains(1e6));
        assertEquals("axion.parameter.balance.assist", Parameters.translationKey(Parameters.BALANCE_ASSIST));
        // Ils partent aux champs de l'en-tête de SET_PARAMETERS, aux offsets 228 et 232 du natif, que suivent les deux
        // réglages des pattes (ADR-219, tranche 6) : aux offsets 236 et 240.
        AssemblyParameters parametres = new AssemblyParameters(table);
        float[] champs = parametres.fields(SimCommandStream.PARAMETER_FIELDS);
        int dernier = SimCommandStream.PARAMETER_FIELDS.size() - 3;
        assertEquals(Parameters.BALANCE_MAX_TORQUE, SimCommandStream.PARAMETER_FIELDS.get(dernier));
        assertEquals(Parameters.LEGS_MAX_FORCE, SimCommandStream.PARAMETER_FIELDS.get(dernier + 1));
        assertEquals(Parameters.LEGS_SPEED_SCALE, SimCommandStream.PARAMETER_FIELDS.get(dernier + 2));
        assertEquals(3000f, champs[dernier]);
        assertEquals(1f, champs[dernier - 1]);
        assertEquals(248, SimCommandStream.SET_PARAMETERS_BYTES);
        assertEquals(SimCommandStream.SET_PARAMETERS_BYTES, 8 + 4 * SimCommandStream.PARAMETER_FIELDS.size() + 4,
                "le handle, les champs, le nombre de rapports et son réservé");
        // Sans équilibre, ni l'un ni l'autre.
        assertFalse(Tuning.of("mymod:moto", lire(moto(16, ROUES)).root()).names().contains(Parameters.BALANCE_ASSIST));
    }

    @Test
    @DisplayName("ADR-215 D7 : balance.fallen et balance.lean_target sont des sources au schéma 16, pas au 15")
    void sources() throws DefinitionException {
        String piste = "\"procedural\": [{\"node\": \"avant\", \"channel\": \"rotation\", \"axis\": \"z\","
                + " \"source\": \"balance.lean_target\"}]";
        lire(moto(16, ROUES + ", " + equilibre(EQUILIBRE) + ", " + piste));
        assertTrue(refus(moto(15, ROUES + ", " + piste)).path().startsWith("$.procedural[0]"));
        // Un passager ne les calcule pas : elles partent avec l'état, quand la definition les affiche (ADR-204 D6).
        Definition affiche = lire(moto(16, ROUES + ", " + equilibre(EQUILIBRE) + ", " + piste));
        assertEquals(List.of("balance.lean_target"),
                dev.axion.render.ProceduralTracks.replicated(affiche.root()));
    }

    @Test
    @DisplayName("ADR-215 : la disposition Java de l'enregistrement est celle du natif (BalanceDesc::BYTES et ses bornes)")
    void pariteAvecLeNatif() throws IOException {
        String natif = Files.readString(Path.of(System.getProperty("axion.repo.dir"),
                "crates/ax-model/src/dm/vehicle.rs"), StandardCharsets.UTF_8);
        assertTrue(natif.contains("pub const BYTES: usize = " + VehicleSpec.BALANCE_BYTES + ";"));
        assertTrue(natif.contains("pub const MAX_LEAN: f32 = " + VehicleSpec.BALANCE_MAX_LEAN + ";"));
        assertTrue(natif.contains("pub const MAX_RESPONSE: f32 = " + (int) VehicleSpec.BALANCE_MAX_RESPONSE + ".0;"));
        assertTrue(natif.contains("pub const MAX_DAMPING: f32 = " + (int) VehicleSpec.BALANCE_MAX_DAMPING + ".0;"));
        assertTrue(natif.contains("pub const MAX_TORQUE: f32 = 1.0e6;"));
        assertTrue(natif.contains("pub const MAX_REST_SPEED: f32 = " + (int) VehicleSpec.BALANCE_MAX_REST_SPEED + ".0;"));
        assertEquals(1e6, VehicleSpec.BALANCE_MAX_TORQUE);
    }
}
