package dev.axion.forge;

import dev.axion.asset.AssetRegistry;
import dev.axion.asset.ModelBounds;
import dev.axion.asset.ModelBoundsCache;
import dev.axion.asset.NativeAssetLoader;
import dev.axion.definition.AssemblyKind;
import dev.axion.definition.Definition;
import dev.axion.entity.VehiclePlacement;
import dev.axion.lifecycle.AxionRuntime;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * La pose d'un véhicule avec son objet (CAP-111, ADR-206 D5 et D6), sur le serveur. Chaque refus se dit au joueur et ne
 * consomme rien.
 */
final class VehiclePlacing {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION");

    /** La boîte de chaque modèle déjà posé, par contenu compilé. */
    private static final ModelBoundsCache BOUNDS = new ModelBoundsCache();

    private static final String REFUSAL = "axion.vehicle_item.";

    private VehiclePlacing() {}

    /**
     * Pose le véhicule d'une pile contre la face visée.
     *
     * @return le motif du refus, vide si le véhicule est posé
     */
    static Optional<Component> place(ServerLevel level, ServerPlayer player, ItemStack stack, BlockHitResult hit) {
        AxionRuntime runtime = RuntimeAccess.get();
        // Sans moteur, le plafond ne se lit pas ; la pose le refuse avant d'en avoir besoin.
        long limit = runtime == null || runtime.outcome() == null ? 0 : AssemblyCeiling.limit(runtime);
        return place(level, player, stack, hit, limit);
    }

    /**
     * La même pose sous un plafond d'assemblies par dimension donné.
     *
     * @return le motif du refus, vide si le véhicule est posé
     */
    static Optional<Component> place(ServerLevel level, ServerPlayer player, ItemStack stack, BlockHitResult hit,
            long limit) {
        AuthoritativeThread.require();
        Optional<String> carried = VehicleItem.definition(stack);
        if (carried.isEmpty()) {
            return refusal("no_definition");
        }
        String id = carried.get();
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null || !runtime.isOperational() || runtime.assets() == null) {
            return refusal("engine_unavailable");
        }
        Definition definition = runtime.definitions().get(id).orElse(null);
        if (definition == null) {
            return refusal("unavailable", id);
        }
        if (definition.kind() != AssemblyKind.VEHICLE) {
            return refusal("not_vehicle", id);
        }
        AssetRegistry.Published asset = runtime.assets().published(definition.assetKey());
        if (asset == null || runtime.compiledDefinition(id).isEmpty()) {
            return refusal("loading", id);
        }
        Optional<ModelBounds> model = BOUNDS.of(new NativeAssetLoader(runtime.outcome().context()), asset);
        if (model.isEmpty()) {
            return refusal("no_model", id);
        }

        BlockPos clicked = hit.getBlockPos();
        Direction face = hit.getDirection();
        BlockPos cell = clicked.relative(face);
        if (!level.mayInteract(player, clicked) || !player.mayUseItemAt(cell, face, stack)) {
            return refusal("not_allowed");
        }
        Vec3 point = hit.getLocation();
        VehiclePlacement.Target target = new VehiclePlacement.Target(point.x, point.y, point.z,
                face.getStepX(), face.getStepY(), face.getStepZ(), cell.getY());
        AABB body = player.getBoundingBox();
        // ADR-218 D10 : un véhicule sur rails posé sur un rail se pose dessus, le long de la voie ; ses bogies y cherchent
        // leur voie à sa création.
        VehiclePlacement.Pose onRail = railPose(level, clicked, definition, player.getYRot());
        VehiclePlacement.Pose pose = onRail != null ? onRail : VehiclePlacement.inFrontOf(model.get(),
                VehiclePlacement.pose(model.get(), target, player.getYRot()),
                body.minX, body.minY, body.minZ, body.maxX, body.maxY, body.maxZ);
        VehiclePlacement.Room room = VehiclePlacement.room(model.get(), pose);
        AABB around = new AABB(room.centerX() - room.reachX(), room.minY(), room.centerZ() - room.reachZ(),
                room.centerX() + room.reachX(), room.maxY(), room.centerZ() + room.reachZ());

