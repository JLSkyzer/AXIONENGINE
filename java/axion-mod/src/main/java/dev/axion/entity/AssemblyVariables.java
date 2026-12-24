package dev.axion.entity;

import dev.axion.definition.Seating;
import dev.axion.definition.Variables;
import dev.axion.seat.Gaze;
import dev.axion.seat.VehicleInput;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Les variables d'une assembly (ADR-163 D2), par instance : leurs valeurs, ce qui les a posées en dernier, et les
 * modes des commandes liées, appliqués sur la séquence des entrées de chaque siège. Logique pure, sans Forge ; le
 * serveur seul l'écrit, sur son thread autoritatif (INV-02).
 *
 * <p>Une valeur hors de sa variable — bornes ou type — est refusée et nommée, jamais tronquée. Les valeurs des
 * commandes liées et des interactions ont été vérifiées avec la definition ; celles de l'API et de la sauvegarde le
 * sont ici.
 *
 * <ul>
 *   <li>{@code toggle} : au front montant, passe de l'une à l'autre de ses deux valeurs ;</li>
 *   <li>{@code cycle} : au front montant, la valeur qui suit la courante dans sa liste, en boucle ; la première si la
 *       courante n'y est pas ;</li>
 *   <li>{@code hold} : tenue, sa seconde valeur ; relâchée — front descendant, siège quitté, entrées tues —, la
 *       première ;</li>
 *   <li>{@code press} : au front montant, sa seconde valeur pendant le tick qui suit, puis la première.</li>
 * </ul>
 *
 * <p>Plusieurs écrivains d'une même variable — deux commandes, l'API, une interaction — ne se composent pas : la
 * dernière écriture l'emporte.
 *
 * <p>Une variable peut régler un paramètre de l'assembly (ADR-167 D4) : son {@link Guard garde} juge alors chaque
 * écriture explicite — l'API, une commande pressée — avec ce qu'elle règle, et la refuse si un paramètre sortirait de
 * ses bornes. Un retour automatique — {@code hold} relâché, fin d'un {@code press} — passe toujours, comme un retrait.
 */
public final class AssemblyVariables {

    /** Ce qui a posé la valeur par défaut. */
    public static final String DEFAULT = "défaut";

    /** Ce qui a posé une valeur relue de la sauvegarde. */
    public static final String SAVE = "sauvegarde";

    private final Variables declared;
    /** Le nom de chaque siège, dans l'ordre de la definition : une variable par siège y a une case chacun. */
    private final List<String> seats;
    /** La première case de chaque variable : une pour une variable de l'assembly, une par siège sinon (ADR-174 D2). */
    private final int[] base;
    private final double[] values;
    private final String[] writers;
    /** Les commandes tenues de chaque siège, à sa dernière entrée : un bit par commande. */
    private int[] held = new int[0];
    /**
     * Pour chaque case qu'un {@code press} a posée, les débuts de tick qui restent avant qu'elle revienne à
     * {@link #pressRest} : 2 à la pose, 0 sans {@code press} en cours.
     */
    private final int[] pressTicks;
    private final double[] pressRest;
    private long version;
    private Guard guard = (index, next) -> null;

    /** Le garde des écritures (ADR-167 D4) : ce qu'une écriture de variable règle doit rester dans ses bornes. */
    @FunctionalInterface
    public interface Guard {
        /**
         * {@return pourquoi cette écriture est refusée, {@code null} si elle convient}
         *
         * @param index le rang de la variable écrite
         * @param next la valeur de chaque variable après l'écriture
         */
        String refusal(int index, double[] next);
    }

    /**
     * Les variables d'une assembly neuve sans siège, à leur valeur par défaut.
     *
     * @param declared les variables que sa definition déclare
     */
    public AssemblyVariables(Variables declared) {
        this(declared, List.of());
    }

    /**
     * Les variables d'une assembly neuve, à leur valeur par défaut : une case par variable de l'assembly, une par siège
     * pour une variable par siège (ADR-174 D2).
     *
     * @param declared les variables que sa definition déclare
     * @param seats le nom de chaque siège, dans l'ordre de la definition
     */
    public AssemblyVariables(Variables declared, List<String> seats) {
        this.declared = declared;
        this.seats = List.copyOf(seats);
        base = new int[declared.size()];
        int slots = 0;
        for (int i = 0; i < declared.size(); i++) {
            base[i] = slots;
            slots += declared.get(i).perSeat() ? this.seats.size() : 1;
        }
        values = new double[slots];
        writers = new String[slots];
        pressTicks = new int[slots];
        pressRest = new double[slots];
        for (int i = 0; i < declared.size(); i++) {
            for (int slot = base[i]; slot < end(i); slot++) {
                values[slot] = declared.get(i).initial();
                writers[slot] = DEFAULT;
            }
        }
    }

