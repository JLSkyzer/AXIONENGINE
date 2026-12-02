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
 * Le film de l'échelle d'une definition (ADR-188 D6) : six assemblies posées en ligne sur une piste, côte à côte, chacune
 * deux fois — le buggy de test entier et à l'échelle 0,5, un cube entier et à 0,5 sans masse déclarée, un cube entier et à
 * 0,5 à masse déclarée de 20 kg. Les quatre cubes reçoivent une poussée vers le haut (1000 N·s à masse calculée, 100 à masse déclarée) : à masse
 * déclarée, l'entier et le réduit sautent pareil, l'échelle ne change pas la masse ; à masse calculée, le réduit pèse un
 * huitième et saute bien plus haut. Le
 * film se juge sur ce que le client a reçu, écrit {@code termine.json} et s'arrête. Inerte sans
 * {@code -Daxion.film=echelle} ; le lancement Gradle {@code runFilmEchelle} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLEchelle {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "echelle".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-echelle";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    private static final int DEMI_LARGEUR = 16;
    private static final int LONGUEUR = 40;

    /** Les six assemblies, de gauche à droite vues de la caméra (+X est à gauche : elle regarde vers +Z). */
    private static final String[] DEFINITIONS = {
        "axion:test/vehicule", "axion:test/echelle/vehicule_reduit",
        "axion:test/echelle/cube_entier", "axion:test/echelle/cube_reduit",
        "axion:test/echelle/cube_entier_masse", "axion:test/echelle/cube_reduit_masse"};
    private static final int PLACES = DEFINITIONS.length;
    private static final double PAS = 3.4;

    /**
     * La poussée donnée aux cubes, en N·s, vers le haut : un cube entier sans masse déclarée pèse environ une tonne (mesure
     * du premier tournage : 100 N·s le soulevaient de moins d'un demi-centimètre), un cube de 20 kg se soulève de plus d'un
     * mètre avec 100.
     */
    private static final double IMPULSION_CALCULEE = 1000.0;

    private static final double IMPULSION_DECLAREE = 100.0;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private enum Etape {
        PRESENTATION(6.0), IMPULSION(5.0);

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
    private static final int[] ids = new int[PLACES];
    private static volatile RuntimeException fauteServeur;

    private static Etape etape = Etape.PRESENTATION;
    private static double debutEtape;
    private static boolean entree;
    private static Tournage tournage;
    private static Entity camera;
    private static Vec3 oeil;

    /** La hauteur de chaque assembly au début de l'impulsion, puis le saut le plus haut qu'elle a fait. */
    private static final double[] repos = new double[PLACES];
    private static final double[] saut = new double[PLACES];

    private FilmDeLEchelle() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLEchelle(TickEvent.RenderTickEvent event) {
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
    public static void veillerALEchelle(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
        }
    }

    /** La caméra, face à la ligne, qui s'en éloigne et s'en rapproche à peine : les tailles se comparent. */
    private static void cadrer(Minecraft minecraft) {
        if (camera == null) {
            return;
        }
        double secondes = tournage == null ? 0.0 : (System.nanoTime() - tournage.debut()) / 1e9;
        Vec3 voulu = new Vec3(1.2 * Math.sin(secondes * 0.35), SOL + 3.2, -13.0);
        oeil = voulu;
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 vise = new Vec3(0.0, SOL + 1.6, 0.0).subtract(oeil);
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
                if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(60)) {
                    throw new IllegalStateException("definitions de l'échelle indisponibles : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                if (!posees && !demandee) {
                    demandee = true;
                    auServeur(minecraft, () -> poserLesAssemblies(minecraft));
                }
                boolean toutes = posees;
                for (int id : ids) {
                    toutes &= id > 0 && minecraft.level.getEntity(id) != null;
                }
                // Un modèle se prépare chez le client avant sa première image, et les corps se posent sur la piste.
                if (toutes && depuis(8.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-188");
                    debutEtape = 0.0;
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
        for (int x = -DEMI_LARGEUR; x <= DEMI_LARGEUR; x++) {
            for (int z = -20; z < LONGUEUR; z++) {
                // Un quadrillage d'un bloc : il donne la taille de chaque assembly à qui regarde.
                boolean damier = ((x + z) & 1) == 0;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (damier ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        // Une règle de blocs à gauche et à droite, en couleurs alternées, de 0 à 4 de haut.
        for (int cote : new int[] {-1, 1}) {
            for (int h = 0; h < 4; h++) {
                level.setBlockAndUpdate(new BlockPos(cote * 11, SOL + h, 1),
                        (h % 2 == 0 ? Blocks.YELLOW_CONCRETE : Blocks.BLACK_CONCRETE).defaultBlockState());
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(0.5, SOL + 2.0, -30.0);
        decorPret = true;
    }

    private static void poserLesAssemblies(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            for (int place = 0; place < PLACES; place++) {
                // De gauche à droite pour la caméra, qui regarde vers +Z : +X est à sa gauche.
                double x = ((PLACES - 1) / 2.0 - place) * PAS;
                AxionEntity entite = AssembliesDeTest.poser(level, DEFINITIONS[place],
                        new Vec3(x + 0.5, SOL + 0.6, 0.5), new float[] {0f, 1f, 0f, 0f});
                ids[place] = entite.getId();
            }
            posees = true;
        } catch (IllegalStateException pasEncore) {
            // Une definition attend encore sa compilation : on repasse à la frame suivante, les déjà posées étant retirées.
            for (int place = 0; place < PLACES; place++) {
                if (ids[place] > 0 && level.getEntity(ids[place]) != null) {
                    level.getEntity(ids[place]).discard();
                }
                ids[place] = 0;
            }
            demandee = false;
        }
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double dansEtape = secondes - debutEtape;
        if (!entree) {
            entree = true;
            if (etape == Etape.IMPULSION) {
                for (int place = 0; place < PLACES; place++) {
                    repos[place] = minecraft.level.getEntity(ids[place]).getY();
                }
                auServeur(minecraft, () -> {
                    for (int place = 2; place < PLACES; place++) {
                        double impulsion = place < 4 ? IMPULSION_CALCULEE : IMPULSION_DECLAREE;
                        ForgeAxionApi.view((AxionEntity) minecraft.getSingleplayerServer().overworld()
                                .getEntity(ids[place])).applyImpulse(new Vec3(0, impulsion, 0), null);
                    }
                });
            }
        }
        if (etape == Etape.IMPULSION) {
            for (int place = 0; place < PLACES; place++) {
                saut[place] = Math.max(saut[place], minecraft.level.getEntity(ids[place]).getY() - repos[place]);
            }
        }
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs(), String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape >= etape.duree) {
            LOGGER.info("[film] fin de {} à {} s", etape, String.format(Locale.ROOT, "%.1f", secondes));
            if (etape == Etape.IMPULSION) {
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
                return;
            }
            etape = Etape.values()[etape.ordinal() + 1];
            debutEtape = secondes;
            entree = false;
        }
    }

    private static String legende() {
        return switch (etape) {
            case PRESENTATION -> "Une definition a une échelle : le buggy et le cube, entiers puis à 0,5";
            case IMPULSION -> "Une poussée vers le haut sur chaque cube";
        };
    }

    private static String valeurs() {
        if (etape == Etape.PRESENTATION) {
            return "de gauche à droite : buggy 1 et 0,5, cube 1 et 0,5, cube 20 kg 1 et 0,5";
        }
        return String.format(Locale.ROOT, "saut en m, masse calculée : %.2f / 0,5 %.2f   ·   masse déclarée 20 kg : %.2f / 0,5 %.2f",
                saut[2], saut[3], saut[4], saut[5]);
    }

    /** Masse déclarée : le même saut, à un dixième près ; masse calculée : le réduit saute plus haut que l'entier. */
    private static String jugement() {
        boolean memeSaut = saut[4] > 0.2 && Math.abs(saut[5] - saut[4]) < 0.1 * saut[4];
        boolean reduitPlusHaut = saut[3] > 4.0 * saut[2] + 0.1;
        return memeSaut && reduitPlusHaut ? null : String.format(Locale.ROOT,
                "échelle : sauts %.3f %.3f (masse calculée), %.3f %.3f (masse déclarée)", saut[2], saut[3], saut[4], saut[5]);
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
                        + " \"sauts\": [%.3f, %.3f, %.3f, %.3f]}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", saut[2], saut[3], saut[4], saut[5]);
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
