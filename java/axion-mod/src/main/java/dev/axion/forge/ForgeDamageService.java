package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.damage.DamageOutcome;
import dev.axion.api.damage.DamageRecord;
import dev.axion.api.damage.DamageService;
import dev.axion.api.damage.DamageTicket;
import dev.axion.api.damage.ImpactFlag;
import dev.axion.api.damage.ImpactSpec;
import dev.axion.api.damage.PartView;
import dev.axion.damage.BoundedImpactSpecs;
import dev.axion.damage.Tickets;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.world.phys.Vec3;

/** Le service de dommage de l'API (ADR-243, CAP-11) : la façade de {@link DamageHub} et de l'entité. */
final class ForgeDamageService implements DamageService {

    /** L'unique instance. */
    static final ForgeDamageService INSTANCE = new ForgeDamageService();

    /** L'origine « appel de l'API » d'{@code ImpactOrigin}. */
    private static final int ORIGIN_API = 4;

    private ForgeDamageService() {}

    private static AxionEntity entityOf(Assembly assembly) {
        Objects.requireNonNull(assembly, "assembly");
        if (assembly.entity() instanceof AxionEntity entity) {
            return entity;
        }
        throw new IllegalArgumentException("l'assembly " + assembly.id() + " n'est pas une AxionEntity");
    }

    @Override
    public DamageTicket apply(Assembly target, ImpactSpec impact) {
        Objects.requireNonNull(impact, "impact");
        AuthoritativeThread.require();
        AxionEntity entity = entityOf(target);
        if (!(impact instanceof BoundedImpactSpecs.Bounded spec)) {
            throw new IllegalArgumentException("un ImpactSpec se construit par ImpactSpec.builder()");
        }
        Tickets.Ticket ticket = new Tickets.Ticket();
        var runtime = RuntimeAccess.get();
        if (entity.isRemoved() || runtime == null || !runtime.outcome().config().getBoolean("damage.enabled")) {
            ticket.resolve(Tickets.empty(DamageOutcome.Status.LOST, spec.energy(), Optional.empty()), failure -> { });
            return ticket;
        }
        int flags = 0;
        for (ImpactFlag flag : spec.flags()) {
            flags |= 1 << flag.ordinal();
        }
        int author = spec.author().map(net.minecraft.world.entity.Entity::getId).orElse(0);
        Vec3 p = spec.point();
        Vec3 n = spec.normal();
        entity.queueHit(new DamageIntake.Hit(false, new double[] {p.x, p.y, p.z},
                new float[] {(float) n.x, (float) n.y, (float) n.z}, spec.energy(), 0f,
                dev.axion.physics.SimCommandStream.NO_SOURCE, ORIGIN_API, flags, author, spec.area(),
                spec.effectiveMass(), "axion:api", ticket));
        return ticket;
    }

    @Override
    public List<PartView> parts(Assembly assembly) {
        return entityOf(assembly).partViews();
    }

    @Override
    public void setPartHealth(Assembly assembly, String part, float fraction) {
        Objects.requireNonNull(part, "part");
        if (!(fraction >= 0f && fraction <= 1f)) {
            throw new IllegalArgumentException("setPartHealth : une santé de 0 à 1 attendue, pas " + fraction);
        }
        AuthoritativeThread.require();
        AxionEntity entity = entityOf(assembly);
        PartView view = entity.partViews().stream().filter(candidate -> candidate.name().equals(part)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("setPartHealth : l'assembly n'a pas de part « " + part
                        + " » dotée d'une santé ; parts : " + entity.partViews().stream().map(PartView::name).toList()));
        entity.queuePartHealth(view.rank(), fraction);
    }

    @Override
    public List<DamageRecord> recent(int max) {
        return DamageHub.JOURNAL.recent(max);
    }
}
