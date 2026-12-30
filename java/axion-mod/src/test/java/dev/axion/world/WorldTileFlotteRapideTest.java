package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.world.WorldTilePlanner.Footprint;
import dev.axion.world.WorldTilePlanner.SectionKey;
import dev.axion.world.WorldTilePlanner.TilePlan;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Dix avions qui roulent ensemble à 55 m/s : le planificateur des tuiles tient-il leur sol (C-38, ADR-197) ?
 *
 * <p>La mesure est un <b>dénombrement</b>, pas un chrono : à chaque tick, après le plan, combien d'avions touchent à la
 * position où le pas les porte une section dont la tuile n'est pas bâtie. Elle ne dépend d'aucune machine. Le natif ne
 * trouve alors aucun sol sous la roue : c'est la secousse vue au roulage, une roue à −0,15 m.
 */
final class WorldTileFlotteRapideTest {

    private static final double DT = 0.05;
    /** Le sol d'essai : la section y = 4 contient les roues, comme la plaine des GameTests. */
    private static final double SOL = 70.0;
    /** L'avion : 8 blocs de long, 10 d'envergure, 3 de haut. */
    private static final double[] DEMI = {4.0, 5.0};
    private static final double ECART_Z = 20.0;

    /** Le relevé d'un roulage. */
    record Bilan(
            int naissance,
            int ticksEnRetard,
            int avionsEnRetardAuPire,
            int attenteAuPire,
            int tuilesAuPire,
            int urgentesAuPire,
            double tuilesParTick) {}

    private static Footprint empreinte(double x, double z, double vitesse) {
        SectionKey abri =
                new SectionKey(
                        0L,
                        WorldTileGeometry.sectionOfBlock((int) Math.floor(x)),
                        WorldTileGeometry.sectionOfBlock((int) Math.floor(SOL)),
                        WorldTileGeometry.sectionOfBlock((int) Math.floor(z)));
        double[] boite = {x - DEMI[0], SOL, z - DEMI[1], x + DEMI[0], SOL + 3.0, z + DEMI[1]};
        return new Footprint(abri, boite, vitesse);
    }

    /** Ce que le pas du tick touchera : l'empreinte à la position suivante, la marge de {@code occupiedBy} retirée. */
    private static Footprint ceQueLePasToucheraEnTout(double x, double z) {
        Footprint plein = empreinte(x, z, 0.0);
        double[] b = plein.box();
        double marge = WorldTilePlanner.MARGIN_BLOCKS;
        double[] strict = {b[0] + marge, b[1] + marge, b[2] + marge, b[3] - marge, b[4] - marge, b[5] - marge};
        return new Footprint(plein.host(), strict, 0.0);
    }

    /**
     * Pose {@code avions} avions en rangée, attend que chacun naisse (R-644), puis les fait rouler à {@code vitesse} m/s
     * pendant {@code ticks} ticks.
     */
    static Bilan rouler(int budget, int avions, double vitesse, int ticks) {
        WorldTilePlanner planner = new WorldTilePlanner(3, budget);
        double[] x = new double[avions];
        double[] z = new double[avions];
        for (int i = 0; i < avions; i++) {
            x[i] = 8.0;
            z[i] = 8.0 + ECART_Z * i;
        }
        int naissance = 0;
        boolean tousNes = false;
        while (!tousNes) {
            planner.plan(corps(x, z, 0.0));
            tousNes = true;
            for (int i = 0; i < avions; i++) {
                tousNes &= planner.ready(empreinte(x[i], z[i], 0.0));
            }
            naissance++;
            if (naissance > 100_000) {
                throw new IllegalStateException("les tuiles n'arrivent jamais");
            }
        }
        int enRetard = 0;
        int avionsPire = 0;
        int attentePire = 0;
        int tuilesPire = 0;
        int urgentesPire = 0;
        long tuiles = 0;
        for (int tick = 0; tick < ticks; tick++) {
            TilePlan plan = planner.plan(corps(x, z, vitesse));
            tuiles += plan.toBuild().size();
            tuilesPire = Math.max(tuilesPire, plan.toBuild().size());
            urgentesPire = Math.max(urgentesPire, plan.urgent());
            assertTrue(plan.toBuild().size() <= Math.max(budget, plan.urgent()), "le reste de la file tient le budget");
            for (int i = 0; i < avions; i++) {
                x[i] += vitesse * DT;
            }
            int touches = 0;
            for (int i = 0; i < avions; i++) {
                if (!planner.ready(ceQueLePasToucheraEnTout(x[i], z[i]))) {
                    touches++;
                }
            }
            if (touches > 0) {
                enRetard++;
            }
            avionsPire = Math.max(avionsPire, touches);
            attentePire = Math.max(attentePire, planner.pendingCount());
        }
        return new Bilan(naissance, enRetard, avionsPire, attentePire, tuilesPire, urgentesPire, (double) tuiles / ticks);
    }

    private static List<Footprint> corps(double[] x, double[] z, double vitesse) {
        List<Footprint> corps = new ArrayList<>();
        for (int i = 0; i < x.length; i++) {
            corps.add(empreinte(x[i], z[i], vitesse));
        }
        return corps;
    }

