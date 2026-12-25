package dev.axion.forge;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import net.minecraft.Util;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.BorderChangeListener;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.DerivedLevelData;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.LevelEvent;

/**
 * Un monde que le jeu de développement crée et ferme comme le ferait un mod de dimensions éphémères : après le démarrage du
 * serveur, par {@code new ServerLevel(...)} et une entrée dans la table des mondes de Forge, puis fermé dans l'ordre
 * de {@code MinecraftServer.stopServer} — sauvegarde, {@link LevelEvent.Unload}, {@code close} — et retiré de la table
 * (ADR-226).
 *
 * <p>Le serveur ne publie pas son accès au stockage : il se trouve par son type, qui ne change pas d'un nom de champ à
 * l'autre. Contenu de développement, jamais empaqueté (R-1790). Sur le thread du serveur seulement.
 */
final class MondeEphemere {

    private static final String ESPACE = "axion_fuite";

    private MondeEphemere() {}

    /** @return la clé de dimension de ce nom */
    static ResourceKey<Level> cle(String nom) {
        return ResourceKey.create(Registries.DIMENSION, new ResourceLocation(ESPACE, nom));
    }

    /**
     * Crée le monde et l'enregistre, comme {@code MinecraftServer.createLevels} le ferait pour une dimension de plus.
     *
     * @param serveur le serveur en cours
     * @param nom le nom de la dimension, dans l'espace {@code axion_fuite}
     * @return le monde, déjà dans la table du serveur et annoncé par {@link LevelEvent.Load}
     */
    @SuppressWarnings("unchecked")
    static ServerLevel creer(MinecraftServer serveur, String nom) {
        try {
            ResourceKey<Level> cle = cle(nom);
            LevelStem forme = serveur.registryAccess().registryOrThrow(Registries.LEVEL_STEM).get(LevelStem.OVERWORLD);
            DerivedLevelData donnees = new DerivedLevelData(serveur.getWorldData(), serveur.getWorldData().overworldData());
            LevelStorageSource.LevelStorageAccess stockage =
                    (LevelStorageSource.LevelStorageAccess) champDeType(LevelStorageSource.LevelStorageAccess.class).get(serveur);
            ServerLevel monde = new ServerLevel(serveur, Util.backgroundExecutor(), stockage, donnees, cle, forme,
                    new ChunkProgressListener() {
                        @Override
                        public void updateSpawnPos(ChunkPos position) {}

                        @Override
                        public void onStatusChange(ChunkPos position, ChunkStatus statut) {}

                        @Override
                        public void start() {}

                        @Override
                        public void stop() {}
                    }, false, serveur.getWorldData().worldGenOptions().seed(), List.of(), false,
                    serveur.overworld().getRandomSequences());
            serveur.overworld().getWorldBorder()
                    .addListener(new BorderChangeListener.DelegateBorderChangeListener(monde.getWorldBorder()));
            // Forge range les mondes aussi dans un tableau que le serveur parcourt à chaque tick, et ne le refait que si on le
            // lui dit : sans cela le monde neuf ne tourne pas, et le monde fermé reste dans le tableau.
            serveur.forgeGetWorldMap().put(cle, monde);
            serveur.markWorldsDirty();
            MinecraftForge.EVENT_BUS.post(new LevelEvent.Load(monde));
            return monde;
        } catch (ReflectiveOperationException impossible) {
            throw new IllegalStateException("le serveur ne laisse pas ouvrir un monde : " + impossible, impossible);
        }
    }

    /**
     * Ferme le monde dans l'ordre de l'arrêt du serveur, puis le retire de la table : sauvegarde, {@code Unload},
     * {@code close}.
     *
     * @param serveur le serveur
     * @param monde le monde à fermer
     */
    static void fermer(MinecraftServer serveur, ServerLevel monde) {
        try {
            monde.save(null, true, false);
            MinecraftForge.EVENT_BUS.post(new LevelEvent.Unload(monde));
            monde.close();
            serveur.forgeGetWorldMap().remove(monde.dimension());
            serveur.markWorldsDirty();
        } catch (java.io.IOException impossible) {
            throw new IllegalStateException("le monde ne se ferme pas : " + impossible, impossible);
        }
    }

    private static Field champDeType(Class<?> type) throws NoSuchFieldException {
        for (Field champ : MinecraftServer.class.getDeclaredFields()) {
            if (!Modifier.isStatic(champ.getModifiers()) && champ.getType() == type) {
                champ.setAccessible(true);
                return champ;
            }
        }
        throw new NoSuchFieldException(type.getSimpleName());
    }
}
