package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-236 D11 (T-1379) : la famille des sources de dégâts entre dans l'empreinte, l'acquittement et le protocole. */
class DamageRegistryTest {

    private static byte[] json(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static RegistryContent avec(String contenu) {
        return RegistryContent.builder()
                .add(RegistryContent.Family.DAMAGE_SOURCES, "m:axion/damage_sources/fleche.json", json(contenu))
                .build();
    }

    @Test
    @DisplayName("T-1379 : l'empreinte des sources dit les textes et rien d'autre ; les autres familles n'y entrent pas")
    void empreinte() {
        RegistryContent reference = avec("{\"schema\":1}");
        assertEquals(reference.damageSourcesHash(), avec("{\"schema\":1}").damageSourcesHash());
        assertNotEquals(reference.damageSourcesHash(), avec("{\"schema\":2}").damageSourcesHash(), "un seul octet");
        assertNotEquals(reference.damageSourcesHash(), RegistryContent.builder().build().damageSourcesHash());
        assertEquals(RegistryContent.EMPTY_DIGEST, RegistryContent.builder().build().damageSourcesHash());
        assertEquals(RegistryContent.EMPTY_DIGEST, reference.definitionsHash(), "les definitions n'en changent pas");
        assertEquals(RegistryContent.EMPTY_DIGEST, reference.materialsHash());
    }

    @Test
    @DisplayName("T-1379 : le registre envoyé se relit avec sa famille ; une empreinte qui ment est refusée")
    void messageDuRegistre() throws MalformedPacketException {
        NetCompression identite = new NetCompression() {
            @Override
            public byte[] compress(byte[] payload) {
                return payload.clone();
            }

            @Override
            public byte[] decompress(byte[] frame, int maxBytes) throws MalformedPacketException {
                return frame.clone();
            }
        };
        RegistryContent envoye = avec("{\"schema\":1,\"type\":\"minecraft:arrow\"}");
        RegistryContent recu = RegistryMessage.decode(RegistryMessage.encode(envoye, identite), identite);
        assertEquals(envoye.damageSourcesHash(), recu.damageSourcesHash());
        assertArrayEquals(envoye.files(RegistryContent.Family.DAMAGE_SOURCES).get("m:axion/damage_sources/fleche.json"),
                recu.files(RegistryContent.Family.DAMAGE_SOURCES).get("m:axion/damage_sources/fleche.json"));
        byte[] message = RegistryMessage.encode(envoye, identite);
        // La troisième empreinte est la dernière de l'en-tête : un octet changé, le client refuse tout le registre.
        for (int at = 0; at < message.length; at++) {
            byte[] abime = message.clone();
            abime[at] ^= 0x01;
            try {
                RegistryContent lu = RegistryMessage.decode(abime, identite);
                assertEquals(envoye.damageSourcesHash(), lu.damageSourcesHash(),
                        "un octet changé ne passe que s'il ne change rien à ce que le client tient (" + at + ")");
            } catch (MalformedPacketException refus) {
                assertFalse(refus.getMessage().isEmpty());
            }
        }
    }

    @Test
    @DisplayName("T-1379 : l'acquittement porte trois empreintes sur 25 octets, et refuse un octet de trop ou de moins")
    void acquittement() throws MalformedPacketException {
        RegistryContent registre = avec("{\"schema\":1}");
        RegistryAck ack = RegistryAck.of(registre);
        assertTrue(ack.matches(registre));
        assertFalse(ack.matches(avec("{\"schema\":2}")), "les sources entrent dans la comparaison");
        assertFalse(new RegistryAck(ack.definitionsHash(), ack.materialsHash(), ack.damageSourcesHash() + 1)
                .matches(registre));
        byte[] octets = ack.encode();
        assertEquals(25, octets.length);
        assertEquals(ack, RegistryAck.decode(octets));
        byte[] long26 = java.util.Arrays.copyOf(octets, 26);
        assertThrows(MalformedPacketException.class, () -> RegistryAck.decode(long26));
        byte[] court = java.util.Arrays.copyOf(octets, 17);
        assertThrows(MalformedPacketException.class, () -> RegistryAck.decode(court));
        assertEquals(RegistryAck.of(RegistryContent.builder().build()), RegistryAck.NONE);
    }

    @Test
    @DisplayName("T-1379 : le protocole est AXION-43")
    void protocole() {
        assertEquals("AXION-43", NetProtocol.VERSION);
        assertEquals(43, NetProtocol.PROTOCOL_VERSION);
    }
}
