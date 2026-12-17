package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.physics.BogieReport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.GameType;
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
 * Le film de la tranche 2 d'ADR-218 : un wagonnet d'essai ({@code axion:test/rails/wagonnet_retenu}) posé sur des rails de
 * Minecraft ; le courant arrive, les rails motorisés le poussent, il passe une bosse, prend un virage et touche le heurtoir du
 * bout de la voie, qui le renvoie.
 *
 * <p>Le film se juge sur ce que le serveur rapporte du bogie — sur la voie, vitesse, chemin — et sur la pose du wagonnet
 * après le virage. Il écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=rails} ; le lancement Gradle
 * {@code runFilmRails} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesRails {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "rails".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-rails";
    private static final String WAGONNET = "axion:test/rails/wagonnet_retenu";
    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);
    /** La ligne : de z = 0 à z = {@link #COUDE} le long de +Z, puis le long de +X jusqu'à x = {@link #FIN_X}. */
    private static final int COUDE = 26;
    private static final int FIN_X = 12;
    /** Les rails motorisés, de z = 0 à z = 5 ; la bosse, d'un bloc, de z = 13 à z = 16. */
    private static final int MOTORISES = 5;
    private static final int BOSSE_DEBUT = 13;
    private static final int BOSSE_FIN = 16;
    private static final Vec3 DEPART = new Vec3(0.5, SOL + 1.0 / 16.0 + 0.3, 1.5);
    private static final double DUREE = 10.0;
    /** Le moment où les rails motorisés reçoivent leur courant : avant, le wagonnet attend, posé. */
    private static final double COURANT = 1.5;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PRET, TOURNAGE, FIN }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile RuntimeException fauteServeur;
    private static volatile AxionEntity wagon;
    private static volatile BogieReport rapport;
    private static Tournage tournage;
    private static Entity camera;
    private static double vitesseMax;
    private static boolean derailleUneFois;
    private static boolean surLaVoieALaFin;
    private static double xFinal = Double.NaN;
    private static double xMax = Double.NEGATIVE_INFINITY;
    private static double hauteurMax = Double.NEGATIVE_INFINITY;
    private static boolean courantDonne;

    private FilmDesRails() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event image du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de l'image
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLesRails(TickEvent.RenderTickEvent event) {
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
     * Le film ne se joue jamais en pause, et aucun message ne couvre l'image.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void veillerAuxRails(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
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

    private static ServerPlayer joueur(Minecraft minecraft) {
        return minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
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
                if (decorPret && depuis(4.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (depuis(60.0)) {
                    throw new IllegalStateException("definition indisponible : voir le journal");
                }
                auServeur(minecraft, () -> poser(minecraft));
                if (wagon != null) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    passer(Phase.PRET);
                }
            }
            case PRET -> {
                if (minecraft.level.getEntity(wagon.getId()) != null && depuis(1.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, véhicules sur rails");
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    /** Le décor : un sol de pierre, la bosse, les blocs de redstone sous les rails motorisés, puis les rails, dans l'ordre. */
    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        level.setWeatherParameters(20 * 60 * 20, 0, false, false);
        for (int x = -6; x <= FIN_X + 4; x++) {
            for (int z = -4; z <= COUDE + 6; z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(x + z, 2) == 0 ? Blocks.SMOOTH_STONE : Blocks.STONE).defaultBlockState());
            }
        }
        for (int z = BOSSE_DEBUT; z <= BOSSE_FIN; z++) {
            level.setBlockAndUpdate(new BlockPos(0, SOL, z), Blocks.STONE.defaultBlockState());
        }
        for (int z = 0; z <= COUDE; z++) {
            boolean bosse = z >= BOSSE_DEBUT && z <= BOSSE_FIN;
            BlockPos at = new BlockPos(0, bosse ? SOL + 1 : SOL, z);
            level.setBlockAndUpdate(at, (z <= MOTORISES ? Blocks.POWERED_RAIL : Blocks.RAIL).defaultBlockState());
        }
        for (int x = 1; x <= FIN_X; x++) {
            level.setBlockAndUpdate(new BlockPos(x, SOL, COUDE), Blocks.RAIL.defaultBlockState());
        }
        ServerPlayer joueur = joueur(minecraft);
        // Un joueur en jeu, derrière la caméra : un spectateur n'observe rien (ADR-123 §2), et sans observateur la
        // gestion d'activité endort le wagonnet.
        joueur.setGameMode(GameType.CREATIVE);
        joueur.getAbilities().flying = true;
        joueur.onUpdateAbilities();
        joueur.teleportTo(level, -11.0, SOL + 1.0, 12.0, -90f, 0f);
        decorPret = true;
    }

    private static void poser(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            if (wagon == null) {
                // Un demi-tour autour de y : l'avant du modèle (-Z) regarde vers +Z, le long de la voie.
                wagon = AssembliesDeTest.poser(level, WAGONNET, DEPART, new float[] {0f, 1f, 0f, 0f});
            }
        } catch (IllegalStateException pasEncore) {
            // La definition attend encore sa compilation : on repasse à l'image suivante.
        }
    }

    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null || camera == null || wagon == null
                || !(minecraft.level.getEntity(wagon.getId()) instanceof AxionEntity vehicule)) {
            return;
        }
        minecraft.options.hideGui = true;
        AxionEntity.RenderPose dessinee = vehicule.renderPose(partiel);
        Vec3 cible = new Vec3(dessinee.x(), dessinee.y() + 0.3, dessinee.z());
        Vec3 oeil = new Vec3(cible.x - 6.5, SOL + 3.2, cible.z - 3.5);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 vers = cible.subtract(oeil);
        float lacet = (float) Math.toDegrees(Math.atan2(-vers.x, vers.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z)));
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

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        if (!courantDonne && secondes >= COURANT) {
            courantDonne = true;
            // Des blocs de redstone sous les rails motorisés : ils s'allument, et le wagonnet part.
            auServeur(minecraft, () -> {
                ServerLevel level = minecraft.getSingleplayerServer().overworld();
                for (int z = 0; z <= MOTORISES; z++) {
                    level.setBlockAndUpdate(new BlockPos(0, SOL - 1, z), Blocks.REDSTONE_BLOCK.defaultBlockState());
                }
            });
        }
        auServeur(minecraft, () -> {
            List<BogieReport> rapports = wagon.bogieReports();
            rapport = rapports.isEmpty() ? null : rapports.get(0);
        });
        BogieReport lu = rapport;
        if (lu != null) {
            vitesseMax = Math.max(vitesseMax, Math.abs(lu.speed()));
            derailleUneFois |= lu.derailed();
        }
        hauteurMax = Math.max(hauteurMax, wagon.getY() - DEPART.y);
        xMax = Math.max(xMax, wagon.getX());
        if (tournage.imageAttendue()) {
            String valeurs = lu == null ? WAGONNET : String.format(Locale.ROOT,
                    "%s   ·   %s   ·   %.1f m/s   ·   %.1f blocs parcourus   ·   pente %+.2f", WAGONNET,
                    lu.onTrack() ? "sur la voie" : lu.derailed() ? "déraillé" : "cherche sa voie", Math.abs(lu.speed()),
                    Math.abs(lu.travel()), lu.grade());
            tournage.capturer(minecraft.getMainRenderTarget(), legende(secondes), valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (secondes >= DUREE) {
            surLaVoieALaFin = lu != null && lu.onTrack();
            xFinal = wagon.getX();
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
        }
    }

    private static String legende(double secondes) {
        double z = wagon.getZ();
        if (secondes < COURANT + 0.3) {
            return "Un wagonnet AXION posé sur des rails de Minecraft : son bogie trouve la voie";
        }
        if (z < MOTORISES + 1) {
            return "Le courant arrive : les rails motorisés le poussent, parce qu'il le déclare (powered_rail)";
        }
        if (z < BOSSE_FIN + 2) {
            return "La pente se raccorde en douceur : il monte et redescend sans quitter la voie";
        }
        if (wagon.getX() < 2.0) {
            return "Un virage de rail : un quart de cercle, pris sans perdre la vitesse";
        }
        return "Au bout de la voie, le heurtoir l'arrête et le renvoie";
    }

    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        if (vitesseMax < 6.0) {
            faute.append(String.format(Locale.ROOT, "vitesse maximale %.2f m/s ; ", vitesseMax));
        }
        if (derailleUneFois || !surLaVoieALaFin) {
            faute.append("déraillé en route ou hors de la voie à la fin ; ");
        }
        // Le heurtoir est au bout du dernier rail, x = FIN_X + 1 ; le wagonnet y arrive à son demi-empattement près.
        if (!(xMax > FIN_X + 0.5)) {
            faute.append(String.format(Locale.ROOT, "n'a pas atteint le heurtoir : x au plus %.2f ; ", xMax));
        }
        if (!(hauteurMax > 0.8)) {
            faute.append(String.format(Locale.ROOT, "la bosse n'a pas été passée (%.2f) ; ", hauteurMax));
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
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"vitesse_max\": %.2f, \"x_max\": %.2f, \"x_final\": %.2f,"
                        + " \"hauteur_max\": %.2f, \"sur_la_voie\": %b, \"deraille\": %b}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", vitesseMax, xMax, xFinal, hauteurMax,
                surLaVoieALaFin, derailleUneFois);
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
