package dev.axion.physics;

import dev.axion.definition.EnergyFeeds;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ce qu'un monde natif a reçu de ce qui coule à travers chacune de ses attaches (ADR-229, CAP-102) : un versement part quand
 * il change, une attache qui n'en a jamais eu n'envoie rien. Le natif oublie ceux d'une attache avec elle.
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class FeedSync {

    private final Map<Integer, EnergyFeeds.Wire> sent = new HashMap<>();

    /**
     * Écrit un {@code SET_ATTACHMENT_FEEDS} pour chaque attache dont les versements ne sont pas ceux que le monde a reçus,
     * dans l'ordre des identifiants.
     *
     * @param feeds ce qui coule à travers chaque attache posée dans ce monde, par identifiant ; une attache absente est
     *     défaite, et oubliée
     * @param out les commandes du pas, après celles qui posent les attaches
     */
    public void encode(Map<Integer, EnergyFeeds.Wire> feeds, SimCommandStream out) {
        sent.keySet().retainAll(feeds.keySet());
        new TreeMap<>(feeds).forEach((id, wire) -> {
            if (!wire.equals(sent.getOrDefault(id, EnergyFeeds.Wire.NONE))) {
                out.setAttachmentFeeds(id, wire);
                sent.put(id, wire);
            }
        });
    }

    /**
     * Oublie ce qu'une attache avait reçu : elle se repose sous le même identifiant.
     *
     * @param id l'identifiant de l'attache
     */
    public void forget(int id) {
        sent.remove(id);
    }

    /** Oublie tout : le monde est neuf, ou ses attaches se reposent toutes. */
    public void clear() {
        sent.clear();
    }

    /** {@return vrai si ce monde n'a aucun versement} */
    public boolean isEmpty() {
        return sent.isEmpty();
    }
}
