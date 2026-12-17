package dev.axion.entity;

import dev.axion.asset.ModelBounds;

/**
 * Où se pose un véhicule qu'on place avec son objet, et la place qu'il y prend (ADR-206). Le véhicule regarde où
 * regarde le joueur — l'avant d'une assembly est son -Z (6.5) —, il touche la face visée sans la traverser, et sa place
 * est la boîte de son modèle tournée de ce lacet. Logique pure, sans Forge.
 */
public final class VehiclePlacement {

    /** Jeu laissé entre le véhicule et la surface qu'il touche, en blocs : il s'y pose de lui-même. */
    public static final double CLEARANCE = 0.05;

    /** Recouvrement en deçà duquel deux boîtes se touchent sans se gêner, en blocs. */
    private static final double TOUCH = 1.0e-6;

    private VehiclePlacement() {}

    /**
     * Une pose.
     *
     * @param x position de l'origine du modèle
     * @param y idem
     * @param z idem
     * @param yaw lacet de Minecraft, en degrés
     */
    public record Pose(double x, double y, double z, float yaw) {}

    /**
     * La face visée.
     *
     * @param hitX point visé
     * @param hitY idem
     * @param hitZ idem
     * @param normalX normale de la face, un axe
     * @param normalY idem
     * @param normalZ idem
     * @param cellY hauteur du bas de la case voisine de la face : le plancher d'un véhicule posé contre un côté
     */
    public record Target(double hitX, double hitY, double hitZ, int normalX, int normalY, int normalZ,
            double cellY) {}

    /**
     * La place d'un véhicule posé : un rectangle tourné dans le plan horizontal, entre deux hauteurs.
     *
     * @param centerX centre du rectangle
     * @param centerZ idem
     * @param halfX demi-largeur le long de l'axe X du modèle
     * @param halfZ demi-longueur le long de l'axe Z du modèle
     * @param cos cosinus du lacet : l'axe X du modèle va vers {@code (-cos, -sin)}, son axe Z vers {@code (sin, -cos)}
     * @param sin sinus du lacet
     * @param minY bas de la boîte
     * @param maxY haut de la boîte
     */
    public record Footprint(double centerX, double centerZ, double halfX, double halfZ, double cos, double sin,
            double minY, double maxY) {

        /** {@return la demi-étendue de la boîte le long de l'axe X du monde} */
        public double reachX() {
            return halfX * Math.abs(cos) + halfZ * Math.abs(sin);
        }

        /** {@return la demi-étendue de la boîte le long de l'axe Z du monde} */
        public double reachZ() {
            return halfX * Math.abs(sin) + halfZ * Math.abs(cos);
        }

        /**
         * {@return vrai si cette place recoupe une boîte alignée aux axes} Deux boîtes qui se touchent ne se recoupent
         * pas. Les axes séparateurs d'un rectangle tourné et d'un rectangle droit sont les quatre de leurs côtés.
         *
         * @param otherMinX borne basse de l'autre boîte
         * @param otherMinY idem
         * @param otherMinZ idem
         * @param otherMaxX borne haute
         * @param otherMaxY idem
         * @param otherMaxZ idem
         */
        public boolean overlaps(double otherMinX, double otherMinY, double otherMinZ, double otherMaxX,
                double otherMaxY, double otherMaxZ) {
            if (maxY <= otherMinY + TOUCH || otherMaxY <= minY + TOUCH) {
                return false;
            }
            double otherX = (otherMinX + otherMaxX) * 0.5;
            double otherZ = (otherMinZ + otherMaxZ) * 0.5;
            double otherHalfX = (otherMaxX - otherMinX) * 0.5;
            double otherHalfZ = (otherMaxZ - otherMinZ) * 0.5;
            double dx = otherX - centerX;
            double dz = otherZ - centerZ;
            double c = Math.abs(cos);
            double s = Math.abs(sin);
            // Les axes du monde.
            if (Math.abs(dx) >= reachX() + otherHalfX - TOUCH || Math.abs(dz) >= reachZ() + otherHalfZ - TOUCH) {
                return false;
            }
            // Les axes du modèle : X vers (-cos, -sin), Z vers (sin, -cos).
            if (Math.abs(-dx * cos - dz * sin) >= halfX + otherHalfX * c + otherHalfZ * s - TOUCH) {
                return false;
            }
            return Math.abs(dx * sin - dz * cos) < halfZ + otherHalfX * s + otherHalfZ * c - TOUCH;
        }
    }

    /**
     * {@return la place qu'un modèle prend à une pose}
     *
     * @param model la boîte du modèle, au repère de l'asset
     * @param pose la pose
     */
    public static Footprint footprint(ModelBounds model, Pose pose) {
        double cos = Math.cos(Math.toRadians(pose.yaw()));
        double sin = Math.sin(Math.toRadians(pose.yaw()));
        double localX = (model.minX() + model.maxX()) * 0.5;
        double localZ = (model.minZ() + model.maxZ()) * 0.5;
        return new Footprint(
                pose.x() - localX * cos + localZ * sin,
                pose.z() - localX * sin - localZ * cos,
                (model.maxX() - model.minX()) * 0.5,
                (model.maxZ() - model.minZ()) * 0.5,
                cos, sin,
                pose.y() + model.minY(),
                pose.y() + model.maxY());
    }

