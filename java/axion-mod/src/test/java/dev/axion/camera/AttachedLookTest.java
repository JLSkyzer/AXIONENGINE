package dev.axion.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.seat.Gaze;
import dev.axion.seat.HeldMouse;
import java.util.Random;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-455 — ADR-209 D2 : la vue solidaire, le regard du joueur dans le repère de son siège. */
class AttachedLookTest {

    /** Un siège dont l'avant ({@code -Z}) regarde au lacet de Minecraft donné, à plat. */
    static Quaternionf heading(double yaw) {
        return new Quaternionf().rotationY((float) Math.toRadians(180 - yaw));
    }

    /** Ce siège, piqué ou cabré ({@code up} positif : nez levé), puis penché ({@code bank} positif : à droite). */
    static Quaternionf seat(double yaw, double up, double bank) {
        return heading(yaw).rotateX((float) Math.toRadians(up)).rotateZ((float) Math.toRadians(-bank));
    }

    static float[] array(Quaternionf rotation) {
        return new float[] {rotation.x, rotation.y, rotation.z, rotation.w};
    }

    /** La matrice de vue que GameRenderer compose de ces angles : roulis, puis tangage, puis lacet + 180°. */
    private static Matrix3f viewMatrix(AttachedLook.Angles angles) {
        return new Matrix3f()
                .rotateZ((float) Math.toRadians(angles.roll()))
                .rotateX((float) Math.toRadians(angles.pitch()))
                .rotateY((float) Math.toRadians(angles.yaw() + 180f));
    }

    /** L'orientation de la caméra dans le monde, tirée de la matrice de vue. */
    private static Quaternionf camera(AttachedLook.Angles angles) {
        return viewMatrix(angles).invert().getNormalizedRotation(new Quaternionf());
    }

    private static double between(Quaternionf a, Quaternionf b) {
        double dot = Math.abs(a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w);
        return Math.toDegrees(2 * Math.acos(Math.min(1, dot)));
    }

    private static void same(double expected, double actual, String what) {
        double wrapped = ((actual - expected) % 360 + 540) % 360 - 180;
        assertEquals(0, wrapped, 0.01, what + " : attendu " + expected + ", obtenu " + actual);
    }

    private static void angles(double yaw, double pitch, double roll, AttachedLook.Angles actual) {
        same(yaw, actual.yaw(), "lacet");
        assertEquals(pitch, actual.pitch(), 0.01, "tangage");
        same(roll, actual.roll(), "roulis");
    }

    @Test
    @DisplayName("un siège à plat : le regard du siège, sans roulis")
    void aPlat() {
        angles(30, 0, 0, AttachedLook.compose(array(seat(30, 0, 0)), 0, 0));
        angles(50, 15, 0, AttachedLook.compose(array(seat(30, 0, 0)), 20, 15));
    }

    @Test
    @DisplayName("penché : droit devant, seul le roulis ; de côté, le roulis devient du tangage")
    void penche() {
        float[] penche = array(seat(0, 0, 25));
        angles(0, 0, 25, AttachedLook.compose(penche, 0, 0));
        // Le côté droit d'un véhicule penché à droite descend : le regard à droite plonge d'autant, tête droite.
        angles(90, 25, 0, AttachedLook.compose(penche, 90, 0));
        angles(-90, -25, 0, AttachedLook.compose(penche, -90, 0));
        angles(180, 0, -25, AttachedLook.compose(penche, 180, 0));
    }

    @Test
    @DisplayName("cabré : droit devant, le tangage de la vue, sans roulis")
    void cabre() {
        angles(70, -30, 0, AttachedLook.compose(array(seat(70, 30, 0)), 0, 0));
        angles(70, 40, 0, AttachedLook.compose(array(seat(70, -40, 0)), 0, 0));
    }

    @Test
    @DisplayName("la matrice de vue de Minecraft montre le regard du siège, sa tête droite dans le siège")
    void matriceDeMinecraft() {
        Random random = new Random(1);
        for (int k = 0; k < 2000; k++) {
            Quaternionf frame = new Quaternionf(random.nextGaussian(), random.nextGaussian(), random.nextGaussian(),
                    random.nextGaussian()).normalize();
            double yaw = random.nextDouble() * 360 - 180;
            double pitch = random.nextDouble() * 180 - 90;
            double a = Math.toRadians(yaw);
            double b = Math.toRadians(pitch);
            Vector3f forward = frame.transform(new Vector3f((float) (Math.sin(a) * Math.cos(b)), (float) -Math.sin(b),
                    (float) (-Math.cos(a) * Math.cos(b))));
            Vector3f up = frame.transform(new Vector3f((float) (Math.sin(a) * Math.sin(b)), (float) Math.cos(b),
                    (float) (-Math.cos(a) * Math.sin(b))));
            AttachedLook.Angles composed = AttachedLook.compose(array(frame), yaw, pitch);
            assertTrue(composed.pitch() >= -90 && composed.pitch() <= 90, "tangage " + composed.pitch());
            Matrix3f view = viewMatrix(composed);
            assertEquals(0, view.transform(forward).distance(0, 0, -1), 1e-3, "avant, tirage " + k);
            assertEquals(0, view.transform(up).distance(0, 1, 0), 1e-3, "haut, tirage " + k);
        }
    }

