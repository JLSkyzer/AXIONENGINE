package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Le gel par cause (ADR-183, question K) : une assembly est figée tant qu'une cause tient, et chaque cause se retire
 * seule.
 */
class FreezeCausesTest {

    @Test
    @DisplayName("K : figée tant qu'une cause tient ; en retirer une n'en défige pas une autre")
    void figeeTantQuUneCauseTient() {
        FreezeCauses causes = new FreezeCauses();
        assertFalse(causes.frozen(), "sans cause, libre");
        assertTrue(causes.add(FreezeCauses.ADMIN));
        assertTrue(causes.add("garage:ascenseur"));
        assertFalse(causes.add(FreezeCauses.ADMIN), "une cause déjà tenue ne se double pas");
        assertEquals(List.of(FreezeCauses.ADMIN, "garage:ascenseur"), causes.list(), "dans l'ordre de la pose");
        assertTrue(causes.remove("garage:ascenseur"));
        assertTrue(causes.frozen(), "le gel de l'administrateur tient encore");
        assertFalse(causes.remove("garage:ascenseur"), "une cause qu'on ne tient pas ne se retire pas");
        assertTrue(causes.remove(FreezeCauses.ADMIN));
        assertFalse(causes.frozen());
    }

    @Test
    @DisplayName("K : une cause mal formée est refusée, comme celle d'un modificateur")
    void uneCauseMalFormeeEstRefusee() {
        FreezeCauses causes = new FreezeCauses();
        for (String mauvaise : new String[] {null, "", "admin", "Axion:Admin", "axion:", ":admin", "a b:c",
            "axion:" + "x".repeat(FreezeCauses.MAX_LENGTH)}) {
            assertThrows(IllegalArgumentException.class, () -> causes.add(mauvaise), String.valueOf(mauvaise));
        }
        assertFalse(causes.frozen());
        assertFalse(causes.remove("n'importe quoi"), "retirer ce qu'on ne tient pas ne lève pas");
    }

    @Test
    @DisplayName("K : au plus seize causes à la fois")
    void auPlusSeizeCauses() {
        FreezeCauses causes = new FreezeCauses();
        for (int i = 0; i < FreezeCauses.MAX_CAUSES; i++) {
            assertTrue(causes.add("mod:cause" + i));
        }
        assertThrows(IllegalStateException.class, () -> causes.add("mod:de_trop"));
        assertEquals(FreezeCauses.MAX_CAUSES, causes.list().size());
    }

    @Test
    @DisplayName("K : une sauvegarde d'avant (un booléen) se relit comme le gel de l'administrateur")
    void uneSauvegardeDAvantSeRelitCommeLAdmin() {
        assertEquals(List.of(FreezeCauses.ADMIN), FreezeCauses.restore(true, List.of()).list());
        assertFalse(FreezeCauses.restore(false, List.of()).frozen());
    }

    @Test
    @DisplayName("K : la liste sauvegardée fait foi ; l'illisible est ignoré, le surplus aussi (un NBT ne fait pas foi)")
    void laListeSauvegardeeFaitFoi() {
        List<String> gardees = new ArrayList<>(List.of("garage:ascenseur", "MAUVAISE", "garage:ascenseur", "axion:api"));
        FreezeCauses relues = FreezeCauses.restore(true, gardees);
        assertEquals(List.of("garage:ascenseur", "axion:api"), relues.list(), "ni la mal formée, ni le doublon");
        List<String> beaucoup = new ArrayList<>();
        for (int i = 0; i < 3 * FreezeCauses.MAX_CAUSES; i++) {
            beaucoup.add("mod:cause" + i);
        }
        assertEquals(FreezeCauses.MAX_CAUSES, FreezeCauses.restore(true, beaucoup).list().size());
        assertEquals(List.of(FreezeCauses.ADMIN), FreezeCauses.restore(true, List.of("MAUVAISE")).list(),
                "un gel dont aucune cause ne se relit reste figé, par l'administrateur");
    }
}
