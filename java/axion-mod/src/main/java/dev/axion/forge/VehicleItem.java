package dev.axion.forge;

import dev.axion.content.VehicleCatalog;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * L'objet des véhicules (CAP-111, ADR-206) : un seul objet du moteur, {@code axion:vehicle}, qui porte l'identifiant de
 * sa definition. Aucune definition n'a son entrée de registre (ADR-162 D2).
 *
 * <p>Un clic droit sur le monde pose le véhicule ({@link VehiclePlacing}). L'objet se consomme en survie, pas en
 * créatif. Une definition disparue laisse l'objet entier : il resservira si son mod revient.
 */
final class VehicleItem extends Item {

    /** La clé NBT qui porte l'identifiant de la definition. */
    static final String DEFINITION_TAG = "axion:def";

    VehicleItem(Properties properties) {
        super(properties);
    }

    /**
     * {@return une pile de l'objet d'une definition}
     *
     * @param definitionId identifiant de la definition
     */
    static ItemStack stack(String definitionId) {
        ItemStack stack = new ItemStack(AxionItems.VEHICLE.get());
        stack.getOrCreateTag().putString(DEFINITION_TAG, definitionId);
        return stack;
    }

    /**
     * {@return l'identifiant de definition que porte une pile, vide si elle n'en porte pas}
     *
     * @param stack la pile
     */
    static Optional<String> definition(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains(DEFINITION_TAG, Tag.TAG_STRING)) {
            return Optional.empty();
        }
        String id = tag.getString(DEFINITION_TAG);
        return id.isEmpty() ? Optional.empty() : Optional.of(id);
    }

    @Override
    public Component getName(ItemStack stack) {
        Optional<String> id = definition(stack);
        if (id.isEmpty()) {
            return super.getName(stack);
        }
        return VehicleCatalog.find(AxionEntities.definitions(), id.get())
                .<Component>map(entry -> Component.translatableWithFallback(entry.nameKey(), entry.fallbackName()))
                .orElseGet(() -> Component.translatable("item.axion.vehicle.unavailable", id.get()));
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> lines, TooltipFlag flag) {
        definition(stack).ifPresent(id ->
                lines.add(Component.literal(id).withStyle(ChatFormatting.DARK_GRAY)));
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        BlockHitResult hit = getPlayerPOVHitResult(level, player, ClipContext.Fluid.ANY);
        if (hit.getType() != HitResult.Type.BLOCK) {
            return InteractionResultHolder.pass(stack);
        }
        if (!(player instanceof ServerPlayer server)) {
            // Le client ne sait pas si la pose aboutira : il ne balance pas le bras, le serveur le dira.
            return InteractionResultHolder.consume(stack);
        }
        Optional<Component> refusal = VehiclePlacing.place(server.serverLevel(), server, stack, hit);
        if (refusal.isPresent()) {
            server.displayClientMessage(refusal.get().copy().withStyle(ChatFormatting.RED), true);
            return InteractionResultHolder.fail(stack);
        }
        server.awardStat(Stats.ITEM_USED.get(this));
        if (!server.getAbilities().instabuild) {
            stack.shrink(1);
        }
        return InteractionResultHolder.success(stack);
    }
}
