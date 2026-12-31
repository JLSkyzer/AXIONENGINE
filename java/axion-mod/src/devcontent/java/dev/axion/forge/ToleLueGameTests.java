package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.damage.DamageListener;
import dev.axion.api.damage.DamageRecord;
import dev.axion.api.damage.DeformationView;
import dev.axion.api.damage.RegionView;
import dev.axion.content.ContentRegistry;
import dev.axion.forge.net.JoueurSimule;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-243 D16, D17 : ce qu'un mod lit et redresse d'une tôle par l'API, et ce que ses écouteurs apprennent, sur le vrai serveur.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ToleLueGameTests {

    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    /** Un engin en tôle : l'acier massif de {@code test/vehicule_tole} ne garderait qu'un pas du champ, qu'aucune moitié ne montre. */
    private static final String ENGIN = "axion:example/buggy";

    /** Le buggy (340 kg) à 17 m/s, en joules : un creux de plusieurs centimètres, loin de la saturation (T-1616). */
    private static final float ENERGIE = 5.0e4f;

    private ToleLueGameTests() {}

    private static void cogner(AxionEntity assembly) {
        assembly.queueHit(new DamageIntake.Hit(false,
                new double[] {assembly.getX(), assembly.getY() + 1.2, assembly.getZ() - 0.5}, new float[] {0f, 1f, 0f},
                ENERGIE, 0f, dev.axion.physics.SimCommandStream.NO_SOURCE, 4 /* api */, 2 /* BLUNT */, 0, "axion:api"));
    }

    private static RegionView pire(DeformationView tole) {
        RegionView pire = tole.regions().get(0);
        for (RegionView region : tole.regions()) {
            pire = region.maxDisplacement() > pire.maxDisplacement() ? region : pire;
        }
        return pire;
    }

    private static long instantanes(JoueurSimule joueur) {
        return joueur.synchronisation().deformation().counters().snapshots();
    }

    /**
     * T-1747 (R-2283) : la tôle d'un engin se lit par région et par part après un choc, se redresse à moitié puis tout à fait, et
     * chaque redressement part aux joueurs.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void t1747_UnModLitEtRedresseLaTole(GameTestHelper helper) {
        AxionEntity engin = AssembliesDeTest.poser(helper, ENGIN,
                new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), DROIT);
        JoueurSimule joueur = JoueurSimule.rejoindre(helper.getLevel(), "carrossier",
                helper.absoluteVec(new Vec3(8.0, DESSUS_DALLE, 11.0)));
        Assembly vue = ForgeAxionApi.view(engin);
        RegionView[] cognee = new RegionView[1];
        long[] envoyes = new long[1];
        helper.onEachTick(joueur::tick);
        helper.startSequence()
                .thenIdle(30)
                .thenExecute(() -> {
                    DeformationView intacte = vue.deformation();
                    helper.assertTrue(intacte.regionCount() > 0, "la definition a des régions");
                    helper.assertTrue(!intacte.isDeformed(), "intacte : " + intacte.regions());
                    helper.assertTrue(intacte.maxDisplacement("capot") == 0f, "une part intacte est à zéro");
                    try {
                        intacte.maxDisplacement("aileron");
                        helper.fail("une part inconnue est refusée");
                    } catch (IllegalArgumentException refus) {
                        helper.assertTrue(refus.getMessage().contains("carrosserie"), "elle cite les siennes : " + refus);
                    }
                    cogner(engin);
                })
                .thenWaitUntil(() -> helper.assertTrue(vue.deformation().isDeformed(), "la tôle porte une marque"))
                // L'élastique retombe : ce qui reste est le plastique.
                .thenIdle(60)
                .thenExecute(() -> {
                    DeformationView tole = vue.deformation();
                    cognee[0] = pire(tole);
                    float max = cognee[0].maxDisplacement();
                    helper.assertTrue(tole.maxDisplacement(cognee[0].part()) == max, "la part prend le pire de ses régions");
                    helper.assertTrue(cognee[0].meanDisplacement() > 0f && cognee[0].meanDisplacement() < max,
                            "la moyenne sous le maximum : " + cognee[0]);
                    float[] champ = tole.sampleField(cognee[0].name());
                    helper.assertTrue(champ.length == cognee[0].nodes() * 3, "trois composantes par nœud");
                    double vu = 0.0;
                    for (int n = 0; n < champ.length; n += 3) {
                        vu = Math.max(vu, Math.sqrt(champ[n] * champ[n] + champ[n + 1] * champ[n + 1]
                                + champ[n + 2] * champ[n + 2]));
                    }
                    helper.assertTrue(Math.abs(vu - max) < 1e-4, "le champ a ce maximum : " + vu + " contre " + max);
                    envoyes[0] = instantanes(joueur);
                    tole.restore(cognee[0].part(), 0.5f);
                    helper.assertTrue(pire(tole).maxDisplacement() == max, "la vue prise reste un instantané");
                    float apres = vue.deformation().maxDisplacement(cognee[0].part());
                    helper.assertTrue(apres > 0f && apres < 0.75f * max, "redressée à moitié : " + max + " puis " + apres);
                })
                .thenWaitUntil(() -> helper.assertTrue(instantanes(joueur) > envoyes[0],
                        "la tôle redressée part au joueur"))
                .thenExecute(() -> {
                    vue.deformation().restore(1f);
                    helper.assertTrue(!vue.deformation().isDeformed(), "tout redressé : " + vue.deformation().regions());
                    joueur.quitter();
                })
                .thenSucceed();
    }

    /** T-1748 (ADR-243 D17) : un choc dit la tôle déformée et l'étape changée ; un redressement ne se dit pas un choc. */
    // Un lot à lui : les écouteurs sont ceux du serveur entier.
    @GameTest(template = "test/plancher_16", batch = "tole_ecouteur", timeoutTicks = 400)
    public static void t1748_LesEcouteursApprennentLaToleEtLEtape(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity tole = AssembliesDeTest.poser(helper, ENGIN,
                new Vec3(5.0, DESSUS_DALLE + 0.3, 8.0), DROIT);
        AxionEntity caisse = AssembliesDeTest.poser(helper, "axion:test/caisse_abimee",
                new Vec3(12.0, DESSUS_DALLE, 8.0), DROIT);
        List<java.util.UUID> deformees = new ArrayList<>();
        List<DamageRecord> etapes = new ArrayList<>();
        List<ContentRegistry.ListenerEntry<DamageListener>> avant = ContentListeners.damageListeners();
        int[] chocs = new int[1];
        helper.startSequence()
                .thenIdle(30)
                .thenExecute(() -> {
                    ContentListeners.publishDamage(List.of(new ContentRegistry.ListenerEntry<>("essai",
                            new DamageListener() {
                                @Override
                                public void deformed(Assembly assembly) {
                                    deformees.add(assembly.entity().getUUID());
                                }

                                @Override
                                public void stageChanged(Assembly assembly, DamageRecord record) {
                                    etapes.add(record);
                                }
                            })));
                    cogner(tole);
                    helper.assertTrue(caisse.hurt(helper.getLevel().damageSources().generic(), 30f), "le coup est retenu");
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    chocs[0] = deformees.size();
                    ForgeAxionApi.view(tole).deformation().restore(1f);
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    ContentListeners.publishDamage(avant);
                    helper.assertTrue(deformees.contains(tole.getUUID()), "la tôle cognée se dit déformée");
                    helper.assertTrue(deformees.size() == chocs[0], "un redressement n'est pas un choc : " + chocs[0]
                            + " puis " + deformees.size());
                    DamageRecord record = etapes.stream().filter(r -> r.assembly().equals(caisse.getUUID())).findFirst()
                            .orElse(null);
                    helper.assertTrue(record != null, "la caisse abîmée dit son étape : " + etapes);
                    helper.assertTrue(record.stageFrom() == 0 && record.stageTo() >= 1 && record.energy() > 0f
                            && record.health() < 1f && !record.part().isEmpty(), "ses étapes, sa santé, sa part : " + record);
                })
                .thenSucceed();
    }

    /** T-1748 (ADR-243 D9) : une attache relue avec son assembly se dit rétablie, sans être rejugée ni redite attachée. */
    // Un lot à lui : les écouteurs sont ceux du serveur entier.
    @GameTest(template = "test/plancher_16", batch = "attache_retablie", timeoutTicks = 400)
    public static void t1748_UneAttacheRevenueSeDitRetablie(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity a = AssembliesDeTest.poser(helper, "axion:test/maillon", new Vec3(6.0, DESSUS_DALLE + 0.05, 8.0), DROIT);
        AxionEntity b = AssembliesDeTest.poser(helper, "axion:test/maillon", new Vec3(7.2, DESSUS_DALLE + 0.05, 8.0), DROIT);
        List<String> vus = new ArrayList<>();
        List<ContentRegistry.AttachmentListenerEntry> avant = AttachmentRuntime.publishedListeners();
        net.minecraft.nbt.CompoundTag[] sauvegarde = new net.minecraft.nbt.CompoundTag[1];
        helper.startSequence()
                .thenIdle(20)
                .thenExecute(() -> {
                    var pose = ForgeAxionApi.view(a).attachments().attach("avant", ForgeAxionApi.view(b), "arriere", "rope");
                    helper.assertTrue(pose.attached(), "attachée : " + pose);
                    AttachmentRuntime.publishListeners(List.of(new ContentRegistry.AttachmentListenerEntry("essai",
                            new dev.axion.api.attach.AttachmentListener() {
                                @Override
                                public boolean allow(Assembly assembly, String socket, Optional<Assembly> other,
                                        String otherSocket, String kind) {
                                    vus.add("allow");
                                    return true;
                                }

                                @Override
                                public void attached(Assembly assembly, String socket, Optional<Assembly> other,
                                        String otherSocket, String kind) {
                                    vus.add("attached");
                                }

                                @Override
                                public void restored(Assembly assembly, String socket, Optional<Assembly> other,
                                        String otherSocket, String kind) {
                                    vus.add("restored " + socket + " " + otherSocket + " " + kind + " " + other.isPresent());
                                }
                            })));
                })
                .thenIdle(5)
                .thenExecute(() -> sauvegarde[0] = AttachesGameTests.decharger(helper, b))
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(vus.isEmpty(), "partie, elle ne dit rien de tel : " + vus);
                    AttachesGameTests.recharger(helper, sauvegarde[0]);
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    AttachmentRuntime.publishListeners(avant);
                    helper.assertTrue(vus.equals(List.of("restored avant arriere rope true")), "rétablie, une fois : " + vus);
                })
                .thenSucceed();
    }
}
