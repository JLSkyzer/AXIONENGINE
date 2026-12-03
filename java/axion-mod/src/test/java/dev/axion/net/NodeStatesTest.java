package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
        NodeStates cache = NodeStates.NONE.hidden(4, true);
        assertEquals(true, cache.of(4).hidden());
        assertEquals(NodeStates.NONE, cache.hidden(4, false), "montré, il sort de l'état");

        NodeStates teint = cache.material(4, 2.5f, null).material(4, Float.NaN, new float[] {1f, 0f, 0f});
        assertEquals(2.5f, teint.of(4).emissive(), "la teinte laisse l'émission");
        assertEquals(1f, teint.of(4).color()[0]);
        assertEquals(true, teint.of(4).hidden(), "poser un matériau ne montre pas le node");

        NodeStates remplace = NodeStates.NONE.swapped(4, 9);
        assertEquals(true, remplace.of(4).hidden(), "l'original se cache");
        assertEquals(9, remplace.of(4).swapped());
        assertNull(remplace.of(9), "le remplaçant se montre");

        NodeStates autre = remplace.swapped(4, 12);
        assertEquals(true, autre.of(9).hidden(), "le remplaçant d'avant retourne à l'ombre");
        assertEquals(12, autre.of(4).swapped());

        NodeStates revenu = autre.swapped(4, -1);
        assertNull(revenu.of(4), "l'original revient");
        assertEquals(true, revenu.of(12).hidden());
    }

    @Test
    @DisplayName("ADR-190 D5 : au-delà de 256 nodes changés, le changement est refusé")
    void leDepassementEstRefuse() {
        NodeStates plein = NodeStates.NONE;
        for (int node = 0; node < NodeStates.MAX; node++) {
            plein = plein.hidden(node, true);
        }
        NodeStates complet = plein;
        assertThrows(IllegalArgumentException.class, () -> complet.hidden(NodeStates.MAX, true));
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
        assertThrows(MalformedPacketException.class, () -> NodeStates.read(
                new WireReader(new WireWriter(4).varUInt(NodeStates.MAX + 1).toByteArray()), 7));
        assertThrows(MalformedPacketException.class, () -> NodeStates.read(
                new WireReader(new WireWriter(4).varUInt(1).varUInt(2).u8(8).toByteArray()), 7));
        assertThrows(MalformedPacketException.class, () -> NodeStates.read(
                new WireReader(new WireWriter(8).varUInt(1).varUInt(2).u8(2).f32(Float.NaN).toByteArray()), 7));
        assertThrows(MalformedPacketException.class, () -> NodeStates.read(new WireReader(new WireWriter(8)
                .varUInt(2).varUInt(2).u8(1).varUInt(2).u8(1).toByteArray()), 7));
    }
}