    /**
     * {@return la pose avancée devant un joueur que le véhicule couvrirait, inchangée sinon} Le véhicule regarde où
     * regarde le joueur : il glisse dans ce sens jusqu'à ce que son arrière le dépasse. Sans cela, un modèle plus long
     * que deux fois la portée du joueur ne se poserait nulle part.
     *
     * @param model la boîte du modèle
     * @param pose la pose contre la face visée
     * @param minX borne basse de la boîte du joueur
     * @param minY idem
     * @param minZ idem
     * @param maxX borne haute
     * @param maxY idem
     * @param maxZ idem
     */
    public static Pose inFrontOf(ModelBounds model, Pose pose, double minX, double minY, double minZ, double maxX,
            double maxY, double maxZ) {
        Footprint place = footprint(model, pose);
        if (!place.overlaps(minX, minY, minZ, maxX, maxY, maxZ)) {
            return pose;
        }
        // Le regard horizontal de Minecraft, qui est l'avant du véhicule.
        double forwardX = -place.sin();
        double forwardZ = place.cos();
        double ahead = ((minX + maxX) * 0.5 - place.centerX()) * forwardX
                + ((minZ + maxZ) * 0.5 - place.centerZ()) * forwardZ;
        double half = (maxX - minX) * 0.5 * Math.abs(forwardX) + (maxZ - minZ) * 0.5 * Math.abs(forwardZ);
        double slide = Math.max(0, ahead + half + place.halfZ() + CLEARANCE);
        return new Pose(pose.x() + slide * forwardX, pose.y(), pose.z() + slide * forwardZ, pose.yaw());
    }

    /**
     * {@return la pose d'un véhicule sur rails posé sur un bloc de rail (ADR-218 D10)} Centré sur le bloc, son nœud à
     * {@code height} au-dessus du rail, son avant le long de la voie, du côté que le joueur regarde ; ses bogies y cherchent
     * ensuite leur voie.
     *
     * @param shape la forme du rail visé
     * @param blockX le bloc, en x
     * @param blockY le bloc, en y
     * @param blockZ le bloc, en z
     * @param playerYaw le lacet du joueur, en degrés
     * @param height la hauteur du premier bogie au-dessus du rail, en blocs
     */
    public static Pose onRail(dev.axion.world.RailBlockPaths.Shape shape, int blockX, int blockY, int blockZ,
            float playerYaw, double height) {
        float best = playerYaw;
        double gap = Double.MAX_VALUE;
        for (int[] axis : railAxes(shape)) {
            for (int sign : new int[] {1, -1}) {
                // Le lacet de Minecraft regarde vers (−sin, cos) : l'axe (dx, dz) est au lacet atan2(−dx, dz).
                float yaw = (float) Math.toDegrees(Math.atan2(-sign * axis[0], sign * axis[1]));
                double off = Math.abs(Math.IEEEremainder(yaw - playerYaw, 360.0));
                if (off < gap) {
                    gap = off;
                    best = yaw;
                }
            }
        }
        boolean ascending = shape.name().startsWith("ASCENDING");
        double y = blockY + dev.axion.world.RailBlockPaths.RAIL_HEIGHT + (ascending ? 0.5 : 0.0) + height;
        return new Pose(blockX + 0.5, y, blockZ + 0.5, best);
    }

    /** Les bords qu'une forme de rail relie, en directions (dx, dz) qui sortent du bloc. */
    private static int[][] railAxes(dev.axion.world.RailBlockPaths.Shape shape) {
        return switch (shape) {
            case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> new int[][] {{0, 1}};
            case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> new int[][] {{1, 0}};
            case SOUTH_EAST -> new int[][] {{0, 1}, {1, 0}};
            case SOUTH_WEST -> new int[][] {{0, 1}, {-1, 0}};
            case NORTH_WEST -> new int[][] {{0, -1}, {-1, 0}};
            case NORTH_EAST -> new int[][] {{0, -1}, {1, 0}};
        };
    }

    /**
     * {@return la pose d'un modèle contre la face visée} Sur un dessus, sa boîte repose sur le point visé, centrée sur
     * lui ; sous un plafond, elle y touche par le haut ; contre un côté, elle s'écarte de la paroi et se tient au
     * plancher de la case voisine.
     *
     * @param model la boîte du modèle
     * @param target la face visée
     * @param yaw lacet du joueur, en degrés
     */
    public static Pose pose(ModelBounds model, Target target, float yaw) {
        // La boîte d'abord à l'origine : son centre dit de combien l'origine du modèle s'en écarte.
        Footprint at = footprint(model, new Pose(0, 0, 0, yaw));
        double centerX = target.hitX();
        double centerZ = target.hitZ();
        double y;
        if (target.normalY() > 0) {
            y = target.hitY() + CLEARANCE - model.minY();
        } else if (target.normalY() < 0) {
            y = target.hitY() - CLEARANCE - model.maxY();
        } else {
            y = target.cellY() + CLEARANCE - model.minY();
            centerX += target.normalX() * (at.reachX() + CLEARANCE);
            centerZ += target.normalZ() * (at.reachZ() + CLEARANCE);
        }
        return new Pose(centerX - at.centerX(), y, centerZ - at.centerZ(), yaw);
    }
}
