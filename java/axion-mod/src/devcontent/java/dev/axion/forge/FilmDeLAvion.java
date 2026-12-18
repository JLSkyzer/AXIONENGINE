package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.forge.client.VehicleKeys;
import dev.axion.net.Interpolation;
import dev.axion.seat.VehicleInput;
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
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film de l'avion d'exemple (ADR-214, précision « l'avion d'exemple calibré ») : le joueur clique le fuselage et
 * monte au siège ; il pilote au clavier — les touches d'un joueur, pressées par le même pilote que le GameTest
 * {@code adr214_lAvionDecolleVireEtSePoseAuClavier} — : il roule, décolle, monte, vire, descend, se pose et s'arrête,
 * vu de dehors, du siège, et de la vue de poursuite que sa definition déclare (F5).
 *
 * <p>Le film se juge sur ce qui se passe — assis au clic, dix blocs gagnés, pas plus de trente degrés de roulis, posé,
 * arrêté, l'avion dans le cadre de la caméra extérieure — ; l'image se juge à l'œil. Il écrit {@code termine.json} et
 * s'arrête. Inerte sans {@code -Daxion.film=avion} ; le lancement Gradle {@code runFilmAvion} la pose. Rien ici ne part
 * dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLAvion {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "avion".equals(System.getProperty("axion.film"));

    private static final String MONDE = "axion-film-avion";
    private static final String DEFINITION = "axion:example/plane";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(240);

    /** Le départ ; l'avion a le nez vers −Z. */
    private static final Vec3 DEPART = new Vec3(0.5, SOL + 0.05, 0.5);

    /** Le tracé au sol d'un vol : tout droit, le virage à droite, puis le cap d'arrivée. */
    private static final Vec3[] COULOIR = {new Vec3(0, SOL, 20), new Vec3(0, SOL, -560), new Vec3(10, SOL, -650),
        new Vec3(50, SOL, -780), new Vec3(120, SOL, -865), new Vec3(285, SOL, -1037), new Vec3(355, SOL, -1112),
        new Vec3(580, SOL, -1350)};

    private static final Block[] COULEURS = {Blocks.RED_CONCRETE, Blocks.ORANGE_CONCRETE, Blocks.LIGHT_BLUE_CONCRETE,
        Blocks.YELLOW_CONCRETE, Blocks.WHITE_CONCRETE};

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PLACE, TOURNAGE, FIN }

    /** Ce que la caméra montre : le joueur à pied, son siège, la poursuite du véhicule, la caméra du film. */
    private enum Vue { PIED, SIEGE, POURSUITE, DEHORS }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean placee;
    private static volatile RuntimeException fauteServeur;
    private static volatile int id = -1;

    private static final AirGameTests.Pilote PILOTE = new AirGameTests.Pilote();
    private static boolean clique;
    private static boolean assisAuClic;
    private static boolean aBord;
    private static int ticksABord;
    private static int ticksDeVol;
    private static int ticksDeVirage;
    private static int ticksFini;
    private static Vec3 avant;
    private static double verticale;
    private static AirGameTests.Etat etat;
    private static VehicleInput tenue = VehicleInput.NONE;
    private static double altitudeMax;
    private static double roulisMax;
    private static double tangageMax;
    private static boolean arriveeTracee;
    private static boolean aVole;
    private static boolean pose;
    private static double vitesseFinale = Double.NaN;
    private static Tournage tournage;
    private static Entity camera;
    private static String cameraEgaree;
    private static double capCamera = Double.NaN;
    private static long dernierCadre;
    private static Vue vue = Vue.PIED;
    private static long changementDeVue;
    /** Les images encore à tourner le regard vers l'avant, après un retour au siège. */
    private static int regardAPoser;
    /** La vue du véhicule en cours, comme F5 la compte : 0 le siège, 1 la poursuite. */
    private static int vueDuVehicule;

    private FilmDeLAvion() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLAvion(TickEvent.RenderTickEvent event) {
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
     * Le pilote décide à chaque tick du client, comme au GameTest ; le film ne se joue jamais en pause.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void piloter(TickEvent.ClientTickEvent event) {
        if (!ACTIF) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.END) {
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
            return;
        }
        if (phase != Phase.TOURNAGE || minecraft.level == null || minecraft.player == null
                || !(minecraft.level.getEntity(id) instanceof AxionEntity avion)) {
            return;
        }
        aBord = minecraft.player.getVehicle() == avion;
        AxionEntity.RenderPose pose3 = avion.renderPose(1.0f);
        Interpolation.VehiclePose recu = pose3.vehicle();
        Vec3 position = new Vec3(pose3.x(), pose3.y(), pose3.z());
        double montee = avant == null ? 0.0 : (position.y - avant.y) * 20.0;
        avant = position;
        verticale += 0.4 * (montee - verticale);
        AirGameTests.Etat lu = AirGameTests.Etat.de(position.y - SOL, Vec3.ZERO, pose3.rotation());
        etat = new AirGameTests.Etat(lu.altitude(), recu.speed(), recu.forwardSpeed(), verticale, lu.tangage(),
                lu.roulis(), lu.cap());
        if (!aBord || ++ticksABord <= 50) {
            return;
        }
        ticksDeVol++;
        if (PILOTE.phase != AirGameTests.Pilote.Phase.FINI) {
            tenue = PILOTE.entree(etat);
        } else {
            tenue = VehicleInput.NONE;
            if (++ticksFini == 1) {
                vitesseFinale = etat.vitesse();
            }
        }
        if (PILOTE.phase == AirGameTests.Pilote.Phase.VIRAGE) {
            ticksDeVirage++;
        }
        presser(minecraft, tenue);
        if (PILOTE.phase == AirGameTests.Pilote.Phase.DESCENTE && !arriveeTracee) {
            arriveeTracee = true;
            double cap = etat.cap();
            auServeur(minecraft,
                    () -> tracerArrivee(minecraft.getSingleplayerServer().overworld(), position, cap));
        }
        altitudeMax = Math.max(altitudeMax, etat.altitude());
        roulisMax = Math.max(roulisMax, Math.abs(etat.roulis()));
        aVole |= etat.altitude() > 5.0;
        pose |= aVole && etat.altitude() < 0.3;
        // Un arbre heurté, un capotage : le nez part loin de l'horizon.
        tangageMax = Math.max(tangageMax, Math.abs(etat.tangage()));
        if (ticksDeVol % 10 == 0) {
            LOGGER.info(String.format(Locale.ROOT,
                    "[film] %4d %-8s v=%5.1f alt=%6.2f vz=%6.2f tang=%6.1f roul=%6.1f cap=%6.1f x=%.1f z=%.1f",
                    ticksDeVol, PILOTE.phase, etat.vitesse(), etat.altitude(), etat.verticale(), etat.tangage(),
                    etat.roulis(), etat.cap(), position.x - DEPART.x, position.z - DEPART.z));
        }
    }

    /** Les touches qu'un joueur tiendrait pour cette entrée. */
    private static void presser(Minecraft minecraft, VehicleInput entree) {
        minecraft.options.keyUp.setDown(entree.throttle() > 0);
        minecraft.options.keyDown.setDown(entree.brake() > 0);
        VehicleKeys.PITCH_UP.setDown(entree.pitch() > 0);
        VehicleKeys.PITCH_DOWN.setDown(entree.pitch() < 0);
        VehicleKeys.ROLL_RIGHT.setDown(entree.roll() > 0);
        VehicleKeys.ROLL_LEFT.setDown(entree.roll() < 0);
        VehicleKeys.YAW_RIGHT.setDown(entree.yaw() > 0);
        VehicleKeys.YAW_LEFT.setDown(entree.yaw() < 0);
    }

    private static String touches(VehicleInput e) {
        StringBuilder t = new StringBuilder();
        ajouter(t, e.throttle() > 0, "W");
        ajouter(t, e.brake() > 0, "S");
        ajouter(t, e.pitch() > 0, "pavé 2 (cabrer)");
        ajouter(t, e.pitch() < 0, "pavé 8 (piquer)");
        ajouter(t, e.roll() > 0, "pavé 6");
        ajouter(t, e.roll() < 0, "pavé 4");
        ajouter(t, e.yaw() > 0, "pavé 9");
        ajouter(t, e.yaw() < 0, "pavé 7");
        return t.length() == 0 ? "aucune" : t.toString();
    }

    private static void ajouter(StringBuilder texte, boolean tenue, String touche) {
        if (tenue) {
            texte.append(texte.length() == 0 ? "" : " + ").append(touche);
        }
    }

    /** Le montage : quelle caméra pour quel moment du vol. */
    private static Vue voulue() {
        if (!aBord) {
            return Vue.PIED;
        }
        if (ticksDeVol == 0) {
            return Vue.SIEGE;
        }
        return switch (PILOTE.phase) {
            case ROULAGE -> ticksDeVol < 70 ? Vue.SIEGE : Vue.DEHORS;
            case MONTEE -> etat.altitude() < 14.0 ? Vue.DEHORS : Vue.POURSUITE;
            case PALIER -> Vue.SIEGE;
            case VIRAGE -> ticksDeVirage < 90 ? Vue.POURSUITE : Vue.SIEGE;
            case RETOUR -> Vue.DEHORS;
            case DESCENTE -> etat.altitude() > 12.0 ? Vue.SIEGE : Vue.DEHORS;
            case ARRONDI, SOL, FINI -> Vue.DEHORS;
        };
    }

    private static float[] regard(Vec3 oeil, Vec3 cible) {
        Vec3 vers = cible.subtract(oeil);
        float lacet = (float) Math.toDegrees(Math.atan2(-vers.x, vers.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z)));
        return new float[] {lacet, tangage};
    }

    /** Le flanc du fuselage, derrière l'aile : ce que le joueur vise pour monter. */
    private static Vec3 flanc() {
        return new Vec3(DEPART.x + 0.36, SOL + 0.6, DEPART.z + 1.6);
    }

    private static Vec3 posteDuJoueur() {
        return new Vec3(DEPART.x + 2.6, SOL, DEPART.z + 1.6);
    }

    private static void viser(Minecraft minecraft, float lacet, float tangage) {
        minecraft.player.setYRot(lacet);
        minecraft.player.setXRot(tangage);
        minecraft.player.yRotO = lacet;
        minecraft.player.xRotO = tangage;
    }

    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null || !(minecraft.level.getEntity(id) instanceof AxionEntity avion)) {
            return;
        }
        AxionEntity.RenderPose dessinee = avion.renderPose(partiel);
        Vector3f nez = dessinee.rotation().transform(new Vector3f(0f, 0f, -1f));
        double cap = Math.atan2(nez.x, -nez.z);
        // Le cap suivi avec un peu de retard : la caméra tourne avec l'avion sans trembler avec lui.
        long maintenant = System.nanoTime();
        double pas = Math.min(1.0, (maintenant - dernierCadre) / 1e9 * 3.0);
        dernierCadre = maintenant;
        Vue suivante = voulue();
        if (suivante != vue) {
            vue = suivante;
            changementDeVue = maintenant;
            capCamera = cap;
            regardAPoser = 6;
        } else {
            capCamera += pas * Math.atan2(Math.sin(cap - capCamera), Math.cos(cap - capCamera));
        }
        if (vue == Vue.PIED) {
            minecraft.options.setCameraType(CameraType.FIRST_PERSON);
            minecraft.options.hideGui = false;
            float[] visee = regard(minecraft.player.getEyePosition(partiel), flanc());
            viser(minecraft, visee[0], visee[1]);
            return;
        }
        if (vue == Vue.SIEGE || vue == Vue.POURSUITE) {
            minecraft.options.hideGui = false;
            if (minecraft.getCameraEntity() != minecraft.player) {
                minecraft.setCameraEntity(minecraft.player);
            }
            // Droit devant, un peu plongeant ; ensuite le regard suit le siège de lui-même (vue solidaire).
            if (regardAPoser > 0) {
                regardAPoser--;
                double tangage = Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, nez.y))));
                viser(minecraft, (float) Math.toDegrees(cap) + 180f, (float) (8.0 - tangage));
            }
            int voulu = vue == Vue.SIEGE ? 0 : 1;
            if (voulu != vueDuVehicule) {
                vueDuVehicule = voulu;
                // F5 : la definition déclare deux vues, le cockpit et la poursuite.
                KeyMapping.click(minecraft.options.keyTogglePerspective.getKey());
            }
            return;
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
        minecraft.options.hideGui = true;
        if (camera == null) {
            return;
        }
        Vec3 devant = new Vec3(Math.sin(capCamera), 0.0, -Math.cos(capCamera));
        Vec3 droite = new Vec3(-devant.z, 0.0, devant.x);
        Vec3 cible = new Vec3(dessinee.x(), dessinee.y(), dessinee.z()).add(0.0, 0.7, 0.0);
        // De trois quarts arrière gauche : la course se lit contre le sol.
        Vec3 oeil = cible.add(droite.scale(-8.5)).add(devant.scale(-4.5)).add(0.0, 1.4, 0.0);
        oeil = new Vec3(oeil.x, Math.max(oeil.y, SOL + 0.8), oeil.z);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        float[] visee = regard(oeil, cible);
        camera.setYRot(visee[0]);
        camera.setXRot(visee[1]);
        camera.yRotO = visee[0];
        camera.xRotO = visee[1];
        if (camera instanceof ArmorStand support) {
            support.yHeadRot = visee[0];
            support.yHeadRotO = visee[0];
        }
        if (minecraft.getCameraEntity() != camera) {
            minecraft.setCameraEntity(camera);
        }
    }

    /** La caméra extérieure regarde l'avion : un film qui ne le montre pas échoue. */
    private static void verifierLeCadre(Minecraft minecraft, AxionEntity avion) {
        if (cameraEgaree != null || vue != Vue.DEHORS || minecraft.getCameraEntity() != camera) {
            return;
        }
        net.minecraft.client.Camera regard = minecraft.gameRenderer.getMainCamera();
        Vec3 vers = avion.getBoundingBox().getCenter().subtract(regard.getPosition()).normalize();
        double angle = Math.toDegrees(Math.acos(Math.min(1.0, vers.dot(new Vec3(regard.getLookVector())))));
        if (angle > 40.0 && regard.getPosition().distanceTo(avion.position()) < 40.0) {
            cameraEgaree = String.format(Locale.ROOT, "%s : l'avion est à %.0f° de l'axe de la vue", PILOTE.phase,
                    angle);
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
                if (decorPret && depuis(6.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(60)) {
                    throw new IllegalStateException("l'avion est indisponible : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                auServeur(minecraft, () -> poserLAvion(minecraft));
                if (id >= 0 && depuis(3.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    placer(minecraft);
                    passer(Phase.PLACE);
                }
            }
            case PLACE -> {
                if (placee && minecraft.level.getEntity(id) != null && depuis(4.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, avion d'exemple");
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    /** La piste du départ, celle de l'arrivée, et des repères en chemin pour lire la vitesse et la hauteur. */
    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(5000);
        piste(level, new Vec3(0.5, SOL, 20.5), new Vec3(0.5, SOL, -240.5), 6.0);
        // Les chunks de l'arrivée se créent maintenant : en vol, les charger ne coûte plus que leur lecture.
        for (int cx = 8; cx <= 40; cx++) {
            for (int cz = -90; cz <= -50; cz++) {
                level.getChunk(cx, cz);
            }
        }
        // De part et d'autre du couloir : des arbres, des tours de couleur, des meules. D'un vol à l'autre, le virage
        // commence à une cinquantaine de blocs près : passé la ligne droite, rien de haut ni à moins de 70 blocs.
        java.util.Random hasard = new java.util.Random(214);
        for (int pas = 0; pas < 1600; pas += 18) {
            for (int cote = -1; cote <= 1; cote += 2) {
                Vec3 milieu = couloir(pas);
                Vec3 sens = couloir(pas + 10).subtract(milieu).normalize();
                boolean droit = pas < 420;
                double marge = droit ? 30.0 : 70.0;
                Vec3 travers = new Vec3(-sens.z, 0, sens.x).scale(cote * (marge + 2 + hasard.nextInt(35)));
                BlockPos pied = BlockPos.containing(milieu.x + travers.x, SOL, milieu.z + travers.z);
                int choix = hasard.nextInt(10);
                if (presDuTrace(pied, marge)) {
                    continue;
                }
                if (choix < 7 || !droit && choix < 9) {
                    arbre(level, pied, 4 + hasard.nextInt(3));
                } else if (choix < 9) {
                    tour(level, pied, 8 + hasard.nextInt(14), COULEURS[hasard.nextInt(COULEURS.length)]);
                } else {
                    colonne(level, pied, 2, 3, Blocks.HAY_BLOCK.defaultBlockState());
                }
            }
        }
        ServerPlayer joueur = minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
        joueur.teleportTo(DEPART.x + 4.0, SOL + 2.0, DEPART.z + 2.0);
        decorPret = true;
    }

    private static boolean presDuTrace(BlockPos pied, double marge) {
        for (int i = 0; i + 1 < COULOIR.length; i++) {
            Vec3 a = COULOIR[i];
            Vec3 ab = COULOIR[i + 1].subtract(a);
            Vec3 ap = new Vec3(pied.getX() - a.x, 0.0, pied.getZ() - a.z);
            double t = Math.max(0.0, Math.min(1.0, ap.dot(ab) / ab.dot(ab)));
            if (ap.distanceTo(ab.scale(t)) < marge) {
                return true;
            }
        }
        return false;
    }

    /** Le couloir du vol, par ses points : tout droit, le virage, puis le cap d'arrivée. */
    private static Vec3 couloir(int distance) {
        Vec3[] points = COULOIR;
        double reste = distance;
        for (int i = 0; i + 1 < points.length; i++) {
            double longueur = points[i].distanceTo(points[i + 1]);
            if (reste <= longueur) {
                return points[i].lerp(points[i + 1], reste / longueur);
            }
            reste -= longueur;
        }
        return points[points.length - 1];
    }

    /**
     * La piste d'arrivée, tracée quand la descente commence, devant l'avion et sur son cap, au-delà de la distance
     * d'affichage : d'un vol à l'autre, le virage ne sort pas au même endroit. Ce qui dépasse du sol y est rasé.
     */
    private static void tracerArrivee(ServerLevel level, Vec3 depuis, double cap) {
        Vec3 sens = new Vec3(Math.sin(Math.toRadians(cap)), 0.0, -Math.cos(Math.toRadians(cap)));
        Vec3 travers = new Vec3(-sens.z, 0.0, sens.x);
        Vec3 sol = new Vec3(depuis.x, SOL, depuis.z);
        for (double s = 150.0; s <= 470.0; s += 0.7) {
            for (double t = -22.0; t <= 22.0; t += 0.7) {
                Vec3 point = sol.add(sens.scale(s)).add(travers.scale(t));
                for (int y = 0; y < 25; y++) {
                    BlockPos ou = BlockPos.containing(point.x, SOL + y, point.z);
                    if (!level.getBlockState(ou).isAir()) {
                        level.setBlock(ou, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                }
            }
        }
        piste(level, sol.add(sens.scale(180.0)), sol.add(sens.scale(440.0)), 15.0);
    }

    private static void piste(ServerLevel level, Vec3 de, Vec3 a, double demiLargeur) {
        Vec3 sens = a.subtract(de).normalize();
        Vec3 travers = new Vec3(-sens.z, 0, sens.x);
        double longueur = de.distanceTo(a);
        for (double s = 0; s <= longueur; s += 0.5) {
            for (double t = -demiLargeur; t <= demiLargeur; t += 0.5) {
                Vec3 point = de.add(sens.scale(s)).add(travers.scale(t));
                boolean marque = Math.abs(t) > demiLargeur - 1 || Math.abs(t) < 0.6 && (int) (s / 6) % 2 == 0;
                BlockState bloc = (marque ? Blocks.WHITE_CONCRETE : Blocks.GRAY_CONCRETE).defaultBlockState();
                BlockPos ou = BlockPos.containing(point.x, SOL - 1, point.z);
                if (!level.getBlockState(ou).is(Blocks.WHITE_CONCRETE)) {
                    level.setBlock(ou, bloc, Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    private static void colonne(ServerLevel level, BlockPos pied, int cote, int hauteur, BlockState bloc) {
        for (int x = 0; x < cote; x++) {
            for (int z = 0; z < cote; z++) {
                for (int y = 0; y < hauteur; y++) {
                    level.setBlock(pied.offset(x, y, z), bloc, Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    private static void tour(ServerLevel level, BlockPos pied, int hauteur, Block couleur) {
        colonne(level, pied, 3, hauteur, couleur.defaultBlockState());
        colonne(level, pied.above(hauteur), 3, 1, Blocks.BLACK_CONCRETE.defaultBlockState());
    }

    private static void arbre(ServerLevel level, BlockPos pied, int hauteur) {
        for (int y = 0; y < hauteur; y++) {
            level.setBlock(pied.above(y), Blocks.OAK_LOG.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        BlockState feuilles = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        for (int x = -2; x <= 2; x++) {
            for (int y = -2; y <= 1; y++) {
                for (int z = -2; z <= 2; z++) {
                    if (x * x + y * y * 2 + z * z <= 6 && !(x == 0 && z == 0 && y < 0)) {
                        level.setBlock(pied.offset(x, hauteur + y, z), feuilles, Block.UPDATE_CLIENTS);
                    }
                }
            }
        }
    }

    private static void poserLAvion(Minecraft minecraft) {
        if (id >= 0) {
            return;
        }
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            id = AssembliesDeTest.poser(level, DEFINITION, DEPART, new float[] {0f, 0f, 0f, 1f}).getId();
        } catch (IllegalStateException pasEncore) {
            // La definition attend encore sa compilation : on repasse à la frame suivante.
        }
    }

    /** Le joueur à pied, à côté de l'avion. */
    private static void placer(Minecraft minecraft) {
        placee = false;
        auServeur(minecraft, () -> {
            ServerPlayer joueur = minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
            joueur.stopRiding();
            joueur.getAbilities().flying = false;
            joueur.onUpdateAbilities();
            Vec3 poste = posteDuJoueur();
            float[] visee = regard(poste.add(0.0, joueur.getEyeHeight(), 0.0), flanc());
            joueur.teleportTo(minecraft.getSingleplayerServer().overworld(), poste.x, poste.y, poste.z, visee[0],
                    visee[1]);
            placee = true;
        });
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        if (!(minecraft.level.getEntity(id) instanceof AxionEntity avion)) {
            throw new IllegalStateException("l'avion a disparu du client");
        }
        if (!aBord && ticksDeVol == 0) {
            if (!clique && secondes > 2.0) {
                clique = true;
                // Le clic droit du jeu : ce que le viseur désigne reçoit l'interaction.
                KeyMapping.click(minecraft.options.keyUse.getKey());
                LOGGER.info("[film] clic droit sur {}", minecraft.hitResult == null ? "rien"
                        : minecraft.hitResult.getType());
            }
            if (secondes > 6.0) {
                throw new IllegalStateException("le clic droit n'a pas assis le joueur");
            }
        } else {
            assisAuClic |= clique && aBord;
        }
        verifierLeCadre(minecraft, avion);
        // En changeant de caméra, Minecraft reconstruit le terrain visible : quelques images le montrent troué. Elles ne
        // sont pas prises ; la suivante tient leur place.
        if (tournage.imageAttendue() && etat != null && System.nanoTime() - changementDeVue > 150_000_000L) {
            String valeurs = String.format(Locale.ROOT, "%.0f m/s   ·   %.0f m de haut   ·   touches : %s",
                    etat.vitesse(), Math.max(0.0, etat.altitude()), touches(tenue));
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        // Un vol manqué (retourné, piqué) s'arrête là : inutile de filmer la suite.
        if (ticksFini > 50 || secondes > 150.0 || roulisMax > 60.0 || tangageMax > 40.0) {
            presser(minecraft, VehicleInput.NONE);
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
        }
    }

    private static String legende() {
        if (!aBord && ticksDeVol == 0) {
            return "Clic droit sur le fuselage : le joueur monte au siège pilote";
        }
        if (ticksDeVol == 0) {
            return "Au siège de l'avion d'exemple : quatre surfaces portantes et une hélice";
        }
        return switch (PILOTE.phase) {
            case ROULAGE -> "W tenu : l'hélice pousse, l'avion roule sur ses patins";
            case MONTEE -> "Vers 28 m/s il cabre (pavé 2) : il décolle et monte";
            case PALIER -> "Palier : quelques touches de tangage, les gaz par à-coups";
            case VIRAGE -> "Virage à droite : les ailerons l'inclinent, la portance le fait tourner";
            case RETOUR -> "Ailes remises à plat, sur le nouveau cap";
            case DESCENTE -> "Gaz coupés : il descend en planant";
            case ARRONDI -> "Arrondi : un peu de manche avant de toucher";
            case SOL -> "Posé. S tenu : l'hélice s'inverse et freine";
            case FINI -> "Arrêté";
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
        if (altitudeMax < 10.0) {
            faute.append(String.format(Locale.ROOT, "%.1f m de haut seulement ; ", altitudeMax));
        }
        if (roulisMax > 30.0) {
            faute.append(String.format(Locale.ROOT, "%.0f° de roulis ; ", roulisMax));
        }
        if (tangageMax > 25.0) {
            faute.append(String.format(Locale.ROOT, "%.0f° de tangage : un heurt ou un capotage ; ", tangageMax));
        }
        if (!pose) {
            faute.append("il ne s'est pas posé ; ");
        }
        if (!(vitesseFinale < 8.0)) {
            faute.append(String.format(Locale.ROOT, "il ne s'est pas arrêté : %.1f m/s ; ", vitesseFinale));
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
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"assis_au_clic\": %b, \"altitude_max\": %.2f,"
                        + " \"roulis_max\": %.2f, \"tangage_max\": %.2f, \"pose\": %b, \"vitesse_finale\": %.3f}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", assisAuClic, altitudeMax, roulisMax,
                tangageMax, pose, Double.isNaN(vitesseFinale) ? -1.0 : vitesseFinale);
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
