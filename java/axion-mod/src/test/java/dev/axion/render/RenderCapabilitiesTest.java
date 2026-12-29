package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.diag.Texts;
import dev.axion.render.RenderCapabilities.Availability;
import dev.axion.render.RenderCapabilities.Capability;
import dev.axion.render.RenderCapabilities.Entry;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** R-1493 — matrice de capacités du §19.2bis, ramenée à ce qui est livré. */
class RenderCapabilitiesTest {

    private static final BackendSelection.Selection VANILLA = BackendSelection.select("auto", false, false);

    private static final BackendSelection.Selection NATIVE = BackendSelection.select("native", true, false);

    @Test
    @DisplayName("R-1493 : chaque backend déclare toute la matrice du §19.2bis, dans son ordre")
    void matriceComplete() {
        for (BackendSelection.Selection selection : List.of(VANILLA, NATIVE)) {
            List<Capability> declarees = RenderCapabilities.of(selection).entries().stream()
                    .map(Entry::capability)
                    .toList();
            assertEquals(List.of(Capability.values()), declarees, selection.kind().name());
        }
    }

    @Test
    @DisplayName("R-1493 : en vanilla, ce que le backend ne fait pas par conception est indisponible, avec son repli")
    void vanillaIndisponiblesParConception() {
        RenderCapabilities vanilla = RenderCapabilities.of(VANILLA);
        for (Capability capacite : List.of(
                Capability.ADVANCED_MATERIALS, Capability.MATERIAL_MAPS, Capability.SSR, Capability.INSTANCING)) {
            assertEquals(Availability.UNAVAILABLE, vanilla.availability(capacite), capacite.name());
        }
        Entry instancing = vanilla.entries().get(Capability.INSTANCING.ordinal());
        assertTrue(instancing.detail().contains("draw calls individuels"), instancing.detail());
        // ADR-122 §7 : les cartes sans effet en vanilla y sont déclarées, avec ce qui reste.
        Entry cartes = vanilla.entries().get(Capability.MATERIAL_MAPS.ordinal());
        assertTrue(cartes.detail().contains("R-1513") && cartes.detail().contains("albedo et émissive"),
                cartes.detail());
    }

    @Test
    @DisplayName("T-1433 : rien n'est déclaré disponible avant d'être livré, et ce qui manque nomme son composant")
    void rienDeDisponibleAvantLivraison() {
        RenderCapabilities vanilla = RenderCapabilities.of(VANILLA);
        Set<Capability> disponibles = Set.copyOf(vanilla.entries().stream()
                .filter(entry -> entry.availability() == Availability.AVAILABLE)
                .map(Entry::capability)
                .toList());
        // C-68 livre la déformation : le skinning et la déformation du backend vanilla sont disponibles ensemble.
        assertEquals(Set.of(Capability.LIGHTING, Capability.SKINNING_DEFORMATION), disponibles);
        for (Entry entry : vanilla.entries()) {
            if (entry.availability() == Availability.NOT_DELIVERED) {
                assertTrue(entry.detail().matches(".*\\bC-\\d+.*"), entry.detail());
            }
        }
    }

    @Test
    @DisplayName("T-1433 : le natif déclare l'éclairage du §19.5 et l'instancing de C-65, et ce qui manque nomme son composant")
    void natifLivre() {
        RenderCapabilities natif = RenderCapabilities.of(NATIVE);
        assertEquals(Availability.AVAILABLE, natif.availability(Capability.LIGHTING));
        Entry eclairage = natif.entries().get(Capability.LIGHTING.ordinal());
        assertTrue(eclairage.detail().contains("section 19.5") && eclairage.detail().contains("C-81"), eclairage.detail());
        // ADR-154 : séries instanciées au seuil, et multi-draw indirect sous sa condition.
        assertEquals(Availability.AVAILABLE, natif.availability(Capability.INSTANCING));
        Entry instancing = natif.entries().get(Capability.INSTANCING.ordinal());
        assertTrue(instancing.detail().contains("render.instancing_threshold")
                && instancing.detail().contains("GL 4.3") && instancing.detail().contains("render.indirect"),
                instancing.detail());
        // C-68 : la déformation sur GPU, après le skinning, par sa variante de shader, aux pages sales seules (R-1240).
        assertEquals(Availability.AVAILABLE, natif.availability(Capability.SKINNING_DEFORMATION));
        Entry deformation = natif.entries().get(Capability.SKINNING_DEFORMATION.ordinal());
        assertTrue(deformation.detail().contains("render.max_deform_pages_per_frame")
                && deformation.detail().contains("R-792"), deformation.detail());
        for (Entry entry : natif.entries()) {
            if (entry.capability() != Capability.LIGHTING && entry.capability() != Capability.INSTANCING
                    && entry.capability() != Capability.SKINNING_DEFORMATION) {
                assertEquals(Availability.NOT_DELIVERED, entry.availability(), entry.capability().name());
                assertTrue(entry.detail().matches(".*\\bC-\\d+.*"), entry.detail());
            }
        }
    }

    @Test
    @DisplayName("R-1493 : la description dit le backend et sa raison, puis groupe les capacités par état")
    void description() {
        List<String> lignes = RenderCapabilities.of(VANILLA).describe();

        assertEquals("backend VANILLA (" + VANILLA.reason() + ")", lignes.get(0));
        assertEquals(4, lignes.size(), String.join("\n", lignes));
        assertTrue(lignes.get(1).startsWith("disponibles : éclairage"), lignes.get(1));
        assertTrue(lignes.get(2).startsWith("indisponibles dans ce backend : "), lignes.get(2));
        assertTrue(lignes.get(2).contains("SSR"), lignes.get(2));
        assertTrue(lignes.get(3).startsWith("pas encore livrées : ombres AXION"), lignes.get(3));

        // Un état sans capacité n'a pas de ligne : rien d'indisponible par conception en natif.
        List<String> natif = RenderCapabilities.of(NATIVE).describe();
        assertEquals(3, natif.size(), String.join("\n", natif));
        assertTrue(natif.get(1).startsWith("disponibles : éclairage"), natif.get(1));
        assertTrue(natif.get(2).startsWith("pas encore livrées : ombres AXION"), natif.get(2));
    }

    @Test
    @DisplayName("Aucun signe §, que Minecraft lirait comme un code de couleur, dans l'overlay comme dans le statut")
    void sansCodeDeCouleur() {
        for (BackendSelection.Selection selection : List.of(VANILLA, NATIVE)) {
            for (String ligne : RenderCapabilities.of(selection).describe()) {
                assertEquals(-1, ligne.indexOf('§'), ligne);
            }
        }
    }

    @Test
    @DisplayName("R-1776 : le résumé nomme les capacités par état, sans leur détail")
    void resume() {
        assertEquals(List.of(
                "disponibles : éclairage, skinning et déformation",
                "indisponibles dans ce backend : parallax, clearcoat, sheen, anisotropie, cartes normal, ORM,"
                        + " hauteur et dommage, SSR, instancing et multi-draw indirect",
                "pas encore livrées : ombres AXION, décalques, occlusion culling logiciel"),
                RenderCapabilities.of(VANILLA).summary(Texts.FRENCH));
    }
}
