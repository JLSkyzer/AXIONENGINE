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
 * Le film de la coque déclarée (ADR-213, tranche 2) : le radeau d'exemple {@code axion:example/raft}, lâché incliné de
 * 25° au-dessus d'un bassin, retombe, revient à plat sur ses deux flotteurs et s'y pose. Un second radeau, à plat, sert
 * de repère. Le film se juge sur ce que le client a reçu (roulis final sous 2°, hauteur de flottaison à 3 cm de ce que
 * les flotteurs donnent), écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=radeau} ; le
 * lancement Gradle {@code runFilmRadeau} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDuRadeau {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "radeau".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-radeau";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    /** Le dessus de l'eau : une source pleine monte à 8/9 de son bloc, le plus haut, sous le sol. */
    private static final double SURFACE = SOL - 1 + 8.0 / 9.0;

    /** Le radeau incliné à gauche de la caméra (+X), le repère à plat à droite. */
    private static final double[] PLACES_X = {3.5, -3.5};
    private static final double[] ROULIS_DEPART = {35.0, 0.0};
    private static final int PLACES = PLACES_X.length;

    /** L'enfoncement que ses flotteurs donnent : 400 kg sur 1,44 m³, une part de leurs 0,5 m. */
    private static final double TIRANT = 400.0 / 1000.0 / 1.44 * 0.5;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private enum Etape {
        CHUTE(4.0), REDRESSE(14.0), REPOS(12.0);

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

    private static Etape etape = Etape.CHUTE;
    private static double debutEtape;
    private static Tournage tournage;
    private static Entity camera;
    private static Vec3 oeil;

    /** Le tirant d'eau et le roulis de chaque radeau à la dernière image. */
    private static final double[] tirant = new double[PLACES];
    private static final double[] roulis = new double[PLACES];

    private FilmDuRadeau() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLeRadeau(TickEvent.RenderTickEvent event) {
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
    public static void veillerAuRadeau(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
        }
    }

    /** La caméra, dans une fosse devant une paroi invisible, l'œil un peu au-dessus de l'eau, face aux deux radeaux. */
    private static void cadrer(Minecraft minecraft) {
        if (camera == null) {
            return;
        }
        oeil = new Vec3(0.0, SURFACE + 0.9, -7.0);
        Vec3 cible = new Vec3(0.0, SURFACE + 0.2, 1.5);
        minecraft.options.fov().set(45);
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
                tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-213 tranche 2");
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
        for (int x = -14; x <= 14; x++) {
            for (int z = -14; z <= 10; z++) {
                boolean damier = ((x + z) & 1) == 0;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (damier ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        // Un bassin de trois blocs de fond, large d'une marge de plus de deux mètres autour de chaque radeau ; devant
        // (z = -4), une paroi de barrières invisibles : la part immergée se voit.
        for (int x = -9; x <= 9; x++) {
            for (int z = -4; z <= 6; z++) {
                for (int y = SOL - 4; y <= SOL - 1; y++) {
                    boolean bord = x == -9 || x == 9 || z == -4 || z == 6 || y == SOL - 4;
                    BlockPos pos = new BlockPos(x, y, z);
                    if (bord) {
                        level.setBlockAndUpdate(pos, (z == -4 && y > SOL - 4 && x != -9 && x != 9
                                ? Blocks.BARRIER : Blocks.STONE_BRICKS).defaultBlockState());
                    } else {
                        level.setBlockAndUpdate(pos, Blocks.WATER.defaultBlockState());
                    }
                }
            }
        }
        // Une fosse devant la paroi, pour que la caméra se tienne près du niveau de l'eau.
        for (int x = -10; x <= 10; x++) {
            for (int z = -12; z <= -5; z++) {
                for (int y = SOL - 4; y <= SOL - 1; y++) {
                    level.setBlockAndUpdate(new BlockPos(x, y, z),
                            (y == SOL - 4 ? Blocks.SMOOTH_STONE : Blocks.AIR).defaultBlockState());
                }
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(0.5, SOL + 2.0, -12.0);
        decorPret = true;
    }

    private static void poserLesAssemblies(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            for (int place = 0; place < PLACES; place++) {
                // Incliné autour de l'axe z du radeau, qui regarde la caméra par son flanc.
                float demi = (float) Math.toRadians(ROULIS_DEPART[place] / 2.0);
                AxionEntity entite = AssembliesDeTest.poser(level, "axion:example/raft",
                        new Vec3(PLACES_X[place], SURFACE + 0.6, 1.5),
                        new float[] {0f, 0f, (float) Math.sin(demi), (float) Math.cos(demi)});
                ids[place] = entite.getId();
            }
            posees = true;
        } catch (IllegalStateException pasEncore) {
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
        if (!posees && !demandee && secondes > 1.0) {
            demandee = true;
            auServeur(minecraft, () -> poserLesAssemblies(minecraft));
        }
        boolean toutes = posees;
        for (int id : ids) {
            toutes &= id > 0 && minecraft.level.getEntity(id) != null;
        }
        if (!toutes && secondes > 20.0) {
            throw new IllegalStateException("radeaux indisponibles : voir le journal");
        }
        for (int place = 0; place < PLACES && toutes; place++) {
            // L'origine du radeau est au bas de ses flotteurs : le tirant d'eau est la surface moins elle.
            Entity radeau = minecraft.level.getEntity(ids[place]);
            tirant[place] = SURFACE - radeau.getY();
            if (radeau instanceof AxionEntity axion) {
                org.joml.Vector3f haut = axion.orientation().transform(new org.joml.Vector3f(0f, 1f, 0f));
                roulis[place] = Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, haut.y()))));
            }
        }
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs(),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape >= etape.duree) {
            LOGGER.info("[film] fin de {} à {} s", etape, String.format(Locale.ROOT, "%.1f", secondes));
            if (etape == Etape.REPOS) {
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
                return;
            }
            etape = Etape.values()[etape.ordinal() + 1];
            debutEtape = secondes;
        }
    }

    private static String legende() {
        return switch (etape) {
            case CHUTE -> "Deux radeaux sur flotteurs déclarés (bloc water) : à gauche lâché incliné de 35°, à droite à plat";
            case REDRESSE -> "Les flotteurs écartés le ramènent à plat ; l'eau l'amortit au point de chaque flotteur";
            case REPOS -> "Au repos : 400 kg sur 1,44 m³ de flotteurs, enfoncés de 0,139 m";
        };
    }

    private static String valeurs() {
        return String.format(Locale.ROOT,
                "roulis : %.1f° / %.1f°   ·   enfoncement attendu %.3f m, mesuré %.3f / %.3f m",
                roulis[0], roulis[1], TIRANT, tirant[0], tirant[1]);
    }

    /** Chaque radeau est à plat, à 2° près, et enfoncé de ce que ses flotteurs donnent, à 3 cm près. */
    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        for (int place = 0; place < PLACES; place++) {
            if (roulis[place] > 2.0 || Math.abs(tirant[place] - TIRANT) > 0.03) {
                faute.append(String.format(Locale.ROOT, "radeau %d : roulis %.2f°, tirant %.3f, attendu %.3f ; ", place,
                        roulis[place], tirant[place], TIRANT));
            }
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
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s,"
                        + " \"tirants\": [%.4f, %.4f], \"roulis\": [%.3f, %.3f]}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", tirant[0], tirant[1], roulis[0],
                roulis[1]);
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
