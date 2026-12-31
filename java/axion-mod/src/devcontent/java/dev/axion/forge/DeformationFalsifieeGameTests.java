package dev.axion.forge;

import dev.axion.forge.net.JoueurSimule;
import dev.axion.net.AckMessage;
import dev.axion.net.Fragments;
import dev.axion.net.MessageKinds;
import java.util.Arrays;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * T-826 : un client qui envoie des messages de déformation falsifiés ne change pas le champ du serveur. Le joueur simulé les
 * envoie par le vrai canal ; le champ se lit par ses empreintes, au natif, avant et après.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class DeformationFalsifieeGameTests {

    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private DeformationFalsifieeGameTests() {}

    private static byte[] empreinte(AxionEntity assembly) {
        byte[] bloc = DeformFields.digests(RuntimeAccess.get().outcome().context(), AssemblyRuntime.handleIndexOf(assembly),
                AssemblyRuntime.GENERATION, new byte[1024]);
        return bloc == null ? new byte[0] : bloc;
    }

    private static void envoyer(JoueurSimule joueur, byte[] message) {
        for (byte[] trame : Fragments.split(message, 1)) {
            joueur.envoyer(trame);
        }
    }

    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void t826_UnClientNeChangePasLeChampDuServeur(GameTestHelper helper) {
        AxionEntity buggy = AssembliesDeTest.poser(helper, "axion:test/vehicule_tole",
                new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), DROIT);
        JoueurSimule joueur = JoueurSimule.rejoindre(helper.getLevel(), "menteur",
                helper.absoluteVec(new Vec3(8.0, DESSUS_DALLE, 11.0)));
        byte[][] avant = new byte[1][];
        helper.onEachTick(joueur::tick);
        helper.startSequence()
                .thenIdle(30)
                .thenExecute(() -> buggy.queueHit(new DamageIntake.Hit(false,
                        new double[] {buggy.getX(), buggy.getY() + 1.2, buggy.getZ() - 0.5}, new float[] {0f, 1f, 0f},
                        3.0e5f, 0f, dev.axion.physics.SimCommandStream.NO_SOURCE, 4 /* api */, 2 /* BLUNT */, 0,
                        "axion:api")))
                .thenWaitUntil(() -> helper.assertTrue(empreinte(buggy).length > 0, "la tôle porte une marque"))
                .thenIdle(40)
                .thenExecute(() -> {
                    avant[0] = empreinte(buggy);
                    // Les empreintes du serveur, un octet changé : un champ que le serveur n'a pas, puis des messages que
                    // seul le serveur écrit.
                    byte[] faux = avant[0].clone();
                    faux[faux.length - 1] ^= 0x5A;
                    envoyer(joueur, new AckMessage(0, List.of(), new AckMessage.Digests(Integer.MAX_VALUE, List.of(
                            new AckMessage.EngineDigests(AssemblyRuntime.handleIndexOf(buggy), false, faux)))).encode());
                    for (int genre : new int[] {MessageKinds.DEFORM_SNAPSHOT, MessageKinds.IMPACTS}) {
                        byte[] message = new byte[64];
                        message[0] = (byte) genre;
                        envoyer(joueur, message);
                    }
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    helper.assertTrue(joueur.connecte(), "le serveur garde la connexion");
                    helper.assertTrue(Arrays.equals(avant[0], empreinte(buggy)),
                            "le champ du serveur est le même : " + Arrays.toString(avant[0]) + " puis "
                                    + Arrays.toString(empreinte(buggy)));
                    joueur.quitter();
                })
                .thenSucceed();
    }
}
