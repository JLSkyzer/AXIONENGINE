package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.render.InstanceView;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-194 : la distance de dessin et le biais de LOD d'une instance, au serveur — la commande, l'API, la sauvegarde. Ce
 * qu'ils changent à l'image se juge au banc de rendu.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class VueDInstanceGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private VueDInstanceGameTests() {}

    private static boolean dit(List<String> lignes, String attendu) {
        return lignes.stream().anyMatch(ligne -> ligne.contains(attendu));
    }

    /**
     * ADR-194 D5 et D6 : {@code /axion view} pose chaque valeur et la dit, hors bornes elle est refusée sans rien changer,
     * {@code reset} rend l'instance à sa definition ; l'API lit et écrit les mêmes valeurs.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr194_laCommandeEtLApiReglentLeDessinDUneInstance(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/echelle/cube_entier", new Vec3(4.5, DESSUS_DALLE + 0.1, 4.5), DROIT);
        var serveur = helper.getLevel().getServer();
        String cible = "axion view " + assembly.getUUID();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.held() != null, "la definition est compilée"))
                .thenExecute(() -> {
                    List<String> depart = DefinitionsCommandGameTests.commande(serveur, cible);
                    helper.assertTrue(dit(depart, "assembly absente, definition sans limite"), "au départ : " + depart);

                    List<String> distance = DefinitionsCommandGameTests.commande(serveur, cible + " distance 64");
                    helper.assertTrue(dit(distance, "assembly 64, definition sans limite, vaut 64"), "posée : " + distance);
                    DefinitionsCommandGameTests.commande(serveur, cible + " lod 2");
                    helper.assertTrue(assembly.view().equals(new InstanceView(OptionalDouble.of(64.0), OptionalInt.of(2))),
                            "les deux valeurs : " + assembly.view());

                    DefinitionsCommandGameTests.commande(serveur, cible + " distance 100001");
                    DefinitionsCommandGameTests.commande(serveur, cible + " lod 4");
                    helper.assertTrue(assembly.view().equals(new InstanceView(OptionalDouble.of(64.0), OptionalInt.of(2))),
                            "hors bornes, rien ne change : " + assembly.view());

                    Assembly api = ForgeAxionApi.view(assembly);
                    helper.assertTrue(api.renderDistance().equals(OptionalDouble.of(64.0))
                            && api.lodBias().equals(OptionalInt.of(2)), "l'API lit : " + api.renderDistance());
                    api.setLodBias(OptionalInt.empty());
                    api.setRenderDistance(OptionalDouble.of(12.5));
                    helper.assertTrue(assembly.view().equals(new InstanceView(OptionalDouble.of(12.5), OptionalInt.empty())),
                            "l'API écrit : " + assembly.view());
                    boolean refuse = false;
                    try {
                        api.setLodBias(OptionalInt.of(-3));
                    } catch (IllegalArgumentException refus) {
                        refuse = true;
                    }
                    helper.assertTrue(refuse && api.lodBias().isEmpty(), "l'API refuse -3");

                    List<String> rendue = DefinitionsCommandGameTests.commande(serveur, cible + " reset");
                    helper.assertTrue(assembly.view().equals(InstanceView.NONE), "rendue : " + assembly.view());
                    helper.assertTrue(dit(rendue, "assembly absente"), "et dite : " + rendue);
                    assembly.discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-194 D4 : le réglage se sauve et se relit ; une valeur illisible est ignorée sans rendre l'instance inerte, et la
     * sauvegarde suivante ne la réécrit pas.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr194_leReglageDeDessinSeSauveEtSeRelit(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/echelle/cube_entier", new Vec3(4.5, DESSUS_DALLE + 0.1, 4.5), DROIT);
        InstanceView regle = new InstanceView(OptionalDouble.of(40.0), OptionalInt.of(-1));
        AxionEntity[] relue = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    assembly.setView(regle);
                    CompoundTag nbt = new CompoundTag();
                    helper.assertTrue(assembly.save(nbt), "l'entité se sauve");
                    helper.assertTrue(nbt.getDouble("axion:render_distance") == 40.0 && nbt.getInt("axion:lod_bias") == -1,
                            "les clés : " + nbt.get("axion:render_distance") + ", " + nbt.get("axion:lod_bias"));
                    assembly.discard();
                    Entity copie = EntityType.create(nbt, helper.getLevel()).orElseThrow();
                    helper.getLevel().addFreshEntity(copie);
                    relue[0] = (AxionEntity) copie;
                    helper.assertTrue(relue[0].view().equals(regle), "relu : " + relue[0].view());

                    CompoundTag faux = nbt.copy();
                    faux.putUUID("UUID", java.util.UUID.randomUUID());
                    faux.putString("axion:lod_bias", "beaucoup");
                    AxionEntity abimee = (AxionEntity) EntityType.create(faux, helper.getLevel()).orElseThrow();
                    helper.assertTrue(!abimee.isInert() && abimee.view().equals(
                            regle.withLodBias(OptionalInt.empty())), "la valeur illisible seule est ignorée : " + abimee.view());
                    CompoundTag resauve = new CompoundTag();
                    abimee.saveWithoutId(resauve);
                    helper.assertTrue(!resauve.contains("axion:lod_bias") && resauve.contains("axion:render_distance"),
                            "et elle n'est pas réécrite : " + resauve.get("axion:lod_bias"));
                    abimee.discard();
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds(), "la relue est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(relue[0].view().equals(regle), "le réglage tient après la simulation");
                    relue[0].discard();
                })
                .thenSucceed();
    }
}
