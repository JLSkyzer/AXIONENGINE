package dev.axion.forge.net;

import com.mojang.logging.LogUtils;
import dev.axion.forge.RuntimeAccess;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.config.AxionConfig;
import dev.axion.diag.NetworkMetrics;
import dev.axion.forge.AxionEntity;
import dev.axion.net.AssemblyState;
import dev.axion.net.ClientHandshake;
import dev.axion.net.ClientSession;
import dev.axion.net.RequiredMod;
import dev.axion.net.DetProfile;
import dev.axion.net.InputMessage;
import dev.axion.net.PlayerSync;
import dev.axion.seat.VehicleInput;
import dev.axion.net.RegistryAck;
import dev.axion.net.ServerHandshake;
import dev.axion.net.ServerPeer;
import dev.axion.net.ServerSnapshot;
import dev.axion.net.SnapshotSender;
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.network.HandshakeHandler;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;

/**
 * La colle Forge du handshake et du registre (ADR-150 D4, D5) : elle passe les trames entre Forge et les
 * sessions de {@code dev.axion.net}, qui décident de tout.
 *
 * <p>Chaque connexion porte sa session dans un attribut de son canal Netty : côté client la
 * {@link ClientSession}, côté serveur le {@link ServerPeer}. Aucun gestionnaire ne lève (R-400, R-1650) :
 * ce qui échoue se journalise, et le client répond toujours au paquet de connexion reçu, sans quoi le
 * serveur ne le laisserait pas entrer.
 */
public final class AxionNetwork {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final AttributeKey<ClientSession> CLIENT_SESSION = AttributeKey.valueOf("axion_client_session");

    private static final AttributeKey<ServerPeer> SERVER_PEER = AttributeKey.valueOf("axion_server_peer");

    /** ADR-165 D3 : posé quand le serveur a refusé ce client, pour ne le refuser qu'une fois. */
    private static final AttributeKey<Boolean> REFUSED = AttributeKey.valueOf("axion_refused");

    /** Séquence des messages fragmentés envoyés en jeu ; la phase de connexion emploie 0 et 1. */
    private static final AtomicInteger SEQUENCE = new AtomicInteger(2);

    /** La synchronisation de chaque joueur, en jeu (ADR-150 D2, D6) : thread du serveur seulement. */
    private static final Map<UUID, PlayerSync> SYNCS = new ConcurrentHashMap<>();

    /**
     * Ce que le client fait des états reçus : posé par le code du client à son démarrage. Un serveur
     * dédié n'a pas de session client, et ce code commun ne nomme aucune classe du client.
     */
    private static volatile ClientSession.SnapshotSink clientSnapshots = states -> {
        throw new IllegalStateException("aucun puits de snapshots installé chez ce client");
    };

    /**
     * Ce que le client fait d'une correction reçue (ADR-168 D4) : posé par le code du client à son démarrage, appelé
     * sur le thread de Netty de la connexion.
     */
    private static volatile java.util.function.BiConsumer<Connection, dev.axion.net.CorrectionMessage>
            clientCorrections = (connection, correction) -> {
                throw new IllegalStateException("aucun puits de corrections installé chez ce client");
            };

    private AxionNetwork() {
        throw new AssertionError("non instanciable");
    }

    /**
     * Les paquets de connexion d'un client qui arrive : le handshake, puis le registre s'il est distant.
     * Forge les rassemble sur un thread de Netty, dès l'arrivée du client.
     *
     * @param local vrai pour une connexion en mémoire : un monde solo, ou l'hôte d'un monde ouvert
     * @return les paquets, dans l'ordre d'envoi
     */
    static List<Pair<String, ChannelFrames.LoginToClient>> loginPackets(boolean local) {
        AxionRuntime runtime = RuntimeAccess.get();
        ServerSnapshot snapshot = runtime == null ? null : runtime.netSnapshot();
        if (snapshot == null) {
            LOGGER.warn("AXION : aucun instantané réseau (runtime natif inactif ?) : le client entre sans"
                    + " handshake AXION");
            return List.of();
        }
        List<byte[]> frames = snapshot.loginFrames(local);
        List<Pair<String, ChannelFrames.LoginToClient>> packets = new ArrayList<>(frames.size());
        for (int index = 0; index < frames.size(); index++) {
            if (index > 0) {
                NetworkMetrics.GLOBAL.registrySent(frames.get(index).length);
            }
            String context = index == 0 ? "axion:handshake" : "axion:registry/" + index;
            packets.add(Pair.of(context, new ChannelFrames.LoginToClient(frames.get(index))));
        }
        return packets;
    }

    /** Chez le client : un paquet de connexion, sur le thread de Netty. */
    static void onLoginToClient(ChannelFrames.LoginToClient message, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        byte[] reply = new byte[0];
        try {
            ClientSession session = clientSession(context.getNetworkManager());
            reply = session.onLoginFrame(message.frame());
            journal("client", session.drainJournal());
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.error("AXION : client : paquet de connexion non traité — {}", failure.toString());
        }
        // Toujours une réponse, au numéro de transaction du paquet reçu.
        AxionChannel.CHANNEL.reply(new ChannelFrames.LoginToServer(reply), context);
        context.setPacketHandled(true);
    }

    /**
     * Chez le serveur : la réponse d'un client, sur le thread de Netty. {@link HandshakeHandler#indexFirst}
     * l'a déjà comptée comme reçue.
     */
    static void onLoginToServer(
            HandshakeHandler handler, ChannelFrames.LoginToServer message, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.setPacketHandled(true);
        try {
            ServerPeer peer = serverPeer(context.getNetworkManager());
            peer.onLoginReply(message.frame());
            refuseMissingAddons(context.getNetworkManager(), peer);
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.error("AXION : réponse de connexion non traitée — {}", failure.toString());
        }
    }

