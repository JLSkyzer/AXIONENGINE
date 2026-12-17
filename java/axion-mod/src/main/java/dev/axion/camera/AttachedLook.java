package dev.axion.camera;

/**
 * La vue solidaire d'un siège (ADR-209 D2) : le regard du joueur se tient dans le repère du siège, et tourne avec lui.
 * Logique pure, sans Minecraft ; les angles suivent sa convention — le lacet en degrés, l'avant
 * {@code (-sin lacet, 0, cos lacet)}, le tangage positif vers le bas, le roulis positif quand la caméra penche à droite.
 *
 * <p>L'état est le regard dans le siège : sa rotation entière donne à chaque image le lacet, le tangage (toujours dans
 * ±90°) et le roulis de la vue, continus en orientation au-delà de la verticale. Ce que la vue du joueur a tourné
 * d'elle-même depuis l'image d'avant — la souris — tourne la tête dans le siège : sur le dos, la souris vers la droite
 * regarde encore à la droite du pilote.
 *
 * <p>Minecraft écrête le tangage à ±90° ; à la verticale, ce qui dépasse serait perdu. Après chaque image, le client met
 * {@code xRotO} à zéro : {@code Entity.turn} y ajoute le mouvement entier, que {@link #rawPitch} rend au tangage.
 *
 * <p>Une instance par joueur local.
 */
public final class AttachedLook {

    /** En deçà de cette composante horizontale de l'avant, à la verticale, le lacet se lit sur le haut. */
    private static final double POLE = 1e-4;

    /**
     * Les angles d'une vue, en degrés.
     *
     * @param yaw son lacet
     * @param pitch son tangage, positif vers le bas
     * @param roll son roulis, positif à droite
     */
    public record Angles(float yaw, float pitch, float roll) {}

    private boolean engaged;
    private double localYaw;
    private double localPitch;
    private float setYaw;
    private float setPitch;

    /**
     * {@return les angles d'un regard donné dans un repère tourné, la tête droite dans ce repère}
     *
     * @param frame la rotation du repère {@code (x, y, z, w)}, dont l'avant est {@code -Z} et le haut {@code +Y}
     * @param localYaw le lacet du regard dans le repère, positif à droite
     * @param localPitch son tangage, positif vers le bas
     */
    public static Angles compose(float[] frame, double localYaw, double localPitch) {
        double a = Math.toRadians(localYaw);
        double b = Math.toRadians(localPitch);
        double[] forward = turned(frame, Math.sin(a) * Math.cos(b), -Math.sin(b), -Math.cos(a) * Math.cos(b));
        double[] up = turned(frame, Math.sin(a) * Math.sin(b), Math.cos(b), -Math.cos(a) * Math.sin(b));
        double flat = Math.hypot(forward[0], forward[2]);
        double yaw;
        if (flat > POLE) {
            yaw = Math.atan2(-forward[0], forward[2]);
        } else {
            // Au zénith et au nadir, l'avant n'a plus de cap : le haut en donne un, sans roulis.
            yaw = forward[1] > 0 ? Math.atan2(up[0], -up[2]) : Math.atan2(-up[0], up[2]);
        }
        double pitch = Math.atan2(-forward[1], flat);
        // Le haut et la droite d'une vue de ce lacet et de ce tangage, sans roulis ; le roulis est l'écart du haut.
        double[] level = {-Math.sin(yaw) * Math.sin(pitch), Math.cos(pitch), Math.cos(yaw) * Math.sin(pitch)};
        double[] right = {-Math.cos(yaw), 0, -Math.sin(yaw)};
        double roll = Math.atan2(dot(up, right), dot(up, level));
        return new Angles((float) Math.toDegrees(yaw), (float) Math.toDegrees(pitch), (float) Math.toDegrees(roll));
    }

    /** {@return vrai si le regard se tient dans un siège} */
    public boolean engaged() {
        return engaged;
    }

    /** {@return le lacet du regard dans le siège, en degrés, positif à droite} */
    public double localYaw() {
        return localYaw;
    }

    /** {@return le tangage du regard dans le siège, en degrés, positif vers le bas} */
    public double localPitch() {
        return localPitch;
    }

    /** {@return le tangage que la dernière image a donné à la vue} */
    public float pitch() {
        return setPitch;
    }

    /**
     * {@return le tangage de la vue du joueur avant l'écrêtage de Minecraft} La sonde est {@code xRotO}, mise à zéro après
     * l'image : {@code Entity.turn} y ajoute le mouvement entier de la souris. Égale au tangage, rien à retrouver : un
     * tick ou une rotation posée d'ailleurs l'a réécrite.
     *
     * @param pitch le tangage de la vue
     * @param probe son {@code xRotO}
     */
    public float rawPitch(float pitch, float probe) {
        return !engaged || probe == pitch ? pitch : setPitch + probe;
    }

    /**
     * {@return les angles de la vue à cette image} Le premier appel prend le regard là où le joueur regarde ; les suivants
     * ajoutent au regard dans le siège ce que la vue a tourné d'elle-même, puis le recomposent avec la pose du siège.
     * Le lacet rendu reste voisin de celui reçu, sans saut de 360°.
     *
     * @param viewYaw le lacet de la vue du joueur
     * @param viewPitch son tangage, avant écrêtage
     * @param frame la rotation du siège à l'image
     * @param lookYaw de combien le regard tourne de part et d'autre du siège ; 180 : libre
     * @param lookPitch de combien il monte et descend ; 90 et plus : libre
     */
    public Angles follow(float viewYaw, float viewPitch, float[] frame, double lookYaw, double lookPitch) {
        if (engaged) {
            localYaw = wrap(localYaw + wrap(viewYaw - setYaw));
            localPitch += viewPitch - setPitch;
        } else {
            take(viewYaw, viewPitch, frame);
        }
        if (lookYaw < 180) {
            localYaw = Math.max(-lookYaw, Math.min(lookYaw, localYaw));
        }
        double bound = Math.min(90, lookPitch);
        localPitch = Math.max(-bound, Math.min(bound, localPitch));
        Angles world = compose(frame, localYaw, localPitch);
        setYaw = viewYaw + (float) wrap(world.yaw() - viewYaw);
        setPitch = world.pitch();
        return new Angles(setYaw, setPitch, world.roll());
    }

    /** Oublie le regard : la prochaine image le reprend là où le joueur regarde. */
    public void forget() {
        engaged = false;
    }

    /** Le regard du monde, ramené dans le siège par la rotation inverse. */
    private void take(float viewYaw, float viewPitch, float[] frame) {
        double yaw = Math.toRadians(viewYaw);
        double pitch = Math.toRadians(viewPitch);
        double[] local = turned(new float[] {-frame[0], -frame[1], -frame[2], frame[3]},
                -Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
        localYaw = wrap(Math.toDegrees(Math.atan2(local[0], -local[2])));
        localPitch = 0.0 - Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, local[1]))));
        engaged = true;
    }

    private static double[] turned(float[] rotation, double x, double y, double z) {
        return ViewRig.transform(new double[3], rotation, new float[] {(float) x, (float) y, (float) z});
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static double wrap(double degrees) {
        double wrapped = degrees % 360;
        if (wrapped >= 180) {
            wrapped -= 360;
        } else if (wrapped < -180) {
            wrapped += 360;
        }
        return wrapped;
    }
}
