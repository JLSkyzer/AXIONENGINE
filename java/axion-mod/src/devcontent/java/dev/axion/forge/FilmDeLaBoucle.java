package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.assembly.Transform;
import dev.axion.seat.OccupantTilt;
import dev.axion.seat.SeatPlacement;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.client.event.RenderNameTagEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film et l'essai de la boucle (ADR-209, tranche 6) : un avion figé en l'air que le film mène sur une boucle complète
 * — nez à la verticale, sur le dos, retour —, le joueur à son bord. Quatre étapes : le cockpit en vue solidaire, la
 * poursuite solidaire, le pilote vu de dehors (et, si l'on en a posé un, un passager), le cockpit à l'horizon tenu. La
 * définition est {@code axion:example/plane} ; {@code -Daxion.film.definition} en met une autre, {@code
 * -Daxion.film.passager=true} assoit un zombie au second siège.
 *
 * <p>Le film se juge sur la matrice de vue de chaque image : le roulis dans le repère du siège et dans celui du monde, le
 * centre de l'écran et la visée, le saut d'une image à l'autre, et — amendement A275 — l'orientation de la caméra que
 * lisent les étiquettes de nom et les particules, qui doit être celle de la matrice de vue, roulis compris. Vu de dehors,
 * il se juge sur le dessin du pilote. Il écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=boucle} ;
 * le lancement Gradle {@code runFilmBoucle} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLaBoucle {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "boucle".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-boucle";
    private static final String DEFINITION = System.getProperty("axion.film.definition", "axion:example/plane");
    private static final boolean PASSAGER = Boolean.getBoolean("axion.film.passager");
    private static final int SOL = -60;
    private static final Vec3 PLACE = new Vec3(0.5, SOL + 6.0, 0.5);
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);
    /** Le rayon de la boucle, en blocs, et la vitesse de l'avion sur elle, en blocs par seconde. */
    private static final double RAYON = 36.0;
    private static final double VITESSE = 34.0;
    /** La durée d'une boucle : un tour de cercle. */
    private static final double TOUR_S = 2 * Math.PI * RAYON / VITESSE;
    /** Vol à plat avant la boucle, puis après : le temps de se raccorder à la vue. */
    private static final double AVANT_S = 1.2;
    private static final double APRES_S = 1.0;
    private static final double RACCORD_S = 0.7;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PLACE, TOURNAGE, FIN }

    private enum Etape {
        COCKPIT, POURSUITE, DEHORS, TENU;

        final double duree = AVANT_S + TOUR_S + APRES_S;
    }

    /** Ce que les images d'une étape ont montré. */
    private static final class Releve {
        double roulisSiege;
        double roulisMonde;
        /** L'angle de la vue renversée : celui du haut de l'écran au haut du monde, de 0 (droit) à 180° (sur le dos). */
        double renverse;
        double visee;
        double saut;
        double ecartCamera;
        double ecartHaut;
        double ecartGauche;
        double ecartAvant;
        /** Les images où l'orientation de la caméra s'écarte de la matrice de vue, la première et son roulis. */
        int ecartees;
        double premiereEcartee = Double.NaN;
        double rouliEcartee = Double.NaN;
        int images;
        int dessins;
        int noms;
        double penche;
        double ecartNom;
        /** La part de cet écart qui est dans la rotation du nom (le reste est son déplacement). */
        double ecartNomRotation;
        double ecartPost;
    }

    private static Matrix4f matriceAvant;
    private static Vector3f nomAttendu;
    private static double penchePilote;
    private static double echellePilote = 1.0;
    private static ArmorStand camera;

    private static final Map<Etape, Releve> RELEVES = new EnumMap<>(Etape.class);
    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean placee;
    private static volatile RuntimeException fauteServeur;
    private static volatile int id = -1;
    private static volatile String dernierRefus = "voir le journal";
    private static volatile AxionEntity serveur;
    private static volatile Vec3 ancrage;
    private static Etape etape = Etape.COCKPIT;
    private static double debutEtape;
    private static Tournage tournage;
    private static Quaternionf vueAvant;
    private static double roulisVu;
    private static double roulisEvenement;

    private FilmDeLaBoucle() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    private static double secondes() {
        return (System.nanoTime() - tournage.debut()) / 1e9;
    }

    /** Le cabré de l'avion à cet instant de l'étape, en degrés : à plat, un tour de boucle, à plat. */
    private static double cabre(double dans) {
        double t = Math.max(0, Math.min(TOUR_S, dans - AVANT_S));
        return 360.0 * t / TOUR_S;
    }

    /** Un avion dont l'avant regarde vers +Z, cabré de {@code cabre} degrés. */
    private static Quaternionf orientation(double cabre) {
        return new Quaternionf().rotationY((float) Math.PI).rotateX((float) Math.toRadians(cabre));
    }

    /** Où est l'avion à cet instant de l'étape : la boucle est un cercle vertical, le départ en son point bas. */
    private static Vec3 position(double dans) {
        double phi = Math.toRadians(cabre(dans));
        return ancrage.add(0.0, RAYON * (1 - Math.cos(phi)), RAYON * Math.sin(phi));
    }

    private static boolean dehors() {
        return etape == Etape.DEHORS;
    }

    /** Ce que l'image montre, à sa matrice de vue, et l'orientation de la caméra que lisent les étiquettes. */
    @SubscribeEvent
    public static void juger(RenderLevelStageEvent event) {
        if (!ACTIF || phase != Phase.TOURNAGE || event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES
                || dehors()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (!(minecraft.level.getEntity(id) instanceof AxionEntity vehicule)
                || minecraft.player.getVehicle() != vehicule) {
            return;
        }
        float partiel = event.getPartialTick();
        SeatPlacement.Pose siege = vehicule.seatPoseAt(vehicule.seatOf(minecraft.player), vehicule.renderPose(partiel));
        if (siege == null) {
            return;
        }
        float[] q = siege.rotation();
        Quaternionf monde = event.getPoseStack().last().pose().getNormalizedRotation(new Quaternionf()).invert();
        Vector3f droite = monde.transform(new Vector3f(1f, 0f, 0f));
        Vector3f avant = monde.transform(new Vector3f(0f, 0f, -1f));
        Vector3f haut = new Quaternionf(q[0], q[1], q[2], q[3]).transform(new Vector3f(0f, 1f, 0f));
        double roulisSiege = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, droite.dot(haut)))));
        double roulisMonde = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, droite.y))));
        roulisVu = Math.toDegrees(Math.atan2(-droite.y, monde.transform(new Vector3f(0f, 1f, 0f)).y));
        double saut = vueAvant == null ? 0 : Math.toDegrees(2 * Math.acos(Math.min(1, Math.abs(vueAvant.dot(monde)))));
        vueAvant = new Quaternionf(monde);
        if (secondes() - debutEtape < RACCORD_S) {
            return;
        }
        // L'orientation de la caméra : le haut, la gauche et l'avant de l'écran, dans le monde, comme la matrice de vue.
        Camera vue = event.getCamera();
        Vector3f hautEcran = monde.transform(new Vector3f(0f, 1f, 0f));
        Vector3f gaucheEcran = monde.transform(new Vector3f(-1f, 0f, 0f));
        double ecartHaut = angle(vue.getUpVector(), hautEcran);
        double ecartGauche = angle(vue.getLeftVector(), gaucheEcran);
        double ecartAvant = angle(vue.getLookVector(), avant);
        double ecartCamera = Math.max(ecartHaut, Math.max(ecartGauche, ecartAvant));
        Releve releve = RELEVES.computeIfAbsent(etape, e -> new Releve());
        releve.ecartHaut = Math.max(releve.ecartHaut, ecartHaut);
        releve.ecartGauche = Math.max(releve.ecartGauche, ecartGauche);
        releve.ecartAvant = Math.max(releve.ecartAvant, ecartAvant);
        if (ecartCamera > 0.5) {
            if (releve.ecartees++ == 0) {
                releve.premiereEcartee = secondes() - debutEtape;
                releve.rouliEcartee = roulisEvenement;
            }
        }
        releve.renverse = Math.max(releve.renverse, angle(hautEcran, new Vector3f(0f, 1f, 0f)));
        releve.images++;
        releve.roulisSiege = Math.max(releve.roulisSiege, Math.abs(roulisSiege));
        releve.roulisMonde = Math.max(releve.roulisMonde, Math.abs(roulisMonde));
        releve.saut = Math.max(releve.saut, saut);
        releve.ecartCamera = Math.max(releve.ecartCamera, ecartCamera);
        Vec3 vise = minecraft.player.getViewVector(partiel);
        releve.visee = Math.max(releve.visee, Math.toDegrees(Math.acos(Math.max(-1, Math.min(1,
                avant.x * vise.x + avant.y * vise.y + avant.z * vise.z)))));
    }

    /** Le roulis que les vues ont donné à cette image, tel que le voit le dernier écouteur du ComputeCameraAngles. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void roulisDeLImage(ViewportEvent.ComputeCameraAngles event) {
        roulisEvenement = event.getRoll();
    }

    private static double angle(Vector3f a, Vector3f b) {
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, a.dot(b) / (a.length() * b.length())))));
    }

    /** Vu de dehors : la matrice du pilote avant qu'AXION ne le penche, et ce que son inclinaison doit faire du nom. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void avantLePilote(RenderLivingEvent.Pre<?, ?> event) {
        Minecraft minecraft = Minecraft.getInstance();
        matriceAvant = null;
        if (!ACTIF || phase != Phase.TOURNAGE || !dehors() || event.getEntity() != minecraft.player
                || !(minecraft.player.getVehicle() instanceof AxionEntity vehicule)) {
            return;
        }
        SeatPlacement.Pose siege = vehicule.seatPoseAt(vehicule.seatOf(minecraft.player),
                vehicule.renderPose(event.getPartialTick()));
        if (siege == null) {
            return;
        }
        float[] q = OccupantTilt.of(siege.rotation());
        Quaternionf penche = new Quaternionf(q[0], q[1], q[2], q[3]);
        double angle = Math.toDegrees(penche.angle());
        penchePilote = angle > 180 ? 360 - angle : angle;
        echellePilote = vehicule.occupantOf(minecraft.player).scale();
        float dessus = (float) (minecraft.player.getNameTagOffsetY() + vehicule.riderOffset(minecraft.player));
        nomAttendu = penche.transform(new Vector3f(0f, dessus, 0f)).sub(0f, dessus, 0f);
        matriceAvant = new Matrix4f(event.getPoseStack().last().pose());
        if (secondes() - debutEtape >= RACCORD_S) {
            Releve releve = RELEVES.computeIfAbsent(etape, e -> new Releve());
            releve.dessins++;
            releve.penche = Math.max(releve.penche, penchePilote);
        }
    }

    /** Le nom du pilote, après qu'AXION l'a remis droit : sa matrice n'est que celle d'avant, déplacée avec la tête. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void nomDuPilote(RenderNameTagEvent event) {
        if (matriceAvant == null || event.getEntity() != Minecraft.getInstance().player
                || secondes() - debutEtape < RACCORD_S) {
            return;
        }
        // En double : l'inverse en flottants d'une matrice qui porte une translation de dizaines de blocs perd les décimales.
        Matrix4d ici = new Matrix4d(matriceAvant).invert().mul(new Matrix4d(event.getPoseStack().last().pose()));
        Matrix4d attendue = new Matrix4d().translation(nomAttendu.x, nomAttendu.y, nomAttendu.z);
        // Le nom suit l'échelle de l'occupant (ADR-177) : sa rotation est celle d'avant, à cette échelle près.
        double echelle = echellePilote;
        double ecart = 0;
        double rotation = 0;
        for (int c = 0; c < 4; c++) {
            for (int l = 0; l < 4; l++) {
                double voulu = c < 3 && l < 3 ? (c == l ? echelle : 0.0) : attendue.get(c, l);
                double e = Math.abs(ici.get(c, l) - voulu);
                if (c < 3 && l < 3) {
                    rotation = Math.max(rotation, e);
                } else if (echelle == 1.0) {
                    // Le déplacement du nom ne se juge qu'à l'échelle 1 : une échelle le déplace autour du point du siège.
                    ecart = Math.max(ecart, e);
                }
            }
        }
        Releve releve = RELEVES.computeIfAbsent(etape, e -> new Releve());
        releve.noms++;
        releve.ecartNom = Math.max(releve.ecartNom, ecart);
        releve.ecartNomRotation = Math.max(releve.ecartNomRotation, rotation);
    }

    /** Après le pilote : AXION a rendu la matrice qu'il avait trouvée. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void apresLePilote(RenderLivingEvent.Post<?, ?> event) {
        if (matriceAvant == null || event.getEntity() != Minecraft.getInstance().player
                || secondes() - debutEtape < RACCORD_S) {
            return;
        }
        Matrix4f apres = event.getPoseStack().last().pose();
        double ecart = 0;
        for (int c = 0; c < 4; c++) {
            for (int l = 0; l < 4; l++) {
                ecart = Math.max(ecart, Math.abs(apres.get(c, l) - matriceAvant.get(c, l)));
            }
        }
        Releve releve = RELEVES.computeIfAbsent(etape, e -> new Releve());
        releve.ecartPost = Math.max(releve.ecartPost, ecart);
        matriceAvant = null;
    }

    /** Pose la caméra de dehors, au flanc de la boucle, l'œil vers l'avion : elle le suit à chaque image. */
    private static void filmerDeDehors(Minecraft minecraft) {
        if (camera == null) {
            camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
            camera.setInvisible(true);
            camera.setNoGravity(true);
        }
        Vec3 cible = position(secondes() - debutEtape - 0.05);
        double x = ancrage.x + 34.0;
        double y = ancrage.y + RAYON;
        double z = ancrage.z - 6.0;
        double dx = cible.x - x;
        double dy = cible.y - y;
        double dz = cible.z - z;
        float lacet = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float tangage = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        camera.moveTo(x, y - camera.getEyeHeight(), z, lacet, tangage);
        camera.yRotO = lacet;
        camera.xRotO = tangage;
        camera.setYHeadRot(lacet);
        camera.yHeadRotO = lacet;
        minecraft.setCameraEntity(camera);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLaBoucle(TickEvent.RenderTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || dansUneEtape) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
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

    /** Le film ne se joue jamais en pause ; à chaque tick, l'avion figé est mené sur sa boucle. */
    @SubscribeEvent
    public static void menerLAvion(TickEvent.ClientTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
            minecraft.setScreen(null);
        }
        minecraft.getToasts().clear();
        if (phase == Phase.TOURNAGE && ancrage != null) {
            double dans = secondes() - debutEtape;
            Quaternionf vers = orientation(cabre(dans));
            Vec3 ou = position(dans);
            auServeur(minecraft, () -> ForgeAxionApi.view(serveur).setKinematicTransform(
                    new Transform(ou, vers, new Vec3(1, 1, 1))));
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
                minecraft.player.getAbilities().flying = true;
                if (decorPret && depuis(4.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(60)) {
                    throw new IllegalStateException("l'avion est indisponible : " + dernierRefus);
                }
                minecraft.player.getAbilities().flying = true;
                auServeur(minecraft, () -> poserLAvion(minecraft));
                if (id >= 0 && depuis(3.0)) {
                    asseoir(minecraft);
                    passer(Phase.PLACE);
                }
            }
            case PLACE -> {
                if (placee && minecraft.player.getVehicle() != null && depuis(3.0)) {
                    minecraft.player.setYRot(0f);
                    minecraft.player.setXRot(0f);
                    minecraft.player.yRotO = 0f;
                    minecraft.player.xRotO = 0f;
                    minecraft.player.setYHeadRot(0f);
                    minecraft.player.yHeadRotO = 0f;
                    viderLesImages(dossier(minecraft).resolve("images"));
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, la boucle");
                    etape = Etape.COCKPIT;
                    debutEtape = 0;
                    // Du cockpit à l'horizon tenu (0) au cockpit solidaire (2) : deux fois F5.
                    KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
                    KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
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

    private static void viderLesImages(Path images) {
        if (!Files.isDirectory(images)) {
            return;
        }
        try (var fichiers = Files.newDirectoryStream(images, "f*.png")) {
            for (Path fichier : fichiers) {
                Files.delete(fichier);
            }
        } catch (IOException faute) {
            throw new java.io.UncheckedIOException(faute);
        }
    }

    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        // Des repères verticaux, de part et d'autre de la boucle, pour lire l'horizon et le roulis.
        for (int k = -6; k <= 6; k++) {
            for (int cote : new int[] {-1, 1}) {
                int x = cote * 26;
                int z = k * 9;
                for (int y = 0; y < 14; y++) {
                    level.setBlockAndUpdate(new BlockPos(x, SOL + y, z), (Math.floorMod(k, 3) == 0 ? Blocks.RED_WOOL
                            : Math.floorMod(k, 3) == 1 ? Blocks.BLUE_WOOL : Blocks.YELLOW_WOOL).defaultBlockState());
                }
            }
        }
        for (int z = -70; z <= 70; z++) {
            for (int x = -3; x <= 3; x++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(z, 6) < 3 ? Blocks.BLACK_CONCRETE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(8.5, SOL + 2.0, -50.5);
        decorPret = true;
    }

    private static void poserLAvion(Minecraft minecraft) {
        if (id >= 0) {
            return;
        }
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            Quaternionf q = orientation(0);
            serveur = AssembliesDeTest.poser(level, DEFINITION, PLACE, new float[] {q.x, q.y, q.z, q.w});
            ForgeAxionApi.view(serveur).freeze("axion:essai");
            id = serveur.getId();
        } catch (IllegalStateException pasEncore) {
            // La definition attend encore sa compilation : on repasse à l'image suivante.
            dernierRefus = pasEncore.getMessage();
        }
    }

    private static void asseoir(Minecraft minecraft) {
        placee = false;
        auServeur(minecraft, () -> {
            ServerPlayer joueur = minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
            ancrage = ForgeAxionApi.view(serveur).transform().position();
            joueur.getAbilities().flying = false;
            joueur.onUpdateAbilities();
            if (!joueur.startRiding(serveur)) {
                throw new IllegalStateException("le joueur n'a pas pu s'asseoir");
            }
            if (PASSAGER) {
                Zombie passager = EntityType.ZOMBIE.create(joueur.serverLevel());
                passager.moveTo(ancrage.x, ancrage.y, ancrage.z, 0f, 0f);
                passager.setNoAi(true);
                passager.setPersistenceRequired();
                passager.setCustomName(net.minecraft.network.chat.Component.literal("Passager"));
                passager.setCustomNameVisible(true);
                joueur.serverLevel().addFreshEntity(passager);
                if (!passager.startRiding(serveur)) {
                    throw new IllegalStateException("le passager n'a pas pu s'asseoir");
                }
            }
            placee = true;
        });
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = secondes();
        double dansEtape = secondes - debutEtape;
        if (dehors()) {
            filmerDeDehors(minecraft);
        }
        if (tournage.imageAttendue()) {
            double cabre = cabre(dansEtape);
            String valeurs = dehors()
                    ? String.format(Locale.ROOT, "avion : cabré %.0f°   ·   pilote penché de %.0f°", cabre % 360,
                            penchePilote)
                    : String.format(Locale.ROOT, "avion : cabré %.0f°   ·   roulis de la caméra %+.0f°", cabre % 360,
                            roulisVu);
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape < etape.duree) {
            return;
        }
        LOGGER.info("[film] fin de {} à {} s, à bord {}", etape, String.format(Locale.ROOT, "%.1f", secondes),
                minecraft.player.getVehicle() != null);
        if (etape == Etape.TENU) {
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
            return;
        }
        etape = Etape.values()[etape.ordinal() + 1];
        debutEtape = secondes;
        vueAvant = null;
        switch (etape) {
            // Du cockpit solidaire (2) à la poursuite solidaire (3).
            case POURSUITE -> KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
            case DEHORS -> filmerDeDehors(minecraft);
            // De dehors, retour au joueur ; la vue de la poursuite (3) passe au cockpit à l'horizon tenu (0).
            case TENU -> {
                minecraft.setCameraEntity(minecraft.player);
                KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
            }
            default -> { }
        }
    }

    private static String legende() {
        return switch (etape) {
            case COCKPIT -> "Cockpit solidaire : la boucle, au-delà de la verticale, sur le dos, et retour";
            case POURSUITE -> "Poursuite solidaire : la caméra tourne avec l'avion tout au long de la boucle";
            case DEHORS -> "Vu de dehors : le pilote reste assis dans son siège, nom droit, de la verticale au dos";
            case TENU -> "Cockpit à l'horizon tenu : le monde reste droit, l'avion fait sa boucle";
        };
    }

    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        for (Etape quelle : new Etape[] {Etape.COCKPIT, Etape.POURSUITE, Etape.TENU}) {
            Releve r = RELEVES.get(quelle);
            if (r == null || r.images < 100) {
                return quelle + " : pas assez d'images jugées";
            }
            if (r.ecartCamera > 0.5) {
                faute.append(String.format(Locale.ROOT,
                        "%s : l'orientation de la caméra s'écarte de la matrice de vue de %.2f° ; ", quelle,
                        r.ecartCamera));
            }
        }
        Releve cockpit = RELEVES.get(Etape.COCKPIT);
        if (cockpit.roulisSiege > 1.0) {
            faute.append(String.format(Locale.ROOT, "COCKPIT : la tête n'est pas droite dans le siège (%.1f°) ; ",
                    cockpit.roulisSiege));
        }
        if (cockpit.visee > 2.0) {
            faute.append(String.format(Locale.ROOT, "COCKPIT : visée à %.1f° du centre ; ", cockpit.visee));
        }
        if (cockpit.renverse < 150 || cockpit.saut > 20.0) {
            faute.append(String.format(Locale.ROOT, "COCKPIT : vue renversée de %.0f° au plus, saut %.0f° ; ",
                    cockpit.renverse, cockpit.saut));
        }
        Releve poursuite = RELEVES.get(Etape.POURSUITE);
        if (poursuite.renverse < 150 || poursuite.saut > 20.0) {
            faute.append(String.format(Locale.ROOT, "POURSUITE : vue renversée de %.0f° au plus, saut %.0f° ; ",
                    poursuite.renverse, poursuite.saut));
        }
        Releve dehors = RELEVES.get(Etape.DEHORS);
        if (dehors == null || dehors.dessins < 100 || dehors.noms < 100) {
            return "DEHORS : le pilote n'a pas été dessiné";
        }
        if (dehors.penche < 150) {
            faute.append(String.format(Locale.ROOT, "DEHORS : le pilote n'a penché que de %.0f° ; ", dehors.penche));
        }
        // Le nom droit : sa rotation est celle d'avant à 10⁻³ près, son déplacement au centimètre ; la matrice rendue après
        // le pilote, à 10⁻³ près.
        if (dehors.ecartNomRotation > 1e-3 || dehors.ecartNom > 0.01 || dehors.ecartPost > 1e-3) {
            faute.append(String.format(Locale.ROOT,
                    "DEHORS : nom (rotation %.5f, déplacement %.4f) ou matrice rendue (%.5f) faux ; ",
                    dehors.ecartNomRotation, dehors.ecartNom, dehors.ecartPost));
        }
        Releve tenu = RELEVES.get(Etape.TENU);
        if (tenu.roulisMonde > 0.5 || tenu.renverse > 91.0) {
            faute.append(String.format(Locale.ROOT, "TENU : horizon non tenu (penché de %.1f°, renversé de %.0f°) ; ",
                    tenu.roulisMonde, tenu.renverse));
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
        StringBuilder releves = new StringBuilder();
        RELEVES.forEach((quelle, r) -> releves.append(String.format(Locale.ROOT,
                "%s\"%s\": {\"images\": %d, \"roulis_siege_max\": %.2f, \"roulis_monde_max\": %.2f,"
                        + " \"renverse_max\": %.1f, \"visee_max\": %.2f, \"saut_max\": %.2f,"
                        + " \"ecart_camera_max\": %.3f, \"ecart_haut\": %.3f, \"ecart_gauche\": %.3f,"
                        + " \"ecart_avant\": %.3f, \"images_ecartees\": %d, \"premiere_ecartee_s\": %.2f,"
                        + " \"roulis_a_la_premiere\": %.1f, \"dessins\": %d, \"noms\": %d,"
                        + " \"penche_max\": %.1f, \"ecart_nom\": %.6f, \"ecart_nom_rotation\": %.6f, \"ecart_post\": %.6f}",
                releves.length() == 0 ? "" : ", ", quelle, r.images, r.roulisSiege, r.roulisMonde, r.renverse, r.visee,
                r.saut, r.ecartCamera, r.ecartHaut, r.ecartGauche, r.ecartAvant, r.ecartees, r.premiereEcartee,
                r.rouliEcartee, r.dessins, r.noms, r.penche, r.ecartNom, r.ecartNomRotation, r.ecartPost)));
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"etapes\": {%s}}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('\\', '/').replace('"', '\'') + "\"", releves);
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
