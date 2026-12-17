package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film de la moto d'exemple (ADR-215, tranche 4) : sans pilote, elle tient sur sa béquille ; le joueur vise son flanc
 * et clique, il est en selle ; il part droit, vire à droite puis à gauche — elle se penche seule du côté du virage —,
 * freine jusqu'à l'arrêt et descend : elle reste droite. Un choc la couche ; il remonte dessus à l'arrêt, elle se relève.
 *
 * <p>Le film se juge sur ce qui se passe — le clic assoit, elle se penche des deux côtés sans tomber, elle reste droite
 * quittée, le choc la couche, le pilote la relève, la caméra la tient — ; l'inclinaison se juge à l'image. Il écrit
 * {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=moto} ; le lancement Gradle {@code runFilmMoto} la
 * pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLaMoto {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "moto".equals(System.getProperty("axion.film"));

    private static final String MONDE = "axion-film-moto";
    private static final String DEFINITION = "axion:example/moto";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    /** Le départ de la moto ; elle part vers +Z. */
    private static final Vec3 DEPART = new Vec3(0.5, SOL + 0.05, -24.5);

    /** La vitesse tenue en virage, en m/s : le pilote lâche les gaz au-dessus. */
    private static final double VITESSE = 5.0;

    /** Sous cette vitesse, en m/s, la moto est arrêtée. */
    private static final double ARRETEE = 0.25;

    /** La constante de temps de la caméra qui suit le cap, en secondes : elle ne tremble pas avec le guidon. */
    private static final double SUIVI_S = 0.5;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PLACE, TOURNAGE, FIN }

    private enum Etape {
        BEQUILLE(3.0), VISE(1.5), CLIC(1.5), DEPART(3.0), DROITE(6.0), GAUCHE(6.0), FREINE(8.0), QUITTE(3.0),
        CHOC(3.5), RELEVE(7.0);

        final double duree;

        Etape(double duree) {
            this.duree = duree;
        }
    }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean placee;
    private static volatile RuntimeException fauteServeur;
    private static volatile int id = -1;
    private static volatile AxionEntity serveur;

    private static Etape etape = Etape.BEQUILLE;
    private static double debutEtape;
    private static boolean clique;
    private static boolean assisAuClic;
    private static boolean chocDonne;
    private static boolean remonte;
    private static double penchePlusADroite;
    private static double penchePlusAGauche;
    private static double vitesseMax;
    private static double droiteSurBequille = Double.NaN;
    private static double couchee = Double.NaN;
    private static double relevee = Double.NaN;
    private static double cap = Double.NaN;
    private static long dernierCadre;
    private static Tournage tournage;
    private static Entity camera;
    private static String cameraEgaree;

    private FilmDeLaMoto() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de cette
     *     image
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLaMoto(TickEvent.RenderTickEvent event) {
        if (!ACTIF) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.START) {
            if (phase == Phase.TOURNAGE) {
                if (minecraft.mouseHandler.isMouseGrabbed()) {
                    minecraft.mouseHandler.releaseMouse();
                }
                cadrer(minecraft, event.renderTickTime);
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
     * Le film ne se joue jamais en pause.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void veillerALaMoto(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
        }
    }

    /** L'inclinaison d'une rotation de cadre, positive à droite, contre la verticale (comme le natif la lit). */
    static double inclinaison(Quaternionf q) {
        Vector3f haut = new Quaternionf(q).transform(new Vector3f(0f, 1f, 0f));
        Vector3f avant = new Quaternionf(q).transform(new Vector3f(0f, 0f, -1f));
        double longueur = Math.max(1e-6, Math.hypot(avant.x, avant.z));
        return Math.atan2(haut.x * -avant.z / longueur + haut.z * avant.x / longueur, haut.y);
    }

    /** Vrai quand l'image est celle du joueur : à pied, il vise et clique. */
    private static boolean aLaPremierePersonne() {
        return etape == Etape.VISE || etape == Etape.CLIC;
    }

    /** Où le joueur se tient avant de cliquer : du côté +X de la moto, la caméra extérieure est derrière elle. */
    private static Vec3 posteDuJoueur() {
        return new Vec3(DEPART.x + 2.0, SOL, DEPART.z);
    }

    /** Le point visé : le flanc du cadre, sous la selle. */
    private static Vec3 flanc() {
        return new Vec3(DEPART.x + 0.1, SOL + 0.7, DEPART.z);
    }

    private static float[] regard(Vec3 oeil, Vec3 cible) {
        Vec3 vers = cible.subtract(oeil);
        float lacet = (float) Math.toDegrees(Math.atan2(-vers.x, vers.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z)));
        return new float[] {lacet, tangage};
    }

    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null) {
            return;
        }
        if (aLaPremierePersonne()) {
            minecraft.options.setCameraType(CameraType.FIRST_PERSON);
            minecraft.options.hideGui = false;
            if (minecraft.getCameraEntity() != minecraft.player) {
                minecraft.setCameraEntity(minecraft.player);
            }
            float[] vue = regard(minecraft.player.getEyePosition(partiel), flanc());
            minecraft.player.setYRot(vue[0]);
            minecraft.player.setXRot(vue[1]);
            minecraft.player.yRotO = vue[0];
            minecraft.player.xRotO = vue[1];
            return;
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
        minecraft.options.hideGui = true;
        if (!(minecraft.level.getEntity(id) instanceof AxionEntity vehicule) || camera == null) {
            return;
        }
        // Derrière la moto et un peu à sa gauche, à hauteur d'homme : l'inclinaison se lit de dos. La caméra suit la pose
        // dessinée, datée de l'image ; son cap suit celui de la moto avec retard, pour ne pas trembler avec le guidon.
        AxionEntity.RenderPose dessinee = vehicule.renderPose(partiel);
        Vector3f avant = new Quaternionf(dessinee.rotation()).transform(new Vector3f(0f, 0f, -1f));
        double vise = Math.atan2(avant.x, avant.z);
        long maintenant = System.nanoTime();
        if (Double.isNaN(cap)) {
            cap = vise;
        } else {
            double dt = Math.min(0.1, (maintenant - dernierCadre) / 1e9);
            double ecart = Math.atan2(Math.sin(vise - cap), Math.cos(vise - cap));
            cap += ecart * (1.0 - Math.exp(-dt / SUIVI_S));
        }
        dernierCadre = maintenant;
        double ax = Math.sin(cap);
        double az = Math.cos(cap);
        Vec3 cible = new Vec3(dessinee.x(), dessinee.y(), dessinee.z()).add(0.0, 0.7, 0.0);
        // À gauche de l'avant (ax, az) : (az, −ax).
        Vec3 oeil = cible.add(-ax * 5.5 + az * 1.6, 1.1, -az * 5.5 - ax * 1.6);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        float[] vue = regard(oeil, cible);
        camera.setYRot(vue[0]);
        camera.setXRot(vue[1]);
        camera.yRotO = vue[0];
        camera.xRotO = vue[1];
        if (camera instanceof ArmorStand support) {
            support.yHeadRot = vue[0];
            support.yHeadRotO = vue[0];
        }
        if (minecraft.getCameraEntity() != camera) {
            minecraft.setCameraEntity(camera);
        }
    }

    /** La caméra extérieure regarde la moto : un film qui ne la montre pas échoue. */
    private static void verifierLeCadre(Minecraft minecraft) {
        Entity vehicule = minecraft.level.getEntity(id);
        if (cameraEgaree != null || vehicule == null || aLaPremierePersonne()) {
            return;
        }
        net.minecraft.client.Camera vue = minecraft.gameRenderer.getMainCamera();
        Vec3 vers = vehicule.getBoundingBox().getCenter().subtract(vue.getPosition()).normalize();
        double angle = Math.toDegrees(Math.acos(Math.min(1.0, vers.dot(new Vec3(vue.getLookVector())))));
        if (angle > 40.0) {
            cameraEgaree = String.format(Locale.ROOT, "%s : la moto est à %.0f° de l'axe de la vue", etape, angle);
        }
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
                minecraft.player.getAbilities().flying = true;
                if (decorPret && depuis(4.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(60)) {
                    throw new IllegalStateException("la moto est indisponible : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                auServeur(minecraft, () -> poserLaMoto(minecraft));
                if (id >= 0 && depuis(3.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    placer(minecraft);
                    passer(Phase.PLACE);
                }
            }
            case PLACE -> {
                if (placee && minecraft.level.getEntity(id) != null && depuis(4.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, moto d'exemple");
                    debutEtape = 0.0;
                    etape = Etape.BEQUILLE;
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        // Une aire de béton en damier de deux blocs : l'avance et les virages se lisent au sol.
        for (int x = -40; x <= 40; x++) {
            for (int z = -40; z <= 40; z++) {
                boolean clair = (Math.floorDiv(x, 2) + Math.floorDiv(z, 2)) % 2 == 0;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (clair ? Blocks.WHITE_CONCRETE : Blocks.LIGHT_GRAY_CONCRETE).defaultBlockState());
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0)
                .teleportTo(DEPART.x + 3.0, SOL + 2.0, DEPART.z);
        decorPret = true;
    }

    private static void poserLaMoto(Minecraft minecraft) {
        if (id >= 0) {
            return;
        }
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            // Un demi-tour autour de y : l'avant du modèle (−Z) regarde vers +Z.
            serveur = AssembliesDeTest.poser(level, DEFINITION, DEPART, new float[] {0f, 1f, 0f, 0f});
            id = serveur.getId();
        } catch (IllegalStateException pasEncore) {
            // La definition attend encore sa compilation : on repasse à la frame suivante.
        }
    }

    private static ServerPlayer joueurServeur(Minecraft minecraft) {
        return minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
    }

    /** Le joueur à pied, à côté de la moto. */
    private static void placer(Minecraft minecraft) {
        placee = false;
        auServeur(minecraft, () -> {
            ServerPlayer joueur = joueurServeur(minecraft);
            joueur.stopRiding();
            joueur.getAbilities().flying = false;
            joueur.onUpdateAbilities();
            Vec3 poste = posteDuJoueur();
            float[] vue = regard(poste.add(0.0, joueur.getEyeHeight(), 0.0), flanc());
            joueur.teleportTo(minecraft.getSingleplayerServer().overworld(), poste.x, poste.y, poste.z, vue[0], vue[1]);
            placee = true;
        });
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        Entity entite = minecraft.level.getEntity(id);
        if (!(entite instanceof AxionEntity vehicule)) {
            throw new IllegalStateException("la moto a disparu du client");
        }
        AxionEntity.RenderPose pose = vehicule.renderPose(minecraft.getFrameTime());
        double vitesse = pose.vehicle().speed();
        double penche = inclinaison(pose.rotation());
        double dansEtape = secondes - debutEtape;
        boolean aBord = minecraft.player.getVehicle() == vehicule;
        boolean gaz = false;
        boolean freine = false;
        boolean droite = false;
        boolean gauche = false;
        Etape suivante = null;
        boolean fini = false;
        switch (etape) {
            case BEQUILLE -> {
                if (dansEtape >= etape.duree) {
                    suivante = Etape.VISE;
                }
            }
            case VISE -> {
                if (dansEtape >= etape.duree) {
                    suivante = Etape.CLIC;
                }
            }
            case CLIC -> {
                if (!clique) {
                    clique = true;
                    // Le clic droit du jeu : ce que le viseur désigne reçoit l'interaction.
                    KeyMapping.click(minecraft.options.keyUse.getKey());
                    LOGGER.info("[film] clic droit sur {}", minecraft.hitResult == null ? "rien"
                            : minecraft.hitResult.getType());
                }
                if (dansEtape >= etape.duree) {
                    assisAuClic = aBord;
                    if (!aBord) {
                        throw new IllegalStateException("le clic droit n'a pas assis le joueur");
                    }
                    suivante = Etape.DEPART;
                }
            }
            case DEPART -> {
                gaz = vitesse < VITESSE;
                if (dansEtape >= etape.duree) {
                    suivante = Etape.DROITE;
                }
            }
            case DROITE -> {
                gaz = vitesse < VITESSE;
                droite = true;
                penchePlusADroite = Math.max(penchePlusADroite, penche);
                if (dansEtape >= etape.duree) {
                    suivante = Etape.GAUCHE;
                }
            }
            case GAUCHE -> {
                gaz = vitesse < VITESSE;
                gauche = true;
                penchePlusAGauche = Math.min(penchePlusAGauche, penche);
                if (dansEtape >= etape.duree) {
                    suivante = Etape.FREINE;
                }
            }
            case FREINE -> {
                freine = true;
                if (dansEtape > 1.0 && vitesse < ARRETEE || dansEtape >= etape.duree) {
                    auServeur(minecraft, () -> joueurServeur(minecraft).stopRiding());
                    suivante = Etape.QUITTE;
                }
            }
            case QUITTE -> {
                if (dansEtape >= etape.duree) {
                    droiteSurBequille = penche;
                    suivante = Etape.CHOC;
                }
            }
            case CHOC -> {
                if (!chocDonne && dansEtape > 0.5) {
                    chocDonne = true;
                    // Un choc de côté, en haut du cadre : bien au-delà de ce que la béquille retient.
                    auServeur(minecraft, () -> {
                        Assembly api = AxionApi.get().assemblies().byEntity(serveur).orElseThrow();
                        Vector3f cote3 = serveur.bodyRotation().transform(new Vector3f(1f, 0f, 0f));
                        Vec3 cote = new Vec3(cote3.x, 0.0, cote3.z).normalize();
                        api.applyImpulse(cote.scale(600.0), serveur.position().add(0.0, 1.0, 0.0));
                    });
                }
                if (dansEtape >= etape.duree) {
                    couchee = penche;
                    suivante = Etape.RELEVE;
                }
            }
            case RELEVE -> {
                if (!remonte && dansEtape > 0.5) {
                    remonte = true;
                    // Il remonte dessus, à l'arrêt : le même geste que le clic, fait au serveur.
                    auServeur(minecraft, () -> {
                        net.minecraft.world.InteractionResult resultat = SiegesGameTests.cliquer(serveur,
                                joueurServeur(minecraft), 0f, 0.6f, 0f);
                        LOGGER.info("[film] remonte : {}, à bord {}", resultat,
                                joueurServeur(minecraft).getVehicle() == serveur);
                    });
                }
                if (dansEtape >= etape.duree) {
                    relevee = penche;
                    fini = true;
                }
            }
            default -> throw new IllegalStateException();
        }
        vitesseMax = Math.max(vitesseMax, vitesse);
        minecraft.options.keyUp.setDown(gaz && aBord);
        minecraft.options.keyDown.setDown(freine && aBord);
        minecraft.options.keyRight.setDown(droite && aBord);
        minecraft.options.keyLeft.setDown(gauche && aBord);
        verifierLeCadre(minecraft);
        if (tournage.imageAttendue()) {
            String valeurs = String.format(Locale.ROOT, "%s   ·   %.1f m/s   ·   inclinaison %+.0f°", DEFINITION,
                    vitesse, Math.toDegrees(penche));
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (suivante != null) {
            LOGGER.info("[film] {} -> {} à {} s, à bord {}, {} m/s, inclinaison {}", etape, suivante,
                    String.format(Locale.ROOT, "%.1f", secondes), aBord, vitesse, penche);
            etape = suivante;
            debutEtape = secondes;
        }
        if (fini) {
            minecraft.options.keyUp.setDown(false);
            minecraft.options.keyDown.setDown(false);
            minecraft.options.keyRight.setDown(false);
            minecraft.options.keyLeft.setDown(false);
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
        }
    }

    private static String legende() {
        return switch (etape) {
            case BEQUILLE -> "Sans pilote, la moto tient debout sur sa béquille (vehicle.balance, parked: upright)";
            case VISE -> "Le joueur vise le flanc de la moto";
            case CLIC -> "Clic droit : il est en selle, en posture de pilote";
            case DEPART -> "Il accélère : elle part droite";
            case DROITE -> "Guidon à droite : elle se penche seule du côté du virage";
            case GAUCHE -> "Guidon à gauche : elle bascule de l'autre côté";
            case FREINE -> "Il freine jusqu'à l'arrêt";
            case QUITTE -> "Il descend : à l'arrêt, elle reste droite";
            case CHOC -> "Un choc de côté : au-delà de fall_angle, elle tombe et reste couchée";
            case RELEVE -> "Il remonte dessus à l'arrêt : elle se relève";
        };
    }

    private static String jugement() {
        if (cameraEgaree != null) {
            return cameraEgaree;
        }
        StringBuilder faute = new StringBuilder();
        if (!assisAuClic) {
            faute.append("le clic n'a pas assis le joueur ; ");
        }
        if (penchePlusADroite < 0.15) {
            faute.append(String.format(Locale.ROOT, "à peine penchée à droite : %.3f ; ", penchePlusADroite));
        }
        if (penchePlusAGauche > -0.15) {
            faute.append(String.format(Locale.ROOT, "à peine penchée à gauche : %.3f ; ", penchePlusAGauche));
        }
        // Au-delà de max_lean (0,75) et d'une marge, elle est tombée dans le virage.
        if (penchePlusADroite > 0.8 || penchePlusAGauche < -0.8) {
            faute.append(String.format(Locale.ROOT, "tombée en virage : %.3f à droite, %.3f à gauche ; ",
                    penchePlusADroite, penchePlusAGauche));
        }
        if (!(Math.abs(droiteSurBequille) < 0.05)) {
            faute.append(String.format(Locale.ROOT, "quittée, elle n'est pas droite : %.3f ; ", droiteSurBequille));
        }
        if (!(Math.abs(couchee) > 1.0)) {
            faute.append(String.format(Locale.ROOT, "le choc ne l'a pas couchée : %.3f ; ", couchee));
        }
        if (!(Math.abs(relevee) < 0.1)) {
            faute.append(String.format(Locale.ROOT, "elle ne s'est pas relevée : %.3f ; ", relevee));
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
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"assis_au_clic\": %b, \"vitesse_max\": %.2f,"
                        + " \"penche_droite\": %.3f, \"penche_gauche\": %.3f, \"quittee\": %.3f, \"couchee\": %.3f,"
                        + " \"relevee\": %.3f}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", assisAuClic, vitesseMax,
                penchePlusADroite, penchePlusAGauche, droiteSurBequille, couchee, relevee);
        try {
            Files.createDirectories(dossier(minecraft));
            Files.writeString(dossier(minecraft).resolve("termine.json"), bilan, StandardCharsets.UTF_8);
        } catch (IOException faute2) {
            LOGGER.error("bilan non écrit", faute2);
        }
        LOGGER.info("[film] bilan : {}", bilan.trim());
        minecraft.stop();
    }
}
