package dev.axion.net;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeSet;
import java.util.function.IntToDoubleFunction;

/**
 * Le champ de déformation, vers un joueur (21.6, ADR-240) : les impacts du tick, les instantanés qu'il lui faut, et la
 * comparaison de ses empreintes à celles du serveur.
 *
 * <p>Un engin est, pour ce joueur, dans un de ces états :
 *
 * <ul>
 *   <li><strong>dû en entier</strong> : à l'arrivée, après une réparation, à la demande du client. Aucun impact ne part ;
 *       l'instantané les contiendra (R-1672) ;
 *   <li><strong>des régions dues</strong> : leur instantané les remettra d'accord ; leurs impacts ne partent plus ;
 *   <li><strong>à jour</strong> : ses impacts partent au tick même.
 * </ul>
 *
 * <p>Rien de ce qui est retenu — par le plafond, par le débit, par la distance — ne se perd : cela reste dû (R-1664).
 *
 * <p>Logique pure, un exemplaire par joueur, thread du serveur.
 */
public final class DeformSync {

    /** Ticks qu'un impact attend, au plus : au-delà, un instantané le remplace (R-1673). */
    static final int MAX_WAIT_TICKS = 10;

    /** Paquets pleins qu'un engin peut avoir en attente, au plus. */
    static final int MAX_WAIT_PACKETS = 4;

    /** Un engin servi il y a moins de ces ticks passe après ceux qui attendent encore : un voisin martelé ne les affame pas. */
    static final int SERVED_RECENTLY_TICKS = SnapshotSender.TICKS_PER_SECOND;

    /** La part du débit d'une seconde qu'un instantané laisse aux snapshots et aux impacts : un dixième (D11). */
    static final int RESERVE_TICKS = SnapshotSender.TICKS_PER_SECOND / 10;

    /**
     * Les réglages de {@code axion-common.toml}.
     *
     * @param impactsPerPacket {@code net.max_impacts_per_packet} ; 0 : tout passe par instantané
     * @param snapshotsPerSecond {@code net.max_deform_snapshots_per_second}
     * @param fallbackSnapshotsPerSecond {@code net.max_deform_snapshots_per_second_fallback}
     * @param divergenceTolerance {@code net.divergence_tolerance}
     * @param digestIntervalTicks {@code net.digest_interval_ticks} ; 0 : aucune vérification
     */
    public record Settings(int impactsPerPacket, int snapshotsPerSecond, int fallbackSnapshotsPerSecond,
            int divergenceTolerance, int digestIntervalTicks) {}

    /** Le champ que le serveur tient. Un même engin peut être lu pour plusieurs joueurs au même tick. */
    public interface Fields {

        /** {@return l'instantané entier de cet engin ({@link DeformBlob}), {@code null} s'il ne se déforme pas} */
        byte[] snapshot(int handle);

        /** {@return ses empreintes ({@link DeformDigests}), {@code null} s'il ne se déforme pas} */
        byte[] digests(int handle);
    }

    /** Le débit du joueur (21.10). */
    public interface Budget {

        /** {@return vrai si ces octets partent ; ils sont alors prélevés} */
        boolean spend(int bytes);

        /** {@return les octets qu'il reste, une fois ce nombre de ticks de débit mis de côté} */
        double margin(int reservedTicks);
    }

    /**
     * Les impacts d'une région d'un engin, tels que le natif les a écrits.
     *
     * @param region son rang dans la definition
     * @param impacts leur nombre
     * @param bytes le bloc, partagé entre les joueurs, jamais modifié
     */
    public record Block(int region, int impacts, byte[] bytes) {}

    /** Ce que ce joueur a reçu et ce que ses empreintes ont dit, depuis sa connexion. */
    public static final class Counters {
        private long impacts;
        private long snapshots;
        private long bytes;
        private long compared;
        private long divergences;
        private long resends;

        /** {@return les impacts partis} */
        public long impacts() {
            return impacts;
        }

