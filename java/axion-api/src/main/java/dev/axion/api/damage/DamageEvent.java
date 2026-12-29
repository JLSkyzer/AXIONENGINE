package dev.axion.api.damage;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Assembly;
import java.util.Optional;
import java.util.Set;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Un impact entré par Java, soumis aux écouteurs avant d'aller au natif (ADR-243 D2). Il se lit, se réduit, se refuse ; il ne
 * s'aggrave pas.
 */
@Experimental
public interface DamageEvent {

    /** {@return l'assembly frappée} */
    Assembly assembly();

    /** {@return le point d'impact monde, ou le centre d'une explosion} */
    Vec3 point();

    /** {@return la normale de contact monde, unitaire} */
    Vec3 normal();

    /** {@return l'énergie que le dommage verra, en joules, après les réductions déjà faites} */
    float energy();

    /** {@return l'énergie d'origine, en joules} */
    float originalEnergy();

    /** {@return la nature de l'impact} */
    Set<ImpactFlag> flags();

    /** {@return vrai pour une explosion, que le natif échantillonne sur l'enveloppe} */
    boolean explosion();

    /**
     * {@return la cause : l'identifiant du type de dégâts de Minecraft ({@code minecraft:arrow}), ou {@code axion:api} pour un
     * impact de {@link DamageService#apply}}
     */
    String cause();

    /** {@return l'entité auteur, vide sans} */
    Optional<Entity> author();

    /**
     * Réduit l'impact : son énergie est multipliée par {@code factor}.
     *
     * @param factor de 0 à 1 ; 0 refuse l'impact ; une valeur hors de l'intervalle ou non finie est ignorée
     */
    void scale(float factor);

    /** Refuse l'impact : il n'est pas mis en file, rien n'est abîmé, et son ticket est résolu {@code CANCELLED}. */
    void cancel();

    /** {@return vrai si l'impact est refusé, par cet écouteur ou un précédent} */
    boolean cancelled();
}
