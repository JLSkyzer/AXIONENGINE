package dev.axion.net;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

/**
 * Le champ de déformation, chez le client (21.6, ADR-240) : ce qui est arrivé et pas encore appliqué, ce qu'il faut
 * redemander, et les empreintes à renvoyer.
 *
 * <p>Un message peut précéder ce qu'il vise : l'entité n'est pas encore là, ou sa definition n'est pas compilée. Il attend
 * alors, dans une file bornée ; au-delà, elle se vide et le client redemande le champ entier.
 *
 * <p>Logique pure, un exemplaire par connexion, thread du client.
 */
public final class DeformInbox {

    /** Octets gardés pour un engin qui n'est pas prêt, au plus. */
    static final int MAX_WAITING_BYTES = 256 * 1024;

    /** Ticks où ce qui vise un engin inconnu se garde. */
    static final int MAX_WAITING_TICKS = 200;

    /** Ticks sans rien recevoir avant d'envoyer une empreinte : le natif étale ses impacts sur quatre au plus. */
    static final int QUIET_TICKS = 5;

    /** Octets d'empreintes d'un acquittement, au plus : il tient en une trame. */
    static final int MAX_ACK_BYTES = 24_000;

    /** L'en-tête d'un bloc de {@code DEFORM_IN} : assembly, impacts, longueur. */
    private static final int BLOCK_HEADER_BYTES = 16;

    /** Un engin dont il est arrivé quelque chose. */
    private static final class Engine {
        private final List<byte[]> snapshots = new ArrayList<>();
        private final List<ImpactsMessage.Block> blocks = new ArrayList<>();
        private long bytes;
        private long since;
        private long lastGiven = Long.MIN_VALUE;
        private boolean resend;

        private boolean waits() {
            return !snapshots.isEmpty() || !blocks.isEmpty();
        }

        private void clear() {
            snapshots.clear();
            blocks.clear();
            bytes = 0;
        }
    }

    /**
     * Ce qui s'applique à ce tick : les instantanés d'abord, puis tous les impacts en un seul rejeu. Un impact que son
     * instantané compte déjà ne se rejoue pas (R-1676).
     *
     * @param snapshots les instantanés, dans leur ordre
     * @param impacts le nombre d'impacts des blocs
     * @param blocks la charge de {@code DEFORM_IN}
     * @param engines les engins que ces blocs visent
     */
    public record Batch(List<Snapshot> snapshots, int impacts, byte[] blocks, List<Integer> engines) {}

    /**
     * Un instantané à appliquer.
     *
     * @param handle identifiant réseau de l'assembly
     * @param blob l'instantané
     */
    public record Snapshot(int handle, byte[] blob) {}

    private final Map<Integer, Engine> engines = new LinkedHashMap<>();
    private final int generation;
    private int sequence;
    private int cursor;

    /**
     * @param generation la génération des handles des assemblies de ce client
     */
    public DeformInbox(int generation) {
        this.generation = generation;
    }

    private Engine engine(int handle, long tick) {
        Engine engine = engines.computeIfAbsent(handle, key -> new Engine());
        if (!engine.waits()) {
            engine.since = tick;
        }
        return engine;
    }

    /**
     * Des impacts sont arrivés.
     *
     * @param message le message
     * @param tick tick du client
     */
    public void accept(ImpactsMessage message, long tick) {
        sequence = message.sequence();
        for (ImpactsMessage.Block block : message.blocks()) {
            Engine engine = engine(block.handle(), tick);
            engine.blocks.add(block);
            grow(engine, block.bytes().length);
        }
    }

    /**
     * Un instantané est arrivé. Entier, il rend sans objet tout ce qui l'a précédé pour cet engin.
     *
     * @param message le message
     * @param tick tick du client
     */
    public void accept(DeformSnapshotMessage message, long tick) {
        sequence = message.sequence();
        Engine engine = engine(message.handle(), tick);
        if (message.whole()) {
            engine.clear();
            engine.resend = false;
        }
        engine.snapshots.add(message.blob());
        grow(engine, message.blob().length);
    }

    private static void grow(Engine engine, int bytes) {
        engine.bytes += bytes;
        if (engine.bytes > MAX_WAITING_BYTES) {
            engine.clear();
            engine.resend = true;
        }
    }

    /**
     * L'engin a quitté ce client, ou son champ vient d'être oublié.
     *
     * @param handle identifiant réseau de l'assembly
     */
    public void forget(int handle) {
        engines.remove(handle);
    }

