package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.DistanceScaleSetting;
import dev.axion.forge.net.JoueurSimule;
import dev.axion.lifecycle.AxionRuntime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-207, tranche 4d : le câblage Forge de l'échelle des distances (CAP-113, R-102). Les unités de 4b et 4c le prouvent
 * sans jeu ; ces essais prouvent ce que seul le jeu relie : l'API d'un mod, le fichier de surcharges du serveur et le
 * contenu enregistré se superposent dans l'ordre promis, {@code /axion dimension} le dit et nomme les grappes du natif, et
 * {@code /axion info} dit la grappe d'une assembly.
 *
 * <p>Les réglages se posent sur une dimension qui n'existe pas ({@code axion:essai_echelle}) : l'overworld, où d'autres essais
 * tournent en parallèle, garde son échelle. Chaque essai rend ce qu'il a posé, même en échouant.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class EchelleDesDistancesGameTests {

    private static final String FICTIVE = "axion:essai_echelle";
    private static final String VEHICULE = "axion:test/vehicule";
    private static final float[] DROIT = {0f, 0f, 0f, 1f};
    /** Le dessus de la dalle des gabarits, relatif au gabarit. */
    private static final double DESSUS_DALLE = 2.0;

    private EchelleDesDistancesGameTests() {}

    private static DistanceScale echelle(double valeur) {
        return new DistanceScale(valeur, DistanceScale.Axes.HORIZONTAL, 16, 64);
    }

    /** Ce que chaque source dit de toutes les dimensions, pour le rendre tel quel après l'essai. */
    private static Map<DistanceScaleSetting.Source, Map<String, DistanceScale>> sauver(AxionRuntime runtime) {
        Map<DistanceScaleSetting.Source, Map<String, DistanceScale>> saved = new LinkedHashMap<>();
        for (DistanceScaleSetting.Source source : List.of(DistanceScaleSetting.Source.SERVER,
                DistanceScaleSetting.Source.CONTENT)) {
            Map<String, DistanceScale> layer = new LinkedHashMap<>();
            for (String dimension : runtime.distanceScales().settings().keySet()) {
                DistanceScale said = runtime.distanceScales().layersOf(dimension).get(source);
                if (said != null) {
                    layer.put(dimension, said);
                }
            }
            saved.put(source, layer);
        }
        return saved;
    }

    private static void rendre(AxionRuntime runtime, Map<DistanceScaleSetting.Source, Map<String, DistanceScale>> saved) {
        runtime.distanceScales().setApi(FICTIVE, DistanceScale.NONE);
        runtime.distanceScales().replace(DistanceScaleSetting.Source.SERVER,
                saved.get(DistanceScaleSetting.Source.SERVER));
        runtime.distanceScales().replace(DistanceScaleSetting.Source.CONTENT,
                saved.get(DistanceScaleSetting.Source.CONTENT));
    }

    private static String dit(GameTestHelper helper, String commande) {
        return String.join("\n", DiagGameTests.say(helper, commande));
    }

    /**
     * Les trois sources se superposent : le fichier du serveur l'emporte sur l'API d'un mod, qui l'emporte sur le contenu
     * enregistré ; retirer la plus forte rend la suivante ; {@code /axion dimension} dit l'échelle en vigueur, sa source et
     * ce que chacune dit, la recouverte étant nommée.
     */
    @GameTest(template = "test/plancher")
    public static void adr207_LesTroisSourcesDeLEchelleSeSuperposentDansLOrdrePromis(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        var saved = sauver(runtime);
        ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, new ResourceLocation(FICTIVE));
        try {
            helper.assertTrue(runtime.distanceScales().setting(FICTIVE).source() == DistanceScaleSetting.Source.NONE,
                    "aucune échelle au départ");
            String aucune = dit(helper, "axion dimension " + FICTIVE);
            helper.assertTrue(aucune.contains("aucune, 1 bloc = 1 mètre partout"), aucune);

            runtime.distanceScales().replace(DistanceScaleSetting.Source.CONTENT, Map.of(FICTIVE, echelle(2)));
            helper.assertTrue(runtime.distanceScales().setting(FICTIVE).source() == DistanceScaleSetting.Source.CONTENT,
                    "le contenu seul");

            // L'API d'un mod, par la porte publique, au fil du serveur.
            AxionApi.get().physics().setDistanceScale(dimension, echelle(10));
            var api = runtime.distanceScales().setting(FICTIVE);
            helper.assertTrue(api.source() == DistanceScaleSetting.Source.API && api.scale().scale() == 10,
                    "l'API recouvre le contenu : " + api);
            String avecApi = dit(helper, "axion dimension " + FICTIVE);
            helper.assertTrue(avecApi.contains("échelle des distances : 10,") && avecApi.contains("source : API d'un mod")
                    && avecApi.contains("contenu enregistré par un mod : 2,") && avecApi.contains("(recouverte)"),
                    avecApi);

            // Le fichier du serveur, tel que l'entrée du mod le pose.
            runtime.onServerDistanceScales(Map.of(FICTIVE, echelle(4)));
            var serveur = runtime.distanceScales().setting(FICTIVE);
            helper.assertTrue(serveur.source() == DistanceScaleSetting.Source.SERVER && serveur.scale().scale() == 4,
                    "le fichier recouvre l'API : " + serveur);
            helper.assertTrue(runtime.distanceScales().layersOf(FICTIVE).size() == 3, "les trois sources sont gardées");
            String avecFichier = dit(helper, "axion dimension " + FICTIVE);
            helper.assertTrue(avecFichier.contains("source : fichier de surcharges du serveur")
                    && avecFichier.contains("API d'un mod : 10,"), avecFichier);

            // Retirer la plus forte rend la suivante.
            runtime.onServerDistanceScales(Map.of());
            helper.assertTrue(runtime.distanceScales().setting(FICTIVE).source() == DistanceScaleSetting.Source.API,
                    "sans le fichier, l'API");
            AxionApi.get().physics().setDistanceScale(dimension, DistanceScale.NONE);
            helper.assertTrue(runtime.distanceScales().setting(FICTIVE).source() == DistanceScaleSetting.Source.CONTENT,
                    "sans l'API, le contenu");
            runtime.distanceScales().replace(DistanceScaleSetting.Source.CONTENT, Map.of());
            helper.assertTrue(runtime.distanceScales().setting(FICTIVE).source() == DistanceScaleSetting.Source.NONE,
                    "sans rien, aucune échelle");
        } finally {
            rendre(runtime, saved);
        }
        helper.succeed();
    }

    /**
     * L'API lit le réglage de la dimension du monde qu'on lui donne : l'overworld des GameTests n'a pas d'échelle, et
     * {@code AxionApi.physics().distanceScale(level)} le dit (source « aucune »), sans toucher à une dimension réelle.
     */
    @GameTest(template = "test/plancher")
    public static void adr207_LApiDitQueLOverworldDesEssaisNAPasDEchelle(GameTestHelper helper) {
        var setting = AxionApi.get().physics().distanceScale(helper.getLevel());
        helper.assertTrue(setting.scale().isNone() && setting.source() == DistanceScaleSetting.Source.NONE,
                "l'overworld des GameTests n'a pas d'échelle : " + setting);
        helper.succeed();
    }

    /**
     * {@code /axion dimension} nomme les grappes que le natif tient, et {@code /axion info} dit celle d'une assembly : avec un
     * véhicule et un joueur près de lui, au moins une grappe contient l'assembly, d'origine à moins de 1 024 blocs d'elle.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void adr207_LesCommandesNommentLaGrappeDUneAssembly(GameTestHelper helper) {
        AxionEntity vehicule = AssembliesDeTest.poser(helper, VEHICULE, new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), DROIT);
        JoueurSimule joueur = JoueurSimule.rejoindre(helper.getLevel(), "echelle_cmd",
                helper.absoluteVec(new Vec3(6.5, DESSUS_DALLE + 1.0, 4.5)));
        helper.onEachTick(() -> {
            if (joueur.connecte()) {
                joueur.tick();
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds(), "le véhicule est simulé"))
                .thenIdle(5)
                .thenExecute(() -> {
                    try {
                        String monde = dit(helper, "axion dimension");
                        helper.assertTrue(monde.contains("grappes de simulation : ")
                                && !monde.contains("grappes de simulation : 0,") && monde.contains("    grappe "),
                                "au moins une grappe tenue par le natif, nommée : " + monde);
                        String info = dit(helper, "axion info " + vehicule.getStringUUID());
                        helper.assertTrue(info.contains("assembly " + VEHICULE) && info.contains("grappe : grappe ")
                                && !info.contains("inconnue du natif"), "l'assembly a sa grappe : " + info);
                    } finally {
                        joueur.quitter();
                        vehicule.discard();
                    }
                })
                .thenSucceed();
    }
}
