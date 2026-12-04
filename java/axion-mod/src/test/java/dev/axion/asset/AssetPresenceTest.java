package dev.axion.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.api.content.DefinitionDescription.AssetPresence;
import dev.axion.definition.ContentDescriptions;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-191 D3 : ce que {@code ContentQuery} dit de la présence d'un modèle, à chaque état de SM-01. */
class AssetPresenceTest {

    private static AssetPresence after(AssetState... path) {
        AssetEntry entry = new AssetEntry("mymod:axion/models/pickup.glb", 0, null, new byte[0], new byte[0],
                new TreeMap<>());
        for (AssetState next : path) {
            assertEquals(true, entry.transitionTo(next), "transition vers " + next);
        }
        return ContentDescriptions.presence(entry);
    }

    @Test
    @DisplayName("Sans entrée : absent ; refusé : remplacé par l'asset de secours ; prêt : chargé ; sinon en attente")
    void presenceParEtat() {
        assertEquals(AssetPresence.ABSENT, ContentDescriptions.presence(null));
        assertEquals(AssetPresence.PENDING, after());
        assertEquals(AssetPresence.PENDING, after(AssetState.QUEUED));
        assertEquals(AssetPresence.PENDING, after(AssetState.QUEUED, AssetState.COMPILING));
        assertEquals(AssetPresence.LOADED, after(AssetState.CACHED, AssetState.LOADED));
        assertEquals(AssetPresence.FALLBACK, after(AssetState.FAILED));
    }
}
