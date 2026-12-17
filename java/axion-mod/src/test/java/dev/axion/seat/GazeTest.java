package dev.axion.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.Seating;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-208 D4, T-452 : le regard et la souris d'une entrée, leur quantification, leur bornage et la vue tenue. */
class GazeTest {

    private static final double UN_PAS = 360.0 / 65536.0;

    private static Seating.Seat siege(boolean regard, Seating.Mouse... souris) {
        List<Seating.Axis> axes = new java.util.ArrayList<>();
        for (Seating.Mouse mouvement : souris) {
            axes.add(new Seating.Axis(mouvement.key(), null, axes.size(), Seating.AxisMode.PROGRESSIVE, -1, 1, 0, 0, 0,
                    new double[0], 0, 0, mouvement, 0.01));
        }
        return new Seating.Seat("tireur", 0, true, List.of(), 0, List.of(), null, axes, regard);
    }

    private static double yaw(Gaze gaze) {
        return Math.toDegrees(gaze.yawRadians());
    }

    private static double pitch(Gaze gaze) {
        return Math.toDegrees(gaze.pitchRadians());
    }

    @Test
    @DisplayName("le regard tient sur seize bits : lacet replié dans [-180°, 180°[, tangage borné à 90°")
    void quantification() {
        assertEquals(30.0, yaw(Gaze.look(30, -12)), UN_PAS);
        assertEquals(-12.0, pitch(Gaze.look(30, -12)), UN_PAS);
        assertEquals(-170.0, yaw(Gaze.look(190, 0)), UN_PAS);
        assertEquals(10.0, yaw(Gaze.look(-710, 0)), UN_PAS);
        assertEquals(-180.0, yaw(Gaze.look(180, 0)), UN_PAS);
        assertEquals(-180.0, yaw(Gaze.look(179.9999, 0)), UN_PAS, "l'arrondi au demi-tour se replie");
        assertEquals(90.0, pitch(Gaze.look(0, 120)), 1e-4, "le radian d'un float");
        assertEquals(-90.0, pitch(Gaze.look(0, -120)), 1e-4);
        assertEquals(Gaze.NONE, Gaze.look(Double.NaN, Double.POSITIVE_INFINITY));
        Gaze regard = Gaze.look(-33.3, 41.7);
        assertEquals(regard, Gaze.look(yaw(regard), pitch(regard)), "requantifié, il ne bouge plus");
    }

    @Test
    @DisplayName("la souris d'une entrée se compte en 1/128 de degré, bornée à 255 degrés")
    void souris() {
        Gaze bouge = Gaze.NONE.withMouse(2.5, -0.25);
        assertEquals(2.5, bouge.mouseRight());
        assertEquals(-0.25, bouge.mouseUp());
        assertTrue(bouge.moved());
        assertFalse(Gaze.look(10, 10).moved());
        assertEquals(Short.MAX_VALUE, Gaze.NONE.withMouse(1000, 0).mouseX());
        assertEquals(-Short.MAX_VALUE, Gaze.NONE.withMouse(0, -1000).mouseY());
    }

    @Test
    @DisplayName("le regard se lit dans le repère du siège : avant -Z, positif à droite et vers le haut")
    void repereDuSiege() {
        float[] droit = {0f, 0f, 0f, 1f};
        // Le lacet de Minecraft vaut 180 vers -Z.
        assertEquals(Gaze.NONE, Gaze.seen(180f, 0f, droit));
        assertEquals(90.0, yaw(Gaze.seen(-90f, 0f, droit)), 0.01, "vers +X, à droite");
        assertEquals(-90.0, yaw(Gaze.seen(90f, 0f, droit)), 0.01, "vers -X, à gauche");
        assertEquals(30.0, pitch(Gaze.seen(180f, -30f, droit)), 0.01, "le tangage de Minecraft est positif en bas");
        // Siège tourné d'un quart de tour : son avant -Z vise -X, où Minecraft compte 90.
        float demi = (float) Math.sqrt(0.5);
        float[] quart = {0f, demi, 0f, demi};
        assertEquals(0.0, yaw(Gaze.seen(90f, 0f, quart)), 0.01);
        assertEquals(90.0, yaw(Gaze.seen(180f, 0f, quart)), 0.01);
    }

