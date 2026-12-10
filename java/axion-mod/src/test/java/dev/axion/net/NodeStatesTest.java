package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.entity.NodeCauses;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-174 D3 : l'état des nodes que les actions ont changé, et son encodage (descripteur 9). */
class NodeStatesTest {

    private static final NodeStates ETATS = new NodeStates(List.of(
            new NodeStates.State(300, false, 2.5f, new float[] {1f, 0.25f, 0.25f}),
            new NodeStates.State(4, true, Float.NaN, null, 9)));

    @Test
    @DisplayName("ADR-174 D3 : rangés par node ; un état neutre retire son node ; un node se remplace")
    void lesEtatsSeRemplacent() {
        assertEquals(List.of(4, 300), ETATS.states().stream().map(NodeStates.State::node).toList());
        NodeStates montre = ETATS.with(new NodeStates.State(4, false, Float.NaN, null, -1));
        assertNull(montre.of(4), "montré, il sort de l'état");
        assertEquals(1, montre.states().size());
        assertEquals(3.0f, ETATS.with(new NodeStates.State(300, false, 3f, null)).of(300).emissive());
        assertThrows(IllegalArgumentException.class, () -> new NodeStates(List.of(
                new NodeStates.State(1, true, Float.NaN, null), new NodeStates.State(1, false, 1f, null))), "doublon");
        assertThrows(IllegalArgumentException.class, () -> new NodeStates(List.of(
                new NodeStates.State(1, false, Float.NaN, null))), "neutre");
        assertThrows(IllegalArgumentException.class, () -> new NodeStates.State(0, false, Float.POSITIVE_INFINITY,
                null));
        assertThrows(IllegalArgumentException.class, () -> new NodeStates.State(3, true, Float.NaN, null, 3),
                "un node ne se remplace pas par lui-même");
        assertEquals(9, ETATS.of(4).swapped(), "le remplaçant se porte");
    }

    @Test
    @DisplayName("ADR-190 D5 : cacher, montrer, poser et remplacer, comme les actions d'ADR-174 D3")
    void lesChangementsSAppliquent() {
        NodeStates cache = NodeStates.NONE.hide(4, NodeCauses.ACTION);
        assertEquals(true, cache.of(4).hidden());
        assertEquals(NodeStates.NONE, cache.show(4, NodeCauses.ACTION), "montré, il sort de l'état");

        NodeStates teint = cache.material(4, 2.5f, null).material(4, Float.NaN, new float[] {1f, 0f, 0f});
        assertEquals(2.5f, teint.of(4).emissive(), "la teinte laisse l'émission");
        assertEquals(1f, teint.of(4).color()[0]);
        assertEquals(true, teint.of(4).hidden(), "poser un matériau ne montre pas le node");

        NodeStates remplace = NodeStates.NONE.swapped(4, 9, NodeCauses.ACTION);
        assertEquals(true, remplace.of(4).hidden(), "l'original se cache");
        assertEquals(9, remplace.of(4).swapped());
        assertNull(remplace.of(9), "le remplaçant se montre");

        NodeStates autre = remplace.swapped(4, 12, NodeCauses.ACTION);
        assertEquals(true, autre.of(9).hidden(), "le remplaçant d'avant retourne à l'ombre");
        assertEquals(12, autre.of(4).swapped());

        NodeStates revenu = autre.swapped(4, -1, NodeCauses.ACTION);
        assertNull(revenu.of(4), "l'original revient");
        assertEquals(true, revenu.of(12).hidden());
    }

    @Test
    @DisplayName("ADR-190 D5 : chaque geste garde ce que les autres ont posé")
    void lesGestesSeComposent() {
        NodeStates allume = NodeStates.NONE.material(4, 2f, new float[] {1f, 0f, 0f});
        NodeStates cache = allume.hide(4, NodeCauses.ACTION);
        assertEquals(2f, cache.of(4).emissive(), "cacher garde l'émission");
        assertEquals(1f, cache.of(4).color()[0], "cacher garde la teinte");
        assertEquals(true, cache.show(4, NodeCauses.ACTION).of(4) != null, "montré, il garde son matériau");

        NodeStates remplace = allume.swapped(4, 9, NodeCauses.ACTION);
        assertEquals(2f, remplace.of(4).emissive(), "remplacer garde l'émission de l'original");
        assertEquals(1f, remplace.of(4).color()[0], "et sa teinte");

        NodeStates ombre = NodeStates.NONE.hide(9, NodeCauses.SWAP).swapped(4, 9, NodeCauses.ACTION);
        assertNull(ombre.of(9), "un remplaçant caché d'avance se montre");
    }

