package dev.axion.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.asset.ModelBounds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-206 D6 : où se pose le véhicule, et la place qu'il y prend. */
class VehiclePlacementTest {

    private static final double EPS = 1.0e-9;

    /** Une caisse de 2 sur 6, l'origine au sol et en arrière de son milieu : de z = -4 (avant) à z = 2. */
    private static final ModelBounds CAMION = new ModelBounds(-1, 0, -4, 1, 2, 2);

    private static VehiclePlacement.Footprint a(float yaw) {
        return VehiclePlacement.footprint(CAMION, new VehiclePlacement.Pose(10, 5, 20, yaw));
    }

    @Test
    @DisplayName("T-406 : au lacet 0 le joueur regarde +Z, et l'avant du véhicule (-Z) aussi")
    void lacetZero() {
        VehiclePlacement.Footprint place = a(0);

        assertEquals(10, place.centerX(), EPS);
        assertEquals(21, place.centerZ(), EPS, "le milieu du modèle, à z = -1, passe devant l'origine");
        assertEquals(1, place.reachX(), EPS);
        assertEquals(3, place.reachZ(), EPS);
        assertEquals(5, place.minY(), EPS);
        assertEquals(7, place.maxY(), EPS);
    }

    @Test
    @DisplayName("T-406 : au lacet 90 le joueur regarde -X, et la longueur du véhicule s'allonge sur X")
    void lacetQuartDeTour() {
        VehiclePlacement.Footprint place = a(90);

        assertEquals(9, place.centerX(), EPS);
        assertEquals(20, place.centerZ(), EPS);
        assertEquals(3, place.reachX(), EPS);
        assertEquals(1, place.reachZ(), EPS);
    }

    @Test
    @DisplayName("T-406 : une boîte qui touche ne gêne pas, une boîte qui entre gêne, sur chaque axe")
    void recouvrement() {
        VehiclePlacement.Footprint place = a(0);

        assertFalse(place.overlaps(11, 5, 20, 12, 6, 21), "à fleur sur +X");
        assertTrue(place.overlaps(10.9, 5, 20, 12, 6, 21));
        assertFalse(place.overlaps(10, 4, 20, 11, 5, 21), "le sol, à fleur");
        assertTrue(place.overlaps(10, 4, 20, 11, 5.01, 21));
        assertFalse(place.overlaps(10, 7, 20, 11, 8, 21), "le plafond, à fleur");
        assertFalse(place.overlaps(10, 5, 24, 11, 6, 25), "à fleur sur +Z");
        assertTrue(place.overlaps(10, 5, 23.9, 11, 6, 25));
    }

    @Test
    @DisplayName("T-406 : en biais, le coin vide de la boîte englobante reste libre")
    void enBiais() {
        ModelBounds barre = new ModelBounds(-0.5, 0, -4, 0.5, 1, 4);
        VehiclePlacement.Footprint place = VehiclePlacement.footprint(barre, new VehiclePlacement.Pose(0, 0, 0, 45));
        double portee = place.reachX();
        assertEquals((0.5 + 4) * Math.sqrt(0.5), portee, EPS);

        // Le long de la barre : au lacet 45, son axe long va vers (-x, +z).
        assertTrue(place.overlaps(-2.2, 0, 1.8, -1.8, 1, 2.2));
        assertTrue(place.overlaps(1.8, 0, -2.2, 2.2, 1, -1.8));
        // Les deux autres coins de la boîte englobante sont loin de la barre.
        assertFalse(place.overlaps(1.8, 0, 1.8, 2.2, 1, 2.2));
        assertFalse(place.overlaps(-2.2, 0, -2.2, -1.8, 1, -1.8));
        // Juste au-delà d'un bout, dans les bornes des deux axes du monde : seul l'axe de la barre le sépare.
        assertFalse(place.overlaps(-3.1, 0, 3.0, -2.9, 1, 3.1));
    }

