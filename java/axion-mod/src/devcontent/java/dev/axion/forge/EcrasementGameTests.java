package dev.axion.forge;

import java.util.Arrays;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * CAP-125, CAP-126 : l'écrasement lent, vu au serveur. Un tombereau chenillé de plus de quatre tonnes se pose en travers d'un
 * buggy : ses chenilles s'appuient par des rayons, sans collider, et marquent pourtant la tôle ; le creux avance tant que la
 * charge dépasse ce que la tôle tient, puis s'arrête, l'engin toujours dessus.
 *
 * <p>Contenu de développement, jamais empaqueté (R-1790).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class EcrasementGameTests {

    private static final Logger LOGGER = LoggerFactory.getLogger(EcrasementGameTests.class);

    /** Le dessus de la dalle du gabarit, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;
    private static final Vec3 CENTRE = new Vec3(8.5, DESSUS_DALLE, 8.5);
    /** Le buggy en travers : sa longueur passe sous les deux chenilles, que sa largeur n'atteint pas. */
    private static final float[] EN_TRAVERS = {0f, 0.70710677f, 0f, 0.70710677f};
    private static final float[] DROIT = {0f, 0f, 0f, 1f};
    /** Juste au-dessus de l'arceau, à 1,33 m. */
    private static final double HAUTEUR = 1.5;
    /** Sans une marque de plus pendant deux secondes, l'écrasement est arrêté. */
    private static final int CALME = 40;

    private EcrasementGameTests() {}

    /**
     * T-1621 : la tôle garde la marque des chenilles, et l'écrasement finit. Le tombereau reste posé sur le buggy : ce n'est pas
     * sa chute à côté qui l'arrête.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900)
    public static void unEnginChenilleEcraseUnBuggyPuisLeCreuxSArrete(GameTestHelper helper) {
        ecraser(helper, 0.0);
    }

    /** T-1621, posé un peu de côté : deux échantillons de chenille tombent autrement dans les mailles de la tôle (T-1710). */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900)
    public static void unEnginChenilleEcraseUnBuggyDeCotePuisLeCreuxSArrete(GameTestHelper helper) {
        ecraser(helper, 0.07);
    }

    /** T-1621, plus de côté encore. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900)
    public static void unEnginChenilleEcraseUnBuggyPlusDeCotePuisLeCreuxSArrete(GameTestHelper helper) {
        ecraser(helper, 0.16);
    }

    private static void ecraser(GameTestHelper helper, double decalage) {
        ObservateursDeTest.declarer(helper, CENTRE);
        AxionEntity buggy = AssembliesDeTest.poser(helper, "axion:example/buggy", CENTRE, EN_TRAVERS);
        AxionEntity[] tombereau = {null};
        byte[][] champ = {null};
        int[] sansChangement = {0};
        int[] changements = {0};
        helper.runAfterDelay(40, () -> {
            helper.assertTrue(empreinte(buggy).length == 0, "posé sur ses roues, le buggy est intact");
            tombereau[0] = AssembliesDeTest.poser(helper, "axion:example/crawler_dumper", CENTRE.add(decalage, HAUTEUR, decalage / 2), DROIT);
        });
        helper.onEachTick(() -> {
            if (tombereau[0] == null) {
                return;
            }
            byte[] vu = empreinte(buggy);
            if (vu.length == 0 || Arrays.equals(vu, champ[0])) {
                sansChangement[0] += vu.length == 0 ? 0 : 1;
                return;
            }
            champ[0] = vu;
            sansChangement[0] = 0;
            changements[0]++;
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(champ[0] != null, "la tôle du buggy garde une marque");
            helper.assertTrue(sansChangement[0] >= CALME, "l'écrasement s'arrête : " + changements[0]
                    + " marques, la dernière il y a " + sansChangement[0] + " tick(s)");
            double garde = tombereau[0].getY() - helper.absoluteVec(CENTRE).y;
            helper.assertTrue(garde > 0.4, "le tombereau est resté sur le buggy : " + garde + " m au-dessus de la dalle");
            LOGGER.info("[essai] écrasement à {} m du centre : {} marques, tombereau à {} m de la dalle", decalage, changements[0],
                    garde);
        });
    }

    /** {@return les empreintes du champ que le serveur tient pour l'assembly, vides si rien n'y a bougé} */
    private static byte[] empreinte(AxionEntity assembly) {
        byte[] bloc = DeformFields.digests(RuntimeAccess.get().outcome().context(), AssemblyRuntime.handleIndexOf(assembly),
                AssemblyRuntime.GENERATION, new byte[1024]);
        return bloc == null ? new byte[0] : bloc;
    }
}
