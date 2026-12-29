package dev.axion.seat;

/**
 * Le curseur de la souris dans son cercle (CAP-122, ADR-230 D4) : son écart au centre, en parts du rayon, est la position
 * du manche. Il ne sort pas du cercle : poussé contre le bord, il y glisse. Logique pure, sans Forge.
 */
public final class StickCursor {

    private double x;
    private double y;

    /** Une position, de −1 à 1 par axe : à droite et en haut, positifs. */
    public record Position(double x, double y) {}

    /** Ramène le curseur au centre. */
    public void center() {
        x = 0;
        y = 0;
    }

    /**
     * Déplace le curseur.
     *
     * @param right le mouvement à droite, en parts du rayon
     * @param up le mouvement en haut
     */
    public void move(double right, double up) {
        if (!Double.isFinite(right) || !Double.isFinite(up)) {
            return;
        }
        x += right;
        y += up;
        double length = Math.hypot(x, y);
        if (length > 1) {
            x /= length;
            y /= length;
        }
    }

    /**
     * Rapproche le curseur du centre, sans le dépasser.
     *
     * @param distance la distance à parcourir, en parts du rayon
     */
    public void relax(double distance) {
        double length = Math.hypot(x, y);
        double left = length > distance ? (length - distance) / length : 0;
        x *= left;
        y *= left;
    }

    /** {@return où est le curseur dans le cercle, tel qu'il se dessine} */
    public Position shown() {
        return new Position(x, y);
    }

    /**
     * {@return la position du manche} Nulle dans la zone morte ; au-delà, elle repart de zéro et vaut 1 au bord.
     *
     * @param deadZone la zone morte, en part du rayon, sous 1
     */
    public Position stick(double deadZone) {
        double length = Math.hypot(x, y);
        if (length <= deadZone) {
            return new Position(0, 0);
        }
        double scale = Math.min(1, (length - deadZone) / (1 - deadZone)) / length;
        return new Position(x * scale, y * scale);
    }
}
