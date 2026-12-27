package dev.axion.world;

/**
 * Jusqu'à quand Minecraft peut encore charger des chunks entre deux ticks quand un joueur conduit (R-2412, CAP-107).
 *
 * <p>Entre deux ticks, Minecraft vide sa file de tâches de chunks. Tant qu'elle n'est pas vide, il s'accorde cinquante
 * millisecondes <em>après la fin du tick</em>, et non jusqu'à l'heure du suivant : un tick dure alors son travail plus
 * cinquante millisecondes, et l'horloge du serveur perd ce travail à chaque tick. À grande vitesse, la file reste pleine des
 * dizaines de ticks de suite ; les entrées du conducteur attendent d'autant, et sa prédiction se coupe.
 *
 * <p>L'échéance est ici celle du tick suivant : les chunks gardent tout le temps que le tick laisse, et l'horloge tient. Déjà
 * en retard, le serveur partage ce reste, moitié aux chunks, moitié à son rattrapage. Une horloge qui ne peut pas tenir, le
 * travail du tick prenant à lui seul tout son temps, garde l'échéance de Minecraft : l'écourter priverait le monde de ses
 * chunks sans rien rendre au conducteur.
 *
 * <p>Du calcul seul : ni Minecraft ni Forge.
 */
public final class ChunkGrace {

    /** La durée d'un tick, et ce que Minecraft accorde aux chunks après chacun, en millisecondes. */
    public static final long TICK_MS = 50;

    /** Ce que les chunks reçoivent au moins après chaque tick, en millisecondes : une file ne s'arrête jamais. */
    public static final long LEAST_MS = 10;

    private ChunkGrace() {}

    /**
     * {@return l'heure, en millisecondes, où les tâches de chunks s'arrêtent et où le tick suivant commence}
     *
     * @param started le début du tick qui finit
     * @param now la fin de ce tick
     * @param due l'heure prévue du tick suivant
     */
    public static long deadline(long started, long now, long due) {
        long left = TICK_MS - (now - started);
        if (left <= 0) {
            return Math.max(now + TICK_MS, due);
        }
        return Math.max(now + Math.max(left / 2, LEAST_MS), due);
    }
}
