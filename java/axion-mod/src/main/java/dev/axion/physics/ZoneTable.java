package dev.axion.physics;

import dev.axion.api.physics.EnvironmentZone;
import dev.axion.api.physics.EnvironmentZones;
import dev.axion.world.DimensionId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntSupplier;

/**
 * Les zones d'environnement que les mods déclarent, par dimension (ADR-214 D3, CAP-95), et ce que le natif en a reçu.
 *
 * <p>Une dimension tient au plus {@code physics.environment_max_zones} zones : au-delà, {@link #put} refuse la zone en la
 * nommant avec son mod (un plafond, pas un retrait). Les zones s'appliquent par priorité croissante, puis par identifiant
 * ({@link #ORDER}) ; le natif les reçoit dans cet ordre par {@code SET_ENV_ZONES}, une fois par changement, et
 * {@link #markChanged} les fait toutes renvoyer à une session native neuve.
 *
 * <p>Thread : le serveur ; les méthodes sont synchronisées par prudence.
 */
public final class ZoneTable {

    /** L'ordre où les zones s'appliquent : priorité croissante, puis identifiant. */
    public static final Comparator<EnvironmentZone> ORDER =
            Comparator.<EnvironmentZone>comparingInt(zone -> zone.priority()).thenComparing(zone -> zone.id());

    private final Map<String, TreeMap<String, EnvironmentZone>> byDimension = new TreeMap<>();
    private final Map<String, Long> versions = new TreeMap<>();
    private final Map<String, Long> sent = new TreeMap<>();
    private final IntSupplier maxZones;
    private long clock;

    /**
     * Une table vide.
     *
     * @param maxZones le plafond de zones par dimension, {@code physics.environment_max_zones}
     */
    public ZoneTable(IntSupplier maxZones) {
        this.maxZones = Objects.requireNonNull(maxZones, "maxZones");
    }

    /**
     * Pose une zone dans une dimension, ou remplace celle du même identifiant.
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     * @param zone la zone
     * @throws IllegalStateException au-delà du plafond ; le message nomme la zone et son mod
     */
    public synchronized void put(String dimension, EnvironmentZone zone) {
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(zone, "zone");
        TreeMap<String, EnvironmentZone> zones = byDimension.computeIfAbsent(dimension, id -> new TreeMap<>());
        int max = maxZones.getAsInt();
        if (!zones.containsKey(zone.id()) && zones.size() >= max) {
            throw new IllegalStateException("zone « " + zone.id() + " » du mod " + zone.mod() + " refusée : " + dimension
                    + " tient déjà " + zones.size() + " zones, le plafond de physics.environment_max_zones (" + max
                    + ")");
        }
        if (!zone.equals(zones.put(zone.id(), zone))) {
            versions.put(dimension, ++clock);
        }
    }

    /**
     * Retire une zone.
     *
     * @param dimension la dimension
     * @param id l'identifiant de la zone
     * @return vrai si elle était posée
     */
    public synchronized boolean remove(String dimension, String id) {
        TreeMap<String, EnvironmentZone> zones = byDimension.get(dimension);
        if (zones == null || zones.remove(id) == null) {
            return false;
        }
        if (zones.isEmpty()) {
            byDimension.remove(dimension);
        }
        versions.put(dimension, ++clock);
        return true;
    }

    /**
     * {@return les zones d'une dimension, dans l'ordre où elles s'appliquent}
     *
     * @param dimension la dimension
     */
    public synchronized List<EnvironmentZone> zones(String dimension) {
        TreeMap<String, EnvironmentZone> zones = byDimension.get(dimension);
        if (zones == null) {
            return List.of();
        }
        List<EnvironmentZone> ordered = new ArrayList<>(zones.values());
        ordered.sort(ORDER);
        return List.copyOf(ordered);
    }

    /**
     * Écrit un {@code SET_ENV_CLOCK} au tick du serveur pour chaque dimension dont une zone porte des rafales, et que
     * {@code exclude} n'a pas déjà servie (ADR-214 D2, D3).
     *
     * @param stream les commandes du tick
     * @param tick le tick du serveur
     * @param exclude les dimensions dont l'horloge part déjà, par l'environnement
     */
    public synchronized void encodeClock(SimCommandStream stream, long tick, java.util.Set<String> exclude) {
        for (Map.Entry<String, TreeMap<String, EnvironmentZone>> entry : byDimension.entrySet()) {
            if (!exclude.contains(entry.getKey())
                    && entry.getValue().values().stream().anyMatch(zone -> zone.gusts() != null)) {
                stream.setEnvClock(DimensionId.of(entry.getKey()), tick);
            }
        }
    }

    /**
     * {@return un numéro qui change chaque fois que les zones d'une dimension changent ; 0 pour une dimension jamais
     * touchée}
     *
     * @param dimension la dimension
     */
    public synchronized long version(String dimension) {
        return versions.getOrDefault(dimension, 0L);
    }

    /**
     * {@return la vue d'une dimension, pour l'API}
     *
     * @param dimension la dimension
     */
    public EnvironmentZones view(String dimension) {
        return new EnvironmentZones() {
            @Override
            public void put(EnvironmentZone zone) {
                ZoneTable.this.put(dimension, zone);
            }

            @Override
            public boolean remove(String id) {
                return ZoneTable.this.remove(dimension, id);
            }

            @Override
            public List<EnvironmentZone> zones() {
                return ZoneTable.this.zones(dimension);
            }
        };
    }

    /** {@return vrai si le natif n'a pas reçu les zones en vigueur d'une dimension} */
    public synchronized boolean pending() {
        for (Map.Entry<String, Long> entry : versions.entrySet()) {
            if (!entry.getValue().equals(sent.get(entry.getKey()))) {
                return true;
            }
        }
        return false;
    }

    /** Une session native neuve n'a rien reçu : tout se renvoie au prochain tick. */
    public synchronized void markChanged() {
        sent.clear();
    }

    /**
     * Écrit un {@code SET_ENV_ZONES} pour chaque dimension dont les zones ont changé depuis le dernier envoi.
     *
     * @param stream les commandes du tick
     */
    public synchronized void encodeChanges(SimCommandStream stream) {
        for (String dimension : new TreeSet<>(versions.keySet())) {
            Long version = versions.get(dimension);
            if (version.equals(sent.get(dimension))) {
                continue;
            }
            stream.setEnvZones(DimensionId.of(dimension), zones(dimension));
            sent.put(dimension, version);
        }
    }
}
