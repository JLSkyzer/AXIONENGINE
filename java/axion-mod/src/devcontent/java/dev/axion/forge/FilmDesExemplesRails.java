package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.physics.BogieReport;
import dev.axion.seat.VehicleInput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.GameType;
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
 * Le film de clôture d'ADR-218 (tranche 5) : les quatre exemples livrés. Sur des rails de Minecraft, la locomotive
 * {@code axion:example/rail_locomotive} et sa voiture attelée, menées par un conducteur — l'accélérateur, puis le frein ;
 * puis le grand huit {@code axion:example/coaster_module} et son wagonnet {@code axion:example/mine_cart}, tenu en gare par
 * la variable {@code arret}, lâché, hissé par la chaîne, descendu, passé dans la boucle, freiné, relancé, arrêté en gare.
 * La caméra est une autre entité (jamais le joueur, qui est assis) : fixe et pointée sur le train, puis posée au sol près
 * de la voie, puis à la place du passager.
 *
 * <p>Le film se juge sur ce que le serveur rapporte des bogies. Il écrit {@code termine.json} et s'arrête. Inerte sans
 * {@code -Daxion.film=exemples-rails} ; le lancement Gradle {@code filmExemplesRails} la pose. Rien ici ne part dans le
 * mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesExemplesRails {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "exemples-rails".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-exemples-rails";
    private static final String LOCOMOTIVE = "axion:example/rail_locomotive";
    private static final String VOITURE = "axion:example/rail_car";
    private static final String WAGONNET = "axion:example/mine_cart";
    private static final String MODULE = "axion:example/coaster_module";
    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(240);
    private static final float[] DROIT = {0f, 0f, 0f, 1f};
    /** Le nez vers le bas de 3° : la pente de la gare. */
    private static final float[] PENTE_GARE = {-0.02617695f, 0f, 0f, 0.99965733f};

    /** La ligne de rails de Minecraft du train : x = {@value}, de z = +14 à −86. */
    private static final int TRAIN_X = 44;
    private static final double TRAIN_Z = 6.5;
    /** L'origine du module du grand huit : sa voie y part de x = 0, z = 0 vers −Z. */
    private static final Vec3 ORIGINE = new Vec3(4.5, SOL, 0.0);

    private static final double TRAIN_ACCELERE = 1.0;
    private static final double TRAIN_FREINE = 8.0;
    /** Le frein relâché à l'arrêt, puis repris : tenu à l'arrêt, il passe l'inverseur. */
    private static final double TRAIN_INVERSE = 14.0;
    /** En marche arrière les pédales s'échangent : l'accélérateur arrête la rame. */
    private static final double TRAIN_ARRETE = 19.0;
    private static final double TRAIN_FIN = 21.0;
    private static final double GRAND_HUIT = 22.0;
    private static final double LACHER = 25.0;
    private static final double DUREE_MAX = 170.0;

    private static double zArret = Double.NaN;
    private static boolean inverse;
    private static boolean rearrete;
    private static double recul;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PRET, TOURNAGE, FIN }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile RuntimeException fauteServeur;
    private static volatile AxionEntity locomotive;
    private static volatile AxionEntity voiture;
    private static volatile AxionEntity module;
    private static volatile AxionEntity wagonnet;
    private static volatile ServerPlayer pilote;
    private static volatile VehicleInput entree;
    private static volatile boolean grandHuitPose;
    private static volatile BogieReport rapportLocomotive;
    private static volatile BogieReport rapportVoiture;
    private static volatile BogieReport rapportWagonnet;
    private static volatile double ecartAttelage;
    private static volatile double zLocomotive = Double.NaN;
    private static volatile double zVoiture = Double.NaN;
    private static volatile double hauteurWagonnet;
    private static volatile double zWagonnet;
    private static volatile boolean passagerAssis;
    private static Tournage tournage;
    private static Entity camera;

    private static boolean accelere;
    private static boolean freine;
    private static boolean wagonnetLache;
    private static boolean retourne;
    private static boolean posteAuServeur;
    private static double vitesseMaxTrain;
    private static double ecartMaxAttelage;
    private static double hauteurMax;
    private static double hauteurHautDeBoucle;
    private static double parcoursDepart = Double.NaN;
    private static double parcoursFin = Double.NaN;
    private static double finArrete = Double.NaN;
    private static boolean derailles;
    private static boolean passagerQuitte;
    private static double tempsDeLArret = Double.NaN;

    /** L'avant du wagonnet filtré, pour la vue du passager. */
    private static Vec3 regardLisse;

    private FilmDesExemplesRails() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event image du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de l'image
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLesExemples(TickEvent.RenderTickEvent event) {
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
     * Le conducteur tient l'accélérateur ou le frein à chaque tick du serveur, comme sa manette le ferait.
     *
     * @param event tick du serveur
     */
    @SubscribeEvent
    public static void conduire(TickEvent.ServerTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END) {
            return;
        }
        AxionEntity engin = locomotive;
        ServerPlayer joueur = pilote;
        VehicleInput commande = entree;
        if (engin != null && joueur != null && commande != null && joueur.getVehicle() == engin) {
            engin.receiveInput(joueur, 0, commande);
        }
    }

    /**
     * Le film ne se joue jamais en pause, et aucun message ne couvre l'image.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void veillerAuxExemples(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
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

    private static ServerPlayer joueur(Minecraft minecraft) {
        return minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
    }

    private static Assembly vue(AxionEntity entite) {
        return AxionApi.get().assemblies().byEntity(entite).orElseThrow();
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
                if (decorPret && depuis(3.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (depuis(90.0)) {
                    throw new IllegalStateException("definitions indisponibles : voir le journal");
                }
                auServeur(minecraft, () -> poser(minecraft));
                if (locomotive != null && voiture != null && module != null && wagonnet != null) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    passer(Phase.PRET);
                }
            }
            case PRET -> {
                lireLesBogies(minecraft);
                if (minecraft.level.getEntity(locomotive.getId()) != null && minecraft.level.getEntity(wagonnet.getId()) != null
                        && rapportLocomotive != null && rapportLocomotive.onTrack() && rapportVoiture != null
                        && rapportVoiture.onTrack() && rapportWagonnet != null && rapportWagonnet.onTrack()
                        && depuis(2.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"),
                            "AXION ENGINE, véhicules sur rails : exemples livrés");
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    /** Le décor : un sol de pierre polie en damier, une ligne de rails de Minecraft pour le train. */
    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        level.setWeatherParameters(20 * 60 * 20, 0, false, false);
        for (int x = -34; x <= 62; x++) {
            for (int z = -100; z <= 24; z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(x + z, 2) == 0 ? Blocks.SMOOTH_STONE : Blocks.STONE).defaultBlockState());
            }
        }
        for (int z = -88; z <= 16; z++) {
            level.setBlockAndUpdate(new BlockPos(TRAIN_X, SOL, z), Blocks.RAIL.defaultBlockState());
        }
        // Un joueur en jeu : sans observateur, la gestion d'activité endort les assemblies. Il se trouve au milieu du décor.
        ServerPlayer joueur = joueur(minecraft);
        joueur.setGameMode(GameType.CREATIVE);
        joueur.getAbilities().flying = true;
        joueur.onUpdateAbilities();
        joueur.teleportTo(level, 24.0, SOL + 2.0, -40.0, 0f, 20f);
        decorPret = true;
    }

    private static void poser(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            if (locomotive == null) {
                locomotive = AssembliesDeTest.poser(level, LOCOMOTIVE,
                        new Vec3(TRAIN_X + 0.5, SOL + 1.0 / 16.0, TRAIN_Z), DROIT);
            }
            if (voiture == null) {
                voiture = AssembliesDeTest.poser(level, VOITURE,
                        new Vec3(TRAIN_X + 0.5, SOL + 1.0 / 16.0, TRAIN_Z + 4.0), DROIT);
            }
            if (module == null) {
                module = AssembliesDeTest.poser(level, MODULE, ORIGINE, DROIT);
            }
            if (wagonnet == null) {
                wagonnet = AssembliesDeTest.poser(level, WAGONNET,
                        new Vec3(ORIGINE.x, ORIGINE.y + 0.896, ORIGINE.z - 4.0), PENTE_GARE);
            }
        } catch (IllegalStateException pasEncore) {
            // Les definitions attendent encore leur compilation : on repasse à l'image suivante.
        }
    }

    private static BogieReport premier(AxionEntity engin) {
        if (engin == null) {
            return null;
        }
        List<BogieReport> rapports = engin.bogieReports();
        return rapports.isEmpty() ? null : rapports.get(0);
    }

    private static void lireLesBogies(Minecraft minecraft) {
        auServeur(minecraft, () -> {
            rapportLocomotive = premier(locomotive);
            rapportVoiture = premier(voiture);
            rapportWagonnet = premier(wagonnet);
            if (locomotive != null && voiture != null) {
                zLocomotive = locomotive.getZ();
                zVoiture = voiture.getZ();
                ecartAttelage = Math.abs((zVoiture - zLocomotive) - 4.0);
            }
            if (wagonnet != null) {
                hauteurWagonnet = wagonnet.getY() - SOL;
                zWagonnet = wagonnet.getZ() - ORIGINE.z;
            }
            ServerPlayer joueur = pilote;
            if (joueur != null && wagonnet != null && grandHuitPose) {
                passagerAssis = joueur.getVehicle() == wagonnet;
            }
        });
    }

    // -------------------------------------------------------------------------------------------------------------
    // La caméra

    private static float[] regard(Vec3 oeil, Vec3 cible) {
        Vec3 vers = cible.subtract(oeil);
        float lacet = (float) Math.toDegrees(Math.atan2(-vers.x, vers.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z)));
        return new float[] {lacet, tangage};
    }

    private static void poserLaCamera(Minecraft minecraft, Vec3 oeil, float lacet, float tangage) {
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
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
    }

    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null || camera == null || minecraft.level == null) {
            return;
        }
        minecraft.options.hideGui = true;
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
        if (!grandHuitPose) {
            // Le train : une caméra fixe de côté, pointée sur la rame (la locomotive et sa voiture).
            if (minecraft.level.getEntity(locomotive.getId()) instanceof AxionEntity engin) {
                AxionEntity.RenderPose pose = engin.renderPose(partiel);
                Vec3 cible = new Vec3(pose.x(), pose.y() + 1.0, pose.z() + 2.0);
                Vec3 oeil = new Vec3(TRAIN_X + 13.0, SOL + 3.5, Math.max(-62.0, Math.min(-6.0, cible.z)));
                float[] vue = regard(oeil, cible);
                poserLaCamera(minecraft, oeil, vue[0], vue[1]);
                return;
            }
        }
        if (!(minecraft.level.getEntity(wagonnet.getId()) instanceof AxionEntity chariot)) {
            return;
        }
        AxionEntity.RenderPose pose = chariot.renderPose(partiel);
        Vec3 cible = new Vec3(pose.x(), pose.y() + 0.6, pose.z());
        double z = pose.z() - ORIGINE.z;
        if (z > -34.0 && !retourne) {
            // La gare, la descente douce, le pied et le haut de la chaîne : de côté, assez loin pour la voir entière.
            Vec3 oeil = new Vec3(ORIGINE.x - 22.0, SOL + 7.0, ORIGINE.z - 22.0);
            float[] vue = regard(oeil, cible);
            poserLaCamera(minecraft, oeil, vue[0], vue[1]);
        } else if (!retourne) {
            // La descente, la boucle, le frein : à la place du passager, l'œil au-dessus du siège, le regard sur la voie.
            Vector3f avant = new Quaternionf(pose.rotation()).transform(new Vector3f(0f, 0f, -1f));
            Vector3f haut = new Quaternionf(pose.rotation()).transform(new Vector3f(0f, 1f, 0f));
            // Au-dessus et un peu devant la tête du passager dessiné : à la hauteur de sa tête, la caméra serait dans son crâne.
            Vec3 oeil = new Vec3(pose.x() + haut.x * 1.7 + avant.x * 0.7, pose.y() + haut.y * 1.7 + avant.y * 0.7,
                    pose.z() + haut.z * 1.7 + avant.z * 0.7);
            Vec3 vise = new Vec3(avant.x, avant.y, avant.z);
            regardLisse = regardLisse == null ? vise : regardLisse.scale(0.85).add(vise.scale(0.15)).normalize();
            float[] vue = regard(oeil, oeil.add(regardLisse.scale(8.0)));
            poserLaCamera(minecraft, oeil, vue[0], vue[1]);
        } else {
            // Le retour, relancé le long de la voie, puis l'arrêt en gare : de côté, avec la gare au fond.
            Vec3 oeil = new Vec3(ORIGINE.x + 26.0, SOL + 4.0, Math.max(ORIGINE.z - 60.0, Math.min(ORIGINE.z - 8.0, pose.z() - 6.0)));
            float[] vue = regard(oeil, cible);
            poserLaCamera(minecraft, oeil, vue[0], vue[1]);
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // Le scénario

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        lireLesBogies(minecraft);
        BogieReport loco = rapportLocomotive;
        BogieReport chariot = rapportWagonnet;
        if (!accelere && secondes >= TRAIN_ACCELERE) {
            accelere = true;
            auServeur(minecraft, () -> {
                pilote = joueur(minecraft);
                pilote.setGameMode(GameType.SURVIVAL);
                AttachResultHolder.attacher(locomotive, voiture);
                if (!vue(locomotive).seat("conducteur", pilote).seated()) {
                    throw new IllegalStateException("le conducteur ne s'assoit pas");
                }
                entree = new VehicleInput(0.8f, 0f, 0f, 0f, 0f, (byte) 0, 0);
            });
        }
        if (!freine && secondes >= TRAIN_FREINE) {
            freine = true;
            entree = new VehicleInput(0f, 1f, 0f, 0f, 0f, (byte) 0, 0);
        }
        if (freine && Double.isNaN(zArret) && loco != null && Math.abs(loco.speed()) < 0.3) {
            zArret = zLocomotive;
            entree = new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        }
        if (!inverse && secondes >= TRAIN_INVERSE && !Double.isNaN(zArret)) {
            inverse = true;
            entree = new VehicleInput(0f, 0.6f, 0f, 0f, 0f, (byte) 0, 0);
        }
        if (inverse && !Double.isNaN(zLocomotive)) {
            recul = Math.max(recul, zLocomotive - zArret);
        }
        if (inverse && !rearrete && secondes >= TRAIN_ARRETE) {
            rearrete = true;
            entree = new VehicleInput(0.6f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        }
        if (secondes >= GRAND_HUIT && !posteAuServeur && !grandHuitPose) {
            posteAuServeur = true;
            auServeur(minecraft, () -> {
                entree = null;
                ServerPlayer joueur = pilote;
                joueur.stopRiding();
                if (!vue(wagonnet).seat("passager", joueur).seated()) {
                    throw new IllegalStateException("le passager ne s'assoit pas");
                }
                grandHuitPose = true;
            });
        }
        if (!wagonnetLache && grandHuitPose && secondes >= LACHER) {
            wagonnetLache = true;
            parcoursDepart = chariot == null ? Double.NaN : chariot.travel();
            auServeur(minecraft, () -> vue(module).variables().set("arret", 0));
        }
        if (loco != null) {
            vitesseMaxTrain = Math.max(vitesseMaxTrain, Math.abs(loco.speed()));
            derailles |= loco.derailed();
        }
        if (rapportVoiture != null) {
            derailles |= rapportVoiture.derailed();
        }
        if (accelere && !freine || freine && secondes < TRAIN_FIN) {
            ecartMaxAttelage = Math.max(ecartMaxAttelage, ecartAttelage);
        }
        if (chariot != null) {
            derailles |= chariot.derailed();
            if (wagonnetLache) {
                hauteurMax = Math.max(hauteurMax, hauteurWagonnet);
                if (hauteurMax > 14.0 && hauteurWagonnet > 8.0 && zWagonnet < -55.0) {
                    hauteurHautDeBoucle = Math.max(hauteurHautDeBoucle, hauteurWagonnet);
                }
                parcoursFin = chariot.travel();
                if (!retourne && hauteurHautDeBoucle > 8.0 && zWagonnet < -72.0) {
                    // Passé le frein, sur la voie du retour : la gare se referme pour son arrêt.
                    retourne = true;
                    auServeur(minecraft, () -> vue(module).variables().set("arret", 1));
                }
                if (retourne && Math.abs(chariot.speed()) < 0.05 && zWagonnet > -5.8 && zWagonnet < -2.3) {
                    if (Double.isNaN(tempsDeLArret)) {
                        tempsDeLArret = secondes;
                    }
                }
            }
            if (grandHuitPose && wagonnetLache && !passagerAssis) {
                passagerQuitte = true;
            }
        }
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(secondes), valeurs(loco, chariot),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        boolean fini = !Double.isNaN(tempsDeLArret) && secondes - tempsDeLArret > 3.0;
        if (fini || secondes >= DUREE_MAX) {
            finArrete = tempsDeLArret;
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
        }
    }

    private static String nomDeSection(BogieReport lu) {
        return switch (lu.section()) {
            case 1 -> "chaîne";
            case 2 -> "frein";
            case 3 -> "gare";
            case 4 -> "lanceur";
            default -> "—";
        };
    }

    private static String valeurs(BogieReport loco, BogieReport chariot) {
        if (!grandHuitPose) {
            if (loco == null) {
                return LOCOMOTIVE;
            }
            return String.format(Locale.ROOT, "locomotive : %.1f m/s   ·   attelage à 4 blocs, écart %.0f mm",
                    Math.abs(loco.speed()), ecartAttelage * 1000.0);
        }
        if (chariot == null) {
            return WAGONNET;
        }
        return String.format(Locale.ROOT, "wagonnet : %.1f m/s   ·   hauteur %.1f blocs   ·   section %s",
                Math.abs(chariot.speed()), hauteurWagonnet, nomDeSection(chariot));
    }

    private static String legende(double secondes) {
        if (secondes < TRAIN_ACCELERE) {
            return "Une locomotive et sa voiture attelée sur des rails de Minecraft";
        }
        if (secondes < TRAIN_FREINE) {
            return "Le conducteur accélère : les bogies moteurs poussent, la voiture suit";
        }
        if (inverse && secondes < GRAND_HUIT) {
            return "Le frein tenu à l'arrêt passe l'inverseur : la rame recule, sa voiture devant";
        }
        if (secondes < GRAND_HUIT) {
            return "Il freine : la rame s'arrête, l'attelage garde ses quatre blocs";
        }
        if (!wagonnetLache) {
            return "Le grand huit : une voie fermée de 241 blocs, tracée par les nodes du modèle";
        }
        if (!retourne && hauteurMax < 14.0) {
            return "arret = 0 : la gare lâche le wagonnet, la chaîne le hisse à 15 blocs";
        }
        if (!retourne) {
            return "Grande descente, boucle verticale, frein : vus du siège du passager";
        }
        if (Double.isNaN(tempsDeLArret)) {
            return "Relancé le long du retour ; arret = 1 : la gare le tient au tour suivant";
        }
        return "Arrêté en gare après un tour complet, sans avoir quitté la voie";
    }

    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        if (derailles) {
            faute.append("un bogie a déraillé ; ");
        }
        if (vitesseMaxTrain < 6.0) {
            faute.append(String.format(Locale.ROOT, "vitesse maximale de la rame %.2f m/s ; ", vitesseMaxTrain));
        }
        if (!(recul > 2.0)) {
            faute.append(String.format(Locale.ROOT, "l'inverseur n'a pas fait reculer la rame : %.2f bloc ; ", recul));
        }
        if (ecartMaxAttelage > 0.15) {
            faute.append(String.format(Locale.ROOT, "l'attelage a bougé de %.3f bloc ; ", ecartMaxAttelage));
        }
        if (!(hauteurMax > 14.5)) {
            faute.append(String.format(Locale.ROOT, "la cime n'est pas atteinte : %.2f ; ", hauteurMax));
        }
        if (!(hauteurHautDeBoucle > 8.0)) {
            faute.append(String.format(Locale.ROOT, "le haut de la boucle n'est pas vu : %.2f ; ", hauteurHautDeBoucle));
        }
        if (Double.isNaN(finArrete)) {
            faute.append("le wagonnet ne s'est pas arrêté en gare ; ");
        }
        if (!(parcoursFin - parcoursDepart > 230.0)) {
            faute.append(String.format(Locale.ROOT, "parcours %.1f blocs ; ", parcoursFin - parcoursDepart));
        }
        if (passagerQuitte) {
            faute.append("le passager a quitté son siège ; ");
        }
        return faute.isEmpty() ? null : faute.toString();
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
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"vitesse_train\": %.2f, \"ecart_attelage\": %.4f,"
                        + " \"hauteur_max\": %.2f, \"haut_de_boucle\": %.2f, \"parcours\": %.1f, \"deraille\": %b}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", vitesseMaxTrain, ecartMaxAttelage,
                hauteurMax, hauteurHautDeBoucle, parcoursFin - parcoursDepart, derailles);
        try {
            Files.createDirectories(dossier(minecraft));
            Files.writeString(dossier(minecraft).resolve("termine.json"), bilan, StandardCharsets.UTF_8);
        } catch (IOException faute2) {
            LOGGER.error("bilan non écrit", faute2);
        }
        LOGGER.info("[film] bilan : {}", bilan.trim());
        minecraft.stop();
    }

    /** L'attelage de la locomotive à sa voiture, au serveur. */
    private static final class AttachResultHolder {
        private AttachResultHolder() {}

        static void attacher(AxionEntity tete, AxionEntity queue) {
            dev.axion.api.attach.AttachResult resultat = vue(tete).attachments().attach("arriere", vue(queue), "avant", "hitch");
            if (resultat.status() != dev.axion.api.attach.AttachResult.Status.ATTACHED) {
                throw new IllegalStateException("l'attelage : " + resultat.status() + " — " + resultat.message());
            }
        }
    }
}
