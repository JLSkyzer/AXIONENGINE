package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.assembly.Parameters;
import dev.axion.entity.AssemblyParameters;
import dev.axion.physics.SimCommandStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-204 D2, D3 (tranche 2) : les propulseurs d'un véhicule au schéma 12 — ce que chaque entraînement admet, leur
 * section de {@code DEFN}, leur poussée réglable par instance — et le véhicule sans roue qui les porte.
 */
class PropulsionTest {

    private static final String MODELE = "mymod:axion/models/luge.glb";
    private static final DefinitionRules REGLES = new DefinitionRules(true, Set.of(MODELE)::contains);

    private static final String TUYERE = "{\"name\": \"tuyere\", \"node\": \"tuyere\", \"drive\": \"direct\","
            + " \"axis\": [0, 0, 2], \"max_thrust\": 4000, \"reverse\": 0.4, \"response\": 0.3,"
            + " \"store\": \"kerosene\", \"consumption\": [[0, 0], [1, 120]]}";
    private static final String HELICE = "{\"name\": \"helice\", \"node\": \"arbre\", \"drive\": \"shaft\","
            + " \"max_thrust\": 2500, \"max_torque\": 180, \"shaft_rpm\": 2400, \"reverse\": 0.5,"
            + " \"command\": \"var.pas\"}";
    private static final String RESERVE = "\"energy\": {\"stores\": [{\"name\": \"kerosene\", \"capacity\": 50}]}";
    private static final String MOTEUR = "\"powertrain\": {\"engine\": {\"torque_curve\": [[0, 0], [1000, 180]]}}";
    private static final String VARIABLE = "\"variables\": {\"pas\": {\"type\": \"float\", \"default\": 1}}";

    private static String luge(String corps) {
        return "{\"schema\": 12, \"asset\": \"mymod:models/luge.glb\", \"kind\": \"vehicle\", " + corps + "}";
    }

    private static String propulsion(String... thrusters) {
        return "\"propulsion\": {\"thrusters\": [" + String.join(", ", thrusters) + "]}";
    }

