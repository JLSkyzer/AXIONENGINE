package dev.axion.seat;

/**
 * L'inclinaison du dessin d'un occupant avec son siège (ADR-209 D3). Logique pure, sans Forge.
 *
 * <p>Minecraft dessine un être vivant debout, tourné du seul lacet de son corps : {@code Ry(180° − corps)}. Un
 * occupant tourne avec le lacet de son siège ({@link SeatPlacement#yaw}) : son corps garde un écart {@code L} au siège.
 * Posée avant ce lacet, la rotation {@code R · Ry(lacet du siège − 180°)} donne au dessin entier l'orientation
 * {@code R · Ry(−L)} : le corps assis dans le repère du siège, penché avec lui de son roulis et de son tangage, sur le
 * dos comme à la verticale. Elle vaut l'identité sur un siège droit, quel que soit son lacet : rien ne change pour lui.
 */
public final class OccupantTilt {

    private OccupantTilt() {}

    /**
     * {@return la rotation {@code [x, y, z, w]} à poser sur le dessin d'un occupant, avant que Minecraft n'y pose le lacet
     * de son corps}
     *
     * @param seat rotation monde du siège, quaternion unitaire {@code [x, y, z, w]}, avant {@code -Z} et haut {@code +Y}
     */
    public static float[] of(float[] seat) {
        double half = Math.toRadians(SeatPlacement.yaw(seat) - 180.0) / 2;
        return SeatPlacement.multiply(seat, new float[] {0f, (float) Math.sin(half), 0f, (float) Math.cos(half)});
    }

    /**
     * {@return la rotation {@code [x, y, z, w]} qui assoit le dessin d'un occupant dans son siège, lacet compris (ADR-209,
     * tranche 5)} Posée avant le {@code Ry(180° − corps)} de Minecraft, {@code R · Ry(corps − 180°)} donne au dessin
     * entier l'orientation du siège {@code R}, quel que soit le lacet que Minecraft donne au corps : un joueur monté en
     * visant le flanc est dessiné face à l'avant du siège. L'identité sur un siège droit, le corps à son lacet.
     *
     * @param seat rotation monde du siège, quaternion unitaire {@code [x, y, z, w]}, avant {@code -Z} et haut {@code +Y}
     * @param bodyYaw le lacet du corps que Minecraft dessine, en degrés
     */
    public static float[] seated(float[] seat, float bodyYaw) {
        double half = Math.toRadians(bodyYaw - 180.0) / 2;
        return SeatPlacement.multiply(seat, new float[] {0f, (float) Math.sin(half), 0f, (float) Math.cos(half)});
    }

    /**
     * {@return la rotation {@code [x, y, z, w]} qui tient debout le dessin d'un occupant, le corps à cet azimut dans son
     * siège (ADR-209, tranche 7)} Avec le {@code Ry(180° − corps)} de Minecraft, le dessin entier prend l'orientation
     * {@code R · Ry(−azimut)}, quel que soit le lacet que Minecraft donne au corps. L'identité sur un siège droit, le corps à
     * cet écart du siège.
     *
     * @param seat rotation monde du siège, quaternion unitaire {@code [x, y, z, w]}, avant {@code -Z} et haut {@code +Y}
     * @param bodyYaw le lacet du corps que Minecraft dessine, en degrés
     * @param azimuth l'azimut du corps dans le siège, en degrés, positif à droite
     */
    public static float[] standing(float[] seat, float bodyYaw, float azimuth) {
        return seated(seat, bodyYaw - azimuth);
    }

    /** {@return vrai si cette rotation est l'identité, au millionième près : le siège est droit} */
    public static boolean level(float[] tilt) {
        return Math.abs(tilt[3]) > 1 - 1e-6;
    }
}
