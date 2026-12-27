package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1270 à T-1272 : ce que les chunks prennent à l'horloge du serveur (CAP-107). */
class ChunkGraceTest {

    /** Le retard, en millisecondes, au-delà duquel la prédiction se coupe sur la liaison des essais. */
    private static final long MARGIN = 70;

    /** L'échéance d'une boucle de serveur. */
    private interface Rule {
        long deadline(long started, long now, long due);
    }

    /** Celle de Minecraft 1.20.1 : cinquante millisecondes après la fin du tick. */
    private static final Rule MINECRAFT = (started, now, due) -> Math.max(now + 50, due);

    /** Ce qu'une suite de ticks a donné, la file de chunks jamais vide. */
    private record Run(long late, long worst, long chunks) {}

    /** La boucle de {@code MinecraftServer.runServer} : le tick, puis les tâches de chunks jusqu'à l'échéance. */
    private static Run run(Rule rule, long late, long work, int ticks) {
        long due = 0;
        long now = late;
        long worst = late;
        long chunks = 0;
        for (int i = 0; i < ticks; i++) {
            due += 50;
            long started = now;
            now += work;
            long end = rule.deadline(started, now, due);
            chunks += end - now;
            now = end;
            worst = Math.max(worst, now - due);
        }
        return new Run(now - due, worst, chunks);
    }

    @Test
    @DisplayName("T-1270 : une file de chunks jamais vide ne retarde pas l'horloge")
    void theClockHoldsWhileTheQueueIsNeverEmpty() {
        // Le vol à 160 m/s : 10 ms de travail par tick, la file pleine trente ticks de suite.
        assertEquals(300, run(MINECRAFT, 0, 10, 30).late(), "l'horloge de Minecraft perd le travail de chaque tick");
        Run held = run(ChunkGrace::deadline, 0, 10, 30);
        assertEquals(0, held.worst(), "l'horloge tient");
        assertEquals(30 * 40, held.chunks(), "et les chunks ont tout ce que les ticks laissent");
    }

    @Test
    @DisplayName("T-1271 : un retard se rattrape file pleine, et les chunks avancent encore")
    void aLateClockCatchesUpWithoutStarvingTheChunks() {
        Run held = run(ChunkGrace::deadline, 200, 10, 7);
        assertTrue(held.late() <= MARGIN, "rattrapé : " + held.late());
        assertTrue(held.chunks() >= 7 * 20, "au moins la moitié du reste : " + held.chunks());
        // Un tick lourd laisse peu : la file reçoit son plancher, jamais rien.
        assertEquals(ChunkGrace.LEAST_MS, ChunkGrace.deadline(0, 48, 0) - 48);
    }

    @Test
    @DisplayName("T-1272 : l'échéance de Minecraft reste celle d'une horloge qui ne peut pas tenir, et d'une file à l'heure")
    void minecraftKeepsItsDeadlineWhenTheClockCannotHold() {
        for (long work : new long[] {50, 51, 120, 5_000}) {
            assertEquals(MINECRAFT.deadline(0, work, 50), ChunkGrace.deadline(0, work, 50), work + " ms de travail");
        }
        for (long work = 0; work < 200; work++) {
            for (long due = -400; due <= 50; due += 5) {
                long deadline = ChunkGrace.deadline(0, work, due);
                assertTrue(deadline > work || deadline == due, "la file avance toujours");
                assertTrue(deadline <= MINECRAFT.deadline(0, work, due), "jamais plus que Minecraft");
            }
        }
    }
}
