package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.seat.VehicleInput;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-168 D3, D5, R-1682 : la boucle du client qui prédit, contre un monde jouet déterministe. */
class PredictionTest {

    private static final long MS = 1_000_000L;

    /** Un mobile sur une droite : l'accélérateur pousse, le pas intègre. Son état tient en seize octets. */
    private static final class Mobile implements Prediction.World {
        double position;
        double speed;
        final long[] clock;
        final long stepCost;
        int steps;
        /** Les pas rejoués, parmi {@link #steps} (ADR-207 D4). */
        int replayed;

        Mobile(long[] clock, long stepCost) {
            this.clock = clock;
            this.stepCost = stepCost;
        }

        @Override
        public byte[] step(long sequence, VehicleInput input) {
            clock[0] += stepCost;
            steps++;
            speed += input.throttle() * 0.05;
            position += speed * 0.05;
            return state();
        }

        @Override
        public byte[] step(long sequence, VehicleInput input, boolean replay) {
            if (replay) {
                replayed++;
            }
            return step(sequence, input);
        }

        @Override
        public void restore(long sequence, byte[] state) {
            ByteBuffer buffer = ByteBuffer.wrap(state);
            position = buffer.getDouble();
            speed = buffer.getDouble();
        }

        byte[] state() {
            return ByteBuffer.allocate(16).putDouble(position).putDouble(speed).array();
        }
    }

    private static VehicleInput gaz(float throttle) {
        return new VehicleInput(throttle, 0f, 0f, 0f, 0f, (byte) 0, 0);
    }

    /** Le client envoie et prédit les entrées données, une par tick. */
    private static void envoyer(Prediction prediction, Mobile client, long[] clock, long premiere, float... gaz) {
        for (int i = 0; i < gaz.length; i++) {
            prediction.sent(premiere + i, clock[0]);
            prediction.advance(client, premiere + i, gaz(gaz[i]));
            clock[0] += 50 * MS;
        }
    }

