package dev.axion.render;

import java.util.ArrayList;
import java.util.List;

/**
 * Les cibles de morph que pilote le champ de déformation (14.8, R-1261, R-1262, ADR-239 D6) : le plafond
 * {@code render.max_morph_targets_per_asset} et le poids de chaque cible, tiré d'une statistique du champ par une
 * courbe {@code map}.
 *
 * <p>Une cible n'est chargée en mémoire GPU que si la definition la déclare ; sans déclaration, rien n'est choisi,
 * rien n'est alloué, et le système de base n'en est pas dégradé (R-1262). Au-delà du plafond, les cibles retenues
 * sont les premières déclarées : la definition les ordonne par importance, et le choix ne dépend ni de l'état du
 * champ ni de l'ordre d'arrivée des pages.
 *
 * <p>Logique pure.
 */
public final class DeformMorphs {

    private DeformMorphs() {}

    /**
     * Une cible déclarée.
     *
     * @param target nom de la cible dans l'asset
     * @param source la statistique qui la pilote, une source {@code region.*} ou {@code deform.*}
     * @param mapX abscisses de la courbe, croissantes
     * @param mapY ordonnées de la courbe
     */
    public record Declared(String target, String source, double[] mapX, double[] mapY) {}

    /**
     * Les cibles qu'une definition charge : déclarées par elle, portées par son modèle, au plafond près. {@code declared} et
     * {@code targets} se suivent rang par rang. Une instance par definition chargée : l'identité la distingue d'une autre.
     */
    public static final class Loaded {
        private final List<Declared> declared;
        private final List<MorphTargets.Target> targets;
        private final List<String> sources;

        private Loaded(List<Declared> declared, List<MorphTargets.Target> targets) {
            this.declared = List.copyOf(declared);
            this.targets = List.copyOf(targets);
            this.sources = declared.stream().map(Declared::source).distinct().toList();
        }

        /** {@return leur déclaration} */
        public List<Declared> declared() {
            return declared;
        }

        /** {@return ce qu'elles font aux sommets du modèle} */
        public List<MorphTargets.Target> targets() {
            return targets;
        }

        /** {@return les sources du champ qu'elles lisent, chacune une fois} */
        public List<String> sources() {
            return sources;
        }
    }

    /**
     * Choisit ce qu'une definition charge des cibles de son modèle (R-1261). Ce qui n'agira pas est dit, une fois, au chargement :
     * une cible que le modèle n'a pas, une source qui ne désigne aucune région, une cible au-delà du plafond.
     *
     * @param declared les cibles déclarées, dans l'ordre de la definition
     * @param model les cibles du modèle
     * @param geometry les régions du modèle, ou {@code null} : il n'en a pas
     * @param cap {@code render.max_morph_targets_per_asset}
     * @param note reçoit chaque chose à dire
     * @return les cibles chargées, ou {@code null} : aucune
     */
    public static Loaded load(List<Declared> declared, List<MorphTargets.Target> model, DeformGeometry geometry, int cap,
            java.util.function.Consumer<String> note) {
        List<Declared> usable = new ArrayList<>();
        for (Declared one : declared) {
            if (model.stream().noneMatch(target -> target.name().equals(one.target()))) {
                note.accept("deformation.extras.morphs : le modèle n'a pas de cible de forme « " + one.target() + " »");
            } else if (geometry == null || DeformStats.regions(geometry, one.source()).length == 0) {
                note.accept("deformation.extras.morphs : la cible « " + one.target() + " » lit « " + one.source()
                        + " », qui ne désigne aucune région du modèle");
            } else {
                usable.add(one);
            }
        }
        List<Declared> kept = select(usable, cap);
        for (Declared one : usable.subList(kept.size(), usable.size())) {
            note.accept("deformation.extras.morphs : la cible « " + one.target()
                    + " » passe le plafond render.max_morph_targets_per_asset (" + cap + "), elle n'est pas chargée");
        }
        if (kept.isEmpty()) {
            return null;
        }
        return new Loaded(kept, kept.stream()
                .map(one -> model.stream().filter(target -> target.name().equals(one.target())).findFirst().orElseThrow())
                .toList());
    }

    /**
     * {@return les cibles à charger : les {@code cap} premières déclarées} Un plafond nul ou négatif n'en retient aucune.
     *
     * @param declared les cibles déclarées, dans l'ordre de la definition
     * @param cap {@code render.max_morph_targets_per_asset}
     */
    public static List<Declared> select(List<Declared> declared, int cap) {
        return new ArrayList<>(declared.subList(0, Math.max(0, Math.min(cap, declared.size()))));
    }

    /**
     * {@return le poids d'une cible, de 0 à 1} La statistique passe par la courbe, interpolée, bornée à ses deux bouts ;
     * une statistique absente (pas de champ) donne le poids de repos 0.
     *
     * @param declared la cible
     * @param statistic la valeur de sa source, ou {@code null}
     */
    public static float weight(Declared declared, Float statistic) {
        if (statistic == null || !Float.isFinite(statistic) || declared.mapX().length == 0) {
            return 0.0f;
        }
        double[] xs = declared.mapX();
        double[] ys = declared.mapY();
        double x = statistic;
        double y;
        if (x <= xs[0]) {
            y = ys[0];
        } else if (x >= xs[xs.length - 1]) {
            y = ys[ys.length - 1];
        } else {
            int at = 1;
            while (xs[at] < x) {
                at++;
            }
            double t = (x - xs[at - 1]) / (xs[at] - xs[at - 1]);
            y = ys[at - 1] + (ys[at] - ys[at - 1]) * t;
        }
        return (float) Math.max(0.0, Math.min(1.0, y));
    }
}
