package dev.axion.net;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * La synchronisation des assemblies vers un joueur, en jeu (ADR-150 D2, D6) : les assemblies qu'il suit,
 * l'émetteur de ses snapshots, et la lecture de ses acquittements.
 *
 * <p>L'ensemble suivi est celui du suivi d'entités de Minecraft (D2) : une assembly y entre quand le
 * client a reçu son apparition, et en sort à sa disparition. Une instance par joueur, utilisée depuis le
 * thread du serveur seulement : les acquittements reçus sur Netty y sont repassés.
 *
 * <p>Limitation C→S (R-1690) : les trames du client se comptent par seconde du serveur, vingt ticks.
 * Au-delà de {@code net.max_packets_per_second}, une trame est ignorée et comptée, et la seconde qui en a
 * ignoré se dit au journal en une ligne. Après {@link #ABUSE_SECONDS} secondes de suite, le client est
 * abusif : son serveur le déconnecte. Un client honnête n'envoie qu'un acquittement par snapshot, vingt par
 * seconde au plus ; une seconde isolée au-delà — un client qui rattrape son retard d'un coup — ne coupe rien.
 * Les messages se comptent par genre, chacun sous le même plafond (ADR-186) : les entrées d'un conducteur, les places
 * qu'un joueur porté envoie à chaque tick (ADR-185), et le reste, les acquittements. Réunis, ils mèneraient un client
 * honnête au plafond, et une gigue l'y ferait passer ; un client ne peut ainsi en envoyer que trois fois le plafond, et
 * l'abus se juge toujours sur cinq secondes de suite. L'azimut d'un occupant debout (ADR-209, tranche 7) se compte avec
 * les places portées : un joueur est porté ou passager, jamais les deux.
 */
public final class PlayerSync {

    /** D'où viennent l'état et la distance d'une assembly suivie, à ce tick. */
    @FunctionalInterface
    public interface Source {

        /**
         * @param handle identifiant réseau de son entité
         * @return ce qu'il y a à envoyer d'elle, ou {@code null} : pas encore d'état simulé, ou hors du
         *     rayon de synchronisation ({@code NONE}, R-1662)
         */
        SnapshotSender.Candidate candidate(int handle);
    }

    /**
     * Secondes consécutives au-delà de {@code net.max_packets_per_second} au bout desquelles le client est abusif
     * (R-1690).
     */
    public static final int ABUSE_SECONDS = 5;

    private final SnapshotSender sender;
    private final int maxPacketsPerSecond;
    private int packetsThisSecond;
    private int carriedThisSecond;
    private int inputsThisSecond;
    /** La dernière place portée reçue (ADR-185 D2), et son âge en ticks. */
    private AssemblyState.CarriedEntity carried;
    /** Le dernier azimut reçu d'un joueur debout sur son siège, à appliquer ; {@code null} sans. */
    private AzimuthMessage azimuth;
    private int carriedAge;
    private int limitedThisSecond;
    private int ticksThisSecond;
    private int abusiveSeconds;
    private long limitedSinceTick;
    private long lastTickLimited;
    private final Set<Integer> tracked = new LinkedHashSet<>();
    private final Fragments.Reassembler acks = new Fragments.Reassembler();

    /** Plus grande séquence d'entrées reçue, non signée ; -1 avant la première. */
    private long lastInputSequence = -1;

    private final List<InputMessage> inputs = new ArrayList<>();

    /** Causes d'entrées refusées déjà journalisées pour ce joueur. */
    private final java.util.Set<String> reportedInputs = new java.util.HashSet<>();
    private final List<String> journal = new ArrayList<>();

    /**
     * Octets de snapshot, de correction et de déformation envoyés à chacun des vingt derniers ticks, en anneau : la consommation du budget
     * « débit réseau par joueur » (25.2) est leur somme.
     */
    private final long[] lastSecond = new long[SnapshotSender.TICKS_PER_SECOND];
    private int slot;
    private long lastSecondBytes;
    private long lastTickBytes;
    private long lastTickDelayed;

    /** La correction de ce tick, en attente de son envoi (ADR-168 D4). */
    private byte[] correction;
    /** Ce qui est parti à côté des snapshots depuis le dernier : les corrections et la déformation (21.10). */
    private long besideBytes;
    private long correctionsSent;
    private long correctionsHeld;

    /**
     * Une synchronisation sans limitation des trames du client.
     *
     * @param sender émetteur des snapshots de ce joueur
     */
    public PlayerSync(SnapshotSender sender) {
        this(sender, Integer.MAX_VALUE);
    }

    /**
     * @param sender émetteur des snapshots de ce joueur
     * @param maxPacketsPerSecond {@code net.max_packets_per_second}
     */
    public PlayerSync(SnapshotSender sender, int maxPacketsPerSecond) {
        if (maxPacketsPerSecond < 1) {
            throw new IllegalArgumentException("limite de " + maxPacketsPerSecond + " paquet(s) par seconde");
        }
        this.sender = sender;
        this.maxPacketsPerSecond = maxPacketsPerSecond;
    }

    /**
     * Le joueur suit une assembly : son client a reçu l'apparition de son entité.
     *
     * @param handle identifiant réseau de l'entité
     */
    public void track(int handle) {
        tracked.add(handle);
        forgetCustomData(handle);
        damage.forget(handle);
        if (deform != null) {
            deform.track(handle);
        }
    }

    /**
     * Le joueur ne suit plus une assembly : si elle revient, elle repart d'une entrée complète.
     *
     * @param handle identifiant réseau de l'entité
     */
    public void untrack(int handle) {
        tracked.remove(handle);
        sender.forget(handle);
        forgetCustomData(handle);
        damage.forget(handle);
        if (deform != null) {
            deform.untrack(handle);
        }
    }

    private final DamageSync damage = new DamageSync();
    private DeformSync deform;
    private boolean deformDecided;

    /** {@return vrai si ce que ce joueur reçoit de la déformation est décidé} Le suivi commence avant son entrée en jeu. */
    public boolean deformationDecided() {
        return deformDecided;
    }

    /**
     * Décide de la réplication du champ de déformation (ADR-240). Un joueur qui partage le natif du serveur, ou dont le
     * client n'en a pas, n'en a pas l'usage : il garde les étapes de dommage.
     *
     * @param sync la sienne, {@code null} sans ; les engins déjà suivis s'y ajoutent, dus en entier
     */
    public void replicateDeformation(DeformSync sync) {
        deform = sync;
        deformDecided = true;
        if (sync != null) {
            tracked.forEach(sync::track);
        }
    }

    /** {@return la réplication du champ de déformation, {@code null} sans} */
    public DeformSync deformation() {
        return deform;
    }

    /**
     * Les trames des étapes de dommage changées, après le snapshot et avant la déformation (ADR-240 D5, D9).
     *
     * @param states l'état des parts d'un engin suivi, voir {@link DamageSync#message}
     * @param sequence numéro du message pour sa fragmentation, positif ou nul
     * @return ses trames ; vide sans changement, ou si le débit les retient
     */
    public List<byte[]> damageFrames(java.util.function.IntFunction<int[]> states, int sequence) {
        byte[] message = damage.message(tracked, states, sender::spend);
        if (message == null) {
            return List.of();
        }
        besideBytes += message.length;
        return Fragments.split(message, sequence);
    }

    /**
     * Les trames de la déformation de ce tick, en dernier : elle prend ce que le reste laisse du débit (ADR-240 D11).
     *
     * @param serverTick tick du serveur
     * @param distance voir {@link DeformSync#messages}
     * @param fields le champ du serveur
     * @param sequence donne le numéro de chaque message pour sa fragmentation
     * @return leurs trames, dans l'ordre
     */
    public List<byte[]> deformFrames(long serverTick, java.util.function.IntToDoubleFunction distance,
            DeformSync.Fields fields, java.util.function.IntSupplier sequence) {
        if (deform == null) {
            return List.of();
        }
        List<byte[]> frames = new ArrayList<>();
        for (byte[] message : deform.messages(serverTick, distance, fields, budget)) {
            besideBytes += message.length;
            frames.addAll(Fragments.split(message, sequence.getAsInt()));
        }
        return frames;
    }

    private final DeformSync.Budget budget = new DeformSync.Budget() {
        @Override
        public boolean spend(int bytes) {
            return sender.spend(bytes);
        }

        @Override
        public double margin(int reservedTicks) {
            return sender.margin(reservedTicks);
        }
    };

    /** {@return les assemblies que le joueur suit, copie} */
    public Set<Integer> tracked() {
        return Set.copyOf(tracked);
    }

    /**
     * Pose la correction du véhicule que ce joueur conduit, calculée à ce tick (ADR-168 D4) : elle part en fin de tick,
     * avant le snapshot ({@link #correctionFrames}).
     *
     * @param message le message {@code S2C_Correction}, genre compris
     */
    public void correct(byte[] message) {
        correction = message;
    }

    /** {@return vrai si une correction attend son envoi} */
    public boolean hasCorrection() {
        return correction != null;
    }

    /**
     * Les trames de la correction en attente, qui compte dans le débit du joueur (21.10). Sans débit, elle ne part pas :
     * la suivante, plus fraîche, la remplace.
     *
     * @param sequence numéro du message pour sa fragmentation, positif ou nul
     * @return ses trames ; vide si aucune n'attend, ou si le débit la retient
     */
    public List<byte[]> correctionFrames(int sequence) {
        byte[] message = correction;
        correction = null;
        if (message == null) {
            return List.of();
        }
        if (!sender.spend(message.length)) {
            correctionsHeld++;
            return List.of();
        }
        correctionsSent++;
        besideBytes += message.length;
        return Fragments.split(message, sequence);
    }

    /** Les événements de contenu de ce tick vers ce joueur (ADR-174 D2), dans l'ordre de leur émission. */
    private final List<EventMessage.Event> events = new java.util.ArrayList<>();
    private long eventsSent;
    private long eventsDropped;

    /**
     * Pose un événement de contenu émis à ce tick vers ce joueur (ADR-174 D2). Au-delà de {@code limit} par tick, il ne
     * part pas, et se compte ({@link #eventsDropped}).
     *
     * @param event l'événement
     * @param limit {@code net.events_per_player_tick}
     * @return faux s'il dépasse la borne
     */
    public boolean event(EventMessage.Event event, int limit) {
        if (events.size() >= Math.min(limit, EventMessage.MAX_EVENTS)) {
            eventsDropped++;
            return false;
        }
        events.add(event);
        return true;
    }

    /**
     * Les trames des événements de ce tick, après le snapshot, dans le débit du joueur (21.10). Sans débit, ils ne
     * partent pas, et se comptent.
     *
     * @param sequence numéro du message pour sa fragmentation, positif ou nul
     * @return leurs trames ; vide sans événement, ou si le débit les retient
     */
    public List<byte[]> eventFrames(int sequence) {
        if (events.isEmpty()) {
            return List.of();
        }
        byte[] message = new EventMessage(events).encode();
        int count = events.size();
        events.clear();
        if (!sender.spend(message.length)) {
            eventsDropped += count;
            return List.of();
        }
        eventsSent += count;
        return Fragments.split(message, sequence);
    }

    private long legsHeld;

    /**
     * Les trames de la pose des pattes des marcheurs que le snapshot de ce tick porte (ADR-219 D8), après lui, dans le
     * débit du joueur (21.10). Sans débit, elles ne partent pas : les suivantes, plus fraîches, les remplacent.
     *
     * @param serverTick tick du serveur du snapshot
     * @param walkers les marcheurs que ce snapshot porte
     * @param sequence numéro du message pour sa fragmentation, positif ou nul
     * @return ses trames ; vide sans marcheur, ou si le débit les retient
     */
    public List<byte[]> legsFrames(long serverTick, List<LegsMessage.Walker> walkers, int sequence) {
        if (walkers.isEmpty()) {
            return List.of();
        }
        byte[] message = new LegsMessage(serverTick, walkers).encode();
        if (!sender.spend(message.length)) {
            legsHeld++;
            return List.of();
        }
        return Fragments.split(message, sequence);
    }

    /** {@return les ticks où le débit a retenu des poses de pattes depuis la connexion} */
    public long legsHeld() {
        return legsHeld;
    }

    /** Les densités de fluide que ce joueur connaît : au départ, aucune (ADR-213 D3). */
    private Map<String, Float> knownDensities = Map.of();
    private FluidDensitiesMessage pendingDensities;

    /**
     * Dit les densités de fluide que le serveur règle à ce tick (ADR-213 D3). Un message part si elles diffèrent de ce
     * que le joueur connaît ; un joueur qui n'en connaît aucune et à qui aucune ne s'applique n'en reçoit pas. Le dernier
     * état dit remplace celui qui attendait.
     *
     * @param densities par type de fluide, la densité en vigueur
     */
    public void fluidDensities(Map<String, Float> densities) {
        if (densities.equals(knownDensities)) {
            return;
        }
        knownDensities = Map.copyOf(densities);
        pendingDensities = new FluidDensitiesMessage(densities);
    }

    /**
     * Les trames des densités de fluide qui attendent, dans le débit du joueur (21.10) ; sans débit, rien ne part et
     * rien ne se perd.
     *
     * @param sequence numéro du message pour sa fragmentation, positif ou nul
     * @return ses trames ; vide sans changement, ou si le débit les retient
     */
    public List<byte[]> fluidDensityFrames(int sequence) {
        if (pendingDensities == null) {
            return List.of();
        }
        byte[] message = pendingDensities.encode();
        if (!sender.spend(message.length)) {
            return List.of();
        }
        pendingDensities = null;
        return Fragments.split(message, sequence);
    }

    /**
     * La dernière dimension, son échelle des distances et son environnement que ce joueur connaît : au départ, aucune
     * échelle et l'environnement par défaut, celui que le client tire du handshake (ADR-207 D5, ADR-214 D1). {@code null}
     * pour l'environnement : celui par défaut.
     */
    private String knownDimension;
    private dev.axion.api.physics.DistanceScale knownScale = dev.axion.api.physics.DistanceScale.NONE;
    private dev.axion.physics.EnvironmentTable.Resolved knownEnvironment;
    private dev.axion.api.physics.DimensionTerrain.Terrain knownTerrain = dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL;
    private DimensionScaleMessage pendingScale;

    /**
     * Dit l'échelle des distances et l'environnement de la dimension du joueur à ce tick (ADR-207 D5, ADR-214 D1). Un
     * message part si la dimension, l'échelle ou l'environnement diffère de ce que le joueur connaît ; un joueur qui n'a
     * ni échelle ni environnement réglé et n'en a toujours pas, où qu'il soit, n'en reçoit pas : il applique de lui-même
     * l'environnement par défaut. Le dernier réglage dit remplace celui qui attendait.
     *
     * @param dimension la dimension du joueur, {@code <ns>:<chemin>}
     * @param scale son échelle des distances en vigueur, {@code NONE} sans
     * @param environment son environnement résolu
     * @param standard l'environnement d'une dimension que personne ne règle, gravité de {@code physics.gravity}
     */
    public void dimensionScale(String dimension, dev.axion.api.physics.DistanceScale scale,
            dev.axion.physics.EnvironmentTable.Resolved environment,
            dev.axion.physics.EnvironmentTable.Resolved standard) {
        dimensionScale(dimension, scale, environment, standard, dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL);
    }

    /**
     * Dit l'échelle des distances, l'environnement et le terrain de la dimension du joueur à ce tick (ADR-207 D5,
     * ADR-214 D1, ADR-212 D7), comme {@link #dimensionScale(String, dev.axion.api.physics.DistanceScale,
     * dev.axion.physics.EnvironmentTable.Resolved, dev.axion.physics.EnvironmentTable.Resolved)} ; une dimension sans
     * terrain se dit comme un réglage.
     *
     * @param dimension la dimension du joueur, {@code <ns>:<chemin>}
     * @param scale son échelle des distances en vigueur, {@code NONE} sans
     * @param environment son environnement résolu
     * @param standard l'environnement d'une dimension que personne ne règle
     * @param terrain ce qu'elle a de terrain
     */
    public void dimensionScale(String dimension, dev.axion.api.physics.DistanceScale scale,
            dev.axion.physics.EnvironmentTable.Resolved environment,
            dev.axion.physics.EnvironmentTable.Resolved standard, dev.axion.api.physics.DimensionTerrain.Terrain terrain) {
        dev.axion.physics.EnvironmentTable.Resolved said = environment.equals(standard) ? null : environment;
        if (dimension.equals(knownDimension) && scale.equals(knownScale)
                && java.util.Objects.equals(said, knownEnvironment) && terrain == knownTerrain) {
            return;
        }
        if (scale.isNone() && knownScale.isNone() && said == null && knownEnvironment == null
                && terrain == dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL && knownTerrain == dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL) {
            // Un client sans réglage applique les valeurs par défaut, où qu'il soit : rien à lui dire.
            knownDimension = dimension;
            return;
        }
        knownDimension = dimension;
        knownScale = scale;
        knownEnvironment = said;
        knownTerrain = terrain;
        pendingScale = new DimensionScaleMessage(dimension, scale, environment, terrain);
    }

    /**
     * Les trames de l'échelle des distances qui attend, dans le débit du joueur (21.10) ; sans débit, rien ne part et
     * rien ne se perd.
     *
     * @param sequence numéro du message pour sa fragmentation, positif ou nul
     * @return ses trames ; vide sans changement, ou si le débit la retient
     */
    public List<byte[]> dimensionScaleFrames(int sequence) {
        if (pendingScale == null) {
            return List.of();
        }
        byte[] message = pendingScale.encode();
        if (!sender.spend(message.length)) {
            return List.of();
        }
        pendingScale = null;
        return Fragments.split(message, sequence);
    }

    /** La dimension et la version de ses zones que ce joueur connaît (ADR-214 D3) ; au départ, aucune zone. */
    private String knownZonesDimension;
    private long knownZonesVersion;
    private EnvironmentZonesMessage pendingZones;

    /**
     * Dit les zones d'environnement de la dimension du joueur à ce tick (ADR-214 D3). Un message part si la dimension ou
     * la version des zones diffère de ce que le joueur connaît ; un joueur qui n'a jamais eu de zone, dans une dimension
     * qui n'en a pas, n'en reçoit pas.
     *
     * @param dimension la dimension du joueur, {@code <ns>:<chemin>}
     * @param version la version de ses zones, 0 si elle n'en a jamais eu
     * @param zones ses zones, dans leur ordre
     */
    public void environmentZones(String dimension, long version,
            java.util.List<dev.axion.api.physics.EnvironmentZone> zones) {
        if (dimension.equals(knownZonesDimension) && version == knownZonesVersion) {
            return;
        }
        boolean hadNone = knownZonesDimension == null || knownZonesVersion == 0;
        knownZonesDimension = dimension;
        knownZonesVersion = version;
        if (zones.isEmpty() && hadNone) {
            return;
        }
        pendingZones = new EnvironmentZonesMessage(dimension, zones);
    }

    /**
     * Les trames des zones d'environnement qui attendent, dans le débit du joueur (21.10).
     *
     * @param sequence numéro du message pour sa fragmentation, positif ou nul
     * @return ses trames ; vide sans changement, ou si le débit les retient
     */
    public List<byte[]> environmentZonesFrames(int sequence) {
        if (pendingZones == null) {
            return List.of();
        }
        byte[] message = pendingZones.encode();
        if (!sender.spend(message.length)) {
            return List.of();
        }
        pendingZones = null;
        return Fragments.split(message, sequence);
    }

    /** Octets de données visés par message, au-delà de la première entrée. */
    private static final int CUSTOM_DATA_MESSAGE_BYTES = 32768;

    /** L'assembly et l'espace de noms de données qui attendent. */
    private record CustomDataKey(int entity, String namespace) {}

    /** Les données de mods en attente vers ce joueur (ADR-190 D3), la plus fraîche de chaque clé, dans leur ordre. */
    private final java.util.Map<CustomDataKey, CustomDataMessage.Entry> customData = new java.util.LinkedHashMap<>();
    /** Ce que le joueur aura de chaque clé une fois parti ce qui attend : une écriture identique ne repart pas. */
    private final java.util.Map<CustomDataKey, byte[]> customDataKnown = new java.util.HashMap<>();
    private long customDataHeld;

    /** Une assembly dont le client n'a plus rien : ce qui attendait et ce qu'il avait s'oublient. */
    private void forgetCustomData(int handle) {
        customData.keySet().removeIf(key -> key.entity() == handle);
        customDataKnown.keySet().removeIf(key -> key.entity() == handle);
    }

    /**
     * Pose des données qu'un mod fait envoyer (ADR-190 D3). Elles remplacent celles de la même assembly et du même
     * espace de noms qui n'étaient pas parties. Pour une assembly que le joueur ne suit pas, ou si elles ne changent
     * rien à ce qu'il a, rien.
     *
     * @param entry les données
     */
    public void customData(CustomDataMessage.Entry entry) {
        CustomDataKey key = new CustomDataKey(entry.entity(), entry.namespace());
        if (!tracked.contains(entry.entity()) || java.util.Arrays.equals(customDataKnown.get(key), entry.data())) {
            return;
        }
        if (entry.data() == null) {
            customDataKnown.remove(key);
        } else {
            customDataKnown.put(key, entry.data());
        }
        customData.put(key, entry);
    }

    /**
     * Les trames des données en attente, après le snapshot, dans le débit du joueur (21.10) : un message par tick, d'au
     * plus {@link CustomDataMessage#MAX_ENTRIES} entrées et 32 Kio, une entrée au moins. Sans débit, rien ne part et
     * rien ne se perd.
     *
     * @param sequence numéro du message pour sa fragmentation, positif ou nul
     * @return leurs trames ; vide sans données, ou si le débit les retient
     */
    public List<byte[]> customDataFrames(int sequence) {
        if (customData.isEmpty()) {
            return List.of();
        }
        List<CustomDataMessage.Entry> batch = new ArrayList<>();
        int bytes = 0;
        for (CustomDataMessage.Entry entry : customData.values()) {
            int size = entry.namespace().length() + (entry.data() == null ? 0 : entry.data().length) + 8;
            if (!batch.isEmpty()
                    && (batch.size() >= CustomDataMessage.MAX_ENTRIES || bytes + size > CUSTOM_DATA_MESSAGE_BYTES)) {
                break;
            }
            batch.add(entry);
            bytes += size;
        }
        byte[] message = new CustomDataMessage(batch).encode();
        if (!sender.spend(message.length)) {
            customDataHeld++;
            return List.of();
        }
        for (CustomDataMessage.Entry sent : batch) {
            customData.remove(new CustomDataKey(sent.entity(), sent.namespace()));
        }
        return Fragments.split(message, sequence);
    }

    /** {@return les données qui attendent leur envoi vers ce joueur} */
    public int customDataPending() {
        return customData.size();
    }

    /** {@return les ticks où le débit a retenu des données de mods depuis la connexion} */
    public long customDataHeld() {
        return customDataHeld;
    }

    /** {@return les événements partis vers ce joueur depuis la connexion} */
    public long eventsSent() {
        return eventsSent;
    }

    /** {@return les événements que la borne par tick ou le débit ont retenus depuis la connexion} */
    public long eventsDropped() {
        return eventsDropped;
    }

    /** {@return les corrections parties depuis la connexion} */
    public long correctionsSent() {
        return correctionsSent;
    }

    /** {@return les corrections que le débit a retenues depuis la connexion} */
    public long correctionsHeld() {
        return correctionsHeld;
    }

    /**
     * Bâtit les trames du snapshot de ce tick.
     *
     * @param serverTick tick du serveur
     * @param source état et distance des assemblies suivies
     * @param sequence numéro du message pour sa fragmentation, positif ou nul
     * @return les trames à envoyer, dans l'ordre ; vide si rien n'est dû
     */
    public List<byte[]> tick(long serverTick, Source source, int sequence) {
        lastTickLimited = limitedSinceTick;
        limitedSinceTick = 0;
        if (carried != null) {
            carriedAge++;
        }
        if (++ticksThisSecond >= SnapshotSender.TICKS_PER_SECOND) {
            closeSecond();
        }
        List<SnapshotSender.Candidate> candidates = new ArrayList<>(tracked.size());
        for (int handle : tracked) {
            SnapshotSender.Candidate candidate = source.candidate(handle);
            if (candidate != null) {
                candidates.add(candidate);
            }
        }
        long delayedBefore = sender.delayedEntries();
        byte[] message = sender.tick(serverTick, candidates);
        lastTickDelayed = sender.delayedEntries() - delayedBefore;
        lastTickBytes = (message == null ? 0 : message.length) + besideBytes;
        besideBytes = 0;
        slot = (slot + 1) % lastSecond.length;
        lastSecondBytes += lastTickBytes - lastSecond[slot];
        lastSecond[slot] = lastTickBytes;
        return message == null ? List.of() : Fragments.split(message, sequence);
    }

    /** Clôt une seconde du serveur : celle qui a ignoré des trames se dit, et compte vers l'abus. */
    private void closeSecond() {
        if (limitedThisSecond > 0) {
            abusiveSeconds++;
            journal.add(new MalformedPacketException(limitedThisSecond + " trame(s) au-delà de " + maxPacketsPerSecond
                    + " par seconde (net.max_packets_per_second, R-1690)").report("limitation"));
        } else {
            abusiveSeconds = 0;
        }
        packetsThisSecond = 0;
        carriedThisSecond = 0;
        inputsThisSecond = 0;
        limitedThisSecond = 0;
        ticksThisSecond = 0;
    }

    /** {@return vrai si le client dépasse la limite depuis {@link #ABUSE_SECONDS} secondes : à déconnecter} */
    public boolean abusive() {
        return abusiveSeconds >= ABUSE_SECONDS;
    }

    /** {@return les trames du client ignorées par la limitation entre l'avant-dernier tick et le dernier} */
    public long lastTickLimited() {
        return lastTickLimited;
    }

    /**
     * {@return les octets du snapshot et de la correction du dernier tick, et de la déformation partie depuis le snapshot
     * d'avant, en-têtes de fragments exclus}
     */
    public long lastTickBytes() {
        return lastTickBytes;
    }

    /**
     * {@return les octets de snapshot, de correction et de déformation envoyés sur les vingt derniers ticks : la consommation du
     * budget {@code net.max_bytes_per_second_per_player}}
     */
    public long bytesLastSecond() {
        return lastSecondBytes;
    }

    /** {@return les entrées que le plafond a retardées au dernier tick} */
    public long lastTickDelayed() {
        return lastTickDelayed;
    }

    /**
     * Lit une trame du client : un acquittement, des entrées, la place d'un joueur porté, ou l'azimut d'un
     * occupant debout. Ne lève jamais (R-1650) : une
     * trame fautive est ignorée et journalisée.
     *
     * @param frame trame reçue, ou {@code null} si le canal l'a écartée pour sa taille
     */
    public void onClientFrame(byte[] frame) {
        // Le genre se lit sur une trame entière : drapeaux à zéro, puis le genre. Un fragment n'en dit rien, et se compte
        // avec les acquittements.
        int kind = frame != null && frame.length > 1 && frame[0] == 0 ? frame[1] & 0xFF : -1;
        int counted = kind == MessageKinds.CARRIED || kind == MessageKinds.AZIMUTH ? ++carriedThisSecond
                : kind == MessageKinds.INPUT ? ++inputsThisSecond : ++packetsThisSecond;
        if (counted > maxPacketsPerSecond) {
            limitedThisSecond++;
            limitedSinceTick++;
            return;
        }
        try {
            if (frame == null) {
                throw new MalformedPacketException("trame de plus de " + NetProtocol.MAX_FRAME_BYTES + " octets");
            }
            byte[] message = acks.accept(frame);
            if (message == null) {
                return;
            }
            if (message.length > 0 && (message[0] & 0xFF) == MessageKinds.INPUT) {
                onInput(message);
            } else if (message.length > 0 && (message[0] & 0xFF) == MessageKinds.CARRIED) {
                carried = CarriedMessage.decode(message).place();
                carriedAge = 0;
            } else if (message.length > 0 && (message[0] & 0xFF) == MessageKinds.AZIMUTH) {
                azimuth = AzimuthMessage.decode(message);
            } else {
                AckMessage ack = AckMessage.decode(message);
                sender.onAck(ack);
                if (deform != null) {
                    deform.onDigests(ack.digests());
                }
            }
        } catch (MalformedPacketException error) {
            journal.add(error.report("acquittement"));
        }
    }

    /** ADR-158 D4 : une séquence qui ne croît pas s'ignore ; les autres attendent le tick du serveur. */
    private void onInput(byte[] message) {
        InputMessage input;
        try {
            input = InputMessage.decode(message);
        } catch (MalformedPacketException error) {
            reportInput("message d'entrées mal formé");
            return;
        }
        long sequence = Integer.toUnsignedLong(input.sequence());
        if (sequence <= lastInputSequence) {
            reportInput("séquence d'entrées qui ne croît pas");
            return;
        }
        lastInputSequence = sequence;
        inputs.add(input);
    }

    /**
     * {@return la dernière place que le joueur porté a envoyée, reçue il y a moins de {@code ticks} ticks du serveur, ou
     * {@code null}} (ADR-185 D2)
     *
     * @param ticks son âge au plus
     */
    public AssemblyState.CarriedEntity carried(int ticks) {
        return carried != null && carriedAge < ticks ? carried : null;
    }

    /** {@return le dernier azimut reçu depuis l'appel précédent, {@code null} sans, puis l'oublie (ADR-209, tranche 7)} */
    public AzimuthMessage drainAzimuth() {
        AzimuthMessage drained = azimuth;
        azimuth = null;
        return drained;
    }

    /** {@return les entrées reçues depuis l'appel précédent, à appliquer dans cet ordre, puis les oublie} */
    public List<InputMessage> drainInputs() {
        List<InputMessage> drained = List.copyOf(inputs);
        inputs.clear();
        return drained;
    }

    /**
     * Journalise une entrée refusée, une fois par cause (R-710) : un client fautif enverrait sinon une ligne
     * par tick.
     *
     * @param cause ce qui ne va pas
     */
    public void reportInput(String cause) {
        if (reportedInputs.add(cause)) {
            journal.add(new MalformedPacketException(cause).report("entrées"));
        }
    }

    /** {@return l'émetteur de ce joueur, pour ses compteurs} */
    public SnapshotSender sender() {
        return sender;
    }

    /** {@return les lignes de journal accumulées depuis le dernier appel, émetteur compris} */
    public List<String> drainJournal() {
        List<String> lines = new ArrayList<>(journal);
        journal.clear();
        lines.addAll(sender.drainJournal());
        if (deform != null) {
            lines.addAll(deform.drainJournal());
        }
        return lines;
    }
}