        /** {@return les instantanés partis} */
        public long snapshots() {
            return snapshots;
        }

        /** {@return les octets de déformation partis} */
        public long bytes() {
            return bytes;
        }

        /** {@return les engins dont les empreintes se sont comparées} */
        public long compared() {
            return compared;
        }

        /** {@return les régions différentes au même impact} */
        public long divergences() {
            return divergences;
        }

        /** {@return les renvois qu'une empreinte manquante ou le client ont demandés} */
        public long resends() {
            return resends;
        }
    }

    private record Waiting(Block block, long since) {}

    /** Un engin que ce joueur suit. */
    private static final class Field {
        private ReplicationMode mode;
        private boolean whole = true;
        /** Le client a pu recevoir un champ : un engin redevenu droit doit alors se dire. */
        private boolean given;
        private final TreeSet<Integer> dirty = new TreeSet<>();
        private final ArrayDeque<Waiting> waiting = new ArrayDeque<>();
        private int waitingImpacts;
        private int lastSent;
        private boolean served;
        private long servedAt;
        private boolean resent;
        private long resentAt;
        private int divergences;

        private Field(ReplicationMode mode) {
            this.mode = mode;
        }

        private void oweWhole() {
            whole = true;
            dirty.clear();
            waiting.clear();
            waitingImpacts = 0;
        }

        /** Les impacts en attente sont remplacés par l'instantané de leurs régions. */
        private void replaceWaiting() {
            waiting.forEach(held -> dirty.add(held.block().region()));
            waiting.clear();
            waitingImpacts = 0;
        }

        private boolean due() {
            return whole || !dirty.isEmpty();
        }
    }

    private final Settings settings;
    private final ReplicationMode mode;
    private final String profiles;
    private final Map<Integer, Field> fields = new LinkedHashMap<>();
    private final Map<Integer, AckMessage.Digests> acks = new LinkedHashMap<>();
    private final Counters counters = new Counters();
    private final List<String> journal = new ArrayList<>();
    private int sequence;

    /** Instantanés que le plafond permet, en vingtièmes ; compté en entiers, seize par seconde font seize. */
    private long credit = SnapshotSender.TICKS_PER_SECOND;

    private long lastTick = Long.MIN_VALUE;

    /**
     * @param settings les réglages du serveur
     * @param mode le mode négocié avec ce client (5.12bis)
     * @param profiles les empreintes déterministes des deux extrémités, pour le journal d'une divergence
     */
    public DeformSync(Settings settings, ReplicationMode mode, String profiles) {
        this.settings = settings;
        this.mode = mode;
        this.profiles = profiles;
    }

    /** Le joueur commence à suivre un engin : il lui doit son champ en entier. */
    void track(int handle) {
        fields.put(handle, new Field(mode));
        acks.remove(handle);
    }

    /** Le joueur ne suit plus un engin : son client a oublié son champ. */
    void untrack(int handle) {
        fields.remove(handle);
        acks.remove(handle);
    }

    /**
     * Le champ d'un engin a changé autrement que par des impacts : réparé, relu, refait sur une autre definition (D3).
     *
     * @param handle identifiant réseau de l'assembly
     */
    public void changed(int handle) {
        Field field = fields.get(handle);
        if (field != null) {
            field.oweWhole();
        }
    }

    /**
     * Pose les impacts qu'un engin vient de prendre. À appeler avant {@link #messages}.
     *
     * @param tick tick du serveur
     * @param handle identifiant réseau de l'assembly
     * @param blocks ses blocs, un par région, dans l'ordre du natif
     */
    public void impacts(long tick, int handle, Collection<Block> blocks) {
        Field field = fields.get(handle);
        if (field == null || field.whole) {
            return;
        }
        for (Block block : blocks) {
            if (field.mode == ReplicationMode.SNAPSHOT || settings.impactsPerPacket() == 0
                    || field.dirty.contains(block.region())) {
                field.dirty.add(block.region());
            } else {
                field.waiting.add(new Waiting(block, tick));
                field.waitingImpacts += block.impacts();
            }
        }
    }

