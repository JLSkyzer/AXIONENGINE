package dev.axion.entity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Les causes qui cachent un node d'une assembly (CAP-39, précision d'ADR-190 du 2026-12-10), sur le modèle du gel
 * (ADR-183) : un node est caché tant qu'<b>une</b> cause tient, et chacune se retire seule. La porte qu'un mod
 * d'ascenseur cache ne réapparaît pas parce que le {@code show_node} d'une definition passe par là.
 *
 * <p>Une cause a la forme de celle d'un modificateur : {@code espace:chemin}, en minuscules. Les causes vivent au
 * serveur, dans l'état des nodes ({@code NodeStates}) et sa sauvegarde ; le client ne reçoit que « caché ».
 */
public final class NodeCauses {

    /** Le masque d'une action de definition ({@code hide_node}), et celui d'une sauvegarde d'avant les causes. */
    public static final String ACTION = "axion:action";

    /** Le masque d'un remplacement : l'original remplacé, et le remplaçant qu'aucun {@code swap_mesh} n'appelle. */
    public static final String SWAP = "axion:swap";

    /** Le masque posé par l'API quand l'appelant n'est d'aucun mod reconnu. */
    public static final String API = "axion:api";

    /** Le plus de causes qu'un node tient à la fois, celle d'un remplacement comprise. */
    public static final int MAX = 16;

    private NodeCauses() {}

    /**
     * Vérifie une cause.
     *
     * @param cause {@code espace:chemin}
     * @return la cause
     * @throws IllegalArgumentException si elle est absente, trop longue ou mal formée
     */
    public static String check(String cause) {
        if (!FreezeCauses.wellFormed(cause)) {
            throw new IllegalArgumentException("cause de masquage mal formée (espace:chemin, " + FreezeCauses.MAX_LENGTH
                    + " caractères au plus) : " + cause);
        }
        return cause;
    }

    /**
     * Relit les causes d'un node gardé. Un NBT ne fait pas foi : une cause illisible ou en double est ignorée, et le
     * surplus au-delà de {@link #MAX} aussi. Un node gardé caché dont aucune cause ne se relit — une sauvegarde d'avant
     * les causes, ou une liste abîmée — reste caché : par le remplacement si c'en est un qui le cachait, par les actions
     * sinon.
     *
     * @param hidden le booléen que la sauvegarde garde
     * @param saved les causes gardées
     * @param replaced vrai si le node est remplacé, ou n'est qu'un remplaçant
     * @param replacementGone vrai si son remplaçant a quitté le modèle : le masque du remplacement tombe avec lui
     * @return les causes du node ; vide s'il est montré
     */
    public static List<String> restore(boolean hidden, Collection<String> saved, boolean replaced,
            boolean replacementGone) {
        LinkedHashSet<String> causes = new LinkedHashSet<>();
        for (String cause : new ArrayList<>(saved)) {
            if (causes.size() >= MAX) {
                break;
            }
            if (FreezeCauses.wellFormed(cause)) {
                causes.add(cause);
            }
        }
        if (replacementGone) {
            // Sans cause gardée, seul le remplacement le cachait aux yeux d'avant : il se montre (ADR-190, Évolution).
            causes.remove(SWAP);
        } else if (causes.isEmpty() && hidden) {
            causes.add(replaced ? SWAP : ACTION);
        }
        return List.copyOf(causes);
    }
}
