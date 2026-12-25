package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.Transform;
import dev.axion.entity.BodyFrame;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * T-1211 (R-716, CAP-14) : ce qu'une assembly porte le reste tant que sa place sur le corps ne change pas, quelle que soit la
 * vitesse de ce corps — en chute libre, lancé vers le haut ou de côté. Un porte-armure debout sur un véhicule, emmené ou non
 * cinq cents blocs plus haut par le mod qui téléporte l'un et l'autre ; {@code Assembly.carried()} se relit à chaque tick.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class PortesEnVolGameTests {

    private static final Logger LOGGER = LoggerFactory.getLogger("axion.gametest");

    /** Le dessus de la dalle du gabarit {@code plancher_16}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    /** Où la téléportation l'emmène, au-dessus d'elle : loin de tout sol. */
    private static final double HAUT = 510.0;

    /** De combien la place sur le corps peut bouger, en blocs. */
    private static final double GLISSE = 0.05;

    private PortesEnVolGameTests() {}

    /** Ce que l'essai retient d'un tick à l'autre. */
    private static final class Suivi {
        private ArmorStand porte;
        private int tick = -1;
        private int perdus;
        private int premierPerdu = -1;
        private double glisse;
        private double plusVite;
        private double[] place;
        private final StringBuilder releve = new StringBuilder();
    }

    /**
     * Pose le véhicule et le porte-armure, les téléporte s'il le faut, lance le véhicule au tick suivant, et relève à chaque
     * tick s'il le porte.
     */
    private static void jouer(GameTestHelper helper, String nom, Vec3 depart, boolean teleporte, Vec3 vitesse, int ticks) {
        jouer(helper, nom, depart, teleporte, false, vitesse, ticks);
    }

    /** Comme l'autre forme ; {@code aussitot} repose le porté au tick même de la téléportation. */
    private static void jouer(GameTestHelper helper, String nom, Vec3 depart, boolean teleporte, boolean aussitot, Vec3 vitesse,
            int ticks) {
        ObservateursDeTest.declarer(helper, depart);
        ObservateursDeTest.declarer(helper, depart.add(0.0, HAUT, 0.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:example/buggy", depart, DROIT);
        Suivi suivi = new Suivi();
        helper.onEachTick(() -> {
            if (suivi.tick < 0 || suivi.tick >= ticks) {
                return;
            }
            suivi.tick++;
            relever(vehicule, suivi);
            if (suivi.tick == 1 && vitesse != null) {
                ForgeAxionApi.view(vehicule).setLinearVelocity(vitesse);
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.collisionPoses() != null,
                        "le véhicule est simulé"))
                .thenIdle(40)
                .thenExecute(() -> {
                    suivi.porte = EntityType.ARMOR_STAND.create(helper.getLevel());
                    helper.getLevel().addFreshEntity(suivi.porte);
                    suivi.porte.moveTo(vehicule.getX(), vehicule.getBoundingBox().maxY + 0.5, vehicule.getZ(), 0f, 0f);
                    suivi.porte.move(MoverType.SELF, new Vec3(0.0, -2.0, 0.0));
                    suivi.porte.setOldPosAndRot();
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    Assembly api = ForgeAxionApi.view(vehicule);
                    helper.assertTrue(api.carried().contains(suivi.porte), "posé sur le véhicule, il est porté");
                    if (teleporte) {
                        Vec3 relatif = suivi.porte.position().subtract(vehicule.position());
                        Vec3 arrivee = vehicule.position().add(0.0, HAUT, 0.0);
                        api.teleport(new Transform(arrivee, vehicule.orientation(), new Vec3(1, 1, 1)), true);
                        suivi.porte.teleportTo(arrivee.x + relatif.x, arrivee.y + relatif.y, arrivee.z + relatif.z);
                        helper.assertTrue(api.carried().isEmpty(), "une téléportation lâche ce que l'assembly portait");
                    }
                    if (aussitot) {
                        suivi.porte.move(MoverType.SELF, new Vec3(0.0, -0.1, 0.0));
                        helper.assertTrue(api.carried().contains(suivi.porte), "reposé à l'arrivée, il est porté de nouveau");
                    }
                    suivi.tick = 0;
                })
                .thenWaitUntil(() -> helper.assertTrue(suivi.tick >= ticks, "le vol dure " + ticks + " ticks"))
                .thenExecute(() -> {
                    LOGGER.info("AXION essai porté : {} — {} tick(s) sans support sur {}, le premier au tick {} ; glisse {} ;"
                                    + " jusqu'à {} m/s ;{}", nom, suivi.perdus, ticks, suivi.premierPerdu,
                            String.format(Locale.ROOT, "%.4f", suivi.glisse),
                            String.format(Locale.ROOT, "%.1f", suivi.plusVite), suivi.releve);
                    suivi.porte.discard();
                    vehicule.discard();
                    helper.assertTrue(suivi.perdus == 0, nom + " : porté à chaque tick ; perdu " + suivi.perdus
                            + " fois, d'abord au tick " + suivi.premierPerdu);
                    helper.assertTrue(suivi.glisse < GLISSE, nom + " : à sa place sur le corps ; glissé de " + suivi.glisse);
                })
                .thenSucceed();
    }

    private static void relever(AxionEntity vehicule, Suivi suivi) {
        boolean porte = ForgeAxionApi.view(vehicule).carried().contains(suivi.porte);
        double[] place = BodyFrame.toLocal(vehicule.collisionPoses(), 0, suivi.porte.getX(), suivi.porte.getY(),
                suivi.porte.getZ());
        if (suivi.place == null) {
            suivi.place = place;
        }
        suivi.glisse = Math.max(suivi.glisse, Math.sqrt(Math.pow(place[0] - suivi.place[0], 2)
                + Math.pow(place[1] - suivi.place[1], 2) + Math.pow(place[2] - suivi.place[2], 2)));
        suivi.plusVite = Math.max(suivi.plusVite, ForgeAxionApi.view(vehicule).linearVelocity().length());
        if (!porte) {
            suivi.perdus++;
            if (suivi.premierPerdu < 0) {
                suivi.premierPerdu = suivi.tick;
            }
        }
        suivi.releve.append(String.format(Locale.ROOT, " %d:%s%s/%.3f", suivi.tick, porte ? "1" : "0",
                suivi.porte.onGround() ? "s" : "a", place[1] - suivi.place[1]));
    }

    /** Téléporté avec son véhicule, puis en chute libre pendant trois secondes : porté à chaque tick. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "adr178_vol")
    public static void t1211_enChuteLibreIlRestePorte(GameTestHelper helper) {
        jouer(helper, "chute libre", new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), true, null, 60);
    }

    /** Lancé vers le haut à 30 m/s au tick qui suit la téléportation. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "adr178_vol")
    public static void t1211_lanceVersLeHautIlRestePorte(GameTestHelper helper) {
        jouer(helper, "30 m/s vers le haut", new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), true, new Vec3(0.0, 30.0, 0.0), 60);
    }

    /** Reposé au tick même de la téléportation : ce qui s'est posé sur l'assembly depuis son arrivée y reste. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "adr178_vol")
    public static void t1211_reposeALArriveeIlRestePorte(GameTestHelper helper) {
        jouer(helper, "reposé au tick de la téléportation", new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), true, true,
                new Vec3(0.0, 30.0, 0.0), 40);
    }

    /** Lancé vers le haut à 80 m/s : quatre blocs par tick, plus que l'épaisseur du véhicule. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "adr178_vol")
    public static void t1211_lanceTresViteVersLeHautIlRestePorte(GameTestHelper helper) {
        jouer(helper, "80 m/s vers le haut", new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), true, new Vec3(0.0, 80.0, 0.0), 40);
    }

    /** Lancé vers le bas à 40 m/s : le corps se dérobe de deux blocs par tick, bien plus que la chute du porté. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "adr178_vol")
    public static void t1211_lanceVersLeBasIlRestePorte(GameTestHelper helper) {
        jouer(helper, "40 m/s vers le bas", new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), true, new Vec3(0.0, -40.0, 0.0), 40);
    }

    /** Lancé de côté à 30 m/s, en l'air : sa place sur le corps ne recule pas d'un tick de vitesse. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "adr178_vol")
    public static void t1211_lanceDeCoteIlRestePorte(GameTestHelper helper) {
        jouer(helper, "30 m/s de côté", new Vec3(3.0, DESSUS_DALLE + 0.3, 8.0), true, new Vec3(30.0, 0.0, 0.0), 8);
    }

    /** Sans téléportation : le véhicule quitte le sol à 30 m/s avec ce qu'il porte. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "adr178_vol")
    public static void t1211_quiQuitteLeSolGardeCeQuIlPorte(GameTestHelper helper) {
        jouer(helper, "du sol, 30 m/s vers le haut", new Vec3(8.0, DESSUS_DALLE + 0.3, 8.0), false,
                new Vec3(0.0, 30.0, 0.0), 60);
    }

    /**
     * Le pas du corps emmène son porté sans le mettre dans un bloc : le véhicule passe à 10 m/s sous une poutre qui arrive à la
     * tête de son porteur ; la poutre arrête celui-ci, hors de la pierre à chaque tick, et le véhicule file sans lui.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "adr178_vol")
    public static void t1211_unBlocArreteCeQuUnCorpsEmporte(GameTestHelper helper) {
        Vec3 depart = new Vec3(3.0, DESSUS_DALLE + 0.3, 8.0);
        ObservateursDeTest.declarer(helper, depart);
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:example/buggy", depart, DROIT);
        ArmorStand porte = EntityType.ARMOR_STAND.create(helper.getLevel());
        double[] poutre = new double[1];
        int[] ticks = {-1};
        helper.onEachTick(() -> {
            if (ticks[0] < 0 || ticks[0] >= 14) {
                return;
            }
            ticks[0]++;
            ForgeAxionApi.view(vehicule).setLinearVelocity(new Vec3(10.0, 0.0, 0.0));
            helper.assertTrue(helper.getLevel().noCollision(porte, porte.getBoundingBox().deflate(1.0e-6)),
                    "hors de la pierre au tick " + ticks[0] + " : " + (porte.getBoundingBox().maxX - poutre[0]));
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.collisionPoses() != null,
                        "le véhicule est simulé"))
                .thenIdle(40)
                .thenExecute(() -> {
                    helper.getLevel().addFreshEntity(porte);
                    porte.moveTo(vehicule.getX(), vehicule.getBoundingBox().maxY + 0.5, vehicule.getZ(), 0f, 0f);
                    porte.move(MoverType.SELF, new Vec3(0.0, -2.0, 0.0));
                    porte.setOldPosAndRot();
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(ForgeAxionApi.view(vehicule).carried().contains(porte), "posé sur le véhicule, il est porté");
                    BlockPos tete = BlockPos.containing(porte.getX() + 3.0, porte.getY() + 1.5, porte.getZ());
                    for (int z = -1; z <= 1; z++) {
                        helper.getLevel().setBlockAndUpdate(tete.offset(0, 0, z), Blocks.STONE.defaultBlockState());
                    }
                    poutre[0] = tete.getX();
                    ticks[0] = 0;
                })
                .thenWaitUntil(() -> helper.assertTrue(ticks[0] >= 14, "le passage dure 14 ticks"))
                .thenExecute(() -> {
                    helper.assertTrue(vehicule.getX() > poutre[0] + 1.0, "le véhicule est passé dessous : "
                            + (vehicule.getX() - poutre[0]));
                    helper.assertTrue(porte.getBoundingBox().maxX < poutre[0] + 1.0e-3, "la poutre a arrêté le porté : "
                            + (porte.getBoundingBox().maxX - poutre[0]));
                    porte.discard();
                    vehicule.discard();
                })
                .thenSucceed();
    }
}
