package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import dev.axion.bridge.SimClusters;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-207 D6 : ce que disent {@code /axion dimension} et {@code /axion info}, et la lecture de la table native. */
class DimensionReportTest {

    private static final SimClusters.Cluster CLUSTER = new SimClusters.Cluster(2, 3, 1200.5, 64, -80, 812.25);

    @Test
    @DisplayName("ADR-211 D8 : /axion dimension dit le plafond de vitesse et ses sources, /axion info la vitesse effective")
    void vitesses() {
        assertEquals(List.of("  plafond de vitesse : 680 m/s — source : défaut d'AXION"),
                DimensionReport.speedCap(dev.axion.api.physics.DimensionSpeedCap.DEFAULT, Map.of()));
        Map<Source, Double> layers = new EnumMap<>(Source.class);
        layers.put(Source.SERVER, 8000.0);
        layers.put(Source.CONTENT, 30000.0);
        assertEquals(List.of("  plafond de vitesse : 8000 m/s — source : fichier de surcharges du serveur",
                "    fichier de surcharges du serveur : 8000 m/s",
                "    contenu enregistré par un mod : 30000 m/s (recouvert)"),
                DimensionReport.speedCap(new dev.axion.api.physics.DimensionSpeedCap(8000, Source.SERVER), layers));
        dev.axion.physics.SpeedLimits.Category jet = new dev.axion.physics.SpeedLimits.Category("air", "jet");
        assertEquals(List.of("  vitesse maximale : 680 m/s — source : plafond de sa dimension",
                "    catégorie : air/jet", "    cause missiles:booster : 3400 m/s"),
                DimensionReport.speed(new dev.axion.api.physics.SpeedLimit(680,
                        dev.axion.api.physics.SpeedLimit.Source.DIMENSION, Map.of("missiles:booster", 3400.0)), jet));
        assertEquals("  vitesse maximale : 1200 m/s — source : fichier de surcharges, sous-type « air/jet »",
                DimensionReport.speed(new dev.axion.api.physics.SpeedLimit(1200,
                        dev.axion.api.physics.SpeedLimit.Source.CONFIG_SUBTYPE, Map.of()), jet).get(0));
        assertEquals("    catégorie : aucune", DimensionReport.speed(new dev.axion.api.physics.SpeedLimit(300,
                dev.axion.api.physics.SpeedLimit.Source.DEFAULT, Map.of()), null).get(1));
    }

    private static byte[] table(int clusters, int members, int extra) {
        ByteBuffer out = ByteBuffer.allocate(8 + clusters * 40 + members * 12 + extra).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(clusters).putInt(members);
        for (int index = 0; index < clusters; index++) {
            out.putInt(index).putInt(index + 1).putDouble(1).putDouble(2).putDouble(3).putDouble(4);
        }
        for (int index = 0; index < members; index++) {
            out.putInt(7 + index).putInt(1).putInt(index % Math.max(clusters, 1));
        }
        return out.array();
    }

    @Test
    @DisplayName("Une dimension sans échelle le dit, et nomme ses grappes")
    void sansEchelle() {
        List<String> lines = DimensionReport.lines("minecraft:overworld",
                new DistanceScaleSetting(DistanceScale.NONE, Source.NONE), Map.of(),
                new SimClusters(List.of(CLUSTER), List.of(new SimClusters.Member(7, 1, 2))));
        assertEquals("AXION : dimension minecraft:overworld", lines.get(0));
        assertTrue(lines.get(1).contains("aucune, 1 bloc = 1 mètre"), lines.get(1));
        assertEquals("  grappes de simulation : 1, assemblies : 1", lines.get(2));
        assertTrue(lines.get(3).contains("grappe 2 : origine (1200.50, 64, -80), 3 corps, étendue 812.25 blocs"),
                lines.get(3));
        assertTrue(lines.get(3).contains("pas du f32 au pire 6.10e-05 bloc"), lines.get(3));
    }

    @Test
    @DisplayName("L'échelle en vigueur, sa source, et ce que chaque source dit — la recouverte comme telle")
    void sourcesEtPriorite() {
        Map<Source, DistanceScale> layers = new EnumMap<>(Source.class);
        layers.put(Source.SERVER, DistanceScale.of(10));
        layers.put(Source.CONTENT, new DistanceScale(4, DistanceScale.Axes.ALL, 8, 32));
        List<String> lines = DimensionReport.lines("monmod:ciel",
                new DistanceScaleSetting(DistanceScale.of(10), Source.SERVER), layers, SimClusters.NONE);
        assertEquals("  échelle des distances : 10, axes horizontaux, fondu de 16 à 64 blocs — source : fichier de"
                + " surcharges du serveur", lines.get(1));
        assertEquals("    fichier de surcharges du serveur : 10, axes horizontaux, fondu de 16 à 64 blocs", lines.get(2));
        assertEquals("    contenu enregistré par un mod : 4, axes tous, fondu de 8 à 32 blocs (recouverte)",
                lines.get(3));
        assertEquals("  grappes de simulation : 0, assemblies : 0", lines.get(4));
    }

