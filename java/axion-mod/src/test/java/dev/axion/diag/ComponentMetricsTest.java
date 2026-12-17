package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.physics.SimulationTrace.Tile;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** R-500 — les métriques des definitions (C-27), de l'entité d'assembly (C-50) et des tuiles du monde (C-38). */
class ComponentMetricsTest {

    @Test
    @DisplayName("R-500 : un rechargement des definitions publie chargées, refusées, durée et octets")
    void lesDefinitionsSeMesurent() {
        JavaMetrics metrics = new JavaMetrics();
        DefinitionMetrics definitions = new DefinitionMetrics(metrics);
        definitions.reloaded(5, 2, 1_200, 4_096);
        definitions.reloaded(6, 0, -1, 5_000);

        String p = DefinitionMetrics.PREFIX;
        assertEquals(2, metrics.counter(p + "reloads", "count").value());
        assertEquals(6, metrics.gauge(p + "loaded", "count").value(), "le dernier rechargement fait foi");
        assertEquals(0, metrics.gauge(p + "refused", "count").value());
        assertEquals(0, metrics.gauge(p + "load_ns", "ns").value(), "une durée négative ne s'écrit pas");
        assertEquals(5_000, metrics.gauge(p + "source_bytes", "bytes").value());
    }

    @Test
    @DisplayName("R-500 : l'entité publie entrées, sorties, inertes, refus, corps et durée d'application")
    void lEntiteSeMesure() {
        JavaMetrics metrics = new JavaMetrics();
        EntityMetrics entity = new EntityMetrics(metrics);
        entity.joined(false);
        entity.joined(true);
        entity.left();
        entity.spawnRefused();
        entity.bodies(3);
        entity.applied(800);

        String p = EntityMetrics.PREFIX;
        assertEquals(2, metrics.counter(p + "joined", "count").value());
        assertEquals(1, metrics.counter(p + "inert", "count").value(), "R-704 : une entrée inerte");
        assertEquals(1, metrics.counter(p + "left", "count").value());
        assertEquals(1, metrics.counter(p + "spawn_refused", "count").value());
        assertEquals(3, metrics.gauge(p + "bodies", "count").value());
        assertEquals(800, metrics.gauge(p + "apply_states_ns", "ns").value());
    }

    @Test
    @DisplayName("R-500 : les tuiles du monde publient construites, libérées, replis, file, tenues et durée")
    void lesTuilesDuMondeSeMesurent() {
        JavaMetrics metrics = new JavaMetrics();
        WorldTileMetrics tiles = new WorldTileMetrics(metrics);
        tiles.tick(List.of(
                Tile.built(0, 0, 0, 12, 0, true),
                Tile.built(1, 0, 0, Tile.HEIGHTFIELD, 0, false),
                Tile.released(5, 0, 0)), 2, 4, 9, 2_500);
        tiles.tick(List.of(Tile.built(2, 0, 0, 3, 1, false)), 1, 0, 10, -7);
        tiles.unloadedSection();
        tiles.unloadedVoidSection();
        tiles.unloadedVoidSection();

        String p = WorldTileMetrics.PREFIX;
        assertEquals(3, metrics.counter(p + "tiles_built", "count").value());
        assertEquals(3, metrics.counter(p + "tiles_unchanged", "count").value(),
                "relues identiques, non renvoyées au natif");
        assertEquals(1, metrics.counter(p + "tiles_released", "count").value());
        assertEquals(1, metrics.counter(p + "tiles_heightfield", "count").value(), "R-641 : un repli");
        assertEquals(1, metrics.counter(p + "sections_unloaded", "count").value(), "R-640 : un repli");
        assertEquals(2, metrics.counter(p + "sections_unloaded_void", "count").value(), "R-647 : vol sans terrain");
        assertEquals(1, metrics.gauge(p + "tiles_built_last_tick", "count").value(), "le dernier tick fait foi");
        assertEquals(0, metrics.gauge(p + "tiles_pending", "count").value());
        assertEquals(1, metrics.counter(p + "ticks_with_backlog", "count").value(),
                "seul le premier tick a laissé des sections en file");
        assertEquals(10, metrics.gauge(p + "tiles_loaded", "count").value());
        assertEquals(0, metrics.gauge(p + "tile_build_ns", "ns").value(), "une durée négative ne s'écrit pas");
    }

