package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.forge.client.VehicleKeys;
import dev.axion.net.Interpolation;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film des buggys d'exemple : on y monte au clic droit (ADR-158 D2) et leurs roues tournent dans le sens de la marche.
 * Le joueur vise le flanc d'{@code axion:example/buggy}, dont chaque roue porte un repère, et clique ; il roule, vu de
 * côté. Si {@code -Daxion.film.temoin} nomme une definition, la même scène se joue d'abord sur
 * elle (un témoin de l'ancien comportement : le clic n'y fait rien, le joueur y est assis par le serveur).
 *
 * <p>Le film se juge sur ce qui se passe — le clic assoit ou non, le véhicule avance, la caméra le tient — ; le sens des
 * roues se juge à l'image. Il écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=buggys} ; le
 * lancement Gradle {@code runFilmBuggys} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesBuggys {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "buggys".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-buggys";
    private static final String DEFINITION = "axion:example/buggy";
    private static final String TEMOIN = System.getProperty("axion.film.temoin", "");

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    /** La vitesse tenue, en m/s : une roue de 0,3 bloc y fait un tour en une seconde environ, lisible à 60 images. */
    private static final float VITESSE = 1.8f;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PLACE, TOURNAGE, FIN }

    private enum Etape {
        VISE(2.5), CLIC(2.0), CONTACT(2.0), ROULE(7.0);

        final double duree;

        Etape(double duree) {
            this.duree = duree;
        }
    }

    /** Un buggy filmé : sa definition, sa voie, et ce que le film y a vu. */
    private static final class Scene {
        final String definition;
        final boolean temoin;
        final Vec3 depart;
        volatile int id = -1;
        volatile AxionEntity serveur;
        boolean assisAuClic;
        double parcours;

        Scene(String definition, boolean temoin, double x) {
            this.definition = definition;
            this.temoin = temoin;
            this.depart = new Vec3(x, SOL + 0.2, 6.5);
        }
    }

    private static final List<Scene> SCENES = new ArrayList<>();

    static {
        if (!TEMOIN.isEmpty()) {
            SCENES.add(new Scene(TEMOIN, true, -11.5));
        }
        SCENES.add(new Scene(DEFINITION, false, 12.5));
    }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean placee;
    private static volatile RuntimeException fauteServeur;

    private static int rang;
    private static Etape etape = Etape.VISE;
    private static double debutEtape;
    private static boolean clique;
    private static boolean assisDemande;
    private static int rapports;
    private static double zDepart;
    private static Tournage tournage;
    private static Entity camera;
    private static String cameraEgaree;

    private FilmDesBuggys() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de cette
     *     image : l'horloge de rendu d'AXION note son heure au début de l'image (ClientNetworkEvents)
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLesBuggys(TickEvent.RenderTickEvent event) {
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
     * Le film ne se joue jamais en pause.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void veillerAuxBuggys(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
        }
    }

    private static Scene scene() {
        return SCENES.get(rang);
    }

    /** Vrai quand l'image est celle du joueur, avec son viseur : avant et juste après le clic. */
    private static boolean aLaPremierePersonne() {
        if (etape == Etape.VISE) {
            return true;
        }
        return etape == Etape.CLIC && secondesDEtape() < 0.7;
    }

    private static double secondesDEtape() {
        return tournage == null ? 0.0 : (System.nanoTime() - tournage.debut()) / 1e9 - debutEtape;
    }

    /** Où le joueur se tient avant de cliquer : de l'autre côté du buggy que la caméra de profil. */
    private static Vec3 posteDuJoueur(Scene scene) {
        return new Vec3(scene.depart.x + 2.2, SOL, scene.depart.z);
    }

    /** Le point visé : le flanc du châssis, entre les deux essieux. */
    private static Vec3 flanc(Scene scene) {
        return new Vec3(scene.depart.x + 0.3, SOL + 0.55, scene.depart.z - 0.4);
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
                float[] vue = regard(minecraft.player.getEyePosition(partiel), flanc(scene()));
                minecraft.player.setYRot(vue[0]);
                minecraft.player.setXRot(vue[1]);
                minecraft.player.yRotO = vue[0];
                minecraft.player.xRotO = vue[1];
            }
            return;
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
        minecraft.options.hideGui = true;
        if (!(minecraft.level.getEntity(scene().id) instanceof AxionEntity vehicule) || camera == null) {
            return;
        }
        // De profil, du côté -X : le buggy, tourné vers +Z, avance vers la droite de l'image. La caméra suit la pose
        // dessinée, datée de l'image, pas getPosition(partiel), qui s'en écarte d'une image à l'autre (la luge, ADR-204).
        AxionEntity.RenderPose dessinee = vehicule.renderPose(partiel);
        Vec3 cible = new Vec3(dessinee.x(), dessinee.y(), dessinee.z()).add(0.0, 0.55, 0.0);
        Vec3 oeil = new Vec3(cible.x - 3.6, SOL + 1.05, cible.z);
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

    /** La caméra de la frame rendue regarde le buggy de la scène : un film qui ne le montre pas échoue. */
    private static void verifierLeCadre(Minecraft minecraft) {
        Entity vehicule = minecraft.level.getEntity(scene().id);
        // À bord et à la première personne, la vue part du siège : le buggy l'entoure, son centre est sous les yeux.
        if (cameraEgaree != null || vehicule == null
                || aLaPremierePersonne() && minecraft.player.getVehicle() != null) {
            return;
        }
        net.minecraft.client.Camera vue = minecraft.gameRenderer.getMainCamera();
        Vec3 vers = vehicule.getBoundingBox().getCenter().subtract(vue.getPosition()).normalize();
        double angle = Math.toDegrees(Math.acos(Math.min(1.0,
                vers.dot(new Vec3(vue.getLookVector())))));
        if (angle > 40.0) {
            cameraEgaree = String.format(Locale.ROOT, "%s, %s : le buggy est à %.0f° de l'axe de la vue",
                    scene().definition, etape, angle);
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
                    throw new IllegalStateException("un buggy est indisponible : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                auServeur(minecraft, () -> poserLesBuggys(minecraft));
                // Les modèles se préparent chez le client avant leur première image : il en faut un près de chacun.
                if (SCENES.stream().allMatch(s -> s.id >= 0) && depuis(3.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    placer(minecraft);
                    passer(Phase.PLACE);
                }
            }
            case PLACE -> {
                if (placee && minecraft.level.getEntity(scene().id) != null && depuis(4.0)) {
                    if (tournage == null) {
                        tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, buggys d'exemple");
                        debutEtape = 0.0;
                    } else {
                        debutEtape = (System.nanoTime() - tournage.debut()) / 1e9;
                    }
                    etape = Etape.VISE;
                    clique = false;
                    assisDemande = false;
                    rapports = 0;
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
        for (Scene scene : SCENES) {
            int voie = (int) Math.floor(scene.depart.x);
            for (int x = voie - 7; x <= voie + 7; x++) {
                for (int z = -4; z <= 60; z++) {
                    // Des bandes tous les deux blocs : l'avance se lit au sol.
                    level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                            (Math.floorMod(z, 4) < 2 ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE)
                                    .defaultBlockState());
                }
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0)
                .teleportTo(SCENES.get(0).depart.x + 3.0, SOL + 2.0, SCENES.get(0).depart.z);
        decorPret = true;
    }

    private static void poserLesBuggys(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        for (Scene scene : SCENES) {
            if (scene.id >= 0) {
                continue;
            }
            try {
                // Un demi-tour autour de y : l'avant du modèle (-Z) regarde vers +Z.
                scene.serveur = AssembliesDeTest.poser(level, scene.definition, scene.depart,
                        new float[] {0f, 1f, 0f, 0f});
                scene.id = scene.serveur.getId();
            } catch (IllegalStateException pasEncore) {
                // La definition attend encore sa compilation : on repasse à la frame suivante.
                return;
            }
        }
    }

    /** Le joueur à pied, à côté du buggy de la scène. */
    private static void placer(Minecraft minecraft) {
        placee = false;
        Scene scene = scene();
        auServeur(minecraft, () -> {
            ServerPlayer joueur = minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
            joueur.stopRiding();
            joueur.getAbilities().flying = false;
            joueur.onUpdateAbilities();
            Vec3 poste = posteDuJoueur(scene);
            float[] vue = regard(poste.add(0.0, joueur.getEyeHeight(), 0.0), flanc(scene));
            joueur.teleportTo(minecraft.getSingleplayerServer().overworld(), poste.x, poste.y, poste.z, vue[0], vue[1]);
            placee = true;
        });
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        Scene scene = scene();
        Entity entite = minecraft.level.getEntity(scene.id);
        if (!(entite instanceof AxionEntity vehicule)) {
            throw new IllegalStateException("le véhicule a disparu du client");
        }
        Interpolation.VehiclePose recu = vehicule.renderPose(minecraft.getFrameTime()).vehicle();
        double dansEtape = secondes - debutEtape;
        boolean aBord = minecraft.player.getVehicle() == vehicule;
        boolean avant = false;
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
                    scene.assisAuClic = aBord;
                    suivante = Etape.CONTACT;
                }
            }
            case CONTACT -> {
                if (!assisDemande) {
                    assisDemande = true;
                    auServeur(minecraft, () -> {
                        ServerPlayer joueur = minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
                        if (joueur.getVehicle() != scene.serveur && !scene.serveur.reseat(joueur, "conducteur")) {
                            throw new IllegalStateException("le joueur ne s'assoit pas dans " + scene.definition);
                        }
                        scene.serveur.variables().set(scene.serveur.ignitionVariable(), 1.0, "film");
                    });
                }
                // La première : un appui, une fois le moteur lancé.
                if (rapports == 0 && dansEtape >= 1.4 && aBord) {
                    rapports = 1;
                    KeyMapping.click(VehicleKeys.GEAR_UP.getKey());
                }
                if (dansEtape >= etape.duree) {
                    zDepart = vehicule.getZ();
                    suivante = Etape.ROULE;
                }
            }
            case ROULE -> {
                avant = recu.speed() < VITESSE;
                scene.parcours = vehicule.getZ() - zDepart;
                if (dansEtape >= etape.duree) {
                    fini = true;
                }
            }
            default -> throw new IllegalStateException();
        }
        minecraft.options.keyUp.setDown(avant);
        verifierLeCadre(minecraft);
        if (tournage.imageAttendue()) {
            String valeurs = String.format(Locale.ROOT, "%s   ·   %s   ·   %.1f m/s", scene.definition,
                    aBord ? "à bord" : "à pied", recu.speed());
            tournage.capturer(minecraft.getMainRenderTarget(), legende(scene), valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (suivante != null) {
            LOGGER.info("[film] {} : {} -> {} à {} s, à bord {}, {} m/s, rapport {}", scene.definition, etape, suivante,
                    String.format(Locale.ROOT, "%.1f", secondes), aBord, recu.speed(), recu.gear());
            etape = suivante;
            debutEtape = secondes;
        }
        if (fini) {
            LOGGER.info("[film] {} : parcours {} m", scene.definition, scene.parcours);
            minecraft.options.keyUp.setDown(false);
            if (rang + 1 < SCENES.size()) {
                rang++;
                minecraft.setCameraEntity(minecraft.player);
                placer(minecraft);
                passer(Phase.PLACE);
            } else {
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
            }
        }
    }

    private static String legende(Scene scene) {
        return switch (etape) {
            case VISE -> scene.temoin ? "AVANT. Le joueur vise le flanc du buggy"
                    : "APRÈS. Le même buggy d'exemple corrigé : le joueur vise son flanc";
            case CLIC -> scene.temoin ? "AVANT. Clic droit : rien ne se passe, aucun collider ne mène au siège"
                    : "APRÈS. Clic droit : le joueur monte au siège conducteur";
            case CONTACT -> scene.temoin ? "AVANT. Assis par le serveur pour filmer ses roues ; contact, première"
                    : "APRÈS. Contact, première";
            case ROULE -> scene.temoin
                    ? "AVANT. Il roule vers la droite, le repère des roues tourne à l'envers (sens inverse des aiguilles)"
                    : "APRÈS. Il roule vers la droite, le repère des roues tourne dans le sens des aiguilles d'une montre";
        };
    }

    private static String jugement() {
        if (cameraEgaree != null) {
            return cameraEgaree;
        }
        StringBuilder faute = new StringBuilder();
        for (Scene scene : SCENES) {
            if (scene.assisAuClic == scene.temoin) {
                faute.append(scene.definition).append(scene.temoin ? " : le témoin se monte au clic ; "
                        : " : le clic n'a pas assis le joueur ; ");
            }
            if (scene.parcours < 4.0) {
                faute.append(String.format(Locale.ROOT, "%s : %.1f m parcourus seulement ; ", scene.definition,
                        scene.parcours));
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
        StringBuilder scenes = new StringBuilder();
        for (Scene scene : SCENES) {
            scenes.append(scenes.length() == 0 ? "" : ", ").append(String.format(Locale.ROOT,
                    "{\"definition\": \"%s\", \"assis_au_clic\": %b, \"parcours_m\": %.2f}", scene.definition,
                    scene.assisAuClic, scene.parcours));
        }
        String bilan = String.format(Locale.ROOT,
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"scenes\": [%s]}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", scenes);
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
