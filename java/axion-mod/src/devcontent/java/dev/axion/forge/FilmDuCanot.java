package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.net.Interpolation;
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
 * Le film de l'hélice et du masque d'eau (ADR-213, tranche 3) : le joueur monte dans le canot d'exemple
 * {@code axion:example/canoe} au clic (côté serveur, comme un GameTest), pousse l'accélérateur, vire, puis freine. La
 * caméra le suit de derrière et d'en haut : l'intérieur de la coque reste sec, l'eau ne le traverse pas. Le film se juge
 * sur le parcours (au moins six blocs vers l'avant), la poussée relevée et le cap tourné (dix degrés au moins), écrit
 * {@code termine.json} et s'arrête. Inerte
 * sans {@code -Daxion.film=canot} ; le lancement Gradle {@code runFilmCanot} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDuCanot {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "canot".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-canot";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    /** Le dessus de l'eau : une source pleine monte à 8/9 de son bloc, le plus haut, sous le sol. */
    private static final double SURFACE = SOL - 1 + 8.0 / 9.0;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private enum Etape {
        POSE(4.0), POUSSE(6.0), VIRE(7.0), FREINE(6.0);

        final double duree;

        Etape(double duree) {
            this.duree = duree;
        }
    }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean posees;
    private static volatile boolean demandee;
    private static volatile RuntimeException fauteServeur;

    private static Etape etape = Etape.POSE;
    private static double debutEtape;
    private static Tournage tournage;
    private static Entity camera;
    private static Vec3 oeil;

    private static final int[] ids = new int[1];
    private static volatile boolean assis;
    private static double derniereDemande = -10.0;
    private static double zDepart = Double.NaN;
    private static double parcours;
    private static double pousseeMax;
    private static double capCumule;
    private static double capPrecedent = Double.NaN;

    private FilmDuCanot() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLeCanot(TickEvent.RenderTickEvent event) {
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
    public static void veillerAuCanot(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
        }
    }

    /** La caméra suit le canot de derrière et d'en haut : l'intérieur de la coque se voit, sec. */
    private static void cadrer(Minecraft minecraft) {
        if (camera == null) {
            return;
        }
        Entity canot = ids[0] > 0 ? minecraft.level.getEntity(ids[0]) : null;
        Vec3 cible = canot == null ? new Vec3(0.0, SURFACE, 2.0)
                : canot.getPosition(minecraft.getFrameTime()).add(0.0, 0.3, 0.0);
        oeil = cible.add(2.5, 2.6, 5.5);
        minecraft.options.fov().set(55);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 vise = cible.subtract(oeil);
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
                // La caméra tourne avant que les radeaux arrivent : la chute et le redressement sont filmés.
                minecraft.player.getAbilities().flying = true;
                camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                camera.setInvisible(true);
                minecraft.setCameraEntity(camera);
                tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-213 tranches 3 et 6");
                debutEtape = 0.0;
                passer(Phase.TOURNAGE);
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        // Un lac de 80 × 90 blocs, trois de fond, bordé de pierre.
        for (int x = -40; x <= 40; x++) {
            for (int z = -80; z <= 10; z++) {
                for (int y = SOL - 4; y <= SOL - 1; y++) {
                    boolean bord = x == -40 || x == 40 || z == -80 || z == 10 || y == SOL - 4;
                    level.setBlockAndUpdate(new BlockPos(x, y, z),
                            (bord ? Blocks.STONE_BRICKS : Blocks.WATER).defaultBlockState());
                }
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(3.0, SOL + 1.0, 4.0);
        decorPret = true;
    }

    private static void poserLesAssemblies(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            AxionEntity entite = AssembliesDeTest.poser(level, "axion:example/canoe", new Vec3(0.5, SURFACE + 0.1, 2.0),
                    new float[] {0f, 0f, 0f, 1f});
            ids[0] = entite.getId();
            posees = true;
        } catch (IllegalStateException pasEncore) {
            demandee = false;
        }
    }

    private static void asseoir(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        if (level.getEntity(ids[0]) instanceof AxionEntity canot) {
            net.minecraft.server.level.ServerPlayer joueur =
                    minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
            SiegesGameTests.cliquer(canot, joueur, 0.5f, 0.3f, 0.5f);
            assis = joueur.getVehicle() == canot;
        }
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double dansEtape = secondes - debutEtape;
        if (!posees && !demandee) {
            demandee = true;
            auServeur(minecraft, () -> poserLesAssemblies(minecraft));
        }
        Entity canot = ids[0] > 0 ? minecraft.level.getEntity(ids[0]) : null;
        if (canot == null && secondes > 20.0) {
            throw new IllegalStateException("canot indisponible : voir le journal");
        }
        boolean aBord = canot != null && minecraft.player.getVehicle() == canot;
        if (etape == Etape.POSE && canot != null && dansEtape > 2.5 && !assis && secondes - derniereDemande > 1.0) {
            derniereDemande = secondes;
            auServeur(minecraft, () -> asseoir(minecraft));
        }
        if (aBord && Double.isNaN(zDepart)) {
            zDepart = canot.getZ();
        }
        if (aBord) {
            parcours = zDepart - canot.getZ();
        }
        float poussee = 0f;
        if (canot instanceof AxionEntity axion) {
            Interpolation.VehiclePose recu = axion.renderPose(minecraft.getFrameTime()).vehicle();
            poussee = recu == null ? 0f : recu.thruster(0);
        }
        pousseeMax = Math.max(pousseeMax, poussee);
        if (aBord && canot instanceof AxionEntity axion) {
            org.joml.Vector3f cap = axion.renderPose(minecraft.getFrameTime()).rotation()
                    .transform(new org.joml.Vector3f(0f, 0f, -1f));
            double lacet = Math.toDegrees(Math.atan2(cap.x, -cap.z));
            if (!Double.isNaN(capPrecedent)) {
                capCumule += Math.abs(Math.IEEEremainder(lacet - capPrecedent, 360.0));
            }
            capPrecedent = lacet;
        }
        minecraft.options.keyUp.setDown(aBord && (etape == Etape.POUSSE || etape == Etape.VIRE));
        minecraft.options.keyLeft.setDown(aBord && etape == Etape.VIRE);
        minecraft.options.keyDown.setDown(aBord && etape == Etape.FREINE);
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), String.format(Locale.ROOT,
                    "parcours %.1f blocs   ·   hélice %+.0f %%   ·   cap tourné %.0f°", parcours, 100.0 * poussee,
                    capCumule),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape >= etape.duree) {
            LOGGER.info("[film] fin de {} à {} s, à bord {}", etape, String.format(Locale.ROOT, "%.1f", secondes), aBord);
            if (etape == Etape.FREINE) {
                minecraft.options.keyUp.setDown(false);
                minecraft.options.keyLeft.setDown(false);
                minecraft.options.keyDown.setDown(false);
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
                return;
            }
            etape = Etape.values()[etape.ordinal() + 1];
            debutEtape = secondes;
        }
    }

    private static String legende() {
        return switch (etape) {
            case POSE -> "Le canot d'exemple : quatre flotteurs, une hélice sous la coque qui ne pousse que dans l'eau";
            case POUSSE -> "Plein gaz : l'hélice pousse ; l'intérieur de la coque est un masque d'eau, il reste sec";
            case VIRE -> "Il vire par son hélice orientable : poussée et moteur tournent avec la direction";
            case FREINE -> "Au frein, l'hélice pousse en arrière : il s'arrête";
        };
    }

    /** Le joueur est monté, le canot a parcouru au moins six blocs vers l'avant et l'hélice a poussé. */
    private static String jugement() {
        if (!assis) {
            return "le joueur n'a pas été assis";
        }
        if (parcours < 6.0 || pousseeMax < 0.5 || capCumule < 10.0) {
            return String.format(Locale.ROOT, "parcours %.2f, poussée %.2f, cap tourné %.1f°", parcours, pousseeMax,
                    capCumule);
        }
        return null;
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
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s,"
                        + " \"parcours\": %.3f, \"poussee_max\": %.3f, \"cap_tourne\": %.1f}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", parcours, pousseeMax,
                capCumule);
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
