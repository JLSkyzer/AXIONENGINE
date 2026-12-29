package dev.axion.physics;

/**
 * D'où la couche Forge relit ce que la tôle d'une assembly emporte (CAP-124, ADR-242 D3) : une lecture du natif par
 * assembly, qui ne se paie qu'avec la version que l'appelant a lue en dernier.
 */
@FunctionalInterface
public interface FollowSource {

    /**
     * Lit l'état de la tôle d'une assembly.
     *
     * @param index index du handle de l'assembly
     * @param generation génération du handle
     * @param since la version lue en dernier, ou 0 : si elle est la courante, le bloc rendu se réduit à son en-tête
     * @return le bloc, ou {@code null} si rien ne suit la tôle de cette assembly (pas de section, pas de région)
     */
    dev.axion.entity.FollowBlock read(int index, int generation, int since);
}
