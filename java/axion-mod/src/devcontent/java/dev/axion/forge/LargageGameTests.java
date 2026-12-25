package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.Launch;
import dev.axion.api.attach.AttachResult;
import dev.axion.api.attach.Release;
import dev.axion.api.content.DefinitionRef;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;

/**
 * ADR-214 D10, tranche 8 (T-1033) : larguer et lancer depuis un porteur, sur le serveur et la vraie physique. La charge
 * garde la vitesse du porteur au point de l'attache, et la paire écartée ne se touche pas le temps de se dégager.
 *
 * <p>Le maillon de ces essais ({@code axion:test/maillon_flottant}) est celui d'{@code axion:test/maillon} — un cube d'un
 * bloc à deux sockets, {@code avant} en +x et {@code arriere} en -x, que {@code rigid} accepte — sans pesanteur : un corps
 * qui tomberait ferait un écart que l'exclusion ne rend pas, et un lancer créé quelques ticks après sa demande serait
 * décalé de ce qu'a parcouru son porteur. Seule leur paire compte.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class LargageGameTests {

    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private static final String MAILLON = "axion:test/maillon_flottant";

    private LargageGameTests() {}

    private static Assembly vue(AxionEntity entite) {
        return ForgeAxionApi.view(entite);
    }

    private static DefinitionRef maillon() {
        return new DefinitionRef(new ResourceLocation("axion", "test/maillon_flottant"));
    }

    private static double ecart(AxionEntity a, AxionEntity b) {
        return a.position().distanceTo(b.position());
    }

    /**
     * Un lancer à vitesse de rotation : le porteur tourne à 1 rad/s autour de y, le point est à 3 blocs de son repère —
     * la charge part à {@code ω × r}, soit 3 m/s dans le plan horizontal, et tourne avec lui.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void t1033_UnLancerPrendLaVitesseDuPorteurAuPoint(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity porteur = AssembliesDeTest.poser(helper, MAILLON, new Vec3(8.0, DESSUS_DALLE + 6.0, 8.0), DROIT);
        AxionEntity[] charge = new AxionEntity[1];
        // Des conditions, pas des ticks : à un tick fixe, un serveur chargé n'avait pas encore rendu la rotation du porteur,
        // et la charge partait à la vitesse nulle qu'il disait (recette de M5b, un passage de 393 essais).
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(porteur.simulated(), "le porteur a son corps"))
                .thenExecute(() -> vue(porteur).setAngularVelocity(new Vec3(0, 1, 0)))
                .thenWaitUntil(() -> helper.assertTrue(vue(porteur).angularVelocity().y > 0.9,
                        "le porteur tourne : " + vue(porteur).angularVelocity()))
                .thenExecute(() -> {
                    Vec3 point = vue(porteur).transform().position();
                    Assembly lancee = AxionApi.get().assemblies().spawn(helper.getLevel(), maillon(),
                            point.add(0, 0, 3), new Quaternionf(), Launch.from(vue(porteur), new Vec3(0, 0, 3)));
                    charge[0] = (AxionEntity) lancee.entity();
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(charge[0] != null && charge[0].simulated(), "la charge a son corps");
                    Vec3 v = vue(charge[0]).linearVelocity();
                    double horizontale = Math.hypot(v.x, v.z);
                    helper.assertTrue(horizontale > 2.5 && horizontale < 3.5,
                            "la charge garde ω × r = 3 m/s au point : " + v + " (porteur " + vue(porteur).linearVelocity()
                                    + ", ω " + vue(porteur).angularVelocity() + ")");
                    helper.assertTrue(vue(charge[0]).angularVelocity().y > 0.5,
                            "elle tourne avec lui : " + vue(charge[0]).angularVelocity());
                })
                .thenSucceed();
    }

    /** Un lancer dans la boîte du porteur, collision écartée : les deux restent l'un dans l'autre, sans s'éjecter. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void t1033_UnLancerSansCollisionResteDansSonPorteur(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity porteur = AssembliesDeTest.poser(helper, MAILLON, new Vec3(8.0, DESSUS_DALLE + 6.0, 8.0), DROIT);
        AxionEntity[] charge = new AxionEntity[1];
        helper.runAfterDelay(20, () -> charge[0] = (AxionEntity) AxionApi.get().assemblies().spawn(helper.getLevel(),
                maillon(), vue(porteur).transform().position(), new Quaternionf(),
                Launch.from(vue(porteur), Vec3.ZERO)).entity());
        helper.runAfterDelay(50, () -> helper.succeedWhen(() -> {
            helper.assertTrue(charge[0].simulated(), "la charge a son corps");
            helper.assertTrue(ecart(porteur, charge[0]) < 0.6, "écartés, ils ne se repoussent pas : " + ecart(porteur,
                    charge[0]) + " blocs");
        }));
    }

    /** Le témoin : le même lancer, la collision non écartée, et le chevauchement repousse la charge. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void t1033_SansEcartLeChevauchementRepousse(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity porteur = AssembliesDeTest.poser(helper, MAILLON, new Vec3(8.0, DESSUS_DALLE + 6.0, 8.0), DROIT);
        AxionEntity[] charge = new AxionEntity[1];
        helper.runAfterDelay(20, () -> charge[0] = (AxionEntity) AxionApi.get().assemblies().spawn(helper.getLevel(),
                maillon(), vue(porteur).transform().position(), new Quaternionf(),
                Launch.from(vue(porteur), Vec3.ZERO).release(Release.plain())).entity());
        helper.runAfterDelay(50, () -> helper.succeedWhen(() -> {
            helper.assertTrue(charge[0].simulated(), "la charge a son corps");
            helper.assertTrue(ecart(porteur, charge[0]) > 0.9, "sans écart, le chevauchement les repousse : " + ecart(
                    porteur, charge[0]) + " blocs");
        }));
    }

    /**
     * Un largage : deux maillons attachés en {@code rigid} avancent ensemble ; la charge libérée avec
     * {@link Release#noCollisionUntilClear()} garde la vitesse qu'elle avait (celle du porteur au point de l'attache) et
     * l'attache n'est plus.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void t1033_UneChargeLargueeGardeSaVitesse(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity porteur = AssembliesDeTest.poser(helper, MAILLON, new Vec3(6.0, DESSUS_DALLE + 6.0, 8.0), DROIT);
        AxionEntity charge = AssembliesDeTest.poser(helper, MAILLON, new Vec3(7.2, DESSUS_DALLE + 6.0, 8.0), DROIT);
        double[] z = new double[2];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(porteur.simulated() && charge.simulated(), "deux corps"))
                .thenExecute(() -> {
                    AttachResult posee = vue(porteur).attachments().attach("avant", vue(charge), "arriere", "rigid");
                    helper.assertTrue(posee.status() == AttachResult.Status.ATTACHED, "attachés : " + posee.message());
                })
                .thenIdle(4)
                .thenExecute(() -> {
                    vue(porteur).setLinearVelocity(new Vec3(0, 0, 6));
                    vue(charge).setLinearVelocity(new Vec3(0, 0, 6));
                    z[0] = charge.position().z;
                })
                // La vitesse imposée part au natif au tick suivant, et la pose de l'entité la suit : on attend qu'elle ait
                // avancé, sans fixer le tick.
                .thenWaitUntil(() -> helper.assertTrue(charge.position().z - z[0] > 1.5,
                        "la charge avance avec son porteur : " + (charge.position().z - z[0]) + " bloc(s) (porteur "
                                + vue(porteur).linearVelocity() + ", charge " + vue(charge).linearVelocity()
                                + ", endormie " + charge.asleep() + ")"))
                .thenExecute(() -> {
                    helper.assertTrue(vue(porteur).attachments().detach("avant", Release.noCollisionUntilClear()),
                            "une attache tenait");
                    z[1] = charge.position().z;
                })
                .thenIdle(12)
                .thenExecute(() -> {
                    helper.assertTrue(vue(porteur).attachments().list().isEmpty(), "l'attache est défaite");
                    helper.assertTrue(charge.position().z - z[1] > 1.0, "la charge garde sa vitesse après le largage : "
                            + (charge.position().z - z[1]) + " bloc(s) en 12 ticks");
                })
                .thenSucceed();
    }

    /** Un {@link Launch} refuse un vecteur non fini, part sans collision et se règle sans changer l'original. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 40)
    public static void t1033_UnLancerSeRegleEtRefuseCeQuiNEstPasFini(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity porteur = AssembliesDeTest.poser(helper, MAILLON, new Vec3(8.0, DESSUS_DALLE + 6.0, 8.0), DROIT);
        helper.runAfterDelay(2, () -> {
            boolean refuse = false;
            try {
                new Launch(vue(porteur), new Vec3(Double.NaN, 0, 0), Vec3.ZERO, Release.plain());
            } catch (IllegalArgumentException attendu) {
                refuse = true;
            }
            helper.assertTrue(refuse, "un point non fini est refusé");
            Launch depart = Launch.from(vue(porteur), new Vec3(0, -1, 2));
            helper.assertTrue(depart.boost().equals(Vec3.ZERO), "pas de vitesse ajoutée au départ");
            helper.assertTrue(depart.release().excludesCollision(), "écarté par défaut : c'est la raison d'être d'un lancer");
            Launch pousse = depart.impulse(new Vec3(0, 0, 30)).release(Release.plain());
            helper.assertTrue(pousse.boost().equals(new Vec3(0, 0, 30)), "la vitesse ajoutée est celle demandée");
            helper.assertTrue(!pousse.release().excludesCollision(), "la règle de collision est celle demandée");
            helper.assertTrue(depart.boost().equals(Vec3.ZERO), "l'original n'a pas bougé");
            helper.succeed();
        });
    }
}
