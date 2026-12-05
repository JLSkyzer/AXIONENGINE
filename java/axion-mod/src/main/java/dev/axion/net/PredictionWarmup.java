package dev.axion.net;

import dev.axion.physics.BodyBounds;
import dev.axion.physics.BodyState;
import dev.axion.physics.CollectResult;
import dev.axion.physics.PredictedWorld;
import dev.axion.physics.SimCommandStream;
import dev.axion.seat.VehicleInput;
import dev.axion.world.WorldCollisionSource;
import dev.axion.world.WorldCollisionSource.CollisionShape;
import dev.axion.world.WorldCollisionSource.SectionTile;
import dev.axion.world.WorldTileGeometry;
import dev.axion.world.WorldTilePlanner;
import dev.axion.world.WorldTilePlanner.Footprint;
import dev.axion.world.WorldTilePlanner.SectionKey;
import dev.axion.world.WorldTileService;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * L'échauffement de la prédiction (ADR-195 D2) : la première prise du volant paie sinon le chargement des classes de
 * son chemin et l'amorce de ses lambdas, une centaine de millisecondes au thread du client.
 *
 * <p>Il initialise les classes désignées <b>par référence</b>, avec leurs classes imbriquées, puis répète à blanc la
 * logique pure du chemin sur des données inventées : tuiles planifiées et servies par une source synthétique, commandes
 * encodées et jamais envoyées, boucle de prédiction avec un monde de remplacement, piste prédite. Il ne touche ni le
 * contexte natif, ni un niveau, ni un objet vivant de Minecraft : il se joue sur n'importe quel thread.
 */
public final class PredictionWarmup {

    /** Les classes sans Minecraft du chemin de la prédiction, celles que la mesure de la prise du volant a vues. */
    static final List<Class<?>> PURE = List.of(
            Prediction.class, PredictedStates.class, PredictedTrack.class, Interpolation.class, InputPacing.class,
            EnsembleState.class, CorrectionRate.class, AssemblyState.class,
            PredictedWorld.class, SimCommandStream.class, CollectResult.class,
            dev.axion.physics.NativeSimulation.class, dev.axion.physics.AssemblyStateReport.class,
            dev.axion.physics.AssemblyStateView.class, dev.axion.physics.AttachmentReport.class,
            BodyState.class, BodyBounds.class, dev.axion.physics.JointState.class, dev.axion.physics.WheelReport.class,
            dev.axion.physics.VehicleReport.class, dev.axion.physics.SimulationTrace.Tile.class,
            dev.axion.physics.EntityProxySelector.class,
            WorldTileService.class, WorldTilePlanner.class, WorldTileGeometry.class, WorldCollisionSource.class,
            dev.axion.world.DimensionId.class, dev.axion.definition.PhysicsMaterialTable.class,
            dev.axion.entity.PredictedControl.class, dev.axion.entity.ControllerRunner.class,
            dev.axion.entity.AssemblyParameters.class, dev.axion.entity.VehicleSnapshot.class,
            dev.axion.entity.PredictedVariables.class, dev.axion.entity.SurfaceHistory.class,
            dev.axion.render.SourceReader.class);

    /**
     * Ce qu'une répétition a fait.
     *
     * @param classes les classes initialisées, par nom
     * @param failures ce qui a manqué : le nom de la classe ou de l'étape, puis la faute
     * @param tiles les tuiles posées et retirées
     * @param commands les commandes encodées
     * @param replays les corrections rejouées
     * @param poses les poses rendues par la piste prédite
     */
    public record Report(List<String> classes, List<String> failures, int tiles, int commands, long replays, int poses) {}

    private PredictionWarmup() {}

    /**
     * Échauffe le chemin de la prédiction. Une faute se note et n'arrête pas le reste.
     *
     * @param others les classes que seul l'appelant désigne : celles qui touchent Minecraft
     * @param rounds les tours de la répétition à blanc
     * @return ce qui a été fait
     */
    public static Report run(List<Class<?>> others, int rounds) {
        Set<String> classes = new LinkedHashSet<>();
        List<String> failures = new ArrayList<>();
        List<Class<?>> designated = new ArrayList<>(PURE);
        designated.addAll(others);
        for (Class<?> outer : designated) {
            for (Class<?> member : outer.getNestMembers()) {
                initialize(member, classes, failures);
            }
        }
        Tally tally = new Tally();
        try {
            for (int round = 0; round < rounds; round++) {
                tiles(tally);
                commands(tally);
                prediction(tally);
            }
        } catch (RuntimeException | LinkageError failure) {
            failures.add("répétition à blanc : " + failure);
        }
        return new Report(List.copyOf(classes), List.copyOf(failures), tally.tiles, tally.commands, tally.replays,
                tally.poses);
    }

    private static final class Tally {
        private int tiles;
        private int commands;
        private long replays;
        private int poses;
    }

    private static void initialize(Class<?> type, Set<String> classes, List<String> failures) {
        if (classes.contains(type.getName())) {
            return;
        }
        try {
            Class.forName(type.getName(), true, type.getClassLoader());
            classes.add(type.getName());
        } catch (ClassNotFoundException | RuntimeException | LinkageError failure) {
            failures.add(type.getName() + " : " + failure);
        }
    }

