package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.content.AxionContent;
import dev.axion.api.content.ContentProvider;
import dev.axion.api.input.InputAction;
import dev.axion.api.input.InputFrame;
import dev.axion.api.input.InputProvider;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.InterModComms;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent;

/**
 * Les entrées d'un joueur que les essais et les films jouent : une source d'entrées ({@link InputProvider}) que le moteur
 * questionne à chaque tick du client comme celle d'un mod, et qu'un scénario pilote par du code (ADR-163 D2, ADR-208 D3).
 * AXION ne fournit aucune touche : un essai ne peut plus « tenir une touche » du moteur, il tient une entrée ici, avec
 * les mêmes gestes — tenir une commande, presser un rapport, tenir le tangage, le roulis ou le lacet, tenir le regard
 * libre.
 *
 * <p>Neutre tant qu'aucun scénario n'y touche : elle ne change rien à un client qu'un humain joue. Ne vit qu'en
 * développement. Les écritures viennent du thread du client, la lecture aussi ; les champs sont atomiques par prudence.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class EntreesScriptees {

    private static final AtomicInteger TENUES = new AtomicInteger();
    private static final AtomicIntegerArray APPUIS = new AtomicIntegerArray(InputAction.values().length);
    private static volatile float tangage;
    private static volatile float roulis;
    private static volatile float lacet;
    private static volatile boolean regardLibre;

    /** La source d'entrées du scénario, enregistrée auprès du moteur sous {@code axion:test/entrees}. */
    static final InputProvider FOURNISSEUR = trame -> {
        trame.holdAll(TENUES.get());
        for (InputAction action : InputAction.values()) {
            // Chaque appui se rapporte une fois : ce qui a été pressé depuis le tick d'avant.
            int appuis = APPUIS.getAndSet(action.ordinal(), 0);
            if (appuis > 0) {
                trame.press(action, appuis);
            }
        }
        trame.pitch(tangage).roll(roulis).yaw(lacet).freeLook(regardLibre);
    };

    private EntreesScriptees() {}

    /**
     * Tient ou relâche une commande générique, comme le ferait sa touche.
     *
     * @param commande son numéro, de 1 à 16
     * @param tenue vrai pour la tenir
     */
    public static void tenir(int commande, boolean tenue) {
        if (commande < 1 || commande > InputFrame.COMMANDS) {
            throw new IllegalArgumentException("commande " + commande + " : de 1 à " + InputFrame.COMMANDS);
        }
        int bit = 1 << (commande - 1);
        TENUES.updateAndGet(tenues -> tenue ? tenues | bit : tenues & ~bit);
    }

    /**
     * Presse une action une fois : le moteur compte l'appui au prochain tick du client, et à lui seul.
     *
     * @param action l'action
     */
    public static void presser(InputAction action) {
        APPUIS.incrementAndGet(action.ordinal());
    }

    /**
     * Tient le tangage.
     *
     * @param valeur de -1 (nez en bas) à 1 (nez en haut)
     */
    public static void tangage(float valeur) {
        tangage = valeur;
    }

    /**
     * Tient le roulis.
     *
     * @param valeur de -1 (à gauche) à 1 (à droite)
     */
    public static void roulis(float valeur) {
        roulis = valeur;
    }

    /**
     * Tient le lacet.
     *
     * @param valeur de -1 (à gauche) à 1 (à droite)
     */
    public static void lacet(float valeur) {
        lacet = valeur;
    }

    /**
     * Tient ou relâche le regard libre.
     *
     * @param tenu vrai pour le tenir
     */
    public static void regardLibre(boolean tenu) {
        regardLibre = tenu;
    }

    /** Relâche tout : aucune commande tenue, aucun appui en attente, assiette nulle, regard libre relâché. */
    public static void relacher() {
        TENUES.set(0);
        for (int rang = 0; rang < APPUIS.length(); rang++) {
            APPUIS.set(rang, 0);
        }
        tangage = 0f;
        roulis = 0f;
        lacet = 0f;
        regardLibre = false;
    }

    /**
     * Enregistre la source, comme un addon le fait.
     *
     * @param event l'envoi des messages entre mods
     */
    @SubscribeEvent
    public static void enregistrer(InterModEnqueueEvent event) {
        InterModComms.sendTo(AxionContent.MOD_ID, AxionContent.REGISTER,
                () -> (ContentProvider) registrar -> registrar.registerInputProvider("test/entrees", FOURNISSEUR));
    }
}
