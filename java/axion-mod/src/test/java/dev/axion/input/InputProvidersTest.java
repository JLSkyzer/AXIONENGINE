package dev.axion.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.input.InputAction;
import dev.axion.api.input.InputFrame;
import dev.axion.api.input.InputProvider;
import dev.axion.definition.VehicleExtensions;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Les sources d'entrées des mods : questionnées une fois par tick, fusionnées, isolées. AXION ne fournit aucune touche :
 * ce que le joueur commande vient de ces fournisseurs, rien d'autre. Logique pure, sans Forge.
 */
class InputProvidersTest {

    private static VehicleExtensions.InputProviderEntry entry(String id, InputProvider provider) {
        return new VehicleExtensions.InputProviderEntry("mod:" + id, "mod", provider);
    }

    /** Un fournisseur dont chaque appel rend ce que le test a empilé : le modèle d'une touche, qui consomme ses appuis. */
    private static final class Keys implements InputProvider {
        final AtomicInteger reads = new AtomicInteger();
        int presses;
        int held;
        float pitch;

        @Override
        public void read(InputFrame frame) {
            reads.incrementAndGet();
            frame.holdAll(held).press(InputAction.GEAR_UP, presses).pitch(pitch);
            presses = 0;
        }
    }

    @Test
    @DisplayName("sans fournisseur, la trame est neutre : AXION ne commande rien de lui-même")
    void sansFournisseur() {
        InputProviders providers = new InputProviders(List.of(), 3);
        InputFrame frame = providers.poll();
        assertEquals(0, frame.held());
        assertEquals(0, frame.presses(InputAction.GEAR_UP));
        assertEquals(0f, frame.pitch());
        assertFalse(frame.freeLook());
        assertTrue(providers.commandKey(1).isEmpty());
        assertTrue(providers.actionKey(InputAction.MOUSE_MODE).isEmpty());
        assertTrue(providers.freeLookKey().isEmpty());
    }

    @Test
    @DisplayName("les trames de plusieurs fournisseurs se fusionnent : OU des bits, somme des appuis, somme bornée des axes")
    void fusion() {
        Keys first = new Keys();
        first.held = 0b0001;
        first.presses = 1;
        first.pitch = 0.75f;
        Keys second = new Keys();
        second.held = 0b0101;
        second.presses = 2;
        second.pitch = 0.75f;
        InputProviders providers = new InputProviders(List.of(entry("a", first), entry("b", second)), 3);
        InputFrame frame = providers.poll();
        assertEquals(0b0101, frame.held());
        assertEquals(3, frame.presses(InputAction.GEAR_UP));
        assertEquals(1f, frame.pitch());
        assertTrue(providers.current() == frame, "la trame du tick est celle que les consommateurs lisent");
    }

    @Test
    @DisplayName("un appui n'est compté qu'une fois : le tick d'après repart de ce que le fournisseur rapporte")
    void unAppuiUneFois() {
        Keys keys = new Keys();
        InputProviders providers = new InputProviders(List.of(entry("a", keys)), 3);
        keys.presses = 2;
        assertEquals(2, providers.poll().presses(InputAction.GEAR_UP));
        assertEquals(2, providers.current().presses(InputAction.GEAR_UP), "relue dans le tick, elle ne change pas");
        assertEquals(0, providers.poll().presses(InputAction.GEAR_UP), "le tick suivant n'a pas d'appui");
        assertEquals(2, keys.reads.get(), "un seul appel du fournisseur par tick, pas un par consommateur");
        keys.held = 1;
        assertEquals(1, providers.poll().held());
        keys.held = 0;
        assertEquals(0, providers.poll().held(), "une commande relâchée ne reste pas tenue");
    }

    @Test
    @DisplayName("un fournisseur qui lève n'ajoute rien à la trame, et les autres continuent")
    void faute() {
        List<String> order = new ArrayList<>();
        InputProvider breaking = frame -> {
            frame.hold(7).press(InputAction.GEAR_DOWN, 5).freeLook(true);
            order.add("casse");
            throw new IllegalStateException("touche cassée");
        };
        Keys healthy = new Keys();
        healthy.held = 0b10;
        InputProviders providers = new InputProviders(List.of(entry("a", breaking), entry("b", healthy)), 3);
        InputFrame frame = providers.poll();
        assertEquals(0b10, frame.held(), "ce que le fournisseur fautif avait écrit avant de lever est écarté");
        assertEquals(0, frame.presses(InputAction.GEAR_DOWN));
        assertFalse(frame.freeLook());
        assertEquals(1, providers.strikes("mod:a"));
        assertEquals(0, providers.strikes("mod:b"));
        assertEquals(List.of("casse"), order);
    }