    @Test
    @DisplayName("R-500, R-1850 : le réseau publie envois, octets par type, retards, acquittements, refus, et son budget")
    void leReseauSeMesure() {
        JavaMetrics metrics = new JavaMetrics();
        NetworkMetrics network = new NetworkMetrics(metrics);
        network.tick(new NetworkMetrics.Tick(3, 12, 2, 900, 0, 4_000, 1_500, 0));
        network.tick(new NetworkMetrics.Tick(2, 8, 2, 700, 5, 3_000, -4, 7));
        network.registrySent(1_359);
        network.ackReceived();
        network.ackReceived();
        network.rejected(1);

        String p = NetworkMetrics.PREFIX;
        assertEquals(4, metrics.counter(p + "snapshots_sent", "count").value());
        assertEquals(1_600, metrics.counter(p + "snapshot_bytes_sent", "bytes").value());
        assertEquals(1_359, metrics.counter(p + "registry_bytes_sent", "bytes").value());
        assertEquals(5, metrics.counter(p + "entries_delayed", "count").value());
        assertEquals(2, metrics.counter(p + "acks_received", "count").value());
        assertEquals(1, metrics.counter(p + "packets_rejected", "count").value());
        assertEquals(7, metrics.counter(p + "packets_limited", "count").value(), "R-1690");
        assertEquals(2, metrics.gauge(p + "players_synced", "count").value(), "le dernier tick fait foi");
        assertEquals(8, metrics.gauge(p + "assemblies_tracked", "count").value());
        assertEquals(0, metrics.gauge(p + "send_ns", "ns").value(), "une durée négative ne s'écrit pas");
        JavaMetrics.Budget budget = metrics.budget(NetworkMetrics.BANDWIDTH_BUDGET, "bytes_per_second");
        assertEquals("axion.budget.net.max_bytes_per_second_per_player.consumed", budget.consumed().name(),
                "le nom que le registre des budgets lui donne (ax-model, budgets.rs)");
        assertEquals(3_000, budget.consumed().value(), "le joueur le plus servi, au dernier tick");
        assertEquals(1, budget.overruns().value(), "seul le second tick a retardé des entrées");
    }

    @Test
    @DisplayName("ADR-212 D8 : le chargement de trajectoire publie tenues, vides, demandes, latence et arrêts")
    void laTrajectoireSeMesure() {
        JavaMetrics metrics = new JavaMetrics();
        TrajectoryMetrics trajectoire = new TrajectoryMetrics(metrics);
        dev.axion.world.TrajectoryPlanner.Column a = new dev.axion.world.TrajectoryPlanner.Column(1L, 0, 0);
        dev.axion.world.TrajectoryPlanner.Column b = new dev.axion.world.TrajectoryPlanner.Column(1L, 1, 0);
        dev.axion.world.TrajectoryPlanner.Column vide = new dev.axion.world.TrajectoryPlanner.Column(1L, 9, 0);
        trajectoire.tick(1, new dev.axion.world.TrajectoryPlanner.Plan(List.of(a, b), 2, 3, 1, List.of(4L, 6L),
                new dev.axion.world.TrajectoryPlanner.Limits(10, 64, 256, 4), List.of(vide), List.of()));
        trajectoire.unreadyStop();
        String p = TrajectoryMetrics.PREFIX;
        assertEquals(2, metrics.gauge(p + "chunks_held", "count").value());
        assertEquals(1, metrics.gauge(p + "chunks_void", "count").value(), "R-647 : une colonne laissée vide");
        assertEquals(2, metrics.counter(p + "chunks_requested", "count").value());
        assertEquals(3, metrics.counter(p + "chunks_deferred", "count").value());
        assertEquals(10, metrics.counter(p + "latency_ticks_total", "ticks").value());
        assertEquals(6, metrics.gauge(p + "latency_ticks_max", "ticks").value());
        assertEquals(1, metrics.counter(p + "unready_stops", "count").value(), "R-648 : un arrêt");
    }
}