    @Test
    @DisplayName("T-406 : sur un dessus, la boîte est centrée sur le point visé et posée dessus")
    void surLeSol() {
        VehiclePlacement.Pose pose = VehiclePlacement.pose(CAMION,
                new VehiclePlacement.Target(100.3, 64, -7.8, 0, 1, 0, 64), 90);
        VehiclePlacement.Footprint place = VehiclePlacement.footprint(CAMION, pose);

        assertEquals(100.3, place.centerX(), EPS);
        assertEquals(-7.8, place.centerZ(), EPS);
        assertEquals(64 + VehiclePlacement.CLEARANCE, place.minY(), EPS);
        assertEquals(90f, pose.yaw());
    }

    @Test
    @DisplayName("T-406 : un véhicule qui couvrirait le joueur avance devant lui, de ce qu'il faut et pas plus")
    void devantLeJoueur() {
        ModelBounds train = new ModelBounds(-1, 0, -10, 1, 2, 10);
        // Le joueur en (0, 0) regarde +Z et vise le sol à trois blocs devant lui.
        VehiclePlacement.Pose pose = VehiclePlacement.pose(train,
                new VehiclePlacement.Target(0, 0, 3, 0, 1, 0, 0), 0);
        VehiclePlacement.Pose avance = VehiclePlacement.inFrontOf(train, pose, -0.3, 0, -0.3, 0.3, 1.8, 0.3);
        VehiclePlacement.Footprint place = VehiclePlacement.footprint(train, avance);

        assertEquals(0.3 + VehiclePlacement.CLEARANCE, place.centerZ() - place.reachZ(), EPS);
        assertEquals(0, place.centerX(), EPS);
        assertFalse(place.overlaps(-0.3, 0, -0.3, 0.3, 1.8, 0.3));
    }

    @Test
    @DisplayName("T-406 : le recul suit le regard, et ne change rien quand le joueur n'est pas couvert")
    void devantLeJoueurSelonLeRegard() {
        ModelBounds train = new ModelBounds(-1, 0, -10, 1, 2, 10);
        // Au lacet 90, le joueur regarde -X.
        VehiclePlacement.Pose pose = VehiclePlacement.pose(train,
                new VehiclePlacement.Target(-3, 0, 0, 0, 1, 0, 0), 90);
        VehiclePlacement.Footprint place = VehiclePlacement.footprint(train,
                VehiclePlacement.inFrontOf(train, pose, -0.3, 0, -0.3, 0.3, 1.8, 0.3));
        assertEquals(-0.3 - VehiclePlacement.CLEARANCE, place.centerX() + place.reachX(), EPS);

        // Un véhicule court, loin devant : la pose ne bouge pas.
        VehiclePlacement.Pose loin = VehiclePlacement.pose(CAMION,
                new VehiclePlacement.Target(0, 0, 8, 0, 1, 0, 0), 0);
        assertEquals(loin, VehiclePlacement.inFrontOf(CAMION, loin, -0.3, 0, -0.3, 0.3, 1.8, 0.3));
        // Un véhicule entièrement sous les pieds du joueur ne le couvre pas.
        VehiclePlacement.Pose dessous = new VehiclePlacement.Pose(0, -5, 0, 0);
        assertEquals(dessous, VehiclePlacement.inFrontOf(CAMION, dessous, -0.3, 0, -0.3, 0.3, 1.8, 0.3));
    }

    @Test
    @DisplayName("T-406 : sous un plafond, la boîte pend sous le point visé")
    void sousUnPlafond() {
        VehiclePlacement.Footprint place = VehiclePlacement.footprint(CAMION, VehiclePlacement.pose(CAMION,
                new VehiclePlacement.Target(0, 80, 0, 0, -1, 0, 79), 0));

        assertEquals(80 - VehiclePlacement.CLEARANCE, place.maxY(), EPS);
    }

    @Test
    @DisplayName("T-406 : contre un côté, la boîte s'écarte de la paroi de toute sa demi-étendue")
    void contreUnMur() {
        VehiclePlacement.Footprint nord = VehiclePlacement.footprint(CAMION, VehiclePlacement.pose(CAMION,
                new VehiclePlacement.Target(3.4, 70.6, 12, 0, 0, -1, 70), 0));
        assertEquals(12 - VehiclePlacement.CLEARANCE, nord.centerZ() + nord.reachZ(), EPS);
        assertEquals(3.4, nord.centerX(), EPS);
        assertEquals(70 + VehiclePlacement.CLEARANCE, nord.minY(), EPS);

        VehiclePlacement.Footprint est = VehiclePlacement.footprint(CAMION, VehiclePlacement.pose(CAMION,
                new VehiclePlacement.Target(5, 70.6, 2.5, 1, 0, 0, 70), 0));
        assertEquals(5 + VehiclePlacement.CLEARANCE, est.centerX() - est.reachX(), EPS);
        assertEquals(2.5, est.centerZ(), EPS);
    }

