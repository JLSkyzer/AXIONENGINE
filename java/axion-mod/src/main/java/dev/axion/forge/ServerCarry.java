package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.bridge.NativeBridge;
import dev.axion.entity.BodyFrame;
import dev.axion.entity.CarriedPlace;
import dev.axion.net.AssemblyState;
import dev.axion.physics.SurfaceCarry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le transport au serveur (ADR-178 D4, CAP-14) : à la fin de chaque tick, chaque entité posée sur une assembly est déplacée de ce
 * que son support a bougé.
 *
 * <p><b>Les joueurs.</b> Un joueur envoie ses positions : le serveur ne les calcule pas, il les <b>juge</b>. Son client le porte à la
 * pose qu'il <b>dessine</b>, en retard de son aller-retour et du délai d'interpolation ; le serveur cherche donc le support dans les
 * poses qu'il a gardées (la dernière seconde), à partir du retard estimé — l'aller-retour mesuré sur les snapshots acquittés, la
 * latence de vanilla avant le premier —, par une sonde sous ses pieds de
 * {@code net.carry_tolerance}. Trouvé, le déplacement du support à ce retard entre dans la position du joueur <b>et</b> dans les
 * références de vanilla ({@code firstGood}, {@code lastGood}), si bien que le mouvement que le joueur annonce ensuite se lit comme le
 * sien ; sa collision se juge contre l'assembly à la même pose ; et il n'est pas compté comme volant. Sans support, rien ne change :
 * la détection de vol de vanilla reste entière.
 *
 * <p><b>Les autres entités</b>, que le serveur déplace lui-même : leur support vient de leur collision (D2), et le pas de la
 * simulation les emmène aussitôt fait ({@link #followStep}), au plus {@code physics.carry_max_entities} par assembly. Au tick
 * suivant, leur propre mouvement part donc de leur place sur le corps, contre la pose où il est : ce qui rend le support est ce
 * qu'elles font <b>sur</b> le corps, jamais la vitesse du corps (T-1211).
 *
 * <p>Dans les deux cas, la place de l'entité dans le corps se retient avant le pas de la simulation : la physique voit une
 * entité portée <b>là où elle est sur son support aujourd'hui</b> ({@link EntityPresenceBridge#candidateOf}).
 *
 * <p><b>Les surfaces mobiles</b> (ADR-216 D7, R-639) : posée sur une face qu'une surface entraîne, l'entité avance en plus de
 * {@code vitesse × 1/20 s}, par un déplacement que les blocs et les assemblies arrêtent ; un joueur, de même, au retard où il est
 * porté — son client fait le même pas, et le serveur le juge avec. Le proxy de l'entité ne suit que son point d'appui : le
 * solveur n'entraîne pas un proxy (R-638), il ne glisse donc pas sur la bande et ne tire ni ne retient le convoyeur.
 *
 * <p>Chaque assembly apprend enfin qui elle a porté ce tick, et où (ADR-184 D1), au plus
 * {@code physics.carry_max_entities} entités, les joueurs d'abord : ses snapshots le disent aux clients, qui les dessinent
 * sur le corps qu'ils dessinent. Pour un joueur, c'est la place qu'il a envoyée (ADR-185 D1), quand la position jugée la
 * confirme ({@link CarriedPlace}) ; sinon, celle que le serveur calcule, et le refus se compte.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ServerCarry {

    /** Combien de retards autour de l'estimation on essaie, de part et d'autre. */
    private static final int LAG_SEARCH = 4;

    /** La portée de la sonde, au-delà de la tolérance : le tremblement d'un corps posé. */
    private static final double PROBE_SLACK = CarrySupports.SETTLE_SLACK;

    /** L'enfoncement au-delà duquel une entité portée ressort de son corps porteur, en blocs : plus que le jeu d'un contact. */
    private static final double SUNK = 1.0e-3;

    /** Millisecondes d'un tick. */
    private static final double TICK_MILLIS = 50.0;

    /** Une place envoyée sert moins de tant de ticks après sa réception (ADR-185 D2). */
    private static final int PLACE_FRESH_TICKS = 5;

    private static final AtomicLong REFUSED_PLACES = new AtomicLong();

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION portage");

    /** Vrai tant que le palier du gouverneur coupe le transport des entités autres que les joueurs : dit une fois par coupe. */
    private static boolean cut;

    private ServerCarry() {}

    /** @param event la fin d'un tick du serveur ; avant le pas de la simulation, qui est au dernier rang */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || AssemblyIndex.total() == 0) {
            return;
        }
        AuthoritativeThread.require();
        for (ServerLevel level : event.getServer().getAllLevels()) {
            List<AxionEntity> assemblies = AssemblyIndex.all(level);
            if (assemblies.isEmpty()) {
                continue;
            }
            for (AxionEntity assembly : assemblies) {
                assembly.rememberCarryPoses();
            }
            if (AxionEntities.entityPush()) {
                pushByDriven(level, assemblies);
            }
            Map<AxionEntity, List<AssemblyState.CarriedEntity>> riders = new HashMap<>();
            if (AxionEntities.carry()) {
                for (ServerPlayer player : level.players()) {
                    carryPlayer(player, assemblies);
                    note(riders, player);
                }
                // ADR-178 D7 : au deuxième palier, le gouverneur coupe le transport des entités autres que les joueurs ;
                // jamais la collision ni celui d'un joueur. ADR-216 Q4 : celui des surfaces mobiles aussi — elles s'arrêtent.
                int degradation = AxionEntities.degradationLevel();
                if (degradation < 2) {
                    carryOthers(level, riders);
                } else {
                    holdOthers(level, degradation);
                }
            }
            for (AxionEntity assembly : assemblies) {
                assembly.carriedOnNet(AssemblyState.Carried.of(riders.getOrDefault(assembly, List.of())));
            }
        }
        if (cut && AxionEntities.degradationLevel() < 2) {
            cut = false;
            LOGGER.info("AXION : le transport des entités autres que les joueurs reprend, surfaces mobiles comprises");
        }
    }

    /**
     * Sous le palier qui coupe le transport des entités autres que les joueurs (ADR-178 D7, ADR-216 Q4) : elles restent où
     * elles sont, et leur support le dit au diagnostic ; la coupe se dit une fois au journal.
     */
    private static void holdOthers(ServerLevel level, int degradation) {
        int held = 0;
        for (Map.Entry<Entity, CarrySupports.Support> entry : CarrySupports.serverEntries()) {
            Entity entity = entry.getKey();
            CarrySupports.Support support = entry.getValue();
            if (entity instanceof Player || entity.level() != level || !support.current()) {
                continue;
            }
            support.drove(support.drive().withheld(SurfaceCarry.Reason.GOVERNOR), new double[3]);
            support.standOn(null);
            held++;
        }
        if (held > 0 && !cut) {
            cut = true;
            LOGGER.warn("AXION : le palier {} du gouverneur coupe le transport de {} entité(s) autre(s) que les joueurs ;"
                    + " elles s'arrêtent, sur les surfaces mobiles comme ailleurs (ADR-178 D7, ADR-216 Q4)", degradation, held);
        }
    }

    /** Note une entité portée ce tick pour les snapshots de son assembly (ADR-184 D1), dans la limite par assembly. */
    private static void note(Map<AxionEntity, List<AssemblyState.CarriedEntity>> riders, Entity entity) {
        CarrySupports.Support support = CarrySupports.of(entity);
        double[] local = support == null ? null : support.local();
        if (local == null) {
            return;
        }
        List<AssemblyState.CarriedEntity> carried = riders.computeIfAbsent(support.assembly(), a -> new ArrayList<>());
        long cap = Math.min(AxionEntities.carryMaxEntities(), AssemblyState.Carried.MAX);
        if (carried.size() < cap) {
            double[] said = entity instanceof ServerPlayer player ? said(player, support) : null;
            carried.add(AssemblyState.CarriedEntity.of(entity.getId(), support.body(), said == null ? local : said));
        }
    }

    /**
     * {@return la place que ce joueur a envoyée sur ce support, que sa position confirme, ou {@code null}} (ADR-185 D2) Une
     * place envoyée pour ce support que la position ne confirme à aucun retard se compte ; l'absence de place, ou une place
     * d'un autre support — le temps d'un changement —, non.
     */
    static double[] said(ServerPlayer player, CarrySupports.Support support) {
        AssemblyState.CarriedEntity place =
                dev.axion.forge.net.AxionNetwork.reportedPlace(player.getUUID(), PLACE_FRESH_TICKS);
        if (place == null || place.entity() != support.assembly().getId() || place.body() != support.body()) {
            return null;
        }
        double[] local = place.local();
        if (CarriedPlace.agrees(support.assembly()::carryPoses, support.body(), local,
                new double[] {player.getX(), player.getY(), player.getZ()}, AxionEntities.carryTolerance())) {
            return local;
        }
        REFUSED_PLACES.incrementAndGet();
        return null;
    }

    /** {@return les places envoyées par des joueurs que leur position n'a pas confirmées, depuis le lancement} */
    static long refusedPlaces() {
        return REFUSED_PLACES.get();
    }

    /**
     * {@return de combien de ticks ce que ce joueur voit des assemblies est en retard sur le serveur, estimé} La latence de
     * vanilla se mesure toutes les quinze secondes, et vaut zéro à la connexion : l'aller-retour des snapshots d'AXION, lui,
     * se mesure à chaque acquittement. Un retard trouvé n'est jamais gardé contre la mesure.
     */
    static int lagOf(ServerPlayer player) {
        double measured = dev.axion.forge.net.AxionNetwork.roundTripTicks(player.getUUID());
        double roundTrip = measured >= 0.0 ? measured : player.latency / TICK_MILLIS;
        return (int) Math.round(roundTrip + AxionEntities.interpolationDelayMillis() / TICK_MILLIS);
    }

    /** Un joueur : son support se cherche dans les poses gardées, puis il est porté et ses références suivent. */
    private static void carryPlayer(ServerPlayer player, List<AxionEntity> assemblies) {
        // « Au sol » n'est pas demandé : à chaque tick, vanilla fait bouger le joueur dans sa propre simulation puis le remet
        // (doTick), contre la pose du moment tant qu'il n'a pas de support — l'exiger le perdait pour de bon à grande vitesse.
        // La sonde fait foi.
        if (player.isSpectator() || player.isPassenger() || player.noPhysics || !player.isAlive()
                || player.getAbilities().flying || player.isFallFlying() || player.connection == null) {
            CarrySupports.clear(player);
            return;
        }
        double tolerance = AxionEntities.carryTolerance();
        int estimate = lagOf(player);
        AABB box = player.getBoundingBox();
        List<AxionEntity> near = new ArrayList<>(assemblies.size());
        for (AxionEntity assembly : assemblies) {
            // L'emprise, élargie de ce qu'une assembly parcourt en une seconde à 40 m/s : sa pose d'il y a une seconde compte.
            if (assembly.getBoundingBox().inflate(40.0).intersects(box)) {
                near.add(assembly);
            }
        }
        for (int step = 0; step <= 2 * LAG_SEARCH; step++) {
            // L'estimation d'abord, puis de part et d'autre : 0, +1, -1, +2, -2…
            int lag = estimate + (step % 2 == 1 ? (step + 1) / 2 : -(step / 2));
            if (lag < 0 || lag >= AxionEntity.CARRY_HISTORY - 1) {
                continue;
            }
            for (AxionEntity assembly : near) {
                double[] touched = probe(assembly, assembly.carryPoses(lag), box, tolerance + PROBE_SLACK);
                if (touched != null) {
                    int body = (int) touched[1];
                    CarrySupports.landAt(player, assembly, body, lag, (int) touched[6],
                            new double[] {touched[3], touched[4], touched[5]});
                    shift(player, assembly, body, lag);
                    return;
                }
            }
        }
        CarrySupports.clear(player);
    }

    /**
     * Déplace le joueur, et les références de position de vanilla, de ce que le corps a bougé à ce retard, puis du pas de la
     * surface mobile sous lui (ADR-216 D7) : le même que son client fait, si bien que le mouvement qu'il annonce ensuite se lit
     * comme le sien — marcher à contresens d'un tapis s'en déduit.
     */
    private static void shift(ServerPlayer player, AxionEntity assembly, int body, int lag) {
        int after = Math.max(lag - 1, 0);
        double[] before = assembly.carryPoses(after + 1);
        double[] now = assembly.carryPoses(after);
        if (before == null || now == null) {
            return;
        }
        double[] local = BodyFrame.toLocal(before, body, player.getX(), player.getY(), player.getZ());
        double[] world = BodyFrame.toWorld(now, body, local);
        double dx = world[0] - player.getX();
        double dy = world[1] - player.getY();
        double dz = world[2] - player.getZ();
        player.setPos(world[0], world[1], world[2]);
        Vec3 driven = drive(player, CarrySupports.of(player), now);
        dx += driven.x;
        dy += driven.y;
        dz += driven.z;
        keep(player, assembly, now, body);
        player.connection.firstGoodX += dx;
        player.connection.firstGoodY += dy;
        player.connection.firstGoodZ += dz;
        player.connection.lastGoodX += dx;
        player.connection.lastGoodY += dy;
        player.connection.lastGoodZ += dz;
        player.connection.clientIsFloating = false;
        player.connection.aboveGroundTickCount = 0;
    }

    /**
     * Les entités que le serveur déplace lui-même, dans la limite par assembly : leur tick est fait, contre la pose où le corps
     * est encore. Le pas de la surface mobile sous elles, leur place, et la pose dont {@link #followStep} les emmènera.
     */
    private static void carryOthers(ServerLevel level, Map<AxionEntity, List<AssemblyState.CarriedEntity>> riders) {
        long cap = AxionEntities.carryMaxEntities();
        Map<AxionEntity, Integer> carried = new HashMap<>();
        for (Map.Entry<Entity, CarrySupports.Support> entry : CarrySupports.serverEntries()) {
            Entity entity = entry.getKey();
            CarrySupports.Support support = entry.getValue();
            if (entity instanceof Player || entity.level() != level) {
                continue;
            }
            if (entity.isRemoved() || entity.isPassenger() || !support.current()) {
                CarrySupports.clear(entity);
                continue;
            }
            double[] now = support.assembly().carryPoses(0);
            support.standOn(null);
            if (carried.merge(support.assembly(), 1, Integer::sum) > cap) {
                // Au-delà de la limite, ni portée ni entraînée : le diagnostic le dit.
                support.drove(support.assembly().surfaceDrive(now, support.body(), support.collider(), support.normal())
                        .withheld(SurfaceCarry.Reason.OVER_CAP), new double[3]);
                continue;
            }
            if (now == null) {
                continue;
            }
            drive(entity, support, now);
            keep(entity, support.assembly(), now, support.body());
            surface(entity, support, now);
            note(riders, entity);
            support.standOn(now);
        }
    }

    /**
     * Le pas de la simulation est fait et les corps sont à leur pose neuve : chaque entité portée, hors joueurs, suit le sien
     * d'autant, à la même place (ADR-178, précision du 2026-12-25). Avant son propre tick, comme un client porte son joueur (D3) :
     * portée après, elle avait un tick de retard sur son corps, sa chute se jugeait contre un corps qui n'était plus sous elle, et
     * la vitesse du corps décidait du support.
     *
     * <p>Les blocs arrêtent ce pas comme la poussée (R-711) : le corps ne met personne dans un mur. Même un corps au repos y
     * glissait son porté de quelques milliardièmes de bloc par tick, et au-delà de 1e-7 Minecraft ne voit plus le mur : la
     * bande d'un tapis l'y menait à travers.
     */
    static void followStep() {
        for (Map.Entry<Entity, CarrySupports.Support> entry : CarrySupports.serverEntries()) {
            Entity entity = entry.getKey();
            CarrySupports.Support support = entry.getValue();
            double[] before = support.takeStoodOn();
            if (before == null || entity.isRemoved() || entity.isPassenger() || !support.current()) {
                continue;
            }
            double[] now = support.assembly().collisionPoses();
            if (now == null || java.util.Arrays.equals(before, now)) {
                continue;
            }
            double[] world = BodyFrame.toWorld(now, support.body(),
                    BodyFrame.toLocal(before, support.body(), entity.getX(), entity.getY(), entity.getZ()));
            Vec3 step = new Vec3(world[0] - entity.getX(), world[1] - entity.getY(), world[2] - entity.getZ());
            entity.setPos(entity.position().add(
                    Entity.collideBoundingBox(entity, step, entity.getBoundingBox(), entity.level(), List.of())));
        }
    }

    /**
     * Ressort une entité qui est dans son corps porteur (ADR-216, précision du 2026-12-23) : sa place est fixe dans le repère du
     * corps, sa boîte reste droite, et un corps qui penche y enfonce son coin. Sa place retenue par {@link #keep}, elle, est posée
     * sur le corps : l'entité y remonte, à la verticale. Un joueur se place chez son client.
     */
    private static void surface(Entity entity, CarrySupports.Support support, double[] poses) {
        double[] place = support.local();
        if (place == null) {
            return;
        }
        double feet = BodyFrame.toWorld(poses, support.body(), place)[1];
        if (feet > entity.getY() + SUNK) {
            entity.setPos(entity.getX(), feet, entity.getZ());
        }
    }

    /**
     * Le pas de la surface mobile sous une entité portée (ADR-216 D7) : {@code vitesse × 1/20 s}, arrêté par les blocs et les
     * assemblies ; ce qu'elle a parcouru se retient, pour le diagnostic.
     *
     * @param entity l'entité, déjà portée du mouvement de son corps
     * @param support son support
     * @param poses les poses des corps à laquelle elle est portée
     * @return ce qu'elle a parcouru sur la surface
     */
    private static Vec3 drive(Entity entity, CarrySupports.Support support, double[] poses) {
        if (support == null) {
            return Vec3.ZERO;
        }
        SurfaceCarry.Drive drive = support.assembly().surfaceDrive(poses, support.body(), support.collider(),
                support.normal());
        if (!drive.driven()) {
            support.drove(drive, new double[3]);
            return Vec3.ZERO;
        }
        Vec3 moved = AssemblyCollision.drive(entity, drive.perTick());
        support.drove(drive, new double[] {moved.x / SurfaceCarry.TICK_SECONDS, moved.y / SurfaceCarry.TICK_SECONDS,
            moved.z / SurfaceCarry.TICK_SECONDS});
        return moved;
    }

    /**
     * Sort les entités des assemblies menées qui avancent contre elles (ADR-183 D4). Le contact de R-614 pousse celles
     * que la physique voit ({@link EntityPresenceBridge#eligible}) contre une assembly simulée ; une assembly figée,
     * cinématique, n'en a aucun contre elles. Les mêmes sont sorties comme un joueur chez son client (ADR-178 D5) : la
     * plus courte sortie, bornée, arrêtée par les blocs. Ce qu'elle porte est transporté, pas poussé.
     */
    private static void pushByDriven(ServerLevel level, List<AxionEntity> assemblies) {
        for (AxionEntity assembly : assemblies) {
            // Immobile, elle ne pousse plus rien : ses collisions suffisent.
            if (!assembly.isFrozen() || assembly.netSleeping()) {
                continue;
            }
            for (Entity entity : level.getEntities(assembly, assembly.getBoundingBox().inflate(0.1),
                    entity -> !(entity instanceof Player) && EntityPresenceBridge.eligible(entity))) {
                CarrySupports.Support support = CarrySupports.of(entity);
                if (support != null && support.assembly() == assembly) {
                    continue;
                }
                net.minecraft.world.phys.Vec3 push = AssemblyCollision.pushOut(entity);
                if (push != null) {
                    entity.setPos(entity.position().add(push));
                }
            }
        }
    }

    /**
     * Retient la place d'une entité portée dans le corps qui la porte, <b>posée sur lui</b> (ADR-178 D6, précision du
     * 2026-12-13) : ni au-dessus, ni dedans. La sonde reconnaît un support jusqu'à {@code net.carry_tolerance} sous les pieds,
     * et la place d'un joueur, jugée sur une pose en retard, peut flotter au-dessus du corps ; un proxy reposé chaque tick
     * sans vitesse ne tombe que de {@code g·dt²/2} (1,2 cm) : plus haut, il ne touchait jamais ce qui le portait et ne pesait
     * rien. À l'inverse, la place est fixe dans le repère du corps mais la boîte reste droite : un corps qui penche y enfonce
     * son coin amont, et le proxy enfoncé le repoussait bien au-delà de son poids. La place retenue — celle du proxy et celle
     * que les snapshots envoient — est donc posée sur le corps porteur <b>à la pose du dernier tick</b>, celle où le proxy se
     * pose ; la position de l'entité ne change pas. Posée sur la pose en retard à laquelle un joueur est porté, la boîte
     * s'appuyait sur un corps qui avait déjà tourné : une force en retard de deux ou trois ticks, qui faisait osciller sans fin un
     * bras tenu par un ressort. Le point où la boîte s'appuie — son coin d'amont sur un corps penché — se retient avec la place :
     * le proxy va à sa vitesse ({@link dev.axion.physics.CarriedMotion}).
     *
     * @param entity l'entité, déjà déplacée
     * @param assembly l'assembly porteuse
     * @param poses la pose des corps à laquelle sa position se rapporte : celle du retard d'un joueur, celle du tick sinon
     * @param body le rang du corps porteur
     */
    private static void keep(Entity entity, AxionEntity assembly, double[] poses, int body) {
        CarrySupports.Support support = CarrySupports.of(entity);
        double[] now = assembly.carryPoses(0);
        if (support == null || now == null) {
            return;
        }
        double[] here = BodyFrame.toWorld(now, body,
                BodyFrame.toLocal(poses, body, entity.getX(), entity.getY(), entity.getZ()));
        AABB box = entity.getBoundingBox()
                .move(here[0] - entity.getX(), here[1] - entity.getY(), here[2] - entity.getZ());
        double[] contact = new double[4];
        double[] settled = CarrySupports.settled(assembly, now, body, box, contact);
        support.place(java.util.Arrays.copyOfRange(settled, 0, 3), java.util.Arrays.copyOfRange(settled, 3, 6));
        // ADR-216 D7 : la face où elle s'appuie à la pose du tick dit la surface qui l'entraînera au suivant.
        support.touch(body, (int) contact[0], new double[] {contact[1], contact[2], contact[3]});
    }

    /**
     * {@return ce que la sonde rencontre sous la boîte, sur une surface qui se marche — la réponse du balayage : le corps, la
     * normale, le collider —, ou {@code null}}
     */
    private static double[] probe(AxionEntity assembly, double[] poses, AABB box, double reach) {
        long key = assembly.collisionKey();
        if (poses == null || key == 0L || !assembly.carries()) {
            return null;
        }
        double[] input = {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, 0.0, -reach, 0.0};
        double[] out = new double[NativeBridge.COLLIDE_OUTPUT];
        int code = AxionEntities.collider(assembly).collide(key, NativeBridge.COLLIDE_SWEEP, poses,
                poses.length / NativeBridge.COLLIDE_POSE, input, out);
        return code == NativeBridge.OK && out[0] > 0.5 && out[4] >= AssemblyCollision.WALKABLE ? out : null;
    }
}
