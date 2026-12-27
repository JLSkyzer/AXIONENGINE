package dev.axion.forge;

import dev.axion.forge.net.JoueurSimule;
import java.util.Comparator;
import net.minecraft.gametest.framework.AfterBatch;
import net.minecraft.gametest.framework.BeforeBatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-212 : le conducteur d'un véhicule rapide que le terrain qui tourne ne suit plus. Un chunk peut être complet sans
 * que ses entités tournent (niveau 33) : Minecraft n'y fait plus le tick du véhicule, qui est le seul à emmener ses
 * passagers.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class SuiviDuVolGameTests {

    /** Un lot à part : il tient les fils du serveur et change sa distance d'affichage. */
    static final String LOT = "adr212_terrain_qui_ne_tourne_pas";
    /** Un lot par essai : chacun tient tous les fils du serveur. */
    static final String LOT_LANCE = "adr212_chunk_qui_ne_suit_pas_lance";
    static final String LOT_PEDALE = "adr212_chunk_qui_ne_suit_pas_pedale";
    static final String LOT_ENVOI = "adr211_chunk_pret_a_envoyer";
    static final String LOT_VITE = "adr211_entites_promues_d_avance";

    private static final TicketType<ChunkPos> COULOIR =
            TicketType.create("axion_essai_suivi", Comparator.comparingLong(ChunkPos::toLong), 40);

    private static final String VEHICULE = "axion:test/vehicule";
    private static final int DEPART_X = -60_008;
    private static final int DEPART_Z = 60_008;
    private static final double HAUTEUR = 150.0;
    /** Au-dessus du sol estimé et de sa marge (R-647) : une section sans chunk y est vide. */
    private static final double TRES_HAUT = 300.0;
    private static final double VITESSE = 40.0;
    /** Presque un chunk par tick. */
    private static final double TRES_VITE = 250.0;
    /** La longueur du couloir complet, en chunks : au-delà de la zone qui tourne, et du rayon de simulation. */
    private static final int LONGUEUR = 30;
    /** La distance du vol, en blocs : bien au-delà du rayon de simulation de 128 blocs (R-612), en deçà du couloir. */
    private static final double DISTANCE = 320.0;

    private static boolean estimationAvant;
    private static int vueAvant;
    private static int simulationAvant;

    private SuiviDuVolGameTests() {}

    @BeforeBatch(batch = LOT)
    public static void avant(ServerLevel monde) {
        PlayerList joueurs = monde.getServer().getPlayerList();
        vueAvant = joueurs.getViewDistance();
        simulationAvant = joueurs.getSimulationDistance();
        joueurs.setViewDistance(5);
        joueurs.setSimulationDistance(5);
        RythmeDeTest.imposer();
    }

    @BeforeBatch(batch = LOT_LANCE)
    public static void avantLance(ServerLevel monde) {
        avant(monde);
    }

    @AfterBatch(batch = LOT_LANCE)
    public static void apresLance(ServerLevel monde) {
        apres(monde);
    }

    /** Sans l'estimation du sol, une section sans chunk est pleine à toute hauteur (R-640). */
    @BeforeBatch(batch = LOT_PEDALE)
    public static void avantPedale(ServerLevel monde) {
        avant(monde);
        estimationAvant = TrajectoryRuntime.current().unloaded().estimateGround(false);
    }

    @AfterBatch(batch = LOT_PEDALE)
    public static void apresPedale(ServerLevel monde) {
        TrajectoryRuntime.current().unloaded().estimateGround(estimationAvant);
        apres(monde);
    }

    @AfterBatch(batch = LOT)
    public static void apres(ServerLevel monde) {
        TrajectoireGameTests.FilsOccupes.rendre();
        RythmeDeTest.rendre();
        PlayerList joueurs = monde.getServer().getPlayerList();
        joueurs.setViewDistance(vueAvant);
        joueurs.setSimulationDistance(simulationAvant);
        JoueurSimule.quitterLesRestants();
    }

    /**
     * T-1198 : un véhicule piloté traverse des chunks complets dont les entités ne tournent pas — leurs voisins ne sont pas
     * générés, les fils du serveur étant tenus — : son conducteur reste à son siège et son client garde l'engin. Les fils
     * rendus, la zone qui tourne, qui se tient autour du joueur, rejoint le véhicule. Rouge avant R-649 : le joueur restait à
     * huit blocs du départ, son client perdait l'engin à 80 blocs, le corps s'endormait à 128, et rien ne repartait.
     */
    @GameTest(template = "test/plancher", batch = LOT, timeoutTicks = 1200)
    public static void leConducteurSuitHorsDeLaZoneQuiTourne(GameTestHelper helper) {
        ServerLevel monde = helper.getLevel();
        ChunkPos base = new ChunkPos(DEPART_X >> 4, DEPART_Z >> 4);
        JoueurSimule[] pilote = new JoueurSimule[1];
        AxionEntity[] vehicule = new AxionEntity[1];
        double[] ecartMax = new double[1];
        int[] horsZone = new int[1];
        int[] sansPose = new int[1];
        helper.startSequence()
                .thenExecute(() -> pilote[0] = JoueurSimule.rejoindre(monde, "suivi_du_vol",
                        new Vec3(DEPART_X, HAUTEUR, DEPART_Z)))
                .thenWaitUntil(() -> {
                    couloir(monde, base);
                    pilote[0].tick();
                    pilote[0].joueur().teleportTo(monde, DEPART_X, HAUTEUR, DEPART_Z, 0f, 0f);
                    helper.assertTrue(monde.isPositionEntityTicking(base.getWorldPosition()), "le départ tourne");
                    for (int x = 0; x <= LONGUEUR; x++) {
                        helper.assertTrue(monde.getChunkSource().getChunkNow(base.x + x, base.z) != null
                                && monde.areEntitiesLoaded(ChunkPos.asLong(base.x + x, base.z)), "prêt : " + x);
                    }
                })
                .thenExecute(() -> {
                    vehicule[0] = AssembliesDeTest.poser(monde, VEHICULE, new Vec3(DEPART_X, HAUTEUR, DEPART_Z),
                            new float[] {0f, 0f, 0f, 1f});
                    TrajectoireGameTests.FilsOccupes.prendre();
                })
                .thenWaitUntil(() -> {
                    couloir(monde, base);
                    client(pilote[0]);
                    helper.assertTrue(vehicule[0].hasPhysicalBounds() && TrajectoireGameTests.FilsOccupes.tenus()
                            && pilote[0].pose(vehicule[0].getId()) != null, "simulé, vu du client, fils tenus");
                })
                .thenExecute(() -> helper.assertTrue(vehicule[0].sit(pilote[0].joueur(), 0), "assis au volant"))
                .thenWaitUntil(() -> {
                    couloir(monde, base);
                    ForgeAxionApi.view(vehicule[0]).setLinearVelocity(new Vec3(VITESSE, 0, 0));
                    client(pilote[0]);
                    double ecart = pilote[0].joueur().position().distanceTo(vehicule[0].position());
                    ecartMax[0] = Math.max(ecartMax[0], ecart);
                    horsZone[0] += monde.isPositionEntityTicking(vehicule[0].blockPosition()) ? 0 : 1;
                    sansPose[0] += pilote[0].pose(vehicule[0].getId()) == null ? 1 : 0;
                    helper.assertTrue(vehicule[0].getX() - DEPART_X >= DISTANCE, "en vol : à "
                            + (vehicule[0].getX() - DEPART_X) + " blocs, " + vehicule[0].currentVelocity(false)
                            + " ; joueur à " + ecart + " de lui");
                })
                .thenExecute(() -> {
                    // Hors de la zone la plupart du vol, sinon l'essai ne juge rien.
                    helper.assertTrue(horsZone[0] > 100, "ticks hors de la zone qui tourne : " + horsZone[0]);
                    helper.assertTrue(ecartMax[0] < 8.0, "le conducteur reste à son siège : à " + ecartMax[0]);
                    helper.assertTrue(sansPose[0] == 0, "le client a perdu l'engin pendant " + sansPose[0] + " ticks");
                    TrajectoireGameTests.FilsOccupes.rendre();
                })
                .thenWaitUntil(() -> {
                    couloir(monde, base);
                    ForgeAxionApi.view(vehicule[0]).setLinearVelocity(Vec3.ZERO);
                    client(pilote[0]);
                    helper.assertTrue(monde.isPositionEntityTicking(vehicule[0].blockPosition()),
                            "la zone qui tourne rejoint le véhicule");
                })
                .thenExecute(() -> {
                    helper.assertTrue(pilote[0].joueur().getVehicle() == vehicule[0], "toujours à bord");
                    vehicule[0].discard();
                    pilote[0].quitter();
                })
                .thenSucceed();
    }

    /**
     * T-1199 : lancé d'un seul coup, très haut, vers un chunk que rien ne peut encore charger — vide par le vol sans terrain, donc sans
     * mur pour R-648 —, un véhicule piloté est tenu avant d'y entrer : le monde le suit toujours, son conducteur reste à
     * bord. Le chunk prêt, il reprend la vitesse qu'il avait, sans que personne ne la lui redonne. Rouge avant R-649 : il
     * entrait dans le chunk, Minecraft ne le suivait plus et son corps était retiré.
     */
    @GameTest(template = "test/plancher", batch = LOT_LANCE, timeoutTicks = 1200)
    public static void ilAttendLeChunkQuiNeLeSuivraitPas(GameTestHelper helper) {
        attendre(helper, "attente_lancee", 64_008, false);
    }

    /**
     * T-1200 : le même vol, une section sans chunk étant pleine (R-640) et le conducteur gardant la pédale : R-648 l'arrête un tick,
     * et R-649 le tient, sans quoi il entrerait par à-coups dans le chunk qui ne le suit pas. Le chunk prêt, sa pédale le relance.
     */
    @GameTest(template = "test/plancher", batch = LOT_PEDALE, timeoutTicks = 1200)
    public static void laPedaleNeLePoussePasDansLeChunk(GameTestHelper helper) {
        attendre(helper, "attente_pedale", 68_008, true);
    }

    @BeforeBatch(batch = LOT_ENVOI)
    public static void avantEnvoi(ServerLevel monde) {
        avant(monde);
    }

    @BeforeBatch(batch = LOT_VITE)
    public static void avantVite(ServerLevel monde) {
        avant(monde);
    }

    @AfterBatch(batch = LOT_VITE)
    public static void apresVite(ServerLevel monde) {
        apres(monde);
    }

    @AfterBatch(batch = LOT_ENVOI)
    public static void apresEnvoi(ServerLevel monde) {
        apres(monde);
    }

    /**
     * T-1237 : devant un véhicule qui porte un joueur, une colonne de la trajectoire est prête à partir vers son client avant
     * même d'entrer dans sa vue, là où aucun billet de joueur ne l'a encore demandée, et rien n'y tourne pour autant
     * (R-646, CAP-107). Et la vue du joueur suit l'engin sans un seul paquet de son client, qui n'en envoie plus dès que le
     * chunk sous lui lui manque. Rouge sans l'un ou l'autre : la colonne restait au niveau d'un chunk complet, que Minecraft
     * n'envoie pas, et la vue restait au départ.
     */
    @GameTest(template = "test/plancher", batch = LOT_ENVOI, timeoutTicks = 1200)
    public static void leChunkEstPretAPartirAvantLaVue(GameTestHelper helper) {
        ServerLevel monde = helper.getLevel();
        int departZ = 72_008;
        JoueurSimule[] pilote = new JoueurSimule[1];
        AxionEntity[] vehicule = new AxionEntity[1];
        int[] pretes = new int[1];
        int[] tournent = new int[1];
        int[] retard = new int[1];
        helper.startSequence()
                .thenExecute(() -> pilote[0] = JoueurSimule.rejoindre(monde, "chunk_pret",
                        new Vec3(DEPART_X, HAUTEUR, departZ)))
                .thenWaitUntil(() -> {
                    pilote[0].tick();
                    pilote[0].joueur().teleportTo(monde, DEPART_X, HAUTEUR, departZ, 0f, 0f);
                    helper.assertTrue(monde.isPositionEntityTicking(new ChunkPos(DEPART_X >> 4, departZ >> 4)
                            .getWorldPosition()), "le départ tourne");
                })
                .thenExecute(() -> vehicule[0] = AssembliesDeTest.poser(monde, VEHICULE,
                        new Vec3(DEPART_X, HAUTEUR, departZ), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> helper.assertTrue(vehicule[0].hasPhysicalBounds(), "simulé"))
                .thenExecute(() -> helper.assertTrue(vehicule[0].sit(pilote[0].joueur(), 0), "assis au volant"))
                .thenWaitUntil(() -> {
                    ForgeAxionApi.view(vehicule[0]).setLinearVelocity(new Vec3(VITESSE, 0, 0));
                    pilote[0].tick();
                    ChunkPos joueur = pilote[0].joueur().chunkPosition();
                    retard[0] = Math.max(retard[0],
                            Math.abs(joueur.x - pilote[0].joueur().getLastSectionPos().x()));
                    // Au-delà de la vue (5) et du rang de voisins que son billet complète : seule la trajectoire y demande.
                    for (dev.axion.world.TrajectoryPlanner.Column colonne : TrajectoryRuntime.current().held()) {
                        long cle = ChunkPos.asLong(colonne.x(), colonne.z());
                        if (Math.abs(colonne.z() - joueur.z) <= 2 && colonne.x() > joueur.x + 8
                                && colonne.x() < joueur.x + LONGUEUR && SuiviDesChunks.pretAPartir(monde, cle)) {
                            pretes[0]++;
                            tournent[0] += monde.shouldTickBlocksAt(cle) ? 1 : 0;
                        }
                    }
                    helper.assertTrue(vehicule[0].getX() - DEPART_X > 160.0, "assez loin du départ : "
                            + (vehicule[0].getX() - DEPART_X) + " blocs");
                })
                .thenExecute(() -> {
                    vehicule[0].discard();
                    pilote[0].quitter();
                    helper.assertTrue(pretes[0] > 0, "des colonnes prêtes à partir avant la vue : " + pretes[0]);
                    helper.assertTrue(tournent[0] == 0, "aucune ne fait tourner ses blocs : " + tournent[0]);
                    helper.assertTrue(retard[0] <= 1, "la vue suit l'engin sans paquet : " + retard[0] + " chunks de retard");
                })
                .thenSucceed();
    }

    /**
     * T-1238 : sur un terrain complet, un véhicule piloté qui change de chunk presque à chaque tick tourne à chaque tick, et
     * applique donc chaque entrée de son conducteur au tick où elle l'attend (R-646, CAP-107). Rouge sans la promotion d'avance :
     * Minecraft ne promeut un chunk au niveau de ses entités qu'au moins un tick après la demande, l'engin n'y tournait pas à
     * son arrivée, et les entrées gonflaient la file du siège jusqu'à couper la prédiction par sa latence.
     */
    @GameTest(template = "test/plancher", batch = LOT_VITE, timeoutTicks = 2400)
    public static void lEnginTourneAChaqueTickATresGrandeVitesse(GameTestHelper helper) {
        ServerLevel monde = helper.getLevel();
        int departZ = 76_008;
        ChunkPos base = new ChunkPos(DEPART_X >> 4, departZ >> 4);
        JoueurSimule[] pilote = new JoueurSimule[1];
        AxionEntity[] vehicule = new AxionEntity[1];
        int[] retard = new int[1];
        double[] auPlus = new double[1];
        helper.startSequence()
                .thenExecute(() -> pilote[0] = JoueurSimule.rejoindre(monde, "vite",
                        new Vec3(DEPART_X, HAUTEUR, departZ)))
                .thenWaitUntil(() -> {
                    largeCouloir(monde, base);
                    pilote[0].tick();
                    pilote[0].joueur().teleportTo(monde, DEPART_X, HAUTEUR, departZ, 0f, 0f);
                    helper.assertTrue(monde.isPositionEntityTicking(base.getWorldPosition()), "le départ tourne");
                    for (int x = 0; x <= LONGUEUR; x++) {
                        for (int z = -2; z <= 2; z++) {
                            helper.assertTrue(monde.getChunkSource().getChunkNow(base.x + x, base.z + z) != null,
                                    "complet : " + x + ", " + z);
                        }
                    }
                })
                .thenExecute(() -> vehicule[0] = AssembliesDeTest.poser(monde, VEHICULE,
                        new Vec3(DEPART_X, HAUTEUR, departZ), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> {
                    largeCouloir(monde, base);
                    client(pilote[0]);
                    helper.assertTrue(vehicule[0].hasPhysicalBounds(), "simulé");
                })
                .thenExecute(() -> {
                    helper.assertTrue(vehicule[0].sit(pilote[0].joueur(), 0), "assis au volant");
                    retard[0] = monde.getServer().getTickCount() - vehicule[0].tickCount;
                })
                .thenWaitUntil(() -> {
                    largeCouloir(monde, base);
                    client(pilote[0]);
                    // Il accélère, comme un engin : la trajectoire se prédit de sa vitesse, qu'un saut d'un tick ne lui montre pas.
                    double vitesse = Math.min(TRES_VITE, vehicule[0].currentVelocity(false).x + 10.0);
                    auPlus[0] = Math.max(auPlus[0], vehicule[0].currentVelocity(false).x);
                    ForgeAxionApi.view(vehicule[0]).setLinearVelocity(new Vec3(vitesse, 0, 0));
                    helper.assertTrue(vehicule[0].getX() - DEPART_X > (LONGUEUR - 6) * 16.0, "en vol : à "
                            + (vehicule[0].getX() - DEPART_X) + " blocs");
                })
                .thenExecute(() -> {
                    int manques = monde.getServer().getTickCount() - vehicule[0].tickCount - retard[0];
                    vehicule[0].discard();
                    pilote[0].quitter();
                    helper.assertTrue(auPlus[0] > 0.9 * TRES_VITE, "vite : au plus " + auPlus[0] + " m/s");
                    helper.assertTrue(manques == 0, "ticks où l'engin n'a pas tourné : " + manques);
                })
                .thenSucceed();
    }

    private static void largeCouloir(ServerLevel monde, ChunkPos base) {
        for (int x = -2; x <= LONGUEUR + 2; x++) {
            for (int z = -3; z <= 3; z++) {
                ChunkPos pos = new ChunkPos(base.x + x, base.z + z);
                monde.getChunkSource().addRegionTicket(COULOIR, pos, 0, pos);
            }
        }
    }

    private static void attendre(GameTestHelper helper, String nom, int departZ, boolean pedale) {
        long[] arrets = new long[1];
        ServerLevel monde = helper.getLevel();
        ChunkPos base = new ChunkPos(DEPART_X >> 4, departZ >> 4);
        JoueurSimule[] pilote = new JoueurSimule[1];
        AxionEntity[] vehicule = new AxionEntity[1];
        double[] tenuA = new double[1];
        int[] tenu = new int[1];
        helper.startSequence()
                .thenExecute(() -> pilote[0] = JoueurSimule.rejoindre(monde, nom,
                        new Vec3(DEPART_X, TRES_HAUT, departZ)))
                .thenWaitUntil(() -> {
                    pilote[0].tick();
                    pilote[0].joueur().teleportTo(monde, DEPART_X, TRES_HAUT, departZ, 0f, 0f);
                    for (int x = 0; x <= 3; x++) {
                        helper.assertTrue(suit(monde, base.x + x, base.z), "prêt : " + x);
                    }
                    helper.assertTrue(monde.isPositionEntityTicking(base.getWorldPosition()), "le départ tourne");
                })
                .thenExecute(() -> {
                    vehicule[0] = AssembliesDeTest.poser(monde, VEHICULE, new Vec3(DEPART_X, TRES_HAUT, departZ),
                            new float[] {0f, 0f, 0f, 1f});
                    TrajectoireGameTests.FilsOccupes.prendre();
                })
                .thenWaitUntil(() -> {
                    client(pilote[0]);
                    helper.assertTrue(vehicule[0].hasPhysicalBounds() && TrajectoireGameTests.FilsOccupes.tenus(),
                            "simulé, fils tenus");
                })
                .thenExecute(() -> {
                    helper.assertTrue(vehicule[0].sit(pilote[0].joueur(), 0), "assis au volant");
                    ForgeAxionApi.view(vehicule[0]).setLinearVelocity(new Vec3(VITESSE, 0, 0));
                })
                .thenWaitUntil(() -> {
                    client(pilote[0]);
                    appuyer(vehicule[0], pedale, arrets);
                    boolean suivi = monde.getEntity(vehicule[0].getUUID()) == vehicule[0];
                    boolean devant = suit(monde, vehicule[0].chunkPosition().x + 1, base.z);
                    boolean arrete = vehicule[0].getX() - DEPART_X > 16 && !devant
                            && vehicule[0].currentVelocity(false).length() < 1.0;
                    tenu[0] = suivi && arrete ? tenu[0] + 1 : 0;
                    helper.assertTrue(tenu[0] >= 40, "tenu depuis " + tenu[0] + " ticks, à "
                            + (vehicule[0].getX() - DEPART_X) + " blocs ; suivi : " + suivi + ", chunk devant prêt : "
                            + devant + ", vitesse " + vehicule[0].currentVelocity(false) + ", retiré : "
                            + vehicule[0].getRemovalReason());
                })
                .thenExecute(() -> {
                    helper.assertTrue(pilote[0].joueur().getVehicle() == vehicule[0], "son conducteur reste à bord");
                    tenuA[0] = vehicule[0].getX();
                    TrajectoireGameTests.FilsOccupes.rendre();
                })
                .thenWaitUntil(() -> {
                    client(pilote[0]);
                    appuyer(vehicule[0], pedale, arrets);
                    helper.assertTrue(vehicule[0].getX() > tenuA[0] + 32
                                    && vehicule[0].currentVelocity(false).x > 0.8 * VITESSE,
                            "il reprend sa vitesse : à " + (vehicule[0].getX() - tenuA[0]) + " blocs de l'attente, "
                                    + vehicule[0].currentVelocity(false));
                })
                .thenExecute(() -> {
                    helper.assertTrue(pilote[0].joueur().getVehicle() == vehicule[0], "toujours à bord");
                    vehicule[0].discard();
                    pilote[0].quitter();
                })
                .thenSucceed();
    }

    /**
     * T-1205 : un véhicule hors de la zone qui tourne emmène aussi un joueur factice (le pilote automatique d'un mod, un
     * {@code FakePlayer} de Forge). Les chunks ne suivent pas ce joueur : le leur faire relire levait une exception qui
     * coupait, pour tout le serveur, l'application des poses de ce tick.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void t1205_UnJoueurFacticeEstEmmeneSansChunksASuivre(GameTestHelper helper) {
        Vec3 depart = new Vec3(4.0, 2.05, 4.0);
        ObservateursDeTest.declarer(helper, depart);
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule", depart, new float[] {0f, 0f, 0f, 1f});
        net.minecraft.server.level.ServerPlayer factice = net.minecraftforge.common.util.FakePlayerFactory.get(
                helper.getLevel(), new com.mojang.authlib.GameProfile(java.util.UUID.nameUUIDFromBytes(
                        "axion-factice".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "factice"));
        factice.stopRiding();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.simulated(), "le véhicule est simulé"))
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.sit(factice, 0), "le joueur factice est au volant");
                    factice.setPos(vehicule.position().add(64.0, 0.0, 0.0));
                    // Sa dernière section connue est là où aucun joueur n'est suivi, comme pour un joueur factice neuf.
                    net.minecraft.core.SectionPos ailleurs = net.minecraft.core.SectionPos.of(4000, 0, 4000);
                    factice.setLastSectionPos(ailleurs);
                    // Deux poses du natif sans tick de l'entité entre elles : la seconde pose les passagers elle-même.
                    vehicule.carryPassengersWithoutTick();
                    vehicule.carryPassengersWithoutTick();
                    double ecart = factice.position().distanceTo(vehicule.position());
                    helper.assertTrue(ecart < 3.0, "emmené à son siège : à " + ecart + " blocs");
                    helper.assertTrue(factice.getLastSectionPos().equals(ailleurs),
                            "les chunks ne se mettent pas à le suivre : " + factice.getLastSectionPos());
                    factice.stopRiding();
                    vehicule.discard();
                })
                .thenSucceed();
    }

    /**
     * La pédale tenue : la vitesse voulue à chaque tick, sauf celui où une garde vient de l'arrêter — une pédale est une force, elle
     * ne remplace pas une vitesse imposée dans le même pas.
     */
    private static void appuyer(AxionEntity vehicule, boolean pedale, long[] arrets) {
        long vus = arrets("unready_stops") + arrets("follow_hold_ticks");
        if (pedale && vus == arrets[0]) {
            ForgeAxionApi.view(vehicule).setLinearVelocity(new Vec3(VITESSE, 0, 0));
        }
        arrets[0] = vus;
    }

    private static long arrets(String nom) {
        return dev.axion.diag.JavaMetrics.GLOBAL.counter(dev.axion.diag.TrajectoryMetrics.PREFIX + nom, "count").value();
    }

    /** {@return vrai si le monde suit une entité dans ce chunk} */
    private static boolean suit(ServerLevel monde, int x, int z) {
        return monde.getChunkSource().getChunkNow(x, z) != null && monde.areEntitiesLoaded(ChunkPos.asLong(x, z));
    }

    /** Les chunks complets du couloir, trois de front : aucun n'a ses voisins, aucun ne fait donc tourner ses entités. */
    private static void couloir(ServerLevel monde, ChunkPos base) {
        for (int x = 0; x <= LONGUEUR; x++) {
            for (int z = -1; z <= 1; z++) {
                ChunkPos pos = new ChunkPos(base.x + x, base.z + z);
                monde.getChunkSource().addRegionTicket(COULOIR, pos, 0, pos);
            }
        }
    }

    /**
     * Ce que fait au serveur le paquet de regard d'un client passager, à chaque tick ({@code handleMovePlayer}) : il ne bouge pas le
     * joueur, il fait relire sa place aux chunks.
     */
    private static void client(JoueurSimule pilote) {
        pilote.tick();
        pilote.joueur().serverLevel().getChunkSource().move(pilote.joueur());
    }
}
