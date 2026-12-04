package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.asset.Anatomy;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-191 D5 : la pièce d'un node, celle dont la racine est la plus proche au-dessus de lui. */
class PartNodesTest {

    private static final List<String> NODES = List.of("racine", "chassis", "capot", "vis", "roue");

    /** racine ─ chassis ─ capot ─ vis, et racine ─ roue. */
    private static final Anatomy ANATOMY =
            Anatomy.of(new int[] {-1, 0, 1, 2, 0}, new int[5], new float[5 * 7], new int[][] {{}});

    private static final JsonObject ROOT = JsonParser.parseString("""
            {"parts": [{"name": "caisse", "root_node": "chassis"},
                       {"name": "capot_avant", "root_node": "capot"},
                       {"name": "sans_racine"}]}""").getAsJsonObject();

    @Test
    @DisplayName("Un node appartient à la pièce de son ancêtre le plus proche, lui compris")
    void laPieceLaPlusProche() {
        assertEquals(Optional.of("capot_avant"), PartNodes.partOf(ROOT, ANATOMY, NODES, 3));
        assertEquals(Optional.of("capot_avant"), PartNodes.partOf(ROOT, ANATOMY, NODES, 2));
        assertEquals(Optional.of("caisse"), PartNodes.partOf(ROOT, ANATOMY, NODES, 1));
    }

    @Test
    @DisplayName("Hors de toute pièce, sans node ou sans pièces : aucune")
    void aucunePiece() {
        assertEquals(Optional.empty(), PartNodes.partOf(ROOT, ANATOMY, NODES, 4));
        assertEquals(Optional.empty(), PartNodes.partOf(ROOT, ANATOMY, NODES, 0));
        assertEquals(Optional.empty(), PartNodes.partOf(ROOT, ANATOMY, NODES, -1));
        assertEquals(Optional.empty(), PartNodes.partOf(new JsonObject(), ANATOMY, NODES, 3));
        assertEquals(Optional.empty(), PartNodes.partOf(ROOT, ANATOMY, List.of(), 3));
    }
}
