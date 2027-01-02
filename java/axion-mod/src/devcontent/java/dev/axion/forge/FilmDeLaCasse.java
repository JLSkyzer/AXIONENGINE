package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.forge.client.ReleveCasse;
import dev.axion.forge.client.ReleveDeformation;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film des scènes de casse de M6 (vision V7 d'ADR-231) : un camion dans un arbre et dans une glissière, un char sur une
 * voiture, une pelleteuse et une presse, un avion qui accroche un arbre, une coque éraflée le long d'un quai, des épaves nées
 * cabossées, et un joueur qui marche sur la tôle enfoncée puis la retrouve après avoir rouvert le monde.
 *
 * <p>Le film se juge : chaque chose qui doit plier garde un creux que le rendu tient, le témoin intact n'a pas de champ, le GPU
 * lit ce que le miroir du CPU lit, l'avion touché dévie de l'avion témoin, le creux est le même après réouverture. Il écrit
 * {@code termine.json} avec la liste des fautes et s'arrête. Contenu de développement, inerte sans {@code -Daxion.film=casse} ;
 * le lancement Gradle {@code runFilmCasse} la pose. {@code -PfilmScene=<n>} ne tourne qu'une scène (la 7 rejoue la 2).
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLaCasse {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "casse".equals(System.getProperty("axion.film"));
    private static final int SEULE = Integer.parseInt(System.getProperty("axion.film.scene", "0"));
    private static final String MONDE = "axion-film-casse";

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;
    private static final double TICK_S = 0.05;
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(240);
    /** Un creux qui se voit sans le chercher, en mètres (14.14). */
    private static final double CREUX_VISIBLE = 0.03;
    /** Un écrasement, en mètres. */
    private static final double CREUX_ECRASE = 0.15;
    /** L'écart entre deux scènes, en blocs. */
    private static final int ZONE = 240;

    private static final float[] VERS_NEGATIF_Z = {0f, 0f, 0f, 1f};
    private static final float[] EN_TRAVERS = {0f, 0.70710677f, 0f, 0.70710677f};

    private enum Phase { TITRE, CREATION, MONDE, PREPARER, ATTENDRE, TOURNAGE, FERMER, ROUVRIR, FIN }

    /** La caméra d'un plan : l'œil et la cible, au temps {@code t} du plan. */
    @FunctionalInterface
    private interface Cadrage {
        Vec3[] a(double t, float partiel);
    }

    /** Ce que le serveur fait à chaque tick d'un plan. */
    @FunctionalInterface
    private interface Jeu {
        void tick(ServerLevel level, int tick);
    }

    /** Un plan : sa légende, sa durée, sa caméra, ce qui se passe au serveur, et le jugement à sa fin. */
    private record Plan(String legende, double duree, Cadrage cadrage, Jeu jeu, Runnable fin) {}

    /** Une assembly du film : où elle naît, et son entité. */
    private static final class Engin {
        final String definition;
        final Vec3 position;
        final float[] rotation;
        volatile AxionEntity serveur;
        volatile int id = -1;
        volatile UUID uuid;
        /** Figé dès sa naissance, jusqu'à ce que son plan le lâche : un avion ou une coque ne tombent pas avant le clap. */
        boolean attend;
        /** Le plus grand creux lu : un engin hors du champ de la caméra n'a pas d'état de rendu et se lit à zéro. */
        double creuxVu;

        Engin(String definition, Vec3 position, float[] rotation) {
            this.definition = definition;
            this.position = position;
            this.rotation = rotation;
        }
    }

    /** Une scène : son décor, ses engins, ses plans. */
    private static final class Scene {
        final int numero;
        final String titre;
        /** Où le joueur se tient, haut et invisible, pour charger et observer la zone. */
        final Vec3 observatoire;
        final List<Engin> engins = new ArrayList<>();
        final List<Plan> plans = new ArrayList<>();
        Runnable decor = () -> { };
        java.util.function.Supplier<String> valeurs = () -> "";

        Scene(int numero, String titre, Vec3 observatoire) {
            this.numero = numero;
            this.titre = titre;
            this.observatoire = observatoire;
        }

        Engin engin(String definition, Vec3 position, float[] rotation) {
            Engin engin = new Engin(definition, position, rotation);
            engins.add(engin);
            return engin;
        }

        void plan(String legende, double duree, Cadrage cadrage, Jeu jeu, Runnable fin) {
            plans.add(new Plan(legende, duree, cadrage, jeu, fin));
        }
    }

    private static final List<Scene> SCENES = new ArrayList<>();

    /** Le dossier et le préfixe des cinq fiches de la berline : celle du dépôt, ou une autre (-PfilmBerline). */
    private static final String BERLINE = System.getProperty("axion.film.berline", "axion:test/casse/");

    /** {@return la fiche de la berline dans ce rôle : {@code voiture}, {@code tendre}, {@code carcasse}, {@code epave_voiture} ou {@code ecrasee}} */
    private static String berline(String role) {
        return BERLINE + role;
    }
    private static final List<String> FAUTES = new ArrayList<>();

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile RuntimeException fauteServeur;
    private static volatile boolean decorPret;
    private static int scene;
    private static int plan;
    private static long debutPlan;
    private static int tickPasse = -1;
    private static Tournage tournage;
    private static Entity camera;
    private static double releveAvant;

    private FilmDeLaCasse() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /** @param event frame du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de cette image */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLaCasse(TickEvent.RenderTickEvent event) {
        if (!ACTIF) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.START) {
            if (phase == Phase.TOURNAGE || phase == Phase.ATTENDRE) {
                minecraft.mouseHandler.releaseMouse();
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
            terminer(minecraft, phase + " (scène " + (scene < SCENES.size() ? SCENES.get(scene).numero : 0) + ") : " + faute);
        } finally {
            dansUneEtape = false;
        }
    }

    /** @param event tick du client : le film ne se joue jamais en pause */
    @SubscribeEvent
    public static void veillerALaCasse(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.START && avance > 0f && Minecraft.getInstance().player != null) {
            Minecraft.getInstance().player.zza = avance;
        }
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
            minecraft.gui.setOverlayMessage(Component.empty(), false);
        }
    }

    private static void passer(Phase suivante) {
        LOGGER.info("[film] {} -> {}", phase, suivante);
        phase = suivante;
        debutPhase = System.nanoTime();
    }

    private static boolean depuis(double secondes) {
        if (System.nanoTime() - debutPhase > ATTENTE_MAX_NS) {
            throw new IllegalStateException("attente trop longue en phase " + phase);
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

    private static ServerLevel monde(Minecraft minecraft) {
        return minecraft.getSingleplayerServer().overworld();
    }

    private static ServerPlayer joueur(Minecraft minecraft) {
        return minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
    }

    private static boolean serveurPret(Minecraft minecraft) {
        return minecraft.level != null && minecraft.player != null && minecraft.getSingleplayerServer() != null
                && minecraft.getSingleplayerServer().isReady();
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
                if (serveurPret(minecraft) && depuis(3.0)) {
                    composer();
                    preparer(minecraft);
                }
            }
            case PREPARER -> {
                ReleveCasse.qualiteMaximale();
                tenirLObservateur(minecraft);
                if (decorPret && depuis(5.0)) {
                    passer(Phase.ATTENDRE);
                }
            }
            case ATTENDRE -> {
                tenirLObservateur(minecraft);
                Scene courante = SCENES.get(scene);
                auServeur(minecraft, () -> poserLesEngins(minecraft, courante));
                boolean vus = courante.engins.stream()
                        .allMatch(e -> e.id >= 0 && minecraft.level.getEntity(e.id) != null);
                if (vus && camera == null && depuis(3.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    plan = 0;
                    debutPlan = System.nanoTime();
                }
                if (camera != null && depuis(10.0)) {
                    if (tournage == null) {
                        tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, M6");
                    } else {
                        tournage.reprendreApresUnePause();
                    }
                    plan = 0;
                    debutPlan = System.nanoTime();
                    tickPasse = -1;
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FERMER -> {
                // La réouverture de la scène 7 : le serveur enregistre et s'arrête, puis on rouvre le même monde.
                if (depuis(1.0)) {
                    if (minecraft.level != null) {
                        camera = null;
                        minecraft.setCameraEntity(minecraft.player);
                        minecraft.level.disconnect();
                        minecraft.clearLevel(new GenericDirtMessageScreen(Component.literal("Fermeture")));
                    }
                    passer(Phase.ROUVRIR);
                }
            }
            case ROUVRIR -> {
                if (minecraft.getSingleplayerServer() == null && minecraft.level == null && depuis(3.0)) {
                    minecraft.createWorldOpenFlows().loadLevel(new TitleScreen(), MONDE);
                    debutPhase = System.nanoTime();
                    return;
                }
                if (serveurPret(minecraft) && depuis(5.0)) {
                    Engin epave = SCENES.get(scene).engins.get(0);
                    auServeur(minecraft, () -> retrouver(minecraft, epave));
                    if (epave.id >= 0 && minecraft.level.getEntity(epave.id) != null && depuis(12.0)) {
                        camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                        camera.setInvisible(true);
                        tournage.reprendreApresUnePause();
                        debutPlan = System.nanoTime();
                        tickPasse = -1;
                        passer(Phase.TOURNAGE);
                    }
                }
            }
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    private static void retrouver(Minecraft minecraft, Engin engin) {
        if (engin.id < 0 && monde(minecraft).getEntity(engin.uuid) instanceof AxionEntity retrouve) {
            engin.serveur = retrouve;
            engin.id = retrouve.getId();
        }
    }

    /** Le joueur haut au-dessus de la scène, invisible et en vol : il charge la zone et observe sans rien toucher. */
    private static void tenirLObservateur(Minecraft minecraft) {
        if (minecraft.player != null) {
            minecraft.player.getAbilities().flying = true;
        }
    }

    private static void preparer(Minecraft minecraft) {
        Scene courante = SCENES.get(scene);
        decorPret = false;
        if (camera != null) {
            camera = null;
            minecraft.setCameraEntity(minecraft.player);
        }
        courante.engins.stream().filter(e -> e.uuid != null).forEach(e -> e.id = -1);
        auServeur(minecraft, () -> {
            ServerPlayer observateur = joueur(minecraft);
            observateur.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, -1, 0, false, false));
            observateur.getAbilities().flying = true;
            observateur.onUpdateAbilities();
            Vec3 o = courante.observatoire;
            observateur.teleportTo(monde(minecraft), o.x, o.y, o.z, 0f, 45f);
        });
        // Le décor attend que les chunks de la zone soient là.
        auServeur(minecraft, () -> {
            monde(minecraft).setDayTime(4000);
            courante.decor.run();
            decorPret = true;
        });
        passer(Phase.PREPARER);
    }

    private static void poserLesEngins(Minecraft minecraft, Scene courante) {
        ServerLevel level = monde(minecraft);
        for (Engin engin : courante.engins) {
            if (engin.uuid != null) {
                // Déjà née : une zone quittée puis rechargée lui donne un autre rang d'entité.
                retrouver(Minecraft.getInstance(), engin);
            } else if (engin.id < 0) {
                try {
                    engin.serveur = AssembliesDeTest.poser(level, engin.definition, engin.position, engin.rotation);
                    if (engin.attend) {
                        engin.serveur.setFrozen(true);
                    }
                    engin.uuid = engin.serveur.getUUID();
                    engin.id = engin.serveur.getId();
                } catch (IllegalStateException pasEncore) {
                    // Sa definition attend encore sa compilation : on repasse à la frame suivante.
                    if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(90)) {
                        throw pasEncore;
                    }
                }
            }
        }
    }

    private static void tourner(Minecraft minecraft) {
        Scene courante = SCENES.get(scene);
        Plan actuel = courante.plans.get(plan);
        double t = (System.nanoTime() - debutPlan) / 1e9;
        int tick = (int) (t / TICK_S);
        if (tick != tickPasse && actuel.jeu() != null) {
            tickPasse = tick;
            auServeur(minecraft, () -> actuel.jeu().tick(monde(minecraft), tick));
        }
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(),
                    String.format(Locale.ROOT, "%d/7 · %s", courante.numero, actuel.legende()), courante.valeurs.get(),
                    String.format(Locale.ROOT, "%.1f s", tournage.images() / 60.0));
        }
        if (t < actuel.duree()) {
            return;
        }
        LOGGER.info("[film] scène {} plan {} fini", courante.numero, plan);
        if (actuel.fin() != null) {
            actuel.fin().run();
        }
        if (phase == Phase.FERMER) {
            plan++;
            return;
        }
        if (++plan < courante.plans.size()) {
            debutPlan = System.nanoTime();
            tickPasse = -1;
            return;
        }
        if (++scene < SCENES.size()) {
            preparer(minecraft);
            return;
        }
        terminer(minecraft, tournage.echec());
    }

    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null || camera == null || phase != Phase.TOURNAGE && phase != Phase.ATTENDRE) {
            return;
        }
        Scene courante = SCENES.get(scene);
        if (plan >= courante.plans.size()) {
            return;
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
        minecraft.options.hideGui = true;
        double t = phase == Phase.ATTENDRE ? 0.0 : (System.nanoTime() - debutPlan) / 1e9;
        Vec3[] vue = courante.plans.get(plan).cadrage().a(t, partiel);
        Vec3 oeil = vue[0];
        Vec3 vers = vue[1].subtract(oeil);
        double pieds = oeil.y - camera.getEyeHeight();
        float lacet = (float) Math.toDegrees(Math.atan2(-vers.x, vers.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z)));
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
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

    // -----------------------------------------------------------------------------------------------------------------
    // Les cadrages et les relevés
    // -----------------------------------------------------------------------------------------------------------------

    private static AxionEntity vue(Engin engin) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level.getEntity(engin.id) instanceof AxionEntity trouve) {
            return trouve;
        }
        throw new IllegalStateException(engin.definition + " a disparu du client");
    }

    /** {@return le point {@code local} du repère de l'engin, à la pose dessinée} */
    private static Vec3 point(Engin engin, float partiel, double x, double y, double z) {
        AxionEntity.RenderPose pose = vue(engin).renderPose(partiel);
        Vector3f p = pose.rotation().transform(new Vector3f((float) x, (float) y, (float) z));
        return new Vec3(pose.x() + p.x, pose.y() + p.y, pose.z() + p.z);
    }

    private static Cadrage fixe(Vec3 oeil, Vec3 cible) {
        return (t, partiel) -> new Vec3[] {oeil, cible};
    }

    /** Une caméra qui glisse d'un œil à l'autre pendant {@code duree}, en regardant la cible. */
    private static Cadrage glisse(Vec3 de, Vec3 a, Vec3 cible, double duree) {
        return (t, partiel) -> new Vec3[] {de.lerp(a, lisse(t / duree)), cible};
    }

    /** Une caméra qui tourne autour d'un centre, d'un angle à l'autre (0 regarde vers -Z). */
    private static Cadrage orbite(Vec3 centre, double rayon, double hauteur, double de, double a, double duree) {
        return (t, partiel) -> {
            double angle = de + (a - de) * lisse(t / duree);
            return new Vec3[] {centre.add(rayon * Math.sin(angle), hauteur, rayon * Math.cos(angle)), centre};
        };
    }

    private static double lisse(double t) {
        double borne = Math.max(0.0, Math.min(1.0, t));
        return borne * borne * (3 - 2 * borne);
    }

    private static String creuxDe(Engin engin) {
        engin.creuxVu = Math.max(engin.creuxVu, ReleveDeformation.creux(vue(engin)));
        return String.format(Locale.ROOT, "%.2f m", engin.creuxVu);
    }

    private static void faute(String texte) {
        LOGGER.error("[film] FAUTE : {}", texte);
        FAUTES.add(texte);
    }

    /** Ce qui devait plier : un champ au rendu, un creux d'au moins {@code seuil}, et le GPU qui lit la même chose. */
    private static double plie(Engin engin, double seuil, String quoi) {
        AxionEntity assembly = vue(engin);
        double creux = ReleveDeformation.creux(assembly);
        int[] regions = ReleveCasse.regionsTouchees(assembly, 0.01f);
        LOGGER.info("[film] {} : creux {} m, régions touchées {}/{}", quoi, creux, regions[0], regions[1]);
        ReleveDeformation.lire(List.of(assembly)).forEach(ligne -> LOGGER.info("[film] {}", ligne));
        if (creux < seuil) {
            faute(String.format(Locale.ROOT, "%s : creux de %.3f m, moins que %.2f m", quoi, creux, seuil));
        }
        String ecarts = ReleveDeformation.ecartsAuGpu(assembly);
        if (!ecarts.isEmpty()) {
            faute(quoi + " : le GPU lit autre chose, " + ecarts);
        }
        return creux;
    }

    private static void intact(Engin engin, String quoi) {
        AxionEntity assembly = vue(engin);
        double creux = ReleveDeformation.creux(assembly);
        LOGGER.info("[film] témoin {} : creux {} m, champ {}", quoi, creux, ReleveDeformation.tient(assembly));
        if (ReleveDeformation.tient(assembly) || creux > 0.0) {
            faute(String.format(Locale.ROOT, "%s, intact : champ au rendu, creux %.3f m", quoi, creux));
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Le décor
    // -----------------------------------------------------------------------------------------------------------------

    private static void paver(ServerLevel level, int x0, int x1, int z0, int z1, Block bloc, Block bande) {
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(z, 4) < 2 ? bloc : bande).defaultBlockState());
            }
        }
    }

    private static void boite(ServerLevel level, int x0, int x1, int y0, int y1, int z0, int z1, BlockState etat) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    level.setBlockAndUpdate(new BlockPos(x, y, z), etat);
                }
            }
        }
    }

    /** Un arbre : un tronc de chêne de {@code cote} blocs de côté, et sa couronne au-dessus de {@code couronne}. */
    private static void arbre(ServerLevel level, int x, int z, int cote, int hauteur, int couronne) {
        BlockState feuilles = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        double cx = x + cote / 2.0;
        double cz = z + cote / 2.0;
        for (int dx = -3; dx <= cote + 2; dx++) {
            for (int dz = -3; dz <= cote + 2; dz++) {
                for (int y = couronne; y <= hauteur + 1; y++) {
                    double r = Math.hypot(x + dx + 0.5 - cx, z + dz + 0.5 - cz);
                    double rayon = y >= hauteur ? 2.0 : 3.4 - 0.25 * Math.abs(y - (couronne + 1));
                    if (r <= rayon) {
                        level.setBlockAndUpdate(new BlockPos(x + dx, SOL + y, z + dz), feuilles);
                    }
                }
            }
        }
        boite(level, x, x + cote - 1, SOL, SOL + hauteur - 1, z, z + cote - 1,
                Blocks.OAK_LOG.defaultBlockState());
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Les scènes
    // -----------------------------------------------------------------------------------------------------------------

    private static void composer() {
        SCENES.clear();
        Scene chars = sceneChar();
        if (SEULE == 0 || SEULE == 1) {
            SCENES.add(sceneCamion());
        }
        if (SEULE == 0 || SEULE == 2) {
            SCENES.add(chars);
        }
        if (SEULE == 0 || SEULE == 3) {
            SCENES.add(scenePresse());
        }
        if (SEULE == 0 || SEULE == 4) {
            SCENES.add(sceneAvion());
        }
        if (SEULE == 0 || SEULE == 5) {
            SCENES.add(sceneCoque());
        }
        if (SEULE == 0 || SEULE == 6) {
            SCENES.add(sceneEpaves());
        }
        if (SEULE == 0 || SEULE == 7) {
            SCENES.add(sceneJoueur());
        }
    }

    // ----- 1 : le camion -----

    private static final double NEZ_CAMION = 3.85;
    private static final float VITESSE_CAMION = 16f;
    private static final double ELAN_S = 1.6;

    private static void lancer(Engin engin, double nez, double face, float vitesse) {
        if (engin.serveur.getZ() - nez - face > vitesse * TICK_S * 1.5) {
            engin.serveur.imposeVelocity(new float[] {0f, 0f, -vitesse}, new float[] {0f, 0f, 0f});
        }
    }

    private static void reculer(Engin engin, double limite, float vitesse) {
        engin.serveur.imposeVelocity(new float[] {0f, 0f, engin.serveur.getZ() < limite ? vitesse : 0f},
                new float[] {0f, 0f, 0f});
    }

    private static Scene sceneCamion() {
        Scene s = new Scene(1, "camion", new Vec3(10, SOL + 30, 14));
        // Le tronc occupe x ∈ [0 ; 1], z ∈ [-1 ; 0] ; la glissière est à 22 blocs sur le côté.
        Engin camion = s.engin("axion:test/casse/camion",
                new Vec3(1.55, SOL + 0.1, NEZ_CAMION + VITESSE_CAMION * ELAN_S), VERS_NEGATIF_Z);
        Engin glissiere = s.engin("axion:example/barrier", new Vec3(22.0, SOL, 0.0), VERS_NEGATIF_Z);
        Engin second = s.engin("axion:test/casse/camion",
                new Vec3(22.0, SOL + 0.1, 0.2 + NEZ_CAMION + 9.0 * ELAN_S), VERS_NEGATIF_Z);
        s.decor = () -> {
            ServerLevel level = monde(Minecraft.getInstance());
            paver(level, -12, 34, -10, 34, Blocks.SMOOTH_STONE, Blocks.LIGHT_GRAY_CONCRETE);
            arbre(level, 0, -1, 1, 11, 7);
        };
        s.valeurs = () -> "camion de 20 t   ·   creux tenu à l'écran : " + creuxDe(camion) + "   ·   second camion : "
                + creuxDe(second) + "   ·   glissière : " + creuxDe(glissiere);
        s.plan("Un camion de 20 t lancé à 58 km/h dans un arbre", 3.4,
                glisse(new Vec3(-11.0, SOL + 4.0, 13.0), new Vec3(-9.0, SOL + 3.0, 8.0), new Vec3(1.0, SOL + 2.0, 2.5), 3.4),
                (level, tick) -> {
                    glissiere.serveur.setFrozen(true);
                    if (tick * TICK_S < ELAN_S + 0.2) {
                        lancer(camion, NEZ_CAMION, 0.0, VITESSE_CAMION);
                    }
                }, null);
        s.plan("Il recule : la cabine reste enfoncée", 2.4,
                fixe(new Vec3(-5.5, SOL + 3.2, 0.5), new Vec3(1.2, SOL + 1.6, 2.0)),
                (level, tick) -> reculer(camion, NEZ_CAMION + 4.0, 2.5f), null);
        s.plan("La cabine de près", 4.0,
                (t, partiel) -> {
                    Vec3 nez = point(camion, partiel, -0.8, 1.6, -3.7);
                    double angle = -1.2 + 1.1 * lisse(t / 4.0);
                    Vec3 oeil = point(camion, partiel, -0.8 + 3.8 * Math.sin(angle), 3.4, -3.7 - 3.8 * Math.cos(angle));
                    return new Vec3[] {oeil, nez};
                }, (level, tick) -> camion.serveur.imposeVelocity(new float[] {0f, 0f, 0f}, new float[] {0f, 0f, 0f}),
                () -> {
                    plie(camion, CREUX_VISIBLE, "camion dans l'arbre");
                    intact(second, "second camion avant son choc");
                });
        s.plan("Le même genre de camion contre une glissière fixée au sol", 3.2,
                glisse(new Vec3(13.5, SOL + 3.2, 9.0), new Vec3(15.5, SOL + 2.4, 6.0), new Vec3(22.0, SOL + 0.8, 0.8), 3.2),
                (level, tick) -> {
                    if (tick * TICK_S < ELAN_S + 0.2) {
                        lancer(second, NEZ_CAMION, 0.25, 9f);
                    }
                }, null);
        s.plan("Le camion recule : la glissière s'est pliée elle aussi", 2.0,
                fixe(new Vec3(16.5, SOL + 3.0, 6.0), new Vec3(22.0, SOL + 0.6, 0.6)),
                (level, tick) -> reculer(second, NEZ_CAMION + 8.0, 4f),
                () -> plie(second, CREUX_VISIBLE, "second camion"));
        s.plan("La lisse, comparée à la droite de ses poteaux", 4.0,
                (t, partiel) -> {
                    double angle = -0.95 + 0.7 * lisse(t / 4.0);
                    Vec3 centre = new Vec3(22.0, SOL + 0.55, 0.1);
                    return new Vec3[] {centre.add(2.4 * Math.sin(angle), 1.0, 2.4 * Math.cos(angle)), centre};
                }, (level, tick) -> second.serveur.imposeVelocity(new float[] {0f, 0f, 0f}, new float[] {0f, 0f, 0f}),
                () -> plie(glissiere, CREUX_VISIBLE, "glissière"));
        return s;
    }

    // ----- 2 : le char -----

    /** L'allure du char devant la rampe, en m/s : il en saute, retombe sur le toit, et son élan l'emporte au-delà de la voiture. */
    private static final float ALLURE_DU_CHAR = 9f;

    private static Scene sceneChar() {
        int x = ZONE;
        Scene s = new Scene(2, "char", new Vec3(x, SOL + 30, 6));
        Engin voiture = s.engin(berline("tendre"), new Vec3(x + 0.5, SOL + 0.05, 0.0), EN_TRAVERS);
        Engin temoin = s.engin(berline("tendre"), new Vec3(x + 9.0, SOL + 0.05, 0.0), EN_TRAVERS);
        Engin tank = s.engin("axion:test/casse/char", new Vec3(x + 0.5, SOL + 0.05, 24.0), VERS_NEGATIF_Z);
        s.decor = () -> {
            ServerLevel level = monde(Minecraft.getInstance());
            paver(level, x - 14, x + 18, -34, 32, Blocks.STONE, Blocks.ANDESITE);
            // La rampe de neige tassée : des couches qui montent jusqu'à un demi-bloc avant la voiture.
            for (int dx = -2; dx <= 2; dx++) {
                for (int rang = 0; rang < 4; rang++) {
                    level.setBlockAndUpdate(new BlockPos(x + dx, SOL, 5 - rang), Blocks.SNOW.defaultBlockState()
                            .setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS, 2 + rang * 2));
                }
            }
        };
        s.valeurs = () -> "char de 36 t sur une berline   ·   creux : " + creuxDe(voiture) + "   ·   témoin : "
                + creuxDe(temoin);
        Vec3 centre = new Vec3(x + 0.5, SOL + 0.7, 0.0);
        // Lancé jusqu'au pied de la rampe ; ensuite, ses chenilles seules, puis les freins loin derrière la voiture.
        Jeu passage = (level, tick) -> {
            double z = tank.serveur.getZ();
            if (z > 9.0) {
                tank.serveur.imposeVelocity(new float[] {0f, 0f, -ALLURE_DU_CHAR}, new float[] {0f, 0f, 0f});
            }
            var commande = ForgeAxionApi.view(tank.serveur).vehicle().orElseThrow();
            double vitesse = commande.state().speed();
            // Arrêté, le frein à main seul : la pédale tenue engagerait la marche arrière (ADR-159 D6).
            commande.drive(z < -9.0 ? new DriverInput(0, vitesse > 0.5 ? 1 : 0, 0, 0, 1, 1)
                    : new DriverInput(1.0, 0, 0, 0, 0, 1));
        };
        s.plan("Un char de 36 t saute d'une rampe sur une voiture", 4.5,
                glisse(new Vec3(x - 9.0, SOL + 3.2, 9.0), new Vec3(x - 7.5, SOL + 2.2, -1.0), centre.add(0, 0.5, 1.0), 4.5),
                passage, null);
        s.plan("Son élan l'emporte au-delà", 3.0, fixe(new Vec3(x - 8.0, SOL + 3.0, -4.0), centre.add(0, 0.2, -1.5)),
                passage, () -> {
                    if (tank.serveur.getZ() > -4.5) {
                        faute(String.format(Locale.ROOT, "char : resté sur la voiture, à z = %.2f", tank.serveur.getZ()));
                    }
                });
        s.plan("La berline enfoncée, de près", 5.0,
                (t, partiel) -> {
                    Vec3 milieu = point(voiture, partiel, 0.0, 1.0, 0.0);
                    double angle = -0.9 + 1.8 * lisse(t / 5.0);
                    // Du côté opposé à la rampe, qui cacherait la voiture ; d'assez haut pour voir le toit, qui porte le creux.
                    return new Vec3[] {milieu.add(3.6 * Math.sin(angle), 2.9, -3.6 * Math.cos(angle)), milieu};
                }, passage, null);
        s.plan("À côté de la même, intacte", 3.5,
                (t, partiel) -> {
                    Vec3 milieu = point(voiture, partiel, 0.0, 0.7, 0.0).lerp(point(temoin, partiel, 0.0, 0.7, 0.0), 0.5);
                    return new Vec3[] {milieu.add(0.0, 4.6, -7.0), milieu};
                }, passage, () -> {
                    plie(voiture, CREUX_ECRASE, "berline sous le char");
                    intact(temoin, "berline témoin");
                });
        return s;
    }

    // ----- 3 : la pelleteuse et la presse -----

    private static void variable(Engin engin, String nom, double valeur) {
        ForgeAxionApi.view(engin.serveur).variables().set(nom, valeur);
    }

    private static Scene scenePresse() {
        int x = 2 * ZONE;
        Scene s = new Scene(3, "pelle et presse", new Vec3(x + 8, SOL + 30, 8));
        Engin pelle = s.engin("axion:test/casse/pelle", new Vec3(x + 0.5, SOL + 0.05, 0.5), VERS_NEGATIF_Z);
        Engin presse = s.engin("axion:test/casse/presse", new Vec3(x + 20.0, SOL, 0.0), VERS_NEGATIF_Z);
        Engin carcasse = s.engin(berline("carcasse"), new Vec3(x + 20.0, SOL + 0.05, 0.0), VERS_NEGATIF_Z);
        s.decor = () -> {
            ServerLevel level = monde(Minecraft.getInstance());
            paver(level, x - 10, x + 30, -12, 14, Blocks.GRAVEL, Blocks.COBBLESTONE);
        };
        s.valeurs = () -> "godet : " + creuxDe(pelle) + "   ·   voiture sous la presse : " + creuxDe(carcasse);
        Vec3 godet = new Vec3(x + 0.5, SOL + 1.0, -3.0);
        Cadrage devant = fixe(new Vec3(x - 6.0, SOL + 3.0, -2.0), new Vec3(x + 0.5, SOL + 1.6, -2.0));
        boolean[] juge = {false};
        s.plan("Une pelleteuse frappe un rocher avec son godet", 14.0,
                (t, partiel) -> {
                    if (!juge[0] && t > 1.0) {
                        juge[0] = true;
                        intact(pelle, "godet avant de frapper");
                    }
                    return devant.a(t, partiel);
                },
                (level, tick) -> {
                    // Le rocher n'arrive qu'une fois le bras levé : posé avant, l'engin naîtrait dedans.
                    if (tick == 25) {
                        level.setBlockAndUpdate(new BlockPos(x, SOL, -3), Blocks.STONE.defaultBlockState());
                        level.setBlockAndUpdate(new BlockPos(x - 1, SOL, -3), Blocks.COBBLESTONE.defaultBlockState());
                    }
                    boolean leve = tick < 30 || (tick - 30) % 50 >= 24;
                    variable(pelle, "fleche", leve ? 0.9 : -0.1);
                    variable(pelle, "balancier", leve ? 0.3 : -0.2);
                }, null);
        s.plan("Le godet, tordu", 5.0,
                (t, partiel) -> {
                    Vec3 bout = godet.add(0.0, 1.2, 0.0);
                    double angle = 2.3 + 1.6 * lisse(t / 5.0);
                    return new Vec3[] {bout.add(2.8 * Math.sin(angle), -0.7, 2.8 * Math.cos(angle)), bout};
                }, (level, tick) -> {
                    variable(pelle, "fleche", 0.55);
                    variable(pelle, "balancier", 0.0);
                    variable(pelle, "godet", 0.7);
                }, () -> plie(pelle, CREUX_VISIBLE, "godet sur le rocher"));
        Vec3 centre = new Vec3(x + 20.0, SOL + 1.0, 0.0);
        s.plan("Une presse appuie lentement sur une voiture : la tôle cède sous le plateau", 11.0,
                glisse(new Vec3(x + 14.0, SOL + 2.6, -6.0), new Vec3(x + 15.0, SOL + 1.7, -4.5), centre, 11.0),
                (level, tick) -> variable(presse, "vitesse", -0.4), null);
        s.plan("Le plateau remonte", 4.5,
                fixe(new Vec3(x + 14.0, SOL + 2.8, -6.0), centre),
                (level, tick) -> variable(presse, "vitesse", 1.0), null);
        s.plan("Le toit, enfoncé", 3.5,
                orbite(new Vec3(x + 20.0, SOL + 0.8, 0.0), 5.0, 1.8, -2.4, -1.4, 3.5),
                (level, tick) -> variable(presse, "vitesse", 1.0),
                () -> plie(carcasse, CREUX_ECRASE, "voiture sous la presse"));
        return s;
    }

    // ----- 4 : l'avion -----

    private static final float VITESSE_AVION = 28f;

    private static Scene sceneAvion() {
        int x = 3 * ZONE;
        Scene s = new Scene(4, "avion", new Vec3(x + 6, SOL + 40, 0));
        Engin avion = s.engin("axion:test/casse/avion", new Vec3(x + 1.05, SOL + 9.0, 45.0), VERS_NEGATIF_Z);
        Engin temoin = s.engin("axion:test/casse/avion", new Vec3(x + 14.5, SOL + 9.0, 45.0), VERS_NEGATIF_Z);
        s.decor = () -> {
            ServerLevel level = monde(Minecraft.getInstance());
            paver(level, x - 14, x + 26, -110, 60, Blocks.GRASS_BLOCK, Blocks.GRASS_BLOCK);
            // Le tronc prend le dernier mètre de l'aile gauche.
            arbre(level, x - 4, -6, 1, 15, 12);
        };
        s.valeurs = () -> {
            AxionEntity.RenderPose a = vue(avion).renderPose(1f);
            AxionEntity.RenderPose t = vue(temoin).renderPose(1f);
            double lateral = (a.x() - avion.position.x) - (t.x() - temoin.position.x);
            return String.format(Locale.ROOT, "aile gauche : %s   ·   écart au témoin : %.1f m, cap %.0f°, roulis %.0f°",
                    creuxDe(avion), lateral, cap(a) - cap(t), roulis(a) - roulis(t));
        };
        avion.attend = true;
        temoin.attend = true;
        Jeu vol = (level, tick) -> {
            for (Engin e : List.of(avion, temoin)) {
                if (tick == 0) {
                    e.serveur.setFrozen(false);
                }
                if (tick < 4) {
                    e.serveur.imposeVelocity(new float[] {0f, 0f, -VITESSE_AVION}, new float[] {0f, 0f, 0f});
                }
                ForgeAxionApi.view(e.serveur).vehicle().orElseThrow().drive(new DriverInput(1, 0, 0, 0, 0, 0));
            }
        };
        s.plan("Un avion accroche un arbre du bout de l'aile gauche (à gauche, le témoin)", 3.0,
                (t, partiel) -> new Vec3[] {new Vec3(x + 9.0, SOL + 13.0, -19.0),
                        point(avion, partiel, 0.0, 1.0, 0.0).lerp(new Vec3(x - 3.0, SOL + 10.0, -5.0), 0.5)}, vol, null);
        s.plan("Il part en vrille et retombe ; le témoin, intact, continue de voler", 3.0,
                (t, partiel) -> {
                    Vec3 a = point(avion, partiel, 0.0, 1.0, 0.0);
                    return new Vec3[] {a.add(3.0, 3.0, 11.0), a};
                },
                (level, tick) -> {
                    for (Engin e : List.of(avion, temoin)) {
                        ForgeAxionApi.view(e.serveur).vehicle().orElseThrow().drive(new DriverInput(1, 0, 0, 0, 0, 0));
                    }
                }, () -> {
                    AxionEntity.RenderPose a = vue(avion).renderPose(1f);
                    AxionEntity.RenderPose t = vue(temoin).renderPose(1f);
                    double lateral = (a.x() - avion.position.x) - (t.x() - temoin.position.x);
                    double cap = cap(a) - cap(t);
                    double roulis = roulis(a) - roulis(t);
                    LOGGER.info("[film] avion : écart latéral {} m, cap {}°, roulis {}°", lateral, cap, roulis);
                    LOGGER.info("[film] avion : hauteur au-dessus du sol {} m, témoin {} m", a.y() - SOL, t.y() - SOL);
                    if (Math.abs(lateral) < 2.0 && Math.abs(cap) < 8.0 && Math.abs(roulis) < 8.0) {
                        faute(String.format(Locale.ROOT, "l'avion touché ne dévie pas : %.1f m, cap %.1f°, roulis %.1f°",
                                lateral, cap, roulis));
                    }
                    avion.serveur.getServer().execute(() -> {
                        avion.serveur.setFrozen(true);
                        temoin.serveur.setFrozen(true);
                    });
                });
        s.plan("L'aile pliée, de près", 5.0,
                (t, partiel) -> {
                    Vec3 aile = point(avion, partiel, -3.2, 1.0, 0.0);
                    double angle = -0.8 + 1.6 * lisse(t / 5.0);
                    Vec3 oeil = point(avion, partiel, -3.2 + 3.6 * Math.sin(angle), 2.9, -3.6 * Math.cos(angle));
                    return new Vec3[] {oeil, aile};
                }, null, () -> {
                    plie(avion, CREUX_VISIBLE, "aile de l'avion");
                    intact(temoin, "avion témoin");
                });
        return s;
    }

    private static double cap(AxionEntity.RenderPose pose) {
        Vector3f nez = pose.rotation().transform(new Vector3f(0f, 0f, -1f));
        return Math.toDegrees(Math.atan2(nez.x, -nez.z));
    }

    private static double roulis(AxionEntity.RenderPose pose) {
        Vector3f droite = pose.rotation().transform(new Vector3f(1f, 0f, 0f));
        return Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, droite.y))));
    }

    // ----- 5 : la coque -----

    private static final double FLOTTAISON = SOL;

    /** La coque menée : sa vitesse le long du quai, et vers lui tant qu'elle n'a pas touché. */
    private static void naviguer(Engin coque, double x, double vx, double vz) {
        double remonte = (FLOTTAISON - coque.serveur.getY()) * 2.0;
        coque.serveur.imposeVelocity(new float[] {(float) vx, (float) remonte, (float) -vz}, new float[] {0f, 0f, 0f});
    }

    private static Scene sceneCoque() {
        int x = 4 * ZONE;
        Scene s = new Scene(5, "coque", new Vec3(x, SOL + 40, 0));
        Engin coque = s.engin("axion:test/casse/coque", new Vec3(x, FLOTTAISON, 14.0), VERS_NEGATIF_Z);
        s.decor = () -> {
            ServerLevel level = monde(Minecraft.getInstance());
            paver(level, x - 24, x + 18, -70, 90, Blocks.STONE, Blocks.STONE);
            // Le bassin : quatre blocs d'eau sous le niveau du sol.
            boite(level, x - 12, x + 7, SOL - 4, SOL - 1, -60, 80, Blocks.WATER.defaultBlockState());
            boite(level, x - 12, x + 7, SOL - 5, SOL - 5, -60, 80, Blocks.STONE.defaultBlockState());
            // Le quai de pierre à droite, et son redan : une pile qui avance de trois blocs dans le bassin.
            boite(level, x + 8, x + 16, SOL - 4, SOL + 1, -60, 80, Blocks.STONE_BRICKS.defaultBlockState());
            boite(level, x + 5, x + 7, SOL - 4, SOL + 1, -2, 0, Blocks.POLISHED_ANDESITE.defaultBlockState());
        };
        s.valeurs = () -> {
            int[] regions = ReleveCasse.regionsTouchees(vue(coque), 0.01f);
            return String.format(Locale.ROOT, "coque de 60 m, 400 t   ·   creux : %s   ·   régions de tôle touchées : %d sur %d",
                    creuxDe(coque), regions[0], regions[1]);
        };
        // La pile avance jusqu'à x + 5 ; le bordé est à 4 m du milieu au pont : à x + 1,6, il la touche de 40 cm environ.
        // La coque part déjà à sa hauteur : le choc tombe au milieu de la coque, pas à l'étrave.
        coque.attend = true;
        s.plan("Une coque de 60 m longe un quai et accroche une pile", 7.0,
                glisse(new Vec3(x - 24.0, SOL + 17.0, 22.0), new Vec3(x - 12.0, SOL + 10.0, 14.0), new Vec3(x + 3.0, SOL, -2.0), 7.0),
                (level, tick) -> {
                    if (tick == 0) {
                        coque.serveur.setFrozen(false);
                    }
                    double vers = x + 1.6 - coque.serveur.getX();
                    boolean eloigne = tick * TICK_S > 4.5;
                    naviguer(coque, x, eloigne ? -1.2 : Math.max(-0.9, Math.min(0.9, vers * 2.0)), 4.0);
                }, null);
        s.plan("Elle s'écarte du quai", 4.0,
                fixe(new Vec3(x - 14.0, SOL + 11.0, 18.0), new Vec3(x + 1.0, SOL, -4.0)),
                (level, tick) -> naviguer(coque, x, coque.serveur.getX() > x - 6.0 ? -2.0 : 0.0, 0.0), null);
        s.plan("Le creux, à la taille du choc", 6.0,
                (t, partiel) -> {
                    Vec3 flanc = point(coque, partiel, 3.8, 1.2, -10.0 + 16.0 * lisse(t / 6.0));
                    return new Vec3[] {new Vec3(flanc.x + 4.5, SOL + 4.5, flanc.z + 7.0), flanc};
                }, (level, tick) -> naviguer(coque, x, 0.0, 0.0),
                () -> {
                    plie(coque, CREUX_VISIBLE, "coque le long du quai");
                    int[] regions = ReleveCasse.regionsTouchees(vue(coque), 0.01f);
                    if (regions[0] * 2 > regions[1]) {
                        faute("coque : " + regions[0] + " régions touchées sur " + regions[1] + ", pas un creux local");
                    }
                });
        return s;
    }

    // ----- 6 : les épaves -----

    private static Scene sceneEpaves() {
        int x = 5 * ZONE;
        Scene s = new Scene(6, "épaves", new Vec3(x, SOL + 30, 10));
        Engin voiture = s.engin(berline("epave_voiture"), new Vec3(x - 7.0, SOL + 0.1, 0.0),
                new float[] {0f, 0.3826834f, 0f, 0.9238795f});
        Engin camion = s.engin("axion:test/casse/epave_camion", new Vec3(x + 0.5, SOL + 0.1, -2.0),
                new float[] {0f, -0.1736482f, 0f, 0.9848078f});
        Engin avion = s.engin("axion:test/casse/epave_avion", new Vec3(x + 9.0, SOL + 0.1, 0.0),
                new float[] {0f, -0.5f, 0f, 0.8660254f});
        Engin neuve = s.engin(berline("voiture"), new Vec3(x - 7.0, SOL + 0.1, 8.0),
                new float[] {0f, 0.3826834f, 0f, 0.9238795f});
        s.decor = () -> {
            ServerLevel level = monde(Minecraft.getInstance());
            paver(level, x - 18, x + 20, -14, 20, Blocks.COARSE_DIRT, Blocks.DIRT);
            for (int dx = -14; dx <= 16; dx++) {
                level.setBlockAndUpdate(new BlockPos(x + dx, SOL, -9), Blocks.OAK_FENCE.defaultBlockState());
            }
        };
        s.valeurs = () -> "berline : " + creuxDe(voiture) + "   ·   camion : " + creuxDe(camion) + "   ·   avion : "
                + creuxDe(avion) + "   ·   berline neuve : " + creuxDe(neuve);
        s.plan("Un parc d'épaves, posées déjà cabossées", 5.0,
                glisse(new Vec3(x - 16.0, SOL + 7.0, 15.0), new Vec3(x + 10.0, SOL + 5.0, 14.0), new Vec3(x, SOL + 1.0, 0.0), 5.0),
                null, null);
        s.plan("La berline épave de près : toit, flanc et capot cabossés", 3.0,
                orbite(new Vec3(x - 7.0, SOL + 0.9, 0.0), 4.6, 2.3, -1.4, -0.2, 3.0), null, null);
        s.plan("La berline épave, et la même sortie neuve", 3.0,
                fixe(new Vec3(x - 14.0, SOL + 3.6, 6.0), new Vec3(x - 7.0, SOL + 0.8, 3.0)), null, null);
        s.plan("Le camion", 3.0,
                orbite(new Vec3(x + 0.5, SOL + 1.8, -2.0), 7.5, 2.2, -0.9, 0.3, 3.0), null, null);
        s.plan("L'avion aux ailes bosselées", 3.0,
                orbite(new Vec3(x + 9.0, SOL + 1.0, 0.0), 6.0, 3.2, -0.2, 0.9, 3.0), null, () -> {
                    plie(voiture, CREUX_VISIBLE, "épave de berline");
                    plie(camion, CREUX_VISIBLE, "épave de camion");
                    plie(avion, CREUX_VISIBLE, "épave d'avion");
                    intact(neuve, "berline neuve");
                });
        return s;
    }

    // ----- 7 : le joueur et la réouverture -----

    /** Le dessus du toit d'une berline intacte, dans son repère (-PfilmBerlineToit). */
    private static final double TOIT = Double.parseDouble(System.getProperty("axion.film.berline.toit", "1.5"));

    /** L'avance demandée au joueur : la caméra n'est pas lui, ses touches ne le mèneraient pas. */
    private static float avance;

    /** {@return la position des pieds du joueur dans le repère de l'engin} */
    private static Vector3f piedsDans(Engin engin) {
        Minecraft minecraft = Minecraft.getInstance();
        AxionEntity.RenderPose pose = vue(engin).renderPose(1f);
        Vector3f ecart = new Vector3f((float) (minecraft.player.getX() - pose.x()),
                (float) (minecraft.player.getY() - pose.y()), (float) (minecraft.player.getZ() - pose.z()));
        return pose.rotation().conjugate(new org.joml.Quaternionf()).transform(ecart);
    }

    /** Une caméra qui tourne autour d'un engin, là où il est. */
    private static Cadrage autour(Engin engin, double de, double a, double duree) {
        return (t, partiel) -> orbite(point(engin, partiel, 0.0, 0.9, 0.0), 4.5, 1.8, de, a, duree).a(t, partiel);
    }

    private static Scene sceneJoueur() {
        int x = 6 * ZONE;
        Scene s = new Scene(7, "joueur", new Vec3(x + 0.5, SOL + 30, 6));
        Engin epave = s.engin(berline("ecrasee"), new Vec3(x, SOL + 0.05, 0.0), VERS_NEGATIF_Z);
        Engin temoin = s.engin(berline("voiture"), new Vec3(x - 5.0, SOL + 0.05, 0.0), VERS_NEGATIF_Z);
        s.decor = () -> paver(monde(Minecraft.getInstance()), x - 14, x + 14, -14, 14, Blocks.STONE, Blocks.ANDESITE);
        double[] surLeToit = {Double.MAX_VALUE};
        // Hors du premier plan, le joueur observe d'en haut, invisible : la hauteur de ses pieds ne dit plus rien.
        s.valeurs = () -> {
            String tole = String.format(Locale.ROOT, "creux : %s   ·   toit d'origine : %.2f m", creuxDe(epave), TOIT);
            double pieds = piedsDans(epave).y;
            return pieds > 4.0 ? tole
                    : tole + String.format(Locale.ROOT, "   ·   pieds du joueur, depuis le bas de la voiture : %.2f m", pieds);
        };
        Vec3[] depart = {null};
        float[] cap = {0f};
        Cadrage cote = (t, partiel) -> new Vec3[] {point(epave, partiel, 4.6, 2.5, -2.2), point(epave, partiel, 0.0, 1.2, -0.2)};
        s.plan("Un joueur marche sur une berline au toit écrasé : la collision suit la tôle", 8.0, (t, partiel) -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (depart[0] == null) {
                depart[0] = point(epave, 1f, 0.0, 2.2, 0.3);
                Vec3 nez = point(epave, 1f, 0.0, 2.2, -1.7).subtract(depart[0]);
                cap[0] = (float) Math.toDegrees(Math.atan2(-nez.x, nez.z));
            }
            minecraft.player.setYRot(cap[0]);
            minecraft.player.yBodyRot = cap[0];
            minecraft.player.yHeadRot = cap[0];
            Vector3f pieds = piedsDans(epave);
            avance = t > 3.0 && pieds.z > -1.6 ? 0.25f : 0f;
            if (t > 1.5 && t < 3.0 && minecraft.player.onGround()) {
                surLeToit[0] = pieds.y;
            }
            return cote.a(t, partiel);
        }, (level, tick) -> {
            ServerPlayer p = joueur(Minecraft.getInstance());
            if (tick == 2) {
                p.removeEffect(MobEffects.INVISIBILITY);
                p.getAbilities().flying = false;
                p.onUpdateAbilities();
                p.teleportTo(level, depart[0].x, depart[0].y, depart[0].z, cap[0], 20f);
            }
        }, () -> {
            avance = 0f;
            Vector3f pieds = piedsDans(epave);
            LOGGER.info("[film] joueur : sur le toit à {} m (intact {}), à la fin en {} {} {}", surLeToit[0], TOIT,
                    pieds.x, pieds.y, pieds.z);
            if (surLeToit[0] > TOIT - CREUX_VISIBLE || surLeToit[0] < 0.5) {
                faute(String.format(Locale.ROOT, "joueur : appui sur le toit à %.2f m, pas sur la tôle enfoncée",
                        surLeToit[0]));
            }
        });
        Vec3[] garees = {Vec3.ZERO, Vec3.ZERO};
        s.plan("On enregistre et on quitte le monde…", 2.5,
                autour(epave, 0.4, -0.4, 2.5),
                (level, tick) -> {
                    if (tick == 0) {
                        ServerPlayer p = joueur(Minecraft.getInstance());
                        p.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, -1, 0, false, false));
                        p.getAbilities().flying = true;
                        p.onUpdateAbilities();
                        p.teleportTo(level, x + 0.5, SOL + 30, 6.0, 0f, 45f);
                    }
                }, () -> {
                    releveAvant = plie(epave, CREUX_ECRASE, "berline avant réouverture");
                    garees[0] = vue(epave).position();
                    garees[1] = vue(temoin).position();
                    epave.id = -1;
                    temoin.id = -1;
                    passer(Phase.FERMER);
                });
        s.plan("…on le rouvre : la voiture est cabossée pareil", 5.0, autour(epave, -0.4, 0.9, 5.0),
                (level, tick) -> {
                    retrouver(Minecraft.getInstance(), temoin);
                }, () -> {
                    double apres = plie(epave, CREUX_ECRASE, "berline après réouverture");
                    double ecart = Math.max(vue(epave).position().distanceTo(garees[0]),
                            vue(temoin).position().distanceTo(garees[1]));
                    LOGGER.info("[film] creux avant {} m, après {} m ; déplacées de {} m au plus", releveAvant, apres, ecart);
                    intact(temoin, "berline garée à côté");
                    if (ecart > 0.05) {
                        faute(String.format(Locale.ROOT, "réouverture : une berline garée revient à %.2f m de sa place", ecart));
                    }
                    if (Math.abs(apres - releveAvant) > 1e-6) {
                        faute(String.format(Locale.ROOT, "creux changé à la réouverture : %.4f m puis %.4f m",
                                releveAvant, apres));
                    }
                });
        return s;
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
        if (faute != null) {
            FAUTES.add(faute);
        }
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                FAUTES.isEmpty() ? "null" : "\"" + String.join(" ; ", FAUTES).replace('\\', '/').replace('"', '\'') + "\"");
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
