package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.world.TrajectoryPlanner.Column;
import dev.axion.world.TrajectoryPlanner.Course;
import dev.axion.world.TrajectoryPlanner.Limits;
import dev.axion.world.TrajectoryPlanner.Plan;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** T-463 : le planificateur de trajectoire d'un véhicule piloté (ADR-212 D2, D3). */
class TrajectoryPlannerTest {

    private static final long MONDE = 1L;

    private static final Limits LARGE = new Limits(10.0, 1000, 10000, 1000);

    private static final Predicate<Column> AUCUN = colonne -> false;

    private static Course course(double x, double z, double vx, double vz, double lacet) {
        return new Course(MONDE, x, z, vx, vz, lacet, 1.0);
    }

    private static Column colonne(int x, int z) {
        return new Column(MONDE, x, z);
    }

    private static List<Column> tenues(Limits limites, Course... courses) {
        return new TrajectoryPlanner().plan(List.of(courses), limites, 0, 0, AUCUN).hold();
    }

    /** À l'arrêt, seules les colonnes que l'emprise, marge comprise, touche déjà. */
    @Test
    void aLArretSeulementLEmprise() {
        List<Column> colonnes = tenues(LARGE, course(8, 8, 0, 0, 0));
        assertEquals(List.of(colonne(-1, -1), colonne(-1, 0), colonne(-1, 1), colonne(0, -1), colonne(0, 0),
                colonne(0, 1), colonne(1, -1), colonne(1, 0), colonne(1, 1)), colonnes);
    }

    /** En ligne droite : le couloir jusqu'à l'horizon, les plus proches d'abord, rien derrière. */
    @Test
    void enLigneDroiteLesPlusProchesDAbord() {
        // 32 m/s vers l'est pendant 10 s : 320 blocs, donc jusqu'à la colonne (8 + 320 + 9) / 16 = 21.
        List<Column> colonnes = tenues(LARGE, course(8, 8, 32, 0, 0));
        assertTrue(colonnes.contains(colonne(21, 0)), "le bout de l'horizon");
        assertFalse(colonnes.contains(colonne(22, 0)), "rien au-delà de l'horizon");
        assertFalse(colonnes.contains(colonne(-2, 0)), "rien derrière");
        assertFalse(colonnes.contains(colonne(10, 2)), "le couloir reste étroit");
        for (int i = 1; i < colonnes.size(); i++) {
            assertTrue(colonnes.get(i - 1).x() <= colonnes.get(i).x(), "ordre d'arrivée : " + colonnes);
        }
    }

    /**
     * Un taux de lacet constant décrit un arc : à +y, l'est tourne vers le nord (ω × v). Un quart de tour de rayon
     * 160 blocs finit 160 blocs à l'est et 160 au nord, sans passer par le bout de la tangente.
     */
    @Test
    void unTauxDeLacetCourbeLeCouloir() {
        double omega = Math.PI / 20.0;
        double vitesse = 160.0 * omega;
        List<Column> colonnes = tenues(LARGE, course(8, 8, vitesse, 0, omega));
        assertTrue(colonnes.contains(colonne(10, -10)), "le bout de l'arc : " + colonnes);
        assertFalse(colonnes.contains(colonne(16, 0)), "pas la ligne droite : " + colonnes);
        List<Column> droite = tenues(LARGE, course(8, 8, vitesse, 0, -omega));
        assertTrue(droite.contains(colonne(10, 10)), "l'autre sens tourne vers le sud : " + droite);
    }

    /** La borne par véhicule laisse les colonnes les plus lointaines, jamais les plus proches. */
    @Test
    void laBorneParVehiculeGardeLesPlusProches() {
        List<Column> tout = tenues(LARGE, course(8, 8, 32, 0, 0));
        List<Column> borne = tenues(new Limits(10.0, 12, 10000, 1000), course(8, 8, 32, 0, 0));
        assertEquals(tout.subList(0, 12), borne);
    }

    /** La borne par dimension s'applique à l'ensemble des véhicules, par temps d'arrivée ; une dimension à part. */
    @Test
    void laBorneParDimensionSeulePourSaDimension() {
        Course rapide = course(8, 8, 32, 0, 0);
        Course loin = course(8 + 16000, 8, 32, 0, 0);
        Course ailleurs = new Course(2L, 8, 8, 32, 0, 0, 1.0);
        List<Column> colonnes = tenues(new Limits(10.0, 1000, 20, 1000), rapide, loin, ailleurs);
        List<Column> monde = colonnes.stream().filter(c -> c.dimension() == MONDE).toList();
        assertEquals(20, monde.size());
        assertEquals(20, colonnes.stream().filter(c -> c.dimension() == 2L).count());
        assertTrue(monde.stream().anyMatch(c -> c.x() < 4), "les deux véhicules sont servis : " + monde);
        assertTrue(monde.stream().anyMatch(c -> c.x() > 900), "les deux véhicules sont servis : " + monde);
        assertFalse(monde.stream().anyMatch(c -> c.x() > 4 && c.x() < 900), "les lointaines sont laissées : " + monde);
    }