    /**
     * ADR-165 D3 : à la réponse du client au handshake, refuse le client à qui manque un addon que le serveur exige,
     * ou qui l'a dans une autre version ; ADR-167 Q7 : ou à qui manque un contrôleur de véhicule que les definitions
     * du serveur nomment. Le message nomme chaque addon et chaque contrôleur en cause ; le serveur journalise le refus.
     */
    private static void refuseMissingAddons(Connection connection, ServerPeer peer) {
        ClientHandshake client = peer.client().orElse(null);
        AxionRuntime runtime = RuntimeAccess.get();
        ServerSnapshot snapshot = runtime == null ? null : runtime.netSnapshot();
        if (client == null || snapshot == null || connection.channel().attr(REFUSED).get() != null) {
            return;
        }
        List<RequiredMod.Mismatch> mismatches =
                RequiredMod.mismatches(snapshot.handshake().requiredMods(), client.versions());
        List<String> controllers = RequiredMod.missingControllers(snapshot.handshake().controllers(),
                client.missingControllers());
        if (mismatches.isEmpty() && controllers.isEmpty()) {
            return;
        }
        connection.channel().attr(REFUSED).set(Boolean.TRUE);
        Component reason = RequiredAddons.refusal(mismatches, controllers);
        String player = connection.getPacketListener() instanceof ServerLoginPacketListenerImpl login
                ? login.getUserName() : connection.getRemoteAddress().toString();
        LOGGER.warn("AXION : connexion de {} refusée, addons ou contrôleurs manquants : {}", player,
                RequiredAddons.describe(mismatches, controllers));
        // Le paquet de déconnexion de la phase de connexion, puis plus rien ne se lit : aucune autre réponse ne fait
        // avancer la connexion. Le client ferme de lui-même en recevant le paquet ; le serveur ne ferme qu'après un
        // délai. Fermer aussitôt laissait des réponses non lues dans le tampon du serveur, et Windows coupait alors
        // la connexion d'un coup : le client perdait le paquet et affichait une erreur réseau (constaté le
        // 2026-11-11).
        connection.send(new ClientboundLoginDisconnectPacket(reason));
        connection.setReadOnly();
        connection.channel().eventLoop().schedule(() -> connection.disconnect(reason), REFUSAL_CLOSE_SECONDS,
                TimeUnit.SECONDS);
    }

    /** Le délai laissé au client refusé pour fermer de lui-même, avant que le serveur ne ferme (ADR-165 D3). */
    private static final long REFUSAL_CLOSE_SECONDS = 2;

    /** Chez le client : un message en jeu, sur le thread de Netty ; un snapshot est acquitté aussitôt. */
    static void onPlayToClient(ChannelFrames.PlayToClient message, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.setPacketHandled(true);
        try {
            ClientSession session = clientSession(context.getNetworkManager());
            long corrections = session.corrections();
            byte[] ack = session.onPlayFrame(message.frame());
            journal("client", session.drainJournal());
            if (session.corrections() != corrections) {
                clientCorrections.accept(context.getNetworkManager(), session.lastCorrection());
            }
            // ADR-207 D5 : l'échelle des distances que le serveur dit, pour le monde prédit.
            dev.axion.net.DimensionScaleMessage scale = session.dimensionScale();
            AxionRuntime runtime = RuntimeAccess.get();
            if (scale != null && runtime != null) {
                runtime.clientDistanceScale().announce(scale);
                runtime.clientEnvironment().announce(scale);
                // ADR-212 D7 : le terrain de sa dimension, que le monde prédit applique aux sections non chargées.
                runtime.clientTerrains().replace(dev.axion.api.physics.DistanceScaleSetting.Source.SERVER,
                        java.util.Map.of(scale.dimension(), scale.terrain()));
            }
            // ADR-214 D3 : les zones d'environnement que le serveur dit.
            dev.axion.net.EnvironmentZonesMessage zones = session.environmentZones();
            if (zones != null && runtime != null) {
                runtime.clientEnvironment().announceZones(zones);
            }
            // ADR-214 D1 : la gravité par défaut du serveur, pour l'environnement d'une dimension qu'il ne règle pas.
            if (runtime != null) {
                session.server().ifPresent(server -> runtime.clientEnvironment().serverGravity(server.gravity()));
            }
            // ADR-213 D3 : les densités de fluide que le serveur dit, pour les tuiles du monde prédit.
            dev.axion.net.FluidDensitiesMessage densities = session.fluidDensities();
            if (densities != null && runtime != null) {
                runtime.clientFluidDensities().replace(dev.axion.api.physics.FluidDensitySetting.Source.SERVER,
                        densities.densities());
            }
            List<dev.axion.net.EventMessage.Event> events = session.drainEvents();
            if (!events.isEmpty()) {
                clientEvents.accept(events);
            }
            // ADR-219 D8 : la pose des pattes des marcheurs, après le snapshot qu'elle accompagne.
            // ADR-240 D9 : l'état des parts abîmées.
            List<dev.axion.net.DamageStateMessage.Entry> damage = session.drainDamage();
            if (!damage.isEmpty()) {
                clientDamage.accept(damage);
            }
            List<dev.axion.net.LegsMessage> legs = session.drainLegs();
            if (!legs.isEmpty()) {
                clientLegs.accept(legs);
            }
            List<dev.axion.net.CustomDataMessage.Entry> data = session.drainCustomData();
            if (!data.isEmpty()) {
                clientCustomData.accept(data);
            }
            if (ack != null) {
                AxionChannel.CHANNEL.sendTo(new ChannelFrames.PlayToServer(ack), context.getNetworkManager(),
                        NetworkDirection.PLAY_TO_SERVER);
            }
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.error("AXION : client : message en jeu non traité — {}", failure.toString());
        }
    }

