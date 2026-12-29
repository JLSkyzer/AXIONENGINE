package dev.axion.seat;

import dev.axion.asset.Anatomy;
import dev.axion.definition.Seating;
import java.util.ArrayList;
import java.util.List;

/**
 * Où se tient un siège, et quel siège rendre à un passager (ADR-158 D3). Logique pure, sans Forge :
 * le serveur et le client l'appellent avec leurs propres poses de corps, et placent ainsi le passager
 * au même endroit.
 */
public final class SeatPlacement {

    /** En deçà de cette composante horizontale de l'avant, le lacet se lit sur le haut (ADR-209 D3). */
    private static final double POLE = 1e-4;

    private SeatPlacement() {}

    /**
     * La pose monde d'un corps : sa position et son orientation.
     *
     * @param x position monde, en blocs
     * @param y idem
     * @param z idem
     * @param rotation orientation monde, {@code x, y, z, w}
     */
    public record BodyPose(double x, double y, double z, float[] rotation) {}

    /**
     * La pose monde d'un siège.
     *
     * @param x position monde du node {@code SEAT}, en blocs
     * @param y idem
     * @param z idem
     * @param rotation orientation monde du node, {@code x, y, z, w}
     */
    public record Pose(double x, double y, double z, float[] rotation) {}

    /**
     * {@return la pose monde d'un node : celle de son corps, composée avec sa pose de repos dans ce
     * corps ; {@code null} s'il n'a pas de pose, ou si son corps n'en a pas}
     *
     * @param anatomy les nodes de l'asset
     * @param node index du node
     * @param bodies la pose monde de chaque corps, dans l'ordre de l'assembly ; {@code null} pour un
     *     corps dont la pose n'est pas connue
     */
    public static Pose place(Anatomy anatomy, int node, List<BodyPose> bodies) {
        return place(anatomy, node, bodies, NO_SHIFT);
    }

    /** Aucun décalage : le node est là où l'asset l'a posé. */
    private static final float[] NO_SHIFT = new float[3];

    /**
     * {@return la pose monde d'un node que la tôle a déplacé (CAP-124, R-941) : celle de son corps, composée avec sa pose de
     * repos dans ce corps, et le décalage que la déformation de sa pièce lui a donné, dans le repère de ce corps ;
     * {@code null} s'il n'a pas de pose, ou si son corps n'en a pas} La rotation du node ne suit pas : la tôle l'emporte,
     * elle ne le fait pas tourner (ADR-242).
     *
     * @param anatomy les nodes de l'asset
     * @param node index du node
     * @param bodies la pose monde de chaque corps, dans l'ordre de l'assembly ; {@code null} pour un
     *     corps dont la pose n'est pas connue
     * @param shift le décalage du node, trois valeurs en blocs, dans le repère de son corps
     */
    public static Pose place(Anatomy anatomy, int node, List<BodyPose> bodies, float[] shift) {
        int body = anatomy.body(node);
        if (body < 0 || body >= bodies.size() || bodies.get(body) == null) {
            return null;
        }
        BodyPose frame = bodies.get(body);
        float[] rest = anatomy.translation(node);
        float[] t = {rest[0] + shift[0], rest[1] + shift[1], rest[2] + shift[2]};
        float[] moved = rotate(frame.rotation(), t);
        return new Pose(frame.x() + moved[0], frame.y() + moved[1], frame.z() + moved[2],
                multiply(frame.rotation(), anatomy.rotation(node)));
    }

    /**
     * {@return la pose monde d'un corps donné relativement au corps racine, dans le repère de celui-ci}
     *
     * @param root pose monde du corps racine
     * @param offset position du corps dans le repère du corps racine
     * @param rotation orientation du corps relative au corps racine
     */
    public static BodyPose compose(BodyPose root, double[] offset, float[] rotation) {
        float[] moved = rotate(root.rotation(), new float[] {(float) offset[0], (float) offset[1], (float) offset[2]});
        return new BodyPose(root.x() + moved[0], root.y() + moved[1], root.z() + moved[2],
                multiply(root.rotation(), rotation));
    }

    /**
     * {@return le siège à rendre à un passager qui remonte dans l'assembly : celui qu'il occupait, s'il
     * existe encore et qu'il est libre ; sinon le premier libre ; {@link SeatOccupancy#FREE} si tous
     * sont pris}
     *
     * @param seating les sièges de la definition
     * @param occupancy leur occupation
     * @param remembered nom du siège qu'il occupait, {@code null} sans
     */
    public static int seatFor(Seating seating, SeatOccupancy occupancy, String remembered) {
        int seat = named(seating, occupancy, remembered);
        return seat != SeatOccupancy.FREE ? seat : occupancy.firstFree();
    }