    /**
     * Le client n'a pas pu appliquer ce qu'il a reçu d'un engin : le prochain acquittement en redemande le champ (R-1693).
     *
     * @param handle identifiant réseau de l'assembly
     */
    public void resend(int handle) {
        engines.computeIfAbsent(handle, key -> new Engine()).resend = true;
    }

    /**
     * Retire ce qui peut s'appliquer.
     *
     * @param ready vrai pour un engin dont le natif tient le champ
     * @param tick tick du client
     * @return ce qui s'applique ; vide le plus souvent
     */
    public Batch take(IntPredicate ready, long tick) {
        List<Snapshot> snapshots = new ArrayList<>();
        List<Integer> touched = new ArrayList<>();
        int impacts = 0;
        int size = 0;
        List<ImpactsMessage.Block> blocks = new ArrayList<>();
        for (Map.Entry<Integer, Engine> entry : engines.entrySet()) {
            Engine engine = entry.getValue();
            if (!engine.waits()) {
                continue;
            }
            if (!ready.test(entry.getKey())) {
                if (tick - engine.since > MAX_WAITING_TICKS) {
                    engine.clear();
                    engine.resend = true;
                }
                continue;
            }
            engine.snapshots.forEach(blob -> snapshots.add(new Snapshot(entry.getKey(), blob)));
            for (ImpactsMessage.Block block : engine.blocks) {
                blocks.add(block);
                impacts += block.impacts();
                size += BLOCK_HEADER_BYTES + aligned(block.bytes().length);
            }
            if (!engine.blocks.isEmpty()) {
                touched.add(entry.getKey());
            }
            engine.clear();
            engine.lastGiven = tick;
        }
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        for (ImpactsMessage.Block block : blocks) {
            int start = out.position();
            out.putInt(block.handle()).putInt(generation).putInt(block.impacts()).putInt(block.bytes().length);
            out.put(block.bytes());
            out.position(start + BLOCK_HEADER_BYTES + aligned(block.bytes().length));
        }
        return new Batch(snapshots, impacts, out.array(), touched);
    }

    private static int aligned(int bytes) {
        return (bytes + 7) & ~7;
    }

    /**
     * Les empreintes à renvoyer (R-1677) : {@value AckMessage#MAX_ENGINES} engins au plus par acquittement, les suivants au
     * prochain. Un engin qui a encore quelque chose à appliquer, ou qui vient de le faire, attend : son champ n'est pas
     * celui que le serveur compare.
     *
     * @param held les engins dont le natif tient le champ, les plus proches d'abord
     * @param digests les empreintes d'un engin, {@code null} si le natif les refuse
     * @param tick tick du client
     * @return ce que l'acquittement porte, ou {@code null} s'il n'y a rien à dire
     */
    public AckMessage.Digests digests(Collection<Integer> held, IntFunction<byte[]> digests, long tick) {
        List<Integer> order = List.copyOf(held);
        List<AckMessage.EngineDigests> out = new ArrayList<>();
        int bytes = 0;
        if (cursor >= order.size()) {
            cursor = 0;
        }
        int read = 0;
        while (read < order.size() && out.size() < AckMessage.MAX_ENGINES) {
            int handle = order.get((cursor + read) % order.size());
            Engine engine = engines.get(handle);
            if (engine != null && engine.resend) {
                out.add(new AckMessage.EngineDigests(handle, true, new byte[0]));
            } else if (engine == null || !engine.waits()
                    && (engine.lastGiven == Long.MIN_VALUE || tick - engine.lastGiven >= QUIET_TICKS)) {
                byte[] block = digests.apply(handle);
                if (block != null) {
                    if (bytes + block.length > MAX_ACK_BYTES && !out.isEmpty()) {
                        break;
                    }
                    bytes += block.length;
                    out.add(new AckMessage.EngineDigests(handle, false, block));
                }
            }
            read++;
        }
        cursor = order.isEmpty() ? 0 : (cursor + read) % order.size();
        return out.isEmpty() ? null : new AckMessage.Digests(sequence, out);
    }

    /** {@return vrai si ce client attend encore quelque chose de cet engin, ou l'a redemandé} */
    public boolean waits(int handle) {
        Engine engine = engines.get(handle);
        return engine != null && (engine.waits() || engine.resend);
    }

    /** {@return le numéro du dernier message de déformation reçu} */
    public int sequence() {
        return sequence;
    }
}