    /**
     * Le client a envoyé ses empreintes : elles se comparent au tick suivant, une fois ses impacts posés.
     *
     * @param digests ce qu'il a dit
     */
    void onDigests(AckMessage.Digests digests) {
        if (digests.sequence() > sequence) {
            journal.add(new MalformedPacketException("empreintes du message de déformation " + digests.sequence()
                    + ", le dernier envoyé est " + sequence).report("empreintes"));
            return;
        }
        for (AckMessage.EngineDigests engine : digests.engines()) {
            if (fields.containsKey(engine.handle())) {
                acks.put(engine.handle(), new AckMessage.Digests(digests.sequence(), List.of(engine)));
            }
        }
    }

    /**
     * Les messages de déformation de ce tick : un d'impacts au plus, puis les instantanés que le plafond et le débit
     * permettent.
     *
     * @param tick tick du serveur
     * @param distance la distance d'un engin au joueur ; {@code NaN} s'il ne peut rien recevoir d'ici là (hors du rayon)
     * @param source le champ du serveur
     * @param budget le débit du joueur
     * @return les messages, dans l'ordre où ils partent
     */
    public List<byte[]> messages(long tick, IntToDoubleFunction distance, Fields source, Budget budget) {
        compare(tick, source);
        List<byte[]> out = new ArrayList<>();
        if (fields.isEmpty()) {
            return out;
        }
        Map<Integer, Double> far = new HashMap<>();
        for (Map.Entry<Integer, Field> entry : fields.entrySet()) {
            if (entry.getValue().due() || !entry.getValue().waiting.isEmpty()) {
                far.put(entry.getKey(), distance.applyAsDouble(entry.getKey()));
            }
        }
        byte[] impacts = impacts(far, budget);
        if (impacts != null) {
            out.add(impacts);
        }
        for (Field field : fields.values()) {
            Waiting oldest = field.waiting.peek();
            if (oldest != null && (tick - oldest.since() >= MAX_WAIT_TICKS
                    || field.waitingImpacts > (long) MAX_WAIT_PACKETS * settings.impactsPerPacket())) {
                field.replaceWaiting();
            }
        }
        snapshots(tick, far, source, budget, out);
        return out;
    }

    /** L'ordre du service : les plus proches d'abord ; à distance égale, le plus petit identifiant. */
    private static Comparator<Integer> nearest(Map<Integer, Double> far) {
        return Comparator.<Integer>comparingDouble(far::get).thenComparingInt(handle -> handle);
    }

    private byte[] impacts(Map<Integer, Double> far, Budget budget) {
        List<Integer> order = new ArrayList<>();
        far.forEach((handle, distance) -> {
            if (!distance.isNaN() && !fields.get(handle).waiting.isEmpty()) {
                order.add(handle);
            }
        });
        order.sort(nearest(far));
        List<ImpactsMessage.Block> blocks = new ArrayList<>();
        Map<Integer, Integer> taken = new LinkedHashMap<>();
        int count = 0;
        fill:
        for (int handle : order) {
            for (Waiting held : fields.get(handle).waiting) {
                int next = count + held.block().impacts();
                // Un bloc ne se coupe pas : le premier part même s'il dépasse.
                if (!blocks.isEmpty() && next > settings.impactsPerPacket()) {
                    break fill;
                }
                count = next;
                blocks.add(new ImpactsMessage.Block(handle, held.block().impacts(), held.block().bytes()));
                taken.merge(handle, 1, Integer::sum);
            }
        }
        if (blocks.isEmpty()) {
            return null;
        }
        byte[] message = new ImpactsMessage(sequence + 1, blocks).encode();
        if (!budget.spend(message.length)) {
            return null;
        }
        sequence++;
        counters.impacts += count;
        counters.bytes += message.length;
        taken.forEach((handle, sent) -> {
            Field field = fields.get(handle);
            for (int i = 0; i < sent; i++) {
                field.waitingImpacts -= field.waiting.remove().block().impacts();
            }
            field.lastSent = sequence;
            field.given = true;
        });
        return message;
    }

