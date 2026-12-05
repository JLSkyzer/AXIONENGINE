package com.example.addon;

import com.mojang.logging.LogUtils;
import dev.axion.api.AxionApi;
import dev.axion.api.content.ContentRegistrar;
import dev.axion.api.quality.QualityForceResult;
import dev.axion.api.quality.QualityHold;
import dev.axion.api.quality.QualityProfile;
import java.util.Optional;
import org.slf4j.Logger;

/**
 * What this mod does with AXION's quality: it logs every change with its cause, and makes its own effects lighter when
 * AXION itself is lightening what it draws or simulates. The addon guide quotes it.
 */
public final class ExampleQuality {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ExampleQuality() {}

    // --8<-- [start:listen]
    /** Registered with the rest of this mod's content: called once per change, on the thread that applies it. */
    static void register(ContentRegistrar registrar) {
        registrar.registerQualityListener((profile, cause) -> LOGGER.info("AXION quality: {}", cause));
    }
    // --8<-- [end:listen]

    // --8<-- [start:ask]
    /**
     * How many particles a puff of this mod's smoke should have, now. On a client it follows the render steps AXION
     * has taken; everywhere, a simulation under strain halves it. On the client's main thread or the server thread.
     */
    public static int particlesPerPuff() {
        return particlesPerPuff(AxionApi.get().quality());
    }

    static int particlesPerPuff(QualityProfile quality) {
        int bias = quality.render().map(render -> render.lodBias()).orElse(0);
        int particles = 8 >> bias;
        return quality.simulation().level() > 0 ? Math.max(1, particles / 2) : particles;
    }
    // --8<-- [end:ask]

    // --8<-- [start:force]
    /**
     * Before a cinematic of this mod: AXION skins its meshes at its best until the hold is released. A level the player
     * chose themselves stays theirs, and the refusal says so. On the client's main thread; release the hold when the
     * cinematic ends (leaving the world releases it too).
     */
    public static Optional<QualityHold> holdForCinematic() {
        QualityForceResult result = AxionApi.get().forceQuality(ExampleAddon.MOD_ID, "skinning", 4);
        if (!result.granted()) {
            LOGGER.info("Cinematic at the player's quality ({}): {}", result.status(), result.message());
        }
        return result.hold();
    }
    // --8<-- [end:force]
}