    @Test
    @DisplayName("ADR-174 D3 : un état qui ne porte qu'un remplacement n'est pas neutre")
    void unRemplacementSeulNEstPasNeutre() {
        NodeStates.State remplace = new NodeStates.State(4, false, Float.NaN, null, 9);
        assertEquals(false, remplace.neutral());
        assertEquals(9, NodeStates.NONE.with(remplace).of(4).swapped(), "il reste dans l'état");
    }

    @Test
    @DisplayName("ADR-190 D5 : une teinte se copie et ses composantes doivent être finies")
    void laTeinteEstGardee() {
        float[] teinte = {1f, 0.5f, 0.25f};
        NodeStates.State etat = new NodeStates.State(4, false, Float.NaN, teinte);
        teinte[0] = 3f;
        assertEquals(1f, etat.color()[0], "l'appelant ne change pas l'état après coup");
        assertThrows(IllegalArgumentException.class,
                () -> new NodeStates.State(4, false, Float.NaN, new float[] {1f, Float.NaN, 0f}));
        assertThrows(IllegalArgumentException.class,
                () -> new NodeStates.State(4, false, Float.NaN, new float[] {Float.POSITIVE_INFINITY, 0f, 0f}));
    }

    @Test
    @DisplayName("ADR-190 D5 : au-delà de 256 nodes changés, le changement est refusé")
    void leDepassementEstRefuse() {
        NodeStates plein = NodeStates.NONE;
        for (int node = 0; node < NodeStates.MAX; node++) {
            plein = plein.hide(node, NodeCauses.ACTION);
        }
        NodeStates complet = plein;
        assertThrows(IllegalArgumentException.class, () -> complet.hide(NodeStates.MAX, NodeCauses.ACTION));
    }

    @Test
    @DisplayName("ADR-174 D3 : l'encodage se relit à l'identique, de la taille annoncée")
    void lEncodageSeRelit() throws MalformedPacketException {
        WireWriter writer = new WireWriter(64);
        ETATS.write(writer);
        byte[] octets = writer.toByteArray();
        assertEquals(ETATS.encodedSize(), octets.length);
        WireReader reader = new WireReader(octets);
        assertEquals(ETATS, NodeStates.read(reader, 7));
        reader.expectEnd();
        assertEquals(NodeStates.NONE, NodeStates.read(new WireReader(new WireWriter(1).varUInt(0).toByteArray()), 7));
    }

    @Test
    @DisplayName("R-1650 : trop de nodes, des drapeaux inconnus, une émission non finie ou un doublon : refusés")
    void unEtatMalFormeEstRefuse() {
        MalformedPacketException trop = assertThrows(MalformedPacketException.class, () -> NodeStates.read(
                new WireReader(new WireWriter(4).varUInt(NodeStates.MAX + 1).toByteArray()), 7));
        assertTrue(trop.getMessage().contains("au-delà de " + NodeStates.MAX),
                "refusé au compte, avant de rien lire : " + trop.getMessage());
        assertThrows(MalformedPacketException.class, () -> NodeStates.read(
                new WireReader(new WireWriter(4).varUInt(1).varUInt(2).u8(16 | 1).toByteArray()), 7),
                "drapeau inconnu, sur un état caché qui serait valide sans lui");
        // Caché et une émission NaN : l'état serait valide (NaN dit « sans émission ») si le drapeau ne mentait pas.
        assertThrows(MalformedPacketException.class, () -> NodeStates.read(
                new WireReader(new WireWriter(8).varUInt(1).varUInt(2).u8(3).f32(Float.NaN).toByteArray()), 7),
                "émission annoncée mais NaN");
        assertThrows(MalformedPacketException.class, () -> NodeStates.read(new WireReader(new WireWriter(8)
                .varUInt(2).varUInt(2).u8(1).varUInt(2).u8(1).toByteArray()), 7));
    }
}
