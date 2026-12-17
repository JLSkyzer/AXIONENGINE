package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.definition.JointMotors;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-216 D3 : ce qu'un monde natif, celui du serveur ou le monde prédit, a reçu des consignes de ses moteurs. */
class MotorSyncTest {

    private static final JointMotors.Order BRAS = new JointMotors.Order(0, 0.5f, 1f, 500f);
    private static final JointMotors.Order ROUE = new JointMotors.Order(2, 0f, -1f, 50f);

    private static byte[] attendu(List<SimCommandStream.JointMotor> motors) {
        return new SimCommandStream().setJointMotors(3, 1, motors).toBytes();
    }

    /** Un flux sans commande : son seul en-tête. */
    private static final byte[] RIEN = new SimCommandStream().toBytes();

    private static byte[] envoi(MotorSync sync, float position, JointMotors.Order... orders) {
        SimCommandStream out = new SimCommandStream();
        sync.send(out, 3, 1, orders, joint -> position + joint);
        return out.toBytes();
    }

    @Test
    @DisplayName("T-967 : un corps neuf reçoit tout, avec sa position ; puis seulement ce qui change, sans position")
    void seulCeQuiChange() {
        MotorSync sync = new MotorSync();
        assertArrayEquals(attendu(List.of(new SimCommandStream.JointMotor(0, 0.5f, 1f, 500f, 7f),
                new SimCommandStream.JointMotor(2, 0f, -1f, 50f, 9f))), envoi(sync, 7f, BRAS, ROUE));
        assertArrayEquals(RIEN, envoi(sync, 7f, BRAS, ROUE), "rien ne change, rien ne part");
        JointMotors.Order autre = new JointMotors.Order(2, 0f, 1f, 50f);
        assertArrayEquals(attendu(List.of(new SimCommandStream.JointMotor(2, 0f, 1f, 50f, Float.NaN))),
                envoi(sync, 7f, BRAS, autre));
        assertEquals(autre, sync.last(3)[1]);
    }

    @Test
    @DisplayName("T-967 : après une restauration, tout repart, sans position : le bloc d'état a rendu la sienne")
    void apresRestauration() {
        MotorSync sync = new MotorSync();
        envoi(sync, 7f, BRAS);
        sync.invalidate();
        assertArrayEquals(attendu(List.of(new SimCommandStream.JointMotor(0, 0.5f, 1f, 500f, Float.NaN))),
                envoi(sync, 7f, BRAS));
        assertArrayEquals(RIEN, envoi(sync, 7f, BRAS));
        sync.forget(3);
        assertArrayEquals(attendu(List.of(new SimCommandStream.JointMotor(0, 0.5f, 1f, 500f, 2f))),
                envoi(sync, 2f, BRAS));
    }
}
