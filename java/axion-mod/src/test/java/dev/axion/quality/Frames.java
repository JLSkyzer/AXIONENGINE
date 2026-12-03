package dev.axion.quality;

import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/** Des frames de 16 ms, avec leur horloge injectée : une fenêtre de 100 frames dure 1,6 s. */
final class Frames {

    static final long FRAME_NANOS = TimeUnit.MILLISECONDS.toNanos(16);

    private long now = TimeUnit.SECONDS.toNanos(100);

    /** Joue une fenêtre entière, chaque frame mesurée à {@code nanos}. */
    void window(long nanos, BiConsumer<Long, Long> frame) {
        for (int rank = 0; rank < BudgetWatch.WINDOW_FRAMES; rank++) {
            now += FRAME_NANOS;
            frame.accept(nanos, now);
        }
    }

    long now() {
        return now;
    }
}