    @Test
    @DisplayName("des fautes de suite désactivent le fournisseur ; une lecture réussie remet le compte à zéro")
    void desactivation() {
        AtomicInteger calls = new AtomicInteger();
        boolean[] fail = {true};
        InputProvider flaky = frame -> {
            calls.incrementAndGet();
            if (fail[0]) {
                throw new IllegalStateException("faute");
            }
            frame.hold(1);
        };
        InputProviders providers = new InputProviders(List.of(entry("a", flaky)), 3);
        providers.poll();
        providers.poll();
        assertEquals(2, providers.strikes("mod:a"));
        fail[0] = false;
        assertEquals(1, providers.poll().held());
        assertEquals(0, providers.strikes("mod:a"), "elles ne comptent que de suite");
        fail[0] = true;
        providers.poll();
        providers.poll();
        assertFalse(providers.disabled("mod:a"));
        providers.poll();
        assertTrue(providers.disabled("mod:a"), "trois de suite");
        int before = calls.get();
        fail[0] = false;
        assertEquals(0, providers.poll().held(), "désactivé, il n'est plus questionné");
        assertEquals(before, calls.get());
    }

    @Test
    @DisplayName("une nouvelle liste remplace tout : un fournisseur désinscrit n'est plus questionné, ni ses fautes retenues")
    void desinscription() {
        Keys gone = new Keys();
        gone.held = 1;
        Keys kept = new Keys();
        kept.held = 2;
        InputProviders.limit(2);
        InputProviders.publish(List.of(entry("a", gone), entry("b", kept)));
        assertEquals(3, InputProviders.client().poll().held());
        assertEquals(3, InputProviders.frame().held());
        InputProviders.publish(List.of(entry("b", kept)));
        assertEquals(0, InputProviders.frame().held(), "la nouvelle liste repart d'une trame neutre");
        assertEquals(2, InputProviders.client().poll().held());
        int reads = gone.reads.get();
        InputProviders.client().poll();
        assertEquals(reads, gone.reads.get(), "le fournisseur retiré n'est plus questionné");
        InputProviders.limit(InputProviders.DEFAULT_STRIKES);
        InputProviders.publish(List.of());
    }

    @Test
    @DisplayName("la limite réglée après la publication s'applique aux fournisseurs déjà publiés")
    void limiteTardive() {
        InputProvider breaking = frame -> {
            throw new IllegalStateException("faute");
        };
        InputProviders.limit(InputProviders.DEFAULT_STRIKES);
        InputProviders.publish(List.of(entry("a", breaking)));
        InputProviders.limit(2);
        InputProviders.client().poll();
        assertFalse(InputProviders.client().disabled("mod:a"));
        InputProviders.client().poll();
        assertTrue(InputProviders.client().disabled("mod:a"), "deux fautes, la limite réglée par le serveur");
        InputProviders.limit(InputProviders.DEFAULT_STRIKES);
        InputProviders.publish(List.of());
    }

    @Test
    @DisplayName("le nom d'une touche vient du premier fournisseur qui en a un ; une faute du nom ne coupe pas les autres")
    void noms() {
        InputProvider none = frame -> { };
        InputProvider second = new InputProvider() {
            @Override
            public void read(InputFrame frame) { }

            @Override
            public Optional<Component> commandKey(int command) {
                return command == 3 ? Optional.of(Component.literal("H")) : Optional.empty();
            }

            @Override
            public Optional<Component> actionKey(InputAction action) {
                return action == InputAction.MOUSE_MODE ? Optional.of(Component.literal("Z")) : Optional.empty();
            }

            @Override
            public Optional<Component> freeLookKey() {
                return Optional.of(Component.literal("Alt"));
            }
        };
        InputProvider third = new InputProvider() {
            @Override
            public void read(InputFrame frame) { }

            @Override
            public Optional<Component> commandKey(int command) {
                return Optional.of(Component.literal("T" + command));
            }

            @Override
            public Optional<Component> freeLookKey() {
                throw new IllegalStateException("faute");
            }
        };
        InputProviders providers = new InputProviders(
                List.of(entry("a", none), entry("b", second), entry("c", third)), 3);
        assertEquals("H", providers.commandKey(3).orElseThrow().getString(), "le premier qui en a un");
        assertEquals("T4", providers.commandKey(4).orElseThrow().getString(), "sinon le suivant");
        assertEquals("Z", providers.actionKey(InputAction.MOUSE_MODE).orElseThrow().getString());
        assertTrue(providers.actionKey(InputAction.GEAR_UP).isEmpty(), "aucun n'en a : rien n'est inventé");
        assertEquals("Alt", providers.freeLookKey().orElseThrow().getString());
    }

    @Test
    @DisplayName("un nom qui lève compte une faute sans racheter celles de la trame")
    void fauteDeNom() {
        InputProvider breaking = new InputProvider() {
            @Override
            public void read(InputFrame frame) {
                throw new IllegalStateException("trame");
            }

            @Override
            public Optional<Component> commandKey(int command) {
                throw new IllegalStateException("nom");
            }
        };
        InputProvider answering = new InputProvider() {
            @Override
            public void read(InputFrame frame) { }

            @Override
            public Optional<Component> commandKey(int command) {
                return Optional.of(Component.literal("G"));
            }
        };
        InputProviders providers = new InputProviders(List.of(entry("a", breaking), entry("b", answering)), 5);
        providers.poll();
        assertEquals(1, providers.strikes("mod:a"));
        assertEquals("G", providers.commandKey(1).orElseThrow().getString(), "la faute du nom ne coupe pas le suivant");
        assertEquals(2, providers.strikes("mod:a"), "la faute du nom s'ajoute");
        providers.poll();
        assertEquals(3, providers.strikes("mod:a"));
    }
}
