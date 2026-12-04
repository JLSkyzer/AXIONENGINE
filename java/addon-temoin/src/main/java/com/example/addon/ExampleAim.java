package com.example.addon;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.Socket;
import dev.axion.api.physics.RayExclusion;
import dev.axion.api.physics.RayHit;
import java.util.Optional;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * What this mod asks of AXION's physics: the part a player aims at, and the place of an assembly's tow hitch. The addon
 * guide quotes it.
 */
public final class ExampleAim {

    private ExampleAim() {}

    // --8<-- [start:aim]
    /**
     * The assembly a player aims at within reach, on either side. A block in front of it hides it; the vehicle the
     * player rides is seen through, and so is everything attached to it.
     */
    public static Optional<RayHit> aimedAt(Player player, double reach) {
        Level level = player.level();
        Vec3 eye = player.getEyePosition();
        // Minecraft's own ray finds the first block: the assembly ray stops there.
        Vec3 end = level.clip(new ClipContext(eye, eye.add(player.getViewVector(1f).scale(reach)),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)).getLocation();
        Assembly ridden = Optional.ofNullable(player.getVehicle())
                .flatMap(AxionApi.get().assemblies()::byEntity)
                .orElse(null);
        return AxionApi.get().physics().raycast(level, eye, end, ridden, RayExclusion.ENSEMBLE);
    }
    // --8<-- [end:aim]

    // --8<-- [start:hitch]
    /** Where an assembly's tow hitch is in the world, to attach or draw something there. Empty without one. */
    public static Optional<Vector3d> hitch(Assembly assembly) {
        return assembly.socket("attelage").filter(Socket::isValid).map(Socket::worldPosition);
    }
    // --8<-- [end:hitch]
}
