package dev.axion.forge;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-241 : la sauvegarde du champ de déformation et de l'état de dommage, de bout en bout, et l'état de départ d'une épave
 * (CAP-129). {@code test/caisse_epave} déclare, au schéma 20, une caisse à 60 % de santé et un impact de départ de 300 kJ sur
 * son dessus : elle naît abîmée, et son champ se voit dès la première page.
 *
 * <p>Le format, lui, est
 * prouvé sans jeu par {@code FieldBlobTest}, {@code AssemblyTagsFieldTest}, {@code InitialStateTest} et, côté natif, par
 * {@code persist.rs}, {@code persist_abi.rs} et {@code persist_damage_abi.rs}. Contenu de développement, jamais empaqueté
 * (R-1790).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class PersistanceChampGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    /** L'épave dont la caisse est en tôle : son creux se compte en centimètres, celui de l'acier massif en fractions de pas. */
    private static final String EPAVE_EN_TOLE = "axion:test/epave_tole";

    /** Un tronçon à l'écart des gabarits, que rien d'autre ne tient chargé. */
    private static final ChunkPos TRONCON = new ChunkPos(7500, 3750);

    /** Ce que le natif sait de la caisse : le creux le plus profond de l'engin, la santé et l'étape. */
    private record Etat(float creux, float sante, int etape) {

        static Etat de(AxionEntity engin) {
            float creux = 0f;
            for (dev.axion.api.damage.RegionView region : ForgeAxionApi.view(engin).deformation().regions()) {
                creux = Math.max(creux, region.maxDisplacement());
            }
            return new Etat(creux, engin.partHealthOf(0), engin.partStage(0));
        }

        boolean vaut(Etat autre) {
            return Math.abs(creux - autre.creux) < 1.0e-4f && sante == autre.sante && etape == autre.etape;
        }
    }

    private PersistanceChampGameTests() {}

    /** {@return l'épave posée sur la dalle} */
    private static AxionEntity epave(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.5, DESSUS_DALLE, 4.5));
        return AssembliesDeTest.poser(helper, "axion:test/caisse_epave", new Vec3(4.5, DESSUS_DALLE, 4.5), DROIT);
    }

    /** Sauvegarde l'assembly, la retire, et rend l'entité relue de sa sauvegarde, entrée dans le monde. */
    private static AxionEntity recharger(GameTestHelper helper, AxionEntity assembly, CompoundTag sauvegarde) {
        helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
        assembly.discard();
        Entity relue = EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), entite -> entite);
        helper.assertTrue(relue instanceof AxionEntity, "la sauvegarde ne rend pas une assembly : " + relue);
        helper.assertTrue(helper.getLevel().addFreshEntity(relue), "l'assembly rechargée n'entre pas dans le monde");
        return (AxionEntity) relue;
    }

    /**
     * CAP-129 : une épave naît abîmée. Sa caisse est sortie d'intacte sans qu'aucun coup ne l'ait frappée, et ce qu'elle
     * sauvegarde le dit par nom ({@code axion:parts}), avec son champ ({@code axion:deform}).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void uneEpaveNaitAbimeeEtLeDitDansSaSauvegarde(GameTestHelper helper) {
        AxionEntity epave = epave(helper);
        helper.succeedWhen(() -> {
            helper.assertTrue(epave.hasPhysicalBounds(), "l'assembly est simulée");
            helper.assertTrue(epave.partStage(0) >= 1, "la caisse est abîmée dès sa naissance : étape " + epave.partStage(0));
            CompoundTag stockee = AssemblyTags.extract(epave.saveWithoutId(new CompoundTag()));
            helper.assertTrue(stockee.contains(AssemblyTags.PARTS, Tag.TAG_COMPOUND)
                            && stockee.getCompound(AssemblyTags.PARTS).contains("caisse", Tag.TAG_COMPOUND),
                    "la sauvegarde nomme la caisse : " + stockee.getAllKeys());
            helper.assertTrue(stockee.contains(AssemblyTags.DEFORM), "le champ est sauvegardé : " + stockee.getAllKeys());
        });
    }

    /**
     * CAP-38, CAP-129 : une épave sauvegardée puis rechargée retrouve son état — l'étape de sa caisse, sa santé et son champ —
     * et ne rejoue pas son état de départ : un second passage de la sauvegarde ne change plus ce qu'elle écrit.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void uneEpaveRechargeeRetrouveSonEtatSansRejouerSonEtatDeDepart(GameTestHelper helper) {
        AxionEntity epave = epave(helper);
        CompoundTag sauvegarde = new CompoundTag();
        AxionEntity[] relue = {null};
        CompoundTag[] avant = {null};
        int[] etape = {0};
        helper.onEachTick(() -> {
            if (etape[0] == 0 && epave.hasPhysicalBounds() && epave.partStage(0) >= 1) {
                avant[0] = AssemblyTags.extract(epave.saveWithoutId(new CompoundTag())).copy();
                relue[0] = recharger(helper, epave, sauvegarde);
                etape[0] = 1;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(etape[0] == 1, "étape " + etape[0]);
            helper.assertTrue(relue[0].hasPhysicalBounds(), "l'assembly rechargée est simulée");
            // Tant que le natif n'a pas reçu l'état gardé, la sauvegarde relit le NBT : elle ne prouverait rien. On attend donc la
            // restauration, puis on relit le natif (ADR-241 D4, T-1591).
            helper.assertTrue(!relue[0].fieldRestoreWaiting(), "le natif a reçu l'état gardé");
            helper.assertTrue(relue[0].partStage(0) == avant[0].getCompound(AssemblyTags.PARTS).getCompound("caisse").getByte("stage"),
                    "le natif a rapporté l'étape rendue : " + relue[0].partStage(0));
            helper.assertTrue(relue[0].takeInitialState().isEmpty(), "l'état de départ n'est donné qu'à la naissance");
            CompoundTag apres = AssemblyTags.extract(relue[0].saveWithoutId(new CompoundTag()));
            CompoundTag partsAvant = avant[0].getCompound(AssemblyTags.PARTS).getCompound("caisse");
            CompoundTag partsApres = apres.getCompound(AssemblyTags.PARTS).getCompound("caisse");
            helper.assertTrue(partsAvant.getByte("stage") == partsApres.getByte("stage"),
                    "même étape : " + partsAvant + " puis " + partsApres);
            helper.assertTrue(partsAvant.getFloat("health") == partsApres.getFloat("health"),
                    "même santé, au bit près : " + partsAvant + " puis " + partsApres);
            helper.assertTrue(partsAvant.getDouble("structure") == partsApres.getDouble("structure"),
                    "même énergie de structure, en nombre complet : " + partsAvant + " puis " + partsApres);
            helper.assertTrue(avant[0].getByteArray(AssemblyTags.DEFORM).length > 0
                            && apres.getByteArray(AssemblyTags.DEFORM).length > 0,
                    "le champ se relit et se réécrit");
        });
    }

    /**
     * T-1749 (ADR-241 D15, R-2284) : un engin abîmé dont le tronçon se décharge puis se recharge revient avec la tôle et la santé de
     * son dernier tick, pas celles de la dernière sauvegarde. Minecraft cesse de le suivre avant d'écrire le tronçon : son corps
     * natif est déjà parti. Redressé puis déchargé encore, il ne retrouve pas la bosse que son NBT portait.
     */
    @GameTest(template = "test/plancher", batch = "champ_troncon", timeoutTicks = 2400)
    public static void t1749_UnTronconDechargeGardeLaTole(GameTestHelper helper) {
        ServerLevel monde = helper.getLevel().getServer().getLevel(Level.OVERWORLD);
        AxionEntity[] engin = new AxionEntity[1];
        Etat[] dernier = new Etat[1];
        Etat[] parti = new Etat[1];
        monde.setChunkForced(TRONCON.x, TRONCON.z, true);
        helper.onEachTick(() -> {
            if (engin[0] != null && engin[0].simulated() && !engin[0].fieldRestoreWaiting()) {
                dernier[0] = Etat.de(engin[0]);
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(monde.isPositionEntityTicking(TRONCON.getWorldPosition()), "le tronçon est chargé"))
                .thenExecute(() -> {
                    int x = TRONCON.getMiddleBlockX();
                    int z = TRONCON.getMiddleBlockZ();
                    Vec3 pose = new Vec3(x + 0.5, monde.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) + 0.05, z + 0.5);
                    ObservateursDeTest.declarer(monde, pose);
                    engin[0] = AssembliesDeTest.poser(monde, EPAVE_EN_TOLE, pose, DROIT);
                })
                .thenWaitUntil(() -> helper.assertTrue(dernier[0] != null && dernier[0].etape() >= 1 && dernier[0].creux() > 0.005f,
                        "l'épave est abîmée et creusée : " + dernier[0]))
                // L'élastique retombe et la caisse s'endort : l'état ne bouge plus.
                .thenIdle(80)
                .thenExecute(() -> monde.setChunkForced(TRONCON.x, TRONCON.z, false))
                .thenWaitUntil(() -> helper.assertTrue(engin[0].getRemovalReason() == Entity.RemovalReason.UNLOADED_TO_CHUNK,
                        "le tronçon se décharge : " + engin[0].getRemovalReason()))
                .thenExecute(() -> {
                    parti[0] = dernier[0];
                    monde.setChunkForced(TRONCON.x, TRONCON.z, true);
                })
                .thenWaitUntil(() -> helper.assertTrue(revenu(monde, engin), "l'engin revient avec son tronçon"))
                .thenWaitUntil(() -> helper.assertTrue(parti[0].vaut(Etat.de(engin[0])),
                        "il est parti avec " + parti[0] + ", il revient avec " + Etat.de(engin[0])))
                .thenExecute(() -> {
                    ForgeAxionApi.view(engin[0]).deformation().restore(1f);
                    helper.assertTrue(!ForgeAxionApi.view(engin[0]).deformation().isDeformed(), "la tôle est redressée");
                })
                .thenIdle(5)
                .thenExecute(() -> monde.setChunkForced(TRONCON.x, TRONCON.z, false))
                .thenWaitUntil(() -> helper.assertTrue(engin[0].getRemovalReason() == Entity.RemovalReason.UNLOADED_TO_CHUNK,
                        "le tronçon se décharge de nouveau : " + engin[0].getRemovalReason()))
                .thenExecute(() -> monde.setChunkForced(TRONCON.x, TRONCON.z, true))
                .thenWaitUntil(() -> helper.assertTrue(revenu(monde, engin), "l'engin revient encore"))
                .thenIdle(10)
                .thenExecute(() -> {
                    Etat rendu = Etat.de(engin[0]);
                    engin[0].discard();
                    monde.setChunkForced(TRONCON.x, TRONCON.z, false);
                    helper.assertTrue(rendu.creux() == 0f, "redressée, elle ne se recreuse pas toute seule : " + rendu);
                    helper.assertTrue(rendu.sante() == parti[0].sante(), "redresser la tôle ne soigne pas : " + rendu + ", " + parti[0]);
                })
                .thenSucceed();
    }

    /** Remplace l'engin déchargé par l'entité que le monde a relue, une fois que le natif a reçu ce qu'elle gardait. */
    private static boolean revenu(ServerLevel monde, AxionEntity[] engin) {
        if (monde.getEntity(engin[0].getUUID()) instanceof AxionEntity relu && relu != engin[0]) {
            engin[0] = relu;
        }
        return !engin[0].isRemoved() && engin[0].simulated() && !engin[0].fieldRestoreWaiting();
    }

    /**
     * T-1750 (ADR-241 D15, R-2284) : un engin que le monde cesse de suivre sans le décharger — il est sorti de la zone chargée —, puis
     * suit de nouveau, reçoit un corps neuf avec la tôle et la santé de l'ancien.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void t1750_SuiviDeNouveauIlRetrouveSaTole(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.5, DESSUS_DALLE, 4.5));
        AxionEntity epave = AssembliesDeTest.poser(helper, EPAVE_EN_TOLE, new Vec3(4.5, DESSUS_DALLE, 4.5), DROIT);
        Etat[] avant = new Etat[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(epave.simulated() && epave.partStage(0) >= 1 && Etat.de(epave).creux() > 0.005f,
                        "l'épave est abîmée et creusée"))
                .thenIdle(60)
                // Ce que Minecraft fait quand il cesse de suivre l'engin, qui existe toujours.
                .thenExecute(() -> {
                    avant[0] = Etat.de(epave);
                    MinecraftForge.EVENT_BUS.post(new EntityLeaveLevelEvent(epave, helper.getLevel()));
                    helper.assertTrue(!epave.isRemoved() && !epave.simulated(), "il existe, sans corps");
                })
                .thenExecute(() -> MinecraftForge.EVENT_BUS.post(new EntityJoinLevelEvent(epave, helper.getLevel())))
                .thenWaitUntil(() -> helper.assertTrue(epave.simulated() && !epave.fieldRestoreWaiting(), "un corps neuf"))
                .thenIdle(5)
                .thenExecute(() -> {
                    Etat apres = Etat.de(epave);
                    helper.assertTrue(avant[0].vaut(apres), "l'ancien corps avait " + avant[0] + ", le neuf " + apres);
                    // La santé que Java montre a survécu de toute façon : celle du natif se lit dans une sauvegarde.
                    float native_ = AssemblyTags.extract(epave.saveWithoutId(new CompoundTag())).getCompound(AssemblyTags.PARTS)
                            .getCompound("caisse").getFloat("health");
                    helper.assertTrue(Math.abs(native_ - avant[0].sante() * 200f) < 0.01f,
                            "le natif a repris la santé : " + native_ + " points, " + avant[0]);
                })
                .thenSucceed();
    }
}