    /** Un sol de deux matériaux et une mare : la découpe, la palette, le plan et le service des tuiles, puis leur retrait. */
    private static void tiles(Tally tally) {
        int cells = WorldTileGeometry.SECTION_SIZE * WorldTileGeometry.SECTION_SIZE * WorldTileGeometry.SECTION_SIZE;
        WorldCollisionSource source = (dimension, x, y, z) -> {
            int[] solid = new int[cells];
            float[] water = new float[cells];
            Arrays.fill(solid, -1);
            for (int bx = 0; bx < WorldTileGeometry.SECTION_SIZE; bx++) {
                for (int bz = 0; bz < WorldTileGeometry.SECTION_SIZE; bz++) {
                    solid[WorldTileGeometry.cellIndex(bx, 0, bz)] = bx < 8 ? 0 : 1;
                    water[WorldTileGeometry.cellIndex(bx, 1, bz)] = bz < 4 ? 8f / 9f : 0f;
                }
            }
            List<Integer> materials = new ArrayList<>();
            List<float[]> boxes = WorldTileGeometry.mergeByMaterial(solid, materials);
            WorldTileGeometry.TilePalette palette = WorldTileGeometry.palette(
                    materials.stream().mapToInt(Integer::intValue).toArray(), Map.of(0, 128, 1, 128), 0);
            return new SectionTile(
                    new CollisionShape.Boxes(boxes.toArray(new float[0][]), palette.material(), palette.palette(),
                            palette.ranks()),
                    WorldTileGeometry.mergeFluids(water).toArray(new float[0][]), 1000f);
        };
        WorldTileService service = new WorldTileService(new WorldTilePlanner(1, 8), source);
        SectionKey host = new SectionKey(1L, 0, 4, 0);
        List<Footprint> here = List.of(new Footprint(host, new double[] {0.0, 64.0, 0.0, 3.0, 66.0, 5.0}, 12.0));
        tally.commands += service.tick(here).count();
        tally.tiles += service.lastTiles().size();
        service.invalidate(host);
        tally.commands += service.tick(here).count();
        tally.commands += service.tick(List.of()).count();
        tally.tiles += service.lastTiles().size();
    }

    /** Les commandes d'un monde prédit, encodées puis oubliées. */
    private static void commands(Tally tally) {
        SimCommandStream stream = new SimCommandStream()
                .setSimMode(SimCommandStream.SIM_MODE_CLIENT_PREDICTED)
                .setPhysicsMaterials(new byte[SimCommandStream.PHYSICS_MATERIAL_BYTES], 1)
                .createAssembly(1, PredictedWorld.GENERATION, 1L, new double[] {0.0, 65.0, 0.0},
                        new float[] {0f, 0f, 0f, 1f}, 1L)
                .setStateExport(1, PredictedWorld.GENERATION, true)
                .setPiloted(1, PredictedWorld.GENERATION, true)
                .setObservers(1L, new double[][] {{0.0, 65.0, 0.0}})
                .setVehicleInput(1, PredictedWorld.GENERATION, VehicleInput.NONE, true);
        SimCommandStream merged = new SimCommandStream().merge(stream)
                .merge(new SimCommandStream().removeAssembly(1, PredictedWorld.GENERATION)
                        .setSimMode(SimCommandStream.SIM_MODE_SERVER));
        merged.toBytes();
        tally.commands += merged.count();
    }

    /** Une entrée prédite, démentie par le serveur donc rejouée, et la pose que la piste en rend. */
    private static void prediction(Tally tally) {
        PredictedTrack track = new PredictedTrack(new Interpolation(100.0, 4.0));
        Prediction loop = new Prediction(System::nanoTime, 1_000_000_000L,
                EnsembleState.tolerance(Arrays::equals));
        Prediction.World world = new Prediction.World() {
            @Override
            public byte[] step(long sequence, VehicleInput input) {
                AssemblyState pose = PredictedStates.of(collected(sequence), 1, PredictedWorld.GENERATION, 0, input,
                        AssemblyState.VariableValues.NONE);
                track.advance(sequence, pose, sequence * ServerClock.TICK_MILLIS);
                return EnsembleState.encode(List.of(new EnsembleState.Member(1, new byte[] {1})));
            }

            @Override
            public void restore(long sequence, byte[] state) {
                // Le monde de remplacement n'a rien à reprendre.
            }

            @Override
            public boolean agrees(long sequence) {
                return true;
            }
        };
        InputPacing pacing = new InputPacing();
        CorrectionRate rate = new CorrectionRate();
        for (long sequence = 0; sequence < 3; sequence++) {
            loop.sent(sequence, System.nanoTime());
            loop.advance(world, sequence, VehicleInput.NONE);
            pacing.inputsThisTick(sequence + 1, true);
        }
        loop.reconcile(world, 1L, 0L, EnsembleState.encode(List.of(new EnsembleState.Member(1, new byte[] {2}))));
        pacing.onCorrection(0L, 1);
        rate.record(true);
        tally.replays += loop.replays();
        if (track.pose(0.5, 3 * ServerClock.TICK_MILLIS) != null) {
            tally.poses++;
        }
    }

    /** {@return la collecte inventée d'un pas : un corps racine qui avance} */
    private static CollectResult collected(long sequence) {
        BodyState body = new BodyState(1, PredictedWorld.GENERATION, new double[] {sequence * 0.5, 65.0, 0.0},
                new float[] {0f, 0f, 0f, 1f}, new float[] {10f, 0f, 0f}, new float[3], 0, 0);
        return new CollectResult(0, 1, 0, 0, 0, 0, 0, 0, List.of(body),
                List.of(new BodyBounds(new float[] {-1f, -1f, -2f}, new float[] {1f, 1f, 2f})), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of());
    }
}
