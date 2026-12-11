package dev.axion.net;

import dev.axion.definition.Definition;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntFunction;

/**
 * Ce sur quoi le client a bâti chaque assembly de son monde prédit (ADR-189 D4) : l'identifiant de la definition et
 * l'empreinte de son document. L'assembly lit un jour autre chose — la variante d'un facteur d'échelle, une definition
 * rechargée — sans changer d'entité : son corps prédit, ou son proxy, est alors périmé.
 *
 * <p>La variante d'échelle porte son identifiant et l'empreinte du document de l'auteur ; un contenu rechargé garde
 * l'identifiant et change d'empreinte. Il faut les deux pour voir les deux.
 *
 * <p>Logique pure, sans Forge ni natif. Thread du client seul.
 */
public final class PredictedBuilds {

    private record Build(String id, String sha256) {

        boolean is(Definition now) {
            return id.equals(now.id()) && sha256.equals(now.sha256());
        }
    }

    private final Map<Integer, Build> builds = new TreeMap<>();

    /**
     * Retient ce sur quoi une assembly vient d'être bâtie.
     *
     * @param assembly son identifiant réseau
     * @param definition la definition lue
     */
    public void built(int assembly, Definition definition) {
        builds.put(assembly, new Build(definition.id(), definition.sha256()));
    }

    /** @param assembly l'identifiant d'une assembly retirée du monde prédit */
    public void forget(int assembly) {
        builds.remove(assembly);
    }

    /** Oublie tout : le monde prédit se ferme. */
    public void clear() {
        builds.clear();
    }

    /**
     * {@return l'identifiant sur lequel l'assembly est bâtie, {@code null} sans}
     *
     * @param assembly son identifiant réseau
     */
    public String id(int assembly) {
        Build build = builds.get(assembly);
        return build == null ? null : build.id();
    }

    /**
     * {@return vrai si l'assembly lit désormais autre chose que ce sur quoi elle est bâtie}
     *
     * @param assembly son identifiant réseau
     * @param now la definition qu'elle lit ; {@code null} : le client ne la lit pas, le bâti reste
     */
    public boolean outdated(int assembly, Definition now) {
        Build build = builds.get(assembly);
        return build != null && now != null && !build.is(now);
    }

    /**
     * {@return vrai si seul le facteur d'échelle a changé : le même document, à une autre taille} Ses nodes, ses roues,
     * ses sièges et ses variables restent ; seules ses longueurs changent.
     *
     * @param assembly son identifiant réseau
     * @param now la definition qu'elle lit
     */
    public boolean rescaled(int assembly, Definition now) {
        Build build = builds.get(assembly);
        return outdated(assembly, now) && build.sha256().equals(now.sha256())
                && Definition.baseOf(build.id()).equals(Definition.baseOf(now.id()));
    }

    /**
     * {@return les assemblies dont le bâti est périmé, par identifiant croissant}
     *
     * @param now la definition que lit chacune ; {@code null} : inchangée
     */
    public List<Integer> outdated(IntFunction<Definition> now) {
        List<Integer> changed = new ArrayList<>();
        for (int assembly : builds.keySet()) {
            if (outdated(assembly, now.apply(assembly))) {
                changed.add(assembly);
            }
        }
        return changed;
    }
}
