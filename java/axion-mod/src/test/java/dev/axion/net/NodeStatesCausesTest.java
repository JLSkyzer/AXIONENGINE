package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.axion.entity.NodeCauses;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Le retrait d'un node par cause (CAP-39, précision d'ADR-190 du 2026-12-10) : un node est caché tant qu'une cause
 * tient, chacune se retire seule ; un remplacement cache par {@code axion:swap}.
 */
class NodeStatesCausesTest {

    private static final String PORTE = "ascenseur:porte";
    private static final String DEGATS = "degats:api";

    private static List<String> causes(NodeStates states, int node) {
        return states.causes(node);
    }

    private static boolean cache(NodeStates states, int node) {
        NodeStates.State state = states.of(node);
        return state != null && state.hidden();
    }

    @Test
    @DisplayName("CAP-39 : caché tant qu'une cause tient, chacune se retire seule, dans l'ordre de leur pose")
    void uneCauseTient() {
        NodeStates deux = NodeStates.NONE.hide(4, PORTE).hide(4, DEGATS);
        assertEquals(List.of(PORTE, DEGATS), causes(deux, 4));
        assertEquals(deux, deux.hide(4, PORTE), "une cause déjà tenue ne change rien");

        NodeStates une = deux.show(4, PORTE);
        assertEquals(true, cache(une, 4), "l'autre cause le tient");
        assertEquals(List.of(DEGATS), causes(une, 4));
        assertEquals(une, une.release(4, PORTE), "retirer une cause absente ne change rien");

        NodeStates montre = une.show(4, DEGATS);
        assertEquals(NodeStates.NONE, montre, "sans cause ni autre état, il sort de l'état");
        assertEquals(NodeStates.NONE, NodeStates.NONE.show(4, PORTE));
        assertEquals(List.of(), causes(montre, 4));
    }

    @Test
    @DisplayName("CAP-39 : deux états qui ne diffèrent que par leurs causes diffèrent : le second geste se garde")
    void lesCausesComptentDansLEgalite() {
        assertNotEquals(NodeStates.NONE.hide(4, PORTE), NodeStates.NONE.hide(4, DEGATS));
        assertNotEquals(NodeStates.NONE.hide(4, PORTE), NodeStates.NONE.hide(4, PORTE).hide(4, DEGATS));
    }

    @Test
    @DisplayName("CAP-39 : un état ne se construit pas avec une cause mal formée")
    void causeMalFormeeALaConstruction() {
        assertThrows(IllegalArgumentException.class,
                () -> new NodeStates.State(1, true, Float.NaN, null, -1, List.of("Porte")));
    }

    @Test
    @DisplayName("CAP-39 : une cause mal formée est refusée, seize à la fois au plus")
    void formeEtPlafond() {
        for (String mauvaise : new String[] {null, "", "porte", "Mod:porte", "mod:Porte", "mod:a b", "a/b:c",
                "mod:" + "x".repeat(253)}) {
            assertThrows(IllegalArgumentException.class, () -> NodeStates.NONE.hide(1, mauvaise), "" + mauvaise);
        }
        assertEquals(true, cache(NodeStates.NONE.hide(1, "mod:" + "x".repeat(252)), 1), "256 caractères");

        NodeStates plein = NodeStates.NONE;
        for (int i = 0; i < NodeCauses.MAX; i++) {
            plein = plein.hide(1, "mod:" + i);
        }
        NodeStates seize = plein;
        assertEquals(16, causes(seize, 1).size());
        assertThrows(IllegalArgumentException.class, () -> seize.hide(1, "mod:dix-sept"));
        assertEquals(seize, seize.hide(1, "mod:3"), "une cause déjà tenue passe, même au plafond");
    }

    @Test
    @DisplayName("CAP-39 : le matériau et la cause d'un node ne s'effacent pas l'un l'autre")
    void materielEtCause() {
        NodeStates teint = NodeStates.NONE.hide(4, PORTE).material(4, 2f, new float[] {1f, 0f, 0f});
        assertEquals(List.of(PORTE), causes(teint, 4));
        NodeStates montre = teint.show(4, PORTE);
        assertEquals(false, cache(montre, 4));
        assertEquals(2f, montre.of(4).emissive(), "montré, il garde son matériau");
    }

