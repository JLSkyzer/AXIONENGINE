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

    /**
     * ADR-207 D5, précision du 2026-12-17 (A178) : un engin à 300 blocs au-dessus du sol, plus haut que les tuiles de
     * collision n'en posent ({@code world.tile_radius}), a l'échelle 1 quand le sol est à moins de {@code near} : le relief
     * des chunks chargés le dit au natif. Avant le correctif, rien n'était posé sous lui et son échelle était entière.
     *
     * <p>L'échelle se pose sur l'overworld des essais par l'API : un lot à lui, qu'aucun autre essai ne partage, et rendue en
     * {@code finally}. L'essai relève aussi, sans le juger, ce que coûte la lecture des colonnes de tous les chunks chargés,
     * à la machine du passage.
     */
    @GameTest(template = "test/plancher", batch = "adr207_relief", timeoutTicks = 400)
    public static void adr207_LeReliefDesChunksChargesCompteSansTuile(GameTestHelper helper) {
        net.minecraft.server.level.ServerLevel level = helper.getLevel();
        ResourceKey<Level> cle = level.dimension();
        DistanceScale large = new DistanceScale(20, DistanceScale.Axes.HORIZONTAL, 2000, 4000);
        AxionApi.get().physics().setDistanceScale(cle, large);
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE + 300, 4.0));
        AxionEntity engin = AssembliesDeTest.poser(helper, VEHICULE, new Vec3(4.5, DESSUS_DALLE + 300, 4.5), DROIT);
        long dimension = dev.axion.world.DimensionId.of(cle.location().toString());
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(engin.hasPhysicalBounds(), "l'engin est simulé"))
                .thenIdle(10)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(TerrainColumns.SERVER.sentCount(dimension) > 0,
                                "le relief de l'overworld est parti au natif : "
                                        + TerrainColumns.SERVER.sentCount(dimension) + " colonnes, "
                                        + TerrainColumns.SERVER.loadedCount(dimension) + " chunks chargés");
                        double hauteur = engin.getY() - helper.absolutePos(net.minecraft.core.BlockPos.ZERO).getY();
                        helper.assertTrue(hauteur > 200, "l'engin vole encore haut : " + hauteur);
                        helper.assertTrue(engin.distanceScale() == 1.0,
                                "le sol, à moins de near, compte sans tuile : s_eff " + engin.distanceScale());
                        // Le coût, relevé : la lecture des colonnes des chunks chargés autour de l'engin (32 × 32 au plus).
                        int chunks = 0;
                        long debut = System.nanoTime();
                        int cote = 16;
                        int cx = engin.chunkPosition().x;
                        int cz = engin.chunkPosition().z;
                        for (int x = cx - cote; x < cx + cote; x++) {
                            for (int z = cz - cote; z < cz + cote; z++) {
                                if (TerrainColumns.column(level, x, z) != null) {
                                    chunks++;
                                }
                            }
                        }
                        long nanos = System.nanoTime() - debut;
                        org.slf4j.LoggerFactory.getLogger(EchelleDesDistancesGameTests.class).info(
                                "AXION : essai du relief : {} colonnes lues en {} µs, soit {} µs par chunk chargé",
                                chunks, nanos / 1000, chunks == 0 ? 0 : nanos / 1000.0 / chunks);
                    } finally {
                        AxionApi.get().physics().setDistanceScale(cle, DistanceScale.NONE);
                    }
                })
                .thenSucceed();
    }

    /**
     * A181, CAP-117 : l'échelle des distances propre à une assembly, posée par l'API d'un mod, dans l'overworld des essais
     * qui n'en a pas. Un véhicule à 300 blocs au-dessus du sol plat : (1) réglé à 20 avec la bande par défaut, il a
     * l'échelle entière, et le relief de l'overworld part au natif alors que la dimension n'a pas d'échelle ; (2) la même
     * cause pose une bande de 2 000 à 4 000 blocs : le sol, à moins de {@code near}, le ramène à 1 ; (3) le réglage est
     * gardé dans le NBT ; (4) la dimension réglée à 10, l'échelle 1 propre l'en exempte ; (5) retiré, l'assembly suit de
     * nouveau sa dimension, et sans échelle nulle part le relief se retire.
     */
    @GameTest(template = "test/plancher", batch = "a181_echelle_propre", timeoutTicks = 400)
    public static void a181_LEchellePropreDUneAssembly(GameTestHelper helper) {
        net.minecraft.server.level.ServerLevel level = helper.getLevel();
        ResourceKey<Level> cle = level.dimension();
        long dimension = dev.axion.world.DimensionId.of(cle.location().toString());
        String cause = "axion_test:echelle_propre";
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE + 300, 4.0));
        AxionEntity engin = AssembliesDeTest.poser(helper, VEHICULE, new Vec3(4.5, DESSUS_DALLE + 300, 4.5), DROIT);
        dev.axion.api.assembly.Assembly api = AxionApi.get().assemblies().byEntity(engin).orElseThrow();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(engin.hasPhysicalBounds(), "l'engin est simulé"))
                .thenExecute(() -> {
                    helper.assertTrue(AxionApi.get().physics().distanceScale(level).scale().isNone(),
                            "l'overworld des essais n'a pas d'échelle");
                    api.setDistanceScale(DistanceScale.of(20), cause);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(engin.distanceScale() - 20.0) < 1e-3,
                            "loin de tout, l'échelle propre entière : s_eff " + engin.distanceScale());
                    helper.assertTrue(TerrainColumns.SERVER.sentCount(dimension) > 0,
                            "le relief part pour une assembly à l'échelle : "
                                    + TerrainColumns.SERVER.sentCount(dimension) + " colonnes");
                    api.setDistanceScale(new DistanceScale(20, DistanceScale.Axes.HORIZONTAL, 2000, 4000), cause);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(engin.distanceScale() == 1.0,
                            "le sol, à moins de near, la ramène à 1 : s_eff " + engin.distanceScale());
                    net.minecraft.nbt.CompoundTag sauve = engin.saveWithoutId(new net.minecraft.nbt.CompoundTag());
                    helper.assertTrue(sauve.toString().contains("axion:dscale"), "le réglage est gardé : " + sauve);
                    helper.assertTrue(api.distanceScaleCauses().containsKey(cause), "la cause est dite");
                    api.setDistanceScale(DistanceScale.NONE, cause);
                    AxionApi.get().physics().setDistanceScale(cle, DistanceScale.of(10));
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(engin.distanceScale() == 1.0,
                                "l'échelle 1 propre exempte de celle de la dimension : s_eff " + engin.distanceScale());
                        helper.assertTrue(api.clearDistanceScale(cause), "le retrait trouve la cause");
                    } catch (RuntimeException echec) {
                        AxionApi.get().physics().setDistanceScale(cle, DistanceScale.NONE);
                        throw echec;
                    }
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(Math.abs(engin.distanceScale() - 10.0) < 1e-3,
                                "retirée, l'assembly suit sa dimension : s_eff " + engin.distanceScale());
                        helper.assertTrue(api.ownDistanceScale().isEmpty(), "plus d'échelle propre");
                    } finally {
                        AxionApi.get().physics().setDistanceScale(cle, DistanceScale.NONE);
                    }
                })
                .thenIdle(5)
                .thenExecute(() -> helper.assertTrue(TerrainColumns.SERVER.sentCount(dimension) == 0,
                        "sans échelle nulle part, le relief se retire : " + TerrainColumns.SERVER.sentCount(dimension)))
                .thenSucceed();
    }
}
