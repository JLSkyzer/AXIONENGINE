package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.debug.DebugOverlays;
import dev.axion.forge.client.AxionRenderPass;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * Le film de la fin du chantier sans roue (ADR-204, tranche 5), l'overlay {@code forces} allumé : un engin à deux
 * propulseurs sans aucune roue monte, avance et se repose, sa portance commandée par un contrôleur qui lit son altitude ;
 * le bras à charnière que son contrôleur tient à l'horizontale est poussé et revient ; le joueur marche dessus, son poids
 * l'abaisse, il repart et le bras remonte.
 *
 * <p>Le film se juge sur ce qui se passe au serveur — hauteur et distance de l'engin, angle de la charnière, joueur porté
 * — et sur les flèches tracées. Il écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=sans_roue} ; le
 * lancement Gradle {@code runFilmSansRoue} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDuSansRoue {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "sans_roue".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-sans-roue";
    private static final String ENGIN = "axion:test/engin_volant";
    private static final String BRAS = "axion:test/bras_tenu";
    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);
    private static final Vec3 DEPART = new Vec3(0.5, SOL + 0.05, 2.5);
    /**
     * Le socle du bras, à 0,25 bloc du milieu de son pilier : le bras s'arrête ainsi à 0,25 bloc de la marche. Ses cubes
     * tournent autour d'une charnière à leur base, et en s'abaissant leur arête haute part vers l'extérieur : collé au mur,
     * le bras s'y coinçait à 0,2° (premier tournage du 2026-12-13).
     */
    private static final Vec3 SOCLE = new Vec3(12.25, SOL + 2.5, 4.5);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PRET, TOURNAGE, FIN }

    private enum Etape {
        REPOS(1.5), MONTE(3.0), AVANCE(2.5), FREINE(2.0), PART(3.0), BRAS(2.0), POUSSE(3.5), APPROCHE(1.5),
        MARCHE(4.0), PORTE(4.0), REPART(4.0), REMONTE(2.5);

        final double duree;

        Etape(double duree) {
            this.duree = duree;
        }
    }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile RuntimeException fauteServeur;
    private static volatile AxionEntity engin;
    private static volatile AxionEntity bras;
    private static volatile double angle = Double.NaN;
    private static volatile boolean porte;
    private static Etape etape = Etape.REPOS;
    private static double debutEtape;
    private static Tournage tournage;
    private static Entity camera;
    private static double hauteurMax;
    private static double distanceMax;
    private static double repos = Double.NaN;
    private static double creux = 0.0;
    private static double retour = Double.NaN;
    private static double creuxPorte = 0.0;
    private static double retourApres = Double.NaN;
    private static boolean aEtePorte;
    private static int flechesEnVol;
    private static int pousseesEnVol;
    private static int flechesAuBras;
    private static String cameraEgaree;
    /**
     * La vitesse de marche du joueur, en blocs par tick, le long de x. La caméra n'étant pas lui, Minecraft ignore ses
     * touches de marche : le film pose sa vitesse, et sa position reste celle que son client dit au serveur.
     */
    private static double allure;

    private FilmDuSansRoue() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event image du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de l'image
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerSansRoue(TickEvent.RenderTickEvent event) {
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
    public static void veillerAuSansRoue(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.START) {
            net.minecraft.client.player.LocalPlayer marcheur = Minecraft.getInstance().player;
            if (marcheur != null && allure != 0.0) {
                marcheur.setDeltaMovement(allure, marcheur.getDeltaMovement().y, 0.0);
            }
        }
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
            direPosition(minecraft);
        }
    }

    /**
     * La position que le client du joueur dit au serveur. Vanilla la tait tant que la caméra est une autre entité
     * ({@code LocalPlayer.sendPosition}) : le serveur gardait le joueur là où le film l'avait posé, et le bras ne
     * portait personne (tournage du 2026-12-13).
     */
    private static void direPosition(Minecraft minecraft) {
        net.minecraft.client.player.LocalPlayer marcheur = minecraft.player;
        if (marcheur == null || camera == null || minecraft.getCameraEntity() == marcheur || phase != Phase.TOURNAGE
                || !auBras()) {
            return;
        }
        marcheur.connection.send(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.PosRot(
                marcheur.getX(), marcheur.getY(), marcheur.getZ(), marcheur.getYRot(), marcheur.getXRot(),
                marcheur.onGround()));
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
                if (decorPret && depuis(4.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (depuis(60.0)) {
                    throw new IllegalStateException("definitions indisponibles : voir le journal");
                }
                auServeur(minecraft, () -> poser(minecraft));
                if (engin != null && bras != null) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    AxionRenderPass.setOverlay(DebugOverlays.Overlay.FORCES, true);
                    passer(Phase.PRET);
                }
            }
            case PRET -> {
                if (minecraft.level.getEntity(engin.getId()) != null && minecraft.level.getEntity(bras.getId()) != null
                        && depuis(5.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, engins sans roue");
                    entrer(minecraft, Etape.REPOS, 0.0);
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
        level.setWeatherParameters(20 * 60 * 20, 0, false, false);
        for (int x = -6; x <= 6; x++) {
            for (int z = -4; z <= 60; z++) {
                // Des bandes tous les deux blocs : l'avance se lit au sol.
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(z, 4) < 2 ? Blocks.BLUE_ICE : Blocks.PACKED_ICE).defaultBlockState());
            }
        }
        // Le pilier du socle, et la marche d'où le joueur gagne le bras, à la hauteur de son dessus.
        for (int y = SOL; y <= SOL + 1; y++) {
            level.setBlockAndUpdate(new BlockPos(12, y, 4), Blocks.STONE.defaultBlockState());
        }
        for (int x = 15; x <= 17; x++) {
            for (int y = SOL; y <= SOL + 2; y++) {
                level.setBlockAndUpdate(new BlockPos(x, y, 4), Blocks.SMOOTH_STONE.defaultBlockState());
            }
        }
        ServerPlayer joueur = joueur(minecraft);
        joueur.setGameMode(GameType.CREATIVE);
        joueur.teleportTo(level, -8.0, SOL, -6.0, -45f, 0f);
        decorPret = true;
    }

    private static void poser(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            if (engin == null) {
                // Un demi-tour autour de y : l'avant du modèle (-Z) regarde vers +Z.
                engin = AssembliesDeTest.poser(level, ENGIN, DEPART, new float[] {0f, 1f, 0f, 0f});
            }
            if (bras == null) {
                bras = AssembliesDeTest.poser(level, BRAS, SOCLE, new float[] {0f, 0f, 0f, 1f});
            }
        } catch (IllegalStateException pasEncore) {
            // La definition attend encore sa compilation : on repasse à l'image suivante.
        }
    }

    /** Ce que chaque étape demande au serveur et aux touches, une fois, à son entrée. */
    private static void entrer(Minecraft minecraft, Etape nouvelle, double secondes) {
        LOGGER.info("[film] {} à {} s", nouvelle, String.format(Locale.ROOT, "%.1f", secondes));
        etape = nouvelle;
        debutEtape = secondes;
        allure = 0.0;
        switch (nouvelle) {
            case MONTE -> auServeur(minecraft, () -> {
                vue(engin).variables().set("cible", SOL + 3.0);
                vue(engin).variables().set("vol", 1);
            });
            case AVANCE -> auServeur(minecraft, () -> vue(engin).vehicle().orElseThrow()
                    .drive(new DriverInput(0.7, 0, 0, 0, 0, 0)));
            case FREINE -> auServeur(minecraft, () -> vue(engin).vehicle().orElseThrow()
                    .drive(new DriverInput(0, 1, 0, 0, 0, 0)));
            case PART -> auServeur(minecraft, () -> {
                vue(engin).vehicle().orElseThrow().drive(DriverInput.NONE);
                vue(engin).variables().set("cible", SOL + 0.4);
            });
            case BRAS -> auServeur(minecraft, () -> vue(engin).variables().set("vol", 0));
            case POUSSE -> auServeur(minecraft, () -> vue(bras).applyImpulse("bras", new Vec3(0.0, -80.0, 0.0), null));
            case APPROCHE -> auServeur(minecraft, () -> {
                ServerPlayer joueur = joueur(minecraft);
                joueur.setGameMode(GameType.SURVIVAL);
                joueur.teleportTo(minecraft.getSingleplayerServer().overworld(), 16.3, SOL + 3.0, 4.5, 90f, 20f);
            });
            default -> {
            }
        }
    }

    private static boolean auBras() {
        return etape.ordinal() >= Etape.BRAS.ordinal();
    }

    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null || camera == null || engin == null) {
            return;
        }
        minecraft.options.hideGui = true;
        Vec3 oeil;
        Vec3 cible;
        if (auBras()) {
            cible = new Vec3(14.0, SOL + 3.0, 4.5);
            oeil = new Vec3(14.3, SOL + 4.3, -0.3);
        } else {
            if (!(minecraft.level.getEntity(engin.getId()) instanceof AxionEntity vehicule)) {
                return;
            }
            AxionEntity.RenderPose dessinee = vehicule.renderPose(partiel);
            cible = new Vec3(dessinee.x(), dessinee.y(), dessinee.z()).add(0.0, 0.2, 0.3);
            oeil = new Vec3(cible.x - 4.6, Math.max(SOL + 1.6, cible.y + 0.4), cible.z - 2.4);
        }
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

    private static void verifierLeCadre(Minecraft minecraft, double dansEtape) {
        if (cameraEgaree != null || dansEtape < 0.5) {
            return;
        }
        Entity sujet = minecraft.level.getEntity(auBras() ? bras.getId() : engin.getId());
        if (sujet == null) {
            return;
        }
        net.minecraft.client.Camera vue = minecraft.gameRenderer.getMainCamera();
        Vec3 vers = sujet.getBoundingBox().getCenter().subtract(vue.getPosition()).normalize();
        double ecart = Math.toDegrees(Math.acos(Math.min(1.0, vers.dot(new Vec3(vue.getLookVector())))));
        if (ecart > 40.0) {
            cameraEgaree = String.format(Locale.ROOT, "%s : le sujet est à %.0f° de l'axe de la vue", etape, ecart);
        }
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double dansEtape = secondes - debutEtape;
        auServeur(minecraft, () -> {
            angle = vue(bras).source("joint.gond.position");
            CarrySupports.Support support = CarrySupports.of(joueur(minecraft));
            porte = support != null
                    && support.assembly() == bras && support.body() == 1;
        });
        double hauteur = engin.getY() - DEPART.y;
        double distance = engin.getZ() - DEPART.z;
        hauteurMax = Math.max(hauteurMax, hauteur);
        distanceMax = Math.max(distanceMax, distance);
        int fleches = AxionRenderPass.debugRangesByOverlay().getOrDefault(DebugOverlays.Overlay.FORCES.rank(), 0);
        if (auBras()) {
            flechesAuBras = Math.max(flechesAuBras, fleches);
        } else {
            flechesEnVol = Math.max(flechesEnVol, fleches);
            pousseesEnVol = Math.max(pousseesEnVol, AxionRenderPass.debugThrustArrows());
        }
        double x = minecraft.player.getX();
        boolean fini = dansEtape >= etape.duree;
        switch (etape) {
            case BRAS -> repos = angle;
            case POUSSE -> {
                creux = Math.min(creux, angle - repos);
                if (fini) {
                    retour = angle - repos;
                }
            }
            case MARCHE -> {
                boolean arrive = x < 14.3;
                allure = !arrive && dansEtape > 0.3 ? -0.08 : 0.0;
                fini |= arrive && dansEtape > 0.3;
                creuxPorte = Math.min(creuxPorte, angle - repos);
                aEtePorte |= porte;
            }
            case PORTE -> {
                creuxPorte = Math.min(creuxPorte, angle - repos);
                aEtePorte |= porte;
            }
            case REPART -> {
                boolean sorti = x > 15.9;
                allure = sorti ? 0.0 : 0.08;
                fini |= sorti;
            }
            case REMONTE -> {
                if (fini) {
                    retourApres = angle - repos;
                }
            }
            default -> {
            }
        }
        verifierLeCadre(minecraft, dansEtape);
        if (tournage.imageAttendue()) {
            String valeurs = auBras()
                    ? String.format(Locale.ROOT, "%s   ·   charnière %+.1f°%s", BRAS, Math.toDegrees(angle - repos),
                            porte ? "   ·   joueur porté" : "")
                    : String.format(Locale.ROOT, "%s   ·   hauteur %.1f m   ·   avance %.1f m", ENGIN, hauteur, distance);
            if (auBras() && Double.isNaN(repos)) {
                valeurs = BRAS;
            }
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (fini) {
            if (etape == Etape.REMONTE) {
                allure = 0.0;
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
            } else {
                entrer(minecraft, Etape.values()[etape.ordinal() + 1], secondes);
            }
        }
    }

    private static String legende() {
        return switch (etape) {
            case REPOS -> "Un engin sans roue : deux propulseurs ; l'overlay forces trace leurs poussées";
            case MONTE -> "Son contrôleur lit body.altitude et commande la tuyère verticale : il monte";
            case AVANCE -> "La tuyère arrière pousse : flamme et flèche de force suivent";
            case FREINE -> "Poussée inverse : il freine en l'air";
            case PART -> "Le contrôleur abaisse sa cible : il se repose";
            case BRAS -> "Un bras à charnière, tenu à l'horizontale par le couple de son contrôleur";
            case POUSSE -> "Poussé par l'API : il plonge et revient";
            case APPROCHE -> "Le joueur arrive à la hauteur du bras";
            case MARCHE -> "Il marche dessus";
            case PORTE -> "Son poids abaisse le bras ; le contrôleur s'y oppose";
            case REPART -> "Il en repart";
            case REMONTE -> "Le bras remonte à l'horizontale";
        };
    }

    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        if (cameraEgaree != null) {
            faute.append(cameraEgaree).append(" ; ");
        }
        if (hauteurMax < 2.0 || distanceMax < 4.0) {
            faute.append(String.format(Locale.ROOT, "l'engin a monté de %.2f m et avancé de %.2f m ; ", hauteurMax,
                    distanceMax));
        }
        if (!(creux < -0.05) || !(Math.abs(retour) < 0.03)) {
            faute.append(String.format(Locale.ROOT, "poussé : creux %.3f rad, reste %.3f rad ; ", creux, retour));
        }
        if (!aEtePorte || !(creuxPorte < -0.08) || !(Math.abs(retourApres) < 0.03)) {
            faute.append(String.format(Locale.ROOT, "porté %b : creux %.3f rad, reste %.3f rad ; ", aEtePorte,
                    creuxPorte, retourApres));
        }
        if (flechesEnVol == 0 || flechesAuBras == 0 || pousseesEnVol < 2) {
            faute.append("flèches : " + flechesEnVol + " en vol dont " + pousseesEnVol + " de poussée, " + flechesAuBras
                    + " au bras ; ");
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
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"hauteur_max_m\": %.2f, \"distance_m\": %.2f,"
                        + " \"creux_pousse_rad\": %.3f, \"retour_pousse_rad\": %.3f, \"porte\": %b,"
                        + " \"creux_porte_rad\": %.3f, \"retour_porte_rad\": %.3f, \"fleches_vol\": %d,"
                        + " \"fleches_bras\": %d, \"poussees_vol\": %d}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", hauteurMax, distanceMax, creux, retour,
                aEtePorte, creuxPorte, retourApres, flechesEnVol, flechesAuBras,
                pousseesEnVol);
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
