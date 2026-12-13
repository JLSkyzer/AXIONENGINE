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
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
 * Le film de la luge à réaction d'exemple (ADR-204, tranche 2) : le joueur vise son flanc et clique, il est au siège ; il
 * pousse — vu du siège, puis de l'extérieur, la flamme sort et s'allume avec {@code thruster.tuyere.ratio} — ; il freine :
 * la poussée passe en inverse, la luge ralentit et s'arrête sur la glace ; il relâche, la flamme s'éteint.
 *
 * <p>Le film se juge sur ce qui se passe — le clic assoit, la luge avance, la tuyère monte au plein, la poussée inverse
 * l'arrête, la caméra la tient — ; la flamme se juge à l'image. Il écrit {@code termine.json} et s'arrête. Inerte sans
 * {@code -Daxion.film=luge} ; le lancement Gradle {@code runFilmLuge} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLaLuge {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "luge".equals(System.getProperty("axion.film"));

    /** Diagnostic des saccades : le tournage se joue sans écrire d'image ({@code -Daxion.film.sansImages=true}). */
    private static final boolean SANS_IMAGES = Boolean.getBoolean("axion.film.sansImages");

    /** Un intervalle entre deux images du fil de rendu au-delà duquel le film le journalise, en nanosecondes. */
    private static final long SACCADE_NS = TimeUnit.MILLISECONDS.toNanos(100);

    private static volatile long derniereImage;

    /** La saccade en cours a déjà ses piles au journal. */
    private static volatile boolean pilesEcrites;

    static {
        if (ACTIF) {
            // Diagnostic des saccades : un guet hors du fil de rendu écrit où en sont le fil de rendu et le serveur intégré
            // quand une image tarde plus de 300 ms — ce qui les retient, pris sur le fait.
            Thread guet = new Thread(() -> {
                while (true) {
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException fin) {
                        return;
                    }
                    long ecart = System.nanoTime() - derniereImage;
                    if (FilmDeLaLuge.phase != Phase.TOURNAGE || derniereImage == 0 || ecart < TimeUnit.MILLISECONDS.toNanos(300)) {
                        pilesEcrites = false;
                        continue;
                    }
                    if (pilesEcrites) {
                        continue;
                    }
                    pilesEcrites = true;
                    StringBuilder piles = new StringBuilder();
                    Thread.getAllStackTraces().forEach((fil, pile) -> {
                        if (fil.getName().equals("Render thread") || fil.getName().equals("Server thread")) {
                            piles.append("\n  -- ").append(fil.getName()).append(" (").append(fil.getState()).append(")");
                            for (int i = 0; i < Math.min(40, pile.length); i++) {
                                piles.append("\n     at ").append(pile[i]);
                            }
                        }
                    });
                    LOGGER.info("[film] image en retard de {} ms, les piles :{}", ecart / 1_000_000, piles);
                }
            }, "AXION film guet");
            guet.setDaemon(true);
            guet.start();
        }
    }
    private static long gcAvant;
    private static int saccades;
    private static long pireSaccadeNs;
    private static final String MONDE = "axion-film-luge";
    private static final String DEFINITION = "axion:example/jet_sled";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    /** Le départ de la luge ; elle part vers +Z. */
    private static final Vec3 DEPART = new Vec3(0.5, SOL + 0.05, 2.5);

    /** Sous cette vitesse, en m/s, la luge est arrêtée : le pilote lâche le frein. */
    private static final double ARRETEE = 0.25;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PLACE, TOURNAGE, FIN }

    private enum Etape {
        VISE(2.0), CLIC(1.5), SIEGE(2.5), DEHORS(1.8), FREINE(14.0), ARRET(2.5);

        final double duree;

        Etape(double duree) {
            this.duree = duree;
        }
    }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean placee;
    private static volatile RuntimeException fauteServeur;
    private static volatile int id = -1;
    private static volatile AxionEntity serveur;

    private static Etape etape = Etape.VISE;
    private static double debutEtape;
    private static boolean clique;
    private static boolean assisAuClic;
    private static double zDepart;
    private static double parcours;
    private static double vitesseMax;
    private static float niveauMax;
    private static float niveauInverse;
    private static double vitesseFinale = Double.NaN;
    private static Tournage tournage;
    private static Entity camera;
    private static String cameraEgaree;

    private FilmDeLaLuge() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLaLuge(TickEvent.RenderTickEvent event) {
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
        mesurer(minecraft);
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
    public static void veillerALaLuge(TickEvent.ClientTickEvent event) {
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
     * Diagnostic des saccades : l'intervalle entre deux images du fil de rendu, journalisé au-delà de 100 ms pendant le
     * tournage, avec le temps de ramasse-miettes écoulé entre elles, la file d'écriture des images, la charge du
     * processeur, la position de la luge et ce que le rendu de Minecraft a en chantier.
     */
    private static void mesurer(Minecraft minecraft) {
        long maintenant = System.nanoTime();
        long gc = 0;
        for (java.lang.management.GarbageCollectorMXBean bean
                : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            gc += Math.max(0, bean.getCollectionTime());
        }
        long ecart = maintenant - derniereImage;
        if (phase == Phase.TOURNAGE && derniereImage != 0 && ecart > SACCADE_NS) {
            saccades++;
            pireSaccadeNs = Math.max(pireSaccadeNs, ecart);
            double cpu = -1;
            double cpuSysteme = -1;
            if (java.lang.management.ManagementFactory.getOperatingSystemMXBean()
                    instanceof com.sun.management.OperatingSystemMXBean os) {
                cpu = os.getProcessCpuLoad();
                cpuSysteme = os.getCpuLoad();
            }
            Entity luge = minecraft.level == null ? null : minecraft.level.getEntity(id);
            LOGGER.info("[film] saccade de {} ms à {} s ({}) : GC {} ms, file d'écriture {}, CPU processus {} %,"
                            + " CPU machine {} %, luge z={}, rendu : {}", ecart / 1_000_000,
                    String.format(Locale.ROOT, "%.2f", tournage == null ? 0.0 : (maintenant - tournage.debut()) / 1e9),
                    etape, gc - gcAvant, tournage == null ? -1 : tournage.enAttente(), Math.round(cpu * 100),
                    Math.round(cpuSysteme * 100), luge == null ? "?" : String.format(Locale.ROOT, "%.1f", luge.getZ()),
                    minecraft.levelRenderer.getChunkStatistics());
        }
        derniereImage = maintenant;
        gcAvant = gc;
    }

    /** Vrai quand l'image est celle du joueur : à pied avant le clic, puis au siège. */
    private static boolean aLaPremierePersonne() {
        return etape == Etape.VISE || etape == Etape.CLIC || etape == Etape.SIEGE;
    }

    /** Où le joueur se tient avant de cliquer : du côté +X de la luge, la caméra extérieure est du côté -X. */
    private static Vec3 posteDuJoueur() {
        return new Vec3(DEPART.x + 2.0, SOL, DEPART.z);
    }

    /** Le point visé : le flanc de la coque. */
    private static Vec3 flanc() {
        return new Vec3(DEPART.x + 0.4, SOL + 0.35, DEPART.z);
    }

    private static float[] regard(Vec3 oeil, Vec3 cible) {
        Vec3 vers = cible.subtract(oeil);
        float lacet = (float) Math.toDegrees(Math.atan2(-vers.x, vers.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z)));
        return new float[] {lacet, tangage};
    }

    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null) {
            return;
        }
        if (aLaPremierePersonne()) {
            minecraft.options.setCameraType(CameraType.FIRST_PERSON);
            minecraft.options.hideGui = false;
            if (minecraft.getCameraEntity() != minecraft.player) {
                minecraft.setCameraEntity(minecraft.player);
            }
            if (minecraft.player.getVehicle() == null) {
                float[] vue = regard(minecraft.player.getEyePosition(partiel), flanc());
                minecraft.player.setYRot(vue[0]);
                minecraft.player.setXRot(vue[1]);
                minecraft.player.yRotO = vue[0];
                minecraft.player.xRotO = vue[1];
            } else {
                // Au siège, le regard droit devant, vers +Z, un peu plongeant : la piste défile.
                minecraft.player.setYRot(0f);
                minecraft.player.setXRot(12f);
                minecraft.player.yRotO = 0f;
                minecraft.player.xRotO = 12f;
            }
            return;
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
        minecraft.options.hideGui = true;
        Entity vehicule = minecraft.level.getEntity(id);
        if (vehicule == null || camera == null) {
            return;
        }
        // De trois quarts arrière, du côté -X : la luge va vers la droite de l'image, sa flamme vers la caméra.
        Vec3 cible = vehicule.getPosition(partiel).add(0.0, 0.45, 0.2);
        Vec3 oeil = new Vec3(cible.x - 3.4, SOL + 1.35, cible.z - 2.2);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        float[] vue = regard(oeil, cible);
        camera.setYRot(vue[0]);
        camera.setXRot(vue[1]);
        camera.yRotO = vue[0];
        camera.xRotO = vue[1];
        if (camera instanceof ArmorStand support) {
            support.yHeadRot = vue[0];
            support.yHeadRotO = vue[0];
        }
        if (minecraft.getCameraEntity() != camera) {
            minecraft.setCameraEntity(camera);
        }
    }

    /** La caméra extérieure regarde la luge : un film qui ne la montre pas échoue. */
    private static void verifierLeCadre(Minecraft minecraft) {
        Entity vehicule = minecraft.level.getEntity(id);
        if (cameraEgaree != null || vehicule == null || aLaPremierePersonne()) {
            return;
        }
        net.minecraft.client.Camera vue = minecraft.gameRenderer.getMainCamera();
        Vec3 vers = vehicule.getBoundingBox().getCenter().subtract(vue.getPosition()).normalize();
        double angle = Math.toDegrees(Math.acos(Math.min(1.0, vers.dot(new Vec3(vue.getLookVector())))));
        if (angle > 40.0) {
            cameraEgaree = String.format(Locale.ROOT, "%s : la luge est à %.0f° de l'axe de la vue", etape, angle);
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
                if (decorPret && depuis(4.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(60)) {
                    throw new IllegalStateException("la luge est indisponible : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                auServeur(minecraft, () -> poserLaLuge(minecraft));
                if (id >= 0 && depuis(3.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    placer(minecraft);
                    passer(Phase.PLACE);
                }
            }
            case PLACE -> {
                if (placee && minecraft.level.getEntity(id) != null && depuis(4.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"),
                            "AXION ENGINE, luge à réaction d'exemple");
                    debutEtape = 0.0;
                    etape = Etape.VISE;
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
        level.setDayTime(12800);
        int voie = (int) Math.floor(DEPART.x);
        for (int x = voie - 6; x <= voie + 6; x++) {
            for (int z = -6; z <= 170; z++) {
                // Des bandes de glace bleue et de glace compacte tous les deux blocs : l'avance se lit au sol.
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(z, 4) < 2 ? Blocks.BLUE_ICE : Blocks.PACKED_ICE).defaultBlockState());
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0)
                .teleportTo(DEPART.x + 3.0, SOL + 2.0, DEPART.z);
        decorPret = true;
    }

    private static void poserLaLuge(Minecraft minecraft) {
        if (id >= 0) {
            return;
        }
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            // Un demi-tour autour de y : l'avant du modèle (-Z) regarde vers +Z.
            serveur = AssembliesDeTest.poser(level, DEFINITION, DEPART, new float[] {0f, 1f, 0f, 0f});
            id = serveur.getId();
        } catch (IllegalStateException pasEncore) {
            // La definition attend encore sa compilation : on repasse à la frame suivante.
        }
    }

    /** Le joueur à pied, à côté de la luge. */
    private static void placer(Minecraft minecraft) {
        placee = false;
        auServeur(minecraft, () -> {
            ServerPlayer joueur = minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
            joueur.stopRiding();
            joueur.getAbilities().flying = false;
            joueur.onUpdateAbilities();
            Vec3 poste = posteDuJoueur();
            float[] vue = regard(poste.add(0.0, joueur.getEyeHeight(), 0.0), flanc());
            joueur.teleportTo(minecraft.getSingleplayerServer().overworld(), poste.x, poste.y, poste.z, vue[0], vue[1]);
            placee = true;
        });
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        Entity entite = minecraft.level.getEntity(id);
        if (!(entite instanceof AxionEntity vehicule)) {
            throw new IllegalStateException("la luge a disparu du client");
        }
        Interpolation.VehiclePose recu = vehicule.renderPose(minecraft.getFrameTime()).vehicle();
        float niveau = recu.thruster(0);
        double dansEtape = secondes - debutEtape;
        boolean aBord = minecraft.player.getVehicle() == vehicule;
        boolean pousse = false;
        boolean freine = false;
        Etape suivante = null;
        boolean fini = false;
        switch (etape) {
            case VISE -> {
                if (dansEtape >= etape.duree) {
                    suivante = Etape.CLIC;
                }
            }
            case CLIC -> {
                if (!clique) {
                    clique = true;
                    // Le clic droit du jeu : ce que le viseur désigne reçoit l'interaction.
                    KeyMapping.click(minecraft.options.keyUse.getKey());
                    LOGGER.info("[film] clic droit sur {}", minecraft.hitResult == null ? "rien"
                            : minecraft.hitResult.getType());
                }
                if (dansEtape >= etape.duree) {
                    assisAuClic = aBord;
                    if (!aBord) {
                        throw new IllegalStateException("le clic droit n'a pas assis le joueur");
                    }
                    zDepart = vehicule.getZ();
                    suivante = Etape.SIEGE;
                }
            }
            case SIEGE -> {
                pousse = true;
                if (dansEtape >= etape.duree) {
                    suivante = Etape.DEHORS;
                }
            }
            case DEHORS -> {
                pousse = true;
                if (dansEtape >= etape.duree) {
                    suivante = Etape.FREINE;
                }
            }
            case FREINE -> {
                freine = true;
                niveauInverse = Math.min(niveauInverse, niveau);
                if (dansEtape > 1.0 && recu.speed() < ARRETEE || dansEtape >= etape.duree) {
                    suivante = Etape.ARRET;
                }
            }
            case ARRET -> {
                if (dansEtape >= etape.duree) {
                    vitesseFinale = recu.speed();
                    fini = true;
                }
            }
            default -> throw new IllegalStateException();
        }
        niveauMax = Math.max(niveauMax, niveau);
        vitesseMax = Math.max(vitesseMax, recu.speed());
        if (aBord) {
            parcours = vehicule.getZ() - zDepart;
        }
        minecraft.options.keyUp.setDown(pousse);
        minecraft.options.keyDown.setDown(freine);
        verifierLeCadre(minecraft);
        if (!SANS_IMAGES && tournage.imageAttendue()) {
            String valeurs = String.format(Locale.ROOT, "%s   ·   %.1f m/s   ·   poussée %+.0f %%", DEFINITION,
                    recu.speed(), 100.0 * niveau);
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (suivante != null) {
            LOGGER.info("[film] {} -> {} à {} s, à bord {}, {} m/s, niveau {}", etape, suivante,
                    String.format(Locale.ROOT, "%.1f", secondes), aBord, recu.speed(), niveau);
            etape = suivante;
            debutEtape = secondes;
        }
        if (fini) {
            minecraft.options.keyUp.setDown(false);
            minecraft.options.keyDown.setDown(false);
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
        }
    }

    private static String legende() {
        return switch (etape) {
            case VISE -> "Le joueur vise le flanc de la luge à réaction";
            case CLIC -> "Clic droit : il monte au siège pilote";
            case SIEGE -> "Il pousse : vue du siège, la piste de glace défile";
            case DEHORS -> "Il pousse : la flamme sort et s'allume avec la poussée (thruster.tuyere.ratio)";
            case FREINE -> "Il freine : la tuyère pousse en arrière, la luge ralentit sur la glace";
            case ARRET -> "Arrêtée, il relâche : la poussée retombe, la flamme s'éteint";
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
        if (parcours < 8.0) {
            faute.append(String.format(Locale.ROOT, "%.1f m parcourus seulement ; ", parcours));
        }
        if (niveauMax < 0.95f) {
            faute.append(String.format(Locale.ROOT, "la tuyère n'a pas atteint le plein : %.2f ; ", niveauMax));
        }
        if (niveauInverse > -0.4f) {
            faute.append(String.format(Locale.ROOT, "pas de poussée inverse : %.2f ; ", niveauInverse));
        }
        if (!(vitesseFinale < ARRETEE + 0.25)) {
            faute.append(String.format(Locale.ROOT, "elle ne s'est pas arrêtée : %.2f m/s ; ", vitesseFinale));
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
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"assis_au_clic\": %b, \"parcours_m\": %.2f,"
                        + " \"vitesse_max\": %.2f, \"niveau_max\": %.3f, \"niveau_inverse\": %.3f,"
                        + " \"vitesse_finale\": %.3f, \"saccades\": %d, \"pire_saccade_ms\": %d}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", assisAuClic, parcours, vitesseMax,
                niveauMax, niveauInverse, vitesseFinale, saccades, pireSaccadeNs / 1_000_000);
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