    @Test
    @DisplayName("au zénith et au nadir exacts, l'orientation reste celle du siège")
    void poles() {
        for (double up : new double[] {90, -90}) {
            Quaternionf frame = seat(20, up, 0);
            AttachedLook.Angles composed = AttachedLook.compose(array(frame), 0, 0);
            assertEquals(-up, composed.pitch(), 0.05);
            Vector3f top = frame.transform(new Vector3f(0, 1, 0));
            assertEquals(0, viewMatrix(composed).transform(top).distance(0, 1, 0), 1e-2, "haut du siège, " + up);
        }
    }

    @Test
    @DisplayName("boucle et tonneau : la caméra tourne continûment, sans saut au-delà de la verticale")
    void continuite() {
        double[][] looks = {{0, 0}, {60, 20}, {-135, -40}};
        for (double[] look : looks) {
            Quaternionf loop = null;
            Quaternionf barrel = null;
            for (int degrees = 0; degrees <= 360; degrees += 3) {
                Quaternionf looped = camera(AttachedLook.compose(array(seat(10, degrees, 0)), look[0], look[1]));
                Quaternionf rolled = camera(AttachedLook.compose(array(seat(10, 0, degrees)), look[0], look[1]));
                if (loop != null) {
                    assertEquals(3, between(loop, looped), 0.1, "boucle à " + degrees);
                    assertEquals(3, between(barrel, rolled), 0.1, "tonneau à " + degrees);
                }
                loop = looped;
                barrel = rolled;
            }
        }
        // Sur le dos après une demi-boucle : le tangage est revenu à plat, le lacet et le roulis ont basculé.
        angles(190, 0, 180, AttachedLook.compose(array(seat(10, 180, 0)), 0, 0));
    }

    @Test
    @DisplayName("la vue solidaire se prend là où le joueur regarde, seul le roulis apparaît")
    void prise() {
        float[] frame = array(seat(0, 0, 30));
        AttachedLook look = new AttachedLook();
        AttachedLook.Angles set = look.follow(20f, 10f, frame, 180, 90);
        same(20, set.yaw(), "lacet");
        assertEquals(10, set.pitch(), 0.01);
        assertTrue(Math.abs(set.roll()) > 20, "roulis " + set.roll());
    }

    @Test
    @DisplayName("sans souris, le regard dans le siège ne dérive pas, et l'entrée envoie le même")
    void sansDerive() {
        AttachedLook look = new AttachedLook();
        AttachedLook.Angles set = look.follow(0f, 0f, array(seat(0, 0, 0)), 180, 90);
        double yaw = look.localYaw();
        double pitch = look.localPitch();
        Gaze first = Gaze.seen(set.yaw(), set.pitch(), array(seat(0, 0, 0)));
        for (int frame = 1; frame <= 2000; frame++) {
            float[] pose = array(seat(frame * 1.7, frame * 2.3, frame * 3.1));
            set = look.follow(set.yaw(), set.pitch(), pose, 180, 90);
            assertEquals(yaw, look.localYaw(), "lacet à l'image " + frame);
            assertEquals(pitch, look.localPitch(), "tangage à l'image " + frame);
            Gaze seen = Gaze.seen(set.yaw(), set.pitch(), pose);
            assertEquals(first.yawRadians(), seen.yawRadians(), 2e-3, "regard à l'image " + frame);
            assertEquals(first.pitchRadians(), seen.pitchRadians(), 2e-3, "regard à l'image " + frame);
        }
    }

    @Test
    @DisplayName("la souris tourne la tête dans le repère du siège, même sur le dos")
    void sourisDansLeSiege() {
        float[] dos = array(seat(0, 0, 180));
        AttachedLook look = new AttachedLook();
        AttachedLook.Angles set = look.follow(0f, 0f, array(seat(0, 0, 0)), 180, 90);
        set = look.follow(set.yaw(), set.pitch(), dos, 180, 90);
        set = look.follow(set.yaw() + 10, set.pitch() + 5, dos, 180, 90);
        assertEquals(10, look.localYaw(), 0.01, "vers la droite du siège");
        assertEquals(5, look.localPitch(), 0.01, "vers le plancher");
    }

