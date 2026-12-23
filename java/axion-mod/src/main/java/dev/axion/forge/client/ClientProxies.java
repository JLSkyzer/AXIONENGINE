package dev.axion.forge.client;

import dev.axion.asset.DefinitionCompiler;
import dev.axion.definition.Definition;
import dev.axion.entity.BodyFrame;
import dev.axion.forge.AxionEntity;
import dev.axion.forge.CarrySupports;
import dev.axion.forge.EntityPresenceBridge;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.net.CarriedTrack;
import dev.axion.net.Interpolation;
import dev.axion.net.ServerClock;
import dev.axion.physics.CarriedMotion;
import dev.axion.physics.EntityProxySelector;
import dev.axion.physics.PredictedWorld;
import dev.axion.physics.SimCommandStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.joml.Quaternionf;
import org.joml.Vector3d;

/**
 * Les proxies du monde prédit (ADR-168 D1, R-1680, précision 6c-C2) : ce que le véhicule prédit peut heurter, hors des
 * blocs.
 *
 * <ul>
 *   <li>Les autres assemblies proches, avec leurs vrais colliders, tous leurs corps cinématiques, chacun posé à chaque
 *       pas — rejeux compris — à sa pose au tick du serveur où s'applique l'entrée du pas, telle que ses snapshots la
 *       donnent : interpolée, ou extrapolée au plus de {@code net.extrapolation_max_ms}.</li>
 *   <li>Les entités vanilla proches, comme au serveur (R-614) : les mêmes règles d'éligibilité et de forme, leur boîte
 *       avancée de leur vitesse jusqu'au tick du pas.</li>
 * </ul>
 *
 * <p>Le choix se refait à chaque pas d'une entrée neuve, dans {@code net.prediction_proxy_radius} autour du véhicule.
 * Le proxy d'une assembly qui lit une autre definition — un autre facteur d'échelle, un contenu rechargé (ADR-189 D4) —
 * est retiré à ce pas et refait au suivant. Thread du client seul.
 */
final class ClientProxies {

    /** Un proxy d'assembly vivant dans le monde prédit : son handle est l'id de son entité. */
    private record Proxy(AxionEntity entity, int rootNode) {}

    /** Ce qui porte une entité, et sa place dans le repère d'un de ses corps. */
    private record Carried(AxionEntity assembly, int body, double[] local, long tick) {}

    /** Les poses d'un corps d'une assembly prédite avant un pas : celle du tick d'avant, et celle d'avant elle. */
    interface PredictedBodies {

        /**
         * {@return les deux poses, de sept valeurs chacune, la plus récente d'abord, ou {@code null} si elles ne sont pas
         * connues}
         *
         * @param assembly l'assembly prédite
         * @param node le node racine du corps
         */
        double[][] poses(AxionEntity assembly, int node);
    }

    private final AxionRuntime runtime;
    private final long dimension;
    private final Map<Integer, Proxy> assemblies = new LinkedHashMap<>();
    /** Ce sur quoi chaque proxy est bâti. */
    private final dev.axion.net.PredictedBuilds builds = new dev.axion.net.PredictedBuilds();
    /** Les commandes des surfaces mobiles des proxies que le monde prédit a reçues (ADR-216 D6). */
    private final dev.axion.physics.SurfaceSync surfaces = new dev.axion.physics.SurfaceSync();
    /** Les voies que portent les proxies, et les commandes que le monde prédit en a reçues (ADR-218 D9). */
    private final dev.axion.physics.ModelRailSync rails = new dev.axion.physics.ModelRailSync();
    private List<SimCommandStream.EntityProxy> entities = List.of();
    private List<SimCommandStream.EntityProxy> posed = List.of();
    /** Les entités qu'une assembly du monde prédit porte, par identifiant réseau (R-717). */
    private Map<Integer, Carried> carried = Map.of();
    /**
     * Le point où la boîte de chaque entité portée s'appuie, dans le repère de son corps, au dernier choix : son proxy va à la
     * vitesse de ce point, comme au serveur (précision d'ADR-178 du 2026-12-13).
     */
    private Map<Integer, double[]> bearings = Map.of();
    /** Les assemblies prédites au dernier choix : le véhicule et ses membres. */
    private Set<AxionEntity> predicted = Set.of();

