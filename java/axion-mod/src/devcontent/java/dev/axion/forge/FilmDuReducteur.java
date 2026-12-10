package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.net.AssemblyState;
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
 * Le film du réducteur d'exemple (ADR-201, amendement A67, axe Créateur d'ADR-188) : {@code axion:example/gearbox}, posé
 * face à la caméra, son moteur sur le petit pignon de gauche. Deux étages de rapport 1/3 : la grande roue du milieu tourne
 * trois fois moins vite, en sens inverse, la roue de sortie neuf fois moins vite, dans le sens du moteur. Le film suit le
 * chemin de chaque roue dans l'état que le serveur publie, se juge sur le rapport de la sortie au moteur (1/9, à 10 % près),
 * écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=reducteur} ; le lancement Gradle
 * {@code runFilmReducteur} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDuReducteur {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "reducteur".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-reducteur";
    private static final String DEFINITION = "axion:example/gearbox";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    /** Les trois roues, du moteur à la sortie, par le node racine de leur corps. */
    private static final String[] ROUES = {"pignon_moteur", "roue_intermediaire", "roue_sortie"};

    /** La durée du tournage, en secondes. */
    private static final double DUREE = 14.0;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean posee;
    private static volatile boolean demandee;
    private static volatile int id;
    private static volatile RuntimeException fauteServeur;

    private static Tournage tournage;
    private static Entity camera;

    /** Le chemin de chaque roue depuis le début du tournage, lu au serveur à chaque tick. */
    private static final double[] parcouru = new double[ROUES.length];
    private static final double[] dernier = new double[ROUES.length];
    private static volatile boolean suivi;

    private FilmDuReducteur() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLeReducteur(TickEvent.RenderTickEvent event) {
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
    public static void veillerAuReducteur(TickEvent.ClientTickEvent event) {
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
     * Le chemin des roues se lit au serveur, à la fin de chacun de ses ticks : l'état qu'il publie.
     *
     * @param event tick du serveur
     */
    @SubscribeEvent
    public static void suivreLesRoues(TickEvent.ServerTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || !posee || phase != Phase.TOURNAGE) {
            return;
        }
        if (!(event.getServer().overworld().getEntity(id) instanceof AxionEntity reducteur)) {
            return;
        }
        AssemblyState etat = reducteur.netState();
        if (etat == null) {
            return;
        }
        for (int roue = 0; roue < ROUES.length; roue++) {
            double angle = angle(reducteur, etat, ROUES[roue]);
            if (suivi) {
                double ecart = angle - dernier[roue];
                parcouru[roue] += ecart - 2 * Math.PI * Math.floor((ecart + Math.PI) / (2 * Math.PI));
            }
            dernier[roue] = angle;
        }
        suivi = true;
    }

    /** L'angle autour de z du corps dont {@code node} est la racine. */
    private static double angle(AxionEntity reducteur, AssemblyState etat, String node) {
        int rang = AxionEntities.nodeNames(reducteur.definitionId()).orElseThrow().indexOf(node);
        float[] q = etat.bodies().stream().filter(corps -> corps.node() == rang).findFirst()
                .orElseThrow(() -> new IllegalStateException("pas de corps " + node)).quaternion();
        return 2 * Math.atan2(q[2], q[3]);
    }

    /** La caméra, face au réducteur, qui glisse à peine de côté : les trois roues restent dans le cadre. */
    private static void cadrer(Minecraft minecraft) {
        if (camera == null) {
            return;
        }
        double secondes = tournage == null ? 0.0 : (System.nanoTime() - tournage.debut()) / 1e9;
        Vec3 oeil = new Vec3(0.5 + 0.8 * Math.sin(secondes * 0.25), SOL + 1.8, 5.2);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 vise = new Vec3(0.5, SOL + 1.25, 0.5).subtract(oeil);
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
                    throw new IllegalStateException(DEFINITION + " indisponible : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                if (!posee && !demandee) {
                    demandee = true;
                    auServeur(minecraft, () -> poserLeReducteur(minecraft));
                }
                // Le modèle se prépare chez le client avant sa première image, et le moteur prend sa vitesse.
                if (posee && minecraft.level.getEntity(id) != null && depuis(6.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-201");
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
        for (int x = -8; x <= 8; x++) {
            for (int z = -6; z <= 10; z++) {
                boolean damier = ((x + z) & 1) == 0;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (damier ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(0.5, SOL + 2.0, 9.0);
        decorPret = true;
    }

    private static void poserLeReducteur(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            id = AssembliesDeTest.poser(level, DEFINITION, new Vec3(0.5, SOL, 0.5), new float[] {0f, 0f, 0f, 1f})
                    .getId();
            posee = true;
        } catch (IllegalStateException pasEncore) {
            // La definition attend encore sa compilation : on repasse à la frame suivante.
            demandee = false;
        }
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(secondes), valeurs(),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (secondes >= DUREE) {
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
        }
    }

    private static String legende(double secondes) {
        if (secondes < 5.0) {
            return "axion:example/gearbox : un moteur sur le petit pignon, deux étages de rapport 1/3";
        }
        if (secondes < 10.0) {
            return "La grande roue du milieu tourne trois fois moins vite, en sens inverse";
        }
        return "La roue de sortie : neuf fois moins vite, dans le sens du moteur";
    }

    private static String valeurs() {
        double moteur = parcouru[0];
        return String.format(Locale.ROOT, "chemin du moteur %.1f rad   ·   milieu %.2f rad   ·   sortie %.2f rad"
                        + "   ·   sortie / moteur %s",
                moteur, parcouru[1], parcouru[2],
                Math.abs(moteur) < 0.5 ? "—" : String.format(Locale.ROOT, "%.3f", parcouru[2] / moteur));
    }

    /** La sortie fait un neuvième du chemin du moteur, dans son sens, à 10 % près ; le milieu un tiers, à l'envers. */
    private static String jugement() {
        double moteur = parcouru[0];
        if (Math.abs(moteur) < 2.0) {
            return String.format(Locale.ROOT, "le moteur n'a fait que %.2f rad", moteur);
        }
        double sortie = parcouru[2] / moteur;
        double milieu = parcouru[1] / moteur;
        StringBuilder faute = new StringBuilder();
        if (Math.abs(sortie - 1.0 / 9) > 0.1 / 9) {
            faute.append(String.format(Locale.ROOT, "sortie / moteur %.4f au lieu de 0,111 ; ", sortie));
        }
        if (Math.abs(milieu + 1.0 / 3) > 0.1 / 3) {
            faute.append(String.format(Locale.ROOT, "milieu / moteur %.4f au lieu de -0,333 ; ", milieu));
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
                        + " \"chemins\": [%.4f, %.4f, %.4f]}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", parcouru[0], parcouru[1], parcouru[2]);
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