    /** Deux véhicules sur la même colonne ne la tiennent qu'une fois. */
    @Test
    void sansDoublon() {
        List<Column> colonnes = tenues(LARGE, course(8, 8, 0, 0, 0), course(9, 9, 0, 0, 0));
        assertEquals(9, colonnes.size());
    }

    /** Les nouvelles demandes d'un tick sont bornées, les plus proches d'abord ; les tenues se renouvellent. */
    @Test
    void lesNouvellesDemandesSontBorneesParTick() {
        TrajectoryPlanner planner = new TrajectoryPlanner();
        Limits limites = new Limits(10.0, 1000, 10000, 4);
        List<Column> tout = tenues(LARGE, course(8, 8, 32, 0, 0));
        Plan premier = planner.plan(List.of(course(8, 8, 32, 0, 0)), limites, 0, 0, AUCUN);
        assertEquals(tout.subList(0, 4), premier.hold());
        assertEquals(4, premier.requested());
        assertEquals(tout.size() - 4, premier.deferred());
        Plan second = planner.plan(List.of(course(8, 8, 32, 0, 0)), limites, 0, 1, AUCUN);
        assertEquals(tout.subList(0, 8), second.hold());
        assertEquals(4, second.requested());
    }

    /**
     * Les colonnes demandées et pas encore là sont bornées par dimension, les plus proches d'abord : Minecraft génère
     * au même rang tout ce qui est demandé au même niveau, et une longue file retarde celles que le véhicule va
     * atteindre (T-463, ADR-212, amendement A184). Les colonnes prêtes ne comptent pas ; une colonne arrivée libère sa place pour la suivante.
     */
    @Test
    void lesColonnesEnAttenteSontBorneesLesPlusProchesDAbord() {
        TrajectoryPlanner planner = new TrajectoryPlanner();
        Limits limites = new Limits(10.0, 1000, 10000, 1000, 6);
        List<Column> tout = tenues(LARGE, course(8, 8, 32, 0, 0));
        Plan premier = planner.plan(List.of(course(8, 8, 32, 0, 0)), limites, 0, 0, AUCUN);
        assertEquals(tout.subList(0, 6), premier.hold());
        assertEquals(6, premier.requested());
        assertEquals(tout.size() - 6, premier.deferred());
        Plan second = planner.plan(List.of(course(8, 8, 32, 0, 0)), limites, 0, 1, AUCUN);
        assertEquals(tout.subList(0, 6), second.hold(), "rien de neuf tant que les six attendent");
        assertEquals(0, second.requested());

        java.util.Set<Column> arrivees = new java.util.HashSet<>(tout.subList(0, 3));
        Plan troisieme = planner.plan(List.of(course(8, 8, 32, 0, 0)), limites, 0, 2, arrivees::contains);
        assertEquals(tout.subList(0, 9), troisieme.hold(), "trois arrivées, trois places");
        assertEquals(3, troisieme.requested());

        Plan pret = new TrajectoryPlanner().plan(List.of(course(8, 8, 32, 0, 0)), limites, 0, 0, colonne -> true);
        assertEquals(tout, pret.hold(), "des colonnes prêtes ne comptent pas");
    }

    /** La borne des colonnes en attente vaut pour chaque dimension, et une course qui tourne lâche les plus lointaines. */
    @Test
    void laBorneDesColonnesEnAttenteParDimension() {
        Limits limites = new Limits(10.0, 1000, 10000, 1000, 4);
        Course ici = course(8, 8, 32, 0, 0);
        Course ailleurs = new Course(2L, 8, 8, 32, 0, 0, 1.0);
        List<Column> deux = new TrajectoryPlanner().plan(List.of(ici, ailleurs), limites, 0, 0, AUCUN).hold();
        assertEquals(4, deux.stream().filter(c -> c.dimension() == MONDE).count());
        assertEquals(4, deux.stream().filter(c -> c.dimension() == 2L).count());

        TrajectoryPlanner planner = new TrajectoryPlanner();
        planner.plan(List.of(course(8, 8, 32, 0, 0)), limites, 0, 0, AUCUN);
        Course demiTour = course(8, 8, -32, 0, 0);
        List<Column> apres = planner.plan(List.of(demiTour), limites, 0, 1, AUCUN).hold();
        assertEquals(tenues(LARGE, demiTour).subList(0, 4), apres, "les plus proches de la nouvelle course");
    }