    @Test
    @DisplayName("les bornes de la vue bornent le regard dans le siège")
    void bornes() {
        AttachedLook look = new AttachedLook();
        AttachedLook.Angles set = look.follow(0f, 0f, array(seat(0, 0, 0)), 60, 30);
        look.follow(set.yaw() + 100, set.pitch() - 50, array(seat(0, 0, 0)), 60, 30);
        assertEquals(60, look.localYaw(), 0.01);
        assertEquals(-30, look.localPitch(), 0.01);
    }

    @Test
    @DisplayName("au zénith, le tangage que Minecraft écrête se retrouve : la souris passe la verticale")
    void sourisAuZenith() {
        float[] vertical = array(seat(0, 90, 0));
        AttachedLook look = new AttachedLook();
        AttachedLook.Angles set = look.follow(0f, 0f, array(seat(0, 0, 0)), 180, 90);
        set = look.follow(set.yaw(), set.pitch(), vertical, 180, 90);
        assertEquals(-90, set.pitch(), 0.05);
        // Entity.turn : xRot s'écrête à -90, xRotO, mis à zéro après l'image, reçoit le mouvement entier.
        float xRot = Math.max(-90f, set.pitch() - 5f);
        float raw = look.rawPitch(xRot, -5f);
        assertEquals(set.pitch() - 5f, raw, 1e-4);
        look.follow(set.yaw(), raw, vertical, 180, 90);
        assertEquals(-5, look.localPitch(), 0.05, "la tête s'est levée dans le siège");
    }

    @Test
    @DisplayName("le tangage brut : sans sonde ni mouvement, celui du joueur")
    void tangageBrut() {
        AttachedLook look = new AttachedLook();
        assertEquals(12f, look.rawPitch(12f, 0f), "hors d'une vue solidaire, rien ne change");
        AttachedLook.Angles set = look.follow(0f, -40f, array(seat(0, 0, 0)), 180, 90);
        assertEquals(set.pitch(), look.rawPitch(set.pitch(), 0f), 1e-4, "sonde posée, souris immobile");
        assertEquals(set.pitch(), look.rawPitch(set.pitch(), set.pitch()), 1e-4, "sonde effacée par un tick");
        assertEquals(set.pitch() + 7f, look.rawPitch(set.pitch() + 7f, set.pitch() + 7f), 1e-4,
                "une rotation posée d'ailleurs se lit telle quelle");
    }

    @Test
    @DisplayName("la souris tenue par un axe compte son mouvement entier et la vue solidaire ne dérive pas")
    void sourisTenue() {
        AttachedLook look = new AttachedLook();
        HeldMouse mouse = new HeldMouse();
        AttachedLook.Angles set = look.follow(0f, 0f, array(seat(0, 0, 0)), 180, 90);
        mouse.keep(set.yaw(), set.pitch());
        double right = 0;
        double up = 0;
        for (int frame = 1; frame <= 300; frame++) {
            float[] pose = array(seat(0, frame * 1.2, frame * 0.7));
            // La souris : +2° à droite, 1° vers le haut, tangage écrêté par Minecraft, entier dans la sonde.
            float yaw = set.yaw() + 2f;
            float xRot = Math.max(-90f, set.pitch() - 1f);
            float raw = look.rawPitch(xRot, -1f);
            HeldMouse.Turn turn = mouse.take(yaw, raw);
            yaw -= turn.yaw();
            raw -= turn.pitch();
            set = look.follow(yaw, raw, pose, 180, 90);
            mouse.keep(set.yaw(), set.pitch());
            Gaze sent = mouse.drain(Gaze.NONE);
            right += sent.mouseRight();
            up += sent.mouseUp();
            assertEquals(0, look.localYaw(), 0.01, "lacet du regard à l'image " + frame);
            assertEquals(0, look.localPitch(), 0.01, "tangage du regard à l'image " + frame);
        }
        assertEquals(600, right, 0.2, "tout le mouvement vers la droite est allé à l'axe");
        assertEquals(300, up, 0.2, "tout le mouvement vers le haut, verticale comprise");
    }

    @Test
    @DisplayName("oubliée, la vue solidaire se reprend du regard du moment")
    void oubli() {
        AttachedLook look = new AttachedLook();
        look.follow(0f, 0f, array(seat(0, 0, 0)), 180, 90);
        assertTrue(look.engaged());
        look.forget();
        assertTrue(!look.engaged());
        look.follow(90f, 0f, array(seat(0, 0, 0)), 180, 90);
        assertEquals(90, look.localYaw(), 0.01);
    }
}
