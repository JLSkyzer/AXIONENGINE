package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.physics.QueryBudget;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-193, axes Diagnostic et Propriété : {@code /axion raycast} dit ce que touche un rayon, et qui consomme le budget. */
class RayReportTest {

    private static final UUID ID = new UUID(1L, 2L);

    private static final RayReport.Hit TOUCHE = new RayReport.Hit("mymod:car", ID, 3.2, new Vec3(1, 2.5, -3),
            new Vec3(0, 1, 0), Optional.of("porte_d"), Optional.of("porte"));

    @Test
    @DisplayName("Un rayon qui touche dit l'assembly, la distance, le point, la normale, le node et la pièce")
    void unImpact() {
        assertEquals(List.of(
                        "AXION ENGINE — rayon de 0.00 0.00 0.00 à 0.00 0.00 12.00 : 12.00 blocs",
                        "  touche mymod:car " + ID + " à 3.20 blocs, en 1.00 2.50 -3.00, normale 0.00 1.00 0.00",
                        "  node porte_d, pièce porte",
                        "  budget des rayons du serveur, ce tick : 0.250 ms sur 1.000 ms",
                        "  rayons des mods depuis le lancement, serveur : aucun"),
                RayReport.lines(Vec3.ZERO, new Vec3(0, 0, 12), Optional.of(TOUCHE), 250_000, 1_000_000, Map.of(),
                        Map.of()));
    }

    @Test
    @DisplayName("Sans impact, budget épuisé ou sans limite, et chaque mod avec ses rayons, ses approchés, ses dépassements")
    void leBudgetParMod() {
        List<String> lignes = RayReport.lines(Vec3.ZERO, new Vec3(0, 0, 1), Optional.empty(), 2_000_000, 1_000_000,
                Map.of("radar", new QueryBudget.Usage(120, 3_200_000, 4, 1), "", new QueryBudget.Usage(1, 500, 0, 0)),
                Map.of("phare", new QueryBudget.Usage(2, 20_000, 0, 0)));
        assertEquals("  aucune assembly sur ce segment", lignes.get(1));
        assertEquals("  budget des rayons du serveur, ce tick : 2.000 ms sur 1.000 ms, épuisé : un rayon d'un mod ne"
                + " testerait que les boîtes", lignes.get(2));
        assertEquals(List.of(
                        "  rayons des mods depuis le lancement, serveur :",
                        "    (aucun mod) : 1 rayon(s), 0.001 ms",
                        "    radar : 120 rayon(s), 3.200 ms, 4 approché(s), 1 dépassement(s)",
                        "  rayons des mods depuis le lancement, client :",
                        "    phare : 2 rayon(s), 0.020 ms"),
                lignes.subList(3, lignes.size()));

        assertTrue(RayReport.lines(Vec3.ZERO, new Vec3(0, 0, 1), Optional.empty(), 5, 0, Map.of(), Map.of())
                .contains("  budget des rayons du serveur, ce tick : 0.000 ms, sans limite"));
    }

    @Test
    @DisplayName("Au-delà de 20 mods, le reste se compte")
    void lesModsSeBornent() {
        Map<String, QueryBudget.Usage> mods = new java.util.HashMap<>();
        for (int i = 0; i < 25; i++) {
            mods.put(String.format("mod%02d", i), new QueryBudget.Usage(1, 1, 0, 0));
        }
        List<String> lignes = RayReport.lines(Vec3.ZERO, new Vec3(0, 0, 1), Optional.empty(), 0, 1, mods, Map.of());
        assertEquals("    … et 5 autre(s)", lignes.get(lignes.size() - 1));
        assertEquals(4 + RayReport.MAX_LINES + 1, lignes.size(), "20 mods montrés au plus");
        assertEquals("    mod00 : 1 rayon(s), 0.000 ms", lignes.get(4));
    }
}
