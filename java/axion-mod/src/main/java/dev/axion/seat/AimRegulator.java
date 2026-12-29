package dev.axion.seat;

import dev.axion.definition.SeatAiming;
import dev.axion.definition.Seating;

/**
 * Le régulateur de la visée à la souris (CAP-122, ADR-230 D2) : un pas par tick, chez le client, de l'écart entre l'avant
 * du véhicule et la direction visée à la commande du siège. Ce qu'il rend entre dans l'entrée du conducteur comme la
 * position d'un manche ; la prédiction rejoue l'entrée gardée, jamais ce calcul. Logique pure, sans Forge.
 *
 * <p>L'écart se mesure dans le repère du véhicule, par l'angle entre les deux directions : aucun angle ne s'y replie, et
 * une cible passée derrière fait tourner par le côté déjà pris. Repère : avant {@code -Z}, haut {@code +Y}, droite
 * {@code +X} (§6.5).
 */
public final class AimRegulator {

    /** Les pas d'une commande : plus fin, un véhicule aligné bougerait sans fin de l'arrondi. */
    static final double STEPS = 256.0;

    /** La durée d'un pas, un tick. */
    private static final double STEP_SECONDS = 0.05;

    /** La rotation la plus rapide que la mesure admet, en degrés par seconde : au-delà, une pose téléportée. */
    private static final double MAX_RATE = 720.0;

    /** Sous cette longueur, une direction n'a plus de cap. */
    private static final double FLAT = 1e-3;

    /** La vitesse de recul à partir de laquelle la direction s'inverse, en m/s. */
    private static final double REVERSING = 0.5;

    private double[] before;

    /**
     * Ce que la visée commande.
     *
     * @param pitch le tangage, positif nez en haut
     * @param yaw le lacet, positif à droite
     * @param roll le roulis, positif côté droit vers le bas
     * @param steer la direction, positive à droite
     */
    public record Command(float pitch, float yaw, float roll, float steer) {

        /** Rien. */
        public static final Command NONE = new Command(0f, 0f, 0f, 0f);

        /**
         * {@return la valeur d'un contrôle, 0 pour un contrôle que la visée ne mène pas}
         *
         * @param control le contrôle
         */
        public float value(Seating.Control control) {
            return switch (control) {
                case PITCH -> pitch;
                case YAW -> yaw;
                case ROLL -> roll;
                case STEER -> steer;
                default -> 0f;
            };
        }
    }

    /** Oublie l'orientation d'avant : le prochain pas ne mesure pas de rotation. */
    public void reset() {
        before = null;
    }

    /**
     * {@return ce que la visée commande à ce tick}
     *
     * @param aiming le réglage du siège
     * @param rotation l'orientation du véhicule, quaternion unitaire {@code (x, y, z, w)}
     * @param aim la direction visée dans le monde, unitaire
     * @param velocity la vitesse du véhicule dans le monde, en m/s
     */
    public Command step(SeatAiming aiming, float[] rotation, double[] aim, double[] velocity) {
        double[] now = {rotation[0], rotation[1], rotation[2], rotation[3]};
        double[] rate = before == null ? new double[3] : rates(before, now);
        before = now;
        double speed = Math.sqrt(dot(velocity, velocity));
        if (speed < aiming.minSpeed() || !finite(now) || !finite(aim) || !finite(velocity)) {
            return Command.NONE;
        }
        double[] nose = rotate(now, 0, 0, -1);
        double[] up = rotate(now, 0, 1, 0);
        double[] right = rotate(now, 1, 0, 0);
        double angle = Math.toDegrees(Math.atan2(length(cross(nose, aim)), dot(nose, aim)));
        double[] error = split(angle, dot(aim, right), dot(aim, up));

        // L'horizon : la droite du véhicule sans son roulis. Nez à la verticale, elle n'existe plus.
        double flat = Math.hypot(nose[0], nose[2]);
        double[] side = flat < FLAT ? new double[3] : new double[] {-nose[2] / flat, 0, nose[0] / flat};
        double steer = 0;
        double roll = 0;
        if (aiming.roll() != null) {
            SeatAiming.Bank bank = aiming.roll();
            double aside = flat < FLAT ? 0 : split(angle, dot(aim, side), dot(aim, cross(side, nose)))[0];
            double wanted = clamp(bank.bankGain() * aside, bank.maxBank());
            double banked = Math.toDegrees(Math.atan2(-right[1], up[1]));
            // Près de la verticale le roulis n'a plus d'horizon : l'écart s'efface avec lui.
            roll = command(bank.loop(), wrap(wanted - banked) * flat, -rate[2]);
        }
        if (aiming.steer() != null && flat >= FLAT && Math.hypot(aim[0], aim[2]) >= FLAT) {
            double heading = Math.toDegrees(Math.atan2(dot(aim, side), (aim[0] * nose[0] + aim[2] * nose[2]) / flat));
            steer = command(aiming.steer().loop(), heading, -rate[1]);
            if (aiming.steer().invert() && dot(velocity, nose) < -REVERSING) {
                steer = -steer;
            }
        }
        return new Command(step(aiming.pitch() == null ? 0 : command(aiming.pitch(), error[1], rate[0])),
                step(aiming.yaw() == null ? 0 : command(aiming.yaw(), error[0], -rate[1])), step(roll), step(steer));
    }