    @Test
    @DisplayName("Au-delà de 32 grappes, le rapport compte le reste sans les détailler")
    void borne() {
        SimClusters many = SimClusters.decode(table(40, 0, 0));
        List<String> lines = DimensionReport.lines("m:d", new DistanceScaleSetting(DistanceScale.NONE, Source.NONE),
                Map.of(), many);
        assertEquals("    … 8 de plus", lines.get(lines.size() - 1));
        assertEquals(2 + 1 + 32 + 1, lines.size());
    }

    @Test
    @DisplayName("L'assembly : son échelle effective, celle de sa dimension, et sa grappe")
    void infoAssembly() {
        List<String> lines = DimensionReport.info("axion:avion", "monmod:ciel", 7.5,
                new DistanceScaleSetting(DistanceScale.of(10), Source.API), Optional.of(CLUSTER));
        assertEquals("AXION : assembly axion:avion dans monmod:ciel", lines.get(0));
        assertTrue(lines.get(1).contains("7.50 sur 10 (fondu de 16 à 64 blocs de tout collider)"), lines.get(1));
        assertTrue(lines.get(2).startsWith("  grappe : grappe 2 : origine"), lines.get(2));
        List<String> sans = DimensionReport.info("axion:avion", "minecraft:overworld", 1,
                new DistanceScaleSetting(DistanceScale.NONE, Source.NONE), Optional.empty());
        assertTrue(sans.get(1).contains("1 (sa dimension n'en a pas)"), sans.get(1));
        assertEquals("  grappe : inconnue du natif", sans.get(2));
    }

    @Test
    @DisplayName("A181 : /axion info dit l'échelle propre qui l'emporte, et ce que chaque cause pose")
    void echellePropre() {
        assertEquals(List.of("  échelle propre : aucune, elle suit celle de sa dimension"),
                DimensionReport.ownScale(java.util.Map.of(), Optional.empty()));
        DistanceScale espace = new DistanceScale(1000, DistanceScale.Axes.ALL, 50, 500);
        java.util.Map<String, DistanceScale> causes = new java.util.TreeMap<>();
        causes.put("vaisseaux:croisiere", espace);
        causes.put("rp:limiteur", DistanceScale.NONE);
        List<String> lignes = DimensionReport.ownScale(causes, Optional.of(DistanceScale.NONE));
        assertEquals("  échelle propre : 1, axes horizontaux, fondu de 16 à 64 blocs — remplace celle de sa dimension",
                lignes.get(0));
        assertEquals(List.of("    rp:limiteur : 1, axes horizontaux, fondu de 16 à 64 blocs",
                "    vaisseaux:croisiere : 1000, axes tous, fondu de 50 à 500 blocs"), lignes.subList(1, 3));
    }

    @Test
    @DisplayName("La table native : deux comptes, les grappes, les assemblies ; la grappe d'une assembly se retrouve")
    void table() {
        SimClusters read = SimClusters.decode(table(2, 3, 0));
        assertEquals(2, read.clusters().size());
        assertEquals(3, read.members().size());
        assertEquals(new SimClusters.Cluster(1, 2, 1, 2, 3, 4), read.clusters().get(1));
        assertEquals(Optional.of(read.clusters().get(1)), read.clusterOf(8, 1), "l'assembly d'index 8 est en grappe 1");
        assertEquals(Optional.empty(), read.clusterOf(8, 2), "une autre génération");
        assertEquals(Optional.empty(), read.clusterOf(99, 1));
        assertEquals(SimClusters.NONE, SimClusters.decode(table(0, 0, 0)));
    }

    @Test
    @DisplayName("Une table tronquée, trop longue ou aux comptes menteurs est refusée")
    void tableMalFormee() {
        assertThrows(IllegalArgumentException.class, () -> SimClusters.decode(new byte[7]));
        assertThrows(IllegalArgumentException.class, () -> SimClusters.decode(table(1, 1, 1)), "un octet en trop");
        byte[] tronquee = table(2, 1, 0);
        assertThrows(IllegalArgumentException.class,
                () -> SimClusters.decode(java.util.Arrays.copyOf(tronquee, tronquee.length - 1)));
        byte[] menteuse = table(1, 0, 0);
        menteuse[0] = (byte) 0xFF;
        menteuse[3] = (byte) 0xFF;
        assertThrows(IllegalArgumentException.class, () -> SimClusters.decode(menteuse), "un compte de 4 milliards");
    }

    @Test
    @DisplayName("Le pas du f32 à l'étendue : celui de sa distance, une puissance de deux")
    void pas() {
        assertEquals(Math.ulp(0f), new SimClusters.Cluster(0, 0, 0, 0, 0, 0).worstStep());
        assertEquals(Math.ulp(1024f), new SimClusters.Cluster(0, 1, 0, 0, 0, 1024).worstStep());
        assertEquals(6.103515625E-5, new SimClusters.Cluster(0, 1, 0, 0, 0, 512).worstStep(), 1e-12);
    }
}
