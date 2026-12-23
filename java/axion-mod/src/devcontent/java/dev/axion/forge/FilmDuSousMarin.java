package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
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
 * Le film des ballasts et du siège étanche (ADR-213, tranche 4) : le joueur monte dans le sous-marin d'exemple
 * {@code axion:example/submarine} ; ses deux ballasts se remplissent et il plonge, l'avant d'abord ; ils s'équilibrent et
 * il avance sous l'eau, son hélice menée par le moteur électrique ; ses barres de plongée le font cabrer puis piquer et
 * son gouvernail le fait virer à droite puis à gauche (tranche 6) ; ils se vident et il remonte. La caméra le suit de côté,
 * depuis une galerie sèche derrière une vitre : la profondeur, le niveau des ballasts et l'air du pilote s'affichent. Le
 * film se juge sur la plongée (quatre blocs au moins), la remontée et l'air du pilote, jamais épuisé, écrit
 * {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=sous_marin} ; le lancement Gradle
 * {@code runFilmSousMarin} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDuSousMarin {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "sous_marin".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-sous-marin";

    /**
     * Le dessus du bassin, bâti sur le sol du monde plat (sa première couche d'air est à −60) : sous −64, la limite du
     * monde, il n'y a pas de bloc, et un premier tournage, son lac creusé dans le sol, a vu le sous-marin tomber dans le
     * vide.
     */
    private static final int SOL = -44;

    /** Le fond du lac. */
    private static final int FOND = SOL - 15;

    /** Le dessus de l'eau : une source pleine monte à 8/9 de son bloc, le plus haut, sous le sol. */
    private static final double SURFACE = SOL - 1 + 8.0 / 9.0;

    /** La vitre : le lac s'arrête à x = VITRE − 1 ; la galerie sèche va de VITRE + 1 à VITRE + 5. */
    private static final int VITRE = 6;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private enum Etape {
        POSE(6.0), PLONGE(20.0), AVANCE(10.0), BARRES(16.0), GOUVERNAIL(12.0), REMONTE(22.0);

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
    private static volatile RuntimeException fauteServeur;

    private static Etape etape = Etape.POSE;
    private static double debutEtape;
    private static Tournage tournage;
    private static Entity camera;

    private static final int[] ids = new int[1];
    private static volatile boolean assis;
    private static double derniereDemande = -10.0;

    /** Ce que le serveur relève à chaque tick : profondeur, niveaux des ballasts, poussée de l'hélice. */
    private static volatile double profondeur;
    private static volatile double ballastAvant;
    private static volatile double ballastArriere;
    private static volatile double poussee;
    private static volatile double vitesse;
    private static volatile double barre;

    private static double profondeurDepart = Double.NaN;
    private static double profondeurMax;
    private static double profondeurFin = Double.NaN;
    private static int airMin = Integer.MAX_VALUE;
    private static int imagesSousLEau;

    /** Les barres de plongée et le gouvernail (ADR-213, tranche 6) : l'assiette atteinte et le cap tourné, relevés au rendu. */
    private static double assietteMax = -90.0;
    private static double assietteMin = 90.0;
    private static double capCumule;
    private static double capPrecedent = Double.NaN;
    private static double assiette;

    private FilmDuSousMarin() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLeSousMarin(TickEvent.RenderTickEvent event) {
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
     * Le film ne se joue jamais en pause ; le serveur relève l'état du sous-marin à chaque tick.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void veillerAuSousMarin(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
            if (posees && phase == Phase.TOURNAGE) {
                auServeur(minecraft, () -> relever(minecraft));
            }
        }
    }

    /** Au serveur : les sources du sous-marin, celles qu'un contrôleur ou une jauge lirait. */
    private static void relever(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        if (level.getEntity(ids[0]) instanceof AxionEntity sousMarin) {
            Assembly api = AxionApi.get().assemblies().byEntity(sousMarin).orElseThrow();
            profondeur = api.source("body.depth");
            ballastAvant = api.source("ballast.avant.level");
            ballastArriere = api.source("ballast.arriere.level");
            poussee = api.source("thruster.helice.thrust");
            vitesse = api.source("body.linear_speed");
            barre = Math.toDegrees(api.source("surface.barre_babord.deflection"));
        }
    }

    /** La caméra suit le sous-marin de côté, depuis la galerie sèche, à sa hauteur : la vitre entre eux. */
    private static void cadrer(Minecraft minecraft) {
        if (camera == null) {
            return;
        }
        Entity sousMarin = ids[0] > 0 ? minecraft.level.getEntity(ids[0]) : null;
        Vec3 cible = sousMarin == null ? new Vec3(0.0, SURFACE - 1.0, 0.0)
                : sousMarin.getPosition(minecraft.getFrameTime()).add(0.0, 0.9, 0.0);
        double hauteur = Math.max(FOND + 1.6, Math.min(cible.y + 0.8, SOL - 0.6));
        Vec3 oeil = new Vec3(VITRE + 4.0, hauteur, cible.z + 2.0);
        if ((etape == Etape.BARRES || etape == Etape.GOUVERNAIL) && sousMarin instanceof AxionEntity axion) {
            // Les barres et le gouvernail : la caméra passe dans l'eau, derrière et à côté, sans la vitre entre eux.
            org.joml.Vector3f cap = axion.renderPose(minecraft.getFrameTime()).rotation()
                    .transform(new org.joml.Vector3f(0f, 0f, -1f));
            Vec3 devant = new Vec3(cap.x, 0.0, cap.z).normalize();
            Vec3 droite = new Vec3(-devant.z, 0.0, devant.x);
            cible = cible.add(devant.scale(1.2));
            oeil = cible.subtract(devant.scale(4.2)).add(droite.scale(-3.2)).add(0.0, 0.9, 0.0);
            oeil = new Vec3(Math.max(-11.0, Math.min(oeil.x, 4.0)), Math.max(FOND + 0.8, oeil.y), oeil.z);
        }
        minecraft.options.fov().set(70);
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
                if (decorPret && depuis(5.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                minecraft.player.getAbilities().flying = true;
                camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                camera.setInvisible(true);
                minecraft.setCameraEntity(camera);
                tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-213 tranches 4 et 6");
                debutEtape = 0.0;
                passer(Phase.TOURNAGE);
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    /** Un lac de 15 blocs de fond, bordé de pierre ; à l'est, derrière une vitre, une galerie sèche où tourne la caméra. */
    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        for (int x = -12; x <= VITRE + 6; x++) {
            for (int z = -60; z <= 12; z++) {
                for (int y = FOND - 1; y <= SOL - 1; y++) {
                    boolean bord = x == -12 || z == -60 || z == 12 || y == FOND - 1 || x == VITRE + 6;
                    net.minecraft.world.level.block.state.BlockState bloc;
                    if (bord) {
                        bloc = Blocks.STONE_BRICKS.defaultBlockState();
                    } else if (x == VITRE) {
                        bloc = Blocks.GLASS.defaultBlockState();
                    } else if (x > VITRE) {
                        bloc = Blocks.AIR.defaultBlockState();
                    } else {
                        bloc = (y <= FOND + 1 ? Blocks.SAND : Blocks.WATER).defaultBlockState();
                    }
                    level.setBlockAndUpdate(new BlockPos(x, y, z), bloc);
                }
            }
        }
        // De la lumière dans la galerie et au fond du lac : le fond reste lisible.
        for (int z = -58; z <= 10; z += 6) {
            for (int y = FOND + 3; y <= SOL - 2; y += 5) {
                level.setBlockAndUpdate(new BlockPos(VITRE + 5, y, z), Blocks.SEA_LANTERN.defaultBlockState());
            }
            level.setBlockAndUpdate(new BlockPos(-11, FOND + 2, z), Blocks.SEA_LANTERN.defaultBlockState());
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(3.0, SOL + 1.0, 6.0);
        decorPret = true;
    }

    private static void poserLesAssemblies(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            AxionEntity entite = AssembliesDeTest.poser(level, "axion:example/submarine",
                    new Vec3(0.5, SURFACE - 1.2, 0.0), new float[] {0f, 0f, 0f, 1f});
            ids[0] = entite.getId();
            posees = true;
        } catch (IllegalStateException pasEncore) {
            demandee = false;
        }
    }

    private static void asseoir(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        if (level.getEntity(ids[0]) instanceof AxionEntity sousMarin) {
            net.minecraft.server.level.ServerPlayer joueur =
                    minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
            // En survie : un joueur créatif est invulnérable, et Minecraft ne lui retire jamais d'air.
            joueur.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            SiegesGameTests.cliquer(sousMarin, joueur, 0f, 1.4f, -0.4f);
            assis = joueur.getVehicle() == sousMarin;
        }
    }

    /** Au serveur : le niveau voulu des deux ballasts, par les variables que les axes du siège écrivent. */
    private static void ballasts(Minecraft minecraft, double avant, double arriere) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        if (level.getEntity(ids[0]) instanceof AxionEntity sousMarin) {
            Assembly api = AxionApi.get().assemblies().byEntity(sousMarin).orElseThrow();
            api.variables().set("ballast_avant", avant);
            api.variables().set("ballast_arriere", arriere);
        }
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double dansEtape = secondes - debutEtape;
        if (!posees && !demandee) {
            demandee = true;
            auServeur(minecraft, () -> poserLesAssemblies(minecraft));
        }
        Entity sousMarin = ids[0] > 0 ? minecraft.level.getEntity(ids[0]) : null;
        if (sousMarin == null && secondes > 20.0) {
            throw new IllegalStateException("sous-marin indisponible : voir le journal");
        }
        boolean aBord = sousMarin != null && minecraft.player.getVehicle() == sousMarin;
        if (etape == Etape.POSE && sousMarin != null && dansEtape > 2.5 && !assis && secondes - derniereDemande > 1.0) {
            derniereDemande = secondes;
            auServeur(minecraft, () -> asseoir(minecraft));
        }
        if (etape == Etape.POSE && dansEtape > 5.0 && Double.isNaN(profondeurDepart)) {
            profondeurDepart = profondeur;
        }
        profondeurMax = Math.max(profondeurMax, profondeur);
        if (aBord && minecraft.player.isEyeInFluidType(net.minecraftforge.common.ForgeMod.WATER_TYPE.get())) {
            airMin = Math.min(airMin, minecraft.player.getAirSupply());
            imagesSousLEau++;
        }
        boolean enRoute = aBord && (etape == Etape.AVANCE || etape == Etape.BARRES || etape == Etape.GOUVERNAIL);
        minecraft.options.keyUp.setDown(enRoute);
        // Tangage : cabrer un temps, rendre la main, piquer un temps ; direction : à gauche, puis à droite.
        dev.axion.forge.client.VehicleKeys.PITCH_UP.setDown(aBord && etape == Etape.BARRES && dansEtape < 5.0);
        dev.axion.forge.client.VehicleKeys.PITCH_DOWN.setDown(aBord && etape == Etape.BARRES && dansEtape > 8.0
                && dansEtape < 13.0);
        minecraft.options.keyLeft.setDown(aBord && etape == Etape.GOUVERNAIL && dansEtape < 5.0);
        minecraft.options.keyRight.setDown(aBord && etape == Etape.GOUVERNAIL && dansEtape > 6.0 && dansEtape < 11.0);
        if (aBord && sousMarin instanceof AxionEntity axion) {
            org.joml.Vector3f cap = axion.renderPose(minecraft.getFrameTime()).rotation()
                    .transform(new org.joml.Vector3f(0f, 0f, -1f));
            assiette = Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, cap.y))));
            if (etape == Etape.BARRES || etape == Etape.GOUVERNAIL) {
                assietteMax = Math.max(assietteMax, assiette);
                assietteMin = Math.min(assietteMin, assiette);
            }
            double lacet = Math.toDegrees(Math.atan2(cap.x, -cap.z));
            if (etape == Etape.GOUVERNAIL && !Double.isNaN(capPrecedent)) {
                capCumule += Math.abs(Math.IEEEremainder(lacet - capPrecedent, 360.0));
            }
            capPrecedent = lacet;
        }
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), String.format(Locale.ROOT,
                    "profondeur %.1f m   ·   %.1f m/s   ·   ballasts %.0f %% / %.0f %%   ·   hélice %.0f N   ·   barre %+.0f°   ·   assiette %+.0f°",
                    profondeur, vitesse, 100.0 * ballastAvant, 100.0 * ballastArriere, poussee, barre, assiette),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape >= etape.duree) {
            LOGGER.info("[film] fin de {} à {} s, à bord {}, profondeur {}", etape,
                    String.format(Locale.ROOT, "%.1f", secondes), aBord, String.format(Locale.ROOT, "%.2f", profondeur));
            if (etape == Etape.REMONTE) {
                minecraft.options.keyUp.setDown(false);
                minecraft.options.keyLeft.setDown(false);
                minecraft.options.keyRight.setDown(false);
                profondeurFin = profondeur;
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
                return;
            }
            etape = Etape.values()[etape.ordinal() + 1];
            debutEtape = secondes;
            switch (etape) {
                case PLONGE -> auServeur(minecraft, () -> ballasts(minecraft, 1.0, 0.85));
                // 1 960 kg d'eau en tout tiennent le sous-marin entre deux eaux.
                case AVANCE -> auServeur(minecraft, () -> ballasts(minecraft, 0.82, 0.82));
                case REMONTE -> auServeur(minecraft, () -> ballasts(minecraft, 0.0, 0.0));
                default -> { }
            }
        }
    }

    private static String legende() {
        return switch (etape) {
            case POSE -> "Le sous-marin d'exemple flotte, ballasts vides ; le pilote monte au siège étanche";
            case PLONGE -> "Les ballasts se remplissent, l'avant plus que l'arrière : il plonge, le nez en bas";
            case AVANCE -> "Ballasts équilibrés, il tient entre deux eaux ; le moteur électrique mène l'hélice";
            case BARRES -> "Les barres de plongée portent dans l'eau : cabrer, il lève le nez ; piquer, il le baisse";
            case GOUVERNAIL -> "Le gouvernail porte dans l'eau, avec le propulseur de lacet : à gauche, puis à droite, il vire";
            case REMONTE -> "Les ballasts se vident : il remonte ; sous l'eau, le pilote n'a jamais manqué d'air";
        };
    }

    /** Le pilote est monté, le sous-marin a plongé de quatre blocs, est remonté, et l'air du pilote n'a pas manqué. */
    private static String jugement() {
        if (!assis) {
            return "le joueur n'a pas été assis";
        }
        if (profondeurMax - profondeurDepart < 4.0) {
            return String.format(Locale.ROOT, "plongée de %.2f blocs seulement", profondeurMax - profondeurDepart);
        }
        if (profondeurFin > profondeurDepart + 0.5) {
            return String.format(Locale.ROOT, "pas remonté : profondeur %.2f, %.2f au départ", profondeurFin,
                    profondeurDepart);
        }
        if (imagesSousLEau == 0 || airMin < 280) {
            return "air du pilote : " + airMin + " au plus bas, " + imagesSousLEau + " images sous l'eau";
        }
        if (assietteMax - assietteMin < 3.0 || capCumule < 5.0) {
            return String.format(Locale.ROOT, "assiette de %.1f° à %.1f°, cap tourné de %.1f°", assietteMin, assietteMax,
                    capCumule);
        }
        return null;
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
                        + " \"profondeur_depart\": %.3f, \"profondeur_max\": %.3f, \"profondeur_fin\": %.3f,"
                        + " \"air_min\": %d, \"images_sous_l_eau\": %d, \"assiette_min\": %.2f,"
                        + " \"assiette_max\": %.2f, \"cap_tourne\": %.2f}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", profondeurDepart, profondeurMax,
                profondeurFin, airMin == Integer.MAX_VALUE ? -1 : airMin, imagesSousLEau, assietteMin, assietteMax,
                capCumule);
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