    @Test
    void unAvionSeulRouleSurUnSolBatiAuBudgetParDefaut() {
        Bilan bilan = rouler(8, 1, 55.0, 200);
        assertEquals(0, bilan.ticksEnRetard(), bilan.toString());
    }

    @Test
    void dixAvionsDeFrontRoulentSurUnSolBatiAuBudgetParDefaut() {
        // Dix avions de front franchissent ensemble chaque frontière de section : leurs sections occupées, neuves au même
        // tick, dépassaient les huit tuiles du tick (61 ticks sur 200 sans sol sous au moins un avion). Ce qu'occupe un
        // corps en mouvement n'est plus rationné : aucun pas ne les porte sur un sol absent.
        Bilan bilan = rouler(8, 10, 55.0, 200);
        assertEquals(0, bilan.ticksEnRetard(), bilan.toString());
    }

    @Test
    void dixAvionsAuxVitessesLesPlusHautesDuMoteurRoulentSurUnSolBati() {
        for (double vitesse : new double[] {30.0, 100.0, 250.0}) {
            for (int avions : new int[] {1, 10}) {
                Bilan bilan = rouler(8, avions, vitesse, 200);
                assertEquals(0, bilan.ticksEnRetard(), avions + " avions à " + vitesse + " m/s : " + bilan);
            }
        }
    }

    @Test
    void lesCorpsAuReposGardentLeBudgetDeLaFile() {
        // R-644 : cent corps posés d'un coup, aucun en mouvement, ne bâtissent pas plus de `tiles_per_tick` tuiles par tick.
        WorldTilePlanner planner = new WorldTilePlanner(3, 8);
        List<Footprint> corps = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            corps.add(Footprint.at(new SectionKey(0L, 3 * i, 4, 0)));
        }
        for (int tick = 0; tick < 50; tick++) {
            assertTrue(planner.plan(corps).toBuild().size() <= 8, "tick " + tick);
        }
    }

    @Test
    void ceQuOccupentLesCorpsEnMouvementNeSeRationnePasMaisSeBorne() {
        // Dix corps en mouvement, aucune tuile bâtie : leurs urgences passent les huit tuiles du tick, sans dépasser le
        // voisinage de chacun ((2 × 3 + 1)³ sections au plus), et ne laissent rien au reste de la file.
        WorldTilePlanner planner = new WorldTilePlanner(3, 8);
        List<Footprint> corps = corps(
                new double[] {8, 8, 8, 8, 8, 8, 8, 8, 8, 8},
                new double[] {8, 28, 48, 68, 88, 108, 128, 148, 168, 188},
                55.0);
        TilePlan plan = planner.plan(corps);
        assertTrue(plan.urgent() > 8, "les urgences de dix corps ne tiennent pas dans huit tuiles : " + plan.urgent());
        assertTrue(plan.urgent() <= 10 * 343, "bornées par le voisinage de chaque corps : " + plan.urgent());
        assertEquals(plan.urgent(), plan.toBuild().size(), "le reste de la file attend : les urgences ont pris le tick");
    }

    @Test
    void uneVitesseNonFinieNeFaitPasUnCorpsEnMouvement() {
        // La vitesse vient du natif : infinie ou non numérique, elle ne donne pas à un corps un budget que sa physique n'a
        // pas demandé. Dix corps ainsi, aucun sol bâti : la file garde ses quatre tuiles par tick.
        WorldTilePlanner planner = new WorldTilePlanner(1, 4);
        List<Footprint> corps = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            double x = 64.0 * i;
            double[] boite = {x + 2, 66, 2, x + 4, 68, 4};
            SectionKey abri = new SectionKey(0L, 4 * i, 4, 0);
            corps.add(new Footprint(abri, boite, i % 2 == 0 ? Double.POSITIVE_INFINITY : Double.NaN));
        }
        assertTrue(planner.plan(corps).toBuild().size() <= 4);
    }

    @Test
    void lesCorpsAuReposGardentLeBudgetMemeAvecUnCorpsEnMouvement() {
        // Une création qui attend (R-644) ne prive pas, ni n'est privée : le corps en mouvement bâtit ce qu'il occupe en
        // plus des `tiles_per_tick` du reste.
        WorldTilePlanner planner = new WorldTilePlanner(1, 4);
        List<Footprint> corps = new ArrayList<>();
        corps.add(empreinte(8.0, 8.0, 55.0));
        for (int i = 1; i <= 10; i++) {
            corps.add(Footprint.at(new SectionKey(0L, 100 + 4 * i, 4, 0)));
        }
        TilePlan plan = planner.plan(corps);
        long auRepos = plan.toBuild().stream().filter(k -> k.x() >= 104).count();
        assertEquals(4, auRepos, "quatre tuiles pour ceux qui attendent : " + plan.toBuild());
        assertTrue(plan.toBuild().size() > 4, "le corps en mouvement a bâti les siennes en plus");
    }
}
