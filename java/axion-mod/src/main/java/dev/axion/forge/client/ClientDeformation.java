package dev.axion.forge.client;

import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.bridge.BufferKinds;
import dev.axion.bridge.NativeBridge;
import dev.axion.debug.DebugOverlays;
import dev.axion.definition.Definition;
import dev.axion.definition.PartVariants;
import dev.axion.definition.PhysicsMaterialTable;
import dev.axion.forge.AxionEntity;
import dev.axion.forge.DeformFields;
import dev.axion.forge.RuntimeAccess;
import dev.axion.forge.net.AxionNetwork;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.net.AckMessage;
import dev.axion.net.ClientSession;
import dev.axion.net.DamageStateMessage;
import dev.axion.net.DeformInbox;
import dev.axion.net.FieldDivergences;
import dev.axion.net.ServerHandshake;
import dev.axion.physics.DeformCommands;
import dev.axion.physics.FollowReader;
import dev.axion.physics.NativeSimulation;
import dev.axion.physics.PredictedWorld;
import dev.axion.physics.SimCommandStream;
import dev.axion.render.DeformFeed;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraft.world.entity.Entity;

/**
 * Le champ de déformation des assemblies d'un serveur distant, chez ce client (21.6, ADR-240) : le natif le tient par engin, sans
 * corps, et n'y applique que ce que le serveur envoie. Le monde prédit en lit les formes refaites, le rendu les pages, le
 * serveur les empreintes.
 *
 * <p>Une partie en solo partage le natif de son serveur (R-450) : ici, rien ne s'y passe. Thread du client.
 */
final class ClientDeformation {

    private static final int GENERATION_OFFSET = 8;

    /** Instantanés refusés de suite avant de cesser de redemander : l'asset de ce client n'a pas les régions du serveur. */
    private static final int MAX_REFUSALS = 3;

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(ClientDeformation.class);

    /** La definition dont chaque engin suivi tient les régions, par identifiant réseau. */
    private static final Map<Integer, Long> HELD = new HashMap<>();

    private static final Map<Integer, Integer> REFUSALS = new HashMap<>();

    /** Les engins tenus dont des parts ont un collider de rechange (R-1275), par identifiant réseau. */
    private static final Map<Integer, Spares> SPARES = new HashMap<>();

    /**
     * Les parts d'un engin qui changent de collider avec leur étape.
     *
     * @param parts leurs rangs dans le {@code DEFN}
     * @param told l'état des parts déjà dit au natif : son identité vaut numéro de version ({@code PartStates.shared}) ;
     *     {@code null}, toutes intactes, comme un champ qui vient de naître
     */
    private record Spares(int[] parts, int[] told) {}

    /** Ce que les instantanés du serveur ont corrigé, tant que l'overlay {@code network} est allumé (§31.4). */
    private static final FieldDivergences DIVERGENCES = new FieldDivergences();

    private static DeformInbox inbox = new DeformInbox(PredictedWorld.GENERATION);
    private static byte[] scratch = new byte[1024];
    private static long ticks;

    private ClientDeformation() {}

