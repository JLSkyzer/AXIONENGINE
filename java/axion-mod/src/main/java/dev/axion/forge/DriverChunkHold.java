package dev.axion.forge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Le chunk d'une assembly qui porte un joueur reste chargé (ADR-183, précision du 2026-12-26, CAP-34).
 *
 * <p>Minecraft décharge une entité avec son chunk — {@code UNLOADED_TO_CHUNK} —, et un véhicule qui porte exactement un
 * joueur n'est pas sauvé : le jeu le retire et le joueur descend. Ce qui tient le chunk sous un joueur est son propre
 * ticket de chunks, que Minecraft donne <em>au compte-gouttes</em> : un seul régulateur pour tout le serveur, quatre
 * demandes en vol, et chacune ne se libère que quand son chunk tourne, voisins générés. Une assembly téléportée au loin
 * avec son conducteur n'a, pour tenir son chunk d'arrivée, que le ticket de téléportation de Minecraft, qui expire après
 * cinq ticks : si le ticket du joueur n'est pas venu dans ce délai — d'autres joueurs arrivent en même temps, ou la
 * machine est chargée —, le chunk se décharge, l'assembly avec lui, et le conducteur descend.
 *
 * <p>À chaque tick, avant que Minecraft ne purge les tickets, chaque assembly dont un joueur est à bord, à quelque siège
 * que ce soit, renouvelle donc un ticket sur son chunk. De rayon 2, comme celui d'un ensemble tenu : le chunk est au
 * niveau où ses entités tournent (31 = 33 − 2), comme sous un joueur. Il expire {@link #TICKET_TICKS} ticks après le
 * départ du dernier joueur ; tant qu'un joueur est à bord il se renouvelle, et le ticket du joueur, quand il vient, ne
 * change rien. Sans ce ticket, rien n'est tenu de plus que ce que Minecraft tient sous le joueur : une assembly sans
 * joueur à bord n'en reçoit aucun.
 *
 * <p>Il y fait aussi suivre au joueur sa vue (R-646) : Minecraft ne déplace le centre des chunks qu'il envoie qu'à la
 * réception d'un paquet de mouvement, qu'un client n'émet plus dès que le chunk sous lui lui manque. L'engin s'éloignait
 * alors d'une vue figée, et le chunk manquant n'arrivait jamais.
 *
 * <p>Seul {@code dev.axion.forge} touche Forge et Minecraft (R-401). Sur le thread du serveur seul.
 */
@Mod.EventBusSubscriber(modid = dev.axion.AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class DriverChunkHold {

    /**
     * La durée de vie d'un ticket non renouvelé, en ticks. Le ticket se renouvelle à chaque tick : il suffit qu'il survive
     * à la purge du tick suivant, que sa date de création précède d'un tick.
     */
    static final int TICKET_TICKS = 3;

    /** Le rayon du ticket : 2, le niveau où les entités du chunk tournent (31 = 33 − 2), comme sous un joueur. */
    static final int TICKET_RADIUS = 2;

    private static final TicketType<ChunkPos> TICKET =
            TicketType.create("axion_conducteur", Comparator.comparingLong(ChunkPos::toLong), TICKET_TICKS);

    /** Les chunks tenus au dernier tick, par monde ; pour les essais. Sur le thread du serveur seul. */
    private static final WeakHashMap<Level, List<ChunkPos>> HELD = new WeakHashMap<>();

    private DriverChunkHold() {}

    /**
     * @param event le début du tick d'un monde, avant la purge des tickets que fait son tick : un ticket renouvelé ici
     *     n'expire pas
     */
    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase == TickEvent.Phase.START && event.level instanceof ServerLevel level) {
            renew(level);
        }
    }

    /** @param event la fermeture d'un monde : il ne tient plus rien, et le registre ne le retient pas */
    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof Level level) {
            HELD.remove(level);
        }
    }

    /**
     * Renouvelle le ticket du chunk de chaque assembly qui porte un joueur de ce monde.
     *
     * @param level le monde
     */
    static void renew(ServerLevel level) {
        AuthoritativeThread.require();
        Set<ChunkPos> chunks = new LinkedHashSet<>();
        for (ServerPlayer player : level.players()) {
            if (player.getRootVehicle() instanceof AxionEntity assembly && !assembly.isRemoved()) {
                chunks.add(assembly.chunkPosition());
                followView(level, player);
            }
        }
        if (chunks.isEmpty()) {
            HELD.remove(level);
            return;
        }
        for (ChunkPos pos : chunks) {
            level.getChunkSource().addRegionTicket(TICKET, pos, TICKET_RADIUS, pos);
        }
        HELD.put(level, new ArrayList<>(chunks));
    }

    /**
     * Déplace la vue d'un joueur à bord si ses paquets ne l'ont pas fait : rien à faire tant que son client parle.
     *
     * @param level le monde
     * @param player un joueur à bord
     */
    private static void followView(ServerLevel level, ServerPlayer player) {
        SectionPos seen = player.getLastSectionPos();
        ChunkPos at = player.chunkPosition();
        if (seen.x() != at.x || seen.z() != at.z) {
            level.getChunkSource().move(player);
        }
    }

    /**
     * {@return les chunks que ce monde a tenus au dernier tick pour les assemblies qui portent un joueur} Pour les essais.
     *
     * @param level le monde
     */
    static List<ChunkPos> held(Level level) {
        List<ChunkPos> chunks = HELD.get(level);
        return chunks == null ? List.of() : List.copyOf(chunks);
    }
}
