package dev.axion.entity;

import dev.axion.definition.Seating;
import dev.axion.definition.Variables;
import dev.axion.seat.Gaze;
import dev.axion.seat.VehicleInput;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Les variables du véhicule que le client prédit (ADR-168 D6, CAP-01) : les commandes que le conducteur bascule les
 * changent à l'instant, par les règles du serveur ({@link AssemblyVariables}), et la correction les remet d'accord.
 *
 * <ul>
 *   <li>Chaque pas prédit applique l'entrée du siège puis le début de tick, dans l'ordre du serveur — ses entrées, puis
 *       ses variables —, et garde l'état complet atteint, au rang de l'entrée.</li>
 *   <li>Une correction dit les valeurs du serveur après l'entrée qu'elle acquitte : elles s'accordent, ou non, avec
 *       l'état gardé pour cette entrée ({@link #agrees}).</li>
 *   <li>Au rejeu, l'état gardé pour l'entrée acquittée revient — les commandes tenues et les {@code press} en cours sont
 *       ceux du client —, recalé sur les valeurs du serveur ; les pas rejoués rebasculent à partir de là.</li>
 * </ul>
 *
 * <p>Les axes du siège (ADR-208 D2) suivent la même voie : un pas par entrée, leur position et leurs commandes tenues
 * dans l'état gardé, et les contrôles qu'ils mènent rendus à l'entrée prédite ({@link #drive}).
 *
 * <p>Logique pure, sans Forge. Thread du client seul.
 */
public final class PredictedVariables {

    /** Les états gardés : de quoi couvrir l'historique de la boucle, 64 entrées, et sa marge. */
    static final int KEPT = 128;

    /** Ce qui écrit au client, pour le diagnostic. */
    public static final String DRIVER = "conducteur prédit";

    /** Ce qui écrit les valeurs du serveur. */
    public static final String SERVER = "serveur";

