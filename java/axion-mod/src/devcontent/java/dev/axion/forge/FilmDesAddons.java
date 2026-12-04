package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.seat.SeatPlacement;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleStatus;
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
 * Le film des derniers services d'addon (ADR-190, CAP-11), sur le buggy diesel du mod témoin : sa definition nomme le canal
 * {@code example_addon:exhaust}, et le mod fait de la fumée au node d'attelage, selon le régime, à chaque image du client ;
 * le serveur écrit ensuite une plaque dans les données du mod, qu'AXION envoie aux clients, et le mod l'affiche. Le film
 * mesure à chaque étape ce que le client voit (particules, plaque lue) et ce que le serveur sait (régime, déplacement), se
 * juge, écrit {@code termine.json} et s'arrête. Inerte sans {@code -Daxion.film=addons} ; le lancement Gradle
 * {@code runFilmAddons} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesAddons {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "addons".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-addons";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    private static final int DEMI_TERRAIN = 40;

    private static final String DEFINITION = "example_addon:diesel_buggy";
    private static final String MOD_TEMOIN = "example_addon";
    private static final String PREMIERE_PLAQUE = "AB-123-CD";
    private static final String SECONDE_PLAQUE = "AXION-11";

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private enum Etape {
        PRESENTATION(4.0), DEMARRAGE(5.0), REGIME(5.0), ROULE(7.0), ARRET(3.0), PLAQUE(4.0), SECONDE(4.0), COUPE(4.0);

        final double duree;

        Etape(double duree) {
            this.duree = duree;
        }
    }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean posee;
    private static volatile boolean demandee;
    private static volatile int id;
    private static volatile RuntimeException fauteServeur;

    private static Etape etape = Etape.PRESENTATION;
    private static double debutEtape;
    private static boolean entree;
    private static Tournage tournage;
    private static Entity camera;
    private static double angle = Double.NaN;

    /** Le régime que le serveur donne, relevé à chaque tick. */
    private static volatile double regime;

    /** Ce que chaque étape a montré de plus : régime, particules, et la position de départ du trajet. */
    private static double regimeMax;
    private static int particulesMax;
    private static Vec3 depart;
    private static final double[] regimes = new double[Etape.values().length];
    private static final int[] particules = new int[Etape.values().length];
    private static final int[] particulesFin = new int[Etape.values().length];
    private static final String[] plaques = new String[Etape.values().length];
    private static double trajet;

    private FilmDesAddons() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLesAddons(TickEvent.RenderTickEvent event) {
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
     * Le film ne se joue jamais en pause. La ligne au-dessus de la barre d'action n'est pas effacée : le mod témoin y
     * écrit la plaque.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void veillerAuxAddons(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
        }
    }

    /**
     * La caméra tourne autour du buggy du côté de son attelage, à trois quarts arrière, et le suit sans à-coup : la fumée
     * que le mod pose au node se voit à toutes les étapes.
     */
    private static void cadrer(Minecraft minecraft) {
        if (camera == null || minecraft.level == null) {
            return;
        }
        if (!(minecraft.level.getEntity(id) instanceof AxionEntity buggy)) {
            return;
        }
        float partiel = minecraft.getFrameTime();
        AxionEntity.RenderPose montree = buggy.renderPose(partiel);
        Vec3 centre = new Vec3(montree.x(), montree.y(), montree.z());
        SeatPlacement.Pose attelage = buggy.nodePoseAt(nodeAttelage(), montree);
        double voulu = Double.isNaN(angle) ? 0.0 : angle;
        if (attelage != null) {
            voulu = Math.atan2(attelage.z() - centre.z, attelage.x() - centre.x) + Math.toRadians(40);
        }
        if (Double.isNaN(angle)) {
            angle = voulu;
        } else {
            double ecart = Math.atan2(Math.sin(voulu - angle), Math.cos(voulu - angle));
            angle += ecart * 0.02;
        }
        double distance = etape == Etape.PLAQUE || etape == Etape.SECONDE ? 4.6 : 5.2;
        Vec3 oeil = centre.add(Math.cos(angle) * distance, 2.2, Math.sin(angle) * distance);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 vise = centre.add(0.0, 0.5, 0.0).subtract(oeil);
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
        // La plaque s'affiche dans l'interface : elle ne se cache que pendant ses deux étapes.
        minecraft.options.hideGui = etape != Etape.PLAQUE && etape != Etape.SECONDE;
    }

    private static int nodeAttelage() {
        List<String> noms = AxionEntities.nodeNames(DEFINITION).orElse(List.of());
        return noms.indexOf("attelage");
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
                    // La fumée du mod témoin est une particule : toutes se dessinent.
                    minecraft.options.particles().set(ParticleStatus.ALL);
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
                    throw new IllegalStateException("le buggy du mod témoin est indisponible : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                if (!posee && !demandee) {
                    demandee = true;
                    auServeur(minecraft, () -> poserLeBuggy(minecraft));
                }
                // Un modèle se prépare chez le client avant sa première image, et le buggy se pose sur ses roues.
                if (posee && minecraft.level.getEntity(id) != null && depuis(8.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-190");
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
        for (int x = -DEMI_TERRAIN; x <= DEMI_TERRAIN; x++) {
            for (int z = -DEMI_TERRAIN; z <= DEMI_TERRAIN; z++) {
                // Un quadrillage de 4 blocs : le déplacement du buggy se lit au sol.
                boolean ligne = Math.floorMod(x, 4) == 0 || Math.floorMod(z, 4) == 0;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (ligne ? Blocks.WHITE_CONCRETE : Blocks.GRAY_CONCRETE).defaultBlockState());
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(0.5, SOL + 2.0, -24.0);
        decorPret = true;
    }

    private static void poserLeBuggy(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            AxionEntity buggy = AssembliesDeTest.poser(level, DEFINITION, new Vec3(0.5, SOL + 0.6, 0.5),
                    new float[] {0f, 0f, 0f, 1f});
            id = buggy.getId();
            posee = true;
        } catch (IllegalStateException pasEncore) {
            // La definition attend encore sa compilation : on repasse à la frame suivante.
            demandee = false;
        }
    }

    private static Assembly buggyAuServeur(Minecraft minecraft) {
        return ForgeAxionApi.view((AxionEntity) minecraft.getSingleplayerServer().overworld().getEntity(id));
    }

    private static int particules(Minecraft minecraft) {
        return Integer.parseInt(minecraft.particleEngine.countParticles());
    }

    private static Optional<String> plaqueAuClient(Minecraft minecraft) {
        return ForgeAxionApi.view((AxionEntity) minecraft.level.getEntity(id)).customData().get(MOD_TEMOIN)
                .map(octets -> new String(octets, StandardCharsets.UTF_8));
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double dansEtape = secondes - debutEtape;
        if (!entree) {
            entree = true;
            regimeMax = 0;
            particulesMax = 0;
            if (etape == Etape.ROULE) {
                depart = minecraft.level.getEntity(id).position();
            }
            entrer(minecraft, etape);
        }
        auServeur(minecraft, () -> regime = buggyAuServeur(minecraft).vehicle().map(v -> v.state().rpm()).orElse(0.0));
        regimeMax = Math.max(regimeMax, regime);
        particulesMax = Math.max(particulesMax, particules(minecraft));
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs(minecraft),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape >= etape.duree) {
            int rang = etape.ordinal();
            regimes[rang] = regimeMax;
            particules[rang] = particulesMax;
            particulesFin[rang] = particules(minecraft);
            plaques[rang] = plaqueAuClient(minecraft).orElse("");
            if (etape == Etape.ROULE) {
                trajet = minecraft.level.getEntity(id).position().distanceTo(depart);
            }
            LOGGER.info("[film] fin de {} : régime {} tr/min, particules {} (à la fin {}), plaque « {} »", etape,
                    Math.round(regimeMax), particulesMax, particulesFin[rang], plaques[rang]);
            if (etape == Etape.COUPE) {
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
                return;
            }
            etape = Etape.values()[rang + 1];
            debutEtape = secondes;
            entree = false;
        }
    }

    /** Ce que le serveur fait à l'entrée de chaque étape, par la seule API publique, comme le ferait un mod. */
    private static void entrer(Minecraft minecraft, Etape nouvelle) {
        switch (nouvelle) {
            case DEMARRAGE -> auServeur(minecraft, () -> {
                Assembly buggy = buggyAuServeur(minecraft);
                buggy.variables().set("power", 1);
                buggy.vehicle().orElseThrow().drive(new DriverInput(0, 0, 0, 0, 1, 0));
            });
            // Débrayé : sans quoi l'embrayage automatique patine contre le frein à main et tient le régime bas.
            case REGIME -> conduire(minecraft, new DriverInput(1.0, 0, 0, 1.0, 1, 0));
            case ROULE -> conduire(minecraft, new DriverInput(0.35, 0, 0.55, 0, 0, 1));
            // Le frein à main seul : le frein tenu à l'arrêt engagerait la marche arrière d'une boîte automatique.
            case ARRET -> conduire(minecraft, new DriverInput(0, 0, 0, 0, 1, 0));
            case PLAQUE -> ecrireLaPlaque(minecraft, PREMIERE_PLAQUE);
            case SECONDE -> ecrireLaPlaque(minecraft, SECONDE_PLAQUE);
            case COUPE -> auServeur(minecraft, () -> buggyAuServeur(minecraft).variables().set("power", 0));
            case PRESENTATION -> { }
        }
    }

    private static void conduire(Minecraft minecraft, DriverInput entrees) {
        auServeur(minecraft, () -> buggyAuServeur(minecraft).vehicle().orElseThrow().drive(entrees));
    }

    private static void ecrireLaPlaque(Minecraft minecraft, String plaque) {
        auServeur(minecraft, () -> {
            if (!buggyAuServeur(minecraft).customData().put(MOD_TEMOIN, plaque.getBytes(StandardCharsets.UTF_8))) {
                throw new IllegalStateException("la plaque est refusée");
            }
        });
    }

    private static String legende() {
        return switch (etape) {
            case PRESENTATION -> "Le buggy diesel d'un addon : une piste de sa definition nomme le canal example_addon:exhaust";
            case DEMARRAGE -> "Contact mis : le moteur tourne, le mod fume au node d'attelage à chaque image";
            case REGIME -> "Plein gaz, débrayé : le régime monte, la fumée du mod s'épaissit";
            case ROULE -> "Il roule : la fumée suit le node, où que soit le véhicule";
            case ARRET -> "Frein à main : il s'arrête, le moteur revient au ralenti";
            case PLAQUE -> "Le serveur écrit une plaque dans les données du mod : AXION l'envoie aux clients, le mod l'affiche";
            case SECONDE -> "La plaque change au serveur : chaque client qui voit le véhicule la reçoit";
            case COUPE -> "Contact coupé : la porte engine.running ferme le canal, plus de fumée";
        };
    }

    private static String valeurs(Minecraft minecraft) {
        return String.format(Locale.ROOT, "régime au serveur : %.0f tr/min   ·   particules au client : %d   ·   "
                + "plaque lue au client : %s", regime, particules(minecraft), plaqueAuClient(minecraft).orElse("aucune"));
    }

    /** Chaque étape doit avoir montré ce qu'elle annonce. */
    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        exiger(faute, particules[Etape.PRESENTATION.ordinal()] == 0, "de la fumée moteur coupé");
        exiger(faute, particules[Etape.DEMARRAGE.ordinal()] > 0, "aucune fumée au démarrage");
        exiger(faute, regimes[Etape.DEMARRAGE.ordinal()] > 600, "le moteur n'a pas démarré");
        exiger(faute, regimes[Etape.REGIME.ordinal()] > 2000, "le régime n'est pas monté");
        exiger(faute, particules[Etape.REGIME.ordinal()] >= 2 * particules[Etape.DEMARRAGE.ordinal()],
                "la fumée ne s'est pas épaissie");
        exiger(faute, trajet > 2.0, "le buggy n'a pas roulé");
        exiger(faute, PREMIERE_PLAQUE.equals(plaques[Etape.PLAQUE.ordinal()]), "la première plaque n'est pas arrivée");
        exiger(faute, SECONDE_PLAQUE.equals(plaques[Etape.SECONDE.ordinal()]), "la seconde plaque n'est pas arrivée");
        exiger(faute, particulesFin[Etape.COUPE.ordinal()] == 0, "de la fumée après le contact coupé");
        return faute.length() == 0 ? null : faute.toString();
    }

    private static void exiger(StringBuilder faute, boolean tenu, String sinon) {
        if (!tenu) {
            faute.append(sinon).append(" ; ");
        }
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
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"trajet\": %.1f}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", trajet);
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
