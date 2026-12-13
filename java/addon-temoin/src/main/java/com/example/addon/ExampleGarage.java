package com.example.addon;

import dev.axion.api.AxionApi;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;

/**
 * This mod's own creative tab, holding its own vehicles. AXION already lists every loaded vehicle in its "AXION
 * vehicles" tab; a mod that wants them together with its other items asks the API for their stacks. No item is
 * registered here: AXION's one item carries the definition id.
 */
public final class ExampleGarage {

    private static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, ExampleAddon.MOD_ID);

    private ExampleGarage() {}

    // --8<-- [start:tab]
    static void register(IEventBus modBus) {
        TABS.register("garage", () -> CreativeModeTab.builder()
                .title(Component.translatable("itemGroup.example_addon.garage"))
                .icon(() -> vehicles().stream().findFirst().orElseGet(() -> new ItemStack(Items.MINECART)))
                .displayItems((parameters, output) -> vehicles().forEach(output::accept))
                .build());
        TABS.register(modBus);
    }

    /** The stacks of this mod's vehicles. The tab is rebuilt whenever the loaded vehicles change. */
    static List<ItemStack> vehicles() {
        AxionApi api = AxionApi.get();
        return api.content().definitions().stream()
                .filter(id -> id.startsWith(ExampleAddon.MOD_ID + ":"))
                .sorted()
                .map(api::vehicleItem)
                .flatMap(Optional::stream)
                .toList();
    }
    // --8<-- [end:tab]
}