    private void snapshots(long tick, Map<Integer, Double> far, Fields source, Budget budget, List<byte[]> out) {
        boolean fallback = mode == ReplicationMode.SNAPSHOT
                || fields.values().stream().anyMatch(field -> field.mode == ReplicationMode.SNAPSHOT);
        long cost = SnapshotSender.TICKS_PER_SECOND;
        long perTick = fallback ? settings.fallbackSnapshotsPerSecond() : settings.snapshotsPerSecond();
        long elapsed = lastTick == Long.MIN_VALUE ? 0 : Math.max(0, Math.min(cost, tick - lastTick));
        lastTick = tick;
        // Le crédit ne s'accumule pas : quarante épaves à l'arrivée s'étalent, elles ne partent pas d'un coup (D5).
        credit = Math.min(Math.max(cost, perTick) + perTick % cost, credit + perTick * elapsed);
        List<Integer> order = new ArrayList<>();
        far.forEach((handle, distance) -> {
            if (!distance.isNaN() && fields.get(handle).due()) {
                order.add(handle);
            }
        });
        order.sort(Comparator.<Integer, Boolean>comparing(handle -> {
            Field field = fields.get(handle);
            return field.served && tick - field.servedAt < SERVED_RECENTLY_TICKS;
        }).thenComparing(nearest(far)));
        for (int handle : order) {
            if (credit < cost || budget.margin(RESERVE_TICKS) <= 0) {
                return;
            }
            Field field = fields.get(handle);
            byte[] message = snapshot(handle, field, source, budget);
            if (message == null) {
                continue;
            }
            credit -= cost;
            field.served = true;
            field.servedAt = tick;
            out.add(message);
        }
    }

    /** {@return l'instantané d'un engin, ou ce que le débit en laisse passer ; {@code null} s'il n'a plus rien à dire} */
    private byte[] snapshot(int handle, Field field, Fields source, Budget budget) {
        byte[] blob = source.snapshot(handle);
        List<DeformBlob.Slice> all;
        try {
            all = blob == null ? null : DeformBlob.regions(blob);
        } catch (MalformedPacketException unreadable) {
            journal.add("instantané de l'assembly " + handle + " illisible au sortir du natif : " + unreadable.getMessage());
            all = null;
        }
        if (all == null) {
            field.whole = false;
            field.dirty.clear();
            return null;
        }
        List<DeformBlob.Slice> wanted = all;
        if (!field.whole) {
            wanted = all.stream().filter(slice -> field.dirty.contains(slice.region())).toList();
            if (wanted.size() < field.dirty.size()) {
                // Une région due est redevenue nulle : seul un instantané entier peut le dire.
                field.oweWhole();
                wanted = all;
            }
        }
        boolean whole = field.whole;
        if (whole && all.isEmpty() && !field.given) {
            // Un engin que rien n'a déformé, chez un client qui le tient droit.
            field.whole = false;
            return null;
        }
        double room = budget.margin(RESERVE_TICKS);
        int kept = 0;
        long bytes = 16;
        while (kept < wanted.size() && (kept == 0 || bytes + wanted.get(kept).length() <= room)) {
            bytes += wanted.get(kept).length();
            kept++;
        }
        List<DeformBlob.Slice> sent = wanted.subList(0, kept);
        byte[] message = new DeformSnapshotMessage(sequence + 1, handle, DeformBlob.pick(blob, whole, sent)).encode();
        if (!budget.spend(message.length)) {
            return null;
        }
        sequence++;
        field.lastSent = sequence;
        field.given = true;
        field.whole = false;
        if (whole) {
            wanted.subList(kept, wanted.size()).forEach(slice -> field.dirty.add(slice.region()));
        } else {
            sent.forEach(slice -> field.dirty.remove(slice.region()));
        }
        counters.snapshots++;
        counters.bytes += message.length;
        return message;
    }

