package dev.axion.api.damage;

import dev.axion.api.Experimental;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Le résultat à venir d'un impact de {@link DamageService#apply} : le dommage répond à la fin du tick, une fois les parts
 * réparties (ADR-243 D5). Un mod d'armes le lit pour savoir ce que son tir a fait.
 */
@Experimental
public interface DamageTicket {

    /** {@return vrai quand le dommage a répondu} */
    boolean isDone();

    /** {@return ce que le dommage a fait, vide tant que {@link #isDone()} est faux} */
    Optional<DamageOutcome> outcome();

    /**
     * Appelle {@code action} quand le dommage a répondu : tout de suite si c'est déjà fait, sinon sur le thread autoritatif, à
     * la fin du tick.
     *
     * @param action ce qu'on fait du résultat
     * @return ce ticket
     */
    DamageTicket whenDone(Consumer<DamageOutcome> action);

    /** {@return un ticket déjà résolu {@link DamageOutcome.Status#LOST}, pour un impact qui ne peut pas aboutir} */
    static DamageTicket lost() {
        DamageOutcome outcome = DamageOutcome.of(DamageOutcome.Status.LOST, 0f);
        return new DamageTicket() {
            @Override
            public boolean isDone() {
                return true;
            }

            @Override
            public Optional<DamageOutcome> outcome() {
                return Optional.of(outcome);
            }

            @Override
            public DamageTicket whenDone(Consumer<DamageOutcome> action) {
                action.accept(outcome);
                return this;
            }
        };
    }
}
