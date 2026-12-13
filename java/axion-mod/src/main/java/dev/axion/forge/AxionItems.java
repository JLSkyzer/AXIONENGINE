package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.content.VehicleCatalog;
import java.util.Optional;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * L'objet des véhicules et l'onglet créatif qui les montre (CAP-111, ADR-206) : un de chaque, quel que soit le nombre
 * de definitions. L'onglet se remplit avec les véhicules chargés ; Minecraft ne montre pas un onglet vide.
 */
public final class AxionItems {

    private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, AxionMod.MODID);

    private static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, AxionMod.MODID);

    /** {@code axion:vehicle}. */
    public static final RegistryObject<Item> VEHICLE =
            ITEMS.register("vehicle", () -> new VehicleItem(new Item.Properties().stacksTo(1)));

    /** L'onglet {@code axion:vehicles}. */
    public static final RegistryObject<CreativeModeTab> VEHICLES = TABS.register("vehicles", () -> CreativeModeTab
            .builder()
            .title(Component.translatable("itemGroup.axion.vehicles"))
            .icon(() -> new ItemStack(VEHICLE.get()))
            .displayItems((parameters, output) ->
                    catalog().entries().forEach(entry -> output.accept(VehicleItem.stack(entry.id()))))
            .build());

    private AxionItems() {}

    /** {@return les véhicules chargés de ce côté : chez le client d'un serveur dédié, ceux que le serveur a envoyés} */
    public static VehicleCatalog catalog() {
        return VehicleCatalog.of(AxionEntities.definitions());
    }

    /**
     * {@return le véhicule d'une pile, vide si elle n'en porte pas ou si sa definition est absente}
     *
     * @param stack la pile
     */
    public static Optional<VehicleCatalog.Entry> vehicle(ItemStack stack) {
        return VehicleItem.definition(stack)
                .flatMap(id -> VehicleCatalog.find(AxionEntities.definitions(), id));
    }

    static void register(IEventBus modBus) {
        ITEMS.register(modBus);
        TABS.register(modBus);
    }
}
