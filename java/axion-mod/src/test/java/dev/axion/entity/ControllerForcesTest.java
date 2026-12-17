package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.vehicle.ControllerOutput.Frame;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.api.vehicle.VehicleController;
import dev.axion.definition.VehicleExtensions;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.render.Motion;
import dev.axion.render.ProceduralTracks;
import dev.axion.render.SourceReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-338 (ADR-204 D7) : un contrôleur pousse et tourne un corps nommé — son rang, son repère, son point —, au plus 64
 * forces par véhicule et par tick, le surplus écarté et nommé.
 */
class ControllerForcesTest {

    private final long[] now = {0};

    private final ControllerRunner runner = new ControllerRunner(new ControllerRunner.Limits(1_000_000, 3),
            () -> now[0]);

    private static final JsonObject BRAS = JsonParser.parseString("{\"schema\": 12, \"asset\": \"t:bras\","
            + " \"kind\": \"vehicle\","
            + " \"bodies\": [{\"name\": \"socle\", \"root_node\": \"a\"}, {\"root_node\": \"c\"},"
            + " {\"name\": \"bras\", \"root_node\": \"b\"}]}").getAsJsonObject();

    private static final List<String> CORPS = Arrays.asList("socle", null, "bras");

    /** Le bras, tourné d'un quart de tour autour de Y, à (10, 64, 5). */
    private static final double[] BRAS_A = {10.0, 64.0, 5.0};

    private static final float[] BRAS_Q = q(new Quaternionf().rotateY((float) (Math.PI / 2)));

    private static float[] q(Quaternionf q) {
        return new float[] {q.x, q.y, q.z, q.w};
    }