    /**
     * @param runtime le runtime du client, qui tient les definitions compilées
     * @param dimension la dimension du monde prédit
     */
    ClientProxies(AxionRuntime runtime, long dimension) {
        this.runtime = runtime;
        this.dimension = dimension;
    }

    /**
     * {@return vrai si cette assembly est posée en proxy} Un membre de l'ensemble n'entre au monde prédit qu'une fois son
     * proxy retiré : la frontière applique les créations d'un flux avant ses retraits (ADR-171, 8e), et le même rang
     * créé puis retiré dans un pas y serait perdu.
     *
     * @param id l'identifiant réseau de l'assembly
     */
    boolean holds(int id) {
        return assemblies.containsKey(id);
    }

    /** {@return les proxies bâtis sur une definition qui n'est plus celle que lit leur assembly} */
    int stale() {
        return builds.outdated(id -> assemblies.get(id).entity().readDefinition()).size();
    }

    /**
     * Refait le choix des proxies, au pas d'une entrée neuve : les assemblies entrées dans le rayon naissent proxies, celles
     * qui en sortent ou disparaissent sont retirées ; les entités vanilla sont relevées.
     *
     * @param level le niveau du client
     * @param vehicle le véhicule prédit, posé à sa pose prédite
     * @param speed sa vitesse prédite, en m/s
     * @param radius {@code net.prediction_proxy_radius}, en blocs
     * @param assemblyRadius jusqu'où poser les autres assemblies, en blocs, s'il dépasse {@code radius} : la bande de
     *     l'échelle des distances, qu'elles comptent pour elle comme au serveur (ADR-207 D5, A178) ; les entités restent
     *     à {@code radius}
     * @param excluded les assemblies prédites avec le véhicule, ou qui viennent de l'être (ADR-171 D7) : jamais proxies
     * @param together le véhicule et les membres de son ensemble, prédits : ce qu'ils portent se pose sur leurs poses
     * @return les créations et retraits à soumettre
     */
    SimCommandStream select(ClientLevel level, AxionEntity vehicle, double speed, double radius, double assemblyRadius,
            java.util.Set<Integer> excluded, Set<AxionEntity> together) {
        SimCommandStream out = new SimCommandStream();
        AABB around = vehicle.getBoundingBox().inflate(radius);
        AABB assembliesAround = vehicle.getBoundingBox().inflate(Math.max(radius, assemblyRadius));
        Map<Integer, AxionEntity> wanted = new LinkedHashMap<>();
        // ADR-171 D7 : les membres de l'ensemble du véhicule sont prédits, pas posés en proxies.
        for (AxionEntity other : level.getEntitiesOfClass(AxionEntity.class, assembliesAround,
                other -> other != vehicle && !excluded.contains(other.getId()) && other.isAlive()
                        && other.interpolating())) {
            wanted.put(other.getId(), other);
        }
        for (Iterator<Map.Entry<Integer, Proxy>> it = assemblies.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, Proxy> entry = it.next();
            int id = entry.getKey();
            // Un proxy périmé part à ce pas et se refait au suivant : la frontière applique les créations d'un flux avant
            // ses retraits. Il reste tant que ce client n'a pas compilé la definition nouvelle.
            Definition now = entry.getValue().entity().readDefinition();
            boolean outdated = builds.outdated(id, now) && runtime.compiledDefinition(now.id()).isPresent();
            if (!wanted.containsKey(id) || outdated) {
                out.removeAssembly(id, PredictedWorld.GENERATION);
                builds.forget(id);
                surfaces.forget(id);
                rails.forget(id);
                wanted.remove(id);
                it.remove();
            }
        }
        for (AxionEntity other : wanted.values()) {
            if (assemblies.containsKey(other.getId())) {
                continue;
            }
            Definition definition = other.readDefinition();
            DefinitionCompiler.Summary summary = definition == null ? null
                    : runtime.compiledDefinition(definition.id()).orElse(null);
            if (summary == null) {
                // Une definition que ce client n'a pas compilée : rien à poser, la correction du serveur rattrape.
                continue;
            }
            Quaternionf rotation = other.orientation();
            out.createKinematicAssembly(other.getId(), PredictedWorld.GENERATION, dimension,
                    new double[] {other.getX(), other.getY(), other.getZ()},
                    new float[] {rotation.x(), rotation.y(), rotation.z(), rotation.w()}, definition.hash());
            assemblies.put(other.getId(), new Proxy(other, summary.rootNode()));
            builds.built(other.getId(), definition);
        }
        // R-717 : une entité portée se pose à sa place sur son support, comme au serveur ; lue là où le client la voit, elle
        // serait un corps sans vitesse au travers du véhicule qui la porte.
        predicted = together;
        Map<Integer, Carried> riding = new HashMap<>();
        together.forEach(assembly -> ride(riding, assembly));
        assemblies.values().forEach(proxy -> ride(riding, proxy.entity()));
        carried = riding;
        Map<Integer, double[]> bearing = new HashMap<>();
        List<EntityProxySelector.Candidate> candidates = new ArrayList<>();
        for (Entity entity : level.getEntities((Entity) null, around, EntityPresenceBridge::eligible)) {
            Carried held = riding.get(entity.getId());
            double[] poses = held == null ? null : held.assembly().collisionPoses();
            if (poses == null || held.body() >= poses.length / BodyFrame.POSE) {
                candidates.add(EntityPresenceBridge.candidateOf(entity));
                continue;
            }
            double[] feet = BodyFrame.toWorld(poses, held.body(), held.local());
            double[] settled = CarrySupports.settled(held.assembly(), poses, held.body(), entity.getBoundingBox()
                    .move(feet[0] - entity.getX(), feet[1] - entity.getY(), feet[2] - entity.getZ()));
            bearing.put(entity.getId(), java.util.Arrays.copyOfRange(settled, 3, 6));
            EntityProxySelector.Candidate candidate = EntityPresenceBridge.carriedCandidate(entity,
                    CarriedMotion.between(poses, poses, held.body(), held.local()));
            if (candidate != null) {
                candidates.add(candidate);
            }
        }
        bearings = bearing;
        List<SimCommandStream.EntityProxy> chosen = EntityProxySelector.select(
                List.of(new EntityProxySelector.Assembly(EntityPresenceBridge.boxOf(around), speed)), candidates);
        entities = chosen.size() > SimCommandStream.MAX_ENTITY_PROXIES
                ? chosen.subList(0, SimCommandStream.MAX_ENTITY_PROXIES) : chosen;
        return out;
    }

