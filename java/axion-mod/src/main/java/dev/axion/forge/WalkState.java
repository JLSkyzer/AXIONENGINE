package dev.axion.forge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * La marche d'un marcheur que sa sauvegarde garde (schéma 9, ADR-219 D8, CAP-64) : l'état que le natif rapporte dans
 * {@code SIM_OUT} et reprend par {@code RESUME_LEGS} — {@value #WALKER_BYTES} octets, puis {@value #LEG_BYTES} par patte —,
 * et les noms qui le rapprochent d'une definition qui a changé. Les octets restent ceux du natif, qui les valide ; Java n'y
 * lit que le rang de l'allure, la phase, les étapes et les longueurs. Logique pure, sans Forge.
 *
 * @param state les octets, une patte par patte de la definition à l'écriture ; copie
 * @param gait le nom de l'allure en cours, {@code null} sans
 * @param legs le nom de chaque patte, dans l'ordre des octets, {@code null} s'ils ne se savent pas
 */
record WalkState(byte[] state, String gait, List<String> legs) {

    /** Octets de l'état du marcheur, avant ses pattes ({@code WALKER_BYTES} du natif). */
    static final int WALKER_BYTES = 56;

    /** Octets d'une patte ({@code LEG_BYTES} du natif). */
    static final int LEG_BYTES = 88;

    /** Le bit d'une patte nouvelle ({@code LEG_NEW} du natif) : elle prend son repos, le reste de ses octets ne se lit pas. */
    static final int LEG_NEW = 1 << 7;

    private static final int MAX_LEGS = 32;
    private static final int NO_GAIT = 0xFF;
    private static final int STANCE = 1;

    /** Où se lisent l'allure, la phase et la hauteur du corps, dans l'état du marcheur. */
    private static final int GAIT_AT = 0;
    private static final int PHASE_AT = 4;
    private static final int HEIGHT_AT = 36;

    /** Où commencent les points d'une patte : le pied, la cible, la levée, l'ordre, le départ et l'arrivée d'un pas mené. */
    private static final int[] POINTS_AT = {4, 16, 28, 48, 60, 72};

    /** Copie. */
    WalkState {
        state = state.clone();
        legs = legs == null ? null : List.copyOf(legs);
    }

    @Override
    public byte[] state() {
        return state.clone();
    }

    /**
     * {@return la marche d'un marcheur et ses noms, {@code null} sans état}
     *
     * @param state l'état du natif, ou {@code null}
     * @param legNames les noms des pattes de sa definition, vides pour une patte sans nom
     * @param gaitNames les noms de ses allures
     */
    static WalkState of(byte[] state, List<String> legNames, List<String> gaitNames) {
        if (!readable(state)) {
            return null;
        }
        int gait = Byte.toUnsignedInt(state[GAIT_AT]);
        String name = gait < gaitNames.size() ? gaitNames.get(gait) : null;
        boolean named = legNames.size() == legCount(state)
                && legNames.stream().noneMatch(leg -> leg == null || leg.isEmpty());
        return new WalkState(state, name == null || name.isEmpty() ? null : name, named ? legNames : null);
    }

    /** {@return le nombre de pattes de cet état} */
    static int legCount(byte[] state) {
        return (state.length - WALKER_BYTES) / LEG_BYTES;
    }

    /** {@return vrai si ces octets décrivent de 1 à 32 pattes, leurs points, leur phase et leur hauteur finis} */
    static boolean readable(byte[] state) {
        if (state == null || state.length < WALKER_BYTES + LEG_BYTES || (state.length - WALKER_BYTES) % LEG_BYTES != 0
                || legCount(state) > MAX_LEGS) {
            return false;
        }
        ByteBuffer in = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN);
        boolean finite = Float.isFinite(in.getFloat(PHASE_AT)) && Float.isFinite(in.getFloat(HEIGHT_AT));
        for (int leg = 0; leg < legCount(state); leg++) {
            for (int point : POINTS_AT) {
                for (int axis = 0; axis < 3; axis++) {
                    finite &= Float.isFinite(in.getFloat(WALKER_BYTES + leg * LEG_BYTES + point + 4 * axis));
                }
            }
        }
        return finite;
    }

    /** {@return la même marche à une autre échelle (ADR-189 D3)} Les points de chaque patte et la hauteur du corps suivent. */
    WalkState scaled(double ratio) {
        byte[] scaled = state.clone();
        ByteBuffer out = ByteBuffer.wrap(scaled).order(ByteOrder.LITTLE_ENDIAN);
        out.putFloat(HEIGHT_AT, (float) (out.getFloat(HEIGHT_AT) * ratio));
        for (int leg = 0; leg < legCount(state); leg++) {
            for (int point : POINTS_AT) {
                for (int axis = 0; axis < 3; axis++) {
                    int at = WALKER_BYTES + leg * LEG_BYTES + point + 4 * axis;
                    out.putFloat(at, (float) (out.getFloat(at) * ratio));
                }
            }
        }
        return new WalkState(scaled, gait, legs);
    }

    /**
     * Ce que le rapprochement donne.
     *
     * @param state les octets à rendre au natif, une patte par patte de la definition ; {@code null} : il naît au repos
     * @param lost ce que la sauvegarde gardait et que la definition n'a plus, chacun nommé
     * @param fresh ce que la definition a et que la sauvegarde n'avait pas, chacun nommé
     */
    record Outcome(byte[] state, List<String> lost, List<String> fresh) {}

    /**
     * Rapproche une marche sauvegardée de la definition compilée (ADR-175 D1, D2) : chaque patte et l'allure par leur nom ;
     * des pattes sans noms, par leur rang si leur nombre n'a pas changé. Une patte nouvelle prend son repos. Une allure
     * disparue rend le choix au moteur : le cycle repart de son début, et une patte en l'air, que cette allure menait,
     * reprend son repos.
     *
     * @param saved la marche lue du NBT, {@code null} sans
     * @param legNames les noms des pattes, dans l'ordre de la definition ; vide : la definition n'a pas de pattes
     * @param gaitNames les noms des allures, de même
     */
    static Outcome match(WalkState saved, List<String> legNames, List<String> gaitNames) {
        if (saved == null) {
            return new Outcome(null, List.of(), List.of());
        }
        if (legNames.isEmpty()) {
            return new Outcome(null, List.of("les pattes"), List.of());
        }
        List<String> lost = new ArrayList<>();
        List<String> fresh = new ArrayList<>();
        int count = legCount(saved.state);
        Map<String, Integer> ranks = new LinkedHashMap<>();
        for (int leg = 0; saved.legs != null && leg < count; leg++) {
            if (ranks.putIfAbsent(saved.legs.get(leg), leg) != null) {
                lost.add("patte « " + saved.legs.get(leg) + " » en double");
            }
        }
        boolean byRank = saved.legs == null && count == legNames.size();
        if (saved.legs == null && !byRank) {
            return new Outcome(null, List.of(count + " pattes sans noms, dont le nombre a changé"), List.of());
        }
        int gait = saved.gait == null ? -1 : gaitNames.indexOf(saved.gait);
        boolean gaitLost = gait < 0 && Byte.toUnsignedInt(saved.state[GAIT_AT]) != NO_GAIT;
        if (gaitLost) {
            lost.add(saved.gait == null ? "une allure sans nom" : "allure « " + saved.gait + " »");
        }
        ByteBuffer out = ByteBuffer.allocate(WALKER_BYTES + legNames.size() * LEG_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        out.put(saved.state, 0, WALKER_BYTES);
        out.put(GAIT_AT, (byte) (gait < 0 ? NO_GAIT : gait));
        if (gaitLost) {
            out.putFloat(PHASE_AT, 0f);
        }
        for (int leg = 0; leg < legNames.size(); leg++) {
            Integer from = byRank ? Integer.valueOf(leg) : ranks.remove(legNames.get(leg));
            byte[] each = new byte[LEG_BYTES];
            if (from == null) {
                each[0] = (byte) LEG_NEW;
                fresh.add("patte « " + legNames.get(leg) + " »");
            } else {
                System.arraycopy(saved.state, WALKER_BYTES + from * LEG_BYTES, each, 0, LEG_BYTES);
                if (gaitLost && (each[0] & STANCE) == 0) {
                    each[0] |= (byte) LEG_NEW;
                }
            }
            out.put(each);
        }
        ranks.keySet().forEach(name -> lost.add("patte « " + name + " »"));
        return new Outcome(out.array(), List.copyOf(lost), List.copyOf(fresh));
    }
}
