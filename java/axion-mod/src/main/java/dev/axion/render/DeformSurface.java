package dev.axion.render;

/**
 * Un sommet sous le champ (14.2), calculé sur le CPU : la référence que le shader déformé doit égaler, et le
 * repli du backend vanilla (R-1243). Même formules que {@code axion_surface.vsh} et que
 * {@code ax_deform::surface::move_vertex} côté natif — l'une est la copie de l'autre :
 *
 * <pre>
 *   p'  = M·p + t                         le sommet, dans l'espace de sa part
 *   g   = A·p' + b                        coordonnées de nœud, bornées à la boîte
 *   D   = Σ wᵢ dᵢ                         huit nœuds, dont plastique i8·pas et élastique f16
 *   v'  = v + def_w · M⁻¹·D (+ M⁻¹·résidu)
 *   F   = I + def_w · M⁻¹ (Σₐ ∂D/∂gₐ ⊗ Aₐ) M
 *   n'  = cof(F)·n / ‖·‖ ,  t' = F·t / ‖·‖   (rien si det F ≤ 0 : R-1201 ; rien si NO_DEFORM_NORMALS : R-1202)
 * </pre>
 *
 * <p>Arithmétique {@code float} scalaire, ordre fixe, sans FMA : le même sommet donne les mêmes bits d'un
 * lancement à l'autre (INV-14). Le compteur de lectures est celui de T-911 : il dénombre les {@code texelFetch}
 * que le shader ferait.
 */
public final class DeformSurface {

    private DeformSurface() {}

    /**
     * Ce que le shader lit, et ce qu'il ne peut pas dire : lectures de texels et cellules inversées.
     */
    public static final class Counters {
        /** Lectures de la couche plastique. */
        public long plasticFetches;
        /** Lectures de la couche élastique. */
        public long elasticFetches;
        /** Lectures de la table de résidus. */
        public long residualFetches;
        /** Sommets calculés. */
        public long vertices;
        /** Sommets dont {@code det F ≤ 0} : la normale de repos a été gardée ({@code axion.deform.inverted_cells}). */
        public long invertedCells;

        /** {@return toutes les lectures de champ} */
        public long fetches() {
            return plasticFetches + elasticFetches + residualFetches;
        }
    }

    /**
     * Le champ d'une région, tel que le dessin le lit.
     *
     * @param res nœuds par axe de la vue
     * @param grid les douze flottants de {@link DeformGeometry.Region#grid}
     * @param plastic déplacements plastiques, en mètres, trois par nœud
     * @param elastic déplacements élastiques, en mètres, ou {@code null}
     * @param residuals résidus triés par rang de sommet, chacun {@code {sommet, qx, qy, qz}}, ou {@code null}
     * @param step pas de quantification des résidus, en mètres
     * @param torn rangs des sommets que le natif déclare déchirés, croissants (ADR-246), jamais {@code null}
     */
    public record Lattice(
            int[] res, float[] grid, float[] plastic, float[] elastic, int[][] residuals, float step, int[] torn) {

        /** Un champ sans sommet déchiré. */
        public Lattice(int[] res, float[] grid, float[] plastic, float[] elastic, int[][] residuals, float step) {
            this(res, grid, plastic, elastic, residuals, step, new int[0]);
        }
    }

    /**
     * Un sommet déplacé.
     *
     * @param position sa position
     * @param normal sa normale, unitaire
     * @param tangent sa tangente, unitaire
     * @param inverted {@code det F ≤ 0} : normale et tangente de repos gardées
     */
    public record Moved(float[] position, float[] normal, float[] tangent, boolean inverted) {}