    /** Un véhicule sans roue, dont les sources savent la pose de ses corps. */
    private static VehicleSnapshot vue() {
        Motion motion = new Motion(List.of(
                new Motion.Body(new double[] {0, 64, 0}, new float[] {0, 0, 0, 1}, new float[3], new float[3], 0f, 0f,
                        0f),
                new Motion.Body(new double[] {2, 64, 0}, new float[] {0, 0, 0, 1}, new float[3], new float[3], 0f, 0f,
                        0f),
                new Motion.Body(BRAS_A, BRAS_Q, new float[3], new float[3], 0f, 0f, 0f)), List.of(), 0f, 0f);
        ProceduralTracks.Frame trame = new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f)
                .withMotion(() -> motion, Map.of());
        return new VehicleSnapshot(0, 0, 0, DriverInput.NONE, List.of(), 0.0, List.of(), new double[0],
                List.of(Parameters.ENGINE_TORQUE), new double[] {0})
                .withSources(new SourceReader(BRAS).at(() -> trame));
    }

    private static VehicleExtensions.Controller controleur(String id, VehicleController controller) {
        return new VehicleExtensions.Controller(id, id.substring(0, id.indexOf(':')), controller);
    }

    @Test
    @DisplayName("T-338 : une force vise le corps de son nom, à son rang dans bodies ; null vise le corps racine")
    void leRangDuCorps() {
        ControllerRunner.Outcome sorties = runner.run(List.of(controleur("grue:maintien", (vue, sortie) -> {
            sortie.force("bras", new Vec3(0, 10, 0), null, Frame.LOCAL);
            sortie.torque(null, new Vec3(0, 0, 5), Frame.WORLD);
            sortie.force("socle", new Vec3(1, 0, 0), null, Frame.WORLD);
        })), vue(), CORPS);
        List<ControllerRunner.Force> forces = sorties.forces();
        assertEquals(3, forces.size());
        assertEquals(2, forces.get(0).body(), "« bras » est le troisième de bodies");
        assertTrue(forces.get(0).local());
        assertArrayEquals(new float[] {0, 10, 0}, forces.get(0).force());
        assertArrayEquals(new float[3], forces.get(0).torque());
        assertNull(forces.get(0).point(), "sans point, au centre de masse");
        assertEquals(ControllerRunner.ROOT_BODY, forces.get(1).body());
        assertArrayEquals(new float[] {0, 0, 5}, forces.get(1).torque());
        assertEquals(0, forces.get(2).body(), "le premier de bodies est le corps racine, à son rang 0");
        assertTrue(!forces.get(1).local() && !forces.get(2).local(), "WORLD : ni le couple ni la force ne tournent");
        assertEquals("grue", forces.get(0).owner(), "le mod qui l'a posée, pour l'overlay");
        assertEquals("grue:maintien", forces.get(0).controller());
    }

    @Test
    @DisplayName("T-338 : un corps inconnu, une valeur non finie ou hors d'un float lèvent, et le tick est écarté")
    void lesRefus() {
        List<RuntimeException> leves = new ArrayList<>();
        VehicleController fautif = (vue, sortie) -> {
            for (Runnable geste : List.<Runnable>of(
                    () -> sortie.force("grue", Vec3.ZERO, null, Frame.WORLD),
                    () -> sortie.torque("grue", Vec3.ZERO, Frame.LOCAL),
                    () -> sortie.force("bras", new Vec3(Double.NaN, 0, 0), null, Frame.WORLD),
                    () -> sortie.force("bras", new Vec3(0, 1, 0), new Vec3(0, Double.POSITIVE_INFINITY, 0), Frame.LOCAL),
                    () -> sortie.torque("bras", new Vec3(0, 1e39, 0), Frame.WORLD))) {
                try {
                    geste.run();
                } catch (IllegalArgumentException refus) {
                    leves.add(refus);
                }
            }
        };
        ControllerRunner.Outcome sorties = runner.run(List.of(controleur("grue:fautif", fautif)), vue(), CORPS);
        assertEquals(5, leves.size(), "chaque geste fautif lève");
        assertTrue(leves.get(0).getMessage().contains("socle, bras"), "le message cite les corps admis : "
                + leves.get(0).getMessage());
        assertTrue(sorties.forces().isEmpty(), "rien n'est gardé de ce qui a levé");
    }

    @Test
    @DisplayName("T-338 : un point du monde est ramené au repère du corps, à sa pose du début du tick")
    void lePointDuMonde() {
        ControllerRunner.Outcome sorties = runner.run(List.of(controleur("grue:pointe", (vue, sortie) -> {
            // À un bloc devant l'origine du bras dans le monde (+X) : tourné d'un quart de tour autour de Y, c'est son
            // +Z local.
            sortie.force("bras", new Vec3(0, 1, 0), new Vec3(BRAS_A[0] + 1, BRAS_A[1], BRAS_A[2]), Frame.WORLD);
            sortie.force("bras", new Vec3(0, 1, 0), new Vec3(1, 0, 0), Frame.LOCAL);
        })), vue(), CORPS);
        float[] monde = sorties.forces().get(0).point();
        assertEquals(0f, monde[0], 1e-5f);
        assertEquals(0f, monde[1], 1e-5f);
        assertEquals(1f, monde[2], 1e-5f);
        assertArrayEquals(new float[] {1, 0, 0}, sorties.forces().get(1).point(), "un point local reste tel quel");
    }

    @Test
    @DisplayName("T-338 : au-delà de 64 forces par tick, tous contrôleurs confondus, le surplus est écarté et nommé")
    void lePlafond() {
        VehicleController quarante = (vue, sortie) -> {
            for (int i = 0; i < 40; i++) {
                sortie.force(null, new Vec3(1, 0, 0), null, Frame.WORLD);
            }
        };
        ControllerRunner.Outcome sorties = runner.run(List.of(controleur("un:premier", quarante),
                controleur("deux:second", quarante)), vue(), CORPS);
        assertEquals(ControllerRunner.MAX_FORCES, sorties.forces().size());
        assertEquals(40, sorties.forces().stream().filter(f -> f.owner().equals("un")).count(),
                "l'ordre des contrôleurs : le premier garde tout");
        assertEquals(1, sorties.journal().size());
        String ligne = sorties.journal().get(0);
        assertTrue(ligne.contains("deux:second") && ligne.contains("mod deux") && ligne.contains("16"),
                "la ligne nomme le contrôleur, son mod et le surplus : " + ligne);
        assertEquals("deux", sorties.modOf(ligne).orElseThrow());
        // Le tick suivant, dans la seconde : rien de plus au journal.
        now[0] += 10_000_000;
        assertTrue(runner.run(List.of(controleur("un:premier", quarante), controleur("deux:second", quarante)), vue(),
                CORPS).journal().isEmpty(), "à débit limité");
        now[0] += 1_000_000_000;
        assertTrue(runner.run(List.of(controleur("un:premier", quarante), controleur("deux:second", quarante)), vue(),
                CORPS).journal().get(0).contains("16 autre(s) tue(s)"), "puis dit, avec ce qui s'est tu");
    }

    @Test
    @DisplayName("Tranche 4 : la trame des sources se construit une fois, corps compris, et son coût n'est pas celui du"
            + " contrôleur")
    void laTrameEstLeTravailDuMoteur() {
        java.util.concurrent.atomic.AtomicInteger construites = new java.util.concurrent.atomic.AtomicInteger();
        Motion motion = new Motion(List.of(
                new Motion.Body(new double[] {0, 64, 0}, new float[] {0, 0, 0, 1}, new float[3], new float[3], 0f, 0f,
                        0f)), List.of(), 0f, 0f);
        ProceduralTracks.Frame lente = new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f)
                .withMotion(() -> {
                    construites.incrementAndGet();
                    long fin = System.nanoTime() + 30_000_000;
                    while (System.nanoTime() < fin) {
                        Thread.onSpinWait();
                    }
                    return motion;
                }, Map.of());
        SourceReader lecteur = new SourceReader(BRAS);
        VehicleController lit = (v, sortie) -> {
            v.source("body.altitude");
            v.source("body.pitch");
            v.body();
        };
        // Un premier passage chauffe la résolution des noms et le code, sans trame lente — par un autre exécuteur, au
        // budget large : sa vue n'a pas de trame et ses classes se chargent, ce passage ne doit rien désactiver.
        VehicleSnapshot chaude = vue();
        new ControllerRunner(new ControllerRunner.Limits(10_000_000_000L, 1000), System::nanoTime)
                .run(List.of(controleur("grue:lecteur", lit)), chaude, CORPS);
        ControllerRunner reel = new ControllerRunner(new ControllerRunner.Limits(10_000_000, 1), System::nanoTime);
        VehicleSnapshot vue = new VehicleSnapshot(0, 0, 0, DriverInput.NONE, List.of(), 0.0, List.of(), new double[0],
                List.of(Parameters.ENGINE_TORQUE), new double[] {0})
                .withSources(lecteur.at(() -> lente));
        lecteur.read("body.altitude", new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f)
                .withMotion(() -> motion, Map.of()));
        ControllerRunner.Outcome sorties = reel.run(List.of(controleur("grue:lecteur", lit)), vue, CORPS);
        assertEquals(1, construites.get(), "les corps se construisent à la première lecture, une fois");
        assertTrue(vue.preparationNanos() >= 30_000_000, "le moteur a passé ce temps : " + vue.preparationNanos());
        ControllerRunner.Cost cout = reel.cost("grue:lecteur").orElseThrow();
        assertTrue(cout.lastNanos() < 10_000_000 && !cout.disabled(),
                "le contrôleur n'est compté que de son propre temps : " + cout.lastNanos() + " ns ; " + sorties.journal());
    }

    @Test
    @DisplayName("T-338 : une sortie fermée lève ; un contrôleur qui lève perd ses forces du tick")
    void horsDeLAppel() {
        ControllerRunner.Outcome sorties = runner.run(List.of(controleur("grue:casse", (vue, sortie) -> {
            sortie.force("bras", new Vec3(0, 1, 0), null, Frame.WORLD);
            throw new IllegalStateException("cassé");
        })), vue(), CORPS);
        assertTrue(sorties.forces().isEmpty());
    }
}
