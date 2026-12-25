package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.assembly.Transform;
import dev.axion.forge.net.JoueurSimule;
import dev.axion.net.Fragments;
import dev.axion.net.InputMessage;
import dev.axion.net.LegsMessage;
import dev.axion.physics.LegReport;
import dev.axion.seat.VehicleInput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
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
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film de la fin du chantier des marcheurs (ADR-219) : le quadrupède d'exemple se tient, marche au pas, tourne et
 * trotte, puis le bipède d'exemple fait quelques mètres ; chacun gravit ensuite une pente de marches d'un demi-bloc, puis
 * se couche — jeté sur le flanc à un demi-bloc du sol — et se relève de lui-même. Un joueur simulé est assis sur chacun
 * et le conduit par le canal du réseau, comme un vrai client, et reste assis sur son siège quand le marcheur tombe ; la
 * caméra est basse, de côté, et deux plans fixes montrent de près des pieds posés sur un damier.
 *
 * <p>Le film se juge sur ce qui se passe au serveur — distance parcourue, chaque patte levée, hauteur du corps, cap tourné,
 * et le plus grand déplacement d'un pied entre sa pose et son lever. Il écrit {@code termine.json} et s'arrête. Inerte sans
 * {@code -Daxion.film=marcheurs} ; le lancement Gradle {@code runFilmMarcheurs} la pose. Rien ici ne part dans le mod
 * livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesMarcheurs {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "marcheurs".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-marcheurs";
    private static final String[] DEFINITIONS = {"axion:example/quadruped", "axion:example/biped"};
    private static final int[] PATTES = {4, 2};
    private static final int QUADRUPEDE = 0;
    private static final int BIPEDE = 1;
    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);
    /** Les départs : le bipède loin derrière, hors du chemin du quadrupède. */
    private static final Vec3[] DEPARTS = {new Vec3(0.5, SOL + 0.02, 0.5), new Vec3(0.5, SOL + 0.02, -14.5)};
    /**
     * Le pied des pentes : chacune monte de trois marches d'un demi-bloc, deux blocs de long chacune, vers +Z, puis un
     * plateau. Celle du quadrupède est à x = 20, celle du bipède à x = 28, hors du chemin des plans à plat (qui vont vers −x).
     */
    private static final Vec3 PIED_PENTE_QUADRUPEDE = new Vec3(20.5, SOL + 0.02, 6.0);
    private static final Vec3 PIED_PENTE_BIPEDE = new Vec3(28.5, SOL + 0.02, 6.0);
    /**
     * Le pied des marches seules (A335) : une seule dalle de quartz, d'un demi-bloc, que le marcheur franchit puis quitte
     * sur son plateau. Celle du quadrupède est à x = 36, celle du bipède à x = 44.
     */
    private static final Vec3 PIED_MARCHE_QUADRUPEDE = new Vec3(36.5, SOL + 0.02, 6.0);
    private static final Vec3 PIED_MARCHE_BIPEDE = new Vec3(44.5, SOL + 0.02, 6.0);
    private static final double PENTE_DEBUT_Z = 8.0;
    private static final int PENTE_MARCHES = 3;
    /** Un demi-tour autour de y : l'avant du modèle (-Z) regarde vers +Z. */
    private static final float[] VERS_Z = {0f, 1f, 0f, 0f};

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, ASSEOIR, PRET, TOURNAGE, FIN }

    /** Les plans : durée, marcheur filmé, accélérateur, direction. */
    private enum Etape {
        DEBOUT(2.5, QUADRUPEDE, 0f, 0f),
        PAS(4.5, QUADRUPEDE, 0.35f, 0f),
        PIEDS(4.5, QUADRUPEDE, 0.35f, 0f),
        VIRE(4.0, QUADRUPEDE, 0.35f, 1f),
        TROT(3.5, QUADRUPEDE, 1f, 0f),
        ARRET(1.5, QUADRUPEDE, 0f, 0f),
        BIPEDE_MARCHE(5.5, BIPEDE, 1f, 0f),
        BIPEDE_PIEDS(4.0, BIPEDE, 1f, 0f),
        PENTE(9.5, QUADRUPEDE, 0.35f, 0f),
        BIPEDE_PENTE(10.5, BIPEDE, 1f, 0f),
        UNE_MARCHE(8.0, QUADRUPEDE, 0.35f, 0f),
        BIPEDE_UNE_MARCHE(7.0, BIPEDE, 1f, 0f),
        COUCHE(8.0, QUADRUPEDE, 0f, 0f),
        BIPEDE_COUCHE(8.0, BIPEDE, 0f, 0f);

        final double duree;
        final int marcheur;
        final float gaz;
        final float direction;

        Etape(double duree, int marcheur, float gaz, float direction) {
            this.duree = duree;
            this.marcheur = marcheur;
            this.gaz = gaz;
            this.direction = direction;
        }

        /** Sur la pente ou une marche : la hauteur du corps monte, et ce n'est pas une faute. */
        boolean pente() {
            return this == PENTE || this == BIPEDE_PENTE || this == UNE_MARCHE || this == BIPEDE_UNE_MARCHE;
        }

        /** Une marche seule, que le marcheur franchit d'un pas. */
        boolean marche() {
            return this == UNE_MARCHE || this == BIPEDE_UNE_MARCHE;
        }

        /** Jeté sur le flanc : ni hauteur, ni pieds au sol à juger ; on juge qu'il s'est couché et qu'il s'est relevé. */
        boolean couche() {
            return this == COUCHE || this == BIPEDE_COUCHE;
        }

        /** Les plans où le marcheur marche sur le plat : ceux dont on juge la hauteur et le glissement des pieds. */
        boolean plat() {
            return !pente() && !couche();
        }
    }

    /** Ce que le serveur a mesuré d'un marcheur. */
    private static final class Releve {
        private final Vec3[] ancres;
        private final long[] poses;
        private String lieu = "aucun";
        private final int[] levers;
        private final boolean[] enAppui;
        private Vec3 derniere;
        private double parcouru;
        private double glissement;
        private double glissementPente;
        private double hauteurMin = Double.MAX_VALUE;
        private double hauteurMax = -Double.MAX_VALUE;
        private double montee;
        private double couchage;
        private double angleFin = Double.NaN;
        private volatile int appuis;
        private volatile double vitesse;
        private volatile Vec3 avant = new Vec3(0.0, 0.0, 1.0);

        private Releve(int pattes) {
            ancres = new Vec3[pattes];
            poses = new long[pattes];
            levers = new int[pattes];
            enAppui = new boolean[pattes];
        }
    }

    private static volatile Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean assis;
    private static volatile RuntimeException fauteServeur;
    private static final AxionEntity[] MARCHEURS = new AxionEntity[DEFINITIONS.length];
    private static final JoueurSimule[] CONDUCTEURS = new JoueurSimule[DEFINITIONS.length];
    private static final Releve[] RELEVES = {new Releve(PATTES[0]), new Releve(PATTES[1])};
    private static int sequence;

    private static volatile Etape etape = Etape.DEBOUT;
    private static double debutEtape;
    private static Tournage tournage;
    private static Entity camera;
    private static String cameraEgaree;
    /** Le repère d'un plan, pris à son entrée : le marcheur, son avant, et s'il est pris. */
    private static Vec3 repere;
    private static Vec3 cap;
    private static Vec3 capAvantVirage;
    private static double virage;
    private static boolean renverse;

    private FilmDesMarcheurs() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /**
     * @param event image du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de l'image
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerMarcheurs(TickEvent.RenderTickEvent event) {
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
    public static void veillerAuxMarcheurs(TickEvent.ClientTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
            minecraft.setScreen(null);
        }
        minecraft.getToasts().clear();
        minecraft.gui.setOverlayMessage(net.minecraft.network.chat.Component.empty(), false);
        if (minecraft.player != null && phase.ordinal() >= Phase.DECOR.ordinal()) {
            minecraft.player.getAbilities().flying = true;
        }
    }

    /**
     * Les conducteurs simulés vivent et conduisent, et les marcheurs se mesurent, à chaque tick du serveur, aucun sauté :
     * mesurés depuis les ticks du client, qui se groupent quand le rendu traîne, un lever et une pose pouvaient passer
     * entre deux mesures et se lire comme un glissement.
     *
     * @param event tick du serveur intégré
     */
    @SubscribeEvent
    public static void conduireLesMarcheurs(TickEvent.ServerTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || phase.ordinal() < Phase.ASSEOIR.ordinal()
                || phase == Phase.FIN) {
            return;
        }
        try {
            conduire();
        } catch (RuntimeException faute) {
            fauteServeur = faute;
        }
    }

    private static void conduire() {
        for (int rang = 0; rang < CONDUCTEURS.length; rang++) {
            JoueurSimule simule = CONDUCTEURS[rang];
            if (simule == null || !simule.connecte()) {
                continue;
            }
            simule.tick();
            int siege = MARCHEURS[rang].seatOf(simule.joueur());
            if (siege >= 0 && phase == Phase.TOURNAGE) {
                Etape ici = etape;
                boolean actif = ici.marcheur == rang;
                VehicleInput entree = new VehicleInput(actif ? ici.gaz : 0f, 0f, actif ? ici.direction : 0f, 0f, 0f,
                        (byte) 0, 0);
                sequence++;
                simule.envoyer(Fragments.split(
                        new InputMessage(sequence, MARCHEURS[rang].getId(), siege, entree).encode(), 0).get(0));
            }
            if (phase == Phase.TOURNAGE) {
                relever(MARCHEURS[rang], RELEVES[rang], rang);
            }
        }
    }

    private static void relever(AxionEntity marcheur, Releve releve, int rang) {
        Vec3 ici = marcheur.position();
        if (releve.derniere != null) {
            double pas = Math.hypot(ici.x - releve.derniere.x, ici.z - releve.derniere.z);
            if (pas > 1.0) {
                // Un marcheur ne fait pas un mètre en un tick : c'est une téléportation du film (pied de la pente, flanc).
                pas = 0.0;
            }
            releve.parcouru += pas;
            releve.vitesse = 0.8 * releve.vitesse + 0.2 * (pas * 20.0);
        }
        releve.derniere = ici;
        Quaternionf orientation = marcheur.orientation();
        if (etape.plat()) {
            releve.hauteurMin = Math.min(releve.hauteurMin, ici.y - SOL);
            releve.hauteurMax = Math.max(releve.hauteurMax, ici.y - SOL);
        } else if (etape.pente()) {
            releve.montee = Math.max(releve.montee, ici.y - SOL);
        } else {
            double angle = Math.acos(Math.max(-1.0, Math.min(1.0, new Vector3f(0f, 1f, 0f).rotate(orientation).y)));
            releve.couchage = Math.max(releve.couchage, angle);
            releve.angleFin = angle;
        }
        Vector3f nez = new Vector3f(0f, 0f, -1f).rotate(orientation);
        releve.avant = new Vec3(nez.x, 0.0, nez.z).normalize();
        int appuis = 0;
        for (LegsMessage.Leg patte : marcheur.legStates()) {
            int i = patte.index();
            int pose = LegReport.STANCE | LegReport.ON_GROUND;
            // Au repos le rapport porte un drapeau de plus : le pied posé se lit à ses deux drapeaux, pas à l'égalité.
            boolean appui = (patte.flags() & pose) == pose;
            if (etape.couche()) {
                appuis += appui ? 1 : 0;
                releve.enAppui[i] = false;
                continue;
            }
            if (appui) {
                appuis++;
                float[] points = patte.points();
                int dernier = points.length - 3;
                Vector3f p = new Vector3f(points[dernier], points[dernier + 1], points[dernier + 2]).rotate(orientation);
                Vec3 pied = ici.add(p.x, p.y, p.z);
                if (!releve.enAppui[i]) {
                    releve.ancres[i] = pied;
                    releve.poses[i] = marcheur.level().getGameTime();
                } else {
                    double glisse = Math.hypot(pied.x - releve.ancres[i].x, pied.z - releve.ancres[i].z);
                    if (etape.pente()) {
                        // Sur les marches, un pied posé ne se reporte plus sur la marche (A335, T-1130) : le plus grand
                        // déplacement d'un pied posé y est relevé à part, et jugé plus bas.
                        releve.glissementPente = Math.max(releve.glissementPente, glisse);
                    } else if (glisse > releve.glissement) {
                        releve.glissement = glisse;
                        releve.lieu = etape + ", patte " + i + ", " + (marcheur.level().getGameTime() - releve.poses[i])
                                + " ticks après sa pose";
                        if (glisse > 0.05) {
                            LOGGER.info("[film] glissement {} : {} m, {}, de {} à {}", DEFINITIONS[rang],
                                    String.format(Locale.ROOT, "%.3f", glisse), releve.lieu, releve.ancres[i], pied);
                        }
                    }
                }
            } else if (releve.enAppui[i]) {
                releve.levers[i]++;
            }
            releve.enAppui[i] = appui;
        }
        releve.appuis = appuis;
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
                    auServeur(minecraft, () -> poserLeDecor(minecraft.getSingleplayerServer()));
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
                auServeur(minecraft, () -> poser(minecraft.getSingleplayerServer()));
                if (MARCHEURS[QUADRUPEDE] != null && MARCHEURS[BIPEDE] != null && depuis(3.0)) {
                    auServeur(minecraft, () -> asseoir(minecraft.getSingleplayerServer()));
                    passer(Phase.ASSEOIR);
                }
            }
            case ASSEOIR -> {
                if (assis && depuis(8.0) && conducteursVus(minecraft)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    passer(Phase.PRET);
                }
            }
            case PRET -> {
                tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, marcheurs (ADR-219)");
                entrer(Etape.DEBOUT, 0.0);
                passer(Phase.TOURNAGE);
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    /** Un damier blanc et gris d'un bloc : un pied qui glisserait se verrait sur ses cases. */
    private static void poserLeDecor(MinecraftServer serveur) {
        ServerLevel level = serveur.overworld();
        level.setDayTime(6000);
        level.setWeatherParameters(20 * 60 * 20, 0, false, false);
        for (int x = -32; x <= 50; x++) {
            for (int z = -32; z <= 48; z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (Math.floorMod(x + z, 2) == 0 ? Blocks.WHITE_CONCRETE : Blocks.LIGHT_GRAY_CONCRETE)
                                .defaultBlockState());
            }
        }
        for (int centre : new int[] {20, 28}) {
            poserLaPente(level, centre);
        }
        for (int centre : new int[] {36, 44}) {
            poserLaMarche(level, centre);
        }
        // Le joueur local ne fait qu'observer : haut, à l'écart, invisible, assez près pour que tout reste simulé.
        ServerPlayer joueur = serveur.getPlayerList().getPlayers().get(0);
        joueur.setInvisible(true);
        joueur.teleportTo(level, 2.0, SOL + 16.0, 0.0, -90f, 30f);
        decorPret = true;
    }

    /**
     * Une pente de marches d'un demi-bloc en quartz, large de cinq blocs autour de {@code x} : une dalle de quartz (+0,5),
     * deux blocs plus loin un bloc (+1), puis un bloc et sa dalle (+1,5), et un plateau de dix blocs à cette hauteur.
     */
    private static void poserLaPente(ServerLevel level, int centre) {
        for (int x = centre - 2; x <= centre + 2; x++) {
            for (int z = (int) PENTE_DEBUT_Z; z < PENTE_DEBUT_Z + 2 * PENTE_MARCHES + 10; z++) {
                int demis = Math.min(PENTE_MARCHES, 1 + (z - (int) PENTE_DEBUT_Z) / 2);
                for (int couche = 0; couche < demis / 2; couche++) {
                    level.setBlockAndUpdate(new BlockPos(x, SOL + couche, z), Blocks.QUARTZ_BLOCK.defaultBlockState());
                }
                if (demis % 2 == 1) {
                    level.setBlockAndUpdate(new BlockPos(x, SOL + demis / 2, z), Blocks.QUARTZ_SLAB.defaultBlockState());
                }
            }
        }
    }

    /** Une marche seule : une dalle de quartz d'un demi-bloc, large de cinq blocs autour de {@code x}, puis son plateau. */
    private static void poserLaMarche(ServerLevel level, int centre) {
        for (int x = centre - 2; x <= centre + 2; x++) {
            for (int z = (int) PENTE_DEBUT_Z; z < PENTE_DEBUT_Z + 12; z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL, z), Blocks.QUARTZ_SLAB.defaultBlockState());
            }
        }
    }

    private static void poser(MinecraftServer serveur) {
        ServerLevel level = serveur.overworld();
        for (int rang = 0; rang < MARCHEURS.length; rang++) {
            if (MARCHEURS[rang] != null) {
                continue;
            }
            try {
                MARCHEURS[rang] = AssembliesDeTest.poser(level, DEFINITIONS[rang], DEPARTS[rang], VERS_Z);
            } catch (IllegalStateException pasEncore) {
                // La definition attend encore sa compilation : on repasse à l'image suivante.
                return;
            }
        }
    }

    private static void asseoir(MinecraftServer serveur) {
        if (assis) {
            return;
        }
        ServerLevel level = serveur.overworld();
        for (int rang = 0; rang < MARCHEURS.length; rang++) {
            if (!MARCHEURS[rang].seatingKnown()) {
                throw new IllegalStateException("les sièges de " + DEFINITIONS[rang] + " sont inconnus");
            }
            CONDUCTEURS[rang] = JoueurSimule.rejoindre(level, "marcheur" + rang,
                    DEPARTS[rang].add(2.0, 0.0, 0.0));
            if (!MARCHEURS[rang].reseat(CONDUCTEURS[rang].joueur(), "conducteur")) {
                throw new IllegalStateException("le conducteur ne s'assoit pas sur " + DEFINITIONS[rang]);
            }
        }
        assis = true;
    }

    private static boolean conducteursVus(Minecraft minecraft) {
        for (AxionEntity marcheur : MARCHEURS) {
            if (!(minecraft.level.getEntity(marcheur.getId()) instanceof AxionEntity vu) || vu.getPassengers().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static void entrer(Etape nouvelle, double secondes) {
        LOGGER.info("[film] {} à {} s", nouvelle, String.format(Locale.ROOT, "%.1f", secondes));
        if (etape == Etape.VIRE && nouvelle != Etape.VIRE && capAvantVirage != null) {
            Vec3 apres = RELEVES[QUADRUPEDE].avant;
            virage = Math.acos(Math.max(-1.0, Math.min(1.0, apres.dot(capAvantVirage))));
        }
        if (nouvelle == Etape.VIRE) {
            capAvantVirage = RELEVES[QUADRUPEDE].avant;
        }
        etape = nouvelle;
        debutEtape = secondes;
        repere = null;
        cap = null;
        renverse = false;
        if (nouvelle.pente()) {
            // Un plan qui commence au pied de la pente : le marcheur y est porté d'un coup, à l'arrêt, avant d'être mené.
            AxionEntity marcheur = MARCHEURS[nouvelle.marcheur];
            Vec3 pied = switch (nouvelle) {
                case PENTE -> PIED_PENTE_QUADRUPEDE;
                case UNE_MARCHE -> PIED_MARCHE_QUADRUPEDE;
                case BIPEDE_UNE_MARCHE -> PIED_MARCHE_BIPEDE;
                default -> PIED_PENTE_BIPEDE;
            };
            java.util.Arrays.fill(RELEVES[nouvelle.marcheur].enAppui, false);
            auServeur(Minecraft.getInstance(), () -> ForgeAxionApi.view(marcheur).teleport(
                    new Transform(pied, new Quaternionf(0f, 1f, 0f, 0f), new Vec3(1, 1, 1)), true));
        }
        if (nouvelle.couche()) {
            java.util.Arrays.fill(RELEVES[nouvelle.marcheur].enAppui, false);
            RELEVES[nouvelle.marcheur].angleFin = Double.NaN;
        }
    }

    /** Jette le marcheur sur le flanc, à un demi-bloc du sol : il tombe de lui-même, l'équilibre ne le rattrape plus. */
    private static void renverser(Minecraft minecraft) {
        renverse = true;
        AxionEntity marcheur = MARCHEURS[etape.marcheur];
        auServeur(minecraft, () -> {
            Quaternionf couche = new Quaternionf(marcheur.orientation()).rotateZ(1.2f);
            ForgeAxionApi.view(marcheur).teleport(
                    new Transform(marcheur.position().add(0.0, 0.5, 0.0), couche, new Vec3(1, 1, 1)), true);
        });
    }

    /** Pose la caméra du plan : suiveuse et basse, ou fixe au ras du sol devant le marcheur. */
    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null || camera == null) {
            return;
        }
        minecraft.options.hideGui = true;
        int rang = etape.marcheur;
        if (!(minecraft.level.getEntity(MARCHEURS[rang].getId()) instanceof AxionEntity marcheur)) {
            return;
        }
        AxionEntity.RenderPose dessinee = marcheur.renderPose(partiel);
        Vec3 ici = new Vec3(dessinee.x(), dessinee.y(), dessinee.z());
        if (repere == null) {
            Vector3f nez = new Vector3f(0f, 0f, -1f).rotate(dessinee.rotation());
            cap = new Vec3(nez.x, 0.0, nez.z).normalize();
            repere = ici;
        }
        // À gauche de l'image derrière le marcheur, à droite devant : il marche de gauche à droite.
        Vec3 cote = new Vec3(-cap.z, 0.0, cap.x);
        Vec3 oeil;
        Vec3 cible;
        switch (etape) {
            case DEBOUT -> {
                cible = repere.add(0.0, 0.6, 0.0);
                oeil = repere.add(cote.scale(2.2)).add(cap.scale(1.6)).add(0.0, 0.8, 0.0);
            }
            case PIEDS, BIPEDE_PIEDS -> {
                double devant = etape == Etape.PIEDS ? 2.0 : 1.6;
                Vec3 point = new Vec3(repere.x, SOL, repere.z).add(cap.scale(devant));
                cible = point.add(0.0, 0.4, 0.0);
                oeil = point.add(cote.scale(1.7)).add(0.0, 0.55, 0.0);
            }
            case VIRE -> {
                // Décalage fixe dans le monde : le virage se voit, le marcheur montre son flanc puis son avant.
                cible = ici.add(0.0, 0.55, 0.0);
                oeil = ici.add(cote.scale(3.0)).add(0.0, 1.3, 0.0);
            }
            case BIPEDE_MARCHE -> {
                cible = ici.add(0.0, 0.75, 0.0);
                oeil = ici.add(cote.scale(2.8)).add(cap.scale(0.6)).add(0.0, 0.75, 0.0);
            }
            default -> {
                cible = ici.add(0.0, 0.55, 0.0);
                oeil = ici.add(cote.scale(3.0)).add(0.0, 0.7, 0.0);
            }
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

    /** Dans un plan suiveur, à tout instant ; dans un plan fixe, au milieu, quand le marcheur passe devant. */
    private static void verifierLeCadre(Minecraft minecraft, double dansEtape) {
        boolean fixe = etape == Etape.PIEDS || etape == Etape.BIPEDE_PIEDS;
        if (cameraEgaree != null || dansEtape < 0.5 || fixe && Math.abs(dansEtape - etape.duree / 2) > 0.3) {
            return;
        }
        Entity sujet = minecraft.level.getEntity(MARCHEURS[etape.marcheur].getId());
        if (sujet == null) {
            return;
        }
        net.minecraft.client.Camera vue = minecraft.gameRenderer.getMainCamera();
        Vec3 vers = sujet.position().add(0.0, 0.4, 0.0).subtract(vue.getPosition()).normalize();
        double ecart = Math.toDegrees(Math.acos(Math.min(1.0, vers.dot(new Vec3(vue.getLookVector())))));
        if (ecart > 40.0) {
            cameraEgaree = String.format(Locale.ROOT, "%s : le sujet est à %.0f° de l'axe de la vue", etape, ecart);
        }
    }

    private static void tourner(Minecraft minecraft) {
        double secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double dansEtape = secondes - debutEtape;
        verifierLeCadre(minecraft, dansEtape);
        if (etape.couche() && !renverse && dansEtape > 1.0) {
            renverser(minecraft);
        }
        if (tournage.imageAttendue()) {
            Releve releve = RELEVES[etape.marcheur];
            String valeurs = String.format(Locale.ROOT, "%s   ·   %.1f m/s   ·   pieds au sol %d/%d",
                    DEFINITIONS[etape.marcheur], releve.vitesse, releve.appuis, PATTES[etape.marcheur]);
            tournage.capturer(minecraft.getMainRenderTarget(), legende(), valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        if (dansEtape >= etape.duree) {
            if (etape == Etape.BIPEDE_COUCHE) {
                terminer(minecraft, tournage.echec() != null ? tournage.echec() : jugement());
            } else {
                entrer(Etape.values()[etape.ordinal() + 1], secondes);
            }
        }
    }

    private static String legende() {
        return switch (etape) {
            case DEBOUT -> "Un quadrupède : des pattes déclarées dans sa definition, les pieds posés au sol";
            case PAS -> "Au pas : une patte en vol, trois en appui ; le genou plie vers l'arrière";
            case PIEDS -> "Caméra fixe : un pied posé reste sur sa case";
            case VIRE -> "Le conducteur tourne : les pas suivent le virage";
            case TROT -> "Plein gaz : il passe au trot, les diagonales ensemble";
            case ARRET -> "Sans commande, il s'arrête et se tient";
            case BIPEDE_MARCHE -> "Un bipède : le même moteur, son équilibre le tient debout";
            case BIPEDE_PIEDS -> "Caméra fixe : ses pieds, posés puis levés";
            case PENTE -> "Trois marches d'un demi-bloc : chaque pied cherche sa marche, le corps monte avec eux";
            case BIPEDE_PENTE -> "Le bipède gravit la même pente, son équilibre tenu à chaque pas";
            case UNE_MARCHE -> "Une marche d'un demi-bloc : le pied lève, la patte suit, aucun pied posé ne se reporte";
            case BIPEDE_UNE_MARCHE -> "Le bipède franchit la même marche, son passager assis";
            case COUCHE -> "Jeté sur le flanc, il ne se rattrape plus ; le passager reste sur son siège, puis il se relève";
            case BIPEDE_COUCHE -> "Le bipède de même : tombé, il attend une seconde immobile, puis se relève";
        };
    }

    private static String jugement() {
        StringBuilder faute = new StringBuilder();
        if (cameraEgaree != null) {
            faute.append(cameraEgaree).append(" ; ");
        }
        double[] distance = {10.0, 4.0};
        for (int rang = 0; rang < RELEVES.length; rang++) {
            Releve releve = RELEVES[rang];
            if (releve.parcouru < distance[rang]) {
                faute.append(String.format(Locale.ROOT, "%s n'a parcouru que %.2f m ; ", DEFINITIONS[rang],
                        releve.parcouru));
            }
            for (int patte = 0; patte < releve.levers.length; patte++) {
                if (releve.levers[patte] < 2) {
                    faute.append(DEFINITIONS[rang] + " : la patte " + patte + " s'est levée " + releve.levers[patte]
                            + " fois ; ");
                }
            }
            if (releve.hauteurMin < -0.25 || releve.hauteurMax > 0.25) {
                faute.append(String.format(Locale.ROOT, "%s : hauteur de %.2f à %.2f m ; ", DEFINITIONS[rang],
                        releve.hauteurMin, releve.hauteurMax));
            }
            if (releve.glissement > 0.1) {
                faute.append(String.format(Locale.ROOT, "%s : un pied posé a glissé de %.3f m ; ", DEFINITIONS[rang],
                        releve.glissement));
            }
            if (releve.glissementPente > 0.1) {
                faute.append(String.format(Locale.ROOT, "%s : un pied posé s'est reporté de %.3f m sur une marche ; ",
                        DEFINITIONS[rang], releve.glissementPente));
            }
        }
        for (int rang = 0; rang < RELEVES.length; rang++) {
            Releve releve = RELEVES[rang];
            if (releve.montee < 1.0) {
                faute.append(String.format(Locale.ROOT, "%s n'a gravi que %.2f m de pente ; ", DEFINITIONS[rang],
                        releve.montee));
            }
            if (releve.couchage < 0.9) {
                faute.append(String.format(Locale.ROOT, "%s ne s'est couché que de %.2f rad ; ", DEFINITIONS[rang],
                        releve.couchage));
            }
            if (!(releve.angleFin < 0.35)) {
                faute.append(String.format(Locale.ROOT, "%s ne s'est pas relevé : penché de %.2f rad à la fin ; ",
                        DEFINITIONS[rang], releve.angleFin));
            }
        }
        if (virage < 0.8) {
            faute.append(String.format(Locale.ROOT, "le virage n'a fait que %.2f rad ; ", virage));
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
        StringBuilder mesures = new StringBuilder();
        String[] noms = {"quadrupede", "bipede"};
        for (int rang = 0; rang < RELEVES.length; rang++) {
            Releve releve = RELEVES[rang];
            mesures.append(String.format(Locale.ROOT,
                    ", \"%s\": {\"parcouru_m\": %.2f, \"glissement_max_m\": %.3f, \"hauteur_min_m\": %.3f,"
                            + " \"hauteur_max_m\": %.3f, \"montee_m\": %.2f, \"glissement_pente_m\": %.3f, \"couchage_rad\": %.2f,"
                            + " \"angle_fin_rad\": %.2f, \"levers\": %s, \"glissement_lieu\": \"%s\"}",
                    noms[rang], releve.parcouru, releve.glissement, releve.hauteurMin, releve.hauteurMax, releve.montee,
                    releve.glissementPente, releve.couchage, releve.angleFin, java.util.Arrays.toString(releve.levers), releve.lieu));
        }
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s,"
                        + " \"virage_rad\": %.2f%s}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", virage, mesures);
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
