package dev.axion.forge;

import com.mojang.authlib.GameProfile;
import dev.axion.AxionMod;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film des corps commandés qui portent (ADR-216, précision du 2026-12-23) : {@code axion:example/loading_dock}, mené par les
 * boutons de son pupitre, avec le vrai joueur debout dessus. Cinq plans ({@link Tournage}) : la plateforme monte un joueur, un
 * cochon et une caisse ; le portillon s'ouvre et se ferme avec le joueur sur son marchepied ; la rampe s'incline puis se relève
 * sous le joueur et une caisse ; la plateforme vue par le joueur ; et une téléportation hors de la plateforme en marche, après
 * laquelle le joueur reste où on l'a envoyé.
 *
 * <p>Il juge ce qu'il montre : la place du joueur sur son corps, lue chez son client, ne dérive pas ; sa hauteur au serveur suit.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesPorteurs {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "porteurs".equals(System.getProperty("axion.film"));
    private static final String MONDE = "axion-film-porteurs";
    /** Un monde plat : le sol est à y = −60, le haut de ses blocs. */
    private static final int SOL = -60;
    private static final Vec3 QUAI = new Vec3(0.0, SOL, 0.0);
    private static final Vec3 AILLEURS = new Vec3(-4.0, SOL, -9.0);
    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};
    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);
    /** De combien la place du joueur sur son corps peut bouger, en blocs : il ne marche pas. */
    private static final double DERIVE_MAX = 0.1;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PRET, TOURNAGE, FIN }

    /** Un plan : ce que son titre dit, sa durée en ticks, où le joueur se tient, l'œil et ce qu'il vise. */
    private enum Plan {
        PLATEAU("La plateforme commandée monte un joueur, un cochon et une caisse", 240, new Vec3(-4.0, 0.25, 1.0),
                new Vec3(-9.5, 3.0, -7.0), new Vec3(-3.8, 2.0, 0.0)),
        PORTE("Le portillon s'ouvre, puis se ferme, le joueur sur son marchepied", 200, new Vec3(3.85, 0.35, 0.8),
                new Vec3(7.5, 3.2, 4.5), new Vec3(3.2, 1.0, -0.3)),
        RAMPE("La rampe s'incline, puis se relève, sous le joueur et une caisse", 200, new Vec3(0.5, 1.05, -3.2),
                new Vec3(5.5, 2.4, -6.5), new Vec3(0.0, 1.0, -2.8)),
        VUE("La plateforme, vue par le joueur qu'elle porte", 160, new Vec3(-4.0, 0.25, 0.0), null, null),
        TELEPORTE("Téléporté hors de la plateforme en marche, le joueur reste où on l'envoie", 130,
                new Vec3(-4.0, 0.25, 0.0), new Vec3(-11.0, 3.5, -10.5), new Vec3(-3.8, 1.5, -4.0));

        private final String titre;
        private final int ticks;
        private final Vec3 joueur;
        private final Vec3 oeil;
        private final Vec3 vise;

        Plan(String titre, int ticks, Vec3 joueur, Vec3 oeil, Vec3 vise) {
            this.titre = titre;
            this.ticks = ticks;
            this.joueur = joueur;
            this.oeil = oeil;
            this.vise = vise;
        }
    }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean demandes;
    private static volatile boolean posesFaites;
    private static volatile boolean tournageOuvert;
    private static volatile boolean filmFini;
    private static volatile RuntimeException fauteServeur;
    private static volatile int idQuai;
    private static volatile int idCaissePlateau;
    private static volatile int idCaisseRampe;
    private static volatile Plan plan = Plan.PLATEAU;
    private static volatile int local = -40;
    private static volatile String valeurs = "";
    private static Tournage tournage;
    private static Entity camera;
    private static long debutFin;
    private static ServerPlayer doigt;
    private static Pig cochon;

    /** Par plan : la première place du joueur sur son corps, chez son client, et sa plus grande dérive ensuite. */
    private static final double[][] PLACE = new double[Plan.values().length][];
    private static final double[] DERIVE = new double[Plan.values().length];
    private static final int[] TICKS_PORTES = new int[Plan.values().length];
    private static final double[] TRAJET = new double[Plan.values().length];
    private static volatile Vec3 depart = Vec3.ZERO;
    private static volatile double finTeleporte = Double.NaN;
    private static final StringBuilder FAUTES = new StringBuilder();
    private static final StringBuilder CSV = new StringBuilder("cote;plan;tick;x;y;z;porte;corps\n");

    private FilmDesPorteurs() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /** @param event frame du client ; après tous les autres, pour que la caméra se pose sur la pose dessinée de l'image */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLesPorteurs(TickEvent.RenderTickEvent event) {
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

    /** @param event tick du client : le joueur dit sa position même quand la caméra n'est pas lui, et sa place se mesure */
    @SubscribeEvent
    public static void mesurerLeJoueur(TickEvent.ClientTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
            minecraft.setScreen(null);
        }
        minecraft.getToasts().clear();
        LocalPlayer joueur = minecraft.player;
        if (joueur == null || phase != Phase.TOURNAGE || local < 0) {
            return;
        }
        if (minecraft.getCameraEntity() != joueur) {
            // Vanilla tait la position tant que la caméra est une autre entité : le client la dit.
            joueur.connection.send(new ServerboundMovePlayerPacket.PosRot(joueur.getX(), joueur.getY(), joueur.getZ(),
                    joueur.getYRot(), joueur.getXRot(), joueur.onGround()));
        }
        CarrySupports.Support support = CarrySupports.of(joueur);
        int rang = plan.ordinal();
        if (support != null && support.local() != null && support.assembly().getId() == idQuai) {
            double[] place = support.local();
            TICKS_PORTES[rang]++;
            if (PLACE[rang] == null && local > 15) {
                PLACE[rang] = place;
            } else if (PLACE[rang] != null) {
                double dx = place[0] - PLACE[rang][0];
                double dy = place[1] - PLACE[rang][1];
                double dz = place[2] - PLACE[rang][2];
                DERIVE[rang] = Math.max(DERIVE[rang], Math.sqrt(dx * dx + dy * dy + dz * dz));
            }
        }
        ligne('C', joueur, support);
    }

    private static void ligne(char cote, Entity entite, CarrySupports.Support support) {
        synchronized (CSV) {
            CSV.append(String.format(Locale.ROOT, "%c;%s;%d;%.4f;%.4f;%.4f;%s;%d%n", cote, plan, local, entite.getX(),
                    entite.getY(), entite.getZ(), support == null ? "non" : "oui", support == null ? -1 : support.body()));
        }
    }

    /** @param event tick du serveur : le scénario, les clics et les mesures */
    @SubscribeEvent
    public static void menerLesPorteurs(TickEvent.ServerTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || !tournageOuvert || filmFini) {
            return;
        }
        try {
            avancer(event.getServer());
        } catch (RuntimeException faute) {
            fauteServeur = faute;
        }
    }

    private static void avancer(MinecraftServer serveur) {
        ServerLevel level = serveur.overworld();
        if (!(level.getEntity(idQuai) instanceof AxionEntity quai)) {
            return;
        }
        ServerPlayer joueur = serveur.getPlayerList().getPlayers().get(0);
        int t = ++local;
        if (t < 0) {
            return;
        }
        if (t == 0) {
            entrer(level, joueur);
        }
        String avant = plan.name();
        switch (plan) {
            case PLATEAU -> auTick(quai, t, 30, -1.25, 130, -0.75);
            case PORTE -> auTick(quai, t, 30, 0.75, 110, 1.25);
            case RAMPE -> auTick(quai, t, 30, 0.25, 110, -0.25);
            case VUE -> auTick(quai, t, 30, -1.25, -1, 0.0);
            case TELEPORTE -> {
                // Elle redescend : le joueur part en plein mouvement.
                auTick(quai, t, 20, -0.75, -1, 0.0);
                if (t == 50) {
                    joueur.teleportTo(level, QUAI.x + AILLEURS.x, AILLEURS.y, QUAI.z + AILLEURS.z, 0f, 0f);
                }
            }
            default -> throw new IllegalStateException(avant);
        }
        CarrySupports.Support support = CarrySupports.of(joueur);
        ligne('S', joueur, support);
        TRAJET[plan.ordinal()] = Math.max(TRAJET[plan.ordinal()], joueur.position().distanceTo(depart));
        valeurs = String.format(Locale.ROOT, "plateforme %+.2f bloc   ·   rampe %+.2f rad   ·   portillon %+.2f rad   ·   joueur"
                + " (%+.2f ; %+.2f ; %+.2f)   ·   porté : %s", position(quai, "plateau"), position(quai, "rampe"),
                position(quai, "porte"), joueur.getX() - QUAI.x, joueur.getY() - QUAI.y, joueur.getZ() - QUAI.z,
                support != null && support.assembly() == quai ? "oui" : "non");
        if (t >= plan.ticks) {
            if (plan == Plan.TELEPORTE) {
                finTeleporte = Math.hypot(joueur.getX() - AILLEURS.x, joueur.getZ() - AILLEURS.z);
                filmFini = true;
            } else {
                plan = Plan.values()[plan.ordinal() + 1];
                local = -1;
            }
        }
    }

    private static double position(AxionEntity quai, String joint) {
        return dev.axion.api.AxionApi.get().assemblies().byEntity(quai).orElseThrow().joints().view(joint).orElseThrow()
                .position();
    }

    private static void auTick(AxionEntity quai, int t, int premier, double x1, int second, double x2) {
        if (t == premier) {
            cliquer(quai, x1);
        } else if (t == second) {
            cliquer(quai, x2);
        }
    }

    private static void cliquer(AxionEntity quai, double x) {
        doigt.moveTo(quai.getX() + x, quai.getY(), quai.getZ() + 3.75, 180.0f,
                (float) -Math.toDegrees(Math.atan2(0.82 - doigt.getEyeHeight(), 1.0)));
        doigt.setYHeadRot(180.0f);
        InteractionResult resultat = quai.interact(doigt, InteractionHand.MAIN_HAND);
        LOGGER.info("[film] clic en x = {} : {}", x, resultat);
        if (resultat != InteractionResult.CONSUME) {
            FAUTES.append("clic en x = ").append(x).append(" : ").append(resultat).append(" ; ");
        }
    }

    /** L'entrée d'un plan : le joueur à sa place ; le cochon n'est que du premier. */
    private static void entrer(ServerLevel level, ServerPlayer joueur) {
        LOGGER.info("[film] plan {}", plan);
        Vec3 place = QUAI.add(plan.joueur);
        // Au dernier plan, la plateforme est en haut depuis le plan d'avant, et le joueur y est déjà.
        if (plan != Plan.TELEPORTE) {
            joueur.setGameMode(GameType.SURVIVAL);
            // À la troisième personne, il regarde le quai : vers −z, la colonne passait entre la caméra et lui.
            float lacet = plan == Plan.PORTE ? 0f : plan == Plan.VUE ? -90f : 180f;
            joueur.teleportTo(level, place.x, place.y, place.z, lacet, 10f);
            joueur.setDeltaMovement(Vec3.ZERO);
        }
        depart = joueur.position();
        if (plan == Plan.PLATEAU) {
            cochon = EntityType.PIG.create(level);
            cochon.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.0);
            cochon.setSilent(true);
            cochon.setPersistenceRequired();
            level.addFreshEntity(cochon);
            cochon.moveTo(QUAI.x - 4.8, QUAI.y + 1.2, QUAI.z - 0.6, 180f, 0f);
            cochon.move(MoverType.SELF, new Vec3(0.0, -1.5, 0.0));
            cochon.setOldPosAndRot();
        } else if (cochon != null && plan == Plan.PORTE) {
            if (!cochon.isAlive() || cochon.getHealth() < cochon.getMaxHealth()) {
                FAUTES.append("le cochon a pris un dégât ; ");
            }
            cochon.discard();
            cochon = null;
        }
    }

    // ---- le client : les phases -------------------------------------------------------------------------------------

    private static void cadrer(Minecraft minecraft) {
        if (camera == null || minecraft.player == null) {
            return;
        }
        minecraft.options.hideGui = true;
        Plan courant = plan;
        if (courant.oeil == null) {
            if (minecraft.getCameraEntity() != minecraft.player) {
                minecraft.setCameraEntity(minecraft.player);
            }
            minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            return;
        }
        Vec3 oeil = QUAI.add(courant.oeil);
        Vec3 vise = QUAI.add(courant.vise).subtract(oeil);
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
                    auServeur(minecraft, () -> poserLeQuai(minecraft));
                }
                if (posesFaites && minecraft.level.getEntity(idQuai) != null
                        && minecraft.level.getEntity(idCaissePlateau) != null
                        && minecraft.level.getEntity(idCaisseRampe) != null && depuis(6.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    minecraft.setCameraEntity(camera);
                    passer(Phase.PRET);
                }
            }
            case PRET -> {
                if (depuis(8.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, ADR-216");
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
        MinecraftServer serveur = minecraft.getSingleplayerServer();
        ServerLevel level = serveur.overworld();
        level.setDayTime(6000);
        for (int x = -20; x <= 20; x++) {
            for (int z = -20; z <= 20; z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z),
                        (((x + z) & 1) == 0 ? Blocks.SMOOTH_STONE : Blocks.WHITE_CONCRETE).defaultBlockState());
            }
        }
        serveur.getPlayerList().getPlayers().get(0).teleportTo(level, 0.0, SOL, 8.0, 180f, 0f);
        doigt = FakePlayerFactory.get(level, new GameProfile(
                UUID.nameUUIDFromBytes("axion-film-porteurs:doigt".getBytes(StandardCharsets.UTF_8)), "doigt"));
        decorPret = true;
    }

    private static void poserLeQuai(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            // Une definition qui attend encore sa compilation lève : on repasse à la frame suivante.
            int quai = AssembliesDeTest.poser(level, "axion:example/loading_dock", QUAI, IDENTITE).getId();
            idCaissePlateau = AssembliesDeTest.poser(level, "axion:example/crate", QUAI.add(-3.2, 0.25, -0.6), IDENTITE).getId();
            idCaisseRampe = AssembliesDeTest.poser(level, "axion:example/crate", QUAI.add(-0.6, 1.05, -3.2), IDENTITE).getId();
            idQuai = quai;
            posesFaites = true;
        } catch (IllegalStateException pasEncore) {
            LOGGER.info("[film] definitions pas encore prêtes : {}", pasEncore.getMessage());
            demandes = false;
        }
    }

    private static void tourner(Minecraft minecraft) {
        if (tournage.imageAttendue()) {
            tournage.capturer(minecraft.getMainRenderTarget(), plan.titre, valeurs, String.format(Locale.ROOT,
                    "plan %d/%d   ·   %.1f s", plan.ordinal() + 1, Plan.values().length,
                    (System.nanoTime() - tournage.debut()) / 1e9));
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
        double[] trajets = {2.8, 1.6, 0.25, 2.8, 0.0};
        for (Plan p : Plan.values()) {
            int rang = p.ordinal();
            if (PLACE[rang] == null) {
                faute.append(p).append(" : le joueur n'est pas porté ; ");
            } else if (p != Plan.TELEPORTE && DERIVE[rang] > DERIVE_MAX) {
                faute.append(String.format(Locale.ROOT, "%s : le joueur a glissé de %.3f ; ", p, DERIVE[rang]));
            }
            if (TRAJET[rang] < trajets[rang]) {
                faute.append(String.format(Locale.ROOT, "%s : emporté de %.2f bloc ; ", p, TRAJET[rang]));
            }
        }
        if (Double.isNaN(finTeleporte) || finTeleporte > 0.5) {
            faute.append(String.format(Locale.ROOT, "téléporté, il finit à %.2f bloc d'où on l'a envoyé ; ", finTeleporte));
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
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"derive\": %s,"
                + " \"trajet\": %s, \"ticks_portes\": %s, \"fin_teleporte\": %s}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", java.util.Arrays.toString(DERIVE),
                java.util.Arrays.toString(TRAJET), java.util.Arrays.toString(TICKS_PORTES),
                Double.isNaN(finTeleporte) ? "null" : Double.toString(finTeleporte));
        try {
            Files.createDirectories(dossier(minecraft));
            Files.writeString(dossier(minecraft).resolve("termine.json"), bilan, StandardCharsets.UTF_8);
            synchronized (CSV) {
                Files.writeString(dossier(minecraft).resolve("joueur.csv"), CSV.toString(), StandardCharsets.UTF_8);
            }
        } catch (IOException ecriture) {
            LOGGER.error("bilan non écrit", ecriture);
        }
        LOGGER.info("[film] bilan : {}", bilan.trim());
        minecraft.stop();
    }
}
