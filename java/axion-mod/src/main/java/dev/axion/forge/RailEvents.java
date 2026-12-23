package dev.axion.forge;

import dev.axion.physics.BogieReport;
import java.util.List;

/**
 * Ce que les bogies d'un véhicule sur rails vivent, dit aux écouteurs des mods (ADR-218 D10, CAP-19) : en comparant le
 * rapport du natif d'un tick à celui du précédent. Au serveur, sur le thread autoritatif.
 */
final class RailEvents {

    private RailEvents() {}

    /**
     * Dit aux écouteurs ce qui a changé d'un tick au suivant pour un bogie.
     *
     * @param assembly le véhicule
     * @param before le rapport précédent, {@code null} au premier tick
     * @param after le rapport de ce tick
     */
    static void tell(AxionEntity assembly, BogieReport before, BogieReport after) {
        var listeners = ContentListeners.railListeners();
        if (listeners.isEmpty() || assembly.isRemoved()) {
            return;
        }
        boolean placed = after.onTrack() && (before == null || !before.onTrack());
        boolean derailed = after.derailed() && (before == null || !before.derailed());
        int was = before == null ? 0 : before.section();
        int is = after.section();
        if (!placed && !derailed && was == is) {
            return;
        }
        List<String> names = assembly.bogieNames();
        if (after.index() >= names.size()) {
            return;
        }
        String bogie = names.get(after.index());
        dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(assembly);
        if (placed) {
            ContentListeners.notify(listeners, listener -> listener.placed(view, bogie), "la pose d'un bogie");
        }
        if (derailed) {
            ContentListeners.notify(listeners, listener -> listener.derailed(view, bogie), "le déraillement d'un bogie");
        }
        if (was != is) {
            if (was != 0) {
                String kind = dev.axion.definition.ModelRails.KINDS.get(was - 1);
                ContentListeners.notify(listeners, listener -> listener.sectionLeft(view, bogie, kind),
                        "la sortie d'une section de voie");
            }
            if (is != 0) {
                String kind = dev.axion.definition.ModelRails.KINDS.get(is - 1);
                ContentListeners.notify(listeners, listener -> listener.sectionEntered(view, bogie, kind),
                        "l'entrée dans une section de voie");
            }
        }
    }
}
