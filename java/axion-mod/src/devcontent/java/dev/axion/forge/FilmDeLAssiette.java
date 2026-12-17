package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.assembly.Transform;
import dev.axion.definition.Seating;
import dev.axion.forge.client.OccupantRender;
import dev.axion.seat.Gaze;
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
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.client.event.RenderNameTagEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film et l'essai de la vue solidaire (ADR-209, tranche 1) : un buggy figé en l'air, penché, que le film mène.
 * D'abord à l'horizon tenu, puis en vue solidaire ; le joueur tourne la tête à la souris ({@code Entity.turn}, comme
 * {@code MouseHandler}) ; le buggy fait un tonneau, une boucle, se dresse à la verticale ; la poursuite solidaire ; et
 * enfin le réglage {@code camera.level_horizon}, écrit dans {@code axion-client.toml}. Entre la poursuite et le réglage, vu
 * de dehors (tranche 2, D3), le pilote penche avec le buggy, tonneau et boucle.
 *
 * <p>Le film se juge sur la matrice de vue de chaque image : le roulis de la caméra dans le repère du siège et dans
 * celui du monde, l'écart entre le centre de l'écran et la visée du joueur, le saut d'une image à l'autre, la dérive du
 * regard sans souris. Vu de dehors, il se juge sur le dessin du pilote : l'inclinaison posée, le nom remis droit au-dessus
 * de la tête penchée, la matrice rendue après ; puis le pilote prend ses poses (tranches 3 et 4), jugées sur la hauteur de
 * sa monture et les bras de son modèle en {@code ride}. Il écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=assiette} ; le
 * lancement Gradle {@code runFilmAssiette} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLAssiette {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "assiette".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-assiette";
    private static final String DEFINITION = "axion:test/vehicule_assiette";
    private static final int SOL = -60;
    private static final Vec3 PLACE = new Vec3(0.5, SOL + 3.0, 0.5);
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);
    private static final double ROULIS = 25.0;
    private static final double CABRE = 8.0;
    /** Le début de chaque étape, que ses mesures laissent : la vue et l'interpolation s'y raccordent. */
    private static final double RACCORD_S = 0.7;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PLACE, TOURNAGE, FIN }

    private enum Etape {
        TENU(2.5), SOLIDAIRE(2.5), REGARD(4.5), TONNEAU(6.0), BOUCLE(6.0), VERTICALE(4.0), POURSUITE(6.0),
        DEHORS_TONNEAU(7.5), DEHORS_BOUCLE(7.5), DEHORS_POSES(11.0), REGLAGE(3.5);

        final double duree;

        Etape(double duree) {
            this.duree = duree;
        }
    }

    /** Ce que les images d'une étape ont montré. */
    private static final class Releve {
        double roulisSiege;
        double roulisMonde;
        double roulisSiegeMin = 1e9;
        double roulisMondeMin = 1e9;
        double visee;
        double saut;
        double derive;
        double teteDebut = Double.NaN;
        double teteFin = Double.NaN;
        int images;
        /** Vu de dehors : les dessins du pilote, son inclinaison la plus forte, et les écarts du nom et de la matrice. */
        int dessins;
        int noms;
        double penche;
        double ecartNom;
        double ecartPost;
        /** Les poses vues prises, par rang, et les dessins en {@code ride} dont les bras étaient au guidon. */
        int posesVues;
        int ridesVus;
        int ridesAuGuidon;
    }

    /** Les poses du pilote, dans l'ordre de la definition, et l'instant de l'étape où chacune se prend. */
    private static final String[] POSES = {"assis", "assis, buste penché de 20°", "pilote (ride), buste à 25°",
        "debout, buste à 10°"};
    private static final double[] DEBUT_POSE = {0.0, 2.5, 5.0, 8.0};
    private static int poseVoulue;
    private static int posePosee = -1;

    /** Ce que {@code Pre} a vu du dessin du pilote, avant qu'AXION ne le penche. */
    private static Matrix4f matriceAvant;
    private static Vector3f nomAttendu;
    private static double penchePilote;
    /** La caméra de dehors : une entité du client seul, qui n'est pas au monde. */
    private static ArmorStand camera;

    private static final Map<Etape, Releve> RELEVES = new EnumMap<>(Etape.class);
    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean placee;
    private static volatile RuntimeException fauteServeur;
    private static volatile int id = -1;
    private static volatile AxionEntity serveur;
    private static volatile Vec3 ancrage;
    private static Etape etape = Etape.TENU;
    private static double debutEtape;
    private static Tournage tournage;
    private static Quaternionf vueAvant;
    private static float[] teteDebut;
    /** Ce que la souris a tourné depuis le début de l'étape, à droite puis vers le haut, en degrés. */
    private static double sourisDroite;
    private static double sourisHaut;
    private static double roulisVu;

    private FilmDeLAssiette() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    private static double secondes() {
        return (System.nanoTime() - tournage.debut()) / 1e9;
    }

    /** La souris, juste avant que l'image ne se prépare, comme {@code MouseHandler.turnPlayer}. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void sourisDeLAssiette(TickEvent.RenderTickEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!ACTIF || event.phase != TickEvent.Phase.START || phase != Phase.TOURNAGE || minecraft.player == null) {
            return;
        }
        if (minecraft.mouseHandler.isMouseGrabbed()) {
            minecraft.mouseHandler.releaseMouse();
        }
        double dans = secondes() - debutEtape;
        double droite = 0;
        double haut = 0;
        if (etape == Etape.REGARD) {
            // À droite de 70° et retour, puis en haut de 35° et retour.
            droite = 70 * aller(dans, 0.4, 1.3) * (1 - aller(dans, 1.8, 2.6));
            haut = 35 * aller(dans, 2.8, 3.4) * (1 - aller(dans, 3.7, 4.3));
        } else if (etape == Etape.VERTICALE) {
            haut = 40 * aller(dans, 1.8, 3.0);
        } else if (etape == Etape.REGLAGE) {
            // La tête, restée levée, redescend vers le buggy.
            haut = -40 * aller(dans, 0.0, 0.8);
        }
        double dx = droite - sourisDroite;
        double dy = haut - sourisHaut;
        sourisDroite = droite;
        sourisHaut = haut;
        if (dx != 0 || dy != 0) {
            minecraft.player.turn(dx / 0.15, -dy / 0.15);
        }
    }

    /** Ce que l'image montre, à sa matrice de vue. */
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
        // Pour le sous-titre : positif à droite, comme celui du buggy, et juste au-delà de 90°.
        roulisVu = Math.toDegrees(Math.atan2(-droite.y, monde.transform(new Vector3f(0f, 1f, 0f)).y));
        double saut = vueAvant == null ? 0 : Math.toDegrees(2 * Math.acos(Math.min(1, Math.abs(vueAvant.dot(monde)))));
        vueAvant = new Quaternionf(monde);
        double dans = secondes() - debutEtape;
        // Le réglage du joueur se relit au plus une fois par seconde.
        if (dans < (etape == Etape.REGLAGE ? RACCORD_S + 1.2 : RACCORD_S)) {
            return;
        }
        Releve releve = RELEVES.computeIfAbsent(etape, e -> new Releve());
        releve.images++;
        releve.roulisSiege = Math.max(releve.roulisSiege, Math.abs(roulisSiege));
        releve.roulisMonde = Math.max(releve.roulisMonde, Math.abs(roulisMonde));
        releve.roulisSiegeMin = Math.min(releve.roulisSiegeMin, Math.abs(roulisSiege));
        releve.roulisMondeMin = Math.min(releve.roulisMondeMin, Math.abs(roulisMonde));
        releve.saut = Math.max(releve.saut, saut);
        Vec3 vise = minecraft.player.getViewVector(partiel);
        releve.visee = Math.max(releve.visee, Math.toDegrees(Math.acos(Math.max(-1, Math.min(1,
                avant.x * vise.x + avant.y * vise.y + avant.z * vise.z)))));
        Gaze regard = Gaze.seen(minecraft.player.getYRot(), minecraft.player.getXRot(), q);
        float[] tete = {(float) Math.toDegrees(regard.yawRadians()), (float) Math.toDegrees(regard.pitchRadians())};
        if (teteDebut == null) {
            teteDebut = tete;
            releve.teteDebut = tete[1];
        }
        releve.teteFin = tete[1];
        releve.derive = Math.max(releve.derive, Math.max(Math.abs(tete[0] - teteDebut[0]),
                Math.abs(tete[1] - teteDebut[1])));
    }

    private static boolean dehors() {
        return etape == Etape.DEHORS_TONNEAU || etape == Etape.DEHORS_BOUCLE || etape == Etape.DEHORS_POSES;
    }

    /** Le pilote dans ses poses : la pose dessinée est celle que la variable dit, les bras de {@code ride} au guidon. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void posesDuPilote(RenderLivingEvent.Post<?, ?> event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!ACTIF || phase != Phase.TOURNAGE || etape != Etape.DEHORS_POSES || event.getEntity() != minecraft.player
                || !(minecraft.player.getVehicle() instanceof AxionEntity vehicule)
                || secondes() - debutEtape < DEBUT_POSE[poseVoulue] + 1.0) {
            return;
        }
        Seating.Occupant pris = vehicule.occupantOf(minecraft.player);
        Releve releve = RELEVES.computeIfAbsent(etape, e -> new Releve());
        if (pris.poses().indexOf(new Seating.Choice(pris.pose(), pris.lean())) == poseVoulue) {
            releve.posesVues |= 1 << poseVoulue;
        }
        if (pris.pose() == Seating.Pose.RIDE && event.getRenderer().getModel() instanceof HumanoidModel<?> modele) {
            releve.ridesVus++;
            if (Math.abs(modele.rightArm.xRot - OccupantRender.RIDE_ARM_PITCH) < 1e-4f
                    && Math.abs(modele.leftLeg.yRot + OccupantRender.RIDE_LEG_YAW) < 1e-4f) {
                releve.ridesAuGuidon++;
            }
        }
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
        Matrix4f ici = new Matrix4f(matriceAvant).invert().mul(event.getPoseStack().last().pose());
        Matrix4f attendue = new Matrix4f().translation(nomAttendu);
        double ecart = 0;
        for (int c = 0; c < 4; c++) {
            for (int l = 0; l < 4; l++) {
                ecart = Math.max(ecart, Math.abs(ici.get(c, l) - attendue.get(c, l)));
            }
        }
        Releve releve = RELEVES.computeIfAbsent(etape, e -> new Releve());
        releve.noms++;
        releve.ecartNom = Math.max(releve.ecartNom, ecart);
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

    /** Pose la caméra de dehors en {@code (x, y, z)}, l'œil vers le buggy. */
    private static void filmerDeDehors(Minecraft minecraft, double x, double y, double z) {
        if (camera == null) {
            camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
            camera.setInvisible(true);
            camera.setNoGravity(true);
        }
        double oeil = camera.getEyeHeight();
        double dx = ancrage.x - x;
        double dy = ancrage.y + 0.6 - y;
        double dz = ancrage.z - z;
        float lacet = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float tangage = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        camera.moveTo(x, y - oeil, z, lacet, tangage);
        camera.yRotO = lacet;
        camera.xRotO = tangage;
        camera.setYHeadRot(lacet);
        camera.yHeadRotO = lacet;
        minecraft.setCameraEntity(camera);
        // Le regard du pilote, droit dans son siège : sa tête suit son corps.
        minecraft.player.setXRot(0f);
        minecraft.player.xRotO = 0f;
    }

    private static double aller(double temps, double debut, double fin) {
        double part = Math.max(0, Math.min(1, (temps - debut) / (fin - debut)));
        return part * part * (3 - 2 * part);
    }

    /** L'assiette que le buggy a à cet instant de cette étape : {@code {cabré, roulis}}, en degrés. */
    private static double[] assiette(Etape quelle, double dans) {
        return switch (quelle) {
            case TONNEAU -> new double[] {CABRE, ROULIS + 360 * aller(dans, 0.8, 5.5)};
            case BOUCLE -> new double[] {CABRE + 360 * aller(dans, 0.8, 5.5), ROULIS};
            case VERTICALE -> new double[] {CABRE + (90 - CABRE) * aller(dans, 0.0, 1.5),
                ROULIS * (1 - aller(dans, 0.0, 1.5))};
            case POURSUITE -> new double[] {0, 360 * aller(dans, 1.0, 5.5)};
            case DEHORS_TONNEAU -> new double[] {CABRE, ROULIS + 360 * aller(dans, 1.2, 6.8)};
            case DEHORS_BOUCLE -> new double[] {CABRE + 360 * aller(dans, 1.2, 6.8), ROULIS};
            case DEHORS_POSES -> new double[] {CABRE, ROULIS};
            default -> new double[] {CABRE, ROULIS};
        };
    }

    /** Un buggy dont l'avant regarde vers +Z, cabré puis penché à droite. */
    private static Quaternionf orientation(double cabre, double roulis) {
        return new Quaternionf().rotationY((float) Math.PI).rotateX((float) Math.toRadians(cabre))
                .rotateZ((float) Math.toRadians(-roulis));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLAssiette(TickEvent.RenderTickEvent event) {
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

    /** Le film ne se joue jamais en pause ; à chaque tick, le buggy figé est mené à son assiette. */
    @SubscribeEvent
    public static void menerLeBuggy(TickEvent.ClientTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
            minecraft.setScreen(null);
        }
        minecraft.getToasts().clear();
        if (phase == Phase.TOURNAGE && ancrage != null) {
            double[] angles = assiette(etape, secondes() - debutEtape);
            Quaternionf vers = orientation(angles[0], angles[1]);
            auServeur(minecraft, () -> ForgeAxionApi.view(serveur).setKinematicTransform(
                    new Transform(ancrage, vers, new Vec3(1, 1, 1))));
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
                    // Un essai interrompu peut avoir laissé l'horizon tenu.
                    regler(false);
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
                    throw new IllegalStateException("le buggy est indisponible : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                auServeur(minecraft, () -> poserLeBuggy(minecraft));
                if (id >= 0 && depuis(3.0)) {
                    asseoir(minecraft);
                    passer(Phase.PLACE);
                }
            }
            case PLACE -> {
                if (placee && minecraft.player.getVehicle() != null && depuis(3.0)) {
                    // Droit devant : le regard de départ.
                    minecraft.player.setYRot(0f);
                    minecraft.player.setXRot(0f);
                    minecraft.player.yRotO = 0f;
                    minecraft.player.xRotO = 0f;
                    minecraft.player.setYHeadRot(0f);
                    minecraft.player.yHeadRotO = 0f;
                    viderLesImages(dossier(minecraft).resolve("images"));
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, vue solidaire");
                    etape = Etape.TENU;
                    debutEtape = 0;
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    /** Le monde d'un essai précédent : ses buggys figés s'y superposeraient à celui-ci. */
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

    /** Les images d'un essai précédent : le tournage ne les écrase pas. */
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
        // Des repères verticaux, pour lire le roulis : des mâts de couleur en cercle, et une allée devant.
        for (int k = 0; k < 12; k++) {
            double angle = k * Math.PI / 6;
            int x = (int) Math.round(14 * Math.sin(angle));
            int z = (int) Math.round(14 * Math.cos(angle));
            for (int y = 0; y < 8; y++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL + y, z), (k % 3 == 0 ? Blocks.RED_WOOL
                        : k % 3 == 1 ? Blocks.BLUE_WOOL : Blocks.YELLOW_WOOL).defaultBlockState());
            }
        }
        for (int z = -12; z <= 40; z++) {
            for (int x = -2; x <= 2; x++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(z, 4) < 2 ? Blocks.BLACK_CONCRETE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(6.5, SOL + 2.0, 0.5);
        decorPret = true;
    }

    private static void poserLeBuggy(Minecraft minecraft) {
        if (id >= 0) {
            return;
        }
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            Quaternionf q = orientation(CABRE, ROULIS);
            serveur = AssembliesDeTest.poser(level, DEFINITION, PLACE, new float[] {q.x, q.y, q.z, q.w});
            ForgeAxionApi.view(serveur).freeze("axion:essai");
            id = serveur.getId();
        } catch (IllegalStateException pasEncore) {
            // La definition attend encore sa compilation : on repasse à l'image suivante.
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
            placee = true;
        });
    }

    /** Au serveur, la variable du pilote, comme la commande liée la poserait. */
    private static void poserLaPose(Minecraft minecraft, int rang) {
        poseVoulue = rang;
        if (posePosee == rang) {
            return;
        }
        posePosee = rang;
        auServeur(minecraft, () -> {
            var variables = serveur.variables();
            variables.set(variables.declared().indexOf("posture"), serveur.seatOf(
                    minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0)), rang, "film");
        });
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = secondes();
        double dansEtape = secondes - debutEtape;
        if (etape == Etape.DEHORS_POSES) {
            int rang = 0;
            while (rang + 1 < DEBUT_POSE.length && dansEtape >= DEBUT_POSE[rang + 1]) {
                rang++;
            }
            poserLaPose(minecraft, rang);
        }
        if (tournage.imageAttendue()) {
            double[] angles = assiette(etape, dansEtape);
            String valeurs = etape == Etape.DEHORS_POSES
                    ? String.format(Locale.ROOT, "pose %d/4 : %s   ·   buggy penché de %.0f°", poseVoulue + 1,
                            POSES[poseVoulue], ROULIS)
                    : dehors()
                    ? String.format(Locale.ROOT, "buggy : cabré %.0f°, roulis %.0f°   ·   pilote penché de %.0f°",
                            ((angles[0] + 180) % 360) - 180, ((angles[1] + 180) % 360) - 180, penchePilote)
                    : String.format(Locale.ROOT,
                            "buggy : cabré %.0f°, roulis %.0f°   ·   roulis de la caméra %+.0f°",
                            angles[0], ((angles[1] + 180) % 360) - 180, roulisVu);
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape < etape.duree) {
            return;
        }
        LOGGER.info("[film] fin de {} à {} s, à bord {}", etape, String.format(Locale.ROOT, "%.1f", secondes),
                minecraft.player.getVehicle() != null);
        if (etape == Etape.REGLAGE) {
            regler(false);
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
            return;
        }
        etape = Etape.values()[etape.ordinal() + 1];
        debutEtape = secondes;
        teteDebut = null;
        sourisDroite = 0;
        sourisHaut = 0;
        switch (etape) {
            // F5 : de la vue à l'horizon tenu au cockpit solidaire, puis à la poursuite solidaire.
            case SOLIDAIRE, POURSUITE -> KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
            // De dehors : derrière le buggy pour le tonneau, à son flanc pour la boucle. Le buggy regarde vers +Z.
            case DEHORS_TONNEAU -> filmerDeDehors(minecraft, ancrage.x + 1.2, ancrage.y + 1.6, ancrage.z - 4.2);
            case DEHORS_BOUCLE -> filmerDeDehors(minecraft, ancrage.x + 4.6, ancrage.y + 1.0, ancrage.z + 0.6);
            // Les poses, de trois quarts avant, le pilote penché avec le buggy.
            case DEHORS_POSES -> filmerDeDehors(minecraft, ancrage.x + 3.2, ancrage.y + 1.2, ancrage.z + 3.0);
            // Deux fois : retour au cockpit solidaire, que le réglage du joueur tient à l'horizon.
            case REGLAGE -> {
                poserLaPose(minecraft, 0);
                minecraft.setCameraEntity(minecraft.player);
                KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
                KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
                regler(true);
            }
            default -> { }
        }
    }

    /** Écrit {@code camera.level_horizon} dans la configuration du client, comme le joueur le ferait. */
    private static void regler(boolean tenu) {
        Path fichier = FMLPaths.CONFIGDIR.get().resolve("axion-client.toml");
        try {
            String texte = Files.exists(fichier) ? Files.readString(fichier, StandardCharsets.UTF_8) : "";
            String regle = texte.contains("level_horizon = ")
                    ? texte.replace("level_horizon = " + !tenu, "level_horizon = " + tenu)
                    : texte + "\n[camera]\nlevel_horizon = " + tenu + "\n";
            Files.writeString(fichier, regle, StandardCharsets.UTF_8);
        } catch (IOException faute) {
            throw new java.io.UncheckedIOException(faute);
        }
    }

    private static String legende() {
        return switch (etape) {
            case TENU -> "Vue à l'horizon tenu (défaut) : le buggy penche, le monde reste droit";
            case SOLIDAIRE -> "F5, vue solidaire (attitude: attached) : la tête du pilote penche avec le buggy";
            case REGARD -> "Souris : le regard tourne dans le repère du siège";
            case TONNEAU -> "Tonneau : la vue suit, continue";
            case BOUCLE -> "Boucle : continue au-delà de la verticale";
            case VERTICALE -> "Dressé à la verticale : la souris lève encore la tête";
            case POURSUITE -> "Poursuite solidaire : la caméra tourne avec le buggy";
            case DEHORS_TONNEAU -> "Vu de dehors, tonneau : le pilote penche avec son siège, son nom reste droit";
            case DEHORS_BOUCLE -> "Vu de dehors, boucle : le pilote reste assis, au-delà de la verticale";
            case DEHORS_POSES -> "Les poses du siège, au choix du joueur : assis, buste penché, pilote, debout";
            case REGLAGE -> "Réglage du joueur camera.level_horizon : l'horizon redevient tenu";
        };
    }

    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        Releve poses = RELEVES.get(Etape.DEHORS_POSES);
        if (poses == null || poses.posesVues != 0b1111 || poses.ridesVus < 10 || poses.ridesAuGuidon != poses.ridesVus) {
            faute.append(String.format(Locale.ROOT, "DEHORS_POSES : poses vues %s, ride %d dont %d au guidon ; ",
                    poses == null ? "aucune" : Integer.toBinaryString(poses.posesVues),
                    poses == null ? 0 : poses.ridesVus, poses == null ? 0 : poses.ridesAuGuidon));
        }
        for (Etape quelle : new Etape[] {Etape.DEHORS_TONNEAU, Etape.DEHORS_BOUCLE}) {
            Releve r = RELEVES.get(quelle);
            if (r == null || r.dessins < 10 || r.noms < 10) {
                return quelle + " : le pilote n'a pas été dessiné";
            }
            // Échantillonnée image par image, l'inclinaison passe au plus près du demi-tour sans toujours l'atteindre.
            if (r.penche < 150) {
                faute.append(String.format(Locale.ROOT, "%s : le pilote n'a penché que de %.0f° ; ", quelle, r.penche));
            }
            if (r.ecartNom > 1e-3 || r.ecartPost > 1e-3) {
                faute.append(String.format(Locale.ROOT, "%s : nom (%.4f) ou matrice rendue (%.4f) faux ; ", quelle,
                        r.ecartNom, r.ecartPost));
            }
        }
        for (Etape quelle : Etape.values()) {
            if (quelle == Etape.DEHORS_TONNEAU || quelle == Etape.DEHORS_BOUCLE || quelle == Etape.DEHORS_POSES) {
                continue;
            }
            Releve r = RELEVES.get(quelle);
            if (r == null || r.images < 10) {
                return quelle + " : pas d'images jugées";
            }
            // La visée reste au centre de l'écran en vue cockpit.
            if (quelle != Etape.POURSUITE && r.visee > 2.0) {
                faute.append(String.format(Locale.ROOT, "%s : visée à %.1f° du centre ; ", quelle, r.visee));
            }
            if (r.saut > 20.0) {
                faute.append(String.format(Locale.ROOT, "%s : la vue saute de %.0f° ; ", quelle, r.saut));
            }
        }
        for (Etape tenue : new Etape[] {Etape.TENU, Etape.REGLAGE}) {
            Releve r = RELEVES.get(tenue);
            if (r.roulisMonde > 0.5 || r.roulisSiegeMin < 15) {
                faute.append(String.format(Locale.ROOT, "%s : horizon non tenu (monde %.1f°, siège %.1f°) ; ", tenue,
                        r.roulisMonde, r.roulisSiegeMin));
            }
        }
        for (Etape solidaire : new Etape[] {Etape.SOLIDAIRE, Etape.REGARD, Etape.TONNEAU, Etape.BOUCLE,
                Etape.VERTICALE}) {
            Releve r = RELEVES.get(solidaire);
            if (r.roulisSiege > 1.0) {
                faute.append(String.format(Locale.ROOT, "%s : la tête n'est pas droite dans le siège (%.1f°) ; ",
                        solidaire, r.roulisSiege));
            }
        }
        if (RELEVES.get(Etape.SOLIDAIRE).roulisMondeMin < 15) {
            faute.append("SOLIDAIRE : pas de roulis à l'écran ; ");
        }
        for (Etape libre : new Etape[] {Etape.SOLIDAIRE, Etape.TONNEAU, Etape.BOUCLE}) {
            if (RELEVES.get(libre).derive > 1.0) {
                faute.append(String.format(Locale.ROOT, "%s : le regard dérive de %.1f° ; ", libre,
                        RELEVES.get(libre).derive));
            }
        }
        Releve dresse = RELEVES.get(Etape.VERTICALE);
        if (dresse.teteFin - dresse.teteDebut < 30) {
            faute.append(String.format(Locale.ROOT, "VERTICALE : la tête ne s'est levée que de %.1f° ; ",
                    dresse.teteFin - dresse.teteDebut));
        }
        Releve dehors = RELEVES.get(Etape.POURSUITE);
        if (dehors.roulisMonde < 60 || dehors.roulisSiege > 30) {
            faute.append(String.format(Locale.ROOT, "POURSUITE : elle ne suit pas (monde %.0f°, siège %.0f°) ; ",
                    dehors.roulisMonde, dehors.roulisSiege));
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
                "%s\"%s\": {\"images\": %d, \"roulis_siege_max\": %.2f, \"roulis_siege_min\": %.2f,"
                        + " \"roulis_monde_max\": %.2f, \"roulis_monde_min\": %.2f, \"visee_max\": %.2f,"
                        + " \"saut_max\": %.2f, \"derive_max\": %.2f, \"tete_debut\": %.2f, \"tete_fin\": %.2f,"
                        + " \"dessins\": %d, \"noms\": %d, \"penche_max\": %.1f, \"ecart_nom\": %.6f,"
                        + " \"ecart_post\": %.6f, \"poses_vues\": %d, \"rides\": %d, \"rides_au_guidon\": %d}",
                releves.length() == 0 ? "" : ", ", quelle, r.images, r.roulisSiege, r.roulisSiegeMin, r.roulisMonde,
                r.roulisMondeMin, r.visee, r.saut, r.derive, r.teteDebut, r.teteFin, r.dessins, r.noms, r.penche,
                r.ecartNom, r.ecartPost, r.posesVues, r.ridesVus, r.ridesAuGuidon)));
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
