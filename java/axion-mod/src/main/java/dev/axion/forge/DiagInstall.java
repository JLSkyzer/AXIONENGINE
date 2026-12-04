package dev.axion.forge;

import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLLoader;

/** Ce que Forge sait de l'installation, pour l'archive de {@code /axion diag dump} (R-442). */
public final class DiagInstall {

    private DiagInstall() {}

    /** {@return les versions de Minecraft et de Forge, une par ligne} */
    public static List<String> versions() {
        return List.of(
                "minecraft : " + SharedConstants.getCurrentVersion().getName(),
                "forge : " + FMLLoader.versionInfo().forgeVersion());
    }

    /** {@return les mods installés, identifiant et version, dans l'ordre de leurs identifiants} */
    public static List<String> mods() {
        return ModList.get().getMods().stream()
                .map(mod -> mod.getModId() + " " + mod.getVersion())
                .sorted()
                .toList();
    }
}
