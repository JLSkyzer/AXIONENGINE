package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.vehicle.DriverInput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.CameraType;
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
import net.minecraft.world.level.GameType;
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
 * ADR-178, l'essai à deux processus du portage (CAP-14) : un vrai serveur dédié, qui juge les positions de son joueur comme en
 * ligne (« moved wrongly », « moved too quickly », expulsion « en train de voler »), un vrai client, une latence injectée par un
 * {@link RelaisLatence}. Le joueur, en survie, est debout sur un véhicule que le serveur conduit en cercle. Inerte sans ses
 * propriétés ; le contenu de développement ne part jamais dans le mod livré.
 *
 * <ul>
 *   <li>Le serveur ({@code runServer}), sous {@code AXION_ESSAI_PORTEUR=1}, pose un sol en altitude, le véhicule, lâche le joueur
 *       au-dessus, puis conduit {@value #CONDUITE} ticks. Il s'arrête quand le joueur part, ou au bout de
 *       {@link #DUREE_SERVEUR_S} secondes.</li>
 *   <li>Le client ({@code runEssaiClientPorteur}), sous {@code -Daxion.essai.porteur=<délai d'un sens, ms>}, se connecte par le
 *       relais, relève {@value #MESURE} ticks de portage dès que le véhicule part, écrit {@code rapport-porteur.txt}, puis
 *       s'arrête. Sous {@code -Daxion.essai.film}, il se filme à la troisième personne.</li>
 *   <li>CAP-14 : sous {@code AXION_ESSAI_PORTEUR_ATTELAGE=1}, le serveur attelle à la corde une remorque derrière le
 *       véhicule, et le joueur est lâché sur elle : il est porté par un membre d'un ensemble en mouvement. Sous
 *       {@code AXION_ESSAI_PORTEUR_MOB=1}, un cochon sans IA est posé sur le même plateau ; sous {@code -Daxion.essai.mob},
 *       le client juge ce qu'il en voit ({@link SuiviDuCochon}).</li>
 * </ul>
 */
public final class EssaiPorteur {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION essai");

    private static final boolean SERVEUR = "1".equals(System.getenv("AXION_ESSAI_PORTEUR"));
    /** Un second joueur, l'observateur ({@link EssaiObservateur}), regarde le porté : le serveur l'attend aussi. */
    private static final boolean DEUX = "1".equals(System.getenv("AXION_ESSAI_PORTEUR_DEUX"));
    private static final String OBSERVATEUR = "Observateur";
    /** Un véhicule d'essai au siège réglé : le porté s'y assoit au volant au lieu d'être lâché dessus (ADR-177). */
    private static final String SIEGE = System.getenv("AXION_ESSAI_SIEGE");
    /** La place où il s'assoit : au volant, la voiture reste ; ailleurs, le serveur la conduit. */
    private static final String PLACE = System.getenv().getOrDefault("AXION_ESSAI_PLACE", "conducteur");
    /**
     * Sous {@code AXION_ESSAI_VALEURS=1}, avec un siège : le serveur met le réservoir au quart, use la première roue à 0,4
     * et fait pleuvoir, puis dit ses valeurs, que l'observateur doit lire chez lui (ADR-176, ADR-182).
     */
    private static final boolean VALEURS = "1".equals(System.getenv("AXION_ESSAI_VALEURS"));
    /**
     * Sous {@code AXION_ESSAI_ECHELLE=<facteur>}, avec un siège : le serveur change l'échelle du véhicule occupé en cours de
     * mesure ({@code Assembly.setScale}, ADR-189) ; l'observateur juge ce qu'il en voit.
     */
    private static final double ECHELLE = Double.parseDouble(System.getenv().getOrDefault("AXION_ESSAI_ECHELLE", "0"));
    /** Le tick de conduite où le véhicule change d'échelle : le porté est assis depuis un moment, la mesure bat son plein. */
    private static final int ECHELLE_A = 40;
    /**
     * Sous {@code AXION_ESSAI_RETARD=1} : les deux processus disent au journal de quoi calculer le retard réel du porté face
     * à celui que le serveur lui prête ({@code tools/campagne/retard.py}, ADR-184).
     */
    private static final boolean RETARD = "1".equals(System.getenv("AXION_ESSAI_RETARD"));
    private static final boolean ATTELAGE = "1".equals(System.getenv("AXION_ESSAI_PORTEUR_ATTELAGE"));
    private static final boolean MOB = "1".equals(System.getenv("AXION_ESSAI_PORTEUR_MOB"));
    private static final boolean MOB_CLIENT = Boolean.getBoolean("axion.essai.mob");
    /** CAP-14 : le client relève à chaque tick le temps que le portage lui a pris ({@link dev.axion.diag.CarryMetrics}). */
    private static final boolean COUT = Boolean.getBoolean("axion.essai.cout");
    /** Le véhicule à attelage et sa remorque, du contenu de développement (ADR-171). */
    private static final String REMORQUEUSE = "axion:test/remorqueuse";
    private static final String REMORQUE = "axion:test/remorque";
    /**
     * Le cochon, derrière le joueur sur le même plateau, sans le toucher à aucun lacet : les boîtes de vanilla ne tournent
     * pas avec le véhicule, et se poussent dès que leurs centres sont à moins de 0,75 bloc sur les deux axes, soit 1,06 en
     * diagonale. Posé à 0,8, il poussait le joueur de 0,67 bloc dans les virages.
     */
    private static final double MOB_ARRIERE = 1.2;
    private static final long DELAI_MS = Long.getLong("axion.essai.porteur", -1L);
    /** La gigue du relais, en millisecondes : chaque morceau attend de 0 à tant de plus, au hasard. */
    private static final long GIGUE_MS = Long.getLong("axion.essai.gigue", 0L);
    private static final boolean FILM = Boolean.getBoolean("axion.essai.film");
    /**
     * ADR-183 D4 : au lieu de le conduire, le serveur fige le véhicule et le mène comme un ascenseur — vers le haut, un
     * palier, vers le bas, puis de côté. Au serveur sous {@code AXION_ESSAI_ASCENSEUR=1}, au client sous
     * {@code -Daxion.essai.ascenseur}.
     */
    private static final boolean ASCENSEUR = "1".equals(System.getenv("AXION_ESSAI_ASCENSEUR"));
    private static final boolean ASCENSEUR_CLIENT = Boolean.getBoolean("axion.essai.ascenseur");
    /** Les ticks de chaque étape : monter, tenir, descendre, aller de côté ; et la vitesse, en blocs par tick. */
    private static final int MONTE = 120;
    private static final int TIENT = 40;
    private static final int DESCEND = 120;
    private static final double PAS = 0.05;

    /**
     * ADR-183 D4 : le joueur debout au sol devant le véhicule, que le serveur fige et mène contre lui. Au serveur sous
     * {@code AXION_ESSAI_POUSSEE=1} ; le client, jamais porté, s'en va de lui-même, et seul le serveur juge.
     */
    private static final boolean POUSSEE = "1".equals(System.getenv("AXION_ESSAI_POUSSEE"));
    /** Les ticks de poussée, et la distance du joueur devant le véhicule au départ, en blocs. */
    private static final int POUSSE = 120;
    private static final double DEVANT = 4.0;

    /**
     * ADR-209, tranche 7 : avec un siège, le serveur fige le véhicule, le lève, et lui fait faire {@value #TOURS} boucles sur
     * place, le porté debout dedans ({@link JugeDeLaBoucle}). Au serveur sous {@code AXION_ESSAI_PORTEUR_BOUCLE=1}.
     */
    private static final boolean BOUCLE = "1".equals(System.getenv("AXION_ESSAI_PORTEUR_BOUCLE"));
    private static final int TOURS = 4;
    /** Les ticks de la levée, puis de chaque tour : 6° par tick ; et le roulis, qui écarte la boucle du pôle exact. */
    private static final int LEVEE = 40;
    private static final int TOUR = 60;
    private static final float ROULIS = 10f;

    private static final int DUREE_SERVEUR_S = 300;
    private static final String HOTE = "127.0.0.1";
    private static final int PORT = 25599;
    private static final int PORT_RELAIS = 25600;

    private static final int SOL_Y = 200;
    private static final int SOL_COTE = 64;
    private static final String VEHICULE = "axion:test/vehicule";

    /** Les ticks de conduite du serveur : vingt secondes, cinq fois les 80 ticks de l'expulsion « en train de voler ». */
    private static final int CONDUITE = 400;
    /** Les ticks que le client relève, dès que le véhicule part ; moins que la conduite, pour finir avant le freinage. */
    private static final int MESURE = 360;
    /** La commande de conduite, témoin compris : à mi-gaz, en cercle large. */
    private static final DriverInput CONDUIRE = new DriverInput(0.5, 0, 0.45, 0, 0, 1);

    /**
     * ADR-216 : le poste fixe d'exemple qui porte le joueur au lieu d'un véhicule — {@code quai}, une plateforme sur joint
     * commandé ; {@code bande}, une surface mobile. ADR-218 : {@code rame}, une voiture sur rails où il se tient debout
     * et clique sur les boutons de la porte ; {@code rame-assis}, il y est assis et fait de même ; {@code rame-vigie}, il est
     * assis sur le toit, l'œil hors de la boîte de la voiture. Au serveur par {@code AXION_ESSAI_PORTEUR_POSTE}, au client par {@code -Daxion.essai.poste}.
     */
    private static final String POSTE = System.getenv().getOrDefault("AXION_ESSAI_PORTEUR_POSTE", "");
    private static final String POSTE_CLIENT = System.getProperty("axion.essai.poste", "");
    private static final boolean QUAI_CLIENT = "quai".equals(POSTE_CLIENT);
    private static final boolean BANDE_CLIENT = "bande".equals(POSTE_CLIENT);
    private static final boolean VIGIE = "rame-vigie".equals(POSTE);
    private static final boolean VIGIE_CLIENT = "rame-vigie".equals(POSTE_CLIENT);
    private static final boolean ASSIS = VIGIE || "rame-assis".equals(POSTE);
    private static final boolean ASSIS_CLIENT = VIGIE_CLIENT || "rame-assis".equals(POSTE_CLIENT);
    private static final boolean RAME = ASSIS || "rame".equals(POSTE);
    private static final boolean RAME_CLIENT = ASSIS_CLIENT || "rame".equals(POSTE_CLIENT);
    /** La place de la voiture où le voyageur s'assoit : au banc, ou sur le toit. */
    private static final String BANC = VIGIE ? "vigie" : "banc";
    private static final String VOITURE = "axion:test/rails/voiture_habitee";
    private static final String VOIE = "axion:test/rails/voie_aiguillage";
    /** L'origine de la caisse au-dessus de celle de la voie : le rail, la hauteur d'un bogie, le bogie sous la caisse. */
    private static final double CAISSE = 0.125 + 0.15 + 0.3;
    /** Où le joueur est lâché, depuis le poste. */
    private static final Vec3 SUR_LE_POSTE = "quai".equals(POSTE) ? new Vec3(-4.0, 0.6, 0.0)
            : RAME ? new Vec3(-0.3, 0.15, -0.2) : new Vec3(0.0, 0.8, 3.0);
    /** Le tick de conduite où la plateforme redescend. */
    private static final int REDESCEND = 180;
    /** Les ticks relevés sur la bande : à deux blocs par seconde, il n'en atteint pas le bout. */
    private static final int MESURE_BANDE = 45;
    /** Les ticks relevés dans la rame : le trajet, l'aiguillage, la courbe, le frein, puis l'arrêt. */
    private static final int MESURE_RAME = 320;
    /**
     * Les ticks de la mesure où le voyageur clique : ouvrir puis fermer en roulant, le second clic après l'aiguillage ;
     * ouvrir puis fermer à l'arrêt.
     */
    private static final int[] CLICS = {30, 80, 190, 250};
    /** Les ticks laissés à la porte après un clic : l'aller-retour, la course du vantail, l'interpolation. */
    private static final int COURSE = 48;
    /** Les boutons de la paroi droite, ou du toit, dans le repère de la caisse : celui qui ouvre, celui qui ferme. */
    private static final double[][] BOUTONS = VIGIE_CLIENT ? new double[][] {{0.3, 2.48, -0.8}, {-0.3, 2.48, -0.8}}
            : new double[][] {{0.96, 1.3, -1.2}, {0.96, 1.0, -1.2}};

    /** Ce que la mesure exige : porté, resté à sa place, sur un vrai trajet. */
    private static final double PORTE_MIN = 0.95;
    private static final double DERIVE_MAX = 0.35;
    private static final double PARCOURS_MIN = QUAI_CLIENT ? 5.0 : BANDE_CLIENT ? 3.8 : RAME_CLIENT ? 25.0 : 10.0;
    /** De combien un joueur que la bande emporte peut revenir en arrière en un tick, en blocs. */
    private static final double RECUL_MAX = 0.02;

    private EssaiPorteur() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /** Le serveur : le sol, le véhicule, le joueur dessus, la conduite, puis l'arrêt. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
    public static final class Serveur {

        /** Ticks laissés au client pour charger, avant que le joueur soit lâché sur le véhicule ; puis avant le départ. */
        private static final int CHARGEMENT = 160;
        private static final int POSE = 60;

        private static long debut;
        private static ServerPlayer joueur;
        private static ServerPlayer spectateur;
        private static AxionEntity vehicule;
        /** Ce sur quoi le joueur est lâché et que la mesure suit : le véhicule, ou la remorque sous ATTELAGE. */
        private static AxionEntity plateau;
        private static boolean attelee;
        private static net.minecraft.world.entity.animal.Pig cochon;
        private static int cochonPorte;
        private static int tick;
        private static int portes;
        private static double parcours;
        private static double parcoursSeul;
        private static Vec3 avant;
        private static Vec3 base;
        private static double joueurAuDepart;
        private static AxionEntity voie;
        /** Le dernier ordre de la porte de la rame, et les ticks de conduite où un bogie avait quitté la voie. */
        private static double ordre;
        private static int horsVoie;

        private Serveur() {}

        /** Le premier moteur électrique, tel que ses sources le disent ; rien sans lui. */
        private static String moteur(dev.axion.api.assembly.Assembly assembly) {
            try {
                return String.format(Locale.ROOT, ", moteur %.0f tr/min %.3f kW",
                        assembly.source("motor.arriere.rpm"), assembly.source("motor.arriere.power"));
            } catch (IllegalArgumentException sansMoteur) {
                return "";
            }
        }

        /** Où le plateau doit être après {@code t} ticks de conduite, depuis sa place de départ. */
        private static Vec3 ascension(int t) {
            double haut = PAS * Math.min(t, MONTE) - PAS * Math.max(0, Math.min(t - MONTE - TIENT, DESCEND));
            double cote = PAS * Math.max(0, t - MONTE - TIENT - DESCEND);
            return base.add(cote, haut, 0.0);
        }

        /**
         * Mène le véhicule figé vers le joueur, à {@link #PAS} bloc par tick, puis l'arrête ; dit de combien le joueur a
         * été déplacé, sa hauteur au-dessus du véhicule — poussé devant, ou monté dessus s'il s'y marche (ADR-178 D5) —
         * et de combien il y est encore enfoncé au serveur, qui le voit en retard de sa latence.
         */
        private static void pousser(int conduite) {
            var assembly = ForgeAxionApi.view(vehicule);
            if (base == null) {
                assembly.setFrozen(true);
                base = vehicule.position();
                joueurAuDepart = joueur.getX();
            }
            assembly.setKinematicTransform(new dev.axion.api.assembly.Transform(
                    base.add(PAS * Math.min(conduite, POUSSE), 0.0, 0.0), vehicule.orientation(), new Vec3(1, 1, 1)));
            Vec3 sortie = AssemblyCollision.pushOut(joueur);
            double enfonce = sortie == null ? 0.0 : sortie.length();
            if (conduite % 20 == 0 || conduite == POUSSE + 40) {
                LOGGER.info(String.format(Locale.ROOT, "[porteur] poussée : tick %d, véhicule à x %.2f, joueur à x %.2f,"
                        + " poussé de %.2f bloc, %.2f au-dessus du véhicule, enfoncé de %.2f bloc", conduite,
                        vehicule.getX(), joueur.getX(), joueur.getX() - joueurAuDepart, joueur.getY() - vehicule.getY(),
                        enfonce));
            }
        }

        /** Lève le véhicule figé, puis le fait boucler sur place. */
        private static void boucler(int conduite) {
            var assembly = ForgeAxionApi.view(vehicule);
            if (base == null) {
                assembly.setFrozen(true);
                base = vehicule.position();
            }
            float cabre = 360f * Math.max(0, Math.min(conduite - LEVEE, TOURS * TOUR)) / TOUR;
            boolean tourne = conduite > LEVEE && conduite < LEVEE + TOURS * TOUR;
            assembly.setKinematicTransform(new dev.axion.api.assembly.Transform(
                    base.add(0.0, 0.1 * Math.min(conduite, LEVEE), 0.0),
                    new org.joml.Quaternionf().rotationY((float) Math.toRadians(-40f))
                            .rotateX((float) Math.toRadians(cabre))
                            .rotateZ((float) Math.toRadians(tourne ? ROULIS : 0f)), new Vec3(1, 1, 1)));
            if (conduite % 60 == 0) {
                LOGGER.info("[porteur] boucle : tick {}, cabré {}, le porté est assis : {}, en pose {}", conduite, cabre,
                        joueur.getVehicle() == vehicule, vehicule.occupantOf(joueur).pose());
            }
        }

        /** Mène le plateau figé à sa place de ce tick, et compte le portage comme la conduite le fait. */
        private static void menerLAscenseur(int conduite) {
            var assembly = ForgeAxionApi.view(vehicule);
            if (base == null) {
                assembly.setFrozen(true);
                base = vehicule.position();
            }
            assembly.setKinematicTransform(new dev.axion.api.assembly.Transform(ascension(conduite),
                    vehicule.orientation(), new Vec3(1, 1, 1)));
            CarrySupports.Support support = CarrySupports.of(joueur);
            if (support != null && support.assembly() == vehicule) {
                portes++;
            }
            if (avant != null) {
                parcours += vehicule.position().distanceTo(avant);
            }
            avant = vehicule.position();
            if (conduite % 40 == 0) {
                LOGGER.info(String.format(Locale.ROOT, "[porteur] ascenseur %d : %s, joueur à %.2f au-dessus, à %.2f de"
                        + " côté, plateau à %s", conduite, support == null ? "sans support" : "corps " + support.body(),
                        joueur.getY() - vehicule.getY(),
                        Math.hypot(joueur.getX() - vehicule.getX(), joueur.getZ() - vehicule.getZ()), vehicule.position()));
            }
        }

        /**
         * Lance la voiture ({@code depart}) et dit au journal chaque ordre de la porte, ce qu'elle a parcouru, et l'état de
         * ses bogies.
         */
        private static void menerLaRame(int conduite) {
            var rame = ForgeAxionApi.view(vehicule);
            if (conduite == 0) {
                ForgeAxionApi.view(voie).variables().set("depart", 1);
            }
            double porte = rame.variables().get("porte");
            List<dev.axion.physics.BogieReport> bogies = vehicule.bogieReports();
            boolean surLaVoie = bogies.size() == 2 && bogies.stream().allMatch(b -> b != null && b.onTrack());
            if (!surLaVoie) {
                horsVoie++;
            }
            if (porte != ordre) {
                ordre = porte;
                LOGGER.info(String.format(Locale.ROOT, "[porteur] rame : porte commandée à %.0f au tick %d, à %.2f m/s", porte,
                        conduite, bogies.isEmpty() || bogies.get(0) == null ? Double.NaN : bogies.get(0).speed()));
            }
            CarrySupports.Support support = CarrySupports.of(joueur);
            if (ASSIS ? joueur.getVehicle() == vehicule : support != null && support.assembly() == vehicule) {
                portes++;
            }
            if (avant != null) {
                parcours += vehicule.position().distanceTo(avant);
            }
            avant = vehicule.position();
            if (conduite % 20 == 0) {
                LOGGER.info(String.format(Locale.ROOT, "[porteur] rame %d : %s, parcours %.2f blocs, à (%.2f ; %.2f) de la voie,"
                        + " %.2f m/s, porte ouverte de %.2f, hors voie %d tick(s)", conduite, support == null
                        ? joueur.getVehicle() == vehicule ? "assis" : "sans support"
                        : "corps " + support.body() + ", retard " + support.lag(), parcours, vehicule.getX() - voie.getX(),
                        vehicule.getZ() - voie.getZ(), bogies.isEmpty() || bogies.get(0) == null ? Double.NaN
                                : bogies.get(0).speed(), rame.source("joint.coulisse.position"), horsVoie));
            }
        }

        /** Commande le poste par sa variable, et compte le portage comme la conduite le fait. */
        private static void menerLePoste(int conduite) {
            boolean quai = "quai".equals(POSTE);
            if (conduite == 0) {
                ForgeAxionApi.view(vehicule).variables().set(quai ? "plateau" : "marche", 1.0);
            } else if (quai && conduite == REDESCEND) {
                ForgeAxionApi.view(vehicule).variables().set("plateau", 0.0);
            }
            CarrySupports.Support support = CarrySupports.of(joueur);
            if (support != null && support.assembly() == vehicule) {
                portes++;
            }
            if (avant != null) {
                parcours += joueur.position().distanceTo(avant);
            }
            avant = joueur.position();
            if (conduite % 20 == 0) {
                LOGGER.info(String.format(Locale.ROOT, "[porteur] poste %d : %s, joueur à (%.2f ; %.2f ; %.2f) du poste",
                        conduite, support == null ? "sans support" : "corps " + support.body(),
                        joueur.getX() - vehicule.getX(), joueur.getY() - vehicule.getY(), joueur.getZ() - vehicule.getZ()));
            }
        }

        /**
         * Le sol, en damier de quatre blocs pour que la vitesse se voie, posé dès le premier tick : posé à l'arrivée du joueur,
         * sa lumière n'était pas encore calculée chez le client, et le film sortait noir. Ses chunks restent chargés : le monde
         * fait parfois naître le joueur à plus de 176 blocs, hors des chunks d'apparition, et le véhicule posé se déchargeait
         * avant qu'il n'arrive, pour revenir sous une autre entité que celle que l'essai tenait (2026-12-23).
         */
        private static void poserLeSol(ServerLevel monde) {
            for (int x = -2; x < SOL_COTE / 16 + 2; x++) {
                for (int z = -2; z < SOL_COTE / 16 + 2; z++) {
                    monde.setChunkForced(x, z, true);
                }
            }
            for (int x = 0; x < SOL_COTE; x++) {
                for (int z = 0; z < SOL_COTE; z++) {
                    boolean clair = (x / 4 + z / 4) % 2 == 0;
                    monde.setBlockAndUpdate(new BlockPos(x, SOL_Y, z),
                            (clair ? Blocks.SMOOTH_STONE : Blocks.GRAY_CONCRETE).defaultBlockState());
                }
            }
        }

        /** @param event la fin d'un tick du serveur, avant le transport : la position telle que le porté l'a envoyée */
        @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
        public static void releverLeRecu(TickEvent.ServerTickEvent event) {
            if (SERVEUR && RETARD && event.phase == TickEvent.Phase.END && joueur != null && vehicule != null
                    && tick >= CHARGEMENT) {
                // Ce gestionnaire passe avant `mener`, qui compte le tick : le même numéro que son relevé.
                LOGGER.info("[retard] recu {} {} {} {}", tick + 1, joueur.getX(), joueur.getY(), joueur.getZ());
            }
        }

        /** @param event la fin d'un tick du serveur ; relevé après le transport (ServerCarry) */
        @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
        public static void mener(TickEvent.ServerTickEvent event) {
            if (!SERVEUR || event.phase != TickEvent.Phase.END) {
                return;
            }
            MinecraftServer serveur = event.getServer();
            if (debut == 0) {
                debut = System.nanoTime();
                poserLeSol(serveur.overworld());
            }
            if (System.nanoTime() - debut > DUREE_SERVEUR_S * 1_000_000_000L
                    || (joueur != null && joueur.hasDisconnected())) {
                LOGGER.info("[porteur] fin du serveur d'essai : porté {} ticks sur {} de conduite, parcours {} blocs", portes,
                        Math.max(0, Math.min(tick - CHARGEMENT - POSE, CONDUITE)),
                        String.format(Locale.ROOT, "%.1f", parcours));
                if (cochon != null) {
                    LOGGER.info("[porteur] cochon porté {} ticks sur {} de conduite", cochonPorte,
                            Math.max(0, Math.min(tick - CHARGEMENT - POSE, CONDUITE)));
                }
                serveur.halt(false);
                return;
            }
            ServerLevel monde = serveur.overworld();
            if (joueur == null) {
                ServerPlayer porte = null;
                ServerPlayer regard = null;
                for (ServerPlayer present : serveur.getPlayerList().getPlayers()) {
                    if (DEUX && OBSERVATEUR.equals(present.getGameProfile().getName())) {
                        regard = present;
                    } else {
                        porte = present;
                    }
                }
                if (porte == null || DEUX && regard == null) {
                    return;
                }
                if (regard != null) {
                    regard.setGameMode(GameType.SPECTATOR);
                    spectateur = regard;
                }
                monde.setWeatherParameters(20 * 60 * 20, 0, false, false);
                monde.setDayTime(6000);
                joueur = porte;
                joueur.setGameMode(GameType.SURVIVAL);
                // Sous ATTELAGE, la remorque occupe les cinq blocs derrière le véhicule : le joueur attend plus loin.
                joueur.teleportTo(monde, SOL_COTE / 2.0, SOL_Y + 1.0, SOL_COTE / 2.0 + (ATTELAGE ? 14.0 : 5.0), 180f, 15f);
                try {
                    Vec3 depart = new Vec3(SOL_COTE / 2.0 + 0.5, SOL_Y + 1.3, SOL_COTE / 2.0 + 0.5);
                    if (RAME) {
                        voie = AssembliesDeTest.poser(monde, VOIE, new Vec3(depart.x, SOL_Y + 1.0, depart.z),
                                new float[] {0f, 0f, 0f, 1f});
                        ForgeAxionApi.view(voie).variables().set("aiguille", 1);
                        vehicule = AssembliesDeTest.poser(monde, VOITURE, voie.position().add(0.0, CAISSE, -1.5),
                                new float[] {0f, 0f, 0f, 1f});
                        plateau = vehicule;
                        joueur.teleportTo(monde, depart.x, SOL_Y + 1.0, depart.z + 8.0, 180f, 15f);
                        return;
                    }
                    if (!POSTE.isEmpty()) {
                        vehicule = AssembliesDeTest.poser(monde, "quai".equals(POSTE) ? "axion:example/loading_dock"
                                : "axion:example/conveyor", new Vec3(depart.x, SOL_Y + 1.0, depart.z),
                                new float[] {0f, 0f, 0f, 1f});
                        plateau = vehicule;
                        ForgeAxionApi.view(vehicule).variables().set("quai".equals(POSTE) ? "plateau" : "marche", 0.0);
                        // Loin des boutons et de la plateforme, le temps que son client charge.
                        joueur.teleportTo(monde, depart.x, SOL_Y + 1.0, depart.z + 12.0, 180f, 15f);
                        return;
                    }
                    vehicule = AssembliesDeTest.poser(monde, SIEGE != null ? SIEGE : ATTELAGE ? REMORQUEUSE : VEHICULE,
                            depart, new float[] {0f, 0f, 0f, 1f});
                    plateau = ATTELAGE ? AssembliesDeTest.poser(monde, REMORQUE, depart.add(0.0, 0.0, 5.0),
                            new float[] {0f, 0f, 0f, 1f}) : vehicule;
                } catch (IllegalStateException refus) {
                    LOGGER.error("[porteur] ÉCHEC : véhicule non posé — {}", refus.getMessage());
                    serveur.halt(false);
                }
                return;
            }
            tick++;
            if (tick == CHARGEMENT) {
                for (AxionEntity posee : new AxionEntity[] {vehicule, plateau, voie}) {
                    if (posee != null && posee.isRemoved()) {
                        LOGGER.error("[porteur] ÉCHEC : l'assembly posée {} a quitté le monde avant l'essai : {}", posee.getId(),
                                posee.getRemovalReason());
                        serveur.halt(false);
                        return;
                    }
                }
            }
            if (ATTELAGE && !attelee && vehicule != null && plateau != null && vehicule.hasPhysicalBounds()
                    && plateau.hasPhysicalBounds() && AttachmentRuntime.current() != null) {
                dev.axion.api.attach.AttachResult corde = AttachmentRuntime.current().attach(vehicule, "attelage",
                        plateau, "attelage", java.util.Set.of("rope"), "axion");
                attelee = corde.attached();
                LOGGER.info("[porteur] corde vers la remorque au tick {} : {}", tick,
                        attelee ? "posée" : corde.message());
                if (attelee) {
                    ForgeAxionApi.view(plateau).vehicle().orElseThrow().drive(DriverInput.NONE);
                }
            }
            if (spectateur != null && vehicule != null) {
                // L'observateur suit le véhicule, de trois quarts et au-dessus.
                spectateur.teleportTo(monde, vehicule.getX() + 5.0, vehicule.getY() + 3.5, vehicule.getZ() + 6.0, 140f,
                        22f);
            }
            double[] gardee = RETARD && tick >= CHARGEMENT ? vehicule.carryPoses(0) : null;
            if (gardee != null) {
                CarrySupports.Support porte = CarrySupports.of(joueur);
                LOGGER.info("[retard] choisi {} {} {} {} {} {} {} {} {} {}", tick, porte == null ? -1 : porte.lag(),
                        dev.axion.forge.net.AxionNetwork.roundTripTicks(joueur.getUUID()), gardee[0], gardee[1],
                        gardee[2], gardee[3], gardee[4], gardee[5], gardee[6]);
            }
            // Le témoin : le véhicule conduit seul, loin du joueur, avec la même commande, puis freiné.
            if (POSTE.isEmpty() && tick >= 20 && tick < CHARGEMENT) {
                var seul = ForgeAxionApi.view(vehicule).vehicle().orElseThrow();
                seul.drive(tick < 80 ? CONDUIRE : new DriverInput(0, 1, 0, 0, 1, 0));
                if (tick < 80) {
                    if (avant != null) {
                        parcoursSeul += vehicule.position().subtract(avant).horizontalDistance();
                    }
                    avant = vehicule.position();
                } else if (tick == 80) {
                    LOGGER.info(String.format(Locale.ROOT, "[porteur] témoin : seul, le véhicule a parcouru %.2f blocs en 60"
                            + " ticks", parcoursSeul));
                    avant = null;
                }
            }
            if (tick == CHARGEMENT && SIEGE != null) {
                boolean assis = vehicule.reseat(joueur, PLACE);
                LOGGER.info("[porteur] joueur lâché au-dessus du véhicule : assis à la place {} {}", PLACE, assis);
                int posture = BOUCLE ? vehicule.variables().declared().indexOf("posture") : -1;
                if (posture >= 0) {
                    // Le dernier rang de vehicule_assiette : debout.
                    vehicule.variables().set(posture, vehicule.seatOf(joueur), 3, "essai");
                }
                if (VALEURS) {
                    var assembly = ForgeAxionApi.view(vehicule);
                    var reservoir = assembly.energy().stores().get(0);
                    reservoir.set(reservoir.capacity() / 4);
                    assembly.vehicle().orElseThrow().setWear(vehicule.wheelNodes().get(0), 0.4);
                    monde.setWeatherParameters(0, 20 * 60 * 20, true, false);
                    // Un moteur électrique ne tourne que son contact mis, une variable du conducteur absent.
                    if (assembly.variables().names().contains("contact")) {
                        assembly.variables().setBoolean("contact", true);
                    }
                }
            } else if (tick == CHARGEMENT && POUSSEE) {
                joueur.teleportTo(monde, vehicule.getX() + DEVANT, SOL_Y + 1.0, vehicule.getZ(), 90f, 10f);
                LOGGER.info("[porteur] joueur lâché au sol devant le véhicule");
            } else if (tick == CHARGEMENT && !POSTE.isEmpty()) {
                Vec3 la = vehicule.position().add(SUR_LE_POSTE);
                joueur.teleportTo(monde, la.x, la.y, la.z, 180f, 15f);
                if (ASSIS) {
                    vehicule.reseat(joueur, BANC);
                }
                LOGGER.info("[porteur] joueur lâché au-dessus du poste {}, assis {}", POSTE,
                        joueur.getVehicle() == vehicule);
            } else if (tick == CHARGEMENT) {
                joueur.teleportTo(monde, plateau.getX(), plateau.getY() + 2.5, plateau.getZ(), 180f, 15f);
                LOGGER.info("[porteur] joueur lâché au-dessus du véhicule");
                if (MOB) {
                    cochon = net.minecraft.world.entity.EntityType.PIG.create(monde);
                    cochon.setNoAi(true);
                    monde.addFreshEntity(cochon);
                    cochon.moveTo(plateau.getX(), plateau.getY() + 2.5, plateau.getZ() + MOB_ARRIERE, 0f, 0f);
                    cochon.move(net.minecraft.world.entity.MoverType.SELF, new Vec3(0.0, -3.0, 0.0));
                    LOGGER.info("[porteur] cochon posé à l'arrière du plateau, porté {}", CarrySupports.of(cochon) != null);
                }
            }
            int conduite = tick - CHARGEMENT - POSE;
            if (conduite < 0) {
                return;
            }
            if (!POSTE.isEmpty()) {
                if (conduite < CONDUITE && RAME) {
                    menerLaRame(conduite);
                } else if (conduite < CONDUITE) {
                    menerLePoste(conduite);
                }
                return;
            }
            var commande = ForgeAxionApi.view(vehicule).vehicle().orElseThrow();
            if (ECHELLE > 0 && conduite == ECHELLE_A) {
                ForgeAxionApi.view(vehicule).setScale(ECHELLE);
                LOGGER.info("[porteur] échelle : setScale({}) au tick {}, le porté est assis : {}", ECHELLE, tick,
                        joueur.getVehicle() == vehicule);
            }
            if (VALEURS && conduite % 20 == 0) {
                var reservoir = ForgeAxionApi.view(vehicule).energy().stores().get(0);
                LOGGER.info(String.format(Locale.ROOT, "[porteur] valeurs serveur : carburant %.3f, mouillé %.3f, usure %.3f",
                        reservoir.ratio(), ForgeAxionApi.view(vehicule).source("vehicle.wet"), vehicule.wheelWear(0))
                        + moteur(ForgeAxionApi.view(vehicule)));
            }
            if (BOUCLE) {
                if (conduite <= LEVEE + TOURS * TOUR + 20) {
                    boucler(conduite);
                }
                return;
            }
            // Assis au volant, le porté tient la voiture : un mod ne la conduit pas (ADR-167 D9), elle reste là.
            if (SIEGE != null && "conducteur".equals(PLACE)) {
                return;
            }
            if (POUSSEE) {
                if (conduite <= POUSSE + 40) {
                    pousser(conduite);
                }
                return;
            }
            if (ASCENSEUR) {
                if (conduite < CONDUITE) {
                    menerLAscenseur(conduite);
                }
                return;
            }
            if (conduite < CONDUITE) {
                commande.drive(CONDUIRE);
                CarrySupports.Support support = CarrySupports.of(joueur);
                if (support != null && support.assembly() == plateau) {
                    portes++;
                }
                if (cochon != null) {
                    CarrySupports.Support dessous = CarrySupports.of(cochon);
                    if (dessous != null && dessous.assembly() == plateau) {
                        cochonPorte++;
                    }
                }
                if (avant != null) {
                    parcours += plateau.position().subtract(avant).horizontalDistance();
                }
                avant = plateau.position();
                if (conduite % 40 == 0) {
                    LOGGER.info(String.format(Locale.ROOT, "[porteur] conduite %d : %s, écart horizontal %.2f bloc, joueur à"
                            + " %.2f au-dessus, véhicule à %.2f blocs parcourus", conduite, support == null ? "sans support"
                                    : "corps " + support.body() + ", retard " + support.lag(),
                            Math.hypot(joueur.getX() - plateau.getX(), joueur.getZ() - plateau.getZ()),
                            joueur.getY() - plateau.getY(), parcours));
                }
            } else {
                commande.drive(new DriverInput(0, 1, 0, 0, 1, 0));
            }
        }
    }

    /** Le client : se connecter, se laisser porter, mesurer, se filmer, s'arrêter. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static final class Client {

        private static final int TENTATIVES_MAX = 3;
        /** Ticks en jeu laissés pour que le véhicule porte le joueur et parte ; au-delà, l'essai échoue. */
        private static final int ATTENTE_MAX = JugeDeLaBoucle.ACTIF ? 2400 : 900;
        /** Sous la boucle, les ticks où il reste dans le véhicule : l'attente, la levée, les tours, et de quoi juger la fin. */
        private static final int ASSIS_BOUCLE = Serveur.POSE + LEVEE + TOURS * TOUR + 100;

        private static RelaisLatence relais;
        private static Tournage tournage;
        private static int tentatives;
        private static boolean connecte;
        private static boolean fini;
        private static int enJeu;
        /** Sous la boucle, les ticks depuis qu'il est dans le véhicule. */
        private static int assisDepuis;
        private static int mesures;
        private static int portes;
        private static double derive;
        private static double parcours;
        private static double[] place;
        private static int corps = -1;
        private static AxionEntity porteur;
        private static Vec3 avant;
        private static final List<String> lignes = new ArrayList<>();
        private static final SuiviDuCochon cochonVu = new SuiviDuCochon();
        /** Ce que le portage a pris à chaque tick mesuré, en nanosecondes : le total, puis la collision et l'image. */
        private static final List<long[]> couts = new ArrayList<>();
        private static long[] coutAvant;

        /** Sur la bande, le plus grand retour en arrière d'un tick : elle emporte vers −z. */
        private static double recul;

        /** Ce que le client voit de la porte de la rame avant le premier clic, puis après chacun, en blocs. */
        private static double porteFermee = Double.NaN;
        private static final double[] ouvertures = new double[CLICS.length];
        private static int clicsJustes;

        private Client() {}

        /** {@return de combien le vantail de la rame a coulissé, sur les poses du client} */
        private static double coulisse(double[] poses) {
            double[] vantail = dev.axion.entity.BodyFrame.toWorld(poses, 1, new double[3]);
            return dev.axion.entity.BodyFrame.toLocal(poses, 0, vantail[0], vantail[1], vantail[2])[2];
        }

        /**
         * Le voyageur vise un bouton de la porte, clique par la touche du jeu, et relève ce qu'il voit du vantail
         * {@value EssaiPorteur#COURSE} ticks après.
         */
        private static void cliquerSurLaPorte(Minecraft minecraft) {
            double[] poses = porteur.collisionPoses();
            if (poses == null) {
                return;
            }
            if (Double.isNaN(porteFermee)) {
                porteFermee = coulisse(poses);
            }
            for (int clic = 0; clic < CLICS.length; clic++) {
                int depuis = mesures - CLICS[clic];
                if (depuis >= -4 && depuis <= 1) {
                    double[] bouton = BOUTONS[clic % 2];
                    double[] la = dev.axion.entity.BodyFrame.toWorld(poses, 0, bouton);
                    Vec3 vers = new Vec3(la[0], la[1], la[2]).subtract(oeil(minecraft.player, poses));
                    minecraft.player.setYRot((float) Math.toDegrees(Math.atan2(-vers.x, vers.z)));
                    minecraft.player.setXRot((float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z))));
                }
                if (depuis == 0) {
                    LOGGER.info("[porteur] client : clic {} sur {}", clic + 1, minecraft.hitResult == null ? "rien"
                            : minecraft.hitResult.getType());
                    net.minecraft.client.KeyMapping.click(minecraft.options.keyUse.getKey());
                }
                if (depuis == COURSE) {
                    ouvertures[clic] = coulisse(poses) - porteFermee;
                    boolean juste = clic % 2 == 0 ? ouvertures[clic] > 1.1 : Math.abs(ouvertures[clic]) < 0.05;
                    clicsJustes += juste ? 1 : 0;
                }
            }
        }

        /**
         * {@return l'œil dont l'image part} Debout, le joueur est à sa place dans la voiture à chaque image ; sa position, elle,
         * est encore celle du tick d'avant quand l'essai la lit, 0,3 bloc derrière à 6 m/s.
         */
        private static Vec3 oeil(net.minecraft.world.entity.player.Player joueur, double[] poses) {
            CarrySupports.Support support = joueur.getVehicle() != null ? null : CarrySupports.of(joueur);
            if (support == null || support.local() == null) {
                return joueur.getEyePosition();
            }
            double[] pieds = dev.axion.entity.BodyFrame.toWorld(poses, support.body(), support.local());
            return new Vec3(pieds[0], pieds[1] + joueur.getEyeHeight(), pieds[2]);
        }

        /** Ce dont le trajet se mesure : le véhicule ; le joueur, quand ce qui le porte est un poste fixe. */
        private static Vec3 lieu(Minecraft minecraft, AxionEntity assembly) {
            return POSTE_CLIENT.isEmpty() || RAME_CLIENT ? assembly.position() : minecraft.player.position();
        }

        private static boolean enToutSens() {
            return ASCENSEUR_CLIENT || !POSTE_CLIENT.isEmpty();
        }

        /** @param event le tick du client */
        @SubscribeEvent
        public static void porter(TickEvent.ClientTickEvent event) {
            if (DELAI_MS < 0 || fini || event.phase != TickEvent.Phase.END) {
                return;
            }
            Minecraft minecraft = Minecraft.getInstance();
            if (!connecte) {
                if (FILM && tentatives == 0) {
                    Tournage.reglerLesOptions(minecraft);
                }
                connecter(minecraft);
                return;
            }
            if (minecraft.player == null || minecraft.level == null) {
                return;
            }
            if (JugeDeLaBoucle.ACTIF && minecraft.player.getVehicle() instanceof AxionEntity) {
                assisDepuis++;
                if (assisDepuis == 5 && "solidaire".equals(JugeDeLaBoucle.VUE)) {
                    // De l'horizon tenu (0) à la poursuite solidaire (2), d'où il se voit lui-même : deux fois F5.
                    net.minecraft.client.KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
                    net.minecraft.client.KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
                }
                if (assisDepuis == 25) {
                    // La souris : 0,15° par pas.
                    minecraft.player.turn(JugeDeLaBoucle.REGARD / 0.15, 0.0);
                }
                if (assisDepuis == ASSIS_BOUCLE) {
                    fini = true;
                    lignes.add("boucles finies : le verdict est dans rapport-boucle.txt");
                    ecrire(minecraft);
                    arreter(minecraft);
                    return;
                }
            }
            CarrySupports.Support support = CarrySupports.of(minecraft.player);
            if (ASSIS_CLIENT && porteur == null) {
                // Assis, rien ne le porte : la mesure part avec la voiture où il est.
                if (minecraft.player.getVehicle() instanceof AxionEntity voiture) {
                    if (avant != null && voiture.position().distanceTo(avant) > 0.02) {
                        porteur = voiture;
                    }
                    avant = voiture.position();
                }
                if (++enJeu > ATTENTE_MAX) {
                    echec(minecraft, "jamais assis dans une voiture qui part, en " + ATTENTE_MAX / 20 + " s");
                }
                return;
            }
            if (porteur == null) {
                if (support != null) {
                    Vec3 la = lieu(minecraft, support.assembly());
                    // Le départ : le véhicule qui porte le joueur s'est déplacé de plus de 5 cm en un tick.
                    // En ascenseur, il part vers le haut : tout déplacement compte.
                    if (avant != null && support.local() != null && (enToutSens() ? la.distanceTo(avant) > 0.02
                            : la.subtract(avant).horizontalDistance() > 0.05)) {
                        porteur = support.assembly();
                        corps = support.body();
                        place = support.local();
                        LOGGER.info("[porteur] client : le véhicule part, la mesure commence");
                    }
                    avant = la;
                } else {
                    avant = null;
                }
                if (++enJeu > ATTENTE_MAX) {
                    echec(minecraft, "jamais porté par un véhicule qui part, en " + ATTENTE_MAX / 20 + " s");
                }
                return;
            }
            if (FILM && tournage == null) {
                minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                minecraft.player.setXRot(28f);
                tournage = new Tournage(minecraft.gameDirectory.toPath().resolve("axion-film").resolve("images"),
                        "AXION ENGINE, ADR-178");
            }
            mesures++;
            if (RAME_CLIENT) {
                cliquerSurLaPorte(minecraft);
            }
            if (COUT) {
                dev.axion.diag.CarryMetrics m = dev.axion.diag.CarryMetrics.GLOBAL;
                long[] maintenant = {m.totalNanos(), m.collideNanos(), m.frameNanos()};
                if (coutAvant != null) {
                    couts.add(new long[] {maintenant[0] - coutAvant[0], maintenant[1] - coutAvant[1],
                            maintenant[2] - coutAvant[2]});
                }
                coutAvant = maintenant;
            }
            if (MOB_CLIENT) {
                cochonVu.tick(minecraft);
            }
            if (RETARD && support != null && support.assembly() == porteur && support.local() != null) {
                double[] sienne = support.local();
                LOGGER.info("[retard] envoye {} {} {} {} {} {}", minecraft.player.getX(), minecraft.player.getY(),
                        minecraft.player.getZ(), sienne[0], sienne[1], sienne[2]);
            }
            Vec3 la = lieu(minecraft, porteur);
            recul = Math.max(recul, la.z - avant.z);
            parcours += enToutSens() ? la.distanceTo(avant) : la.subtract(avant).horizontalDistance();
            avant = la;
            if (ASSIS_CLIENT && minecraft.player.getVehicle() == porteur) {
                portes++;
            }
            if (support != null && support.assembly() == porteur && support.local() != null) {
                portes++;
                double[] local = support.local();
                if (support.body() == corps && !BANDE_CLIENT) {
                    derive = Math.max(derive, Math.sqrt(Math.pow(local[0] - place[0], 2) + Math.pow(local[1] - place[1], 2)
                            + Math.pow(local[2] - place[2], 2)));
                }
            }
            if (mesures % 40 == 0) {
                String ligne = String.format(Locale.ROOT, "tick %d : porté %d, dérive max %.3f bloc, parcours %.1f blocs",
                        mesures, portes, derive, parcours);
                lignes.add(ligne);
                LOGGER.info("[porteur] client : {}", ligne);
            }
            if (mesures == (BANDE_CLIENT ? MESURE_BANDE : RAME_CLIENT ? MESURE_RAME : MESURE)) {
                terminer(minecraft);
            }
        }

        /** Les ticks où la boîte du porté et celle du cochon se coupaient : vanilla les pousse alors. */
        private static int chevauchements;

        /**
         * @param event le tick du cochon, après qu'AXION l'a reposé et avant que vanilla ne pousse : quand sa boîte coupe
         *     celle du porté, la place de chacun et ce qui sépare le porté de sa place sur la pose de ce tick
         */
        @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
        public static void voirLaPoussee(net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent event) {
            Minecraft minecraft = Minecraft.getInstance();
            if (!MOB_CLIENT || DELAI_MS < 0 || fini || mesures == 0 || minecraft.player == null
                    || !(event.getEntity() instanceof net.minecraft.world.entity.animal.Pig cochon)
                    || !cochon.level().isClientSide()
                    || !cochon.getBoundingBox().intersects(minecraft.player.getBoundingBox())) {
                return;
            }
            if (chevauchements++ >= 12) {
                return;
            }
            var support = CarrySupports.of(minecraft.player);
            double retard = Double.NaN;
            if (support != null && support.local() != null) {
                double[] poses = support.assembly().collisionPoses();
                if (poses != null) {
                    double[] place = dev.axion.entity.BodyFrame.toWorld(poses, support.body(), support.local());
                    retard = Math.sqrt(minecraft.player.distanceToSqr(place[0], place[1], place[2]));
                }
            }
            LOGGER.info(String.format(Locale.ROOT, "[porteur] chevauchement %d, mesure %d : cochon à dx %.2f, dz %.2f du"
                    + " porté ; porté à %.2f bloc de sa place sur la pose du tick", chevauchements, mesures,
                    cochon.getX() - minecraft.player.getX(), cochon.getZ() - minecraft.player.getZ(), retard));
        }

        /** @param event la fin d'une image : la place dessinée du cochon porté, pendant la mesure */
        @SubscribeEvent
        public static void voirLeCochon(TickEvent.RenderTickEvent event) {
            if (MOB_CLIENT && DELAI_MS >= 0 && !fini && mesures > 0 && event.phase == TickEvent.Phase.END) {
                cochonVu.image(Minecraft.getInstance(), event.renderTickTime);
            }
        }

        /** @param event la fin d'une image */
        @SubscribeEvent
        public static void filmerLePortage(TickEvent.RenderTickEvent event) {
            if (!FILM || tournage == null || fini || event.phase != TickEvent.Phase.END || !tournage.imageAttendue()) {
                return;
            }
            String legende = String.format(Locale.ROOT,
                    "Un joueur debout sur un véhicule : serveur dédié, %d ms de latence par sens", DELAI_MS);
            String valeurs = String.format(Locale.ROOT, "porté %d ticks sur %d   dérive max %.3f bloc   parcours %.1f blocs",
                    portes, mesures, derive, parcours);
            double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
            tournage.capturer(Minecraft.getInstance().getMainRenderTarget(), legende, valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }

        /** @param event l'écran qui s'ouvre : une déconnexion fait échouer l'essai, sauf l'expiration de la connexion */
        @SubscribeEvent
        public static void deconnexionDuPortage(ScreenEvent.Opening event) {
            if (DELAI_MS < 0 || fini || !(event.getNewScreen() instanceof DisconnectedScreen ecran)) {
                return;
            }
            net.minecraft.network.chat.Component raison = EssaiAddonsExiges.Client.raison(ecran);
            boolean expiree = raison.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents cle
                    && "disconnect.timeout".equals(cle.getKey());
            if (mesures == 0 && tentatives < TENTATIVES_MAX && expiree) {
                LOGGER.warn("[porteur] tentative de connexion {} expirée, nouvelle tentative", tentatives);
                fermerRelais();
                connecte = false;
                event.setNewScreen(new TitleScreen());
                return;
            }
            echec(Minecraft.getInstance(), "écran de déconnexion : " + ecran.getTitle().getString() + " — "
                    + raison.getString().replace('\n', '|'));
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
                    LOGGER.error("[porteur] relais de latence impossible : {}", faute.toString());
                }
            }
            LOGGER.info("[porteur] connexion à {} ({} ms par sens)", adresse, DELAI_MS);
            ConnectScreen.startConnecting(titre, minecraft, ServerAddress.parseString(adresse),
                    new ServerData("essai-porteur", adresse, false), false);
        }

        private static void terminer(Minecraft minecraft) {
            fini = true;
            double part = (double) portes / mesures;
            boolean vert = part >= PORTE_MIN && derive <= DERIVE_MAX && parcours >= PARCOURS_MIN
                    && (!BANDE_CLIENT || recul <= RECUL_MAX) && (!RAME_CLIENT || clicsJustes == CLICS.length);
            if (RAME_CLIENT) {
                lignes.add(String.format(Locale.ROOT, "PORTES : %s — %d clic(s) suivis d'effet sur %d ; vantail vu à %.3f, %.3f,"
                        + " %.3f puis %.3f bloc, %d ticks après chaque clic (ouvrir, fermer en roulant ; ouvrir, fermer à l'arrêt)",
                        clicsJustes == CLICS.length ? "VERT" : "ROUGE", clicsJustes, CLICS.length, ouvertures[0], ouvertures[1],
                        ouvertures[2], ouvertures[3], COURSE));
            }
            if (MOB_CLIENT) {
                lignes.add(cochonVu.verdict());
            }
            if (COUT) {
                lignes.add(cout());
            }
            if (BANDE_CLIENT) {
                lignes.add(String.format(Locale.ROOT, "BANDE : plus grand recul d'un tick %.4f bloc (au plus %.2f)", recul,
                        RECUL_MAX));
            }
            lignes.add(String.format(Locale.ROOT, "%s : porté %d ticks sur %d (au moins %.0f %%), dérive max %.3f bloc (au plus"
                    + " %.2f), parcours %.1f blocs (au moins %.0f), %d ms par sens, %d tentative(s)", vert ? "VERT" : "ROUGE",
                    portes, mesures, PORTE_MIN * 100, derive, DERIVE_MAX, parcours, PARCOURS_MIN, DELAI_MS, tentatives));
            ecrire(minecraft);
            fermerLeFilm(minecraft, null);
            arreter(minecraft);
        }

        /** {@return le temps du portage par tick du client : moyenne, médiane, p95 et pire, en microsecondes} */
        private static String cout() {
            if (couts.isEmpty()) {
                return "COUT : aucun tick relevé";
            }
            long[] total = couts.stream().mapToLong(c -> c[0]).sorted().toArray();
            double moyenne = couts.stream().mapToLong(c -> c[0]).average().orElse(0);
            double collision = couts.stream().mapToLong(c -> c[1]).average().orElse(0);
            double image = couts.stream().mapToLong(c -> c[2]).average().orElse(0);
            return String.format(Locale.ROOT, "COUT : %d ticks, portage au client par tick : moyenne %.1f µs, médiane"
                    + " %.1f µs, p95 %.1f µs, pire %.1f µs ; dont, en moyenne, collision %.1f µs et images %.1f µs",
                    total.length, moyenne / 1e3, total[total.length / 2] / 1e3, total[total.length * 95 / 100] / 1e3,
                    total[total.length - 1] / 1e3, collision / 1e3, image / 1e3);
        }

        private static void echec(Minecraft minecraft, String raison) {
            fini = true;
            lignes.add("ÉCHEC : " + raison);
            ecrire(minecraft);
            fermerLeFilm(minecraft, raison);
            arreter(minecraft);
        }

        private static void ecrire(Minecraft minecraft) {
            LOGGER.info("[porteur] {}", lignes.get(lignes.size() - 1));
            try {
                Files.write(minecraft.gameDirectory.toPath().resolve("rapport-porteur.txt"), lignes, StandardCharsets.UTF_8);
            } catch (IOException faute) {
                LOGGER.error("[porteur] rapport non écrit : {}", faute.toString());
            }
        }

        private static void fermerLeFilm(Minecraft minecraft, String motif) {
            if (tournage == null) {
                return;
            }
            String faute = tournage.fermer();
            faute = faute != null ? faute : motif;
            String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s}%n",
                    tournage.images(), tournage.uniques(), faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"");
            tournage = null;
            Path chemin = minecraft.gameDirectory.toPath().resolve("axion-film").resolve("termine.json");
            try {
                Files.writeString(chemin, bilan, StandardCharsets.UTF_8);
            } catch (IOException faute2) {
                LOGGER.error("[porteur] bilan du film non écrit : {}", faute2.toString());
            }
        }

        private static void arreter(Minecraft minecraft) {
            if (minecraft.level != null) {
                minecraft.level.disconnect();
            }
            fermerRelais();
            minecraft.stop();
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
    }
}
