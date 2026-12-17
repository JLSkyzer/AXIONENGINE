package dev.axion.seat;

/**
 * La souris qu'un siège tient (ADR-208 D4) : ce que la vue a tourné depuis qu'on l'a gardée lui est rendu, et compté
 * comme mouvement de souris pour la prochaine entrée. La caméra ne voit pas le tour. Logique pure, sans Forge : les
 * angles sont ceux de Minecraft, en degrés, lacet croissant vers la droite et tangage croissant vers le bas.
 */
public final class HeldMouse {

    private float yaw;
    private float pitch;
    private boolean kept;
    /** Les degrés pas encore envoyés, à droite puis en haut. */
    private double right;
    private double up;

    /** Ce que la vue doit rendre, en degrés, à retrancher de son lacet et de son tangage. */
    public record Turn(float yaw, float pitch) {

        /** Rien à rendre. */
        public static final Turn NONE = new Turn(0f, 0f);
    }

    /**
     * Garde la vue telle qu'elle est, avant que la souris ne la tourne.
     *
     * @param viewYaw son lacet
     * @param viewPitch son tangage
     */
    public void keep(float viewYaw, float viewPitch) {
        yaw = viewYaw;
        pitch = viewPitch;
        kept = true;
    }

    /**
     * {@return ce que la vue a tourné depuis {@link #keep}, à lui rendre} Il s'ajoute au mouvement en attente.
     *
     * @param viewYaw son lacet à présent
     * @param viewPitch son tangage à présent
     */
    public Turn take(float viewYaw, float viewPitch) {
        if (!kept) {
            return Turn.NONE;
        }
        float turned = viewYaw - yaw;
        turned -= 360f * (float) Math.floor((turned + 180f) / 360f);
        float lowered = viewPitch - pitch;
        right += turned;
        up -= lowered;
        return new Turn(turned, lowered);
    }

    /**
     * {@return le regard d'une entrée, avec le mouvement en attente, qui est alors envoyé} Ce que la quantification
     * laisse reste pour la suivante ; ce qu'une entrée ne peut pas porter est perdu.
     *
     * @param look le regard de l'entrée
     */
    public Gaze drain(Gaze look) {
        Gaze sent = look.withMouse(right, up);
        right = rest(right - sent.mouseRight());
        up = rest(up - sent.mouseUp());
        return sent;
    }

    private static double rest(double degrees) {
        return Math.abs(degrees) <= 1.0 / Gaze.MOUSE_STEPS_PER_DEGREE ? degrees : 0.0;
    }

    /** Oublie la vue gardée et le mouvement en attente : plus aucun siège ne tient la souris. */
    public void forget() {
        kept = false;
        right = 0.0;
        up = 0.0;
    }
}
