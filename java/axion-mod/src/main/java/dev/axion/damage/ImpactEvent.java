package dev.axion.damage;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.damage.DamageEvent;
import dev.axion.api.damage.ImpactFlag;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * L'impact que les écouteurs jugent (ADR-243 D2) : il se réduit et se refuse, il ne s'aggrave pas. Les réductions se composent
 * par produit ; un refus est définitif.
 */
public final class ImpactEvent implements DamageEvent {

    private final Assembly assembly;
    private final Vec3 point;
    private final Vec3 normal;
    private final float original;
    private final Set<ImpactFlag> flags;
    private final boolean explosion;
    private final String cause;
    private final Optional<Entity> author;
    private float factor = 1f;
    private boolean cancelled;

    /**
     * @param assembly l'assembly frappée
     * @param point le point d'impact, ou le centre de l'explosion
     * @param normal la normale de contact
     * @param energy l'énergie d'origine, en joules
     * @param flags la nature de l'impact, en bits dans l'ordre d'{@link ImpactFlag}
     * @param explosion vrai pour une explosion
     * @param cause la cause, {@code minecraft:arrow}, {@code axion:api}…
     * @param author l'entité auteur, vide sans
     */
    public ImpactEvent(Assembly assembly, Vec3 point, Vec3 normal, float energy, int flags, boolean explosion,
            String cause, Optional<Entity> author) {
        this.assembly = Objects.requireNonNull(assembly, "assembly");
        this.point = Objects.requireNonNull(point, "point");
        this.normal = Objects.requireNonNull(normal, "normal");
        this.original = energy;
        this.flags = flagsOf(flags);
        this.explosion = explosion;
        this.cause = Objects.requireNonNull(cause, "cause");
        this.author = Objects.requireNonNull(author, "author");
    }

    /** {@return les natures que ces bits portent} */
    static Set<ImpactFlag> flagsOf(int bits) {
        EnumSet<ImpactFlag> set = EnumSet.noneOf(ImpactFlag.class);
        for (ImpactFlag flag : ImpactFlag.values()) {
            if ((bits & (1 << flag.ordinal())) != 0) {
                set.add(flag);
            }
        }
        return java.util.Collections.unmodifiableSet(set);
    }

    @Override
    public Assembly assembly() {
        return assembly;
    }

    @Override
    public Vec3 point() {
        return point;
    }

    @Override
    public Vec3 normal() {
        return normal;
    }

    @Override
    public float energy() {
        return cancelled ? 0f : original * factor;
    }

    @Override
    public float originalEnergy() {
        return original;
    }

    @Override
    public Set<ImpactFlag> flags() {
        return flags;
    }

    @Override
    public boolean explosion() {
        return explosion;
    }

    @Override
    public String cause() {
        return cause;
    }

    @Override
    public Optional<Entity> author() {
        return author;
    }

    @Override
    public void scale(float by) {
        // Un écouteur réduit ou refuse ; il n'aggrave pas, et une valeur absurde ne change rien.
        if (Float.isFinite(by) && by >= 0f && by <= 1f) {
            factor *= by;
        }
    }

    @Override
    public void cancel() {
        cancelled = true;
    }

    @Override
    public boolean cancelled() {
        return cancelled;
    }

    /** {@return le facteur que les écouteurs ont rendu, de 0 à 1 ; 0 si l'impact est refusé} */
    public float factor() {
        return cancelled ? 0f : factor;
    }
}
