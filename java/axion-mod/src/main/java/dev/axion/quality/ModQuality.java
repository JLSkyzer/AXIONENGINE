package dev.axion.quality;

import dev.axion.api.quality.QualityForceResult;
import dev.axion.api.quality.QualityForceResult.Status;
import dev.axion.api.quality.QualityHold;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Les demandes des mods sur la qualité (ADR-192 D10, R-848) : un mod n'obtient que ce que le joueur laisse en
 * automatique et qu'aucun autre mod ne tient ; le refus dit pourquoi. Chaque prise et chaque retour se journalisent en
 * nommant le mod. Logique pure ; le gouverneur et cette classe ne se lisent que sur le fil de rendu.
 */
public final class ModQuality {

    private final QualityController controller;
    private final Runnable onThread;
    private final Consumer<String> journal;

    /**
     * @param controller le gouverneur
     * @param onThread lève {@link IllegalStateException} hors du thread du gouverneur
     * @param journal reçoit une ligne par prise et par retour
     */
    public ModQuality(QualityController controller, Runnable onThread, Consumer<String> journal) {
        this.controller = Objects.requireNonNull(controller, "controller");
        this.onThread = Objects.requireNonNull(onThread, "onThread");
        this.journal = Objects.requireNonNull(journal, "journal");
    }

    /**
     * {@return la demande d'un mod, tenue ou refusée} Contrat : {@code AxionApi.forceQuality}.
     *
     * @param modId le mod qui demande
     * @param subsystem le nom du sous-système
     * @param level le niveau, de 0 à 4
     */
    public QualityForceResult force(String modId, String subsystem, int level) {
        onThread.run();
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(subsystem, "subsystem");
        if (modId.isBlank()) {
            throw new IllegalArgumentException("modId vide");
        }
        if (level < 0 || level >= QualityLevel.values().length) {
            throw new IllegalArgumentException("niveau hors de 0 à 4 : " + level);
        }
        Optional<QualitySubsystem> parsed = QualitySubsystem.parse(subsystem);
        if (parsed.isEmpty()) {
            return QualityForceResult.refused(Status.UNKNOWN_SUBSYSTEM, "aucun sous-système " + subsystem);
        }
        QualitySubsystem target = parsed.get();
        QualityLevel wanted = QualityLevel.values()[level];
        Optional<String> refusal = target.refusal(wanted);
        if (refusal.isPresent()) {
            return QualityForceResult.refused(Status.NOT_DELIVERED, refusal.get());
        }
        Optional<QualityLevel> player = controller.playerForced(target);
        if (player.isPresent()) {
            return QualityForceResult.refused(Status.PLAYER_FORCED, "le joueur force " + target.token() + " à "
                    + player.get().describe() + " : un mod ne le change pas");
        }
        Optional<String> pin = controller.pinned(target);
        if (pin.isPresent()) {
            return QualityForceResult.refused(Status.PLAYER_FORCED,
                    "le joueur a réglé " + pin.get() + " : un mod ne change pas " + target.token());
        }
        Optional<QualityController.ModForce> holder = controller.holder(target);
        if (holder.isPresent()) {
            return QualityForceResult.refused(Status.ALREADY_HELD,
                    target.token() + " est déjà tenu par le mod " + holder.get().owner());
        }
        QualityController.ModForce taken = controller.take(modId, target, wanted);
        journal.accept("qualité " + target.token() + " tenue à " + wanted.describe() + " par le mod " + modId);
        return QualityForceResult.held(new Hold(taken));
    }

    /** Rend toutes les prises : le joueur quitte le monde. */
    public void releaseAll() {
        onThread.run();
        controller.giveAll().forEach(this::given);
    }

    private void given(QualityController.ModForce force) {
        journal.accept("qualité " + force.subsystem().token() + " rendue par le mod " + force.owner());
    }

    private final class Hold implements QualityHold {

        private final QualityController.ModForce force;

        private Hold(QualityController.ModForce force) {
            this.force = force;
        }

        @Override
        public String modId() {
            return force.owner();
        }

        @Override
        public String subsystem() {
            return force.subsystem().token();
        }

        @Override
        public int level() {
            return force.level().value();
        }

        @Override
        public boolean active() {
            onThread.run();
            return controller.applies(force);
        }

        @Override
        public boolean released() {
            onThread.run();
            return controller.holder(force.subsystem()).orElse(null) != force;
        }

        @Override
        public void release() {
            onThread.run();
            if (controller.give(force)) {
                given(force);
            }
        }
    }
}