    @Test
    @DisplayName("R-1110 : le regard ne reste que pour un siège qui le demande, la souris que pour un axe qui la suit")
    void bornageAuSiege() {
        VehicleInput entree = VehicleInput.NONE.withGaze(Gaze.look(45, 10).withMouse(3, -4));
        assertEquals(VehicleInput.NONE, entree.sanitized(siege(false)));
        assertEquals(VehicleInput.NONE.withGaze(Gaze.look(45, 10)), entree.sanitized(siege(true)));
        assertEquals(VehicleInput.NONE.withGaze(Gaze.NONE.withMouse(3, 0)),
                entree.sanitized(siege(false, Seating.Mouse.X)));
        assertEquals(VehicleInput.NONE.withGaze(Gaze.NONE.withMouse(0, -4)),
                entree.sanitized(siege(false, Seating.Mouse.Y)));
        assertEquals(entree, entree.sanitized(siege(true, Seating.Mouse.X, Seating.Mouse.Y)));
    }

    @Test
    @DisplayName("ADR-168 D3 : un tour de tête laisse l'entrée calme ; une souris qui bouge, non")
    void calme() {
        VehicleInput tenue = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 3);
        VehicleInput avant = tenue.withGaze(Gaze.look(10, 0).withMouse(1, 1));
        assertTrue(tenue.withGaze(Gaze.look(80, 5)).quietAfter(avant), "seuls le regard et la souris d'avant changent");
        assertFalse(avant.quietAfter(avant), "la souris bouge : la retenir la perdrait");
        assertFalse(new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, 3).quietAfter(avant));
        assertFalse(tenue.quietAfter(null));
    }

    @Test
    @DisplayName("le contact, les axes et le tangage gardent le regard ; l'API ne le porte pas avec les contrôles")
    void leRegardSuitLEntree() {
        VehicleInput entree = VehicleInput.NONE.withGaze(Gaze.look(45, 10).withMouse(3, -4));
        Gaze regard = entree.gaze();
        assertEquals(regard, entree.withIgnition(true).withMotors(1).gaze());
        assertEquals(regard, entree.withAttitude(1f, 0f, 0f).gaze());
        Seating.Axis gaz = new Seating.Axis("gaz", Seating.Control.THROTTLE, 0, Seating.AxisMode.PROGRESSIVE, 0, 1, 0,
                1, 0, new double[0], 1, 0);
        assertEquals(regard, entree.withAxes(List.of(gaz), axe -> 0.5).gaze());
    }

    @Test
    @DisplayName("la vue tenue rend à la caméra ce que la souris a tourné, et le compte pour l'entrée")
    void vueTenue() {
        HeldMouse souris = new HeldMouse();
        assertEquals(HeldMouse.Turn.NONE, souris.take(50f, 0f), "rien de gardé, rien à rendre");
        souris.keep(179f, 10f);
        HeldMouse.Turn tour = souris.take(-179f, 7f);
        assertEquals(2f, tour.yaw(), 1e-4f, "par le plus court chemin, deux degrés à droite");
        assertEquals(-3f, tour.pitch(), 1e-4f);
        souris.take(180f, 10f);
        Gaze envoyee = souris.drain(Gaze.look(20, 0));
        assertEquals(3.0, envoyee.mouseRight(), 1e-4, "deux images s'ajoutent");
        assertEquals(3.0, envoyee.mouseUp(), 1e-4, "monter la vue est un mouvement vers le haut");
        assertEquals(20.0, yaw(envoyee), UN_PAS);
        assertFalse(souris.drain(Gaze.NONE).moved(), "envoyé une fois");

        // Ce qu'un pas de 1/128 ne porte pas s'accumule au lieu de se perdre.
        double somme = 0;
        for (int i = 0; i < 100; i++) {
            souris.keep(0f, 0f);
            souris.take(0.003f, 0f);
            somme += souris.drain(Gaze.NONE).mouseRight();
        }
        assertEquals(0.3, somme, 0.01);

        souris.keep(0f, 0f);
        souris.take(5f, 0f);
        souris.forget();
        assertFalse(souris.drain(Gaze.NONE).moved());
    }
}
