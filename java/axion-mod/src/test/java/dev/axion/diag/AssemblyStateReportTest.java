package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.api.assembly.CustomData;
import dev.axion.api.assembly.Nodes;
import net.minecraft.world.phys.Vec3;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190, axe Diagnostic : {@code /axion nodes} et {@code /axion data} montrent l'état d'une assembly. */
class AssemblyStateReportTest {

    /** Des nodes en lecture seule : un état par nom, comme l'API le rend. */
    private record FauxNodes(List<String> names, Set<String> hidden, Map<String, Double> emissive,
            Map<String, Vec3> color, Map<String, String> swapped, Map<String, List<String>> causes) implements Nodes {

        FauxNodes(List<String> names, Set<String> hidden, Map<String, Double> emissive, Map<String, Vec3> color,
                Map<String, String> swapped) {
            this(names, hidden, emissive, color, swapped, Map.of());
        }

        @Override
        public List<String> hiddenBy(String node) {
            return causes.getOrDefault(node, List.of());
        }

        @Override
        public boolean isHidden(String node) {
            return hidden.contains(node);
        }

        @Override
        public OptionalDouble emissive(String node) {
            return emissive.containsKey(node) ? OptionalDouble.of(emissive.get(node)) : OptionalDouble.empty();
        }

        @Override
        public Optional<Vec3> color(String node) {
            return Optional.ofNullable(color.get(node));
        }

        @Override
        public Optional<String> swappedWith(String node) {
            return Optional.ofNullable(swapped.get(node));
        }

        @Override
        public void hide(String node) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void show(String node) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void swapMesh(String node, String with) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setEmissive(String node, double value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setColor(String node, Vec3 rgb) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    @DisplayName("Les nodes changés, un par ligne, dans l'ordre du modèle ; les autres se comptent")
    void lesNodesChanges() {
        Nodes nodes = new FauxNodes(List.of("caisse", "porte", "siege", "phare", "roue"),
                Set.of("caisse", "siege"), Map.of("phare", 3.0), Map.of("phare", new Vec3(1, 0.5, 0.25)),
                Map.of("caisse", "porte"));
        assertEquals(List.of(
                        "AXION ENGINE — nodes de mymod:car : 5 dans le modèle, 3 changé(s)",
                        "  caisse : caché, remplacé par porte",
                        "  siege : caché",
                        "  phare : émission 3.00, teinte (1.00, 0.50, 0.25)"),
                AssemblyStateReport.nodes("mymod:car", nodes));
    }

    @Test
    @DisplayName("CAP-39 : un node caché dit par quelles causes")
    void lesCausesDUnNodeCache() {
        Nodes nodes = new FauxNodes(List.of("porte"), Set.of("porte"), Map.of(), Map.of(), Map.of(),
                Map.of("porte", List.of("ascenseur:porte", "axion:action")));
        assertEquals("  porte : caché (par ascenseur:porte, axion:action)",
                AssemblyStateReport.nodes("mymod:car", nodes).get(1));
    }

    @Test
    @DisplayName("ADR-190, Propriété : un node changé dit qui a fait le dernier geste, quand on le sait")
    void leDernierGeste() {
        Nodes nodes = new FauxNodes(List.of("porte", "phare", "roue"), Set.of(), Map.of("porte", 1.0, "phare", 3.0),
                Map.of(), Map.of());
        assertEquals(List.of("  porte : émission 1.00", "  phare : émission 3.00 — dernier geste : eclairage"),
                AssemblyStateReport.nodes("mymod:car", nodes,
                        node -> Optional.ofNullable(Map.of("phare", "eclairage", "roue", "autre").get(node)))
                        .subList(1, 3));
    }

    @Test
    @DisplayName("Aucun node changé : le modèle est à son état de départ")
    void aucunNodeChange() {
        Nodes nodes = new FauxNodes(List.of("caisse"), Set.of(), Map.of(), Map.of(), Map.of());
        assertEquals(List.of("AXION ENGINE — nodes de mymod:car : 1 dans le modèle, 0 changé(s)",
                        "  tous à leur état de départ"), AssemblyStateReport.nodes("mymod:car", nodes));
    }

    @Test
    @DisplayName("Au-delà de 50 nodes changés, le reste se compte")
    void lesNodesSeBornent() {
        List<String> noms = java.util.stream.IntStream.range(0, 60).mapToObj(i -> "n" + i).toList();
        List<String> lignes = AssemblyStateReport.nodes("mymod:car",
                new FauxNodes(noms, new TreeSet<>(noms), Map.of(), Map.of(), Map.of()));
        assertEquals(52, lignes.size());
        assertEquals("  … et 10 autre(s)", lignes.get(51));
    }

    /** Des données gardées, en lecture seule. */
    private record FausseDonnees(Map<String, byte[]> valeurs) implements CustomData {

        @Override
        public Set<String> namespaces() {
            return new TreeSet<>(valeurs.keySet());
        }

        @Override
        public Optional<byte[]> get(String namespace) {
            return Optional.ofNullable(valeurs.get(namespace));
        }

        @Override
        public boolean put(String namespace, byte[] value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void remove(String namespace) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    @DisplayName("Les données gardées, par mod : leur taille, et si elles partent aux clients")
    void lesDonneesParMod() {
        Map<String, byte[]> valeurs = new LinkedHashMap<>();
        valeurs.put("plaques", "AB-123-CD".getBytes(StandardCharsets.UTF_8));
        valeurs.put("gros", new byte[40]);
        valeurs.put("interne", new byte[3]);
        assertEquals(List.of(
                        "AXION ENGINE — données des mods de mymod:car : 3 espace(s) de noms",
                        "  gros : 40 octets, gardées ; au-delà de net.max_synced_custom_bytes (32), ne partent pas",
                        "  interne : 3 octets, gardées ; le mod ne les envoie pas aux clients",
                        "  plaques : 9 octets, envoyées aux clients"),
                AssemblyStateReport.data("mymod:car", new FausseDonnees(valeurs), Set.of("plaques", "gros")::contains,
                        32));
        assertEquals(List.of("AXION ENGINE — données des mods de mymod:car : 0 espace(s) de noms", "  aucune"),
                AssemblyStateReport.data("mymod:car", new FausseDonnees(Map.of()), ns -> true, 32));
    }

    @Test
    @DisplayName("ADR-201 D2 : chaque couplage à son rang, son rapport tenu et ses écarts ; rompu ou pas encore rapporté")
    void lesCouplages() {
        assertEquals(List.of("AXION ENGINE — couplages de mymod:boite : 3",
                        "  reducteur : rapport tenu -2.000, écart de vitesse 0.0100, écart de position -0.00200",
                        "  cremaillere : rompu (un de ses joints l'est)",
                        "  inverseur : rien rapporté : l'assembly n'a pas encore été éveillée"),
                AssemblyStateReport.couplings("mymod:boite", List.of("reducteur", "cremaillere", "inverseur"), List.of(
                        new dev.axion.physics.CouplingState(1, 1, 1, dev.axion.physics.CouplingState.BROKEN, 0.5f, 0f,
                                0f),
                        new dev.axion.physics.CouplingState(1, 1, 0, 0, -2f, 0.01f, -0.002f))));
        assertEquals(List.of("AXION ENGINE — couplages de mymod:caisse : 0", "  aucun : la definition n'en déclare pas"),
                AssemblyStateReport.couplings("mymod:caisse", List.of(), List.of()));
    }
}