    /**
     * {@return ce que portent les proxies d'assembly : surfaces mobiles et voies, aux commandes annoncées} À chaque pas, même
     * avant que le serveur n'ait acquitté une entrée : son tick manque alors à la pose, pas à la voie. Sans elle, une
     * locomotive qu'un joueur prend sur un module de voie sautait de 1,8 bloc, sans rail sous ses bogies (A295).
     */
    SimCommandStream carriers() {
        SimCommandStream out = new SimCommandStream();
        for (Map.Entry<Integer, Proxy> entry : assemblies.entrySet()) {
            // ADR-216 D6 : un tapis posé en proxy entraîne au monde prédit comme au serveur, à la commande annoncée.
            AxionEntity carrier = entry.getValue().entity();
            surfaces.send(out, entry.getKey(), PredictedWorld.GENERATION, carrier.announcedSurfaceCommands());
            // ADR-218 D9 : un module de voie posé en proxy tient le véhicule prédit sur ses rails, comme au serveur.
            rails.send(out, dimension, entry.getKey(), PredictedWorld.GENERATION, carrier.modelRails(),
                    carrier::railGeometry, carrier.announcedRailControls(), track -> {});
        }
        return out;
    }

    /**
     * La pose de chaque proxy pour un pas.
     *
     * @param stepTick le tick du serveur où s'applique l'entrée du pas
     * @param displayedTick le tick du serveur que le client voit pour les entités vanilla : celui de la dernière
     *     correction reçue
     * @param bodies les poses des assemblies prédites avant ce pas
     * @return les poses à soumettre avec le pas
     */
    SimCommandStream poses(long stepTick, long displayedTick, PredictedBodies bodies) {
        SimCommandStream out = new SimCommandStream();
        double millis = stepTick * ServerClock.TICK_MILLIS;
        for (Map.Entry<Integer, Proxy> entry : assemblies.entrySet()) {
            Interpolation.Pose pose = entry.getValue().entity().poseAt(millis);
            if (pose != null) {
                out.setAssemblyPose(entry.getKey(), PredictedWorld.GENERATION, bodies(pose, entry.getValue().rootNode()));
            }
        }
        if (!entities.isEmpty()) {
            double lead = Math.max(0, stepTick - displayedTick) * ServerClock.TICK_MILLIS / 1000.0;
            List<SimCommandStream.EntityProxy> moved = new ArrayList<>(entities.size());
            for (SimCommandStream.EntityProxy proxy : entities) {
                Carried held = carried.get(proxy.entity());
                if (held != null) {
                    moved.add(ridden(proxy, held, stepTick, bodies));
                    continue;
                }
                double[] c = proxy.center();
                float[] v = proxy.velocity();
                moved.add(new SimCommandStream.EntityProxy(proxy.entity(),
                        new double[] {c[0] + v[0] * lead, c[1] + v[1] * lead, c[2] + v[2] * lead}, proxy.halfExtents(),
                        v, proxy.shape(), proxy.mass()));
            }
            out.setEntityProxies(dimension, moved);
            posed = moved;
        } else {
            posed = List.of();
        }
        return out;
    }