    private int end(int index) {
        return index + 1 < base.length ? base[index + 1] : values.length;
    }

    /** La case d'une variable : la sienne pour une variable de l'assembly, celle du siège sinon. */
    private int slot(int index, int seat) {
        if (!declared.get(index).perSeat()) {
            return base[index];
        }
        if (seat < 0 || seat >= seats.size()) {
            throw new IllegalArgumentException("variable par siège « " + declared.get(index).name() + " » : siège "
                    + seat + " hors de 0.." + (seats.size() - 1));
        }
        return base[index] + seat;
    }

    /** La variable d'une case. */
    private int variableOf(int slot) {
        int index = 0;
        while (index + 1 < base.length && base[index + 1] <= slot) {
            index++;
        }
        return index;
    }

    /**
     * Pose le garde des écritures explicites (ADR-167 D4).
     *
     * @param guard le garde
     */
    public void guard(Guard guard) {
        this.guard = Objects.requireNonNull(guard);
    }

    /** {@return les variables déclarées} */
    public Variables declared() {
        return declared;
    }

    /** {@return le nom de chaque siège, dans l'ordre de la definition} */
    public List<String> seats() {
        return seats;
    }

    /** {@return le nombre de variables} */
    public int size() {
        return declared.size();
    }

    /**
     * {@return la valeur d'une variable de l'assembly ; pour une variable par siège, sa valeur par défaut — sans siège,
     * aucune case n'est la sienne}
     *
     * @param index son rang
     */
    public double get(int index) {
        return declared.get(index).perSeat() ? declared.get(index).initial() : values[base[index]];
    }

    /**
     * {@return la valeur d'une variable à un siège ; celle de l'assembly pour une variable de l'assembly (ADR-174 D2)}
     *
     * @param index son rang
     * @param seat le rang du siège
     * @throws IllegalArgumentException si la variable est par siège et le siège hors de ceux de la definition
     */
    public double get(int index, int seat) {
        return values[slot(index, seat)];
    }

    /**
     * {@return les valeurs, dans l'ordre de la definition, copie} Une variable par siège y vaut son défaut ;
     * {@link #seatValues} donne ses cases.
     */
    public double[] values() {
        double[] each = new double[declared.size()];
        for (int i = 0; i < each.length; i++) {
            each[i] = get(i);
        }
        return each;
    }

    /**
     * {@return la valeur de chaque siège d'une variable par siège, dans l'ordre des sièges, copie}
     *
     * @param index son rang
     * @throws IllegalArgumentException si elle n'est pas par siège
     */
    public double[] seatValues(int index) {
        if (!declared.get(index).perSeat()) {
            throw new IllegalArgumentException("variable « " + declared.get(index).name() + " » : pas par siège");
        }
        return Arrays.copyOfRange(values, base[index], end(index));
    }

    /**
     * {@return ce qui l'a posée en dernier}
     *
     * @param index son rang
     */
    public String writer(int index) {
        return writers[base[index]];
    }

    /** {@return un numéro qui change à chaque écriture qui change une valeur} */
    public long version() {
        return version;
    }

    /**
     * Pose une variable de l'assembly.
     *
     * @param index son rang
     * @param value la valeur
     * @param writer ce qui la pose, pour le diagnostic
     * @throws IllegalArgumentException si la variable refuse la valeur, si ce qu'elle règle sortirait de ses bornes
     *     (ADR-167 D4), ou si elle est par siège ; rien n'est changé
     */
    public void set(int index, double value, String writer) {
        if (declared.get(index).perSeat()) {
            throw new IllegalArgumentException("variable par siège « " + declared.get(index).name()
                    + " » : nommer le siège");
        }
        set(index, 0, value, writer);
    }