    /**
     * Pose les étapes et la santé reçues sur leurs assemblies (ADR-240 D9), en solo aussi.
     *
     * @param entries les entrées d'un message
     */
    static void applyDamage(List<DamageStateMessage.Entry> entries) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        for (DamageStateMessage.Entry entry : entries) {
            if (level.getEntity(entry.handle()) instanceof AxionEntity assembly) {
                assembly.receiveDamage(entry.parts());
            }
        }
    }

    /** {@return vrai si ce client tient lui-même les champs d'un serveur distant} Personne d'autre ne rejoue alors. */
    static boolean active() {
        return !HELD.isEmpty();
    }

    /**
     * Un tick du client : ce qui est arrivé s'applique, en un seul rejeu ; les pages vont au rendu, les empreintes au serveur.
     *
     * @param player le joueur
     * @param connection sa connexion
     */
    static void tick(LocalPlayer player, Connection connection) {
        AxionRuntime runtime = RuntimeAccess.get();
        BootstrapOutcome outcome = runtime == null ? null : runtime.outcome();
        ServerHandshake server = AxionNetwork.clientServer(connection);
        if (connection.isMemoryConnection() || server == null || outcome == null || !outcome.isReady()) {
            return;
        }
        ticks++;
        for (ClientSession.Deform message : AxionNetwork.drainDeformation(connection)) {
            if (message.impacts() != null) {
                // ADR-249 : ce que l'overlay `impacts` montre, avant tout rejeu ; rien s'il est éteint (R-2280).
                if (dev.axion.debug.ImpactTrail.SHARED.isOn()) {
                    traceImpacts(player.level().dimension().location().toString(), message.impacts());
                }
                inbox.accept(message.impacts(), ticks);
            } else {
                inbox.accept(message.snapshot(), ticks);
            }
        }
        long context = outcome.context();
        List<AxionEntity> held = hold(runtime, context, (ClientLevel) player.level(), server.tears(),
                !server.deformationEnabled());
        if (held.isEmpty()) {
            return;
        }
        apply(context, inbox.take(HELD::containsKey, ticks));
        // CAP-124 : le siège, la vue et les repères suivent la tôle que ce rejeu vient de plier.
        FollowReader reader = new FollowReader(context);
        held.forEach(assembly -> assembly.pollFollow(assembly.getId(), PredictedWorld.GENERATION, reader));
        int every = server.deformDigestTicks();
        if (every > 0 && ticks % every == 0) {
            held.sort(Comparator.comparingDouble(player::distanceToSqr));
            AckMessage.Digests digests = inbox.digests(held.stream().map(Entity::getId).toList(),
                    handle -> digests(context, handle), ticks);
            if (digests != null) {
                AxionNetwork.sendDigests(connection, digests);
            }
        }
    }

    /** Les points, normales et énergies d'un message d'impacts, en espace de part, pour l'overlay {@code impacts}. */
    private static void traceImpacts(String dimension, dev.axion.net.ImpactsMessage message) {
        long now = System.nanoTime();
        for (dev.axion.net.ImpactsMessage.Block block : message.blocks()) {
            for (dev.axion.debug.ImpactBlocks.Hit hit : dev.axion.debug.ImpactBlocks.read(block.bytes())) {
                dev.axion.debug.ImpactTrail.SHARED.add(new dev.axion.debug.ImpactTrail.Impact(dimension, block.handle(),
                        hit.region(), hit.x(), hit.y(), hit.z(), hit.nx(), hit.ny(), hit.nz(), hit.deformEnergy(), now));
            }
        }
    }

    /** Tient le champ de chaque assembly suivie dont la definition est compilée ; rend celles qui l'ont. */
    private static List<AxionEntity> hold(AxionRuntime runtime, long context, ClientLevel level, boolean tears, boolean flat) {
        List<AxionEntity> out = new ArrayList<>();
        SimCommandStream commands = new SimCommandStream();
        Map<Integer, Long> fresh = new HashMap<>();
        Map<Integer, Spares> told = new HashMap<>();
        Set<Integer> seen = new HashSet<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof AxionEntity assembly) || assembly.isRemoved()) {
                continue;
            }
            Definition definition = assembly.readDefinition();
            if (definition == null || runtime.compiledDefinition(definition.id().toString()).isEmpty()) {
                continue;
            }
            out.add(assembly);
            seen.add(assembly.getId());
            Long before = HELD.get(assembly.getId());
            if (before == null || before != definition.hash()) {
                fresh.put(assembly.getId(), definition.hash());
                commands.holdDeformation(assembly.getId(), PredictedWorld.GENERATION, definition.hash(), tears);
                told.put(assembly.getId(), new Spares(PartVariants.parts(definition.root()), null));
            }
            // R-1275 : l'étape de chaque part à rechange, quand le serveur l'a changée ; un champ neuf les croit intactes.
            Spares spares = told.getOrDefault(assembly.getId(), SPARES.get(assembly.getId()));
            int[] states = assembly.partStates().shared();
            if (spares != null && spares.parts().length > 0 && states != spares.told()) {
                for (int part : spares.parts()) {
                    commands.refitColliders(assembly.getId(), PredictedWorld.GENERATION, part, assembly.partStage(part), flat);
                }
                told.put(assembly.getId(), new Spares(spares.parts(), states));
            }
        }
        HELD.keySet().stream().filter(id -> !seen.contains(id)).toList().forEach(id -> {
            HELD.remove(id);
            SPARES.remove(id);
            commands.holdDeformation(id, PredictedWorld.GENERATION, 0L, false);
        });
        // ADR-246 : le niveau et la distance que le rendu demande ; en solo, c'est le tick du serveur qui les porte.
        DeformCommands.shared().drain(ticks, commands, PredictedWorld.GENERATION);
        if (commands.count() == 0) {
            return out;
        }
        PhysicsMaterialTable.Encoded materials = runtime.takePhysicsMaterialsIfChanged();
        if (materials != null) {
            commands.setPhysicsMaterials(materials.entries(), materials.count());
        }
        if (!send(context, commands)) {
            if (materials != null) {
                runtime.markPhysicsMaterialsChanged();
            }
            return List.of();
        }
        SPARES.putAll(told);
        fresh.forEach((id, hash) -> {
            // Un champ refait sur une autre definition naît à plat : le serveur le renvoie.
            if (HELD.put(id, hash) != null) {
                inbox.resend(id);
            }
            REFUSALS.remove(id);
        });
        return out;
    }

    /** Un cycle vide de simulation : les commandes s'appliquent à l'envoi, le temps n'avance pas. */
    private static boolean send(long context, SimCommandStream commands) {
        NativeSimulation simulation = new NativeSimulation(context);
        int code = simulation.submit(0L, commands);
        simulation.cancel();
        if (code != NativeBridge.OK) {
            LOGGER.warn("AXION : les champs de déformation du serveur ne se tiennent pas (code {})", code);
        }
        return code == NativeBridge.OK;
    }

    /** {@return les écarts de champ corrigés sur un engin, {@code null} s'il n'y en a pas ou si l'overlay est éteint} */
    static FieldDivergences.View divergencesOf(int handle) {
        return DIVERGENCES.of(handle);
    }

    private static void apply(long context, DeformInbox.Batch batch) {
        // R-2280 : éteint, l'overlay ne coûte que ce test ; rallumé, il repart de zéro.
        boolean watched = AxionRenderPass.overlays().isOn(DebugOverlays.Overlay.NETWORK);
        if (!watched) {
            DIVERGENCES.clear();
        }
        for (DeformInbox.Snapshot snapshot : batch.snapshots()) {
            int handle = snapshot.handle();
            byte[] before = watched ? digests(context, handle) : null;
            int code = NativeBridge.applyDeformSnapshot(context,
                    NativeBridge.deformAssembly(handle, PredictedWorld.GENERATION), snapshot.blob());
            if (code == NativeBridge.OK) {
                REFUSALS.remove(handle);
                if (watched) {
                    DIVERGENCES.compare(handle, before, digests(context, handle));
                }
            } else if (REFUSALS.merge(handle, 1, Integer::sum) <= MAX_REFUSALS) {
                LOGGER.warn("AXION : l'instantané de déformation de l'entité {} est refusé (code {})", handle, code);
                inbox.resend(handle);
            }
        }
        int impacts = batch.impacts();
        if (impacts > 0 && !write(context, batch.blocks())) {
            batch.engines().forEach(inbox::resend);
            impacts = 0;
        }
        Replay replay = new Replay(context, impacts);
        DeformFeedTick.pump(new DeformFeed(replay, DeformClient::feed, BufferKinds.DEFORM_OUT_SCHEMA));
        if (replay.code != NativeBridge.OK) {
            // R-1693 : un bloc refusé ne se corrige pas ; le champ se recalcule chez le serveur et revient entier.
            batch.engines().stream().filter(handle -> REFUSALS.merge(handle, 1, Integer::sum) <= MAX_REFUSALS)
                    .forEach(inbox::resend);
        }
    }

    /** Le rejeu d'un tick, avec les impacts déjà écrits dans {@code DEFORM_IN}. */
    private static final class Replay implements DeformFeed.Native {
        private final long context;
        private final int impacts;
        private int code;

        private Replay(long context, int impacts) {
            this.context = context;
            this.impacts = impacts;
        }

        @Override
        public int replay(long[] pages) {
            code = NativeBridge.replayDeformation(context, impacts, pages);
            if (impacts > 0) {
                NativeBridge.release(context, BufferKinds.DEFORM_IN, inGeneration);
            }
            return code;
        }

        @Override
        public ByteBuffer acquire() {
            return NativeBridge.acquire(context, BufferKinds.DEFORM_OUT, 0);
        }

        @Override
        public void release(int generation) {
            NativeBridge.release(context, BufferKinds.DEFORM_OUT, generation);
        }
    }

    private static int inGeneration;

    private static boolean write(long context, byte[] blocks) {
        ByteBuffer buffer = NativeBridge.acquire(context, BufferKinds.DEFORM_IN, blocks.length);
        if (buffer == null) {
            return false;
        }
        inGeneration = buffer.order(ByteOrder.LITTLE_ENDIAN).getInt(GENERATION_OFFSET);
        if (buffer.capacity() - BufferKinds.HEADER_BYTES < blocks.length) {
            NativeBridge.release(context, BufferKinds.DEFORM_IN, inGeneration);
            return false;
        }
        buffer.put(BufferKinds.HEADER_BYTES, blocks);
        return true;
    }

    private static byte[] digests(long context, int handle) {
        byte[] block = DeformFields.digests(context, handle, PredictedWorld.GENERATION, scratch);
        if (block != null && block.length > scratch.length) {
            scratch = new byte[block.length];
        }
        return block;
    }

    /**
     * Une assembly quitte le monde de ce client : ce qui l'attendait s'oublie. Son champ se rend au tick suivant.
     *
     * @param handle son identifiant réseau
     */
    static void forget(int handle) {
        inbox.forget(handle);
        REFUSALS.remove(handle);
        DIVERGENCES.forget(handle);
    }

    /** La connexion se ferme : le natif rend tous les champs, la suivante repart de rien. */
    static void reset() {
        AxionRuntime runtime = RuntimeAccess.get();
        // Le runtime peut être fermé quand la connexion se coupe (fin du jeu, fin d'un essai) : sans contexte natif, il
        // n'y a plus de champ à rendre, et la déconnexion ne doit pas planter le client.
        BootstrapOutcome outcome = runtime == null ? null : runtime.outcome();
        if (!HELD.isEmpty() && outcome != null && outcome.isReady()) {
            SimCommandStream commands = new SimCommandStream();
            HELD.keySet().forEach(id -> commands.holdDeformation(id, PredictedWorld.GENERATION, 0L, false));
            send(outcome.context(), commands);
        }
        HELD.clear();
        SPARES.clear();
        REFUSALS.clear();
        DIVERGENCES.clear();
        inbox = new DeformInbox(PredictedWorld.GENERATION);
        ticks = 0;
    }
}
