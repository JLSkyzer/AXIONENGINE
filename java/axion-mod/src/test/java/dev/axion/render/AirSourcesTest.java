package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.physics.DimensionEnvironment.Air;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.physics.EnvironmentTable;
import java.util.List;
import java.util.Map;
import org.joml.Quaternionf;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-214 D1 : les sources de l'air — {@code env.*} au corps racine, et la vitesse relative à l'air, l'incidence et le
 * dérapage d'un corps — dans les signes d'ADR-208 (tangage positif nez en haut, lacet positif à droite).
 */
class AirSourcesTest {

    private static final JsonObject AVION = JsonParser.parseString("{\"schema\": 14, \"asset\": \"t:avion\"}")
            .getAsJsonObject();

    private static final EnvironmentTable.Resolved VENT = new EnvironmentTable.Resolved(new Vector(0, -9.81, 0),
            new Vector(3, 0, -4), new Air(1.2, 63, 8500, 270));

    private static float[] q(Quaternionf q) {
        return new float[] {q.x, q.y, q.z, q.w};
    }

    private static ProceduralTracks.Frame trame(double[] position, float[] rotation, float[] linear,
            EnvironmentTable.Resolved environment) {
        Motion motion = new Motion(List.of(new Motion.Body(position, rotation, linear, new float[3], 0f, 0f, 0f)),
                List.of(), 0f, 0f).withEnvironment(environment);
        return new ProceduralTracks.Frame(List.of(), new double[0], Interpolation.VehiclePose.NONE,
                AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f).withMotion(() -> motion, Map.of());
    }

    @Test
    @DisplayName("ADR-214 D1 : env.* lit le vent, la densité à l'altitude du corps racine et la température")
    void environnement() {
        SourceReader lecteur = new SourceReader(AVION);
        ProceduralTracks.Frame trame = trame(new double[] {0, 63 + 8500, 0}, q(new Quaternionf()),
                new float[] {0, 0, 0}, VENT);
        assertEquals(3.0, lecteur.read("env.wind_x", trame), 0.0);
        assertEquals(0.0, lecteur.read("env.wind_y", trame), 0.0);
        assertEquals(-4.0, lecteur.read("env.wind_z", trame), 0.0);
        assertEquals(5.0, lecteur.read("env.wind_speed", trame), 1e-12);
        assertEquals(1.2 / Math.E, lecteur.read("env.air_density", trame), 1e-12, "une hauteur d'échelle plus haut");
        assertEquals(270.0, lecteur.read("env.air_temperature", trame), 0.0);
        ProceduralTracks.Frame standard = trame(new double[] {0, 300, 0}, q(new Quaternionf()), new float[3],
                EnvironmentTable.Resolved.standard(-9.81));
        assertEquals(Air.STANDARD_DENSITY, lecteur.read("env.air_density", standard), 0.0, "l'air standard partout");
        assertEquals(Air.DEFAULT_TEMPERATURE, lecteur.read("env.air_temperature", standard), 0.0);
    }

    @Test
    @DisplayName("ADR-214 D1 : body.airspeed est relative au vent ; l'incidence et le dérapage suivent les signes d'ADR-208")
    void ecoulement() {
        SourceReader lecteur = new SourceReader(AVION);
        double[] ici = {0, 100, 0};
        EnvironmentTable.Resolved calme = EnvironmentTable.Resolved.standard(-9.81);
        // Vers le nord (−Z) à 50 m/s, face à un vent de 10 m/s venant du nord : 60 m/s d'air.
        EnvironmentTable.Resolved face = new EnvironmentTable.Resolved(new Vector(0, -9.81, 0), new Vector(0, 0, 10),
                null);
        assertEquals(60.0, lecteur.read("body.airspeed", trame(ici, q(new Quaternionf()), new float[] {0, 0, -50},
                face)), 1e-6);
        // Nez en haut de 0,1 rad, trajectoire horizontale : l'air vient de dessous, incidence +0,1.
        ProceduralTracks.Frame cabre = trame(ici, q(new Quaternionf().rotateX(0.1f)), new float[] {0, 0, -50}, calme);
        assertEquals(0.1, lecteur.read("body.angle_of_attack", cabre), 1e-6);
        assertEquals(0.0, lecteur.read("body.sideslip", cabre), 1e-6);
        // Un corps qui glisse vers sa droite (+X) : dérapage positif ; vers sa gauche, négatif.
        ProceduralTracks.Frame glisse = trame(ici, q(new Quaternionf()), new float[] {5, 0, -50}, calme);
        assertEquals(Math.atan2(5, 50), lecteur.read("body.sideslip", glisse), 1e-6);
        assertEquals(0.0, lecteur.read("body.angle_of_attack", glisse), 1e-6);
        assertTrue(lecteur.read("body.sideslip", trame(ici, q(new Quaternionf()), new float[] {-5, 0, -50}, calme))
                < 0);
        // Le corps tourné : les angles se lisent dans son repère, pas dans celui du monde.
        ProceduralTracks.Frame tourne = trame(ici, q(new Quaternionf().rotateY((float) (Math.PI / 2))),
                new float[] {-50, -5, 0}, calme);
        assertEquals(Math.atan2(5, 50), lecteur.read("body.angle_of_attack", tourne), 1e-5, "descendre : l'air vient"
                + " de dessous");
        // À l'arrêt dans l'air, ni incidence ni dérapage.
        ProceduralTracks.Frame arret = trame(ici, q(new Quaternionf()), new float[3], calme);
        assertEquals(0.0, lecteur.read("body.angle_of_attack", arret), 0.0);
        assertEquals(0.0, lecteur.read("body.airspeed", arret), 0.0);
    }

