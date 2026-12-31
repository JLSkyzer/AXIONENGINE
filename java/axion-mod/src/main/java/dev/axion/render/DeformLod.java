package dev.axion.render;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Le niveau de déformation effectif d'une assembly selon sa taille à l'écran (14.7, R-1250, R-1251, C-68).
 *
 * <pre>
 *   taille_px &gt; 200          : niveau global
 *   200 ≥ taille_px &gt; 80    : min(niveau global, Q-3)
 *    80 ≥ taille_px &gt; 30    : min(niveau global, Q-2)
 *    30 ≥ taille_px &gt; 10    : min(niveau global, Q-1)
 *   taille_px ≤ 10           : Q-1
 * </pre>
 *
 * <p>Les seuils et l'hystérésis de 10 % sont ceux du LOD géométrique ({@code ax-render-prep/src/lod.rs}) :
 * l'ordre des bandes y est le même, et la même assembly ne change pas de bande dans l'une sans que l'autre
 * y soit prête à le faire. {@code RENDER_OUT} ne porte pas ce niveau (ADR-239 D5) : le rendu le calcule
 * lui-même, de la sphère de l'assembly et de la caméra, avec son propre état d'hystérésis.
 *
 * <p>Le champ plastique reste appliqué à toute distance (R-1250) : aucune bande ne ramène le niveau en
 * dessous de Q-1 tant que le niveau global en est un, et seul Q-0 global (rien ne se montre, 14.5) donne Q-0.
 *
 * <p>Render thread seul.
 */
public final class DeformLod {

    /** Seuils de taille apparente, en pixels, du plus grand au plus petit. */
    public static final float[] THRESHOLDS_PX = {200.0f, 80.0f, 30.0f, 10.0f};

    /** Hystérésis relative sur chaque seuil (R-1251). */
    public static final float HYSTERESIS = 0.10f;

    /** Bandes : celle de la taille la plus grande (0) à celle des plus petites (4). */
    public static final int BANDS = 5;

    /** Niveau plafond de chaque bande, {@code -1} : le niveau global. */
    private static final int[] CAPS = {-1, 3, 2, 1, 1};

    /** La bande et la dernière frame où l'assembly a été vue. */
    private final Map<Integer, int[]> bands = new HashMap<>();

    private int frame;

    /**
     * {@return la taille apparente d'une sphère, en pixels : son diamètre projeté sur la hauteur de la fenêtre}
     * Une sphère qui contient la caméra est infiniment grande, comme dans le LOD géométrique.
     *
     * @param viewportHeight hauteur de la fenêtre, en pixels
     * @param focal {@code 1 / tan(fov_y / 2)}, lu dans la projection
     * @param radius rayon de la sphère
     * @param distance distance de la caméra à son centre
     */
    public static float projectedPx(float viewportHeight, float focal, float radius, float distance) {
        if (!(distance > radius)) {
            return Float.POSITIVE_INFINITY;
        }
        return viewportHeight * radius * Math.abs(focal) / distance;
    }

    /** {@return la bande de {@code px} sans hystérésis} */
    public static int target(float px) {
        int below = 0;
        for (float threshold : THRESHOLDS_PX) {
            if (px <= threshold) {
                below++;
            }
        }
        return below;
    }

    /**
     * {@return la bande d'une assembly à cette frame, depuis celle de la précédente} On ne franchit un seuil
     * qu'au-delà de l'hystérésis.
     *
     * @param previous sa bande à la frame précédente, ou {@code null} : elle est nouvelle
     * @param px sa taille apparente
     */
    public static int band(Integer previous, float px) {
        if (previous == null) {
            return target(px);
        }
        int band = Math.min(Math.max(previous, 0), BANDS - 1);
        while (band < BANDS - 1 && px < THRESHOLDS_PX[band] * (1.0f - HYSTERESIS)) {
            band++;
        }
        while (band > 0 && px > THRESHOLDS_PX[band - 1] * (1.0f + HYSTERESIS)) {
            band--;
        }
        return band;
    }

    /**
     * {@return le niveau effectif de la bande : le plafond de la bande, sans dépasser le niveau global} Un niveau
     * global nul reste nul : le niveau ne se relève pas par la distance.
     *
     * @param global le niveau global, de 0 à 4
     * @param band la bande
     */
    public static int effective(int global, int band) {
        int cap = CAPS[Math.min(Math.max(band, 0), BANDS - 1)];
        return cap < 0 ? global : Math.min(global, cap);
    }

    /**
     * Le niveau d'une assembly à cette frame, son état d'hystérésis tenu.
     *
     * @param id identité stable de l'assembly (son entité)
     * @param global le niveau global, de 0 à 4
     * @param px sa taille apparente
     * @return son niveau effectif
     */
    public int level(int id, int global, float px) {
        int[] state = bands.get(id);
        int band = band(state == null ? null : state[0], px);
        bands.put(id, new int[] {band, frame});
        return effective(global, band);
    }

    /**
     * {@return le niveau d'une assembly dont la definition fixe un plancher ({@code deformation.min_quality}, R-1250)} Ni la
     * distance ni le budget ne la font descendre plus bas ; une déformation éteinte le reste.
     *
     * @param level son niveau effectif
     * @param global le niveau global, de 0 à 4
     * @param floor le plancher de sa definition, de 0 à 4 ; 0, aucun
     */
    public static int floored(int level, int global, int floor) {
        return global == 0 ? level : Math.max(level, floor);
    }

    /** {@return la bande qu'une assembly tenait à sa dernière frame, ou -1} */
    public int bandOf(int id) {
        int[] state = bands.get(id);
        return state == null ? -1 : state[0];
    }

    /** Ferme la frame : une assembly qu'elle n'a pas vue perd son état, la suivante repart sans hystérésis. */
    public void endFrame() {
        Iterator<int[]> states = bands.values().iterator();
        while (states.hasNext()) {
            if (states.next()[1] != frame) {
                states.remove();
            }
        }
        frame++;
    }

    /** {@return les assemblies dont l'état est tenu} */
    public int tracked() {
        return bands.size();
    }
}
