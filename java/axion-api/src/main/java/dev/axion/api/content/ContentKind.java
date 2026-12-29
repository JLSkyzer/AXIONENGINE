package dev.axion.api.content;

import dev.axion.api.Experimental;

/**
 * Les familles de contenu qu'un mod enregistre auprès d'AXION (ADR-162 D3).
 *
 * <p>Chacune a son dossier sous le dossier qu'un mod enregistre ({@link ContentRegistrar#registerFolder}) :
 * {@code definitions/}, {@code models/}, {@code physics_materials/}, {@code collision_groups/},
 * {@code block_materials/}, {@code tires/}, {@code dimensions/}, {@code fluids/}, {@code damage_sources/}. AXION les résout dans cet ordre-là, inversé pour les modèles : une
 * definition nomme son modèle, ses groupes, ses matériaux et ses pneus, qui doivent donc être connus avant
 * elle.
 */
@Experimental
public enum ContentKind {

    /** Les modèles 3D (GLB, OBJ, STL), avec leurs fichiers d'options et leurs fichiers voisins. */
    MODEL("models"),
    /** Les matériaux physiques (DM-07, ADR-145). */
    PHYSICS_MATERIAL("physics_materials"),
    /** Les groupes de collision (R-980, ADR-132). */
    COLLISION_GROUP("collision_groups"),
    /** Les correspondances bloc vers matériau physique (§11.4, ADR-145). */
    BLOCK_MATERIAL("block_materials"),
    /** Les profils de pneu (ADR-159). */
    TIRE("tires"),
    /**
     * Les échelles des distances par dimension (ADR-207 D5, CAP-113) : un fichier {@code <chemin>.json} par dimension
     * {@code <ns>:<chemin>}, la source la plus faible des trois.
     */
    DIMENSION("dimensions"),
    /**
     * Les masses volumiques des fluides (ADR-213 D3) : un fichier {@code <chemin>.json} par type de fluide
     * {@code <ns>:<chemin>}, la source la plus faible des trois.
     */
    FLUID("fluids"),
    /**
     * Les sources de dégâts (ADR-236 D10, CAP-40) : un fichier {@code <chemin>.json} par type de dégâts de Minecraft, avec son
     * profil d'énergie. L'ordre des identifiants de fichier donne le rang de chaque source, que les impacts portent.
     */
    DAMAGE_SOURCE("damage_sources"),
    /** Les definitions (C-27). */
    DEFINITION("definitions");

    private final String folder;

    ContentKind(String folder) {
        this.folder = folder;
    }

    /** {@return le nom du dossier de cette famille, sous le dossier qu'un mod enregistre} */
    public String folder() {
        return folder;
    }
}
