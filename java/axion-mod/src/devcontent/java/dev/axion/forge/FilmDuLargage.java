package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.attach.AttachResult;
import dev.axion.api.attach.Release;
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
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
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
 * Le film du réservoir largable en vol (CAP-102, ADR-229) : {@code axion:test/porteur_alimente_film} et
 * {@code axion:test/reservoir_largable_film}, copies de ceux que jugent les GameTests, à deux nuances près qui ne tiennent qu'à
 * la mise en scène : le porteur a une vraie poussée (1 500 N, au lieu d'un newton) et une tuyère de sustentation, et le réservoir
 * a sa pesanteur (le porteur n'en a pas), sans quoi rien ne tomberait.
 *
 * <p>Deux plans ({@link Tournage}) : le réservoir attaché au porteur, qui lui verse son kérosène à 4 unités par seconde pendant que
 * le porteur accélère à trente mètres du sol ; puis le largage en vol : l'attache lâche, le réservoir tombe, avec ce qui lui reste
 * dans le ventre, jusqu'au sol. La sustentation du porteur porte le poids du réservoir qu'il tient (ce que la scène écrit, tick par
 * tick, dans sa variable {@code levage}) ; le largage la coupe.
 *
 * <p>Il juge ce qu'il montre : le réservoir verse avant le largage, il emporte à terre exactement ce qu'il avait au largage (à
 * un millionième près), il tombe d'au moins vingt mètres et se pose, et le porteur continue.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDuLargage {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "largage".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-largage";
    /** Un monde plat : le sol est à y = −60, le haut de ses blocs. */
    private static final int SOL = -60;
    /** Le porteur part d'ici : trente mètres de chute, et assez de plancher devant lui pour que le réservoir s'y pose. */
    private static final Vec3 DEPART = new Vec3(-40.0, SOL + 30.0, 0.0);
    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);
    private static final double G = 9.81;
    /** Les ticks entre le début du tournage et la poussée, puis le largage, puis le plus tard où le réservoir doit avoir touché. */
    private static final int POUSSEE_AU_TICK = 40;
    private static final int LARGAGE_AU_TICK = 200;
    private static final int LIMITE_TICK = 900;
    /** Le temps que le film garde le réservoir posé à l'image, en ticks. */
    private static final int APRES_LA_CHUTE = 100;
    /** La masse du réservoir vide, et celle d'une unité de kérosène (`unit_mass` de sa réserve). */
    private static final double MASSE_VIDE = 20.0;
    private static final double MASSE_PAR_UNITE = 0.8;
    /** La poussée de la tuyère de sustentation, en newtons (`max_thrust`). */
    private static final double SUSTENTATION_MAX = 1000.0;
    /** Accélération du porteur, en part de sa poussée : 0,15 × 1 500 N sur 250 kg, de quoi arriver à 8 m/s au largage. */
    private static final double POUSSEE = 0.15;
    private static final double SOUS_LE_PORTEUR = 1.0;
    private static final double MASSE_ENSEMBLE = 300.0;
    private static final double RAPPEL_RAIDEUR = 1.5;
    private static final double RAPPEL_AMORTI = 2.5;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PRET, TOURNAGE, FIN }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean demandes;
    private static volatile boolean posesFaites;
    private static volatile boolean attache;
    private static volatile boolean tournageOuvert;
    private static volatile boolean filmFini;
    private static volatile RuntimeException fauteServeur;
    private static volatile AxionEntity porteur;
    private static volatile AxionEntity reservoir;
    private static volatile int idPorteur;
    private static volatile int idReservoir;
    private static volatile int local = -1;
    private static volatile boolean largue;
    private static volatile String titre = "";
    private static volatile String valeurs = "";
    private static Tournage tournage;
    private static Entity camera;
    private static Vec3 cible;
    private static long debutFin;

    private static double auLargage = Double.NaN;
    private static double auSol = Double.NaN;
    private static double hauteurAuLargage = Double.NaN;
    private static double hauteurMini = Double.POSITIVE_INFINITY;
    private static double porteurAuLargage = Double.NaN;
    private static double porteurALaFin = Double.NaN;
    private static double xAuLargage = Double.NaN;
    private static double xFinal = Double.NaN;
    private static double xPrecedent;
    private static double deriveAvantLargage;
    private static double yPrecedent = DEPART.y;
    private static int tickAuSol = -1;
    private static final StringBuilder FAUTES = new StringBuilder();

    private FilmDuLargage() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /** @param event frame du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de l'image */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLeLargage(TickEvent.RenderTickEvent event) {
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

    /** @param event tick du client : ni pause, ni toast */
    @SubscribeEvent
    public static void libererLeClient(TickEvent.ClientTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
            minecraft.setScreen(null);
        }
        minecraft.getToasts().clear();
    }

    /** @param event tick du serveur : l'attache, puis le scénario du vol et ses mesures */
    @SubscribeEvent
    public static void mener(TickEvent.ServerTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || !posesFaites || filmFini) {
            return;
        }
        try {
            avancer(event.getServer());
        } catch (RuntimeException faute) {
            fauteServeur = faute;
        }
    }

    private static boolean pret(AxionEntity e) {
        return e != null && e.simulated() && e.parameters() != null;
    }

    private static void avancer(MinecraftServer serveur) {
        AxionEntity p = porteur;
        AxionEntity r = reservoir;
        if (!attache) {
            if (!pret(p) || !pret(r)) {
                return;
            }
            // Attachés avant le premier tick de simulation qui compte : ils ne sont qu'un seul vol.
            AttachResult posee = ForgeAxionApi.view(p).attachments().attach("avant", ForgeAxionApi.view(r), "arriere", "rigid");
            if (!posee.attached()) {
                throw new IllegalStateException("le réservoir ne s'attache pas : " + posee.message());
            }
            ForgeAxionApi.view(p).energy().store("principal").orElseThrow().set(8.0);
            ForgeAxionApi.view(r).energy().store("appoint").orElseThrow().set(60.0);
            attache = true;
            LOGGER.info("[film] attachés");
            return;
        }
        soutenir(p, r);
        if (!tournageOuvert) {
            return;
        }
        int t = ++local;
        if (t == POUSSEE_AU_TICK) {
            fixer(p, "poussee", POUSSEE);
        }
        if (t == LARGAGE_AU_TICK) {
            auLargage = r.storeAmount(0);
            hauteurAuLargage = r.getY();
            porteurAuLargage = p.storeAmount(0);
            xAuLargage = r.getX();
            if (!ForgeAxionApi.view(p).attachments().detach("avant", Release.noCollisionUntilClear())) {
                throw new IllegalStateException("aucune attache ne tenait au largage");
            }
            largue = true;
            fixer(p, "poussee", 0.0);
            LOGGER.info("[film] largué au tick {} : le réservoir contient {} unités, à {} m du sol", t, auLargage,
                    hauteurAuLargage - SOL);
        }
        if (t % 20 == 0) {
            LOGGER.info(String.format(Locale.ROOT, "[film] tick %d : porteur (%.2f ; %.2f ; %.2f), réservoir (%.2f ; %.2f ; %.2f), "
                    + "contenus %.2f et %.2f", t, p.getX(), p.getY() - SOL, p.getZ(), r.getX(), r.getY() - SOL, r.getZ(),
                    r.storeAmount(0), p.storeAmount(0)));
        }
        if (t < LARGAGE_AU_TICK) {
            deriveAvantLargage = Math.max(deriveAvantLargage, Math.abs(r.getY() - (DEPART.y - SOUS_LE_PORTEUR)));
        }
        if (largue) {
            hauteurMini = Math.min(hauteurMini, r.getY());
            if (tickAuSol < 0 && r.getY() - SOL < 1.6 && t > LARGAGE_AU_TICK + 10) {
                tickAuSol = t;
                auSol = r.storeAmount(0);
                xFinal = r.getX();
                LOGGER.info("[film] au sol au tick {} : le réservoir contient {} unités", t, auSol);
            }
            if (tickAuSol >= 0) {
                porteurALaFin = p.storeAmount(0);
            }
        }
        titre = largue ? "Largué en vol, le réservoir tombe avec ce qui lui reste dans le ventre"
                : "Le porteur accélère à trente mètres du sol, le réservoir attaché lui verse son carburant";
        valeurs = String.format(Locale.ROOT, "réservoir : %.2f / 60 unités   ·   porteur : %.2f / 40 unités   ·   réservoir à %.1f m du"
                        + " sol   ·   vitesse du porteur %.1f m/s", r.storeAmount(0), p.storeAmount(0), r.getY() - SOL,
                (p.getX() - xPrecedent) * 20.0);
        xPrecedent = p.getX();
        if (t >= LIMITE_TICK || tickAuSol >= 0 && t >= tickAuSol + APRES_LA_CHUTE) {
            filmFini = true;
        }
    }

    /** La sustentation du porteur porte le poids du réservoir qu'il tient, contenu compris ; le largage la coupe. */
    private static void soutenir(AxionEntity p, AxionEntity r) {
        double vitesseVerticale = (p.getY() - yPrecedent) * 20.0;
        yPrecedent = p.getY();
        if (largue) {
            fixer(p, "levage", 0.0);
            return;
        }
        // Le poids que le porteur tient, plus de quoi ramener la hauteur à celle du départ et amortir ce qui la fait bouger :
        // une poussée avant décentrée penche l'ensemble, et le poids du réservoir baisse à mesure qu'il se vide.
        double poids = (MASSE_VIDE + MASSE_PAR_UNITE * r.storeAmount(0)) * G;
        double rappel = MASSE_ENSEMBLE * (RAPPEL_RAIDEUR * (DEPART.y - p.getY()) - RAPPEL_AMORTI * vitesseVerticale);
        fixer(p, "levage", Math.max(0.0, Math.min(1.0, (poids + rappel) / SUSTENTATION_MAX)));
    }

    private static void fixer(AxionEntity e, String nom, double valeur) {
        e.variables().set(e.variables().declared().indexOf(nom), valeur, "film");
    }

    // ---- le client : les phases -------------------------------------------------------------------------------------

    private static void cadrer(Minecraft minecraft) {
        if (camera == null || minecraft.player == null || minecraft.level == null) {
            return;
        }
        minecraft.options.hideGui = true;
        Entity p = minecraft.level.getEntity(idPorteur);
        Entity r = minecraft.level.getEntity(idReservoir);
        if (p == null || r == null) {
            return;
        }
        // La caméra suit le milieu de ce qui se passe, d'un peu loin, sans à-coup : le réservoir seul après le largage.
        Vec3 milieu = largue ? r.position().scale(0.9).add(p.position().scale(0.1)).add(0.0, 3.0, 0.0)
                : p.position().add(r.position()).scale(0.5);
        milieu = new Vec3(milieu.x, Math.max(milieu.y, SOL + 4.0), milieu.z);
        cible = cible == null ? milieu : cible.add(milieu.subtract(cible).scale(0.12));
        Vec3 oeil = cible.add(largue ? 3.0 : -3.0, 2.0, largue ? 17.0 : 8.0);
        Vec3 vise = cible.subtract(oeil);
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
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
        if (minecraft.getCameraEntity() != camera) {
            minecraft.setCameraEntity(camera);
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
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
                if (decorPret && depuis(5.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (!posesFaites && !demandes) {
                    demandes = true;
                    auServeur(minecraft, () -> poserLesCorps(minecraft));
                }
                if (posesFaites && attache && minecraft.level.getEntity(idPorteur) != null
                        && minecraft.level.getEntity(idReservoir) != null && depuis(6.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    passer(Phase.PRET);
                }
            }
            case PRET -> {
                if (depuis(5.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, CAP-102");
                    tournageOuvert = true;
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
        for (int x = -75; x <= 45; x++) {
            for (int z = -45; z <= 45; z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (((x + z) & 1) == 0 ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        // Le joueur se tient à l'écart, sous la trajectoire : la caméra est ailleurs, il ne gêne pas.
        minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0).teleportTo(level, -60.0, SOL, 20.0, 0f, 0f);
        decorPret = true;
    }

    private static void poserLesCorps(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            // Une definition qui attend encore sa compilation lève : on repasse à la frame suivante.
            AxionEntity p = AssembliesDeTest.poser(level, "axion:test/porteur_alimente_film", DEPART, IDENTITE);
            AxionEntity r = AssembliesDeTest.poser(level, "axion:test/reservoir_largable_film", DEPART.add(0.0, -SOUS_LE_PORTEUR, 0.0),
                    IDENTITE);
            idPorteur = p.getId();
            idReservoir = r.getId();
            porteur = p;
            reservoir = r;
            posesFaites = true;
        } catch (IllegalStateException pasEncore) {
            LOGGER.info("[film] definitions pas encore prêtes : {}", pasEncore.getMessage());
            demandes = false;
        }
    }

    private static void tourner(Minecraft minecraft) {
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), titre, valeurs, String.format(Locale.ROOT,
                    "%.1f s", (System.nanoTime() - tournage.debut()) / 1e9));
        }
        if (filmFini) {
            if (debutFin == 0) {
                debutFin = System.nanoTime();
            }
            if (System.nanoTime() - debutFin > 1_000_000_000L) {
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
            }
        }
    }

    /** {@return ce qui manque à ce que le film montre, {@code null} si tout y est} */
    private static String jugement() {
        StringBuilder faute = new StringBuilder(FAUTES);
        if (Double.isNaN(auLargage) || auLargage <= 0.0 || auLargage >= 60.0) {
            faute.append(String.format(Locale.ROOT, "le réservoir n'a pas versé avant le largage : %.3f unités sur 60 ; ", auLargage));
        }
        if (Double.isNaN(auSol)) {
            faute.append("le réservoir ne s'est pas posé ; ");
        } else if (Math.abs(auSol - auLargage) > 1e-6) {
            faute.append(String.format(Locale.ROOT, "le réservoir a perdu ou gagné du contenu en tombant : %.6f au largage, %.6f"
                    + " au sol ; ", auLargage, auSol));
        }
        if (!Double.isNaN(hauteurAuLargage) && hauteurAuLargage - hauteurMini < 20.0) {
            faute.append(String.format(Locale.ROOT, "le réservoir n'est tombé que de %.1f m ; ", hauteurAuLargage - hauteurMini));
        }
        if (deriveAvantLargage > 2.0) {
            faute.append(String.format(Locale.ROOT, "l'ensemble a dérivé de %.1f m en hauteur avant le largage ; ", deriveAvantLargage));
        }
        if (!Double.isNaN(porteurAuLargage) && !Double.isNaN(porteurALaFin) && porteurALaFin > porteurAuLargage) {
            faute.append("le porteur a continué à recevoir après le largage ; ");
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
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"au_largage\": %s,"
                + " \"au_sol\": %s, \"chute_m\": %s, \"derive_avant_largage_m\": %.3f, \"deplacement_x_apres_largage_m\": %s,"
                + " \"tick_au_sol\": %d}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", nombre(auLargage), nombre(auSol),
                nombre(hauteurAuLargage - hauteurMini), deriveAvantLargage, nombre(xFinal - xAuLargage), tickAuSol);
        try {
            Files.createDirectories(dossier(minecraft));
            Files.writeString(dossier(minecraft).resolve("termine.json"), bilan, StandardCharsets.UTF_8);
        } catch (IOException ecriture) {
            LOGGER.error("bilan non écrit", ecriture);
        }
        LOGGER.info("[film] bilan : {}", bilan.trim());
        minecraft.stop();
    }

    private static String nombre(double valeur) {
        return Double.isNaN(valeur) || Double.isInfinite(valeur) ? "null" : String.format(Locale.ROOT, "%.6f", valeur);
    }
}