    /** Un écart d'angle, partagé entre la droite et le haut ; droit derrière, tout à droite. */
    private static double[] split(double angle, double right, double up) {
        double across = Math.hypot(right, up);
        return across < 1e-9 ? new double[] {angle, 0} : new double[] {angle * right / across, angle * up / across};
    }

    /** La commande d'une boucle : l'écart, au plus ce que tient {@code max_rate}, moins la rotation déjà prise. */
    private static double command(SeatAiming.Loop loop, double error, double rate) {
        double wanted = loop.gain() * error;
        if (loop.damping() > 0) {
            wanted = clamp(wanted, loop.damping() * loop.maxRate());
        }
        return clamp(wanted - loop.damping() * rate, loop.limit());
    }

    private static float step(double command) {
        // + 0 : un zéro positif, celui d'une commande relâchée.
        return (float) (Math.round(command * STEPS) / STEPS + 0.0);
    }

    /** La rotation d'un pas dans le repère du véhicule, en degrés par seconde autour de X, Y et Z. */
    private static double[] rates(double[] from, double[] to) {
        double x = from[3] * to[0] - from[0] * to[3] - from[1] * to[2] + from[2] * to[1];
        double y = from[3] * to[1] - from[1] * to[3] - from[2] * to[0] + from[0] * to[2];
        double z = from[3] * to[2] - from[2] * to[3] - from[0] * to[1] + from[1] * to[0];
        double w = from[3] * to[3] + from[0] * to[0] + from[1] * to[1] + from[2] * to[2];
        double sign = w < 0 ? -1 : 1;
        double length = Math.sqrt(x * x + y * y + z * z);
        if (!(length > 1e-9)) {
            return new double[3];
        }
        double scale = sign * Math.toDegrees(2 * Math.atan2(length, Math.abs(w))) / STEP_SECONDS / length;
        return new double[] {clamp(x * scale, MAX_RATE), clamp(y * scale, MAX_RATE), clamp(z * scale, MAX_RATE)};
    }

    private static double[] rotate(double[] q, double x, double y, double z) {
        double cx = q[1] * z - q[2] * y;
        double cy = q[2] * x - q[0] * z;
        double cz = q[0] * y - q[1] * x;
        return new double[] {x + 2 * (q[3] * cx + q[1] * cz - q[2] * cy), y + 2 * (q[3] * cy + q[2] * cx - q[0] * cz),
            z + 2 * (q[3] * cz + q[0] * cy - q[1] * cx)};
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static double length(double[] a) {
        return Math.sqrt(dot(a, a));
    }

    private static boolean finite(double[] values) {
        for (double value : values) {
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    private static double clamp(double value, double bound) {
        return Math.max(-bound, Math.min(bound, value));
    }

    private static double wrap(double degrees) {
        return degrees - 360.0 * Math.floor((degrees + 180.0) / 360.0);
    }
}
