package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.physics.DegradationGauges;
import dev.axion.physics.StepBreakdown;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.GameRules;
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
 *
 * <p>Sous {@code AXION_MESURE_CLIENTS=n} ({@code mesure.py --clients n}), le serveur attend n vrais joueurs : à chaque
 * palier, ceux des véhicules les plus proches du milieu de la grille les reçoivent au volant — leur client conduit
 * ({@link MesureClient}), le serveur ne leur commande plus rien —, les autres volent au-dessus du milieu.
 *
 * <p>{@code AXION_MESURE_VEHICULE} choisit la definition conduite ({@code mesure.py --vehicule}), et
 * {@code AXION_MESURE_CORPS=r} ({@code --corps r}) pose à côté de la grille r corps rigides par véhicule, au sol, une
 * partie à cheval sur la jointure de deux sections, tenus éveillés par une impulsion infime tous les {@value #REVEIL}
 * ticks : ce que coûtent les contacts d'un corps posé (ADR-202).
 *
 * <p>Sous {@code AXION_MESURE_BANC=1} ({@code mesure.py --banc}), la mesure archivable des bancs B-13 et B-16 (PARTIE
 * 30.3) : une fenêtre de 60 s après 30 s d'établissement, et chaque tick gardé tel quel — le tick entier, les écouteurs
 * de fin de tick, l'encodage et l'envoi, les octets envoyés. {@code AXION_MESURE_SPECTATEURS=k} ({@code --spectateurs
 * k}) fait entrer k joueurs simulés en vol au-dessus de la grille, qui reçoivent ses instantanés.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MesurePerformance {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION mesure");

    private static final String PALIERS = System.getenv("AXION_MESURE");
    private static final String VEHICULE = System.getenv().getOrDefault("AXION_MESURE_VEHICULE", "axion:test/vehicule");
    private static final boolean CLIENT = "1".equals(System.getenv("AXION_MESURE_CLIENT"));
    /** Les vrais joueurs attendus ({@code AXION_MESURE_CLIENTS}) ; zéro, aucun. */
    private static final int CLIENTS = Integer.parseInt(System.getenv().getOrDefault("AXION_MESURE_CLIENTS", "0"));
    /** Le rapport des corps posés aux véhicules ({@code AXION_MESURE_CORPS}) ; zéro, aucun. */
    private static final double CORPS = Double.parseDouble(System.getenv().getOrDefault("AXION_MESURE_CORPS", "0"));
    private static final String CORPS_POSE = "axion:test/echelle/cube_entier";
    /** Une impulsion tous les tant de ticks tient un corps posé éveillé : il s'endort après dix (0,5 s). */
    private static final int REVEIL = 5;
    /** L'impulsion, en N·s, vers le haut : assez pour réveiller, trop peu pour décoller. */
    private static final double IMPULSION = 0.001;
    /** Les ticks entre deux tentatives d'asseoir les conducteurs. */
    private static final int ASSEOIR = 10;
    private static final List<AxionEntity> POSES = new ArrayList<>();
    /** Le véhicule de chaque joueur au volant. */
    private static final Map<UUID, AxionEntity> PILOTES = new LinkedHashMap<>();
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
    /** Sous {@code AXION_MESURE_BANC=1}, la fenêtre des bancs et ses relevés bruts, tick par tick. */
    private static final boolean BANC = "1".equals(System.getenv("AXION_MESURE_BANC"));
    private static final int RELEVER = BANC ? 1200 : 600;
    private static final int SPECTATEURS =
            Integer.parseInt(System.getenv().getOrDefault("AXION_MESURE_SPECTATEURS", "0"));
    private static final List<Long> TICKS_NS = new ArrayList<>();
    private static final List<Long> FINS_NS = new ArrayList<>();
    private static final List<Long> ENVOIS_NS = new ArrayList<>();
    private static final List<Long> OCTETS = new ArrayList<>();
    private static long octetsAuTick;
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

    private static long debutDeTick;
    /** La durée de chaque tick de la fenêtre, du premier écouteur de son début au dernier de sa fin, en ms. */
    private static final List<Double> TICKS = new ArrayList<>();
    /** La part de ce temps passée dans les écouteurs de fin de tick : le pas d'AXION, ses états et ses instantanés. */
    private static final List<Double> FINS = new ArrayList<>();
    private static final List<Double> ENVOIS = new ArrayList<>();
    private static final List<Double> SUIVIES = new ArrayList<>();
    private static final List<Double> TAS = new ArrayList<>();
    private static final TreeMap<Integer, Integer> TICKS_PAR_PALIER = new TreeMap<>();
    private static long octetsDebut;
    private static long gcNombreDebut;
    private static long corpsActifsMax;
    private static int joueursMin;
    private static long ticksPilotes;
    private static double parcoursPilotes;
    private static final Map<UUID, long[]> SEQUENCES = new LinkedHashMap<>();

    private MesurePerformance() {}

    /** @param event le début d'un tick du serveur, avant tout écouteur */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void ouvrirLeTick(TickEvent.ServerTickEvent event) {
        if (PALIERS != null && event.phase == TickEvent.Phase.START) {
            debutDeTick = System.nanoTime();
        }
    }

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
        // Avant tout travail de la mesure : ce que le tick, puis ses écouteurs de fin, ont pris.
        long arrivee = System.nanoTime();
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
        if (CLIENTS > 0 && attente <= CHARGEMENT && !joueursPrets(serveur)) {
            return;
        }
        if (paliers == null) {
            paliers = Arrays.stream(PALIERS.split(",")).map(String::trim).mapToInt(Integer::parseInt).toArray();
            preparer(monde);
            regarder(monde);
        }
        tick++;
        if (tick < 0) {
            return;
        }
        if (tick == 0) {
            completer(monde, paliers[palier]);
            poserLesCorps(monde, (int) Math.ceil(CORPS * paliers[palier]));
            liberer(serveur, monde);
            LOGGER.info("[mesure] palier {} véhicules : établissement", paliers[palier]);
        }
        if (CLIENTS > 0 && tick == LACHER) {
            attribuer(serveur);
        }
        if (CLIENTS > 0 && tick > LACHER && tick < ETABLIR && tick % ASSEOIR == 0) {
            asseoir(serveur);
        }
        if (tick % REVEIL == 0) {
            for (AxionEntity corps : POSES) {
                ForgeAxionApi.view(corps).applyImpulse(new Vec3(0.0, IMPULSION, 0.0), null);
            }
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
                if (PILOTES.containsValue(vehicule)) {
                    continue;
                }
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
            commencer(serveur);
            LOGGER.info("[mesure] debut {} pid {}", paliers[palier], ProcessHandle.current().pid());
            dire(serveur, "debut " + paliers[palier]);
        } else if (tick > ETABLIR && tick <= ETABLIR + RELEVER) {
            TICKS.add((arrivee - debutDeTick) / 1e6);
            FINS.add((arrivee - debutDeFin) / 1e6);
            if (BANC) {
                TICKS_NS.add(arrivee - debutDeTick);
                FINS_NS.add(arrivee - debutDeFin);
                ENVOIS_NS.add(jauge(dev.axion.diag.NetworkMetrics.PREFIX + "send_ns"));
                long envoyes = octetsEnvoyes();
                OCTETS.add(envoyes - octetsAuTick);
                octetsAuTick = envoyes;
            }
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
            if (CLIENT || CLIENTS > 0) {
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

    /** Attend les joueurs de la mesure, les met en créatif et en vol, puis compte leur temps de chargement. */
    private static boolean joueursPrets(MinecraftServer serveur) {
        List<ServerPlayer> joueurs = serveur.getPlayerList().getPlayers();
        if (joueurs.size() < CLIENTS) {
            attente = 0;
            return false;
        }
        if (attente == 0) {
            for (ServerPlayer joueur : joueurs) {
                joueur.setGameMode(GameType.CREATIVE);
                enVol(serveur.overworld(), joueur, 0.0, 0.0);
            }
        }
        return ++attente > CHARGEMENT;
    }

    /** Pose un joueur en vol au-dessus d'un point : il observe sans toucher au sol ni aux véhicules. */
    private static void enVol(ServerLevel monde, ServerPlayer joueur, double x, double z) {
        joueur.getAbilities().flying = true;
        joueur.onUpdateAbilities();
        joueur.teleportTo(monde, x, SOL + 20.0, z, 0f, 40f);
    }

    /** Fait descendre les conducteurs du palier précédent et les remet en vol au-dessus du milieu de la grille. */
    private static void liberer(MinecraftServer serveur, ServerLevel monde) {
        if (CLIENTS == 0) {
            return;
        }
        PILOTES.clear();
        Vec3 milieu = milieu();
        for (ServerPlayer joueur : serveur.getPlayerList().getPlayers()) {
            joueur.stopRiding();
            enVol(monde, joueur, milieu.x, milieu.z);
        }
    }

    /** Le milieu des véhicules posés ; l'origine sans véhicule. */
    private static Vec3 milieu() {
        double x = 0;
        double z = 0;
        for (AxionEntity vehicule : VEHICULES) {
            x += vehicule.getX();
            z += vehicule.getZ();
        }
        int n = Math.max(1, VEHICULES.size());
        return new Vec3(x / n, SOL, z / n);
    }

    /**
     * Donne un véhicule à chaque joueur : les plus proches du milieu, pour que leur portée de diffusion couvre le plus
     * de la grille. Les joueurs sans véhicule restent en vol.
     */
    private static void attribuer(MinecraftServer serveur) {
        Vec3 milieu = milieu();
        List<AxionEntity> proches = new ArrayList<>(VEHICULES);
        proches.sort(Comparator.comparingDouble(v -> v.position().distanceToSqr(milieu.x, v.getY(), milieu.z)));
        int rang = 0;
        for (ServerPlayer joueur : serveur.getPlayerList().getPlayers()) {
            if (rang < proches.size()) {
                PILOTES.put(joueur.getUUID(), proches.get(rang++));
            }
        }
        asseoir(serveur);
    }

    /** Assoit au volant chaque joueur attribué qui ne l'est pas encore. */
    private static void asseoir(MinecraftServer serveur) {
        for (ServerPlayer joueur : serveur.getPlayerList().getPlayers()) {
            AxionEntity vehicule = PILOTES.get(joueur.getUUID());
            if (vehicule != null && joueur.getVehicle() != vehicule && vehicule.hasPhysicalBounds()) {
                joueur.getAbilities().flying = false;
                joueur.onUpdateAbilities();
                joueur.teleportTo(serveur.overworld(), vehicule.getX() + 1.5, vehicule.getY() + 0.5,
                        vehicule.getZ(), joueur.getYRot(), 20f);
                if (vehicule.reseat(joueur, "conducteur")) {
                    LOGGER.info("[mesure] {} au volant", joueur.getGameProfile().getName());
                }
            }
        }
    }

    /**
     * Pose des corps rigides jusqu'au nombre voulu, dans une bande sans véhicule : un tous les quatre blocs, seize par
     * rang — un sur quatre à cheval sur la face de deux sections le long de x, un rang sur quatre le long de z.
     */
    private static void poserLesCorps(ServerLevel monde, int voulu) {
        while (POSES.size() < voulu) {
            int rang = POSES.size();
            double x = (rang % 16 - 8) * 4.0;
            double z = 96.0 + (rang / 16) * 4.0;
            POSES.add(AssembliesDeTest.poser(monde, CORPS_POSE, new Vec3(x, SOL + 0.6, z),
                    new float[] {0f, 0f, 0f, 1f}));
        }
    }

    private static void dire(MinecraftServer serveur, String marque) {
        if (CLIENT || CLIENTS > 0) {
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
        // Un joueur présent ferait naître des monstres (des gelées sur un monde plat) : une charge étrangère à la mesure.
        monde.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, monde.getServer());
    }

    /** Fait entrer les joueurs simulés qui regardent la grille et reçoivent ses instantanés. */
    private static void regarder(ServerLevel monde) {
        for (int i = 0; i < SPECTATEURS; i++) {
            Vec3 ou = new Vec3(i * 2.0, SOL + 20.0, 0.0);
            dev.axion.forge.net.JoueurSimule simule =
                    dev.axion.forge.net.JoueurSimule.rejoindre(monde, "banc" + i, ou);
            simule.joueur().setGameMode(GameType.CREATIVE);
            enVol(monde, simule.joueur(), ou.x, ou.z);
            SIMULES.add(simule);
        }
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

    private static void commencer(MinecraftServer serveur) {
        TICKS.clear();
        FINS.clear();
        ENVOIS.clear();
        SUIVIES.clear();
        TAS.clear();
        TICKS_PAR_PALIER.clear();
        octetsDebut = octetsEnvoyes();
        octetsAuTick = octetsDebut;
        TICKS_NS.clear();
        FINS_NS.clear();
        ENVOIS_NS.clear();
        OCTETS.clear();
        gcNombreDebut = gcNombre();
        corpsActifsMax = 0;
        joueursMin = Integer.MAX_VALUE;
        ticksPilotes = 0;
        parcoursPilotes = 0;
        SEQUENCES.clear();
        for (Map.Entry<UUID, AxionEntity> pilote : PILOTES.entrySet()) {
            SEQUENCES.put(pilote.getKey(), new long[] {pilote.getValue().driverSequence(), fileVide(pilote.getValue())});
        }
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
        int gouverneur = AxionEntities.degradationLevel();
        palierGouverneur = Math.max(palierGouverneur, gouverneur);
        TICKS_PAR_PALIER.merge(gouverneur, 1, Integer::sum);
        for (AxionEntity vehicule : VEHICULES) {
            parcours += Math.hypot(vehicule.getX() - vehicule.xo, vehicule.getZ() - vehicule.zo);
        }
        ENVOIS.add(jauge(dev.axion.diag.NetworkMetrics.PREFIX + "send_ns") / 1e6);
        SUIVIES.add((double) jauge(dev.axion.diag.NetworkMetrics.PREFIX + "assemblies_tracked"));
        joueursMin = Math.min(joueursMin, serveur.getPlayerList().getPlayers().size());
        for (ServerPlayer joueur : serveur.getPlayerList().getPlayers()) {
            AxionEntity vehicule = PILOTES.get(joueur.getUUID());
            if (vehicule != null && joueur.getVehicle() == vehicule) {
                ticksPilotes++;
                parcoursPilotes += Math.hypot(vehicule.getX() - vehicule.xo, vehicule.getZ() - vehicule.zo);
            }
        }
        if (ticks % ECHANTILLON != 0) {
            return;
        }
        TAS.add(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / 1048576.0);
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
        corpsActifsMax = Math.max(corpsActifsMax, metrique(export, "axion.budget.max_active_bodies.consumed"));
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
        JsonObject ligne = new JsonObject();
        ligne.addProperty("vehicules", paliers[palier]);
        ligne.addProperty("definition", VEHICULE);
        ligne.addProperty("ticks", RELEVER);
        ligne.addProperty("murale_s", arrondi(murale));
        ligne.addProperty("cpu_thread_serveur_s", arrondi(serveurCpu));
        ligne.addProperty("cpu_processus_s", arrondi(processus));
        ligne.addProperty("gc_ms", gc() - gcDebut);
        ligne.addProperty("gc_nombre", gcNombre() - gcNombreDebut);
        ligne.addProperty("tick_ms_moyen", arrondi(moyenne(TICKS)));
        ligne.addProperty("tick_ms_p95", arrondi(p95(TICKS)));
        ligne.addProperty("tick_ms_max", arrondi(maximum(TICKS)));
        ligne.addProperty("ticks_au_dela_de_50_ms", TICKS.stream().filter(t -> t > 50.0).count());
        ligne.addProperty("fin_ms_moyen", arrondi(moyenne(FINS)));
        ligne.addProperty("fin_ms_p95", arrondi(p95(FINS)));
        ligne.addProperty("envoi_ms_moyen", arrondi(moyenne(ENVOIS)));
        ligne.addProperty("envoi_ms_p95", arrondi(p95(ENVOIS)));
        ligne.addProperty("tick_vanilla_ms", arrondi(moyenne(VANILLE)));
        ligne.addProperty("pas_ms_moyen", arrondi(moyenne(PAS)));
        ligne.addProperty("pas_ms_p95", arrondi(p95(PAS)));
        ligne.addProperty("integration_ms", arrondi(moyenne(INTEGRATION)));
        ligne.addProperty("contacts_ms", arrondi(moyenne(CONTACTS)));
        ligne.addProperty("joints_ms", arrondi(moyenne(JOINTS)));
        ligne.addProperty("colliders", colliders);
        ligne.addProperty("corps_actifs_max", corpsActifsMax);
        ligne.addProperty("corps_poses", POSES.size());
        ligne.addProperty("palier_gouverneur", palierGouverneur);
        JsonObject histogramme = new JsonObject();
        TICKS_PAR_PALIER.forEach((niveau, n) -> histogramme.addProperty(String.valueOf(niveau), n));
        ligne.add("ticks_par_palier", histogramme);
        ligne.addProperty("vitesse_moyenne_m_s",
                arrondi(VEHICULES.isEmpty() ? 0.0 : parcours / VEHICULES.size() / (RELEVER / 20.0)));
        ligne.addProperty("tas_moyen_mo", arrondi(moyenne(TAS)));
        ligne.addProperty("tas_max_mo", arrondi(maximum(TAS)));
        ligne.addProperty("tas_apres_gc_mo", arrondi(tasApresRamassage() / 1048576.0));
        ligne.addProperty("tas_limite_mo", Runtime.getRuntime().maxMemory() >> 20);
        ligne.addProperty("joueurs", serveur.getPlayerList().getPlayers().size());
        ligne.addProperty("joueurs_min", joueursMin == Integer.MAX_VALUE ? 0 : joueursMin);
        ligne.addProperty("conducteurs", PILOTES.size());
        ligne.addProperty("ticks_conduits", ticksPilotes);
        ligne.addProperty("vitesse_conducteurs_m_s",
                arrondi(ticksPilotes == 0 ? 0.0 : parcoursPilotes / ticksPilotes * 20.0));
        JsonArray entrees = new JsonArray();
        JsonArray videsListe = new JsonArray();
        for (Map.Entry<UUID, long[]> depart : SEQUENCES.entrySet()) {
            AxionEntity vehicule = PILOTES.get(depart.getKey());
            if (vehicule != null) {
                entrees.add(arrondi((vehicule.driverSequence() - depart.getValue()[0]) / (double) RELEVER));
                videsListe.add(fileVide(vehicule) - depart.getValue()[1]);
            }
        }
        ligne.add("entrees_par_tick", entrees);
        ligne.add("ticks_sur_file_vide", videsListe);
        ligne.addProperty("assemblies_suivies_moyen", arrondi(moyenne(SUIVIES)));
        ligne.addProperty("octets_snapshots_par_s", Math.round((octetsEnvoyes() - octetsDebut) / murale));
        ligne.addProperty("portes_par_vehicule", PORTES);
        ligne.addProperty("au_sol", AU_SOL);
        ligne.addProperty("portes_moyens",
                arrondi(portesReleves == 0 ? 0.0 : (double) portesCumules / portesReleves));
        ligne.addProperty("joueurs_par_vehicule", JOUEURS);
        ligne.addProperty("joueurs_portes_moyens",
                arrondi(joueursReleves == 0 ? 0.0 : (double) joueursCumules / joueursReleves));
        ligne.addProperty("coeurs_logiques", Runtime.getRuntime().availableProcessors());
        if (BANC) {
            ligne.add("ticks_ns", liste(TICKS_NS));
            ligne.add("fins_ns", liste(FINS_NS));
            ligne.add("envois_ns", liste(ENVOIS_NS));
            ligne.add("octets_par_tick", liste(OCTETS));
        }
        ajouterAuRapport(serveur, ligne + "\n");
    }

    private static JsonArray liste(List<Long> valeurs) {
        JsonArray liste = new JsonArray(valeurs.size());
        valeurs.forEach(liste::add);
        return liste;
    }

    private static double arrondi(double valeur) {
        return Math.round(valeur * 1000.0) / 1000.0;
    }

    private static double maximum(List<Double> valeurs) {
        return valeurs.stream().mapToDouble(Double::doubleValue).max().orElse(0);
    }

    private static long jauge(String nom) {
        String unite = nom.endsWith("_ns") ? "ns" : "count";
        return dev.axion.diag.JavaMetrics.GLOBAL.gauge(nom, unite).value();
    }

    private static long octetsEnvoyes() {
        return dev.axion.diag.JavaMetrics.GLOBAL
                .counter(dev.axion.diag.NetworkMetrics.PREFIX + "snapshot_bytes_sent", "bytes").value();
    }

    /** Les ticks du siège conducteur passés sur une file d'entrées vide (ADR-168 D3) ; zéro sans entrée reçue. */
    private static long fileVide(AxionEntity vehicule) {
        long[] cadence = vehicule.seatCadence(0);
        return cadence == null ? 0 : cadence[0];
    }

    /** Une métrique de l'export natif, ou zéro. */
    private static long metrique(String export, String nom) {
        if (export == null) {
            return 0;
        }
        for (var element : JsonParser.parseString(export).getAsJsonObject().getAsJsonArray("metrics")) {
            JsonObject metrique = element.getAsJsonObject();
            if (nom.equals(metrique.get("name").getAsString())) {
                return metrique.get("value").getAsLong();
            }
        }
        return 0;
    }

    private static long gcNombre() {
        long total = 0;
        for (GarbageCollectorMXBean un : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, un.getCollectionCount());
        }
        return total;
    }

    /** Ce que le tas tenait encore après le dernier ramassage de chaque zone : au plus près du vivant. */
    private static long tasApresRamassage() {
        long total = 0;
        for (MemoryPoolMXBean zone : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage apres = zone.getType() == MemoryType.HEAP ? zone.getCollectionUsage() : null;
            total += apres == null ? 0 : apres.getUsed();
        }
        return total;
    }

    private static void ajouterAuRapport(MinecraftServer serveur, String ligne) {
        // Les relevés bruts d'un banc sont longs : au journal, leur place seule.
        LOGGER.info("[mesure] releve {}", ligne.length() > 4000 ? ligne.substring(0, 4000) + "..." : ligne.trim());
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
