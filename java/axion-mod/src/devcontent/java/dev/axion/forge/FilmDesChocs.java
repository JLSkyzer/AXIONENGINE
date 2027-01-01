package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.physics.BodyStateFlags;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film des chocs de M6 (CDC 14.14, vision V7) : cinq véhicules identiques lancés au même instant contre un mur à 4, 8, 12, 16 et
 * 20 m/s, puis chaque avant vu de près à côté d'un véhicule intact ; le même choc répété trois fois ; un véhicule contre une
 * glissière.
 *
 * <p>Les voies, le mur, l'élan et la caméra se règlent sur l'emprise du véhicule posé ({@link Cotes}) : la même scène vaut pour un
 * buggy de 3 m et pour une berline de 8 m. {@code runFilmChocs} prend la voiture locale quand elle est là, le buggy d'exemple sinon.
 *
 * <p>Le film se juge sur ce qui se passe : chaque véhicule lancé porte le drapeau de déformation, l'intact non ; le creux tenu par
 * le rendu croît avec la vitesse ; le GPU lit ce que le miroir du CPU lit. La profondeur se juge à l'image, et se mesure sans jeu
 * ({@code crates/ax-ffi/tests/choc_de_reference.rs}). Il écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=chocs} ; le lancement Gradle {@code runFilmChocs} la pose.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesChocs {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "chocs".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-chocs";
    private static final String VEHICULE = System.getProperty("axion.film.definition", "axion:example/buggy");
    private static final String GLISSIERE = "axion:example/barrier";
    /** {@code -PfilmCourt} : le choc et son jugement seuls, pour une mise au point. */
    private static final boolean COURT = Boolean.getBoolean("axion.film.court");

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);
    private static final double TICK_S = 0.05;

    /** Les vitesses de 14.14, en m/s ; la première voie garde un véhicule intact, pour comparer. */
    private static final float[] VITESSES = {0f, 4f, 8f, 12f, 16f, 20f};
    /** La face du mur : l'avant regarde vers -Z. */
    private static final double MUR_Z = 0.0;
    /** Tous partent pour toucher le mur au même instant, tant de secondes après le départ. */
    private static final double ELAN_S = 1.5;
    /** La voie du choc répété, à 12 m/s. */
    private static final int REPETE = 3;
    /** Ce que le véhicule recule en un temps d'élan refait : assez pour reprendre 12 m/s et toucher le mur dans le plan. */
    private static final double ELAN_REFAIT = 12.0;
    /** Un creux qui se voit sans le chercher, en mètres (14.14). */
    private static final double CREUX_VISIBLE = 0.03;

    private enum Phase { TITRE, CREATION, MONDE, MESURE, DECOR, POSE, TOURNAGE, FIN }

    /**
     * Les cotes de la scène, tirées de l'emprise du véhicule intact posé à l'identité.
     *
     * @param nez de sa position à son avant, sur -Z
     * @param largeur de l'emprise, sur X
     * @param hauteur de l'emprise, sur Y
     */
    private record Cotes(double nez, double largeur, double hauteur) {
        /** D'une voie à la suivante : la caméra passe entre deux véhicules. */
        double ecart() {
            return Math.max(6.0, Math.ceil(largeur * 3.0));
        }

        /** L'échelle de la scène, 1 pour le buggy d'exemple. */
        double echelle() {
            return ecart() / 6.0;
        }

        /** Le rayon des vues de près : l'avant entier tient dans l'image. */
        double rayon() {
            return Math.max(1.9, 0.3 + 0.95 * largeur);
        }

        /** Le milieu de l'avant, au-dessus du sol. */
        double hauteurDuNez() {
            return Math.max(0.5, 0.36 * hauteur);
        }

        /** Le recul après un choc : la caméra tient entre l'avant et le mur. */
        double recul() {
            return Math.max(3.0, rayon() + 1.0);
        }

        double milieuDesVoies() {
            return (VITESSES.length - 1) * ecart() / 2.0;
        }

        int glissiereX() {
            return (int) ((VITESSES.length - 1) * ecart() + 3.0 * ecart());
        }
    }

    /** Les plans du film, dans l'ordre. */
    private enum Plan {
        ELAN(3.6, "Cinq véhicules identiques, le même mur : 4, 8, 12, 16 et 20 m/s, soit 14, 29, 43, 58 et 72 km/h"),
        RECUL(1.6, "Ils reculent : ce que le choc a laissé ne part pas"),
        PRES_0(4.0, "Intact, pour comparer"),
        PRES_1(2.5, "Après le choc à 4 m/s, 14 km/h"),
        PRES_2(2.5, "Après le choc à 8 m/s, 29 km/h"),
        PRES_3(3.0, "Après le choc à 12 m/s, 43 km/h"),
        PRES_4(3.0, "Après le choc à 16 m/s, 58 km/h"),
        PRES_5(5.0, "Après le choc à 20 m/s, 72 km/h"),
        ENCORE_1(3.4, "Le même véhicule, un deuxième choc à 12 m/s au même endroit"),
        ENCORE_2(3.4, "Un troisième : le creux s'ajoute, puis sature"),
        REPETE_PRES(4.0, "Après trois chocs à 12 m/s, 43 km/h"),
        GLISSIERE_CHOC(3.2, "Une glissière fixée au sol, percutée à 12 m/s"),
        GLISSIERE_PRES(3.5, "La glissière se plie elle aussi");

        final double duree;
        final String legende;

        Plan(double duree, String legende) {
            this.duree = duree;
            this.legende = legende;
        }

        /** Le champ de vision, en degrés : serré de près, pour que les dégâts remplissent l'image. */
        int champ() {
            return switch (this) {
                case ELAN, RECUL -> 60;
                case ENCORE_1, ENCORE_2, GLISSIERE_CHOC, GLISSIERE_PRES -> 55;
                default -> 42;
            };
        }
    }

    /** Un véhicule lancé : son entité au serveur, et où il part. */
    private static final class Voie {
        final double x;
        final float vitesse;
        volatile AxionEntity serveur;
        volatile int id = -1;

        Voie(double x, float vitesse) {
            this.x = x;
            this.vitesse = vitesse;
        }

        double departZ() {
            return MUR_Z + cotes.nez() + (vitesse == 0f ? cotes.recul() : vitesse * ELAN_S);
        }
    }

    private static final List<Voie> VOIES = new ArrayList<>();
    /** Le véhicule qui se mesure, loin derrière la scène ; il disparaît avant qu'elle ne se pose. */
    private static volatile AxionEntity etalon;
    private static volatile Cotes cotes;
    private static volatile Voie contreLaGlissiere;
    private static volatile AxionEntity glissiere;

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile RuntimeException fauteServeur;
    private static volatile String bilanDesCreux = "";
    private static String champsPerdus = "";
    private static Plan plan = Plan.ELAN;
    private static double debutPlan;
    private static Tournage tournage;
    private static Entity camera;

    private FilmDesChocs() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /** @param event frame du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de cette image */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLesChocs(TickEvent.RenderTickEvent event) {
        if (!ACTIF) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.START) {
            if (phase == Phase.TOURNAGE) {
                minecraft.mouseHandler.releaseMouse();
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

    /** @param event tick du client : le film ne se joue jamais en pause */
    @SubscribeEvent
    public static void veillerAuxChocs(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
        }
    }

    private static double dansLePlan() {
        return tournage == null ? 0.0 : (System.nanoTime() - tournage.debut()) / 1e9 - debutPlan;
    }

    /** Pose la caméra : la vue d'ensemble pendant l'élan, les avants de trois quarts et de près ensuite. */
    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null || camera == null) {
            return;
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
        minecraft.options.hideGui = true;
        minecraft.options.fov().set(plan.champ());
        double milieu = cotes.milieuDesVoies();
        double e = cotes.echelle();
        double rayon = cotes.rayon();
        int glissiereX = cotes.glissiereX();
        double t = dansLePlan();
        Vec3 oeil;
        Vec3 cible;
        switch (plan) {
            case ELAN, RECUL -> {
                oeil = new Vec3(milieu - 14.0 * e, SOL + 9.0 * e, 17.0 * e);
                cible = new Vec3(milieu + e, SOL + 0.5, 4.0 * e);
            }
            case PRES_0, PRES_1, PRES_2, PRES_3, PRES_4, PRES_5 -> {
                Vec3 avant = avant(minecraft, VOIES.get(plan.ordinal() - Plan.PRES_0.ordinal()), partiel);
                // De trois quarts face jusqu'au profil, en montant : un enfoncement se lit au contour, un pli au capot.
                double angle = 0.35 + 0.4 * t;
                double haut = Math.min(0.75, 0.3 + 0.12 * t) * rayon;
                oeil = avant.add(-rayon * Math.sin(angle), haut, -rayon * Math.cos(angle));
                cible = avant.add(0.0, 0.0, 0.18 * rayon);
            }
            case ENCORE_1, ENCORE_2 -> {
                Voie voie = VOIES.get(REPETE);
                oeil = new Vec3(voie.x - 3.3 * e, SOL + 2.1 * e, 4.4 * e);
                cible = new Vec3(voie.x + 0.4 * e, SOL + 0.4 * e, 1.7 * e);
            }
            case REPETE_PRES -> {
                Vec3 avant = avant(minecraft, VOIES.get(REPETE), partiel);
                double angle = 0.35 + 0.42 * t;
                oeil = avant.add(-rayon * Math.sin(angle), 0.4 * rayon, -rayon * Math.cos(angle));
                cible = avant.add(0.0, 0.0, 0.18 * rayon);
            }
            case GLISSIERE_CHOC -> {
                oeil = new Vec3(glissiereX - 3.4 * e, SOL + 1.9 * e, 2.6 * e);
                cible = new Vec3(glissiereX + 0.3, SOL + 0.55, 0.7);
            }
            case GLISSIERE_PRES -> {
                // Du côté du choc, d'un bout à l'autre et d'un peu haut : la lisse se compare à la droite de ses poteaux.
                double angle = -0.9 + 0.5 * t;
                oeil = new Vec3(glissiereX + 2.3 * Math.sin(angle), SOL + 1.5, 2.3 * Math.cos(angle));
                cible = new Vec3(glissiereX, SOL + 0.55, 0.1);
            }
            default -> throw new IllegalStateException();
        }
        double pieds = oeil.y - camera.getEyeHeight();
        Vec3 vers = cible.subtract(oeil);
        float lacet = (float) Math.toDegrees(Math.atan2(-vers.x, vers.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z)));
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

    /** Le nez du véhicule d'une voie, à la pose dessinée. */
    private static Vec3 avant(Minecraft minecraft, Voie voie, float partiel) {
        if (minecraft.level.getEntity(voie.id) instanceof AxionEntity vehicule) {
            AxionEntity.RenderPose pose = vehicule.renderPose(partiel);
            org.joml.Vector3f nez = pose.rotation().transform(new org.joml.Vector3f(0f, (float) cotes.hauteurDuNez(), (float) -cotes.nez()));
            return new Vec3(pose.x() + nez.x, pose.y() + nez.y, pose.z() + nez.z);
        }
        throw new IllegalStateException("le véhicule à " + voie.vitesse + " m/s a disparu du client");
    }

    private static void passer(Phase suivante) {
        LOGGER.info("[film] {} -> {}", phase, suivante);
        phase = suivante;
        debutPhase = System.nanoTime();
    }

    private static boolean depuis(double secondes) {
        if (System.nanoTime() - debutPhase > ATTENTE_MAX_NS) {
            throw new IllegalStateException("attente trop longue en phase " + phase);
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
                    passer(Phase.MESURE);
                }
            }
            case MESURE -> {
                minecraft.player.getAbilities().flying = true;
                auServeur(minecraft, () -> mesurer(minecraft));
                if (cotes != null && depuis(1.0)) {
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
                minecraft.player.getAbilities().flying = true;
                auServeur(minecraft, () -> poserLesVehicules(minecraft));
                boolean vus = VOIES.stream().allMatch(v -> v.id >= 0 && minecraft.level.getEntity(v.id) != null)
                        && contreLaGlissiere.id >= 0 && glissiere != null;
                // Un modèle détaillé se prépare chez le client en une dizaine de secondes ; un bloc uni en tient lieu jusque-là.
                if (vus && depuis(30.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, M6");
                    debutPlan = 0.0;
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    /** Pose un premier véhicule, lit son emprise une fois son corps né, et le retire : la scène entière en découle. */
    private static void mesurer(Minecraft minecraft) {
        if (cotes != null) {
            return;
        }
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        if (etalon == null) {
            Vec3 joueur = minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).position();
            try {
                etalon = AssembliesDeTest.poser(level, VEHICULE, new Vec3(joueur.x, SOL + 0.05, joueur.z + 12.0),
                        new float[] {0f, 0f, 0f, 1f});
            } catch (IllegalStateException pasEncore) {
                attendreLaCompilation(pasEncore);
            }
            return;
        }
        if (!etalon.hasPhysicalBounds() || etalon.tickCount < 5) {
            return;
        }
        net.minecraft.world.phys.AABB emprise = etalon.getBoundingBox();
        Cotes lues = new Cotes(etalon.getZ() - emprise.minZ, emprise.getXsize(), emprise.getYsize());
        LOGGER.info("[film] {} : {}, voies tous les {} m", VEHICULE, lues, lues.ecart());
        etalon.discard();
        cotes = lues;
        for (int i = 0; i < VITESSES.length; i++) {
            VOIES.add(new Voie(i * lues.ecart(), VITESSES[i]));
        }
        contreLaGlissiere = new Voie(lues.glissiereX(), 12f);
    }

    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(5000);
        int demi = (int) Math.ceil(cotes.largeur() / 2.0 + 1.5);
        for (int x = -8 - demi; x <= cotes.glissiereX() + 8 + demi; x++) {
            for (int z = -8; z <= 38 + (int) (2.0 * cotes.nez()); z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(z, 4) < 2 ? Blocks.SMOOTH_STONE : Blocks.LIGHT_GRAY_CONCRETE).defaultBlockState());
            }
        }
        for (int x = (int) cotes.ecart() - demi; x <= (VITESSES.length - 1) * cotes.ecart() + demi; x++) {
            for (int y = 0; y < 3; y++) {
                for (int z = -2; z < 0; z++) {
                    level.setBlockAndUpdate(new BlockPos(x, SOL + y, z), Blocks.STONE_BRICKS.defaultBlockState());
                }
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0)
                .teleportTo(cotes.glissiereX() / 2.0, SOL + 24.0, 14.0);
        decorPret = true;
    }

    private static void poserLesVehicules(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        float[] versLeMur = {0f, 0f, 0f, 1f};
        try {
            for (Voie voie : VOIES) {
                poser(level, voie, versLeMur);
            }
            poser(level, contreLaGlissiere, versLeMur);
            if (glissiere == null) {
                glissiere = AssembliesDeTest.poser(level, GLISSIERE, new Vec3(cotes.glissiereX(), SOL, 0.0), versLeMur);
            }
            // Fixée au sol : rien ne la pousse, elle se plie.
            glissiere.setFrozen(true);
        } catch (IllegalStateException pasEncore) {
            attendreLaCompilation(pasEncore);
        }
    }

    /** Une definition attend encore sa compilation : on repasse à la frame suivante, une minute au plus. */
    private static void attendreLaCompilation(IllegalStateException pasEncore) {
        if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(60)) {
            throw pasEncore;
        }
    }

    private static void poser(ServerLevel level, Voie voie, float[] rotation) {
        if (voie.id < 0) {
            voie.serveur = AssembliesDeTest.poser(level, VEHICULE, new Vec3(voie.x + 0.5, SOL + 0.05, voie.departZ()), rotation);
            voie.id = voie.serveur.getId();
        }
    }

    /**
     * Tient la vitesse d'un véhicule jusqu'à l'approche du mur, puis le laisse : le choc est le sien.
     *
     * @param voie le véhicule
     * @param obstacle la face de ce qu'il va heurter, sur z
     */
    private static void lancer(Voie voie, double obstacle) {
        double reste = voie.serveur.getZ() - cotes.nez() - obstacle;
        if (reste > voie.vitesse * TICK_S * 1.5) {
            voie.serveur.imposeVelocity(new float[] {0f, 0f, -voie.vitesse}, new float[] {0f, 0f, 0f});
        }
    }

    private static void reculer(Voie voie, float vitesse) {
        voie.serveur.imposeVelocity(new float[] {0f, 0f, vitesse}, new float[] {0f, 0f, 0f});
    }

    private static int tickPasse = -1;

    /** Ce que le serveur fait à chaque tick du plan en cours. */
    private static void agir(Minecraft minecraft, double t) {
        int tick = (int) (t / TICK_S);
        if (tick == tickPasse) {
            return;
        }
        tickPasse = tick;
        Plan courant = plan;
        auServeur(minecraft, () -> {
            switch (courant) {
                case ELAN -> VOIES.stream().filter(v -> v.vitesse > 0f && t < ELAN_S + 0.2).forEach(v -> lancer(v, MUR_Z));
                case RECUL -> VOIES.stream().filter(v -> v.vitesse > 0f)
                        .forEach(v -> reculer(v, v.serveur.getZ() < MUR_Z + cotes.nez() + cotes.recul()
                                ? (float) (cotes.recul() / 1.35) : 0f));
                case ENCORE_1, ENCORE_2 -> {
                    Voie voie = VOIES.get(REPETE);
                    // L'élan refait : reculer d'abord, relancer ensuite.
                    if (t < 1.0) {
                        // Le premier part de son recul, le suivant du mur : les deux refont le même élan.
                        boolean assez = voie.serveur.getZ() > MUR_Z + cotes.nez() + ELAN_REFAIT;
                        reculer(voie, assez ? 0f : (float) ELAN_REFAIT);
                    } else if (t < 2.2) {
                        lancer(voie, MUR_Z);
                    }
                }
                case REPETE_PRES -> {
                    Voie voie = VOIES.get(REPETE);
                    if (t < 1.0) {
                        reculer(voie, voie.serveur.getZ() < MUR_Z + cotes.nez() + cotes.recul() ? (float) cotes.recul() : 0f);
                    }
                }
                case GLISSIERE_CHOC -> {
                    if (t < ELAN_S + 0.2) {
                        lancer(contreLaGlissiere, 0.2);
                    }
                }
                case GLISSIERE_PRES -> reculer(contreLaGlissiere,
                        contreLaGlissiere.serveur.getZ() < cotes.nez() + 5.0 ? 6f : 0f);
                default -> { }
            }
        });
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double t = secondes - debutPlan;
        agir(minecraft, t);
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), plan.legende, valeurs(minecraft),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (t < plan.duree) {
            return;
        }
        LOGGER.info("[film] plan {} fini à {} s", plan, String.format(Locale.ROOT, "%.1f", secondes));
        if (plan == Plan.RECUL) {
            auServeur(minecraft, FilmDesChocs::juger);
        }
        if (plan == Plan.PRES_0 || plan == Plan.PRES_1 || plan == Plan.PRES_5) {
            // La caméra vient de regarder ailleurs : le rendu tient encore le champ de chacun, l'intact n'en a pas.
            List<AxionEntity> vus = new ArrayList<>();
            double precedent = 0.0;
            for (Voie voie : VOIES) {
                if (minecraft.level.getEntity(voie.id) instanceof AxionEntity vehicule) {
                    vus.add(vehicule);
                    if (dev.axion.forge.client.ReleveDeformation.tient(vehicule) != voie.vitesse > 0f) {
                        champsPerdus += String.format(Locale.ROOT, "%s, %.0f m/s : champ au rendu %s ; ", plan, voie.vitesse,
                                voie.vitesse > 0f ? "perdu" : "inattendu");
                    }
                    String ecarts = dev.axion.forge.client.ReleveDeformation.ecartsAuGpu(vehicule);
                    if (!ecarts.isEmpty()) {
                        champsPerdus += String.format(Locale.ROOT, "%s, %.0f m/s : le GPU lit autre chose, %s", plan, voie.vitesse,
                                ecarts);
                    }
                    double creux = dev.axion.forge.client.ReleveDeformation.creuxCumules(vehicule);
                    if (voie.vitesse > 0f && creux <= precedent) {
                        champsPerdus += String.format(Locale.ROOT, "%s, %.0f m/s : creux cumulés de %.3f m, pas plus que le choc d'avant ; ",
                                plan, voie.vitesse, creux);
                    }
                    precedent = creux;
                }
            }
            dev.axion.forge.client.ReleveDeformation.lire(vus).forEach(ligne -> LOGGER.info("[film] {}", ligne));
        }
        if (plan == Plan.GLISSIERE_PRES) {
            champsPerdus += jugerLaGlissiere(minecraft);
        }
        if (plan.ordinal() + 1 < Plan.values().length && !(COURT && plan.ordinal() >= Plan.PRES_1.ordinal())) {
            plan = Plan.values()[plan.ordinal() + 1];
            debutPlan = secondes;
            tickPasse = -1;
        } else {
            String fautes = bilanDesCreux + champsPerdus;
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : fautes.isEmpty() ? null : fautes);
        }
    }

    /** {@return ce qui manque à la glissière : elle doit garder un creux que le rendu tient, et n'avoir pas bougé} */
    private static String jugerLaGlissiere(Minecraft minecraft) {
        if (!(minecraft.level.getEntity(glissiere.getId()) instanceof AxionEntity vue)) {
            return "la glissière a disparu du client ; ";
        }
        double creux = dev.axion.forge.client.ReleveDeformation.creux(vue);
        double ecart = vue.position().distanceTo(new Vec3(cotes.glissiereX(), SOL, 0.0));
        LOGGER.info("[film] glissière : creux de {} m, déplacée de {} m", creux, ecart);
        return (creux < CREUX_VISIBLE ? String.format(Locale.ROOT, "la glissière ne garde que %.3f m ; ", creux) : "")
                + (ecart > 0.01 ? String.format(Locale.ROOT, "la glissière a bougé de %.3f m ; ", ecart) : "");
    }

    private static boolean deforme(AxionEntity vehicule) {
        return (vehicule.bodyFlags() & BodyStateFlags.DEFORMED) != 0;
    }

    /** Chaque véhicule lancé doit être déformé, l'intact non. */
    private static void juger() {
        StringBuilder faute = new StringBuilder();
        for (Voie voie : VOIES) {
            boolean attendu = voie.vitesse > 0f;
            boolean vu = deforme(voie.serveur);
            LOGGER.info("[film] {} m/s : déformé {}, santé {} {} {}", voie.vitesse, vu, voie.serveur.partHealthOf(0),
                    voie.serveur.partHealthOf(1), voie.serveur.partHealthOf(2));
            if (vu != attendu) {
                faute.append(String.format(Locale.ROOT, "%.0f m/s : %s ; ", voie.vitesse,
                        attendu ? "aucune déformation" : "l'intact est déformé"));
            }
        }
        bilanDesCreux = faute.toString();
        // Les compteurs du natif, pour dire où un choc s'est perdu quand rien ne se déforme.
        try {
            Path sortie = dossier(Minecraft.getInstance()).resolve("metriques.json");
            Files.writeString(sortie, dev.axion.bridge.NativeBridge.metricsJson(RuntimeAccess.get().outcome().context()));
        } catch (IOException illisible) {
            LOGGER.error("métriques non écrites", illisible);
        }
    }

    private static String valeurs(Minecraft minecraft) {
        return switch (plan) {
            case ELAN, RECUL, PRES_0, PRES_1, PRES_2, PRES_3, PRES_4, PRES_5 -> VEHICULE + "   ·   mur de pierre";
            case ENCORE_1, ENCORE_2, REPETE_PRES -> VEHICULE + "   ·   12 m/s, le même véhicule";
            case GLISSIERE_CHOC, GLISSIERE_PRES -> VEHICULE + " contre " + GLISSIERE;
        };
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
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"");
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
