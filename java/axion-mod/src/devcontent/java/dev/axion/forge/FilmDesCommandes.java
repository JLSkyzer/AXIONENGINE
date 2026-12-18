package dev.axion.forge;

import com.mojang.authlib.GameProfile;
import dev.axion.AxionMod;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.seat.VehicleInput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film de fin du chantier 9 d'ADR-216, les joints commandés et la surface mobile (T-975, R-1790, R-636 à R-639). Six
 * plans, tournés en 1920 × 1080 à 60 images par seconde et à la qualité de jeu maximale ({@link Tournage}) :
 *
 * <ol>
 *   <li>{@code axion:example/excavator} : un conducteur simulé tient les commandes 1 à 6 du siège, les axes mènent trois
 *       variables, et les servos de la flèche, du balancier et du godet les suivent ;
 *   <li>{@code axion:example/ferris_wheel} : l'opérateur tient la manette, la roue démarre au premier cran, passe au
 *       second, puis revient à zéro et s'arrête ; le joueur du film est assis dans la nacelle du bas ;
 *   <li>{@code axion:example/conveyor}, un item : la bande l'emporte vers −z, le bouton « stop » l'arrête en route,
 *       « recule » le ramène, « avance » le repart vers le mur ;
 *   <li>le même, un cochon : porté par la bande, il bute contre le mur sans le traverser ;
 *   <li>le même, le joueur du film debout sur la bande, vu d'une caméra fixe : il pose la position que son client dit au
 *       serveur (comme {@link FilmDuSansRoue}) ;
 *   <li>le même, le joueur debout sur la bande, vu de lui-même à la troisième personne : la caméra est le joueur, son
 *       client joue ses propres images.
 * </ol>
 *
 * <p>Les trois engins sont posés d'avance, à 40 blocs l'un de l'autre, et la caméra passe de l'un à l'autre ; le joueur est
 * téléporté près de celui qu'on filme. Les deux derniers plans ne jugent rien : ils disent. Ils journalisent à chaque tick,
 * des deux côtés, la position du joueur, sa vitesse, son support et ce que la surface a fait de lui, dans
 * {@code joueur.csv} ; le jugement de {@code termine.json} ne porte que sur les quatre premiers plans. Inerte sans
 * {@code -Daxion.film=commandes} ; le lancement Gradle {@code runFilmCommandes} la pose. Rien ici ne part dans le mod
 * livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesCommandes {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "commandes".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-commandes";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    /** Les trois stations, au monde : la pelleteuse, la roue, le convoyeur. */
    private static final Vec3 STATION_PELLE = new Vec3(-40.0, SOL + 0.05, 0.0);
    private static final Vec3 STATION_ROUE = new Vec3(0.0, SOL + 0.05, 0.0);
    private static final Vec3 STATION_BANDE = new Vec3(40.0, SOL, 0.0);

    /** Le haut de la bande, et le mur que ce qu'elle porte vient butter : son pied est à z = −2. */
    private static final double DESSUS_BANDE = SOL + 0.5;
    private static final double MUR_Z = -2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PRET, TOURNAGE, FIN }

    /** Les plans, dans l'ordre du film. */
    private enum Plan {
        PELLE, ROUE, BANDE_ITEM, BANDE_COCHON, JOUEUR_FIXE, JOUEUR_VUE
    }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean posesFaites;
    private static volatile boolean demandes;
    private static volatile boolean tournageOuvert;
    private static volatile boolean filmFini;
    private static volatile RuntimeException fauteServeur;

    private static volatile int idPelle;
    private static volatile int idRoue;
    private static volatile int idBande;

    private static Tournage tournage;
    private static Entity camera;
    private static long debutFin;

    /** Ce que le serveur dit au client, à chaque tick : le plan, le local, le bandeau. */
    private static volatile Plan plan = Plan.PELLE;
    private static volatile int local;
    private static volatile String etape = "Trois exemples d'ADR-216 : joints commandés et surface mobile";
    private static volatile String valeurs = "";

    // ---- le serveur seul -------------------------------------------------------------------------------------------

    private static volatile boolean serveurPret;
    private static boolean entre;
    private static int tickPret;
    private static ServerPlayer pilotePelle;
    private static ServerPlayer piloteRoue;
    private static ServerPlayer doigt;
    private static Pig cochon;
    private static ItemEntity item;
    private static VehicleInput tenue = VehicleInput.NONE;
    private static String fauteEntree;

    /** Les mesures du film, lues au bilan. */
    private static double fleche = Double.NaN;
    private static double balancier = Double.NaN;
    private static double godet = Double.NaN;
    private static double flecheMax;
    private static double balancierMax;
    private static double godetMax;
    private static double flecheMin = Double.NaN;
    private static double vitesseRoueMax;
    private static double vitesseRoueFin = Double.NaN;
    private static double passagerDeplace;
    private static Vec3 passagerDepart;
    private static double itemZStop = Double.NaN;
    private static double itemZApresStop = Double.NaN;
    private static double itemZRecule = Double.NaN;
    private static double itemZFinal = Double.NaN;
    private static double cochonZ = Double.NaN;
    private static double cochonMinZ = Double.NaN;
    private static double cochonDepartZ = Double.NaN;
    private static boolean cochonVivant = true;
    private static double joueurZMur = Double.NaN;
    private static double joueurFixeVitesse = Double.NaN;
    private static double joueurVueVitesse = Double.NaN;
    private static boolean joueurFixePorte;
    private static boolean joueurVuePorte;
    private static final double[] HISTORIQUE = new double[10];
    private static int rangHistorique;

    private static final StringBuilder CSV = new StringBuilder("cote;plan;tick;x;y;z;vx;vy;vz;sol;support;drive;"
            + "portage_vz;retard;lacet\n");

    private FilmDesCommandes() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    // ---- le client : les frames --------------------------------------------------------------------------------------

    /**
     * @param event frame du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de l'image
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLesCommandes(TickEvent.RenderTickEvent event) {
        if (!ACTIF) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.START) {
            if (phase == Phase.TOURNAGE) {
                if (minecraft.mouseHandler.isMouseGrabbed()) {
                    minecraft.mouseHandler.releaseMouse();
                }
                cadrer(minecraft);
            }
            return;
        }
        if (dansUneEtape) {
            return;
        }
        dansUneEtape = true;
        try {
            RuntimeException auServeur = fauteServeur;
            if (auServeur != null) {
                fauteServeur = null;
                throw new IllegalStateException("au serveur : " + auServeur.getMessage(), auServeur);
            }
            jouer(minecraft);
        } catch (RuntimeException faute) {
            LOGGER.error("le film a échoué en phase {}", phase, faute);
            terminer(minecraft, phase + " : " + faute);
        } finally {
            dansUneEtape = false;
        }
    }

    /**
     * Le film ne se joue jamais en pause ; le joueur journalise ce que son client voit, et dit sa position au serveur
     * quand la caméra n'est pas lui.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void veillerAuxCommandes(TickEvent.ClientTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
            minecraft.setScreen(null);
        }
        minecraft.getToasts().clear();
        minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
        net.minecraft.client.player.LocalPlayer marcheur = minecraft.player;
        if (marcheur == null || phase != Phase.TOURNAGE) {
            return;
        }
        Plan courant = plan;
        if (courant == Plan.JOUEUR_FIXE) {
            // Vanilla tait la position tant que la caméra est une autre entité (voir FilmDuSansRoue) : le client la dit.
            marcheur.connection.send(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.PosRot(
                    marcheur.getX(), marcheur.getY(), marcheur.getZ(), marcheur.getYRot(), marcheur.getXRot(),
                    marcheur.onGround()));
        }
        if (courant == Plan.JOUEUR_FIXE || courant == Plan.JOUEUR_VUE) {
            ligne('C', marcheur);
        }
    }

    // ---- le serveur : le scénario -------------------------------------------------------------------------------------

    /**
     * Le scénario se joue au serveur, au tick : l'entrée des sièges, les clics, les mobs et les mesures.
     *
     * @param event tick du serveur
     */
    @SubscribeEvent
    public static void menerLesCommandes(TickEvent.ServerTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || !posesFaites || filmFini) {
            return;
        }
        try {
            avancer(event.getServer());
        } catch (RuntimeException faute) {
            fauteServeur = faute;
        }
    }

    private static AxionEntity engin(ServerLevel level, int id) {
        return level.getEntity(id) instanceof AxionEntity e ? e : null;
    }

    private static Assembly vue(AxionEntity e) {
        return AxionApi.get().assemblies().byEntity(e).orElseThrow();
    }

    private static ServerPlayer joueur(MinecraftServer serveur) {
        return serveur.getPlayerList().getPlayers().get(0);
    }

    private static VehicleInput commandes(int... numeros) {
        int drapeaux = 0;
        for (int numero : numeros) {
            drapeaux |= 1 << (numero - 1);
        }
        return new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, drapeaux);
    }

    private static void avancer(MinecraftServer serveur) {
        ServerLevel level = serveur.overworld();
        AxionEntity pelle = engin(level, idPelle);
        AxionEntity roue = engin(level, idRoue);
        AxionEntity bande = engin(level, idBande);
        if (pelle == null || roue == null || bande == null) {
            return;
        }
        if (!serveurPret) {
            // Tout est simulé, et les conducteurs s'assoient avant la première image.
            if (pelle.hasPhysicalBounds() && pelle.seatingKnown() && roue.hasPhysicalBounds() && roue.seatingKnown()
                    && bande.hasPhysicalBounds() && bande.collisionPoses() != null) {
                pilotePelle = faux(serveur, "pelle");
                piloteRoue = faux(serveur, "roue");
                doigt = faux(serveur, "doigt");
                if (!pelle.sit(pilotePelle, 0) || !roue.sit(piloteRoue, 0)) {
                    throw new IllegalStateException("les conducteurs ne s'assoient pas");
                }
                serveurPret = true;
            }
            return;
        }
        if (!tournageOuvert || tickPret++ < 40) {
            return;
        }
        if (!entre) {
            entrer(serveur, level, pelle, roue, bande);
            entre = true;
            local = 0;
        }
        envoyerLaTenue(pelle, roue);
        int t = local;
        boolean fini = switch (plan) {
            case PELLE -> menerLaPelle(pelle, t);
            case ROUE -> menerLaRoue(level, roue, t);
            case BANDE_ITEM -> menerLItem(level, bande, t);
            case BANDE_COCHON -> menerLeCochon(level, bande, t);
            case JOUEUR_FIXE -> menerLeJoueur(serveur, bande, t, true);
            case JOUEUR_VUE -> menerLeJoueur(serveur, bande, t, false);
        };
        if (plan == Plan.JOUEUR_FIXE || plan == Plan.JOUEUR_VUE) {
            ligne('S', joueur(serveur));
        }
        local = t + 1;
        if (fini) {
            sortir(serveur, level, roue);
            if (plan.ordinal() + 1 >= Plan.values().length) {
                filmFini = true;
            } else {
                plan = Plan.values()[plan.ordinal() + 1];
                entre = false;
                tenue = VehicleInput.NONE;
            }
        }
    }

    private static ServerPlayer faux(MinecraftServer serveur, String nom) {
        UUID uuid = UUID.nameUUIDFromBytes(("axion-film-commandes:" + nom).getBytes(StandardCharsets.UTF_8));
        ServerPlayer pilote = FakePlayerFactory.get(serveur.overworld(), new GameProfile(uuid, nom));
        pilote.stopRiding();
        pilote.getPersistentData().remove(AxionEntity.REMEMBERED_SEAT);
        return pilote;
    }

    /** L'entrée du siège, rejouée à chaque tick : un client qui tient une touche en envoie une par tick. */
    private static void envoyerLaTenue(AxionEntity pelle, AxionEntity roue) {
        String faute = null;
        if (plan == Plan.PELLE) {
            faute = pelle.receiveInput(pilotePelle, 0, tenue);
        } else if (plan == Plan.ROUE) {
            faute = roue.receiveInput(piloteRoue, 0, tenue);
        }
        if (faute != null && fauteEntree == null) {
            fauteEntree = plan + " : " + faute;
        }
    }

    /** Ce que chaque plan pose, une fois, à son entrée : où est le joueur, ce qui est sur la bande. */
    private static void entrer(MinecraftServer serveur, ServerLevel level, AxionEntity pelle, AxionEntity roue,
            AxionEntity bande) {
        LOGGER.info("[film] plan {}", plan);
        ServerPlayer joueur = joueur(serveur);
        joueur.stopRiding();
        switch (plan) {
            case PELLE -> {
                joueur.setGameMode(GameType.CREATIVE);
                joueur.teleportTo(level, STATION_PELLE.x + 12.0, SOL, STATION_PELLE.z + 6.0, 90f, 0f);
                etape = "L'excavatrice d'exemple : les axes du siège mènent trois variables, les servos les suivent";
            }
            case ROUE -> {
                joueur.setGameMode(GameType.CREATIVE);
                joueur.teleportTo(level, STATION_ROUE.x + 3.5, SOL + 0.1, STATION_ROUE.z + 6.0, 180f, 0f);
                if (!roue.sit(joueur, 4) || joueur.getVehicle() != roue) {
                    throw new IllegalStateException("le joueur ne s'assoit pas dans la nacelle du bas");
                }
                passagerDepart = joueur.position();
                etape = "La grande roue d'exemple : l'opérateur tient la manette, le joueur est dans la nacelle du bas";
            }
            case BANDE_ITEM -> {
                joueur.setGameMode(GameType.CREATIVE);
                joueur.teleportTo(level, STATION_BANDE.x + 12.0, SOL, STATION_BANDE.z + 0.5, 90f, 0f);
                item = new ItemEntity(level, STATION_BANDE.x, DESSUS_BANDE + 0.7, STATION_BANDE.z + 3.4,
                        new ItemStack(Items.GOLD_BLOCK));
                item.setDeltaMovement(Vec3.ZERO);
                item.setNeverPickUp();
                item.setUnlimitedLifetime();
                level.addFreshEntity(item);
                etape = "Le convoyeur d'exemple : la bande emporte l'item vers −z";
            }
            case BANDE_COCHON -> {
                cochon = EntityType.PIG.create(level);
                cochon.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.0);
                cochon.setSilent(true);
                cochon.setPersistenceRequired();
                level.addFreshEntity(cochon);
                cochon.moveTo(STATION_BANDE.x, DESSUS_BANDE + 1.0, STATION_BANDE.z + 3.2, 180f, 0f);
                cochon.move(MoverType.SELF, new Vec3(0.0, -1.5, 0.0));
                cochon.setOldPosAndRot();
                cochonDepartZ = cochon.getZ();
                etape = "Un cochon sur la bande : elle l'emporte, le mur l'arrête";
            }
            case JOUEUR_FIXE, JOUEUR_VUE -> {
                // Le premier plan pose le joueur debout au bout de la bande, face au mur (yaw 180 regarde vers −z) ; le
                // second le garde où il est : un joueur qu'on téléporte hors d'une surface y revenait (essais du 2026-12-18,
                // joueur-essai2.csv et joueur-essai3.csv).
                if (plan == Plan.JOUEUR_FIXE) {
                    joueur.setGameMode(GameType.SURVIVAL);
                    joueur.teleportTo(level, STATION_BANDE.x, DESSUS_BANDE + 0.02, STATION_BANDE.z + 3.3, 180f, 15f);
                    joueur.setDeltaMovement(Vec3.ZERO);
                }
                etape = plan == Plan.JOUEUR_FIXE
                        ? "Le joueur debout sur la bande en marche : caméra fixe, son client dit sa position"
                        : "Même joueur, caméra à sa troisième personne : son client joue ses images";
            }
            default -> throw new IllegalStateException();
        }
        java.util.Arrays.fill(HISTORIQUE, Double.NaN);
        rangHistorique = 0;
    }

    private static void sortir(MinecraftServer serveur, ServerLevel level, AxionEntity roue) {
        if (plan == Plan.ROUE) {
            joueur(serveur).stopRiding();
            vitesseRoueFin = vue(roue).joints().view("roue").orElseThrow().velocity();
        } else if (plan == Plan.BANDE_ITEM && item != null) {
            itemZFinal = item.getZ();
            item.discard();
            item = null;
        } else if (plan == Plan.BANDE_COCHON && cochon != null) {
            cochonVivant = cochon.isAlive();
            cochon.discard();
            cochon = null;
        }
    }

    // ---- les plans ---------------------------------------------------------------------------------------------------

    /** Les commandes tenues à chaque tick de la pelleteuse : numéros 1 à 6 (flèche, balancier, godet, montée puis descente). */
    private static boolean menerLaPelle(AxionEntity pelle, int t) {
        Assembly api = vue(pelle);
        if (t < 50) {
            tenue = commandes(1);
            etape = "Commande 1 tenue : l'axe de la flèche monte sa variable, le servo la suit (12 °/s)";
        } else if (t < 120) {
            tenue = commandes(3);
            etape = "Commande 3 : l'axe du balancier, le deuxième joint, lève";
        } else if (t < 170) {
            tenue = commandes(5);
            etape = "Commande 5 : l'axe du godet ferme le troisième joint";
        } else if (t < 250) {
            tenue = commandes(2, 4, 6);
            etape = "Trois commandes à la fois : les trois joints reviennent ensemble, le geste de creuser";
        } else {
            tenue = VehicleInput.NONE;
            etape = "Commandes relâchées : chaque servo tient sa dernière consigne";
        }
        fleche = api.joints().view("fleche").orElseThrow().position();
        balancier = api.joints().view("balancier").orElseThrow().position();
        godet = api.joints().view("godet").orElseThrow().position();
        flecheMax = Math.max(flecheMax, fleche);
        balancierMax = Math.max(balancierMax, balancier);
        godetMax = Math.max(godetMax, godet);
        if (t > 120 && t < 250) {
            flecheMin = Double.isNaN(flecheMin) ? fleche : Math.min(flecheMin, fleche);
        }
        valeurs = String.format(Locale.ROOT, "flèche %+.0f °   ·   balancier %+.0f °   ·   godet %+.0f °   ·   commandes tenues : %s",
                Math.toDegrees(fleche), Math.toDegrees(balancier), Math.toDegrees(godet), noms(tenue));
        return t >= 300;
    }

    private static String noms(VehicleInput entree) {
        StringBuilder sb = new StringBuilder();
        for (int n = 1; n <= 16; n++) {
            if ((entree.flags() & (1 << (n - 1))) != 0) {
                sb.append(sb.length() == 0 ? "" : " + ").append(n);
            }
        }
        return sb.length() == 0 ? "aucune" : sb.toString();
    }

    /** La grande roue : manette au premier cran, au second, puis retour à zéro. */
    private static boolean menerLaRoue(ServerLevel level, AxionEntity roue, int t) {
        Assembly api = vue(roue);
        if (t < 30) {
            tenue = VehicleInput.NONE;
            etape = "À l'arrêt : la manette est à zéro, la roue ne tourne pas";
        } else if (t < 60) {
            tenue = commandes(1);
            etape = "Manette tenue : le premier cran, 0,25 rad/s";
        } else if (t < 110) {
            tenue = VehicleInput.NONE;
            etape = "Premier cran : la roue tient 0,25 rad/s";
        } else if (t < 113) {
            tenue = VehicleInput.NONE;
        } else if (t < 153) {
            tenue = commandes(1);
            etape = "Manette tenue de nouveau : le second cran, 0,5 rad/s";
        } else if (t < 273) {
            tenue = VehicleInput.NONE;
            etape = "Second cran : la roue tient 0,5 rad/s et emporte le joueur dans sa nacelle";
        } else if (t < 313) {
            tenue = commandes(2);
            etape = "Manette ramenée : la consigne redescend de cran en cran";
        } else if (t < 316) {
            tenue = VehicleInput.NONE;
        } else if (t < 376) {
            tenue = commandes(2);
        } else {
            tenue = VehicleInput.NONE;
            etape = "À zéro : la roue s'arrête et tient sa position";
        }
        double vitesse = api.joints().view("roue").orElseThrow().velocity();
        vitesseRoueMax = Math.max(vitesseRoueMax, Math.abs(vitesse));
        int rang = roue.variables().declared().indexOf("marche");
        ServerPlayer joueur = joueur(level.getServer());
        passagerDeplace = Math.max(passagerDeplace, joueur.position().distanceTo(passagerDepart));
        valeurs = String.format(Locale.ROOT, "manette %.2f   ·   roue %.2f rad/s   ·   joueur déplacé de %.1f bloc",
                roue.variables().get(rang), Math.abs(vitesse), passagerDeplace);
        return t >= 476;
    }

    /** Vise un bouton du pupitre depuis le bout de la bande, un bloc en arrière, les yeux au-dessus du pupitre. */
    private static void cliquer(AxionEntity bande, String nom, float x) {
        Vec3 cible = new Vec3(bande.getX() + x, bande.getY() + 0.82, bande.getZ() + 4.45);
        Vec3 pieds = new Vec3(cible.x, bande.getY(), cible.z + 1.0);
        double dy = cible.y - (pieds.y + doigt.getEyeHeight());
        float tangage = (float) -Math.toDegrees(Math.atan2(dy, 1.0));
        doigt.moveTo(pieds.x, pieds.y, pieds.z, 180.0f, tangage);
        doigt.setYHeadRot(180.0f);
        net.minecraft.world.InteractionResult resultat = bande.interact(doigt, InteractionHand.MAIN_HAND);
        LOGGER.info("[film] clic sur « {} » : {}", nom, resultat);
        if (resultat != net.minecraft.world.InteractionResult.CONSUME && fauteEntree == null) {
            fauteEntree = "clic sur « " + nom + " » : " + resultat;
        }
    }

    private static double marche(AxionEntity bande) {
        return bande.variables().get(bande.variables().declared().indexOf("marche"));
    }

    private static double vitesseMesuree(double z) {
        // Dix ticks de recul : une demi-seconde.
        HISTORIQUE[rangHistorique % HISTORIQUE.length] = z;
        rangHistorique++;
        double ancien = HISTORIQUE[rangHistorique % HISTORIQUE.length];
        return Double.isNaN(ancien) ? Double.NaN : (z - ancien) / (0.05 * (HISTORIQUE.length - 1));
    }

    private static String vitesseTexte(double v) {
        return Double.isNaN(v) ? "…" : String.format(Locale.ROOT, "%+.2f", v);
    }

    private static boolean menerLItem(ServerLevel level, AxionEntity bande, int t) {
        if (t == 35) {
            cliquer(bande, "stop", 0.0f);
            etape = "Bouton « stop » : la variable passe à 0, la bande s'arrête et l'item avec elle";
        } else if (t == 50) {
            itemZStop = item.getZ();
        } else if (t == 85) {
            itemZApresStop = item.getZ();
            cliquer(bande, "recule", 0.5f);
            etape = "Bouton « recule » : la variable passe à −1, la bande est renversée, l'item revient";
        } else if (t == 115) {
            itemZRecule = item.getZ();
            cliquer(bande, "avance", -0.5f);
            etape = "Bouton « avance » : la variable passe à 1, l'item repart vers le mur";
        }
        valeurs = String.format(Locale.ROOT, "variable marche %+.0f   ·   item z %+.2f   ·   vitesse mesurée %s bloc/s   ·   bande à ±2 bloc/s",
                marche(bande), item.getZ() - STATION_BANDE.z, vitesseTexte(vitesseMesuree(item.getZ())));
        return t >= 195;
    }

    private static boolean menerLeCochon(ServerLevel level, AxionEntity bande, int t) {
        if (t == 0) {
            etape = "Un cochon sur la bande : elle l'emporte vers −z, le mur l'arrête";
        }
        cochonZ = cochon.getZ();
        cochonMinZ = Double.isNaN(cochonMinZ) ? cochon.getBoundingBox().minZ : Math.min(cochonMinZ, cochon.getBoundingBox().minZ);
        boolean contre = cochon.getBoundingBox().minZ < MUR_Z + 0.05;
        if (contre) {
            etape = "Il bute contre le mur : la bande continue, lui ne passe pas";
        }
        valeurs = String.format(Locale.ROOT, "cochon z %+.2f   ·   vitesse mesurée %s bloc/s   ·   contre le mur : %s   ·   porté : %s",
                cochon.getZ() - STATION_BANDE.z, vitesseTexte(vitesseMesuree(cochon.getZ())), contre ? "oui" : "non",
                CarrySupports.of(cochon) != null ? "oui" : "non");
        return t >= 130;
    }

    /**
     * Le joueur debout sur la bande. Fixe : porté tout de suite jusqu'au mur, puis « recule », puis « stop ». Vue : debout
     * sur la bande arrêtée, puis « avance ».
     */
    private static boolean menerLeJoueur(MinecraftServer serveur, AxionEntity bande, int t, boolean fixe) {
        ServerPlayer joueur = joueur(serveur);
        if (fixe) {
            if (t == 0) {
                // La bande est en marche (« avance » au cochon).
                etape = "Le joueur debout sur la bande en marche : caméra fixe, son client dit sa position";
            } else if (t == 110) {
                cliquer(bande, "recule", 0.5f);
                etape = "Bouton « recule » : la bande se renverse";
            } else if (t == 150) {
                cliquer(bande, "stop", 0.0f);
                etape = "Bouton « stop » : la bande s'arrête, le joueur aussi";
            }
        } else {
            if (t == 50) {
                cliquer(bande, "avance", -0.5f);
                etape = "Bouton « avance » : la bande repart vers le mur";
            }
        }
        double z = joueur.getZ();
        double v = vitesseMesuree(z);
        CarrySupports.Support support = CarrySupports.of(joueur);
        boolean porte = support != null && support.assembly() == bande;
        if (!Double.isNaN(v) && marche(bande) != 0.0 && Math.abs(v) > 1.0) {
            if (fixe) {
                joueurFixePorte = true;
                joueurFixeVitesse = v;
            } else {
                joueurVuePorte = true;
                joueurVueVitesse = v;
            }
        }
        if (fixe) {
            joueurZMur = Double.isNaN(joueurZMur) ? joueur.getBoundingBox().minZ : Math.min(joueurZMur, joueur.getBoundingBox().minZ);
        }
        valeurs = String.format(Locale.ROOT, "variable marche %+.0f   ·   joueur z %+.2f   ·   vitesse mesurée %s bloc/s   ·   porté : %s   ·   au sol : %s",
                marche(bande), z - STATION_BANDE.z, vitesseTexte(v), porte ? "oui" : "non",
                joueur.onGround() ? "oui" : "non");
        return t >= (fixe ? 200 : 170);
    }

    /** Une ligne du journal du joueur, des deux côtés : ce qu'il fait, et ce que la surface a fait de lui. */
    private static void ligne(char cote, Entity entite) {
        CarrySupports.Support support = CarrySupports.of(entite);
        Vec3 d = entite.getDeltaMovement();
        double[] porte = support == null ? new double[3] : support.driven();
        synchronized (CSV) {
            CSV.append(String.format(Locale.ROOT, "%c;%s;%d;%.4f;%.4f;%.4f;%.4f;%.4f;%.4f;%b;%s;%s;%.3f;%d;%.1f%n", cote, plan,
                    local, entite.getX(), entite.getY(), entite.getZ(), d.x * 20.0, d.y * 20.0, d.z * 20.0,
                    entite.onGround(), support == null ? "non" : "oui", support == null ? "-" : support.drive().reason(), porte[2],
                    support == null ? -1 : support.lag(), entite.getYRot()));
        }
    }

    // ---- le client : les phases -------------------------------------------------------------------------------------

    /** La caméra de chaque plan : où est l'œil, et ce qu'il vise. */
    private static Vec3[] vue(Plan p) {
        return switch (p) {
            case PELLE -> new Vec3[] {STATION_PELLE.add(4.9, 2.5, 2.6), STATION_PELLE.add(0.0, 2.1, -1.3)};
            case ROUE -> new Vec3[] {STATION_ROUE.add(3.5, 4.2, 9.0), STATION_ROUE.add(0.8, 3.9, 0.0)};
            default -> new Vec3[] {STATION_BANDE.add(5.8, 2.6, 0.8), STATION_BANDE.add(0.0, 0.9, 0.2)};
        };
    }

    private static void cadrer(Minecraft minecraft) {
        if (camera == null || minecraft.player == null) {
            return;
        }
        minecraft.options.hideGui = true;
        if (plan == Plan.JOUEUR_VUE) {
            if (minecraft.getCameraEntity() != minecraft.player) {
                minecraft.setCameraEntity(minecraft.player);
            }
            minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            return;
        }
        Vec3[] cadre = vue(plan);
        Vec3 oeil = cadre[0];
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 vise = cadre[1].subtract(oeil);
        float lacet = (float) Math.toDegrees(Math.atan2(-vise.x, vise.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vise.y, Math.hypot(vise.x, vise.z)));
        camera.setYRot(lacet);
        camera.setXRot(tangage);
        camera.yRotO = lacet;
        camera.xRotO = tangage;
        if (camera instanceof ArmorStand support) {
            support.yHeadRot = lacet;
            support.yHeadRotO = lacet;
        }
        if (minecraft.getCameraEntity() != camera) {
            minecraft.setCameraEntity(camera);
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
    }

    private static void passer(Phase suivante) {
        LOGGER.info("[film] {} -> {}", phase, suivante);
        phase = suivante;
        debutPhase = System.nanoTime();
    }

    private static boolean depuis(double secondes) {
        if (System.nanoTime() - debutPhase > ATTENTE_MAX_NS) {
            throw new IllegalStateException("attente trop longue");
        }
        return System.nanoTime() - debutPhase > (long) (secondes * 1e9);
    }

    private static void auServeur(Minecraft minecraft, Runnable tache) {
        minecraft.getSingleplayerServer().execute(() -> {
            try {
                tache.run();
            } catch (RuntimeException faute) {
                fauteServeur = faute;
            }
        });
    }

    private static void jouer(Minecraft minecraft) {
        switch (phase) {
            case TITRE -> {
                if (minecraft.getOverlay() == null && minecraft.level == null && minecraft.screen != null) {
                    Tournage.reglerLesOptions(minecraft);
                    passer(Phase.CREATION);
                }
            }
            case CREATION -> {
                oublierLeMonde(minecraft);
                Tournage.creerLeMonde(minecraft, MONDE);
                passer(Phase.MONDE);
            }
            case MONDE -> {
                if (minecraft.level != null && minecraft.player != null && minecraft.getSingleplayerServer() != null
                        && minecraft.getSingleplayerServer().isReady() && depuis(3.0)) {
                    auServeur(minecraft, () -> poserLeDecor(minecraft));
                    passer(Phase.DECOR);
                }
            }
            case DECOR -> {
                if (decorPret && depuis(5.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(60)) {
                    throw new IllegalStateException("definitions d'exemple indisponibles : voir le journal");
                }
                if (!posesFaites && !demandes) {
                    demandes = true;
                    auServeur(minecraft, () -> poserLesEngins(minecraft));
                }
                if (posesFaites && minecraft.level.getEntity(idPelle) != null && minecraft.level.getEntity(idRoue) != null
                        && minecraft.level.getEntity(idBande) != null && depuis(6.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    passer(Phase.PRET);
                }
            }
            case PRET -> {
                // Le serveur assoit ses conducteurs, puis 40 ticks de repos, puis entre au premier plan.
                if (serveurPret && depuis(8.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-216");
                    tournageOuvert = true;
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    private static void oublierLeMonde(Minecraft minecraft) {
        if (!minecraft.getLevelSource().levelExists(MONDE)) {
            return;
        }
        try (var acces = minecraft.getLevelSource().createAccess(MONDE)) {
            acces.deleteLevel();
        } catch (IOException faute) {
            throw new java.io.UncheckedIOException(faute);
        }
    }

    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        for (int x = -56; x <= 56; x++) {
            for (int z = -16; z <= 16; z++) {
                boolean damier = ((x + z) & 1) == 0;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (damier ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        // Le mur de la bande : une dalle haute au niveau de la bande, et un bloc de pierre au-dessus ; son pied est à z = -2.
        int bx = (int) STATION_BANDE.x;
        for (int x = bx - 1; x <= bx; x++) {
            level.setBlockAndUpdate(new BlockPos(x, SOL, -3),
                    Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
            level.setBlockAndUpdate(new BlockPos(x, SOL + 1, -3), Blocks.STONE.defaultBlockState());
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0)
                .teleportTo(level, STATION_ROUE.x, SOL, STATION_ROUE.z + 12.0, 180f, 0f);
        decorPret = true;
    }

    private static void poserLesEngins(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            // Une définition qui attend encore sa compilation lève : on repasse à la frame suivante.
            // L'avant du modèle est −Z : la pelleteuse et la roue regardent vers −z, la caméra les voit de +z et du côté +x.
            int pelle = AssembliesDeTest.poser(level, "axion:example/excavator", STATION_PELLE, IDENTITE).getId();
            int roue = AssembliesDeTest.poser(level, "axion:example/ferris_wheel", STATION_ROUE, IDENTITE).getId();
            int bande = AssembliesDeTest.poser(level, "axion:example/conveyor", STATION_BANDE, IDENTITE).getId();
            idPelle = pelle;
            idRoue = roue;
            idBande = bande;
            posesFaites = true;
        } catch (IllegalStateException pasEncore) {
            LOGGER.info("[film] définitions pas encore prêtes : {}", pasEncore.getMessage());
            demandes = false;
        }
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), etape,
                    valeurs, String.format(Locale.ROOT, "plan %d/6   ·   %.1f s", plan.ordinal() + 1, secondes));
        }
        if (filmFini) {
            if (debutFin == 0) {
                debutFin = System.nanoTime();
            }
            if (System.nanoTime() - debutFin > 1_000_000_000L) {
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
            }
        }
    }

    /** Le jugement des quatre premiers plans ; les deux derniers disent, ils ne jugent pas. */
    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        if (fauteEntree != null) {
            faute.append(fauteEntree).append(" ; ");
        }
        if (flecheMax < 0.7 || balancierMax < 0.6 || godetMax < 0.7 || Double.isNaN(flecheMin) || flecheMin > 0.3) {
            faute.append(String.format(Locale.ROOT, "pelleteuse : flèche max %.2f min %.2f, balancier max %.2f, godet max %.2f ; ",
                    flecheMax, flecheMin, balancierMax, godetMax));
        }
        if (vitesseRoueMax < 0.4 || Math.abs(vitesseRoueFin) > 0.05 || passagerDeplace < 1.0) {
            faute.append(String.format(Locale.ROOT, "roue : vitesse max %.2f, finale %.3f, joueur déplacé de %.2f ; ",
                    vitesseRoueMax, vitesseRoueFin, passagerDeplace));
        }
        if (Math.abs(itemZStop - itemZApresStop) > 0.1 || itemZRecule - itemZApresStop < 1.5 || itemZFinal > STATION_BANDE.z + MUR_Z + 0.5) {
            faute.append(String.format(Locale.ROOT, "convoyeur : item z stop %.2f / après %.2f / recule %.2f / final %.2f ; ",
                    itemZStop, itemZApresStop, itemZRecule, itemZFinal));
        }
        if (!cochonVivant || cochonMinZ < MUR_Z - 0.01 || cochonDepartZ - cochonZ < 2.0) {
            faute.append(String.format(Locale.ROOT, "cochon : vivant %b, minZ %.3f, z %.2f ; ", cochonVivant, cochonMinZ,
                    cochonZ));
        }
        return faute.length() == 0 ? null : faute.toString();
    }

    private static void terminer(Minecraft minecraft, String motif) {
        if (phase == Phase.FIN) {
            return;
        }
        passer(Phase.FIN);
        String faute = motif;
        if (tournage != null) {
            String ecriture = tournage.fermer();
            faute = ecriture != null ? ecriture : faute;
        }
        String bilan = String.format(Locale.ROOT,
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"fleche_max\": %.3f, \"balancier_max\": %.3f,"
                        + " \"godet_max\": %.3f, \"roue_vitesse_max\": %.3f, \"roue_vitesse_finale\": %.4f,"
                        + " \"joueur_deplace_nacelle\": %.2f, \"item_z_stop\": %.3f, \"item_z_apres_stop\": %.3f,"
                        + " \"item_z_recule\": %.3f, \"item_z_final\": %.3f, \"cochon_min_z\": %.3f, \"cochon_vivant\": %b,"
                        + " \"joueur_fixe_porte\": %b, \"joueur_fixe_vitesse\": %.3f, \"joueur_vue_porte\": %b,"
                        + " \"joueur_vue_vitesse\": %.3f, \"joueur_pied_mur_z\": %.3f}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", flecheMax, balancierMax, godetMax,
                vitesseRoueMax, vitesseRoueFin, passagerDeplace, itemZStop, itemZApresStop, itemZRecule, itemZFinal,
                cochonMinZ, cochonVivant, joueurFixePorte, joueurFixeVitesse, joueurVuePorte, joueurVueVitesse,
                joueurZMur);
        try {
            Files.createDirectories(dossier(minecraft));
            Files.writeString(dossier(minecraft).resolve("termine.json"), bilan, StandardCharsets.UTF_8);
            synchronized (CSV) {
                Files.writeString(dossier(minecraft).resolve("joueur.csv"), CSV.toString(), StandardCharsets.UTF_8);
            }
        } catch (IOException faute2) {
            LOGGER.error("bilan non écrit", faute2);
        }
        LOGGER.info("[film] bilan : {}", bilan.trim());
        minecraft.stop();
    }
}
