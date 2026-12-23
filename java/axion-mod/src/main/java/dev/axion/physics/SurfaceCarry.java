package dev.axion.physics;

import dev.axion.asset.Anatomy;
import dev.axion.definition.MovingSurfaces;
import dev.axion.entity.BodyFrame;
import java.util.List;

/**
 * Ce qu'une surface mobile ajoute au portage d'une entité (CAP-78, ADR-216 D7, R-639) : un joueur, un mob ou un item posé
 * sur un tapis avance de la vitesse de la bande, en plus de ce que le corps qui le porte a bougé. Logique pure, sans Forge :
 * le serveur, le client qui porte son joueur et le monde prédit la font de même.
 *
 * <p>Le natif monte la surface sur les colliders que porte son node, lui ou un descendant sur le même corps ; sa vitesse et
 * son +Y sont au repère du node, que la pose de repos tourne dans celui du corps (ADR-216, précisions de la tranche 3). Une
 * face entraîne quand sa normale sortante est à moins de {@code max_angle} du +Y du node ; la vitesse se projette alors sur
 * le plan de la face. Ici, le même calcul, sur la pose du corps que le portage lit et sur le collider que le balayage de
 * collision a touché. Quand deux surfaces couvrent un même collider, celle que le natif retient : la dernière déclarée dont
 * la commande n'est pas nulle.
 */
public final class SurfaceCarry {

    /** La durée d'un tick, en secondes : la vitesse d'une surface, en blocs par seconde, devient un pas par tick. */
    public static final double TICK_SECONDS = 1.0 / 20.0;

    private SurfaceCarry() {}

    /** Pourquoi une entité portée est, ou n'est pas, entraînée par une surface à ce tick ; ce que dit le diagnostic. */
    public enum Reason {
        /** Entraînée. */
        DRIVEN("entraînée"),
        /** Le collider sous elle ne porte aucune surface mobile. */
        NO_SURFACE("aucune surface sous elle"),
        /** Sa surface est arrêtée (commande 0). */
        STOPPED("surface arrêtée"),
        /** Elle touche une face que {@code max_angle} n'admet pas : le flanc ou le dessous d'un tapis. */
        FACE("face non admise par max_angle"),
        /** Au-delà de {@code physics.carry_max_entities} pour son assembly : ni portée, ni entraînée. */
        OVER_CAP("au-delà de physics.carry_max_entities"),
        /** Le gouverneur, à son deuxième palier, coupe le transport des entités autres que les joueurs (ADR-216 Q4). */
        GOVERNOR("transport coupé par le palier du gouverneur");

        private final String said;

        Reason(String said) {
            this.said = said;
        }

        /** {@return ce que le diagnostic en dit, en français} */
        public String said() {
            return said;
        }
    }

    /**
     * Ce qu'une surface fait d'une entité portée à ce tick.
     *
     * @param reason pourquoi elle est, ou n'est pas, entraînée
     * @param surface le rang de la surface sous elle, {@code -1} sans
     * @param velocity la vitesse de la surface au monde, projetée sur la face, en blocs par seconde ; nulle sauf
     *     {@link Reason#DRIVEN}
     */
    public record Drive(Reason reason, int surface, double[] velocity) {

        /** Aucune surface sous elle. */
        public static final Drive NONE = new Drive(Reason.NO_SURFACE, -1, new double[3]);

        /** Copie la vitesse. */
        public Drive {
            velocity = velocity.clone();
        }

        @Override
        public double[] velocity() {
            return velocity.clone();
        }

        /** {@return vrai si la surface l'entraîne} */
        public boolean driven() {
            return reason == Reason.DRIVEN;
        }

        /** {@return la même surface, non entraînée pour cette raison : vitesse nulle} */
        public Drive withheld(Reason why) {
            return new Drive(why, surface, new double[3]);
        }

        /** {@return son pas pour un tick, en blocs, au monde : {@code vitesse × 1/20 s}} */
        public double[] perTick() {
            return new double[] {velocity[0] * TICK_SECONDS, velocity[1] * TICK_SECONDS, velocity[2] * TICK_SECONDS};
        }
    }

    /**
     * {@return le rang de la surface qui entraîne ce collider, {@code -1} sans} La dernière déclarée dont la commande n'est
     * pas nulle et dont le node porte le collider, lui ou un ancêtre de son node porteur, sur le même corps ; sans surface
     * de commande non nulle, la dernière qui le couvre, pour que le diagnostic dise « arrêtée ».
     *
     * @param anatomy les nodes de l'asset sous la definition compilée
     * @param body le rang du corps touché
     * @param collider le rang du collider touché parmi ceux de ce corps
     * @param nodes le node de chaque surface, dans l'ordre de la definition, {@code -1} s'il n'est pas résolu
     * @param commands la commande de chaque surface, dans le même ordre ; plus courte, les manquantes valent 0
     */
    public static int surfaceOf(Anatomy anatomy, int body, int collider, int[] nodes, float[] commands) {
        int carrier = anatomy.carrier(body, collider);
        if (carrier < 0) {
            return -1;
        }
        int running = -1;
        int covering = -1;
        for (int rank = 0; rank < nodes.length; rank++) {
            int node = nodes[rank];
            if (node < 0 || anatomy.body(node) != body || !descends(anatomy, carrier, node)) {
                continue;
            }
            covering = rank;
            if (rank < commands.length && commands[rank] != 0f) {
                running = rank;
            }
        }
        return running >= 0 ? running : covering;
    }