    /** Une colonne qui n'est plus voulue n'est plus tenue, et revient comme une demande neuve. */
    @Test
    void sansVehiculeRienNEstTenu() {
        TrajectoryPlanner planner = new TrajectoryPlanner();
        planner.plan(List.of(course(8, 8, 0, 0, 0)), LARGE, 0, 0, AUCUN);
        assertEquals(List.of(), planner.plan(List.of(), LARGE, 0, 1, AUCUN).hold());
        assertEquals(9, planner.plan(List.of(course(8, 8, 0, 0, 0)), LARGE, 0, 2, AUCUN).requested());
    }

    /** {@code 0} à l'une des bornes coupe le chargement (ADR-212 D3). */
    @Test
    void zeroCoupe() {
        for (Limits coupe : List.of(new Limits(0.0, 64, 256, 4), new Limits(10.0, 0, 256, 4),
                new Limits(10.0, 64, 0, 4), new Limits(10.0, 64, 256, 0), new Limits(10.0, 64, 256, 4, 0))) {
            assertEquals(List.of(), tenues(coupe, course(8, 8, 32, 0, 0)), coupe.toString());
        }
    }

    /** Aux paliers de FM-21, l'horizon et les demandes se réduisent sans jamais couper (ADR-212 D3). */
    @Test
    void lesPaliersReduisentSansCouper() {
        Limits nominal = new Limits(8.0, 64, 256, 8);
        assertEquals(nominal, nominal.degraded(0));
        assertEquals(new Limits(6.0, 64, 256, 6), nominal.degraded(1));
        assertEquals(new Limits(4.0, 64, 256, 4), nominal.degraded(2));
        assertEquals(new Limits(3.0, 64, 256, 3), nominal.degraded(3));
        assertEquals(new Limits(2.0, 64, 256, 2), nominal.degraded(4));
        assertEquals(1, new Limits(8.0, 64, 256, 1).degraded(4).requestsPerTick(), "jamais coupé par un palier");
        assertEquals(0, new Limits(8.0, 64, 256, 0).degraded(4).requestsPerTick(), "coupé reste coupé");
        assertEquals(12, new Limits(8.0, 64, 256, 8, 12).degraded(4).pendingPerDimension(),
                "un palier réduit les demandes par tick, pas la file qui ordonne la génération");

        Plan safe = new TrajectoryPlanner().plan(List.of(course(8, 8, 32, 0, 0)), nominal, 4, 0, AUCUN);
        assertEquals(2.0, safe.limits().horizonSeconds());
        assertEquals(2, safe.hold().size());
    }

    /** La latence demande → prêt se mesure pour les seules colonnes qui n'étaient pas là à la demande. */
    @Test
    void laLatenceDeLaDemandeAuPret() {
        TrajectoryPlanner planner = new TrajectoryPlanner();
        List<Course> arret = List.of(course(8, 8, 0, 0, 0));
        // Une colonne déjà là à la demande ne compte pas dans la latence.
        Plan premier = planner.plan(arret, LARGE, 0, 100, c -> c.equals(colonne(0, 0)));
        assertEquals(1, premier.ready());
        assertEquals(List.of(), premier.arrivals());
        Plan second = planner.plan(arret, LARGE, 0, 103, c -> c.x() <= 0);
        assertEquals(6, second.ready());
        assertEquals(List.of(3L, 3L, 3L, 3L, 3L), second.arrivals());
        Plan troisieme = planner.plan(arret, LARGE, 0, 110, c -> true);
        assertEquals(9, troisieme.ready());
        assertEquals(List.of(10L, 10L, 10L), troisieme.arrivals());
    }

    /** T-467 : le terrain de l'Overworld, sol estimé à 70 et marge 32 : vide à partir de 112 (ADR-212 D6). */
    private static final TrajectoryPlanner.Terrain PLAINE = (colonne, bas, haut) -> UnloadedSections.voidSpan(
            new UnloadedSections.Column(-4, 20, false, 70, 32), bas, haut);

    private static Course vol(double y, double vx, double vy) {
        return new Course(MONDE, 8, y, 8, vx, vy, 0, 0, 1.0, 1.0);
    }

    /** T-467 : très haut, aucune colonne n'est demandée ; le couloir compte sa marge verticale. */
    @Test
    void tresHautRienNEstDemande() {
        Plan haut = new TrajectoryPlanner().plan(List.of(vol(250, 32, 0)), LARGE, 0, 0, AUCUN, PLAINE);
        assertEquals(List.of(), haut.hold());
        assertTrue(haut.voided() > 0, "les colonnes laissées vides se comptent : " + haut.voided());
        // À 125, la marge de 8 blocs sous l'emprise (1 bloc) touche 116 : encore vide ; à 120, 111 : pleine.
        assertEquals(List.of(), new TrajectoryPlanner().plan(List.of(vol(125, 0, 0)), LARGE, 0, 0, AUCUN, PLAINE)
                .hold());
        assertEquals(9, new TrajectoryPlanner().plan(List.of(vol(120, 0, 0)), LARGE, 0, 0, AUCUN, PLAINE).hold()
                .size());
    }

