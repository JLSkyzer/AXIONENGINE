package dev.axion.forge;

/**
 * T-415, « prédiction : réponse immédiate du véhicule piloté » : ce qui dit, à l'essai à deux processus, que le véhicule
 * prédit a répondu à l'appui sur l'accélérateur.
 *
 * <p>La réponse se juge au déplacement <b>horizontal</b> seul (amendement A76) : au tick qui suit l'appui, la conduite
 * avance le véhicule de 0,5 à 0,6 mm, quand le réveil d'un véhicule endormi le soulève de 1,9 mm sans que l'entrée y
 * soit pour rien. Au repos, la position horizontale prédite bouge de 0,1 mm au plus.
 */
public final class ReponsePredite {

    /** La réponse attendue, en ticks après l'appui : le pas même de l'appui, visible au suivant. */
    public static final int TICKS_MAX = 1;

    /**
     * La réponse attendue d'un marcheur dont la commande se lit à une source de la definition : les sources lisent l'état
     * du début du tick (ADR-173 D1), le serveur ne voit l'appui qu'un tick plus tard, et le monde prédit fait comme lui
     * (A335). C'est encore avant l'aller-retour, que le verdict écrit.
     */
    public static final int TICKS_MAX_PAR_SOURCE = TICKS_MAX + 1;

    /**
     * La réponse attendue d'une hélice menée par un arbre ({@code drive: shaft}) : au pas de l'appui, le moteur lance l'arbre ;
     * l'hélice ne pousse qu'au pas suivant, de la vitesse que l'arbre a prise. Le serveur fait de même, et l'essai le vérifie
     * aux mêmes pas (le sous-marin d'exemple, relevé le 2026-12-25).
     */
    public static final int TICKS_MAX_PAR_ARBRE = TICKS_MAX + 1;

    /** Le déplacement horizontal qui compte, en blocs : au-dessus du bruit au repos, sous la réponse d'un tick. */
    public static final double SEUIL_M = 0.00025;

    /**
     * Le seuil d'un engin sans roue, en blocs le long de l'axe de son propulseur (ADR-204, tranche 5). La luge d'exemple sur la glace,
     * au tick qui suit l'appui : son propulseur n'a fait que trois pas de sa réponse de 0,4 s, et le frottement retient
     * presque toute cette poussée — 0,09 à 0,11 mm relevés le 2026-12-13, sous le seuil d'un véhicule à roues.
     */
    public static final double SEUIL_POUSSEE_M = 0.00004;

    /**
     * Le déplacement qui dit un engin dégagé de ce qui le retenait, en blocs le long de sa poussée. L'hélicoptère d'exemple,
     * posé, relevé le 2026-12-24 : son patin se soulage de 0,3 mm au plus tant que le rotor porte moins que son poids, puis
     * il monte de 5 à 13 mm au quatorzième pas, au serveur comme dans le monde prédit.
     */
    public static final double SEUIL_DEGAGE_M = 0.005;

    /** L'écart admis entre le pas où l'engin se dégage dans le monde prédit et celui du serveur, à la même entrée. */
    public static final int PAS_D_ECART = 1;

    /** Les pas qui suivent l'appui où les deux mondes d'un engin déjà en mouvement se comparent : une seconde. */
    public static final int PAS_COMPARES = 20;

    /** Les acquittements qu'il faut parmi eux pour juger. */
    public static final int PAS_COMPARES_MIN = 10;

    private ReponsePredite() {}

    /**
     * {@return la position du serveur au pas {@code sequence}, {@code recu} s'il ne l'a pas acquitté} Le dernier état reçu ne la
     * donne pas pour un engin qui bouge : il est vieux de l'aller-retour, cinq à onze pas à 100 ms par sens, et l'eau
     * déplace l'engin de plusieurs centimètres entre-temps (amendement A390). Un engin endormi, lui, ne reçoit aucune correction
     * avant que l'appui ne le réveille : son dernier état reçu est encore sa place.
     *
     * @param acquittements dans l'ordre d'arrivée : tick du client, séquence, position prédite x, y, z, position du serveur x, y, z
     * @param sequence la séquence du pas cherché
     * @param recu la position du dernier état reçu à l'appui
     */
    public static double[] auServeur(java.util.List<double[]> acquittements, long sequence, double[] recu) {
        for (double[] a : acquittements) {
            if ((long) a[1] == sequence) {
                return new double[] {a[5], a[6], a[7]};
            }
        }
        return recu;
    }