    @Test
    @DisplayName("CAP-39, ADR-174 D3 : un remplacement cache par axion:swap, et ne lève pas la cause d'un autre")
    void remplacement() {
        NodeStates remplace = NodeStates.NONE.hide(9, NodeCauses.SWAP).swapped(4, 9, NodeCauses.ACTION);
        assertEquals(List.of(NodeCauses.SWAP), causes(remplace, 4), "l'original se cache");
        assertNull(remplace.of(9), "le remplaçant se montre");

        NodeStates revenu = remplace.swapped(4, -1, NodeCauses.ACTION);
        assertNull(revenu.of(4), "l'original revient");
        assertEquals(List.of(NodeCauses.SWAP), causes(revenu, 9), "le remplaçant retourne à l'ombre");

        NodeStates tenu = NodeStates.NONE.hide(4, PORTE).swapped(4, 9, NodeCauses.ACTION)
                .swapped(4, -1, NodeCauses.ACTION);
        assertEquals(List.of(PORTE), causes(tenu, 4), "la cause d'un mod survit à l'aller-retour");
        assertEquals(true, cache(tenu, 4));

        NodeStates masque = NodeStates.NONE.hide(9, DEGATS).swapped(4, 9, NodeCauses.ACTION);
        assertEquals(List.of(DEGATS), causes(masque, 9), "le remplaçant qu'un mod cache le reste");
    }

    @Test
    @DisplayName("CAP-39 : le remplacement montre son remplaçant comme le ferait show par le même auteur")
    void remplacementMontreCommeShow() {
        // Le node que l'auteur avait caché lui-même, puis celui qu'un remplacement tenait à l'ombre.
        NodeStates remplace = NodeStates.NONE.hide(9, NodeCauses.SWAP).hide(9, NodeCauses.ACTION)
                .swapped(4, 9, NodeCauses.ACTION);
        assertNull(remplace.of(9), "sa propre cause et celle du remplacement tombent");

        NodeStates ancien = NodeStates.NONE.swapped(4, 9, NodeCauses.ACTION).swapped(4, 12, NodeCauses.ACTION);
        assertEquals(List.of(NodeCauses.SWAP), causes(ancien, 9), "le remplaçant d'avant retourne à l'ombre");
        assertNull(ancien.of(12));
        assertEquals(12, ancien.of(4).swapped());
    }

    @Test
    @DisplayName("CAP-39 : lever sa propre cause ne touche pas au remplacement ; montrer ce qu'on n'a pas caché si")
    void propreCauseAvantLeRemplacement() {
        NodeStates remplace = NodeStates.NONE.swapped(4, 9, NodeCauses.ACTION).hide(4, DEGATS);
        NodeStates leve = remplace.show(4, DEGATS);
        assertEquals(List.of(NodeCauses.SWAP), causes(leve, 4), "l'original reste remplacé");

        NodeStates montre = leve.show(4, NodeCauses.ACTION);
        assertEquals(false, cache(montre, 4), "montrer un node que seul un remplacement cachait le montre");
        assertEquals(9, montre.of(4).swapped(), "le remplacement tient");
    }

    @Test
    @DisplayName("CAP-39 : retirer une cause nommée ne retire qu'elle")
    void retraitExact() {
        NodeStates remplace = NodeStates.NONE.swapped(4, 9, NodeCauses.ACTION).hide(4, DEGATS);
        assertEquals(remplace, remplace.release(4, PORTE), "une cause que le node ne tient pas ne lève rien");
        assertEquals(List.of(NodeCauses.SWAP), causes(remplace.release(4, DEGATS), 4));
        assertEquals(List.of(DEGATS), causes(remplace.release(4, NodeCauses.SWAP), 4));
        assertEquals(NodeStates.NONE, NodeStates.NONE.release(4, DEGATS));
        assertThrows(IllegalArgumentException.class, () -> remplace.release(4, "faute"));
        assertThrows(IllegalArgumentException.class, () -> remplace.show(4, "faute"));
    }

    @Test
    @DisplayName("CAP-39 : une cause cache son node, et le réseau n'en porte aucune")
    void causesGardeesAuServeur() throws MalformedPacketException {
        assertThrows(IllegalArgumentException.class,
                () -> new NodeStates.State(4, false, 1f, null, -1, List.of(PORTE)), "montré avec une cause");
        assertThrows(IllegalArgumentException.class,
                () -> new NodeStates.State(4, true, 1f, null, -1, List.of(PORTE, PORTE)), "cause en double");

        NodeStates serveur = NodeStates.NONE.hide(4, PORTE);
        WireWriter writer = new WireWriter();
        serveur.write(writer);
        byte[] octets = writer.toByteArray();
        assertEquals(serveur.encodedSize(), octets.length);
        NodeStates client = NodeStates.read(new WireReader(octets), 7);
        assertEquals(true, cache(client, 4));
        assertEquals(List.of(), causes(client, 4), "le client reçoit « caché », pas pourquoi : protocole inchangé");
    }
}
