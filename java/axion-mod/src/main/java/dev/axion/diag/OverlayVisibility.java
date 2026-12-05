package dev.axion.diag;

/**
 * Si l'overlay de diagnostic se montre (ADR-192 D8) : {@code overlay.enabled}, que la touche des Contrôles (D11)
 * bascule jusqu'à ce que l'option change. Logique pure.
 */
public final class OverlayVisibility {

    private Boolean option;
    private Boolean pressed;

    /**
     * {@return vrai si l'overlay se montre}
     *
     * @param enabled {@code overlay.enabled}
     */
    public boolean visible(boolean enabled) {
        if (option != null && option != enabled) {
            pressed = null;
        }
        option = enabled;
        return pressed != null ? pressed : enabled;
    }

    /**
     * La touche a été pressée.
     *
     * @param enabled {@code overlay.enabled}
     */
    public void toggle(boolean enabled) {
        pressed = !visible(enabled);
    }
}
