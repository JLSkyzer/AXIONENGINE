package dev.axion.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.axion.asset.Anatomy;
import dev.axion.definition.Seating;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-158 D3, T-440 : un siège à la pose de son corps, composée avec la sienne dans ce corps. */
class SeatPlacementTest {

    private static final float DEMI = (float) Math.sqrt(0.5);

    /** Une racine au corps 0 ; un siège à (1, 0,5, 0) dans le corps 0 ; un autre au corps 1, en son origine. */
    private static Anatomy anatomie() {
        float[] poses = {
            0, 0, 0, 0, 0, 0, 1,
            1, 0.5f, 0, 0, 0, 0, 1,
            0, 0, 0, 0, 0, 0, 1,
            0, 0, 0, 0, 0, 0, 1
        };
        return Anatomy.of(new int[] {-1, 0, 0, 0}, new int[] {0, 0, 1, -1}, poses, new int[][] {{0}, {2}});
    }

    private static void proche(double attendu, double obtenu, String quoi) {
        assertEquals(attendu, obtenu, 1e-5, quoi);
    }

    @Test
    @DisplayName("ADR-158 D3 : le lacet de Minecraft d'une orientation est celui de son avant, le -Z")
    void lacet() {
        // Identité : l'avant vers le nord, lacet 180 ; demi-tour autour de Y : vers le sud, 0 ; quart de tour à gauche
        // (autour de +Y) : vers l'ouest, 90.
        proche(180.0, Math.abs(SeatPlacement.yaw(new float[] {0f, 0f, 0f, 1f})), "nord");
        proche(0.0, SeatPlacement.yaw(new float[] {0f, 1f, 0f, 0f}), "sud");
        proche(90.0, SeatPlacement.yaw(new float[] {0f, DEMI, 0f, DEMI}), "ouest");
    }

    @Test
    @DisplayName("ADR-209 D3, T-458 : dressé à la verticale, le lacet est le cap d'où l'avant arrive, lu sur le haut")
    void lacetALaVerticale() {
        // Vers l'ouest (lacet 90, un quart de tour autour de +Y), puis cabré d'un quart de tour (autour de +X) : nez en
        // haut, le haut regarde vers l'est ; un cabré négatif : nez en bas, le haut regarde vers l'ouest.
        float[] ouest = {0f, DEMI, 0f, DEMI};
        float[] nezEnHaut = SeatPlacement.multiply(ouest, new float[] {DEMI, 0f, 0f, DEMI});
        float[] nezEnBas = SeatPlacement.multiply(ouest, new float[] {-DEMI, 0f, 0f, DEMI});
        assertEquals(90.0, SeatPlacement.yaw(nezEnHaut), 1e-3, "nez en haut");
        assertEquals(90.0, SeatPlacement.yaw(nezEnBas), 1e-3, "nez en bas");
    }

    @Test
    @DisplayName("T-950 : un node que la tôle a déplacé se pose à son repos plus le décalage, dans le repère de son corps ;"
            + " sa rotation reste")
    void suitLaTole() {
        // Le corps tourné d'un quart de tour autour de y : le siège de repos (1, 0,5, 0) enfoncé de 0,2 en x est à
        // (0,8, 0,5, 0) dans le corps, soit (0, 0,5, −0,8) dans le monde.
        SeatPlacement.BodyPose corps = new SeatPlacement.BodyPose(10, 64, -3, new float[] {0, DEMI, 0, DEMI});
        SeatPlacement.Pose enfonce = SeatPlacement.place(anatomie(), 1, List.of(corps, corps), new float[] {-0.2f, 0f, 0f});
        proche(10.0, enfonce.x(), "x");
        proche(64.5, enfonce.y(), "y");
        proche(-3.8, enfonce.z(), "z");
        SeatPlacement.Pose repos = SeatPlacement.place(anatomie(), 1, List.of(corps, corps));
        proche(-4.0, repos.z(), "sans décalage, comme avant");
        for (int i = 0; i < 4; i++) {
            assertEquals(repos.rotation()[i], enfonce.rotation()[i], 1e-6, "la rotation du node ne suit pas la tôle");
        }
        SeatPlacement.Pose nul = SeatPlacement.place(anatomie(), 1, List.of(corps, corps), new float[3]);
        proche(repos.x(), nul.x(), "un décalage nul est le repos");
        assertNull(SeatPlacement.place(anatomie(), 3, List.of(corps, corps), new float[] {1f, 1f, 1f}),
                "un node sans corps n'a pas de pose, décalé ou non");
    }

    @Test
    @DisplayName("T-440 : le siège suit la position et l'orientation de son corps")
    void suitLeCorps() {
        // Le corps tourné d'un quart de tour autour de y : (1, 0,5, 0) devient (0, 0,5, −1).
        SeatPlacement.BodyPose corps = new SeatPlacement.BodyPose(10, 64, -3, new float[] {0, DEMI, 0, DEMI});
        SeatPlacement.Pose siege = SeatPlacement.place(anatomie(), 1, List.of(corps));
        proche(10, siege.x(), "x");
        proche(64.5, siege.y(), "y");
        proche(-4, siege.z(), "z");
        proche(DEMI, siege.rotation()[1], "orientation du corps");
        proche(DEMI, siege.rotation()[3], "orientation du corps");
    }

    @Test
    @DisplayName("T-440 : un siège porté par un corps secondaire suit ce corps")
    void corpsSecondaire() {
        SeatPlacement.BodyPose racine = new SeatPlacement.BodyPose(0, 0, 0, new float[] {0, 0, 0, 1});
        // Le second corps à (2, 0, 0) de la racine, elle-même tournée d'un demi-tour autour de y.
        SeatPlacement.BodyPose tournee = new SeatPlacement.BodyPose(5, 0, 0, new float[] {0, 1, 0, 0});
        SeatPlacement.BodyPose second = SeatPlacement.compose(tournee, new double[] {2, 0, 0}, new float[] {0, 0, 0, 1});
        proche(3, second.x(), "le demi-tour renvoie le décalage vers −x");
        SeatPlacement.Pose siege = SeatPlacement.place(anatomie(), 2, List.of(racine, second));
        proche(3, siege.x(), "x");
        proche(0, siege.z(), "z");
    }