    /** Compare les empreintes reçues à celles du serveur, là où les deux champs doivent être égaux (D6). */
    private void compare(long tick, Fields source) {
        for (Map.Entry<Integer, AckMessage.Digests> ack : acks.entrySet()) {
            int handle = ack.getKey();
            Field field = fields.get(handle);
            AckMessage.EngineDigests engine = ack.getValue().engines().get(0);
            if (engine.resend()) {
                if (!field.whole && (!field.resent
                        || tick - field.resentAt >= Math.max(SERVED_RECENTLY_TICKS, settings.digestIntervalTicks()))) {
                    field.resent = true;
                    field.resentAt = tick;
                    field.oweWhole();
                    field.given = true;
                    counters.resends++;
                }
                continue;
            }
            if (field.due() || !field.waiting.isEmpty() || field.lastSent > ack.getValue().sequence()) {
                continue;
            }
            byte[] mine = source.digests(handle);
            if (mine == null) {
                continue;
            }
            counters.compared++;
            if (!Arrays.equals(mine, engine.digests())) {
                judge(handle, field, mine, engine.digests());
            }
        }
        acks.clear();
    }

    private void judge(int handle, Field field, byte[] mine, byte[] theirs) {
        SortedMap<Integer, DeformDigests.Digest> server;
        SortedMap<Integer, DeformDigests.Digest> client;
        try {
            server = DeformDigests.read(mine);
            client = DeformDigests.read(theirs);
        } catch (MalformedPacketException unreadable) {
            // Celles du client se sont lues à l'arrivée : ce sont les nôtres, et rien ne se conclut.
            journal.add("empreintes de l'assembly " + handle + " illisibles : " + unreadable.getMessage());
            return;
        }
        boolean missing = false;
        for (Map.Entry<Integer, DeformDigests.Digest> region : server.entrySet()) {
            DeformDigests.Digest other = client.get(region.getKey());
            if (region.getValue().equals(other)) {
                continue;
            }
            field.dirty.add(region.getKey());
            if (other == null || other.lastSeq() != region.getValue().lastSeq()) {
                missing = true;
                continue;
            }
            counters.divergences++;
            field.divergences++;
            journal.add("divergence de déformation : assembly " + handle + ", région " + region.getKey() + ", impact "
                    + other.lastSeq() + " ; " + profiles + " ; région renvoyée");
            if (field.mode == ReplicationMode.RECONSTRUCT && field.divergences >= settings.divergenceTolerance()) {
                field.mode = ReplicationMode.SNAPSHOT;
                journal.add("assembly " + handle + " : " + field.divergences + " divergences, réplication par instantanés"
                        + " (net.divergence_tolerance)");
            }
        }
        if (!server.keySet().containsAll(client.keySet())) {
            // Le client tient une région que le serveur a remise à plat : seul un instantané entier l'efface.
            missing = true;
            field.oweWhole();
        }
        if (missing) {
            counters.resends++;
        }
    }

    /** {@return le mode de réplication d'un engin vers ce joueur, {@code null} s'il ne le suit pas} */
    public ReplicationMode modeOf(int handle) {
        Field field = fields.get(handle);
        return field == null ? null : field.mode;
    }

    /** {@return les engins dont ce joueur attend encore le champ, en entier ou en partie} */
    public int pending() {
        int count = 0;
        for (Field field : fields.values()) {
            count += field.due() || !field.waiting.isEmpty() ? 1 : 0;
        }
        return count;
    }

    /** {@return le numéro du dernier message de déformation envoyé, 0 avant le premier} */
    public int sequence() {
        return sequence;
    }

    /** {@return ce que ce joueur a reçu} */
    public Counters counters() {
        return counters;
    }

    /** {@return les lignes de journal accumulées depuis le dernier appel} */
    public List<String> drainJournal() {
        List<String> lines = List.copyOf(journal);
        journal.clear();
        return lines;
    }
}