    /** Ajoute ce qu'une assembly porte ; listée par deux, le temps d'un changement de support, la plus récente gagne. */
    private static void ride(Map<Integer, Carried> riding, AxionEntity assembly) {
        for (Map.Entry<Integer, CarriedTrack.Place> entry : assembly.carriedAt(0L).entrySet()) {
            CarriedTrack.Place place = entry.getValue();
            riding.merge(entry.getKey(), new Carried(assembly, place.body(), place.local(), place.tick()),
                    (one, other) -> one.tick() >= other.tick() ? one : other);
        }
    }

    /**
     * Le proxy d'une entité portée pour un pas : sa place sur le corps tel qu'il est avant le pas, à la vitesse du point où sa
     * boîte s'appuie, comme au serveur. Poses inconnues, il reste où le choix l'a mis.
     */
    private SimCommandStream.EntityProxy ridden(SimCommandStream.EntityProxy proxy, Carried held, long stepTick,
            PredictedBodies bodies) {
        DefinitionCompiler.Summary summary = runtime.compiledDefinition(held.assembly().definitionId().toString())
                .orElse(null);
        if (summary == null || held.body() >= summary.roots().length) {
            return proxy;
        }
        int node = summary.roots()[held.body()];
        double[][] pair = predicted.contains(held.assembly()) ? bodies.poses(held.assembly(), node)
                : seen(held.assembly(), node, stepTick);
        if (pair == null) {
            return proxy;
        }
        double[] motion = CarriedMotion.between(pair[0], pair[1], 0, held.local(),
                bearings.getOrDefault(proxy.entity(), held.local()));
        return new SimCommandStream.EntityProxy(proxy.entity(),
                new double[] {motion[0], motion[1] + proxy.halfExtents()[1], motion[2]}, proxy.halfExtents(),
                new float[] {(float) motion[3], (float) motion[4], (float) motion[5]}, proxy.shape(), proxy.mass());
    }