    @Test
    @DisplayName("ADR-158 D3 : un node sans pose, ou un corps inconnu, ne se place pas")
    void sansPose() {
        SeatPlacement.BodyPose corps = new SeatPlacement.BodyPose(0, 0, 0, new float[] {0, 0, 0, 1});
        assertNull(SeatPlacement.place(anatomie(), 3, List.of(corps)), "chaîne rompue");
        assertNull(SeatPlacement.place(anatomie(), 2, List.of(corps)), "le corps 1 manque");
        List<SeatPlacement.BodyPose> inconnu = new ArrayList<>(Arrays.asList(corps, null));
        assertNull(SeatPlacement.place(anatomie(), 2, inconnu), "sa pose n'est pas connue");
        assertNull(SeatPlacement.place(anatomie(), 9, List.of(corps)), "hors de la table");
    }

    @Test
    @DisplayName("T-444 : le siège retrouvé par son nom s'il est libre, sinon le premier libre")
    void siegeRetrouve() {
        Seating seating = sieges();
        SeatOccupancy table = new SeatOccupancy(2);
        assertEquals(1, SeatPlacement.seatFor(seating, table, "passager"));
        assertEquals(0, SeatPlacement.seatFor(seating, table, null));
        assertEquals(0, SeatPlacement.seatFor(seating, table, "disparu"), "un siège retiré de la definition");
        table.sit(4, 1);
        assertEquals(0, SeatPlacement.seatFor(seating, table, "passager"), "pris : le premier libre");
        table.sit(5, 0);
        assertEquals(SeatOccupancy.FREE, SeatPlacement.seatFor(seating, table, "passager"), "aucun libre");
    }

    @Test
    @DisplayName("ADR-175 D5 : à la reliure, un occupant déplacé ne prend pas le siège d'un autre qui existe encore")
    void reliureParNom() {
        Seating avant = nommes("conducteur", "passager", "tireur");
        Seating apres = nommes("passager", "tireur", "arriere");
        SeatOccupancy table = SeatPlacement.remap(avant, apres, new int[] {10, 20, SeatOccupancy.FREE}, memes(avant));
        assertEquals(20, table.occupant(0), "« passager » garde son siège");
        assertEquals(10, table.occupant(1), "« conducteur » disparu : le premier libre");
        assertEquals(SeatOccupancy.FREE, table.occupant(2));

        // Un siège de trop : celui dont le siège n'existe plus reste debout, les autres gardent le leur.
        SeatOccupancy court = SeatPlacement.remap(avant, nommes("tireur", "passager"), new int[] {10, 20, 30},
                memes(avant));
        assertEquals(30, court.occupant(0));
        assertEquals(20, court.occupant(1));
        assertEquals(SeatOccupancy.FREE, court.seatOf(10), "plus de place");

        // Un siège libre ou perdu n'a personne à déplacer.
        SeatOccupancy vide = SeatPlacement.remap(avant, apres,
                new int[] {SeatOccupancy.LOST, SeatOccupancy.FREE, 30}, memes(avant));
        assertEquals(30, vide.occupant(1));
        assertEquals(SeatOccupancy.FREE, vide.occupant(0));
    }

    @Test
    @DisplayName("ADR-175 D3 : un siège renommé par la migration garde son occupant")
    void reliureSiegeRenomme() {
        SeatOccupancy table = SeatPlacement.remap(nommes("conducteur", "passager"), nommes("conducteur", "copilote"),
                new int[] {SeatOccupancy.FREE, 20}, java.util.Map.of("conducteur", "conducteur", "passager", "copilote"));
        assertEquals(20, table.occupant(1));
        assertEquals(SeatOccupancy.FREE, table.occupant(0));
    }

    private static java.util.Map<String, String> memes(Seating sieges) {
        java.util.Map<String, String> memes = new java.util.HashMap<>();
        sieges.seats().forEach(siege -> memes.put(siege.name(), siege.name()));
        return memes;
    }

    private static Seating nommes(String... noms) {
        List<Seating.Seat> sieges = new ArrayList<>();
        for (int rang = 0; rang < noms.length; rang++) {
            sieges.add(new Seating.Seat(noms[rang], rang + 1, rang == 0, List.of(), 0));
        }
        return new Seating(sieges, List.of(), List.of());
    }

    private static Seating sieges() {
        return new Seating(List.of(
                new Seating.Seat("conducteur", 1, true, List.of(), 0),
                new Seating.Seat("passager", 2, false, List.of(), 0)), List.of(), List.of());
    }

    @Test
    @DisplayName("ADR-158 D3 : la composition des quaternions suit l'ordre corps puis node")
    void ordre() {
        // Un quart de tour en y suivi d'un quart de tour en x : appliqué à x̂, il donne −ẑ.
        float[] y = {0, DEMI, 0, DEMI};
        float[] x = {DEMI, 0, 0, DEMI};
        float[] compose = SeatPlacement.multiply(y, x);
        float[] image = SeatPlacement.rotate(compose, new float[] {1, 0, 0});
        proche(0, image[0], "x");
        proche(0, image[1], "y");
        proche(-1, image[2], "z");
        float[] versY = SeatPlacement.rotate(compose, new float[] {0, 1, 0});
        proche(1, versY[0], "ŷ tourné en x puis en y : x̂");
    }
}