    @Test
    @DisplayName("ADR-214 D2 : env.wind_* et body.airspeed comptent la rafale au tick du serveur de la trame")
    void rafales() {
        SourceReader lecteur = new SourceReader(AVION);
        dev.axion.api.physics.DimensionEnvironment.Gusts rafales =
                new dev.axion.api.physics.DimensionEnvironment.Gusts(6, 32, 4, 0.5, 11);
        EnvironmentTable.Resolved vent = new EnvironmentTable.Resolved(new Vector(0, -9.81, 0), new Vector(3, 0, 0),
                null, rafales);
        double[] ici = {10.5, 80.0, -4.25};
        Motion motion = new Motion(List.of(new Motion.Body(ici, q(new Quaternionf()), new float[3], new float[3], 0f, 0f,
                0f)), List.of(), 0f, 0f).withEnvironment(vent, 1_234L);
        ProceduralTracks.Frame trame = new ProceduralTracks.Frame(List.of(), new double[0],
                Interpolation.VehiclePose.NONE, AssemblyState.VariableValues.NONE, new boolean[0], 0.0, 0f, 15f, 0f)
                .withMotion(() -> motion, Map.of());
        Vector rafale = rafales.sample(10.5, 80.0, -4.25, 1_234 / 20.0);
        assertEquals(3 + rafale.x(), lecteur.read("env.wind_x", trame), 1e-12);
        assertEquals(rafale.y(), lecteur.read("env.wind_y", trame), 1e-12);
        // Immobile, le corps voit passer l'air de la rafale et du vent.
        double attendue = Math.sqrt(Math.pow(3 + rafale.x(), 2) + rafale.y() * rafale.y() + rafale.z() * rafale.z());
        assertEquals(attendue, lecteur.read("body.airspeed", trame), 1e-9);
        // Sans tick connu, le vent seul.
        ProceduralTracks.Frame sansTick = trame(ici, q(new Quaternionf()), new float[3], vent);
        assertEquals(3.0, lecteur.read("env.wind_x", sansTick), 0.0);
    }

    @Test
    @DisplayName("ADR-214 D8 : body.wake lit la réduction de traînée que le natif a rapportée, rien sans rapport")
    void sillage() {
        SourceReader lecteur = new SourceReader(AVION);
        ProceduralTracks.Frame sans = trame(new double[] {0, 64, 0}, q(new Quaternionf()), new float[3], VENT);
        assertTrue(Double.isNaN(lecteur.read("body.wake", sans)), "sans rapport du natif, la source ne sait rien");
        ProceduralTracks.Frame avec = sans.withMotion(() -> new Motion(
                List.of(new Motion.Body(new double[] {0, 64, 0}, q(new Quaternionf()), new float[3], new float[3], 0f,
                        0f, 0f)), List.of(), 0f, 0f).withWake(0.25f), Map.of());
        assertEquals(0.25, lecteur.read("body.wake", avec), 0.0);
        assertEquals(0.0, lecteur.read("body.wake", avec.withMotion(() -> Motion.NONE.withWake(0f), Map.of())), 0.0,
                "hors de tout sillage, 0");
    }

    @Test
    @DisplayName("ADR-214 D8 : la section des sillages se décode, tronquée ou non finie elle donne moins, jamais plus")
    void sectionDesSillages() {
        java.nio.ByteBuffer tampon = java.nio.ByteBuffer.allocate(
                dev.axion.physics.WakeReport.SECTION_HEADER_BYTES + 2 * dev.axion.physics.WakeReport.BYTES)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        tampon.putInt(2).putInt(0);
        tampon.putInt(7).putInt(1).putFloat(0.3f).putInt(0);
        tampon.putInt(8).putInt(1).putFloat(Float.NaN).putInt(0);
        List<dev.axion.physics.WakeReport> lus = dev.axion.physics.WakeReport.decodeSection(tampon, 0);
        assertEquals(List.of(new dev.axion.physics.WakeReport(7, 1, 0.3f)), lus, "le non fini est ignoré");
        // Le nombre annoncé dépasse ce que le tampon porte : rien n'est lu au-delà.
        tampon.putInt(0, 3);
        assertEquals(List.of(), dev.axion.physics.WakeReport.decodeSection(tampon, 0));
        assertEquals(List.of(), dev.axion.physics.WakeReport.decodeSection(tampon, 1 << 20));
    }
}
