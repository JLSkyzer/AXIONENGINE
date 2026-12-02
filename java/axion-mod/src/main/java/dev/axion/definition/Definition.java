package dev.axion.definition;

import com.google.gson.JsonObject;
import java.util.Objects;

/**
 * Definition acceptée.
 *
 * <p>Seuls les champs obligatoires du schéma 1 sont décodés ici. Le reste du
 * document est gardé tel que l'auteur l'a écrit : l'absence d'un champ
 * optionnel est une information — le système consommateur applique alors son
 * défaut (ADR-109, point 6) — qu'un défaut rempli à la lecture effacerait.
 *
 * @param id identifiant, {@code <ns>:<chemin>} sous {@code axion/definitions}
 * @param location ressource d'origine
 * @param schema version de schéma, {@code 1}
 * @param asset modèle désigné, sous la forme {@code <ns>:axion/<chemin>}
 * @param kind genre d'assembly
 * @param root document complet ; à l'échelle de son champ {@code scale}, dont les longueurs sont déjà multipliées
 *     (ADR-188 D6, {@link DefinitionScale})
 * @param sha256 empreinte SHA-256 de sa forme canonique ({@link CanonicalJson}, ADR-162 D4), en hexadécimal : la
 *     même pour un même contenu, qu'il vienne d'un fichier ou du builder
 */
public record Definition(
        String id,
        String location,
        int schema,
        String asset,
        AssemblyKind kind,
        JsonObject root,
        String sha256) {

    /** Garde une copie : un arbre Gson est modifiable, une definition acceptée non. */
    public Definition {
        Objects.requireNonNull(id);
        Objects.requireNonNull(location);
        Objects.requireNonNull(asset);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(sha256);
        root = root.deepCopy();
    }

    /** {@return une copie du document} */
    @Override
    public JsonObject root() {
        return root.deepCopy();
    }

    /** {@return l'échelle de la definition (ADR-188 D6), 1 sans le champ {@code scale}} */
    public double scale() {
        return DefinitionScale.of(root);
    }

    /**
     * {@return le chemin sous lequel lire l'asset de cette definition dans le registre d'assets}
     *
     * <p>C'est {@link #asset()} à l'échelle 1 ; sinon la variante compilée à son échelle (ADR-188 D6).
     */
    public String assetKey() {
        return dev.axion.asset.AssetRegistry.variantPath(asset, scale());
    }

    /** Le séparateur de la variante d'échelle d'une instance dans un identifiant (ADR-189 D2). */
    public static final String VARIANT_MARK = "#scale=";

    /**
     * {@return le facteur d'instance arrondi au millième (ADR-189 D1)}
     *
     * @param factor le facteur demandé
     */
    public static double roundedFactor(double factor) {
        return Math.round(factor * 1000.0) / 1000.0;
    }

    /**
     * {@return l'identifiant de la variante d'échelle d'une definition} Le produit des deux échelles, arrondi à 4
     * décimales, le dit : deux facteurs qui donnent la même taille partagent une variante.
     *
     * @param id identifiant de la definition de base
     * @param product l'échelle effective, celle de la definition fois celle de l'instance
     */
    public static String variantId(String id, double product) {
        return id + VARIANT_MARK + roundedProduct(product);
    }

    private static double roundedProduct(double product) {
        return Math.round(product * 10000.0) / 10000.0;
    }

    /**
     * La definition à l'échelle d'une instance (ADR-189 D1) : le même document dont chaque longueur est multipliée par
     * {@code factor} ({@link DefinitionScale}), sous l'identifiant de sa variante, avec son champ {@code scale} porté à
     * l'échelle effective — l'asset se lit donc sous la variante de cette échelle. Son empreinte reste celle du document
     * de l'auteur.
     *
     * @param factor le facteur d'instance, déjà arrondi ({@link #roundedFactor})
     * @return la variante
     * @throws IllegalArgumentException si le facteur, ou l'échelle effective, sort de {@link DefinitionScale#MIN} à
     *     {@link DefinitionScale#MAX}
     */
    public Definition scaledBy(double factor) {
        double product = roundedProduct(scale() * factor);
        if (!(factor >= DefinitionScale.MIN && factor <= DefinitionScale.MAX)) {
            throw new IllegalArgumentException("facteur d'échelle " + factor + " hors de " + DefinitionScale.MIN + " à "
                    + DefinitionScale.MAX);
        }
        if (!(product >= DefinitionScale.MIN && product <= DefinitionScale.MAX)) {
            throw new IllegalArgumentException("échelle effective " + product + " (definition " + scale() + " × instance "
                    + factor + ") hors de " + DefinitionScale.MIN + " à " + DefinitionScale.MAX);
        }
        JsonObject scaled = DefinitionScale.apply(root, factor).deepCopy();
        scaled.addProperty("scale", product);
        return new Definition(variantId(id, product), location, schema, asset, kind, scaled, sha256);
    }

    /**
     * {@return l'identifiant de la definition de base d'un identifiant de variante d'échelle ; l'identifiant lui-même
     * sinon} Ce que {@link #variantId} a fabriqué, à l'envers.
     *
     * @param id l'identifiant d'une definition ou de sa variante
     */
    public static String baseOf(String id) {
        int mark = id.indexOf(VARIANT_MARK);
        return mark < 0 ? id : id.substring(0, mark);
    }

    /** {@return l'identifiant 64 bits de la definition, tel que le NBT le porte} */
    public long hash() {
        return DefinitionIds.hash(id);
    }
}