    /**
     * Déplace un sommet.
     *
     * @param lattice le champ de sa région
     * @param toPart {@code mat4x3} colonne-major : du sommet vers l'espace de la part
     * @param fromPart son inverse
     * @param position position du sommet, après le skinning s'il y en a (R-792)
     * @param normal sa normale
     * @param tangent sa tangente, ou {@code null} : le repli vanilla n'en a pas
     * @param weight son {@code def_w}, de 0 à 1
     * @param vertex son rang dans l'asset, pour le résidu
     * @param keepNormals vrai si le node porte {@code NO_DEFORM_NORMALS} (R-1202)
     * @param counters les compteurs, ou {@code null}
     * @return le sommet déplacé
     */
    public static Moved move(Lattice lattice, float[] toPart, float[] fromPart, float[] position, float[] normal,
            float[] tangent, float weight, int vertex, boolean keepNormals, Counters counters) {
        int[] res = lattice.res();
        float[] grid = lattice.grid();
        float[] pp = apply(toPart, position);
        float[] g = new float[3];
        float[] cell = new float[3];
        float[] at = new float[3];
        for (int axis = 0; axis < 3; axis++) {
            float value = grid[axis * 4] * pp[0] + grid[axis * 4 + 1] * pp[1] + grid[axis * 4 + 2] * pp[2]
                    + grid[axis * 4 + 3];
            float high = res[axis] - 1;
            g[axis] = Math.min(Math.max(value, 0.0f), high);
            cell[axis] = Math.min((float) Math.floor(g[axis]), high - 1.0f);
            at[axis] = g[axis] - cell[axis];
        }
        float[][] d = new float[8][3];
        for (int corner = 0; corner < 8; corner++) {
            int x = (int) cell[0] + (corner & 1);
            int y = (int) cell[1] + (corner >> 1 & 1);
            int z = (int) cell[2] + (corner >> 2 & 1);
            int node = x + res[0] * (y + res[1] * z);
            for (int c = 0; c < 3; c++) {
                d[corner][c] = lattice.plastic()[node * 3 + c];
            }
            if (counters != null) {
                counters.plasticFetches++;
            }
            if (lattice.elastic() != null) {
                for (int c = 0; c < 3; c++) {
                    d[corner][c] += lattice.elastic()[node * 3 + c];
                }
                if (counters != null) {
                    counters.elasticFetches++;
                }
            }
        }
        float[] moved = new float[3];
        for (int corner = 0; corner < 8; corner++) {
            float share = corner(at, corner);
            for (int c = 0; c < 3; c++) {
                moved[c] += d[corner][c] * share;
            }
        }
        // Le long de chaque axe de la boîte, la pente du déplacement.
        float[][] slope = new float[3][3];
        for (int axis = 0; axis < 3; axis++) {
            int bit = 1 << axis;
            for (int corner = 0; corner < 8; corner++) {
                if ((corner & bit) != 0) {
                    continue;
                }
                float share = 1.0f;
                for (int other = 0; other < 3; other++) {
                    if (other != axis) {
                        share *= (corner >> other & 1) == 1 ? at[other] : 1.0f - at[other];
                    }
                }
                for (int c = 0; c < 3; c++) {
                    slope[axis][c] += (d[corner | bit][c] - d[corner][c]) * share;
                }
            }
        }
        // G = Σₐ pente ⊗ ligne : colonne j, composante c.
        float[][] gradient = new float[3][3];
        for (int j = 0; j < 3; j++) {
            for (int axis = 0; axis < 3; axis++) {
                for (int c = 0; c < 3; c++) {
                    gradient[j][c] += slope[axis][c] * grid[axis * 4 + j];
                }
            }
        }
        float[] back = linear(fromPart, moved);
        float[] out = new float[3];
        for (int c = 0; c < 3; c++) {
            out[c] = position[c] + back[c] * weight;
        }
        if (lattice.residuals() != null && lattice.residuals().length > 0) {
            int[] found = residual(lattice.residuals(), vertex, counters);
            if (found != null) {
                float[] extra = linear(fromPart, new float[] {
                    found[1] * lattice.step(), found[2] * lattice.step(), found[3] * lattice.step()});
                for (int c = 0; c < 3; c++) {
                    out[c] += extra[c];
                }
            }
        }
        if (counters != null) {
            counters.vertices++;
        }
        if (keepNormals) {
            return new Moved(out, normal.clone(), tangent == null ? null : tangent.clone(), false);
        }
        // F = I + w · M⁻¹ · G · M, par colonnes.
        float[][] f = new float[3][3];
        for (int j = 0; j < 3; j++) {
            float[] column = new float[3];
            // (G·M) colonne j : G appliquée à la colonne j de M.
            float[] mj = {toPart[j * 3], toPart[j * 3 + 1], toPart[j * 3 + 2]};
            for (int c = 0; c < 3; c++) {
                column[c] = gradient[0][c] * mj[0] + gradient[1][c] * mj[1] + gradient[2][c] * mj[2];
            }
            float[] rotated = linear(fromPart, column);
            for (int c = 0; c < 3; c++) {
                f[j][c] = (j == c ? 1.0f : 0.0f) + rotated[c] * weight;
            }
        }
        float[] a = f[0];
        float[] b = f[1];
        float[] c = f[2];
        float[] cofA = cross(b, c);
        float[] cofB = cross(c, a);
        float[] cofC = cross(a, b);
        float determinant = a[0] * cofA[0] + a[1] * cofA[1] + a[2] * cofA[2];
        float[] turned = new float[3];
        for (int i = 0; i < 3; i++) {
            turned[i] = cofA[i] * normal[0] + cofB[i] * normal[1] + cofC[i] * normal[2];
        }
        float length = (float) Math.sqrt(turned[0] * turned[0] + turned[1] * turned[1] + turned[2] * turned[2]);
        boolean inverted = determinant <= 0.0f || length <= 0.0f;
        if (inverted) {
            if (counters != null) {
                counters.invertedCells++;
            }
            return new Moved(out, normal.clone(), tangent == null ? null : tangent.clone(), true);
        }
        float[] newNormal = {turned[0] / length, turned[1] / length, turned[2] / length};
        if (tangent == null) {
            return new Moved(out, newNormal, null, false);
        }
        float[] pushed = new float[3];
        for (int i = 0; i < 3; i++) {
            pushed[i] = a[i] * tangent[0] + b[i] * tangent[1] + c[i] * tangent[2];
        }
        float tangentLength = (float) Math.sqrt(pushed[0] * pushed[0] + pushed[1] * pushed[1] + pushed[2] * pushed[2]);
        float[] newTangent = tangentLength > 0.0f
                ? new float[] {pushed[0] / tangentLength, pushed[1] / tangentLength, pushed[2] / tangentLength}
                : tangent.clone();
        return new Moved(out, newNormal, newTangent, false);
    }

