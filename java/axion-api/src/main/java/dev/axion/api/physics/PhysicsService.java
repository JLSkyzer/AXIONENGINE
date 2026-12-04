package dev.axion.api.physics;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Assembly;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Les requêtes physiques d'un mod contre les assemblies (23.2, C-39, ADR-191 D5) : ce que Minecraft ne sait pas voir,
 * leur collision étant faite de leurs formes et non d'une boîte.
 *
 * <p>Les rayons d'un tick ont un budget, {@code budgets.query_ns_per_tick} : au-delà, les suivants ne testent que les
 * boîtes englobantes et se disent {@linkplain RayHit#approximate() approchés} (ADR-193 D3).
 *
 * <p>Les blocs ne comptent pas : {@link Level#clip} les lance. Un mod qui veut le plus proche des deux compare les
 * distances.
 */
@Experimental
public interface PhysicsService {

    /** Un service qui ne touche rien : celui d'un double de test. */
    PhysicsService NONE = new PhysicsService() {
        @Override
        public Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded) {
            return Optional.empty();
        }

        @Override
        public Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded, RayExclusion exclusion) {
            return Optional.empty();
        }
    };

    /**
     * {@return la première assembly que le segment touche, ou vide}
     *
     * <p>Seules les formes solides comptent : ni les capteurs, ni les roues, qui ne sont pas des colliders. Une origine
     * à l'intérieur d'une forme touche à la distance 0, la normale opposée au rayon. Lecture seule.
     *
     * <p><strong>Côtés.</strong> Au serveur, le rayon voit la simulation au début du tick (R-651), formes animées
     * comprises ; au client, les formes de la definition posées là où l'assembly est connue à ce tick — une forme portée
     * par un node animé y est à sa place de repos — et à moins de 0,2 mm près.
     *
     * <p>Thread : le thread du serveur sur un niveau du serveur, le thread principal du client sinon.
     *
     * @param level le monde
     * @param from le départ, en coordonnées monde
     * @param to l'arrivée ; le rayon s'arrête là
     * @param excluded une assembly que le rayon traverse, par exemple celle où l'on est assis ; {@code null} sans
     * @throws IllegalArgumentException si un point n'est pas fini
     * @throws IllegalStateException sur un mauvais thread
     */
    Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded);

    /**
     * {@return la première assembly que le segment touche, ou vide} Comme {@link #raycast(Level, Vec3, Vec3, Assembly)},
     * en disant ce que le rayon traverse avec l'assembly exclue (ADR-193 D2) : lancé d'un tracteur,
     * {@link RayExclusion#ENSEMBLE} traverse aussi sa remorque. Au client, l'ensemble se lit des attaches reçues.
     *
     * @param level le monde
     * @param from le départ
     * @param to l'arrivée
     * @param excluded l'assembly que le rayon traverse ; {@code null} sans
     * @param exclusion ce qu'il traverse avec elle
     * @throws IllegalArgumentException si un point n'est pas fini
     * @throws IllegalStateException sur un mauvais thread
     * @throws UnsupportedOperationException si ce service ne sait pas traverser un ensemble
     */
    default Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to, Assembly excluded, RayExclusion exclusion) {
        Objects.requireNonNull(exclusion, "exclusion");
        if (excluded == null || exclusion == RayExclusion.ASSEMBLY) {
            return raycast(level, from, to, excluded);
        }
        throw new UnsupportedOperationException("raycast : ce service ne traverse pas un ensemble");
    }

    /**
     * {@return la première assembly que le segment touche, ou vide} Comme {@link #raycast(Level, Vec3, Vec3, Assembly)}
     * sans exclusion.
     *
     * @param level le monde
     * @param from le départ
     * @param to l'arrivée
     */
    default Optional<RayHit> raycast(Level level, Vec3 from, Vec3 to) {
        return raycast(level, from, to, null);
    }
}
