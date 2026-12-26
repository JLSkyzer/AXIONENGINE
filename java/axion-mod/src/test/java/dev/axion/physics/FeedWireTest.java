package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.EnergyFeeds;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-229, CAP-102 : {@code SET_ATTACHMENT_FEEDS} et ce que {@link FeedSync} en envoie. */
class FeedWireTest {

    private static final EnergyFeeds.Wire VERSE = new EnergyFeeds.Wire(List.of(0f), List.of(0f, 2f),
            List.of(new EnergyFeeds.Flow(0, 0, 0b10, 3.5f), new EnergyFeeds.Flow(1, 2, 0b01, 0.25f)));

    @Test
    @DisplayName("ADR-229 : 40 octets d'en-tête, puis 8 par versement, aux tailles et à l'opcode du natif")
    void disposition() throws IOException {
        ByteBuffer b = ByteBuffer.wrap(new SimCommandStream().setAttachmentFeeds(7, VERSE).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(SimCommandStream.OP_SET_ATTACHMENT_FEEDS, b.getInt(8));
        assertEquals(56, b.getInt(12), "payload_len");
        assertEquals(7, b.getInt(16));
        assertEquals(2, b.getInt(20));
        assertEquals(0f, b.getFloat(24));
        assertEquals(0f, b.getFloat(40));
        assertEquals(2f, b.getFloat(44), "la limite de la réserve 1 de b");
        assertEquals(0, b.get(56));
        assertEquals(0, b.get(57));
        assertEquals(0b10, b.get(58));
        assertEquals(3.5f, b.getFloat(60));
        assertEquals(1, b.get(64));
        assertEquals(2, b.get(65));
        assertEquals(0b01, b.get(66));
        assertEquals(0.25f, b.getFloat(68));
        Path dm = Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm");
        assertTrue(Files.readString(dm.resolve("commands.rs"), StandardCharsets.UTF_8)
                .contains("pub const SET_ATTACHMENT_FEEDS: u32 = " + SimCommandStream.OP_SET_ATTACHMENT_FEEDS + ";"));
        String attaches = Files.readString(dm.resolve("attachments.rs"), StandardCharsets.UTF_8);
        assertTrue(attaches.contains("pub const BYTES: usize = " + SimCommandStream.SET_ATTACHMENT_FEEDS_BYTES + ";"));
        assertTrue(attaches.contains("pub const BYTES: usize = " + SimCommandStream.ATTACHMENT_FEED_BYTES + ";"));
    }

    @Test
    @DisplayName("ADR-229 : rien ne part sans versement ; un changement part une fois, un retour à rien aussi")
    void seulUnChangementPart() {
        FeedSync sync = new FeedSync();
        assertEquals(0, envoi(sync, Map.of(1, EnergyFeeds.Wire.NONE)), "une attache sans versement");
        assertEquals(1, envoi(sync, Map.of(1, VERSE, 2, EnergyFeeds.Wire.NONE)));
        assertEquals(0, envoi(sync, Map.of(1, VERSE)), "déjà dit");
        assertEquals(1, envoi(sync, Map.of(1, EnergyFeeds.Wire.NONE)), "le robinet se ferme");
        assertEquals(0, envoi(sync, Map.of(1, EnergyFeeds.Wire.NONE)));
        assertEquals(1, envoi(sync, Map.of(1, VERSE)));
        assertEquals(0, envoi(sync, Map.of()), "l'attache défaite, le natif l'a oubliée avec elle");
        assertTrue(sync.isEmpty());
        assertEquals(1, envoi(sync, Map.of(1, VERSE)), "reposée sous le même identifiant");
        sync.forget(1);
        assertEquals(1, envoi(sync, Map.of(1, VERSE)));
        sync.clear();
        assertEquals(1, envoi(sync, Map.of(1, VERSE)));
    }

    private static int envoi(FeedSync sync, Map<Integer, EnergyFeeds.Wire> feeds) {
        SimCommandStream out = new SimCommandStream();
        sync.encode(feeds, out);
        return out.toBytes().length == new SimCommandStream().toBytes().length ? 0 : 1;
    }
}