    @Test
    @DisplayName("D8 : prédiction coupée, la latence se mesure encore, et la coupure peut cesser")
    void latenceSansPrediction() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 10 * MS);
        prediction.sent(0, clock[0]);
        clock[0] += 600 * MS;
        prediction.acknowledged(3, 0);
        assertEquals(600.0, prediction.latencyMillis(), 1e-9, "acquittée sans monde prédit");
        prediction.sent(1, clock[0]);
        clock[0] += 100 * MS;
        prediction.acknowledged(4, 1);
        prediction.acknowledged(4, 1);
        assertEquals(600.0 + Prediction.SMOOTHING * (100.0 - 600.0), prediction.latencyMillis(), 1e-9,
                "une fois par tick du serveur, la descente se voit");
    }

    @Test
    @DisplayName("D8, précision 6e : la latence se date à la réception, pas au traitement d'un client figé")
    void latenceDateeALaReception() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 10 * MS);
        prediction.sent(0, clock[0]);
        long recue = clock[0] + 120 * MS;
        // Le client, figé 800 ms, ne traite la correction qu'ensuite.
        clock[0] += 900 * MS;
        prediction.acknowledged(3, 0, recue);
        assertEquals(120.0, prediction.latencyMillis(), 1e-9, "le gel du client ne compte pas");
    }

    /**
     * Le démarrage d'une passe rouge à deux processus (citerne, 100 ms par sens, 2026-12-27) : le client rattrape ses ticks,
     * la file du siège monte à six entrées. Heure de réception de chaque correction, séquence appliquée, file du tick, et
     * heure d'envoi de cette séquence, en millisecondes. Les entrées 23 et 27, sautées à l'arrêt, sont dans {@link #SAUTEES}.
     */
    private static final int[][] RAFALE = {{758, 0, 1, 483}, {805, 0, 0, 483}, {856, 1, 1, 592}, {901, 2, 2, 609},
            {957, 3, 1, 622}, {999, 4, 2, 729}, {1056, 5, 4, 741}, {1091, 6, 3, 755}, {1142, 7, 4, 770}, {1193, 8, 4, 783},
            {1261, 9, 4, 877}, {1287, 10, 5, 892}, {1341, 11, 6, 906}, {1407, 12, 5, 994}, {1446, 13, 6, 1004},
            {1514, 14, 6, 1012}, {1549, 15, 5, 1083}, {1604, 16, 6, 1096}, {1657, 17, 6, 1170}, {1700, 18, 5, 1184},
            {1754, 19, 6, 1249}, {1799, 20, 5, 1318}, {1858, 21, 4, 1333}, {1897, 22, 3, 1404}, {1945, 24, 3, 1484},
            {2001, 25, 1, 1666}, {2053, 26, 2, 1757}, {2090, 28, 3, 1819}, {2147, 29, 2, 1826}, {2191, 30, 2, 1871},
            {2240, 31, 2, 1928}, {2292, 32, 2, 1974}, {2340, 33, 2, 2015}, {2403, 34, 2, 2100}};
    private static final int[][] SAUTEES = {{23, 1440}, {27, 1790}};

    @Test
    @DisplayName("T-1240, R-1683 : une rafale du client emplit la file du siège, le ping du lien n'en bouge pas")
    void rafaleHorsDuPing() {
        Prediction prediction = new Prediction(() -> 0L, 10 * MS);
        java.util.TreeMap<Integer, Integer> envois = new java.util.TreeMap<>();
        for (int[] ligne : RAFALE) {
            envois.put(ligne[1], ligne[3]);
        }
        for (int[] sautee : SAUTEES) {
            envois.put(sautee[0], sautee[1]);
        }
        envois.forEach((sequence, heure) -> prediction.sent(sequence, heure * MS));
        double ping = 0;
        double latence = 0;
        long tick = 803;
        for (int[] ligne : RAFALE) {
            prediction.acknowledged(tick++, ligne[1], ligne[2], ligne[0] * MS);
            ping = Math.max(ping, prediction.pingMillis());
            latence = Math.max(latence, prediction.latencyMillis());
        }
        assertTrue(latence > 400, "l'attente en file passait le plafond de 400 ms : " + latence);
        assertTrue(ping < 330, "200 ms de lien, sa gigue et un tick de serveur : " + ping);
    }

    @Test
    @DisplayName("T-1240 : une file vide acquitte de nouveau la même entrée ; elle ne vieillit pas dans la latence")
    void entreeReacquittee() {
        Prediction prediction = new Prediction(() -> 0L, 10 * MS);
        prediction.sent(0, 0);
        prediction.acknowledged(10, 0, 1, 250 * MS);
        for (int tick = 1; tick <= 10; tick++) {
            prediction.acknowledged(10 + tick, 0, 0, (250 + 50 * tick) * MS);
        }
        assertEquals(250.0, prediction.pingMillis(), 1e-9, "le client figé n'a rien envoyé : le lien n'a rien dit");
        assertEquals(250.0, prediction.latencyMillis(), 1e-9);
    }

    @Test
    @DisplayName("T-1240, D8 : un lien montant qui se bloque se voit avant même que son entrée arrive")
    void lienBloque() {
        Prediction prediction = new Prediction(() -> 0L, 10 * MS);
        for (int sequence = 0; sequence < 40; sequence++) {
            prediction.sent(sequence, sequence * 50L * MS);
        }
        prediction.acknowledged(10, 0, 1, 250 * MS);
        for (int tick = 1; tick <= 30; tick++) {
            prediction.acknowledged(10 + tick, 0, 0, (250 + 50 * tick) * MS);
        }
        assertTrue(prediction.pingMillis() > 400, "envoyée et jamais arrivée : " + prediction.pingMillis());
    }

    @Test
    @DisplayName("T-1240, D8 : un lien trop lent passe le plafond, file au plus juste ou non")
    void lienLent() {
        for (int file : new int[] {1, 3}) {
            Prediction prediction = new Prediction(() -> 0L, 10 * MS);
            for (int sequence = 0; sequence < 60; sequence++) {
                prediction.sent(sequence, sequence * 50L * MS);
            }
            for (int sequence = 0; sequence < 50; sequence++) {
                prediction.acknowledged(10 + sequence, sequence, file, (sequence * 50L + 450 + 50 * (file - 1)) * MS);
            }
            assertEquals(450.0, prediction.pingMillis(), 5.0, "file de " + file);
            assertEquals(450.0 + 50 * (file - 1), prediction.latencyMillis(), 1e-6, "file de " + file);
        }
    }

    @Test
    @DisplayName("T-1240 : les entrées qu'une file qui déborde a sautées ne se comptent pas deux fois")
    void entreesSautees() {
        Prediction prediction = new Prediction(() -> 0L, 10 * MS);
        for (int sequence = 0; sequence < 40; sequence++) {
            prediction.sent(sequence, sequence * 10L * MS);
        }
        prediction.acknowledged(10, -1, -1, 100 * MS);
        // Vingt-quatre entrées d'un coup, 0 à 23 : quatorze sautées, la 14 appliquée ; la dernière arrivée est la 23.
        prediction.acknowledged(11, 14, 24, 500 * MS);
        assertEquals(500.0 - 230.0, prediction.pingMillis(), 1e-9);
        assertEquals(500.0 - 140.0, prediction.latencyMillis(), 1e-9);
        // Sans la correction du tick d'avant, seule l'entrée appliquée est sûre d'être arrivée.
        Prediction seule = new Prediction(() -> 0L, 10 * MS);
        seule.sent(14, 140 * MS);
        seule.sent(37, 370 * MS);
        seule.acknowledged(11, 14, 24, 500 * MS);
        assertEquals(500.0 - 140.0, seule.pingMillis(), 1e-9);
    }

    @Test
    @DisplayName("D5 : une correction égale à la prédiction ne change rien ; la latence se mesure par l'acquittement")
    void predictionJuste() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 10 * MS);
        Mobile client = new Mobile(clock, 0);
        Mobile serveur = new Mobile(new long[1], 0);
        envoyer(prediction, client, clock, 0, 1f, 1f, 0.5f, 0f);
        // Le serveur a appliqué les deux premières ; la correction arrive 150 ms après l'envoi de la seconde.
        serveur.step(0, gaz(1f));
        byte[] etat = serveur.step(0, gaz(1f));
        Prediction.Reconciliation bilan = prediction.reconcile(client, 7, 1, etat);
        assertEquals(Prediction.Outcome.MATCH, bilan.outcome());
        assertEquals(4, client.steps, "aucun pas rejoué");
        assertEquals(2, prediction.pending(), "les deux non acquittées restent");
        assertEquals(150.0, prediction.latencyMillis(), 1e-9, "de l'envoi de la séquence 1 à maintenant");
    }

    @Test
    @DisplayName("ADR-189 D4 : le monde prédit refait sous la boucle, même une correction égale reprend et rejoue")
    void mondeRefait() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 10 * MS);
        Mobile client = new Mobile(clock, 0);
        Mobile serveur = new Mobile(new long[1], 0);
        envoyer(prediction, client, clock, 0, 1f, 1f, 0.5f, 0f);
        serveur.step(0, gaz(1f));
        byte[] etat = serveur.step(0, gaz(1f));
        // Le monde est refait, au repos : ses états d'avant ne disent plus rien de lui.
        client.position = 0;
        client.speed = 0;
        prediction.invalidate();
        Prediction.Reconciliation bilan = prediction.reconcile(client, 7, 1, etat);
        assertEquals(Prediction.Outcome.REPLAYED, bilan.outcome(), "une correction égale à un état d'avant");
        assertEquals(2, bilan.replayed(), "les deux entrées non acquittées, sur le monde refait");
        serveur.step(2, gaz(0.5f));
        assertArrayEquals(serveur.step(3, gaz(0f)), client.state(), "l'état du serveur, puis les entrées en attente");
    }

    @Test
    @DisplayName("ADR-207 D4 : les pas en direct ne sont jamais marqués de rejeu, ceux d'une correction rejouée le sont tous")
    void rejeuMarque() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 10 * MS);
        Mobile client = new Mobile(clock, 0);
        Mobile serveur = new Mobile(new long[1], 0);
        envoyer(prediction, client, clock, 0, 1f, 1f, 0.5f, 0f);
        assertEquals(4, client.steps);
        assertEquals(0, client.replayed, "quatre pas en direct, aucun de rejeu");
        serveur.step(0, gaz(0.25f));
        byte[] etat = serveur.step(0, gaz(0.25f));
        Prediction.Reconciliation bilan = prediction.reconcile(client, 7, 1, etat);
        assertEquals(Prediction.Outcome.REPLAYED, bilan.outcome());
        assertEquals(2, bilan.replayed());
        assertEquals(6, client.steps);
        assertEquals(2, client.replayed, "les deux pas rejoués sont marqués");
        envoyer(prediction, client, clock, 4, 1f);
        assertEquals(2, client.replayed, "le pas en direct qui suit ne l'est pas");
    }

    @Test
    @DisplayName("D5 : un écart reprend l'état du serveur et rejoue les entrées postérieures, au résultat exact")
    void rejeu() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 10 * MS);
        Mobile client = new Mobile(clock, 0);
        envoyer(prediction, client, clock, 10, 1f, 1f, 1f, 0.5f, 0.25f);
        // Le serveur a rejoué la première deux fois (file vide), puis appliqué la deuxième : l'état diffère.
        Mobile serveur = new Mobile(new long[1], 0);
        serveur.step(0, gaz(1f));
        serveur.step(0, gaz(1f));
        byte[] etat = serveur.step(0, gaz(1f));
        Prediction.Reconciliation bilan = prediction.reconcile(client, 3, 11, etat);
        assertEquals(Prediction.Outcome.REPLAYED, bilan.outcome());
        assertEquals(3, bilan.replayed(), "les séquences 12, 13 et 14");
        // Ce que le client doit tenir : l'état du serveur, puis ses trois entrées non acquittées.
        Mobile attendu = new Mobile(new long[1], 0);
        attendu.restore(-1, etat);
        attendu.step(0, gaz(1f));
        attendu.step(0, gaz(0.5f));
        assertArrayEquals(attendu.step(0, gaz(0.25f)), client.state());
        // Et une correction suivante qui suit ce rejeu tombe juste.
        Mobile suite = new Mobile(new long[1], 0);
        suite.restore(-1, etat);
        byte[] apres12 = suite.step(0, gaz(1f));
        assertEquals(Prediction.Outcome.MATCH, prediction.reconcile(client, 4, 12, apres12).outcome());
    }

    @Test
    @DisplayName("R-1682 : un rejeu s'arrête avant le pas qui dépasserait son budget ; l'état du serveur reste tel quel")
    void budgetEstime() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 3 * MS);
        Mobile client = new Mobile(clock, MS);
        envoyer(prediction, client, clock, 0, 1f, 1f, 1f, 1f, 1f);
        byte[] etat = new Mobile(new long[1], 0).state();
        Prediction.Reconciliation bilan = prediction.reconcile(client, 1, 0, etat);
        assertEquals(Prediction.Outcome.ACCEPTED, bilan.outcome(), "quatre pas d'une milliseconde, budget de trois");
        assertEquals(3 * MS, bilan.nanos(), "trois pas faits, le quatrième ne tenait plus");
        assertArrayEquals(etat, client.state(), "l'état du serveur, tel quel");
        assertEquals(1, prediction.accepted());
        // Les états gardés sont caducs : la correction suivante rejoue, trois pas tenant dans le budget.
        Prediction.Reconciliation suivante = prediction.reconcile(client, 2, 1, etat);
        assertEquals(Prediction.Outcome.REPLAYED, suivante.outcome());
        assertEquals(3, suivante.replayed());
        assertEquals(MS, prediction.stepNanos(), 1e-9, "le coût d'un pas rejoué");
    }

    @Test
    @DisplayName("R-1682 : un premier pas lent, à l'ouverture du monde prédit, n'empêche pas les rejeux qui suivent")
    void premierPasLent() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 8 * MS);
        Mobile client = new Mobile(clock, MS);
        // L'ouverture : tuiles découpées, code froid. Mesuré en jeu le 2026-11-13 : 170 ms, puis 1,2 ms par pas.
        Prediction.World ouverture = new Prediction.World() {
            @Override
            public byte[] step(long sequence, VehicleInput input) {
                clock[0] += 170 * MS;
                return client.step(sequence, input);
            }

            @Override
            public void restore(long sequence, byte[] state) {
                client.restore(sequence, state);
            }
        };
        prediction.sent(0, clock[0]);
        prediction.advance(ouverture, 0, gaz(1f));
        envoyer(prediction, client, clock, 1, 1f, 1f, 1f);
        byte[] etat = new Mobile(new long[1], 0).state();
        Prediction.Reconciliation bilan = prediction.reconcile(client, 1, 1, etat);
        assertEquals(Prediction.Outcome.REPLAYED, bilan.outcome(), "deux pas d'une milliseconde, budget de huit");
        assertEquals(2, bilan.replayed());
    }

    @Test
    @DisplayName("R-1682 : un rejeu qui s'avère plus long que prévu s'interrompt, et l'état du serveur reste")
    void budgetDepasseEnCours() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 5 * MS);
        Mobile client = new Mobile(clock, 0);
        envoyer(prediction, client, clock, 0, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f);
        // Les pas deviennent lents après coup : l'estimation dit oui, la mesure dit non.
        Prediction.World lent = new Prediction.World() {
            @Override
            public byte[] step(long sequence, VehicleInput input) {
                clock[0] += 2 * MS;
                return client.step(sequence, input);
            }

            @Override
            public void restore(long sequence, byte[] state) {
                client.restore(sequence, state);
            }
        };
        byte[] etat = new Mobile(new long[1], 0).state();
        Prediction.Reconciliation bilan = prediction.reconcile(lent, 1, 0, etat);
        assertEquals(Prediction.Outcome.ACCEPTED, bilan.outcome());
        assertArrayEquals(etat, client.state(), "le rejeu interrompu ne laisse rien");
    }

    @Test
    @DisplayName("R-1682 : l'historique garde 64 entrées ; une correction sans entrée appliquée rejoue tout")
    void historique() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], Long.MAX_VALUE);
        Mobile client = new Mobile(clock, 0);
        for (int i = 0; i < 100; i++) {
            envoyer(prediction, client, clock, i, 1f);
        }
        assertEquals(Prediction.HISTORY, prediction.pending());
        Prediction.Reconciliation bilan = prediction.reconcile(client, 1, -1, new Mobile(new long[1], 0).state());
        assertEquals(Prediction.Outcome.REPLAYED, bilan.outcome());
        assertEquals(Prediction.HISTORY, bilan.replayed());
        assertEquals(Prediction.Outcome.STALE, prediction.reconcile(client, 1, -1, client.state()).outcome(),
                "une correction d'un tick déjà traité");
        assertThrows(IllegalArgumentException.class, () -> new Prediction(() -> 0, 0));
    }
    @Test
    @DisplayName("ADR-168 D6 : une physique juste mais des variables fausses se rejouent ; la séquence acquittée suit")
    void variablesEnDesaccord() {
        long[] clock = {0};
        Prediction prediction = new Prediction(() -> clock[0], 10 * MS);
        Mobile client = new Mobile(clock, 0);
        long[] restauree = {Long.MIN_VALUE};
        boolean[] accord = {false};
        Prediction.World monde = new Prediction.World() {
            @Override
            public byte[] step(long sequence, VehicleInput input) {
                return client.step(sequence, input);
            }

            @Override
            public void restore(long sequence, byte[] state) {
                restauree[0] = sequence;
                client.restore(sequence, state);
            }

            @Override
            public boolean agrees(long sequence) {
                return accord[0];
            }
        };
        prediction.sent(0, clock[0]);
        prediction.advance(monde, 0, gaz(1f));
        prediction.sent(1, clock[0]);
        prediction.advance(monde, 1, gaz(1f));
        Mobile serveur = new Mobile(new long[1], 0);
        byte[] etat = serveur.step(0, gaz(1f));
        assertEquals(Prediction.Outcome.REPLAYED, prediction.reconcile(monde, 1, 0, etat).outcome(),
                "la physique colle, les variables non : rejoué");
        assertEquals(0, restauree[0], "la séquence acquittée accompagne l'état du serveur");
        accord[0] = true;
        byte[] etat1 = serveur.step(0, gaz(1f));
        assertEquals(Prediction.Outcome.MATCH, prediction.reconcile(monde, 2, 1, etat1).outcome());
    }
}
