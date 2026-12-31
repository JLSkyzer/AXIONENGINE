package dev.axion.forge;

import dev.axion.physics.FluidDensityTable;
import dev.axion.render.Motion;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.ForgeMod;
import net.minecraftforge.fluids.FluidType;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Le fluide du niveau en un point, lu des blocs (ADR-213 D7) : la hauteur de la colonne de fluide au-dessus, la masse
 * volumique du fluide (ADR-213 D3, par la même table que les tuiles) et la part d'un segment vertical dans le fluide. Au
 * serveur comme au client, sur le thread qui lit le niveau. Un bloc de fluide est plein jusqu'à la hauteur que Minecraft
 * lui donne ({@link FluidState#getHeight}), comme dans les tuiles de fluide. La sonde ne charge jamais de chunk (R-2289) :
 * sans lui, pas de fluide, comme dans les tuiles.
 */
final class LevelFluidProbe implements Motion.FluidProbe {

    /** Le plus de blocs de fluide qu'on remonte pour trouver la surface : au-delà, la colonne est comptée à cette hauteur. */
    static final int MAX_COLUMN = 512;

    private final Level level;
    private final FluidDensityTable densities;

    /**
     * @param level le niveau
     * @param densities les masses volumiques réglées de ce côté ({@code null} : celles des types)
     */
    LevelFluidProbe(Level level, FluidDensityTable densities) {
        this.level = level;
        this.densities = densities;
    }

    /**
     * {@return le fluide de ce bloc, vide si son chunk n'est pas là} {@code Level.getFluidState} le ferait générer, et arrêterait
     * le serveur jusque-là : une hélice, un ballast ou un propulseur peut dépasser loin du centre d'une grande coque.
     */
    private FluidState fluidAt(BlockPos pos) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk == null ? Fluids.EMPTY.defaultFluidState() : chunk.getFluidState(pos);
    }

    /** {@return le haut du fluide de ce bloc, en blocs du monde ; {@code NaN} sans fluide} */
    private double top(BlockPos pos) {
        FluidState state = fluidAt(pos);
        return state.isEmpty() ? Double.NaN : pos.getY() + state.getHeight(level, pos);
    }

    @Override
    public double depth(double x, double y, double z) {
        BlockPos at = BlockPos.containing(x, y, z);
        double top = top(at);
        if (!(y <= top)) {
            return 0.0;
        }
        BlockPos.MutableBlockPos up = at.mutable();
        for (int step = 0; step < MAX_COLUMN && up.getY() < level.getMaxBuildHeight() - 1; step++) {
            up.move(0, 1, 0);
            double above = top(up);
            if (Double.isNaN(above)) {
                break;
            }
            top = above;
        }
        return Math.max(0.0, top - y);
    }

    @Override
    public double density(double x, double y, double z) {
        BlockPos at = BlockPos.containing(x, y, z);
        if (!(y <= top(at))) {
            return 0.0;
        }
        return densityOf(fluidAt(at).getFluidType());
    }

    @Override
    public double immersion(double x, double y, double z, double height) {
        if (!(height > 0.0)) {
            return depth(x, y, z) > 0.0 || density(x, y, z) > 0.0 ? 1.0 : 0.0;
        }
        double low = y - height / 2.0;
        double high = y + height / 2.0;
        double covered = 0.0;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int by = (int) Math.floor(low); by <= (int) Math.floor(high); by++) {
            at.set(Math.floor(x), by, Math.floor(z));
            double top = top(at);
            if (!Double.isNaN(top)) {
                covered += Math.max(0.0, Math.min(high, top) - Math.max(low, by));
            }
        }
        return Math.max(0.0, Math.min(1.0, covered / height));
    }

    /** {@return la masse volumique de l'eau de ce côté, en kg/m³ : celle que le ballast prend hors de tout fluide} */
    double waterDensity() {
        return densityOf(ForgeMod.WATER_TYPE.get());
    }

    private double densityOf(FluidType type) {
        ResourceLocation id = ForgeRegistries.FLUID_TYPES.get().getKey(type);
        float declared = type.getDensity();
        return id == null || densities == null ? declared : densities.densityOf(id.toString(), declared);
    }
}