    /** Les deux poses d'un corps d'une assembly vue, avant le pas : à ses snapshots, comme son proxy. */
    private double[][] seen(AxionEntity assembly, int node, long stepTick) {
        Proxy proxy = assemblies.get(assembly.getId());
        if (proxy == null) {
            return null;
        }
        double[] now = bodyAt(proxy, node, (stepTick - 1) * ServerClock.TICK_MILLIS);
        double[] before = bodyAt(proxy, node, (stepTick - 2) * ServerClock.TICK_MILLIS);
        return now == null || before == null ? null : new double[][] {now, before};
    }

    private static double[] bodyAt(Proxy proxy, int node, double millis) {
        Interpolation.Pose pose = proxy.entity().poseAt(millis);
        if (pose == null) {
            return null;
        }
        for (SimCommandStream.KinematicPose body : bodies(pose, proxy.rootNode())) {
            if (body.node() == node) {
                double[] p = body.position();
                float[] q = body.rotation();
                return new double[] {p[0], p[1], p[2], q[0], q[1], q[2], q[3]};
            }
        }
        return null;
    }

    /** {@return les retraits de tous les proxies d'assembly, à la fermeture du monde prédit} */
    SimCommandStream releaseAll() {
        SimCommandStream out = new SimCommandStream();
        for (int handle : assemblies.keySet()) {
            out.removeAssembly(handle, PredictedWorld.GENERATION);
        }
        assemblies.clear();
        builds.clear();
        surfaces.clear();
        rails.clear();
        entities = List.of();
        posed = List.of();
        carried = Map.of();
        bearings = Map.of();
        predicted = Set.of();
        return out;
    }

    /** {@return le nombre de proxies d'assembly vivants} */
    int assemblyCount() {
        return assemblies.size();
    }

    /** {@return le nombre d'entités vanilla posées en proxies} */
    int entityCount() {
        return entities.size();
    }

    /** {@return les proxies d'entités tels que le dernier pas, rejoué ou neuf, les a posés} */
    List<SimCommandStream.EntityProxy> posed() {
        return posed;
    }

    /** La pose monde de chaque corps : le corps racine à la pose, les autres composés de leur pose relative. */
    private static List<SimCommandStream.KinematicPose> bodies(Interpolation.Pose pose, int rootNode) {
        float[] q = pose.rotation();
        Quaternionf root = new Quaternionf(q[0], q[1], q[2], q[3]);
        List<SimCommandStream.KinematicPose> poses = new ArrayList<>(1 + pose.bodies().size());
        poses.add(new SimCommandStream.KinematicPose(rootNode, new double[] {pose.x(), pose.y(), pose.z()}, q.clone()));
        for (Interpolation.BodyPose body : pose.bodies()) {
            Vector3d offset = new Vector3d(body.offset()[0], body.offset()[1], body.offset()[2]).rotate(
                    new org.joml.Quaterniond(root.x(), root.y(), root.z(), root.w()));
            float[] r = body.rotation();
            Quaternionf world = new Quaternionf(root).mul(new Quaternionf(r[0], r[1], r[2], r[3]));
            poses.add(new SimCommandStream.KinematicPose(body.node(),
                    new double[] {pose.x() + offset.x, pose.y() + offset.y, pose.z() + offset.z},
                    new float[] {world.x(), world.y(), world.z(), world.w()}));
            if (poses.size() == SimCommandStream.MAX_ASSEMBLY_BODIES) {
                break;
            }
        }
        return poses;
    }
}
