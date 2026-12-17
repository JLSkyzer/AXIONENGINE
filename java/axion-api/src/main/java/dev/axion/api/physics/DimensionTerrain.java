package dev.axion.api.physics;

import dev.axion.api.Experimental;
import java.util.Objects;

/**
 * Ce qu'une dimension a de terrain, pour une section dont le chunk n'est pas chargé (CAP-112, ADR-212 D6).
 *
 * <p>Une section dont le chunk n'est pas là est pleine et solide (R-640) : un véhicule ne traverse pas un relief qu'il
 * ne connaît pas. Une dimension {@link Terrain#NONE} n'a pas de terrain — une dimension du vide, une dimension spatiale
 * — : ses sections non chargées sont vides, et un engin y vole sans rien faire charger ni générer. Les sources sont
 * celles de l'échelle des distances (ADR-207 D5) : le fichier de surcharges du serveur l'emporte, puis le mod de la
 * dimension par {@link PhysicsService#setDimensionTerrain}, puis le fichier {@code axion/dimensions/<chemin>.json}
 * qu'un mod enregistre. Sans aucune, {@link Terrain#NORMAL}, de source {@link DistanceScaleSetting.Source#NONE}.
 *
 * @param terrain ce que la dimension a de terrain
 * @param source qui l'a posé
 */
@Experimental
public record DimensionTerrain(Terrain terrain, DistanceScaleSetting.Source source) {

    /** Ce qu'une dimension que rien ne règle a de terrain. */
    public static final DimensionTerrain DEFAULT = new DimensionTerrain(Terrain.NORMAL, DistanceScaleSetting.Source.NONE);

    /** Ce qu'une dimension a de terrain. */
    public enum Terrain {
        /** Du terrain partout où sa hauteur de construction le permet : une section non chargée y est pleine. */
        NORMAL,
        /** Aucun terrain : une section non chargée y est vide. */
        NONE
    }

    /**
     * Valide le réglage.
     *
     * @param terrain le terrain
     * @param source sa source
     */
    public DimensionTerrain {
        Objects.requireNonNull(terrain, "terrain");
        Objects.requireNonNull(source, "source");
    }
}