    private static boolean descends(Anatomy anatomy, int carrier, int node) {
        for (int at = carrier; at >= 0; at = anatomy.parent(at)) {
            if (at == node) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return la vitesse au monde, en blocs par seconde, qu'une surface donne sur une face de cette normale, projetée sur le
     * plan de la face ; {@code null} si la face n'entraîne pas} {@code R_corps · R_node · vitesse · commande}, admise quand
     * {@code (R_corps · R_node · +Y) · n ≥ cos(max_angle)} — le même test que le crochet de contact natif.
     *
     * @param poses la pose de chaque corps, à la queue leu leu ({@link BodyFrame#POSE})
     * @param body le rang du corps qui porte la surface
     * @param nodeRotation la rotation de repos du node dans le repère du corps, {@code x, y, z, w}
     * @param velocity la vitesse de la surface pour une commande de 1, au repère du node
     * @param maxAngle l'angle maximal des faces qui entraînent, en radians
     * @param command la commande, dans [−1 ; 1]
     * @param normal la normale de la face, unitaire, du collider vers l'entité
     */
    public static double[] faceVelocity(double[] poses, int body, float[] nodeRotation, float[] velocity,
            double maxAngle, double command, double[] normal) {
        int at = body * BodyFrame.POSE;
        double[] up = BodyFrame.rotate(nodeRotation[0], nodeRotation[1], nodeRotation[2], nodeRotation[3], 0.0, 1.0, 0.0);
        up = BodyFrame.rotate(poses[at + 3], poses[at + 4], poses[at + 5], poses[at + 6], up[0], up[1], up[2]);
        if (up[0] * normal[0] + up[1] * normal[1] + up[2] * normal[2] < Math.cos(maxAngle)) {
            return null;
        }
        double[] world = BodyFrame.rotate(nodeRotation[0], nodeRotation[1], nodeRotation[2], nodeRotation[3],
                velocity[0] * command, velocity[1] * command, velocity[2] * command);
        world = BodyFrame.rotate(poses[at + 3], poses[at + 4], poses[at + 5], poses[at + 6], world[0], world[1], world[2]);
        double along = world[0] * normal[0] + world[1] * normal[1] + world[2] * normal[2];
        return new double[] {world[0] - along * normal[0], world[1] - along * normal[1], world[2] - along * normal[2]};
    }

    /**
     * {@return ce que la surface sous une entité portée fait d'elle} Sans surface déclarée, {@link Drive#NONE}, sans
     * autre calcul : une assembly sans tapis ne paie que cette lecture.
     *
     * @param surfaces les surfaces de la definition
     * @param nodes le node de chaque surface, {@code -1} s'il n'est pas résolu
     * @param commands la commande de chaque surface, telle que le serveur l'annonce
     * @param anatomy les nodes de l'asset sous la definition compilée
     * @param poses la pose de chaque corps
     * @param body le rang du corps touché
     * @param collider le rang du collider touché parmi ceux de ce corps, {@code -1} inconnu
     * @param normal la normale de la face touchée, du collider vers l'entité ; {@code null} inconnue
     */
    public static Drive resolve(List<MovingSurfaces.Surface> surfaces, int[] nodes, float[] commands, Anatomy anatomy,
            double[] poses, int body, int collider, double[] normal) {
        if (surfaces.isEmpty() || collider < 0 || normal == null || poses == null
                || (body + 1) * BodyFrame.POSE > poses.length) {
            return Drive.NONE;
        }
        int rank = surfaceOf(anatomy, body, collider, nodes, commands);
        if (rank < 0) {
            return Drive.NONE;
        }
        float command = rank < commands.length ? commands[rank] : 0f;
        if (command == 0f) {
            return new Drive(Reason.STOPPED, rank, new double[3]);
        }
        MovingSurfaces.Surface surface = surfaces.get(rank);
        double[] velocity = faceVelocity(poses, body, anatomy.rotation(nodes[rank]), surface.velocity(),
                surface.maxAngle(), command, normal);
        return velocity == null ? new Drive(Reason.FACE, rank, new double[3]) : new Drive(Reason.DRIVEN, rank, velocity);
    }

    /**
     * {@return le node de chaque surface parmi ceux de l'asset, {@code -1} pour un node absent}
     *
     * @param surfaces les surfaces de la definition
     * @param names les noms des nodes de l'asset, dans leur ordre
     */
    public static int[] nodes(List<MovingSurfaces.Surface> surfaces, List<String> names) {
        int[] nodes = new int[surfaces.size()];
        for (int rank = 0; rank < nodes.length; rank++) {
            nodes[rank] = names.indexOf(surfaces.get(rank).node());
        }
        return nodes;
    }

    /**
     * {@return la vitesse qu'un joueur qui quitte son support en l'air emporte, en blocs par tick : l'horizontale de ce que le
     * portage l'a déplacé à ce tick, le corps et la surface ensemble} La verticale est la sienne : sauter d'un escalator
     * n'ajoute pas la montée de ses marches au saut.
     *
     * @param carried le déplacement du portage à ce tick, au monde, en blocs
     */
    public static double[] jumpKeeps(double[] carried) {
        return new double[] {carried[0], 0.0, carried[2]};
    }
}
