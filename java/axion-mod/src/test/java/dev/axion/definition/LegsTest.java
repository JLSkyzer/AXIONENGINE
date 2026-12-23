package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-219, tranche 3 : les pattes d'un marcheur au schéma 17 — {@code vehicle.legs}, ses refus nommés, ses références aux
 * nodes et son enregistrement en fin de section du {@code DEFN} 10.
 */
class LegsTest {

    private static final String MODELE = "mymod:axion/models/marcheur.glb";
    private static final DefinitionRules REGLES = new DefinitionRules(true, Set.of(MODELE)::contains);

    private static final String PATTE_GAUCHE = "{\"name\": \"av_g\", \"chain\": [\"hanche_g\", \"cuisse_g\", \"pied_g\"],"
            + " \"bend\": [0, 0, 1], \"stance\": [-0.5, 0.25], \"step_height\": 0.6}";

    private static final String PATTE_DROITE = "{\"name\": \"av_d\", \"chain\": [\"hanche_d\", \"pied_d\"],"
            + " \"bend\": [0, 0, -1], \"stance\": [0.5, 0], \"step_height\": 4}";

    private static final String ALLURE = "{\"name\": \"marche\", \"max_speed\": 1.5, \"period\": 1.25, \"duty\": 0.75,"
            + " \"lift\": 0.15, \"phase\": {\"av_d\": 0.5}}";

    private static final String SOUTIEN = "\"support\": {\"stiffness\": 30, \"damping\": 11}";

    private static final String EQUILIBRE = "\"balance\": {\"response\": 10, \"damping\": 1, \"max_torque\": 20000,"
            + " \"fall_angle\": 0.9}";

    private static final String PATTES = "\"list\": [" + PATTE_GAUCHE + ", " + PATTE_DROITE + "], \"gaits\": [" + ALLURE
            + "], " + SOUTIEN;

    private static String marcheur(int schema, String corps) {
        return "{\"schema\": " + schema + ", \"asset\": \"mymod:models/marcheur.glb\", \"kind\": \"vehicle\", " + corps
                + "}";
    }

    private static String pattes(String champs) {
        return "\"vehicle\": {\"legs\": {" + champs + "}}";
    }