    /** Chez le serveur : un acquittement, lu sur Netty et repassé au thread du serveur. */
    static void onPlayToServer(ChannelFrames.PlayToServer message, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.setPacketHandled(true);
        ServerPlayer player = context.getSender();
        if (player == null) {
            return;
        }
        context.enqueueWork(() -> {
            PlayerSync sync = SYNCS.get(player.getUUID());
            if (sync != null) {
                NetworkMetrics.GLOBAL.ackReceived();
                sync.onClientFrame(message.frame());
                for (InputMessage input : sync.drainInputs()) {
                    applyInput(player, sync, input);
                }
                applyAzimuth(player, sync, sync.drainAzimuth());
            }
        });
    }

    /**
     * ADR-158 D4 : les entrées d'un joueur, sur le thread du serveur ; une entrée refusée se journalise. Elles attendent
     * leur tick dans la file de leur siège, avec leur séquence (ADR-168 D3).
     */
    private static void applyInput(ServerPlayer player, PlayerSync sync, InputMessage input) {
        String fault = player.serverLevel().getEntity(input.entity()) instanceof AxionEntity assembly
                ? assembly.receiveInput(player, input.seat(), Integer.toUnsignedLong(input.sequence()), input.input(),
                        input.paced())
                : "entrées pour une entité qui n'est pas une assembly";
        if (fault != null) {
            sync.reportInput(fault);
        }
    }

    /**
     * ADR-209, tranche 7 : l'azimut d'un joueur debout sur son siège. D'un siège qu'il n'occupe pas — il vient d'en changer ou
     * d'en descendre —, il s'ignore et se journalise une fois.
     */
    private static void applyAzimuth(ServerPlayer player, PlayerSync sync, dev.axion.net.AzimuthMessage message) {
        if (message != null && !(player.getVehicle() instanceof AxionEntity assembly
                && assembly.getId() == message.entity() && assembly.receiveAzimuth(player, message.azimuth()))) {
            sync.reportInput("azimut pour un siège que le joueur n'occupe pas");
        }
    }

    /**
     * Pose la correction d'un conducteur, calculée à ce tick (ADR-168 D4) : elle part en fin de tick, avant son
     * snapshot. Sur le thread du serveur.
     *
     * @param player le conducteur
     * @param message le message {@code S2C_Correction}, genre compris
     */
    public static void queueCorrection(ServerPlayer player, byte[] message) {
        PlayerSync sync = SYNCS.get(player.getUUID());
        if (sync != null) {
            sync.correct(message);
        }
    }

    /** Le dernier tick où une borne des événements a été journalisée : une fois par seconde au plus. */
    private static long eventsDropLogged = Long.MIN_VALUE;

