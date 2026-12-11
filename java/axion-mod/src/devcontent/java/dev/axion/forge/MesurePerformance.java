package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.physics.DegradationGauges;
import dev.axion.physics.StepBreakdown;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * CAP-53, la mesure du parallélisme et des cœurs côté serveur : un serveur dédié sans joueur, des véhicules d'essai conduits
 * en cercle, par paliers de nombre ; à chaque palier, un temps d'établissement puis une fenêtre relevée. Inerte sans la
 * variable d'environnement {@code AXION_MESURE} (les paliers, séparés par des virgules) ; contenu de développement, jamais
 * livré. {@code tools/campagne/mesure.py} la lance, relève les threads du processus entre les deux marques du journal, et
 * écrit le rapport.
 *
 * <p>Sous {@code AXION_MESURE_PORTES=k} ({@code mesure.py --portes k}, CAP-14), k porte-armures par véhicule : lâchés
 * dessus, il les porte ; sous {@code AXION_MESURE_PORTES_SOL=1} ({@code --sol}), les mêmes au sol, à l'écart de toute
 * assembly, pour témoin. Un seul palier alors.
 *
 * <p>Sous {@code AXION_MESURE_JOUEURS=k} ({@code mesure.py --joueurs k}, CAP-14), k joueurs simulés
 * ({@link dev.axion.forge.net.JoueurSimule}) par véhicule, debout dessus, ou au sol à l'écart sous
 * {@code AXION_MESURE_PORTES_SOL=1} : le transport d'un joueur au serveur ({@code ServerCarry}) en fait la différence.
 *
 * <p>Sous {@code AXION_MESURE_CLIENT=1} ({@code mesure.py --client}), le serveur attend un joueur, le pose en spectateur
 * devant la grille, ouvre la première fenêtre après {@value #CHARGEMENT} ticks, et lui dit chaque marque : son client la
 * relève ({@link MesureClient}).
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MesurePerformance {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION mesure");

    private static final String PALIERS = System.getenv("AXION_MESURE");
    private static final String VEHICULE = "axion:test/vehicule";
    private static final boolean CLIENT = "1".equals(System.getenv("AXION_MESURE_CLIENT"));
    /** Les ticks laissés au client posé à son point de vue pour charger le monde. */
    private static final int CHARGEMENT = 400;
    /** Au plus tant de ticks pour qu'il parte après la dernière fenêtre ; le serveur s'arrête ensuite. */
    private static final int DEPART = 600;
    private static int attente;
    private static int depart = -1;
    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;
    /** Les ticks d'établissement, puis ceux de la fenêtre relevée. */
    private static final int ETABLIR = 600;
    private static final int RELEVER = 600;
    /** Les ticks gardés au même palier après la fenêtre : le relevé des threads, pris du dehors, y trouve le même régime. */
    private static final int MARGE = 200;
    /** Un relevé des métriques natives tous les tant de ticks : l'export coûte, il ne se lit pas à chaque tick. */
    private static final int ECHANTILLON = 5;
    private static final int PAR_LIGNE = 12;
    private static final double ESPACE = 16.0;

    private static final int PORTES = Integer.parseInt(System.getenv().getOrDefault("AXION_MESURE_PORTES", "0"));
    private static final boolean AU_SOL = "1".equals(System.getenv("AXION_MESURE_PORTES_SOL"));
    /** Les porte-armures se lâchent à ce tick, et la conduite attend qu'ils soient posés. */
    private static final int LACHER = 20;
    private static final int PARTIR = 100;
    private static long portesCumules;
    private static int portesReleves;
    private static final int JOUEURS = Integer.parseInt(System.getenv().getOrDefault("AXION_MESURE_JOUEURS", "0"));

    /**
     * Sous {@code AXION_MESURE_RELIURE=n} ({@code mesure.py --reliure n}, CAP-33) : établis et roulants, les véhicules sont
     * reliés n fois à une definition rechargée — la même, sa masse changée puis rendue, tous les {@value #PERIODE} ticks —,
     * et chaque tick de reliure donne sa durée par assembly. La mesure remplace la fenêtre ordinaire.
     */
    private static final int RELIURES = Integer.parseInt(System.getenv().getOrDefault("AXION_MESURE_RELIURE", "0"));
    private static final int PERIODE = 20;
    private static final String CHEMIN_VEHICULE = "axion:axion/definitions/test/vehicule.json";
    private static final List<Double> PAR_ASSEMBLY = new ArrayList<>();
    private static final List<Double> TICKS_DE_RELIURE = new ArrayList<>();
    private static final List<Double> TICKS_SUIVANTS = new ArrayList<>();
    private static final List<Double> TICKS_AUTRES = new ArrayList<>();
    private static long reliees;
    private static int dernierTickRelie;
    private static int finsTropCourtes;
    private static long debutDeFin;
    private static final List<dev.axion.forge.net.JoueurSimule> SIMULES = new ArrayList<>();
    private static long joueursCumules;
    private static int joueursReleves;

    private static int[] paliers;
    private static int palier;
    private static int tick = -100;
    private static final List<AxionEntity> VEHICULES = new ArrayList<>();

    private static long muraleDebut;
    private static long cpuServeurDebut;
    private static long cpuProcessusDebut;
    private static long gcDebut;
    private static final List<Double> PAS = new ArrayList<>();
    private static final List<Double> INTEGRATION = new ArrayList<>();
    private static final List<Double> CONTACTS = new ArrayList<>();
    private static final List<Double> JOINTS = new ArrayList<>();
    private static final List<Double> VANILLE = new ArrayList<>();
    private static long colliders;
    private static int palierGouverneur;
    private static double parcours;

    private MesurePerformance() {}

    /** @param event la fin d'un tick du serveur, avant tout écouteur d'AXION */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void debuterLaFin(TickEvent.ServerTickEvent event) {
        if (PALIERS != null && event.phase == TickEvent.Phase.END) {
            debutDeFin = System.nanoTime();
        }
    }

    /** @param event un tick du serveur ; après le pas de la simulation */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void mesurer(TickEvent.ServerTickEvent event) {
        if (PALIERS == null || event.phase != TickEvent.Phase.END) {
            return;
        }
        MinecraftServer serveur = event.getServer();
        ServerLevel monde = serveur.overworld();
        if (depart >= 0) {
            if (serveur.getPlayerList().getPlayers().isEmpty() || ++depart > DEPART) {
                serveur.halt(false);
                depart = -1;
            }
            return;
        }
        if (CLIENT && attente <= CHARGEMENT && !spectateurPret(serveur, monde)) {
            return;
        }
        if (paliers == null) {
            paliers = Arrays.stream(PALIERS.split(",")).map(String::trim).mapToInt(Integer::parseInt).toArray();
            preparer(monde);
        }
        tick++;
        if (tick < 0) {
            return;
        }
        if (tick == 0) {
            completer(monde, paliers[palier]);
            LOGGER.info("[mesure] palier {} véhicules : établissement", paliers[palier]);
        }
        if (PORTES > 0 && tick == LACHER) {
            lacher(monde);
        }
        if (JOUEURS > 0 && tick == LACHER) {
            lacherJoueurs(monde);
        }
        for (dev.axion.forge.net.JoueurSimule simule : SIMULES) {
            if (simule.connecte()) {
                simule.tick();
            }
        }
        if ((PORTES == 0 && JOUEURS == 0) || tick >= PARTIR) {
            for (AxionEntity vehicule : VEHICULES) {
                ForgeAxionApi.view(vehicule).vehicle().ifPresent(commande -> commande.drive(
                        new DriverInput(0.3, 0, 0.45, 0, 0, 1)));
            }
        }
        if (RELIURES > 0 && tick >= ETABLIR) {
            if (relier(serveur, tick - ETABLIR)) {
                palierSuivant(serveur);
            }
            return;
        }
        if (tick == ETABLIR) {
            commencer();
            LOGGER.info("[mesure] debut {} pid {}", paliers[palier], ProcessHandle.current().pid());
            dire(serveur, "debut " + paliers[palier]);
        } else if (tick > ETABLIR && tick <= ETABLIR + RELEVER) {
            relever(serveur, tick - ETABLIR);
            if (tick == ETABLIR + RELEVER) {
                LOGGER.info("[mesure] fin {}", paliers[palier]);
                dire(serveur, "fin " + paliers[palier]);
                ecrire(serveur);
            }
        } else if (tick == ETABLIR + RELEVER + MARGE) {
            palierSuivant(serveur);
        }
    }

    private static void palierSuivant(MinecraftServer serveur) {
        palier++;
        tick = -1;
        if (palier == paliers.length) {
            LOGGER.info("[mesure] terminee");
            if (CLIENT) {
                dire(serveur, "terminee");
                depart = 0;
            } else {
                serveur.halt(false);
            }
            paliers = new int[0];
            tick = Integer.MIN_VALUE / 2;
        }
    }

    /**
     * Un tick de la mesure de la reliure : un rechargement tous les {@value #PERIODE} ticks ; le temps que la fin de ce
     * tick a pris, rangé selon qu'il reliait, suivait une reliure ou non, et la durée par assembly.
     *
     * @return vrai quand tout est mesuré et écrit
     */
    private static boolean relier(MinecraftServer serveur, int t) {
        dev.axion.diag.JavaMetrics.Metric compte = dev.axion.diag.JavaMetrics.GLOBAL
                .counter(dev.axion.diag.EntityMetrics.PREFIX + "rebound", "count");
        if (t == 0) {
            reliees = compte.value();
            PAR_ASSEMBLY.clear();
            TICKS_DE_RELIURE.clear();
            TICKS_SUIVANTS.clear();
            TICKS_AUTRES.clear();
            dernierTickRelie = Integer.MIN_VALUE;
            finsTropCourtes = 0;
        }
        long nouvelles = compte.value() - reliees;
        reliees = compte.value();
        // Le pas d'AXION, ses reliures et ses instantanés passent à la fin du tick, après que vanilla a écrit sa durée
        // (tickTimes ne les compte pas) : c'est le temps de ces écouteurs qui se range.
        double fin = (System.nanoTime() - debutDeFin) / 1e6;
        if (nouvelles > 0) {
            double parAssembly = dev.axion.diag.JavaMetrics.GLOBAL
                    .gauge(dev.axion.diag.EntityMetrics.PREFIX + "rebind_ns", "ns").value() / 1e3 / nouvelles;
            PAR_ASSEMBLY.add(parAssembly);
            dernierTickRelie = t;
            TICKS_DE_RELIURE.add(fin);
            // L'intervalle qui n'enveloppe pas les reliures qu'il mesure : l'ordre des écouteurs n'est pas celui attendu.
            if (fin * 1000.0 < parAssembly * nouvelles) {
                finsTropCourtes++;
            }
        } else {
            (dernierTickRelie == t - 1 ? TICKS_SUIVANTS : TICKS_AUTRES).add(fin);
        }
        if (t % PERIODE == 0 && t / PERIODE < RELIURES) {
            recharger(t / PERIODE % 2 == 0);
        }
        if (t < RELIURES * PERIODE + PERIODE) {
            return false;
        }
        String ligne = String.format(Locale.ROOT, "{\"vehicules\": %d, \"rechargements\": %d, \"ticks_de_reliure\": %d,"
                + " \"reliure_us_mediane\": %.1f, \"reliure_us_p95\": %.1f, \"reliure_us_max\": %.1f,"
                + " \"fin_reliure_ms_mediane\": %.3f, \"fin_suivant_ms_mediane\": %.3f, \"fin_autre_ms_mediane\": %.3f,"
                + " \"reliure_par_tick\": %d, \"fins_trop_courtes\": %d}%n", paliers[palier], RELIURES,
                PAR_ASSEMBLY.size(), mediane(PAR_ASSEMBLY),
                p95(PAR_ASSEMBLY), PAR_ASSEMBLY.stream().mapToDouble(Double::doubleValue).max().orElse(0),
                mediane(TICKS_DE_RELIURE), mediane(TICKS_SUIVANTS), mediane(TICKS_AUTRES),
                RuntimeAccess.get().outcome().config().getInt("content.rebind_per_tick"),
                finsTropCourtes);
        ajouterAuRapport(serveur, ligne);
        return true;
    }

    /** Recharge les definitions, le véhicule à sa masse d'origine ou à une autre : chacun change son contenu. */
    private static void recharger(boolean autreMasse) {
        dev.axion.lifecycle.AxionRuntime runtime = RuntimeAccess.get();
        dev.axion.asset.AssetSource courantes = dev.axion.content.RegisteredContent.source(
                dev.axion.api.content.ContentKind.DEFINITION);
        dev.axion.asset.AssetSource source = !autreMasse ? courantes : new dev.axion.asset.AssetSource() {
            @Override
            public List<String> list() {
                return courantes.list();
            }

            @Override
            public byte[] read(String chemin) throws IOException {
                if (!chemin.equals(CHEMIN_VEHICULE)) {
                    return courantes.read(chemin);
                }
                com.google.gson.JsonObject definition = com.google.gson.JsonParser
                        .parseString(new String(courantes.read(chemin), StandardCharsets.UTF_8)).getAsJsonObject();
                definition.getAsJsonObject("physics").addProperty("mass", 360.0);
                return definition.toString().getBytes(StandardCharsets.UTF_8);
            }
        };
        dev.axion.net.ServerSnapshot avant = runtime.netSnapshot();
        runtime.onDefinitionReload(source);
        dev.axion.forge.net.AxionNetwork.onRegistryReloaded(avant, runtime.netSnapshot());
    }

    /**
     * Attend le joueur de la mesure, le pose en spectateur au-dessus et en retrait de la grille, regardant vers elle,
     * puis compte son temps de chargement.
     */
    private static boolean spectateurPret(MinecraftServer serveur, ServerLevel monde) {
        List<ServerPlayer> joueurs = serveur.getPlayerList().getPlayers();
        if (joueurs.isEmpty()) {
            attente = 0;
            return false;
        }
        if (attente == 0) {
            ServerPlayer joueur = joueurs.get(0);
            serveur.getPlayerList().setViewDistance(20);
            joueur.setGameMode(GameType.SPECTATOR);
            joueur.teleportTo(monde, 0.5, SOL + 45.0, -150.0, 0f, 20f);
        }
        return ++attente > CHARGEMENT;
    }

    private static void dire(MinecraftServer serveur, String marque) {
        if (CLIENT) {
            serveur.getPlayerList().broadcastSystemMessage(Component.literal("[mesure-client] " + marque), false);
        }
    }

    /** Force les chunks de la grille et y déclare les observateurs qui gardent la simulation éveillée. */
    private static void preparer(ServerLevel monde) {
        int demi = (int) (PAR_LIGNE * ESPACE / 2) + 24;
        for (int x = -demi; x <= demi; x += 16) {
            for (int z = -demi; z <= demi; z += 16) {
                monde.setChunkForced(x >> 4, z >> 4, true);
            }
        }
        for (int x = -64; x <= 64; x += 64) {
            for (int z = -64; z <= 64; z += 64) {
                ObservateursDeTest.declarer(monde, new Vec3(x, SOL + 1.0, z));
            }
        }
        monde.setWeatherParameters(20 * 60 * 60, 0, false, false);
    }

    /** Ajoute des véhicules jusqu'au palier : une grille de douze par ligne, un tous les seize blocs. */
    private static void completer(ServerLevel monde, int voulu) {
        while (VEHICULES.size() < voulu) {
            int rang = VEHICULES.size();
            double x = (rang % PAR_LIGNE - (PAR_LIGNE - 1) / 2.0) * ESPACE;
            double z = (rang / PAR_LIGNE - 5) * ESPACE;
            VEHICULES.add(AssembliesDeTest.poser(monde, VEHICULE, new Vec3(x, SOL + 0.3, z),
                    new float[] {0f, 0f, 0f, 1f}));
        }
    }

    /** Lâche les porte-armures : sur chaque véhicule, ou au sol dans une bande sans véhicule. */
    private static void lacher(ServerLevel monde) {
        int rang = 0;
        for (AxionEntity vehicule : VEHICULES) {
            for (int i = 0; i < PORTES; i++, rang++) {
                ArmorStand porte = EntityType.ARMOR_STAND.create(monde);
                if (AU_SOL) {
                    porte.moveTo((rang % 32 - 16) * 2.0, SOL, 40.0 + (rang / 32) * 2.0, 0f, 0f);
                } else {
                    // Deux colonnes et quatre rangs au-dessus de la caisse ; au-delà de huit, ils se recouvrent.
                    porte.moveTo(vehicule.getX() + (i % 2 == 0 ? -0.4 : 0.4), vehicule.getY() + 2.5,
                            vehicule.getZ() - 1.2 + 0.8 * ((i / 2) % 4), 0f, 0f);
                }
                monde.addFreshEntity(porte);
            }
        }
        LOGGER.info("[mesure] {} porte-armures lâchés {}", rang, AU_SOL ? "au sol, à l'écart" : "sur les véhicules");
    }

    /** Fait entrer les joueurs simulés : debout sur chaque véhicule, ou au sol dans une bande sans véhicule. */
    private static void lacherJoueurs(ServerLevel monde) {
        int rang = 0;
        for (AxionEntity vehicule : VEHICULES) {
            for (int i = 0; i < JOUEURS; i++, rang++) {
                Vec3 ou = AU_SOL
                        ? new Vec3((rang % 32 - 16) * 2.0, SOL, 80.0 + (rang / 32) * 2.0)
                        : new Vec3(vehicule.getX() + (i % 2 == 0 ? -0.4 : 0.4), vehicule.getY() + 2.5, vehicule.getZ());
                dev.axion.forge.net.JoueurSimule simule =
                        dev.axion.forge.net.JoueurSimule.rejoindre(monde, "mesure" + rang, ou);
                simule.joueur().setGameMode(GameType.SURVIVAL);
                // Posé sur ce qu'il y a dessous : sur le véhicule, il y trouve son support.
                simule.joueur().move(MoverType.SELF, new Vec3(0.0, -3.0, 0.0));
                SIMULES.add(simule);
            }
        }
        LOGGER.info("[mesure] {} joueurs simulés entrés {}", rang, AU_SOL ? "au sol, à l'écart" : "sur les véhicules");
    }

    private static void commencer() {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        muraleDebut = System.nanoTime();
        cpuServeurDebut = threads.getCurrentThreadCpuTime();
        cpuProcessusDebut = cpuProcessus();
        gcDebut = gc();
        PAS.clear();
        INTEGRATION.clear();
        CONTACTS.clear();
        JOINTS.clear();
        VANILLE.clear();
        colliders = 0;
        palierGouverneur = 0;
        parcours = 0;
        portesCumules = 0;
        portesReleves = 0;
        joueursCumules = 0;
        joueursReleves = 0;
    }

    private static void relever(MinecraftServer serveur, int ticks) {
        // Le temps que vanilla compte à son tick, hors les fins de tick (où AXION simule).
        VANILLE.add(serveur.tickTimes[serveur.getTickCount() % 100] / 1e6);
        palierGouverneur = Math.max(palierGouverneur, AxionEntities.degradationLevel());
        for (AxionEntity vehicule : VEHICULES) {
            parcours += Math.hypot(vehicule.getX() - vehicule.xo, vehicule.getZ() - vehicule.zo);
        }
        if (ticks % ECHANTILLON != 0) {
            return;
        }
        if (PORTES > 0) {
            for (AxionEntity vehicule : VEHICULES) {
                portesCumules += ForgeAxionApi.view(vehicule).carried().size();
            }
            portesReleves++;
        }
        if (JOUEURS > 0) {
            for (dev.axion.forge.net.JoueurSimule simule : SIMULES) {
                if (CarrySupports.of(simule.joueur()) != null) {
                    joueursCumules++;
                }
            }
            joueursReleves++;
        }
        String export = RuntimeAccess.get().metricsJson();
        StepBreakdown pas = export == null ? null : StepBreakdown.parse(export);
        if (pas != null) {
            PAS.add(pas.stepNs() / 1e6);
            INTEGRATION.add(pas.integrationNs() / 1e6);
            CONTACTS.add(pas.contactsNs() / 1e6);
            JOINTS.add(pas.jointsNs() / 1e6);
            colliders = pas.colliders();
        }
        DegradationGauges jauges = export == null ? null : DegradationGauges.parse(export);
        if (jauges == null && pas == null) {
            LOGGER.warn("[mesure] export des métriques illisible");
        }
    }

    private static void ecrire(MinecraftServer serveur) {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        double murale = (System.nanoTime() - muraleDebut) / 1e9;
        double serveurCpu = (threads.getCurrentThreadCpuTime() - cpuServeurDebut) / 1e9;
        double processus = (cpuProcessus() - cpuProcessusDebut) / 1e9;
        String ligne = String.format(Locale.ROOT,
                "{\"vehicules\": %d, \"ticks\": %d, \"murale_s\": %.3f, \"cpu_thread_serveur_s\": %.3f,"
                        + " \"cpu_processus_s\": %.3f, \"gc_ms\": %d,"
                        + " \"tick_vanilla_ms\": %.3f, \"pas_ms_moyen\": %.3f, \"pas_ms_p95\": %.3f,"
                        + " \"integration_ms\": %.3f, \"contacts_ms\": %.3f, \"joints_ms\": %.3f,"
                        + " \"colliders\": %d, \"palier_gouverneur\": %d, \"vitesse_moyenne_m_s\": %.2f,"
                        + " \"portes_par_vehicule\": %d, \"au_sol\": %b, \"portes_moyens\": %.1f,"
                        + " \"joueurs_par_vehicule\": %d, \"joueurs_portes_moyens\": %.1f,"
                        + " \"coeurs_logiques\": %d}%n",
                paliers[palier], RELEVER, murale, serveurCpu, processus, gc() - gcDebut, moyenne(VANILLE),
                moyenne(PAS), p95(PAS), moyenne(INTEGRATION), moyenne(CONTACTS), moyenne(JOINTS), colliders,
                palierGouverneur, VEHICULES.isEmpty() ? 0.0 : parcours / VEHICULES.size() / (RELEVER / 20.0),
                PORTES, AU_SOL, portesReleves == 0 ? 0.0 : (double) portesCumules / portesReleves,
                JOUEURS, joueursReleves == 0 ? 0.0 : (double) joueursCumules / joueursReleves,
                Runtime.getRuntime().availableProcessors());
        ajouterAuRapport(serveur, ligne);
    }

    private static void ajouterAuRapport(MinecraftServer serveur, String ligne) {
        LOGGER.info("[mesure] releve {}", ligne.trim());
        try {
            Path dossier = serveur.getServerDirectory().toPath().resolve("mesure");
            Files.createDirectories(dossier);
            Files.writeString(dossier.resolve("rapport.jsonl"), ligne, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException faute) {
            LOGGER.error("[mesure] rapport non écrit : {}", faute.toString());
        }
    }

    private static long cpuProcessus() {
        return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean())
                .getProcessCpuTime();
    }

    private static long gc() {
        long total = 0;
        for (GarbageCollectorMXBean un : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, un.getCollectionTime());
        }
        return total;
    }

    private static double moyenne(List<Double> valeurs) {
        return valeurs.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    private static double mediane(List<Double> valeurs) {
        if (valeurs.isEmpty()) {
            return 0;
        }
        List<Double> tries = new ArrayList<>(valeurs);
        tries.sort(Double::compare);
        int milieu = tries.size() / 2;
        return tries.size() % 2 == 1 ? tries.get(milieu) : (tries.get(milieu - 1) + tries.get(milieu)) / 2;
    }

    private static double p95(List<Double> valeurs) {
        if (valeurs.isEmpty()) {
            return 0;
        }
        List<Double> tries = new ArrayList<>(valeurs);
        tries.sort(Double::compare);
        return tries.get(Math.min(tries.size() - 1, (int) Math.ceil(0.95 * tries.size()) - 1));
    }
}
