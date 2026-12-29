package dev.axion.persist;

import dev.axion.bridge.BufferKinds;
import dev.axion.bridge.NativeBridge;
import dev.axion.net.NativeNetCompression;
import java.nio.ByteBuffer;

/**
 * L'instantané du champ de déformation et de l'état de dommage, par le tampon {@code NET_OUT} (22.3, ADR-241) : ce que la
 * sauvegarde d'une assembly écrit et relit. La séquence acquérir, appeler, lire, relâcher se fait sous le verrou du tampon,
 * que la compression réseau prend aussi.
 */
public final class NativeFieldIo {

    /** Position de la génération dans l'en-tête d'un tampon (R-271). */
    private static final int GENERATION_OFFSET = 8;

    private final long context;

    /**
     * @param context jeton de contexte natif
     */
    public NativeFieldIo(long context) {
        this.context = context;
    }

    /**
     * Lit l'instantané d'une assembly. Le natif vide d'abord ce que ses files attendent, puis écrit.
     *
     * @param index rang du handle
     * @param generation génération du handle
     * @return ce que le natif a écrit ; {@code null} s'il n'y a ni champ ni dommage, ou si l'assembly n'a pas encore de corps
     */
    public byte[] write(int index, int generation) {
        synchronized (NativeNetCompression.bufferLock()) {
            long[] size = new long[1];
            int code = NativeBridge.writeDeformSnapshot(context, NativeBridge.deformAssembly(index, generation), size);
            if (code != NativeBridge.OK) {
                return null;
            }
            ByteBuffer buffer = NativeBridge.acquire(context, BufferKinds.NET_OUT, 0);
            if (buffer == null) {
                return null;
            }
            int generationOfBuffer = buffer.getInt(GENERATION_OFFSET);
            try {
                if (size[0] < 0 || size[0] > buffer.capacity() - BufferKinds.HEADER_BYTES) {
                    return null;
                }
                byte[] out = new byte[(int) size[0]];
                buffer.position(BufferKinds.HEADER_BYTES);
                buffer.get(out);
                return out;
            } finally {
                NativeBridge.release(context, BufferKinds.NET_OUT, generationOfBuffer);
            }
        }
    }

    /**
     * Rend à une assembly le champ et l'état de dommage d'une sauvegarde.
     *
     * @param index rang du handle
     * @param generation génération du handle
     * @param blob l'instantané et sa section de parts
     * @return {@link NativeBridge#OK}, ou le code du natif ; refusé, il ne change rien
     */
    public int apply(int index, int generation, byte[] blob) {
        return NativeBridge.applyDeformSnapshot(context, NativeBridge.deformAssembly(index, generation), blob);
    }

    /** {@return le dernier message du natif : le rapport d'une relecture qui n'était pas exacte, ou la cause d'un refus} */
    public String message() {
        return NativeBridge.lastErrorMessage(context);
    }
}
