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
 * Le film de l'échelle d'une instance (ADR-189) : deux buggys côte à côte sur une piste graduée, celui de gauche ne change
 * jamais, celui de droite change d'échelle sous les yeux — {@code setScale} à 0,5, à 2, puis à 1. À chaque palier, le film
 * mesure ce que le client a reçu : la hauteur de la boîte du buggy de droite, rapportée à celle du témoin. Il se juge sur
 * ces rapports (0,5, 2, 1), écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=instance} ; le lancement
 * Gradle {@code runFilmEchelleInstance} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLEchelleVivante {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "instance".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-instance";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    private static final int DEMI_LARGEUR = 16;
    private static final int LONGUEUR = 40;

    /** Le témoin, qui ne change jamais, et le buggy qui change d'échelle ; de gauche à droite vus de la caméra. */
    private static final String[] DEFINITIONS = {"axion:test/vehicule", "axion:test/vehicule"};
    private static final int PLACES = DEFINITIONS.length;
    private static final double PAS = 8.0;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private enum Etape {
        PRESENTATION(4.0, 1.0), MOITIE(5.0, 0.5), DOUBLE(5.0, 2.0), RETOUR(5.0, 1.0);

        final double duree;
        final double facteur;

        Etape(double duree, double facteur) {
            this.duree = duree;
            this.facteur = facteur;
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

    /** Le rapport mesuré à la fin de chaque étape : hauteur de la boîte du buggy qui change, sur celle du témoin. */
    private static final double[] rapports = new double[Etape.values().length];

    private FilmDeLEchelleVivante() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLEchelleVivante(TickEvent.RenderTickEvent event) {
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
    public static void veillerALEchelleVivante(TickEvent.ClientTickEvent event) {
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
        Vec3 voulu = new Vec3(1.5 * Math.sin(secondes * 0.3), SOL + 4.0, -17.0);
        oeil = voulu;
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 vise = new Vec3(0.0, SOL + 1.2, 0.0).subtract(oeil);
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
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-189");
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

    private static double hauteur(Minecraft minecraft, int place) {
        return minecraft.level.getEntity(ids[place]).getBoundingBox().getYsize();
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double dansEtape = secondes - debutEtape;
        if (!entree) {
            entree = true;
            if (etape != Etape.PRESENTATION) {
                double facteur = etape.facteur;
                auServeur(minecraft, () -> ForgeAxionApi.view((AxionEntity) minecraft.getSingleplayerServer().overworld()
                        .getEntity(ids[1])).setScale(facteur));
            }
        }
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs(minecraft),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape >= etape.duree) {
            rapports[etape.ordinal()] = hauteur(minecraft, 1) / hauteur(minecraft, 0);
            LOGGER.info("[film] fin de {} à {} s, rapport {}", etape, String.format(Locale.ROOT, "%.1f", secondes),
                    String.format(Locale.ROOT, "%.3f", rapports[etape.ordinal()]));
            if (etape == Etape.RETOUR) {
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
            case PRESENTATION -> "Deux buggys identiques : celui de gauche est le témoin";
            case MOITIE -> "assembly.setScale(0.5) sur le buggy de droite : il rapetisse, entier, sans sauter";
            case DOUBLE -> "assembly.setScale(2.0) : le double de la taille d'origine";
            case RETOUR -> "assembly.setScale(1.0) : à sa taille, comme le témoin";
        };
    }

    private static String valeurs(Minecraft minecraft) {
        return String.format(Locale.ROOT, "échelle demandée %.1f   ·   hauteur de la boîte : %.2f m (témoin %.2f m)",
                etape.facteur, hauteur(minecraft, 1), hauteur(minecraft, 0));
    }

    /** Chaque palier doit rendre le rapport de hauteur attendu, à 5 % près. */
    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        for (Etape e : Etape.values()) {
            if (Math.abs(rapports[e.ordinal()] - e.facteur) > 0.05 * e.facteur) {
                faute.append(String.format(Locale.ROOT, "%s : rapport %.3f au lieu de %.1f ; ", e, rapports[e.ordinal()], e.facteur));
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
                        + " \"rapports\": [%.3f, %.3f, %.3f, %.3f]}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", rapports[0], rapports[1], rapports[2], rapports[3]);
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
