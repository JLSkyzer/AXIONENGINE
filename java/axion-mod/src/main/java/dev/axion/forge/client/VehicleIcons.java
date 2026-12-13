package dev.axion.forge.client;

import dev.axion.AxionMod;
import dev.axion.content.VehicleCatalog;
import dev.axion.forge.AxionItems;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.model.BakedModelWrapper;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * L'icône de chaque véhicule (CAP-111, ADR-206 D3). Un mod pose un modèle d'objet ordinaire sous
 * {@code assets/<ns>/models/axion_icon/<chemin>.json} et sa definition le nomme ({@code item.icon}) ; le modèle de
 * {@code axion:vehicle} le choisit pile par pile. Sans icône, ou si son modèle manque, c'est celle d'AXION.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class VehicleIcons {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION");

    private static final String MODELS = "models/";
    private static final String JSON = ".json";

    /** Les icônes dont le modèle manque, signalées une fois par chargement de ressources. */
    private static final Set<String> MISSING = new HashSet<>();

    private VehicleIcons() {}

    /** Déclare les modèles d'icône de tous les packs : aucun modèle d'objet ne les référence, rien ne les lirait. */
    @SubscribeEvent
    public static void declareIconModels(ModelEvent.RegisterAdditional event) {
        MISSING.clear();
        Minecraft.getInstance().getResourceManager()
                .listResources(MODELS + VehicleCatalog.ICON_FOLDER, location -> location.getPath().endsWith(JSON))
                .keySet()
                .forEach(location -> event.register(new ResourceLocation(location.getNamespace(),
                        location.getPath().substring(MODELS.length(), location.getPath().length() - JSON.length()))));
    }

    /** Fait choisir son icône au modèle de l'objet des véhicules. */
    @SubscribeEvent
    public static void chooseIconPerStack(ModelEvent.ModifyBakingResult event) {
        event.getModels().computeIfPresent(
                new ModelResourceLocation(AxionMod.MODID, "vehicle", "inventory"),
                (location, model) -> new PerStack(model));
    }

    /** Le modèle de l'objet : lui-même, sauf pour une pile dont la definition donne une icône. */
    private static final class PerStack extends BakedModelWrapper<BakedModel> {

        private final ItemOverrides overrides = new ItemOverrides() {
            @Override
            public BakedModel resolve(BakedModel model, ItemStack stack, ClientLevel level, LivingEntity entity,
                    int seed) {
                return icon(stack).orElse(originalModel);
            }
        };

        PerStack(BakedModel model) {
            super(model);
        }

        @Override
        public ItemOverrides getOverrides() {
            return overrides;
        }
    }

    /** {@return le modèle d'icône d'une pile, vide si elle n'en a pas ou s'il manque} */
    private static Optional<BakedModel> icon(ItemStack stack) {
        Optional<String> icon = AxionItems.vehicle(stack).flatMap(VehicleCatalog.Entry::icon);
        if (icon.isEmpty()) {
            return Optional.empty();
        }
        ResourceLocation location = ResourceLocation.tryParse(VehicleCatalog.iconModel(icon.get()));
        ModelManager models = Minecraft.getInstance().getModelManager();
        BakedModel model = location == null ? models.getMissingModel() : models.getModel(location);
        if (model == models.getMissingModel()) {
            if (MISSING.add(icon.get())) {
                LOGGER.warn("AXION : icône de véhicule « {} » absente : attendue sous assets/<ns>/models/{}/",
                        icon.get(), VehicleCatalog.ICON_FOLDER);
            }
            return Optional.empty();
        }
        return Optional.of(model);
    }
}
