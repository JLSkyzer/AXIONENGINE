package dev.axion.physics;

import dev.axion.definition.JointMotors;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntToDoubleFunction;

/**
 * Ce qu'un monde natif a reçu des consignes des moteurs de chacune de ses assemblies (ADR-216 D3) : {@code
 * SET_JOINT_MOTORS} ne repart que pour les consignes qui ont changé. Un corps neuf les reçoit toutes, avec la position
 * que la sauvegarde ou le corps précédent leur a laissée.
 *
 * <p>Le serveur s'en sert pour son monde, et le monde prédit du conducteur pour le véhicule et chaque membre de son
 * ensemble : après une restauration, le natif tient les consignes du bloc d'état, et toutes repartent
 * ({@link #invalidate}).
 *
 * <p>Thread : celui du monde qu'elle sert.
 */
public final class MotorSync {

    private final Map<Integer, JointMotors.Order[]> sent = new HashMap<>();
    private final Set<Integer> stale = new HashSet<>();

    /**
     * Écrit un {@code SET_JOINT_MOTORS} pour les consignes d'une assembly qui ne sont pas celles que le monde a reçues.
     *
     * @param out les commandes du pas
     * @param handle le rang de son handle
     * @param generation sa génération
     * @param orders la consigne de chacun de ses moteurs commandés
     * @param position la position que porte, pour un corps neuf, le moteur d'un joint ; {@code NaN} sans
     */
    public void send(SimCommandStream out, int handle, int generation, JointMotors.Order[] orders,
            IntToDoubleFunction position) {
        JointMotors.Order[] before = sent.get(handle);
        boolean fresh = before == null || before.length != orders.length;
        boolean all = stale.remove(handle) || fresh;
        List<SimCommandStream.JointMotor> changed = new ArrayList<>();
        for (int i = 0; i < orders.length; i++) {
            JointMotors.Order order = orders[i];
            if (all || !order.equals(before[i])) {
                changed.add(new SimCommandStream.JointMotor(order.joint(), order.target(), order.speed(),
                        order.maxForce(), fresh ? (float) position.applyAsDouble(order.joint()) : Float.NaN));
            }
        }
        if (!changed.isEmpty()) {
            out.setJointMotors(handle, generation, changed);
        }
        sent.put(handle, orders.clone());
    }

    /**
     * {@return les consignes que cette assembly a reçues en dernier, {@code null} si aucune}
     *
     * @param handle le rang de son handle
     */
    public JointMotors.Order[] last(int handle) {
        JointMotors.Order[] orders = sent.get(handle);
        return orders == null ? null : orders.clone();
    }

    /** Le monde a repris les consignes d'un état : toutes repartiront, sans position. */
    public void invalidate() {
        stale.addAll(sent.keySet());
    }

    /**
     * Oublie ce qu'une assembly avait reçu : son corps est refait, ou elle a quitté le monde.
     *
     * @param handle le rang de son handle
     */
    public void forget(int handle) {
        sent.remove(handle);
        stale.remove(handle);
    }

    /** Oublie tout : le monde est neuf. */
    public void clear() {
        sent.clear();
        stale.clear();
    }
}