    /**
     * Pose une variable à un siège (ADR-174 D2) ; une variable de l'assembly ignore le siège.
     *
     * @param index son rang
     * @param seat le rang du siège
     * @param value la valeur
     * @param writer ce qui la pose, pour le diagnostic
     * @throws IllegalArgumentException si la variable refuse la valeur, si ce qu'elle règle sortirait de ses bornes, ou
     *     si le siège est hors de ceux de la definition ; rien n'est changé
     */
    public void set(int index, int seat, double value, String writer) {
        int slot = slot(index, seat);
        String refusal = declared.get(index).refusal(value);
        if (refusal == null) {
            refusal = judged(slot, value);
        }
        if (refusal != null) {
            throw new IllegalArgumentException(refusal);
        }
        write(slot, value, writer);
    }

    /**
     * {@return pourquoi le garde refuse cette écriture, nommée par sa variable ; {@code null} s'il l'admet} Une variable
     * par siège ne règle aucun paramètre : la definition qui l'y lierait est refusée.
     */
    private String judged(int slot, double value) {
        int index = variableOf(slot);
        if (declared.get(index).perSeat()) {
            return null;
        }
        double[] next = values();
        next[index] = value == 0.0 ? 0.0 : value;
        String refusal = guard.refusal(index, next);
        return refusal == null ? null : "variable « " + declared.get(index).name() + " » à " + value + " : " + refusal;
    }

    /** Écrit si le garde l'admet ; sinon, rien, et le refus s'ajoute à la liste. */
    private boolean guarded(int slot, double value, String writer, List<String> refusals) {
        String refusal = judged(slot, value);
        if (refusal != null) {
            refusals.add(refusal + " (" + writer + ")");
            return false;
        }
        write(slot, value, writer);
        return true;
    }

    private void write(int slot, double value, String writer) {
        // -0.0 et 0.0 sont une même valeur : la variable ne change pas, et ne part pas sur le réseau.
        double normal = value == 0.0 ? 0.0 : value;
        if (Double.compare(values[slot], normal) != 0) {
            version++;
        }
        values[slot] = normal;
        writers[slot] = writer;
        pressTicks[slot] = 0;
    }

    /**
     * Applique une entrée d'un siège (ADR-163 D2) : les commandes qu'il tient, comparées à celles de son entrée
     * précédente. Appelée dans l'ordre des entrées reçues. Une commande liée à une variable par siège écrit la case de
     * ce siège (ADR-174 D2).
     *
     * @param seat rang du siège
     * @param bindings les commandes que ce siège lie
     * @param mask les commandes tenues, un bit par commande (bit 0 : commande 1), déjà réduites à celles du siège
     * @param writer ce qui écrit, pour le diagnostic
     * @return les écritures que le garde a refusées (ADR-167 D4), à journaliser ; vide d'ordinaire
     */
    public List<String> input(int seat, List<Seating.Binding> bindings, int mask, String writer) {
        return input(seat, bindings, List.of(), mask, writer);
    }

    /**
     * Comme {@link #input(int, List, List, int, Gaze, String)}, la souris immobile.
     *
     * @param seat rang du siège
     * @param bindings les commandes que ce siège lie
     * @param axes les axes de ce siège
     * @param mask les commandes tenues, déjà réduites à celles du siège
     * @param writer ce qui écrit, pour le diagnostic
     * @return les écritures que le garde a refusées, à journaliser ; vide d'ordinaire
     */
    public List<String> input(int seat, List<Seating.Binding> bindings, List<Seating.Axis> axes, int mask,
            String writer) {
        return input(seat, bindings, axes, mask, Gaze.NONE, writer);
    }

