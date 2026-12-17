package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.world.TrajectoryPlanner;
import dev.axion.world.TrajectoryPlanner.Column;
import dev.axion.world.TrajectoryPlanner.Course;
import dev.axion.world.TrajectoryPlanner.Limits;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ADR-212 D2 : la latence d'une demande de chunk à son arrivée, et la vitesse au-delà de laquelle le couloir d'un
 * véhicule n'est plus prêt à temps. Un serveur dédié sans joueur sur un monde normal demande des colonnes jamais
 * générées (seules, puis en bande), les redemande une fois rangées, puis fait courir des véhicules fictifs dont le
 * planificateur de trajectoire tient le couloir. Inerte sans {@code AXION_MESURE_TRAJECTOIRE} ; contenu de
 * développement. Les chiffres ne valent que pour la machine, la date et ce qui tournait à côté.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MesureTrajectoire {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION mesure trajectoire");

    private static final boolean ACTIVE = System.getenv("AXION_MESURE_TRAJECTOIRE") != null;

    private static final TicketType<ChunkPos> TICKET = TicketType.create("axion_mesure_trajectoire",
            Comparator.comparingLong(ChunkPos::toLong), 40);

    private static final int SEULES = 10;
    private static final int BANDE_LONGUEUR = 64;
    private static final double[] VITESSES = {20, 40, 80, 160};
    private static final double[] HORIZONS = {5, 10};
    private static final double ACCELERATION = 8.0;
    private static final double CROISIERE_S = 20.0;

    private static int tick = -1;
    private static long debutTickNanos;
    private static Phase phase = Phase.ATTENTE;
    private static int debutPhase;
    private static long debutNanos;
    private static int seule;
    private static List<Column> bande = new ArrayList<>();
    private static final List<double[]> ARRIVEES = new ArrayList<>();
    private static int essai;
    private static TrajectoryPlanner planner;
    private static double position;
    private static int manques;
    private static double premierManque = -1;
    private static final List<Double> DUREES_TICK = new ArrayList<>();
    private static int tenuesMax;

    private enum Phase { ATTENTE, SEULE, BANDE, RANGEMENT, RELUE, VOL, FIN }

    private MesureTrajectoire() {}

    /** @param event un tick du serveur */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void mesurer(TickEvent.ServerTickEvent event) {
        if (!ACTIVE) {
            return;
        }
        if (event.phase == TickEvent.Phase.START) {
            debutTickNanos = System.nanoTime();
            return;
        }
        tick++;
        MinecraftServer server = event.getServer();
        ServerLevel level = server.overworld();
        switch (phase) {
            case ATTENTE -> {
                if (tick >= 200) {
                    commencer(Phase.SEULE);
                }
            }
            case SEULE -> seule(level);
            case BANDE -> bande(level, "neuf", Phase.RANGEMENT);
            case RANGEMENT -> {
                boolean rangee = bande.stream().noneMatch(colonne -> level.hasChunk(colonne.x(), colonne.z()));
                if (rangee && tick - debutPhase > 200) {
                    ARRIVEES.clear();
                    commencer(Phase.RELUE);
                }
            }
            case RELUE -> bande(level, "deja_genere", Phase.VOL);
            case VOL -> voler(level);
            case FIN -> {
                if (tick - debutPhase == 1) {
                    LOGGER.info("[mesure trajectoire] terminee");
                    server.halt(false);
                }
            }
        }
    }

    private static void commencer(Phase suivante) {
        phase = suivante;
        debutPhase = tick;
        debutNanos = System.nanoTime();
    }

    private static void demander(ServerLevel level, int x, int z) {
        ChunkPos pos = new ChunkPos(x, z);
        level.getChunkSource().addRegionTicket(TICKET, pos, 0, pos);
    }

    private static boolean pret(ServerLevel level, int x, int z) {
        return level.getChunkSource().getChunkNow(x, z) != null;
    }

    private static double millis() {
        return (System.nanoTime() - debutNanos) / 1e6;
    }

    /** Des colonnes isolées, loin les unes des autres, une à la fois. */
    private static void seule(ServerLevel level) {
        int x = 2000 + 64 * seule;
        if (tick == debutPhase + 1) {
            debutNanos = System.nanoTime();
        }
        if (tick > debutPhase + 1 && pret(level, x, 0)) {
            noter(String.format(Locale.ROOT, "{\"cas\":\"colonne_seule\",\"ticks\":%d,\"ms\":%.0f}",
                    tick - debutPhase - 1, millis()));
            seule++;
            if (seule == SEULES) {
                bande = new ArrayList<>();
                for (int dx = 0; dx < BANDE_LONGUEUR; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        bande.add(new Column(0L, 4000 + dx, dz));
                    }
                }
                commencer(Phase.BANDE);
            } else {
                commencer(Phase.SEULE);
            }
            return;
        }
        demander(level, x, 0);
    }

    /** Toute la bande demandée d'un coup : l'arrivée de chaque colonne, et le débit. */
    private static void bande(ServerLevel level, String cas, Phase suivante) {
        if (tick == debutPhase + 1) {
            debutNanos = System.nanoTime();
        }
        int pretes = 0;
        for (Column colonne : bande) {
            if (pret(level, colonne.x(), colonne.z())) {
                pretes++;
            }
            demander(level, colonne.x(), colonne.z());
        }
        while (ARRIVEES.size() < pretes) {
            ARRIVEES.add(new double[] {tick - debutPhase - 1, millis()});
        }
        if (pretes == bande.size()) {
            noter(String.format(Locale.ROOT, "{\"cas\":\"bande_%s\",\"colonnes\":%d,\"premiere_ms\":%.0f,"
                    + "\"mediane_ms\":%.0f,\"derniere_ms\":%.0f,\"derniere_ticks\":%.0f}", cas, pretes,
                    ARRIVEES.get(0)[1], ARRIVEES.get(pretes / 2)[1], ARRIVEES.get(pretes - 1)[1],
                    ARRIVEES.get(pretes - 1)[0]));
            commencer(suivante);
        }
    }

    /** Un véhicule fictif accélère puis tient sa vitesse : la colonne qu'il atteint est-elle prête ? */
    private static void voler(ServerLevel level) {
        if (essai >= VITESSES.length * HORIZONS.length) {
            commencer(Phase.FIN);
            return;
        }
        double vitesse = VITESSES[essai % VITESSES.length];
        double horizon = HORIZONS[essai / VITESSES.length];
        int z = 8192 * (essai + 1) + 8;
        double x0 = 200_008.0;
        double t = (tick - debutPhase) / 20.0;
        double v = Math.min(vitesse, ACCELERATION * t);
        if (planner == null) {
            planner = new TrajectoryPlanner();
            position = x0;
            manques = 0;
            premierManque = -1;
            tenuesMax = 0;
            DUREES_TICK.clear();
        }
        position += v / 20.0;
        TrajectoryPlanner.Plan plan = planner.plan(List.of(new Course(0L, position, z, v, 0, 0, 1.0)),
                new Limits(horizon, 64, 256, 4), 0, tick, c -> pret(level, c.x(), c.z()));
        plan.hold().forEach(c -> demander(level, c.x(), c.z()));
        tenuesMax = Math.max(tenuesMax, plan.hold().size());
        // Ce que les tuiles regardent : l'emprise, sa marge et deux ticks de course.
        int devant = (int) Math.floor((position + 2.0 + v * 0.1) / 16.0);
        if (t > 1.0 && !pret(level, devant, Math.floorDiv(z, 16))) {
            manques++;
            if (premierManque < 0) {
                premierManque = position - x0;
            }
        }
        if (t > 1.0) {
            DUREES_TICK.add((System.nanoTime() - debutTickNanos) / 1e6);
        }
        if (t >= vitesse / ACCELERATION + CROISIERE_S) {
            List<Double> durees = DUREES_TICK.stream().sorted().toList();
            noter(String.format(Locale.ROOT, "{\"cas\":\"vol\",\"vitesse\":%.0f,\"horizon_s\":%.0f,"
                    + "\"distance\":%.0f,\"ticks\":%d,\"ticks_sans_colonne\":%d,\"premier_manque_a\":%.0f,"
                    + "\"tenues_max\":%d,\"tick_p50_ms\":%.1f,\"tick_p95_ms\":%.1f}", vitesse, horizon,
                    position - x0, durees.size(), manques, premierManque, tenuesMax,
                    durees.get(durees.size() / 2), durees.get(durees.size() * 95 / 100)));
            essai++;
            planner = null;
            commencer(Phase.VOL);
        }
    }

    private static void noter(String ligne) {
        LOGGER.info("[mesure trajectoire] {}", ligne);
        try {
            Path dossier = Path.of("mesure-trajectoire");
            Files.createDirectories(dossier);
            Files.writeString(dossier.resolve("rapport.jsonl"), ligne + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException impossible) {
            LOGGER.warn("[mesure trajectoire] relevé non écrit", impossible);
        }
    }
}
