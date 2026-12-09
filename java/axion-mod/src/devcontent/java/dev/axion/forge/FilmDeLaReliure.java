package dev.axion.forge;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.AxionMod;
import dev.axion.api.content.ContentKind;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.asset.AssetSource;
import dev.axion.content.RegisteredContent;
import dev.axion.lifecycle.AxionRuntime;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film de la reliure à chaud (ADR-175 D5) : un véhicule roule, un villageois au volant, et sa definition est rechargée
 * en pleine route — révision 2, échelle 1,3, les deux premiers sièges échangés. La même assembly prend la nouvelle forme
 * sans quitter sa place, garde son élan et l'entrée du mod qui la conduit, et le villageois garde son siège par son nom.
 * Le film mesure ce que le client a reçu et se juge dessus, écrit {@code termine.json} et s'arrête. Inerte sans
 * {@code -Daxion.film=reliure} ; le lancement Gradle {@code runFilmReliure} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLaReliure {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "reliure".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-reliure";

    private static final String DEFINITION = System.getProperty("axion.film.definition", "axion:test/vehicule");

    private static final double FACTEUR = 1.3;

    /** Le gaz que le mod tient, du début à la fin. */
    private static final double GAZ = 0.3;

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, TOURNAGE, FIN }

    private enum Etape {
        PRESENTATION(3.5), ROULE(5.0), RECHARGE(4.5), APRES(3.5);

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
    private static volatile int idVehicule;
    private static volatile int idVillageois;
    private static volatile RuntimeException fauteServeur;

    private static Etape etape = Etape.PRESENTATION;
    private static double debutEtape;
    private static boolean entree;
    private static Tournage tournage;
    private static Entity camera;
    private static double suivi;

    // Les mesures, au client : une ligne par image capturée.
    private static final java.util.List<double[]> traces = new java.util.ArrayList<>();
    private static double hauteurAvant;
    private static double demandeA = -1.0;
    private static double reliéeA = -1.0;
    /** CAP-33 : les images depuis la demande, et celles où une assembly était dessinée en boîte de repli. */
    private static int imagesDepuisLaDemande;
    private static int imagesEnBoite;

    // Les mesures, au serveur : une ligne par tick du tournage — instant, x, vitesse horizontale, endormie, révision.
    private static final java.util.Queue<double[]> serveur = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static volatile long debutTournage;

    // Ce que le serveur dit à la fin.
    private static volatile String siegeFinal;
    private static volatile int revisionFinale;

    private FilmDeLaReliure() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event frame du client
     */
    @SubscribeEvent
    public static void filmerLaReliure(TickEvent.RenderTickEvent event) {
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
            jouer(minecraft, event.renderTickTime);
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
    public static void veillerALaReliure(TickEvent.ClientTickEvent event) {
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
     * Ce que la physique fait de l'assembly, tick après tick : l'image du client ne dit pas à elle seule si le serveur
     * s'est arrêté.
     *
     * @param event tick du serveur
     */
    @SubscribeEvent
    public static void releverLeServeur(TickEvent.ServerTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || debutTournage == 0L) {
            return;
        }
        if (event.getServer().overworld().getEntity(idVehicule) instanceof AxionEntity vehicule) {
            Vec3 vitesse = vehicule.currentVelocity(false);
            serveur.add(new double[] {(System.nanoTime() - debutTournage) / 1e9, vehicule.getX(),
                    Math.hypot(vitesse.x, vitesse.z), vehicule.asleep() ? 1 : 0,
                    vehicule.held() == null ? 0 : vehicule.definitionRevision()});
        }
    }

    /** La caméra, de côté, qui suit le véhicule le long de la piste. */
    private static void cadrer(Minecraft minecraft, float partiel) {
        if (camera == null) {
            return;
        }
        Entity vehicule = minecraft.level.getEntity(idVehicule);
        if (vehicule != null) {
            suivi = vehicule.getPosition(partiel).x;
        }
        Vec3 oeil = new Vec3(suivi - 2.0, SOL + 4.5, -15.0);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        Vec3 vise = new Vec3(suivi + 0.5, SOL + 1.6, 0.5).subtract(oeil);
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

    private static void jouer(Minecraft minecraft, float partiel) {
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
                if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(90)) {
                    throw new IllegalStateException(DEFINITION + " indisponible : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                if (!posee && !demandee) {
                    demandee = true;
                    auServeur(minecraft, () -> poser(minecraft));
                }
                // Un modèle se prépare chez le client avant sa première image, et le corps se pose sur la piste.
                if (posee && minecraft.level.getEntity(idVehicule) != null
                        && minecraft.level.getEntity(idVillageois) != null && depuis(10.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-175");
                    debutEtape = 0.0;
                    debutTournage = tournage.debut();
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft, partiel);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(6000);
        for (int x = -20; x <= 220; x++) {
            for (int z = -6; z <= 7; z++) {
                // Des bandes de quatre blocs : la vitesse se voit défiler.
                boolean bande = Math.floorMod(x, 8) < 4;
                boolean bord = z == -6 || z == 7;
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (bord ? Blocks.YELLOW_CONCRETE : bande ? Blocks.SMOOTH_STONE : Blocks.LIGHT_GRAY_CONCRETE)
                                .defaultBlockState());
            }
            if (Math.floorMod(x, 10) == 0) {
                for (int h = 0; h < 3; h++) {
                    level.setBlockAndUpdate(new BlockPos(x, SOL + h, 9),
                            (h % 2 == 0 ? Blocks.WHITE_CONCRETE : Blocks.BLACK_CONCRETE).defaultBlockState());
                }
            }
        }
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(0.5, SOL + 2.0, -24.0);
        decorPret = true;
    }

    private static void poser(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        AxionEntity vehicule;
        try {
            // L'avant du véhicule est vers -Z dans son repère : tourné d'un quart de tour, il regarde vers +X.
            float demi = (float) Math.sqrt(0.5);
            vehicule = AssembliesDeTest.poser(level, DEFINITION, new Vec3(0.5, SOL + 0.6, 0.5),
                    new float[] {0f, -demi, 0f, demi});
        } catch (IllegalStateException pasEncore) {
            demandee = false;
            return;
        }
        Villager villageois = EntityType.VILLAGER.create(level);
        villageois.setNoAi(true);
        villageois.setPersistenceRequired();
        villageois.setPos(vehicule.getX(), vehicule.getY() + 2.0, vehicule.getZ());
        level.addFreshEntity(villageois);
        if (vehicule.held() == null || !vehicule.sit(villageois, conducteur(vehicule))) {
            // La definition attend encore sa compilation : on repasse à la frame suivante.
            villageois.discard();
            vehicule.discard();
            demandee = false;
            return;
        }
        idVehicule = vehicule.getId();
        idVillageois = villageois.getId();
        posee = true;
    }

    /** {@return le rang du siège « conducteur »} */
    private static int conducteur(AxionEntity vehicule) {
        var sieges = vehicule.held().seating().seats();
        for (int rang = 0; rang < sieges.size(); rang++) {
            if (sieges.get(rang).name().equals("conducteur")) {
                return rang;
            }
        }
        throw new IllegalStateException(DEFINITION + " n'a pas de siège « conducteur »");
    }

    private static AxionEntity auServeurVehicule(Minecraft minecraft) {
        return (AxionEntity) minecraft.getSingleplayerServer().overworld().getEntity(idVehicule);
    }

    /** La definition révisée : révision 2, à l'échelle {@link #FACTEUR}, les deux premiers sièges échangés. */
    private static AssetSource revisee() {
        AssetSource courantes = RegisteredContent.source(ContentKind.DEFINITION);
        int deux = DEFINITION.indexOf(':');
        String chemin = DEFINITION.substring(0, deux) + ":axion/definitions/" + DEFINITION.substring(deux + 1) + ".json";
        if (!courantes.list().contains(chemin)) {
            throw new IllegalStateException("definition introuvable : " + chemin);
        }
        byte[] nouvelle;
        try {
            JsonObject racine = JsonParser.parseString(new String(courantes.read(chemin), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            // L'échelle d'une definition existe depuis le schéma 9.
            racine.addProperty("schema", Math.max(racine.get("schema").getAsInt(), 10));
            racine.addProperty("revision", 2);
            racine.addProperty("scale", FACTEUR);
            JsonArray sieges = racine.getAsJsonArray("seats");
            JsonElement premier = sieges.get(0);
            sieges.set(0, sieges.get(1));
            sieges.set(1, premier);
            nouvelle = new GsonBuilder().create().toJson(racine).getBytes(StandardCharsets.UTF_8);
        } catch (IOException faute) {
            throw new IllegalStateException("definition illisible : " + chemin, faute);
        }
        return new AssetSource() {
            @Override
            public List<String> list() {
                return courantes.list();
            }

            @Override
            public byte[] read(String lu) throws IOException {
                return chemin.equals(lu) ? nouvelle : courantes.read(lu);
            }
        };
    }

    private static void tourner(Minecraft minecraft, float partiel) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double dansEtape = secondes - debutEtape;
        Entity vehicule = minecraft.level.getEntity(idVehicule);
        if (vehicule == null) {
            throw new IllegalStateException("le client a perdu l'assembly");
        }
        if (!entree) {
            entree = true;
            if (etape == Etape.ROULE) {
                auServeur(minecraft, () -> ForgeAxionApi.view(auServeurVehicule(minecraft)).vehicle().orElseThrow()
                        .drive(new DriverInput(GAZ, 0, 0, 0, 0, 0)));
            } else if (etape == Etape.RECHARGE) {
                hauteurAvant = vehicule.getBoundingBox().getYsize();
                demandeA = secondes;
                auServeur(minecraft, () -> {
                    AxionRuntime runtime = RuntimeAccess.get();
                    runtime.onDefinitionReload(revisee());
                });
            }
        }
        Vec3 position = vehicule.getPosition(partiel);
        traces.add(new double[] {secondes, position.x, position.y, position.z});
        if (demandeA >= 0) {
            dev.axion.forge.client.AxionRenderPass.FrameStats image = dev.axion.forge.client.AxionRenderPass.lastFrame();
            imagesDepuisLaDemande++;
            if (image.withAsset() < image.assemblies()) {
                imagesEnBoite++;
            }
        }
        if (reliéeA < 0 && demandeA >= 0 && vehicule.getBoundingBox().getYsize() > 1.15 * hauteurAvant) {
            reliéeA = secondes;
            LOGGER.info("[film] le client voit la nouvelle taille {} ms après la demande",
                    Math.round((reliéeA - demandeA) * 1000));
        }
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs((AxionEntity) vehicule),
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape >= etape.duree) {
            if (etape == Etape.APRES) {
                if (revisionFinale == 0) {
                    if (dansEtape < etape.duree + 2.0) {
                        interrogerLeServeur(minecraft);
                        return;
                    }
                    throw new IllegalStateException("le serveur n'a pas répondu");
                }
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement(minecraft));
                return;
            }
            etape = Etape.values()[etape.ordinal() + 1];
            debutEtape = secondes;
            entree = false;
        }
    }

    private static volatile boolean interroge;

    private static void interrogerLeServeur(Minecraft minecraft) {
        if (interroge) {
            return;
        }
        interroge = true;
        auServeur(minecraft, () -> {
            AxionEntity vehicule = auServeurVehicule(minecraft);
            Entity villageois = minecraft.getSingleplayerServer().overworld().getEntity(idVillageois);
            int siege = villageois != null && villageois.getVehicle() == vehicule ? vehicule.seatOf(villageois) : -1;
            siegeFinal = siege < 0 ? "aucun" : vehicule.held().seating().seats().get(siege).name() + " (rang " + siege + ")";
            revisionFinale = vehicule.definitionRevision();
        });
    }

    private static String legende() {
        return switch (etape) {
            case PRESENTATION -> "Une voiture en révision 1, un villageois au siège « conducteur »";
            case ROULE -> "Un mod la conduit : VehicleControl.drive, gaz à 30 %";
            case RECHARGE -> "Sa definition est rechargée en pleine route : révision 2, échelle 1,3, sièges échangés";
            case APRES -> "La même assembly : elle roule toujours, le villageois a gardé le siège « conducteur »";
        };
    }

    private static String valeurs(AxionEntity vehicule) {
        return String.format(Locale.ROOT, "vitesse %.1f m/s   ·   hauteur de la boîte %.2f m   ·   révision %d",
                vitesse(0.25), vehicule.getBoundingBox().getYsize(), vehicule.definitionRevision());
    }

    /** {@return la vitesse horizontale sur les dernières secondes relevées} */
    private static double vitesse(double fenetre) {
        if (traces.size() < 2) {
            return 0.0;
        }
        double[] fin = traces.get(traces.size() - 1);
        for (int rang = traces.size() - 2; rang >= 0; rang--) {
            double[] debut = traces.get(rang);
            if (fin[0] - debut[0] >= fenetre || rang == 0) {
                return Math.hypot(fin[1] - debut[1], fin[3] - debut[3]) / Math.max(1e-3, fin[0] - debut[0]);
            }
        }
        return 0.0;
    }

    /** {@return la vitesse horizontale moyenne entre deux instants du film} */
    private static double vitesseEntre(double de, double a) {
        double[] premier = null;
        double[] dernier = null;
        for (double[] ligne : traces) {
            if (ligne[0] >= de && ligne[0] <= a) {
                premier = premier == null ? ligne : premier;
                dernier = ligne;
            }
        }
        if (premier == null || dernier[0] <= premier[0]) {
            return Double.NaN;
        }
        return Math.hypot(dernier[1] - premier[1], dernier[3] - premier[3]) / (dernier[0] - premier[0]);
    }

    /**
     * {@return le plus grand déplacement entre deux images autour de la reliure, de la demande à une seconde après que le
     * client l'a vue} Ailleurs, une image longue de la machine rattrape d'un coup ce qu'elle a manqué : cela ne dit rien
     * de la reliure.
     */
    private static double plusGrandSaut() {
        double pire = 0.0;
        for (int rang = 1; rang < traces.size(); rang++) {
            double[] a = traces.get(rang - 1);
            double[] b = traces.get(rang);
            if (b[0] >= demandeA && b[0] <= (reliéeA < 0 ? demandeA : reliéeA) + 1.0) {
                pire = Math.max(pire, Math.sqrt((b[1] - a[1]) * (b[1] - a[1]) + (b[2] - a[2]) * (b[2] - a[2])
                        + (b[3] - a[3]) * (b[3] - a[3])));
            }
        }
        return pire;
    }

    private static String mesures(Minecraft minecraft) {
        Entity vehicule = minecraft.level == null ? null : minecraft.level.getEntity(idVehicule);
        double hauteur = vehicule == null ? 0.0 : vehicule.getBoundingBox().getYsize();
        return String.format(Locale.ROOT, "\"definition\": \"%s\", \"rapportHauteur\": %.3f, \"delaiMs\": %d,"
                        + " \"vitesseAvant\": %.2f, \"vitesseApres\": %.2f, \"vitesseFin\": %.2f, \"plusGrandSaut\": %.3f,"
                        + " \"revision\": %d, \"siege\": \"%s\", \"imagesEnBoite\": %d, \"imagesDepuisLaDemande\": %d",
                DEFINITION, hauteurAvant > 0 ? hauteur / hauteurAvant : 0.0,
                reliéeA < 0 ? -1 : Math.round((reliéeA - demandeA) * 1000), vitesseEntre(demandeA - 0.5, demandeA),
                vitesseEntre(reliéeA + 0.3, reliéeA + 0.8), vitesse(0.5), plusGrandSaut(), revisionFinale, siegeFinal,
                imagesEnBoite, imagesDepuisLaDemande);
    }

    /** La reliure a eu lieu, sans arrêt ni téléportation, et le conducteur a gardé son siège par son nom. */
    private static String jugement(Minecraft minecraft) {
        StringBuilder faute = new StringBuilder();
        Entity vehicule = minecraft.level.getEntity(idVehicule);
        double rapport = vehicule.getBoundingBox().getYsize() / hauteurAvant;
        double avant = vitesseEntre(demandeA - 0.5, demandeA);
        double apres = vitesseEntre(reliéeA + 0.3, reliéeA + 0.8);
        if (reliéeA < 0) {
            faute.append("le client n'a pas vu la nouvelle taille ; ");
        }
        if (Math.abs(rapport - FACTEUR) > 0.1 * FACTEUR) {
            faute.append(String.format(Locale.ROOT, "rapport de hauteur %.3f au lieu de %.1f ; ", rapport, FACTEUR));
        }
        if (!(avant > 2.0) || !(apres > 0.5 * avant)) {
            faute.append(String.format(Locale.ROOT, "vitesse %.2f puis %.2f m/s ; ", avant, apres));
        }
        if (plusGrandSaut() > 1.5) {
            faute.append(String.format(Locale.ROOT, "saut de %.2f bloc entre deux images ; ", plusGrandSaut()));
        }
        if (imagesDepuisLaDemande == 0 || imagesEnBoite > 0) {
            faute.append(String.format(Locale.ROOT, "%d image(s) en boîte de repli sur %d depuis la demande ; ",
                    imagesEnBoite, imagesDepuisLaDemande));
        }
        if (revisionFinale != 2 || !siegeFinal.startsWith("conducteur")) {
            faute.append("révision ").append(revisionFinale).append(", siège ").append(siegeFinal);
        }
        return faute.length() == 0 ? null : faute.toString();
    }

    private static void ecrire(Path fichier, String entete, Iterable<double[]> lignes) throws IOException {
        StringBuilder texte = new StringBuilder(entete).append('\n');
        for (double[] ligne : lignes) {
            for (int rang = 0; rang < ligne.length; rang++) {
                texte.append(rang == 0 ? "" : ",").append(String.format(Locale.ROOT, "%.4f", ligne[rang]));
            }
            texte.append('\n');
        }
        Files.writeString(fichier, texte.toString(), StandardCharsets.UTF_8);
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
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s, %s}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", mesures(minecraft));
        try {
            Files.createDirectories(dossier(minecraft));
            ecrire(dossier(minecraft).resolve("client.csv"), "t,x,y,z", traces);
            ecrire(dossier(minecraft).resolve("serveur.csv"), "t,x,vitesse,endormie,revision", serveur);
            Files.writeString(dossier(minecraft).resolve("termine.json"), bilan, StandardCharsets.UTF_8);
        } catch (IOException faute2) {
            LOGGER.error("bilan non écrit", faute2);
        }
        LOGGER.info("[film] bilan : {}", bilan.trim());
        minecraft.stop();
    }
}
