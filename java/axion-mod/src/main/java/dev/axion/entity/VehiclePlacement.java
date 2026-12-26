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
     * @param climb la pente que l'avant monte, en degrés : 0 à plat, positive l'avant en haut
     */
    public record Pose(double x, double y, double z, float yaw, float climb) {

        /**
         * Une pose à plat.
         *
         * @param x position de l'origine du modèle
         * @param y idem
         * @param z idem
         * @param yaw lacet de Minecraft, en degrés
         */
        public Pose(double x, double y, double z, float yaw) {
            this(x, y, z, yaw, 0f);
        }
    }

    /** La place d'un véhicule posé, à plat ({@link Footprint}) ou sur une pente ({@link SlopedBox}). */
    public sealed interface Room permits Footprint, SlopedBox {

        /** {@return le centre, en x} */
        double centerX();

        /** {@return le centre, en z} */
        double centerZ();

        /** {@return la demi-étendue le long de l'axe X du monde} */
        double reachX();

        /** {@return la demi-étendue le long de l'axe Z du monde} */
        double reachZ();

        /** {@return le bas} */
        double minY();

        /** {@return le haut} */
        double maxY();

        /**
         * {@return vrai si cette place recoupe une boîte alignée aux axes} Deux boîtes qui se touchent ne se recoupent
         * pas.
         *
         * @param otherMinX borne basse de l'autre boîte
         * @param otherMinY idem
         * @param otherMinZ idem
         * @param otherMaxX borne haute
         * @param otherMaxY idem
         * @param otherMaxZ idem
         */
        boolean overlaps(double otherMinX, double otherMinY, double otherMinZ, double otherMaxX, double otherMaxY,
                double otherMaxZ);
    }

    /**
     * {@return la place qu'un modèle prend à une pose, à plat ou sur une pente}
     *
     * @param model la boîte du modèle, au repère de l'asset
     * @param pose la pose
     */
    public static Room room(ModelBounds model, Pose pose) {
        return pose.climb() == 0f ? footprint(model, pose) : SlopedBox.of(model, pose);
    }

    /**
     * La boîte d'un modèle posé sur une pente : tournée du lacet, puis cabrée. Les trois axes du modèle, en repère du
     * monde, sont ceux de {@code yaw} et de {@code climb}.
     *
     * @param centerX centre de la boîte
     * @param centerY idem
     * @param centerZ idem
     * @param half ses demi-côtés le long des axes du modèle
     * @param axes ses axes, unitaires : X, Y puis Z du modèle, trois composantes chacun
     */
    public record SlopedBox(double centerX, double centerY, double centerZ, double[] half, double[] axes)
            implements Room {

        static SlopedBox of(ModelBounds model, Pose pose) {
            double cos = Math.cos(Math.toRadians(pose.yaw()));
            double sin = Math.sin(Math.toRadians(pose.yaw()));
            double up = Math.sin(Math.toRadians(pose.climb()));
            double flat = Math.cos(Math.toRadians(pose.climb()));
            // L'avant, −Z du modèle, regarde vers (−sin, 0, cos) à plat ; il monte de `climb`.
            double[] axes = {-cos, 0, -sin, sin * up, flat, -cos * up, sin * flat, -up, -cos * flat};
            double x = (model.minX() + model.maxX()) * 0.5;
            double y = (model.minY() + model.maxY()) * 0.5;
            double z = (model.minZ() + model.maxZ()) * 0.5;
            return new SlopedBox(
                    pose.x() + x * axes[0] + y * axes[3] + z * axes[6],
                    pose.y() + x * axes[1] + y * axes[4] + z * axes[7],
                    pose.z() + x * axes[2] + y * axes[5] + z * axes[8],
                    new double[] {(model.maxX() - model.minX()) * 0.5, (model.maxY() - model.minY()) * 0.5,
                        (model.maxZ() - model.minZ()) * 0.5},
                    axes);
        }

        /** La demi-étendue de la boîte le long d'une direction. */
        private double reach(double x, double y, double z) {
            double sum = 0;
            for (int i = 0; i < 3; i++) {
                sum += half[i] * Math.abs(axes[3 * i] * x + axes[3 * i + 1] * y + axes[3 * i + 2] * z);
            }
            return sum;
        }

        @Override
        public double reachX() {
            return reach(1, 0, 0);
        }

        @Override
        public double reachZ() {
            return reach(0, 0, 1);
        }

        @Override
        public double minY() {
            return centerY - reach(0, 1, 0);
        }

        @Override
        public double maxY() {
            return centerY + reach(0, 1, 0);
        }

        @Override
        public boolean overlaps(double otherMinX, double otherMinY, double otherMinZ, double otherMaxX,
                double otherMaxY, double otherMaxZ) {
            double[] gap = {(otherMinX + otherMaxX) * 0.5 - centerX, (otherMinY + otherMaxY) * 0.5 - centerY,
                (otherMinZ + otherMaxZ) * 0.5 - centerZ};
            double[] other = {(otherMaxX - otherMinX) * 0.5, (otherMaxY - otherMinY) * 0.5,
                (otherMaxZ - otherMinZ) * 0.5};
            // Les axes séparateurs de deux boîtes : les trois du monde, les trois du modèle, et leurs neuf produits.
            for (int world = 0; world < 3; world++) {
                double[] axis = new double[3];
                axis[world] = 1;
                if (separates(axis, gap, other)) {
                    return false;
                }
                for (int own = 0; own < 3; own++) {
                    double ax = axes[3 * own];
                    double ay = axes[3 * own + 1];
                    double az = axes[3 * own + 2];
                    double[] cross = {axis[1] * az - axis[2] * ay, axis[2] * ax - axis[0] * az,
                        axis[0] * ay - axis[1] * ax};
                    double length = Math.sqrt(cross[0] * cross[0] + cross[1] * cross[1] + cross[2] * cross[2]);
                    // Deux axes parallèles ne donnent pas de direction de plus.
                    if (length > TOUCH && separates(new double[] {cross[0] / length, cross[1] / length,
                        cross[2] / length}, gap, other)) {
                        return false;
                    }
                }
            }
            for (int own = 0; own < 3; own++) {
                if (separates(new double[] {axes[3 * own], axes[3 * own + 1], axes[3 * own + 2]}, gap, other)) {
                    return false;
                }
            }
            return true;
        }

        private boolean separates(double[] axis, double[] gap, double[] other) {
            double distance = Math.abs(gap[0] * axis[0] + gap[1] * axis[1] + gap[2] * axis[2]);
            double reach = reach(axis[0], axis[1], axis[2])
                    + other[0] * Math.abs(axis[0]) + other[1] * Math.abs(axis[1]) + other[2] * Math.abs(axis[2]);
            return distance >= reach - TOUCH;
        }
    }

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
            double minY, double maxY) implements Room {

        /** {@return la demi-étendue de la boîte le long de l'axe X du monde} */
        @Override
        public double reachX() {
            return halfX * Math.abs(cos) + halfZ * Math.abs(sin);
        }

        /** {@return la demi-étendue de la boîte le long de l'axe Z du monde} */
        @Override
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
        @Override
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
     * {@code height} au-dessus du rail, son avant le long de la voie, du côté que le joueur regarde ; sur un rail qui
     * monte, cabré de la pente du rail, son nœud à {@code height} le long de la normale de la voie. Ses bogies y cherchent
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
        double rail = blockY + dev.axion.world.RailBlockPaths.RAIL_HEIGHT;
        int[] rise = switch (shape) {
            case ASCENDING_NORTH -> new int[] {0, -1};
            case ASCENDING_SOUTH -> new int[] {0, 1};
            case ASCENDING_EAST -> new int[] {1, 0};
            case ASCENDING_WEST -> new int[] {-1, 0};
            default -> null;
        };
        if (rise == null) {
            return new Pose(blockX + 0.5, rail + height, blockZ + 0.5, best);
        }
        // Un rail montant s'élève d'un bloc par bloc : 45°, sa normale penchée d'autant vers le bas de la pente.
        double lean = height * Math.sqrt(0.5);
        boolean up = -Math.sin(Math.toRadians(best)) * rise[0] + Math.cos(Math.toRadians(best)) * rise[1] > 0;
        return new Pose(blockX + 0.5 - rise[0] * lean, rail + 0.5 + lean, blockZ + 0.5 - rise[1] * lean, best,
                up ? 45f : -45f);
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
