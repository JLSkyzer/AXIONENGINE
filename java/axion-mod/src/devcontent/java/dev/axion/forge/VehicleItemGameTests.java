package dev.axion.forge;

import com.mojang.authlib.GameProfile;
import dev.axion.api.AxionApi;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Vector3f;

/**
 * T-407, CAP-111, ADR-206 : l'objet des véhicules se pose par un clic droit, l'onglet créatif le montre, et un mod le prend par
 * l'API. Contenu de développement, jamais empaqueté (R-1790).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class VehicleItemGameTests {

    private static final double DESSUS_DALLE = 2.0;
    private static final String VEHICULE = "axion:test/vehicule";

    /** La boîte du modèle du buggy d'exemple, à la mesure de son fichier : 1,64 de large, 2,77 de long. */
    private static final double DEMI_LARGEUR = 0.82;
    private static final double DEMI_LONGUEUR = 1.39;

    private VehicleItemGameTests() {}

    /**
     * Un joueur factice en survie, à {@code pieds}, qui regarde le dessus de la dalle en {@code vise}.
     */
    private static ServerPlayer joueur(GameTestHelper helper, String nom, Vec3 pieds, Vec3 vise, float lacet) {
        UUID uuid = UUID.nameUUIDFromBytes(("axion-objet:" + nom).getBytes(StandardCharsets.UTF_8));
        ServerPlayer joueur = FakePlayerFactory.get(helper.getLevel(), new GameProfile(uuid, nom));
        Vec3 ici = helper.absoluteVec(pieds);
        Vec3 la = helper.absoluteVec(vise);
        double plat = Math.hypot(la.x - ici.x, la.z - ici.z);
        float tangage = (float) Math.toDegrees(Math.atan2(ici.y + joueur.getEyeHeight() - la.y, plat));
        joueur.moveTo(ici.x, ici.y, ici.z, lacet, tangage);
        joueur.getAbilities().instabuild = false;
        joueur.getAbilities().mayBuild = true;
        return joueur;
    }

    /** Un joueur au sud-ouest de la dalle qui regarde vers +Z le milieu de la dalle. */
    private static ServerPlayer auSud(GameTestHelper helper, String nom) {
        return joueur(helper, nom, new Vec3(4.5, DESSUS_DALLE, 1.0), new Vec3(4.5, DESSUS_DALLE, 4.5), 0f);
    }

    private static ItemStack enMain(ServerPlayer joueur, String definition) {
        ItemStack pile = VehicleItem.stack(definition);
        joueur.setItemInHand(InteractionHand.MAIN_HAND, pile);
        return pile;
    }

    private static List<AxionEntity> assemblies(GameTestHelper helper) {
        AABB test = new AABB(helper.absoluteVec(Vec3.ZERO), helper.absoluteVec(new Vec3(8, 12, 8)));
        return helper.getLevel().getEntitiesOfClass(AxionEntity.class, test);
    }

    /** La face du dessus de la dalle, sous {@code vise}. */
    private static BlockHitResult dessus(GameTestHelper helper, Vec3 vise) {
        Vec3 point = helper.absoluteVec(vise);
        return new BlockHitResult(point, Direction.UP, BlockPos.containing(point.x, point.y - 0.5, point.z), false);
    }

    private static String cle(Component message) {
        return message.getContents() instanceof TranslatableContents contenu ? contenu.getKey() : message.getString();
    }

    /** {@return la clé du refus d'une pose sur le milieu de la dalle, vide si elle aboutit} */
    private static Optional<String> poser(GameTestHelper helper, ServerPlayer joueur, ItemStack pile) {
        return VehiclePlacing.place(helper.getLevel(), joueur, pile, dessus(helper, new Vec3(4.5, DESSUS_DALLE, 4.5)))
                .map(VehicleItemGameTests::cle);
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void unClicDroitPoseLeVehiculeEtConsommeLObjetEnSurvie(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.5, DESSUS_DALLE, 4.5));
        ServerPlayer joueur = auSud(helper, "pose");
        ItemStack pile = enMain(joueur, VEHICULE);
        AxionEntity[] pose = new AxionEntity[1];
        helper.startSequence()
                // La definition compile au fil des ticks : le refus « loading » ne consomme rien.
                .thenWaitUntil(() -> {
                    InteractionResultHolder<ItemStack> rendu =
                            pile.use(helper.getLevel(), joueur, InteractionHand.MAIN_HAND);
                    helper.assertTrue(rendu.getResult().consumesAction(), "le clic droit a été refusé");
                })
                .thenExecute(() -> {
                    helper.assertTrue(pile.isEmpty(), "l'objet n'est pas consommé : " + pile);
                    List<AxionEntity> poses = assemblies(helper);
                    helper.assertTrue(poses.size() == 1, "une assembly attendue : " + poses.size());
                    pose[0] = poses.get(0);
                    helper.assertTrue(VEHICULE.equals(pose[0].definitionId()), pose[0].definitionId());
                    // T-1751 : un mod lit qui l'a posé.
                    helper.assertTrue(ForgeAxionApi.view(pose[0]).placer().equals(Optional.of(joueur.getUUID())),
                            "le poseur : " + ForgeAxionApi.view(pose[0]).placer());
                    Vec3 ici = pose[0].position().subtract(helper.absoluteVec(Vec3.ZERO));
                    helper.assertTrue(Math.abs(ici.x - 4.5) < 0.05 && Math.abs(ici.z - 4.5) < 0.1
                            && Math.abs(ici.y - DESSUS_DALLE) < 0.1, "posé en " + ici);
                    // Le joueur regarde +Z : l'avant du véhicule, son -Z, aussi.
                    Vector3f avant = pose[0].orientation().transform(new Vector3f(0, 0, -1));
                    helper.assertTrue(avant.z > 0.99f, "avant du véhicule : " + avant);
                })
                // Une étape en échec n'arrête pas la suite : sans véhicule posé, on attend au lieu de le déréférencer.
                .thenWaitUntil(() -> helper.assertTrue(pose[0] != null && pose[0].hasPhysicalBounds(),
                        "le véhicule est simulé"))
                .thenIdle(40)
                // La place réservée est bien celle qu'il occupe une fois simulé : le repère du modèle est le sien.
                .thenExecute(() -> {
                    AABB occupe = pose[0].getBoundingBox().move(helper.absoluteVec(Vec3.ZERO).reverse());
                    helper.assertTrue(occupe.minX > 4.5 - DEMI_LARGEUR - 0.15 && occupe.maxX < 4.5 + DEMI_LARGEUR + 0.15
                            && occupe.minZ > 4.5 - DEMI_LONGUEUR - 0.15 && occupe.maxZ < 4.5 + DEMI_LONGUEUR + 0.15
                            && occupe.minY > DESSUS_DALLE - 0.15, "emprise simulée : " + occupe);
                })
                .thenSucceed();
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void enCreatifLObjetResteEtUnVehiculeDejaLaPrendLaPlace(GameTestHelper helper) {
        ServerPlayer joueur = auSud(helper, "creatif");
        joueur.getAbilities().instabuild = true;
        ItemStack pile = enMain(joueur, VEHICULE);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        pile.use(helper.getLevel(), joueur, InteractionHand.MAIN_HAND).getResult().consumesAction(),
                        "le clic droit a été refusé"))
                .thenExecute(() -> {
                    helper.assertTrue(pile.getCount() == 1, "en créatif l'objet reste : " + pile);
                    Optional<String> refus = poser(helper, joueur, pile);
                    helper.assertTrue(refus.equals(Optional.of("axion.vehicle_item.no_room")),
                            "sur un véhicule déjà là : " + refus);
                    helper.assertTrue(assemblies(helper).size() == 1, "une seule assembly");
                })
                .thenSucceed();
    }

    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void sansPlaceRienNEstPoseNiConsomme(GameTestHelper helper) {
        // Un poteau dans l'emprise : à 0,6 du milieu sur X, 1 bloc au-dessus de la dalle.
        helper.setBlock(new BlockPos(5, 2, 5), Blocks.STONE);
        ServerPlayer joueur = auSud(helper, "poteau");
        ItemStack pile = enMain(joueur, VEHICULE);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    Optional<String> refus = poser(helper, joueur, pile);
                    helper.assertTrue(refus.equals(Optional.of("axion.vehicle_item.no_room")), "refus : " + refus);
                })
                .thenExecute(() -> {
                    helper.assertTrue(assemblies(helper).isEmpty(), "rien n'est posé");
                    InteractionResultHolder<ItemStack> rendu =
                            pile.use(helper.getLevel(), joueur, InteractionHand.MAIN_HAND);
                    helper.assertTrue(!rendu.getResult().consumesAction(), "le clic refusé " + rendu.getResult());
                    helper.assertTrue(pile.getCount() == 1, "rien n'est consommé : " + pile);
                    helper.setBlock(new BlockPos(5, 2, 5), Blocks.AIR);
                    Optional<String> libre = poser(helper, joueur, pile);
                    helper.assertTrue(libre.isEmpty(), "la place libérée : " + libre);
                })
                .thenSucceed();
    }

    @GameTest(template = "test/plancher")
    public static void unRefusGardeLObjetEtDitPourquoi(GameTestHelper helper) {
        ServerPlayer joueur = auSud(helper, "refus");
        ItemStack disparu = enMain(joueur, "axion:test/disparu");
        Optional<String> refus = poser(helper, joueur, disparu);
        helper.assertTrue(refus.equals(Optional.of("axion.vehicle_item.unavailable")), "disparue : " + refus);
        helper.assertTrue(cle(disparu.getHoverName()).equals("item.axion.vehicle.unavailable"),
                "nom d'un véhicule disparu : " + disparu.getHoverName());
        helper.assertTrue(disparu.getCount() == 1, "l'objet est gardé");

        ItemStack vide = new ItemStack(AxionItems.VEHICLE.get());
        refus = poser(helper, joueur, vide);
        helper.assertTrue(refus.equals(Optional.of("axion.vehicle_item.no_definition")), "sans definition : " + refus);
        helper.assertTrue(cle(vide.getHoverName()).equals("item.axion.vehicle"), "nom : " + vide.getHoverName());

        refus = poser(helper, joueur, VehicleItem.stack("axion:test/echelle/cube_entier"));
        helper.assertTrue(refus.equals(Optional.of("axion.vehicle_item.not_vehicle")), "un cube : " + refus);

        // Un joueur qui ne peut pas construire (mode aventure) ; la definition peut encore compiler aux premiers ticks.
        helper.succeedWhen(() -> {
            joueur.getAbilities().mayBuild = false;
            Optional<String> sansDroit = poser(helper, joueur, VehicleItem.stack(VEHICULE));
            joueur.getAbilities().mayBuild = true;
            helper.assertTrue(sansDroit.equals(Optional.of("axion.vehicle_item.not_allowed")),
                    "sans droit : " + sansDroit);
            helper.assertTrue(assemblies(helper).isEmpty(), "rien n'est posé");
        });
    }

    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void laLimiteParDimensionSArrete(GameTestHelper helper) {
        ServerPlayer joueur = auSud(helper, "limite");
        ItemStack pile = VehicleItem.stack(VEHICULE);
        helper.succeedWhen(() -> {
            Optional<String> refus = VehiclePlacing
                    .place(helper.getLevel(), joueur, pile, dessus(helper, new Vec3(4.5, DESSUS_DALLE, 4.5)), 0)
                    .map(VehicleItemGameTests::cle);
            helper.assertTrue(refus.equals(Optional.of("axion.vehicle_item.too_many")), "refus : " + refus);
            helper.assertTrue(assemblies(helper).isEmpty(), "rien n'est posé");
        });
    }

    @GameTest(template = "test/plancher")
    public static void lOngletEtLApiMontrentLesVehiculesCharges(GameTestHelper helper) {
        CreativeModeTab onglet = AxionItems.VEHICLES.get();
        onglet.buildContents(new CreativeModeTab.ItemDisplayParameters(
                helper.getLevel().enabledFeatures(), false, helper.getLevel().registryAccess()));
        List<String> montres = onglet.getDisplayItems().stream()
                .map(pile -> VehicleItem.definition(pile).orElseThrow())
                .toList();
        List<String> vehicules = AxionApi.get().content().definitions().stream()
                .filter(id -> AxionApi.get().content().describe(id).orElseThrow().kind().equals("vehicle"))
                .sorted()
                .toList();
        helper.assertTrue(montres.equals(vehicules), "onglet : " + montres + " ; véhicules : " + vehicules);
        helper.assertTrue(montres.contains(VEHICULE), "le véhicule d'essai : " + montres);

        ItemStack pile = AxionApi.get().vehicleItem(VEHICULE).orElseThrow();
        helper.assertTrue(pile.is(AxionItems.VEHICLE.get()) && VehicleItem.definition(pile).equals(Optional.of(VEHICULE)),
                "pile de l'API : " + pile + " " + pile.getTag());
        helper.assertTrue(AxionApi.get().vehicleItem("axion:test/echelle/cube_entier").isEmpty(), "un cube n'est pas un véhicule");
        helper.assertTrue(AxionApi.get().vehicleItem("axion:test/disparu").isEmpty(), "une definition absente");
        helper.succeed();
    }
}