    /**
     * {@return si l'engin avançait ou reculait déjà le long de sa poussée avant l'appui, de plus que la réponse demandée} Un
     * engin que l'eau balance : son déplacement au pas suivant dit la phase du balancement, pas la poussée.
     *
     * @param repos la position prédite à chacun des ticks qui précèdent l'appui, dans l'ordre : un tick seul ne suffit pas, le
     *     monde prédit n'avance pas à celui où la cadence retient une entrée
     * @param axe l'axe du propulseur au monde à l'appui, unitaire
     */
    public static boolean bougeDeja(java.util.List<double[]> repos, double[] axe) {
        for (int i = 1; i < repos.size(); i++) {
            if (Math.abs(selonLAxe(repos.get(i - 1), repos.get(i), axe)) >= SEUIL_POUSSEE_M) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return l'écart de position des deux mondes, au même pas, à chaque pas acquitté de la seconde qui suit l'appui, en blocs}
     *
     * @param acquittements comme {@link #auServeur}
     * @param sequenceAppui la séquence de l'appui
     */
    public static double[] ecartsApresAppui(java.util.List<double[]> acquittements, long sequenceAppui) {
        return acquittements.stream().filter(a -> a[1] >= sequenceAppui && a[1] <= sequenceAppui + PAS_COMPARES)
                .mapToDouble(a -> Math.sqrt(Math.pow(a[2] - a[5], 2) + Math.pow(a[3] - a[6], 2) + Math.pow(a[4] - a[7], 2)))
                .toArray();
    }

    /** {@return le neuvième décile d'écarts, infini sans assez de relevés} */
    public static double p90(double[] ecarts) {
        if (ecarts.length < PAS_COMPARES_MIN) {
            return Double.POSITIVE_INFINITY;
        }
        double[] tries = ecarts.clone();
        java.util.Arrays.sort(tries);
        return tries[Math.min(tries.length - 1, tries.length * 9 / 10)];
    }

    /**
     * {@return si un engin déjà en mouvement a répondu ({@link #bougeDeja})} Son propulseur est monté au monde prédit dans les
     * ticks admis, avant que le serveur ait pu le dire, et la seconde qui suit est celle du serveur au même pas : une entrée
     * prédite un seul pas trop tard, ou une poussée absente, écarte les deux mondes de plus que le seuil en quelques pas.
     *
     * @param montee les ticks entre l'appui et la montée du niveau prédit du premier propulseur, -1 sans
     * @param ticksMax les ticks admis
     * @param ecarts {@link #ecartsApresAppui}
     * @param avance les ticks du client entre cette montée et l'arrivée du pas de l'appui, acquitté par le serveur
     */
    public static boolean aReponduEnMouvement(int montee, int ticksMax, double[] ecarts, int avance) {
        return montee >= 0 && montee <= ticksMax && avance > 0 && p90(ecarts) <= SEUIL_POUSSEE_M;
    }

    /**
     * {@return si un engin sans roue a répondu} Son premier propulseur est prédit allumé, et lui a avancé le long de l'axe
     * de ce propulseur, la seule direction que la poussée produit : ni le rebond d'un réveil ni un glissement de côté n'en
     * font une réponse.
     *
     * @param appui la position prédite au tick de l'appui : x, y, z, en blocs
     * @param pose la position prédite à un tick d'après
     * @param axe l'axe du propulseur au monde à l'appui, unitaire : -Z du modèle pour un canot, +Y pour un rotor
     * @param niveau le niveau prédit du premier propulseur à ce tick
     */
    public static boolean aPousse(double[] appui, double[] pose, double[] axe, float niveau) {
        return niveau > 0 && selonLAxe(appui, pose, axe) >= SEUIL_POUSSEE_M;
    }

    /** {@return le déplacement d'une position à l'autre le long d'un axe unitaire, en blocs} */
    public static double selonLAxe(double[] appui, double[] pose, double[] axe) {
        return (pose[0] - appui[0]) * axe[0] + (pose[1] - appui[1]) * axe[1] + (pose[2] - appui[2]) * axe[2];
    }

    /**
     * {@return le premier pas où l'engin s'est dégagé le long de sa poussée, -1 s'il ne l'a pas fait}
     *
     * @param appui sa position au pas d'avant l'appui
     * @param pas à chaque pas, dans l'ordre : son rang depuis l'appui, puis la position x, y, z qu'il laisse
     * @param axe l'axe du propulseur au monde à l'appui, unitaire
     */
    public static int pasDegage(double[] appui, java.util.List<double[]> pas, double[] axe) {
        for (double[] p : pas) {
            if (p[0] >= 0 && selonLAxe(appui, new double[] {p[1], p[2], p[3]}, axe) >= SEUIL_DEGAGE_M) {
                return (int) p[0];
            }
        }
        return -1;
    }

    /**
     * {@return si un engin que sa poussée ne libère pas au premier pas a répondu} — un hélicoptère posé, dont le rotor
     * monte en régime avant de porter son poids. Aucun monde ne le déplace au pas de l'appui : sa réponse est celle de son
     * propulseur, prédit allumé au tick qui suit, et son départ se juge contre celui du serveur à la même entrée. Une
     * entrée prédite en retard, un niveau de propulseur mal repris le décaleraient d'autant de pas.
     *
     * @param niveau le niveau prédit du premier propulseur au tick qui suit l'appui, au suivant pour une hélice que mène un
     *     arbre ({@link #TICKS_MAX_PAR_ARBRE})
     * @param serveurRetenu vrai si l'engin du serveur n'a pas répondu non plus au pas qui suit l'appui
     * @param predit le pas où l'engin prédit s'est dégagé, -1 sans
     * @param serveur celui de l'engin du serveur, -1 sans
     * @param avance les ticks du client entre le départ prédit et l'arrivée de celui du serveur
     */
    public static boolean aReponduRetenu(float niveau, boolean serveurRetenu, int predit, int serveur, int avance) {
        return niveau > 0 && serveurRetenu && predit >= 0 && serveur >= 0 && Math.abs(predit - serveur) <= PAS_D_ECART
                && avance > 0;
    }

    /**
     * {@return si un engin sur rails a répondu} Ses bogies le tirent, sans roue ni propulseur : il a avancé vers son avant,
     * d'autant qu'on en demande à un véhicule à roues.
     *
     * @param appui la position prédite au tick de l'appui : x, y, z, en blocs
     * @param pose la position prédite à un tick d'après
     * @param rotation l'orientation à l'appui
     */
    public static boolean aAvance(double[] appui, double[] pose, float[] rotation) {
        return selonLAvant(appui, pose, rotation) >= SEUIL_M;
    }

    /** {@return le déplacement d'une position à l'autre le long de l'avant horizontal de l'engin, en blocs} */
    public static double selonLAvant(double[] appui, double[] pose, float[] rotation) {
        double x = rotation[0];
        double y = rotation[1];
        double z = rotation[2];
        double w = rotation[3];
        // -Z tourné par le quaternion, ramené au plan horizontal.
        double avantX = -2.0 * (x * z + w * y);
        double avantZ = -(1.0 - 2.0 * (x * x + y * y));
        double norme = Math.hypot(avantX, avantZ);
        return norme < 1e-6 ? 0.0 : ((pose[0] - appui[0]) * avantX + (pose[2] - appui[2]) * avantZ) / norme;
    }

    /**
     * {@return si le véhicule a répondu, d'après sa position prédite à l'appui et celle d'un tick d'après}
     *
     * @param appui la position prédite au tick de l'appui : x, y, z, en blocs
     * @param pose la position prédite à un tick d'après
     */
    public static boolean aRepondu(double[] appui, double[] pose) {
        return horizontal(appui, pose) >= SEUIL_M;
    }

    /** {@return le déplacement horizontal d'une position à l'autre, en blocs} */
    public static double horizontal(double[] appui, double[] pose) {
        return Math.hypot(pose[0] - appui[0], pose[2] - appui[2]);
    }
}
