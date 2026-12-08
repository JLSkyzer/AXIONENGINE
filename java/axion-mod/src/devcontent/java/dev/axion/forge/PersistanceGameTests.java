package dev.axion.forge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.net.AssemblyState;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;

/**
 * ADR-153 : la persistance d'une assembly de bout en bout — ce que son entité écrit au schéma 3, la
 * migration d'un NBT au schéma 2 (T-434) et un schéma postérieur gardé intact (T-433). Le format lui-même
 * est prouvé par {@code PersistedStateTest}.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class PersistanceGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private PersistanceGameTests() {}

    /**
     * ADR-153 D2 : la porte simulée, son gond grippé d'un quart de bloc, écrit son état au schéma 3 — la
     * position du corps racine, le battant en position monde, le gond et le désalignement commandé.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void lEtatSimuleSEcritAuSchema3(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity porte = AssembliesDeTest.poser(
                helper, "axion:test/joints/porte", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        boolean[] grippee = {false};
        helper.onEachTick(() -> {
            AssemblyState etat = porte.netState();
            if (!grippee[0] && etat != null && etat.bodies().size() == 1) {
                GrippagesDeTest.gripper(helper, porte, 0, 0.25f);
                grippee[0] = true;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(grippee[0] && porte.jointBits().count() == 1
                    && porte.jointBits().flags(0) == AssemblyState.JointBits.JAMMED, "le gond est grippé");
            CompoundTag sauvegarde = porte.saveWithoutId(new CompoundTag());
            helper.assertTrue(sauvegarde.getInt("axion:v") == dev.axion.entity.AssemblyBinding.NBT_SCHEMA,
                    "schéma " + sauvegarde.getInt("axion:v"));
            PersistedState lu = PersistedState.read(AssemblyTags.extract(sauvegarde))
                    .orElseThrow(() -> new IllegalStateException("aucun état lisible dans " + sauvegarde));
            helper.assertTrue(lu.position()[0] == porte.getX() && lu.position()[1] == porte.getY()
                    && lu.position()[2] == porte.getZ(), "axion:pos est la position du corps racine");
            helper.assertTrue(lu.sleeping() == porte.netState().sleeping(), "le sommeil est celui du dernier état");
            helper.assertTrue(lu.bodies().size() == 1, "un corps secondaire : " + lu.bodies().size());
            AxionEntity.BodyPose battant = porte.secondaryBodies().get(0);
            PersistedState.Body ecrit = lu.bodies().get(0);
            helper.assertTrue(ecrit.node() == battant.node() && ecrit.x() == battant.x() && ecrit.y() == battant.y()
                    && ecrit.z() == battant.z(), "le battant en position monde, au bit près");
            helper.assertTrue(lu.joints().size() == 1, "un joint : " + lu.joints().size());
            helper.assertTrue(!lu.joints().get(0).broken() && lu.joints().get(0).misalignment() == 0.25f,
                    "le gond, intact, grippé d'un quart de bloc : " + lu.joints().get(0));
        });
    }

    /** L'angle d'une rotation relative autour de y, en radians. */
    private static double autourDeY(float[] q) {
        return 2 * Math.atan2(q[1], q[3]);
    }

    /** Sauvegarde l'assembly, la retire, et ajoute au monde l'entité relue de sa sauvegarde. */
    private static AxionEntity recharger(GameTestHelper helper, AxionEntity assembly, CompoundTag sauvegarde) {
        helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
        assembly.discard();
        Entity relue = EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), entite -> entite);
        helper.assertTrue(relue instanceof AxionEntity, "la sauvegarde ne rend pas une assembly : " + relue);
        helper.assertTrue(helper.getLevel().addFreshEntity(relue), "l'assembly rechargée n'entre pas dans le monde");
        return (AxionEntity) relue;
    }

    /**
     * {@return les corps qu'a réveillés la gestion d'activité depuis le démarrage ({@code axion.sim.woken})}
     * Une assembly rechargée naît endormie (22.4) : c'est cette gestion qui la réveille à portée d'un
     * observateur.
     */
    private static long reveils() {
        String json = RuntimeAccess.get().metricsJson();
        if (json == null) {
            return -1;
        }
        for (JsonElement metrique : JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("metrics")) {
            JsonObject objet = metrique.getAsJsonObject();
            if (objet.has("name") && "axion.sim.woken".equals(objet.get("name").getAsString())) {
                return objet.get("value").getAsLong();
            }
        }
        return -1;
    }

    /** {@return vrai si le corps a des vitesses nulles} */
    private static boolean immobile(AxionEntity.BodyPose corps) {
        for (float[] vitesse : new float[][] {corps.linear(), corps.angular()}) {
            for (float composante : vitesse) {
                if (composante != 0f) {
                    return false;
                }
            }
        }
        return true;
    }

        /** Le corps secondaire sauvegardé, ou une erreur du test. */
    private static PersistedState.Body sauve(CompoundTag sauvegarde) {
        PersistedState etat = PersistedState.read(AssemblyTags.extract(sauvegarde))
                .orElseThrow(() -> new IllegalStateException("aucun état lisible dans " + sauvegarde));
        return etat.bodies().get(0);
    }

    /**
     * T-430 : la porte ouverte par son servo et grippée, sauvegardée puis rechargée, reprend dès son premier
     * pas le battant où il était, son gond grippé — sans repasser par sa pose de repos.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void t430_laPorteRechargeeReprendSonBattantEtSonGrippage(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity porte = AssembliesDeTest.poser(
                helper, "axion:test/joints/porte", new Vec3(3.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
        CompoundTag sauvegarde = new CompoundTag();
        AxionEntity[] rechargee = {null};
        Object[] premier = {null, null};
        long[] reveils = {-1, -1};
        int[] etape = {0};
        helper.onEachTick(() -> {
            AssemblyState etat = porte.netState();
            if (etape[0] == 0 && etat != null && etat.bodies().size() == 1
                    && Math.abs(autourDeY(etat.bodies().get(0).quaternion()) - 1.2) < 0.05) {
                GrippagesDeTest.gripper(helper, porte, 0, 0.25f);
                etape[0] = 1;
            } else if (etape[0] == 1 && porte.jointBits().count() == 1
                    && porte.jointBits().flags(0) == AssemblyState.JointBits.JAMMED) {
                reveils[0] = reveils();
                rechargee[0] = recharger(helper, porte, sauvegarde);
                etape[0] = 2;
            } else if (etape[0] == 2 && rechargee[0].netState() != null) {
                // Le premier état rapporté après le rechargement : plus tard, le servo l'aurait ramené.
                premier[0] = rechargee[0].secondaryBodies().get(0);
                premier[1] = rechargee[0].jointBits();
                reveils[1] = reveils();
                etape[0] = 3;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(etape[0] == 3, "étape " + etape[0]);
            AxionEntity.BodyPose battant = (AxionEntity.BodyPose) premier[0];
            PersistedState.Body avant = sauve(sauvegarde);
            double ecart = Math.sqrt(Math.pow(battant.x() - avant.x(), 2) + Math.pow(battant.y() - avant.y(), 2)
                    + Math.pow(battant.z() - avant.z(), 2));
            helper.assertTrue(ecart < 0.02, "le battant repris où il était, à " + ecart + " bloc");
            AssemblyState.JointBits bits = (AssemblyState.JointBits) premier[1];
            helper.assertTrue(bits.count() == 1 && bits.flags(0) == AssemblyState.JointBits.JAMMED,
                    "le gond grippé dès le premier pas : " + bits);
            PersistedState.Joint gond = PersistedState.read(AssemblyTags.extract(
                    rechargee[0].saveWithoutId(new CompoundTag()))).orElseThrow().joints().get(0);
            helper.assertTrue(gond.misalignment() == 0.25f, "le désalignement gardé : " + gond);
            helper.assertTrue(reveils[0] >= 0 && reveils[1] > reveils[0],
                    "née endormie, réveillée par la gestion d'activité : " + reveils[0] + " → " + reveils[1]);
        });
    }

    /**
     * ADR-175 D1, D2 : un corps se retrouve par son nom, pas par son rang. Une assembly à deux corps est sauvegardée,
     * son second corps déplacé de quatre blocs dans le NBT. Rechargée sous le nom que ce corps porte, il est restauré
     * à ce déplacement ; rechargée sous un autre nom — le corps a disparu de la definition —, il est perdu et le corps
     * de la definition, nouveau, prend sa pose de repos relative à la racine. Cela vérifie aussi, contre le natif, la
     * pose de repos que {@code BodyRests} calcule en Java.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr175_UnCorpsSeRetrouveParSonNomEtUnCorpsNouveauPrendSaPoseDeRepos(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/deux_corps", new Vec3(4.5, DESSUS_DALLE + 6.0, 4.5), DROIT);
        AxionEntity[] relue = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds()
                        && assembly.secondaryBodies().size() == 1, "l'assembly est simulée, à deux corps"))
                .thenIdle(3)
                .thenExecute(() -> {
                    AxionEntity.BodyPose b = assembly.secondaryBodies().get(0);
                    dev.axion.definition.BodyRests.Rest repos = AxionEntities.bodyRests("axion:test/deux_corps")
                            .orElseThrow().rests().get(1);
                    helper.assertTrue(Math.abs(b.x() - assembly.getX() - repos.offset()[0]) < 0.05
                            && Math.abs(b.y() - assembly.getY() - repos.offset()[1]) < 0.05
                            && Math.abs(b.z() - assembly.getZ() - repos.offset()[2]) < 0.05,
                            "la pose de repos calculée en Java est celle du natif : " + java.util.Arrays.toString(
                                    repos.offset()) + " pour (" + (b.x() - assembly.getX()) + ", "
                                    + (b.y() - assembly.getY()) + ", " + (b.z() - assembly.getZ()) + ")");
                    // Même nom : le corps est restauré où le NBT le met, quatre blocs plus loin.
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
                    PersistedState etat = PersistedState.read(AssemblyTags.extract(sauvegarde)).orElseThrow();
                    PersistedState.Body corps = etat.bodies().get(0);
                    helper.assertTrue("b".equals(corps.name()), "le corps se nomme d'après son node : " + corps.name());
                    new PersistedState(etat.position(), etat.rotation(), etat.linear(), etat.angular(), etat.sleeping(),
                            List.of(new PersistedState.Body(corps.node(), "b", corps.x() + 4.0, corps.y(), corps.z(),
                                    corps.rotation(), corps.linear(), corps.angular())), etat.joints())
                            .write(sauvegarde);
                    assembly.discard();
                    relue[0] = rechargerSauvegarde(helper, sauvegarde);
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds()
                        && relue[0].secondaryBodies().size() == 1, "l'assembly relue est simulée"))
                .thenExecute(() -> {
                    AxionEntity.BodyPose b = relue[0].secondaryBodies().get(0);
                    helper.assertTrue(Math.abs(b.x() - relue[0].getX() - 6.0) < 0.2,
                            "restauré par son nom, à quatre blocs de plus de sa pose de repos : "
                                    + (b.x() - relue[0].getX()));
                    // Un autre nom : « b » est nouveau, « fantome » perdu.
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(relue[0].save(sauvegarde), "sauvegarde refusée");
                    PersistedState etat = PersistedState.read(AssemblyTags.extract(sauvegarde)).orElseThrow();
                    PersistedState.Body corps = etat.bodies().get(0);
                    new PersistedState(etat.position(), etat.rotation(), etat.linear(), etat.angular(), etat.sleeping(),
                            List.of(new PersistedState.Body(corps.node(), "fantome", corps.x(), corps.y(), corps.z(),
                                    corps.rotation(), corps.linear(), corps.angular())), etat.joints())
                            .write(sauvegarde);
                    relue[0].discard();
                    relue[0] = rechargerSauvegarde(helper, sauvegarde);
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds()
                        && relue[0].secondaryBodies().size() == 1, "l'assembly relue est simulée"))
                .thenExecute(() -> {
                    AxionEntity.BodyPose b = relue[0].secondaryBodies().get(0);
                    helper.assertTrue(Math.abs(b.x() - relue[0].getX() - 2.0) < 0.2,
                            "le corps nouveau est à sa pose de repos, non où « fantome » était : "
                                    + (b.x() - relue[0].getX()));
                })
                .thenSucceed();
    }

    /**
     * ADR-175 D3 : une assembly sauvegardée à la révision 1 sous l'identifiant d'une definition remplacée, avec un corps
     * que la révision 2 a renommé, se relie à la definition qui la remplace et retrouve son corps sous son nouveau nom :
     * une migration, un alias, aucune perte.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr175_UneMigrationEtUnAliasRetrouventLEtatSousSonNouveauNom(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/deux_corps_evolue", new Vec3(4.5, DESSUS_DALLE + 6.0, 4.5), DROIT);
        AxionEntity[] relue = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds()
                        && assembly.secondaryBodies().size() == 1, "l'assembly est simulée, à deux corps"))
                .thenIdle(3)
                .thenExecute(() -> {
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
                    helper.assertTrue(sauvegarde.getInt(AssemblyTags.REVISION) == 2, "la révision se garde : "
                            + sauvegarde.get(AssemblyTags.REVISION));
                    helper.assertTrue(sauvegarde.getString(AssemblyTags.SHA).length() == 64, "l'empreinte se garde");
                    // Ce que la révision 1 écrivait : l'ancien identifiant, l'ancien nom du corps, déplacé de 4 blocs.
                    PersistedState etat = PersistedState.read(AssemblyTags.extract(sauvegarde)).orElseThrow();
                    PersistedState.Body corps = etat.bodies().get(0);
                    new PersistedState(etat.position(), etat.rotation(), etat.linear(), etat.angular(), etat.sleeping(),
                            List.of(new PersistedState.Body(corps.node(), "fantome", corps.x() + 4.0, corps.y(),
                                    corps.z(), corps.rotation(), corps.linear(), corps.angular())), etat.joints())
                            .write(sauvegarde);
                    sauvegarde.putInt(AssemblyTags.REVISION, 1);
                    sauvegarde.putLong(AssemblyTags.DEFINITION,
                            dev.axion.definition.DefinitionIds.hash("axion:test/deux_corps_ancien"));
                    assembly.discard();
                    relue[0] = rechargerSauvegarde(helper, sauvegarde);
                    helper.assertTrue(!relue[0].isInert(), "l'assembly sauvegardée sous l'ancien identifiant est liée : "
                            + relue[0].definitionId());
                    helper.assertTrue("axion:test/deux_corps_evolue".equals(relue[0].definitionId()),
                            "reliée à la definition qui la remplace : " + relue[0].definitionId());
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds()
                        && relue[0].secondaryBodies().size() == 1, "l'assembly relue est simulée"))
                .thenExecute(() -> {
                    AxionEntity.BodyPose b = relue[0].secondaryBodies().get(0);
                    helper.assertTrue(Math.abs(b.x() - relue[0].getX() - 6.0) < 0.2,
                            "« fantome » est devenu « b » : son état est restauré, à quatre blocs de plus de sa pose de"
                                    + " repos : " + (b.x() - relue[0].getX()));
                    CompoundTag resauvegarde = new CompoundTag();
                    helper.assertTrue(relue[0].save(resauvegarde), "sauvegarde refusée");
                    helper.assertTrue(resauvegarde.getInt(AssemblyTags.REVISION) == 2, "réécrite à la révision 2");
                    helper.assertTrue(resauvegarde.getLong(AssemblyTags.DEFINITION)
                            == dev.axion.definition.DefinitionIds.hash("axion:test/deux_corps_evolue"),
                            "réécrite sous l'identifiant de la definition");
                })
                .thenSucceed();
    }

    /** Ajoute au monde l'entité relue d'une sauvegarde, sans retirer personne. */
    private static AxionEntity rechargerSauvegarde(GameTestHelper helper, CompoundTag sauvegarde) {
        Entity relue = EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), entite -> entite);
        helper.assertTrue(relue instanceof AxionEntity, "la sauvegarde ne rend pas une assembly : " + relue);
        helper.assertTrue(helper.getLevel().addFreshEntity(relue), "l'assembly rechargée n'entre pas dans le monde");
        return (AxionEntity) relue;
    }

    /**
     * T-430 : la charnière fragile rompue, son second corps posé sur la dalle, sauvegardée puis rechargée,
     * reste rompue, et ce corps reste où il était posé — il ne revient pas pendre au gond.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void t430_laCharniereRompueRechargeeResteRompue(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        helper.setBlock(BlockPos.containing(4.0, DESSUS_DALLE, 4.0), Blocks.STONE);
        AxionEntity charniere = AssembliesDeTest.poser(
                helper, "axion:test/charniere_fragile", new Vec3(4.5, DESSUS_DALLE + 1.0, 4.5), DROIT);
        CompoundTag sauvegarde = new CompoundTag();
        AxionEntity[] rechargee = {null};
        Object[] premier = {null, null};
        int[] etape = {0};
        helper.onEachTick(() -> {
            AssemblyState etat = charniere.netState();
            // Rompue, l'assembly a deux îlots : la racine peut dormir quand b glisse encore. b se sauvegarde
            // immobile, ses vitesses nulles comme celles d'un corps endormi.
            if (etape[0] == 0 && etat != null && etat.sleeping() && charniere.jointBits().count() == 1
                    && charniere.jointBits().flags(0) == AssemblyState.JointBits.BROKEN
                    && immobile(charniere.secondaryBodies().get(0))) {
                rechargee[0] = recharger(helper, charniere, sauvegarde);
                etape[0] = 1;
            } else if (etape[0] == 1 && rechargee[0].netState() != null) {
                premier[0] = rechargee[0].secondaryBodies().get(0);
                premier[1] = rechargee[0].jointBits();
                etape[0] = 2;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(etape[0] == 2, "étape " + etape[0]);
            AxionEntity.BodyPose b = (AxionEntity.BodyPose) premier[0];
            PersistedState.Body avant = sauve(sauvegarde);
            double ecart = Math.sqrt(Math.pow(b.x() - avant.x(), 2) + Math.pow(b.y() - avant.y(), 2)
                    + Math.pow(b.z() - avant.z(), 2));
            helper.assertTrue(ecart < 0.02, "b repris sur la dalle, à " + ecart + " bloc de sa pose sauvegardée");
            AssemblyState.JointBits bits = (AssemblyState.JointBits) premier[1];
            helper.assertTrue(bits.count() == 1 && bits.flags(0) == AssemblyState.JointBits.BROKEN,
                    "le joint rompu dès le premier pas : " + bits);
        });
    }

    /**
     * ADR-153 D2, D3 : un tronçon qui se décharge en jeu cesse d'abord de suivre ses entités — le corps natif part —,
     * puis les écrit sur le disque. Relue, la charnière rompue le reste, et son second corps est où il était.
     *
     * <p>Seul dans son lot : il décharge les entités d'un tronçon, un autre test n'a pas à le subir.
     */
    @GameTest(template = "test/plancher", batch = "troncon_decharge", timeoutTicks = 600)
    public static void uneAssemblyDechargeeAvecSonTronconGardeSonEtat(GameTestHelper helper) {
        AxionEntity charniere = charniereFragile(helper);
        ServerLevel level = helper.getLevel();
        UUID identifiant = charniere.getUUID();
        AxionEntity.BodyPose[] avant = {null};
        ChunkPos[] troncon = {null};
        FullChunkStatus[] statut = {null};
        AxionEntity[] relue = {null};
        int[] etape = {0};
        int[] attente = {0};
        helper.onEachTick(() -> {
            if (etape[0] == 0 && rompueEtImmobile(charniere)) {
                avant[0] = charniere.secondaryBodies().get(0);
                troncon[0] = new ChunkPos(charniere.blockPosition());
                statut[0] = statut(level, troncon[0]);
                suivre(level, troncon[0], FullChunkStatus.INACCESSIBLE);
                etape[0] = 1;
            } else if (etape[0] == 1 && charniere.isRemoved()) {
                suivre(level, troncon[0], statut[0]);
                etape[0] = 2;
            } else if (etape[0] == 2 && level.getEntity(identifiant) instanceof AxionEntity entite
                    && entite != charniere && entite.simulated() && ++attente[0] == 5) {
                relue[0] = entite;
                etape[0] = 3;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(etape[0] == 3, "étape " + etape[0]);
            String fautes = ecartsDeLaCharniere(relue[0].secondaryBodies().get(0), relue[0].jointBits(), avant[0]);
            helper.assertTrue(fautes.isEmpty(), fautes);
            // Vivante après le test, elle garderait chargé le terrain natif autour d'elle : un gabarit posé là ensuite,
            // sans avertir ses voisins, n'y entrerait pas.
            relue[0].discard();
        });
    }

    /**
     * ADR-153 D3 : un tronçon caché puis redevenu accessible avant d'être déchargé fait suivre de nouveau la même
     * entité, sans entrée au monde. Elle reprend son état, et les entités la heurtent encore (ADR-178).
     */
    @GameTest(template = "test/plancher", batch = "suivi_perdu", timeoutTicks = 600)
    public static void uneAssemblyCacheePuisSuivieDeNouveauGardeSonEtat(GameTestHelper helper) {
        AxionEntity charniere = charniereFragile(helper);
        ServerLevel level = helper.getLevel();
        AxionEntity.BodyPose[] avant = {null};
        AxionEntity.BodyPose[] premier = {null};
        AssemblyState.JointBits[] bitsPremier = {null};
        int[] etape = {0};
        helper.onEachTick(() -> {
            if (etape[0] == 0 && rompueEtImmobile(charniere)) {
                avant[0] = charniere.secondaryBodies().get(0);
                ChunkPos troncon = new ChunkPos(charniere.blockPosition());
                FullChunkStatus statut = statut(level, troncon);
                suivre(level, troncon, FullChunkStatus.INACCESSIBLE);
                suivre(level, troncon, statut);
                helper.assertTrue(!charniere.simulated(), "le monde ne l'a pas cessé de suivre : son corps est resté");
                etape[0] = 2;
            } else if (etape[0] == 2 && charniere.simulated()) {
                // Le premier état du corps recréé : la charnière fragile se recasserait sous le poids, il faut la
                // juger avant (comme T-430).
                premier[0] = charniere.secondaryBodies().get(0);
                bitsPremier[0] = charniere.jointBits();
                etape[0] = 3;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(etape[0] == 3, "étape " + etape[0]);
            String fautes = ecartsDeLaCharniere(premier[0], bitsPremier[0], avant[0]);
            if (!AssemblyIndex.near(level, charniere.getBoundingBox()).contains(charniere)) {
                fautes += "les entités ne la heurtent plus : absente de l'index ; ";
            }
            helper.assertTrue(fautes.isEmpty(), fautes);
            charniere.discard();
        });
    }

    /**
     * ADR-198 : un véhicule à démarreur, moteur lancé, dont le tronçon cesse d'être suivi puis l'est de nouveau, tourne
     * encore dès son corps neuf. Avant, le contact encore mis y faisait un front montant : le démarreur repartait, et le
     * moteur restait arrêté le temps d'un démarrage (0,8 s, seize ticks).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr198_UnMoteurQuiTournaitTourneEncoreQuandSonCorpsRenait(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        ServerLevel level = helper.getLevel();
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_demarreur",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), DROIT);
        int[] etape = {0};
        int[] ticksRenes = {0};
        helper.onEachTick(() -> {
            double tourne = vehicule.sources().applyAsDouble("engine.running");
            if (etape[0] == 0 && vehicule.simulated() && vehicule.ignitionVariable() >= 0) {
                vehicule.drive(new dev.axion.api.vehicle.DriverInput(0.0, 0, 0, 0, 0, 1));
                vehicule.variables().set(vehicule.ignitionVariable(), 1.0, "test");
                etape[0] = 1;
            } else if (etape[0] == 1 && tourne == 1.0) {
                ChunkPos troncon = new ChunkPos(vehicule.blockPosition());
                FullChunkStatus statut = statut(level, troncon);
                suivre(level, troncon, FullChunkStatus.INACCESSIBLE);
                suivre(level, troncon, statut);
                helper.assertTrue(!vehicule.simulated(), "le monde ne l'a pas cessé de suivre : son corps est resté");
                etape[0] = 2;
            } else if (etape[0] == 2 && vehicule.simulated()) {
                etape[0] = 3;
            } else if (etape[0] == 3) {
                // Chaque rapport du corps neuf : le démarreur relancé le dirait arrêté seize ticks durant.
                helper.assertTrue(tourne == 1.0, "le moteur du corps neuf tourne, tick " + ticksRenes[0]);
                ticksRenes[0]++;
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(etape[0] == 3 && ticksRenes[0] >= 30, "étape " + etape[0] + ", " + ticksRenes[0] + " ticks");
            vehicule.discard();
        });
    }

    /** La charnière fragile posée au-dessus de la dalle, son second corps promis à une pierre. */
    private static AxionEntity charniereFragile(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        helper.setBlock(BlockPos.containing(4.0, DESSUS_DALLE, 4.0), Blocks.STONE);
        return AssembliesDeTest.poser(
                helper, "axion:test/charniere_fragile", new Vec3(4.5, DESSUS_DALLE + 1.0, 4.5), DROIT);
    }

    /** Endormie, son joint rompu, son second corps immobile sur la dalle. */
    private static boolean rompueEtImmobile(AxionEntity charniere) {
        AssemblyState etat = charniere.netState();
        return etat != null && etat.sleeping() && charniere.jointBits().count() == 1
                && charniere.jointBits().flags(0) == AssemblyState.JointBits.BROKEN
                && immobile(charniere.secondaryBodies().get(0));
    }

    /** {@return ce que la charnière a perdu de son état, ou une chaîne vide} */
    private static String ecartsDeLaCharniere(
            AxionEntity.BodyPose b, AssemblyState.JointBits bits, AxionEntity.BodyPose avant) {
        StringBuilder fautes = new StringBuilder();
        if (bits.count() != 1 || bits.flags(0) != AssemblyState.JointBits.BROKEN) {
            fautes.append("le joint s'est ressoudé : ").append(bits).append(" ; ");
        }
        double ecart = Math.sqrt(Math.pow(b.x() - avant.x(), 2) + Math.pow(b.y() - avant.y(), 2)
                + Math.pow(b.z() - avant.z(), 2));
        if (ecart >= 0.05) {
            fautes.append("b a quitté sa place, de ").append(ecart).append(" bloc ; ");
        }
        return fautes.toString();
    }

    /**
     * {@return l'accès que le gestionnaire d'entités donne à ce tronçon} Le rendre tel quel après l'avoir caché : un
     * tronçon que la carte des tronçons tient suivi sans le faire tourner, remis à tourner, changerait les tests voisins
     * qui le partagent.
     */
    private static FullChunkStatus statut(ServerLevel level, ChunkPos troncon) {
        return level.isPositionEntityTicking(troncon.getWorldPosition())
                ? FullChunkStatus.ENTITY_TICKING : FullChunkStatus.FULL;
    }

    /** Dit au gestionnaire d'entités à quel point un tronçon est accessible, comme le fait la carte des tronçons. */
    private static void suivre(ServerLevel level, ChunkPos troncon, FullChunkStatus acces) {
        try {
            Field champ = ServerLevel.class.getDeclaredField("entityManager");
            champ.setAccessible(true);
            ((PersistentEntitySectionManager<?>) champ.get(level)).updateChunkStatus(troncon, acces);
        } catch (ReflectiveOperationException faute) {
            throw new IllegalStateException("le gestionnaire d'entités est hors d'atteinte", faute);
        }
    }

    private static AxionEntity.BodyPose pose(int node, float[] linear, float[] angular) {
        return new AxionEntity.BodyPose(node, 1.0, 2.0, 3.0, new Quaternionf(), linear, angular);
    }

    /**
     * ADR-153 D4 : un corps que la gestion d'activité endort ({@code SUSPENDED}) a des vitesses gelées que
     * son état rapporte nulles ; l'entité garde pour la sauvegarde celles d'avant, la racine comme un corps
     * secondaire. Endormi naturellement, un corps est immobile : ses vitesses sont nulles.
     */
    @GameTest(template = "test/plancher")
    public static void unCorpsSuspenduGardeSesVitessesPourLaSauvegarde(GameTestHelper helper) {
        AxionEntity assembly = AxionEntities.ASSEMBLY.get().create(helper.getLevel());
        helper.assertTrue(assembly != null, "entité créée");
        float[] lineaire = {1.5f, -2f, 0.25f};
        float[] angulaire = {0f, 0.5f, 0f};
        float[] nul = new float[3];
        assembly.updateNetState(lineaire, angulaire, false, false);
        assembly.setSecondaryBodies(List.of(pose(3, lineaire, angulaire)), List.of(false));

        assembly.updateNetState(nul, nul, true, true);
        assembly.setSecondaryBodies(List.of(pose(3, nul, nul)), List.of(true));
        PersistedState suspendue = assembly.persistedState();
        helper.assertTrue(Arrays.equals(suspendue.linear(), lineaire) && Arrays.equals(suspendue.angular(), angulaire),
                "la racine suspendue garde ses vitesses : " + Arrays.toString(suspendue.linear()));
        PersistedState.Body corps = suspendue.bodies().get(0);
        helper.assertTrue(Arrays.equals(corps.linear(), lineaire) && Arrays.equals(corps.angular(), angulaire),
                "le corps secondaire suspendu garde les siennes : " + Arrays.toString(corps.linear()));

        assembly.updateNetState(nul, nul, true, false);
        assembly.setSecondaryBodies(List.of(pose(3, nul, nul)), List.of(false));
        PersistedState endormie = assembly.persistedState();
        helper.assertTrue(Arrays.equals(endormie.linear(), nul) && Arrays.equals(endormie.bodies().get(0).linear(), nul),
                "endormie naturellement, immobile");
        helper.succeed();
    }

    /**
     * R-1730 : des assemblies entrées en nombre dans un même tick ont toutes leur corps — la file des
     * chargements avance sous budget, et ne laisse personne en route.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void desAssembliesEntreesEnNombreOntToutesLeurCorps(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        List<AxionEntity> cubes = new java.util.ArrayList<>();
        for (int i = 0; i < 24; i++) {
            cubes.add(AssembliesDeTest.poser(helper, "axion:test_cube",
                    new Vec3(1.5 + (i % 6) * 1.0, DESSUS_DALLE + 2.0 + (i / 6) * 1.5, 1.5 + (i % 4) * 1.5), DROIT));
        }
        helper.succeedWhen(() -> {
            long sansCorps = cubes.stream().filter(cube -> cube.netState() == null).count();
            helper.assertTrue(sansCorps == 0, sansCorps + " assembly(s) encore sans corps");
        });
    }

    /**
     * R-1730 : une assembly retirée avant que la file des chargements ne la crée n'a jamais de corps — un
     * corps créé après sa sortie ne serait retiré par personne.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void uneAssemblyRetireeAvantSaCreationNAJamaisDeCorps(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity cube = AssembliesDeTest.poser(helper, "axion:test_cube", new Vec3(4.5, DESSUS_DALLE + 2.0, 4.5), DROIT);
        cube.discard();
        helper.runAfterDelay(20, () -> {
            helper.assertTrue(cube.netState() == null, "un corps natif a été créé pour une assembly déjà retirée");
            helper.succeed();
        });
    }

    /**
     * T-434 : une entité sauvegardée au schéma 2 se relit liée à sa definition, au schéma courant, sans état
     * inventé ; le schéma 2 ne portait ni vitesses ni corps secondaires.
     */
    @GameTest(template = "test/plancher")
    public static void t434_unNbtAuSchema2SeMigreEtSeLie(GameTestHelper helper) {
        AxionEntity cube = AssembliesDeTest.poser(helper, "axion:test_cube", new Vec3(2.0, DESSUS_DALLE + 2.0, 2.0), DROIT);
        CompoundTag v2 = new CompoundTag();
        helper.assertTrue(cube.save(v2), "sauvegarde refusée");
        // Ce que M2 et M3 écrivaient : version, definition et orientation.
        v2.putInt("axion:v", 2);
        for (String cle : new String[] {PersistedState.POSITION, PersistedState.LINEAR, PersistedState.ANGULAR,
                PersistedState.FLAGS, PersistedState.BODIES, PersistedState.JOINTS}) {
            v2.remove(cle);
        }
        Entity relue = EntityType.loadEntityRecursive(v2, helper.getLevel(), entite -> entite);
        helper.assertTrue(relue instanceof AxionEntity, "la sauvegarde ne rend pas une assembly : " + relue);
        AxionEntity migree = (AxionEntity) relue;
        helper.assertTrue(!migree.isInert(), "assembly migrée inerte");
        helper.assertTrue("axion:test_cube".equals(migree.definitionId()), "definition " + migree.definitionId());
        CompoundTag v3 = migree.saveWithoutId(new CompoundTag());
        helper.assertTrue(v3.getInt("axion:v") == dev.axion.entity.AssemblyBinding.NBT_SCHEMA,
                "schéma réécrit " + v3.getInt("axion:v"));
        helper.assertTrue(v3.getLong("axion:def") == v2.getLong("axion:def"), "definition gardée");
        helper.assertTrue(v3.get("axion:rot").equals(v2.get("axion:rot")), "orientation gardée");
        helper.assertTrue(!v3.contains(PersistedState.LINEAR) && !v3.contains(PersistedState.BODIES),
                "aucun état inventé : " + v3);
        helper.succeed();
    }

    /** T-433 : une entité d'un schéma postérieur reste inerte, et sa sauvegarde réécrit ses clés intactes. */
    @GameTest(template = "test/plancher")
    public static void t433_unSchemaFuturResteInerteEtIntact(GameTestHelper helper) {
        AxionEntity cube = AssembliesDeTest.poser(helper, "axion:test_cube", new Vec3(2.0, DESSUS_DALLE + 2.0, 2.0), DROIT);
        CompoundTag v4 = new CompoundTag();
        helper.assertTrue(cube.save(v4), "sauvegarde refusée");
        v4.putInt("axion:v", dev.axion.entity.AssemblyBinding.NBT_SCHEMA + 1);
        v4.putString("axion:inconnue", "écrite par une version future");
        v4.putByteArray(PersistedState.BODIES, new byte[] {1, 2, 3});
        Entity relue = EntityType.loadEntityRecursive(v4, helper.getLevel(), entite -> entite);
        helper.assertTrue(relue instanceof AxionEntity, "la sauvegarde ne rend pas une assembly : " + relue);
        AxionEntity future = (AxionEntity) relue;
        helper.assertTrue(future.isInert(), "un schéma postérieur se lie");
        CompoundTag reecrite = future.saveWithoutId(new CompoundTag());
        helper.assertTrue(AssemblyTags.extract(reecrite).equals(AssemblyTags.extract(v4)),
                "clés réécrites : " + AssemblyTags.extract(reecrite) + " au lieu de " + AssemblyTags.extract(v4));
        helper.succeed();
    }

    /**
     * T-432 : les données personnalisées des mods sont rendues à l'identique après rechargement, et une
     * écriture au-delà de {@code persistence.max_custom_bytes} est refusée, la table inchangée.
     */
    @GameTest(template = "test/plancher")
    public static void t432_lesDonneesPersonnaliseesSontRenduesEtPlafonnees(GameTestHelper helper) {
        AxionEntity cube = AssembliesDeTest.poser(helper, "axion:test_cube", new Vec3(2.0, DESSUS_DALLE + 2.0, 2.0), DROIT);
        helper.assertTrue(cube.customData().put("mod_a", new byte[] {1, 2, 3}), "écriture refusée");
        helper.assertTrue(cube.customData().put("mod_b", new byte[0]), "écriture vide refusée");
        CompoundTag sauvegarde = new CompoundTag();
        helper.assertTrue(cube.save(sauvegarde), "sauvegarde refusée");
        byte[] table = sauvegarde.getByteArray(AssemblyTags.CUSTOM);
        helper.assertTrue(table.length > 0, "aucune table écrite : " + sauvegarde);

        AxionEntity relue = (AxionEntity) EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), entite -> entite);
        helper.assertTrue(relue.customData().namespaces().equals(Set.of("mod_a", "mod_b")),
                "espaces de noms relus : " + relue.customData().namespaces());
        helper.assertTrue(Arrays.equals(relue.customData().get("mod_a").orElseThrow(), new byte[] {1, 2, 3}),
                "mod_a relu");
        helper.assertTrue(relue.customData().get("mod_b").orElseThrow().length == 0, "mod_b relu");

        long plafond = AxionEntities.maxCustomBytes();
        helper.assertTrue(plafond > 0, "plafond lu : " + plafond);
        helper.assertTrue(!relue.customData().put("mod_c", new byte[(int) plafond]), "écriture au-delà du plafond acceptée");
        helper.assertTrue(relue.customData().get("mod_c").isEmpty(), "la table a changé malgré le refus");
        byte[] reecrite = relue.saveWithoutId(new CompoundTag()).getByteArray(AssemblyTags.CUSTOM);
        helper.assertTrue(Arrays.equals(reecrite, table), "table réécrite autrement qu'elle a été lue");

        relue.customData().remove("mod_a");
        relue.customData().remove("mod_b");
        helper.assertTrue(!relue.saveWithoutId(new CompoundTag()).contains(AssemblyTags.CUSTOM),
                "une table vide laisse sa clé");
        helper.succeed();
    }

    /**
     * ADR-153 D7 : une table illisible — des octets qui ne sont pas une table, ou une clé qui n'est pas un
     * tableau d'octets — reste intacte, et rien ne s'y écrit.
     */
    @GameTest(template = "test/plancher")
    public static void uneTableIllisibleResteIntacte(GameTestHelper helper) {
        AxionEntity cube = AssembliesDeTest.poser(helper, "axion:test_cube", new Vec3(2.0, DESSUS_DALLE + 2.0, 2.0), DROIT);
        CompoundTag sauvegarde = new CompoundTag();
        helper.assertTrue(cube.save(sauvegarde), "sauvegarde refusée");
        byte[] illisible = {(byte) 0xA1, 0x61, 'm'};
        sauvegarde.putByteArray(AssemblyTags.CUSTOM, illisible);
        AxionEntity relue = (AxionEntity) EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), entite -> entite);
        helper.assertTrue(!relue.isInert(), "assembly relue inerte");
        helper.assertTrue(!relue.customData().put("mod_a", new byte[] {1}), "écriture acceptée dans une table illisible");
        helper.assertTrue(Arrays.equals(relue.saveWithoutId(new CompoundTag()).getByteArray(AssemblyTags.CUSTOM), illisible),
                "table illisible réécrite");

        sauvegarde.putString(AssemblyTags.CUSTOM, "pas une table");
        AxionEntity texte = (AxionEntity) EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), entite -> entite);
        helper.assertTrue(!texte.customData().put("mod_a", new byte[] {1}), "écriture acceptée sous une clé texte");
        helper.assertTrue("pas une table".equals(texte.saveWithoutId(new CompoundTag()).getString(AssemblyTags.CUSTOM)),
                "clé texte réécrite");
        helper.succeed();
    }

    /**
     * ADR-176 D4 : l'usure des pneus se sauve par nom de roue ({@code axion:wheels}) et se relit : une assembly relue repart
     * du natif avec les pneus qu'elle avait, non neufs — {@code SET_WEAR} avant son premier pas.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 500)
    public static void adr176_LUsureDesPneusSeSauveParNomEtSeRelit(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_pneus",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), DROIT);
        AxionEntity[] relue = {null};
        double[] sauve = {0.0};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.wheelNodes().size() == 4,
                        "le véhicule est simulé"))
                .thenExecute(() -> vehicule.drive(new dev.axion.api.vehicle.DriverInput(1.0, 0, 0, 0, 0, 1)))
                .thenWaitUntil(() -> helper.assertTrue(vehicule.wheelWear(2) > 0.05f,
                        "le pneu arrière gauche s'est usé : " + vehicule.wheelWear(2)))
                .thenExecute(() -> {
                    vehicule.drive(dev.axion.api.vehicle.DriverInput.NONE);
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(vehicule.save(sauvegarde), "sauvegarde refusée");
                    CompoundTag roues = sauvegarde.getCompound("axion:wheels");
                    String nom = vehicule.wheelNodes().get(2);
                    helper.assertTrue(roues.contains(nom), "l'usure se garde sous le nom de la roue : " + roues);
                    sauve[0] = roues.getDouble(nom);
                    helper.assertTrue(sauve[0] > 0.05, "l'usure sauvée : " + sauve[0]);
                    vehicule.discard();
                    relue[0] = rechargerSauvegarde(helper, sauvegarde);
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds() && relue[0].wheelNodes().size() == 4,
                        "l'assembly relue est simulée"))
                .thenExecute(() -> {
                    // L'assembly relue roule encore sur son élan : l'usure a pu monter de quelques millièmes depuis la
                    // sauvegarde, jamais descendre ni repartir de zéro.
                    helper.assertTrue(relue[0].wheelWear(2) >= sauve[0] - 1e-3 && relue[0].wheelWear(2) < sauve[0] + 0.05,
                            "Java tient l'usure sauvée : " + relue[0].wheelWear(2) + " pour " + sauve[0]);
                    // Un véhicule relu dort, et le natif ne rapporte pas un véhicule qui dort : on le roule.
                    relue[0].drive(new dev.axion.api.vehicle.DriverInput(0.2, 0, 0, 0, 0, 1));
                })
                .thenExecuteFor(10, () -> { })
                .thenExecute(() -> helper.assertTrue(relue[0].wheelWear(2) >= sauve[0] - 1e-3,
                        "le natif repart de l'usure sauvée, non de pneus neufs : " + relue[0].wheelWear(2) + " pour "
                                + sauve[0]))
                .thenSucceed();
    }

    /**
     * ADR-182 D6 : les contenus se gardent par nom de réserve ; relus, chacun retrouve la sienne, et celui d'une réserve
     * que la definition n'a plus reste dans la sauvegarde.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr182_LesReservesSeSauventParNom(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_energies",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), DROIT);
        AxionEntity[] relue = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.ignitionVariable() >= 0,
                        "le véhicule est simulé"))
                .thenExecute(() -> {
                    vehicule.setStore(0, 12.5);
                    vehicule.setStore(1, 30.0);
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(vehicule.save(sauvegarde), "sauvegarde refusée");
                    CompoundTag energie = sauvegarde.getCompound("axion:energy");
                    helper.assertTrue(energie.getDouble("gazole") == 12.5 && energie.getDouble("eau") == 30.0
                            && energie.getDouble("battery") == 1.0, "par nom : " + energie);
                    energie.putDouble("ancienne", 3.0);
                    vehicule.discard();
                    relue[0] = rechargerSauvegarde(helper, sauvegarde);
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds() && relue[0].ignitionVariable() >= 0,
                        "l'assembly relue est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(relue[0].storeAmount(0) == 12.5 && relue[0].storeAmount(1) == 30.0,
                            "chacune la sienne : " + relue[0].storeAmount(0) + " ; " + relue[0].storeAmount(1));
                    CompoundTag encore = new CompoundTag();
                    helper.assertTrue(relue[0].save(encore), "sauvegarde refusée");
                    helper.assertTrue(encore.getCompound("axion:energy").getDouble("ancienne") == 3.0,
                            "la réserve disparue reste gardée : " + encore.getCompound("axion:energy"));
                    relue[0].discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-176 D3 : le carburant et la batterie se sauvent ({@code axion:energy}) et se relisent : une assembly relue à
     * demi pleine repart du natif à demi pleine — {@code SET_ENERGY} avant son premier pas —, non pleine comme tout corps
     * neuf, et sa masse suit.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr176_LEnergieSeSauveEtSeRelit(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule_reservoir",
                new Vec3(4.5, DESSUS_DALLE + 0.6, 4.5), DROIT);
        AxionEntity[] relue = {null};
        double[] sauve = {0.0};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds() && vehicule.ignitionVariable() >= 0,
                        "le véhicule est simulé"))
                .thenExecute(() -> {
                    vehicule.variables().set(vehicule.ignitionVariable(), 1.0, "test");
                    vehicule.drive(new dev.axion.api.vehicle.DriverInput(0.5, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule.fuel() < 39.9995 && vehicule.fuel() > 0.0,
                        "le natif a brûlé du carburant : " + vehicule.fuel()))
                .thenExecute(() -> {
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(vehicule.save(sauvegarde), "sauvegarde refusée");
                    helper.assertTrue(sauvegarde.contains("axion:energy"), "l'énergie se sauve");
                    sauve[0] = sauvegarde.getCompound("axion:energy").getDouble("fuel");
                    helper.assertTrue(sauve[0] < 39.9995 && sauve[0] > 0.0, "le carburant sauvé : " + sauve[0]);
                    helper.assertTrue(sauvegarde.getCompound("axion:energy").getDouble("battery") > 0.5, "et la batterie");
                    vehicule.discard();
                    relue[0] = rechargerSauvegarde(helper, sauvegarde);
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds() && relue[0].ignitionVariable() >= 0,
                        "l'assembly relue est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(relue[0].fuel() < 39.9995, "Java tient le carburant sauvé : " + relue[0].fuel());
                    // Un véhicule relu dort, et le natif ne rapporte pas un véhicule qui dort : on le démarre.
                    relue[0].variables().set(relue[0].ignitionVariable(), 1.0, "test");
                    relue[0].drive(new dev.axion.api.vehicle.DriverInput(0.5, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].vehicleReport() != null,
                        "le natif de l'assembly relue a rapporté"))
                .thenExecute(() -> helper.assertTrue(
                        relue[0].vehicleReport().store(0) <= sauve[0] + 1e-4 && relue[0].vehicleReport().store(0) > 0f,
                        "le natif repart du carburant sauvé, non du plein : " + relue[0].vehicleReport().store(0)
                                + " pour " + sauve[0]))
                .thenSucceed();
    }
}
