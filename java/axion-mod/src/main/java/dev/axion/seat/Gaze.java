package dev.axion.seat;

/**
 * Le regard de l'occupant d'un siège et le mouvement de sa souris pendant une entrée (ADR-208 D4), quantifiés sur seize
 * bits : ce qui part sur le réseau est ce que le client garde et prédit, au bit près. Logique pure, sans Forge.
 *
 * @param lookYaw lacet du regard dans le repère du siège, de [−180°, 180°[ sur seize bits, positif à droite
 * @param lookPitch tangage du regard dans le repère du siège, de [−90°, 90°], positif vers le haut
 * @param mouseX mouvement de la souris vers la droite, en 1/128 de degré de vue
 * @param mouseY mouvement de la souris vers le haut, en 1/128 de degré de vue
 */
public record Gaze(short lookYaw, short lookPitch, short mouseX, short mouseY) {

    /** Ni regard ni mouvement : droit devant, souris immobile. */
    public static final Gaze NONE = new Gaze((short) 0, (short) 0, (short) 0, (short) 0);

    /** Les pas de mouvement de souris par degré de vue. */
    public static final double MOUSE_STEPS_PER_DEGREE = 128.0;

    private static final double YAW_STEPS = 32768.0 / 180.0;
    private static final double PITCH_STEPS = 32767.0 / 90.0;

    /**
     * {@return un regard sans mouvement de souris} Le lacet se replie dans [−180°, 180°[, le tangage se borne à
     * [−90°, 90°] ; une valeur non finie vaut zéro.
     *
     * @param yaw lacet dans le repère du siège, en degrés
     * @param pitch tangage, en degrés, positif vers le haut
     */
    public static Gaze look(double yaw, double pitch) {
        double turned = Double.isFinite(yaw) ? yaw - 360.0 * Math.floor((yaw + 180.0) / 360.0) : 0.0;
        double raised = Double.isFinite(pitch) ? Math.max(-90.0, Math.min(90.0, pitch)) : 0.0;
        // +180° s'arrondit sur la valeur de −180° : la conversion en short replie.
        return new Gaze((short) Math.round(turned * YAW_STEPS), (short) Math.round(raised * PITCH_STEPS), (short) 0,
                (short) 0);
    }

    /**
     * {@return le regard d'un joueur dans le repère d'un siège} La vue de Minecraft (lacet et tangage du monde) est
     * ramenée par la rotation inverse du siège, dont l'avant est {@code -Z} et le haut {@code +Y} (§6.5).
     *
     * @param yaw lacet du joueur, en degrés, celui de Minecraft
     * @param pitch tangage du joueur, en degrés, positif vers le bas comme dans Minecraft
     * @param seat rotation monde du siège, quaternion unitaire {@code [x, y, z, w]}
     */
    public static Gaze seen(float yaw, float pitch, float[] seat) {
        double y = Math.toRadians(yaw);
        double p = Math.toRadians(pitch);
        float[] world = {(float) (-Math.sin(y) * Math.cos(p)), (float) -Math.sin(p),
                (float) (Math.cos(y) * Math.cos(p))};
        float[] local = SeatPlacement.rotate(new float[] {-seat[0], -seat[1], -seat[2], seat[3]}, world);
        return look(Math.toDegrees(Math.atan2(local[0], -local[2])),
                Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, local[1])))));
    }

    /**
     * {@return ce regard, avec ce mouvement de souris} Chaque axe se borne à ±255 degrés par entrée.
     *
     * @param right degrés de vue vers la droite
     * @param up degrés de vue vers le haut
     */
    public Gaze withMouse(double right, double up) {
        return new Gaze(lookYaw, lookPitch, steps(right), steps(up));
    }

    private static short steps(double degrees) {
        long steps = Math.round(degrees * MOUSE_STEPS_PER_DEGREE);
        return (short) Math.max(-Short.MAX_VALUE, Math.min(Short.MAX_VALUE, steps));
    }

    /** {@return le mouvement vers la droite, en degrés de vue} */
    public double mouseRight() {
        return mouseX / MOUSE_STEPS_PER_DEGREE;
    }

    /** {@return le mouvement vers le haut, en degrés de vue} */
    public double mouseUp() {
        return mouseY / MOUSE_STEPS_PER_DEGREE;
    }

    /** {@return vrai si la souris a bougé} */
    public boolean moved() {
        return mouseX != 0 || mouseY != 0;
    }

    /** {@return le lacet du regard, en radians, positif à droite} */
    public float yawRadians() {
        return (float) Math.toRadians(lookYaw / YAW_STEPS);
    }

    /** {@return le tangage du regard, en radians, positif vers le haut} */
    public float pitchRadians() {
        return (float) Math.toRadians(lookPitch / PITCH_STEPS);
    }

    /** {@return ce regard, sans le mouvement de la souris} */
    public Gaze withoutMouse() {
        return moved() ? new Gaze(lookYaw, lookPitch, (short) 0, (short) 0) : this;
    }

    /** {@return le mouvement de la souris, sans le regard} */
    public Gaze withoutLook() {
        return lookYaw != 0 || lookPitch != 0 ? new Gaze((short) 0, (short) 0, mouseX, mouseY) : this;
    }
}