    @Test
    @DisplayName("T-1212 : sur un rail qui monte, le véhicule se pose cabré de la pente, son nœud sur la normale du rail")
    void surUnRailQuiMonte() {
        double lean = 0.4 * Math.sqrt(0.5);
        double rail = 64 + dev.axion.world.RailBlockPaths.RAIL_HEIGHT + 0.5;
        // Le joueur regarde +Z : le rail qui monte vers le sud lève l'avant, celui qui monte vers le nord le baisse.
        VehiclePlacement.Pose monte = VehiclePlacement.onRail(
                dev.axion.world.RailBlockPaths.Shape.ASCENDING_SOUTH, 0, 64, 0, 10f, 0.4);
        assertEquals(new VehiclePlacement.Pose(0.5, rail + lean, 0.5 - lean, 0f, 45f), monte);
        VehiclePlacement.Pose descend = VehiclePlacement.onRail(
                dev.axion.world.RailBlockPaths.Shape.ASCENDING_NORTH, 0, 64, 0, 10f, 0.4);
        assertEquals(new VehiclePlacement.Pose(0.5, rail + lean, 0.5 + lean, 0f, -45f), descend);
        // Vers l'est, le regard à l'est (lacet −90) puis à l'ouest.
        assertEquals(45f, VehiclePlacement.onRail(
                dev.axion.world.RailBlockPaths.Shape.ASCENDING_EAST, 0, 64, 0, -90f, 0.4).climb());
        assertEquals(-45f, VehiclePlacement.onRail(
                dev.axion.world.RailBlockPaths.Shape.ASCENDING_EAST, 0, 64, 0, 90f, 0.4).climb());
        assertEquals(0f, VehiclePlacement.onRail(
                dev.axion.world.RailBlockPaths.Shape.NORTH_SOUTH, 0, 64, 0, 0f, 0.4).climb());
    }

    @Test
    @DisplayName("T-1212 : cabrée, sa boîte suit la pente et ne prend ni le sol sous elle ni l'air au-dessus")
    void placeSurUnePente() {
        // Une caisse de 1 × 1 × 4 dont le bas touche le rail, le joueur vers +Z, l'avant en haut.
        ModelBounds caisse = new ModelBounds(-0.5, 0, -2, 0.5, 1, 2);
        VehiclePlacement.Room place = VehiclePlacement.room(caisse, new VehiclePlacement.Pose(0, 0, 0, 0f, 45f));
        double c = Math.sqrt(0.5);
        assertEquals(0.5, place.reachX(), EPS);
        assertEquals(-2 * c, place.minY(), EPS);
        assertEquals(3 * c, place.maxY(), EPS);
        assertEquals(2.5 * c, place.reachZ(), EPS);
        assertEquals(-0.5 * c, place.centerZ(), EPS, "la normale penche vers le bas de la pente");
        // La marche de la pente, dont le coin touche le plan du bas, ne la recoupe pas ; à plat, elle la recoupait.
        assertFalse(place.overlaps(-1, 0, 1, 1, 1, 2), "la marche devant");
        assertTrue(VehiclePlacement.room(caisse, new VehiclePlacement.Pose(0, 0, 0, 0f)).overlaps(-1, 0, 1, 1, 1, 2));
        assertTrue(place.overlaps(-1, 0.1, 1, 1, 1.1, 2), "un bloc qui dépasse la pente");
        assertFalse(place.overlaps(-1, 1, -2, 1, 2, -1), "l'air au-dessus de l'arrière");
        assertTrue(place.overlaps(-0.1, 0.5, -0.4, 0.1, 0.6, -0.3), "dans la caisse");
    }
}
