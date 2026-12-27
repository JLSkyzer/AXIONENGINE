package dev.axion.net;

/**
 * La cadence des entrées d'un client qui prédit (ADR-168 D3, révisé le 2026-11-14) : il tient lui-même la profondeur de
 * la file de son siège au serveur.
 *
 * <p>Le serveur applique une entrée par tick. Quand sa file est vide, il garde l'entrée d'avant ; quand elle déborde, il
 * en saute. Dans les deux cas il fait un pas de plus ou de moins que le monde prédit, qui se décale d'un tick. Une file
 * trop pleine, elle, ajoute un tick de latence par entrée en trop. Le client tient la file au plus juste : chaque
 * correction lui dit combien d'entrées elle tenait à ce tick, avant d'en prendre une ({@link CorrectionMessage#queued()}),
 * et il vise que la plus basse de ces profondeurs, sur une fenêtre, soit d'une entrée — celle du tick.
 *
 * <ul>
 *   <li><b>Une file trouvée vide</b> : au tick suivant, le client envoie deux entrées, et fait deux pas prédits. Il
 *       a décidé le pas de plus ; il le prédit, au lieu de le découvrir.</li>
 *   <li><b>Une fenêtre pleine dont la plus basse profondeur dépasse un</b> : l'excédent n'a servi à rien. Le client
 *       retient autant d'envois, un par tick, et ne fait pas de pas prédit à ces ticks.</li>
 *   <li><b>Un gros excédent</b> — {@link #FAST_DEPTH} entrées au moins sur {@link #FAST_WINDOW} corrections de suite,
 *       la rafale d'un client qui rattrape ses ticks après un à-coup, au chargement d'un modèle lourd par exemple — se
 *       retient sans attendre la fenêtre, jusqu'à deux entrées : c'est autant de latence prise à chaque entrée. Le
 *       seuil est haut, pour qu'une gigue n'y ressemble jamais ; la fenêtre ajuste ce qui reste.</li>
 *   <li>Une retenue n'a lieu que sur un tick tranquille — une entrée égale à la précédente — : une commande tapée en
 *       un tick ne se perd pas.</li>
 *   <li>Après un ajustement, les corrections des entrées d'avant ne comptent plus : elles disent l'état d'avant.</li>
 *   <li>Une file vide parce que le client lui-même a tardé — un à-coup, puis ses ticks rattrapés d'un coup, comme
 *       Minecraft les rattrape ({@link #sentLate}) — ne compte pas : le rattrapage la remplit de lui-même, et un pas
 *       de plus la creuserait d'autant.</li>
 *   <li>Une file trouvée vide après une retenue double la fenêtre suivante, jusqu'à {@link #MAX_WINDOW} : sur un lien
 *       qui tremble, le client garde sa marge au lieu d'osciller.</li>
 *   <li><b>À grande vitesse</b> ({@link #tickShift}, R-2413), un pas de plus ou de moins se voit : 8 blocs à 160 m/s, 17,5 à
 *       350, plus que l'écran n'en lisse. Le client prend sa marge en y entrant, quand ce pas est encore petit — une file de
 *       {@link #FAST_KEPT} entrées au plus bas —, puis n'ajuste plus rien : ni retenue pour sonder, ni pas de plus après
 *       une file vide, que l'entrée en retard remplit d'elle-même. Seul un gros excédent se retient encore.</li>
 * </ul>
 *
 * <p>Logique pure, sans Forge ni natif. Thread du client seul.
 */
public final class InputPacing {

    /**
     * La première fenêtre, en corrections : deux secondes de conduite. Assez pour que la plus basse profondeur dise la
     * gigue du lien plutôt que le hasard d'un tick ; assez courte pour rendre vite une latence prise pour rien — une
     * file remplie pendant que le véhicule dormait, sans correction pour la mesurer.
     */
    public static final int BASE_WINDOW = 40;

    /**
     * Profondeur à partir de laquelle l'excédent se retient sans attendre la fenêtre : quatre entrées de trop, 200 ms
     * de latence — bien au-delà de ce qu'une gigue demande de marge.
     */
    public static final int FAST_DEPTH = 5;

    /** Corrections de suite qui la montrent avant de retenir : un quart de seconde. */
    public static final int FAST_WINDOW = 5;

    /** Ce qu'un gros excédent laisse en file, et la marge que le client prend avant la grande vitesse. */
    static final int FAST_KEPT = 2;

    /** La plus longue fenêtre, en corrections : une minute. */
    public static final int MAX_WINDOW = 1200;

