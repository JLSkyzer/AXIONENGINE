package dev.axion.forge;

import dev.axion.AxionMod;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film des chenilles et de la charge portée (ADR-217, tranches 1 à 3) : à gauche, {@code axion:test/vehicule_chenilles}
 * — le buggy d'essai posé sur deux chenilles — avance plein gaz, freine, puis pivote sur place par {@code steer} seul ; à
 * droite, {@code axion:test/vehicule_charge} reçoit 340 kg sur son siège par l'API et s'enfonce sur sa suspension, puis
 * remonte quand la charge est relâchée. Le film se juge au serveur : le chenillé a avancé, puis tourné de plus d'un
 * radian presque sur place ; le chargé est descendu de plus de 3 cm puis remonté. Il écrit {@code termine.json} et
 * s'arrête. Inerte sans {@code -Daxion.film=chenilles} ; le lancement Gradle {@code runFilmChenilles} la pose. Rien ici ne
 * part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesChenilles {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "chenilles".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-chenilles";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    /** La durée du tournage, en secondes. */
    private static final double DUREE = 20.0;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean poses;
    private static volatile boolean demandes;
    private static volatile int chenille;
    private static volatile int charge;
    private static volatile RuntimeException fauteServeur;

    private static Tournage tournage;
    private static Entity camera;

    /** Mesures du serveur, lues à chaque tick du tournage. */
    private static volatile double avance;
    private static volatile double lacet;
    private static volatile double glissePivot;
    private static volatile double descente;
    private static volatile double remontee;
    private static volatile String etape = "";
    private static Vec3 departPivot;
    private static double lacetDepart = Double.NaN;
    private static double reposCharge = Double.NaN;
    private static double basCharge = Double.NaN;
    private static Vec3 depart;
    private static int tick;

    private FilmDesChenilles() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLesChenilles(TickEvent.RenderTickEvent event) {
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
     * Le film ne se joue jamais en pause.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void veillerAuxChenilles(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
        }
    }

    /**
     * Le scénario se joue au serveur, au tick : la conduite du chenillé, la charge du buggy, et les mesures.
     *
     * @param event tick du serveur
     */
    @SubscribeEvent
    public static void menerLesEngins(TickEvent.ServerTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || !poses || phase != Phase.TOURNAGE) {
            return;
        }
        ServerLevel level = event.getServer().overworld();
        if (!(level.getEntity(chenille) instanceof AxionEntity engin)
                || !(level.getEntity(charge) instanceof AxionEntity buggy)) {
            return;
        }
        try {
            mener(engin, buggy);
        } catch (RuntimeException faute) {
            fauteServeur = faute;
        }
        tick++;
    }

    private static void mener(AxionEntity engin, AxionEntity buggy) {
        if (tick == 0) {
            depart = engin.position();
            reposCharge = buggy.getY();
            etape = "Les gaz : la bande est menée comme une roue motrice";
            engin.drive(new dev.axion.api.vehicle.DriverInput(0.4, 0, 0, 0, 0, 1));
        } else if (tick == 70) {
            avance = engin.position().distanceTo(depart);
            etape = "Frein à main : il tient les barbotins";
            engin.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 1.0, 1));
        } else if (tick == 130) {
            departPivot = engin.position();
            lacetDepart = cap(engin);
            etape = "À l'arrêt, steer seul : les bandes tournent en sens opposés, l'engin pivote sur place";
            engin.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 1.0, 0, 0, 1));
        } else if (tick == 230) {
            engin.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 1.0, 1));
            etape = "À droite : 340 kg posés sur le siège par l'API (Assembly.loads().set)";
            ForgeAxionApi.view(buggy).loads().set("caisse", 340.0);
        } else if (tick == 320) {
            basCharge = buggy.getY();
            etape = "La charge relâchée : il remonte";
            ForgeAxionApi.view(buggy).loads().release("caisse");
        } else if (tick == 400) {
            remontee = buggy.getY() - basCharge;
        }
        if (tick > 130 && tick <= 230 && departPivot != null) {
            double ecart = cap(engin) - lacetDepart;
            lacet = Math.abs(Math.atan2(Math.sin(ecart), Math.cos(ecart)));
            if (tick == 230) {
                lacet = Math.max(lacet, 0.0);
            }
            glissePivot = Math.hypot(engin.getX() - departPivot.x, engin.getZ() - departPivot.z);
        }
        if (tick > 230 && tick <= 320 && !Double.isNaN(reposCharge)) {
            descente = reposCharge - buggy.getY();
        }
    }

    /** Le cap de l'engin, en radians, autour de +Y. */
    private static double cap(AxionEntity engin) {
        org.joml.Quaternionf q = engin.bodyRotation();
        org.joml.Vector3f avant = q.transform(new org.joml.Vector3f(0, 0, -1));
        return Math.atan2(-avant.x, -avant.z);
    }

    /** La caméra, en hauteur, face aux deux engins. */
    private static void cadrer(Minecraft minecraft) {
        if (camera == null) {
            return;
        }
        Vec3 oeil = new Vec3(0.5, SOL + 4.0, 10.0);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 vise = new Vec3(0.5, SOL + 0.8, 0.0).subtract(oeil);
        float lacetCamera = (float) Math.toDegrees(Math.atan2(-vise.x, vise.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vise.y, Math.hypot(vise.x, vise.z)));
        camera.setYRot(lacetCamera);
        camera.setXRot(tangage);
        camera.yRotO = lacetCamera;
        camera.xRotO = tangage;
        if (camera instanceof ArmorStand support) {
            support.yHeadRot = lacetCamera;
            support.yHeadRotO = lacetCamera;
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
        minecraft.options.hideGui = true;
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
                // Un monde de même nom garderait les engins d'un tournage précédent.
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
                    throw new IllegalStateException("definitions d'essai indisponibles : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                if (!poses && !demandes) {
                    demandes = true;
                    auServeur(minecraft, () -> poserLesEngins(minecraft));
                }
                if (poses && minecraft.level.getEntity(chenille) != null && minecraft.level.getEntity(charge) != null
                        && depuis(5.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-217");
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
        for (int x = -12; x <= 12; x++) {
            for (int z = -14; z <= 14; z++) {
                boolean damier = ((x + z) & 1) == 0;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (damier ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(0.5, SOL + 4.0, 14.0);
        decorPret = true;
    }

    private static void poserLesEngins(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            // Tourné vers la caméra : il avance vers elle, et pivote sous ses yeux.
            chenille = AssembliesDeTest.poser(level, "axion:test/vehicule_chenilles", new Vec3(-2.5, SOL + 0.8, -7.0),
                    new float[] {0f, 1f, 0f, 0f}).getId();
            charge = AssembliesDeTest.poser(level, "axion:test/vehicule_charge", new Vec3(3.5, SOL + 0.8, 1.0),
                    new float[] {0f, 0f, 0f, 1f}).getId();
            poses = true;
        } catch (IllegalStateException pasEncore) {
            // Une definition attend encore sa compilation : on repasse à la frame suivante.
            demandes = false;
        }
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), etape, valeurs(),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (secondes >= DUREE && tick > 400) {
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
        }
    }

    private static String valeurs() {
        return String.format(Locale.ROOT, "avancé %.1f bloc   ·   pivot %.2f rad, centre déplacé de %.2f bloc"
                        + "   ·   chargé : descendu de %.3f bloc, remonté de %.3f", avance, lacet, glissePivot,
                descente, remontee);
    }

    /** Le chenillé a avancé et pivoté sur place ; le chargé est descendu puis remonté. */
    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        if (avance < 1.5) {
            faute.append(String.format(Locale.ROOT, "le chenillé n'a avancé que de %.2f bloc ; ", avance));
        }
        if (lacet < 1.0 || glissePivot > 0.6) {
            faute.append(String.format(Locale.ROOT, "pivot de %.2f rad, centre déplacé de %.2f ; ", lacet, glissePivot));
        }
        if (descente < 0.03 || remontee < 0.02) {
            faute.append(String.format(Locale.ROOT, "charge : descente %.3f, remontée %.3f ; ", descente, remontee));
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
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"avance\": %.3f,"
                        + " \"pivot\": %.3f, \"glisse\": %.3f, \"descente\": %.4f, \"remontee\": %.4f}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", avance, lacet, glissePivot, descente,
                remontee);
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
