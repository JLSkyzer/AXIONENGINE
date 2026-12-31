package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.forge.client.ClientPrediction;
import dev.axion.net.Interpolation;
import dev.axion.net.Prediction;
import dev.axion.physics.BodyState;
import dev.axion.physics.PredictedWorld;
import dev.axion.physics.SimCommandStream;
import dev.axion.seat.VehicleInput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ADR-168, l'essai à deux processus de la prédiction (décision de Killian du 2026-11-13) : un vrai serveur dédié, un
 * vrai client qui conduit par ses touches, une latence injectée par un {@link RelaisLatence}. Inerte sans ses
 * propriétés ; le contenu de développement ne part jamais dans le mod livré.
 *
 * <ul>
 *   <li>Le serveur ({@code runServer}), sous {@code AXION_ESSAI_PREDICTION=1}, pose un sol de pierre en altitude, y
 *       amène le premier joueur, pose le véhicule de test et l'assoit au volant. Il s'arrête quand ce joueur part, ou
 *       au bout de {@link #DUREE_SERVEUR_S} secondes.</li>
 *   <li>Avec un levier ({@code prediction.py --levier}, ADR-208), le client ne touche pas à l'accélérateur : il monte la
 *       manette des gaz de {@code axion:test/vehicule_levier} à la commande 1, la lâche, la redescend à la commande 2, et
 *       juge que sa prédiction n'a jamais été démentie (verdict {@code LEVIER}).</li>
 *   <li>Le client ({@code runEssaiClientPrediction}), sous {@code -Daxion.essai.prediction=<délai d'un sens, ms>},
 *       se connecte par le relais. Assis et prédit, il attend, accélère, braque, relâche, en notant à chaque tick la
 *       pose prédite et la pose interpolée. Puis il mesure au banc le rejeu de 64 ticks (ADR-168 D10), écrit son
 *       rapport ({@code rapport-prediction.txt}, {@code trajectoire-prediction.csv}) et s'arrête.</li>
 * </ul>
 */
public final class EssaiPrediction {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION essai");

    /** Vrai pour le serveur de l'essai. */
    private static final boolean SERVEUR = "1".equals(System.getenv("AXION_ESSAI_PREDICTION"));

    /** Le délai d'un sens du relais, en millisecondes, pour le client de l'essai ; -1 hors de l'essai. */
    private static final long DELAI_MS = Long.getLong("axion.essai.prediction", -1L);

    /**
     * Vrai pour la connexion seule : le client se connecte, dit en combien de tentatives, et s'arrête dès qu'il est en
     * jeu — l'échantillon du défaut ouvert de la connexion (ADR-168, précision 6c-B), en une minute et demie.
     */
    private static final boolean CONNEXION_SEULE = Boolean.getBoolean("axion.essai.connexion_seule");

    /** Le temps laissé à l'essai, au-delà duquel le serveur s'arrête. */
    static final int DUREE_SERVEUR_S = 300;

    /** L'adresse du serveur de {@code runServer}. */
    private static final String HOTE = "127.0.0.1";
    private static final int PORT = 25599;

    /** Le port du relais, chez le client. */
    private static final int PORT_RELAIS = 25600;

    /**
     * CAP-107, ADR-211 D9 : sous {@code AXION_ESSAI_VITESSE=<m/s>}, le serveur force à cette valeur, par l'API (cause
     * {@code axion:essai}), la vitesse maximale du véhicule de l'essai, relève au besoin le plafond de la dimension, et relève
     * à chaque tick ce que coûte le terrain devant l'engin. Le client, sous {@code -Daxion.essai.vitesse=<m/s>}
     * ({@code -PessaiVitesse}), le conduit tout droit, l'accélérateur à fond, jusqu'à cette vitesse, l'y tient
     * {@link Client#VITESSE_TENUE_TICKS} ticks puis lâche : verdict {@code VITESSE}. Le véhicule est
     * {@code axion:test/engin_rapide}, sans pesanteur et sans roue, posé sur le haut du monde : la mesure juge la vitesse, la
     * prédiction et le terrain, pas la portance. 0 : rien de tout cela.
     */
    private static final double VITESSE = Double.parseDouble(System.getenv().getOrDefault("AXION_ESSAI_VITESSE", "0"));
    private static final double VITESSE_CLIENT = Double.parseDouble(System.getProperty("axion.essai.vitesse", "0"));

    /** {@return vrai si ce processus relève le chemin des chunks d'un vol rapide (CAP-107)} */
    static boolean suitLesChunks() {
        return VITESSE > 0 || VITESSE_CLIENT > 0;
    }

    /**
     * Sous {@code AXION_ESSAI_TERRAIN_GENERE=1} (avec la vitesse), le serveur génère d'abord tout le couloir que l'engin va
     * parcourir, avant d'y asseoir le conducteur : la mesure sépare alors la prédiction à cette vitesse de la génération du
     * terrain neuf. Sans, le terrain se génère au fil du vol, comme pour un joueur.
     */
    private static final boolean TERRAIN_GENERE = System.getenv("AXION_ESSAI_TERRAIN_GENERE") != null
            && !System.getenv("AXION_ESSAI_TERRAIN_GENERE").isEmpty();
    /**
     * {@code AXION_ESSAI_TERRAIN_GENERE=2} (prediction.py --terrain-charge) : en plus, le couloir reste chargé du début à la fin
     * (un billet de chunk plein par chunk, jamais retiré), si bien que le serveur n'a ni à le lire sur disque ni à le générer
     * pendant le vol : ce qui reste à la prédiction est ce que le client reçoit du serveur à cette vitesse.
     */
    private static final boolean TERRAIN_CHARGE = "2".equals(System.getenv("AXION_ESSAI_TERRAIN_GENERE"));

    /**
     * Le sol : seize blocs de large, cent soixante-seize de long vers -Z, à cette hauteur. Sous une vitesse (CAP-107), le haut
     * du monde : le relief naturel est à plus de 150 blocs dessous.
     */
    private static final int SOL_Y = VITESSE > 0 || VITESSE_CLIENT > 0 ? 290 : 200;
    /**
     * ADR-207 tranche 5 : sous {@code AXION_ESSAI_LONGUE=<blocs>}, la piste est assez longue pour une conduite droite d'au
     * moins {@code <blocs>} moins 250 blocs — au-delà de 1 024, le monde du serveur et le monde prédit du client se
     * rebasent en route (R-462). Sans virage ni obstacle sur la trajectoire ; le véhicule freine à l'arrivée. Les deux
     * processus lisent la même variable.
     */
    private static final int LONGUE = Integer.parseInt(System.getenv().getOrDefault("AXION_ESSAI_LONGUE", "0"));
    private static final int SOL_LONGUEUR = Math.max(176, LONGUE);
    /**
     * ADR-207 tranche 5 : sous {@code AXION_ESSAI_ELOIGNE=1}, le serveur pose, à {@link #DISTANCE_ELOIGNE} blocs à l'est de
     * la piste, un second véhicule et un joueur simulé à son volant : deux joueurs éloignés, deux grappes de simulation sur un
     * vrai serveur dédié, pendant que le client conduit. Le serveur dit {@code /axion dimension} dans son journal.
     */
    private static final boolean ELOIGNE = "1".equals(System.getenv("AXION_ESSAI_ELOIGNE"));
    private static final int DISTANCE_ELOIGNE = 100_000;
    private static final int SOL_LARGEUR = 16;
    /**
     * ADR-207 tranche 3 : le décalage en x de toute la piste, en blocs (un multiple de 16), sous {@code AXION_ESSAI_LOIN}.
     * À 1 000 000, le même essai se joue loin de l'origine : le serveur et le client y rebasent leurs mondes, et les
     * corrections, les rejeux et les égalités se comparent à ceux d'une piste posée à l'origine. Les deux processus lisent
     * la même variable.
     */
    private static final int LOIN = Integer.parseInt(System.getenv().getOrDefault("AXION_ESSAI_LOIN", "0"));

    /** Le véhicule de l'essai : il avance vers son -Z, de l'extrémité du sol. */
    private static final String VEHICULE = System.getenv().getOrDefault("AXION_ESSAI_VEHICULE", "axion:test/vehicule");

    /** Le siège où le serveur assoit le conducteur : celui que la definition du véhicule nomme. */
    private static final String SIEGE = System.getenv().getOrDefault("AXION_ESSAI_SIEGE", "conducteur");

    /**
     * ADR-204 : sous {@code AXION_ESSAI_GLACE=1}, toute la piste est en glace tassée — un engin sans roue y glisse, où la
     * pierre le retiendrait — et l'obstacle est garé de côté : la tuyère l'y mènerait de face avant le virage.
     */
    private static final boolean GLACE = "1".equals(System.getenv("AXION_ESSAI_GLACE"));

    /**
     * ADR-213, tranche 5 : sous {@code AXION_ESSAI_EAU=1}, la piste est un canal de {@link #PROFONDEUR_EAU} blocs d'eau,
     * sa surface au niveau du sol, entre des berges de pierre ; le véhicule et l'obstacle, garé de côté, y flottent. Le
     * client qui prédit construit l'eau de ses tuiles par le même code que le serveur.
     */
    private static final boolean EAU = "1".equals(System.getenv("AXION_ESSAI_EAU"));
    private static final int PROFONDEUR_EAU = 4;

    /**
     * ADR-204 D7 : sous {@code -Daxion.essai.forces}, le client juge les forces des contrôleurs qu'il prédit (verdict
     * {@code FORCES}) ; le serveur les attache sous {@code AXION_ESSAI_CONTROLEUR=axion:test/zigzag}.
     */
    private static final boolean FORCES_CLIENT = Boolean.getBoolean("axion.essai.forces");

    /**
     * La variable que le client bascule par sa commande liée, au tick {@link Client#BASCULE} (ADR-168 D6, 6d-2) : le
     * rapport dit au bout de combien de ticks la prédiction l'a vue, puis le serveur. Vide : aucune bascule.
     */
    private static final String BASCULER = System.getProperty("axion.essai.basculer", "");

    /**
     * ADR-217 D7 : sous {@code AXION_ESSAI_CHARGE=<kg>}, le serveur pose cette masse sur la première charge portée de la
     * definition, avant que le conducteur ne monte, puis en ôte la moitié {@link #AVANT_LE_GEL} ticks après
     * l'accélérateur ; sous {@code -Daxion.essai.charge=<kg>}, le client juge que son monde prédit pèse la même (verdict
     * {@code CHARGE}). 0 : aucune.
     */
    private static final double CHARGE = Double.parseDouble(System.getenv().getOrDefault("AXION_ESSAI_CHARGE", "0"));
    private static final double CHARGE_CLIENT = Double.parseDouble(System.getProperty("axion.essai.charge", "0"));

    /** Le contrôleur que le serveur attache au véhicule de l'essai (ADR-168 D6, 6d-4) ; vide : aucun. */
    private static final String CONTROLEUR = System.getenv().getOrDefault("AXION_ESSAI_CONTROLEUR", "");

    /**
     * ADR-171, 8e5 : sous {@code AXION_ESSAI_REMORQUE=1}, le serveur attelle à la corde une remorque derrière le
     * véhicule ({@code axion:test/remorque}, socket {@code attelage} des deux côtés) ; le client prédit l'ensemble, et son
     * rapport dit ce que les corrections en ont porté. Le véhicule doit alors avoir un socket {@code attelage} :
     * {@code AXION_ESSAI_VEHICULE=axion:test/remorqueuse}.
     */
    private static final boolean REMORQUE = "1".equals(System.getenv("AXION_ESSAI_REMORQUE"));
    /** La remorque attelée ; une luge à socket {@code attelage} pour l'ensemble sans roue (ADR-204, CAP-37). */
    private static final String DEFINITION_REMORQUEE =
            System.getenv().getOrDefault("AXION_ESSAI_REMORQUE_DEFINITION", "axion:test/remorque");
    /** Le client juge que son monde prédit a porté l'ensemble entier (verdict {@code ENSEMBLE}). */
    private static final boolean REMORQUE_CLIENT = Boolean.getBoolean("axion.essai.remorque");
    /**
     * CAP-102, ADR-229 : sous {@code AXION_ESSAI_CITERNE=1}, la remorque est une citerne qui verse dans la réserve du
     * véhicule par l'attelage ; le serveur ne laisse à celle-ci que {@link #RESERVE_AU_DEPART} unités, pour que ça coule
     * pendant toute la conduite. Le client, sous {@code -Daxion.essai.citerne}, juge que son monde prédit verse comme le
     * serveur (verdict {@code ALIMENTATION}).
     */
    private static final boolean CITERNE = "1".equals(System.getenv("AXION_ESSAI_CITERNE"));
    private static final boolean CITERNE_CLIENT = Boolean.getBoolean("axion.essai.citerne");
    private static final double RESERVE_AU_DEPART = 5.0;

    /**
     * ADR-180, l'essai à deux processus sur un sol à deux matériaux : sous {@code AXION_ESSAI_SOL_MIXTE=1}, la moitié
     * gauche de la piste est en glace tassée un tronçon de huit blocs sur deux ; les roues gauches y passent, les droites
     * restent sur la pierre. Le rapport dit combien de sections de la piste le client coupe à plusieurs matériaux.
     */
    private static final boolean SOL_MIXTE = "1".equals(System.getenv("AXION_ESSAI_SOL_MIXTE"));

    /**
     * ADR-175 D5, ADR-168 : sous {@code AXION_ESSAI_RECHARGE=1}, le serveur recharge les definitions pendant que le
     * client conduit — la sienne, remplacée par {@link #REMPLACEE} deux fois plus lourde ; le client, sous
     * {@code -Daxion.essai.recharge}, juge ce qu'il en suit (verdict {@code RECHARGE}).
     */
    private static final boolean RECHARGE = "1".equals(System.getenv("AXION_ESSAI_RECHARGE"));
    private static final boolean RECHARGE_CLIENT = Boolean.getBoolean("axion.essai.recharge");
    /** Le serveur fige le véhicule en pleine conduite, puis le rend (ADR-183 D3). */
    private static final boolean GEL = "1".equals(System.getenv("AXION_ESSAI_GEL"));
    /** Le client juge ce gel. */
    private static final boolean GEL_CLIENT = Boolean.getBoolean("axion.essai.gel");
    /**
     * ADR-189 : sous {@code AXION_ESSAI_ECHELLE=<facteur>}, le serveur change l'échelle du véhicule en pleine conduite, à
     * {@link #AVANT_LE_GEL} ticks du premier accélérateur ; le client, sous {@code -Daxion.essai.echelle=<facteur>}, juge
     * ce qu'il en suit (verdict {@code ECHELLE}).
     */
    private static final double ECHELLE = Double.parseDouble(System.getenv().getOrDefault("AXION_ESSAI_ECHELLE", "0"));
    private static final double ECHELLE_CLIENT = Double.parseDouble(System.getProperty("axion.essai.echelle", "0"));

    /**
     * ADR-207 D5 : sous {@code AXION_ESSAI_DISTANCES=<facteur>}, le serveur donne au véhicule cette échelle des distances,
     * entière dès {@link #DISTANCES_LOIN} blocs de tout ; le client, sous {@code -Daxion.essai.distances=<facteur>}, juge que
     * son monde prédit la suit (verdict {@code DISTANCES}). Un engin qui quitte le sol y est nécessaire.
     */
    private static final double DISTANCES = Double.parseDouble(System.getenv().getOrDefault("AXION_ESSAI_DISTANCES", "0"));
    private static final double DISTANCES_CLIENT = Double.parseDouble(System.getProperty("axion.essai.distances", "0"));
    private static final double DISTANCES_PRES = 1.0;
    private static final double DISTANCES_LOIN = 4.0;
    /** Ticks de conduite avant le gel ou la téléportation, et durée du gel. */
    private static final int AVANT_LE_GEL = 40;
    private static final int GELE = 60;
    /** Le serveur téléporte le véhicule conduit hors de la portée de chargement (ADR-183 D2). */
    private static final boolean TP = "1".equals(System.getenv("AXION_ESSAI_TP"));
    /** Le client juge cette téléportation. */
    private static final boolean TP_CLIENT = Boolean.getBoolean("axion.essai.tp");
    /** Le décalage en x de la piste d'arrivée, en blocs : au-delà de la portée de chargement du départ. */
    private static final int DECALAGE_TP = 640;
    private static final String REMPLACEE = "axion:test/vehicule_remplace";
    /**
     * A415, ADR-240 : sous {@code AXION_ESSAI_CHOC=1}, le serveur dresse un mur de pierre devant le véhicule en pleine conduite,
     * à {@link #AVANT_LE_MUR} ticks du premier accélérateur ; le client distant, sous {@code -Daxion.essai.choc}, juge que la
     * bosse que le serveur calcule arrive jusqu'à son rendu (verdict {@code CHOC}).
     */
    private static final boolean CHOC = "1".equals(System.getenv("AXION_ESSAI_CHOC"));
    private static final boolean CHOC_CLIENT = Boolean.getBoolean("axion.essai.choc");
    private static final int AVANT_LE_MUR = 50;
    /** Le mur se dresse à une seconde de route, plus la demi-longueur du véhicule : le client le reçoit avant de le heurter. */
    private static final double DEMI_LONGUEUR = 3.0;
    /** Le creux, en mètres, qu'un choc frontal doit laisser pour se voir. */
    private static final double CREUX_VISIBLE = 0.02;

    /**
     * CAP-14 : sous {@code AXION_ESSAI_PASSAGER=1}, un joueur simulé se tient sur le toit du véhicule pendant que le client
     * conduit ; sous {@code AXION_ESSAI_PASSAGER=temoin}, personne — la même piste, pour comparer. Obstacle garé de côté
     * dans les deux, pour que rien d'autre ne diffère. Le client, sous {@code -Daxion.essai.passager}, juge à quelle vitesse
     * le monde prédit pose le proxy du passager (verdict {@code PASSAGER}).
     */
    private static final String PASSAGER = System.getenv().getOrDefault("AXION_ESSAI_PASSAGER", "");
    private static final boolean PASSAGER_CLIENT = Boolean.getBoolean("axion.essai.passager");
    /** La conduite attend une prédiction qui tient, avec le passager comme avec son témoin. */
    private static final boolean ATTENTE_STABLE = Boolean.getBoolean("axion.essai.attente_stable");
    /**
     * Le témoin de l'appui à tick fixe : {@code axion.essai.appui_fixe}, posé par {@code -PessaiAppuiFixe}. Sans lui,
     * l'appui attend un client prêt ({@code clientPret}) ; avec lui, il tombe au tick {@link #ATTENTE} quoi qu'il arrive.
     */
    private static final boolean APPUI_FIXE = Boolean.getBoolean("axion.essai.appui_fixe");
    /**
     * Ce qu'une machine chargée fait au client à sa connexion, rejoué à coup sûr juste avant l'appui : il se fige
     * {@code axion.essai.calage} millisecondes, ou un écran reste ouvert {@code axion.essai.ecran} ticks. 0 : rien.
     */
    private static final int CALAGE_FORCE_MS = Integer.getInteger("axion.essai.calage", 0);
    private static final int ECRAN_FORCE = Integer.getInteger("axion.essai.ecran", 0);
    /**
     * CAP-33 : sous {@code AXION_ESSAI_REGARD=1}, un second client ({@link RegardDeReliure}, {@code Observateur}) regarde
     * le conducteur en spectateur ; le serveur l'attend avant de poser la piste, et le place à côté du véhicule.
     */
    private static final boolean REGARD = "1".equals(System.getenv("AXION_ESSAI_REGARD"));
    private static final String NOM_DU_REGARD = "Observateur";
    /** La vitesse, en m/s, au-delà de laquelle un proxy resté immobile se distingue d'un proxy porté. */
    private static final double VITESSE_JUGEE = 4.0;
    /** L'écart de vitesse accepté entre le proxy et le véhicule : le toit tourne autour de l'origine du corps. */
    private static final double ECART_PROXY_MAX = 1.5;

    /** Les rapports passés avant d'accélérer : la première d'une boîte manuelle, qui part au neutre. */
    private static final int RAPPORTS = Integer.getInteger("axion.essai.rapports", 0);

    /** La gigue du relais : de 0 à tant de millisecondes de plus par morceau, au hasard (ADR-168, 6e). */
    private static final long GIGUE_MS = Long.getLong("axion.essai.gigue", 0L);

    /** Les secondes où le conducteur reste assis après la conduite : la cadence des entrées sur la durée (6e). */
    private static final int PROLONGER_S = Integer.getInteger("axion.essai.prolonger", 0);

    /**
     * Vrai pour filmer l'essai (recette de {@code D:\BDC}, {@link Tournage}) : le véhicule prédit vu de derrière, à 60
     * images par seconde, les compteurs de la prédiction au bandeau ; {@code tools/film/encoder.py} assemble le MP4.
     */
    private static final boolean FILM = Boolean.getBoolean("axion.essai.film");

    /** ADR-176 D5 : sous {@code AXION_ESSAI_PLUIE=1}, le serveur fait pleuvoir sur la piste. */
    private static final boolean PLUIE = "1".equals(System.getenv("AXION_ESSAI_PLUIE"));

    /** Vrai pour le serveur d'un essai filmé : par temps clair ({@code AXION_ESSAI_FILM=1}). */
    private static final boolean FILM_SERVEUR = "1".equals(System.getenv("AXION_ESSAI_FILM"));

    /** La distance de l'obstacle devant le véhicule, en blocs : atteint en virant, vers le tick 127. */
    private static final double OBSTACLE = 23.0;

    /** Le premier handle des proxies du banc : loin de tout id d'entité de l'essai. */
    private static final int PROXY_BANC = 1_000_000;

    /** Rejeux mesurés au banc, après dix d'échauffement. */
    private static final int REJEUX = 100;

    /**
     * ADR-208, tranche 3 : sous {@code -Daxion.essai.levier}, le client conduit à la manette des gaz et juge ce qu'il en
     * prédit (verdict {@code LEVIER}) ; le serveur, sous {@code AXION_ESSAI_LEVIER=1}, gare l'obstacle de côté.
     */
    private static final boolean LEVIER = "1".equals(System.getenv("AXION_ESSAI_LEVIER"));
    /**
     * ADR-208, tranche 4 : sous {@code -Daxion.essai.souris}, le levier de {@code axion:test/vehicule_souris} se mène à
     * la souris (verdict {@code SOURIS}) ; la conduite et le serveur sont ceux de l'essai à levier.
     */
    private static final boolean SOURIS_CLIENT = Boolean.getBoolean("axion.essai.souris");
    /**
     * ADR-216 : sous {@code -Daxion.essai.bras}, les deux touches mènent la flèche d'une pelleteuse, dont la variable commande un
     * servo : le client prédit la variable et le joint, et juge les deux (verdicts {@code LEVIER} et {@code BRAS}).
     */
    private static final boolean BRAS_CLIENT = Boolean.getBoolean("axion.essai.bras");
    private static final boolean LEVIER_CLIENT = Boolean.getBoolean("axion.essai.levier") || SOURIS_CLIENT || BRAS_CLIENT;
    /** La variable qui tient la position de la manette : le nom de l'axe. */
    private static final String MANETTE = BRAS_CLIENT ? "fleche" : "gaz";
    /** Où la descente l'arrête : sa borne basse. */
    private static final double MANETTE_BASSE = BRAS_CLIENT ? -0.1 : 0.0;

    /**
     * ADR-218, le conducteur d'un engin sur rails : sous {@code AXION_ESSAI_RAILS=1}, l'obstacle est remplacé par une voie que
     * porte une autre assembly, sous le véhicule. Elle est à aiguillage, que le serveur tourne pendant la conduite, puis en
     * courbe, et finit par un frein. Au client sous {@code -Daxion.essai.rails}.
     */
    private static final boolean RAILS = "1".equals(System.getenv("AXION_ESSAI_RAILS"));
    private static final boolean RAILS_CLIENT = Boolean.getBoolean("axion.essai.rails");
    private static final String VOIE = "axion:test/rails/voie_aiguillage";
    /** Le dessus du rail au-dessus de l'origine de la voie, et la place du véhicule derrière cette origine. */
    private static final double DESSUS_DU_RAIL = 0.125;
    private static final double SUR_LA_VOIE = -2.0;
    /** Le tick de conduite où le serveur tourne l'aiguillage. */
    private static final int AIGUILLE_A = 10;

    /** Au-delà, un tick — serveur ou client — est parti en retard et se dit : un tick et demi. */
    private static final long TICK_LONG_NANOS = 75_000_000L;

    /** {@return le temps que ce processus a passé en ramasse-miettes depuis son départ, en millisecondes} */
    private static long ramasseMiettesMs() {
        long total = 0;
        for (java.lang.management.GarbageCollectorMXBean collecteur
                : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0L, collecteur.getCollectionTime());
        }
        return total;
    }

    /** Ajoute au relevé la durée du dernier appel de chaque contrôleur, en microsecondes, une fois par appel. */
    private static void releverLesControleurs(List<dev.axion.entity.ControllerRunner.Cost> couts,
            java.util.Map<String, StringBuilder> releves) {
        for (dev.axion.entity.ControllerRunner.Cost cout : couts) {
            Long vus = APPELS_VUS.put(cout.id(), cout.calls());
            if (vus == null || vus != cout.calls()) {
                releves.computeIfAbsent(cout.id(), id -> new StringBuilder())
                        .append(String.format(Locale.ROOT, " %.0f", cout.lastNanos() / 1e3));
            }
        }
    }

    private static final java.util.Map<String, Long> APPELS_VUS = new java.util.HashMap<>();

    private EssaiPrediction() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /** Le serveur : le sol, le véhicule, le conducteur ; puis l'arrêt. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
    public static final class Serveur {

        private static long debut;
        /** L'heure du tick précédent du serveur, pour mesurer ce que coûte un changement d'échelle en pleine conduite. */
        private static long dernierTick;
        private static ServerPlayer conducteur;
        private static ServerPlayer regard;
        private static AxionEntity vehicule;
        private static AxionEntity obstacle;
        private static AxionEntity remorque;
        private static dev.axion.forge.net.JoueurSimule passager;
        /** ADR-207 tranche 5 : le joueur simulé éloigné, son véhicule, s'il est assis, et les rapports de grappes dits. */
        private static dev.axion.forge.net.JoueurSimule eloigne;
        private static AxionEntity vehiculeEloigne;
        private static boolean eloigneAssis;
        private static int rapportsDeGrappes;
        private static boolean cordePosee;
        private static boolean assis;
        /** Les ticks où le conducteur a accéléré, avant le rechargement. */
        private static int conduit;
        /** Les ticks depuis le premier accélérateur du conducteur, pour le gel et la téléportation ; -1 avant. */
        private static int depuisLAccelerateur = -1;
        /** Les ticks de conduite sur rails, et ceux où un bogie avait quitté la voie. */
        private static int ticksSurRails;
        private static int ticksHorsVoie;

        /** CAP-107 : le début du tick en cours du serveur, en nanosecondes (0 avant le premier). */
        private static long debutDuTick;
        /** La génération du couloir que l'engin va parcourir (TERRAIN_GENERE) : la file des chunks, ce qui est parti, ce qui est fait. */
        private static boolean terrainPret;
        private static long[] couloir;
        private static int couloirParti;
        private static final java.util.ArrayDeque<Long> enVol = new java.util.ArrayDeque<>();
        private static final net.minecraft.server.level.TicketType<net.minecraft.world.level.ChunkPos> BILLET_COULOIR =
                net.minecraft.server.level.TicketType.create("axion_couloir",
                        java.util.Comparator.comparingLong(net.minecraft.world.level.ChunkPos::toLong));
        private static int couloirFait;
        private static long debutDuCouloir;
        private static long dernierRapportDuCouloir;
        /** Le relevé du vol rapide : la limite forcée, ce que le serveur a vu de la vitesse, du tick, du terrain devant. */
        private static boolean limiteForcee;
        private static double vitesseMaxServeur;
        private static int ticksTenusAuServeur;
        private static int ticksArretes;
        private static int ticksDeVol;
        private static int devantMin = Integer.MAX_VALUE;
        private static int devantMax;
        private static final int[] DISTANCES_DEVANT = {64, 128, 256, 512};
        private static final int[] devantManquant = new int[DISTANCES_DEVANT.length];
        private static final List<Double> travauxDeVol = new ArrayList<>();
        private static double pireDeLaSeconde;
        private static String limiteDite = "limite non lue";

        /** CAP-107 : les chunks demandés à la fois pour générer le couloir, et le temps au-delà duquel on s'arrête. */
        private static final int COULOIR_EN_VOL = 48;
        private static final int COULOIR_MAX_S = 360;
        /** Jusqu'où, devant l'engin, le serveur cherche où le terrain cesse d'être chargé, en blocs. */
        private static final int DEVANT_MAX = 640;
        /** L'accélération de {@code axion:test/engin_rapide} à fond, en m/s² : 12 000 N pour 160 kg. */
        private static final double ACCELERATION_ENGIN = 75.0;

        private Serveur() {}

        /**
         * {@link #AVANT_LE_GEL} ticks après le premier accélérateur, fige le véhicule {@link #GELE} ticks durant, ou le
         * téléporte sur la piste d'arrivée sans l'arrêter.
         */
        private static void perturber() {
            int siege = vehicule.seatOf(conducteur);
            if (depuisLAccelerateur < 0) {
                if (siege >= 0 && vehicule.seatInput(siege).throttle() > 0) {
                    depuisLAccelerateur = 0;
                }
                return;
            }
            depuisLAccelerateur++;
            if (ECHELLE > 0 && depuisLAccelerateur == AVANT_LE_GEL) {
                long avant = System.nanoTime();
                vehicule.setScale(ECHELLE);
                LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : échelle %.2f demandée en %.2f ms à %s, le"
                        + " conducteur est assis : %b", ECHELLE, (System.nanoTime() - avant) / 1e6, vehicule.position(),
                        vehicule.seatOf(conducteur) >= 0));
            }
            if (TP && depuisLAccelerateur == AVANT_LE_GEL) {
                Vec3 arrivee = vehicule.position().add(DECALAGE_TP, 0.5, 0.0);
                ForgeAxionApi.view(vehicule).teleport(new dev.axion.api.assembly.Transform(arrivee,
                        vehicule.orientation(), new Vec3(1, 1, 1)), false);
                LOGGER.info("[essai] serveur : véhicule téléporté en {}", arrivee);
            }
            if (CHARGE > 0 && depuisLAccelerateur == AVANT_LE_GEL) {
                charger(CHARGE / 2);
            }
            if (CHOC && depuisLAccelerateur == AVANT_LE_MUR) {
                dresserLeMur();
            } else if (CHOC && depuisLAccelerateur > AVANT_LE_MUR && depuisLAccelerateur % 10 == 0) {
                LOGGER.info("[essai] serveur : champ {}", empreinte(vehicule));
            }
            if (GEL && depuisLAccelerateur == AVANT_LE_GEL) {
                vehicule.setFrozen(true);
                LOGGER.info("[essai] serveur : véhicule figé à {}", vehicule.position());
            } else if (GEL && depuisLAccelerateur == AVANT_LE_GEL + GELE) {
                LOGGER.info("[essai] serveur : véhicule rendu au moteur à {}", vehicule.position());
                vehicule.setFrozen(false);
            }
        }

        /** Un mur de pierre en travers de la piste, à une seconde de route du véhicule. */
        private static void dresserLeMur() {
            net.minecraft.server.level.ServerLevel monde = (net.minecraft.server.level.ServerLevel) vehicule.level();
            double vitesse = ForgeAxionApi.view(vehicule).linearVelocity().length();
            int z = (int) Math.floor(vehicule.getZ() - DEMI_LONGUEUR - vitesse);
            for (int x = 0; x < SOL_LARGEUR; x++) {
                for (int y = SOL_Y + 1; y <= SOL_Y + 3; y++) {
                    for (int epaisseur = 0; epaisseur < 2; epaisseur++) {
                        monde.setBlockAndUpdate(new BlockPos(x + LOIN, y, z - epaisseur), Blocks.STONE_BRICKS.defaultBlockState());
                    }
                }
            }
            LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : mur dressé en z %d, véhicule en %.2f à %.2f m/s", z,
                    vehicule.getZ(), vitesse));
        }

        /** Pose cette masse sur la première charge que la definition du véhicule déclare (ADR-217 D7). */
        private static void charger(double kilogrammes) {
            dev.axion.api.assembly.Loads charges = ForgeAxionApi.view(vehicule).loads();
            String nom = charges.names().get(0);
            charges.set(nom, kilogrammes);
            LOGGER.info("[essai] serveur : charge « {} » à {} kg, sur {} au plus", nom, kilogrammes, charges.maxMass(nom));
        }

        /** Tourne l'aiguillage peu après l'accélérateur, et dit au journal l'état des bogies à chaque demi-seconde. */
        private static void menerSurLaVoie() {
            int siege = vehicule.seatOf(conducteur);
            if (ticksSurRails == 0 && (siege < 0 || vehicule.seatInput(siege).throttle() <= 0)) {
                return;
            }
            if (++ticksSurRails == AIGUILLE_A) {
                ForgeAxionApi.view(obstacle).variables().set("aiguille", 1);
                LOGGER.info("[essai] serveur : aiguillage tourné au tick de conduite {}", ticksSurRails);
            }
            List<dev.axion.physics.BogieReport> bogies = vehicule.bogieReports();
            if (bogies.size() != 2 || !bogies.stream().allMatch(b -> b != null && b.onTrack())) {
                ticksHorsVoie++;
            }
            if (ticksSurRails % 10 == 0 && bogies.size() == 2 && bogies.get(0) != null) {
                LOGGER.info(String.format(Locale.ROOT, "[essai] rails %d : hors voie %d tick(s), à (%.2f ; %.2f) de la voie, %.2f"
                        + " m/s, parcours %.2f, section %d", ticksSurRails, ticksHorsVoie, vehicule.getX() - obstacle.getX(),
                        vehicule.getZ() - obstacle.getZ(), bogies.get(0).speed(), bogies.get(0).travel(),
                        bogies.get(0).section()));
            }
        }

        /** Recharge les definitions : {@link #VEHICULE} disparaît, {@link #REMPLACEE} le remplace, deux fois plus lourde. */
        private static void poserLePassager(ServerLevel monde) {
            passager = dev.axion.forge.net.JoueurSimule.rejoindre(monde, "passager",
                    vehicule.position().add(0.0, 2.5, 0.0));
            passager.joueur().setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            passager.joueur().move(net.minecraft.world.entity.MoverType.SELF, new Vec3(0.0, -3.0, 0.0));
            LOGGER.info("[essai] passager posé sur le toit, porté {}", CarrySupports.of(passager.joueur()) != null);
        }

        /**
         * ADR-207 tranche 5 : un second joueur simulé, assis dans son propre véhicule à {@link #DISTANCE_ELOIGNE} blocs de la
         * piste. Le serveur dit {@code /axion dimension} toutes les cinq secondes dans son journal : la campagne y lit les deux
         * grappes.
         */
        private static void jouerLeLointain(MinecraftServer serveur, ServerLevel monde) {
            if (eloigne == null) {
                for (int x = 0; x < SOL_LARGEUR; x++) {
                    for (int z = 0; z < SOL_LARGEUR; z++) {
                        monde.setBlockAndUpdate(new BlockPos(x + LOIN + DISTANCE_ELOIGNE, SOL_Y, z),
                                Blocks.STONE.defaultBlockState());
                    }
                }
                vehiculeEloigne = AssembliesDeTest.poser(monde, VEHICULE,
                        new Vec3(LOIN + DISTANCE_ELOIGNE + 8.5, SOL_Y + 1.0, 8.0), new float[] {0f, 0f, 0f, 1f});
                eloigne = dev.axion.forge.net.JoueurSimule.rejoindre(monde, "eloigne",
                        new Vec3(LOIN + DISTANCE_ELOIGNE + 5.0, SOL_Y + 1.0, 8.0));
                LOGGER.info("[essai] joueur éloigné posé à {} blocs de la piste", DISTANCE_ELOIGNE);
                return;
            }
            if (eloigne.connecte()) {
                eloigne.tick();
            }
            if (!eloigneAssis && vehiculeEloigne.hasPhysicalBounds()
                    && vehiculeEloigne.reseat(eloigne.joueur(), SIEGE)) {
                eloigneAssis = true;
                LOGGER.info("[essai] le joueur éloigné est au volant de son véhicule");
            }
            if (eloigneAssis && serveur.getTickCount() % 100 == 0 && rapportsDeGrappes++ < 8) {
                serveur.getCommands().performPrefixedCommand(serveur.createCommandSourceStack(),
                        "axion dimension minecraft:overworld");
            }
        }

        /**
         * CAP-107 : génère, avant d'y asseoir le conducteur, tout le couloir que l'engin va parcourir (la piste, puis la ligne
         * droite vers -Z qu'il fait en accélérant et en tenant sa vitesse, sur la distance d'affichage de chaque côté). Les
         * chunks sont demandés par lots, au plus {@link #COULOIR_EN_VOL} à la fois, pour que le tick reste court : un tick de plus
         * de soixante secondes ferait tomber le serveur (chien de garde de Minecraft). La génération s'arrête au bout de
         * {@link #COULOIR_MAX_S} secondes ; ce qui n'est pas fait se dit au journal.
         */
        private static void genererLeCouloir(MinecraftServer serveur, ServerLevel monde) {
            long maintenant = System.nanoTime();
            if (couloir == null) {
                int rayon = serveur.getPlayerList().getViewDistance() + 1;
                double longueur = VITESSE * VITESSE / (2.0 * ACCELERATION_ENGIN) + VITESSE * (Client.VITESSE_TENUE_TICKS
                        + Client.RELACHE) / 20.0 + 250.0;
                int x0 = (int) Math.floor((LOIN + 8.5) / 16.0);
                int z0 = (int) Math.floor((SOL_LONGUEUR - 12.0) / 16.0);
                int colonnes = (int) Math.ceil(longueur / 16.0) + rayon;
                couloir = new long[colonnes * (2 * rayon + 1)];
                int n = 0;
                for (int rang = 0; rang < colonnes; rang++) {
                    for (int x = x0 - rayon; x <= x0 + rayon; x++) {
                        couloir[n++] = net.minecraft.world.level.ChunkPos.asLong(x, z0 - rang);
                    }
                }
                debutDuCouloir = maintenant;
                dernierRapportDuCouloir = maintenant;
                LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : génération du couloir de l'engin : %d chunks"
                        + " (%d colonnes de %d, %.0f blocs de vol prévus, distance d'affichage %d)", couloir.length,
                        colonnes, 2 * rayon + 1, longueur, rayon - 1));
            }
            // Un billet de chunk plein par chunk demandé, retiré dès que le chunk est chargé : le chunk est alors sauvegardé à son
            // déchargement, et le vol le retrouve généré. Rien ne bloque le tick (getChunkFuture, lui, attend le résultat).
            net.minecraft.server.level.ServerChunkCache cache = monde.getChunkSource();
            for (java.util.Iterator<Long> it = enVol.iterator(); it.hasNext();) {
                long chunk = it.next();
                net.minecraft.world.level.ChunkPos pos = new net.minecraft.world.level.ChunkPos(chunk);
                if (cache.getChunkNow(pos.x, pos.z) != null) {
                    if (!TERRAIN_CHARGE) {
                        cache.removeRegionTicket(BILLET_COULOIR, pos, 0, pos);
                    }
                    it.remove();
                    couloirFait++;
                }
            }
            while (enVol.size() < COULOIR_EN_VOL && couloirParti < couloir.length) {
                long chunk = couloir[couloirParti++];
                net.minecraft.world.level.ChunkPos pos = new net.minecraft.world.level.ChunkPos(chunk);
                cache.addRegionTicket(BILLET_COULOIR, pos, 0, pos);
                enVol.add(chunk);
            }
            double secondes = (maintenant - debutDuCouloir) / 1e9;
            boolean fini = couloirParti >= couloir.length && enVol.isEmpty();
            if (fini || secondes > COULOIR_MAX_S) {
                terrainPret = true;
                for (long chunk : enVol) {
                    net.minecraft.world.level.ChunkPos pos = new net.minecraft.world.level.ChunkPos(chunk);
                    cache.removeRegionTicket(BILLET_COULOIR, pos, 0, pos);
                }
                if (TERRAIN_CHARGE) {
                    LOGGER.info("[essai] serveur : le couloir reste chargé pendant tout le vol");
                }
                LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : couloir %s en %.1f s : %d chunks générés sur %d"
                        + " (%.1f par seconde), %d demandés sans réponse, %d jamais demandés", fini ? "généré" : "PARTIEL (délai)", secondes,
                        couloirFait, couloir.length, couloirFait / Math.max(secondes, 1e-3), enVol.size(),
                        couloir.length - couloirParti));
            } else if (maintenant - dernierRapportDuCouloir > 5_000_000_000L) {
                dernierRapportDuCouloir = maintenant;
                LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : couloir : %d chunks sur %d après %.0f s",
                        couloirFait, couloir.length, secondes));
            }
        }

        /**
         * CAP-107, après que le conducteur est assis : la vitesse maximale forcée par l'API, le plafond de la dimension relevé
         * s'il est plus bas, et ce que la composition en dit.
         */
        private static void forcerLaVitesse(ServerLevel monde) {
            dev.axion.api.physics.PhysicsService physique = dev.axion.api.AxionApi.get().physics();
            double plafond = physique.dimensionSpeedCap(monde).metresPerSecond();
            if (VITESSE > plafond) {
                physique.setDimensionSpeedCap(monde.dimension(), java.util.OptionalDouble.of(VITESSE));
            }
            ForgeAxionApi.view(vehicule).forceMaxSpeed("axion:essai", VITESSE);
            limiteForcee = true;
            dev.axion.api.physics.SpeedLimit limite = ForgeAxionApi.view(vehicule).speedLimit();
            limiteDite = String.format(Locale.ROOT, "%.1f m/s, source %s, plafond de la dimension %.1f m/s (%s)",
                    limite.metresPerSecond(), limite.source(), physique.dimensionSpeedCap(monde).metresPerSecond(),
                    physique.dimensionSpeedCap(monde).source());
            LOGGER.info("[essai] serveur : vitesse maximale forcée : {}", limiteDite);
        }

        /**
         * CAP-107 : à chaque tick de l'engin assis, relève la vitesse que le serveur lui donne, ce que le tick a coûté, et
         * jusqu'où le terrain est chargé devant lui ; à chaque seconde, le dit au journal.
         */
        private static void releverLaVitesse(MinecraftServer serveur, ServerLevel monde, double travailDuTick) {
            double vitesse = ForgeAxionApi.view(vehicule).linearVelocity().length();
            vitesseMaxServeur = Math.max(vitesseMaxServeur, vitesse);
            boolean tenu = vitesse >= 0.95 * VITESSE;
            ticksTenusAuServeur += tenu ? 1 : 0;
            // Ralenti : sous 95 % de V après l'avoir tenue, l'accélérateur tenu. Le lâcher de la fin y compte quelques ticks.
            ticksArretes += ticksTenusAuServeur > 0 && !tenu && vehicule.seatInput(
                    Math.max(0, vehicule.seatOf(conducteur))).throttle() > 0 ? 1 : 0;
            if (vitesse < 0.3 * VITESSE) {
                return;
            }
            ticksDeVol++;
            travauxDeVol.add(travailDuTick);
            pireDeLaSeconde = Math.max(pireDeLaSeconde, travailDuTick);
            int cx = (int) Math.floor(vehicule.getX() / 16.0);
            int devant = 0;
            for (int d = 16; d <= DEVANT_MAX; d += 16) {
                if (monde.getChunkSource().getChunkNow(cx, (int) Math.floor((vehicule.getZ() - d) / 16.0)) == null) {
                    break;
                }
                devant = d;
            }
            devantMin = Math.min(devantMin, devant);
            devantMax = Math.max(devantMax, devant);
            for (int k = 0; k < DISTANCES_DEVANT.length; k++) {
                int cz = (int) Math.floor((vehicule.getZ() - DISTANCES_DEVANT[k]) / 16.0);
                devantManquant[k] += monde.getChunkSource().getChunkNow(cx, cz) == null ? 1 : 0;
            }
            if (serveur.getTickCount() % 20 == 0) {
                LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : vitesse %.1f m/s, z %.0f, travail du tick %.1f ms"
                        + " (moyenne du serveur %.1f ms, pire de la seconde %.1f ms), chunk chargé devant l'engin sur %d blocs,"
                        + " %d chunks chargés", vitesse, vehicule.getZ(), travailDuTick, serveur.getAverageTickTime(),
                        pireDeLaSeconde, devant, monde.getChunkSource().getLoadedChunksCount()));
                pireDeLaSeconde = 0.0;
            }
        }

        /** CAP-107 : la dernière ligne du serveur, que la campagne relit. */
        private static void bilanDeLaVitesse() {
            double[] t = travauxDeVol.stream().mapToDouble(Double::doubleValue).sorted().toArray();
            int n = t.length;
            LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : bilan de la vitesse : %.1f m/s demandés, %.1f atteints au"
                    + " plus ; %d tick(s) à 95 %% ou plus ; %d tick(s) ralenti(s) sous 95 %% de V après l'avoir tenue, accélérateur tenu ; %d tick(s) de vol"
                    + " rapide, travail du tick p50 %.1f ms, p99 %.1f ms, max %.1f ms, %d au-dessus de 50 ms ; chunk chargé"
                    + " devant l'engin, de %d à %d blocs ; ticks où manquait le chunk à 64 blocs %d, à 128 blocs %d, à 256 blocs"
                    + " %d, à 512 blocs %d ; limite %s", VITESSE, vitesseMaxServeur, ticksTenusAuServeur, ticksArretes, ticksDeVol,
                    n == 0 ? Double.NaN : t[n / 2], n == 0 ? Double.NaN : t[Math.min(n - 1, n * 99 / 100)],
                    n == 0 ? Double.NaN : t[n - 1], travauxDeVol.stream().filter(x -> x > 50.0).count(),
                    devantMin == Integer.MAX_VALUE ? -1 : devantMin, devantMax, devantManquant[0], devantManquant[1],
                    devantManquant[2], devantManquant[3], limiteDite));
        }

        private static void recharger() {
            dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
            dev.axion.asset.AssetSource courantes = dev.axion.content.RegisteredContent.source(
                    dev.axion.api.content.ContentKind.DEFINITION);
            String ancien = "axion:axion/definitions/test/vehicule.json";
            String nouveau = "axion:axion/definitions/test/vehicule_remplace.json";
            dev.axion.asset.AssetSource remplacee = new dev.axion.asset.AssetSource() {
                @Override
                public List<String> list() {
                    List<String> chemins = new ArrayList<>(courantes.list());
                    chemins.remove(ancien);
                    chemins.add(nouveau);
                    return chemins;
                }

                @Override
                public byte[] read(String chemin) throws IOException {
                    if (!chemin.equals(nouveau)) {
                        return courantes.read(chemin);
                    }
                    com.google.gson.JsonObject definition = com.google.gson.JsonParser.parseString(
                            new String(courantes.read(ancien), StandardCharsets.UTF_8)).getAsJsonObject();
                    definition.addProperty("schema", 7);
                    definition.add("replaces", com.google.gson.JsonParser.parseString("[\"axion:test/vehicule\"]"));
                    definition.getAsJsonObject("physics").addProperty("mass", 680.0);
                    return definition.toString().getBytes(StandardCharsets.UTF_8);
                }
            };
            dev.axion.net.ServerSnapshot avant = runtime.netSnapshot();
            int acceptees = runtime.onDefinitionReload(remplacee);
            dev.axion.forge.net.AxionNetwork.onRegistryReloaded(avant, runtime.netSnapshot());
            LOGGER.info("[essai] definitions rechargées au volant : {} acceptées, {} {}", acceptees, REMPLACEE,
                    runtime.definitions().get(REMPLACEE).isPresent() ? "présente" : "REFUSÉE");
        }

        /**
         * Au début de chaque tick du serveur, avant celui des connexions où partent les paquets de la poignée de main :
         * les capteurs se branchent sur toute connexion neuve (défaut ouvert de la connexion, ADR-168 précision 6c-B).
         * Son nom est à elle (voir {@link Client#conduire}).
         */
        @SubscribeEvent
        public static void capteursServeur(TickEvent.ServerTickEvent event) {
            if (!SERVEUR || event.phase != TickEvent.Phase.START || event.getServer().getConnection() == null) {
                return;
            }
            List<net.minecraft.network.Connection> connexions = event.getServer().getConnection().getConnections();
            synchronized (connexions) {
                for (net.minecraft.network.Connection connexion : connexions) {
                    dev.axion.forge.net.CapteurReseau.brancher(connexion, "serveur");
                    dev.axion.forge.net.CapteurReseau.sonder(connexion);
                }
            }
        }

        /** Le début du tick en cours du serveur : ce que coûte son travail se lit à sa fin (CAP-107). */
        @SubscribeEvent
        public static void commencerLeTick(TickEvent.ServerTickEvent event) {
            if (!SERVEUR || event.phase != TickEvent.Phase.START) {
                return;
            }
            long maintenant = System.nanoTime();
            long collecte = ramasseMiettesMs();
            if (departPrecedent != 0 && maintenant - departPrecedent > TICK_LONG_NANOS) {
                LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : tick %d parti %.0f ms après le précédent, dont"
                        + " %.0f ms de travail et %d ms de ramasse-miettes, à l'heure %d", event.getServer().getTickCount(),
                        (maintenant - departPrecedent) / 1e6, (finPrecedente - departPrecedent) / 1e6,
                        collecte - collectePrecedente, System.currentTimeMillis()));
            }
            departPrecedent = maintenant;
            collectePrecedente = collecte;
            if (VITESSE > 0) {
                debutDuTick = maintenant;
            }
        }

        /** Le départ et la fin du tick précédent, et le temps du ramasse-miettes à son départ : l'origine d'un retard. */
        private static final java.util.Map<String, StringBuilder> COUTS_AU_SERVEUR = new java.util.TreeMap<>();
        private static long departPrecedent;
        private static long finPrecedente;
        private static long collectePrecedente;

        /** Chaque tick du serveur ; son nom est à elle (voir {@link Client#conduire}). */
        @SubscribeEvent
        public static void preparer(TickEvent.ServerTickEvent event) {
            if (!SERVEUR || event.phase != TickEvent.Phase.END) {
                return;
            }
            MinecraftServer serveur = event.getServer();
            long maintenant = System.nanoTime();
            finPrecedente = maintenant;
            releverLesControleurs(AxionEntities.controllerCosts(), COUTS_AU_SERVEUR);
            double travailDuTick = debutDuTick == 0 ? 0.0 : (maintenant - debutDuTick) / 1e6;
            if (ECHELLE > 0 && depuisLAccelerateur >= AVANT_LE_GEL - 2 && depuisLAccelerateur <= AVANT_LE_GEL + 12) {
                LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : tick de conduite %d, %.1f ms depuis le tick"
                        + " précédent", depuisLAccelerateur, (maintenant - dernierTick) / 1e6));
            }
            dernierTick = maintenant;
            if (debut == 0) {
                debut = maintenant;
            }
            if (maintenant - debut > DUREE_SERVEUR_S * (LONGUE > 0 || VITESSE > 0 ? 3L : 1L) * 1_000_000_000L
                    || (conducteur != null && conducteur.hasDisconnected())) {
                LOGGER.info("[essai] fin du serveur d'essai de la prédiction");
                COUTS_AU_SERVEUR.forEach((id, releve) -> LOGGER.info("[essai] serveur : contrôleur {}, appel par appel (µs) :{}",
                        id, releve));
                if (VITESSE > 0) {
                    bilanDeLaVitesse();
                    SuiviDesChunks.Serveur.ecrire(serveur.getServerDirectory().toPath());
                }
                if (passager != null) {
                    passager.quitter();
                }
                if (eloigne != null && eloigne.connecte()) {
                    eloigne.quitter();
                }
                serveur.halt(false);
                return;
            }
            ServerLevel monde = serveur.overworld();
            if (VITESSE > 0 && TERRAIN_GENERE && !terrainPret) {
                genererLeCouloir(serveur, monde);
                return;
            }
            if (conducteur == null) {
                ServerPlayer premier = null;
                for (ServerPlayer present : serveur.getPlayerList().getPlayers()) {
                    if (REGARD && NOM_DU_REGARD.equals(present.getGameProfile().getName())) {
                        regard = present;
                    } else {
                        premier = present;
                    }
                }
                if (premier == null || REGARD && regard == null) {
                    return;
                }
                if (regard != null) {
                    regard.setGameMode(net.minecraft.world.level.GameType.SPECTATOR);
                }
                if (PLUIE) {
                    // ADR-176 D5 : il pleut sur la piste, à ciel ouvert. Le biome du monde de l'essai est quelconque — sans
                    // pluie, ou enneigé — : le bout de piste que le véhicule parcourt devient une plaine.
                    serveur.getCommands().performPrefixedCommand(serveur.createCommandSourceStack(), String.format(
                            Locale.ROOT, "fillbiome %d %d %d %d %d %d minecraft:plains", LOIN, SOL_Y, SOL_LONGUEUR - 64,
                            LOIN + 15, SOL_Y + 7, SOL_LONGUEUR - 1));
                    serveur.overworld().setWeatherParameters(0, 20 * 60 * 20, true, false);
                }
                if (FILM_SERVEUR) {
                    // Le film se tourne par temps clair : la pluie cache le véhicule.
                    serveur.overworld().setWeatherParameters(20 * 60 * 20, 0, false, false);
                }
                conducteur = premier;
                if (EAU) {
                    // Le canal : un fond de pierre, l'eau jusqu'au niveau du sol, des berges qui la tiennent.
                    for (int x = -1; x <= SOL_LARGEUR; x++) {
                        for (int z = -1; z <= SOL_LONGUEUR; z++) {
                            boolean berge = x < 0 || x == SOL_LARGEUR || z < 0 || z == SOL_LONGUEUR;
                            for (int y = SOL_Y - PROFONDEUR_EAU; y <= SOL_Y; y++) {
                                boolean pierre = berge || y == SOL_Y - PROFONDEUR_EAU;
                                monde.setBlock(new BlockPos(x + LOIN, y, z),
                                        (pierre ? Blocks.STONE : Blocks.WATER).defaultBlockState(), 2);
                            }
                        }
                    }
                }
                for (int x = 0; x < (EAU ? 0 : SOL_LARGEUR); x++) {
                    for (int z = 0; z < SOL_LONGUEUR; z++) {
                        boolean glace = GLACE || SOL_MIXTE && x < 8 && Math.floorMod(Math.floorDiv(z, 8), 2) == 1;
                        monde.setBlockAndUpdate(new BlockPos(x + LOIN, SOL_Y, z),
                                (glace ? Blocks.PACKED_ICE : Blocks.STONE).defaultBlockState());
                        if (TP) {
                            monde.setBlockAndUpdate(new BlockPos(x + LOIN + DECALAGE_TP, SOL_Y, z),
                                    Blocks.STONE.defaultBlockState());
                        }
                    }
                }
                conducteur.teleportTo(monde, LOIN + 8.0, SOL_Y + 1.0, SOL_LONGUEUR - 4.0, 180f, 0f);
                try {
                    vehicule = AssembliesDeTest.poser(monde, VEHICULE,
                            new Vec3(LOIN + 8.5, SOL_Y + (EAU ? 0.5 : 1.0) + (RAILS ? DESSUS_DU_RAIL : 0.0),
                                    SOL_LONGUEUR - 12.0 + (RAILS ? SUR_LA_VOIE : 0.0)),
                            new float[] {0f, 0f, 0f, 1f});
                } catch (IllegalStateException refus) {
                    LOGGER.error("[essai] ÉCHEC : véhicule non posé — {}", refus.getMessage());
                    serveur.halt(false);
                    return;
                }
                // ADR-168, précision 6c-C2 : un second véhicule garé sur la trajectoire, que le premier heurte en
                // virant ; au client, il est un proxy du monde prédit. Sous RECHARGE, garé sur le bord droit, encore
                // proxy (son rebâti sur la definition nouvelle est jugé) mais hors du chemin : le véhicule rechargé
                // garde son élan (2026-12-05) et le heurtait de face vers le tick 103, poussant au serveur un proxy que
                // le monde prédit ne pousse pas — la poussée prédite est renvoyée en M12 (décision du 2026-12-09) ;
                // l'écart de 0,30 m qui en venait faisait échouer le verdict sur autre chose que la reliure.
                try {
                    obstacle = RAILS ? AssembliesDeTest.poser(monde, VOIE,
                            new Vec3(LOIN + 8.5, SOL_Y + 1.0, SOL_LONGUEUR - 12.0), new float[] {0f, 0f, 0f, 1f})
                            : AssembliesDeTest.poser(monde, VEHICULE,
                            new Vec3(LOIN + (RECHARGE || GLACE || EAU || LEVIER || LONGUE > 0 || VITESSE > 0 || CHOC
                                    || !PASSAGER.isEmpty() ? 14.0 : 8.5),
                            SOL_Y + (EAU ? 0.5 : 1.0),
                            // Sur la piste longue, derrière le départ : un engin large le prenait dans son aile en roulant.
                            LONGUE > 0 || VITESSE > 0 || CHOC ? SOL_LONGUEUR - 4.0 : SOL_LONGUEUR - 12.0 - OBSTACLE),
                            new float[] {0f, 0f, 0f, 1f});
                } catch (IllegalStateException refus) {
                    LOGGER.error("[essai] ÉCHEC : obstacle non posé — {}", refus.getMessage());
                }
                if (REMORQUE) {
                    try {
                        remorque = AssembliesDeTest.poser(monde, DEFINITION_REMORQUEE,
                                new Vec3(LOIN + 8.5, SOL_Y + 1.0, SOL_LONGUEUR - 12.0 + 5.0), new float[] {0f, 0f, 0f, 1f});
                    } catch (IllegalStateException refus) {
                        LOGGER.error("[essai] ÉCHEC : remorque non posée — {}", refus.getMessage());
                    }
                }
                if (CHARGE > 0) {
                    charger(CHARGE);
                }
                if (!CONTROLEUR.isEmpty()) {
                    vehicule.attachController(CONTROLEUR);
                    LOGGER.info("[essai] contrôleur {} attaché au véhicule", CONTROLEUR);
                }
                LOGGER.info("[essai] sol posé, véhicule {} posé pour {}, obstacle à {} blocs", VEHICULE,
                        conducteur.getGameProfile().getName(), OBSTACLE);
                return;
            }
            // ADR-171, 8e5 : la corde, une fois, entre les attelages ; sans conducteur, le frein de la remorque est
            // relâché, comme dans le film du remorquage.
            if (REMORQUE && !cordePosee && remorque != null && vehicule != null
                    && AttachmentRuntime.current() != null) {
                dev.axion.api.attach.AttachResult corde = AttachmentRuntime.current().attach(vehicule, "attelage",
                        remorque, "attelage", java.util.Set.of("rope"), "axion");
                cordePosee = true;
                LOGGER.info("[essai] corde vers la remorque : {}", corde.attached() ? "posée" : corde.message());
                if (corde.attached()) {
                    ForgeAxionApi.view(remorque).vehicle().orElseThrow()
                            .drive(dev.axion.api.vehicle.DriverInput.NONE);
                    if (CITERNE) {
                        ForgeAxionApi.view(vehicule).energy().store("reserve").orElseThrow().set(RESERVE_AU_DEPART);
                        LOGGER.info("[essai] serveur : réserve du véhicule à {}, celle de la citerne à {}",
                                vehicule.storeAmount(0), remorque.storeAmount(0));
                    }
                }
            }
            // Les véhicules d'un essai précédent, que le journal latéral garde et rend (22.5.2), quittent la piste : seuls
            // ceux de cet essai y roulent. Leurs colonnes se chargent quand le joueur arrive : le ménage dure tout
            // l'essai.
            for (AxionEntity ancien : monde.getEntitiesOfClass(AxionEntity.class,
                    new net.minecraft.world.phys.AABB(-32, SOL_Y - 32, -32, 48, SOL_Y + 32, SOL_LONGUEUR + 32),
                    ancien -> ancien != vehicule && ancien != obstacle && ancien != remorque)) {
                LOGGER.info("[essai] véhicule d'un essai précédent retiré de la piste : {}", ancien.getUUID());
                ancien.discard();
            }
            if (!assis && vehicule.hasPhysicalBounds() && vehicule.reseat(conducteur, SIEGE)) {
                assis = true;
                LOGGER.info("[essai] {} est au volant", conducteur.getGameProfile().getName());
                if (DISTANCES > 0) {
                    ForgeAxionApi.view(vehicule).setDistanceScale(new dev.axion.api.physics.DistanceScale(DISTANCES,
                            dev.axion.api.physics.DistanceScale.Axes.ALL, DISTANCES_PRES, DISTANCES_LOIN), "axion:essai");
                    LOGGER.info("[essai] serveur : échelle des distances {} posée au véhicule", DISTANCES);
                }
                if ("1".equals(PASSAGER)) {
                    poserLePassager(monde);
                }
                if (VITESSE > 0) {
                    forcerLaVitesse(monde);
                }
            }
            if (passager != null && passager.connecte()) {
                passager.tick();
            }
            if (ELOIGNE && assis) {
                jouerLeLointain(serveur, monde);
            }
            if (regard != null && !regard.hasDisconnected()) {
                // De trois quarts et au-dessus, vers lui : le véhicule reste à l'image.
                regard.teleportTo(monde, vehicule.getX() + 5.0, vehicule.getY() + 3.5, vehicule.getZ() + 6.0, 140f, 22f);
            }
            if (RECHARGE && assis && conduit >= 0) {
                int auVolant = vehicule.seatOf(conducteur);
                if (auVolant >= 0 && vehicule.seatInput(auVolant).throttle() > 0 && ++conduit == 20) {
                    recharger();
                    conduit = -1;
                }
            }
            if ((GEL || TP || ECHELLE > 0 || CHARGE > 0 || CHOC) && assis) {
                perturber();
            }
            if (RAILS && assis) {
                menerSurLaVoie();
            }
            if (VITESSE > 0 && assis) {
                releverLaVitesse(serveur, monde, travailDuTick);
                SuiviDesChunks.Serveur.tick(monde, conducteur, vehicule,
                        ForgeAxionApi.view(vehicule).linearVelocity().length(), travailDuTick);
            }
            if (assis && serveur.getTickCount() % 20 == 0) {
                long[] corrections = dev.axion.forge.net.EssaiReseau.corrections(conducteur.getUUID());
                int siege = vehicule.seatOf(conducteur);
                LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : véhicule à (%.2f, %.2f), séquence appliquée %d,"
                        + " accélérateur %.2f, corrections parties %d (retenues %d)", vehicule.getX(), vehicule.getZ(),
                        vehicule.driverSequence(), siege < 0 ? -1f : vehicule.seatInput(siege).throttle(),
                        corrections[0], corrections[1]));
                if (LONGUE > 0) {
                    // Relevé de diagnostic de la piste longue : le véhicule roule-t-il, le sol qu'il aborde est-il chargé et posé ?
                    BlockPos devant = new BlockPos((int) Math.floor(vehicule.getX()), SOL_Y, (int) Math.floor(vehicule.getZ()) - 6);
                    LOGGER.info(String.format(Locale.ROOT, "[essai] serveur : piste longue, y %.2f, vitesse (%.2f, %.2f, %.2f),"
                            + " chunk devant chargé %s, bloc devant %s, chunk du joueur (%d, %d), chunks forcés %d",
                            vehicule.getY(), vehicule.getDeltaMovement().x, vehicule.getDeltaMovement().y,
                            vehicule.getDeltaMovement().z, monde.hasChunkAt(devant),
                            monde.getBlockState(devant).getBlock().getDescriptionId(), conducteur.chunkPosition().x,
                            conducteur.chunkPosition().z, monde.getForcedChunks().size()));
                }
                if (PLUIE) {
                    LOGGER.info("[essai] serveur : mouillé {}, pluie sur le véhicule {}", vehicule.wetness(),
                            monde.isRainingAt(vehicule.blockPosition().above(2)));
                }
                if (passager != null) {
                    LOGGER.info("[essai] serveur : passager porté {}, à {} bloc(s) du véhicule",
                            CarrySupports.of(passager.joueur()) != null,
                            String.format(Locale.ROOT, "%.2f", passager.joueur().position().distanceTo(vehicule.position())));
                }
                long[] cadence = siege < 0 ? null : vehicule.seatCadence(siege);
                if (cadence != null) {
                    // ADR-168 D3, 6e : la cadence des entrées, relevée dans la file même ; la profondeur trouvée à
                    // chaque tick, de 0 à 7 et plus.
                    LOGGER.info("[essai] serveur : cadence : {} tick(s) sur une file vide, {} entrée(s) sautée(s),"
                            + " profondeurs {}", cadence[0], cadence[1],
                            java.util.Arrays.toString(java.util.Arrays.copyOfRange(cadence, 2, cadence.length)));
                }
            }
        }
    }

    /**
     * {@return l'empreinte du champ de déformation que ce processus tient pour l'assembly} Celle du serveur et celle du client se
     * comparent (R-1693), une fois l'engin arrêté.
     */
    private static String empreinte(AxionEntity assembly) {
        byte[] bloc = DeformFields.digests(RuntimeAccess.get().outcome().context(), AssemblyRuntime.handleIndexOf(assembly),
                AssemblyRuntime.GENERATION, new byte[1024]);
        if (bloc == null || bloc.length == 0) {
            return "aucun";
        }
        java.util.zip.CRC32 somme = new java.util.zip.CRC32();
        somme.update(bloc);
        // CAP-124 : ce que ce champ emporte (sièges, vues, repères, roues) doit se lire pareil des deux côtés.
        dev.axion.entity.FollowBlock suivi = assembly.follow();
        java.util.zip.CRC32 emporte = new java.util.zip.CRC32();
        for (float decalage : suivi.offsets()) {
            emporte.update(java.nio.ByteBuffer.allocate(4).putFloat(decalage).array());
        }
        return String.format(Locale.ROOT, "%08x/%d+suivi:%08x/%d", somme.getValue(), bloc.length, emporte.getValue(),
                suivi.ruptures().size());
    }

    /** {@return le plus grand décalage, en mètres, de ce qui est monté sur la tôle} */
    private static double emporte(AxionEntity assembly) {
        float[] decalages = assembly.follow().offsets();
        double plus = 0.0;
        for (int i = 0; i + 2 < decalages.length; i += 3) {
            plus = Math.max(plus, Math.sqrt((double) decalages[i] * decalages[i]
                    + (double) decalages[i + 1] * decalages[i + 1] + (double) decalages[i + 2] * decalages[i + 2]));
        }
        return plus;
    }

    /** Le client : la conduite, les relevés, le banc des rejeux, le rapport, l'arrêt. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static final class Client {

        /** Les phases de la conduite, en ticks du client. */
        private static final int ATTENTE = 40;

        /**
         * Le tick où la commande liée à {@link EssaiPrediction#BASCULER} s'enfonce, un tick : en pleine accélération par
         * défaut ; avant elle pour le contact d'un véhicule à démarreur ({@code -PessaiBasculeTick}), le frein à main tenu
         * jusque-là : endormi, un véhicule n'est pas prédit.
         */
        static final int BASCULE = Integer.getInteger("axion.essai.bascule_tick", 60);
        private static final int ACCELERE = 80;
        private static final int BRAQUE = 30;
        private static final int RELACHE = 40;
        /** Sur rails : l'engin accélère, puis file ; la section de frein du bout l'arrête. */
        private static final int TRACTION = 60;

        /** Ticks laissés, une fois en jeu, pour se retrouver au volant ; au-delà, l'essai échoue et s'arrête. */
        private static final int VOLANT_MAX = VITESSE_CLIENT > 0 ? 7200 : 1200;
        /** Le tick où l'essai attend un client prêt : avant tout ce que le conducteur touche. */
        private static final int AVANT_L_APPUI = ATTENTE - 5;

        /** Connexions tentées avant d'abandonner, quand elles expirent (défaut ouvert, voir {@link #deconnexion}). */
        private static final int TENTATIVES_MAX = 3;

        private static RelaisLatence relais;
        private static Tournage tournage;
        private static int tentatives;
        private static boolean annonce;
        private static boolean connecte;
        private static int enJeu;
        private static int tick = -1;
        /**
         * Filmé, la conduite attend une prédiction qui tient depuis tant de ticks : cinq secondes, le temps qu'un
         * modèle lourd s'affiche chez le client et que la file des entrées se règle (Charger, 2026-11-14 : le cube
         * provisoire se voyait encore deux secondes après une prédiction ouverte).
         */
        private static final int PREDICTION_STABLE = 100;
        private static int predictionTenue;
        /** Ticks de suite où le client était prêt à conduire, ticks attendus pour cela, et l'écran ouvert le plus tard. */
        private static int pret;
        private static int attendus;
        private static String dernierEcran = "";
        /** Les ticks de suite qu'il faut : deux secondes, le temps que la latence d'un à-coup ait quitté la file. */
        private static final int PRET_TICKS = 40;
        /** L'écart entre deux ticks au-delà duquel le client a calé : la rafale que le serveur mettrait en file. */
        private static final double CALAGE_MS = 250;

        /** Les ticks que l'écran forcé a encore à passer ouvert ; -1 avant lui. */
        private static int ecranForce = -1;
        private static boolean calageFait;

        /** Rejoue le calage et l'écran de la connexion, l'horloge de l'essai juste avant l'appui. */
        private static void forcerLeCalage(Minecraft minecraft) {
            if (CALAGE_FORCE_MS > 0 && !calageFait && tick == AVANT_L_APPUI - 1) {
                calageFait = true;
                try {
                    Thread.sleep(CALAGE_FORCE_MS);
                } catch (InterruptedException interrompu) {
                    Thread.currentThread().interrupt();
                }
            }
            if (ECRAN_FORCE > 0 && ecranForce < 0 && tick == AVANT_L_APPUI - 1) {
                ecranForce = ECRAN_FORCE;
                minecraft.setScreen(new EcranForce());
            } else if (ecranForce > 0 && --ecranForce == 0) {
                minecraft.setScreen(null);
            }
        }

        /** Un écran vide, comme celui du chargement du terrain : il ne met rien en pause et prend les touches de jeu. */
        private static final class EcranForce extends net.minecraft.client.gui.screens.Screen {
            EcranForce() {
                super(net.minecraft.network.chat.Component.empty());
            }

            @Override
            public boolean isPauseScreen() {
                return false;
            }
        }

        /**
         * Compte les ticks où le client peut conduire : aucun écran ouvert — sous l'écran de chargement du terrain, Forge
         * rend inactives toutes les touches de jeu, et l'avant tenu n'entre dans aucune entrée —, la prédiction tenue, et
         * pas de calage.
         *
         * @return vrai s'il l'a été {@link #PRET_TICKS} ticks de suite
         */
        private static boolean clientPret(Minecraft minecraft) {
            if (minecraft.screen != null) {
                dernierEcran = minecraft.screen.getClass().getSimpleName();
            }
            boolean libre = minecraft.screen == null && ClientPrediction.predicting() && depuisLeTick < CALAGE_MS;
            pret = libre ? pret + 1 : 0;
            return pret >= PRET_TICKS;
        }
        /** La caméra du film, qui suit le véhicule de derrière ; sa position et la direction qu'elle suit. */
        private static net.minecraft.world.entity.Entity camera;
        private static Vec3 oeil;
        private static double dirX;
        private static double dirZ = -1;
        private static boolean fini;
        private static final List<String> trajectoire = new ArrayList<>();
        /** L'écart de chaque correction à la prédiction (position m, rotation rad, vitesse m/s), et les sans-prédiction. */
        private static final List<double[]> ecarts = new ArrayList<>();
        private static int sansPrediction;
        /** CAP-14 : les pas relevés au-delà de la vitesse jugée, ceux sans proxy du passager, et les vitesses des proxies. */
        private static int pasDuPassager;
        private static int pasSansProxy;
        private static double ecartProxyMax;
        private static double ecartProxySomme;
        /** La plus grande vitesse de rotation du véhicule prédit à ces pas, en rad/s. */
        private static double tourneMax;
        private static double vitesseProxyMax;
        private static double passagerDernierEcart = Double.NaN;
        /**
         * À chaque image prédite : l'heure en nanosecondes, le tick de rendu (ticks du client + fraction de l'image), la
         * pose dessinée du véhicule (x, z), et le dernier pas prédit.
         */
        private static final List<double[]> images = new ArrayList<>();
        /**
         * T-415 : la pose prédite au tick de l'appui, le premier tick d'après où elle en a bougé d'un millimètre, et si
         * la prédiction tournait de l'appui jusqu'à une seconde après.
         */
        /** Les corps dont la vitesse prédite s'écarte de plus de 1 m/s de celle du serveur : leurs deux vitesses. */
        private static final List<String> corpsDivergents = new ArrayList<>();

        /** {@return chaque corps de deux états exportés dont la vitesse diffère de plus de 1 m/s, prédite puis serveur} */
        private static String corpsDivergents(int tick, byte[] predit, byte[] serveur) {
            java.nio.ByteBuffer a = java.nio.ByteBuffer.wrap(predit).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(serveur).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            StringBuilder ligne = new StringBuilder("  corps divergents au tick " + tick + " :");
            for (int i = 0; 16 + (i + 1) * 64 <= Math.min(predit.length, serveur.length); i++) {
                int at = 16 + i * 64;
                float[] va = {a.getFloat(at + 40), a.getFloat(at + 44), a.getFloat(at + 48)};
                float[] vb = {b.getFloat(at + 40), b.getFloat(at + 44), b.getFloat(at + 48)};
                double d = Math.sqrt(Math.pow(va[0] - vb[0], 2) + Math.pow(va[1] - vb[1], 2) + Math.pow(va[2] - vb[2], 2));
                if (d > 1.0) {
                    ligne.append(String.format(Locale.ROOT, " corps %d prédit (%.2f, %.2f, %.2f) serveur (%.2f, %.2f,"
                            + " %.2f) ;", i, va[0], va[1], va[2], vb[0], vb[1], vb[2]));
                }
            }
            return ligne.toString();
        }

        /** À chaque tick prédit, les corrections réconciliées jusque-là : confirmées, démenties (D8). */
        private static final List<long[]> cumuls = new ArrayList<>();
        private static double[] poseAppui;
        private static int reponsePredite = -1;
        /** Vrai quand une source de la definition commande la marche : la réponse a le tick des sources de plus. */
        private static boolean commandeParSource;

        /** Vrai si l'arbre du groupe motopropulseur entraîne le premier propulseur ({@code drive: shaft}). */
        private static boolean pousseParArbre;
        /** T-415 : le déplacement horizontal au tick qui suit l'appui, en mètres ; négatif tant qu'il n'est pas lu. */
        private static double premierPas = -1;
        /** Le niveau prédit du premier propulseur au tick qui suit l'appui ; NaN sans propulseur. */
        private static float niveauPremierPas = Float.NaN;
        /** Le même au dernier tick admis (deux pour une hélice d'arbre), celui de l'appui, et les ticks jusqu'à sa montée. */
        private static float niveauAttendu = Float.NaN;
        private static float niveauAppui = Float.NaN;
        private static int montee = -1;
        /** Vrai si l'engin bougeait déjà le long de sa poussée à l'appui ({@link ReponsePredite#bougeDeja}). */
        private static boolean bougeDeja;
        /** T-415 : l'orientation à l'appui, et le plus grand déplacement horizontal d'un tick au suivant, au repos. */
        private static float[] rotationAppui;
        private static double[] poseRepos;
        private static final List<double[]> posesRepos = new ArrayList<>();
        private static double bruitRepos;
        /** Un engin sans roue se juge le long de sa poussée ({@link ReponsePredite#aPousse}). */
        private static boolean sansRoue;
        /** Sur rails : le plus loin que le véhicule prédit est allé de côté, sur la branche déviée, en blocs. */
        private static double devie;
        private static double departX = Double.NaN;

        /** L'écart de position accepté entre prédit et serveur sur rails, au p90 et au pire, en blocs. */
        private static final double ECART_RAILS = 0.05;
        private static final double ECART_RAILS_MAX = 0.5;

        /**
         * {@return le verdict RAILS (ADR-218 D9)} Le client a prédit son engin sur la voie d'une autre assembly, à travers un
         * aiguillage que le serveur a tourné en route, la courbe et la section de frein, à la place où le serveur le tenait.
         * Un monde prédit sans la voie, ou qui prendrait l'autre branche, s'en écarterait de plusieurs blocs.
         */
        private static String rails() {
            // Toutes les corrections, la montée au siège comprise : c'est là que la voie manquait au monde prédit (A295).
            double[] positions = ecarts.stream().mapToDouble(e -> e[0]).sorted().toArray();
            int n = positions.length;
            double p90 = n == 0 ? Double.NaN : positions[Math.min(n - 1, n * 9 / 10)];
            double pire = n == 0 ? Double.NaN : positions[n - 1];
            boolean reussi = n >= 40 && p90 <= ECART_RAILS && pire <= ECART_RAILS_MAX && devie >= 10.0;
            return String.format(Locale.ROOT, "RAILS : %s — %d correction(s) comparées (au moins 40), écart de position p50"
                    + " %.4f, p90 %.4f (au plus %.2f), max %.4f bloc (au plus %.1f) ; engin prédit sorti de %.2f blocs sur la"
                    + " branche déviée (au moins 10)", reussi ? "réussi" : "ÉCHOUÉ", n, n == 0 ? Double.NaN : positions[n / 2],
                    p90, ECART_RAILS, pire, ECART_RAILS_MAX, devie);
        }

        /** Les ticks de conduite où le client a calculé une force de contrôleur. */
        private static int ticksAvecForce;
        private static boolean predictionTenueApresAppui = true;
        /** Une paire d'images qui couvre plus d'un tick — un gel, une coupure — ne se compare pas. */
        private static final double IMAGE_MAX_TICKS = 1.0;
        /** Le plus de proxies posés en un tick : assemblies, entités vanilla. */
        private static int proxiesAssemblies;
        private static int proxiesEntites;
        /** Le tick où la variable basculée a changé dans la prédiction, puis dans ce que le serveur a envoyé ; -1 avant. */
        private static int basculePredite = -1;
        private static int basculeRecue = -1;
        private static double avantPredite = Double.NaN;
        private static double avantRecue = Double.NaN;
        /** Le tick où les paramètres envoyés au monde prédit ont changé après la bascule, et les rejeux d'avant elle. */
        private static int basculeParametres = -1;
        private static float[] parametresAvant;
        private static long rejeuxAvant = -1;

        /**
         * Enfonce, au tick {@link #BASCULE} et pendant un tick, la commande que le siège lie à {@link #BASCULER}, puis
         * guette le changement de la variable : prédite d'abord, reçue ensuite.
         */
        private static void basculer(AxionEntity assembly) {
            if (BASCULER.isEmpty() || assembly.declaredSeating() == null) {
                return;
            }
            dev.axion.definition.Seating seating = assembly.declaredSeating();
            int variable = seating.variables().indexOf(BASCULER);
            int seat = assembly.seatOf(Minecraft.getInstance().player);
            if (variable < 0 || seat < 0) {
                return;
            }
            int commande = -1;
            for (dev.axion.definition.Seating.Binding binding : seating.seats().get(seat).bindings()) {
                if (binding.variable() == variable) {
                    commande = binding.command();
                }
            }
            if (commande > 0 && commande <= dev.axion.api.input.InputFrame.COMMANDS) {
                EntreesScriptees.tenir(commande, tick == BASCULE);
            }
            dev.axion.entity.PredictedVariables predites = ClientPrediction.predictedVariables();
            double predite = predites == null ? Double.NaN : predites.values()[variable];
            double recue = assembly.receivedVariables().value(variable);
            float[] parametres = ClientPrediction.sentParameters();
            if (tick == BASCULE - 1) {
                avantPredite = predite;
                avantRecue = recue;
                parametresAvant = parametres;
                Prediction boucle = ClientPrediction.loop();
                rejeuxAvant = boucle == null ? -1 : boucle.replays();
            }
            if (tick >= BASCULE && basculeParametres < 0 && parametres != null
                    && !java.util.Arrays.equals(parametres, parametresAvant)) {
                basculeParametres = tick;
            }
            if (tick >= BASCULE && basculePredite < 0 && Double.compare(predite, avantPredite) != 0) {
                basculePredite = tick;
            }
            if (tick >= BASCULE && basculeRecue < 0 && Double.compare(recue, avantRecue) != 0) {
                basculeRecue = tick;
            }
        }

        /** À chaque comparaison, le plus grand écart de couple posé par les contrôleurs entre prédit et serveur. */
        private static final List<Double> ecartsCouple = new ArrayList<>();
        private static double coupleServeurMax;

        /** Le bloc du serveur de la correction précédente : l'état du début du tick de la suivante. */
        private static byte[] serveurPrecedent;
        /** Écarts entre le régulateur rejoué au client sur le bloc du serveur et le couple que le serveur a posé. */
        private static final List<Double> ecartsDecodage = new ArrayList<>();

        /**
         * ADR-168 D6 : le décodage du bloc, seul. Le régulateur ne lit que le bloc — vitesse, régime, rapport, roues — :
         * rejoué au client sur le bloc du serveur du tick précédent, il doit rendre au bit près le couple que le serveur a
         * posé. La comparaison se fait au moment où la correction suivante arrive.
         */
        private static void rejouerSurLeServeur(dev.axion.physics.AssemblyStateView.Vehicle serveur) {
            byte[] precedent = serveurPrecedent;
            serveurPrecedent = ClientPrediction.lastServerState();
            AxionEntity vehicule = ClientPrediction.vehicle();
            if (precedent == null || vehicule == null) {
                return;
            }
            dev.axion.entity.VehicleSnapshot vue = dev.axion.entity.PredictedControl.view(precedent,
                    ClientPrediction.settled(), vehicule.wheelNodes(), List.of(), new double[0],
                    vehicule.predictedParameters(new double[0]), VehicleInput.NONE, null);
            if (vue == null) {
                return;
            }
            float[] rejoue = new dev.axion.entity.PredictedControl(
                    new dev.axion.entity.ControllerRunner.Limits(1_000_000_000L, 3), System::nanoTime)
                    .run(List.of(new dev.axion.definition.VehicleExtensions.Controller("axion:test/regulateur", "axion",
                            ControleursDeTest.REGULATEUR)), vue).torques();
            double pire = 0;
            for (int r = 0; r < Math.min(rejoue.length, serveur.wheels().size()); r++) {
                pire = Math.max(pire, Math.abs(rejoue[r] - serveur.wheels().get(r).torque()));
            }
            ecartsDecodage.add(pire);
        }

        /** Le premier tick où le client a vu son véhicule sous la definition qui le remplace ; -1 avant. */
        private static int tickRemplacee = -1;
        /** Les ticks laissés à la prédiction rouverte avant de juger ses corrections. */
        private static final int REPRISE = 40;

        /** Ce que {@code VehicleControl.state()} a rendu au client, au tick 100. */
        private static String vueAuClient = "état non lu au client : aucune vue prédite";

        /**
         * CAP-34 : à chaque correction d'un véhicule à couplage, passé l'attente, le pire écart de rotation de ses corps
         * sur joint entre prédit et serveur, et le pire écart de leurs couplages (bloc d'état, ADR-201 D1).
         */
        private static final List<double[]> couplagesSuivis = new ArrayList<>();
        private static int couplagesDuBloc;
        /**
         * Ce que le dernier corps sur joint a tourné par rapport à la caisse, au serveur, en radians cumulés : la roue
         * menée, sans moteur, que seul le couplage fait tourner.
         */
        private static double tourDuDisque;
        private static org.joml.Quaternionf disqueAvant;

        /** L'en-tête d'un bloc d'état, en octets ({@link dev.axion.physics.AssemblyStateView}). */
        private static final int ENTETE = 32;
        /** Un joint du bloc : 24 octets depuis les moteurs de joints (ADR-216 D3). */
        private static final int JOINT = 24;

        /** Un bloc d'état : l'en-tête, des corps de 64 octets, des joints de 8, des couplages de 8. */
        private static void suivreLeCouplage(byte[] predit, byte[] serveur) {
            java.nio.ByteBuffer p = java.nio.ByteBuffer.wrap(predit).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            java.nio.ByteBuffer s = java.nio.ByteBuffer.wrap(serveur).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int corps = s.getShort(4);
            int joints = s.getShort(6);
            int couplages = s.getShort(10);
            if (couplages == 0 || corps < 2 || predit.length != serveur.length) {
                return;
            }
            couplagesDuBloc = couplages;
            org.joml.Quaternionf disque = rotationDuCorps(s, 0).conjugate().mul(rotationDuCorps(s, corps - 1));
            if (disqueAvant != null) {
                tourDuDisque += angle(disqueAvant, disque);
            }
            disqueAvant = disque;
            if (tick < ATTENTE) {
                return;
            }
            double rotation = 0;
            for (int i = 1; i < corps; i++) {
                rotation = Math.max(rotation, angle(rotationDuCorps(p, i), rotationDuCorps(s, i)));
            }
            double ecart = 0;
            for (int i = 0; i < couplages; i++) {
                int a = ENTETE + corps * 64 + joints * JOINT + i * 8;
                ecart = Math.max(ecart, Math.abs(p.getFloat(a) - s.getFloat(a)));
            }
            couplagesSuivis.add(new double[] {rotation, ecart});
        }

        private static org.joml.Quaternionf rotationDuCorps(java.nio.ByteBuffer bloc, int corps) {
            int a = ENTETE + corps * 64 + 24;
            return new org.joml.Quaternionf(bloc.getFloat(a), bloc.getFloat(a + 4), bloc.getFloat(a + 8),
                    bloc.getFloat(a + 12));
        }

        /** ADR-216 : l'angle du premier corps sur joint par rapport à la racine, le plus grand vu au serveur. */
        private static double brasMax;
        /** Le pire écart de cet angle entre prédit et serveur, au même pas, et le nombre de corrections comparées. */
        private static double brasEcart;
        private static int brasCompares;

        private static void suivreLeBras(byte[] predit, byte[] serveur) {
            java.nio.ByteBuffer p = java.nio.ByteBuffer.wrap(predit).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            java.nio.ByteBuffer s = java.nio.ByteBuffer.wrap(serveur).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            if (tick < ATTENTE || s.getShort(4) < 2 || predit.length != serveur.length) {
                return;
            }
            org.joml.Quaternionf auServeur = rotationDuCorps(s, 0).conjugate().mul(rotationDuCorps(s, 1));
            org.joml.Quaternionf auClient = rotationDuCorps(p, 0).conjugate().mul(rotationDuCorps(p, 1));
            brasMax = Math.max(brasMax, angle(auServeur, new org.joml.Quaternionf()));
            brasEcart = Math.max(brasEcart, angle(auServeur, auClient));
            brasCompares++;
        }

        /** {@return le verdict du bras} Le servo l'a levé au serveur, et le client l'a prédit au même angle au même pas. */
        private static String bras(Prediction boucle) {
            boolean reussi = brasCompares >= 20 && brasMax > 0.3 && brasEcart < 0.02 && boucle.matches() > 0;
            return String.format(Locale.ROOT, "BRAS : %s — levé de %.3f rad au serveur (plus de 0,3) ; %d correction(s)"
                    + " comparées (au moins 20), pire écart d'angle entre prédit et serveur %.5f rad (sous 0,02) ;"
                    + " %d correction(s) confirmées, %d rejeu(x)", reussi ? "réussi" : "ÉCHOUÉ", brasMax, brasCompares,
                    brasEcart, boucle.matches(), boucle.replays());
        }

        private static double angle(org.joml.Quaternionf a, org.joml.Quaternionf b) {
            return 2.0 * Math.acos(Math.min(1.0, Math.abs(a.dot(b))));
        }

        /**
         * {@return le verdict d'un véhicule à couplage (CAP-34)} Sa roue sans moteur tourne au serveur — le couplage la mène —,
         * la prédiction confirme des corrections sans rejeu, et les corps couplés comme l'écart du couplage restent ceux
         * du serveur.
         */
        private static String couplage(Prediction boucle) {
            double rotation = couplagesSuivis.stream().mapToDouble(c -> c[0]).max().orElse(Double.NaN);
            double ecart = couplagesSuivis.stream().mapToDouble(c -> c[1]).max().orElse(Double.NaN);
            boolean reussi = couplagesSuivis.size() >= 20 && tourDuDisque > 3.0 && boucle.matches() > 0
                    && rotation < 0.05 && ecart < 0.05;
            return String.format(Locale.ROOT, "COUPLAGE : %s — %d couplage(s) au bloc d'état, roue menée tournée de %.1f rad"
                    + " (plus de 3) ; %d correction(s) comparées (au moins 20), pire écart de rotation d'un corps sur"
                    + " joint %.4f rad (sous 0,05), pire écart du couplage %.4f (sous 0,05) ; %d correction(s) confirmées",
                    reussi ? "réussi" : "ÉCHOUÉ", couplagesDuBloc, tourDuDisque, couplagesSuivis.size(), rotation,
                    ecart, boucle.matches());
        }

        /** CAP-100 : à chaque correction, le pire écart de l'escamotage d'une roue entre le monde prédit et le serveur. */
        private static final List<Double> trainsSuivis = new ArrayList<>();
        /** La plus petite et la plus grande position vues au serveur : le train doit avoir bougé. */
        private static double trainMin = Double.POSITIVE_INFINITY;
        private static double trainMax = Double.NEGATIVE_INFINITY;

        private static void suivreLeTrain(dev.axion.physics.AssemblyStateView.Vehicle predit,
                dev.axion.physics.AssemblyStateView.Vehicle serveur) {
            if (tick < ATTENTE) {
                return;
            }
            double pire = 0;
            for (int roue = 0; roue < serveur.wheels().size(); roue++) {
                double position = serveur.wheels().get(roue).retraction();
                trainMin = Math.min(trainMin, position);
                trainMax = Math.max(trainMax, position);
                pire = Math.max(pire, Math.abs(predit.wheels().get(roue).retraction() - position));
            }
            trainsSuivis.add(pire);
        }

        /**
         * {@return le verdict TRAIN (CAP-100, ADR-228)} Les roues escamotables se sont rangées et ressorties, et le monde
         * prédit les a portées comme le serveur au même pas : la commande vient d'une entrée du conducteur, que les deux
         * rejouent.
         */
        private static String train(Prediction boucle) {
            double pire = trainsSuivis.stream().mapToDouble(Double::doubleValue).max().orElse(Double.NaN);
            long exactes = trainsSuivis.stream().filter(ecart -> ecart == 0.0).count();
            boolean reussi = trainsSuivis.size() >= 20 && trainMin == 0.0 && trainMax == 1.0 && boucle.matches() > 0
                    && pire <= dev.axion.physics.AssemblyStateView.RETRACTION_TOLERANCE;
            return String.format(Locale.ROOT, "TRAIN : %s — %d correction(s) comparées (au moins 20), position vue de %.3f à"
                    + " %.3f (attendu 0 à 1), pire écart %.5f (au plus %.2f), %d correction(s) sans aucun écart ; %d"
                    + " correction(s) confirmées", reussi ? "réussi" : "ÉCHOUÉ", trainsSuivis.size(), trainMin, trainMax,
                    pire, dev.axion.physics.AssemblyStateView.RETRACTION_TOLERANCE, exactes, boucle.matches());
        }

        /**
         * ADR-219 D8 : à chaque correction d'un marcheur, passé l'attente, ce que le monde prédit et le serveur disent de
         * ses pattes au même pas : l'allure, la phase du cycle, les pattes en appui, le pied et la cible de chacune, la
         * commande d'avance et de virage, la hauteur.
         */
        private static final List<double[]> pattesSuivies = new ArrayList<>();
        /** Les corrections où l'allure, l'arrêt du cycle, ou la patte en appui diffère ; celles où la commande diffère. */
        private static int pattesAllureDifferente;
        private static int pattesRepos;
        private static int pattesAppuiDifferent;
        private static int pattesCommandeDifferente;
        /** Les premières corrections où la commande diffère : le tick, ce que chaque monde en dit. */
        private static final List<String> commandesDivergentes = new ArrayList<>();
        /** Le nombre de pattes lu, l'allure la plus haute vue au serveur et le nombre de changements d'allure. */
        private static int pattesDuBloc;
        private static int allureMax = -1;
        private static int allureChangements;
        private static int allureDAvant = -2;
        /** La phase du cycle au serveur au tick d'avant ; la phase doit avancer. */
        private static boolean marcheurDuBloc;

        private static void suivreLesPattes(byte[] predit, byte[] serveur) {
            dev.axion.physics.AssemblyStateView.Walker p = dev.axion.physics.AssemblyStateView.walker(predit);
            dev.axion.physics.AssemblyStateView.Walker s = dev.axion.physics.AssemblyStateView.walker(serveur);
            if (p == null || s == null || p.legs().size() != s.legs().size()) {
                return;
            }
            marcheurDuBloc = true;
            pattesDuBloc = s.legs().size();
            allureMax = Math.max(allureMax, s.gait());
            if (allureDAvant != -2 && s.gait() != allureDAvant) {
                allureChangements++;
            }
            allureDAvant = s.gait();
            if (tick < ATTENTE) {
                return;
            }
            double phase = Math.abs(p.phase() - s.phase());
            phase = Math.min(phase, 1.0 - phase);
            double pied = 0;
            double cible = 0;
            int appuis = 0;
            for (int i = 0; i < s.legs().size(); i++) {
                dev.axion.physics.AssemblyStateView.Leg a = p.legs().get(i);
                dev.axion.physics.AssemblyStateView.Leg b = s.legs().get(i);
                if (a.stance() != b.stance() || a.onGround() != b.onGround()) {
                    appuis++;
                } else if (a.stance() && a.onGround()) {
                    pied = Math.max(pied, distance(a.foot(), b.foot()));
                }
                cible = Math.max(cible, distance(a.target(), b.target()));
            }
            if (p.gait() != s.gait()) {
                pattesAllureDifferente++;
            }
            if (p.resting() != s.resting()) {
                pattesRepos++;
            }
            if (appuis > 0) {
                pattesAppuiDifferent++;
            }
            if (!memeCommande(p.forward(), s.forward()) || !memeCommande(p.turn(), s.turn())
                    || p.strafe() != s.strafe() || p.heightCommand() != s.heightCommand()) {
                pattesCommandeDifferente++;
                if (commandesDivergentes.size() < 12) {
                    commandesDivergentes.add(String.format(Locale.ROOT, "tick %d : avance %.3f prédite, %.3f au serveur ;"
                            + " virage %.3f, %.3f ; phase %.3f, %.3f", tick, p.forward(), s.forward(), p.turn(), s.turn(),
                            p.phase(), s.phase()));
                }
            }
            // Tick, écart de phase (cycle), pied posé (m), cible (m), pattes dont l'appui diffère, hauteur du corps (m).
            pattesSuivies.add(new double[] {tick, phase, pied, cible, appuis, Math.abs(p.bodyHeight() - s.bodyHeight())});
        }

        private static double distance(float[] a, float[] b) {
            return Math.sqrt(Math.pow(a[0] - b[0], 2) + Math.pow(a[1] - b[1], 2) + Math.pow(a[2] - b[2], 2));
        }

        /**
         * La plus grande différence que deux commandes de marche peuvent avoir sans que ce soit un autre tick : la direction
         * que le natif rampe d'un tiers de pour cent près d'un monde à l'autre (relevé : 0,150 contre 0,150, puis 0,300
         * contre 0,299 ; un tick d'écart en vaudrait 0,15).
         */
        private static final float COMMANDE_PRES = 0.01f;

        /** Deux commandes de marche : égales à {@link #COMMANDE_PRES} près, ou toutes deux « celle du conducteur » (NaN). */
        private static boolean memeCommande(float a, float b) {
            return Float.isNaN(a) ? Float.isNaN(b) : Math.abs(a - b) <= COMMANDE_PRES;
        }

        /** Un pire écart d'une colonne des relevés des pattes, sur une tranche de ticks. */
        private static double pireDesPattes(int colonne, int depuis, int jusqua) {
            return pattesSuivies.stream().filter(e -> e[0] >= depuis && e[0] < jusqua).mapToDouble(e -> e[colonne]).max()
                    .orElse(Double.NaN);
        }

        /** Le plus grand écart du pied posé, de la phase et de la cible qu'un marcheur peut avoir sans que la prédiction diverge. */
        private static final double PATTE_PIED_MAX = 0.05;
        private static final double PATTE_PHASE_MAX = 0.05;

        /**
         * {@return le verdict MARCHE (ADR-219 D8, CAP-64)} Le monde prédit a porté les pattes comme le serveur : même
         * allure, phase du cycle, mêmes appuis, pieds posés au même point, même commande, et aucun écart qui grandit — le
         * pire écart de la seconde moitié de la marche ne passe pas celui de la première de plus d'un tiers, plancher
         * d'un millimètre.
         */
        private static String marche(Prediction boucle) {
            int n = pattesSuivies.size();
            int debut = pattesSuivies.isEmpty() ? 0 : (int) pattesSuivies.get(0)[0];
            int fin = pattesSuivies.isEmpty() ? 0 : (int) pattesSuivies.get(n - 1)[0] + 1;
            int milieu = (debut + fin) / 2;
            double[][] pires = new double[3][2];
            for (int colonne = 1; colonne <= 3; colonne++) {
                pires[colonne - 1][0] = pireDesPattes(colonne, debut, milieu);
                pires[colonne - 1][1] = pireDesPattes(colonne, milieu, fin);
            }
            double pied = pattesSuivies.stream().mapToDouble(e -> e[2]).max().orElse(Double.NaN);
            double phase = pattesSuivies.stream().mapToDouble(e -> e[1]).max().orElse(Double.NaN);
            double cible = pattesSuivies.stream().mapToDouble(e -> e[3]).max().orElse(Double.NaN);
            double hauteur = pattesSuivies.stream().mapToDouble(e -> e[5]).max().orElse(Double.NaN);
            boolean cumul = false;
            for (double[] moitie : pires) {
                cumul |= moitie[1] > moitie[0] * 4.0 / 3.0 + 0.001;
            }
            boolean reussi = n >= 20 && boucle.matches() > 0 && pied <= PATTE_PIED_MAX && phase <= PATTE_PHASE_MAX
                    && pattesAllureDifferente == 0 && pattesRepos == 0 && pattesCommandeDifferente == 0 && !cumul
                    && allureMax >= 0;
            return String.format(Locale.ROOT, "MARCHE : %s — %d patte(s) au bloc d'état, %d correction(s) comparées (au"
                    + " moins 20) ; pire écart d'un pied posé %.4f m (au plus %.2f), de la phase du cycle %.4f (au plus"
                    + " %.2f), de la cible d'un pas %.4f m, de la hauteur du corps %.4f m ; corrections où l'allure"
                    + " diffère %d, l'arrêt du cycle %d, la commande %d, l'appui d'une patte %d ; allure la plus haute"
                    + " vue %d, %d changement(s) d'allure ; écart d'une moitié à l'autre de la marche (pied %.4f puis"
                    + " %.4f, phase %.4f puis %.4f, cible %.4f puis %.4f) : %s ; %d correction(s) confirmées",
                    reussi ? "réussi" : "ÉCHOUÉ", pattesDuBloc, n, pied, PATTE_PIED_MAX, phase, PATTE_PHASE_MAX, cible,
                    hauteur, pattesAllureDifferente, pattesRepos, pattesCommandeDifferente, pattesAppuiDifferent,
                    allureMax, allureChangements, pires[1][0], pires[1][1], pires[0][0], pires[0][1], pires[2][0],
                    pires[2][1], cumul ? "il grandit" : "il ne grandit pas", boucle.matches());
        }

        /** Les ticks du client depuis le début de l'essai. */
        private static long ticksClient;

        static {
            if (DELAI_MS >= 0) {
                ClientPrediction.observeAcknowledgements(Client::noterLAcquittement);
                ClientPrediction.observe((predit, serveur) -> {
                    if (predit == null) {
                        sansPrediction++;
                        return;
                    }
                    acquitter(predit, serveur);
                    dev.axion.physics.AssemblyStateView.Vehicle vp = dev.axion.physics.AssemblyStateView.vehicle(predit);
                    dev.axion.physics.AssemblyStateView.Vehicle vs = dev.axion.physics.AssemblyStateView.vehicle(serveur);
                    if (vp != null && vs != null && vp.wheels().size() == vs.wheels().size()) {
                        double pire = 0;
                        for (int r = 0; r < vp.wheels().size(); r++) {
                            pire = Math.max(pire, Math.abs(vp.wheels().get(r).torque() - vs.wheels().get(r).torque()));
                        }
                        ecartsCouple.add(pire);
                        suivreLeTrain(vp, vs);
                        rejouerSurLeServeur(vs);
                        coupleServeurMax = Math.max(coupleServeurMax, vs.wheels().stream()
                                .mapToDouble(w -> Math.abs(w.torque())).max().orElse(0));
                    }
                    dev.axion.physics.AssemblyStateView.Errors e =
                            dev.axion.physics.AssemblyStateView.errors(predit, serveur);
                    suivreLeCouplage(predit, serveur);
                    suivreLesPattes(predit, serveur);
                    if (CITERNE_CLIENT && vp != null && vs != null) {
                        suivreLesContenus(vp, vs);
                    }
                    if (BRAS_CLIENT) {
                        suivreLeBras(predit, serveur);
                    }
                    if (e != null && e.velocity() > 1.0 && corpsDivergents.size() < 12) {
                        corpsDivergents.add(corpsDivergents(tick, predit, serveur));
                    }
                    if (e != null) {
                        ecarts.add(new double[] {e.position(), e.rotation(), e.velocity(), tick,
                                ClientPrediction.loop() == null ? -1 : ClientPrediction.loop().pending()});
                    }
                });
            }
        }

        private Client() {}

        /** Chaque acquittement : l'heure, le tick de l'essai, puis ce que {@link ClientPrediction.Acknowledgement} porte. */
        private static final List<String> latences = new ArrayList<>();
        private static final java.util.ArrayDeque<String> derniersAcquittements = new java.util.ArrayDeque<>();
        private static final int ACQUITTEMENTS_CITES = 16;
        private static final List<String> coupures = new ArrayList<>();
        private static final List<String> retardsDuClient = new ArrayList<>();
        private static final java.util.Map<String, StringBuilder> coutsDesControleurs = new java.util.TreeMap<>();
        private static String refusVu = "";
        private static long collecteVue;

        /** L'origine d'une prédiction coupée : les derniers acquittements, les ticks longs du client, le ramasse-miettes. */
        private static void suivreLaLatence() {
            long collecte = ramasseMiettesMs();
            if (depuisLeTick * 1e6 > TICK_LONG_NANOS) {
                retardsDuClient.add(String.format(Locale.ROOT, "tick %d du client (essai %d) parti %.0f ms après le"
                        + " précédent, dont %d ms de ramasse-miettes, à l'heure %d", ticksClient, tick, depuisLeTick,
                        collecte - collecteVue, System.currentTimeMillis()));
            }
            collecteVue = collecte;
            releverLesControleurs(ClientPrediction.controllerCosts(), coutsDesControleurs);
            String refus = ClientPrediction.refusal();
            // Deux mesures au-dessus du seuil ne diffèrent que par leurs chiffres : une seule coupure.
            boolean suite = !refusVu.isEmpty() && !refus.isEmpty();
            if (!refus.equals(refusVu) && !suite) {
                coupures.add((refus.isEmpty() ? "rétablie" : "coupée — " + refus) + " ; tick " + tick
                        + " de l'essai, à l'heure " + System.currentTimeMillis()
                        + (refus.isEmpty() ? "" : " ; derniers acquittements (tick serveur/séquence/file/ping/latence) :"
                                + String.join("", derniersAcquittements)));
            }
            refusVu = refus;
        }

        private static void noterLAcquittement(ClientPrediction.Acknowledgement lu) {
            latences.add(String.format(Locale.ROOT, "%d;%d;%d;%d;%d;%.1f;%.1f;%d;%d", System.currentTimeMillis()
                    - (System.nanoTime() - lu.receivedNanos()) / 1_000_000L, tick, lu.serverTick(), lu.sequence(), lu.queued(),
                    lu.pingMillis(), lu.latencyMillis(), ClientPrediction.predicting() ? 1 : 0,
                    ClientPrediction.loop() == null ? -1 : ClientPrediction.loop().replays()));
            derniersAcquittements.addLast(String.format(Locale.ROOT, " %d/%d/%d/%.0f/%.0f", lu.serverTick(), lu.sequence(),
                    lu.queued(), lu.pingMillis(), lu.latencyMillis()));
            if (derniersAcquittements.size() > ACQUITTEMENTS_CITES) {
                derniersAcquittements.removeFirst();
            }
        }

        /** {@return ce que ce client a mesuré de ses contrôleurs prédits (ADR-167 D10), une ligne par contrôleur} */
        private static List<String> controleursPredits() {
            return ClientPrediction.controllerCosts().stream().map(cout -> String.format(Locale.ROOT, "contrôleur prédit %s :"
                    + " %d appel(s), moyenne %.1f µs, pire %.1f µs ; %s", cout.id(), cout.calls(), cout.meanNanos() / 1e3,
                    cout.worstNanos() / 1e3, (cout.disabled() ? "DÉSACTIVÉ : " + cout.reason() : "actif") + " ; appel par"
                            + " appel (µs) :" + coutsDesControleurs.getOrDefault(cout.id(), new StringBuilder()))).toList();
        }

        /**
         * Les deux mondes au même pas : la séquence acquittée, la position que la prédiction lui a donnée, celle du serveur.
         * La réponse à l'appui s'y lit des deux côtés, à la même entrée, sans la latence.
         */
        private static final List<double[]> acquittements = new ArrayList<>();

        private static void acquitter(byte[] predit, byte[] serveur) {
            double[] p = dev.axion.physics.AssemblyStateView.position(predit);
            double[] s = dev.axion.physics.AssemblyStateView.position(serveur);
            Prediction boucle = ClientPrediction.loop();
            if (p != null && s != null && boucle != null) {
                acquittements.add(new double[] {tick, boucle.lastAppliedSequence(), p[0], p[1], p[2], s[0], s[1], s[2]});
            }
        }

        /** L'heure du tick précédent du client, et le temps passé depuis à ce tick-ci, en millisecondes. */
        private static long tickPrecedent;
        private static double depuisLeTick;

        /**
         * Chaque tick du client. Le nom de la méthode est à elle : EventBus 6 nomme le gestionnaire qu'il génère
         * d'après le paquet, le nom simple de la classe, la méthode et l'événement, et un {@code Client.tick} de
         * {@link EssaiAddonsExiges} y aurait pris sa place.
         */
        @SubscribeEvent
        public static void conduire(TickEvent.ClientTickEvent event) {
            if (DELAI_MS < 0 || fini || event.phase != TickEvent.Phase.START) {
                return;
            }
            ticksClient++;
            long maintenant = System.nanoTime();
            depuisLeTick = tickPrecedent == 0 ? 0 : (maintenant - tickPrecedent) / 1e6;
            tickPrecedent = maintenant;
            suivreLaLatence();
            releverLeCout();
            Minecraft minecraft = Minecraft.getInstance();
            if (!annonce) {
                annonce = true;
                LOGGER.info("[essai] client de la prédiction : {} ms par sens", DELAI_MS);
                if (FILM) {
                    Tournage.reglerLesOptions(minecraft);
                }
            }
            if (!connecte) {
                connecter(minecraft);
                return;
            }
            // Au volant, la conduite part : un véhicule endormi ne produit pas de correction, et seule l'entrée le
            // réveille. La trajectoire dit à chaque tick si la prédiction tourne.
            if (minecraft.player == null) {
                return;
            }
            if (CONNEXION_SEULE) {
                fini = true;
                LOGGER.info("[essai] connexion seule : en jeu en {} tentative(s)", tentatives);
                try {
                    Files.write(minecraft.gameDirectory.toPath().resolve("rapport-prediction.txt"),
                            List.of("connexion seule : en jeu en " + tentatives + " tentative(s)"), StandardCharsets.UTF_8);
                } catch (IOException faute) {
                    LOGGER.error("[essai] rapport non écrit : {}", faute.toString());
                }
                minecraft.level.disconnect();
                fermerRelais();
                minecraft.stop();
                return;
            }
            if (!(minecraft.player.getVehicle() instanceof AxionEntity assembly) || !assembly.drivenBy(minecraft.player)) {
                if (tick < 0 && ++enJeu > VOLANT_MAX) {
                    echec(minecraft, "jamais au volant en " + VOLANT_MAX / 20 + " s");
                }
                if (TP_CLIENT && tick >= 0 && ++horsVolant == 100) {
                    echec(minecraft, "plus au volant depuis 5 s après la téléportation");
                }
                return;
            }
            if ((FILM || ATTENTE_STABLE) && tick < 0) {
                // Un modèle lourd se prépare d'abord chez le client, et la file des entrées se règle : le film part
                // sur une prédiction qui tient. De même l'essai du passager : un client figé à son premier rendu rattrape
                // ses ticks d'un coup, et la latence de la file coupe la prédiction à l'appui.
                predictionTenue = ClientPrediction.predicting() ? predictionTenue + 1 : 0;
                if (++enJeu > VOLANT_MAX) {
                    echec(minecraft, "prédiction jamais stable en " + VOLANT_MAX / 20 + " s");
                }
                if (predictionTenue < PREDICTION_STABLE) {
                    return;
                }
            }
            forcerLeCalage(minecraft);
            boolean estPret = clientPret(minecraft);
            // Un engin garé s'endort, et sa correction suivante, qui ouvre le monde prédit, peut tarder d'une seconde : la
            // bascule attend que la prédiction ait lu la variable d'avant.
            boolean bascule = tick == BASCULE - 2 && !BASCULER.isEmpty() && !ClientPrediction.predicting();
            if (!APPUI_FIXE && (tick == AVANT_L_APPUI && !estPret || bascule)) {
                // L'horloge de l'essai s'arrête : la prédiction tourne et se relève, l'appui attend.
                if (++attendus > VOLANT_MAX) {
                    echec(minecraft, "client jamais prêt en " + VOLANT_MAX / 20 + " s : prédiction "
                            + (ClientPrediction.predicting() ? "tenue" : "coupée (" + ClientPrediction.refusal() + ")")
                            + ", écran " + (minecraft.screen == null ? "aucun" : dernierEcran));
                    return;
                }
                noter(assembly, false, false);
                return;
            }
            tick++;
            if (FILM && tournage == null) {
                camera = new net.minecraft.world.entity.decoration.ArmorStand(
                        net.minecraft.world.entity.EntityType.ARMOR_STAND, minecraft.level);
                camera.setInvisible(true);
                minecraft.setCameraEntity(camera);
                tournage = new Tournage(minecraft.gameDirectory.toPath().resolve("axion-film").resolve("images"),
                        "AXION ENGINE, C-33");
            }
            if (LONGUE > 0) {
                suivreLaPisteLongue(assembly);
            }
            if (VITESSE_CLIENT > 0) {
                suivreLaVitesse(minecraft, assembly);
                SuiviDesChunks.Client.tick(minecraft, assembly, ClientPrediction.predicting());
            }
            boolean avant = RAILS_CLIENT ? tick >= ATTENTE && tick < ATTENTE + TRACTION
                    : !LEVIER_CLIENT && (VITESSE_CLIENT > 0 ? tick >= ATTENTE && tickFinDeVitesse < 0
                    : LONGUE > 0 ? tick >= ATTENTE && tickArrivee < 0
                    : tick >= ATTENTE && tick < ATTENTE + ACCELERE + BRAQUE);
            boolean gauche = !RAILS_CLIENT && !LEVIER_CLIENT && !CHOC_CLIENT && LONGUE == 0 && VITESSE_CLIENT == 0
                    && tick >= ATTENTE + ACCELERE && tick < ATTENTE + ACCELERE + BRAQUE;
            if (BASCULE < ATTENTE) {
                minecraft.options.keyJump.setDown(tick < ATTENTE);
            }
            minecraft.options.keyUp.setDown(avant);
            minecraft.options.keyLeft.setDown(gauche);
            // Prolongé, l'essai freine après le virage : sans quoi le véhicule sort du sol, tombe, et sa culbute
            // brouille la mesure de la cadence.
            minecraft.options.keyDown.setDown(LEVIER_CLIENT ? tick >= ATTENTE + LEVIER_FREINE : PROLONGER_S > 0
                    && (LONGUE > 0 ? tickArrivee >= 0 : tick >= ATTENTE + ACCELERE + BRAQUE));
            if (tick == ATTENTE - 2) {
                for (int i = 0; i < RAPPORTS; i++) {
                    EntreesScriptees.presser(dev.axion.api.input.InputAction.GEAR_UP);
                }
            }
            basculer(assembly);
            if (LEVIER_CLIENT) {
                manoeuvrerLeLevier(assembly);
            }
            noter(assembly, avant, gauche);
            if (GEL_CLIENT) {
                suivreLeGel(assembly);
            }
            if (TP_CLIENT) {
                suivreLaTeleportation(minecraft, assembly);
            }
            if (CHOC_CLIENT) {
                suivreLeChoc(assembly);
            }
            if (DISTANCES_CLIENT > 0) {
                distancesMax = Math.max(distancesMax, assembly.distanceScale());
                ticksALEchelle += assembly.distanceScale() > 0.9 * DISTANCES_CLIENT ? 1 : 0;
            }
            if (ECHELLE_CLIENT > 0) {
                suivreLEchelle(assembly);
            }
            if (PASSAGER_CLIENT) {
                suivreLePassager(minecraft, assembly);
            }
            if (CHARGE_CLIENT > 0) {
                suivreLaCharge(assembly);
            }
            int[] proxies = ClientPrediction.proxyCounts();
            proxiesAssemblies = Math.max(proxiesAssemblies, proxies[0]);
            proxiesEntites = Math.max(proxiesEntites, proxies[1]);
            if (tick == 100 && assembly.predictedView() != null) {
                // ADR-168 D6 : VehicleControl.state() se lit au client pour le véhicule prédit.
                dev.axion.api.vehicle.VehicleView etat = assembly.predictedView();
                vueAuClient = String.format(Locale.ROOT, "état lu au client au tick 100 : %.2f m/s, %.0f tr/min, rapport"
                        + " %d, %d roue(s)", etat.speed(), etat.rpm(), etat.gear(), etat.wheels().size());
            }
            if (tick % 20 == 0) {
                LOGGER.info(String.format(Locale.ROOT, "[essai] client : tick %d, avant %b, forwardImpulse %.2f,"
                        + " corrections reçues %d, interpolation %b, prédit %b", tick, avant,
                        minecraft.player.input.forwardImpulse,
                        dev.axion.forge.net.EssaiReseau.correctionsRecues(minecraft.getConnection().getConnection()),
                        assembly.interpolating(), ClientPrediction.predicting()));
            }
            if (LONGUE > 0 && tickArrivee < 0 && tick > ATTENTE + LONGUE_MAX_S * 20) {
                echec(minecraft, String.format(Locale.ROOT, "piste longue : %.0f bloc(s) parcourus en %d s, %d attendus",
                        parcouru, LONGUE_MAX_S, LONGUE - MARGE_DE_PISTE));
            }
            int fin = VITESSE_CLIENT > 0 ? tickFinDeVitesse < 0 ? Integer.MAX_VALUE : tickFinDeVitesse + RELACHE
                    : LONGUE > 0 ? tickArrivee < 0 ? Integer.MAX_VALUE : tickArrivee + RELACHE + PROLONGER_S * 20
                    : ATTENTE + ACCELERE + BRAQUE + RELACHE + PROLONGER_S * 20;
            if (tick == fin) {
                fini = true;
                terminer(minecraft);
            }
        }

        /**
         * Les ticks où le levier monte, et, depuis l'appui, celui où il redescend puis celui du frein. La descente est tenue
         * plus longtemps que la montée : la cadence des entrées (0, 1 ou 2 par tick) ne rend pas le même nombre de pas, et
         * la borne basse arrête le levier à zéro.
         */
        private static final int LEVIER_COURSE = 20;
        private static final int LEVIER_DESCEND = 60;
        private static final int LEVIER_REDESCENTE = 30;
        private static final int LEVIER_FREINE = 100;
        /** La position prédite au tick d'avant ; NaN avant le premier relevé. */
        private static double levierAvant = Double.NaN;
        /** Sa position au premier relevé, avant que la touche n'ait porté. */
        private static double levierRepos;
        /** Le premier tick où la prédiction, puis le serveur, montrent le levier monté ; -1 avant. */
        private static int levierPredit = -1;
        private static int levierRecu = -1;
        /** Les ticks où le levier prédit a reculé sous une commande, ou bougé lâché ; ceux sans prédiction. */
        private static int levierReculs;
        private static int levierSansPrediction;
        /** La position lâchée en haut, prédite puis reçue du serveur, et les mêmes au dernier relevé. */
        private static double[] levierPalier = {Double.NaN, Double.NaN};
        private static double[] levierFin = {Double.NaN, Double.NaN};
        /** Les démentis des variables et les rejeux à l'appui. */
        private static long levierDementis = -1;
        private static long levierRejeux;

        /**
         * ADR-208, tranche 3 : monte la manette à la commande 1, la lâche, la redescend à la commande 2, et relève à
         * chaque tick ce que la prédiction en dit, puis le serveur. La position lue au début d'un tick est celle des
         * entrées d'avant : la commande pressée à ce tick ne part qu'à sa fin.
         */
        private static void manoeuvrerLeLevier(AxionEntity assembly) {
            boolean monte = tick >= ATTENTE && tick < ATTENTE + LEVIER_COURSE;
            boolean descend = tick >= ATTENTE + LEVIER_DESCEND && tick < ATTENTE + LEVIER_DESCEND + LEVIER_REDESCENTE;
            if (SOURIS_CLIENT) {
                sourisATourner += monte ? SOURIS_PAS : descend ? -SOURIS_PAS : 0;
            } else {
                EntreesScriptees.tenir(1, monte);
                EntreesScriptees.tenir(2, descend);
            }
            if (tick < ATTENTE) {
                return;
            }
            if (SOURIS_CLIENT) {
                suivreLaSouris(assembly);
            }
            dev.axion.entity.PredictedVariables predites = ClientPrediction.predictedVariables();
            dev.axion.definition.Seating seating = assembly.declaredSeating();
            int rang = seating == null ? -1 : seating.variables().indexOf(MANETTE);
            if (predites == null || rang < 0 || rang >= assembly.receivedVariables().count()) {
                levierSansPrediction++;
                return;
            }
            double predit = predites.values()[rang];
            double recu = assembly.receivedVariables().value(rang);
            Prediction boucle = ClientPrediction.loop();
            if (levierDementis < 0) {
                levierDementis = predites.disagreements();
                levierRejeux = boucle == null ? 0 : boucle.replays() + boucle.accepted();
                levierRepos = predit;
            }
            if (levierPredit < 0 && predit > levierRepos) {
                levierPredit = tick - ATTENTE;
            }
            if (levierRecu < 0 && recu > levierRepos) {
                levierRecu = tick - ATTENTE;
            }
            int depuis = tick - ATTENTE;
            // La souris d'un tick part avec l'entrée du tick d'après : ses bornes se décalent d'un tick.
            int retard = SOURIS_CLIENT ? 1 : 0;
            boolean recule = depuis > 0 && depuis <= LEVIER_COURSE + retard ? predit < levierAvant
                    : depuis > LEVIER_COURSE + 1 + retard && depuis <= LEVIER_DESCEND ? predit != levierAvant
                    : depuis > LEVIER_DESCEND && depuis <= LEVIER_DESCEND + LEVIER_REDESCENTE + retard
                            ? predit > levierAvant
                            : depuis > LEVIER_DESCEND + LEVIER_REDESCENTE + 1 + retard && predit != levierAvant;
            if (recule) {
                levierReculs++;
            }
            levierAvant = predit;
            if (depuis == LEVIER_DESCEND) {
                levierPalier = new double[] {predit, recu};
            }
            levierFin = new double[] {predit, recu};
        }

        /** Les degrés de vue que la souris d'un tick monte ou descend, et ceux que la prochaine image tournera. */
        private static final float SOURIS_PAS = 2f;
        private static float sourisATourner;
        /** Le regard libre : pris, tourné d'un coup de {@link #LIBRE_TOUR} degrés, relâché ; en ticks depuis l'appui. */
        private static final int LIBRE_DEBUT = 110;
        private static final int LIBRE_FIN = 140;
        private static final float LIBRE_TOUR = 30f;
        /** Le tangage de la vue avant la souris, et son plus grand écart tant que la souris est tenue. */
        private static float vueTangage = Float.NaN;
        private static float vueEcart;
        /** Au début du regard libre : le lacet de la vue et le regard reçu du serveur ; à sa fin, les mêmes. */
        private static float[] libreAvant = {Float.NaN, Float.NaN};
        private static float[] libreApres = {Float.NaN, Float.NaN};
        private static double libreLevier = Double.NaN;

        /**
         * Le tour de souris d'un tick, au début de l'image et avant qu'elle ne soit reprise : ce que fait
         * {@code MouseHandler.turnPlayer}, que la fenêtre d'essai, sans souris capturée, n'appelle pas.
         */
        @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
        public static void tournerLaSouris(TickEvent.RenderTickEvent event) {
            Minecraft minecraft = Minecraft.getInstance();
            if (!SOURIS_CLIENT || fini || event.phase != TickEvent.Phase.START || minecraft.player == null
                    || sourisATourner == 0f) {
                return;
            }
            // Entity.turn ajoute 0,15 degré par unité ; monter la vue retranche du tangage.
            minecraft.player.turn(0.0, -sourisATourner / 0.15);
            sourisATourner = 0f;
        }

        /** Relève que la caméra ne tourne pas sous la souris tenue, puis que le regard libre la rend. */
        private static void suivreLaSouris(AxionEntity assembly) {
            Minecraft minecraft = Minecraft.getInstance();
            int depuis = tick - ATTENTE;
            if (depuis == 0) {
                vueTangage = minecraft.player.getXRot();
            }
            if (depuis <= LIBRE_DEBUT) {
                vueEcart = Math.max(vueEcart, Math.abs(minecraft.player.getXRot() - vueTangage));
            }
            Float regard = assembly.receivedReadings().get("seat.conducteur.look_yaw");
            float recu = regard == null ? Float.NaN : (float) Math.toDegrees(regard);
            if (depuis == LIBRE_DEBUT) {
                libreAvant = new float[] {minecraft.player.getYRot(), recu};
                EntreesScriptees.regardLibre(true);
            }
            if (depuis == LIBRE_DEBUT + 2) {
                minecraft.player.turn(LIBRE_TOUR / 0.15, 0.0);
            }
            if (depuis == LIBRE_FIN) {
                libreApres = new float[] {minecraft.player.getYRot(), recu};
                dev.axion.entity.PredictedVariables predites = ClientPrediction.predictedVariables();
                dev.axion.definition.Seating seating = assembly.declaredSeating();
                int rang = seating == null ? -1 : seating.variables().indexOf(MANETTE);
                libreLevier = predites == null || rang < 0 ? Double.NaN : predites.values()[rang];
                EntreesScriptees.regardLibre(false);
            }
        }

        /**
         * {@return le verdict de la souris} Le levier monte et redescend comme à la touche, la vue n'a pas tourné tant
         * que la souris était tenue, le regard libre la rend sans bouger le levier, et le serveur renvoie le regard.
         */
        private static String souris() {
            dev.axion.entity.PredictedVariables predites = ClientPrediction.predictedVariables();
            long dementis = predites == null || levierDementis < 0 ? -1 : predites.disagreements() - levierDementis;
            float vue = net.minecraft.util.Mth.wrapDegrees(libreApres[0] - libreAvant[0]);
            float envoye = net.minecraft.util.Mth.wrapDegrees(libreApres[1] - libreAvant[1]);
            boolean reussi = levierPredit >= 0 && levierPredit <= 3 && levierRecu > levierPredit && levierReculs == 0
                    && levierSansPrediction == 0 && dementis == 0 && levierPalier[0] > 0.3
                    && (float) levierPalier[0] == (float) levierPalier[1] && levierFin[0] == 0.0 && levierFin[1] == 0.0
                    && vueEcart < 0.01f && Math.abs(vue - LIBRE_TOUR) < 3f && Math.abs(envoye - LIBRE_TOUR) < 5f
                    && libreLevier == 0.0;
            return String.format(Locale.ROOT, "SOURIS : %s — monté dans la prédiction %d tick(s) après le premier"
                    + " mouvement (au plus 3), chez le serveur vu au tick %d ; lâché à %.4f, au serveur %.4f (au moins"
                    + " 0,3, égaux) ; fini à %.4f, au serveur %.4f (zéro) ; %d recul(s), %d tick(s) sans prédiction, %d"
                    + " correction(s) démentant sa position (aucune) ; tangage de la vue tenue écarté de %.3f° au plus"
                    + " (moins de 0,01°) ; regard libre : la vue a tourné de %.1f°, le serveur renvoie %.1f° (%.0f°"
                    + " demandés), le levier à %.4f (zéro)",
                    reussi ? "réussi" : "ÉCHOUÉ", levierPredit, levierRecu, levierPalier[0], levierPalier[1],
                    levierFin[0], levierFin[1], levierReculs, levierSansPrediction, dementis, vueEcart, vue, envoye,
                    LIBRE_TOUR, libreLevier);
        }

        /**
         * {@return le verdict du levier} Il monte dans la prédiction avant que le serveur ne le dise, ne recule jamais sous
         * sa commande, reste lâché, redescend à zéro, finit comme au serveur, et aucune correction n'a démenti sa
         * position.
         */
        private static String levier() {
            dev.axion.entity.PredictedVariables predites = ClientPrediction.predictedVariables();
            Prediction boucle = ClientPrediction.loop();
            long dementis = predites == null || levierDementis < 0 ? -1 : predites.disagreements() - levierDementis;
            long rejeux = boucle == null ? -1 : boucle.replays() + boucle.accepted() - levierRejeux;
            boolean reussi = levierPredit >= 0 && levierPredit <= 2 && levierRecu > levierPredit && levierReculs == 0
                    && levierSansPrediction == 0 && dementis == 0 && levierPalier[0] > 0.3
                    && (float) levierPalier[0] == (float) levierPalier[1]
                    && Math.abs(levierFin[0] - MANETTE_BASSE) < 1e-6 && Math.abs(levierFin[1] - MANETTE_BASSE) < 1e-6;
            return String.format(Locale.ROOT, "LEVIER : %s — monté dans la prédiction %d tick(s) après l'appui (au plus 2),"
                    + " chez le serveur vu au tick %d ; lâché à %.4f, au serveur %.4f (au moins 0,3, égaux) ; fini à %.4f,"
                    + " au serveur %.4f (sa borne basse) ; %d recul(s), %d tick(s) sans prédiction, %d correction(s) démentant sa"
                    + " position (aucune) ; %d rejeu(x) de la physique depuis l'appui (relevé, pas un critère)",
                    reussi ? "réussi" : "ÉCHOUÉ", levierPredit, levierRecu, levierPalier[0], levierPalier[1], levierFin[0],
                    levierFin[1], levierReculs, levierSansPrediction, dementis, rejeux);
        }

        /** Le temps laissé à la conduite droite pour parcourir la piste longue, en secondes. */
        private static final int LONGUE_MAX_S = 240;
        /** Ce que la piste longue garde au bout, en blocs : le véhicule y freine. */
        private static final int MARGE_DE_PISTE = 250;
        private static Vec3 departLongue;
        private static double parcouru;
        /** Le tick où le véhicule a parcouru la piste longue, et où il freine ; -1 avant. */
        private static int tickArrivee = -1;
        private static boolean predisaitALArrivee;
        /** Le plus grand nombre de tracés de l'overlay {@code clusters} vus à un tick du client pendant la piste longue. */
        private static int clustersTraces;

        /**
         * CAP-107 : les ticks de suite à 95 % de la vitesse demandée qu'il faut avant de lâcher l'accélérateur (cinq secondes),
         * le temps laissé à l'engin pour y arriver (une minute : au-delà, l'essai finit et dit ce qu'il a vu), et jusqu'où
         * le client cherche, devant l'engin, où son terrain cesse d'être chargé.
         */
        static final int VITESSE_TENUE_TICKS = 100;
        private static final int VITESSE_MAX_TICKS = 1200;
        private static final int DEVANT_CLIENT_MAX = 640;
        /** Le rayon des tuiles de collision du monde prédit : 3 tuiles de 16 blocs (`world.tile_radius`). */
        private static final int RAYON_DES_TUILES = 48;
        private static int tickFinDeVitesse = -1;
        private static int ticksVitessePredite;
        private static double vitessePrediteMax;
        private static double vitesseServeurMax;
        private static int ticksSansPredictionEnVol;
        private static int ticksArretesAuClient;
        private static int ticksDeVol;
        private static double vitesseServeurCourante;
        /** La vitesse que le serveur donne à l'engin au premier tick où la prédiction se coupe alors qu'il roule (m/s), et ce tick. */
        private static double vitesseDeLaPremiereCoupure = Double.NaN;
        private static int tickDeLaPremiereCoupure = -1;
        private static int ticksSansColonneSousLEngin;
        private static int ticksSansColonneProche;
        private static int devantMinClient = Integer.MAX_VALUE;
        private static int devantMaxClient;
        private static float limiteAnnoncee = Float.NaN;
        private static Vec3 departDeVol;
        private static double distanceDeVol;

        /**
         * CAP-107, à chaque tick du client au volant : la vitesse que le monde prédit donne à l'engin et celle que le serveur
         * lui a donnée au dernier état reçu, la limite que le serveur a annoncée, et ce que le client a du terrain devant
         * l'engin. Fixe aussi l'instant où l'on lâche l'accélérateur.
         */
        private static void suivreLaVitesse(Minecraft minecraft, AxionEntity assembly) {
            BodyState racine = ClientPrediction.predictedRoot();
            boolean predit = ClientPrediction.predicting() && racine != null;
            double vitesse = 0.0;
            if (predit) {
                float[] v = racine.linearVelocity();
                vitesse = Math.sqrt((double) v[0] * v[0] + (double) v[1] * v[1] + (double) v[2] * v[2]);
            } else if (tick > ATTENTE) {
                ticksSansPredictionEnVol++;
            }
            vitessePrediteMax = Math.max(vitessePrediteMax, vitesse);
            ticksVitessePredite += vitesse >= 0.95 * VITESSE_CLIENT ? 1 : 0;
            byte[] etat = ClientPrediction.lastServerState();
            dev.axion.physics.AssemblyStateView.Root vu = etat == null ? null
                    : dev.axion.physics.AssemblyStateView.root(etat);
            if (vu != null) {
                float[] v = vu.linear();
                vitesseServeurCourante = Math.sqrt((double) v[0] * v[0] + (double) v[1] * v[1] + (double) v[2] * v[2]);
                vitesseServeurMax = Math.max(vitesseServeurMax, vitesseServeurCourante);
            }
            if (tick > ATTENTE) {
                ticksDeVol++;
                // L'engin arrêté par le serveur (R-648, R-649), l'accélérateur tenu : un tick compté d'après l'état du serveur.
                ticksArretesAuClient += vitesseServeurMax >= 0.95 * VITESSE_CLIENT
                        && vitesseServeurCourante < 0.95 * VITESSE_CLIENT && tickFinDeVitesse < 0 ? 1 : 0;
                if (!predit && tickDeLaPremiereCoupure < 0 && vitesseServeurCourante >= 5.0) {
                    tickDeLaPremiereCoupure = tick;
                    vitesseDeLaPremiereCoupure = vitesseServeurCourante;
                }
            }
            limiteAnnoncee = assembly.announcedSpeedLimit();
            departDeVol = departDeVol == null ? assembly.position() : departDeVol;
            distanceDeVol = departDeVol.distanceTo(assembly.position());
            net.minecraft.client.multiplayer.ClientChunkCache chunks = minecraft.level.getChunkSource();
            int cx = (int) Math.floor(assembly.getX() / 16.0);
            ticksSansColonneSousLEngin += chunks.hasChunk(cx, (int) Math.floor(assembly.getZ() / 16.0)) ? 0 : 1;
            int devant = 0;
            for (int d = 16; d <= DEVANT_CLIENT_MAX; d += 16) {
                if (!chunks.hasChunk(cx, (int) Math.floor((assembly.getZ() - d) / 16.0))) {
                    break;
                }
                devant = d;
            }
            if (vitesse >= 0.3 * VITESSE_CLIENT) {
                devantMinClient = Math.min(devantMinClient, devant);
                devantMaxClient = Math.max(devantMaxClient, devant);
                ticksSansColonneProche += devant < RAYON_DES_TUILES ? 1 : 0;
            }
            if (tickFinDeVitesse < 0 && (ticksVitessePredite >= VITESSE_TENUE_TICKS
                    || tick > ATTENTE + VITESSE_MAX_TICKS)) {
                tickFinDeVitesse = tick;
                LOGGER.info("[essai] client : vitesse {} m/s tenue {} tick(s) sur {} demandés, on lâche au tick {}",
                        VITESSE_CLIENT, ticksVitessePredite, VITESSE_TENUE_TICKS, tick);
            }
        }

        /**
         * {@return le verdict VITESSE (CAP-107, ADR-211 D9, T-1233)} L'engin conduit par un vrai client a tenu la vitesse
         * demandée {@link #VITESSE_TENUE_TICKS} ticks dans le monde prédit, sans que la prédiction se coupe ni qu'une correction
         * le téléporte, le serveur lui a annoncé la limite posée, et ses états prédits sont restés à {@link #ECART_DEPART_M}
         * près de ceux du serveur au même pas (neuf acquittements sur dix). Le reste est relevé, pas jugé : le terrain devant lui.
         */
        private static String vitesse() {
            double[] ecart = ecarts.stream().mapToDouble(e -> e[0]).sorted().toArray();
            int n = ecart.length;
            double p50 = n == 0 ? Double.NaN : ecart[n / 2];
            double p90 = n == 0 ? Double.NaN : ecart[Math.min(n - 1, n * 9 / 10)];
            double maxi = n == 0 ? Double.NaN : ecart[n - 1];
            Prediction boucle = ClientPrediction.loop();
            double[] piste = ClientPrediction.trackCorrections();
            boolean limiteJuste = !Float.isNaN(limiteAnnoncee) && Math.abs(limiteAnnoncee - VITESSE_CLIENT) < 0.5;
            boolean reussi = boucle != null && ticksVitessePredite >= VITESSE_TENUE_TICKS && ticksSansPredictionEnVol == 0
                    && piste[0] == 0 && n > 0 && p90 <= ECART_DEPART_M && limiteJuste;
            return String.format(Locale.ROOT, "VITESSE : %s — %.0f m/s demandés ; vitesse prédite au plus %.1f m/s (celle du"
                    + " serveur à son dernier état reçu : %.1f), %d tick(s) à 95 %% ou plus (%d demandés), %.0f blocs parcourus ;"
                    + " limite annoncée au client %.1f m/s ; prédiction coupée %d tick(s) sur %d de vol (première coupure : %s) ; %s ; écart de position au même pas,"
                    + " %d comparaisons : p50 %.4f m, p90 %.4f m (%.2f admis), max %.4f m ; %d tick(s) où le serveur donnait à l'engin moins de 95 %% de V après l'avoir"
                    + " atteinte, l'accélérateur tenu ; terrain vu du client : colonne sous l'engin absente %d tick(s), chunk chargé devant l'engin de %d"
                    + " blocs au plus près à %d au plus loin, moins de %d blocs devant (le rayon des tuiles) %d tick(s)",
                    reussi ? "réussi" : "ÉCHOUÉ", VITESSE_CLIENT, vitessePrediteMax, vitesseServeurMax, ticksVitessePredite,
                    VITESSE_TENUE_TICKS, distanceDeVol, limiteAnnoncee, ticksSansPredictionEnVol, ticksDeVol,
                    tickDeLaPremiereCoupure < 0 ? "aucune" : String.format(Locale.ROOT, "à %.0f m/s, tick %d",
                            vitesseDeLaPremiereCoupure, tickDeLaPremiereCoupure),
                    boucle == null ? "aucune boucle" : String.format(Locale.ROOT, "%d correction(s) égale(s), %d rejouée(s),"
                            + " %d acceptée(s), %d téléportée(s)", boucle.matches(), boucle.replays(), boucle.accepted(),
                            (long) piste[0]),
                    n, p50, p90, ECART_DEPART_M, maxi, ticksArretesAuClient, ticksSansColonneSousLEngin,
                    devantMinClient == Integer.MAX_VALUE ? -1 : devantMinClient, devantMaxClient, RAYON_DES_TUILES,
                    ticksSansColonneProche);
        }


        /** Relève la distance horizontale parcourue depuis le départ, et dit quand la piste longue est faite. */
        private static void suivreLaPisteLongue(AxionEntity assembly) {
            if (tick < ATTENTE) {
                return;
            }
            Vec3 position = assembly.position();
            if (departLongue == null) {
                departLongue = position;
                // L'overlay des grappes (ADR-207 D6) allumé pour tout le trajet : le film le voit, et le rapport dit s'il a
                // tracé quelque chose chez un client qui n'est pas le serveur.
                dev.axion.forge.client.AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.CLUSTERS, true);
            }
            clustersTraces = Math.max(clustersTraces, dev.axion.forge.client.AxionRenderPass.debugRangesByOverlay()
                    .getOrDefault(dev.axion.debug.DebugOverlays.Overlay.CLUSTERS.rank(), 0));
            parcouru = Math.hypot(position.x - departLongue.x, position.z - departLongue.z);
            if (tickArrivee < 0 && parcouru >= LONGUE - MARGE_DE_PISTE) {
                tickArrivee = tick;
                predisaitALArrivee = ClientPrediction.predicting();
                LOGGER.info(String.format(Locale.ROOT, "[essai] client : %.0f bloc(s) parcourus au tick %d, le véhicule"
                        + " freine", parcouru, tick));
            }
        }

        /**
         * ADR-207 tranche 5 : le verdict LONGUE. Le véhicule prédit a parcouru plus de 1 024 blocs sans interruption — où
         * le monde du serveur et le monde prédit se rebasent —, et le client prédisait encore à l'arrivée. T-415 et T-416
         * jugent, eux, la prédiction sur ce trajet entier.
         */
        private static String longue() {
            boolean reussi = tickArrivee > 0 && parcouru >= 1100 && predisaitALArrivee;
            return String.format(Locale.ROOT, "LONGUE : %s — %.0f bloc(s) parcourus en %d ticks de conduite (au moins 1 100,"
                    + " le seuil de rebasage est 1 024) ; prédiction %s à l'arrivée ; overlay clusters : %d tracé(s) au plus"
                    + " (relevé, pas un critère)", reussi ? "réussi" : "ÉCHOUÉ", parcouru,
                    tickArrivee - ATTENTE, predisaitALArrivee ? "ouverte" : "fermée", clustersTraces);
        }

        /**
         * Chaque image, avant son rendu : les capteurs se branchent sur la connexion en cours, dès l'écran de connexion
         * (défaut ouvert de la connexion, ADR-168 précision 6c-B). Son nom est à elle (voir {@link #conduire}).
         */
        /**
         * Avant chaque image filmée : la caméra suit le véhicule de derrière, dans le sens de sa vitesse, à une distance
         * faite à sa taille, sans à-coup.
         */
        @SubscribeEvent
        public static void cadrer(TickEvent.RenderTickEvent event) {
            if (!FILM || camera == null || fini || event.phase != TickEvent.Phase.START) {
                return;
            }
            Minecraft minecraft = Minecraft.getInstance();
            if (!(minecraft.player != null && minecraft.player.getVehicle() instanceof AxionEntity vehicule)) {
                return;
            }
            Vec3 cible = vehicule.getPosition(event.renderTickTime);
            Vec3 vitesse = vehicule.getDeltaMovement();
            double v = Math.hypot(vitesse.x, vitesse.z);
            if (v > 0.02) {
                dirX += (vitesse.x / v - dirX) * 0.05;
                dirZ += (vitesse.z / v - dirZ) * 0.05;
                double n = Math.hypot(dirX, dirZ);
                dirX /= n;
                dirZ /= n;
            }
            net.minecraft.world.phys.AABB boite = vehicule.getBoundingBox();
            double taille = Math.max(boite.getXsize(), boite.getZsize());
            double recul = 2.0 + 1.1 * taille;
            Vec3 voulu = new Vec3(cible.x - dirX * recul, cible.y + 0.8 + 0.3 * taille, cible.z - dirZ * recul);
            oeil = oeil == null ? voulu : oeil.add(voulu.subtract(oeil).scale(0.15));
            double piedsY = oeil.y - camera.getEyeHeight();
            camera.setPos(oeil.x, piedsY, oeil.z);
            camera.xo = camera.xOld = oeil.x;
            camera.yo = camera.yOld = piedsY;
            camera.zo = camera.zOld = oeil.z;
            Vec3 vise = cible.add(0, 0.6, 0).subtract(oeil);
            float lacet = (float) Math.toDegrees(Math.atan2(-vise.x, vise.z));
            float tangage = (float) -Math.toDegrees(Math.atan2(vise.y, Math.hypot(vise.x, vise.z)));
            camera.setYRot(lacet);
            camera.setXRot(tangage);
            camera.yRotO = lacet;
            camera.xRotO = tangage;
            if (camera instanceof net.minecraft.world.entity.LivingEntity vivante) {
                vivante.yHeadRot = lacet;
                vivante.yHeadRotO = lacet;
            }
        }

        /** Chaque image rendue, pendant la conduite : une image du film, à 60 par seconde. */
        @SubscribeEvent
        public static void filmer(TickEvent.RenderTickEvent event) {
            if (!FILM || tournage == null || fini || event.phase != TickEvent.Phase.END
                    || !tournage.imageAttendue()) {
                return;
            }
            Prediction boucle = ClientPrediction.loop();
            long[] reglage = ClientPrediction.pacingAdjustments();
            String legende = String.format(Locale.ROOT, "Prédiction du véhicule piloté, %d ms par sens, gigue de 0 à %d ms",
                    DELAI_MS, GIGUE_MS);
            String valeurs = boucle == null ? "" : String.format(Locale.ROOT,
                    "latence %.0f ms   corrections égales %d, rejouées %d   cadence : %d tick(s) à deux entrées, %d à"
                            + " aucune", boucle.latencyMillis(), boucle.matches(), boucle.replays(), reglage[0],
                    reglage[1]);
            double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
            tournage.capturer(Minecraft.getInstance().getMainRenderTarget(), legende, valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }

        /** Ferme le film, et écrit son bilan à côté des images, pour l'encodeur. */
        private static void fermerLeFilm(Minecraft minecraft, String motif) {
            if (tournage == null) {
                return;
            }
            String faute = tournage.fermer();
            faute = faute != null ? faute : motif;
            String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s}%n",
                    tournage.images(), tournage.uniques(),
                    faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"");
            tournage = null;
            try {
                Files.writeString(minecraft.gameDirectory.toPath().resolve("axion-film").resolve("termine.json"), bilan,
                        StandardCharsets.UTF_8);
            } catch (IOException faute2) {
                LOGGER.error("[essai] bilan du film non écrit : {}", faute2.toString());
            }
        }

        @SubscribeEvent
        public static void capteursClient(TickEvent.RenderTickEvent event) {
            if (DELAI_MS < 0 || fini || event.phase != TickEvent.Phase.START) {
                return;
            }
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.screen instanceof ConnectScreen ecran) {
                for (java.lang.reflect.Field champ : ConnectScreen.class.getDeclaredFields()) {
                    if (champ.getType() == net.minecraft.network.Connection.class) {
                        try {
                            champ.setAccessible(true);
                            Object connexion = champ.get(ecran);
                            if (connexion != null) {
                                dev.axion.forge.net.CapteurReseau.brancher((net.minecraft.network.Connection) connexion,
                                        "client");
                                dev.axion.forge.net.CapteurReseau.sonder((net.minecraft.network.Connection) connexion);
                            }
                        } catch (ReflectiveOperationException faute) {
                            LOGGER.warn("[capteur] connexion de l'écran illisible : {}", faute.toString());
                        }
                    }
                }
            }
            if (minecraft.getConnection() != null) {
                dev.axion.forge.net.CapteurReseau.brancher(minecraft.getConnection().getConnection(), "client");
            }
        }

        /**
         * Chaque image, après son rendu : la pose dessinée du véhicule prédit, pour juger de sa fluidité image par
         * image (ADR-168, 6c-C). Son nom est à elle (voir {@link #conduire}).
         */
        @SubscribeEvent
        public static void image(TickEvent.RenderTickEvent event) {
            if (DELAI_MS < 0 || fini || event.phase != TickEvent.Phase.END) {
                return;
            }
            compterLesBoites();
            if (!ClientPrediction.predicting()) {
                return;
            }
            AxionEntity vehicule = ClientPrediction.vehicle();
            if (vehicule != null) {
                AxionEntity.RenderPose pose = vehicule.renderPose(event.renderTickTime);
                // L'heure de fin d'image, puis celle où la pose est datée (début d'image) : la correction se résorbe sur celle-là.
                images.add(new double[] {System.nanoTime(), ticksClient + event.renderTickTime, pose.x(), pose.z(),
                    ClientPrediction.loop() == null ? -1 : ClientPrediction.loop().pending(), vehicule.frameNanos()});
            }
        }

        /**
         * Un écran de déconnexion — connexion refusée, serveur parti : l'essai échoue, le dit et s'arrête, plutôt que
         * d'attendre devant l'écran. Son nom est à elle (voir {@link #conduire}).
         */
        @SubscribeEvent
        public static void deconnexion(ScreenEvent.Opening event) {
            if (DELAI_MS < 0 || fini || !(event.getNewScreen() instanceof DisconnectedScreen ecran)) {
                return;
            }
            net.minecraft.network.chat.Component raison = EssaiAddonsExiges.Client.raison(ecran);
            String texte = ecran.getTitle().getString() + " — " + raison.getString().replace('\n', '|');
            // Le défaut ouvert de la connexion (ADR-168, précision 6c-B) : une fois sur deux environ, le client ne
            // décode rien de la poignée de main FML que le serveur dit avoir envoyée, et la connexion expire. Tant
            // qu'il n'est pas compris, l'essai se reconnecte, et son rapport dit combien de tentatives il a fallu.
            if (tick < 0 && tentatives < TENTATIVES_MAX && expiree(raison)) {
                LOGGER.warn("[essai] tentative de connexion {} expirée ({}), nouvelle tentative", tentatives, texte);
                fermerRelais();
                connecte = false;
                event.setNewScreen(new TitleScreen());
                return;
            }
            echec(Minecraft.getInstance(), "écran de déconnexion après " + tentatives + " tentative(s) : " + texte);
        }

        /** {@return vrai si la déconnexion est l'expiration de la connexion, quelle que soit la langue du client} */
        private static boolean expiree(net.minecraft.network.chat.Component raison) {
            return raison.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents cle
                    && "disconnect.timeout".equals(cle.getKey());
        }

        private static void fermerRelais() {
            if (relais != null) {
                try {
                    relais.close();
                } catch (IOException ignoree) {
                    // Le relais se ferme avec le processus.
                }
                relais = null;
            }
        }

        private static void echec(Minecraft minecraft, String raison) {
            fini = true;
            LOGGER.error("[essai] ÉCHEC de l'essai de la prédiction — {}", raison);
            try {
                Files.write(minecraft.gameDirectory.toPath().resolve("rapport-prediction.txt"),
                        List.of("ÉCHEC : " + raison), StandardCharsets.UTF_8);
            } catch (IOException faute) {
                LOGGER.error("[essai] rapport non écrit : {}", faute.toString());
            }
            fermerRelais();
            minecraft.stop();
        }

        private static void connecter(Minecraft minecraft) {
            if (minecraft.getOverlay() != null || !(minecraft.screen instanceof TitleScreen titre)) {
                return;
            }
            connecte = true;
            tentatives++;
            String adresse = HOTE + ":" + PORT;
            if (DELAI_MS > 0) {
                try {
                    relais = new RelaisLatence(PORT_RELAIS, HOTE, PORT, DELAI_MS, GIGUE_MS);
                    adresse = HOTE + ":" + PORT_RELAIS;
                } catch (IOException faute) {
                    LOGGER.error("[essai] relais de latence impossible : {}", faute.toString());
                }
            }
            LOGGER.info("[essai] connexion à {} ({} ms par sens)", adresse, DELAI_MS);
            ConnectScreen.startConnecting(titre, minecraft, ServerAddress.parseString(adresse),
                    new ServerData("essai-prediction", adresse, false), false);
        }

        /** Une ligne de la trajectoire : tick, touches, pose prédite, pose interpolée, compteurs de la boucle. */
        private static void noter(AxionEntity assembly, boolean avant, boolean gauche) {
            BodyState racine = ClientPrediction.predictedRoot();
            Prediction boucle = ClientPrediction.loop();
            if (boucle == null) {
                // Aucune entrée encore partie : la boucle de la connexion naît avec la première.
                return;
            }
            double[] predite = racine == null ? new double[] {Double.NaN, Double.NaN, Double.NaN} : racine.position();
            cumuls.add(new long[] {boucle.matches(), boucle.replays() + boucle.accepted()});
            if (RECHARGE_CLIENT && tickRemplacee < 0 && REMPLACEE.equals(assembly.definitionId())) {
                tickRemplacee = tick;
            }
            if (tick == ATTENTE && racine != null && ClientPrediction.predicting()) {
                poseAppui = predite.clone();
                rotationAppui = racine.rotation().clone();
                // Sur la seule absence de roues et de chenilles : un propulseur que la prédiction n'allumerait pas fait
                // échouer le critère de la poussée, sans retomber sur celui des roues. Un engin chenillé n'a pas de roue
                // ni de propulseur : ses bandes sont ses roues, il se juge comme un véhicule à roues (A307). Un marcheur
                // non plus : ses pattes le poussent au sol, au premier tick, comme des roues motrices (ADR-219 D2).
                axeAppui = axeDeLaPoussee(assembly);
                sequenceAppui = ClientPrediction.lastSentSequence() + 1;
                sansRoue = assembly.wheelNodes().isEmpty() && assembly.trackNames().isEmpty()
                        && !assembly.legSpec().declared();
                commandeParSource = assembly.legSpec().declared() && assembly.legSpec().linked();
                pousseParArbre = sansRoue && premierPropulseurParArbre(assembly);
                niveauAppui = niveau(assembly);
                byte[] etat = ClientPrediction.lastServerState();
                recuAppui = etat == null ? null : dev.axion.physics.AssemblyStateView.position(etat);
                bougeDeja = sansRoue && !RAILS_CLIENT && ReponsePredite.bougeDeja(posesRepos, axeAppui);
            }
            // Le bruit au repos des vingt ticks qui précèdent l'appui : ce que le seuil doit dépasser.
            if (tick > ATTENTE - 20 && tick <= ATTENTE && racine != null) {
                if (poseRepos != null) {
                    bruitRepos = Math.max(bruitRepos, ReponsePredite.horizontal(poseRepos, predite));
                }
                poseRepos = predite.clone();
                posesRepos.add(poseRepos);
            }
            if (tick > ATTENTE && tick <= ATTENTE + 20 && !ClientPrediction.predicting()) {
                predictionTenueApresAppui = false;
            }
            if (tick == ATTENTE + 1 && poseAppui != null && racine != null) {
                premierPas = sansRoue && !RAILS_CLIENT ? ReponsePredite.selonLAxe(poseAppui, predite, axeAppui)
                        : ReponsePredite.horizontal(poseAppui, predite);
                niveauPremierPas = niveau(assembly);
            }
            if (tick > ATTENTE && poseAppui != null && racine != null) {
                if (tick == ATTENTE + ticksMax()) {
                    niveauAttendu = niveau(assembly);
                }
                if (montee < 0 && niveau(assembly) > niveauAppui) {
                    montee = tick - ATTENTE;
                }
            }
            if (FORCES_CLIENT && !assembly.controllerForces().isEmpty()) {
                ticksAvecForce++;
            }
            if (tick > ATTENTE && poseAppui != null && reponsePredite < 0 && racine != null
                    && (sansRoue && RAILS_CLIENT ? ReponsePredite.aAvance(poseAppui, predite, rotationAppui)
                            : sansRoue ? ReponsePredite.aPousse(poseAppui, predite, axeAppui,
                            assembly.renderPose(1f).vehicle().thrusters().length == 0 ? 0f
                                    : assembly.renderPose(1f).vehicle().thrusters()[0])
                            : ReponsePredite.aRepondu(poseAppui, predite))) {
                reponsePredite = tick - ATTENTE;
            }
            if (tick > ATTENTE && sequenceAppui >= 0 && racine != null && ClientPrediction.predicting()) {
                pasPredits.add(new double[] {ClientPrediction.lastSentSequence() - sequenceAppui, predite[0], predite[1],
                    predite[2], tick});
            }
            if (tick < ATTENTE && ClientPrediction.predicting() && !Double.isNaN(predite[0])) {
                ticksDepart++;
                pireDepart = Math.max(pireDepart, Math.sqrt(assembly.distanceToSqr(predite[0], predite[1], predite[2])));
                poseDepart = poseDepart == null ? assembly.position() : poseDepart;
                mouvementDepart = Math.max(mouvementDepart, poseDepart.distanceTo(assembly.position()));
            }
            if (RAILS_CLIENT && racine != null) {
                departX = Double.isNaN(departX) ? predite[0] : departX;
                devie = Math.max(devie, departX - predite[0]);
            }
            trajectoire.add(String.format(Locale.ROOT, "%d;%d;%d;%d;%.6f;%.6f;%.6f;%.4f;%.4f;%.4f;%.1f;%d;%d;%d;%d;%.0f;%d;%d;%d;%d;%.4f;%.1f;%.2f;%s",
                    tick, avant ? 1 : 0, gauche ? 1 : 0, ClientPrediction.predicting() ? 1 : 0, predite[0], predite[1],
                    predite[2], assembly.getX(),
                    assembly.getY(), assembly.getZ(), boucle.latencyMillis(), boucle.pending(), boucle.matches(),
                    boucle.replays(), boucle.accepted(), boucle.stepNanos(), ClientPrediction.lastQueued(),
                    ClientPrediction.pacingAdjustments()[0], ClientPrediction.pacingAdjustments()[1],
                    ClientPrediction.lastSentSequence(), niveau(assembly), depuisLeTick,
                    Minecraft.getInstance().player.input.forwardImpulse,
                    Minecraft.getInstance().screen == null ? "" : Minecraft.getInstance().screen.getClass().getSimpleName()));
        }

        /** L'axe du premier propulseur au monde à l'appui, la séquence de l'appui, et la place du dernier état reçu alors. */
        private static double[] axeAppui = {0, 0, -1};
        private static long sequenceAppui = -1;
        private static double[] recuAppui;
        /** Les pas prédits en direct depuis l'appui : rang depuis l'appui, x, y, z, tick du client où la pose se lit. */
        private static final List<double[]> pasPredits = new ArrayList<>();

        /** {@return vrai si le premier propulseur est une hélice menée par l'arbre} */
        private static boolean premierPropulseurParArbre(AxionEntity assembly) {
            dev.axion.definition.Definition definition = assembly.readDefinition();
            List<com.google.gson.JsonObject> propulseurs = definition == null ? List.of()
                    : dev.axion.definition.Thrusters.declared(definition.root());
            return !propulseurs.isEmpty() && propulseurs.get(0).get("drive") != null
                    && "shaft".equals(propulseurs.get(0).get("drive").getAsString());
        }

        /** {@return l'axe du premier propulseur, tourné par son node au monde ; l'avant du modèle sans propulseur} */
        private static double[] axeDeLaPoussee(AxionEntity assembly) {
            dev.axion.definition.Definition definition = assembly.readDefinition();
            List<com.google.gson.JsonObject> propulseurs = definition == null ? List.of()
                    : dev.axion.definition.Thrusters.declared(definition.root());
            org.joml.Vector3d axe = new org.joml.Vector3d(0, 0, -1);
            org.joml.Quaternionf tourne = assembly.orientation();
            if (!propulseurs.isEmpty()) {
                com.google.gson.JsonObject premier = propulseurs.get(0);
                if (premier.get("axis") instanceof com.google.gson.JsonArray dit && dit.size() == 3) {
                    axe.set(dit.get(0).getAsDouble(), dit.get(1).getAsDouble(), dit.get(2).getAsDouble()).normalize();
                }
                dev.axion.seat.SeatPlacement.Pose node = premier.get("node") == null ? null
                        : assembly.nodePoseAt(assembly.assetNodeNames().indexOf(premier.get("node").getAsString()),
                                assembly.renderPose(1f));
                if (node != null) {
                    float[] q = node.rotation();
                    tourne = new org.joml.Quaternionf(q[0], q[1], q[2], q[3]);
                }
            }
            new org.joml.Quaterniond(tourne).transform(axe);
            return new double[] {axe.x, axe.y, axe.z};
        }

        /** Ce que T-415 lit d'un engin que sa poussée ne libère pas au pas de l'appui ({@link ReponsePredite#aReponduRetenu}). */
        private record Retenu(boolean serveurRetenu, int predit, int serveur, int avance) {}

        /** {@return les ticks admis pour répondre : le pas de la source ou de l'arbre s'ajoute à celui de l'appui} */
        private static int ticksMax() {
            return commandeParSource ? ReponsePredite.TICKS_MAX_PAR_SOURCE
                    : pousseParArbre ? ReponsePredite.TICKS_MAX_PAR_ARBRE : ReponsePredite.TICKS_MAX;
        }

        /** {@return les ticks du client entre la montée prédite du propulseur et l'arrivée du pas de l'appui, 0 sans} */
        private static int avanceDeLaMontee() {
            int recu = acquittements.stream().filter(a -> a[1] >= sequenceAppui).mapToInt(a -> (int) a[0]).findFirst()
                    .orElse(0);
            return montee < 0 || recu == 0 ? 0 : recu - (ATTENTE + montee);
        }

        /** {@return le plus grand écart de position au serveur, aux mêmes pas, de l'appui à {@code pas} pas après, en mètres} */
        private static double ecartDesPremiersPas(int pas) {
            double[] ecarts = acquittements.stream()
                    .filter(a -> a[1] >= sequenceAppui && a[1] <= sequenceAppui + pas)
                    .mapToDouble(a -> Math.sqrt(Math.pow(a[2] - a[5], 2) + Math.pow(a[3] - a[6], 2)
                            + Math.pow(a[4] - a[7], 2))).toArray();
            return ecarts.length <= pas ? Double.POSITIVE_INFINITY : Arrays.stream(ecarts).max().orElseThrow();
        }

        private static Retenu retenu() {
            // La place de l'engin du serveur au pas d'avant l'appui, celui de poseAppui : pas le dernier état reçu (A390).
            double[] serveurAppui = ReponsePredite.auServeur(acquittements, sequenceAppui - 1, recuAppui);
            if (serveurAppui == null || poseAppui == null) {
                return new Retenu(false, -1, -1, 0);
            }
            List<double[]> auServeur = acquittements.stream().filter(a -> a[1] >= sequenceAppui)
                    .map(a -> new double[] {a[1] - sequenceAppui, a[5], a[6], a[7], a[0]}).toList();
            // Le pas de l'appui même, de rang 0 : celui que le monde prédit montre au tick suivant.
            boolean immobile = auServeur.stream().anyMatch(a -> a[0] == 0 && ReponsePredite.selonLAxe(serveurAppui,
                    new double[] {a[1], a[2], a[3]}, axeAppui) < ReponsePredite.SEUIL_POUSSEE_M);
            int predit = ReponsePredite.pasDegage(poseAppui, pasPredits, axeAppui);
            int serveur = ReponsePredite.pasDegage(serveurAppui, auServeur, axeAppui);
            return new Retenu(immobile, predit, serveur, tickDuPas(auServeur, serveur) - tickDuPas(pasPredits, predit));
        }

        /** {@return le premier tick du client où ce pas s'est lu, 0 sans} */
        private static int tickDuPas(List<double[]> pas, int rang) {
            return pas.stream().filter(p -> rang >= 0 && (int) p[0] == rang).mapToInt(p -> (int) p[4]).findFirst().orElse(0);
        }

        /** {@return le niveau prédit du premier propulseur, NaN sans propulseur} */
        private static float niveau(AxionEntity assembly) {
            float[] niveaux = assembly.renderPose(1f).vehicle().thrusters();
            return niveaux.length == 0 ? Float.NaN : niveaux[0];
        }

        /** CAP-53 : la durée de chaque pas neuf et de chaque correction, relevée tick après tick, en nanosecondes. */
        private static final List<Long> dureesDesPas = new ArrayList<>();
        private static final List<Long> dureesDesCorrections = new ArrayList<>();
        /** Les compteurs au relevé précédent : pas, leur durée, corrections, leur durée. */
        private static final long[] releves = new long[4];

        /** Range ce que les compteurs ont gagné depuis le relevé précédent ; un tick à plusieurs compte leur moyenne. */
        private static void releverLeCout() {
            dev.axion.diag.JavaMetrics metriques = dev.axion.diag.JavaMetrics.GLOBAL;
            ranger(dureesDesPas, 0, metriques.counter("axion.prediction.steps", "count").value(),
                    metriques.counter("axion.prediction.step_ns", "ns").value());
            ranger(dureesDesCorrections, 2, metriques.counter("axion.prediction.corrections", "count").value(),
                    metriques.counter("axion.prediction.reconcile_ns", "ns").value());
        }

        private static void ranger(List<Long> durees, int rang, long nombre, long total) {
            long gagnes = nombre - releves[rang];
            for (long i = 0; i < gagnes; i++) {
                durees.add((total - releves[rang + 1]) / gagnes);
            }
            releves[rang] = nombre;
            releves[rang + 1] = total;
        }

        /** {@return la répartition des durées après la première, dite à part : elle ouvre le monde prédit} */
        private static String repartitionDesDurees(String nom, List<Long> durees) {
            if (durees.size() < 2) {
                return nom + " : " + durees.size() + " relevé(s), pas de répartition";
            }
            long[] suite = durees.stream().skip(1).mapToLong(Long::longValue).sorted().toArray();
            int n = suite.length;
            return String.format(Locale.ROOT, "%s : premier %.3f ms ; %d ensuite, p50 %.3f, p90 %.3f, p99 %.3f,"
                    + " max %.3f ms", nom, durees.get(0) / 1e6, n, suite[n / 2] / 1e6,
                    suite[Math.min(n - 1, n * 9 / 10)] / 1e6, suite[Math.min(n - 1, n * 99 / 100)] / 1e6,
                    suite[n - 1] / 1e6);
        }

        /** CAP-53 : ce que la prédiction a pris au fil principal du client depuis son lancement (R-500). */
        private static String coutDuFilPrincipal() {
            dev.axion.diag.JavaMetrics metriques = dev.axion.diag.JavaMetrics.GLOBAL;
            long pas = metriques.counter("axion.prediction.steps", "count").value();
            long pasNs = metriques.counter("axion.prediction.step_ns", "ns").value();
            long corrections = metriques.counter("axion.prediction.corrections", "count").value();
            long correctionsNs = metriques.counter("axion.prediction.reconcile_ns", "ns").value();
            long rejoues = metriques.counter("axion.prediction.replayed_steps", "count").value();
            long acceptees = metriques.counter("axion.prediction.accepted", "count").value();
            return String.format(Locale.ROOT, "fil principal : %d pas neufs, %.1f µs en moyenne ; %d corrections,"
                    + " %.1f µs en moyenne, %d pas rejoués, %d acceptées sans rejeu ; %.1f ms au total", pas,
                    pas == 0 ? 0.0 : pasNs / 1e3 / pas, corrections,
                    corrections == 0 ? 0.0 : correctionsNs / 1e3 / corrections, rejoues, acceptees,
                    (pasNs + correctionsNs) / 1e6);
        }

        private static void terminer(Minecraft minecraft) {
            minecraft.options.keyUp.setDown(false);
            minecraft.options.keyLeft.setDown(false);
            fermerLeFilm(minecraft, null);
            minecraft.options.keyDown.setDown(false);
            List<String> rapport = new ArrayList<>();
            Prediction boucle = ClientPrediction.loop();
            rapport.add(String.format(Locale.ROOT, "délai injecté par sens : %d ms, gigue de 0 à %d ms, %d s"
                    + " prolongées", DELAI_MS, GIGUE_MS, PROLONGER_S));
            rapport.add("tentatives de connexion : " + tentatives);
            rapport.add((APPUI_FIXE ? "appui à tick fixe (témoin)" : "appui retenu " + attendus + " tick(s), le temps que le"
                    + " client soit prêt") + " ; dernier écran ouvert : " + (dernierEcran.isEmpty() ? "aucun" : dernierEcran));
            if (boucle == null) {
                rapport.add("aucune entrée partie : rien de prédit");
                boucle = new Prediction(System::nanoTime, 1);
            }
            rapport.add(String.format(Locale.ROOT, "latence mesurée par l'acquittement : %.1f ms",
                    boucle.latencyMillis()));
            rapport.add("coupures de la prédiction : " + (coupures.isEmpty() ? "aucune" : ""));
            coupures.forEach(ligne -> rapport.add("  " + ligne));
            retardsDuClient.forEach(ligne -> rapport.add("  " + ligne));
            rapport.addAll(controleursPredits());
            rapport.add(String.format(Locale.ROOT, "corrections : %d égales, %d rejouées, %d acceptées sans rejeu",
                    boucle.matches(), boucle.replays(), boucle.accepted()));
            rapport.add(String.format(Locale.ROOT, "coût lissé d'un pas rejoué : %.0f ns", boucle.stepNanos()));
            rapport.add(coutDuFilPrincipal());
            releverLeCout();
            rapport.add(repartitionDesDurees("durée d'un pas neuf", dureesDesPas));
            rapport.add(repartitionDesDurees("durée d'une correction", dureesDesCorrections));
            rapport.add(repartition("écart de position à l'acquittement (m)", 0));
            rapport.add(repartition("écart de rotation à l'acquittement (rad)", 1));
            rapport.add(repartition("écart de vitesse à l'acquittement (m/s)", 2));
            rapport.add("corrections sans état prédit pour la séquence acquittée : " + sansPrediction);
            ecarts.stream().sorted((x, y) -> Double.compare(y[0], x[0])).limit(5).forEach(e -> rapport.add(
                    String.format(Locale.ROOT, "  pire écart de position : %.4f m (rotation %.4f rad, vitesse %.3f m/s)"
                            + " au tick %d, %d en attente", e[0], e[1], e[2], (int) e[3], (int) e[4])));
            rapport.add(fluidite());
            rapport.addAll(corpsDivergents);
            for (long[] acceptee : ClientPrediction.acceptances()) {
                rapport.add(String.format(Locale.ROOT, "  acceptée sans rejeu : réconciliation de %.2f ms, %d pas en"
                        + " attente (budget %.2f ms)", acceptee[0] / 1e6, acceptee[1],
                        RuntimeAccess.get().outcome().config().getInt("net.prediction_replay_budget_ns") / 1e6));
            }
            rapport.add(tauxGlissant());
            rapport.add(t415(boucle));
            rapport.add(t416(boucle));
            rapport.add(depart());
            if (couplagesDuBloc > 0) {
                rapport.add(couplage(boucle));
            }
            if (trainMax > 0.0) {
                rapport.add(train(boucle));
            }
            if (marcheurDuBloc) {
                rapport.add(marche(boucle));
                commandesDivergentes.forEach(ligne -> rapport.add("  commande divergente, " + ligne));
            }
            rapport.add(vueAuClient);
            if (LONGUE > 0) {
                rapport.add(longue());
            }
            if (GEL_CLIENT) {
                rapport.add(gel(boucle));
            }
            if (TP_CLIENT) {
                rapport.add(teleportation());
            }
            if (CHOC_CLIENT) {
                rapport.add(choc());
            }
            if (VITESSE_CLIENT > 0) {
                rapport.add(vitesse());
            }
            if (DISTANCES_CLIENT > 0) {
                rapport.add(distances());
            }
            if (ECHELLE_CLIENT > 0) {
                rapport.add(echelle());
            }
            if (RECHARGE_CLIENT) {
                rapport.add(recharge(minecraft));
            }
            if (PASSAGER_CLIENT) {
                rapport.add(passager());
            }
            if (FORCES_CLIENT) {
                rapport.add(forces());
            }
            if (LEVIER_CLIENT) {
                rapport.add(SOURIS_CLIENT ? souris() : levier());
            }
            if (BRAS_CLIENT) {
                rapport.add(bras(boucle));
            }
            if (RAILS_CLIENT) {
                rapport.add(rails());
            }
            if (REMORQUE_CLIENT) {
                rapport.add(attelage());
            }
            if (CITERNE_CLIENT) {
                rapport.add(alimentation());
            }
            if (CHARGE_CLIENT > 0) {
                rapport.add(charge());
            }
            long[] reglage = ClientPrediction.pacingAdjustments();
            rapport.add("cadence réglée par le client : " + reglage[0] + " tick(s) à deux entrées, " + reglage[1]
                    + " à aucune");
            long[] cadence = ClientPrediction.inputCadence();
            rapport.add("cadence des entrées au serveur : " + cadence[0] + " tick(s) avancé(s) sans entrée neuve, "
                    + cadence[1] + " entrée(s) passée(s) d'un coup");
            // Sans contrôleur au serveur, le régulateur rejoué n'a rien à quoi se comparer : la ligne mentirait.
            if (!ecartsDecodage.isEmpty() && coupleServeurMax > 0) {
                double[] d = ecartsDecodage.stream().mapToDouble(Double::doubleValue).sorted().toArray();
                long nuls = java.util.Arrays.stream(d).filter(x -> x == 0.0).count();
                rapport.add(String.format(Locale.ROOT, "régulateur rejoué au client sur le bloc du serveur du tick"
                        + " précédent, contre le couple posé par le serveur, %d comparaisons : %d au bit près, écart p50"
                        + " %.3e, p90 %.3e, max %.3e N·m", d.length, nuls, d[d.length / 2],
                        d[Math.min(d.length - 1, d.length * 9 / 10)], d[d.length - 1]));
            }
            if (!ecartsCouple.isEmpty()) {
                double[] c = ecartsCouple.stream().mapToDouble(Double::doubleValue).sorted().toArray();
                int n = c.length;
                rapport.add(String.format(Locale.ROOT, "couple posé par les contrôleurs, prédit contre serveur, %d"
                        + " comparaisons : écart p50 %.3e, p90 %.3e, max %.3e N·m (couple du serveur jusqu'à %.1f N·m)",
                        n, c[n / 2], c[Math.min(n - 1, n * 9 / 10)], c[n - 1], coupleServeurMax));
            }
            if (!BASCULER.isEmpty()) {
                rapport.add(String.format(Locale.ROOT, "variable %s basculée au tick %d : vue par la prédiction au tick"
                        + " %d, reçue du serveur au tick %d ; paramètres du monde prédit changés au tick %d ; %d"
                        + " correction(s) rejouée(s) depuis la bascule", BASCULER, BASCULE, basculePredite, basculeRecue,
                        basculeParametres, rejeuxAvant < 0 ? -1 : boucle.replays() - rejeuxAvant));
            }
            AxionEntity pilote = ClientPrediction.vehicle();
            if (pilote != null && pilote.energySpec().fuelCapacity() > 0f) {
                rapport.add(energie(pilote));
                rapport.add(mouille(pilote));
            }
            long[] ensemble = dev.axion.forge.client.ClientPrediction.ensembleStats();
            rapport.add(String.format(Locale.ROOT, "ensemble : %d correction(s), dont %d à plusieurs états ; %d membre(s)"
                    + " prédit(s) au plus ; octets d'états %.0f en moyenne, %d au plus par correction",
                    ensemble[0], ensemble[1], ensemble[4], ensemble[0] == 0 ? 0.0 : (double) ensemble[2] / ensemble[0],
                    ensemble[3]));
            rapport.add("proxies posés au plus : " + proxiesAssemblies + " assembly(s), " + proxiesEntites
                    + " entité(s) vanilla");
            rapport.add(solVuAuClient(minecraft));
            rapport.addAll(banc());
            Path dossier = minecraft.gameDirectory.toPath();
            try {
                Files.write(dossier.resolve("rapport-prediction.txt"), rapport, StandardCharsets.UTF_8);
                if (VITESSE_CLIENT > 0) {
                    SuiviDesChunks.Client.ecrire(dossier);
                }
                List<String> csv = new ArrayList<>();
                csv.add("tick;avant;gauche;predit;px;py;pz;ix;iy;iz;latence_ms;en_attente;egales;rejouees;acceptees;pas_lisse_ns;file;deux;aucune"
                        + ";sequence;niveau;depuis_le_tick_ms;entree_avant;ecran");
                csv.addAll(trajectoire);
                Files.write(dossier.resolve("trajectoire-prediction.csv"), csv, StandardCharsets.UTF_8);
                List<String> lignes = new ArrayList<>();
                lignes.add("nanos;tick_rendu;x;z;en_attente;nanos_pose");
                for (double[] i : images) {
                    lignes.add(String.format(Locale.ROOT, "%.0f;%.5f;%.5f;%.5f;%.0f;%.0f", i[0], i[1], i[2], i[3], i[4], i[5]));
                }
                Files.write(dossier.resolve("images-prediction.csv"), lignes, StandardCharsets.UTF_8);
                List<String> memesPas = new ArrayList<>();
                memesPas.add("tick;sequence;px;py;pz;sx;sy;sz");
                for (double[] a : acquittements) {
                    memesPas.add(String.format(Locale.ROOT, "%.0f;%.0f;%.6f;%.6f;%.6f;%.6f;%.6f;%.6f", a[0], a[1], a[2], a[3],
                            a[4], a[5], a[6], a[7]));
                }
                Files.write(dossier.resolve("acquittements-prediction.csv"), memesPas, StandardCharsets.UTF_8);
                List<String> mesures = new ArrayList<>();
                mesures.add("heure_ms;tick;tick_serveur;sequence;file;ping_ms;latence_ms;predit;rejeux_avant");
                mesures.addAll(latences);
                Files.write(dossier.resolve("latence-prediction.csv"), mesures, StandardCharsets.UTF_8);
            } catch (IOException faute) {
                LOGGER.error("[essai] rapport non écrit : {}", faute.toString());
            }
            rapport.forEach(ligne -> LOGGER.info("[essai] {}", ligne));
            if (minecraft.level != null) {
                minecraft.level.disconnect();
            }
            fermerRelais();
            minecraft.stop();
        }

        /** La vitesse la plus haute avant la bosse, le tick où le rendu en tient une (-1 avant), son creux et son empreinte. */
        private static double vitesseAvantLeChoc;
        private static int tickBosse = -1;
        private static double creux;
        private static double emporte;
        private static String champ = "aucun";
        private static boolean champDistant;

        private static void suivreLeChoc(AxionEntity vehicule) {
            creux = dev.axion.forge.client.ReleveDeformation.creux(vehicule);
            champDistant |= dev.axion.forge.client.ReleveDeformation.distant();
            champ = empreinte(vehicule);
            emporte = emporte(vehicule);
            if (tickBosse >= 0) {
                return;
            }
            BodyState racine = ClientPrediction.predictedRoot();
            if (racine != null) {
                float[] v = racine.linearVelocity();
                vitesseAvantLeChoc = Math.max(vitesseAvantLeChoc,
                        Math.sqrt((double) v[0] * v[0] + (double) v[1] * v[1] + (double) v[2] * v[2]));
            }
            if (creux > 0.0) {
                tickBosse = tick;
            }
        }

        /**
         * {@return le verdict du choc chez un client distant (A415, ADR-240)} La bosse que le serveur a calculée est dans le magasin que
         * le rendu dessine, assez creuse pour se voir, et elle vient du champ que ce client tient lui-même.
         */
        private static String choc() {
            boolean reussi = tickBosse > 0 && creux >= CREUX_VISIBLE && champDistant;
            return String.format(Locale.ROOT, "CHOC : %s — bosse au rendu dès le tick %d, creux de %.3f m à la fin (au moins"
                    + " %.2f), vitesse %.2f m/s au plus avant elle, ce qui est monté dessus déplacé de %.3f m au plus,"
                    + " champ tenu par ce client %b, champ %s",
                    reussi ? "réussi" : "ÉCHOUÉ", tickBosse, creux, CREUX_VISIBLE, vitesseAvantLeChoc, emporte, champDistant,
                    champ);
        }

        /** Les ticks passés hors du volant après le départ, et le tick où le saut se voit ; -1 avant. */
        private static int horsVolant;
        private static int tickTp = -1;
        /** La prédiction rouverte après le saut ; -1 avant. */
        private static int predictionApresTp = -1;
        private static Vec3 dernierePlace;
        /** Le plus grand écart du joueur à son véhicule, une seconde après le saut et au-delà. */
        private static double joueurLoin;

        private static void suivreLaTeleportation(Minecraft minecraft, AxionEntity vehicule) {
            Vec3 place = vehicule.position();
            if (tickTp < 0 && dernierePlace != null && place.x - dernierePlace.x > DECALAGE_TP / 2.0) {
                tickTp = tick;
            }
            dernierePlace = place;
            if (tickTp < 0) {
                return;
            }
            if (predictionApresTp < 0 && tick > tickTp && ClientPrediction.predicting()) {
                predictionApresTp = tick;
            }
            if (tick >= tickTp + 20 && minecraft.player != null) {
                joueurLoin = Math.max(joueurLoin, minecraft.player.position().distanceTo(place));
            }
        }

        /**
         * {@return le verdict de la téléportation au volant (ADR-183 D2)} Le saut se voit, le conducteur reste à son
         * siège près de son véhicule, la prédiction tourne de nouveau et ses corrections se resserrent.
         */
        private static String teleportation() {
            double[] apres = ecarts.stream().filter(e -> tickTp >= 0 && e[3] >= tickTp + REPRISE)
                    .mapToDouble(e -> e[0]).toArray();
            double pire = java.util.Arrays.stream(apres).max().orElse(Double.NaN);
            boolean reussi = tickTp > 0 && horsVolant < 40 && joueurLoin < 6.0 && predictionApresTp > 0
                    && apres.length >= 10 && pire < 0.3;
            return String.format(Locale.ROOT, "TP : %s — saut vu au tick %d ; %d tick(s) hors du volant ; conducteur à"
                    + " %.2f bloc(s) de son véhicule au plus une seconde après ; prédiction ouverte au tick %d ; %d"
                    + " correction(s) après la reprise, pire écart %.4f m (au moins 10, sous 0,3 m)",
                    reussi ? "réussi" : "ÉCHOUÉ", tickTp, horsVolant, joueurLoin, predictionApresTp, apres.length, pire);
        }

        /** Les images depuis le changement d'échelle ou de definition, et celles où une assembly était en boîte de repli. */
        private static int imagesApresChangement;
        private static int imagesEnBoite;

        /**
         * CAP-33 : depuis que le client voit le changement d'échelle ou la definition remplacée, compte les images où une
         * assembly reçoit la boîte de repli plutôt que son modèle — l'ancien, tant que le neuf charge.
         */
        private static void compterLesBoites() {
            if (tickEchelle < 0 && tickRemplacee < 0) {
                return;
            }
            dev.axion.forge.client.AxionRenderPass.FrameStats image = dev.axion.forge.client.AxionRenderPass.lastFrame();
            imagesApresChangement++;
            if (image.withAsset() < image.assemblies()) {
                imagesEnBoite++;
            }
        }

        /**
         * La hauteur dessinée se relit ce nombre de ticks après le facteur vu : le véhicule roule encore droit sur la piste,
         * avant le virage. La boîte est alignée sur le monde ; lue au dernier tick, elle mesurait l'attitude d'une voiture
         * tombée au bord de la piste, pas sa taille.
         */
        private static final int MESURE_TAILLE = 20;
        /** La hauteur dessinée du véhicule avant le changement d'échelle, et {@link #MESURE_TAILLE} ticks après. */
        private static double tailleAvant;
        private static double tailleApres;
        /** Le tick où le client voit le facteur demandé, et celui où son monde prédit s'ouvre sur la variante ; -1 avant. */
        private static int tickEchelle = -1;

        /** L'échelle effective des distances la plus grande que le serveur a dite, et les ticks passés à l'échelle voulue. */
        private static double distancesMax;
        private static int ticksALEchelle;

        /** L'écart de position accepté au p90 des acquittements, en mètres, quand le déplacement se divise. */
        private static final double ECART_DISTANCES_M = 0.05;

        /**
         * {@return le verdict de l'échelle des distances (ADR-207 D5) : l'engin l'a atteinte, la prédiction a tenu jusqu'au
         * bout, et sa position au même pas est celle du serveur}
         */
        private static String distances() {
            double[] positions = ecarts.stream().mapToDouble(e -> e[0]).sorted().toArray();
            int n = positions.length;
            double p90 = n == 0 ? Double.NaN : positions[Math.min(n - 1, n * 9 / 10)];
            boolean reussi = ticksALEchelle >= 20 && ClientPrediction.predicting() && n >= 10 && p90 <= ECART_DISTANCES_M;
            return String.format(Locale.ROOT, "DISTANCES : %s — échelle %.1f demandée, %.2f au plus, %d tick(s) à l'échelle ;"
                    + " prédiction tenue à la fin : %b ; écart de position au même pas p90 %.4f m, max %.4f m sur %d"
                    + " (p90 admis %.2f)", reussi ? "réussi" : "ÉCHOUÉ", DISTANCES_CLIENT, distancesMax, ticksALEchelle,
                    ClientPrediction.predicting(), p90, n == 0 ? Double.NaN : positions[n - 1], n, ECART_DISTANCES_M);
        }
        private static int tickVariante = -1;
        private static String varianteOuverte = "";
        private static boolean predisaitAvantEchelle;
        /**
         * Les ticks sans monde prédit entre le facteur vu et la variante ouverte. La prédiction suit le changement sans se
         * couper : une coupure pour latence rouvrait le monde sur la variante et faisait passer un client qui ne la suivait
         * pas (précision du 2026-12-11 d'ADR-189).
         */
        private static int sansMondeEchelle;

        private static void suivreLEchelle(AxionEntity vehicule) {
            if (tick < ATTENTE) {
                return;
            }
            if (tickEchelle < 0) {
                tailleAvant = vehicule.getBoundingBox().getYsize();
                predisaitAvantEchelle |= ClientPrediction.predicting();
                if (Math.abs(vehicule.scale() - ECHELLE_CLIENT) < 1e-6) {
                    tickEchelle = tick;
                }
            }
            String ouverte = ClientPrediction.openedDefinition();
            if (tickEchelle >= 0) {
                if (tick == tickEchelle + MESURE_TAILLE) {
                    tailleApres = vehicule.getBoundingBox().getYsize();
                }
                if (tickVariante < 0 && ouverte != null && ouverte.contains("#scale=")) {
                    tickVariante = tick;
                    varianteOuverte = ouverte;
                }
                if (tickVariante < 0 && !ClientPrediction.predicting()) {
                    sansMondeEchelle++;
                }
            }
        }

        /**
         * {@return le verdict du changement d'échelle au volant (ADR-189)} Le client voit le facteur, dessine le véhicule
         * à sa taille nouvelle, passe son monde prédit sur la variante sans un tick coupé ni proxy périmé, et ses
         * corrections se resserrent une fois la reprise passée.
         */
        private static String echelle() {
            int perimes = ClientPrediction.staleProxies();
            double rapport = tailleAvant > 0 ? tailleApres / tailleAvant : Double.NaN;
            double[] apres = ecarts.stream().filter(e -> tickVariante >= 0 && e[3] >= tickVariante + REPRISE)
                    .mapToDouble(e -> e[0]).toArray();
            double pire = java.util.Arrays.stream(apres).max().orElse(Double.NaN);
            boolean reussi = tickEchelle > 0 && tickVariante >= 0 && predisaitAvantEchelle && sansMondeEchelle == 0
                    && perimes == 0 && Math.abs(rapport - ECHELLE_CLIENT) <= 0.05 * ECHELLE_CLIENT && apres.length >= 10 && pire < 0.3
                    && imagesApresChangement > 0 && imagesEnBoite == 0;
            return String.format(Locale.ROOT, "ECHELLE : %s — facteur %.2f vu au tick %d, monde prédit passé sur %s au"
                    + " tick %d, %d tick(s) sans monde prédit entre les deux (aucun), taille dessinée ×%.3f (à 5 %% près), %d proxy(s) périmé(s), %d image(s) en boîte de"
                    + " repli sur %d depuis (aucune, CAP-33) ; %d correction(s) après la reprise, pire écart %.4f m (au"
                    + " moins 10, sous 0,3 m)", reussi ? "réussi" : "ÉCHOUÉ",
                    ECHELLE_CLIENT, tickEchelle, varianteOuverte.isEmpty() ? "?" : varianteOuverte, tickVariante,
                    sansMondeEchelle, rapport, perimes, imagesEnBoite, imagesApresChangement, apres.length, pire);
        }

        /** La prédiction a tourné avant le gel ; la position au premier relevé. */
        private static boolean predisait;
        private static Vec3 departDuGel;
        /** Les ticks où la prédiction s'est fermée, puis rouverte ; -1 avant. */
        private static int gelDebut = -1;
        private static int gelFin = -1;
        /** Les corrections rejouées tant que la prédiction est fermée, et à sa réouverture. */
        private static final RejeuxDuGel rejeuxDuGel = new RejeuxDuGel();
        /** La route faite avant le gel, et le plus grand écart à la place prise une fois les snapshots rejoints. */
        private static double avantLeGel;
        private static Vec3 placeFigee;
        private static double derive;

        private static void suivreLeGel(AxionEntity vehicule) {
            if (tick < ATTENTE) {
                return;
            }
            if (departDuGel == null) {
                departDuGel = vehicule.position();
            }
            boolean predit = ClientPrediction.predicting();
            Prediction boucle = ClientPrediction.loop();
            long rejeux = boucle == null ? 0 : boucle.replays();
            if (gelDebut < 0) {
                predisait |= predit;
                if (predisait && !predit) {
                    gelDebut = tick;
                    rejeuxDuGel.ferme(rejeux, latences.size());
                    avantLeGel = vehicule.position().distanceTo(departDuGel);
                }
            } else if (gelFin < 0) {
                if (predit) {
                    gelFin = tick;
                    rejeuxDuGel.rouvre(rejeux, latences.size());
                } else {
                    rejeuxDuGel.ferme(rejeux, latences.size());
                    if (tick >= gelDebut + 15) {
                        if (placeFigee == null) {
                            placeFigee = vehicule.position();
                        }
                        derive = Math.max(derive, vehicule.position().distanceTo(placeFigee));
                    }
                }
            }
        }

        /**
         * {@return le verdict du gel au volant (ADR-183 D3)} La prédiction, ouverte, se ferme une fois pendant le gel et
         * ne corrige rien tant qu'il dure ; le véhicule dessiné ne bouge pas alors que l'accélérateur reste enfoncé ; le
         * dégel la rouvre, et ses corrections se resserrent.
         */
        private static String gel(Prediction boucle) {
            double[] apres = ecarts.stream().filter(e -> gelFin >= 0 && e[3] >= gelFin + REPRISE)
                    .mapToDouble(e -> e[0]).toArray();
            double pire = java.util.Arrays.stream(apres).max().orElse(Double.NaN);
            int duree = gelFin < 0 ? -1 : gelFin - gelDebut;
            boolean reussi = avantLeGel > 0.5 && duree >= GELE - 20 && duree <= GELE + 20 && rejeuxDuGel.tenu()
                    && placeFigee != null && derive <= 0.1 && apres.length >= 10 && pire < 0.3;
            return String.format(Locale.ROOT, "GEL : %s — %.2f blocs parcourus avant ; prédiction fermée au tick %d,"
                    + " rouverte au tick %d (%d ticks pour %d figés) ; %d correction(s) rejouée(s) tant qu'elle était"
                    + " fermée (aucune), %d à sa réouverture pour %d reçue(s) ;"
                    + " véhicule figé dessiné à %.4f bloc de sa place au plus ; %d correction(s) après la reprise, pire"
                    + " écart %.4f m (au moins 10, sous 0,3 m)", reussi ? "réussi" : "ÉCHOUÉ", avantLeGel, gelDebut, gelFin,
                    duree, GELE, rejeuxDuGel.pendant(), rejeuxDuGel.aLaReouverture(),
                    rejeuxDuGel.recuesALaReouverture(), derive, apres.length, pire);
        }

        /** {@return combien de sections de la piste le client coupe à plusieurs matériaux, par ses correspondances} */
        private static String solVuAuClient(Minecraft minecraft) {
            if (minecraft.level == null) {
                return "sol au client : monde fermé";
            }
            dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
            long dimension = dev.axion.world.DimensionId.of(minecraft.level.dimension().location().toString());
            ForgeWorldCollisionSource source = new ForgeWorldCollisionSource(
                    id -> id == dimension ? minecraft.level : null, runtime::blockMaterials,
                    runtime::physicsMaterialIndex, runtime.fluidDensities());
            int melangees = 0;
            int sections = 0;
            for (int z = 0; z < SOL_LONGUEUR; z += 16) {
                var forme = source.tileOf(dimension, LOIN >> 4, SOL_Y >> 4, z >> 4).collision();
                sections++;
                if (forme instanceof dev.axion.world.WorldCollisionSource.CollisionShape.Boxes boites
                        && boites.palette().length > 0) {
                    melangees++;
                }
            }
            return "sol au client : " + melangees + " section(s) de la piste à plusieurs matériaux sur " + sections;
        }

        /**
         * {@return le verdict du rechargement au volant (ADR-175 D5)} Le client suit le remplacement, dessine le véhicule,
         * rouvre son monde prédit sur la definition nouvelle, ne garde aucun proxy de l'ancienne, et ses corrections se
         * resserrent une fois la reprise passée.
         */
        private static String recharge(Minecraft minecraft) {
            String suivie = minecraft.player != null && minecraft.player.getVehicle() instanceof AxionEntity v
                    ? v.definitionId() : "à pied";
            String ouverte = ClientPrediction.openedDefinition();
            int perimes = ClientPrediction.staleProxies();
            int dessinees = dev.axion.forge.client.AxionRenderPass.lastFrame().withAsset();
            double[] apres = ecarts.stream().filter(e -> tickRemplacee >= 0 && e[3] >= tickRemplacee + REPRISE)
                    .mapToDouble(e -> e[0]).toArray();
            double pire = java.util.Arrays.stream(apres).max().orElse(Double.NaN);
            boolean reussi = REMPLACEE.equals(suivie) && REMPLACEE.equals(ouverte) && perimes == 0 && dessinees > 0
                    && apres.length >= 10 && pire < 0.3 && imagesApresChangement > 0 && imagesEnBoite == 0;
            return String.format(Locale.ROOT, "RECHARGE : %s — definition suivie %s au tick %d, monde prédit sur %s, %d"
                    + " proxy(s) périmé(s), %d assembly(s) dessinée(s) avec asset, %d image(s) en boîte de repli sur %d"
                    + " depuis (aucune, CAP-33) ; %d correction(s) après la reprise, pire écart %.4f m (au moins 10, sous"
                    + " 0,3 m)", reussi ? "réussi" : "ÉCHOUÉ", suivie, tickRemplacee, ouverte, perimes, dessinees,
                    imagesEnBoite, imagesApresChangement, apres.length, pire);
        }

        /**
         * {@return ce que la prédiction sait de l'énergie (ADR-176 D1, D3) : le contact qu'elle voit au tick de la bascule,
         * avant le serveur, et la masse que le monde prédit a reçue en dernier — celle à sec plus le carburant reçu, à
         * deux crans près}
         */
        private static String energie(AxionEntity vehicule) {
            dev.axion.definition.EnergySpec reservoir = vehicule.energySpec();
            dev.axion.entity.AssemblyParameters table = vehicule.parameters();
            String masse = dev.axion.api.assembly.Parameters.MASS;
            int rang = table == null ? -1 : table.tuning().indexOf(masse);
            double sec = rang < 0 ? Double.NaN : table.tuning().get(rang).base();
            // Le carburant tel qu'il se dessine, des snapshots : une lecture à part de celle que la prédiction fait.
            double carburant = vehicule.renderPose(1f).vehicle().storeRatio(reservoir.fuelStore())
                    * reservoir.fuelCapacity() * reservoir.unitMass();
            float[] envoyes = ClientPrediction.sentParameters();
            double predite = envoyes == null ? Double.NaN
                    : envoyes[dev.axion.physics.SimCommandStream.PARAMETER_FIELDS.indexOf(masse)];
            double cran = reservoir.fuelCapacity() * reservoir.unitMass() / 255.0;
            boolean contact = !Double.isNaN(avantPredite) && basculePredite >= BASCULE && basculePredite <= BASCULE + 1
                    && basculeRecue > basculePredite;
            boolean pesee = carburant > 2 * cran && Math.abs(predite - sec - carburant) <= 2 * cran;
            return String.format(Locale.ROOT, "ENERGIE : %s — contact basculé au tick %d, prédit au tick %d, reçu du"
                    + " serveur au tick %d ; masse du monde prédit %.3f kg, pour %.3f kg à sec et %.3f kg de carburant"
                    + " reçu (à %.3f kg près)", contact && pesee ? "réussi" : "ÉCHOUÉ", BASCULE, basculePredite,
                    basculeRecue, predite, sec, carburant, 2 * cran);
        }

        /**
         * {@return le mouillé que la prédiction lit (ADR-176 D5), contre celui que le véhicule dessiné montre} Sous la pluie
         * ({@code AXION_ESSAI_PLUIE=1}), les deux sont à un au bout de l'essai.
         */
        private static String mouille(AxionEntity vehicule) {
            float lu = vehicule.receivedWet();
            float dessine = vehicule.renderPose(1f).vehicle().wet();
            boolean reussi = dessine > 0.9f && Math.abs(lu - dessine) <= 2f / 255f;
            return String.format(Locale.ROOT, "MOUILLE : %s — mouillé lu par la prédiction %.3f, dessiné %.3f (sous la pluie :"
                    + " plus de 0,9, les deux à deux crans près)", reussi ? "réussi" : "ÉCHOUÉ", lu, dessine);
        }

        /**
         * {@return la fluidité du véhicule dessiné : d'une image à la suivante, la variation de sa vitesse horizontale}
         * Une pose qui avance régulièrement la garde petite ; un saut d'image la fait bondir.
         */
        private static String fluidite() {
            List<Double> variations = new ArrayList<>();
            double vitesse = Double.NaN;
            for (int i = 1; i < images.size(); i++) {
                double[] a = images.get(i - 1);
                double[] b = images.get(i);
                // Par tick de rendu, pas par seconde : la durée d'une image n'y entre pas, seul ce qu'elle montre.
                double dt = (b[1] - a[1]) * dev.axion.net.ServerClock.TICK_MILLIS / 1000.0;
                if (dt <= 1e-6) {
                    continue;
                }
                double v = Math.hypot(b[2] - a[2], b[3] - a[3]) / dt;
                if (!Double.isNaN(vitesse)) {
                    variations.add(Math.abs(v - vitesse));
                }
                vitesse = v;
            }
            if (variations.isEmpty()) {
                return "fluidité : aucune image prédite";
            }
            double[] d = variations.stream().mapToDouble(Double::doubleValue).sorted().toArray();
            int n = d.length;
            return String.format(Locale.ROOT, "fluidité, %d images : variation de vitesse d'une image à l'autre p50 %.3f,"
                    + " p90 %.3f, p99 %.3f, max %.3f m/s", n + 2, d[n / 2], d[Math.min(n - 1, n * 9 / 10)],
                    d[Math.min(n - 1, n * 99 / 100)], d[n - 1]);
        }

        /**
         * {@return le pire taux de corrections démenties sur {@link dev.axion.net.CorrectionRate#WINDOW} corrections
         * glissantes (D8, la mesure du défaut de {@code net.prediction_max_corrections})}
         */
        private static String tauxGlissant() {
            int fenetre = dev.axion.net.CorrectionRate.WINDOW;
            double pire = -1;
            int debut = 0;
            for (int fin = 0; fin < cumuls.size(); fin++) {
                long[] b = cumuls.get(fin);
                while (debut < fin && (b[0] + b[1]) - (cumuls.get(debut + 1)[0] + cumuls.get(debut + 1)[1]) >= fenetre) {
                    debut++;
                }
                long[] a = cumuls.get(debut);
                long corrections = (b[0] + b[1]) - (a[0] + a[1]);
                if (corrections >= fenetre) {
                    pire = Math.max(pire, (b[1] - a[1]) / (double) corrections);
                }
            }
            return pire < 0 ? "taux de corrections démenties : moins de " + fenetre + " corrections, rien de mesuré"
                    : String.format(Locale.ROOT, "taux de corrections démenties, le pire sur %d corrections glissantes :"
                            + " %.1f %%", fenetre, pire * 100);
        }

        /**
         * {@return le verdict de T-415, « prédiction : réponse immédiate du véhicule piloté » (ADR-168, 6e)} Le véhicule
         * prédit répond au plus {@link ReponsePredite#TICKS_MAX} tick après l'appui, sans attendre l'aller-retour du
         * serveur, et la prédiction tient de l'appui jusqu'à une seconde après.
         */
        private static String t415(Prediction boucle) {
            int ticksMax = ticksMax();
            double ecartAuServeur = pousseParArbre ? ecartDesPremiersPas(ticksMax) : 0.0;
            boolean immediate = reponsePredite >= 0 && reponsePredite <= ticksMax
                    && ecartAuServeur <= ReponsePredite.SEUIL_POUSSEE_M;
            Retenu retenu = sansRoue && !RAILS_CLIENT && !immediate && !bougeDeja ? retenu() : null;
            double[] ecartsApres = ReponsePredite.ecartsApresAppui(acquittements, sequenceAppui);
            boolean repondu = bougeDeja
                    ? ReponsePredite.aReponduEnMouvement(montee, ticksMax, ecartsApres, avanceDeLaMontee())
                    : immediate || retenu != null && ReponsePredite.aReponduRetenu(niveauAttendu, retenu.serveurRetenu(),
                            retenu.predit(), retenu.serveur(), retenu.avance());
            boolean reussi = poseAppui != null && predictionTenueApresAppui && repondu;
            String detail = poseAppui == null ? "la prédiction ne tournait pas à l'appui"
                    : String.format(Locale.ROOT, "le véhicule prédit répond %s après l'appui (%.2f mm %s au"
                            + " tick suivant, %.2f demandés) ; sans prédiction, il attendrait l'aller-retour mesuré de %.0f ms, soit %.1f ticks ; prédiction %s pendant la"
                            + " seconde qui suit", reponsePredite < 0 ? "jamais" : reponsePredite + " tick(s)",
                            premierPas * 1000, sansRoue && !RAILS_CLIENT ? "le long de la poussée" : "à l'horizontale",
                            (sansRoue && !RAILS_CLIENT ? ReponsePredite.SEUIL_POUSSEE_M : ReponsePredite.SEUIL_M) * 1000,
                            boucle.latencyMillis(), boucle.latencyMillis() / dev.axion.net.ServerClock.TICK_MILLIS,
                            predictionTenueApresAppui ? "tenue" : "coupée");
            if (commandeParSource) {
                detail += String.format(Locale.ROOT, " ; commande lue à une source : %d tick(s) au plus, les sources lisent"
                        + " l'état du début du tick comme au serveur", ticksMax);
            }
            if (pousseParArbre) {
                detail += String.format(Locale.ROOT, " ; hélice menée par un arbre, que le moteur lance au pas de l'appui : %d"
                        + " tick(s) au plus, et le serveur aux mêmes pas (écart %.4f mm, %.2f admis)", ticksMax,
                        ecartAuServeur * 1000, ReponsePredite.SEUIL_POUSSEE_M * 1000);
            }
            if (!Float.isNaN(niveauPremierPas)) {
                detail += String.format(Locale.ROOT, " ; premier propulseur prédit au niveau %.3f au tick suivant",
                        niveauPremierPas);
            }
            if (bougeDeja) {
                detail += String.format(Locale.ROOT, " ; engin déjà en mouvement le long de sa poussée à l'appui, son"
                        + " déplacement ne dit pas la réponse, il se juge à son propulseur : niveau prédit monté %s après l'appui"
                        + " (%d au plus), %d tick(s) avant que le serveur n'acquitte ce pas ; la seconde d'après au même pas que le"
                        + " serveur : écart p90 %.4f mm sur %d acquittements (%.2f admis, %d au moins)", montee < 0 ? "jamais"
                        : montee + " tick(s)", ticksMax, avanceDeLaMontee(), ReponsePredite.p90(ecartsApres) * 1000,
                        ecartsApres.length, ReponsePredite.SEUIL_POUSSEE_M * 1000, ReponsePredite.PAS_COMPARES_MIN);
            }
            if (retenu != null && poseAppui != null) {
                detail += String.format(Locale.ROOT, " ; %s, il se juge à son départ : dégagé (%.0f mm le long de la poussée)"
                        + " au pas %d dans le monde prédit, au pas %d au serveur à la même entrée (%d d'écart au plus), vu %d"
                        + " tick(s) avant que le serveur ne le dise", retenu.serveurRetenu() ? "engin que sa poussée ne"
                        + " libère pas au premier pas, au serveur non plus" : "engin que le serveur, lui, déplace au premier"
                        + " pas", ReponsePredite.SEUIL_DEGAGE_M * 1000, retenu.predit(), retenu.serveur(),
                        ReponsePredite.PAS_D_ECART, retenu.avance());
            }
            detail += String.format(Locale.ROOT, " ; bruit au repos %.4f mm par tick%s", bruitRepos * 1000,
                    sansRoue ? ", jugé le long de la poussée" : "");
            return "T-415 : " + (reussi ? "réussi" : "ÉCHOUÉ") + " — " + detail;
        }

        /**
         * {@return le verdict de T-416, « réconciliation : correction douce » (ADR-168 D5, 6e)} Des corrections ont été
         * rejouées, aucune n'a été téléportée, et aucune image n'a dessiné le véhicule plus loin de son trajet que D5 ne
         * le permet : un écart de {@link Interpolation#snapDistance} au plus, résorbé en {@link Interpolation#CORRECTION_MILLIS},
         * déplace l'image d'au plus cet écart × sa durée / 200 ms au-delà du trajet que sa vitesse
         * explique (la médiane, composante par composante, des vitesses de treize images autour).
         */
        /**
         * CAP-14 : à chaque tick au-dessus du sol, la vitesse que le monde prédit donne au proxy du passager, face à celle
         * du point du véhicule où il se tient, {@code v + ω × r} de l'état prédit, {@code r} allant à ses pieds : c'est là que
         * sa boîte s'appuie (précision d'ADR-178 du 2026-12-13). Le centre de la boîte, 0,9 m plus haut, va plus vite dès que
         * le véhicule roule sur lui-même, et ne dit rien du proxy. Un proxy posé à la vitesse de son seul
         * mouvement propre, nulle debout, freine le véhicule prédit ; le serveur, lui, lui donne la vitesse du point
         * d'appui (R-717). Hors du sol le véhicule culbute, et l'écart d'un tick entre les deux relevés n'est plus petit.
         */
        private static void suivreLePassager(Minecraft minecraft, AxionEntity vehicule) {
            net.minecraft.world.entity.player.Player autre = minecraft.level.players().stream()
                    .filter(joueur -> joueur != minecraft.player).findFirst().orElse(null);
            if (autre == null) {
                return;
            }
            passagerDernierEcart = Math.hypot(autre.getX() - vehicule.getX(), autre.getZ() - vehicule.getZ());
            dev.axion.physics.BodyState racine = ClientPrediction.predictedRoot();
            if (racine == null) {
                return;
            }
            double[] p = racine.position();
            float[] vl = racine.linearVelocity();
            float[] w = racine.angularVelocity();
            double allure = Math.sqrt(vl[0] * vl[0] + vl[1] * vl[1] + vl[2] * vl[2]);
            if (allure <= VITESSE_JUGEE || p[0] < LOIN || p[0] >= LOIN + SOL_LARGEUR) {
                return;
            }
            pasDuPassager++;
            dev.axion.physics.SimCommandStream.EntityProxy proxy = ClientPrediction.entityProxies().stream()
                    .filter(candidat -> candidat.entity() == autre.getId()).findFirst().orElse(null);
            if (proxy == null) {
                pasSansProxy++;
                return;
            }
            float[] v = proxy.velocity();
            double[] c = proxy.center();
            double[] r = {c[0] - p[0], c[1] - proxy.halfExtents()[1] - p[1], c[2] - p[2]};
            double[] point = {vl[0] + w[1] * r[2] - w[2] * r[1], vl[1] + w[2] * r[0] - w[0] * r[2],
                    vl[2] + w[0] * r[1] - w[1] * r[0]};
            double vitesse = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
            double ecart = Math.sqrt(Math.pow(v[0] - point[0], 2) + Math.pow(v[1] - point[1], 2)
                    + Math.pow(v[2] - point[2], 2));
            vitesseProxyMax = Math.max(vitesseProxyMax, vitesse);
            ecartProxyMax = Math.max(ecartProxyMax, ecart);
            ecartProxySomme += ecart;
            tourneMax = Math.max(tourneMax, Math.sqrt(w[0] * w[0] + w[1] * w[1] + w[2] * w[2]));
            if (ecart > ECART_PROXY_MAX) {
                // Le pas fautif au journal : la vitesse du proxy et celle du point, la place du proxy face au véhicule.
                LOGGER.info(String.format(Locale.ROOT, "[essai] passager : écart %.2f m/s ; proxy v=(%.2f, %.2f, %.2f),"
                        + " point v=(%.2f, %.2f, %.2f), à (%.2f, %.2f, %.2f) du corps, qui va à (%.2f, %.2f, %.2f) et tourne à"
                        + " (%.2f, %.2f, %.2f) rad/s", ecart, v[0], v[1], v[2], point[0], point[1], point[2], r[0], r[1], r[2],
                        vl[0], vl[1], vl[2], w[0], w[1], w[2]));
            }
        }

        private static String passager() {
            int poses = pasDuPassager - pasSansProxy;
            boolean reussi = pasDuPassager >= 20 && pasSansProxy <= pasDuPassager / 10 && ecartProxyMax <= ECART_PROXY_MAX
                    && passagerDernierEcart < 3.0;
            return String.format(Locale.ROOT, "PASSAGER : %s — %d pas à plus de %.0f m/s, %d sans proxy du passager, écart"
                    + " de vitesse du proxy au point d'appui %.2f m/s au pire, %.2f en moyenne (proxy à %.2f m/s au plus),"
                    + " véhicule tournant à %.2f rad/s au plus, passager à %.2f m de lui à la fin", reussi ? "réussi" : "échec", pasDuPassager, VITESSE_JUGEE,
                    pasSansProxy, ecartProxyMax, poses == 0 ? 0.0 : ecartProxySomme / poses, vitesseProxyMax,
                    tourneMax, passagerDernierEcart);
        }

        /** L'écart de vitesse accepté au p90 des acquittements, en m/s, quand un contrôleur pousse le véhicule prédit. */
        private static final double ECART_VITESSE_FORCES = 0.05;

        /**
         * {@return le verdict FORCES (ADR-204 D7)} Le client a calculé des forces de contrôleur pendant la conduite, et ce
         * qu'il prédit s'accorde avec le serveur à l'acquittement : des forces posées d'un seul côté écarteraient les
         * vitesses de leur accélération multipliée par l'aller-retour.
         */
        private static String forces() {
            double[] vitesses = ecarts.stream().mapToDouble(e -> e[2]).sorted().toArray();
            int n = vitesses.length;
            double p90 = n == 0 ? Double.NaN : vitesses[Math.min(n - 1, n * 9 / 10)];
            boolean reussi = ticksAvecForce >= 40 && n >= 20 && p90 <= ECART_VITESSE_FORCES;
            return String.format(Locale.ROOT, "FORCES : %s — le client a calculé une force de contrôleur sur %d tick(s) ;"
                    + " %d acquittement(s) comparés, écart de vitesse p50 %.4f, p90 %.4f, max %.4f m/s (p90 admis %.2f)",
                    reussi ? "réussi" : "ÉCHOUÉ", ticksAvecForce, n, n == 0 ? Double.NaN : vitesses[n / 2], p90,
                    n == 0 ? Double.NaN : vitesses[n - 1], ECART_VITESSE_FORCES);
        }

        /**
         * {@return le verdict ENSEMBLE (ADR-204 D4, CAP-37)} La prédiction a porté au moins un membre avec le véhicule, et
         * des corrections ont rejoué les états des deux.
         */
        private static String attelage() {
            long[] ensemble = dev.axion.forge.client.ClientPrediction.ensembleStats();
            boolean reussi = ensemble[4] >= 1 && ensemble[1] > 0;
            return String.format(Locale.ROOT, "ENSEMBLE : %s — %d membre(s) prédit(s) au plus, %d correction(s) sur %d à"
                    + " plusieurs états", reussi ? "réussi" : "ÉCHOUÉ", ensemble[4], ensemble[1], ensemble[0]);
        }

        /** À chaque acquittement, le contenu de la réserve du véhicule : prédit, puis au serveur, au même pas. */
        private static final List<double[]> contenusAcquittes = new ArrayList<>();

        private static void suivreLesContenus(dev.axion.physics.AssemblyStateView.Vehicle predit,
                dev.axion.physics.AssemblyStateView.Vehicle serveur) {
            contenusAcquittes.add(new double[] {predit.store(0), serveur.store(0)});
        }

        /**
         * {@return le verdict ALIMENTATION (CAP-102, ADR-229)} La réserve du véhicule s'est remplie au serveur, et neuf
         * acquittements sur dix trouvent le contenu prédit à moins d'un centième d'unité du sien, au même pas
         * ({@code net.prediction_tolerance_energy}) ; un tick de versement en vaut vingt.
         */
        private static String alimentation() {
            double[] ecarts = contenusAcquittes.stream().mapToDouble(c -> Math.abs(c[0] - c[1])).sorted().toArray();
            int n = ecarts.length;
            double bas = contenusAcquittes.stream().mapToDouble(c -> c[1]).min().orElse(Double.NaN);
            double fin = n == 0 ? Double.NaN : contenusAcquittes.get(n - 1)[1];
            double p90 = n == 0 ? Double.NaN : ecarts[Math.min(n - 1, n * 9 / 10)];
            return String.format(Locale.ROOT, "ALIMENTATION : %s — réserve du véhicule au serveur de %.3f à %.3f unités ;"
                    + " écart du prédit au même pas, %d acquittements : p50 %.4f, p90 %.4f, max %.4f (0,01 admis à p90)",
                    fin - bas > 5.0 && p90 <= 0.01 ? "réussi" : "ÉCHOUÉ", bas, fin, n,
                    n == 0 ? Double.NaN : ecarts[n / 2], p90, n == 0 ? Double.NaN : ecarts[n - 1]);
        }

        /** Le tick où le client a lu la benne à moitié vidée ; -1 avant. */
        private static int tickDecharge = -1;
        /** Les ticks prédits où la masse des charges au monde prédit n'est pas celle que le serveur a annoncée. */
        private static int ticksMalCharges;
        private static int ticksCharges;
        private static double masseAnnonceeAuDepart = Double.NaN;

        /**
         * ADR-217 D7 : à chaque tick prédit, la masse que le monde prédit a reçue pour le véhicule, face à celle que le
         * serveur a annoncée avant ce pas. L'annonce arrive entre deux pas : le pas qui suit la porte.
         */
        private static void suivreLaCharge(AxionEntity assembly) {
            double annoncee = 0;
            for (float masse : assembly.announcedLoadMasses()) {
                annoncee += masse;
            }
            if (!ClientPrediction.predicting() || ClientPrediction.predictedRoot() == null) {
                return;
            }
            if (Double.isNaN(masseAnnonceeAuDepart)) {
                masseAnnonceeAuDepart = annoncee;
            }
            if (annoncee != masseAnnonceePrecedente) {
                sequenceDeLAnnonce = ClientPrediction.lastSentSequence();
            }
            masseAnnonceePrecedente = annoncee;
            if (tickDecharge < 0 && Math.abs(annoncee - CHARGE_CLIENT / 2) < 0.5) {
                tickDecharge = tick;
            }
            // Un tick dont l'envoi est retenu ne fait pas de pas : l'annonce ne compte qu'une fois un pas fait après elle.
            if (ClientPrediction.lastSentSequence() > sequenceDeLAnnonce) {
                ticksCharges++;
                if (Math.abs(ClientPrediction.sentLoadMass() - annoncee) > 0.5) {
                    ticksMalCharges++;
                }
            }
        }

        private static double masseAnnonceePrecedente = Double.NaN;
        private static long sequenceDeLAnnonce;

        /** L'écart entre deux mondes au même pas, sur les corrections de {@code [debut ; fin[} : p90 de chaque mesure. */
        private static double[] ecartsEntre(int debut, int fin) {
            List<double[]> dedans = ecarts.stream().filter(e -> e[3] >= debut && e[3] < fin).toList();
            int n = dedans.size();
            double[] p90 = {n, Double.NaN, Double.NaN, Double.NaN};
            for (int rang = 0; rang < 3 && n > 0; rang++) {
                int mesure = rang;
                double[] tries = dedans.stream().mapToDouble(e -> e[mesure]).sorted().toArray();
                p90[rang + 1] = tries[Math.min(n - 1, n * 9 / 10)];
            }
            return p90;
        }

        /**
         * {@return le verdict CHARGE (ADR-217 D7, CAP-34)} Le monde prédit pèse la charge que le serveur a annoncée, à chaque
         * pas, puis la moitié quand le serveur l'ôte en pleine conduite ; et la conduite chargée s'accorde avec le serveur
         * au même pas, avant comme après.
         */
        private static String charge() {
            double[] plein = ecartsEntre(ATTENTE, tickDecharge < 0 ? Integer.MAX_VALUE : tickDecharge);
            double[] moitie = tickDecharge < 0 ? new double[] {0, Double.NaN, Double.NaN, Double.NaN}
                    : ecartsEntre(tickDecharge + REPRISE / 2, Integer.MAX_VALUE);
            boolean reussi = Math.abs(masseAnnonceeAuDepart - CHARGE_CLIENT) < 0.5 && tickDecharge > ATTENTE
                    && ticksCharges >= 60 && ticksMalCharges == 0 && plein[0] >= 20 && moitie[0] >= 20
                    && plein[3] <= ECART_VITESSE_CHARGE && moitie[3] <= ECART_VITESSE_CHARGE;
            return String.format(Locale.ROOT, "CHARGE : %s — %.0f kg annoncés au départ (%.0f posés), la moitié lue au tick"
                    + " %d ; monde prédit chargé d'une autre masse que l'annonce à %d tick(s) sur %d ; écart au serveur au même"
                    + " pas, p90 : plein, %.0f corrections, %.5f m, %.5f rad, %.4f m/s ; à moitié, %.0f corrections, %.5f m,"
                    + " %.5f rad, %.4f m/s (vitesse admise %.2f)", reussi ? "réussi" : "ÉCHOUÉ", masseAnnonceeAuDepart,
                    CHARGE_CLIENT, tickDecharge, ticksMalCharges, ticksCharges, plein[0], plein[1], plein[2], plein[3],
                    moitie[0], moitie[1], moitie[2], moitie[3], ECART_VITESSE_CHARGE);
        }

        /**
         * L'écart de vitesse accepté au p90 des acquittements d'un engin chargé, en m/s : 0,0000 relevé sur trois passes,
         * 0,157 m/s au moins quand le monde prédit ne pèse pas la charge (ADR-168, précision du 2026-12-24).
         */
        private static final double ECART_VITESSE_CHARGE = 0.05;

        /** L'écart de position admis avant l'appui, en mètres : 1,2 mm relevé sans défaut, 0,31 m au moins avec. */
        private static final double ECART_DEPART_M = 0.05;
        private static int ticksDepart;
        private static double pireDepart;

        /** La première place du véhicule du serveur avant l'appui, et le plus loin qu'il s'en est écarté de lui-même. */
        private static Vec3 poseDepart;
        private static double mouvementDepart;

        /** Les acquittements d'avant l'appui qu'il faut pour juger au même pas. */
        private static final int ACQUITTEMENTS_DEPART = 10;

        /**
         * {@return le verdict DEPART (T-1104)} Tant que le conducteur n'a rien demandé, le véhicule du serveur est posé : le
         * monde prédit, qui naît de son état, y reste avec lui. Un monde prédit né dans une section pleine posée faute d'un
         * chunk (R-640) l'en expulsait : 0,7 m plus haut et 1,2 m plus loin avant l'arrivée du chunk.
         *
         * <p>Un engin que l'eau balance n'est pas posé : le monde prédit, en avance de l'aller-retour, y est ailleurs que le
         * dernier état reçu sans se tromper. Quand le serveur le déplace de plus que l'écart admis, il se juge donc au même
         * pas, au p90 des acquittements d'avant l'appui, au même seuil ; un monde prédit expulsé s'y voit aussi.
         */
        private static String depart() {
            if (mouvementDepart > ECART_DEPART_M) {
                double[] auPas = acquittements.stream().filter(a -> sequenceAppui < 0 || a[1] < sequenceAppui)
                        .mapToDouble(a -> Math.sqrt(Math.pow(a[2] - a[5], 2) + Math.pow(a[3] - a[6], 2)
                                + Math.pow(a[4] - a[7], 2))).sorted().toArray();
                int n = auPas.length;
                double p90 = n == 0 ? Double.NaN : auPas[Math.min(n - 1, n * 9 / 10)];
                boolean suivi = ticksDepart > 0 && n >= ACQUITTEMENTS_DEPART && p90 <= ECART_DEPART_M;
                return String.format(Locale.ROOT, "DEPART : %s — %d tick(s) prédit(s) avant l'appui, engin que le serveur balance"
                        + " de %.3f m, jugé au même pas : écart p90 %.4f m, max %.4f m sur %d acquittements (%.2f admis au p90,"
                        + " %d au moins)", suivi ? "réussi" : "ÉCHOUÉ", ticksDepart, mouvementDepart, p90,
                        n == 0 ? Double.NaN : auPas[n - 1], n, ECART_DEPART_M, ACQUITTEMENTS_DEPART);
            }
            boolean reussi = ticksDepart > 0 && pireDepart <= ECART_DEPART_M;
            return String.format(Locale.ROOT, "DEPART : %s — %d tick(s) prédit(s) avant l'appui, pire écart de position au"
                    + " serveur %.4f m (%.2f admis)", reussi ? "réussi" : "ÉCHOUÉ", ticksDepart, pireDepart,
                    ECART_DEPART_M);
        }

        private static String t416(Prediction boucle) {
            double seuil = RuntimeAccess.get().outcome().config().getFloat("net.snap_threshold");
            List<double[]> paires = new ArrayList<>();
            int ecartees = 0;
            for (int i = 1; i < images.size(); i++) {
                double[] a = images.get(i - 1);
                double[] b = images.get(i);
                double ticks = b[1] - a[1];
                if (ticks <= 1e-6 || ticks > IMAGE_MAX_TICKS) {
                    ecartees++;
                    continue;
                }
                // Déplacement x et z, durée en ticks, durée réelle en ms, rang de l'image.
                // La durée est celle des dates des poses (début d'image, colonne 5), pas des fins d'image : la correction
                // se résorbe sur celles-là, et la fin d'une image dérive de la sienne de la durée de son rendu (ADR-168, 6f).
                paires.add(new double[] {b[2] - a[2], b[3] - a[3], ticks, (b[5] - a[5]) / 1e6, i});
            }
            double pire = 0;
            double pireCm = 0;
            int image = -1;
            for (int k = 0; k < paires.size(); k++) {
                List<double[]> autour = paires.subList(Math.max(0, k - 6), Math.min(paires.size(), k + 7));
                double[] vx = autour.stream().mapToDouble(p -> p[0] / p[2]).sorted().toArray();
                double[] vz = autour.stream().mapToDouble(p -> p[1] / p[2]).sorted().toArray();
                double[] p = paires.get(k);
                double ecart = Math.hypot(p[0] - vx[vx.length / 2] * p[2], p[1] - vz[vz.length / 2] * p[2]);
                // Le seuil que le moteur applique à cette allure ; la seule vitesse horizontale, au plus celle du véhicule :
                // le juge n'est jamais plus large que D5.
                double allure = Math.hypot(vx[vx.length / 2], vz[vz.length / 2])
                        * 1000.0 / dev.axion.net.ServerClock.TICK_MILLIS;
                double permis = Interpolation.snapDistance(seuil, allure) * p[3] / Interpolation.CORRECTION_MILLIS + 0.01;
                if (ecart / permis > pire) {
                    pire = ecart / permis;
                    pireCm = ecart * 100;
                    image = (int) p[4];
                }
            }
            double[] piste = ClientPrediction.trackCorrections();
            boolean reussi = boucle.replays() > 0 && !paires.isEmpty() && pire <= 1.0 && piste[0] == 0;
            String detail = boucle.replays() == 0 ? "aucune correction rejouée : rien d'éprouvé"
                    : String.format(Locale.ROOT, "%d correction(s) rejouée(s), %d téléportée(s), plus grand écart lissé"
                            + " %.2f m ; sur %d paires d'images (%d écartées, plus d'un tick), le pire écart au trajet est"
                            + " de %.1f cm (image %d), %.0f %% de ce que D5 permet", boucle.replays(), (long) piste[0],
                            piste[1], paires.size(), ecartees, pireCm, image, pire * 100);
            return "T-416 : " + (reussi ? "réussi" : "ÉCHOUÉ") + " — " + detail;
        }

        /** {@return la répartition d'un écart sur les corrections comparées : p50, p90, p99, max} */
        private static String repartition(String nom, int rang) {
            double[] valeurs = ecarts.stream().mapToDouble(e -> e[rang]).sorted().toArray();
            if (valeurs.length == 0) {
                return nom + " : aucune comparaison";
            }
            int n = valeurs.length;
            return String.format(Locale.ROOT, "%s, %d comparaisons : p50 %.3e, p90 %.3e, p99 %.3e, max %.3e", nom, n,
                    valeurs[n / 2], valeurs[Math.min(n - 1, n * 9 / 10)], valeurs[Math.min(n - 1, n * 99 / 100)],
                    valeurs[n - 1]);
        }

        /**
         * ADR-168 D10 : le coût d'un rejeu de 64 ticks, au banc du vrai client — la restauration de l'état du serveur,
         * puis 64 pas du monde prédit, l'accélérateur à fond. Dix d'échauffement, puis {@link #REJEUX} mesurés.
         */
        private static List<String> banc() {
            PredictedWorld monde = ClientPrediction.world();
            byte[] etat = ClientPrediction.lastServerState();
            AxionEntity vehicule = ClientPrediction.vehicle();
            if (monde == null || etat == null || vehicule == null) {
                return List.of("banc du rejeu : aucun monde prédit, rien de mesuré");
            }
            BodyState racine = ClientPrediction.predictedRoot();
            double[] observateur = racine == null ? new double[] {LOIN + 8.0, SOL_Y + 1.0, 0.0} : racine.position();
            dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
            dev.axion.definition.Definition definition =
                    runtime.definitions().get(vehicule.definitionId()).orElse(null);
            dev.axion.asset.DefinitionCompiler.Summary resume = definition == null ? null
                    : runtime.compiledDefinition(definition.id().toString()).orElse(null);
            List<String> lignes = new ArrayList<>();
            double[] p50 = new double[4];
            int[] tailles = {0, 8, 16, 32};
            for (int rang = 0; rang < tailles.length; rang++) {
                int n = resume == null ? 0 : tailles[rang];
                // ADR-168, précision 6c-C2 : n proxies du véhicule de test, en couronne autour du véhicule prédit,
                // posés à chaque pas comme le client les pose.
                SimCommandStream creation = new SimCommandStream();
                List<double[]> places = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    double angle = 2 * Math.PI * i / n;
                    double r = 8 + (i % 4) * 4;
                    double[] place = {observateur[0] + r * Math.cos(angle), observateur[1], observateur[2]
                            + r * Math.sin(angle)};
                    places.add(place);
                    creation.createKinematicAssembly(PROXY_BANC + i, PredictedWorld.GENERATION, monde.dimension(), place,
                            new float[] {0f, 0f, 0f, 1f}, definition.hash());
                }
                VehicleInput plein = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0);
                monde.step(VehicleInput.NONE, creation.setObservers(monde.dimension(), new double[][] {observateur}));
                long[] durees = new long[REJEUX];
                for (int essai = -10; essai < REJEUX; essai++) {
                    long debut = System.nanoTime();
                    monde.restore(etat);
                    for (int pas = 0; pas < Prediction.HISTORY; pas++) {
                        SimCommandStream commandes = new SimCommandStream().setObservers(monde.dimension(),
                                new double[][] {observateur});
                        for (int i = 0; i < n; i++) {
                            commandes.setAssemblyPose(PROXY_BANC + i, PredictedWorld.GENERATION, List.of(
                                    new SimCommandStream.KinematicPose(resume.rootNode(), places.get(i),
                                            new float[] {0f, 0f, 0f, 1f})));
                        }
                        monde.step(plein, commandes);
                    }
                    if (essai >= 0) {
                        durees[essai] = System.nanoTime() - debut;
                    }
                }
                SimCommandStream retrait = new SimCommandStream();
                for (int i = 0; i < n; i++) {
                    retrait.removeAssembly(PROXY_BANC + i, PredictedWorld.GENERATION);
                }
                monde.step(VehicleInput.NONE, retrait);
                Arrays.sort(durees);
                p50[rang] = durees[REJEUX / 2] / 1e6;
                lignes.add(String.format(Locale.ROOT,
                        "banc du rejeu de %d ticks (restauration comprise), %d proxies, %d mesures : p50 %.3f ms,"
                                + " p90 %.3f ms, p99 %.3f ms, max %.3f ms",
                        Prediction.HISTORY, n, REJEUX, p50[rang], durees[REJEUX * 9 / 10] / 1e6,
                        durees[REJEUX * 99 / 100] / 1e6, durees[REJEUX - 1] / 1e6));
            }
            if (resume != null) {
                lignes.add(String.format(Locale.ROOT, "coût d'un proxy par pas, d'après les p50 : %.1f µs (8), %.1f µs"
                        + " (16), %.1f µs (32)", (p50[1] - p50[0]) * 1000 / 8 / Prediction.HISTORY,
                        (p50[2] - p50[0]) * 1000 / 16 / Prediction.HISTORY,
                        (p50[3] - p50[0]) * 1000 / 32 / Prediction.HISTORY));
            }
            return lignes;
        }
    }
}