    private int window = BASE_WINDOW;
    /** Les corrections des entrées d'avant celle-ci disent l'état d'avant le dernier ajustement. */
    private long settled = -1;
    private int observed;
    private int smallest = Integer.MAX_VALUE;
    /** Les dernières corrections de suite à {@link #FAST_DEPTH} au moins, et leur plus basse profondeur. */
    private int deep;
    private int deepest = Integer.MAX_VALUE;
    /** Positif : des pas de plus à faire ; négatif : des envois à retenir ; 0 : rien. */
    private int wanted;
    private boolean lastWasWithhold;
    /** Vrai quand le décalage d'un tick coûte trop à l'écran pour ajuster ({@link #tickShift}). */
    private boolean steady;
    /** La plus basse profondeur de la dernière fenêtre pleine, tenue à jour des ajustements ; une avant la première. */
    private int floor = 1;
    private long added;
    private long withheld;
    /** Les séquences parties en retard, par leur rang modulo la taille : un à-coup ne dure pas si longtemps. */
    private final long[] late = new long[LATE_KEPT];

    /** Séquences parties en retard dont le client se souvient. */
    private static final int LATE_KEPT = 128;

    /** Aucune séquence partie en retard au départ. */
    public InputPacing() {
        java.util.Arrays.fill(late, -1L);
    }

    /**
     * Une entrée part en retard : le client a tardé avant elle, ou elle rattrape un tick tardé.
     *
     * @param sequence sa séquence
     */
    public void sentLate(long sequence) {
        if (sequence >= 0) {
            late[(int) (sequence % LATE_KEPT)] = sequence;
        }
    }

    /**
     * Ce que le décalage d'un tick coûte à l'écran, à dire à chaque tick (R-2413).
     *
     * @param ratio le chemin d'un tick, rapporté à l'écart que la configuration lisse ({@link Interpolation#tickShift}) : au-delà
     *     de 1, le client ne change plus sa cadence ; il recommence sous la moitié, pour ne pas osciller au seuil
     */
    public void tickShift(double ratio) {
        if (!steady && ratio > 1.0) {
            steady = true;
            int lowest = Math.min(floor, smallest);
            wanted = lowest < FAST_KEPT ? FAST_KEPT - Math.max(1, lowest) : 0;
        } else if (steady && ratio < 0.5) {
            steady = false;
            restart();
        }
    }

    /**
     * Une correction arrive.
     *
     * @param appliedSequence la séquence qu'elle acquitte, -1 sans
     * @param queued les entrées que la file tenait à ce tick, avant d'en prendre une ; -1 sans
     */
    public void onCorrection(long appliedSequence, int queued) {
        if (appliedSequence < 0 || queued < 0 || appliedSequence < settled || wanted != 0) {
            return;
        }
        if (queued == 0) {
            if (late[(int) ((appliedSequence + 1) % LATE_KEPT)] == appliedSequence + 1) {
                // L'entrée qui manquait au serveur est partie en retard : le client a tardé, pas le lien.
                return;
            }
            if (steady) {
                // Le serveur a gardé l'entrée d'avant un tick de plus : celle qui a tardé attend maintenant d'avance.
                return;
            }
            if (lastWasWithhold) {
                window = Math.min(MAX_WINDOW, window * 2);
            }
            wanted = 1;
            return;
        }
        observed++;
        smallest = Math.min(smallest, queued);
        if (queued >= FAST_DEPTH) {
            deep++;
            deepest = Math.min(deepest, queued);
            if (deep >= FAST_WINDOW) {
                wanted = -(deepest - FAST_KEPT);
                return;
            }
        } else {
            deep = 0;
            deepest = Integer.MAX_VALUE;
        }
        if (observed >= window) {
            floor = smallest;
            if (steady) {
                // Le compte d'un gros excédent, lui, court d'une fenêtre à l'autre.
                observed = 0;
                smallest = Integer.MAX_VALUE;
            } else if (smallest >= 2) {
                wanted = -(smallest - 1);
            } else {
                restart();
            }
        }
    }

    /**
     * {@return combien d'entrées partent à ce tick : 1 d'ordinaire, 2 pour un pas de plus, 0 pour une retenue}
     *
     * @param nextSequence la séquence que portera la prochaine entrée
     * @param quiet vrai si l'entrée de ce tick est égale à la précédente : seule une entrée tranquille se retient
     */
    public int inputsThisTick(long nextSequence, boolean quiet) {
        if (wanted == 0 || (wanted < 0 && !quiet)) {
            return 1;
        }
        int count;
        if (wanted > 0) {
            count = 2;
            wanted--;
            floor++;
            added++;
            lastWasWithhold = false;
        } else {
            count = 0;
            wanted++;
            floor--;
            withheld++;
            lastWasWithhold = true;
        }
        restart();
        // La première entrée partie après l'ajustement est la première dont la correction le voit.
        settled = nextSequence + Math.max(count, 1);
        return count;
    }

    private void restart() {
        observed = 0;
        smallest = Integer.MAX_VALUE;
        deep = 0;
        deepest = Integer.MAX_VALUE;
    }

    /** {@return les pas ajoutés depuis la création} */
    public long added() {
        return added;
    }

    /** {@return les envois retenus depuis la création} */
    public long withheld() {
        return withheld;
    }

    /** {@return la fenêtre en cours, en corrections} */
    public int window() {
        return window;
    }
}
