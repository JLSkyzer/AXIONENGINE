package dev.axion.physics;

import dev.axion.bridge.NativeBridge;
import dev.axion.entity.FollowBlock;

/**
 * Relit du natif ce que la tôle d'une assembly emporte (CAP-124, ADR-242 D4) : une traversée de la frontière, qui ne rend que
 * l'en-tête quand rien n'a changé depuis la version connue. Le serveur et le client en ont chacun un ; un seul fil à la fois.
 */
public final class FollowReader implements FollowSource {

    private final long context;
    /** Réutilisé à chaque lecture : le plus grand bloc que le natif écrive. */
    private final byte[] scratch = new byte[FollowBlock.MAX_BYTES];

    /**
     * @param context le contexte natif
     */
    public FollowReader(long context) {
        this.context = context;
    }

    @Override
    public FollowBlock read(int index, int generation, int since) {
        int length = NativeBridge.readFollow(context, NativeBridge.deformAssembly(index, generation), since, scratch);
        return length < 0 || length > scratch.length ? null : FollowBlock.decode(scratch, length);
    }
}
