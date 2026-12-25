package dev.axion.forge;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-216 D7, T-974 (R-639, CAP-78) : un tapis entraîne ce qu'il porte. {@code test/tapis} est un convoyeur de deux blocs
 * sur huit, d'un demi-bloc d'épaisseur, posé sur la dalle, dont la bande va à −2 blocs/s en z pour une commande de 1 (la
 * variable {@code marche}, 1 au départ). Un cochon immobile et un item y sont posés : ils suivent la bande dans le sens de sa
 * vitesse, puis butent contre un mur de blocs sans le traverser ; commande 0, ou {@code "carry": false}, ils ne bougent pas.
 *
 * <p>Le convoyeur est un {@code rigid_object} que son poids tient sur la dalle, et non un {@code static} : une
 * assembly statique d'un seul corps n'a pas d'emprise rapportée et garde la boîte provisoire d'un bloc (ADR-120, « corps
 * statiques », hors portée nommé), si bien que la collision des entités ne la cherche qu'au-dessus de son bloc central.
 *
 * <p>Le cochon garde son IA, sa vitesse de marche mise à zéro : il tombe comme un mob qui vit, et ne marche pas.
 *
 * <p>Le cochon est tenu ({@code setPersistenceRequired}) : vu le 2026-12-18 sur les deux machines, les cochons des deux
 * essais quittaient le monde au même tick, avant la fin de l'essai ({@code isAlive} faux, plus aucune collision ensuite),
 * dans le lot commun comme dans le leur, chunks forcés ou non — un mob qui n'est pas tenu disparaît quand un joueur (ici
 * un joueur simulé d'un autre essai) est à plus de 128 blocs. L'essai à la bande arrêtée passait alors sans rien prouver —
 * un cochon retiré ne bouge pas : les deux essais vérifient désormais que leurs entités sont au monde. Ils ont leur lot
 * ({@code adr216_surfaces}).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class SurfacesMobilesGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher_16}, en coordonnées du test. */
    static final double DESSUS_DALLE = 2.0;

    /** Le dessus de la bande, un demi-bloc au-dessus de la dalle. */
    static final double DESSUS_BANDE = DESSUS_DALLE + 0.5;

    static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /** Ce qu'une bande à 2 blocs/s fait parcourir en un tick. */
    private static final double PAR_TICK = 2.0 / 20.0;

    private SurfacesMobilesGameTests() {}

    /**
     * Le cochon et l'item partent de z = 11 ; la bande les mène vers −z, d'un dixième de bloc par tick (à 15 % près sur dix
     * ticks), sans les faire dériver de côté. Le mur commence à z = 6 : une dalle du haut posée sur la bande sans la toucher
     * (de 2,5 à 3), puis un bloc de pierre — un bloc et demi au-dessus de la bande, que le cochon ne monte pas. Ils s'y
     * arrêtent, leur boîte hors de la pierre, toujours sur la bande.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "adr216_surfaces")
    public static void unMobEtUnItemSuiventLeTapisPuisButentContreUnMur(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity tapis = AssembliesDeTest.poser(helper, "axion:test/tapis", new Vec3(8.5, DESSUS_DALLE, 8.5), IDENTITE);
        for (int x = 7; x <= 9; x++) {
            helper.setBlock(new BlockPos(x, 2, 5),
                    Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
            helper.setBlock(new BlockPos(x, 3, 5), Blocks.STONE);
        }
        double mur = helper.absoluteVec(new Vec3(0.0, 0.0, 6.0)).z;
        Pig cochon = EntityType.PIG.create(helper.getLevel());
        ItemEntity item = item(helper, new Vec3(9.0, DESSUS_BANDE + 0.5, 11.0));
        double[] depart = new double[4];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(tapis.hasPhysicalBounds() && tapis.collisionPoses() != null,
                        "le tapis est simulé"))
                .thenExecute(() -> poserCochon(helper, cochon, new Vec3(8.0, DESSUS_BANDE + 1.0, 11.0)))
                .thenWaitUntil(() -> {
                    helper.assertTrue(CarrySupports.of(cochon) != null, "le cochon repose sur le tapis : "
                            + ou(helper, cochon) + ", tapis " + ou(helper, tapis) + etat(helper, tapis, cochon));
                    helper.assertTrue(CarrySupports.of(item) != null, "l'item repose sur le tapis : "
                            + ou(helper, item) + ", tapis " + ou(helper, tapis) + etat(helper, tapis, item));
                })
                .thenExecute(() -> {
                    depart[0] = cochon.getX();
                    depart[1] = cochon.getZ();
                    depart[2] = item.getX();
                    depart[3] = item.getZ();
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    suit(helper, "le cochon", cochon, depart[0], depart[1], 10);
                    suit(helper, "l'item", item, depart[2], depart[3], 10);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(cochon.getBoundingBox().minZ < mur + 0.01, "le cochon arrive au mur : "
                            + (cochon.getBoundingBox().minZ - mur));
                    helper.assertTrue(item.getBoundingBox().minZ < mur + 0.01, "l'item arrive au mur : "
                            + (item.getBoundingBox().minZ - mur));
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    for (Entity entite : new Entity[] {cochon, item}) {
                        String nom = entite == cochon ? "le cochon" : "l'item";
                        helper.assertTrue(entite.getBoundingBox().minZ >= mur - 1.0e-3,
                                nom + " ne traverse pas le mur : " + (entite.getBoundingBox().minZ - mur));
                        helper.assertTrue(helper.getLevel().noCollision(entite, entite.getBoundingBox().deflate(1.0e-4)),
                                nom + " n'est pas dans la pierre");
                        double hauteur = entite.getY() - helper.absoluteVec(new Vec3(0.0, DESSUS_BANDE, 0.0)).y;
                        helper.assertTrue(Math.abs(hauteur) < 0.05, nom + " reste sur la bande : " + hauteur);
                        helper.assertTrue(entite.isAlive(), nom + " est toujours au monde");
                        helper.assertTrue(CarrySupports.of(entite) != null, nom + " est toujours porté");
                    }
                    cochon.discard();
                    item.discard();
                })
                .thenSucceed();
    }

    /**
     * Commande 0 : le cochon et l'item, posés sur la bande arrêtée, ne bougent pas en vingt ticks ; sur un tapis
     * {@code "carry": false}, le cochon est arrêté par la bande mais ni porté ni entraîné.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300, batch = "adr216_surfaces")
    public static void unTapisArreteOuSansPorteurNEntraineRien(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity arrete = AssembliesDeTest.poser(helper, "axion:test/tapis", new Vec3(4.5, DESSUS_DALLE, 8.5), IDENTITE);
        AxionEntity sans = AssembliesDeTest.poser(
                helper, "axion:test/tapis_sans_porteur", new Vec3(11.5, DESSUS_DALLE, 8.5), IDENTITE);
        Pig surArrete = EntityType.PIG.create(helper.getLevel());
        Pig surSans = EntityType.PIG.create(helper.getLevel());
        ItemEntity[] item = new ItemEntity[1];
        double[] depart = new double[6];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(arrete.hasPhysicalBounds() && sans.hasPhysicalBounds()
                        && arrete.collisionPoses() != null && sans.collisionPoses() != null, "les tapis sont simulés"))
                .thenExecute(() -> arrete.variables().set(arrete.variables().declared().indexOf("marche"), 0, "test"))
                .thenIdle(2)
                .thenExecute(() -> {
                    float[] commandes = arrete.announcedSurfaceCommands();
                    helper.assertTrue(commandes.length == 1 && commandes[0] == 0f, "la bande est arrêtée");
                    poserCochon(helper, surArrete, new Vec3(4.0, DESSUS_BANDE + 1.0, 10.0));
                    poserCochon(helper, surSans, new Vec3(11.5, DESSUS_BANDE + 1.0, 10.0));
                    item[0] = item(helper, new Vec3(5.0, DESSUS_BANDE + 0.5, 10.0));
                })
                .thenWaitUntil(() -> helper.assertTrue(CarrySupports.of(surArrete) != null
                        && CarrySupports.of(item[0]) != null, "le cochon et l'item reposent sur la bande arrêtée : "
                        + ou(helper, surArrete) + ", " + ou(helper, item[0]) + ", tapis " + ou(helper, arrete)))
                .thenExecute(() -> {
                    helper.assertTrue(CarrySupports.of(surSans) == null, "carry: false ne porte pas");
                    helper.assertTrue(surSans.getY() - sans.getY() > 0.45, "mais arrête le cochon : "
                            + (surSans.getY() - sans.getY()));
                    Entity[] entites = {surArrete, item[0], surSans};
                    for (int i = 0; i < 3; i++) {
                        depart[2 * i] = entites[i].getX();
                        depart[2 * i + 1] = entites[i].getZ();
                    }
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    Entity[] entites = {surArrete, item[0], surSans};
                    String[] noms = {"le cochon de la bande arrêtée", "l'item de la bande arrêtée",
                        "le cochon du tapis carry: false"};
                    for (int i = 0; i < 3; i++) {
                        double bouge = Math.hypot(entites[i].getX() - depart[2 * i], entites[i].getZ() - depart[2 * i + 1]);
                        helper.assertTrue(bouge < 1.0e-3, noms[i] + " a bougé de " + bouge + " bloc");
                        helper.assertTrue(entites[i].isAlive(), noms[i] + " est toujours au monde : " + vie(entites[i]));
                    }
                    surArrete.discard();
                    surSans.discard();
                    item[0].discard();
                })
                .thenSucceed();
    }

    /** {@return où est une entité, en coordonnées du test, et sa boîte : ce que disent les messages d'échec} */
    private static String ou(GameTestHelper helper, Entity entite) {
        Vec3 origine = helper.absoluteVec(Vec3.ZERO);
        return String.format(java.util.Locale.ROOT, "%s en (%.3f ; %.3f ; %.3f)%s, boîte y %.3f..%.3f z %.3f..%.3f",
                entite.getType().toShortString(), entite.getX() - origine.x, entite.getY() - origine.y,
                entite.getZ() - origine.z, entite.onGround() ? " au sol" : "", entite.getBoundingBox().minY - origine.y,
                entite.getBoundingBox().maxY - origine.y, entite.getBoundingBox().minZ - origine.z,
                entite.getBoundingBox().maxZ - origine.z);
    }

    /** {@return ce qui dit pourquoi une entité a quitté le monde : retrait, vie, dernier dégât} */
    private static String vie(Entity entite) {
        String dit = "retrait " + entite.getRemovalReason();
        if (entite instanceof net.minecraft.world.entity.LivingEntity vivant) {
            dit += ", vie " + vivant.getHealth() + ", dernier dégât "
                    + (vivant.getLastDamageSource() == null ? "aucun" : vivant.getLastDamageSource().getMsgId());
        }
        return dit;
    }

    /** {@return ce qui dit pourquoi une entité n'a pas de support sur le tapis : ce que disent les messages d'échec} */
    private static String etat(GameTestHelper helper, AxionEntity tapis, Entity entite) {
        return " ; au monde " + entite.isAlive() + ", clé " + tapis.collisionKey() + ", porte " + tapis.carries() + ", poses "
                + (tapis.collisionPoses() != null) + ", voisin " + AssemblyIndex.near(helper.getLevel(),
                        entite.getBoundingBox().inflate(0.25)).contains(tapis) + ", collision "
                + AxionEntities.carry() + ", gouverneur " + AxionEntities.degradationLevel();
    }

    /** Pose un cochon immobile — sa vitesse de marche à zéro, sans but — au-dessus de la bande, puis le fait tomber dessus. */
    static void poserCochon(GameTestHelper helper, Pig cochon, Vec3 relative) {
        cochon.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.0);
        // Une promenade tirée au sort, même à vitesse nulle, le fait sauter vers une cible plus haute : vu le 2026-12-25, il
        // quittait la plateforme en descente (t1034), une fois sur quelques dizaines, et sa retombée le blessait.
        cochon.goalSelector.removeAllGoals(goal -> true);
        cochon.setSilent(true);
        cochon.setPersistenceRequired();
        helper.getLevel().addFreshEntity(cochon);
        Vec3 absolue = helper.absoluteVec(relative);
        cochon.moveTo(absolue.x, absolue.y, absolue.z, 0f, 0f);
        cochon.move(MoverType.SELF, new Vec3(0.0, -1.5, 0.0));
        // Posé, pas tombé : sans quoi la position d'avant reste celle de moveTo, un bloc plus haut, et la vitesse que son
        // proxy en déduit au tick de la pose — (y − yo) × 20 — est une chute de 20 m/s. Vu le 2026-12-18 : le cochon
        // du tapis « carry: false », que rien ne porte, en mourait (« axion.collision », un seul choc à 20 m/s).
        cochon.setOldPosAndRot();
    }

    /** Un item lâché là, sans vitesse, qu'on ne ramasse pas : il tombe de lui-même sur la bande. */
    private static ItemEntity item(GameTestHelper helper, Vec3 relative) {
        Vec3 absolue = helper.absoluteVec(relative);
        ItemEntity item = new ItemEntity(helper.getLevel(), absolue.x, absolue.y, absolue.z, new ItemStack(Items.STONE));
        item.setDeltaMovement(Vec3.ZERO);
        item.setNeverPickUp();
        item.setUnlimitedLifetime();
        helper.getLevel().addFreshEntity(item);
        return item;
    }

    /** L'entité a suivi la bande vers −z, d'un dixième de bloc par tick à 15 % près, sans dériver en x. */
    private static void suit(GameTestHelper helper, String nom, Entity entite, double x0, double z0, int ticks) {
        double attendu = -PAR_TICK * ticks;
        double parcouru = entite.getZ() - z0;
        helper.assertTrue(Math.abs(parcouru - attendu) <= 0.15 * Math.abs(attendu),
                nom + " suit la bande : " + parcouru + " bloc en z pour " + attendu);
        helper.assertTrue(Math.abs(entite.getX() - x0) < 0.02, nom + " ne dérive pas de côté : " + (entite.getX() - x0));
    }
}
