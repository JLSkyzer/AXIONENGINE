package dev.axion.forge;

import dev.axion.diag.CallerMods;
import java.util.Optional;
import net.minecraftforge.fml.ModList;

/**
 * Le mod qui appelle l'API d'AXION, lu sur la pile (ADR-190, axe Propriété ; CAP-39). Un appel parti du code qu'un
 * Mixin a posé dans le jeu se compte au premier mod plus bas dans la pile, ou à aucun.
 */
final class CallingMod {

    /** L'appelant est près du haut de la pile ; sans mod, la recherche s'arrête là plutôt qu'au fond. */
    private static final int FRAMES = 32;

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private CallingMod() {}

    /** {@return le mod appelant, vide s'il n'y en a aucun dans la pile} */
    static Optional<String> id() {
        return WALKER.walk(frames -> CallerMods.first(
                frames.limit(FRAMES).map(frame -> frame.getDeclaringClass().getModule().getName()),
                name -> ModList.get().isLoaded(name)));
    }

    /** {@return la cause sous laquelle ce mod cache et montre un node sans la nommer : {@code <modId>:api}} */
    static String cause() {
        return id().map(mod -> mod + ":api").orElse(dev.axion.entity.NodeCauses.API);
    }
}
