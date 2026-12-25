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
 * Le film des deux exemples chenillés livrés (ADR-217, tranche 6) : le tombereau {@code axion:example/crawler_dumper},
 * benne pleine, avance puis pivote sur place avant de basculer sa benne ; la pelleteuse
 * {@code axion:example/crawler_excavator}, godet chargé de 1 200 kg, avance, pivote, puis fait tourner sa tourelle et plie
 * son bras. Reposés à leur départ, ils franchissent ensuite trois rangs de dalles d'un demi-bloc, puis le tombereau, benne
 * pleine, reste garé sans frein ni commande : il ne doit pas avancer seul (A365). Les maillons des bandes se voient de près ;
 * la caméra est une autre entité, fixe, qui change de plan. Le film se juge au serveur : les deux engins ont avancé, la benne
 * s'est vidée, la pelleteuse a tourné, les dalles sont franchies, l'engin garé n'a pas bougé. Il écrit
 * {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=exemples-chenilles} ; le lancement Gradle
 * {@code filmExemplesChenilles} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesExemplesChenilles {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "exemples-chenilles".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-exemples-chenilles";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    /** La durée du tournage, en secondes. */
    private static final double DUREE = 41.0;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean poses;
    private static volatile boolean demandes;
    private static volatile int tombereau;
    private static volatile int pelleteuse;
    private static volatile RuntimeException fauteServeur;

    private static Tournage tournage;
    private static Entity camera;

    /** Mesures du serveur, lues à chaque tick du tournage. */
    private static volatile double avanceTombereau;
    private static volatile double avancePelleteuse;
    private static volatile double lacetTombereau;
    private static volatile double lacetPelleteuse;
    private static volatile double benneBasculee;
    private static volatile double tourelle;
    private static volatile String etape = "";

    /** Les ticks de la seconde partie : les engins reposés, l'obstacle, l'arrêt au frein, l'engin garé, la fin. */
    private static final int REPOSES = 380;
    private static final int OBSTACLE = REPOSES + 40;
    private static final int ARRET = OBSTACLE + 190;
    private static final int GARE = ARRET + 40;
    private static final int FIN_GARE = GARE + 140;

    /** Les rangs de dalles, en z : les engins viennent de z = -9 et avancent vers +z. */
    private static final int[] DALLES = {-3, -1, 1};
    /**
     * Passé cette place, les trois rangs sont franchis : l'engin s'arrête au frein à main, dans le cadre (la
     * pédale de frein, tenue à l'arrêt, passerait la marche arrière).
     */
    private static final double DEGAGE = 4.0;

    /** Ce que l'engin garé peut glisser en sept secondes, en blocs : un tassement, pas une avance. */
    private static final double DERIVE_ADMISE = 0.05;

    private static volatile double montee;
    private static volatile double franchiTombereau;
    private static volatile double franchiPelleteuse;
    private static volatile double derive = Double.NaN;
    private static Vec3 placeGaree;
    private static Vec3 departTombereau;
    private static Vec3 departPelleteuse;
    private static double capTombereau = Double.NaN;
    private static double capPelleteuse = Double.NaN;
    private static volatile Vec3 placeTombereau = new Vec3(5.5, SOL + 1.0, -9.0);
    private static volatile Vec3 placePelleteuse = new Vec3(-5.5, SOL + 1.0, -9.0);
    private static int tick;

    private FilmDesExemplesChenilles() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLesChenilles(TickEvent.RenderTickEvent event) {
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
    public static void veillerAuxChenilles(TickEvent.ClientTickEvent event) {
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
     * Le scénario se joue au serveur, au tick : la conduite du chenillé, la charge du buggy, et les mesures.
     *
     * @param event tick du serveur
     */
    @SubscribeEvent
    public static void menerLesEngins(TickEvent.ServerTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || !poses || phase != Phase.TOURNAGE) {
            return;
        }
        ServerLevel level = event.getServer().overworld();
        if (!(level.getEntity(tombereau) instanceof AxionEntity benne)
                || !(level.getEntity(pelleteuse) instanceof AxionEntity pelle)) {
            return;
        }
        try {
            mener(benne, pelle);
        } catch (RuntimeException faute) {
            fauteServeur = faute;
        }
        tick++;
    }

    private static void variable(AxionEntity engin, String nom, double valeur) {
        engin.variables().set(engin.variables().declared().indexOf(nom), valeur, "film");
    }

    private static void mener(AxionEntity benne, AxionEntity pelle) {
        placeTombereau = benne.position();
        placePelleteuse = pelle.position();
        if (tick == 0) {
            departTombereau = benne.position();
            departPelleteuse = pelle.position();
            variable(benne, "chargement", 1.0);
            variable(pelle, "fleche", 0.45);
            ForgeAxionApi.view(pelle).loads().set("godet", 1200.0);
        } else if (tick == 20) {
            etape = "Benne pleine et godet chargé de 1 200 kg : les deux engins avancent sur leurs bandes";
            benne.drive(new dev.axion.api.vehicle.DriverInput(0.4, 0, 0, 0, 0, 1));
            pelle.drive(new dev.axion.api.vehicle.DriverInput(0.4, 0, 0, 0, 0, 1));
        } else if (tick == 70) {
            avanceTombereau = benne.position().distanceTo(departTombereau);
            avancePelleteuse = pelle.position().distanceTo(departPelleteuse);
            etape = "Frein à main : les barbotins tiennent les bandes";
            benne.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 1.0, 1));
            pelle.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 1.0, 1));
        } else if (tick == 100) {
            capTombereau = cap(benne);
            capPelleteuse = cap(pelle);
            etape = "À l'arrêt, steer seul : les bandes tournent en sens opposés, les engins pivotent sur place";
            benne.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 1.0, 0, 0, 1));
            pelle.drive(new dev.axion.api.vehicle.DriverInput(0, 0, -1.0, 0, 0, 1));
        } else if (tick == 190) {
            etape = "La tourelle tourne, le bras se plie sous sa charge ; la benne bascule et se vide";
            benne.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 1.0, 1));
            pelle.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 1.0, 1));
            variable(benne, "bascule", 1.0);
            variable(pelle, "azimut", 0.8);
            variable(pelle, "balancier", 0.5);
        } else if (tick == 290) {
            etape = "La benne redescend, la tourelle revient";
            variable(benne, "bascule", 0.0);
            variable(pelle, "azimut", -0.4);
        } else if (tick == REPOSES) {
            etape = "Reposés au départ, devant trois rangs de dalles d'un demi-bloc";
            ServerLevel level = (ServerLevel) benne.level();
            for (int z : DALLES) {
                for (int x = -9; x <= 9; x++) {
                    level.setBlockAndUpdate(new BlockPos(x, SOL, z), Blocks.STONE_SLAB.defaultBlockState());
                }
            }
            variable(benne, "bascule", 0.0);
            variable(benne, "chargement", 1.0);
            variable(pelle, "azimut", 0.0);
            org.joml.Quaternionf versLaCamera = new org.joml.Quaternionf(0f, 1f, 0f, 0f);
            ForgeAxionApi.view(benne).teleport(new dev.axion.api.assembly.Transform(new Vec3(5.5, SOL + 1.0, -9.0),
                    versLaCamera, new Vec3(1, 1, 1)), true);
            ForgeAxionApi.view(pelle).teleport(new dev.axion.api.assembly.Transform(new Vec3(-5.5, SOL + 1.0, -9.0),
                    versLaCamera, new Vec3(1, 1, 1)), true);
        } else if (tick == OBSTACLE) {
            etape = "Franchissement : les bandes montent chaque rang et l'engin suit";
            // Trois tonnes dans la benne : la dalle se monte à pleins gaz.
            benne.drive(new dev.axion.api.vehicle.DriverInput(1.0, 0, 0, 0, 0, 1));
            pelle.drive(new dev.axion.api.vehicle.DriverInput(0.6, 0, 0, 0, 0, 1));
        } else if (tick == ARRET) {
            etape = "Frein : les deux engins s'arrêtent";
            benne.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 1.0, 1));
            pelle.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 1.0, 1));
        } else if (tick == GARE) {
            etape = "Garé, benne pleine, sans frein ni commande : il reste où il est";
            benne.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 0, 1));
            placeGaree = benne.position();
        }
        if (tick > OBSTACLE && tick < ARRET) {
            montee = Math.max(montee, benne.getY() - departTombereau.y);
            franchiTombereau = benne.getZ();
            franchiPelleteuse = pelle.getZ();
            for (AxionEntity engin : new AxionEntity[] {benne, pelle}) {
                if (engin.getZ() > DEGAGE) {
                    engin.drive(new dev.axion.api.vehicle.DriverInput(0, 0, 0, 0, 0.6, 1));
                }
            }
        }
        if (tick > GARE && tick <= FIN_GARE) {
            derive = benne.position().distanceTo(placeGaree);
        }
        if (tick > 100 && tick <= 190) {
            lacetTombereau = ecart(cap(benne), capTombereau);
            lacetPelleteuse = ecart(cap(pelle), capPelleteuse);
        }
        if (tick > 190) {
            benneBasculee = Math.max(benneBasculee, ForgeAxionApi.view(benne).joints().view("benne").orElseThrow().position());
            tourelle = Math.max(tourelle, Math.abs(ForgeAxionApi.view(pelle).joints().view("azimut").orElseThrow().position()));
        }
    }

    private static double ecart(double cap, double depart) {
        double e = cap - depart;
        return Math.abs(Math.atan2(Math.sin(e), Math.cos(e)));
    }

    /** Le cap de l'engin, en radians, autour de +Y. */
    private static double cap(AxionEntity engin) {
        org.joml.Quaternionf q = engin.bodyRotation();
        org.joml.Vector3f avant = q.transform(new org.joml.Vector3f(0, 0, -1));
        return Math.atan2(-avant.x, -avant.z);
    }

    /** La caméra, une autre entité : trois plans, large puis la pelleteuse puis le tombereau, de près. */
    private static void cadrer(Minecraft minecraft) {
        if (camera == null) {
            return;
        }
        Vec3 oeil;
        Vec3 vise;
        Vec3 t = placeTombereau;
        Vec3 p = placePelleteuse;
        if (tick < 100) {
            oeil = new Vec3(0.5, SOL + 3.2, 6.5);
            vise = new Vec3(0.5, SOL + 0.9, -3.0);
        } else if (tick < 190) {
            oeil = p.add(3.2, 1.6, 4.2);
            vise = p.add(0.0, 0.7, 0.0);
        } else if (tick < 290) {
            oeil = t.add(4.0, 1.5, 4.0);
            vise = t.add(0.0, 0.8, -0.5);
        } else if (tick < REPOSES) {
            oeil = p.add(-4.5, 1.8, 3.5);
            vise = p.add(0.0, 1.0, 0.0);
        } else if (tick < GARE) {
            oeil = new Vec3(11.5, SOL + 2.2, 3.5);
            vise = new Vec3(2.5, SOL + 0.8, -2.0);
        } else {
            oeil = t.add(4.6, 1.4, 2.4);
            vise = t.add(0.0, 0.8, 0.0);
        }
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 d = vise.subtract(oeil);
        float lacetCamera = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        camera.setYRot(lacetCamera);
        camera.setXRot(tangage);
        camera.yRotO = lacetCamera;
        camera.xRotO = tangage;
        if (camera instanceof ArmorStand support) {
            support.yHeadRot = lacetCamera;
            support.yHeadRotO = lacetCamera;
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
                // Un monde de même nom garderait les engins d'un tournage précédent.
                oublierLeMonde(minecraft);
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
                    throw new IllegalStateException("definitions d'essai indisponibles : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                if (!poses && !demandes) {
                    demandes = true;
                    auServeur(minecraft, () -> poserLesEngins(minecraft));
                }
                if (poses && minecraft.level.getEntity(tombereau) != null && minecraft.level.getEntity(pelleteuse) != null
                        && depuis(5.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-217");
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    private static void oublierLeMonde(Minecraft minecraft) {
        if (!minecraft.getLevelSource().levelExists(MONDE)) {
            return;
        }
        try (var acces = minecraft.getLevelSource().createAccess(MONDE)) {
            acces.deleteLevel();
        } catch (IOException faute) {
            throw new java.io.UncheckedIOException(faute);
        }
    }

    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        for (int x = -12; x <= 12; x++) {
            for (int z = -14; z <= 14; z++) {
                boolean damier = ((x + z) & 1) == 0;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (damier ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(0.5, SOL + 4.0, 14.0);
        decorPret = true;
    }

    private static void poserLesEngins(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            // Tournés vers la caméra : ils avancent vers elle, puis pivotent sous ses yeux.
            tombereau = AssembliesDeTest.poser(level, "axion:example/crawler_dumper", new Vec3(5.5, SOL + 1.0, -9.0),
                    new float[] {0f, 1f, 0f, 0f}).getId();
            pelleteuse = AssembliesDeTest.poser(level, "axion:example/crawler_excavator",
                    new Vec3(-5.5, SOL + 1.0, -9.0), new float[] {0f, 1f, 0f, 0f}).getId();
            poses = true;
        } catch (IllegalStateException pasEncore) {
            // Une definition attend encore sa compilation : on repasse à la frame suivante.
            demandes = false;
        }
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), etape, valeurs(),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (secondes >= DUREE && tick > FIN_GARE) {
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
        }
    }

    private static String valeurs() {
        if (tick >= REPOSES) {
            return String.format(Locale.ROOT, "tombereau : monté de %.2f bloc, à z %.1f   ·   pelleteuse : à z %.1f   ·   garé :"
                    + " dérive %.3f bloc", montee, placeTombereau.z, placePelleteuse.z, Double.isNaN(derive) ? 0.0 : derive);
        }
        return String.format(Locale.ROOT, "tombereau : avancé %.1f bloc, pivot %.2f rad, benne %.2f rad   ·   pelleteuse : avancé"
                        + " %.1f bloc, pivot %.2f rad, tourelle %.2f rad", avanceTombereau, lacetTombereau, benneBasculee,
                avancePelleteuse, lacetPelleteuse, tourelle);
    }

    /** Les deux engins ont avancé et pivoté sur place ; la benne a basculé et la tourelle a tourné. */
    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        if (avanceTombereau < 1.5 || avancePelleteuse < 1.0) {
            faute.append(String.format(Locale.ROOT, "avancé : tombereau %.2f, pelleteuse %.2f ; ", avanceTombereau,
                    avancePelleteuse));
        }
        if (lacetTombereau < 0.5 || lacetPelleteuse < 0.5) {
            faute.append(String.format(Locale.ROOT, "pivot : tombereau %.2f, pelleteuse %.2f ; ", lacetTombereau,
                    lacetPelleteuse));
        }
        if (benneBasculee < 0.3 || tourelle < 0.2) {
            faute.append(String.format(Locale.ROOT, "benne %.2f, tourelle %.2f ; ", benneBasculee, tourelle));
        }
        int dernier = DALLES[DALLES.length - 1];
        if (franchiTombereau < dernier || franchiPelleteuse < dernier || montee < 0.3) {
            faute.append(String.format(Locale.ROOT, "franchissement : tombereau à z %.2f, pelleteuse à z %.2f, montée %.2f ; ",
                    franchiTombereau, franchiPelleteuse, montee));
        }
        if (!(derive <= DERIVE_ADMISE)) {
            faute.append(String.format(Locale.ROOT, "garé, il a glissé de %.3f ; ", derive));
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
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"avance_tombereau\": %.3f,"
                        + " \"avance_pelleteuse\": %.3f, \"pivot_tombereau\": %.3f, \"pivot_pelleteuse\": %.3f,"
                        + " \"benne\": %.3f, \"tourelle\": %.3f, \"montee\": %.3f, \"derive_gare\": %.4f}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", avanceTombereau, avancePelleteuse,
                lacetTombereau, lacetPelleteuse, benneBasculee, tourelle, montee,
                Double.isNaN(derive) ? -1.0 : derive);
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
