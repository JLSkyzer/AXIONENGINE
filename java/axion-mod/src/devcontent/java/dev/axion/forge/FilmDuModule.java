package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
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
 * Le film de la tranche 3 d'ADR-218 : un module de voie à aiguillage ({@code axion:test/rails/module_aiguillage}), deux
 * wagonnets de mine ({@code axion:test/rails/wagonnet_mine}). Le premier attend sur le lanceur ; la variable
 * {@code depart} le met en marche, {@code aiguille} l'envoie à gauche, dans la courbe, où le frein le ralentit jusqu'au
 * heurtoir. Le second, l'aiguillage remis tout droit, file jusqu'au heurtoir de la branche droite, qui l'arrête sans le
 * renvoyer.
 *
 * <p>Le film se juge sur ce que le serveur rapporte des bogies et sur les poses. Il écrit {@code termine.json} et
 * s'arrête. Inerte sans {@code -Daxion.film=module} ; le lancement Gradle {@code runFilmModule} la pose. Rien ici ne part
 * dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDuModule {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "module".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-module";
    private static final String MODULE = "axion:test/rails/module_aiguillage";
    private static final String MINE = "axion:test/rails/wagonnet_mine";
    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);
    /** L'origine du module : son tronc part de z = 0 vers −Z, sur la colonne x = 0. */
    private static final Vec3 ORIGINE = new Vec3(0.5, SOL, 0.0);
    /** Le wagonnet sur le lanceur, au-dessus du rail. */
    private static final Vec3 DEPART = new Vec3(0.5, SOL + 0.125, -1.2);
    private static final float[] DROIT = {0f, 0f, 0f, 1f};
    private static final double LANCEMENT = 1.5;
    private static final double SECOND = 7.0;
    private static final double DUREE = 13.0;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PRET, TOURNAGE, FIN }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile RuntimeException fauteServeur;
    private static volatile AxionEntity module;
    private static volatile AxionEntity premier;
    private static volatile AxionEntity second;
    private static volatile BogieReport rapportPremier;
    private static volatile BogieReport rapportSecond;
    private static Tournage tournage;
    private static Entity camera;
    private static boolean lance;
    private static boolean secondPose;
    private static double vitesseMax;
    private static double xPremier = Double.NaN;
    private static double zPremier = Double.NaN;
    private static double vitessePremier = Double.NaN;
    private static double zSecondAuBout = Double.NaN;
    private static double zSecondFin = Double.NaN;
    private static boolean derailles;

    private FilmDuModule() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event image du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de l'image
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLeModule(TickEvent.RenderTickEvent event) {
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
     * Le film ne se joue jamais en pause, et aucun message ne couvre l'image.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void veillerAuModule(TickEvent.ClientTickEvent event) {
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

    private static Assembly vue(AxionEntity entite) {
        return AxionApi.get().assemblies().byEntity(entite).orElseThrow();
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
                if (decorPret && depuis(3.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (depuis(60.0)) {
                    throw new IllegalStateException("definitions indisponibles : voir le journal");
                }
                auServeur(minecraft, () -> poser(minecraft));
                if (module != null && premier != null) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    passer(Phase.PRET);
                }
            }
            case PRET -> {
                if (minecraft.level.getEntity(premier.getId()) != null && rapportPremier != null
                        && rapportPremier.onTrack() && depuis(1.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"),
                            "AXION ENGINE, voies des modèles et aiguillages");
                    passer(Phase.TOURNAGE);
                }
                lireLesBogies(minecraft);
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    /** Le décor : un sol de pierre polie sous le module, du gazon autour. */
    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        level.setWeatherParameters(20 * 60 * 20, 0, false, false);
        for (int x = -12; x <= 4; x++) {
            for (int z = -16; z <= 3; z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(x + z, 2) == 0 ? Blocks.SMOOTH_STONE : Blocks.STONE).defaultBlockState());
            }
        }
        // Un joueur en jeu, derrière la caméra : sans observateur, la gestion d'activité endort les assemblies.
        ServerPlayer joueur = joueur(minecraft);
        joueur.setGameMode(GameType.CREATIVE);
        joueur.getAbilities().flying = true;
        joueur.onUpdateAbilities();
        joueur.teleportTo(level, 8.0, SOL + 2.0, 6.0, 135f, 20f);
        decorPret = true;
    }

    private static void poser(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            if (module == null) {
                module = AssembliesDeTest.poser(level, MODULE, ORIGINE, DROIT);
            }
            if (premier == null) {
                premier = AssembliesDeTest.poser(level, MINE, DEPART, DROIT);
            }
        } catch (IllegalStateException pasEncore) {
            // Les definitions attendent encore leur compilation : on repasse à l'image suivante.
        }
    }

    private static void lireLesBogies(Minecraft minecraft) {
        auServeur(minecraft, () -> {
            rapportPremier = premier(premier);
            if (second != null) {
                rapportSecond = premier(second);
            }
        });
    }

    private static BogieReport premier(AxionEntity wagon) {
        List<BogieReport> rapports = wagon.bogieReports();
        return rapports.isEmpty() ? null : rapports.get(0);
    }

    /** Une caméra fixe, haute, au coin du module : tout le module se voit, tronc, courbe et branche droite. */
    private static void cadrer(Minecraft minecraft) {
        if (minecraft.player == null || camera == null) {
            return;
        }
        minecraft.options.hideGui = true;
        Vec3 oeil = new Vec3(4.5, SOL + 5.0, 2.5);
        Vec3 cible = new Vec3(-2.5, SOL, -6.5);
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
        lireLesBogies(minecraft);
        if (!lance && secondes >= LANCEMENT) {
            lance = true;
            auServeur(minecraft, () -> {
                vue(module).variables().set("aiguille", 1);
                vue(module).variables().set("depart", 1);
            });
        }
        if (!secondPose && secondes >= SECOND) {
            secondPose = true;
            auServeur(minecraft, () -> {
                vue(module).variables().set("aiguille", 0);
                second = AssembliesDeTest.poser(minecraft.getSingleplayerServer().overworld(), MINE, DEPART, DROIT);
            });
        }
        BogieReport un = rapportPremier;
        BogieReport deux = rapportSecond;
        for (BogieReport lu : new BogieReport[] {un, deux}) {
            if (lu != null) {
                vitesseMax = Math.max(vitesseMax, Math.abs(lu.speed()));
                derailles |= lu.derailed();
            }
        }
        if (secondes >= SECOND - 0.5 && Double.isNaN(xPremier)) {
            xPremier = premier.getX();
            zPremier = premier.getZ();
            vitessePremier = un == null ? Double.NaN : Math.abs(un.speed());
        }
        if (second != null && secondes >= DUREE - 1.0 && Double.isNaN(zSecondAuBout)) {
            zSecondAuBout = second.getZ();
        }
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(secondes), valeurs(un, deux),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (secondes >= DUREE) {
            zSecondFin = second == null ? Double.NaN : second.getZ();
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
        }
    }

    private static String nomDeSection(BogieReport lu) {
        return switch (lu.section()) {
            case 1 -> "chaîne";
            case 2 -> "frein";
            case 3 -> "gare";
            case 4 -> "lanceur";
            default -> "—";
        };
    }

    private static String valeurs(BogieReport un, BogieReport deux) {
        StringBuilder texte = new StringBuilder();
        for (BogieReport lu : new BogieReport[] {un, deux}) {
            if (lu == null) {
                continue;
            }
            if (!texte.isEmpty()) {
                texte.append("     ");
            }
            texte.append(String.format(Locale.ROOT, "%s : %.1f m/s · section %s",
                    lu == un ? "wagonnet 1" : "wagonnet 2", Math.abs(lu.speed()), nomDeSection(lu)));
        }
        return texte.isEmpty() ? MINE : texte.toString();
    }

    private static String legende(double secondes) {
        if (secondes < LANCEMENT) {
            return "Un module de voie AXION : des voies tracées par les nodes du modèle, un aiguillage, des sections";
        }
        if (secondes < 3.5) {
            return "var.depart met le lanceur en marche ; var.aiguille envoie le wagonnet à gauche";
        }
        if (secondes < SECOND) {
            return "Dans la courbe, puis le frein le ralentit jusqu'au heurtoir";
        }
        if (secondes < SECOND + 2.0) {
            return "L'aiguillage revient tout droit ; un second wagonnet part";
        }
        return "Le heurtoir l'arrête sans le renvoyer";
    }

    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        if (derailles) {
            faute.append("un wagonnet a déraillé ; ");
        }
        if (vitesseMax < 5.0) {
            faute.append(String.format(Locale.ROOT, "vitesse maximale %.2f m/s ; ", vitesseMax));
        }
        // La branche gauche longe z = −11, de x = −4,5 à −8,5.
        if (!(xPremier < -4.0) || !(Math.abs(zPremier + 11.0) < 0.05) || !(vitessePremier <= 0.6)) {
            faute.append(String.format(Locale.ROOT, "le premier n'est pas freiné dans la branche gauche : x %.2f, z %.2f,"
                    + " %.2f m/s ; ", xPremier, zPremier, vitessePremier));
        }
        // Le bout de la branche droite est à z = −14 ; l'essieu avant, à 0,38 devant le centre.
        if (!(Math.abs(zSecondFin + 13.62) < 0.05) || !(Math.abs(zSecondFin - zSecondAuBout) < 0.01)) {
            faute.append(String.format(Locale.ROOT, "le second n'est pas arrêté au heurtoir : z %.3f puis %.3f ; ",
                    zSecondAuBout, zSecondFin));
        }
        return faute.isEmpty() ? null : faute.toString();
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
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"vitesse_max\": %.2f, \"premier\": [%.3f, %.3f,"
                        + " %.3f], \"second\": [%.3f, %.3f], \"deraille\": %b}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", vitesseMax, xPremier, zPremier,
                vitessePremier, zSecondAuBout, zSecondFin, derailles);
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
