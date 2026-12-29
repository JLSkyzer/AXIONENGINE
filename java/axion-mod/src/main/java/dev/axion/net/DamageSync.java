package dev.axion.net;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

/**
 * Les étapes et la santé des parts, vers un joueur (ADR-240 D9) : ce que son client en sait, et ce qui a changé depuis. Un
 * joueur qui commence à suivre un engin le sait intact ; ses parts abîmées partent donc au premier tick, avant sa forme (D5).
 *
 * <p>Logique pure, un exemplaire par joueur, thread du serveur.
 */
public final class DamageSync {

    /** Une part intacte, telle que {@link #pack} l'écrit. */
    static final int INTACT = DamageStateMessage.FULL_HEALTH;

    private final Map<Integer, int[]> known = new HashMap<>();

    /**
     * {@return l'état d'une part en un entier : l'étape aux bits 8 et plus, la santé aux huit premiers}
     *
     * @param stage son étape
     * @param health sa santé, en fraction de son maximum
     */
    public static int pack(int stage, float health) {
        float bounded = Float.isFinite(health) ? Math.max(0f, Math.min(1f, health)) : 0f;
        int steps = (int) Math.ceil(bounded * DamageStateMessage.FULL_HEALTH);
        // Une part entamée ne s'écrit jamais pleine : le client la croirait intacte.
        return stage << 8 | (bounded < 1f ? Math.min(steps, DamageStateMessage.FULL_HEALTH - 1) : steps);
    }

    /** Un engin que le client ne tient plus : s'il revient, il le saura intact. */
    void forget(int handle) {
        known.remove(handle);
    }

    /**
     * Le message de ce tick, s'il en faut un.
     *
     * @param handles les engins que le joueur suit
     * @param states l'état de chaque part d'un engin ({@link #pack}), par rang ; {@code null} pour un engin intact. Le tableau
     *     ne se modifie plus une fois donné : un changement en donne un autre
     * @param spend prélève des octets sur le débit du joueur, ou refuse
     * @return le message, genre compris ; {@code null} si rien n'a changé, ou si le débit le retient : il se refera
     */
    byte[] message(Collection<Integer> handles, IntFunction<int[]> states, IntPredicate spend) {
        List<DamageStateMessage.Entry> entries = new ArrayList<>();
        Map<Integer, int[]> next = new HashMap<>();
        int total = 0;
        for (int handle : handles) {
            int[] now = states.apply(handle);
            int[] before = known.get(handle);
            if (now == null || now == before) {
                continue;
            }
            List<DamageStateMessage.Part> parts = new ArrayList<>();
            for (int rank = 0; rank < now.length; rank++) {
                int had = before != null && rank < before.length ? before[rank] : INTACT;
                if (now[rank] != had) {
                    parts.add(new DamageStateMessage.Part(rank, now[rank] >>> 8, now[rank] & 0xFF));
                }
            }
            if (total + parts.size() > DamageStateMessage.MAX_PARTS) {
                break;
            }
            next.put(handle, now);
            if (!parts.isEmpty()) {
                total += parts.size();
                entries.add(new DamageStateMessage.Entry(handle, parts));
            }
        }
        if (entries.isEmpty()) {
            known.putAll(next);
            return null;
        }
        byte[] message = new DamageStateMessage(entries).encode();
        if (!spend.test(message.length)) {
            return null;
        }
        known.putAll(next);
        return message;
    }
}