    /** {@return le siège libre de ce nom, {@link SeatOccupancy#FREE} s'il n'existe pas, est pris, ou sans nom} */
    private static int named(Seating seating, SeatOccupancy occupancy, String name) {
        if (name != null) {
            for (int seat = 0; seat < seating.seats().size(); seat++) {
                if (seating.seats().get(seat).name().equals(name) && occupancy.occupant(seat) == SeatOccupancy.FREE) {
                    return seat;
                }
            }
        }
        return SeatOccupancy.FREE;
    }

    /**
     * {@return l'occupation d'une definition nouvelle, reprise de l'ancienne par nom de siège (ADR-175 D5)} En deux
     * temps : d'abord chaque occupant dont le siège existe encore le garde ; ensuite seulement les autres prennent, dans
     * l'ordre des anciens sièges, les premiers libres. Un occupant absent du résultat n'a plus de place.
     *
     * @param old les sièges de la definition d'avant
     * @param fresh ceux de la nouvelle
     * @param occupants l'occupant de chaque ancien siège, {@link SeatOccupancy#FREE} ou {@link SeatOccupancy#LOST} sans
     * @param names pour chaque ancien siège, le nom qu'il porte dans la definition nouvelle (ADR-175 D3) ; sans entrée,
     *     il n'y existe plus
     */
    public static SeatOccupancy remap(Seating old, Seating fresh, int[] occupants,
            java.util.Map<String, String> names) {
        SeatOccupancy next = new SeatOccupancy(fresh.seats().size());
        int ranks = Math.min(occupants.length, old.seats().size());
        List<Integer> displaced = new ArrayList<>();
        for (int rank = 0; rank < ranks; rank++) {
            int occupant = occupants[rank];
            if (occupant == SeatOccupancy.FREE || occupant == SeatOccupancy.LOST) {
                continue;
            }
            int seat = named(fresh, next, names.get(old.seats().get(rank).name()));
            if (seat != SeatOccupancy.FREE) {
                next.sit(occupant, seat);
            } else {
                displaced.add(occupant);
            }
        }
        for (int occupant : displaced) {
            int seat = next.firstFree();
            if (seat != SeatOccupancy.FREE) {
                next.sit(occupant, seat);
            }
        }
        return next;
    }

    /**
     * {@return le lacet de Minecraft, en degrés, de l'avant d'une orientation : son {@code -Z} (§6.5), 0 vers le sud,
     * 90 vers l'ouest} L'avant dressé à la verticale n'a plus de cap : c'est alors celui de l'opposé du haut, nez en
     * haut, du haut nez en bas, continu avec le cap d'où l'avant arrive (ADR-209 D3).
     *
     * @param rotation orientation monde, {@code x, y, z, w}
     */
    public static float yaw(float[] rotation) {
        float[] forward = rotate(rotation, new float[] {0f, 0f, -1f});
        if (Math.hypot(forward[0], forward[2]) > POLE) {
            return (float) Math.toDegrees(Math.atan2(-forward[0], forward[2]));
        }
        // Avant à la verticale (ADR-209 D3) : il n'a plus de cap, le haut en donne un, celui d'où l'avant vient.
        float[] up = rotate(rotation, new float[] {0f, 1f, 0f});
        return (float) Math.toDegrees(forward[1] > 0 ? Math.atan2(up[0], -up[2]) : Math.atan2(-up[0], up[2]));
    }

    /** {@return {@code v} tourné par le quaternion unitaire {@code q = [x, y, z, w]}} */
    static float[] rotate(float[] q, float[] v) {
        float qx = q[0];
        float qy = q[1];
        float qz = q[2];
        float qw = q[3];
        // t = 2 (q × v) ; v' = v + w t + q × t
        float tx = 2 * (qy * v[2] - qz * v[1]);
        float ty = 2 * (qz * v[0] - qx * v[2]);
        float tz = 2 * (qx * v[1] - qy * v[0]);
        return new float[] {
            v[0] + qw * tx + (qy * tz - qz * ty),
            v[1] + qw * ty + (qz * tx - qx * tz),
            v[2] + qw * tz + (qx * ty - qy * tx)
        };
    }

    /** {@return le produit {@code a · b} de deux quaternions {@code [x, y, z, w]}} */
    static float[] multiply(float[] a, float[] b) {
        return new float[] {
            a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
            a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
            a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
            a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2]
        };
    }
}
