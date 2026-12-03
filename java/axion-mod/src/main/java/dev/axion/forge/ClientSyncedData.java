package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.net.CustomDataMessage;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.Minecraft;

/**
 * Les données de mods arrivées chez le client (ADR-190 D3), posées sur leurs assemblies sur son thread principal : ce
 * qui change quelque chose est dit à l'écouteur du mod de l'espace de noms. Une entrée dont l'entité n'est plus là est
 * ignorée : le serveur la renverra à qui la suivra de nouveau.
 */
public final class ClientSyncedData {

    private ClientSyncedData() {}

    /**
     * Pose les données d'un message, dans leur ordre.
     *
     * @param entries les entrées
     */
    public static void apply(List<CustomDataMessage.Entry> entries) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        for (CustomDataMessage.Entry entry : entries) {
            if (!(minecraft.level.getEntity(entry.entity()) instanceof AxionEntity assembly)
                    || !assembly.receiveCustomData(entry.namespace(), entry.data())) {
                continue;
            }
            Assembly view = AxionApi.get().assemblies().byEntity(assembly).orElseThrow();
            ContentListeners.notifyClient(
                    ContentListeners.syncedDataListeners().stream()
                            .filter(listener -> listener.modId().equals(entry.namespace()))
                            .toList(),
                    listener -> listener.changed(view,
                            Optional.ofNullable(entry.data()).map(byte[]::clone)),
                    "les données de " + entry.namespace());
        }
    }
}