    private final AssemblyVariables variables;
    private final Map<Long, AssemblyVariables.State> states = new LinkedHashMap<>(KEPT, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, AssemblyVariables.State> eldest) {
            return size() > KEPT;
        }
    };
    private double[] serverValues = new double[0];
    private long serverMask;
    private long disagreements;

    /**
     * @param declared les variables que la definition déclare
     * @param values les valeurs reçues du serveur, une par variable déclarée
     * @param mask celles qu'il a envoyées, un bit par rang
     */
    public PredictedVariables(Variables declared, double[] values, long mask) {
        variables = new AssemblyVariables(declared);
        variables.rebase(values, mask, SERVER);
    }

    /**
     * Un pas prédit, neuf ou rejoué : l'entrée du siège, puis le début de tick.
     *
     * @param sequence la séquence de l'entrée
     * @param seat le rang du siège d'où elle part
     * @param bindings les commandes que ce siège lie
     * @param mask les commandes tenues, un bit par commande
     * @return les écritures refusées, à journaliser ; vide d'ordinaire
     */
    public List<String> step(long sequence, int seat, List<Seating.Binding> bindings, int mask) {
        return step(sequence, seat, bindings, List.of(), mask);
    }

    /**
     * Comme {@link #step(long, int, List, int)}, pour un siège qui a des axes (ADR-208 D2) : chacun avance d'un pas.
     *
     * @param sequence la séquence de l'entrée
     * @param seat le rang du siège d'où elle part
     * @param bindings les commandes que ce siège lie
     * @param axes ses axes
     * @param mask les commandes tenues, un bit par commande
     * @return les écritures refusées, à journaliser ; vide d'ordinaire
     */
    public List<String> step(long sequence, int seat, List<Seating.Binding> bindings, List<Seating.Axis> axes,
            int mask) {
        return step(sequence, seat, bindings, axes, mask, Gaze.NONE);
    }

    /**
     * Comme {@link #step(long, int, List, List, int)}, avec le mouvement de la souris de l'entrée (ADR-208 D4).
     *
     * @param sequence la séquence de l'entrée
     * @param seat le rang du siège d'où elle part
     * @param bindings les commandes que ce siège lie
     * @param axes ses axes
     * @param mask les commandes tenues, un bit par commande
     * @param gaze le mouvement de la souris
     * @return les écritures refusées, à journaliser ; vide d'ordinaire
     */
    public List<String> step(long sequence, int seat, List<Seating.Binding> bindings, List<Seating.Axis> axes,
            int mask, Gaze gaze) {
        return step(sequence, seat, bindings, axes,
                new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, mask).withGaze(gaze));
    }

    private List<String> step(long sequence, int seat, List<Seating.Binding> bindings, List<Seating.Axis> axes,
            VehicleInput input) {
        // ADR-174 D2 : une variable par siège ne se prédit pas — elle arrive du serveur, siège par siège.
        List<Seating.Binding> bound = bindings.stream().filter(binding -> predicts(binding.variable())).toList();
        List<Seating.Axis> driven = axes.stream().filter(axis -> predicts(axis.variable())).toList();
        List<String> refusals = bound.isEmpty() && driven.isEmpty() ? List.of()
                : variables.input(seat, bound, driven, input, DRIVER);
        variables.tick();
        states.remove(sequence);
        states.put(sequence, variables.state());
        return refusals;
    }

    /**
     * Un pas prédit d'un siège, et l'entrée que le véhicule en reçoit (ADR-208 D1) : chaque contrôle qu'un axe mène
     * pris à la position que ce pas lui donne, comme au serveur.
     *
     * @param sequence la séquence de l'entrée
     * @param rank le rang du siège d'où elle part
     * @param seat ce siège
     * @param input l'entrée, bornée comme le serveur la borne, sans les axes
     * @return l'entrée de ce pas ; {@code input} même si aucun axe ne mène de contrôle
     */
    public VehicleInput drive(long sequence, int rank, Seating.Seat seat, VehicleInput input) {
        step(sequence, rank, seat.bindings(), seat.axes(), input);
        // Une position d'axe d'entrée est toujours une variable de l'assembly.
        return input.withAxes(seat.axes(), axis -> variables.get(axis.variable()));
    }

    private boolean predicts(int variable) {
        return !variables.declared().get(variable).perSeat();
    }

    /** {@return les reprises où une valeur prédite démentait le serveur} Les essais les lisent. */
    public long disagreements() {
        return disagreements;
    }

    /**
     * Les valeurs du serveur, celles de la correction en cours : après l'entrée qu'elle acquitte.
     *
     * @param values une par variable déclarée, 0 pour une absente
     * @param mask celles qu'il a envoyées, un bit par rang
     */
    public void correction(double[] values, long mask) {
        serverValues = values.clone();
        serverMask = mask;
    }

    /**
     * {@return vrai si l'état gardé pour cette entrée vaut le serveur ; vrai aussi sans état gardé — la physique juge
     * seule}
     *
     * @param sequence la séquence acquittée
     */
    public boolean agrees(long sequence) {
        AssemblyVariables.State state = states.get(sequence);
        if (state == null) {
            return true;
        }
        AssemblyVariables probe = new AssemblyVariables(variables.declared());
        probe.resume(state);
        return probe.agrees(serverValues, serverMask);
    }

    /**
     * Avant un rejeu : l'état gardé pour l'entrée acquittée revient, s'il l'est encore, puis prend les valeurs du
     * serveur.
     *
     * @param sequence la séquence acquittée, -1 sans entrée appliquée
     */
    public void restore(long sequence) {
        if (!agrees(sequence)) {
            disagreements++;
        }
        AssemblyVariables.State state = sequence < 0 ? null : states.get(sequence);
        if (state != null) {
            variables.resume(state);
        }
        variables.rebase(serverValues, serverMask, SERVER);
    }

    /** {@return les variables prédites, telles que le dernier pas les a laissées} Les contrôleurs y écrivent (6d-4). */
    public AssemblyVariables variables() {
        return variables;
    }

    /** {@return les valeurs prédites, copie} */
    public double[] values() {
        return variables.values();
    }
}
