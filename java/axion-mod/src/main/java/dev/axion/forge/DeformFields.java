package dev.axion.forge;

import dev.axion.bridge.BufferKinds;
import dev.axion.bridge.NativeBridge;
import dev.axion.net.DeformSync;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

/**
 * Le champ de déformation que le natif du serveur tient, lu pour les joueurs (ADR-240 D4, D6). Un engin que plusieurs joueurs
 * attendent se lit une fois par tick : {@link #begin} oublie les lectures du tick d'avant. Thread du serveur.
 */
public final class DeformFields implements DeformSync.Fields {

    private static final int GENERATION_OFFSET = 8;

    private final Map<Integer, byte[]> snapshots = new HashMap<>();
    private final Map<Integer, byte[]> digests = new HashMap<>();
    private final long[] size = new long[1];
    private byte[] scratch = new byte[1024];
    private long context;

    /**
     * Commence un tick.
     *
     * @param context le contexte natif du serveur
     */
    public void begin(long context) {
        this.context = context;
        snapshots.clear();
        digests.clear();
    }

    @Override
    public byte[] snapshot(int handle) {
        return snapshots.computeIfAbsent(handle, key -> {
            if (NativeBridge.writeDeformSnapshot(context, NativeBridge.deformAssembly(key, AssemblyRuntime.GENERATION), size)
                    != NativeBridge.OK) {
                return null;
            }
            ByteBuffer view = NativeBridge.acquire(context, BufferKinds.NET_OUT, 0);
            if (view == null) {
                return null;
            }
            view.order(ByteOrder.LITTLE_ENDIAN);
            int generation = view.getInt(GENERATION_OFFSET);
            try {
                if (size[0] < 0 || size[0] > view.capacity() - BufferKinds.HEADER_BYTES) {
                    return null;
                }
                byte[] blob = new byte[(int) size[0]];
                view.get(BufferKinds.HEADER_BYTES, blob);
                // Le natif écrit aussi l'état de dommage derrière l'instantané, pour la sauvegarde : le réseau n'en lit rien
                // (ADR-241 D4, INV-17).
                return dev.axion.persist.FieldBlob.split(blob).snapshot();
            } finally {
                NativeBridge.release(context, BufferKinds.NET_OUT, generation);
            }
        });
    }

    @Override
    public byte[] digests(int handle) {
        return digests.computeIfAbsent(handle, key -> {
            byte[] block = digests(context, key, AssemblyRuntime.GENERATION, scratch);
            if (block != null && block.length > scratch.length) {
                scratch = new byte[block.length];
            }
            return block;
        });
    }

    /**
     * {@return les empreintes datées d'une assembly, {@code null} si le natif ne tient pas son champ}
     *
     * @param context le contexte natif
     * @param index index du handle
     * @param generation génération du handle
     * @param scratch un tableau de travail
     */
    public static byte[] digests(long context, int index, int generation, byte[] scratch) {
        long assembly = NativeBridge.deformAssembly(index, generation);
        int length = NativeBridge.digestDeformation(context, assembly, scratch);
        if (length < 0) {
            return null;
        }
        if (length <= scratch.length) {
            return java.util.Arrays.copyOf(scratch, length);
        }
        byte[] exact = new byte[length];
        return NativeBridge.digestDeformation(context, assembly, exact) == length ? exact : null;
    }
}