    /**
     * Comme {@link #input(int, List, int, String)}, pour un siège qui a des axes (ADR-208 D2) : chacun avance d'un pas
     * par entrée, ses commandes comparées à celles de l'entrée précédente, ou de ce que la souris de l'entrée demande
     * (D4). Un pas que ses commandes demandent passe par
     * le garde (ADR-167 D4) ; un retour au neutre passe toujours.
     *
     * @param seat rang du siège
     * @param bindings les commandes que ce siège lie
     * @param axes les axes de ce siège
     * @param mask les commandes tenues, déjà réduites à celles du siège
     * @param gaze le mouvement de la souris de cette entrée
     * @param writer ce qui écrit, pour le diagnostic
     * @return les écritures que le garde a refusées, à journaliser ; vide d'ordinaire
     */
    public List<String> input(int seat, List<Seating.Binding> bindings, List<Seating.Axis> axes, int mask,
            Gaze gaze, String writer) {
        return input(seat, bindings, axes, new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, mask).withGaze(gaze),
                writer);
    }

    /**
     * Comme {@link #input(int, List, List, int, Gaze, String)}, pour une entrée entière : un axe qui mène un contrôle
     * suit aussi ce qu'un périphérique analogique en demande, que l'entrée porte à la place de ce contrôle
     * ({@link VehicleInput#withDevice}).
     *
     * @param seat rang du siège
     * @param bindings les commandes que ce siège lie
     * @param axes les axes de ce siège
     * @param input l'entrée, déjà réduite à ce que le siège admet
     * @param writer ce qui écrit, pour le diagnostic
     * @return les écritures que le garde a refusées, à journaliser ; vide d'ordinaire
     */
    public List<String> input(int seat, List<Seating.Binding> bindings, List<Seating.Axis> axes, VehicleInput input,
            String writer) {
        // Les seize commandes seules : au-dessus, les sens de la souris et du périphérique.
        int mask = input.flags() & COMMANDS;
        List<String> refusals = new ArrayList<>();
        if (seat >= held.length) {
            held = Arrays.copyOf(held, seat + 1);
        }
        int before = held[seat];
        // Le sens que la souris prend pour chaque axe qui la suit, gardé avec les commandes tenues : les crans y lisent
        // si le mouvement est neuf, et un rejeu le retrouve.
        int pressed = mask;
        for (Seating.Axis axis : axes) {
            pressed |= axis.movement(travel(axis, input));
        }
        held[seat] = pressed;
        for (Seating.Binding binding : bindings) {
            int bit = 1 << (binding.command() - 1);
            boolean was = (before & bit) != 0;
            boolean now = (mask & bit) != 0;
            if (was == now) {
                continue;
            }
            String by = writer + " (commande " + binding.command() + ")";
            int slot = slot(binding.variable(), seat);
            switch (binding.mode()) {
                case TOGGLE -> {
                    if (now) {
                        guarded(slot, values[slot] == binding.value(1) ? binding.value(0) : binding.value(1),
                                by, refusals);
                    }
                }
                case CYCLE -> {
                    if (now) {
                        guarded(slot, next(binding, values[slot]), by, refusals);
                    }
                }
                case HOLD -> {
                    if (now) {
                        guarded(slot, binding.value(1), by, refusals);
                    } else {
                        // Relâchée : un retour, qui passe toujours.
                        write(slot, binding.value(0), by);
                    }
                }
                case PRESS -> {
                    if (now && guarded(slot, binding.value(1), by, refusals)) {
                        pressTicks[slot] = 2;
                        pressRest[slot] = binding.value(0);
                    }
                }
                default -> throw new IllegalStateException();
            }
        }
        for (Seating.Axis axis : axes) {
            advance(seat, axis, pressed, before, travel(axis, input), writer, refusals);
        }
        return refusals;
    }

    /** Les bits des seize commandes génériques. */
    private static final int COMMANDS = 0xFFFF;

    /** Ce que la souris ou le périphérique analogique de l'entrée demande à l'axe ; 0 sans. */
    private static double travel(Seating.Axis axis, VehicleInput input) {
        return axis.analog() ? input.value(axis.target())
                : axis.travel(input.gaze().mouseRight(), input.gaze().mouseUp());
    }

    /** Un pas d'un axe ; une position qui ne change pas n'est pas réécrite, son écrivain reste. */
    private void advance(int seat, Seating.Axis axis, int mask, int before, double travel, String writer,
            List<String> refusals) {
        int slot = slot(axis.variable(), seat);
        double next = axis.step(values[slot], mask, before, travel);
        if (next == values[slot]) {
            return;
        }
        String by = writer + " (axe « " + axis.name() + " »)";
        // Un retour au neutre, de lui-même ou par sa commande, passe toujours.
        if (axis.direction(mask) != 0 && (mask & axis.resetMask()) == 0) {
            guarded(slot, next, by, refusals);
        } else {
            write(slot, next, by);
        }
    }

    /**
     * Un tick sans entrée d'un siège — libre, ou muet depuis {@code net.extrapolation_max_ms} (ADR-208 D2) : un axe
     * {@code progressive} ou {@code trim} reste, un axe {@code return} fait un pas vers son neutre, un axe {@code direct} y retombe.
     * Plus rien n'est tenu : la prochaine commande est neuve. Les commandes liées se relâchent par {@link #release},
     * avant.
     *
     * @param seat rang du siège
     * @param axes les axes de ce siège
     * @param writer ce qui écrit, pour le diagnostic
     */
    public void idle(int seat, List<Seating.Axis> axes, String writer) {
        if (seat < held.length) {
            held[seat] = 0;
        }
        for (Seating.Axis axis : axes) {
            advance(seat, axis, 0, 0, 0.0, writer, List.of());
        }
    }

    private static double next(Seating.Binding binding, double current) {
        for (int rank = 0; rank < binding.count(); rank++) {
            if (binding.value(rank) == current) {
                return binding.value((rank + 1) % binding.count());
            }
        }
        return binding.value(0);
    }

    /**
     * Le siège ne tient plus rien — il est quitté, ou ses entrées se taisent depuis {@code net.extrapolation_max_ms} :
     * ses commandes {@code hold} reviennent à leur première valeur. Sans commande tenue, rien ne change.
     *
     * @param seat rang du siège
     * @param bindings les commandes que ce siège lie
     * @param writer ce qui écrit, pour le diagnostic
     */
    public void release(int seat, List<Seating.Binding> bindings, String writer) {
        if (seat < held.length && held[seat] != 0) {
            input(seat, bindings, 0, writer);
        }
    }

    /**
     * Début d'un tick du serveur : une case qu'un {@code press} a posée revient à sa première valeur au tick qui suit
     * celui où elle a valu la seconde.
     */
    public void tick() {
        for (int i = 0; i < pressTicks.length; i++) {
            if (pressTicks[i] > 0 && --pressTicks[i] == 0) {
                write(i, pressRest[i], writers[i]);
            }
        }
    }

    /**
     * L'état complet des variables à un instant, ce qui se cache compris : un client qui prédit le garde à chaque tick
     * de son historique, et y revient avant de rejouer (ADR-168 D6). Copie figée ; une case par variable de
     * l'assembly, une par siège pour une variable par siège.
     *
     * @param values les valeurs, par case
     * @param writers ce qui a posé chacune
     * @param held les commandes tenues de chaque siège, à sa dernière entrée
     * @param pressTicks pour chaque case, les débuts de tick avant le retour d'un {@code press}
     * @param pressRest la valeur de retour de chaque {@code press} en cours
     * @param version le numéro d'écriture
     */
    public record State(double[] values, String[] writers, int[] held, int[] pressTicks, double[] pressRest,
            long version) {

        /** Copie les tableaux. */
        public State {
            values = values.clone();
            writers = writers.clone();
            held = held.clone();
            pressTicks = pressTicks.clone();
            pressRest = pressRest.clone();
        }

        @Override
        public double[] values() {
            return values.clone();
        }
    }

    /** {@return l'état complet, copie} */
    public State state() {
        return new State(values, writers, held, pressTicks, pressRest, version);
    }

    /**
     * Revient à un état gardé par {@link #state()} sur les mêmes variables.
     *
     * @param state l'état
     * @throws IllegalArgumentException s'il n'a pas le nombre de cases de cette table
     */
    public void resume(State state) {
        if (state.values.length != values.length) {
            throw new IllegalArgumentException(state.values.length + " valeurs pour " + values.length + " cases");
        }
        System.arraycopy(state.values, 0, values, 0, values.length);
        System.arraycopy(state.writers, 0, writers, 0, writers.length);
        System.arraycopy(state.pressTicks, 0, pressTicks, 0, pressTicks.length);
        System.arraycopy(state.pressRest, 0, pressRest, 0, pressRest.length);
        held = state.held.clone();
        version = state.version;
    }

    /**
     * Prend les valeurs que le serveur fait foi (ADR-168 D6) : chaque variable de l'assembly du masque qui en diffère
     * la reçoit, sans garde — le serveur l'a déjà jugée —, et un {@code press} en cours sur elle s'arrête. Les commandes
     * tenues restent : elles sont celles du client.
     *
     * @param serverValues les valeurs du serveur, une par variable déclarée
     * @param mask les variables qu'il a envoyées, un bit par rang
     * @param writer ce qui écrit, pour le diagnostic
     * @return vrai si une valeur a changé
     */
    public boolean rebase(double[] serverValues, long mask, String writer) {
        boolean changed = false;
        for (int i = 0; i < Math.min(declared.size(), serverValues.length) && i < Long.SIZE; i++) {
            if ((mask & 1L << i) != 0 && !declared.get(i).perSeat()
                    && Double.compare(values[base[i]], serverValues[i] == 0.0 ? 0.0 : serverValues[i]) != 0) {
                write(base[i], serverValues[i], writer);
                changed = true;
            }
        }
        return changed;
    }

    /**
     * {@return vrai si chaque variable de l'assembly du masque vaut celle du serveur}
     *
     * @param serverValues les valeurs du serveur, une par variable déclarée
     * @param mask les variables qu'il a envoyées, un bit par rang
     */
    public boolean agrees(double[] serverValues, long mask) {
        for (int i = 0; i < Math.min(declared.size(), serverValues.length) && i < Long.SIZE; i++) {
            if ((mask & 1L << i) != 0 && !declared.get(i).perSeat()
                    && Double.compare(values[base[i]], serverValues[i] == 0.0 ? 0.0 : serverValues[i]) != 0) {
                return false;
            }
        }
        return true;
    }

    /** {@return les valeurs des variables de l'assembly {@code persist}, par nom, dans l'ordre de la definition} */
    public Map<String, Double> persisted() {
        Map<String, Double> saved = new LinkedHashMap<>();
        for (int i = 0; i < declared.size(); i++) {
            if (declared.get(i).persist() && !declared.get(i).perSeat()) {
                saved.put(declared.get(i).name(), values[base[i]]);
            }
        }
        return saved;
    }

    /**
     * {@return les valeurs des variables par siège {@code persist}, par nom, puis par nom de siège (ADR-174 D2)} Un siège
     * se retrouve par son nom, si la definition change l'ordre de ses sièges.
     */
    public Map<String, Map<String, Double>> persistedSeats() {
        Map<String, Map<String, Double>> saved = new LinkedHashMap<>();
        for (int i = 0; i < declared.size(); i++) {
            if (declared.get(i).persist() && declared.get(i).perSeat()) {
                Map<String, Double> bySeat = new LinkedHashMap<>();
                for (int seat = 0; seat < seats.size(); seat++) {
                    bySeat.put(seats.get(seat), values[base[i] + seat]);
                }
                saved.put(declared.get(i).name(), bySeat);
            }
        }
        return saved;
    }

    /**
     * Reprend les valeurs d'une table d'avant — la definition a été recompilée : chaque variable qui existe encore
     * sous ce nom et accepte sa valeur la garde, avec son écrivain ; pour une variable par siège, chaque siège qui
     * existe encore sous son nom. Les autres restent à leur défaut. Les commandes tenues repartent de rien.
     *
     * @param previous la table d'avant
     * @return les valeurs refusées, à journaliser
     */
    public List<String> adopt(AssemblyVariables previous) {
        return adopt(previous, same(previous.names()), same(previous.seats));
    }

    /**
     * Comme {@link #adopt(AssemblyVariables)}, d'une definition à la suivante par ses migrations (ADR-175 D3) : chaque
     * variable et chaque siège d'avant se cherche sous le nom que {@code Revisions.successors} lui donne.
     *
     * @param previous la table d'avant
     * @param variableNames pour chaque variable d'avant, son nom nouveau ; sans entrée, elle n'est pas reprise
     * @param seatNames pour chaque siège d'avant, son nom nouveau ; sans entrée, sa case n'est pas reprise
     * @return les valeurs refusées, à journaliser
     */
    public List<String> adopt(AssemblyVariables previous, Map<String, String> variableNames,
            Map<String, String> seatNames) {
        List<String> refusals = new ArrayList<>();
        for (int old = 0; old < previous.size(); old++) {
            Variables.Variable before = previous.declared.get(old);
            String name = variableNames.get(before.name());
            int index = name == null ? -1 : declared.indexOf(name);
            if (index < 0 || before.perSeat() != declared.get(index).perSeat()) {
                continue;
            }
            for (int slot = previous.base[old]; slot < previous.end(old); slot++) {
                int target = base[index];
                if (before.perSeat()) {
                    String seatName = seatNames.get(previous.seats.get(slot - previous.base[old]));
                    int seat = seatName == null ? -1 : seats.indexOf(seatName);
                    if (seat < 0) {
                        continue;
                    }
                    target += seat;
                }
                String refusal = declared.get(index).refusal(previous.values[slot]);
                if (refusal != null) {
                    refusals.add(refusal + ", laissée à son défaut");
                    continue;
                }
                write(target, previous.values[slot], previous.writers[slot]);
            }
        }
        return refusals;
    }

    /**
     * {@return les noms qu'une sauvegarde garde et qu'aucune variable ne reprend (ADR-175 D2)} Non déclarée, plus
     * gardée, ou passée de l'assembly au siège ou l'inverse ; un siège que la definition ne déclare plus se dit
     * {@code variable@siège}. Leurs valeurs restent dans le NBT (R-1710) : elles se taisent, elles ne se perdent pas.
     *
     * @param saved les valeurs gardées de l'assembly, par nom
     * @param savedSeats les valeurs gardées par siège, par nom de variable puis de siège
     */
    public List<String> unclaimed(Map<String, Double> saved, Map<String, Map<String, Double>> savedSeats) {
        List<String> unclaimed = new ArrayList<>();
        saved.keySet().forEach(name -> {
            if (!claims(name, false)) {
                unclaimed.add(name);
            }
        });
        savedSeats.forEach((name, bySeat) -> {
            if (!claims(name, true)) {
                unclaimed.add(name);
                return;
            }
            bySeat.keySet().stream().filter(seat -> !seats.contains(seat))
                    .forEach(seat -> unclaimed.add(name + "@" + seat));
        });
        return unclaimed;
    }

    private boolean claims(String name, boolean perSeat) {
        int index = declared.indexOf(name);
        return index >= 0 && declared.get(index).persist() && declared.get(index).perSeat() == perSeat;
    }

    /** {@return le nom de chaque variable déclarée, dans l'ordre de la definition} */
    public List<String> names() {
        List<String> names = new ArrayList<>(declared.size());
        for (int i = 0; i < declared.size(); i++) {
            names.add(declared.get(i).name());
        }
        return names;
    }

    private static Map<String, String> same(List<String> names) {
        Map<String, String> same = new LinkedHashMap<>();
        names.forEach(name -> same.put(name, name));
        return same;
    }

    /**
     * Rend les valeurs d'une sauvegarde aux variables de l'assembly {@code persist} qui les nomment. Une valeur que sa
     * variable refuse désormais — la definition a changé — laisse la variable à son défaut, et se dit ; un nom que la
     * definition ne déclare plus, ou qu'elle ne garde plus, est ignoré.
     *
     * @param saved les valeurs sauvegardées, par nom
     * @return les refus, à journaliser
     */
    public List<String> restore(Map<String, Double> saved) {
        List<String> refusals = new ArrayList<>();
        for (Map.Entry<String, Double> entry : saved.entrySet()) {
            int index = declared.indexOf(entry.getKey());
            if (index < 0 || !declared.get(index).persist() || declared.get(index).perSeat()) {
                continue;
            }
            restoreSlot(base[index], declared.get(index), entry.getValue(), refusals);
        }
        return refusals;
    }

    /**
     * Rend les valeurs d'une sauvegarde aux variables par siège {@code persist} qui les nomment, siège par siège, par
     * nom (ADR-174 D2). Un siège que la definition ne déclare plus est ignoré.
     *
     * @param saved les valeurs sauvegardées, par nom de variable puis de siège
     * @return les refus, à journaliser
     */
    public List<String> restoreSeats(Map<String, Map<String, Double>> saved) {
        List<String> refusals = new ArrayList<>();
        for (Map.Entry<String, Map<String, Double>> entry : saved.entrySet()) {
            int index = declared.indexOf(entry.getKey());
            if (index < 0 || !declared.get(index).persist() || !declared.get(index).perSeat()) {
                continue;
            }
            for (Map.Entry<String, Double> seat : entry.getValue().entrySet()) {
                int rank = seats.indexOf(seat.getKey());
                if (rank >= 0) {
                    restoreSlot(base[index] + rank, declared.get(index), seat.getValue(), refusals);
                }
            }
        }
        return refusals;
    }

    private void restoreSlot(int slot, Variables.Variable variable, double value, List<String> refusals) {
        String refusal = variable.refusal(value);
        if (refusal != null) {
            refusals.add(refusal + ", laissée à son défaut");
            return;
        }
        write(slot, value, SAVE);
    }
}