    /**
     * Pose un événement de contenu émis à ce tick (serveur, ADR-174 D2) : vers les joueurs qui suivent l'assembly, ou
     * vers ses seuls occupants. Il part en fin de tick, après le snapshot. Au-delà de {@code net.events_per_player_tick}
     * pour un joueur, il ne part pas ; le compte le dit, et le journal une fois par seconde.
     *
     * @param assembly l'assembly qui l'émet
     * @param rank son rang dans les événements de la definition
     * @param value sa valeur
     * @param occupantsOnly vrai pour {@code replicate: occupants}
     */
    public static void queueEvent(AxionEntity assembly, int rank, double value, boolean occupantsOnly) {
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null || runtime.outcome() == null || SYNCS.isEmpty()) {
            return;
        }
        int limit = (int) runtime.outcome().config().getInt("net.events_per_player_tick");
        dev.axion.net.EventMessage.Event event = new dev.axion.net.EventMessage.Event(assembly.getId(), rank, value);
        List<ServerPlayer> targets = new ArrayList<>();
        if (occupantsOnly) {
            for (Entity passenger : assembly.getPassengers()) {
                if (passenger instanceof ServerPlayer player) {
                    targets.add(player);
                }
            }
        } else if (assembly.getServer() != null) {
            for (ServerPlayer player : assembly.getServer().getPlayerList().getPlayers()) {
                PlayerSync sync = SYNCS.get(player.getUUID());
                if (sync != null && sync.tracked().contains(assembly.getId())) {
                    targets.add(player);
                }
            }
        }
        for (ServerPlayer player : targets) {
            PlayerSync sync = SYNCS.get(player.getUUID());
            if (sync != null && !sync.event(event, limit)) {
                long tick = assembly.getServer() == null ? 0 : assembly.getServer().getTickCount();
                if (tick - eventsDropLogged >= 20) {
                    eventsDropLogged = tick;
                    LOGGER.warn("AXION : événements de contenu retenus pour {} : plus de {} à ce tick"
                            + " (net.events_per_player_tick)", player.getName().getString(), limit);
                }
            }
        }
    }

    /**
     * Chez le client : envoie les entrées de ce tick (ADR-158 D4).
     *
     * @param connection connexion du client
     * @param entity identifiant réseau de l'assembly
     * @param seat rang du siège
     * @param input les entrées
     * @return leur séquence, non signée, que la prédiction garde (ADR-168 D3) ; -1 sans session AXION, rien n'est
     *     parti
     */
    public static long sendInput(Connection connection, int entity, int seat, VehicleInput input) {
        return sendInput(connection, entity, seat, input, false);
    }

    /**
     * Chez le client : envoie une entrée, et dit si le client règle la file de son siège (ADR-168 D3).
     *
     * @param connection connexion du client
     * @param entity identifiant réseau de l'assembly
     * @param seat rang du siège
     * @param input les entrées
     * @param paced vrai si le client règle la profondeur de la file
     * @return sa séquence, non signée ; -1 sans session AXION
     */
    public static long sendInput(Connection connection, int entity, int seat, VehicleInput input, boolean paced) {
        ClientSession session = connection.channel().attr(CLIENT_SESSION).get();
        if (session == null) {
            return -1;
        }
        AxionChannel.CHANNEL.sendTo(new ChannelFrames.PlayToServer(session.inputFrame(entity, seat, input, paced)),
                connection, NetworkDirection.PLAY_TO_SERVER);
        return session.lastInputSequence();
    }

    /**
     * Chez le client : envoie la place que le joueur porté se connaît (ADR-185 D1) ; rien sans session AXION.
     *
     * @param connection connexion du client
     * @param message sa place sur l'assembly
     */
    public static void sendCarried(Connection connection, dev.axion.net.CarriedMessage message) {
        ClientSession session = connection.channel().attr(CLIENT_SESSION).get();
        if (session != null) {
            AxionChannel.CHANNEL.sendTo(new ChannelFrames.PlayToServer(session.carriedFrame(message)), connection,
                    NetworkDirection.PLAY_TO_SERVER);
        }
    }

    /**
     * Chez le client : envoie l'azimut du joueur debout sur son siège (ADR-209, tranche 7) ; rien sans session AXION.
     *
     * @param connection connexion du client
     * @param message son azimut
     */
    public static void sendAzimuth(Connection connection, dev.axion.net.AzimuthMessage message) {
        ClientSession session = connection.channel().attr(CLIENT_SESSION).get();
        if (session != null) {
            AxionChannel.CHANNEL.sendTo(new ChannelFrames.PlayToServer(session.azimuthFrame(message)), connection,
                    NetworkDirection.PLAY_TO_SERVER);
        }
    }

    /**
     * {@return la place que ce joueur a envoyée, reçue il y a moins de {@code ticks} ticks, ou {@code null}} (ADR-185 D2)
     * Sur le thread du serveur.
     *
     * @param player identifiant du joueur
     * @param ticks son âge au plus
     */
    public static dev.axion.net.AssemblyState.CarriedEntity reportedPlace(UUID player, int ticks) {
        PlayerSync sync = SYNCS.get(player);
        return sync == null ? null : sync.carried(ticks);
    }

    /**
     * Pose ce que le client fait des corrections reçues (ADR-168 D4). Appelé par le code du client, à son démarrage.
     *
     * @param sink appelé sur le thread de Netty, avec la connexion et la correction
     */
    public static void installClientCorrections(
            java.util.function.BiConsumer<Connection, dev.axion.net.CorrectionMessage> sink) {
        clientCorrections = sink;
    }

    /** Ce que le client fait des événements de contenu reçus (ADR-174 D2) ; rien tant que son code ne l'a pas posé. */
    private static volatile java.util.function.Consumer<List<dev.axion.net.EventMessage.Event>> clientEvents =
            events -> { };

    /**
     * Pose ce que le client fait des événements de contenu reçus (ADR-174 D2). Appelé par le code du client, à son
     * démarrage.
     *
     * @param sink appelé sur le thread de Netty, avec les événements d'un message
     */
    public static void installClientEvents(java.util.function.Consumer<List<dev.axion.net.EventMessage.Event>> sink) {
        clientEvents = sink;
    }

    /** Ce que le client fait des poses de pattes reçues (ADR-219 D8) ; rien tant que son code ne l'a pas posé. */
    private static volatile java.util.function.Consumer<List<dev.axion.net.LegsMessage>> clientLegs = messages -> { };

    /**
     * Pose ce que le client fait des poses de pattes reçues (ADR-219 D8). Appelé par le code du client, à son
     * démarrage.
     *
     * @param sink appelé sur le thread de Netty, avec les messages reçus
     */
    public static void installClientLegs(java.util.function.Consumer<List<dev.axion.net.LegsMessage>> sink) {
        clientLegs = sink;
    }

    /** Ce que le client fait des états de dommage reçus (ADR-240 D9) ; rien tant que son code ne l'a pas posé. */
    private static volatile java.util.function.Consumer<List<dev.axion.net.DamageStateMessage.Entry>> clientDamage =
            entries -> { };

    /**
     * Pose ce que le client fait des états de dommage reçus (ADR-240 D9). Appelé par le code du client, à son démarrage.
     *
     * @param sink appelé sur le thread de Netty, avec les entrées d'un message
     */
    public static void installClientDamage(
            java.util.function.Consumer<List<dev.axion.net.DamageStateMessage.Entry>> sink) {
        clientDamage = sink;
    }

    /**
     * Chez le client : les messages de déformation reçus depuis le dernier appel, dans l'ordre (ADR-240).
     *
     * @param connection connexion du client
     * @return les messages ; vide sans session AXION
     */
    public static List<ClientSession.Deform> drainDeformation(Connection connection) {
        ClientSession session = connection.channel().attr(CLIENT_SESSION).get();
        return session == null ? List.of() : session.drainDeform();
    }

    /**
     * Chez le client : envoie les empreintes de ses champs de déformation (R-1677) ; rien sans session AXION.
     *
     * @param connection connexion du client
     * @param digests les empreintes
     */
    public static void sendDigests(Connection connection, dev.axion.net.AckMessage.Digests digests) {
        ClientSession session = connection.channel().attr(CLIENT_SESSION).get();
        if (session != null) {
            AxionChannel.CHANNEL.sendTo(new ChannelFrames.PlayToServer(session.digestsFrame(digests)), connection,
                    NetworkDirection.PLAY_TO_SERVER);
        }
    }

    /** Les impacts que les champs ont pris depuis le dernier envoi, par assembly (ADR-240 D3). Thread du serveur. */
    private static final Map<Integer, List<dev.axion.net.DeformSync.Block>> IMPACTS = new java.util.LinkedHashMap<>();

    private static final dev.axion.forge.DeformFields FIELDS = new dev.axion.forge.DeformFields();

    /**
     * Pose des impacts qu'un champ vient de prendre : ils partent à la fin de ce tick (ADR-240 D3). Thread du serveur.
     *
     * @param block le bloc du natif, d'une assembly de la session
     */
    public static void queueImpacts(dev.axion.physics.DeformNetBlock block) {
        if (!SYNCS.isEmpty()) {
            IMPACTS.computeIfAbsent(block.handleIndex(), key -> new ArrayList<>())
                    .add(new dev.axion.net.DeformSync.Block(block.region(), block.impacts(), block.bytes()));
        }
    }

    /**
     * Le champ d'une assembly a changé sans impact — réparé, relu d'une sauvegarde, refait : chaque joueur qui la suit le
     * recevra en entier (ADR-240 D3). Thread du serveur.
     *
     * @param handle identifiant réseau de l'assembly
     */
    public static void deformationChanged(int handle) {
        IMPACTS.remove(handle);
        for (PlayerSync sync : SYNCS.values()) {
            if (sync.deformation() != null) {
                sync.deformation().changed(handle);
            }
        }
    }

    /**
     * Décide, une fois sa connexion connue, si ce joueur reçoit le champ de déformation (ADR-240 D1, D7) : pas s'il partage le
     * natif du serveur (R-450), ni si son client n'en a pas.
     */
    private static void decideDeformation(ServerPlayer player, PlayerSync sync, AxionConfig config) {
        Connection connection = player.connection.connection;
        ServerPeer peer = connection.channel() == null ? null : connection.channel().attr(SERVER_PEER).get();
        ClientHandshake client = peer == null ? null : peer.client().orElse(null);
        if (connection.isMemoryConnection() || client == null || client.det().kernelVersion() == 0
                || !config.getBoolean("deformation.enabled")) {
            sync.replicateDeformation(null);
            return;
        }
        ServerSnapshot snapshot = RuntimeAccess.get().netSnapshot();
        DetProfile own = snapshot != null ? snapshot.handshake().det() : RuntimeAccess.get().detProfile();
        sync.replicateDeformation(new dev.axion.net.DeformSync(new dev.axion.net.DeformSync.Settings(
                (int) Math.min(Integer.MAX_VALUE, config.getInt("net.max_impacts_per_packet")),
                (int) Math.min(Integer.MAX_VALUE, config.getInt("net.max_deform_snapshots_per_second")),
                (int) Math.min(Integer.MAX_VALUE, config.getInt("net.max_deform_snapshots_per_second_fallback")),
                (int) config.getInt("net.divergence_tolerance"),
                (int) Math.min(Integer.MAX_VALUE, config.getInt("net.digest_interval_ticks"))),
                peer.mode().orElse(dev.axion.net.ReplicationMode.SNAPSHOT),
                String.format(java.util.Locale.ROOT, "profils déterministes : serveur %016x, client %016x",
                        own.profile(), client.det().profile())));
    }

    /** Les étapes de dommage puis le champ de déformation de ce tick vers un joueur, en dernier dans son débit (D11). */
    private static void sendDeformation(ServerPlayer player, PlayerSync sync, long tick, double syncRadius,
            AxionConfig config) {
        if (!sync.deformationDecided()) {
            decideDeformation(player, sync, config);
        }
        List<byte[]> frames = new ArrayList<>(sync.damageFrames(
                handle -> player.serverLevel().getEntity(handle) instanceof AxionEntity assembly
                        ? assembly.partStates().shared() : null,
                SEQUENCE.getAndIncrement() & Integer.MAX_VALUE));
        dev.axion.net.DeformSync deform = sync.deformation();
        if (deform != null) {
            IMPACTS.forEach((handle, blocks) -> deform.impacts(tick, handle, blocks));
            dev.axion.net.DeformSync.Counters sent = deform.counters();
            long[] before = NetworkMetrics.deform(sent);
            frames.addAll(sync.deformFrames(tick, handle -> {
                Entity entity = player.serverLevel().getEntity(handle);
                double distance = entity == null ? Double.NaN : player.distanceTo(entity);
                return distance <= syncRadius ? distance : Double.NaN;
            }, FIELDS, () -> SEQUENCE.getAndIncrement() & Integer.MAX_VALUE));
            NetworkMetrics.GLOBAL.deform(before, sent);
        }
        for (byte[] frame : frames) {
            AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new ChannelFrames.PlayToClient(frame));
        }
    }

    /** Ce que le client fait des données de mods reçues (ADR-190 D3) ; rien tant que son code ne l'a pas posé. */
    private static volatile java.util.function.Consumer<List<dev.axion.net.CustomDataMessage.Entry>> clientCustomData =
            entries -> { };

    /**
     * Pose ce que le client fait des données de mods reçues (ADR-190 D3). Appelé par le code du client, à son
     * démarrage.
     *
     * @param sink appelé sur le thread de Netty, avec les entrées d'un message
     */
    public static void installClientCustomData(
            java.util.function.Consumer<List<dev.axion.net.CustomDataMessage.Entry>> sink) {
        clientCustomData = sink;
    }

    /** Les espaces de noms envoyés écrits depuis le dernier envoi, par assembly (ADR-190 D3). Thread du serveur. */
    private static final java.util.Map<AxionEntity, java.util.Set<String>> CHANGED_DATA = new java.util.LinkedHashMap<>();

    /**
     * Note qu'un mod vient d'écrire, sur une assembly, un espace de noms qui part aux clients (ADR-190 D3) : il partira à
     * la fin de ce tick, tel qu'il sera alors. Sur le thread du serveur.
     *
     * @param assembly l'assembly
     * @param namespace l'espace de noms
     */
    public static void customDataChanged(AxionEntity assembly, String namespace) {
        if (!SYNCS.isEmpty()) {
            CHANGED_DATA.computeIfAbsent(assembly, key -> new java.util.LinkedHashSet<>()).add(namespace);
        }
    }

    /** Pose chez chaque joueur qui les suit les données écrites à ce tick. */
    private static void queueChangedData() {
        for (java.util.Map.Entry<AxionEntity, java.util.Set<String>> changed : CHANGED_DATA.entrySet()) {
            if (changed.getKey().isRemoved()) {
                continue;
            }
            for (String namespace : changed.getValue()) {
                dev.axion.net.CustomDataMessage.Entry entry = changed.getKey().syncedData(namespace);
                for (PlayerSync sync : SYNCS.values()) {
                    sync.customData(entry);
                }
            }
        }
        CHANGED_DATA.clear();
    }

    /**
     * Pose ce que le client fait des états reçus. Appelé par le code du client, à son démarrage.
     *
     * @param sink application des états aux entités du client
     */
    public static void installClientSnapshots(ClientSession.SnapshotSink sink) {
        clientSnapshots = sink;
    }

    /**
     * Chez le client : une entité a quitté le monde du client ; si elle revient, le serveur la renverra en
     * entier.
     *
     * @param connection connexion du client
     * @param entityId identifiant réseau de l'entité
     */
    public static void forgetClientEntity(Connection connection, int entityId) {
        ClientSession session = connection.channel().attr(CLIENT_SESSION).get();
        if (session != null) {
            session.forgetEntity(entityId);
        }
    }

    /**
     * Chez le client : le handshake du serveur de cette connexion.
     *
     * @param connection connexion du client
     * @return le handshake, ou {@code null} s'il n'est pas arrivé
     */
    public static ServerHandshake clientServer(Connection connection) {
        ClientSession session = connection.channel().attr(CLIENT_SESSION).get();
        return session == null ? null : session.server().orElse(null);
    }

    /**
     * Un joueur commence à suivre une entité : son client a reçu l'apparition (Forge publie l'événement
     * après l'avoir envoyée).
     *
     * @param player joueur
     * @param target entité suivie
     */
    public static void onStartTracking(ServerPlayer player, Entity target) {
        if (target instanceof AxionEntity assembly) {
            PlayerSync sync = sync(player);
            if (sync != null) {
                sync.track(target.getId());
                // ADR-190 D3 : les données que des mods font envoyer, telles qu'elles sont quand le suivi commence.
                assembly.syncedData().forEach(sync::customData);
            }
        }
    }

    /**
     * Un joueur cesse de suivre une entité.
     *
     * @param player joueur
     * @param target entité
     */
    public static void onStopTracking(ServerPlayer player, Entity target) {
        PlayerSync sync = SYNCS.get(player.getUUID());
        if (sync != null && target instanceof AxionEntity) {
            sync.untrack(target.getId());
        }
    }

    /**
     * En fin de tick serveur, après l'application des états du natif : le snapshot de chaque joueur
     * (21.5). Une assembly hors de {@code net.sync_radius} n'est pas envoyée ({@code NONE}, R-1662).
     *
     * @param server serveur
     */
    public static void sendSnapshots(MinecraftServer server) {
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null || runtime.outcome() == null) {
            return;
        }
        if (SYNCS.isEmpty()) {
            CHANGED_DATA.clear();
            IMPACTS.clear();
            NetworkMetrics.GLOBAL.tick(new NetworkMetrics.Tick(0, 0, 0, 0, 0, 0, 0, 0));
            return;
        }
        queueChangedData();
        FIELDS.begin(runtime.outcome().context());
        long start = System.nanoTime();
        int players = 0;
        int tracked = 0;
        int snapshots = 0;
        long bytes = 0;
        long delayed = 0;
        long busiest = 0;
        long limited = 0;
        List<ServerPlayer> abusive = new ArrayList<>();
        double syncRadius = runtime.outcome().config().getFloat("net.sync_radius");
        long tick = server.getTickCount();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            PlayerSync sync = SYNCS.get(player.getUUID());
            if (sync == null || player.connection == null) {
                continue;
            }
            players++;
            try {
                // ADR-168 D4 : la correction du conducteur d'abord, dans le même débit.
                if (sync.hasCorrection()) {
                    for (byte[] frame : sync.correctionFrames(SEQUENCE.getAndIncrement() & Integer.MAX_VALUE)) {
                        AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                                new ChannelFrames.PlayToClient(frame));
                    }
                }
                List<byte[]> frames = sync.tick(tick, handle -> {
                    if (!(player.serverLevel().getEntity(handle) instanceof AxionEntity assembly)) {
                        return null;
                    }
                    // ADR-163 D2 : les variables que ce joueur reçoit, selon leur replicate.
                    AssemblyState state = assembly.netStateFor(player);
                    double distance = player.distanceTo(assembly);
                    if (state == null || distance > syncRadius) {
                        return null;
                    }
                    return new SnapshotSender.Candidate(handle, state, SnapshotSender.Frequency.of(state), distance,
                            (float) assembly.distanceScale());
                }, SEQUENCE.getAndIncrement() & Integer.MAX_VALUE);
                for (byte[] frame : frames) {
                    AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                            new ChannelFrames.PlayToClient(frame));
                }
                // ADR-219 D8 : la pose des pattes des marcheurs que ce snapshot porte, à la cadence de leur état.
                for (byte[] frame : sync.legsFrames(tick, walkersSent(player, sync),
                        SEQUENCE.getAndIncrement() & Integer.MAX_VALUE)) {
                    AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                            new ChannelFrames.PlayToClient(frame));
                }
                // ADR-207 D5, ADR-214 D1 : l'échelle des distances et l'environnement de sa dimension, que son monde prédit
                // applique.
                String dimension = player.level().dimension().location().toString();
                double defaultGravity = runtime.defaultGravity();
                sync.dimensionScale(dimension, runtime.distanceScales().setting(dimension).scale(),
                        runtime.environments().resolved(dimension, defaultGravity),
                        dev.axion.physics.EnvironmentTable.Resolved.standard(defaultGravity),
                        runtime.terrains().terrain(dimension).terrain());
                for (byte[] frame : sync.dimensionScaleFrames(SEQUENCE.getAndIncrement() & Integer.MAX_VALUE)) {
                    AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                            new ChannelFrames.PlayToClient(frame));
                }
                // ADR-213 D3 : les densités de fluide du serveur, que son monde prédit prend.
                sync.fluidDensities(runtime.fluidDensities().effective());
                for (byte[] frame : sync.fluidDensityFrames(SEQUENCE.getAndIncrement() & Integer.MAX_VALUE)) {
                    AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                            new ChannelFrames.PlayToClient(frame));
                }
                // ADR-214 D3 : les zones d'environnement de sa dimension, que son monde prédit applique.
                sync.environmentZones(dimension, runtime.zones().version(dimension), runtime.zones().zones(dimension));
                for (byte[] frame : sync.environmentZonesFrames(SEQUENCE.getAndIncrement() & Integer.MAX_VALUE)) {
                    AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                            new ChannelFrames.PlayToClient(frame));
                }
                // ADR-174 D2 : les événements de contenu de ce tick, après le snapshot.
                for (byte[] frame : sync.eventFrames(SEQUENCE.getAndIncrement() & Integer.MAX_VALUE)) {
                    AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                            new ChannelFrames.PlayToClient(frame));
                }
                // ADR-190 D3 : les données de mods qui attendent ce joueur, dans le même débit.
                for (byte[] frame : sync.customDataFrames(SEQUENCE.getAndIncrement() & Integer.MAX_VALUE)) {
                    AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                            new ChannelFrames.PlayToClient(frame));
                }
                // ADR-240 D11 : les étapes de dommage, puis le champ, dans ce que le reste laisse du débit.
                sendDeformation(player, sync, tick, syncRadius, runtime.outcome().config());
                tracked += sync.tracked().size();
                snapshots += frames.isEmpty() ? 0 : 1;
                bytes += sync.lastTickBytes();
                delayed += sync.lastTickDelayed();
                busiest = Math.max(busiest, sync.bytesLastSecond());
                limited += sync.lastTickLimited();
                if (sync.abusive()) {
                    abusive.add(player);
                }
                journal(player.getGameProfile().getName(), sync.drainJournal());
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.error("AXION : snapshot de {} non envoyé — {}", player.getGameProfile().getName(),
                        failure.toString());
            }
        }
        IMPACTS.clear();
        NetworkMetrics.GLOBAL.tick(new NetworkMetrics.Tick(
                players, tracked, snapshots, bytes, delayed, busiest, System.nanoTime() - start, limited));
        // Après le parcours : un joueur qui part en retire un de la liste parcourue (R-1690).
        for (ServerPlayer player : abusive) {
            LOGGER.warn("AXION : {} déconnecté : plus de {} trame(s) par seconde pendant {} s (R-1690)",
                    player.getGameProfile().getName(), runtime.outcome().config().getInt("net.max_packets_per_second"),
                    PlayerSync.ABUSE_SECONDS);
            player.connection.disconnect(Component.literal("AXION : trop de paquets envoyés au serveur (R-1690)"));
        }
    }

    /** {@return les marcheurs que le snapshot de ce tick porte à ce joueur, avec leurs pattes (ADR-219 D8)} */
    private static List<dev.axion.net.LegsMessage.Walker> walkersSent(ServerPlayer player, PlayerSync sync) {
        List<dev.axion.net.LegsMessage.Walker> walkers = new ArrayList<>();
        for (int handle : sync.sender().lastSent()) {
            if (player.serverLevel().getEntity(handle) instanceof AxionEntity assembly
                    && !assembly.legStates().isEmpty()) {
                walkers.add(new dev.axion.net.LegsMessage.Walker(handle, assembly.legStates()));
            }
        }
        return walkers;
    }

    /**
     * {@return la synchronisation d'un joueur, ou {@code null} s'il n'en a pas} Le harnais de joueurs simulés
     * (ADR-150 D8) y lit ce que l'émetteur a envoyé et ce qui lui a été acquitté.
     *
     * @param player identifiant du joueur
     */
    static PlayerSync syncOf(UUID player) {
        return SYNCS.get(player);
    }

    /**
     * {@return l'aller-retour d'un joueur mesuré sur ses snapshots acquittés, en ticks ; {@code -1} sans mesure} Le portage au
     * serveur (ADR-178 D4) en déduit le retard de ce que le client dessine.
     *
     * @param player identifiant du joueur
     */
    public static double roundTripTicks(UUID player) {
        PlayerSync sync = SYNCS.get(player);
        return sync == null ? -1.0 : sync.sender().roundTripTicks();
    }

    /**
     * Pose la synchronisation d'un joueur avant son entrée en jeu, à la place de celle que la configuration
     * donnerait : le harnais de joueurs simulés (ADR-150 D8) y serre le plafond de débit d'un seul joueur.
     *
     * @param player identifiant du joueur
     * @param sync sa synchronisation
     */
    static void installSync(UUID player, PlayerSync sync) {
        SYNCS.put(player, sync);
    }

    /** {@return la synchronisation d'un joueur, créée à son premier besoin ; {@code null} sans runtime} */
    private static PlayerSync sync(ServerPlayer player) {
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null || runtime.outcome() == null) {
            return null;
        }
        // Le suivi commence pendant l'entrée du joueur, avant PlayerLoggedInEvent : d'où la création au
        // premier besoin.
        return SYNCS.computeIfAbsent(player.getUUID(), uuid -> {
            AxionConfig config = runtime.outcome().config();
            return new PlayerSync(new SnapshotSender((int) config.getInt("net.snapshot_rate_hz"),
                    config.getInt("net.max_bytes_per_second_per_player")),
                    (int) config.getInt("net.max_packets_per_second"));
        });
    }

    /**
     * Un joueur entre en jeu, sur le thread du serveur : son mode de réplication est journalisé une fois,
     * avec sa cause (5.12bis), et le registre lui est renvoyé s'il ne tient pas le registre courant.
     *
     * @param player joueur entré
     */
    public static void onPlayerLoggedIn(ServerPlayer player) {
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null || player.connection == null) {
            return;
        }
        try {
            String name = player.getGameProfile().getName();
            Connection connection = player.connection.connection;
            ServerPeer peer = connection.channel().attr(SERVER_PEER).get();
            ServerSnapshot snapshot = runtime.netSnapshot();
            if (peer == null) {
                if (snapshot != null) {
                    LOGGER.warn("AXION : {} est entré sans répondre au handshake AXION", name);
                }
                return;
            }
            journal(name, peer.drainJournal());
            runtime.onPeerJoined(player.getStringUUID(), peer);
            LOGGER.info("AXION : réplication avec {} : {}", name, peer.describe());
            if (snapshot != null && peer.needsRegistry(snapshot, connection.isMemoryConnection())) {
                sendRegistry(player, snapshot);
                LOGGER.info("AXION : registre renvoyé en jeu à {} : il ne tenait pas le registre courant", name);
            }
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.error("AXION : entrée en jeu non traitée — {}", failure.toString());
        }
    }

    /**
     * Un joueur quitte le serveur.
     *
     * @param player joueur parti
     */
    public static void onPlayerLoggedOut(ServerPlayer player) {
        SYNCS.remove(player.getUUID());
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime != null) {
            runtime.onPeerLeft(player.getStringUUID());
        }
    }

    /** À l'arrêt du serveur : les synchronisations de ses joueurs s'oublient. */
    public static void onServerStopping() {
        SYNCS.clear();
        IMPACTS.clear();
    }

    /**
     * Après un rechargement des definitions, sur le thread du serveur : un registre qui a changé
     * repart vers chaque joueur distant (21.4, {@code S2C_Registry} « login / reload »).
     *
     * @param before instantané d'avant le rechargement, ou {@code null}
     * @param after instantané d'après, ou {@code null}
     */
    public static void onRegistryReloaded(ServerSnapshot before, ServerSnapshot after) {
        if (after == null || !after.hasRegistry()
                || (before != null && RegistryAck.of(before.registry()).matches(after.registry()))) {
            return;
        }
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return;
        }
        try {
            int sent = 0;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (player.connection != null && !player.connection.connection.isMemoryConnection()) {
                    sendRegistry(player, after);
                    sent++;
                }
            }
            if (sent > 0) {
                LOGGER.info("AXION : registre rechargé renvoyé à {} joueur(s) distant(s)", sent);
            }
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.error("AXION : renvoi du registre rechargé non traité — {}", failure.toString());
        }
    }

    private static void sendRegistry(ServerPlayer player, ServerSnapshot snapshot) {
        int sequence = SEQUENCE.getAndIncrement() & Integer.MAX_VALUE;
        for (byte[] frame : snapshot.registryFrames(sequence)) {
            NetworkMetrics.GLOBAL.registrySent(frame.length);
            AxionChannel.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new ChannelFrames.PlayToClient(frame));
        }
    }

    private static ClientSession clientSession(Connection connection) {
        Attribute<ClientSession> attribute = connection.channel().attr(CLIENT_SESSION);
        ClientSession session = attribute.get();
        if (session != null) {
            return session;
        }
        AxionRuntime runtime = RuntimeAccess.get();
        ClientSession created = new ClientSession(runtime.netCompression(), runtime.detProfile(),
                runtime::applyRemoteRegistry, states -> clientSnapshots.apply(states), RequiredAddons::installed);
        ClientSession raced = attribute.setIfAbsent(created);
        return raced == null ? created : raced;
    }

    /**
     * {@return le pair d'une connexion, côté serveur, créé à son premier besoin} Le harnais de joueurs
     * simulés (ADR-150 D8) y rejoue la connexion AXION avant l'entrée en jeu.
     *
     * @param connection connexion d'un client
     */
    static ServerPeer serverPeer(Connection connection) {
        Attribute<ServerPeer> attribute = connection.channel().attr(SERVER_PEER);
        ServerPeer peer = attribute.get();
        if (peer != null) {
            return peer;
        }
        AxionRuntime runtime = RuntimeAccess.get();
        ServerSnapshot snapshot = runtime.netSnapshot();
        DetProfile det = snapshot != null ? snapshot.handshake().det() : runtime.detProfile();
        ServerPeer created = new ServerPeer(det,
                "snapshot".equals(runtime.outcome().config().getString("net.deform_replication")));
        ServerPeer raced = attribute.setIfAbsent(created);
        return raced == null ? created : raced;
    }

    private static void journal(String who, List<String> lines) {
        for (String line : lines) {
            if (line.startsWith("E-")) {
                NetworkMetrics.GLOBAL.rejected(1);
                LOGGER.warn("AXION : {} : {}", who, line);
            } else {
                LOGGER.info("AXION : {} : {}", who, line);
            }
        }
    }
}
