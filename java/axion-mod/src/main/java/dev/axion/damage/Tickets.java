package dev.axion.damage;

import dev.axion.api.damage.DamageOutcome;
import dev.axion.api.damage.DamageTicket;
import dev.axion.api.damage.PartHit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Les tickets d'impact (ADR-243 D5) : le résultat que le dommage rend à un mod d'armes, construit des rapports du natif.
 */
public final class Tickets {

    private Tickets() {}

    /** Un ticket que le moteur résout, sur le thread autoritatif, à la fin du tick où l'impact est parti. */
    public static final class Ticket implements DamageTicket {

        private DamageOutcome outcome;
        private final List<Consumer<DamageOutcome>> waiting = new ArrayList<>();

        @Override
        public boolean isDone() {
            return outcome != null;
        }

        @Override
        public Optional<DamageOutcome> outcome() {
            return Optional.ofNullable(outcome);
        }

        @Override
        public DamageTicket whenDone(Consumer<DamageOutcome> action) {
            Objects.requireNonNull(action, "action");
            if (outcome != null) {
                action.accept(outcome);
            } else {
                waiting.add(action);
            }
            return this;
        }

        /**
         * Résout le ticket, une seule fois ; ce qui attend est appelé, et une exception de l'un n'empêche pas les autres.
         *
         * @param result le résultat
         * @param onFailure ce qu'on fait d'une exception d'une action
         */
        public void resolve(DamageOutcome result, Consumer<RuntimeException> onFailure) {
            if (outcome != null) {
                return;
            }
            outcome = result;
            List<Consumer<DamageOutcome>> actions = List.copyOf(waiting);
            waiting.clear();
            for (Consumer<DamageOutcome> action : actions) {
                try {
                    action.accept(result);
                } catch (RuntimeException failure) {
                    onFailure.accept(failure);
                }
            }
        }
    }

    /**
     * Ce que le dommage a rapporté pour une part, sans le monde : le miroir de {@code PartDamageReport}.
     *
     * @param part le rang de la part
     * @param from l'étape avant
     * @param to l'étape après
     * @param health la santé après, de 0 à 1
     * @param energy l'énergie absorbée
     */
    public record Part(int part, int from, int to, float health, float energy) {}

    /**
     * {@return le résultat d'un impact} Les énergies sont en joules.
     *
     * @param energyIn l'énergie qui est entrée au dommage
     * @param reports les parts rapportées pour cet impact
     * @param nameOf le nom d'une part par son rang ({@code "?"} s'il est inconnu)
     * @param point le point d'impact
     * @param normal la normale de contact
     * @param box la boîte englobante de l'assembly
     * @param author l'auteur, vide sans
     * @param merged vrai si d'autres impacts du même tick partagent ces rapports
     */
    public static DamageOutcome outcome(float energyIn, List<Part> reports, IntFunction<String> nameOf, Vec3 point,
            Vec3 normal, AABB box, Optional<UUID> author, boolean merged) {
        if (reports.isEmpty()) {
            return new DamageOutcome(DamageOutcome.Status.MISSED, energyIn, 0f, energyIn, false, Optional.empty(),
                    List.of(), author, merged);
        }
        List<PartHit> hits = new ArrayList<>();
        float absorbed = 0f;
        boolean through = false;
        for (Part report : reports) {
            hits.add(new PartHit(nameOf.apply(report.part()), report.from(), report.to(), report.health(),
                    report.energy()));
            absorbed += report.energy();
            through |= report.to() >= PartHit.DESTROYED;
        }
        absorbed = Math.min(absorbed, energyIn);
        float remaining = Math.max(0f, energyIn - absorbed);
        Optional<Vec3> exit = through ? exit(point, normal, box) : Optional.empty();
        return new DamageOutcome(DamageOutcome.Status.APPLIED, energyIn, absorbed, remaining, through, exit, hits, author,
                merged);
    }

    /**
     * {@return le point où le coup ressortirait : le rayon entré par {@code point}, dans le sens opposé à la normale, quitte
     * la boîte englobante} Vide si le rayon ne la traverse pas ou si la normale est nulle.
     *
     * @param point le point d'entrée
     * @param normal la normale de contact, sortante
     * @param box la boîte englobante
     */
    public static Optional<Vec3> exit(Vec3 point, Vec3 normal, AABB box) {
        if (normal.lengthSqr() == 0.0) {
            return Optional.empty();
        }
        Vec3 direction = normal.normalize().reverse();
        // Du point, loin devant, vers le point : le premier contact de ce segment avec la boîte est la sortie.
        double reach = box.getSize() * 2.0 + 1.0;
        Vec3 far = point.add(direction.scale(reach));
        // Le segment de la sortie vers l'entrée : le point où il touche la boîte en venant de l'extérieur.
        Optional<Vec3> hit = box.clip(far, point);
        if (hit.isEmpty() || hit.get().distanceToSqr(point) < 1.0e-12) {
            return Optional.empty();
        }
        return hit;
    }

    /** {@return un résultat de cet état, sans part touchée} */
    public static DamageOutcome empty(DamageOutcome.Status status, float energyIn, Optional<UUID> author) {
        return new DamageOutcome(status, energyIn, 0f, energyIn, false, Optional.empty(), List.of(), author, false);
    }
}