    private static Definition lire(String json) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/luge.json", json.getBytes(StandardCharsets.UTF_8),
                REGLES);
    }

    private static String refus(String json) {
        return assertThrows(DefinitionException.class, () -> lire(json)).path();
    }

    @Test
    @DisplayName("ADR-204 D2 : une tuyère sans roue charge ; un groupe motopropulseur sans roue mène un propulseur par"
            + " l'arbre")
    void sansRoue() throws DefinitionException {
        lire(luge(RESERVE + ", " + propulsion(TUYERE)));
        lire(luge(MOTEUR + ", " + VARIABLE + ", " + propulsion(HELICE)));
        lire(luge(MOTEUR + ", " + RESERVE + ", " + VARIABLE + ", " + propulsion(TUYERE, HELICE)));
        // Un moteur sans rien à mener reste refusé ; un moteur électrique ne mène pas encore de propulseur.
        assertEquals("$.powertrain", refus(luge(MOTEUR + ", " + RESERVE + ", " + propulsion(TUYERE))));
        assertEquals("$.powertrain.electric_motors", refus(luge(
                "\"energy\": {\"stores\": [{\"name\": \"pile\", \"capacity\": 50}]}, \"powertrain\": {\"electric_motors\":"
                        + " [{\"name\": \"m\", \"store\": \"pile\", \"torque_curve\": [[0, 100]], \"max_rpm\": 9000}]},"
                        + " " + VARIABLE + ", " + propulsion(HELICE))));
    }

    @Test
    @DisplayName("ADR-213 D4 : au schéma 18, un moteur électrique couplé à la boîte mène l'arbre d'un véhicule sans roue")
    void moteurElectriqueALArbre() throws DefinitionException {
        String pile = "\"energy\": {\"stores\": [{\"name\": \"pile\", \"capacity\": 50}]}";
        String moteur = "\"powertrain\": {\"electric_motors\": [{\"name\": \"m\", \"store\": \"pile\","
                + " \"torque_curve\": [[0, 100]], \"max_rpm\": 9000%s}]}";
        String dixHuit = luge(pile + ", " + moteur.formatted("") + ", " + VARIABLE + ", " + propulsion(HELICE))
                .replace("\"schema\": 12", "\"schema\": 18");
        lire(dixHuit);
        // Couplé à des roues qu'il n'a pas : refusé, nommé.
        assertEquals("$.powertrain.electric_motors[0].coupling.wheels[0]", refus(luge(pile + ", "
                + moteur.formatted(", \"coupling\": {\"wheels\": [\"x\"], \"ratio\": 2}") + ", " + VARIABLE + ", "
                + propulsion(HELICE)).replace("\"schema\": 12", "\"schema\": 18")));
        // Sans propulseur mené par l'arbre, il ne mène rien : refusé.
        assertEquals("$.powertrain", refus(luge(pile + ", " + moteur.formatted("") + ", "
                + propulsion(TUYERE.replace("kerosene", "pile"))).replace("\"schema\": 12", "\"schema\": 18")));
    }

    @Test
    @DisplayName("ADR-204 D2 : ce que chaque entraînement admet est refusé et nommé, jamais ignoré")
    void entrainements() {
        assertEquals("$.propulsion.thrusters[0]", refus(luge(MOTEUR + ", " + VARIABLE + ", "
                + propulsion(HELICE.replace(", \"max_torque\": 180", "")))));
        assertEquals("$.propulsion.thrusters[0]", refus(luge(MOTEUR + ", " + VARIABLE + ", "
                + propulsion(HELICE.replace(", \"shaft_rpm\": 2400", "")))));
        assertEquals("$.propulsion.thrusters[0].store", refus(luge(MOTEUR + ", " + RESERVE + ", " + VARIABLE + ", "
                + propulsion(HELICE.replace("\"reverse\"", "\"store\": \"kerosene\", \"reverse\"")))));
        assertEquals("$.propulsion.thrusters[0].drive", refus(luge(VARIABLE + ", " + propulsion(HELICE))));
        assertEquals("$.propulsion.thrusters[0].max_torque", refus(luge(RESERVE + ", "
                + propulsion(TUYERE.replace("\"reverse\"", "\"max_torque\": 10, \"reverse\"")))));
        assertEquals("$.propulsion.thrusters[0]", refus(luge(RESERVE + ", "
                + propulsion(TUYERE.replace(", \"consumption\": [[0, 0], [1, 120]]", "")))));
        assertEquals("$.propulsion.thrusters[0].consumption[1]", refus(luge(RESERVE + ", "
                + propulsion(TUYERE.replace("[1, 120]", "[0, 120]")))));
        assertEquals("$.propulsion.thrusters[0].axis", refus(luge(RESERVE + ", "
                + propulsion(TUYERE.replace("[0, 0, 2]", "[0, 0, 0.0009]")))));
        assertEquals("$.propulsion.thrusters[0].max_thrust", refus(luge(RESERVE + ", "
                + propulsion(TUYERE.replace("4000", "0")))));
        assertEquals("$.propulsion.thrusters[0].max_thrust", refus(luge(RESERVE + ", "
                + propulsion(TUYERE.replace("4000", "10000001")))));
        assertEquals("$.propulsion.thrusters[0].reverse", refus(luge(RESERVE + ", "
                + propulsion(TUYERE.replace("0.4", "1.5")))));
        assertEquals("$.propulsion.thrusters[0].command", refus(luge(RESERVE + ", "
                + propulsion(TUYERE.replace("\"reverse\"", "\"command\": \"pousse\", \"reverse\"")))));
        String seize = String.join(", ", java.util.stream.IntStream.range(0, 17).mapToObj(rang ->
                "{\"name\": \"t" + rang + "\", \"node\": \"t\", \"drive\": \"direct\", \"max_thrust\": 1}")
                .toList());
        assertEquals("$.propulsion.thrusters", refus(luge(propulsion(seize))));
    }

    @Test
    @DisplayName("ADR-208 D3 : un propulseur prend le tangage, le roulis ou le lacet du conducteur en commande, au"
            + " schéma 14 ; au schéma 13, la source n'existe pas")
    void commandeDeVol() throws DefinitionException {
        for (String source : new String[] {"vehicle.pitch", "vehicle.roll", "vehicle.yaw"}) {
            String tuyere = TUYERE.replace("\"reverse\"", "\"command\": \"" + source + "\", \"reverse\"");
            lire(luge(RESERVE + ", " + propulsion(tuyere)).replace("\"schema\": 12", "\"schema\": 14"));
            assertEquals("$.propulsion.thrusters[0].command", refus(luge(RESERVE + ", " + propulsion(tuyere))
                    .replace("\"schema\": 12", "\"schema\": 13")), source);
        }
    }

    private static ByteBuffer section(Definition definition) throws DefinitionException {
        byte[] octets = DefinitionEncoder.encode(definition, true, CollisionGroupRegistry.empty(), nom -> 0).bytes();
        int debut = octets.length - VehicleSpec.size(definition.root());
        return ByteBuffer.wrap(octets, debut, octets.length - debut).slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    @DisplayName("ADR-204 D3 : DEFN 8 — l'en-tête de 176 octets compte les propulseurs, chacun fait 48 octets puis sa"
            + " consommation (DEFN 9 depuis l'équilibre, ADR-215 ; 10 depuis les pattes, ADR-219)")
    void section() throws DefinitionException {
        assertEquals(14, DefinitionEncoder.VERSION, "14 depuis le sillage (ADR-214 D8), 13 depuis les températures (D6), 12 depuis la commande et l'énergie des pattes (ADR-219 tranche 6), 11 depuis les profils des surfaces (ADR-214) et les surfaces mobiles"
                + " (ADR-216), 10 depuis les chenilles, les rails et les pattes");
        Definition luge = lire(luge(MOTEUR + ", " + RESERVE + ", " + VARIABLE + ", " + propulsion(TUYERE, HELICE)));
        ByteBuffer in = section(luge);
        assertEquals(176, VehicleSpec.HEADER_BYTES);
        assertEquals(VehicleSpec.HEADER_BYTES + 2 * VehicleSpec.THRUSTER_BYTES + 2 * 8 + 2 * 8
                + VehicleSpec.RAIL_HEADER_BYTES + Foils.HEADER_BYTES + Envelopes.HEADER_BYTES + Thermals.HEADER_BYTES + Wakes.HEADER_BYTES, in.remaining(),
                "deux propulseurs, la consommation de la tuyère, la courbe du moteur, l'en-tête des rails (DEFN 10), celui des"
                        + " profils (DEFN 11)");
        assertEquals(0, in.getShort(0), "aucune roue");
        assertEquals(2, in.getShort(172), "deux propulseurs");
        assertEquals(0, in.getShort(174));
        int tuyere = VehicleSpec.HEADER_BYTES + 2 * 8;
        List<DefinitionChecker.AssetReference> refs = DefinitionChecker.assetReferences(luge.root());
        assertEquals("$.propulsion.thrusters[0].node", refs.get(in.getInt(tuyere)).path());
        assertEquals(0, in.get(tuyere + 4), "direct");
        assertEquals(0, in.get(tuyere + 5), "la réserve kerosene, au rang 0");
        assertEquals(0, in.getShort(tuyere + 6), "sans source");
        assertEquals(2f, in.getFloat(tuyere + 16), "l'axe tel que déclaré : le natif le norme");
        assertEquals(4000f, in.getFloat(tuyere + 20));
        assertEquals(0.4f, in.getFloat(tuyere + 24));
        assertEquals(0.3f, in.getFloat(tuyere + 28));
        assertEquals(0f, in.getFloat(tuyere + 32));
        assertEquals(0f, in.getFloat(tuyere + 36));
        assertEquals(2, in.getShort(tuyere + 40), "deux points de consommation");
        assertEquals(0, in.getShort(tuyere + 42));
        assertEquals(0, in.getInt(tuyere + 44));
        assertEquals(120f, in.getFloat(tuyere + 48 + 12));
        int helice = tuyere + 48 + 16;
        assertEquals("$.propulsion.thrusters[1].node", refs.get(in.getInt(helice)).path());
        assertEquals(1, in.get(helice + 4), "mené par l'arbre");
        assertEquals((byte) 255, in.get(helice + 5), "aucune réserve");
        assertEquals(1, in.getShort(helice + 6), "liée à une source");
        assertEquals(-1f, in.getFloat(helice + 16), "−Z, l'avant, par défaut");
        assertEquals(180f, in.getFloat(helice + 32));
        assertEquals(2400f, in.getFloat(helice + 36));
        assertEquals(0, in.getShort(helice + 40));
    }

    @Test
    @DisplayName("ADR-204 D2 : la poussée de chaque propulseur est un paramètre ; sans roue, ni frein, ni pneu, ni"
            + " suspension, ni braquage, ni appui")
    void parametres() throws DefinitionException {
        Definition luge = lire(luge(RESERVE + ", " + propulsion(TUYERE)));
        Tuning table = Tuning.of("mymod:luge", luge.root());
        assertEquals(List.of(Parameters.thrusterMaxThrust("tuyere"), Parameters.AERO_DRAG), table.names());
        Tuning.Parameter poussee = table.get(0);
        assertEquals(4000, poussee.base());
        assertFalse(poussee.limit().contains(0));
        assertTrue(poussee.limit().contains(1e7));
        assertFalse(poussee.limit().contains(1.0000001e7));
        assertEquals("axion.parameter.thruster.max_thrust", Parameters.translationKey(poussee.name()));
        // Le natif reçoit la poussée au rang du propulseur, quel que soit son nom.
        AssemblyParameters parametres = new AssemblyParameters(table);
        float[] champs = parametres.fields(SimCommandStream.PARAMETER_FIELDS);
        int rang = SimCommandStream.PARAMETER_FIELDS.indexOf(AssemblyParameters.THRUSTER_SLOT + 0);
        assertEquals(4000f, champs[rang]);
        assertTrue(Float.isNaN(champs[rang + 1]), "pas de second propulseur");
        assertEquals(SimCommandStream.SET_PARAMETERS_BYTES, 8 + 4 * SimCommandStream.PARAMETER_FIELDS.size() + 4);
    }

    @Test
    @DisplayName("ADR-204 D2, CAP-38 : un propulseur se renomme par une révision, au schéma 12")
    void renommage() {
        assertTrue(Revisions.kinds(12).contains("thrusters"));
        assertFalse(Revisions.kinds(11).contains("thrusters"));
        assertTrue(Revisions.kinds(11).contains("stores"));
    }
}