    /** T-467 : à la descente, les colonnes où le couloir passe sous la marge sont demandées, les plus proches d'abord. */
    @Test
    void aLaDescenteLesDemandesReprennent() {
        // De 250, à -20 m/s : sous 121 (112 + 8 + 1) après 6,45 s, soit au-delà de 8 + 32 · 6,45 = 214 blocs.
        Plan descente = new TrajectoryPlanner().plan(List.of(vol(250, 32, -20)), LARGE, 0, 0, AUCUN, PLAINE);
        assertFalse(descente.hold().isEmpty(), "la descente demande le terrain d'arrivée");
        int premiere = descente.hold().get(0).x();
        assertTrue(premiere >= 12 && premiere <= 14, "les premières colonnes sont celles d'arrivée : " + descente.hold());
        assertFalse(descente.hold().contains(colonne(5, 0)), "pas celles du vol haut : " + descente.hold());
        assertTrue(descente.hold().contains(colonne(20, 0)), "jusqu'à l'horizon : " + descente.hold());
    }

    /** T-467 : les colonnes vides ne prennent pas la place des pleines dans la borne par véhicule. */
    @Test
    void lesColonnesVidesNeComptentPasDansLaBorne() {
        Plan borne = new TrajectoryPlanner().plan(List.of(vol(250, 32, -20)), new Limits(10.0, 6, 10000, 1000), 0, 0,
                AUCUN, PLAINE);
        assertEquals(6, borne.hold().size(), borne.hold().toString());
        assertTrue(borne.hold().stream().allMatch(c -> c.x() >= 12), borne.hold().toString());
    }

    /**
     * T-467 : un joueur à bord, rien ne se retire : Minecraft génère de toute façon le terrain sous lui, et le demander
     * d'avance le prépare (ADR-212 Q5, mesuré par MesureVol).
     */
    @Test
    void unJoueurABordNeRetireRien() {
        Course aBord = new Course(MONDE, 8, 250, 8, 32, 0, 0, 0, 1.0, 1.0, true);
        Plan plan = new TrajectoryPlanner().plan(List.of(aBord), LARGE, 0, 0, AUCUN, PLAINE);
        assertFalse(plan.hold().isEmpty());
        assertEquals(0, plan.voided());
    }

    /**
     * T-1214 : un engin que rien d'autre ne fait charger demande, même très haut, les colonnes où il sera, que Minecraft
     * doit avoir pour le suivre (R-649), et elles seules : la marge du couloir reste au vide (CAP-97, CAP-112).
     */
    @Test
    void unEnginSeulDemandeSaFileDeColonnesAuDessusDuVide() {
        Course seul = new Course(MONDE, 8, 250, 8, 32, 0, 0, 0, 1.0, 1.0, false, null, true);
        Plan plan = new TrajectoryPlanner().plan(List.of(seul), LARGE, 0, 0, AUCUN, PLAINE);
        assertEquals(java.util.stream.IntStream.rangeClosed(0, 20).mapToObj(x -> colonne(x, 0)).toList(), plan.hold());
        assertTrue(plan.voided() > 0, "la marge reste vide : " + plan.voided());
        // Sur une voie, de même.
        Course voie = new Course(MONDE, 8, 250, 8, 32, 0, 0, 0, 1.0, 1.0, false,
                new double[] {8, 250, 8, 400, 250, 8}, true);
        Plan surVoie = new TrajectoryPlanner().plan(List.of(voie), LARGE, 0, 0, AUCUN, PLAINE);
        assertTrue(surVoie.hold().contains(colonne(20, 0)) && surVoie.hold().stream().allMatch(c -> c.z() == 0),
                surVoie.hold().toString());
    }

    /** T-467 : une dimension déclarée sans terrain ne fait rien charger. */
    @Test
    void sansTerrainRienNEstDemande() {
        TrajectoryPlanner.Terrain vide = (colonne, bas, haut) -> true;
        assertEquals(List.of(), new TrajectoryPlanner().plan(List.of(vol(64, 32, 0)), LARGE, 0, 0, AUCUN, vide).hold());
    }

    /** Une valeur non finie du natif n'énumère rien de démesuré. */
    @Test
    void unEtatNonFiniNeCasseRien() {
        assertEquals(List.of(), tenues(LARGE, course(Double.NaN, 8, 0, 0, 0)));
        assertEquals(9, tenues(LARGE, course(8, 8, Double.NaN, 0, 0)).size());
        assertEquals(9, tenues(LARGE, course(8, 8, 0, 0, Double.POSITIVE_INFINITY)).size());
        assertEquals(64, tenues(new Limits(60.0, 64, 256, 1000), course(8, 8, 1e12, 0, 1e6)).size());
    }
}
