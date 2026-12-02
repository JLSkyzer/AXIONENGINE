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

    /** {@return l'identifiant 64 bits de la definition, tel que le NBT le porte} */
    public long hash() {
        return DefinitionIds.hash(id);
    }
}
