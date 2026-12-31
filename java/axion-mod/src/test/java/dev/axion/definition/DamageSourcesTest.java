package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.DamageSources.SampleMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-236 D10, D11 (T-1379) : le registre des sources de dégâts, la conversion d'un coup et la portée d'une explosion. */
class DamageSourcesTest {

    private static DamageSources lire(String... pairs) {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            files.put(pairs[i], pairs[i + 1]);
        }
        return DamageSources.load(VehicleSpecTest.source(files));
    }

    private static List<String> refus(String json) {
        return lire("m:axion/damage_sources/x.json", json).refusals();
    }

    @Test
    @DisplayName("T-1379 : le rang d'une source est sa place dans l'ordre des identifiants, quel que soit l'ordre de lecture")
    void rangs() {
        DamageSources lues = lire(
                "m:axion/damage_sources/zeta.json", "{\"schema\":1,\"type\":\"minecraft:magic\",\"energy_per_damage_point\":50}",
                "m:axion/damage_sources/alpha.json", "{\"schema\":1,\"type\":\"minecraft:arrow\",\"energy_per_damage_point\":300,"
                        + "\"origin\":\"projectile\",\"flags\":[\"sharp\"],\"sample_mode\":\"direct_entity\"}");
        assertTrue(lues.refusals().isEmpty(), lues.refusals().toString());
        assertEquals(List.of("m:axion/damage_sources/alpha.json", "m:axion/damage_sources/zeta.json"),
                List.copyOf(lues.profiles().keySet()));
        DamageSources.Profile fleche = lues.profile("minecraft:arrow");
        assertEquals(0, fleche.rank());
        assertEquals(2, fleche.origin(), "projectile");
        assertEquals(DamageSources.SHARP, fleche.flags());
        assertEquals(300f, fleche.energyPerPoint());
        assertEquals(SampleMode.DIRECT_ENTITY, fleche.sample());
        DamageSources.Profile magie = lues.profile("minecraft:magic");
        assertEquals(1, magie.rank());
        assertEquals(0, magie.origin(), "contact par défaut");
        assertEquals(DamageSources.BLUNT, magie.flags(), "contondant par défaut");
        assertEquals(SampleMode.CENTER, magie.sample());
        assertEquals(2, lues.size());
        assertNull(lues.profile("minecraft:fall"));
        assertEquals(0, DamageSources.empty().size());
    }

    @Test
    @DisplayName("T-1379 : une faute refuse le fichier, nommé, et laisse les autres ; un type décrit deux fois garde le premier")
    void fautes() {
        for (String[] cas : new String[][] {
            {"{\"type\":\"m:a\",\"energy_per_damage_point\":1}", "$.schema"},
            {"{\"schema\":2,\"type\":\"m:a\",\"energy_per_damage_point\":1}", "$.schema"},
            {"{\"schema\":1,\"energy_per_damage_point\":1}", "$.type"},
            {"{\"schema\":1,\"type\":\"pas un id\",\"energy_per_damage_point\":1}", "$.type"},
            {"{\"schema\":1,\"type\":\"m:a\"}", "$.energy_per_damage_point"},
            {"{\"schema\":1,\"type\":\"m:a\",\"energy_per_damage_point\":0}", "$.energy_per_damage_point"},
            {"{\"schema\":1,\"type\":\"m:a\",\"energy_per_damage_point\":2e9}", "$.energy_per_damage_point"},
            {"{\"schema\":1,\"type\":\"m:a\",\"energy_per_damage_point\":1,\"origin\":\"lune\"}", "$.origin"},
            {"{\"schema\":1,\"type\":\"m:a\",\"energy_per_damage_point\":1,\"flags\":[]}", "$.flags"},
            {"{\"schema\":1,\"type\":\"m:a\",\"energy_per_damage_point\":1,\"flags\":[\"mou\"]}", "$.flags[0]"},
            {"{\"schema\":1,\"type\":\"m:a\",\"energy_per_damage_point\":1,\"sample_mode\":\"ailleurs\"}", "$.sample_mode"},
            {"{\"schema\":1,\"type\":\"m:a\",\"energy_per_damage_point\":1,\"couleur\":1}", "$.couleur"},
            {"[1]", "$"},
            {"{", ""},
        }) {
            List<String> refus = refus(cas[0]);
            assertEquals(1, refus.size(), cas[0] + " : " + refus);
            assertTrue(refus.get(0).contains("x.json") && refus.get(0).contains(cas[1]), cas[0] + " : " + refus);
        }
        DamageSources lues = lire(
                "m:axion/damage_sources/a.json", "{\"schema\":1,\"type\":\"m:meme\",\"energy_per_damage_point\":10}",
                "m:axion/damage_sources/b.json", "{\"schema\":1,\"type\":\"m:meme\",\"energy_per_damage_point\":20}",
                "m:axion/hors_famille/c.json", "{\"schema\":1,\"type\":\"m:c\",\"energy_per_damage_point\":20}");
        assertEquals(1, lues.size());
        assertEquals(10f, lues.profile("m:meme").energyPerPoint(), "le plus petit identifiant");
        assertEquals(2, lues.refusals().size(), lues.refusals().toString());
        assertTrue(lues.refusals().stream().anyMatch(line -> line.contains("b.json") && line.contains("déjà décrit")));
        assertTrue(lues.refusals().stream().anyMatch(line -> line.contains("hors_famille")));
    }

    @Test
    @DisplayName("T-1379, T-849 : R-1121 — un type sans profil devient un impact contondant au centre, signalé une seule fois")
    void conversion() {
        DamageSources lues = lire("m:axion/damage_sources/a.json",
                "{\"schema\":1,\"type\":\"minecraft:arrow\",\"energy_per_damage_point\":300,\"origin\":\"projectile\","
                        + "\"flags\":[\"sharp\",\"continuous\"],\"sample_mode\":\"attacker_aim\"}");
        List<String> avertissements = new ArrayList<>();
        DamageSources.Conversion decrit = lues.convert("minecraft:arrow", 6f, 200.0, avertissements::add);
        assertEquals(new DamageSources.Conversion(0, 2, DamageSources.SHARP | DamageSources.CONTINUOUS, 1800f,
                SampleMode.ATTACKER_AIM, true), decrit);
        assertTrue(avertissements.isEmpty());
        DamageSources.Conversion inconnu = lues.convert("autre:feu", 4f, 200.0, avertissements::add);
        assertEquals(new DamageSources.Conversion(DamageSources.NO_SOURCE, 4, DamageSources.BLUNT, 800f,
                SampleMode.CENTER, false), inconnu);
        lues.convert("autre:feu", 9f, 200.0, avertissements::add);
        assertEquals(1, avertissements.size(), "une fois par type");
        assertTrue(avertissements.get(0).contains("autre:feu"));
        lues.convert("autre:eau", 1f, 200.0, avertissements::add);
        assertEquals(2, avertissements.size());
        for (float mauvais : new float[] {-3f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertEquals(0f, lues.convert("minecraft:arrow", mauvais, 200.0, avertissements::add).energy(),
                    "des dégâts négatifs ou non finis ne valent rien : " + mauvais);
        }
    }

    @Test
    @DisplayName("T-1379 : la portée d'une explosion se retrouve des dégâts et de la distance, et l'énergie suit 7D+1")
    void explosion() {
        // Le jeu inflige (v² + v) / 2 × 7 × D + 1 points à une exposition de 1 : on rejoue la formule du jeu.
        for (double diametre : new double[] {2.0, 8.0, 12.0, 33.0}) {
            for (double part : new double[] {0.0, 0.25, 0.6}) {
                double distance = diametre * part;
                double v = 1.0 - distance / diametre;
                double degats = (v * v + v) / 2.0 * 7.0 * diametre + 1.0;
                assertEquals(diametre, DamageSources.explosionDiameter(distance, degats), diametre * 1.0e-4,
                        "D = " + diametre + " à " + distance);
            }
        }
        assertEquals(DamageSources.explosionDiameter(3.0, 20.0), DamageSources.explosionDiameter(3.0, 20.0),
                "déterministe (C-16)");
        assertTrue(DamageSources.explosionDiameter(5.0, 1.0) > 0f, "sans dégât à expliquer, la portée reste positive");
        assertEquals(5.0f, DamageSources.explosionDiameter(5.0, 0.0), 1.0e-6f);
        assertTrue(Float.isFinite(DamageSources.explosionDiameter(1.0e6, 1.0e9)));
        assertEquals(7f * 4f * 100f + 100f, DamageSources.explosionEnergy(4.0, 100.0), 1.0e-3f);
        assertNotEquals(DamageSources.explosionEnergy(4.0, 100.0), DamageSources.explosionEnergy(5.0, 100.0));
        assertFalse(DamageSources.explosionEnergy(0.0, 100.0) <= 0f, "7·0+1 point au moins");
    }

    @Test
    @DisplayName("T-1379 : l'exposition de l'entité se retrouve dans la portée, et la même portée vaut à toute exposition")
    void explosionExposee() {
        // Rayon 3 (portée 6) à 2,06 bloc : à exposition 1, 23 points ; à exposition 0,5, 10 points seulement.
        double distance = 2.06;
        for (double exposition : new double[] {1.0, 0.5, 0.25}) {
            double v = (1.0 - distance / 6.0) * exposition;
            double degats = Math.floor((v * v + v) / 2.0 * 7.0 * 6.0 + 1.0);
            float diametre = DamageSources.explosionDiameter(distance, degats, exposition);
            assertEquals(6.0f, diametre, 0.5f, "exposition " + exposition + " : " + degats + " points");
            assertTrue(diametre <= 6.0f, "les dégâts sont arrondis à l'entier inférieur : une borne basse");
            // Sans l'exposition, les mêmes dégâts font croire à une explosion plus petite : c'était la portée de 3,8 au lieu de 6.
            if (exposition < 1.0) {
                assertTrue(DamageSources.explosionDiameter(distance, degats) < diametre);
            }
        }
        assertEquals(DamageSources.explosionDiameter(2.0, 10.0), DamageSources.explosionDiameter(2.0, 10.0, 1.0),
                "l'exposition 1 est le cas sans exposition");
        // Rien de visible : les dégâts sont le point de base, la portée est la distance.
        assertEquals(2.0f, DamageSources.explosionDiameter(2.0, 10.0, 0.0), 1.0e-6f);
        assertEquals(DamageSources.explosionDiameter(2.0, 10.0), DamageSources.explosionDiameter(2.0, 10.0, Double.NaN),
                "une mesure absente vaut 1");
        // L'énergie au centre suit les dégâts du jeu au centre : ((e² + e) / 2) × 7D + 1.
        assertEquals(7f * 4f * 100f + 100f, DamageSources.explosionEnergy(4.0, 100.0, 1.0), 1.0e-3f);
        assertEquals((0.375f * 7f * 4f + 1f) * 100f, DamageSources.explosionEnergy(4.0, 100.0, 0.5), 1.0e-3f);
        assertEquals(100f, DamageSources.explosionEnergy(4.0, 100.0, 0.0), 1.0e-3f);
    }
}
