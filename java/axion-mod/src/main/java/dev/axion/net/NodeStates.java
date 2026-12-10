package dev.axion.net;

import dev.axion.entity.NodeCauses;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * L'état des nodes d'une assembly que ses actions ont changé (ADR-174 D3, descripteur 9) : caché, émission posée,
 * teinte posée. Un état, pas un instant : il se sauvegarde ({@code axion:nodes}) et part aux joueurs avec le snapshot.
 * Seuls les nodes qu'une action a touchés y figurent, rangés par index, chacun une fois. Logique pure, sans Forge.
 *
 * <p>Au serveur, un node caché porte les causes qui le cachent (CAP-39, précision d'ADR-190 du 2026-12-10) : il le
 * reste tant qu'une tient. Elles ne partent pas sur le réseau : le client reçoit « caché ».
 *
 * @param states l'état de chaque node touché ; copie, triée par index
 */
public record NodeStates(List<State> states) {

    /** Nodes d'une assembly dont l'état se porte, au plus. */
    public static final int MAX = 256;

    /** L'émission la plus forte qu'une action ou un mod pose sur un node (ADR-174 D3). */
    public static final double MAX_EMISSIVE = 16.0;

    /** La composante de teinte la plus forte qu'une action ou un mod pose sur un node (ADR-174 D3). */
    public static final double MAX_TINT = 4.0;

    /** Aucun node touché. */
    public static final NodeStates NONE = new NodeStates(List.of());

    private static final int HIDDEN = 1;
    private static final int EMISSIVE = 2;
    private static final int COLOR = 4;
    private static final int SWAPPED = 8;

    /**
     * L'état d'un node.
     *
     * @param node son index dans l'asset
     * @param hidden caché, quel que soit son canal {@code visibility}
     * @param emissive l'émission posée, qui remplace celle de son canal ; {@code NaN} sans
     * @param color la teinte posée, {@code r, g, b}, qui remplace celle de son canal ; {@code null} sans
     * @param swapped le node dont un {@code swap_mesh} montre les maillages à sa place, {@code -1} sans
     * @param causes ce qui le cache, dans l'ordre de leur pose (CAP-39) ; vide chez le client
     */
    public record State(int node, boolean hidden, float emissive, float[] color, int swapped, List<String> causes) {

        /**
         * L'état d'un node sans cause connue : celui que le réseau porte.
         *
         * @param node son index
         * @param hidden caché
         * @param emissive émission posée, {@code NaN} sans
         * @param color teinte posée, {@code null} sans
         * @param swapped le node montré à sa place, {@code -1} sans
         */
        public State(int node, boolean hidden, float emissive, float[] color, int swapped) {
            this(node, hidden, emissive, color, swapped, List.of());
        }

        /**
         * L'état d'un node que rien ne remplace.
         *
         * @param node son index
         * @param hidden caché
         * @param emissive émission posée, {@code NaN} sans
         * @param color teinte posée, {@code null} sans
         */
        public State(int node, boolean hidden, float emissive, float[] color) {
            this(node, hidden, emissive, color, -1);
        }

        /**
         * Refuse un index négatif, une émission ou une teinte non finie, une cause mal formée, en double, au-delà de
         * {@link NodeCauses#MAX} ou sur un node montré ; copie la teinte et les causes.
         */
        public State {
            if (node < 0 || swapped < -1 || swapped == node) {
                throw new IllegalArgumentException("node " + node + ", remplacé par " + swapped);
            }
            if (Float.isInfinite(emissive)) {
                throw new IllegalArgumentException("émission " + emissive);
            }
            if (color != null) {
                if (color.length != 3) {
                    throw new IllegalArgumentException("teinte de " + color.length + " composantes");
                }
                for (float channel : color) {
                    if (!Float.isFinite(channel)) {
                        throw new IllegalArgumentException("teinte " + Arrays.toString(color));
                    }
                }
                color = color.clone();
            }
            causes = List.copyOf(causes);
            causes.forEach(NodeCauses::check);
            if (causes.size() > NodeCauses.MAX || new HashSet<>(causes).size() != causes.size()) {
                throw new IllegalArgumentException("node " + node + " : au plus " + NodeCauses.MAX
                        + " causes, chacune une fois : " + causes);
            }
            if (!hidden && !causes.isEmpty()) {
                throw new IllegalArgumentException("node " + node + " montré, caché par " + causes);
            }
        }

        /** {@return vrai si l'état ne change rien : ni caché, ni émission, ni teinte} */
        public boolean neutral() {
            return !hidden && Float.isNaN(emissive) && color == null && swapped < 0;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof State that && node == that.node && hidden == that.hidden
                    && Float.floatToIntBits(emissive) == Float.floatToIntBits(that.emissive)
                    && Arrays.equals(color, that.color) && swapped == that.swapped && causes.equals(that.causes);
        }

        @Override
        public int hashCode() {
            return Objects.hash(node, hidden, Float.floatToIntBits(emissive), Arrays.hashCode(color), swapped, causes);
        }
    }

    /** Copie, trie par index, refuse un node en double, un état neutre ou plus de {@link #MAX} nodes. */
    public NodeStates {
        if (states.size() > MAX) {
            throw new IllegalArgumentException(states.size() + " nodes, au-delà de " + MAX);
        }
        List<State> sorted = new ArrayList<>(states);
        sorted.sort((a, b) -> Integer.compare(a.node(), b.node()));
        for (int i = 0; i < sorted.size(); i++) {
            if (sorted.get(i).neutral()) {
                throw new IllegalArgumentException("node " + sorted.get(i).node() + " : état neutre, à retirer");
            }
            if (i > 0 && sorted.get(i).node() == sorted.get(i - 1).node()) {
                throw new IllegalArgumentException("node " + sorted.get(i).node() + " en double");
            }
        }
        states = List.copyOf(sorted);
    }

    /**
     * {@return l'état d'un node, ou {@code null} si aucune action ne l'a touché}
     *
     * @param node son index
     */
    public State of(int node) {
        for (State state : states) {
            if (state.node() == node) {
                return state;
            }
        }
        return null;
    }

    /**
     * {@return ces états, celui d'un node remplacé} Un état neutre retire le node.
     *
     * @param state le nouvel état du node
     */
    public NodeStates with(State state) {
        List<State> next = new ArrayList<>(states.size() + 1);
        for (State kept : states) {
            if (kept.node() != state.node()) {
                next.add(kept);
            }
        }
        if (!state.neutral()) {
            next.add(state);
        }
        return new NodeStates(next);
    }

    /**
     * {@return ce qui cache un node, dans l'ordre de la pose ; vide s'il est montré, ou chez le client}
     *
     * @param node son index
     */
    public List<String> causes(int node) {
        State current = of(node);
        return current == null ? List.of() : current.causes();
    }

    /**
     * {@return ces états, un node caché par une cause de plus ({@code hide_node}, {@code Nodes.hide}), le reste gardé}
     *
     * @param node son index
     * @param cause {@code espace:chemin} ; déjà tenue, rien ne change
     * @throws IllegalArgumentException si la cause est mal formée, au-delà de {@link NodeCauses#MAX} causes sur le node
     *     ou de {@link #MAX} nodes changés
     */
    public NodeStates hide(int node, String cause) {
        NodeCauses.check(cause);
        State current = of(node);
        if (current == null) {
            return with(new State(node, true, Float.NaN, null, -1, List.of(cause)));
        }
        if (current.causes().contains(cause)) {
            return this;
        }
        List<String> causes = new ArrayList<>(current.causes());
        causes.add(cause);
        return with(new State(node, true, current.emissive(), current.color(), current.swapped(), causes));
    }

    /**
     * {@return ces états, une cause d'un node retirée, elle seule} Il reste caché tant qu'une autre tient.
     *
     * @param node son index
     * @param cause {@code espace:chemin} ; non tenue, rien ne change
     * @throws IllegalArgumentException si la cause est mal formée
     */
    public NodeStates release(int node, String cause) {
        NodeCauses.check(cause);
        State current = of(node);
        if (current == null || !current.causes().contains(cause)) {
            return this;
        }
        List<String> causes = new ArrayList<>(current.causes());
        causes.remove(cause);
        return kept(current, causes);
    }

    /**
     * {@return ces états, un node montré par un auteur ({@code show_node}, {@code Nodes.show})} L'auteur retire sa cause ;
     * s'il n'en tenait aucune, il lève celle d'un remplacement. Les causes des autres tiennent.
     *
     * @param node son index
     * @param cause la cause de l'auteur
     * @throws IllegalArgumentException si la cause est mal formée
     */
    public NodeStates show(int node, String cause) {
        NodeCauses.check(cause);
        State current = of(node);
        if (current == null) {
            return this;
        }
        return release(node, current.causes().contains(cause) ? cause : NodeCauses.SWAP);
    }

    private NodeStates kept(State current, List<String> causes) {
        return with(new State(current.node(), !causes.isEmpty(), current.emissive(), current.color(),
                current.swapped(), causes));
    }

    /** Un remplacement montre son remplaçant : il lève le masque d'un remplacement et la cause de son auteur. */
    private NodeStates reveal(int node, String cause) {
        State current = of(node);
        if (current == null) {
            return this;
        }
        List<String> causes = new ArrayList<>(current.causes());
        causes.remove(NodeCauses.SWAP);
        causes.remove(cause);
        return kept(current, causes);
    }

    /**
     * {@return ces états, l'émission ou la teinte d'un node posée ({@code set_material_param}), le reste gardé}
     *
     * @param node son index
     * @param emissive l'émission, {@code NaN} : gardée
     * @param color la teinte, {@code null} : gardée
     * @throws IllegalArgumentException au-delà de {@link #MAX} nodes changés
     */
    public NodeStates material(int node, float emissive, float[] color) {
        State current = of(node);
        if (current == null) {
            return with(new State(node, false, emissive, color));
        }
        return with(new State(node, current.hidden(), Float.isNaN(emissive) ? current.emissive() : emissive,
                color == null ? current.color() : color, current.swapped(), current.causes()));
    }

    /**
     * {@return ces états, un node remplacé par un autre ({@code swap_mesh}, ADR-174 D3)} L'original se cache et le
     * remplaçant se montre ; le remplaçant d'avant retourne à l'ombre ; sans remplaçant, l'original revient. Le
     * remplacement cache par {@link NodeCauses#SWAP} ; il montre comme son auteur le ferait, sans lever la cause d'un
     * autre.
     *
     * @param node l'index du node remplacé
     * @param with l'index du remplaçant, {@code -1} : l'original revient
     * @param cause la cause de l'auteur du remplacement
     * @throws IllegalArgumentException au-delà de {@link #MAX} nodes changés, un node remplacé par lui-même, ou une cause
     *     mal formée
     */
    public NodeStates swapped(int node, int with, String cause) {
        NodeCauses.check(cause);
        State before = of(node);
        NodeStates next = this;
        if (before != null && before.swapped() >= 0) {
            next = next.hide(before.swapped(), NodeCauses.SWAP);
        }
        next = with >= 0 ? next.reveal(with, cause).hide(node, NodeCauses.SWAP) : next.reveal(node, cause);
        State current = next.of(node);
        return next.with(current == null ? new State(node, false, Float.NaN, null, with)
                : new State(node, current.hidden(), current.emissive(), current.color(), with, current.causes()));
    }

    private static int varintSize(long value) {
        int size = 1;
        for (long rest = value >>> 7; rest != 0; rest >>>= 7) {
            size++;
        }
        return size;
    }

    /** {@return la taille de l'encodage, en octets} */
    public int encodedSize() {
        int size = varintSize(states.size());
        for (State state : states) {
            size += varintSize(state.node()) + 1;
            size += Float.isNaN(state.emissive()) ? 0 : 4;
            size += state.color() == null ? 0 : 12;
            size += state.swapped() < 0 ? 0 : varintSize(state.swapped());
        }
        return size;
    }

    /**
     * Écrit les états : leur nombre, puis pour chacun son index, un octet de drapeaux, l'émission et la teinte posées.
     *
     * @param writer le flux
     */
    public void write(WireWriter writer) {
        writer.varUInt(states.size());
        for (State state : states) {
            int flags = (state.hidden() ? HIDDEN : 0) | (Float.isNaN(state.emissive()) ? 0 : EMISSIVE)
                    | (state.color() == null ? 0 : COLOR) | (state.swapped() < 0 ? 0 : SWAPPED);
            writer.varUInt(state.node()).u8(flags);
            if ((flags & EMISSIVE) != 0) {
                writer.f32(state.emissive());
            }
            if ((flags & COLOR) != 0) {
                writer.f32(state.color()[0]).f32(state.color()[1]).f32(state.color()[2]);
            }
            if ((flags & SWAPPED) != 0) {
                writer.varUInt(state.swapped());
            }
        }
    }

    /**
     * Lit des états (R-1650) : au plus {@link #MAX}, des drapeaux connus, des valeurs finies, chaque node une fois.
     *
     * @param reader le flux
     * @param handle l'entité, pour nommer la faute
     * @return les états
     * @throws MalformedPacketException s'ils sont mal formés
     */
    public static NodeStates read(WireReader reader, int handle) throws MalformedPacketException {
        int count = reader.varUInt();
        if (count > MAX) {
            throw new MalformedPacketException("entité " + handle + " : " + count + " nodes, au-delà de " + MAX);
        }
        List<State> states = new ArrayList<>(count);
        try {
            for (int i = 0; i < count; i++) {
                int node = reader.varUInt();
                int flags = reader.u8();
                if ((flags & ~(HIDDEN | EMISSIVE | COLOR | SWAPPED)) != 0) {
                    throw new MalformedPacketException("entité " + handle + " : drapeaux de node " + flags);
                }
                float emissive = (flags & EMISSIVE) != 0 ? reader.f32() : Float.NaN;
                float[] color = (flags & COLOR) != 0 ? new float[] {reader.f32(), reader.f32(), reader.f32()} : null;
                int swapped = (flags & SWAPPED) != 0 ? reader.varUInt() : -1;
                if ((flags & EMISSIVE) != 0 && !Float.isFinite(emissive)) {
                    throw new MalformedPacketException("entité " + handle + " : émission " + emissive);
                }
                states.add(new State(node, (flags & HIDDEN) != 0, emissive, color, swapped));
            }
            return new NodeStates(states);
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException("entité " + handle + " : " + refused.getMessage());
        }
    }
}
