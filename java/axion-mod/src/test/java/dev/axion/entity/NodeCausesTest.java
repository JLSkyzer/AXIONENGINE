package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** La relecture des causes d'un node (CAP-39, précision d'ADR-190 du 2026-12-10) : un NBT ne fait pas foi. */
class NodeCausesTest {

    private static final String PORTE = "ascenseur:porte";

    @Test
    @DisplayName("CAP-39 : une sauvegarde d'avant les causes se relit cachée par axion:action, ou axion:swap")
    void sauvegardeDAvant() {
        assertEquals(List.of(NodeCauses.ACTION), NodeCauses.restore(true, List.of(), false, false));
        assertEquals(List.of(NodeCauses.SWAP), NodeCauses.restore(true, List.of(), true, false),
                "un original remplacé, ou un remplaçant à l'ombre : c'est le remplacement qui le cache");
        assertEquals(List.of(), NodeCauses.restore(false, List.of(), false, false));
        assertEquals(List.of(), NodeCauses.restore(false, List.of(), true, false), "montré, il le reste");
    }

    @Test
    @DisplayName("CAP-39 : les causes gardées se relisent dans leur ordre ; l'illisible, le double et le surplus tombent")
    void listeRelue() {
        assertEquals(List.of(PORTE, "mod_absent:x"),
                NodeCauses.restore(true, List.of(PORTE, "mod_absent:x"), false, false));
        assertEquals(List.of(PORTE), NodeCauses.restore(true,
                Arrays.asList(null, "", "sans-espace", "Mod:x", PORTE, PORTE), false, false));
        assertEquals(List.of(NodeCauses.ACTION), NodeCauses.restore(true, List.of("abimee"), false, false),
                "rien de lisible : caché quand même");
        assertEquals(List.of(PORTE), NodeCauses.restore(false, List.of(PORTE), false, false),
                "une cause gardée cache, quoi que dise le booléen");

        List<String> trop = new ArrayList<>();
        for (int i = 0; i < NodeCauses.MAX + 3; i++) {
            trop.add("mod:" + i);
        }
        assertEquals(trop.subList(0, NodeCauses.MAX), NodeCauses.restore(true, trop, false, false));
    }

    @Test
    @DisplayName("ADR-190, Évolution : le remplaçant disparu emporte axion:swap, pas les causes d'un mod")
    void remplacantDisparu() {
        assertEquals(List.of(), NodeCauses.restore(true, List.of(), true, true), "ancienne sauvegarde : montré");
        assertEquals(List.of(), NodeCauses.restore(true, List.of(NodeCauses.SWAP), true, true));
        assertEquals(List.of(PORTE), NodeCauses.restore(true, List.of(NodeCauses.SWAP, PORTE), true, true));
    }

    @Test
    @DisplayName("CAP-39 : une cause est un espace:chemin en minuscules, de 256 caractères au plus")
    void forme() {
        assertEquals(PORTE, NodeCauses.check(PORTE));
        for (String mauvaise : new String[] {null, "", "porte", "Mod:porte", "mod:", ":porte",
                "mod:" + "x".repeat(253)}) {
            IllegalArgumentException refus = assertThrows(IllegalArgumentException.class,
                    () -> NodeCauses.check(mauvaise), "" + mauvaise);
            assertEquals(true, refus.getMessage().startsWith("cause de masquage mal formée"), refus.getMessage());
        }
    }
}
