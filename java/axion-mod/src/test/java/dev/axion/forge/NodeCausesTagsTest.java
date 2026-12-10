package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** La forme gardée des causes d'un node (CAP-39, précision d'ADR-190 du 2026-12-10) : {@code axion:nodes.<nom>.causes}. */
class NodeCausesTagsTest {

    private static AssemblyTags.SavedNode cache(List<String> causes) {
        return new AssemblyTags.SavedNode(true, Float.NaN, null, null, causes);
    }

    @Test
    @DisplayName("CAP-39 : les causes font l'aller-retour, dans leur ordre ; un node montré n'en écrit aucune")
    void allerRetour() {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putNodes(stored, Map.of(
                        "porte", cache(List.of("ascenseur:porte", "axion:action")),
                        "capot", new AssemblyTags.SavedNode(false, 2f, null, null, List.of())),
                Set.of("porte", "capot"));

        CompoundTag porte = stored.getCompound("axion:nodes").getCompound("porte");
        assertEquals("[\"ascenseur:porte\",\"axion:action\"]", porte.get("causes").toString());
        assertEquals(true, porte.getBoolean("hidden"), "le booléen d'avant reste écrit");
        assertFalse(stored.getCompound("axion:nodes").getCompound("capot").contains("causes"));

        Map<String, AssemblyTags.SavedNode> relus = AssemblyTags.nodes(stored);
        assertEquals(List.of("ascenseur:porte", "axion:action"), relus.get("porte").causes());
        assertEquals(List.of(), relus.get("capot").causes());
        assertEquals(2f, relus.get("capot").emissive());
    }

    @Test
    @DisplayName("CAP-39 : une sauvegarde d'avant se relit sans cause ; une liste abîmée ou sans fin ne fait pas foi")
    void lectureSansConfiance() {
        CompoundTag stored = new CompoundTag();
        CompoundTag nodes = new CompoundTag();
        CompoundTag ancien = new CompoundTag();
        ancien.putBoolean("hidden", true);
        nodes.put("ancien", ancien);
        CompoundTag texte = ancien.copy();
        texte.putString("causes", "ascenseur:porte");
        nodes.put("texte", texte);
        CompoundTag longue = ancien.copy();
        ListTag causes = new ListTag();
        for (int i = 0; i < 1000; i++) {
            causes.add(StringTag.valueOf("mod:" + i));
        }
        longue.put("causes", causes);
        nodes.put("longue", longue);
        stored.put("axion:nodes", nodes);

        Map<String, AssemblyTags.SavedNode> relus = AssemblyTags.nodes(stored);
        assertEquals(List.of(), relus.get("ancien").causes());
        assertEquals(true, relus.get("ancien").hidden());
        assertNull(relus.get("ancien").swap());
        assertEquals(List.of(), relus.get("texte").causes(), "un texte n'est pas une liste");
        assertEquals(64, relus.get("longue").causes().size(), "au plus quatre fois la limite est lue");
    }
}
