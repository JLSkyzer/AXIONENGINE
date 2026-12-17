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
 * Le film de l'eau (ADR-213 D1, D3) : trois caisses plates de 2 × 0,5 × 2 m, de 300, 450 et 700 kg/m³, lâchées dans un
 * bassin d'eau, et une de 1 500 kg/m³ dans un bassin de lave, derrière une vitre. Chacune s'enfonce de sa densité
 * relative — 30, 45 et 70 % de sa hauteur dans l'eau, la moitié dans la lave —, puis l'eau l'amortit. Plates, car un cube
 * de densité relative entre 0,21 et 0,79 ne flotte pas à plat : il penche, c'est la physique (premier tournage). Le film
 * se juge sur ce que le client a reçu (le tirant d'eau de chaque caisse, à trois centimètres près), écrit
 * {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=eau} ; le lancement Gradle {@code runFilmEau} la pose.
 * Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLEau {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "eau".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-eau";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    /** Le dessus de l'eau et de la lave : une source pleine monte à 8/9 de son bloc, le plus haut, sous le sol. */
    private static final double SURFACE = SOL - 1 + 8.0 / 9.0;

    /** Les quatre caisses, de gauche à droite vues de la caméra, leur masse volumique (kg/m³) et celle de leur fluide. */
    private static final String[] DEFINITIONS = {
        "axion:test/eau/caisse_300", "axion:test/eau/caisse_450", "axion:test/eau/caisse_700",
        "axion:test/eau/caisse_1500"};
    private static final double[] DENSITES = {300, 450, 700, 1500};
    private static final double[] FLUIDES = {1000, 1000, 1000, 3000};
    /** La place de chaque caisse en X ; la caméra regarde vers +Z, +X est à sa gauche. */
    private static final double[] PLACES_X = {8.0, 4.5, 1.0, -6.5};

    /** La hauteur d'une caisse plate, en mètres. */
    private static final double HAUTEUR = 0.5;
    private static final int PLACES = DEFINITIONS.length;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private enum Etape {
        CHUTE(8.0), REPOS(52.0);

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

    /** Le tirant d'eau de chaque caisse à la dernière image, en mètres. */
    private static final double[] tirant = new double[PLACES];

    /** Le plus petit et le plus grand tirant d'eau de chaque caisse sur les dix dernières secondes : son repos. */
    private static final double[] tirantMin = new double[PLACES];
    private static final double[] tirantMax = new double[PLACES];

    /** La position horizontale et l'inclinaison de chaque caisse à la dernière image : une caisse qui ne se calme pas. */
    private static final double[][] fin = new double[PLACES][3];

    /** Les secondes du tournage où la caméra s'arrête devant chaque caisse, après la vue d'ensemble de la chute. */
    private static final double VUE_ENSEMBLE = 8.0;
    private static final double PAR_CAISSE = 13.0;
    private static final double TRANSITION = 1.5;

    /** {@code Entity.setSharedFlag}, pour éteindre à l'image le feu que la lave met à sa caisse (le moteur n'y est pour rien). */
    private static java.lang.reflect.Method drapeau;

    private FilmDeLEau() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLEau(TickEvent.RenderTickEvent event) {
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
                eteindre(minecraft);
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
    public static void veillerALEau(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
        }
    }

    /** La caméra, devant la vitre, à hauteur de l'eau : la part immergée de chaque caisse se voit à travers. */
    /**
     * La lave met le feu à toute entité qui n'y est pas immunisée, et Minecraft dessine des flammes sur elle : c'est le
     * jeu, non la flottaison. Le drapeau de feu de la caisse de lave est éteint chez le client avant chaque image, pour que
     * son enfoncement se voie ; le serveur la garde en feu (sans effet sur une assembly, qui n'a pas de vie).
     */
    private static void eteindre(Minecraft minecraft) {
        Entity lave = ids[PLACES - 1] > 0 ? minecraft.level.getEntity(ids[PLACES - 1]) : null;
        if (lave == null) {
            return;
        }
        try {
            if (drapeau == null) {
                drapeau = Entity.class.getDeclaredMethod("setSharedFlag", int.class, boolean.class);
                drapeau.setAccessible(true);
            }
            drapeau.invoke(lave, 0, false);
            lave.clearFire();
        } catch (ReflectiveOperationException faute) {
            throw new IllegalStateException("feu de la caisse de lave", faute);
        }
    }

    /**
     * La caméra, dans une fosse devant la vitre, l'œil au ras de l'eau : une vue d'ensemble pendant la chute, puis un arrêt
     * de treize secondes devant chaque caisse, de près, où la part immergée se voit à travers la vitre.
     */
    private static void cadrer(Minecraft minecraft) {
        if (camera == null) {
            return;
        }
        double secondes = tournage == null ? 0.0 : (System.nanoTime() - tournage.debut()) / 1e9;
        Vec3 ensemble = new Vec3(0.75, SURFACE + 0.05, -11.0);
        Vec3 ensembleVise = new Vec3(0.75, SURFACE, 1.0);
        Vec3 voulu;
        Vec3 cible;
        double champ;
        if (secondes < VUE_ENSEMBLE) {
            voulu = ensemble;
            cible = ensembleVise;
            champ = 70.0;
        } else {
            int place = Math.min(PLACES - 1, (int) ((secondes - VUE_ENSEMBLE) / PAR_CAISSE));
            double dans = secondes - VUE_ENSEMBLE - place * PAR_CAISSE;
            Vec3 ici = new Vec3(PLACES_X[place], SURFACE + 0.03, -6.0);
            Vec3 iciVise = new Vec3(PLACES_X[place], SURFACE - 0.05, 1.0);
            Vec3 avant = place == 0 ? ensemble : new Vec3(PLACES_X[place - 1], SURFACE + 0.03, -6.0);
            Vec3 avantVise = place == 0 ? ensembleVise : new Vec3(PLACES_X[place - 1], SURFACE - 0.05, 1.0);
            double t = Math.min(1.0, dans / TRANSITION);
            t = t * t * (3.0 - 2.0 * t);
            voulu = avant.lerp(ici, t);
            cible = avantVise.lerp(iciVise, t);
            double depart = place == 0 ? 70.0 : 30.0;
            champ = depart + (30.0 - depart) * t;
        }
        minecraft.options.fov().set((int) Math.round(champ));
        oeil = voulu;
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
                if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(60)) {
                    throw new IllegalStateException("caisses de l'eau indisponibles : voir le journal");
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
                // Un modèle se prépare chez le client avant sa première image ; le tournage commence avec la chute.
                if (toutes && depuis(2.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-213");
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
        for (int x = -14; x <= 16; x++) {
            for (int z = -14; z <= 8; z++) {
                boolean damier = ((x + z) & 1) == 0;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (damier ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        // Deux bassins de trois blocs de fond, l'eau à gauche, la lave à droite, larges : une caisse reste à plus d'un
        // mètre de tout bord. Devant (z = -3), une paroi de barrières, invisibles : la part immergée se voit sans le
        // cadre d'une vitre, que la ligne d'eau, à 8/9 de son bloc, frôlerait.
        for (int x = -10; x <= 12; x++) {
            for (int z = -3; z <= 4; z++) {
                for (int y = SOL - 4; y <= SOL - 1; y++) {
                    boolean bord = x == -10 || x == 12 || x == -3 || z == -3 || z == 4 || y == SOL - 4;
                    BlockPos pos = new BlockPos(x, y, z);
                    if (bord) {
                        level.setBlockAndUpdate(pos, (z == -3 && y > SOL - 4 && x != -10 && x != 12 && x != -3
                                ? Blocks.BARRIER : Blocks.STONE_BRICKS).defaultBlockState());
                    } else {
                        level.setBlockAndUpdate(pos, (x > -3 ? Blocks.WATER : Blocks.LAVA).defaultBlockState());
                    }
                }
            }
        }
        // Une fosse devant la vitre, pour que la caméra se tienne l'œil au ras de l'eau.
        for (int x = -11; x <= 13; x++) {
            for (int z = -12; z <= -4; z++) {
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
                AxionEntity entite = AssembliesDeTest.poser(level, DEFINITIONS[place],
                        new Vec3(PLACES_X[place], SOL + 1.0, 1.0), new float[] {0f, 0f, 0f, 1f});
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
        for (int place = 0; place < PLACES; place++) {
            // L'origine du cube est au centre de sa face du bas : le tirant d'eau est la surface moins elle.
            Entity caisse = minecraft.level.getEntity(ids[place]);
            tirant[place] = SURFACE - caisse.getY();
            fin[place][0] = caisse.getX();
            fin[place][1] = caisse.getZ();
            if (caisse instanceof AxionEntity axion) {
                org.joml.Vector3f haut = axion.orientation().transform(new org.joml.Vector3f(0f, 1f, 0f));
                fin[place][2] = Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, haut.y()))));
            }
            if (secondes >= Etape.CHUTE.duree + Etape.REPOS.duree - 10.0) {
                boolean premier = tirantMax[place] == 0.0 && tirantMin[place] == 0.0;
                tirantMin[place] = premier ? tirant[place] : Math.min(tirantMin[place], tirant[place]);
                tirantMax[place] = premier ? tirant[place] : Math.max(tirantMax[place], tirant[place]);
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
            case CHUTE -> "Quatre caisses plates tombent : 300, 450, 700 kg/m³ dans l'eau, 1 500 kg/m³ dans la lave";
            case REPOS -> "Chacune s'enfonce de sa densité relative, puis l'eau l'amortit";
        };
    }

    private static String valeurs() {
        return String.format(Locale.ROOT,
                "enfoncement attendu / mesuré : 0,150 / %.3f   ·   0,225 / %.3f   ·   0,350 / %.3f   ·   lave 0,250 / %.3f m",
                tirant[0], tirant[1], tirant[2], tirant[3]);
    }

    /** Le tirant d'eau de chaque caisse vaut sa densité relative fois sa hauteur, à trois centimètres près. */
    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        for (int place = 0; place < PLACES; place++) {
            double attendu = DENSITES[place] / FLUIDES[place] * HAUTEUR;
            if (Math.abs(tirant[place] - attendu) > 0.03) {
                faute.append(String.format(Locale.ROOT, "%s : tirant %.3f, attendu %.3f ; ", DEFINITIONS[place],
                        tirant[place], attendu));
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
                        + " \"tirants\": [%.4f, %.4f, %.4f, %.4f], \"repos_min\": [%.4f, %.4f, %.4f, %.4f],"
                        + " \"repos_max\": [%.4f, %.4f, %.4f, %.4f], \"fin_x_z_inclinaison\": %s}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", tirant[0], tirant[1], tirant[2],
                tirant[3], tirantMin[0], tirantMin[1], tirantMin[2], tirantMin[3], tirantMax[0], tirantMax[1],
                tirantMax[2], tirantMax[3], java.util.Arrays.deepToString(fin));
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