    /** Le poids trilinéaire d'un coin : le produit, axe après axe, de {@code at} ou de {@code 1 - at}. */
    private static float corner(float[] at, int corner) {
        float share = 1.0f;
        for (int axis = 0; axis < 3; axis++) {
            share *= (corner >> axis & 1) == 1 ? at[axis] : 1.0f - at[axis];
        }
        return share;
    }

    /** La recherche par dichotomie du shader : chaque sonde est une lecture. */
    private static int[] residual(int[][] entries, int vertex, Counters counters) {
        int low = 0;
        int high = entries.length - 1;
        for (int step = 0; step < 16 && low <= high; step++) {
            int mid = (low + high) >> 1;
            if (counters != null) {
                counters.residualFetches++;
            }
            if (entries[mid][0] == vertex) {
                return entries[mid];
            }
            if (Integer.compareUnsigned(entries[mid][0], vertex) < 0) {
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return null;
    }

    /** {@return {@code M·p + t}, {@code m} un {@code mat4x3} colonne-major} */
    static float[] apply(float[] m, float[] p) {
        return new float[] {
            m[0] * p[0] + m[3] * p[1] + m[6] * p[2] + m[9],
            m[1] * p[0] + m[4] * p[1] + m[7] * p[2] + m[10],
            m[2] * p[0] + m[5] * p[1] + m[8] * p[2] + m[11],
        };
    }

    /** {@return la partie linéaire de {@code m} appliquée à {@code v}} */
    static float[] linear(float[] m, float[] v) {
        return new float[] {
            m[0] * v[0] + m[3] * v[1] + m[6] * v[2],
            m[1] * v[0] + m[4] * v[1] + m[7] * v[2],
            m[2] * v[0] + m[5] * v[1] + m[8] * v[2],
        };
    }

    private static float[] cross(float[] a, float[] b) {
        return new float[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }
}
