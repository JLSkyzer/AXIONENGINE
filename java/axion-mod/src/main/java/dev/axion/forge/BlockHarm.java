package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.physics.BoxHit;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Ce que les blocs du monde infligent à une assembly qu'ils touchent : un feu, un cactus (R-705, R-1181). Minecraft le fait en
 * déplaçant l'entité ({@code Entity.move}), et une assembly n'y passe jamais : le natif pose son corps (R-701). Au serveur, à
 * chaque tick, chaque bloc de l'étiquette {@code axion:harms_assemblies} qui touche un collider de l'assembly lui fait donc ce
 * qu'il fait à toute entité, par son propre {@code entityInside} ; le moteur ne nomme aucun bloc.
 *
 * <p>Une section dont la palette n'a aucun de ces blocs ne se lit pas : loin de tout feu, une assembly ne coûte que cette question.
 */
final class BlockHarm {

    /** Les blocs qui blessent une assembly : une donnée, {@code data/axion/tags/blocks/harms_assemblies.json}. */
    private static final TagKey<Block> HARMS = TagKey.create(
            Registries.BLOCK, new ResourceLocation(AxionMod.MODID, "harms_assemblies"));

    /** Blocs qui agissent par tick sur une assembly, au plus : une coque dans un incendie les prend à tour de rôle. */
    static final int MAX_PER_TICK = 16;

    /** Effleurer n'est pas toucher : un corps au repos déborde d'un rien de la face où il s'arrête. */
    private static final double GRAZE = 1.0e-3;

    /**
     * Le bloc qui blesse, le temps de son coup : Minecraft ne dit pas d'où vient la chaleur d'un feu.
     *
     * @param at le centre du bloc
     * @param normal la normale de la pièce touchée, vers le bloc
     */
    record Contact(Vec3 at, Vec3 normal) {}

    private BlockHarm() {}

    /**
     * Fait agir les blocs qui touchent l'assembly, un tick (serveur).
     *
     * @param assembly l'assembly
     */
    static void apply(AxionEntity assembly) {
        if (!(assembly.level() instanceof ServerLevel level) || assembly.isInert() || !assembly.hasPhysicalBounds()) {
            return;
        }
        List<BlockPos> near = near(level, assembly.getBoundingBox());
        int acting = Math.min(MAX_PER_TICK, near.size());
        int first = near.size() <= MAX_PER_TICK ? 0
                : (int) Math.floorMod(level.getGameTime() * MAX_PER_TICK, (long) near.size());
        for (int rank = 0; rank < acting && !assembly.isRemoved(); rank++) {
            BlockPos at = near.get((first + rank) % near.size());
            BoxHit touch = AssemblyBoxQueries.touch(assembly, new AABB(at).deflate(GRAZE));
            if (touch != null) {
                assembly.harmedBy(new Contact(Vec3.atCenterOf(at), touch.normal()),
                        () -> level.getBlockState(at).entityInside(level, at, assembly));
            }
        }
    }

    /** {@return les blocs de l'étiquette dans la boîte, tronçons chargés seulement, section par section} */
    private static List<BlockPos> near(ServerLevel level, AABB box) {
        AABB core = box.deflate(GRAZE);
        int x0 = Mth.floor(core.minX);
        int y0 = Mth.floor(core.minY);
        int z0 = Mth.floor(core.minZ);
        int x1 = Mth.floor(core.maxX);
        int y1 = Mth.floor(core.maxY);
        int z1 = Mth.floor(core.maxZ);
        List<BlockPos> found = new ArrayList<>();
        for (int cx = SectionPos.blockToSectionCoord(x0); cx <= SectionPos.blockToSectionCoord(x1); cx++) {
            for (int cz = SectionPos.blockToSectionCoord(z0); cz <= SectionPos.blockToSectionCoord(z1); cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                int low = Math.max(SectionPos.blockToSectionCoord(y0), chunk.getMinSection());
                int high = Math.min(SectionPos.blockToSectionCoord(y1), chunk.getMaxSection() - 1);
                for (int cy = low; cy <= high; cy++) {
                    LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(cy));
                    if (section.hasOnlyAir() || !section.maybeHas(BlockHarm::harms)) {
                        continue;
                    }
                    BlockPos origin = SectionPos.of(cx, cy, cz).origin();
                    for (BlockPos at : BlockPos.betweenClosed(
                            Math.max(x0, origin.getX()), Math.max(y0, origin.getY()), Math.max(z0, origin.getZ()),
                            Math.min(x1, origin.getX() + 15), Math.min(y1, origin.getY() + 15), Math.min(z1, origin.getZ() + 15))) {
                        if (harms(section.getBlockState(at.getX() & 15, at.getY() & 15, at.getZ() & 15))) {
                            found.add(at.immutable());
                        }
                    }
                }
            }
        }
        return found;
    }

    private static boolean harms(BlockState state) {
        return state.is(HARMS);
    }
}