        // Un tronçon qui n'est pas chargé se lirait vide : on n'y pose rien.
        if (!level.hasChunksAt(BlockPos.containing(around.minX, around.minY, around.minZ),
                BlockPos.containing(around.maxX, around.maxY, around.maxZ))) {
            return refusal("not_loaded");
        }
        if (!level.getWorldBorder().isWithinBounds(around)) {
            return refusal("world_border");
        }
        if (obstructed(level, room, around, onRail != null)) {
            return refusal("no_room");
        }
        if (AssemblyCeiling.refusal(level, 1, limit).isPresent()) {
            return refusal("too_many", limit);
        }

        AxionEntity vehicle = AxionEntities.ASSEMBLY.get().create(level);
        if (vehicle == null) {
            return refusal("refused");
        }
        Quaternionf rotation = AxionEntity.upright(pose.yaw());
        if (pose.climb() != 0f) {
            rotation.rotateX((float) Math.toRadians(pose.climb()));
        }
        vehicle.moveTo(pose.x(), pose.y(), pose.z(), 0f, 0f);
        vehicle.setBodyRotation(rotation.x, rotation.y, rotation.z, rotation.w);
        vehicle.bind(definition);
        // ADR-241 D7 : le poseur, rien d'autre — ni clé, ni propriété.
        vehicle.placedBy(player.getUUID());
        if (onRail != null) {
            // Comme `Assembly.rail().place()` : le natif le met à l'assiette exacte de la voie, courbe ou pied de pente.
            vehicle.requestRail(true);
        }
        // Un mod de protection peut refuser l'entrée de l'entité : l'objet reste au joueur.
        if (!level.addFreshEntity(vehicle)) {
            return refusal("refused");
        }
        level.gameEvent(player, GameEvent.ENTITY_PLACE, vehicle.position());
        LOGGER.info("AXION : véhicule {} posé en {} par {}", id, vehicle.position(),
                player.getGameProfile().getName());
        return Optional.empty();
    }

    /**
     * {@return la pose sur le rail visé d'une definition qui déclare des bogies, {@code null} sinon} La hauteur est celle
     * de son premier bogie.
     */
    private static VehiclePlacement.Pose railPose(ServerLevel level, BlockPos clicked, Definition definition,
            float yaw) {
        net.minecraft.world.level.block.state.BlockState state = level.getBlockState(clicked);
        if (!(state.getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock rail)
                || !(definition.root().get("vehicle") instanceof com.google.gson.JsonObject vehicle)
                || !(vehicle.get("rail") instanceof com.google.gson.JsonObject declared)
                || !(declared.get("bogies") instanceof com.google.gson.JsonArray bogies) || bogies.isEmpty()
                || !(bogies.get(0) instanceof com.google.gson.JsonObject first) || first.get("height") == null) {
            return null;
        }
        net.minecraft.world.level.block.state.properties.RailShape shape =
                rail.getRailDirection(state, level, clicked, null);
        return VehiclePlacement.onRail(dev.axion.world.RailBlockPaths.Shape.valueOf(shape.name()), clicked.getX(),
                clicked.getY(), clicked.getZ(), yaw, first.get("height").getAsDouble());
    }

    /**
     * {@return vrai si un bloc solide, un vivant ou une autre assembly tient la place} Un fluide ne la tient pas ; pour un
     * véhicule posé sur ses rails, le bloc qui porte un rail non plus : c'est l'assise de sa voie.
     */
    private static boolean obstructed(ServerLevel level, VehiclePlacement.Room room, AABB around, boolean onRail) {
        for (VoxelShape shape : level.getBlockCollisions(null, around)) {
            for (AABB box : shape.toAabbs()) {
                if (overlaps(room, box) && !(onRail && level.getBlockState(BlockPos.containing(box.getCenter()).above())
                        .getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock)) {
                    return true;
                }
            }
        }
        return !level.getEntities((Entity) null, around, entity -> !entity.isSpectator()
                && (entity instanceof LivingEntity || entity instanceof AxionEntity || entity.canBeCollidedWith())
                && overlaps(room, entity.getBoundingBox())).isEmpty();
    }

    private static boolean overlaps(VehiclePlacement.Room room, AABB box) {
        return room.overlaps(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    private static Optional<Component> refusal(String key, Object... arguments) {
        return Optional.of(Component.translatable(REFUSAL + key, arguments));
    }
}
