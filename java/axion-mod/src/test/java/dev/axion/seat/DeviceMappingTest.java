package dev.axion.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.axion.config.AxionConfig;
import dev.axion.config.ConfigSchema;
import dev.axion.definition.Seating;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-223 D2 : ce qu'une manette ou un manche commande, selon les réglages du joueur. */
class DeviceMappingTest {

    private static final class Faux implements DeviceMapping.Device {
        private final Map<DeviceMapping.Stick, Double> manches = new EnumMap<>(DeviceMapping.Stick.class);
        private final Map<DeviceMapping.Button, Boolean> boutons = new EnumMap<>(DeviceMapping.Button.class);
        private double[] rangs = new double[0];

        @Override
        public double named(DeviceMapping.Stick axis) {
            return manches.getOrDefault(axis, 0.0);
        }

        @Override
        public double raw(int rank) {
            return rank < rangs.length ? rangs[rank] : Double.NaN;
        }

        @Override
        public boolean held(DeviceMapping.Button button) {
            return boutons.getOrDefault(button, false);
        }
    }

    private static DeviceMapping menant(Seating.Control controle, String source, double morte, double courbe) {
        return new DeviceMapping(Map.of(controle, DeviceMapping.Source.of(source)), morte, courbe, Map.of());
    }

    @Test
    @DisplayName("T-1183 : la zone morte se retire, le reste s'étend à toute la course, la courbe affine le neutre")
    void reponse() {
        Faux manche = new Faux();
        DeviceMapping lineaire = menant(Seating.Control.PITCH, "right_y", 0.2, 1);
        for (double[] cas : new double[][] {{0, 0}, {0.2, 0}, {-0.2, 0}, {0.6, 0.5}, {-0.6, -0.5}, {1, 1}, {-1, -1},
                {Double.NaN, 0}}) {
            manche.manches.put(DeviceMapping.Stick.RIGHT_Y, cas[0]);
            assertEquals(cas[1], lineaire.value(Seating.Control.PITCH, manche), 1e-9, "manche à " + cas[0]);
        }
        manche.manches.put(DeviceMapping.Stick.RIGHT_Y, -0.6);
        assertEquals(-0.25, menant(Seating.Control.PITCH, "right_y", 0.2, 2).value(Seating.Control.PITCH, manche), 1e-9);
        assertEquals(0.5, menant(Seating.Control.PITCH, "-right_y", 0.2, 1).value(Seating.Control.PITCH, manche), 1e-9,
                "inversé");
        assertEquals(0.0, lineaire.value(Seating.Control.ROLL, manche), "un contrôle sans source");
    }

    @Test
    @DisplayName("T-1183 : un axe par son rang donne toute sa course à un contrôle à un seul sens ; absent, rien")
    void parRang() {
        Faux levier = new Faux();
        levier.rangs = new double[] {0.5, -1.0};
        assertEquals(0.75, menant(Seating.Control.THROTTLE, "axis_0", 0, 1).value(Seating.Control.THROTTLE, levier));
        assertEquals(0.0, menant(Seating.Control.THROTTLE, "axis_1", 0, 1).value(Seating.Control.THROTTLE, levier));
        assertEquals(1.0, menant(Seating.Control.THROTTLE, "-axis_1", 0, 1).value(Seating.Control.THROTTLE, levier));
        assertEquals(0.5, menant(Seating.Control.ROLL, "axis_0", 0, 1).value(Seating.Control.ROLL, levier));
        assertEquals(0.0, menant(Seating.Control.THROTTLE, "axis_7", 0, 1).value(Seating.Control.THROTTLE, levier));
        levier.manches.put(DeviceMapping.Stick.LEFT_Y, -0.5);
        assertEquals(0.0, menant(Seating.Control.THROTTLE, "left_y", 0, 1).value(Seating.Control.THROTTLE, levier),
                "le mauvais côté d'un manche ne donne pas de gaz");
        assertNull(DeviceMapping.Source.of("none"));
    }

    @Test
    @DisplayName("T-1183 : les réglages livrés se lisent tous ; chaque valeur permise d'un axe a sa source")
    void reglagesLivres() {
        AxionConfig config = AxionConfig.defaults(ConfigSchema.Scope.CLIENT);
        DeviceMapping livre = DeviceMapping.of(config::getString,
                path -> path.startsWith("input.device_button_") ? config.getInt(path) : config.getFloat(path));
        Faux manette = new Faux();
        manette.manches.put(DeviceMapping.Stick.RIGHT_Y, 1.0);
        manette.manches.put(DeviceMapping.Stick.RIGHT_TRIGGER, 1.0);
        manette.manches.put(DeviceMapping.Stick.LEFT_X, -1.0);
        assertEquals(1.0, livre.value(Seating.Control.PITCH, manette), 1e-9, "manche tiré : nez en haut");
        assertEquals(1.0, livre.value(Seating.Control.THROTTLE, manette), 1e-9);
        assertEquals(-1.0, livre.value(Seating.Control.STEER, manette), 1e-9);
        assertEquals(-1.0, livre.value(Seating.Control.YAW, manette), 1e-9);
        assertEquals(0.0, livre.value(Seating.Control.HANDBRAKE, manette));
        int commandes = 0;
        for (DeviceMapping.Button bouton : DeviceMapping.Button.values()) {
            manette.boutons.clear();
            manette.boutons.put(bouton, true);
            int tenue = livre.commands(manette);
            assertEquals(1, Integer.bitCount(tenue), bouton.key());
            assertEquals(0, commandes & tenue, bouton.key() + " partage sa commande");
            commandes |= tenue;
        }
        assertEquals(0x3FFF, commandes, "quatorze boutons, les commandes 1 à 14");
    }
}