    private static Definition lire(String json) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/marcheur.json", json.getBytes(StandardCharsets.UTF_8),
                REGLES);
    }

    private static DefinitionException refus(String json) {
        return assertThrows(DefinitionException.class, () -> lire(json));
    }

    /** Le chemin du refus d'un marcheur dont les pattes changent ce qu'on leur dit, au schéma 17. */
    private static String chemin(String avant, String apres) {
        String champs = PATTES + ", " + EQUILIBRE;
        assertTrue(champs.contains(avant), avant);
        return refus(marcheur(17, pattes(champs.replace(avant, apres)))).path();
    }

    private static DefinitionEncoder.Encoded encoder(Definition definition) throws DefinitionException {
        return DefinitionEncoder.encode(definition, true, CollisionGroupRegistry.empty(), nom -> 0);
    }

    private static ByteBuffer section(Definition definition) throws DefinitionException {
        byte[] octets = encoder(definition).bytes();
        int debut = octets.length - VehicleSpec.size(definition.root());
        return ByteBuffer.wrap(octets, debut, octets.length - debut).slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int rang(DefinitionEncoder.Encoded encode, String chemin) {
        for (int rang = 0; rang < encode.references().size(); rang++) {
            if (encode.references().get(rang).path().equals(chemin)) {
                return rang;
            }
        }
        throw new AssertionError("aucune référence en " + chemin);
    }

    @Test
    @DisplayName("ADR-219 D1 : au schéma 17 les pattes se déclarent, avec ou sans roue ; au schéma 16 la clé est inconnue")
    void schema() throws DefinitionException {
        lire(marcheur(17, pattes(PATTES + ", " + EQUILIBRE + ", \"turn_rate\": 0.5, \"edge\": \"walk\"")));
        lire(marcheur(17, pattes("\"list\": [" + PATTE_GAUCHE + "], " + SOUTIEN)));
        lire(marcheur(17, "\"wheels\": [{\"node\": \"roue\", \"radius\": 0.3}], " + pattes(PATTES)));
        DefinitionException ancien = refus(marcheur(16, pattes(PATTES)));
        assertEquals("$.vehicle.legs", ancien.path());
        assertTrue(ancien.getMessage().contains("clé inconnue du schéma 16"), ancien::getMessage);
    }

    @Test
    @DisplayName("ADR-219 D1 : des pattes hors d'un véhicule sont refusées et nommées")
    void seulUnVehicule() {
        DefinitionException objet = refus(marcheur(17, pattes(PATTES)).replace("\"kind\": \"vehicle\"",
                "\"kind\": \"rigid_object\""));
        assertEquals("$.vehicle.legs", objet.path());
        assertTrue(objet.getMessage().contains("kind"), objet::getMessage);
    }

    @Test
    @DisplayName("ADR-219 D1 : chaque patte hors de ses bornes est refusée à son chemin")
    void refusDesPattes() {
        String liste = "\"list\": [" + PATTE_GAUCHE + ", " + PATTE_DROITE + "]";
        assertEquals("$.vehicle.legs.list", chemin(liste, "\"list\": []"));
        assertEquals("$.vehicle.legs.list", chemin(liste + ", ", ""));
        String trop = IntStream.range(0, 33)
                .mapToObj(i -> PATTE_GAUCHE.replace("\"av_g\"", "\"patte_" + i + "\""))
                .collect(Collectors.joining(", "));
        assertEquals("$.vehicle.legs.list", refus(marcheur(17, pattes("\"list\": [" + trop + "], " + SOUTIEN))).path());
        assertEquals("$.vehicle.legs.list[1].name", chemin("\"name\": \"av_d\"", "\"name\": \"av_g\""));
        String chaine = "[\"hanche_d\", \"pied_d\"]";
        assertEquals("$.vehicle.legs.list[1].chain", chemin(chaine, "[\"hanche_d\"]"));
        String dix = IntStream.range(0, 10).mapToObj(i -> "\"n" + i + "\"").collect(Collectors.joining(", "));
        assertEquals("$.vehicle.legs.list[1].chain", chemin(chaine, "[" + dix + "]"));
        assertEquals("$.vehicle.legs.list[0].bend", chemin("\"bend\": [0, 0, 1]", "\"bend\": [0, 0, 0]"));
        // Trop grand ou trop petit pour 32 bits : le natif recevrait l'infini, ou un bend nul.
        assertEquals("$.vehicle.legs.list[0].bend", chemin("\"bend\": [0, 0, 1]", "\"bend\": [1e39, 0, 1]"));
        assertEquals("$.vehicle.legs.list[0].bend", chemin("\"bend\": [0, 0, 1]", "\"bend\": [0, 0, 1e-60]"));
        assertEquals("$.vehicle.legs.list[0].bend", chemin("\"bend\": [0, 0, 1]", "\"bend\": [0, 1]"));
        assertEquals("$.vehicle.legs.list[0].stance", chemin("[-0.5, 0.25]", "[-0.5]"));
        assertEquals("$.vehicle.legs.list[0].stance", chemin("[-0.5, 0.25]", "[1e39, 0]"));
        assertEquals("$.vehicle.legs.list[0].step_height", chemin("\"step_height\": 0.6", "\"step_height\": 0"));
        assertEquals("$.vehicle.legs.list[0].step_height", chemin("\"step_height\": 0.6", "\"step_height\": 4.5"));
        assertEquals("$.vehicle.legs.list[0].step_height", chemin(", \"step_height\": 0.6", ""));
    }

    @Test
    @DisplayName("ADR-219 D1, D3 : chaque allure hors de ses bornes est refusée, une patte inconnue est nommée")
    void refusDesAllures() {
        String neuf = IntStream.range(0, 9)
                .mapToObj(i -> ALLURE.replace("\"marche\"", "\"allure_" + i + "\""))
                .collect(Collectors.joining(", "));
        assertEquals("$.vehicle.legs.gaits", chemin("[" + ALLURE + "]", "[" + neuf + "]"));
        assertEquals("$.vehicle.legs.gaits[1].name", chemin("[" + ALLURE + "]", "[" + ALLURE + ", " + ALLURE + "]"));
        assertEquals("$.vehicle.legs.gaits[0].max_speed", chemin("\"max_speed\": 1.5", "\"max_speed\": -1"));
        assertEquals("$.vehicle.legs.gaits[0].max_speed", chemin("\"max_speed\": 1.5", "\"max_speed\": 101"));
        assertEquals("$.vehicle.legs.gaits[0].period", chemin("\"period\": 1.25", "\"period\": 0"));
        assertEquals("$.vehicle.legs.gaits[0].period", chemin("\"period\": 1.25", "\"period\": 61"));
        assertEquals("$.vehicle.legs.gaits[0].duty", chemin("\"duty\": 0.75", "\"duty\": 1.5"));
        assertEquals("$.vehicle.legs.gaits[0].lift", chemin("\"lift\": 0.15", "\"lift\": -0.1"));
        assertEquals("$.vehicle.legs.gaits[0].lift", chemin("\"lift\": 0.15", "\"lift\": 4.5"));
        assertEquals("$.vehicle.legs.gaits[0].phase.av_d", chemin("\"av_d\": 0.5", "\"av_d\": 1"));
        assertEquals("$.vehicle.legs.gaits[0].phase.av_d", chemin("\"av_d\": 0.5", "\"av_d\": 0.999999999"));
        assertEquals("$.vehicle.legs.gaits[0].phase.av_d", chemin("\"av_d\": 0.5", "\"av_d\": -0.1"));
        DefinitionException inconnue = refus(marcheur(17,
                pattes(PATTES.replace("\"av_d\": 0.5", "\"arriere\": 0.5"))));
        assertEquals("$.vehicle.legs.gaits[0].phase.arriere", inconnue.path());
        assertTrue(inconnue.getMessage().contains("« arriere » : pas de patte de ce nom"), inconnue::getMessage);
    }

    @Test
    @DisplayName("ADR-219 D2, D4 : le soutien est exigé ; soutien, lacet, bord et équilibre hors bornes sont refusés")
    void refusDuSoutienEtDeLEquilibre() {
        assertEquals("$.vehicle.legs.support", chemin(", " + SOUTIEN, ""));
        assertEquals("$.vehicle.legs.support.stiffness", chemin("\"stiffness\": 30", "\"stiffness\": 0"));
        assertEquals("$.vehicle.legs.support.stiffness", chemin("\"stiffness\": 30", "\"stiffness\": 1001"));
        assertEquals("$.vehicle.legs.support.damping", chemin("\"damping\": 11", "\"damping\": -1"));
        assertEquals("$.vehicle.legs.support.damping", chemin("\"damping\": 11", "\"damping\": 1001"));
        assertEquals("$.vehicle.legs.turn_rate", chemin(SOUTIEN, SOUTIEN + ", \"turn_rate\": 21"));
        assertEquals("$.vehicle.legs.edge", chemin(SOUTIEN, SOUTIEN + ", \"edge\": \"jump\""));
        assertEquals("$.vehicle.legs.balance.response", chemin("\"response\": 10", "\"response\": 0"));
        assertEquals("$.vehicle.legs.balance.damping", chemin("\"damping\": 1,", "\"damping\": 11,"));
        assertEquals("$.vehicle.legs.balance.max_torque", chemin("\"max_torque\": 20000", "\"max_torque\": 2000000"));
        assertEquals("$.vehicle.legs.balance.fall_angle", chemin("\"fall_angle\": 0.9", "\"fall_angle\": 1.6"));
        assertEquals("$.vehicle.legs.balance.fall_angle", chemin(", \"fall_angle\": 0.9", ""));
    }

    @Test
    @DisplayName("ADR-219 D1 : chaque node d'une chaîne est une référence au modèle, comme le node d'une roue")
    void references() throws DefinitionException {
        List<DefinitionChecker.AssetReference> references =
                encoder(lire(marcheur(17, pattes(PATTES)))).references();
        assertEquals(List.of("hanche_g", "cuisse_g", "pied_g", "hanche_d", "pied_d"),
                references.stream().map(DefinitionChecker.AssetReference::name).toList());
        assertTrue(references.stream().allMatch(reference -> reference.category() == NameCategory.NODE));
        assertEquals("$.vehicle.legs.list[1].chain[0]", references.get(3).path());
    }

    @Test
    @DisplayName("ADR-219 : DEFN 10 — l'en-tête le dit au rang 175, l'enregistrement termine la section, après les rails, octet par octet")
    void section() throws DefinitionException {
        assertEquals(14, DefinitionEncoder.VERSION);
        Definition sans = lire(marcheur(17, "\"vehicle\": {}"));
        Definition avec = lire(marcheur(17, pattes(PATTES + ", " + EQUILIBRE
                + ", \"turn_rate\": 0.5, \"edge\": \"walk\"")));
        DefinitionEncoder.Encoded encode = encoder(avec);
        ByteBuffer in = section(avec);
        // En-tête, deux pattes de trois et deux nodes, une allure à deux phases.
        int enregistrement = 48 + (28 + 3 * 4) + (28 + 2 * 4) + (16 + 2 * 4);
        assertEquals(VehicleSpec.HEADER_BYTES + VehicleSpec.RAIL_HEADER_BYTES + enregistrement + Foils.HEADER_BYTES
                + Envelopes.HEADER_BYTES + Thermals.HEADER_BYTES + Wakes.HEADER_BYTES,
                in.remaining());
        assertEquals(VehicleSpec.size(sans.root()) + enregistrement, in.remaining());
        assertEquals(0, section(sans).get(175));
        assertEquals(0, in.get(174), "pas d'équilibre de deux-roues");
        assertEquals(1, in.get(175));

        // Les rails, toujours présents (ADR-218, DEFN 10), précèdent les pattes : leur en-tête seul, sans bogie.
        int tete = VehicleSpec.HEADER_BYTES + VehicleSpec.RAIL_HEADER_BYTES;
        assertEquals(2, in.getShort(tete), "pattes");
        assertEquals(1, in.getShort(tete + 2), "allures");
        assertEquals(3, in.getShort(tete + 4), "edge walk et équilibre");
        assertEquals(255, Byte.toUnsignedInt(in.get(tete + 6)), "aucune réserve");
        assertEquals(0, in.get(tete + 7), "aucun point de consommation");
        assertFlottants(in, tete + 8, 30f, 11f, 0.5f, 10f, 1f, 20000f, 0.9f, 0f, 0f, 1f);

        int gauche = tete + 48;
        assertEquals(3, in.getShort(gauche));
        assertEquals(0, in.getShort(gauche + 2));
        assertFlottants(in, gauche + 4, 0f, 0f, 1f, -0.5f, 0.25f, 0.6f);
        for (int node = 0; node < 3; node++) {
            assertEquals(rang(encode, "$.vehicle.legs.list[0].chain[" + node + "]"), in.getInt(gauche + 28 + 4 * node));
        }

        int droite = gauche + 40;
        assertEquals(2, in.getShort(droite));
        assertFlottants(in, droite + 4, 0f, 0f, -1f, 0.5f, 0f, 4f);
        for (int node = 0; node < 2; node++) {
            assertEquals(rang(encode, "$.vehicle.legs.list[1].chain[" + node + "]"), in.getInt(droite + 28 + 4 * node));
        }

        // La patte que phase tait reçoit 0, à son rang.
        int allure = droite + 36;
        assertFlottants(in, allure, 1.5f, 1.25f, 0.75f, 0.15f, 0f, 0.5f);
        // ADR-214 D4 (DEFN 11) : l'en-tête des profils, sans profil, termine la section.
        assertEquals(in.remaining(), allure + 24 + Foils.HEADER_BYTES + Envelopes.HEADER_BYTES + Thermals.HEADER_BYTES + Wakes.HEADER_BYTES);
    }

    @Test
    @DisplayName("ADR-219 : sans turn_rate, edge, balance ni allure, les défauts partent au natif")
    void defauts() throws DefinitionException {
        ByteBuffer in = section(lire(marcheur(17, pattes("\"list\": [" + PATTE_GAUCHE + "], " + SOUTIEN))));
        // Les rails, toujours présents (ADR-218, DEFN 10), précèdent les pattes : leur en-tête seul, sans bogie.
        int tete = VehicleSpec.HEADER_BYTES + VehicleSpec.RAIL_HEADER_BYTES;
        assertEquals(tete + 48 + 40 + Foils.HEADER_BYTES + Envelopes.HEADER_BYTES + Thermals.HEADER_BYTES + Wakes.HEADER_BYTES, in.remaining());
        assertEquals(0, in.getShort(tete + 2), "aucune allure");
        assertEquals(0, in.getShort(tete + 4), "edge stop, sans équilibre");
        assertFlottants(in, tete + 8, 30f, 11f, 1f, 0f, 0f, 0f, 0f, 0f, 0f, 1f);
    }

    @Test
    @DisplayName("ADR-219, ADR-215 : les pattes suivent l'équilibre d'un deux-roues, à la toute fin de la section")
    void apresLEquilibreDUnDeuxRoues() throws DefinitionException {
        String moto = "\"wheels\": [{\"node\": \"avant\", \"radius\": 0.3}], \"vehicle\": {\"balance\":"
                + " {\"max_lean\": 0.8, \"fall_angle\": 1.0, \"response\": 8, \"damping\": 1, \"max_torque\": 3000,"
                + " \"rest_speed\": 1}, \"legs\": {\"list\": [" + PATTE_GAUCHE + "], " + SOUTIEN + "}}";
        ByteBuffer in = section(lire(marcheur(17, moto)));
        assertEquals(1, in.get(174));
        assertEquals(1, in.get(175));
        int pattes = in.remaining() - 88 - Foils.HEADER_BYTES - Envelopes.HEADER_BYTES - Thermals.HEADER_BYTES - Wakes.HEADER_BYTES;
        assertEquals(1, in.getShort(pattes), "l'enregistrement des pattes est le dernier");
        assertEquals(0, in.get(pattes - VehicleSpec.RAIL_HEADER_BYTES), "l'en-tête des rails, sans bogie, le précède");
        assertEquals(0.8f, in.getFloat(pattes - VehicleSpec.RAIL_HEADER_BYTES - VehicleSpec.BALANCE_BYTES),
                "l'équilibre précède les rails");
    }

    @Test
    @DisplayName("ADR-188 D6, ADR-219 : à l'échelle 0,5, stance, step_height et lift sont moitié ; bend et vitesse, non")
    void echelle() throws DefinitionException {
        ByteBuffer in = section(lire(marcheur(17, "\"scale\": 0.5, " + pattes(PATTES))));
        int gauche = VehicleSpec.HEADER_BYTES + VehicleSpec.RAIL_HEADER_BYTES + 48;
        assertFlottants(in, gauche + 4, 0f, 0f, 1f, -0.25f, 0.125f, 0.3f);
        int allure = gauche + 40 + 36;
        assertFlottants(in, allure, 1.5f, 1.25f, 0.75f, 0.075f);
    }

    @Test
    @DisplayName("ADR-219 D1 : les bornes en nombre sont celles du natif")
    void pariteAvecLeNatif() throws IOException {
        String natif = Files.readString(Path.of(System.getProperty("axion.repo.dir"),
                "crates/ax-model/src/dm/vehicle.rs"), StandardCharsets.UTF_8);
        assertTrue(natif.contains("pub const MAX_LEGS: usize = " + VehicleSpec.MAX_LEGS + ";"));
        assertTrue(natif.contains("pub const MAX_GAITS: usize = " + VehicleSpec.MAX_GAITS + ";"));
        assertTrue(natif.contains("pub const MAX_LEG_SEGMENTS: usize = " + (VehicleSpec.LEG_MAX_NODES - 1) + ";"));
    }

    /** Une chenille sur des nodes du marcheur, pour l'essai de la fusion (T-347). */
    private static final String CHENILLES = "\"tracks\": {\"steering\": {\"mode\": \"differential\", \"max_torque\": 6000},"
            + " \"list\": [{\"name\": \"gauche\", \"sprocket\": {\"node\": \"barbotin\", \"radius\": 0.3},"
            + " \"idler\": {\"node\": \"tendeur\", \"radius\": 0.3}, \"road_wheels\": [{\"node\": \"galet_1\","
            + " \"radius\": 0.25}, {\"node\": \"galet_2\", \"radius\": 0.25}], \"inertia\": 20}]}";

    /** Un bogie sur un node du marcheur, pour l'essai de la fusion (T-347). */
    private static final String RAILS = "\"rail\": {\"bogies\": [{\"name\": \"avant\", \"node\": \"bogie\","
            + " \"axles\": [0.6, -0.6], \"height\": 0.35, \"retention\": \"gravity\"}]}";

    @Test
    @DisplayName("T-347 : roues, chenilles, rails et pattes ensemble — acceptés ; les rails puis les pattes en fin de"
            + " section véhicule, la section chenilles après elle ; chacun y ajoute ce qu'il ajoute seul")
    void fusionDesChantiers() throws DefinitionException {
        String roues = "\"wheels\": [{\"node\": \"roue\", \"radius\": 0.3}], ";
        String pattes = "\"legs\": {" + PATTES + "}";
        Definition tout = lire(marcheur(17, roues + "\"vehicle\": {" + CHENILLES + ", " + RAILS + ", " + pattes
                + "}"));
        Definition sansRails = lire(marcheur(17, roues + "\"vehicle\": {" + CHENILLES + ", " + pattes + "}"));
        Definition sansPattes = lire(marcheur(17, roues + "\"vehicle\": {" + CHENILLES + ", " + RAILS + "}"));
        int octets = encoder(tout).bytes().length;
        int chenilles = Tracks.size(tout.root());
        assertEquals(Tracks.HEADER_BYTES + Tracks.TRACK_BYTES + 2 * Tracks.ROAD_WHEEL_BYTES, chenilles);
        // Hors des sections, chaque node nommé ajoute une référence : on compare les sections du véhicule.
        assertEquals(VehicleSpec.RAIL_BOGIE_BYTES, VehicleSpec.size(tout.root()) - VehicleSpec.size(sansRails.root()),
                "un bogie");
        assertEquals(Tracks.size(tout.root()), Tracks.size(sansRails.root()), "les chenilles ne changent pas");
        assertTrue(VehicleSpec.size(tout.root()) > VehicleSpec.size(sansPattes.root()), "les pattes");
        assertTrue(octets > encoder(sansPattes).bytes().length);

        // La section véhicule précède la section chenilles : les rails (un bogie, sans rails motorisés) puis les pattes.
        byte[] tous = encoder(tout).bytes();
        ByteBuffer entete = ByteBuffer.wrap(tous).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(DefinitionEncoder.FLAG_VEHICLE | DefinitionEncoder.FLAG_TRACKS, entete.getShort(6));
        int fin = tous.length - chenilles;
        assertEquals(1, entete.getShort(fin), "une chenille, en tête de la dernière section");
        ByteBuffer vehicule = ByteBuffer.wrap(tous, fin - VehicleSpec.size(tout.root()), VehicleSpec.size(tout.root()))
                .slice().order(ByteOrder.LITTLE_ENDIAN);
        int pattesEn = vehicule.remaining() - Foils.HEADER_BYTES - Envelopes.HEADER_BYTES - Thermals.HEADER_BYTES - Wakes.HEADER_BYTES
                - (VehicleSpec.size(tout.root()) - VehicleSpec.size(sansPattes.root()));
        int railsEn = pattesEn - VehicleSpec.RAIL_HEADER_BYTES - VehicleSpec.RAIL_BOGIE_BYTES;
        assertEquals(1, vehicule.get(railsEn), "un bogie à l'en-tête des rails");
        assertEquals(0, vehicule.get(railsEn + 1), "sans rails motorisés");
        assertEquals(2, vehicule.getShort(pattesEn), "deux pattes à l'en-tête des pattes");
    }

    private static final String COMMANDE = "\"command\": {\"forward\": {\"source\": \"vehicle.throttle\"}, \"turn\": {\"source\":"
            + " \"vehicle.steer\", \"scale\": -1}, \"strafe\": {\"source\": \"leg.av_g.phase\", \"offset\": -0.5}, \"gait\":"
            + " {\"source\": \"legs.speed\", \"scale\": 0.5}}";

    @Test
    @DisplayName("ADR-219 D3, D9, tranche 7 : au schéma 18 les pattes se règlent et se commandent ; au 17 ces clés sont"
            + " inconnues")
    void schemaDix8() throws DefinitionException {
        String reglage = "\"attitude\": \"slope\", \"get_up\": true, \"height_range\": 0.4, \"max_force\": 90000,"
                + " \"speed_scale\": 1.5";
        Definition lue = lire(marcheur(18, pattes(PATTES + ", " + EQUILIBRE + ", " + reglage + ", " + COMMANDE)));
        LegCommands.Spec spec = LegCommands.of(lue.root());
        assertEquals(List.of("av_g", "av_d"), spec.legs());
        assertEquals(List.of("marche"), spec.gaits());
        assertEquals("vehicle.throttle", spec.link("forward").source());
        assertEquals(-1.0, spec.link("turn").scale());
        assertEquals(-0.5, spec.link("strafe").offset());
        assertEquals(0.5, spec.link("gait").scale());
        assertEquals(null, spec.link("height"), "une grandeur sans source n'en a pas");
        assertTrue(spec.declared() && spec.linked());
        assertFalse(LegCommands.of(lire(marcheur(18, pattes(PATTES))).root()).linked());
        assertEquals(LegCommands.Spec.NONE, LegCommands.of(
                lire(marcheur(18, "\"wheels\": [{\"node\": \"roue\", \"radius\": 0.3}]")).root()));

        for (String cle : new String[] {"attitude", "get_up", "height_range", "max_force", "speed_scale", "command"}) {
            String valeur = cle.equals("attitude") ? "\"slope\"" : cle.equals("get_up") ? "true"
                    : cle.equals("command") ? "{}" : "1";
            DefinitionException ancien = refus(marcheur(17, pattes(PATTES + ", \"" + cle + "\": " + valeur)));
            assertEquals("$.vehicle.legs." + cle, ancien.path(), cle);
            assertTrue(ancien.getMessage().contains("schéma 17"), ancien::getMessage);
        }
    }

    @Test
    @DisplayName("ADR-219 D9, tranche 7 : chaque réglage hors de ses bornes et chaque source inconnue est refusé à son chemin")
    void refusDix8() {
        String base = PATTES + ", " + EQUILIBRE;
        assertEquals("$.vehicle.legs.attitude", refus(marcheur(18, pattes(base + ", \"attitude\": \"tilt\""))).path());
        assertEquals("$.vehicle.legs.height_range", refus(marcheur(18, pattes(base + ", \"height_range\": 11"))).path());
        assertEquals("$.vehicle.legs.height_range", refus(marcheur(18, pattes(base + ", \"height_range\": -1"))).path());
        assertEquals("$.vehicle.legs.max_force", refus(marcheur(18, pattes(base + ", \"max_force\": 1e10"))).path());
        assertEquals("$.vehicle.legs.speed_scale", refus(marcheur(18, pattes(base + ", \"speed_scale\": 0"))).path());
        assertEquals("$.vehicle.legs.speed_scale", refus(marcheur(18, pattes(base + ", \"speed_scale\": 101"))).path());
        assertEquals("$.vehicle.legs.command.forward.source", refus(marcheur(18,
                pattes(base + ", \"command\": {\"forward\": {\"source\": \"inconnue.x\"}}"))).path());
        assertEquals("$.vehicle.legs.command.turn.source", refus(marcheur(18,
                pattes(base + ", \"command\": {\"turn\": {\"source\": \"leg.fantome.phase\"}}"))).path());
        assertEquals("$.vehicle.legs.command.height.source", refus(marcheur(18,
                pattes(base + ", \"command\": {\"height\": {\"scale\": 1}}"))).path());
        assertEquals("$.vehicle.legs.command.vitesse", refus(marcheur(18,
                pattes(base + ", \"command\": {\"vitesse\": {\"source\": \"speed\"}}"))).path());
        assertEquals("$.vehicle.legs.store", refus(marcheur(18,
                pattes(base + ", \"store\": \"fantome\", \"consumption\": [[0, 0], [1, 1]]"))).path());
        assertEquals("$.vehicle.legs", refus(marcheur(18, pattes(base + ", \"consumption\": [[0, 0], [1, 1]]"))).path());
    }

    @Test
    @DisplayName("ADR-219 D9, tranche 7 : une variable non répliquée ne commande pas les pattes — un client ne calculerait"
            + " pas la même commande")
    void variableNonRepliquee() throws DefinitionException {
        String variables = "\"variables\": {\"avance\": {\"type\": \"float\", \"min\": -1, \"max\": 1,"
                + " \"replicate\": \"%s\"}}, ";
        String commande = "\"command\": {\"forward\": {\"source\": \"var.avance\"}}";
        lire(marcheur(18, String.format(variables, "all") + pattes(PATTES + ", " + commande)));
        DefinitionException muette = refus(marcheur(18, String.format(variables, "none")
                + pattes(PATTES + ", " + commande)));
        assertEquals("$.vehicle.legs.command.forward.source", muette.path());
        assertTrue(muette.getMessage().contains("répliquée"), muette::getMessage);
    }

    @Test
    @DisplayName("ADR-219 D9, tranche 7 : les sources leg.<nom>.* et legs.* se lisent dans une piste procédurale au schéma"
            + " 18, et pas au 17")
    void sources() throws DefinitionException {
        String piste = "\"procedural\": [{\"node\": \"hanche_g\", \"channel\": \"translation\", \"axis\": \"y\","
                + " \"source\": \"%s\"}]";
        for (String source : List.of("leg.av_g.on_ground", "leg.av_d.phase", "legs.gait", "legs.speed")) {
            lire(marcheur(18, pattes(PATTES) + ", " + String.format(piste, source)));
        }
        DefinitionException inconnue = refus(marcheur(18, pattes(PATTES) + ", " + String.format(piste, "leg.fantome.phase")));
        assertTrue(inconnue.path().startsWith("$.procedural"), inconnue::path);
        DefinitionException ancien = refus(marcheur(17, pattes(PATTES) + ", " + String.format(piste, "legs.gait")));
        assertTrue(ancien.getMessage().contains("legs.gait"), ancien::getMessage);
    }

    private static void assertFlottants(ByteBuffer in, int debut, float... attendus) {
        for (int i = 0; i < attendus.length; i++) {
            assertEquals(attendus[i], in.getFloat(debut + 4 * i), "champ " + i + " à partir de " + debut);
        }
    }
}
