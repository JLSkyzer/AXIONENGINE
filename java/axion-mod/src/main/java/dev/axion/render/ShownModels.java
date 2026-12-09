package dev.axion.render;

import dev.axion.asset.AssetRegistry.Published;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * CAP-33 : le modèle que dessine chaque assembly. Quand son asset change — recompilé, rechargé, un autre chemin, une
 * autre definition qui remplace la sienne —, l'ancien reste dessiné, avec ce que la passe en tire (corps, pistes,
 * parents des nœuds), tant que le neuf charge ; prêt, le neuf le remplace. L'ancien n'est plus tenu par le cache — le
 * neuf a échoué, le budget l'a déchargé, les ressources ont été rechargées — : la boîte de repli, comme avant. Une
 * entrée par assembly dessinée, tenue faiblement : une assembly partie du monde est oubliée. Fil de rendu.
 *
 * @param <K> l'assembly
 * @param <A> l'asset prêt
 * @param <R> ce que la passe tire de l'asset
 */
public final class ShownModels<K, A, R> {

    private final Map<K, Shown<R>> shown = new WeakHashMap<>();

    /** Le cache des assets prêts, et de ceux qu'il tient encore pendant un chargement. */
    public interface Assets<A> {

        /**
         * @param path chemin de l'asset
         * @param source contenu voulu
         * @return l'asset prêt de ce contenu, ou {@code null}
         */
        A get(String path, Published source);

        /**
         * @param path chemin de l'asset
         * @param source contenu dessiné jusqu'ici
         * @return l'asset de ce contenu s'il est encore tenu, ou {@code null}
         */
        A held(String path, Published source);
    }

    /**
     * Ce qu'une assembly dessine à cette image.
     *
     * @param asset l'asset
     * @param rig ce que la passe en tire
     */
    public record Drawn<A, R>(A asset, R rig) {}

    /**
     * @param key l'assembly
     * @param path le chemin de son asset
     * @param source son contenu
     * @param rig ce que la passe en tire
     * @param assets le cache
     * @return l'asset à dessiner, ou {@code null} pour la boîte de repli
     */
    public Drawn<A, R> draw(K key, String path, Published source, R rig, Assets<A> assets) {
        A fresh = path == null || source == null ? null : assets.get(path, source);
        if (fresh != null) {
            shown.put(key, new Shown<>(path, source, rig, false));
            return new Drawn<>(fresh, rig);
        }
        Shown<R> last = shown.get(key);
        A held = last == null ? null : assets.held(last.path, last.source);
        if (held == null) {
            shown.remove(key);
            return null;
        }
        if (!last.holding) {
            shown.put(key, new Shown<>(last.path, last.source, last.rig, true));
        }
        return new Drawn<>(held, last.rig);
    }

    /**
     * @param key l'assembly
     * @return ce qui est tiré de l'ancien modèle si l'assembly le dessine encore, ou {@code null}
     */
    public R holding(K key) {
        Shown<R> last = shown.get(key);
        return last != null && last.holding ? last.rig : null;
    }

    /** Oublie tous les modèles affichés. */
    public void clear() {
        shown.clear();
    }

    /** Le dernier modèle prêt dessiné pour une assembly, et s'il l'est encore à la place d'un neuf. */
    private record Shown<R>(String path, Published source, R rig, boolean holding) {}
}
