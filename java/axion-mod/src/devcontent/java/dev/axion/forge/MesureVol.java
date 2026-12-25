package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.forge.net.JoueurSimule;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ADR-212, tranche 4 : la vitesse de vol que le chargement du terrain suit, mesurée en jeu. Un serveur dédié sur un
 * monde neuf fait voler le véhicule d'essai, simulé par la physique, à vitesse tenue, un joueur simulé au volant : un
 * vrai {@code ServerPlayer} que Minecraft suit, et autour duquel il charge et génère sa distance d'affichage. Chaque vol
 * part sur une bande de terrain jamais générée, à 300 blocs, au-dessus de tout relief de l'Overworld.
 *
 * <p>Le joueur simulé n'a pas de client : la mesure fait à chaque tick ce que le serveur fait du paquet de regard d'un client
 * passager, relire la place du joueur pour ses chunks. Elle ne le replace pas : c'est au véhicule de l'emmener (R-649).
 *
 * <p>Deux cas : « bas », l'estimation du sol coupée, où tout le couloir se charge comme pour un vol au ras du relief ; et
 * « haut », l'estimation rétablie, où le couloir est au-dessus du sol estimé et rien ne se charge (ADR-212 D6). Un tick
 * où la garde de R-648 a arrêté le véhicule devant une section non prête est un tick « arrêté » : la mesure ne lui
 * impose pas sa vitesse ce tick-là. Inerte sans {@code AXION_MESURE_VOL} ; contenu de développement. Les chiffres ne
 * valent que pour la machine, la date et ce qui tournait à côté.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MesureVol {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION mesure vol");

    private static final boolean ACTIVE = System.getenv("AXION_MESURE_VOL") != null;

    private static final String VEHICULE = "axion:test/vehicule";
    /** Les vitesses des vols, en m/s ; {@code AXION_MESURE_VOL_VITESSES=80,100} n'en joue que certaines. */
    private static final double[] VITESSES = System.getenv("AXION_MESURE_VOL_VITESSES") == null
            ? new double[] {20, 40, 60, 80, 100, 120, 160}
            : java.util.Arrays.stream(System.getenv("AXION_MESURE_VOL_VITESSES").split(","))
                    .mapToDouble(Double::parseDouble).toArray();
    /** Les cas joués ; {@code AXION_MESURE_VOL_CAS=haut} n'en joue qu'un. */
    private static final String[] CAS = System.getenv("AXION_MESURE_VOL_CAS") == null
            ? new String[] {"bas", "haut"} : System.getenv("AXION_MESURE_VOL_CAS").split(",");
    private static final double HAUTEUR = 300.0;
    private static final double CROISIERE_S = 30.0;
    private static final double DEPART_X = 100_008.0;

    private static int tick = -1;
    private static long debutTickNanos;
    private static int essai;
    private static Etape etape = Etape.ATTENTE;
    private static int debutEtape;
    private static JoueurSimule pilote;
    private static AxionEntity vehicule;
    private static long arretsAvant;
    private static int ticksArretes;
    /** Les ticks où Minecraft ne ferait pas le tick du véhicule : son chunk est complet, ses voisins non (R-649). */
    private static int ticksSansTour;
    private static double ecartMax;
    /** Les ticks où le monde ne suit plus l'engin (chunk pas complet) : il n'a plus de corps et son client le perd. */
    private static int ticksSansSuivi;
    /** Vrai si la garde a arrêté ou tenu le véhicule au tick qui s'achève : sa vitesse ne lui est pas imposée au suivant. */
    private static boolean arreteAuDernierTick;
    private static double premierArret = -1;
    private static int tenuesMax;
    private static long demandees;
    private static final List<Double> DUREES_TICK = new ArrayList<>();
    private static boolean estimationAvant = true;

    private enum Etape { ATTENTE, POSE, ASSIS, VOL, FIN }

    private MesureVol() {}

    /** @param event un tick du serveur */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void imposer(TickEvent.ServerTickEvent event) {
        if (!ACTIVE || event.phase != TickEvent.Phase.START) {
            return;
        }
        debutTickNanos = System.nanoTime();
        // La vitesse s'impose avant le pas ; pas le tick qui suit un arrêt de la garde (R-648).
        if (etape == Etape.VOL && vehicule != null && !arreteAuDernierTick) {
            ForgeAxionApi.view(vehicule).setLinearVelocity(new Vec3(VITESSES[essai % VITESSES.length], 0, 0));
        }
    }

    /** @param event un tick du serveur */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void mesurer(TickEvent.ServerTickEvent event) {
        if (!ACTIVE || event.phase != TickEvent.Phase.END) {
            return;
        }
        tick++;
        MinecraftServer server = event.getServer();
        ServerLevel level = server.overworld();
        if (pilote != null) {
            pilote.tick();
            pilote.drainRecus();
            pilote.drainCorrections();
            pilote.drainJournal();
        }
        switch (etape) {
            case ATTENTE -> {
                if (tick >= 200 && TrajectoryRuntime.current() != null) {
                    estimationAvant = TrajectoryRuntime.current().unloaded().estimateGround(true);
                    commencer(Etape.POSE);
                }
            }
            case POSE -> poser(level);
            case ASSIS -> {
                if (vehicule.hasPhysicalBounds() && tick - debutEtape > 20) {
                    vehicule.sit(pilote.joueur(), 0);
                    arretsAvant = arrets();
                    ticksArretes = 0;
                    ticksSansTour = 0;
                    ecartMax = 0;
                    ticksSansSuivi = 0;
                    premierArret = -1;
                    tenuesMax = 0;
                    demandees = compteur("chunks_requested");
                    DUREES_TICK.clear();
                    commencer(Etape.VOL);
                }
            }
            case VOL -> voler();
            case FIN -> {
                if (tick - debutEtape == 1) {
                    TrajectoryRuntime.current().unloaded().estimateGround(estimationAvant);
                    LOGGER.info("[mesure vol] terminee");
                    server.halt(false);
                }
            }
        }
    }

    private static void commencer(Etape suivante) {
        etape = suivante;
        debutEtape = tick;
    }

    /** Le joueur simulé et le véhicule, sur la bande neuve de l'essai, la garde réglée pour son cas. */
    private static void poser(ServerLevel level) {
        if (essai >= VITESSES.length * CAS.length) {
            commencer(Etape.FIN);
            return;
        }
        String cas = CAS[essai / VITESSES.length];
        TrajectoryRuntime.current().unloaded().estimateGround(!cas.equals("bas"));
        double z = 4096.0 * (essai + 1) + 8;
        Vec3 depart = new Vec3(DEPART_X, HAUTEUR, z);
        if (pilote == null) {
            pilote = JoueurSimule.rejoindre(level, "mesure_vol", depart);
        }
        pilote.joueur().stopRiding();
        pilote.joueur().teleportTo(level, depart.x, depart.y, depart.z, 0f, 0f);
        level.setChunkForced((int) Math.floor(depart.x / 16), (int) Math.floor(z / 16), true);
        if (level.getChunkSource().getChunkNow((int) Math.floor(depart.x / 16), (int) Math.floor(z / 16)) == null) {
            return;
        }
        vehicule = AssembliesDeTest.poser(level, VEHICULE, depart, new float[] {0f, 0f, 0f, 1f});
        commencer(Etape.ASSIS);
    }

    private static void voler() {
        // Ce que le serveur fait du paquet de regard d'un client passager : relire la place du joueur, sans le bouger.
        net.minecraft.server.level.ServerPlayer joueur = pilote.joueur();
        ServerLevel monde = (ServerLevel) vehicule.level();
        monde.getChunkSource().move(joueur);
        ticksSansTour += monde.isPositionEntityTicking(vehicule.blockPosition()) ? 0 : 1;
        ticksSansSuivi += monde.getEntity(vehicule.getId()) == vehicule ? 0 : 1;
        ecartMax = Math.max(ecartMax, joueur.position().distanceTo(vehicule.position()));
        double vitesse = VITESSES[essai % VITESSES.length];
        String cas = CAS[essai / VITESSES.length];
        long arrets = arrets();
        arreteAuDernierTick = arrets != arretsAvant;
        if (arreteAuDernierTick) {
            ticksArretes++;
            if (premierArret < 0) {
                premierArret = vehicule.getX() - DEPART_X;
            }
            arretsAvant = arrets;
        }
        TrajectoryPlannerReport rapport = TrajectoryPlannerReport.of(vehicule);
        tenuesMax = Math.max(tenuesMax, rapport.held());
        double t = (tick - debutEtape) / 20.0;
        if (t > 1.0) {
            DUREES_TICK.add((System.nanoTime() - debutTickNanos) / 1e6);
        }
        if (t >= CROISIERE_S) {
            List<Double> durees = DUREES_TICK.stream().sorted().toList();
            noter(String.format(Locale.ROOT, "{\"cas\":\"%s\",\"vitesse\":%.0f,\"distance\":%.0f,\"ticks\":%d,"
                    + "\"ticks_sans_tour\":%d,\"ticks_sans_suivi\":%d,\"ecart_joueur_max\":%.1f,\"ticks_arretes\":%d,\"premier_arret_a\":%.0f,\"tenues_max\":%d,\"demandees\":%d,"
                    + "\"distance_affichage\":%d,\"tick_p50_ms\":%.1f,\"tick_p95_ms\":%.1f,\"tick_max_ms\":%.1f}",
                    cas, vitesse, vehicule.getX() - DEPART_X, durees.size(), ticksSansTour, ticksSansSuivi, ecartMax, ticksArretes, premierArret, tenuesMax,
                    compteur("chunks_requested") - demandees,
                    vehicule.getServer().getPlayerList().getViewDistance(), durees.get(durees.size() / 2),
                    durees.get(durees.size() * 95 / 100), durees.get(durees.size() - 1)));
            pilote.joueur().stopRiding();
            ServerLevel level = (ServerLevel) vehicule.level();
            level.setChunkForced((int) Math.floor(DEPART_X / 16), (int) Math.floor((4096.0 * (essai + 1) + 8) / 16),
                    false);
            vehicule.discard();
            arreteAuDernierTick = false;
            vehicule = null;
            essai++;
            commencer(Etape.POSE);
        }
    }

    /** Ce que le dernier plan a donné au véhicule mesuré. */
    private record TrajectoryPlannerReport(int held) {
        static TrajectoryPlannerReport of(AxionEntity vehicle) {
            dev.axion.world.TrajectoryPlanner.Report report = TrajectoryRuntime.current().report(vehicle.getUUID());
            return new TrajectoryPlannerReport(report == null ? 0 : report.held());
        }
    }

    private static long arrets() {
        return compteur("unready_stops") + compteur("follow_hold_ticks");
    }

    private static long compteur(String nom) {
        return dev.axion.diag.JavaMetrics.GLOBAL.counter(dev.axion.diag.TrajectoryMetrics.PREFIX + nom, "count")
                .value();
    }

    private static void noter(String ligne) {
        LOGGER.info("[mesure vol] {}", ligne);
        try {
            Path dossier = Path.of("mesure-vol");
            Files.createDirectories(dossier);
            Files.writeString(dossier.resolve("rapport.jsonl"), ligne + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException impossible) {
            LOGGER.warn("[mesure vol] relevé non écrit", impossible);
        }
    }
}
