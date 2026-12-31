package dev.axion.forge;

import com.mojang.blaze3d.platform.InputConstants;
import dev.axion.render.InstanceView;
import java.nio.charset.StandardCharsets;
import dev.axion.forge.net.AxionNetwork;
import dev.axion.net.ServerSnapshot;
import dev.axion.asset.AssetSource;
import dev.axion.content.RegisteredContent;
import dev.axion.api.content.ContentKind;
import dev.axion.api.quality.QualityForceResult;
import dev.axion.api.quality.QualityHold;
import dev.axion.AxionMod;
import dev.axion.asset.AssetRegistry;
import dev.axion.forge.client.AxionRenderPass;
import dev.axion.forge.client.DiagnosticOverlay;
import dev.axion.forge.client.GlStateCheck;
import dev.axion.diag.StatusReport;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.quality.QualityController;
import dev.axion.quality.QualityLevel;
import dev.axion.quality.QualitySubsystem;
import dev.axion.render.BackendSelection;
import dev.axion.render.GpuPassTimings;
import dev.axion.render.RenderCapabilities;
import dev.axion.render.ShaderBinaryFile;
import dev.axion.config.ConfigLoader;
import dev.axion.config.ConfigSchema.Scope;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import dev.axion.api.AxionApi;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.Options;
import net.minecraft.client.ParticleStatus;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Banc de rendu client (ADR-126) : vérifie mécaniquement les tests de rendu de M3 — T-470 rendu
 * vanilla inchangé, T-471 aucune erreur GL sur 10 000 frames, T-472 état GL restauré après chaque
 * passe, T-473 aucun appel GL hors du render thread, T-474 assembly visible, orientée, éclairée ;
 * sur le backend natif, T-479 aussi : des shaders refusés au rechargement des ressources font
 * basculer sur vanilla, sans crash ; sous Oculus et un shaderpack, T-480 et T-490 : le backend
 * vanilla retenu de lui-même, et des objets que le shaderpack éclaire.
 *
 * <p>Inerte sans {@code -Daxion.rendertest} ; les lancements Gradle {@code runRenderTest},
 * {@code runRenderTestNative} et {@code runRenderTestShaders} le posent, chacun avec son backend
 * — le dernier sans en imposer.
 * Il crée un monde plat neuf, fige la scène, joue son scénario frame après frame, écrit
 * {@code axion-rendertest/rapport.json} et ses captures, puis arrête le client ; la tâche Gradle
 * échoue si le rapport manque ou n'est pas vert.
 *
 * <p>Toute comparaison se fait dans un même passage : jamais contre une image de référence, qui
 * dépendrait du pilote (ADR-126 §4).
 *
 * <p>Contenu de développement, jamais empaqueté (R-1790). Render thread seul, sauf ce qu'il confie
 * au serveur intégré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class BancDeRendu {

    /** Le journal du banc : il n'est pas compté parmi les erreurs d'AXION. */
    private static final Logger LOGGER = LoggerFactory.getLogger("axion.banc");

    private static final boolean ACTIF = System.getProperty("axion.rendertest") != null;

    /** B-25 : le banc mesure le coût GPU de la déformation au lieu de jouer ses essais ({@link MesureDeLaDeformation}). */
    private static final boolean MESURE = "b25".equals(System.getProperty("axion.rendertest"));

    private static final String MONDE = "axion-rendertest";

    /** T-471. */
    private static final int FRAMES_T471 = 10_000;

    /** Frames comptées sans AXION avant T-471 : les erreurs qui ne seraient pas les siennes. */
    private static final int FRAMES_SANS_AXION = 300;

    /** Au-delà, le banc s'arrête en rouge plutôt que de tourner sans fin. */
    private static final long DUREE_MAX_MS = 40 * 60_000L;

    /** Écart toléré entre la boîte d'une silhouette et celle de sa projection, en pixels. */
    private static final int ECART_BOITE = 2;

    /** T-904 : frames témoins, avant toute remise en service, puis frames relevées après chacune. */
    private static final int FRAMES_TEMOINS_T904 = 600;
    private static final int FRAMES_APRES_T904 = 120;

    /** T-491 : écart toléré entre les boîtes du cube dans les deux backends, même scène, même vue. */
    private static final int ECART_BACKENDS = 1;

    /**
     * Une scène est stable quand {@value} relevés de suite, espacés de {@link #TICKS_ENTRE_RELEVES}
     * ticks de jeu, sont identiques à leur précédent. Un délai fixe ne suffit pas : des sections se
     * recompilent après coup — la lumière d'un bloc posé, une vue nouvelle quand la caméra tourne —,
     * et le troisième passage en CI a capturé une scène qui changeait encore. Et l'espacement se
     * compte en ticks, non en frames : Minecraft ne change d'état qu'au tick — lightmap comprise —,
     * et sur une machine rapide, des relevés espacés de quelques frames tenaient dans un seul tick
     * (premier passage local : une nuit capturée encore éclairée, une section lointaine mise à jour
     * juste après les relevés).
     */
    private static final int RELEVES_EGAUX = 5;

    private static final int TICKS_ENTRE_RELEVES = 2;

    /** Au-delà, une scène qui ne se stabilise pas fait échouer le banc. */
    private static final int STABILITE_MAX_S = 180;

    /**
     * Assemblies posées derrière la caméra : toutes les passes, opaque, découpe, translucide, émission.
     * Hors du champ, le culling (C-64) les écarterait ; le banc les marque {@code noCulling} côté client
     * pour qu'elles exercent encore chaque passe, sans paraître à l'image.
     */
    private static final List<String> DERRIERE = List.of(
            "axion:test_cube",
            "axion:test/materiaux/atlas",
            "axion:test/materiaux/cube_texture",
            "axion:test/materiaux/grille",
            "axion:test/materiaux/multi_materiaux",
            "axion:test/materiaux/panneau_emissif",
            "axion:test/materiaux/ressource",
            "axion:test/materiaux/sol_repete",
            "axion:test/materiaux/vitre",
            // Ses deux sockets : l'overlay sockets a de quoi dessiner (ADR-171, axe Diagnostic).
            "axion:test/maillon",
            // Ses deux capteurs, une boîte et une sphère : l'overlay sensors a de quoi dessiner (ADR-174).
            "axion:test/capteur");

    private static final String CUBE = "axion:test_cube";

    /**
     * ADR-151 D9 : deux cubes, {@code a} statique et {@code b} pendu à une charnière d'axe z limitée à un
     * demi-radian ({@code test/charniere_fixe}).
     */
    private static final String CHARNIERE = "axion:test/charniere_fixe";

    /** ADR-158 : la caisse à deux sièges. */
    private static final String SIEGE = "axion:test/siege";

    /** ADR-177 D1 : la même caisse, ses sièges réglés — conducteur assis à 0,5 et œil déclaré, passager debout à 2. */
    private static final String SIEGE_OCCUPANT = "axion:test/siege_occupant";

    /** L'œil que {@link #SIEGE_OCCUPANT} déclare à son siège 0, dans le repère du siège. */
    private static final float[] OEIL_DECLARE = {0f, 0.75f, 0.05f};

    private static AxionEntity siegeRegle;
    /** Vrai pendant les relevés du dessin de l'occupant (ADR-177 D1). */
    private static boolean releveOccupant;
    private static org.joml.Matrix4f occupantAvant;
    private static org.joml.Matrix4f occupantApres;
    private static Boolean occupantAssis;
    private static long debutDessin;
    /** Ce que dure le gestionnaire d'AXION avant puis après le dessin de l'occupant, image par image, en nanosecondes. */
    private static final List<Long> COUT_AVANT = new ArrayList<>();
    private static final List<Long> COUT_APRES = new ArrayList<>();
    /** Par siège relevé : l'échelle mesurée, la dérive du point du siège, assis au modèle. */
    private static final List<String> DESSINS = new ArrayList<>();
    private static boolean dessinsJustes = true;
    /** Vrai une fois {@link #apresLOccupant} branché. */
    private static boolean apresAxionEcoute;

    /** ADR-163 D3 : le panneau dont trois variables pilotent l'apparence — émission, rouge, visibilité. */
    private static final String APPARENCE = "axion:test/materiaux/apparence";

    /** ADR-163 D3 : le rang de chaque variable du panneau piloté. */
    private static final int ECLAIRAGE = 0;
    private static final int ROUGE = 1;
    private static final int VISIBLE = 2;

    /** ADR-163 D3 : l'écart de luminance qu'une grille éteinte doit perdre au moins, sur 255. */
    private static final double MARGE_ECLAIRAGE = 10.0;

    /** T-365 : le véhicule d'essai, à quatre roues. */
    private static final String VEHICULE_ESSAI = "axion:test/vehicule";

    /** T-365 : l'écart toléré entre l'angle d'une roue fois son rayon et la distance parcourue, relatif. */
    private static final double ECART_T365 = 0.05;

    /**
     * ADR-155 : un socle et son coulisseau, que le clip {@code glisse} pousse d'un bloc le long de l'axe x de
     * l'asset ({@code tools/assets/animation_essai.py}).
     */
    private static final String GLISSIERE = "axion:test/anime/glissiere";

    /** ADR-155 : de combien de pixels, au moins, le coulisseau poussé élargit la silhouette. */
    private static final int ELARGISSEMENT = 10;

    /**
     * ADR-155, tranche 5 : une colonne skinnée sur son socle, que le clip {@code plier} plie d'un quart de tour
     * au coude ({@code tools/assets/animation_essai.py}).
     */
    private static final String BRAS = "axion:test/anime/bras_skinne";

    /** Le bras : demi-largeur de la colonne, hauteur du socle, pied de la colonne, longueur d'un segment. */
    private static final float BRAS_DEMI = 0.2f;
    private static final float BRAS_SOCLE = 0.25f;
    private static final float BRAS_PIED = 0.5f;
    private static final float BRAS_SEGMENT = 1.0f;

    /**
     * T-908, T-956 : une plaque d'une seule pièce, debout, liée à deux os, dont la cible de forme {@code pli} écarte le bord
     * gauche quand la tôle est creusée ({@code tools/assets/animation_essai.py}).
     */
    private static final String TOLE = "axion:test/anime/tole_skinnee";

    /** La tôle : demi-largeur, hauteur, demi-épaisseur, écart de son bord gauche à plein poids de sa cible. */
    private static final float TOLE_DEMI = 0.6f;
    private static final float TOLE_HAUTEUR = 1.6f;
    private static final float TOLE_EPAISSEUR = 0.03f;
    private static final float TOLE_PLI = 0.3f;

    /** Le coup porté à la tranche du haut, en joules : assez pour une bosse de plusieurs pixels, trop peu pour la déchirer. */
    private static final float COUP_SUR_LA_TOLE = 5.0e3f;

    /** De combien de pixels, au moins, la bosse abaisse la tranche du haut, et les os inclinent la tôle. */
    private static final int BOSSE_VISIBLE = 4;

    /** R-791 : les instances skinnées à Q-3, niveau que le banc force sous le natif (ADR-192 D1). */
    private static final int PLAFOND_SKINNES = 64;

    /** Un quart de tour autour de y, vers la droite : l'axe x de l'asset part vers +z. */
    private static final float[] QUART_DE_TOUR_A_DROITE = {0f, -0.70710677f, 0f, 0.70710677f};

    /** Les panneaux des cartes de matériau (ADR-127 §5) : le même, avec et sans normal map ni ORM. */
    private static final String RELIEF = "axion:test/materiaux/relief";
    private static final String PLAT = "axion:test/materiaux/plat";

    /**
     * T-476 : deux panneaux translucides, rouge et bleu à demi opaques, l'un derrière l'autre sur
     * l'axe de la caméra — le bleu à 3 blocs d'elle, le rouge à 2.
     */
    private static final String TRANSLUCIDE_ROUGE = "axion:test/materiaux/translucide_rouge";
    private static final String TRANSLUCIDE_BLEU = "axion:test/materiaux/translucide_bleu";
    private static final double X_BLEU = 1.0;
    private static final double X_ROUGE = 2.0;

    /** T-476 : de combien, sur 255, le rouge du panneau de devant doit l'emporter sur le bleu. */
    private static final int MARGE_T476 = 20;

    /**
     * T-483 : le pack de test que le build pose dans {@code resourcepacks/} — il remplace la texture
     * de bois que le modèle {@link #RESSOURCE} lit dans les ressources du client, par du magenta.
     */
    private static final String PACK_DE_TEST = "file/axion_banc_pack";
    private static final String RESSOURCE = "axion:test/materiaux/ressource";

    /** T-483 : de combien, sur 255, le bleu de la face doit monter avec le pack (le bois n'en a guère). */
    private static final int MONTEE_T483 = 40;

    /** T-483 : écart toléré par canal entre le bois d'avant le pack et celui d'après. */
    private static final int RETOUR_T483 = 4;

    /**
     * ADR-150 D3 : un cube du mod ({@code data/}, rouge) que le pack de test remplace par le même cube
     * en bleu ({@code assets/}). Le serveur ne lit que {@code data/} ; le client compile ses resource
     * packs d'abord : avec le pack, il doit dessiner le bleu, et le rouge sans lui. Un rendu qui
     * lirait le registre du serveur resterait rouge.
     */
    private static final String MODELE_DU_PACK = "axion:test/materiaux/modele_du_pack";

    /** ADR-150 D3 : de combien, sur 255, le canal attendu doit l'emporter sur l'autre. */
    private static final int MARGE_D3 = 40;

    /**
     * T-713f (cas 4 de 22.5.3) : une definition et son modèle que le serveur a et que le client n'a pas.
     * Sans datapack (ADR-162 D10), le banc les remet au seul serveur, en plus du contenu enregistré : le
     * client garde ses modèles enregistrés et ses resource packs (ADR-150 D3, ADR-162 D5), sans celui-là.
     */
    private static final String ABSENT_CHEZ_LE_CLIENT = "axion:test/absent_chez_le_client";

    private static final String ASSET_ABSENT = "axion:models/test/absent_chez_le_client.gltf";

    /** Leurs clés de contenu, et le cube du contenu de test que son modèle recopie. */
    private static final String CLE_DEFINITION_ABSENTE = "axion:axion/definitions/test/absent_chez_le_client.json";

    private static final String CLE_MODELE_ABSENT = "axion:axion/models/test/absent_chez_le_client.gltf";

    private static final String CUBE_DU_MOD = "/axion/models/test/cube.gltf";

    /** Un quart de tour autour de la verticale : la face avant des panneaux, +Z, regarde l'est, la caméra. */
    private static final float[] VERS_L_EST = {0f, 0.70710678f, 0f, 0.70710678f};

    /** Décalage des panneaux le long de z, de part et d'autre du cube : relief au nord, plat au sud. */
    private static final double Z_RELIEF = -1.5;
    private static final double Z_PLAT = 1.5;

    /** La tôle, un demi-bloc plus loin du cube : le bord que sa cible de forme écarte (0,3 bloc) ne passe pas derrière lui. */
    private static final double Z_TOLE = 2.0;
    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /** Un demi-tour autour de y : l'avant d'un véhicule, son -Z, regarde vers +Z, à l'opposé de la caméra. */
    private static final float[] DEMI_TOUR = {0f, 1f, 0f, 0f};
    /** Un huitième de tour autour de y : {@code [0, sin 22,5°, 0, cos 22,5°]}. */
    private static final float[] HUITIEME_DE_TOUR = {0f, 0.38268343f, 0f, 0.9238795f};

    /** Un pas du scénario, joué à chaque frame jusqu'à ce qu'il rende vrai. */
    @FunctionalInterface
    interface Pas {
        boolean jouer(Minecraft minecraft);
    }

    private record Etape(String nom, Pas pas) {}

    /** Matrices et caméra d'une frame, relevées au stage {@code AFTER_ENTITIES}. */
    private record Vue(Matrix4f projection, Matrix4f pose, Vec3 camera) {}

    /**
     * Le backend que le lancement impose ({@code -Daxion.render.backend}) : c'est lui qui doit
     * dessiner, sans quoi un repli silencieux ferait passer un backend pour l'autre (ADR-127 §7).
     */
    private static final String BACKEND_DEMANDE = System.getProperty("axion.render.backend");

    /** Vrai sur le backend natif : T-479, sa bascule sur vanilla, ne se joue que là. */
    private static final boolean NATIF = "native".equals(BACKEND_DEMANDE);

    /**
     * Vrai sous Oculus et le shaderpack de test ({@code -Daxion.rendertest.shaders}) : T-480 et
     * T-490 s'y jouent, à la place de T-474 — l'éclairage y est celui du shaderpack (R-1513).
     */
    private static final boolean SHADERS = Boolean.getBoolean("axion.rendertest.shaders");

    /**
     * Le shaderpack de test ({@code src/devcontent/shaderpacks/axion_banc}) écrit un bleu nul :
     * un pixel qui garde du bleu n'est pas passé par ses programmes. Le cube de test, gris, en a
     * autant que de rouge et de vert hors shaderpack.
     */
    private static final int BLEU_DU_PACK = 2;

    /** L'erreur que T-479 provoque : la compilation des shaders refusée (R-761). */
    private static final Pattern E_4001 = Pattern.compile("\\(E-4001\\)");

    private static final List<Etape> SCENARIO = new ArrayList<>();
    private static final RapportDuBanc RAPPORT = new RapportDuBanc(MESURE
            ? List.of("backend", "B-25", "T-910, coût d'une tôle intacte", "erreurs AXION")
            : SHADERS
            ? List.of("backend", "T-490", "T-470", "T-480", "cartes de matériau", "ADR-164", "R-1490, changement de shaderpack",
                    "T-491d, journal et statut", "C-73 : l'overlay de diagnostic", "T-472", "T-473", "erreurs AXION")
            : NATIF
            ? List.of("backend", "T-512", "T-470", "T-474", "ADR-194, dessin par assembly", "ADR-151 D9", "ADR-151 D7", "cartes de matériau", "ADR-164", "ADR-155, animation", "T-908", "ADR-155, overlays", "T-541", "ADR-192 D10, prise d'un mod", "T-542", "T-476", "T-483", "ADR-150 D3", "T-713f", "T-410", "ADR-150 D7", "T-365", "ADR-163 D3", "ADR-192 D3, détails", "ADR-190 D2", "ADR-190 D3", "T-471", "T-503", "T-510", "T-479", "T-511", "T-491", "T-491b",
                    "T-491c", "T-905", "T-904", "T-492", "T-481", "ADR-191 D7, écouteur et quality()",
                    "ADR-191 D5 et D6 chez le client", "ADR-193 D2 chez le client", "T-491d, journal et statut", "C-73 : l'overlay de diagnostic", "T-910, tôle intacte", "R-1240, bosse à l'écran", "T-956", "T-908, os, cible et champ", "T-472", "T-473", "ADR-177 D1, rendu",
                    "erreurs AXION")
            : List.of("backend", "T-470", "T-474", "ADR-194, dessin par assembly", "ADR-151 D9", "ADR-151 D7", "cartes de matériau", "ADR-164", "ADR-155, animation", "R-742", "ADR-155, overlays", "T-493", "T-476", "T-483", "ADR-150 D3", "T-713f", "T-410", "ADR-150 D7", "T-365", "ADR-163 D3", "ADR-192 D3, détails", "ADR-190 D2", "ADR-190 D3", "T-471", "T-491d, journal et statut", "C-73 : l'overlay de diagnostic", "T-910, tôle intacte", "R-1240, bosse à l'écran", "T-956", "T-472",
                    "T-473", "ADR-177 D1, rendu", "erreurs AXION"));

    private static JournalDuBanc journal;
    private static int courante;
    private static int framesDansLEtape;
    private static long debutEtape;
    private static long debut;
    private static boolean fini;

    /**
     * Vrai pendant qu'une étape se joue. Minecraft rend lui-même des frames depuis certaines
     * actions — créer un monde boucle sur l'écran de chargement jusqu'à ce que le serveur soit
     * prêt —, et chacune de ces frames rappelle {@link #onRenderTick} : sans ce garde, l'étape se
     * rejouerait depuis elle-même. Constaté au premier passage en CI : un second
     * {@code createFreshLevel}, et le verrou du monde déjà pris par le premier.
     */
    private static boolean dansUneEtape;

    /** Ticks du client depuis le lancement : l'horloge où Minecraft change d'état. */
    private static long ticks;

    private static int surface;
    private static boolean cameraFixee;
    private static float lacet;
    private static float tangage;
    private static Vue derniereVue;
    private static AxionEntity cube;

    /** Les 200 copies du cube de T-477 et T-478. */
    private static final List<AxionEntity> copies = new ArrayList<>();

    /** Appels de dessin et assemblies dessinées de la scène avant les copies (T-477). */
    private static int appelsSansCopies;
    private static int dessineesSansCopies;

    /** Le ballon, qui porte quatre niveaux de détail (T-475). */
    private static final String BALLON = "axion:test/ballon";

    /** Les ballons proche et lointain de T-475, et les relevés de décisions de T-906. */
    private static AxionEntity ballonPres;

    private static List<Integer> niveauxDesBallons = List.of();

    private static List<Integer> niveauxRegles = List.of();
    private static AxionEntity ballonMilieu;
    private static AxionEntity ballonLoin;
    private static final List<java.util.Map<Integer, Integer>> releves = new ArrayList<>();

    /** Les octets des textures d'AXION avant le LOD forcé, puis sous lui (T-484). */
    private static long texturesAvant;
    private static long texturesForcees;

    /** L'image des copies instanciées, et le seuil d'instancing à rendre après T-478. */
    private static CapturesDuBanc.Capture copiesInstanciees;
    /** Les poses des copies à cette image : place, puis rotation, telles que le client les tient. */
    private static List<double[]> posesInstanciees = List.of();
    /** Les poses des copies au dernier changement, et son tick. */
    private static List<double[]> posesSuivies = List.of();
    private static long posesDepuis;
    private static final int TICKS_IMMOBILES = 20;
    private static int seuilInstancing;

    /** Le chemin indirect de la configuration, l'image des copies par lui et ses appels (T-907). */
    private static boolean indirectInitial;
    private static boolean indirectTeste;
    private static CapturesDuBanc.Capture copiesIndirectes;
    private static int appelsIndirects;
    private static int cubePrecedent;

    /** ADR-151 D9 : la charnière, le fond sans elle, et ses poses au serveur à la capture. */
    private static AxionEntity charniere;

    /** ADR-157 D2 : une seconde charnière, derrière la caméra. */
    private static AxionEntity charniereDerriere;

    /** ADR-158 D3 : le siège, derrière la caméra, son passager, et la position du passager au serveur. */
    private static AxionEntity siege;

    // ADR-178 D3 : le plateau en mouvement et le joueur debout dessus.
    private static AxionEntity plateau;
    private static volatile boolean plateauLance;
    private static double[] porteAvant;
    private static double[] plateauAvant;
    private static Entity passager;
    private static boolean passagerAssis;
    private static Vec3 passagerServeur;

    /**
     * T-365 : le véhicule d'essai, l'angle que le rendu a intégré pour chacune de ses roues sur la mesure, déroulé,
     * l'angle et la pose de l'image précédente, et la distance que le client a dessinée.
     */
    private static AxionEntity vehiculeEssai;
    private static boolean conducteurAssis;

    /** ADR-163 D3 : le panneau piloté, et ses captures allumé, éteint, teinté, caché. */
    private static AxionEntity panneauPilote;
    private static CapturesDuBanc.Capture apparenceAllume;
    private static CapturesDuBanc.Capture apparenceEteint;
    private static CapturesDuBanc.Capture apparenceTeint;
    private static CapturesDuBanc.Capture apparenceCache;
    /** ADR-192 D3 : le panneau, la chaîne de qualité menée jusqu'à ses détails, puis rendue. */
    private static CapturesDuBanc.Capture apparenceSansDetails;
    private static CapturesDuBanc.Capture apparenceDetailsRendus;
    private static int cransAuxDetails;

    /** ADR-190 D2 : ce que le canal de test a reçu du panneau allumé puis éteint, et ses appels à son retrait. */
    private static dev.axion.api.content.ChannelOutput canalAllume;
    private static dev.axion.api.content.ChannelOutput canalEteint;
    private static double canalDistance;
    private static int canalAuRetrait;
    /** ADR-190 D3 : la plaque lue chez le client, ce que sa lecture seule a refusé, et sa disparition. */
    private static String plaqueLue;
    private static boolean plaqueEnLectureSeule;
    private static boolean plaqueRetiree;
    private static double[] angleRoues = new double[0];
    private static double[] angleVu;
    private static Vec3 poseVue;
    private static double distanceVue;

    /** ADR-158 D5 : la sortie attendue du joueur, et sa pose d'avant, à lui rendre. */
    private static Vec3 sortieAttendue;
    /** Le plus près de cette sortie que le client du joueur descendu soit passé, à l'horizontale. */
    private static double sortieLaPlusProche;
    private static Vec3 joueurAvant;
    private static float lacetAvant;
    private static float tangageAvant;
    private static CapturesDuBanc.Capture fondCharniere;
    private static PosesCharniere posesCharniere;

    /** ADR-155, tranche 5 : le bras skinné, le fond sans lui, sa capture en TBO, et ses copies (T-542). */
    private static AxionEntity bras;
    private static CapturesDuBanc.Capture fondBras;
    private static CapturesDuBanc.Capture brasTbo;
    /** La tôle, le fond sans elle, et ses silhouettes intacte puis cabossée. */
    private static AxionEntity tole;
    private static int assembliesAvantTole;
    private static CapturesDuBanc.Capture fondTole;
    private static CapturesDuBanc.Masque toleIntacte;
    private static CapturesDuBanc.Masque toleCabossee;
    private static CapturesDuBanc.Capture toleCabosseeImage;
    /** Ce que chaque overlay du dommage a montré, et combien ont montré quelque chose. */
    private static final StringBuilder overlaysDuDommage = new StringBuilder();
    private static int overlaysDuDommageVus;
    private static CapturesDuBanc.Masque tolePliee;
    private static QualityForceResult priseDeMod;
    private static final List<AxionEntity> brasCopies = new ArrayList<>();
    private static long plafonnesAvant;
    /** R-742 : les sommets que skinne un bras sur le CPU, et les bras laissés au repos avant de plier les copies. */
    private static long sommetsParBras;
    private static long plafonnesVanillaAvant;
    /** ADR-155, tranche 6b : le bras plié, capturé sans overlay, pour juger les overlays de l'animation. */
    private static CapturesDuBanc.Capture brasPlie;
    private static int assembliesAvantBras;

    /** ADR-155 : la glissière, et le fond sans elle, puis au repos, puis le coulisseau poussé. */
    private static AxionEntity glissiere;

    /** ADR-157 D1 : une seconde glissière, derrière la caméra, qui joue le même clip. */
    private static AxionEntity glissiereDerriere;
    private static CapturesDuBanc.Capture fondGlissiere;
    private static CapturesDuBanc.Capture reposGlissiere;
    private static CapturesDuBanc.Capture animeeGlissiere;

    private static CapturesDuBanc.Capture avec;
    private static CapturesDuBanc.Capture sans;
    private static AxionRenderPass.FrameStats passesAvec;
    private static CapturesDuBanc.Capture fond;
    private static CapturesDuBanc.Capture droit;
    private static Vue vueDroit;
    private static CapturesDuBanc.Capture tourne;
    private static Vue vueTourne;
    private static CapturesDuBanc.Capture minuit;

    private static CompletableFuture<Void> rechargement;
    private static AxionEntity panneauRelief;
    /** ADR-204 D10 : le bras que son contrôleur tient, sous l'overlay {@code forces}. */
    private static AxionEntity brasTenu;

    /** ADR-204 D10 : un propulseur qui pousse à demi en permanence, sous le même overlay. */
    private static AxionEntity propulseurFixe;

    /** ADR-178 D6 : le bras sous le joueur du client, son pilier, et ce que la fenêtre de mesure en a relevé. */
    private static AxionEntity brasPorte;

    private static net.minecraft.core.BlockPos piedDuBras;
    private static double reposDuBras;
    private static double angleMin;
    private static double angleMax;
    private static double ecartAuClient;
    private static int nonPorte;
    private static long refusAvant;
    private static AxionEntity panneauPlat;
    private static AxionEntity panneauRouge;
    private static AxionEntity panneauBleu;
    private static AxionEntity modeleRessource;
    private static double[] boisAvant;
    private static double[] boisAvecPack;
    private static AxionEntity modeleDuPack;
    /**
     * T-713f : l'assembly au modèle absent chez le client, la frame d'avant sa pose, et ce que le serveur en
     * a relevé sur son thread — liée, état simulé rapporté, definition dans son NBT.
     */
    private static AxionEntity modeleAbsent;
    private static AxionRenderPass.FrameStats avantModeleAbsent;
    private static boolean modeleAbsentLie;
    private static boolean modeleAbsentSimule;
    private static boolean modeleAbsentPersiste;
    /** T-410 : l'assembly lâchée en l'air, son identifiant réseau, et ses hauteurs relevées. */
    private static AxionEntity chute;
    private static int chuteId;
    private static double chuteClientDepart;
    private static double chuteServeur;
    private static int chuteTickDepart;
    private static int chuteTickFin;
    /**
     * ADR-150 D7 : la pose rendue de l'assembly lâchée, à chaque frame de sa chute — l'heure à laquelle la pose est datée
     * (celle de l'horloge de rendu), en nanosecondes, hauteur, mode de l'interpolation de 21.7 ({@code -1} : aucun, avant le
     * premier snapshot), et début de la frame relevé par le banc. La vitesse se mesure avec la première : une pause entre
     * les deux relevés, sur une machine lente, faisait passer 52 ms de chute pour 9,7 ms (CI du 2026-11-25).
     */
    private static final List<double[]> chuteRendue = new ArrayList<>();
    private static double[] duPackAvant;
    private static double[] duPackAvecPack;
    private static boolean packDisponible;
    private static int demarragesAvantRechargement;
    /** Démarrages de backend à l'installation du journal : ceux qui suivent y laissent leur entrée. */
    private static int demarragesALInstallation;
    private static List<String> sortieDuStatut;

    /**
     * T-904 : une série de frames — l'intervalle entre deux débuts de frame, et le temps que les
     * variantes à la demande du natif ont pris au render thread pendant la frame. Pour dire ce qui
     * remplit une frame lente, hors verdict : le temps des passes d'AXION, et le temps et le nombre
     * des collectes de la JVM pendant la frame.
     */
    private static final class SerieT904 {
        final List<Long> intervalles = new ArrayList<>();
        final List<Long> variantes = new ArrayList<>();
        final List<Long> passes = new ArrayList<>();
        final List<Long> collectesNanos = new ArrayList<>();
        final List<Long> collectes = new ArrayList<>();
    }

    /** Temps cumulé des collectes de la JVM au début de la frame précédente, en millisecondes. */
    private static long collecteMsPrecedente;

    /** Nombre cumulé des collectes de la JVM au début de la frame précédente. */
    private static long collectesPrecedentes;

    /** {@return le temps cumulé des collectes de la JVM, en millisecondes, et leur nombre} */
    private static long[] collectesDeLaJvm() {
        long temps = 0;
        long nombre = 0;
        for (java.lang.management.GarbageCollectorMXBean collecteur
                : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            temps += Math.max(0, collecteur.getCollectionTime());
            nombre += Math.max(0, collecteur.getCollectionCount());
        }
        return new long[] {temps, nombre};
    }

    /** La série relevée, ou {@code null} : aucune. */
    private static SerieT904 serieT904;
    private static long debutDeFramePrecedent;
    private static SerieT904 temoinT904;
    private static SerieT904 compileeT904;
    private static SerieT904 relueT904;
    private static SerieT904 serielleT904;

    /** Pack coupé (ADR-129) : le cube en natif, avec et sans les passes d'AXION, et ce que le choix a dit. */
    private static CapturesDuBanc.Capture packCoupeAvec;
    private static CapturesDuBanc.Capture packCoupeSans;
    private static Vue vuePackCoupe;
    private static BackendSelection.Kind backendPackCoupe;
    private static String raisonPackCoupe;
    private static int objetsPackCoupe;
    private static boolean packCoupeEnUsage;
    private static int demarrages;
    private static int fermetures;
    /** Objets GL du natif à chaque retour sur lui, puis à chaque passage en vanilla. */
    private static final List<Integer> objetsNatif = new ArrayList<>();
    private static final List<Integer> objetsVanilla = new ArrayList<>();
    /** Textures d'AXION vivantes, relevées à chaque passage sur le natif puis sur vanilla (T-481). */
    private static final List<Integer> texturesNatif = new ArrayList<>();
    private static final List<Integer> texturesVanilla = new ArrayList<>();
    private static CapturesDuBanc.Capture silhouetteNatif;
    private static CapturesDuBanc.Capture silhouetteVanilla;
    private static AxionRenderPass.FrameStats passesNatif;
    private static byte[] etatAvant;
    private static byte[] etatApres;
    private static volatile int assembliesComparees;
    private static AxionRenderPass.ShaderStats statsDemarrage;
    private static AxionRenderPass.ShaderStats statsRelecture;
    private static AxionRenderPass.ShaderStats statsRecompile;
    private static int fichiersCorrompus;
    private static int provoqueesAvant;

    private static boolean compter;
    private static long erreursFrames;
    private static long framesComptees;
    private static long erreursSansAxion;
    private static long erreursPassesAvant;
    private static long erreursAvantPassesAvant;

    private BancDeRendu() {}

    /**
     * Début de frame : la caméra reste là où le scénario la veut, quoi que fasse la souris. Fin de
     * frame : l'étape courante est jouée, l'image de la frame étant complète.
     *
     * @param event frame du client
     */
    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (!ACTIF || fini) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.START) {
            // T-904 : l'intervalle couvre la frame qui vient de finir, et le temps des variantes est
            // celui qu'elle a pris.
            long maintenant = System.nanoTime();
            // Relevées à chaque frame : la première d'une série ne compte que ses propres collectes.
            long[] jvm = collectesDeLaJvm();
            if (serieT904 != null && debutDeFramePrecedent != 0) {
                serieT904.intervalles.add(maintenant - debutDeFramePrecedent);
                serieT904.variantes.add(AxionRenderPass.nativeShaderPollNanos());
                serieT904.passes.add(AxionRenderPass.framePrepNanos());
                serieT904.collectesNanos.add((jvm[0] - collecteMsPrecedente) * 1_000_000L);
                serieT904.collectes.add(jvm[1] - collectesPrecedentes);
            }
            collecteMsPrecedente = jvm[0];
            collectesPrecedentes = jvm[1];
            debutDeFramePrecedent = maintenant;
            fixerLaCamera(minecraft);
            return;
        }
        if (dansUneEtape) {
            return;
        }
        dansUneEtape = true;
        try {
            jouerLaFrame(minecraft);
        } finally {
            dansUneEtape = false;
        }
    }

    private static void jouerLaFrame(Minecraft minecraft) {
        if (SCENARIO.isEmpty()) {
            debut = System.currentTimeMillis();
            debutEtape = System.nanoTime();
            journal = JournalDuBanc.installer();
            demarragesALInstallation = AxionRenderPass.backendStarts();
            scenario();
        }
        if (compter) {
            erreursFrames += viderErreursGl();
            framesComptees++;
        }
        Etape etape = SCENARIO.get(courante);
        try {
            if (System.currentTimeMillis() - debut > DUREE_MAX_MS) {
                throw new IllegalStateException("le banc a dépassé " + DUREE_MAX_MS / 60_000 + " min");
            }
            framesDansLEtape++;
            if (etape.pas().jouer(minecraft)) {
                LOGGER.info("AXION banc de rendu : « {} » fait", etape.nom());
                courante++;
                framesDansLEtape = 0;
                debutEtape = System.nanoTime();
                if (courante == SCENARIO.size()) {
                    terminer(minecraft, null);
                }
            }
        } catch (RuntimeException echec) {
            LOGGER.error("AXION banc de rendu : échec à l'étape « {} »", etape.nom(), echec);
            terminer(minecraft, "étape « " + etape.nom() + " » : " + echec);
        }
    }

    /**
     * Compte les ticks du client : la stabilité d'une scène se mesure à cette horloge.
     *
     * @param event tick du client
     */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            ticks++;
            Minecraft minecraft = Minecraft.getInstance();
            // Garde-fou : le banc ne se joue jamais en pause. Un écran de pause ouvert sur un monde chargé
            // — focus perdu, touche Échap — est refermé aussitôt.
            if (!fini && minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            ClientLevel level = minecraft.level;
            if (level != null) {
                for (Entity entity : level.entitiesForRendering()) {
                    if (entity instanceof AxionEntity assembly && DERRIERE.contains(assembly.definitionId())) {
                        assembly.noCulling = true;
                    }
                }
            }
        }
    }

    /**
     * Relève les matrices de la frame, pour projeter ce qu'on attend à l'écran (T-474).
     *
     * @param event étape du rendu du niveau
     */
    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (ACTIF && !fini && event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            derniereVue = new Vue(
                    new Matrix4f(event.getProjectionMatrix()),
                    new Matrix4f(event.getPoseStack().last().pose()),
                    event.getCamera().getPosition());
        }
    }

    private static void scenario() {
        jusqua("le jeu prêt", 600, mc -> mc.getOverlay() == null && mc.level == null && mc.screen != null);
        une("créer le monde", BancDeRendu::creerLeMonde);
        jusqua("le monde chargé", 600, mc -> mc.level != null && mc.player != null
                && mc.getSingleplayerServer() != null && mc.screen == null);
        une("figer les réglages", BancDeRendu::reglerLesOptions);
        if (MESURE) {
            MesureDeLaDeformation.scenario(RAPPORT);
            une("juger le backend", mc -> jugerBackend());
            une("juger le journal", mc -> jugerT473());
            return;
        }
        serveur("mettre en place la scène", BancDeRendu::mettreEnPlace);
        une("regarder au nord", mc -> viser(180f, 15f));
        jusqua("la scène prête", 600, BancDeRendu::scenePrete);
        une("juger le backend", mc -> jugerBackend());
        if (SHADERS) {
            une("juger T-490", mc -> jugerT490());
        }
        if (NATIF) {
            // T-512 : la variante CUTOUT, que les surfaces découpées du décor demandent, se compile à la
            // demande ; la base dessine en attendant. Le cache est neuf : rien n'en est relu.
            jusqua("la variante CUTOUT prête", 120, mc -> {
                AxionRenderPass.ShaderStats stats = AxionRenderPass.nativeShaderStats();
                return stats != null && stats.cutoutReady();
            });
            une("juger T-512", mc -> jugerT512(AxionRenderPass.nativeShaderStats()));
        }

        // T-550, amendement A1 d'ADR-121 : les sept overlays allumés sur la scène posée — un cube
        // au sol, ses tuiles —, la géométrie de chacun reçue du natif et dessinée. Une erreur au
        // dessin éteint les overlays et se journalise : le verdict « erreurs AXION » la voit.
        // ADR-212 D8 : l'overlay trajectory trace le couloir des véhicules pilotés ; sans véhicule ici, un mod le demande
        // par l'API (CAP-97) pour le cube posé derrière la caméra.
        serveur("demander le chargement d'une trajectoire", s -> demanderTrajectoire(s, true));
        une("allumer les overlays de debug", mc -> AxionRenderPass.setAllOverlays(true));
        // Le client lit le plan tous les dix ticks, et le serveur ne le publie qu'après une première lecture.
        pendant("le plan de la trajectoire", 30);
        stabiliser("les overlays de debug");
        une("juger les overlays de debug", mc -> jugerOverlays());
        une("éteindre les overlays de debug", mc -> AxionRenderPass.setAllOverlays(false));
        serveur("rendre la trajectoire", s -> demanderTrajectoire(s, false));
        stabiliser("la scène vanilla");

        // T-470 : la même scène, avec puis sans les passes d'AXION, puis de nouveau avec.
        une("capturer avec AXION", mc -> {
            avec = capturer(mc, "t470_avec.png");
            passesAvec = AxionRenderPass.lastFrame();
        });
        une("couper AXION", mc -> AxionRenderPass.setPassesEnabled(false));
        frames(3);
        une("capturer sans AXION", mc -> sans = capturer(mc, "t470_sans.png"));
        une("rétablir AXION", mc -> AxionRenderPass.setPassesEnabled(true));
        frames(3);
        une("juger T-470", mc -> jugerT470(capturer(mc, "t470_encore.png")));

        // T-474 : un cube devant la caméra, droit puis tourné, de jour puis de nuit.
        une("regarder à l'ouest", mc -> viser(90f, 20f));
        stabiliser("la vue à l'ouest");
        une("capturer le fond", mc -> fond = capturer(mc, "t474_fond.png"));
        serveur("poser le cube droit", s -> cube = AssembliesDeTest.poser(s.overworld(), CUBE, positionCube(), IDENTITE));
        jusqua("le cube droit rendu", 120, mc -> rendu(mc, DERRIERE.size() + 1, cube.getId()));
        stabiliser("le cube droit");
        une("capturer le cube droit", mc -> {
            droit = capturer(mc, "t474_droit.png");
            vueDroit = derniereVue;
        });
        serveur("tourner le cube d'un huitième de tour", s -> {
            cubePrecedent = cube.getId();
            cube.discard();
            cube = AssembliesDeTest.poser(s.overworld(), CUBE, positionCube(), HUITIEME_DE_TOUR);
        });
        jusqua("le cube tourné rendu", 120, mc -> mc.level.getEntity(cubePrecedent) == null
                && rendu(mc, DERRIERE.size() + 1, cube.getId()));
        stabiliser("le cube tourné");
        une("capturer le cube tourné", mc -> {
            tourne = capturer(mc, "t474_tourne.png");
            vueTourne = derniereVue;
        });
        serveur("passer à minuit", s -> commandes(s, "time set 18000"));
        jusqua("la nuit tombée", 60, mc -> mc.level.getDayTime() % 24_000L == 18_000L);
        stabiliser("la nuit");
        une("capturer de nuit", mc -> minuit = capturer(mc, "t474_minuit.png"));
        serveur("revenir à midi", s -> commandes(s, "time set 6000"));
        jusqua("le jour revenu", 60, mc -> mc.level.getDayTime() % 24_000L == 6_000L);
        une(SHADERS ? "juger T-480" : "juger T-474", mc -> {
            if (SHADERS) {
                jugerT480();
            } else {
                jugerT474();
            }
        });

        // ADR-151 D9 : une charnière à racine statique, à l'écart du cube, b pendu à la butée d'un
        // demi-radian. Chaque corps se dessine à sa pose : la silhouette est celle des deux cubes aux poses
        // du serveur, et non celle de l'asset au repos, b à l'horizontale.
        if (!SHADERS) {
            // R-612 : le joueur du banc est spectateur et n'observe pas ; sans observateur à portée, la
            // gestion d'activité endormirait la charnière, racine fixe comprise (ADR-153 D4). Déclaré avant
            // le fond : les assemblies qu'il réveille aussi s'y posent, et n'entrent pas dans la silhouette.
            serveur("observer la charnière", s -> ObservateursDeTest.declarer(s.overworld(), positionCharniere()));
            // Le retour à midi de T-474 éclaire encore le terrain : le fond attend une image stable.
            stabiliser("le fond de la charnière");
            une("capturer le fond de la charnière", mc -> fondCharniere = capturer(mc, "d9_fond.png"));
            serveur("poser la charnière", s -> charniere = AssembliesDeTest.poser(
                    s.overworld(), CHARNIERE, positionCharniere(), QUART_DE_TOUR_A_DROITE));
            jusqua("b à la butée et dessiné", 60, mc -> rendu(mc, DERRIERE.size() + 2, charniere.getId())
                    && aLaButee() && corpsDessines(mc));
            stabiliser("la charnière");
            serveur("relever les poses de la charnière", s -> posesCharniere = PosesCharniere.de(charniere));
            une("juger ADR-151 D9", mc -> jugerD9(capturer(mc, "d9_charniere.png"), derniereVue));
            // ADR-151 D7 : joints et limits, que la scène des overlays de debug, sans joint, ne trace pas.
            une("allumer les overlays sur la charnière", mc -> AxionRenderPass.setAllOverlays(true));
            stabiliser("les overlays de la charnière");
            une("juger ADR-151 D7", mc -> jugerD7());
            une("éteindre les overlays de la charnière", mc -> AxionRenderPass.setAllOverlays(false));
            // ADR-157 D2 : une assembly à plusieurs corps se culle par la sphère que Java unit, chaque corps à sa
            // pose. Derrière la caméra, la seconde charnière est écartée ; devant, la première reste retenue.
            // Au bout de la rangée de DERRIERE, au sud-est : hors de vue au nord comme à l'ouest.
            serveur("poser une charnière derrière la caméra", s -> charniereDerriere = AssembliesDeTest.poser(
                    s.overworld(), CHARNIERE, new Vec3(1.5 + 2 * DERRIERE.size(), surface + 1.25, 6.5), IDENTITE));
            jusqua("ses corps connus du client", 120,
                    mc -> mc.level.getEntity(charniereDerriere.getId()) instanceof AxionEntity auClient
                            && !auClient.renderPose(0f).bodies().isEmpty());
            une("allumer culling sur les charnières",
                    mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.CULLING, true));
            pendant("relever les décisions des charnières", 20);
            une("juger ADR-157 D2", BancDeRendu::jugerCullingArticule);
            une("éteindre culling sur les charnières",
                    mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.CULLING, false));
            serveur("retirer la charnière de derrière", s -> charniereDerriere.discard());
            serveur("retirer la charnière", s -> charniere.discard());
            jusqua("la charnière retirée", 30, mc -> mc.level.getEntity(charniere.getId()) == null);
            // ADR-158 D3 : le client place lui-même ses passagers, d'après la table des sièges synchronisée et ses
            // propres poses de corps. Un cochon assis au serveur doit être chez le client au même endroit. Hors de
            // vue, au bout de la rangée de DERRIERE.
            serveur("poser le siège et son passager", s -> {
                // La caisse fait cinq blocs de large : posée au bout de la rangée, son cube gauche naissait dans la dernière
                // assembly de DERRIERE, et elle reposait penchée d'une façon qui changeait d'une exécution à l'autre —
                // la sortie de D5 tombait alors sur elle, et le joueur y glissait de quelques centimètres.
                Vec3 ou = new Vec3(1.5 + 2 * DERRIERE.size() + 3, surface + 0.25, 6.5);
                ObservateursDeTest.declarer(s.overworld(), ou);
                siege = AssembliesDeTest.poser(s.overworld(), SIEGE, ou, IDENTITE);
                passager = net.minecraft.world.entity.EntityType.PIG.create(s.overworld());
                passager.moveTo(ou.x, ou.y + 2.0, ou.z, 0f, 0f);
                ((net.minecraft.world.entity.Mob) passager).setNoAi(true);
                s.overworld().addFreshEntity(passager);
            });
            jusqua("le siège simulé", 60, mc -> siege.hasPhysicalBounds());
            serveur("asseoir le passager", s -> passagerAssis = siege.sit(passager, 0));
            jusqua("le passager assis chez le client", 60,
                    mc -> passagerChezLeClient(mc) == 0);
            pendant("le siège au repos", 40);
            serveur("relever le passager au serveur", s -> passagerServeur = passager.position());
            une("juger ADR-158 D3", BancDeRendu::jugerSiegeClient);
            // ADR-158 D5 : le vrai joueur s'assoit, et descend au sneak : c'est son client qui tient sa position,
            // et elle doit être la sortie que le serveur a choisie.
            serveur("asseoir le joueur du banc", s -> {
                passager.discard();
                net.minecraft.server.level.ServerPlayer joueur = s.getPlayerList().getPlayers().get(0);
                joueurAvant = joueur.position();
                lacetAvant = joueur.getYRot();
                tangageAvant = joueur.getXRot();
                joueur.setGameMode(GameType.CREATIVE);
                dev.axion.seat.SeatPlacement.Pose pose = siege.seatPose(1);
                sortieAttendue = new Vec3(pose.x(), pose.y(), pose.z() + 1.5);
                sortieLaPlusProche = Double.POSITIVE_INFINITY;
                passagerAssis = siege.sit(joueur, 1);
            });
            jusqua("le joueur assis chez le client", 60, mc -> mc.player.getVehicle() instanceof AxionEntity);
            // ADR-177 D1, D2 : l'overlay seats trace l'occupant de ce siège ; le mannequin du dépôt est le modèle du jeu, et le
            // joueur assis y est où le mannequin assis met ses pieds.
            une("allumer l'overlay seats", mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.SEATS, true));
            stabiliser("l'overlay seats");
            une("juger ADR-177 D1", BancDeRendu::jugerOverlaySieges);
            une("éteindre l'overlay seats", mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.SEATS, false));
            une("juger ADR-177 D2", BancDeRendu::jugerMannequin);
            une("presser sneak", mc -> mc.options.keyShift.setDown(true));
            jusqua("le joueur descendu chez le client", 60, mc -> mc.player.getVehicle() == null);
            une("relâcher sneak", mc -> mc.options.keyShift.setDown(false));
            pendant("le joueur posé", 20, mc -> sortieLaPlusProche = Math.min(sortieLaPlusProche,
                    ecartALaSortie(mc.player.getX(), mc.player.getZ())));
            une("juger ADR-158 D5", BancDeRendu::jugerSortieClient);
            // ADR-158 D4 : le client envoie ses entrées, au volant ; le serveur les reçoit.
            serveur("mettre le joueur au volant", s -> passagerAssis =
                    siege.reseat(s.getPlayerList().getPlayers().get(0), "conducteur"));
            jusqua("le joueur au volant chez le client", 60, mc -> mc.player.getVehicle() instanceof AxionEntity);
            une("presser l'avant", mc -> mc.options.keyUp.setDown(true));
            jusqua("les entrées reçues au serveur", 30, mc -> siege.seatInput(0).throttle() > 0f);
            une("juger ADR-158 D4", mc -> RAPPORT.noter("ADR-158 D4", passagerAssis && siege.seatInput(0).throttle() == 1f,
                    String.format(Locale.ROOT, "au volant, la touche avant du vrai client donne au serveur un accélérateur de %.2f",
                            siege.seatInput(0).throttle())));
            une("relâcher l'avant", mc -> mc.options.keyUp.setDown(false));
            // ADR-177 D1 : ce qu'un siège réglé fait au dessin de son occupant et à sa caméra, chez le client.
            serveur("poser la caisse aux sièges réglés", s -> {
                s.getPlayerList().getPlayers().get(0).stopRiding();
                Vec3 ou = new Vec3(1.5 + 2 * DERRIERE.size() + 12, surface + 0.25, 6.5);
                ObservateursDeTest.declarer(s.overworld(), ou);
                siegeRegle = AssembliesDeTest.poser(s.overworld(), SIEGE_OCCUPANT, ou, IDENTITE);
            });
            jusqua("la caisse réglée simulée", 60, mc -> siegeRegle.hasPhysicalBounds()
                    && mc.level.getEntity(siegeRegle.getId()) instanceof AxionEntity && mc.player.getVehicle() == null);
            pendant("la caisse réglée au repos", 40);
            une("relever le dessin après AXION", mc -> ecouterApresAxion());
            for (int place : new int[] {1, 0}) {
                serveur("asseoir au siège réglé " + place, s -> passagerAssis =
                        siegeRegle.sit(s.getPlayerList().getPlayers().get(0), place));
                jusqua("assis au siège réglé " + place, 60, mc -> mc.player.getVehicle() instanceof AxionEntity v
                        && v.getId() == siegeRegle.getId() && v.seatOf(mc.player) == place);
                // Sans vue déclarée, la caisse a les vues par défaut, cockpit puis poursuite (ADR-170) : F5, comme un joueur.
                une("F5 : se voir de dos", mc -> net.minecraft.client.KeyMapping.click(mc.options.keyTogglePerspective.getKey()));
                jusqua("la poursuite au siège réglé " + place, 30, mc -> !mc.options.getCameraType().isFirstPerson());
                pendant("le dessin de l'occupant " + place, 40);
                une("relever le dessin " + place, mc -> {
                    occupantAvant = null;
                    occupantApres = null;
                    occupantAssis = null;
                    releveOccupant = true;
                });
                pendant("des images de l'occupant " + place, 40);
                une("juger le dessin " + place, mc -> releverDessin(mc, place));
                une("F5 : revenir au cockpit", mc -> net.minecraft.client.KeyMapping.click(mc.options.keyTogglePerspective.getKey()));
                jusqua("le cockpit au siège réglé " + place, 30, mc -> mc.options.getCameraType().isFirstPerson());
            }
            pendant("l'œil de l'occupant", 20);
            une("juger ADR-177 D1, rendu", BancDeRendu::jugerOccupantRendu);
            serveur("retirer la caisse réglée", s -> {
                s.getPlayerList().getPlayers().get(0).stopRiding();
                siegeRegle.discard();
            });
            jusqua("descendu de la caisse réglée", 60, mc -> mc.player.getVehicle() == null);
            // ADR-178 D3, D4 : le joueur, debout sur une assembly qui tombe et glisse, y garde sa place — en créatif (le
            // transport du client) puis en survie (le serveur le porte aussi : ni renvoyé en arrière, ni compté volant). Haut
            // au-dessus de tout, hors de vue : la caisse n'a rien à heurter avant la fin de la mesure.
            for (GameType mode : new GameType[] {GameType.CREATIVE, GameType.SURVIVAL}) {
                String critere = mode == GameType.CREATIVE ? "ADR-178 D3" : "ADR-178 D4";
                serveur("poser le plateau (" + critere + ")", s -> {
                    Vec3 ou = new Vec3(1.5 + 2 * DERRIERE.size(), surface + 40.0, 26.5);
                    ObservateursDeTest.declarer(s.overworld(), ou);
                    plateau = AssembliesDeTest.poser(s.overworld(), SIEGE, ou, IDENTITE);
                });
                jusqua("le plateau simulé (" + critere + ")", 60, mc -> plateau.hasPhysicalBounds()
                        && mc.level.getEntity(plateau.getId()) instanceof AxionEntity auClient
                        && auClient.collisionPoses() != null);
                serveur("poser le joueur sur le plateau (" + critere + ")", s -> {
                    net.minecraft.server.level.ServerPlayer joueur = s.getPlayerList().getPlayers().get(0);
                    joueur.stopRiding();
                    joueur.setGameMode(mode);
                    joueur.getAbilities().flying = false;
                    joueur.onUpdateAbilities();
                    joueur.teleportTo(s.overworld(), plateau.getX(), plateau.getY() + 1.1, plateau.getZ(), 0f, 0f);
                });
                jusqua("le joueur porté chez le client (" + critere + ")", 30,
                        mc -> dev.axion.forge.CarrySupports.of(mc.player) != null
                                && dev.axion.forge.CarrySupports.of(mc.player).local() != null);
                serveur("lancer le plateau de côté (" + critere + ")", s -> {
                    plateauLance = false;
                    RuntimeAccess.get().addCommandProvider(BancDeRendu::lancerLePlateau);
                });
                pendant("le plateau parti (" + critere + ")", 4);
                une("allumer l'overlay supports (" + critere + ")",
                        mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.SUPPORTS, true));
                une("relever la place du joueur (" + critere + ")", mc -> releverPorte(mc, null));
                pendant("le plateau en mouvement (" + critere + ")", 12);
                une("juger " + critere, mc -> releverPorte(mc, critere));
                une("éteindre l'overlay supports (" + critere + ")",
                        mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.SUPPORTS, false));
                serveur("sortir le joueur et retirer le plateau (" + critere + ")", s -> {
                    net.minecraft.server.level.ServerPlayer joueur = s.getPlayerList().getPlayers().get(0);
                    joueur.setGameMode(GameType.SPECTATOR);
                    plateau.discard();
                });
                pendant("le plateau retiré (" + critere + ")", 5);
            }
            // ADR-178 D6, seconde précision du 2026-12-13 : le joueur du client, en survie, debout sur le bras tenu, l'abaisse et
            // le bras se pose sous lui ; son client le voit porté, sa place n'est pas refusée, et ce qu'il dessine rejoint le
            // serveur. Sur un pilier de deux blocs, hors de vue, retiré ensuite.
            serveur("poser le bras tenu sur son pilier (ADR-178 D6)", s -> {
                piedDuBras = net.minecraft.core.BlockPos.containing(1.5 + 2 * DERRIERE.size(), surface, 34.5);
                s.overworld().setBlockAndUpdate(piedDuBras, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
                s.overworld().setBlockAndUpdate(piedDuBras.above(),
                        net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
                Vec3 ou = new Vec3(piedDuBras.getX() + 0.5, surface + 2.5, piedDuBras.getZ() + 0.5);
                ObservateursDeTest.declarer(s.overworld(), ou);
                brasPorte = AssembliesDeTest.poser(s.overworld(), "axion:test/bras_tenu", ou, IDENTITE);
            });
            // Au repos, comme le GameTest : à l'horizontale et immobile — l'angle de repos est la référence de k·Δθ.
            jusqua("le bras tenu à l'horizontale (ADR-178 D6)", 60, mc -> brasPorte.secondaryBodies().size() == 1
                    && Math.abs(angleDuBras()) < 0.03
                    && Math.abs(brasPorte.sources().applyAsDouble("joint.gond.velocity")) < 0.05
                    && mc.level.getEntity(brasPorte.getId()) instanceof AxionEntity);
            // Passé l'horizontale, il finit de se poser : le premier relevé au banc le trouvait encore à +0,007 rad.
            pendant("le bras tenu au repos (ADR-178 D6)", 40);
            serveur("poser le joueur sur le bras (ADR-178 D6)", s -> {
                reposDuBras = angleDuBras();
                AxionEntity.BodyPose b = brasPorte.secondaryBodies().get(0);
                net.minecraft.server.level.ServerPlayer joueur = s.getPlayerList().getPlayers().get(0);
                joueur.stopRiding();
                joueur.setGameMode(GameType.SURVIVAL);
                joueur.getAbilities().flying = false;
                joueur.onUpdateAbilities();
                joueur.teleportTo(s.overworld(), b.x() - 0.15, b.y() + 1.1, b.z(), 0f, 0f);
            });
            jusqua("le joueur porté par le bras chez le client (ADR-178 D6)", 30, mc -> {
                dev.axion.forge.CarrySupports.Support support = dev.axion.forge.CarrySupports.of(mc.player);
                return support != null && support.assembly().getId() == brasPorte.getId() && support.body() == 1
                        && support.local() != null;
            });
            une("relever les places refusées (ADR-178 D6)", mc -> refusAvant = ServerCarry.refusedPlaces());
            pendant("le bras sous le joueur (ADR-178 D6)", 120);
            une("ouvrir la fenêtre du bras (ADR-178 D6)", mc -> {
                angleMin = Double.MAX_VALUE;
                angleMax = -Double.MAX_VALUE;
                ecartAuClient = 0.0;
                nonPorte = 0;
            });
            pendant("la fenêtre du bras (ADR-178 D6)", 20, BancDeRendu::releverBras);
            une("juger ADR-178 D6 (bras)", BancDeRendu::jugerBrasPorte);
            serveur("sortir le joueur et retirer le bras (ADR-178 D6)", s -> {
                net.minecraft.server.level.ServerPlayer joueur = s.getPlayerList().getPlayers().get(0);
                joueur.setGameMode(GameType.SPECTATOR);
                brasPorte.discard();
                s.overworld().removeBlock(piedDuBras.above(), false);
                s.overworld().removeBlock(piedDuBras, false);
            });
            pendant("le bras retiré (ADR-178 D6)", 5);
            serveur("rendre le joueur du banc à sa place", s -> {
                net.minecraft.server.level.ServerPlayer joueur = s.getPlayerList().getPlayers().get(0);
                joueur.stopRiding();
                joueur.setGameMode(GameType.SPECTATOR);
                joueur.teleportTo(s.overworld(), joueurAvant.x, joueurAvant.y, joueurAvant.z, lacetAvant, tangageAvant);
            });
            pendant("le joueur revenu", 20);
            serveur("retirer le siège", s -> {
                passager.discard();
                siege.discard();
            });
            jusqua("le siège retiré", 30, mc -> mc.level.getEntity(siege.getId()) == null
                    && mc.level.getEntity(passager.getId()) == null);

            // T-365 (ADR-159 D9, ADR-163 D1) : la roue dessinée tourne d'autant que le véhicule avance. Le joueur du
            // banc prend le volant du véhicule d'essai, tourné vers +Z derrière la caméra ; il accélère, puis lâche
            // tout. Sur la roue libre, l'angle que le rendu intègre pour chaque roue, fois son rayon, doit valoir la
            // distance que le client dessine.
            serveur("poser le véhicule d'essai", s -> {
                Vec3 ou = new Vec3(1.5 + 2 * DERRIERE.size(), surface + 0.6, 12.5);
                ObservateursDeTest.declarer(s.overworld(), ou);
                vehiculeEssai = AssembliesDeTest.poser(s.overworld(), VEHICULE_ESSAI, ou, DEMI_TOUR);
            });
            jusqua("le véhicule d'essai simulé", 60, mc -> vehiculeEssai.hasPhysicalBounds());
            serveur("mettre le joueur au volant du véhicule d'essai", s -> {
                net.minecraft.server.level.ServerPlayer joueur = s.getPlayerList().getPlayers().get(0);
                joueurAvant = joueur.position();
                lacetAvant = joueur.getYRot();
                tangageAvant = joueur.getXRot();
                joueur.setGameMode(GameType.CREATIVE);
                conducteurAssis = vehiculeEssai.sit(joueur, 0);
            });
            jusqua("le joueur au volant du véhicule d'essai chez le client", 60,
                    mc -> mc.player.getVehicle() instanceof AxionEntity);
            une("accélérer", mc -> mc.options.keyUp.setDown(true));
            pendant("l'élan", 30);
            une("lâcher l'accélérateur", mc -> mc.options.keyUp.setDown(false));
            pendant("la roue libre installée", 10);
            pendant("la roue libre mesurée", 40, BancDeRendu::releverRoues);
            une("juger T-365", BancDeRendu::jugerT365);
            serveur("rendre le joueur du banc à sa place après T-365", s -> {
                net.minecraft.server.level.ServerPlayer joueur = s.getPlayerList().getPlayers().get(0);
                joueur.stopRiding();
                joueur.setGameMode(GameType.SPECTATOR);
                joueur.teleportTo(s.overworld(), joueurAvant.x, joueurAvant.y, joueurAvant.z, lacetAvant, tangageAvant);
            });
            pendant("le joueur revenu après T-365", 20);
            serveur("retirer le véhicule d'essai", s -> vehiculeEssai.discard());
            jusqua("le véhicule d'essai retiré", 30, mc -> mc.level.getEntity(vehiculeEssai.getId()) == null);
        }

        // Cartes de matériau (ADR-127 §5) : deux panneaux identiques face à la caméra, l'un avec
        // normal map et ORM, l'autre sans. En natif, sous le soleil de midi, le relief fait varier la
        // luminance de l'un bien plus que de l'autre ; en vanilla, qui ignore ces cartes (R-1513),
        // les deux se confondent. Ils sont retirés ensuite.
        serveur("poser les panneaux", s -> {
            panneauRelief = AssembliesDeTest.poser(s.overworld(), RELIEF, positionPanneau(Z_RELIEF), VERS_L_EST);
            panneauPlat = AssembliesDeTest.poser(s.overworld(), PLAT, positionPanneau(Z_PLAT), VERS_L_EST);
        });
        jusqua("les panneaux rendus", 120, mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 3
                && AxionRenderPass.lastFrame().withAsset() == DERRIERE.size() + 3);
        stabiliser("les panneaux");
        une("juger les cartes de matériau", mc -> jugerCartes(capturer(mc, "cartes.png"), derniereVue));
        // ADR-164 : les textures des panneaux viennent d'être téléversées ; chacune porte le filtrage anisotrope.
        une("juger ADR-164", mc -> jugerAnisotropie());
        serveur("retirer les panneaux", s -> {
            panneauRelief.discard();
            panneauPlat.discard();
        });
        jusqua("les panneaux retirés", 120, mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 1);

        // ADR-204 D10 : le bras que le contrôleur de test tient à l'horizontale, face à la caméra ; l'overlay forces
        // allumé dessine la flèche de son couple, de la couleur du mod qui l'a posé, nommée par lui.
        // Figé dès sa pose : posé sur l'herbe, le bras que son contrôleur pousse vers l'horizontale contre le sol ne se
        // fige jamais (la CI a vu l'image changer encore au bout de 180 s). Figé, son contrôleur tourne toujours et pose
        // son couple à chaque tick, sur un état qui ne change plus : la flèche et son nom restent en place.
        serveur("poser le bras tenu, figé", s -> {
            brasTenu = AssembliesDeTest.poser(s.overworld(), "axion:test/bras_tenu",
                    positionPanneau(Z_PLAT).add(0.0, 0.5, 0.0), IDENTITE);
            ForgeAxionApi.view(brasTenu).setFrozen(true);
        });
        jusqua("le bras tenu rendu et tenu", 120, mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 2
                && !brasTenu.controllerForces().isEmpty());
        une("allumer l'overlay forces",
                mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.FORCES, true));
        stabiliser("le bras sous l'overlay forces");
        une("capturer l'overlay forces", mc -> capturer(mc, "adr204_forces.png"));
        une("juger ADR-204 D10", mc -> jugerOverlayForces());
        une("éteindre l'overlay forces",
                mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.FORCES, false));
        serveur("retirer le bras tenu", s -> brasTenu.discard());
        jusqua("le bras tenu retiré", 120, mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 1);

        // La poussée d'un propulseur se dessine à son node : un engin posé qu'un propulseur vertical allège sans le
        // soulever (600 N à demi pour 1570 N de poids). Sans contrôleur, toute flèche tracée ici est la sienne.
        // Trois blocs derrière le cube de référence : long de trois mètres et libre, posé à la place du bras il naissait
        // dans le cube et le poussait, et R-1490, plus loin, ne le retrouvait plus à sa boîte (CI du 2026-12-13).
        serveur("poser le propulseur fixe", s -> propulseurFixe = AssembliesDeTest.poser(s.overworld(),
                "axion:test/propulseur_fixe", positionPanneau(Z_PLAT).add(-3.0, 0.5, 0.0), IDENTITE));
        jusqua("le propulseur fixe rendu et poussant", 120, mc -> AxionRenderPass.lastFrame().assemblies()
                == DERRIERE.size() + 2 && niveauDeLaPortance() > 0f);
        une("allumer l'overlay forces sur le propulseur",
                mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.FORCES, true));
        stabiliser("le propulseur sous l'overlay forces");
        une("capturer la poussée", mc -> capturer(mc, "adr204_poussee.png"));
        une("juger ADR-204 D10, la poussée", mc -> RAPPORT.noter("ADR-204 D10 poussee",
                AxionRenderPass.debugThrustArrows() == 1, "overlay forces : " + AxionRenderPass.debugThrustArrows()
                        + " flèche(s) de poussée au client, niveau au serveur " + niveauDeLaPortance()));
        une("éteindre l'overlay forces après la poussée",
                mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.FORCES, false));
        serveur("retirer le propulseur fixe", s -> propulseurFixe.discard());
        jusqua("le propulseur fixe retiré", 120,
                mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 1);

        // ADR-163 D3 : un panneau face à la caméra, dont trois variables pilotent l'apparence par ses pistes —
        // l'émission de sa grille, le rouge de son panneau, la visibilité de sa grille. Le serveur les pose ; le
        // client les reçoit, ses pistes les lisent, et le backend dessine la grille éteinte, le panneau sans rouge,
        // puis la grille cachée.
        if (!SHADERS) {
            serveur("poser le panneau piloté", s -> panneauPilote = AssembliesDeTest.poser(
                    s.overworld(), APPARENCE, positionPanneau(Z_PLAT), VERS_L_EST));
            jusqua("le panneau piloté rendu", 120, mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 2
                    && AxionRenderPass.lastFrame().withAsset() == DERRIERE.size() + 2);
            stabiliser("le panneau allumé");
            une("capturer le panneau allumé", mc -> apparenceAllume = capturer(mc, "adr163_allume.png"));
            une("relever le canal, panneau allumé", mc -> {
                canalAllume = ControleursDeTest.CANAL.get(panneauPilote.getUUID());
                net.minecraft.world.entity.Entity auClient = mc.level.getEntity(panneauPilote.getId());
                canalDistance = canalAllume == null || auClient == null ? Double.NaN
                        : auClient.position().distanceTo(new Vec3(canalAllume.x(), canalAllume.y(), canalAllume.z()));
            });
            // ADR-192 D3 : des préparations de rendu simulées au-dessus du budget mènent la chaîne jusqu'aux nodes de
            // détail — la grille, que la definition annote — ; puis au calme, tous les crans rendus.
            une("mener la chaîne de qualité jusqu'aux détails", mc -> {
                cransAuxDetails = menerLaChaine(TimeUnit.SECONDS.toNanos(1), QualityController::detailsHidden);
            });
            stabiliser("le panneau sans ses détails");
            une("capturer le panneau sans ses détails",
                    mc -> apparenceSansDetails = capturer(mc, "adr192_details.png"));
            une("rendre les crans", mc -> menerLaChaine(0L, qualite -> qualite.renderDepth() == 0));
            stabiliser("le panneau, ses détails rendus");
            une("capturer le panneau, ses détails rendus",
                    mc -> apparenceDetailsRendus = capturer(mc, "adr192_rendus.png"));
            serveur("éteindre la grille", s -> panneauPilote.variables().set(ECLAIRAGE, 0, "banc"));
            jusqua("la grille éteinte chez le client", 60, mc -> recue(mc, ECLAIRAGE, 0f));
            stabiliser("le panneau éteint");
            une("capturer le panneau éteint", mc -> apparenceEteint = capturer(mc, "adr163_eteint.png"));
            une("relever le canal, panneau éteint",
                    mc -> canalEteint = ControleursDeTest.CANAL.get(panneauPilote.getUUID()));
            serveur("ôter le rouge", s -> panneauPilote.variables().set(ROUGE, 0, "banc"));
            jusqua("le rouge ôté chez le client", 60, mc -> recue(mc, ROUGE, 0f));
            stabiliser("le panneau sans rouge");
            une("capturer le panneau sans rouge", mc -> apparenceTeint = capturer(mc, "adr163_teint.png"));
            serveur("cacher la grille", s -> panneauPilote.variables().set(VISIBLE, 0, "banc"));
            jusqua("la grille cachée chez le client", 60, mc -> recue(mc, VISIBLE, 0f));
            stabiliser("le panneau sans grille");
            une("capturer le panneau sans grille", mc -> apparenceCache = capturer(mc, "adr163_cache.png"));
            une("juger ADR-163 D3", mc -> jugerApparence());
            une("juger ADR-192 D3, détails", mc -> jugerDetails());
            serveur("écrire la plaque du panneau", s -> donnees(panneauPilote).put("axion", PLAQUE));
            jusqua("la plaque chez le client", 60, mc -> plaques(panneauPilote).contains("AX-190"));
            une("relever la plaque chez le client", mc -> {
                dev.axion.api.assembly.CustomData chezLeClient = donnees(mc.level.getEntity(panneauPilote.getId()));
                plaqueLue = chezLeClient.get("axion")
                        .map(octets -> new String(octets, java.nio.charset.StandardCharsets.UTF_8)).orElse("rien");
                boolean ecrite = chezLeClient.put("axion", new byte[] {1});
                chezLeClient.remove("axion");
                plaqueEnLectureSeule = !ecrite && chezLeClient.get("axion").isPresent();
            });
            serveur("retirer la plaque du panneau", s -> donnees(panneauPilote).remove("axion"));
            jusqua("la plaque retirée chez le client", 60, mc -> plaques(panneauPilote).contains("(retiré)"));
            une("relever la plaque retirée", mc -> plaqueRetiree =
                    donnees(mc.level.getEntity(panneauPilote.getId())).get("axion").isEmpty());
            une("juger ADR-190 D3", mc -> jugerPlaque());
            serveur("retirer le panneau piloté", s -> panneauPilote.discard());
            jusqua("le panneau piloté retiré", 120,
                    mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 1);
            une("relever les appels au canal", mc -> canalAuRetrait = ControleursDeTest.APPELS_AU_CANAL.get());
            stabiliser("le canal sans le panneau");
            une("juger ADR-190 D2", mc -> jugerCanal());
        }

        // ADR-155, tranche 4 : la glissière, tournée pour que son coulisseau glisse en travers de l'image. Le
        // serveur joue le clip par AnimationControl ; le descripteur v3 en porte l'état au client, qui le pousse
        // au natif ; l'image montre le coulisseau poussé, puis, la couche arrêtée, revenu au repos.
        if (!SHADERS) {
            stabiliser("le fond de la glissière");
            une("capturer le fond de la glissière", mc -> fondGlissiere = capturer(mc, "adr155_fond.png"));
            serveur("poser la glissière", s -> glissiere = AssembliesDeTest.poser(
                    s.overworld(), GLISSIERE, positionPanneau(Z_PLAT), QUART_DE_TOUR_A_DROITE));
            jusqua("la glissière rendue, ses clips liés", 120, mc -> rendu(mc, DERRIERE.size() + 2, glissiere.getId())
                    && !glissiere.animation().clips().isEmpty());
            stabiliser("la glissière au repos");
            une("capturer la glissière au repos", mc -> reposGlissiere = capturer(mc, "adr155_repos.png"));
            serveur("jouer glisse", s -> glissiere.animation().play("glisse", 0, 1f, 0f));
            jusqua("la couche reçue par le client", 60, mc -> coucheAuClient(mc).playing());
            stabiliser("le coulisseau poussé");
            une("capturer le coulisseau poussé", mc -> animeeGlissiere = capturer(mc, "adr155_animee.png"));
            // ADR-157 D1 : une assembly qui joue un seul clip se culle par la sphère que balaient ses clips.
            // Derrière la caméra, la seconde est écartée ; devant, la première reste retenue.
            serveur("poser une glissière derrière la caméra", s -> glissiereDerriere = AssembliesDeTest.poser(
                    s.overworld(), GLISSIERE, new Vec3(-2.5, surface, 6.5), IDENTITE));
            jusqua("la glissière de derrière connue du client, ses clips liés", 120,
                    mc -> mc.level.getEntity(glissiereDerriere.getId()) instanceof AxionEntity
                            && !glissiereDerriere.animation().clips().isEmpty());
            serveur("jouer glisse derrière", s -> glissiereDerriere.animation().play("glisse", 0, 1f, 0f));
            une("allumer culling", mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.CULLING, true));
            jusqua("la couche de derrière reçue, les décisions relevées", 60, mc ->
                    mc.level.getEntity(glissiereDerriere.getId()) instanceof AxionEntity auClient
                            && auClient.animationState().layer(0).playing()
                            && niveau(mc, glissiere) != null && niveau(mc, glissiereDerriere) != null);
            // Le client dessine au tick du serveur interpolé, en retard sur celui de la commande : avant qu'il
            // l'atteigne, la couche n'a pas commencé, et la pose n'est pas encore celle d'un seul clip.
            pendant("laisser le rendu rejoindre la commande", 20, mc -> { });
            une("juger ADR-157 D1", BancDeRendu::jugerCullingAnime);
            une("éteindre culling", mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.CULLING, false));
            serveur("retirer la glissière de derrière", s -> glissiereDerriere.discard());
            serveur("arrêter la couche", s -> glissiere.animation().stop(0, 0f));
            jusqua("l'arrêt reçu par le client", 60, mc -> !coucheAuClient(mc).playing());
            stabiliser("la glissière arrêtée");
            une("juger ADR-155", mc -> jugerAnimation(capturer(mc, "adr155_arretee.png")));
            serveur("retirer la glissière", s -> glissiere.discard());
            jusqua("la glissière retirée", 120, mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 1);
        }

        // ADR-155, tranche 6a : le skinning du backend vanilla, sur le CPU à l'émission des sommets (R-742). Le bras
        // plié se dessine là où sa référence CPU le place ; au-delà de render.vanilla_max_skinned_vertices — abaissé
        // pour le banc —, les bras les plus lointains restent au repos, et la métrique le compte (T-493).
        if (!NATIF && !SHADERS) {
            plierLeBras();
            une("juger R-742", mc -> {
                sommetsParBras = sommetsSkinnesVanilla();
                jugerBrasPlie("R-742", "sur le CPU", capturer(mc, "r742.png"), derniereVue);
            });
            jugerLesOverlaysDuBras();
            plierLesCopies(mc -> skinnes() == brasSkinnesVanilla() && plafonnesVanilla() > plafonnesVanillaAvant);
            une("juger T-493", mc -> jugerT493());
            retirerLesBras();
        }


        // T-477, T-478 (C-65, ADR-154) : 200 copies du cube devant la caméra. Instanciées, elles ne coûtent
        // que quelques appels de dessin ; sans instancing, l'image est la même, pixel pour pixel.
        if (NATIF) {
            stabiliser("la scène sans les copies");
            une("compter les appels sans les copies", mc -> {
                appelsSansCopies = AxionRenderPass.nativeDrawCalls();
                dessineesSansCopies = AxionRenderPass.lastFrame().assemblies();
            });
            serveur("poser 200 copies", s -> {
                copies.clear();
                for (int rangee = 0; rangee < 20; rangee++) {
                    for (int colonne = 0; colonne < 10; colonne++) {
                        copies.add(AssembliesDeTest.poser(s.overworld(), CUBE,
                                new Vec3(-6.5 - 2.0 * rangee, surface, -8.5 + 2.0 * colonne), IDENTITE));
                    }
                }
            });
            jusqua("les copies rendues", 120, mc -> copies.stream().allMatch(c -> mc.level.getEntity(c.getId()) != null)
                    && AxionRenderPass.lastFrame().withAsset() == AxionRenderPass.lastFrame().assemblies()
                    && AxionRenderPass.lastFrame().assemblies() > dessineesSansCopies);
            // Posées éveillées, elles se tassent une cinquantaine de ticks, de moins d'un pixel : une image immobile dix ticks
            // ne dit pas que la scène l'est, et la capture suivante la prendrait tassée.
            jusqua("les copies endormies", 60, BancDeRendu::copiesImmobiles);
            stabiliser("les copies");
            une("juger T-477", mc -> jugerT477());
            une("capturer les copies instanciées", mc -> {
                copiesInstanciees = capturer(mc, "t478_instancie.png");
                posesInstanciees = posesDesCopies(mc);
            });
            une("couper l'instancing", mc -> {
                seuilInstancing = AxionRenderPass.instancingThreshold();
                indirectInitial = AxionRenderPass.nativeIndirect();
                AxionRenderPass.setInstancingThreshold(Integer.MAX_VALUE);
            });
            stabiliser("les copies sans instancing");
            une("juger T-478", mc -> jugerT478(capturer(mc, "t478_direct.png"), posesDesCopies(mc)));
            une("rendre l'instancing", mc -> AxionRenderPass.setInstancingThreshold(seuilInstancing));
            // T-907 (R-782) : sous GL 4.3, le chemin indirect rend l'image du chemin instancié direct. Le
            // contexte se lit quand l'étape s'exécute : à la construction du scénario, aucun backend n'existe.
            une("prendre le chemin indirect", mc -> {
                indirectTeste = AxionRenderPass.indirectAvailable();
                if (indirectTeste) {
                    AxionRenderPass.setNativeIndirect(true);
                }
            });
            stabiliser("les copies par le chemin indirect");
            une("capturer le chemin indirect", mc -> {
                if (indirectTeste) {
                    appelsIndirects = AxionRenderPass.nativeDrawCalls();
                    copiesIndirectes = capturer(mc, "t907_indirect.png");
                    AxionRenderPass.setNativeIndirect(false);
                }
            });
            stabiliser("les copies par le chemin direct");
            une("juger T-907", mc -> {
                if (indirectTeste) {
                    jugerT907(capturer(mc, "t907_direct.png"));
                    AxionRenderPass.setNativeIndirect(indirectInitial);
                } else {
                    RAPPORT.noter("T-907", true, "non exécuté : le contexte n'offre pas GL 4.3, le chemin indirect"
                            + " est indisponible (R-782, optionnel) — " + AxionRenderPass.indirectSupport());
                }
            });
            // T-485 (§19.13) : 100 assemblies visibles, appels de dessin et triangles mesurés et bornés.
            serveur("retirer la moitié des copies", s -> copies.subList(100, copies.size()).forEach(Entity::discard));
            jusqua("100 copies dessinées", 120, mc -> AxionRenderPass.lastFrame().assemblies() == dessineesSansCopies + 100
                    && AxionRenderPass.lastFrame().withAsset() == AxionRenderPass.lastFrame().assemblies());
            stabiliser("les 100 copies");
            une("juger T-485", mc -> jugerT485());
            serveur("retirer les copies", s -> copies.forEach(Entity::discard));
            jusqua("les copies retirées", 120, mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 1);
        }

        // T-484 (R-750, ADR-154) : le palier « LOD forcé » retire un mip aux textures d'AXION, qui se rechargent
        // en plus petit, la scène toujours dessinée ; rendu, elles retrouvent leur taille.
        if (!SHADERS) {
            une("relever les textures", mc -> texturesAvant = AxionRenderPass.textureBytes());
            une("forcer le LOD", mc -> AxionRenderPass.forceGpuLevel(dev.axion.render.GpuDegradation.Level.FORCED_LOD_1));
            jusqua("les textures rechargées en plus petit", 120, mc -> AxionRenderPass.textureBytes() > 0
                    && AxionRenderPass.textureBytes() < texturesAvant
                    && AxionRenderPass.lastFrame().withAsset() == AxionRenderPass.lastFrame().assemblies());
            stabiliser("le LOD forcé");
            une("juger T-484", mc -> jugerT484());
            une("rendre le palier", mc -> AxionRenderPass.forceGpuLevel(null));
            // Rendues, les textures des assets dessinés retrouvent leurs mips : quatre fois leur taille réduite.
            // Celles d'assets retirés plus tôt, encore en cache avant l'essai, ne se rechargent pas.
            jusqua("les textures rendues à leur taille", 120, mc -> AxionRenderPass.textureBytes() >= 3 * texturesForcees
                    && AxionRenderPass.lastFrame().withAsset() == AxionRenderPass.lastFrame().assemblies());
        }

        // T-475 (§19.13) et T-906 (C-64) : trois ballons de plus en plus loin prennent des niveaux de détail de plus
        // en plus grossiers — les seuils eux-mêmes, au pixel près, sont l'affaire de T-522, la taille apparente
        // dépendant de la fenêtre ; caméra immobile, aucune décision ne change d'un relevé à l'autre. Les décisions
        // ne sont gardées que sous l'overlay lod (R-2280) : il est allumé le temps de l'essai.
        if (!SHADERS) {
            une("allumer lod", mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.LOD, true));
            serveur("poser les ballons", s -> {
                ballonPres = AssembliesDeTest.poser(s.overworld(), BALLON, new Vec3(-3.5, surface, 3.5), IDENTITE);
                ballonMilieu = AssembliesDeTest.poser(s.overworld(), BALLON, new Vec3(-20.5, surface, 3.5), IDENTITE);
                ballonLoin = AssembliesDeTest.poser(s.overworld(), BALLON, new Vec3(-60.5, surface, 0.5), IDENTITE);
            });
            jusqua("les ballons décidés", 120, mc -> niveau(mc, ballonPres) != null && niveau(mc, ballonMilieu) != null
                    && niveau(mc, ballonLoin) != null);
            stabiliser("les ballons");
            une("juger T-475", mc -> jugerT475(mc));
            jusqua("relever 60 frames", 60, mc -> {
                releves.add(decisions(mc));
                return releves.size() >= 60;
            });
            une("juger T-906", mc -> jugerT906());
            // ADR-194 : chaque ballon règle son dessin — le proche allégé de trois niveaux, le lointain détaillé de deux,
            // celui du milieu limité à dix blocs, donc disparu — ; rendus à leur definition, les trois retrouvent leur
            // niveau.
            une("relever les niveaux des ballons", mc -> niveauxDesBallons = niveaux(mc));
            serveur("régler le dessin de chaque ballon", s -> {
                ballonPres.setView(InstanceView.NONE.withLodBias(OptionalInt.of(3)));
                ballonMilieu.setView(InstanceView.NONE.withRenderDistance(OptionalDouble.of(10.0)));
                ballonLoin.setView(InstanceView.NONE.withLodBias(OptionalInt.of(-2)));
            });
            jusqua("les réglages chez le client", 120, mc -> reglageRecu(mc, ballonPres) && reglageRecu(mc, ballonMilieu)
                    && reglageRecu(mc, ballonLoin));
            stabiliser("les ballons réglés");
            une("relever les niveaux réglés", mc -> niveauxRegles = niveaux(mc));
            serveur("rendre les ballons à leur definition", s -> {
                ballonPres.setView(InstanceView.NONE);
                ballonMilieu.setView(InstanceView.NONE);
                ballonLoin.setView(InstanceView.NONE);
            });
            jusqua("les réglages ôtés chez le client", 120, mc -> reglageRecu(mc, ballonPres)
                    && reglageRecu(mc, ballonMilieu) && reglageRecu(mc, ballonLoin));
            stabiliser("les ballons rendus");
            une("juger ADR-194", mc -> jugerLeDessinParAssembly(niveaux(mc)));
            une("éteindre lod", mc -> AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.LOD, false));
            serveur("retirer les ballons", s -> {
                ballonPres.discard();
                ballonMilieu.discard();
                ballonLoin.discard();
            });
            jusqua("les ballons retirés", 120, mc -> mc.level.getEntity(ballonPres.getId()) == null
                    && mc.level.getEntity(ballonMilieu.getId()) == null
                    && mc.level.getEntity(ballonLoin.getId()) == null);
        }

        // T-476 (§19.13, R-1580) : la transparence ordonnée. Sous un shaderpack, le pack de test
        // efface le bleu de tout pixel (BLEU_DU_PACK) : le verdict ne s'y joue pas.
        if (!SHADERS) {
            serveur("poser les panneaux translucides", s -> {
                panneauBleu = AssembliesDeTest.poser(s.overworld(), TRANSLUCIDE_BLEU,
                        positionCube().add(X_BLEU, 0.0, 0.0), VERS_L_EST);
                panneauRouge = AssembliesDeTest.poser(s.overworld(), TRANSLUCIDE_ROUGE,
                        positionCube().add(X_ROUGE, 0.0, 0.0), VERS_L_EST);
            });
            jusqua("les panneaux translucides rendus", 120, mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 3
                    && AxionRenderPass.lastFrame().withAsset() == DERRIERE.size() + 3);
            stabiliser("les panneaux translucides");
            une("juger T-476", mc -> jugerT476(capturer(mc, "t476.png"), derniereVue));
            if (NATIF) {
                // ADR-146 §2 : les panneaux font travailler la passe translucide du natif ; le temps GPU
                // des deux passes se lit, la scène stabilisée, sans jamais attendre le GPU.
                une("juger le temps GPU par passe", mc -> jugerTempsGpu());
            }
            serveur("retirer les panneaux translucides", s -> {
                panneauRouge.discard();
                panneauBleu.discard();
            });
            jusqua("les panneaux translucides retirés", 120,
                    mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 1);

            // T-483 (§19.13, R-752) : un vrai changement de resource pack. Le pack de test remplace
            // la texture de bois que le modèle ressource lit dans les ressources du client : activé,
            // la face tournée vers la caméra vire au magenta ; retiré, elle revient au bois.
            // ADR-150 D3, dans le même changement de pack : le modèle du pack, de l'autre côté du cube.
            serveur("poser le modèle à texture de ressource et le modèle du pack", s -> {
                modeleRessource = AssembliesDeTest.poser(s.overworld(), RESSOURCE, positionPanneau(Z_RELIEF), IDENTITE);
                modeleDuPack = AssembliesDeTest.poser(s.overworld(), MODELE_DU_PACK, positionPanneau(Z_PLAT), IDENTITE);
            });
            jusqua("le modèle à texture de ressource rendu", 120, mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 3
                    && AxionRenderPass.lastFrame().withAsset() == DERRIERE.size() + 3);
            stabiliser("le bois");
            une("relever le bois", mc -> {
                CapturesDuBanc.Capture capture = capturer(mc, "t483_avant.png");
                boisAvant = couleurDeRessource(capture, derniereVue);
                duPackAvant = couleurDeFace(capture, derniereVue, Z_PLAT);
            });
            changerDePack(true, "activer le pack de test");
            stabiliser("le pack de test");
            une("relever le pack", mc -> {
                CapturesDuBanc.Capture capture = capturer(mc, "t483_pack.png");
                boisAvecPack = couleurDeRessource(capture, derniereVue);
                duPackAvecPack = couleurDeFace(capture, derniereVue, Z_PLAT);
            });
            changerDePack(false, "retirer le pack de test");
            stabiliser("le pack retiré");
            une("juger T-483 et ADR-150 D3", mc -> {
                CapturesDuBanc.Capture capture = capturer(mc, "t483_apres.png");
                jugerT483(couleurDeRessource(capture, derniereVue));
                jugerModeleDuPack(couleurDeFace(capture, derniereVue, Z_PLAT));
            });
            serveur("retirer le modèle à texture de ressource et le modèle du pack", s -> {
                modeleRessource.discard();
                modeleDuPack.discard();
            });
            jusqua("le modèle à texture de ressource retiré", 120,
                    mc -> AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 1);

            // T-713f (cas 4 de 22.5.3, R-1640) : un modèle que le serveur a et que le client n'a pas. Le
            // client dessine la boîte de repli, l'écrit au journal et reste connecté ; le serveur simule et
            // persiste l'assembly comme les autres.
            serveur("activer le datapack au modèle absent chez le client", s -> donneesDuServeur(s, true));
            jusqua("la definition et le modèle du datapack prêts côté serveur", 120, mc -> modeleAbsentPret());
            une("relever la frame d'avant", mc -> avantModeleAbsent = AxionRenderPass.lastFrame());
            serveur("poser l'assembly au modèle absent chez le client", s -> modeleAbsent =
                    AssembliesDeTest.poser(s.overworld(), ABSENT_CHEZ_LE_CLIENT, positionPanneau(Z_PLAT), IDENTITE));
            jusqua("l'assembly au modèle absent rendue", 120,
                    mc -> AxionRenderPass.lastFrame().assemblies() == avantModeleAbsent.assemblies() + 1);
            jusqua("son état simulé rapporté par le serveur", 120, mc -> modeleAbsent.netState() != null);
            serveur("relever l'assembly côté serveur", BancDeRendu::releverModeleAbsent);
            une("juger T-713f", BancDeRendu::jugerT713f);
            serveur("retirer l'assembly au modèle absent et son datapack", s -> {
                modeleAbsent.discard();
                donneesDuServeur(s, false);
            });
            jusqua("l'assembly au modèle absent retirée", 120,
                    mc -> AxionRenderPass.lastFrame().assemblies() == avantModeleAbsent.assemblies());

        }

        if (SHADERS) {
            // R-1490, ADR-129 : le pack coupé, le natif reprend la main et dessine hors du pack ;
            // rétabli, le vanilla revient, et le natif rend tout ce qu'il tenait (R-744).
            une("couper le shaderpack", mc -> {
                demarragesAvantRechargement = AxionRenderPass.backendStarts();
                activerLeShaderpack(false);
            });
            jusqua("la scène redessinée en natif, pack coupé", 120, mc -> redessinee(BackendSelection.Kind.NATIVE));
            stabiliser("la scène, pack coupé");
            une("capturer le cube en natif", mc -> {
                packCoupeAvec = capturer(mc, "pack_coupe_avec.png");
                vuePackCoupe = derniereVue;
                backendPackCoupe = AxionRenderPass.activeBackend();
                raisonPackCoupe = raisonDuChoix();
                objetsPackCoupe = AxionRenderPass.nativeGlObjects();
                packCoupeEnUsage = shaderpackEnUsage();
            });
            une("couper AXION, pack coupé", mc -> AxionRenderPass.setPassesEnabled(false));
            frames(3);
            une("capturer sans AXION, pack coupé", mc -> packCoupeSans = capturer(mc, "pack_coupe_sans.png"));
            une("rétablir AXION, pack coupé", mc -> AxionRenderPass.setPassesEnabled(true));
            une("rétablir le shaderpack", mc -> {
                demarragesAvantRechargement = AxionRenderPass.backendStarts();
                activerLeShaderpack(true);
            });
            jusqua("la scène redessinée en vanilla, pack rétabli", 120, mc -> redessinee(BackendSelection.Kind.VANILLA));
            une("juger le changement de shaderpack", mc -> jugerChangementDePack());
        }

        // T-471 : des frames sans AXION d'abord, pour savoir ce qui n'est pas de lui. Pas sous
        // Oculus : ses propres erreurs GL y seraient comptées, et ne diraient rien d'AXION.
        if (!SHADERS) {
            une("compter sans AXION", mc -> {
                AxionRenderPass.setPassesEnabled(false);
                viderErreursGl();
                erreursFrames = 0;
                framesComptees = 0;
                compter = true;
            });
            frames(FRAMES_SANS_AXION);
            une("compter avec AXION", mc -> {
                erreursSansAxion = erreursFrames;
                erreursFrames = 0;
                framesComptees = 0;
                erreursPassesAvant = GlStateCheck.errors();
                erreursAvantPassesAvant = GlStateCheck.errorsBeforePasses();
                AxionRenderPass.setPassesEnabled(true);
            });
            frames(FRAMES_T471);
            une("juger T-471", mc -> {
                compter = false;
                jugerT471();
            });
        }

        if (NATIF) {
            // T-503, T-510 : un rechargement des ressources rend tout ce que le natif tient, puis le
            // reconstruit — shaders relus et recompilés, assets retéléversés (R-752, R-760).
            une("relever le natif", mc -> {
                demarrages = AxionRenderPass.backendStarts();
                fermetures = AxionRenderPass.nativeCloses();
                objetsNatif.add(AxionRenderPass.nativeGlObjects());
            });
            recharger("les ressources");
            jusqua("la scène redessinée en natif", 120, mc -> redessinee(BackendSelection.Kind.NATIVE));
            une("juger T-503 et T-510", mc -> jugerT503EtT510());

            // T-491 : la même scène, dans les deux backends, dans ce même passage — capturée en natif,
            // puis en vanilla après la bascule de T-479 ; et l'état du serveur de part et d'autre.
            stabiliser("le cube en natif");
            une("capturer le cube en natif", mc -> {
                silhouetteNatif = capturer(mc, "t491_natif.png");
                passesNatif = AxionRenderPass.lastFrame();
            });
            serveur("relever l'état du serveur", s -> etatAvant = etatDuServeur(s));

            // T-479 : des shaders qui ne compilent pas font basculer sur vanilla, sans crash (R-761).
            // L'échec survient au rechargement des ressources, où le backend est choisi de nouveau
            // (R-1490) ; la scène doit être redessinée, assets compris, par le backend vanilla.
            basculerSurVanilla("les ressources aux shaders refusés");
            une("juger T-479", mc -> jugerT479());
            serveur("relever l'état du serveur après la bascule", s -> etatApres = etatDuServeur(s));
            stabiliser("le cube en vanilla");
            une("capturer le cube en vanilla, juger T-491", mc -> {
                silhouetteVanilla = capturer(mc, "t491_vanilla.png");
                jugerT491(AxionRenderPass.lastFrame());
            });

            // T-492 : retour au natif, de nouveau vanilla, puis natif encore — sans rien laisser derrière.
            une("corrompre le cache des shaders", mc -> fichiersCorrompus = corrompreLeCache(mc));
            revenirAuNatif("retour au natif");
            jusqua("la variante CUTOUT de nouveau prête", 120, mc -> {
                AxionRenderPass.ShaderStats stats = AxionRenderPass.nativeShaderStats();
                return stats != null && stats.cutoutReady();
            });
            une("relever le cache recompilé", mc -> statsRecompile = AxionRenderPass.nativeShaderStats());
            jusqua("le cache réécrit", 60, mc -> cacheRelisible(mc) == fichiersCorrompus);
            une("juger T-905", mc -> jugerT905(mc));

            // T-904 : la variante CUTOUT, que le décor demande à chaque frame, oubliée puis remise
            // en service sur une scène établie — compilée, relue du cache binaire, puis compilée
            // comme sans compilation parallèle —, comparée à des frames témoins de la même scène.
            stabiliser("la scène, avant T-904");
            une("ouvrir les frames témoins", mc -> {
                temoinT904 = new SerieT904();
                serieT904 = temoinT904;
            });
            frames(FRAMES_TEMOINS_T904);
            une("fermer les frames témoins", mc -> serieT904 = null);
            remettreEnService("compilée", false, false, serie -> compileeT904 = serie);
            remettreEnService("relue du cache", true, false, serie -> relueT904 = serie);
            remettreEnService("compilée sans parallèle", false, true, serie -> serielleT904 = serie);
            une("juger T-904", mc -> jugerT904());
            basculerSurVanilla("seconde bascule sur vanilla");
            revenirAuNatif("second retour au natif");
            une("juger T-492", mc -> jugerT492());
            une("juger T-481", mc -> jugerT481());

            // ADR-155, tranche 5 : le skinning du backend natif, sur le natif rendu après T-492 — ses variantes
            // SKINNED n'entrent au cache qu'ensuite, que T-905 réécrit entier. Le bras plié se dessine là où sa
            // référence CPU le place (T-908, partie skinning) ; le repli UBO donne la même image que le TBO
            // (T-541) ; au-delà de render.max_skinned_instances, la pose de repos et la métrique (T-542).
            plierLeBras();
            une("juger T-908", mc -> jugerBrasPlie("T-908", "au GPU", capturer(mc, "t908.png"), derniereVue));
            jugerLesOverlaysDuBras();
            // ADR-192 D3 : skinning forcé à Q-0, le natif porte les sommets sur le CPU dans son flux de la passe ;
            // le bras plié se dessine là où la même référence le place.
            une("forcer le skinning au CPU", mc -> {
                ControleursDeTest.QUALITE_DITE.clear();
                AxionRenderPass.quality().force(QualitySubsystem.SKINNING, QualityLevel.OFF);
            });
            stabiliser("le bras plié, skinné au CPU par le natif");
            une("juger ADR-191 D7 chez le client", mc -> {
                List<String> dites = List.copyOf(ControleursDeTest.QUALITE_DITE);
                RAPPORT.noter("ADR-191 D7, écouteur et quality()",
                        dites.stream().filter(ligne -> ligne.startsWith("Render thread | qualité skinning Q-")
                                && ligne.contains("→ Q-0, forcé") && ligne.endsWith("| Q-0")).count() == 1
                                && AxionApi.get().quality().subsystem("skinning").orElseThrow().forced(),
                        dites.toString());
            });
            jugerLeRayonEtLeSocketChezLeClient();
            jugerLEnsembleChezLeClient();
            une("juger le skinning CPU du natif", mc -> {
                jugerBrasPlie("ADR-192 D3", "sur le CPU par le natif", capturer(mc, "adr192_cpu.png"), derniereVue);
                RAPPORT.noter("ADR-192 D3, flux", sommetsSkinnesVanilla() > 0 && skinnes() == 1, String.format(
                        Locale.ROOT, "%d sommets skinnés sur le CPU, %d bras skinné", sommetsSkinnesVanilla(),
                        skinnes()));
            });
            une("forcer le skinning à Q-3", mc -> AxionRenderPass.quality()
                    .force(QualitySubsystem.SKINNING, QualityLevel.HIGH));
            plierLesCopies(mc -> skinnes() == PLAFOND_SKINNES && plafonnes() > plafonnesAvant);
            une("juger T-542", mc -> jugerT542());
            // T-541 sur les 65 bras : leurs palettes s'étalent dans la table, bien au-delà de la première page.
            stabiliser("les bras pliés");
            une("capturer les bras en TBO", mc -> brasTbo = capturer(mc, "t541_tbo.png"));
            une("passer au repli UBO", mc -> AxionRenderPass.setPaletteUbo(true));
            stabiliser("les bras pliés, en UBO");
            une("juger T-541", mc -> jugerT541(capturer(mc, "t541_ubo.png")));
            une("rendre le TBO", mc -> AxionRenderPass.setPaletteUbo(false));
            une("rendre le skinning au gouverneur", mc -> AxionRenderPass.quality().auto(QualitySubsystem.SKINNING));
            // ADR-192 D10, R-848 : un mod tient le skinning par l'API chez le client, le joueur passe devant.
            une("un mod tient le skinning à Q-0", mc -> priseDeMod = AxionApi.get().forceQuality("axion_banc",
                    "skinning", 0));
            stabiliser("les bras pliés, skinnés au CPU à la demande d'un mod");
            une("juger ADR-192 D10 chez le client", mc -> jugerPriseDeMod());
            retirerLesBras();

            // R-761 : une variante refusée à la demande, sur un natif qui avait démarré, fait aussi
            // basculer sur vanilla — jusqu'au rechargement suivant.
            une("refuser les variantes", mc -> {
                journal.attendre(E_4001);
                provoqueesAvant = journal.erreursAttendues().size();
                AxionRenderPass.forceShaderVariantFailure(true);
            });
            recharger("les ressources aux variantes refusées");
            jusqua("la scène redessinée en vanilla — variante refusée", 120,
                    mc -> redessinee(BackendSelection.Kind.VANILLA));
            une("juger la variante refusée", mc -> {
                journal.attendre(null);
                AxionRenderPass.forceShaderVariantFailure(false);
                jugerVarianteRefusee();
            });
        }

        // T-491d, pour sa part jouable en M3 (ADR-128) : un dernier démarrage du backend, dans les
        // deux passages, puis son entrée au journal et la sortie de /axion status, réellement
        // exécutée, confrontées à la matrice active. « Sans artefact » est jugé par T-470 et par
        // les cartes de matériau, ignorées en vanilla (R-1513) ; l'indicateur de l'overlay, par C-73.
        recharger("pour T-491d");
        jusqua("le backend redémarré — T-491d", 120, mc -> AxionRenderPass.backendStarts() > demarragesAvantRechargement
                && AxionRenderPass.activeBackend() != null);
        serveur("exécuter /axion status", s -> sortieDuStatut = sortieDe(s, "axion status"));
        une("juger T-491d", mc -> jugerT491d());
        jugerLOverlayDeDiagnostic();

        if (!SHADERS) {
            // T-410 (21.11) : connexion, apparition, mouvement, sur la vraie connexion du monde solo. Une
            // assembly lâchée en l'air tombe chez le serveur ; chez le client, seuls les snapshots d'AXION
            // la déplacent depuis son apparition (ADR-150 D2) : elle doit finir où le serveur la pose. Le
            // joueur du banc est spectateur, et un spectateur n'observe pas (R-612) : sans observateur
            // déclaré, tout corps dort. En dernier, pour qu'aucun verdict ne voie la scène éveillée.
            serveur("lâcher une assembly pour T-410", s -> {
                ObservateursDeTest.declarer(s.overworld(), positionChute());
                chute = AssembliesDeTest.poser(s.overworld(), CUBE, positionChute(), IDENTITE);
                chuteId = chute.getId();
                chuteTickDepart = s.getTickCount();
            });
            jusqua("l'assembly lâchée apparue chez le client", 60, mc -> mc.level.getEntity(chuteId) != null);
            une("relever l'apparition chez le client", mc -> chuteClientDepart = mc.level.getEntity(chuteId).getY());
            pendant("la chute", 6 * 20, mc -> {
                if (mc.level.getEntity(chuteId) instanceof AxionEntity rendue) {
                    AxionEntity.RenderPose pose = rendue.renderPose(mc.getPartialTick());
                    chuteRendue.add(new double[] {rendue.frameNanos(), pose.y(),
                        pose.mode() == null ? -1 : pose.mode().ordinal(), debutDeFramePrecedent});
                }
            });
            serveur("relever l'assembly lâchée chez le serveur", s -> {
                chuteServeur = chute.getY();
                chuteTickFin = s.getTickCount();
            });
            pendant("le dernier snapshot", 10);
            une("juger T-410", mc -> jugerT410(mc, mc.level.getEntity(chuteId)));
            une("juger ADR-150 D7", mc -> jugerD7(mc, mc.level.getEntity(chuteId)));
            serveur("retirer l'assembly lâchée", s -> chute.discard());
            jusqua("l'assembly lâchée retirée", 60, mc -> mc.level.getEntity(chuteId) == null);
            cabosserLaTole();
        }

        une("juger T-472, T-473 et le journal", mc -> {
            jugerT472();
            jugerT473();
        });
    }

    // --- Mise en place ---------------------------------------------------------------------------

    private static void creerLeMonde(Minecraft minecraft) {
        // Avant le chargement : une fenêtre qui perd le focus pendant qu'il se fait ouvrirait l'écran de
        // pause, et « le monde chargé » attendrait un écran nul qui ne viendrait jamais.
        minecraft.options.pauseOnLostFocus = false;
        GameRules regles = new GameRules();
        regles.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        regles.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        regles.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        // Aucun tick aléatoire : ni feuille qui se fane, ni herbe qui pousse dans la scène.
        regles.getRule(GameRules.RULE_RANDOMTICKING).set(0, null);
        // Spectateur : ni main à l'écran, ni observateur pour la physique (R-612) — les corps
        // dorment où ils sont posés, et la scène ne bouge pas.
        LevelSettings reglages = new LevelSettings(
                MONDE, GameType.SPECTATOR, false, Difficulty.PEACEFUL, true, regles, WorldDataConfiguration.DEFAULT);
        minecraft.createWorldOpenFlows().createFreshLevel(
                MONDE,
                reglages,
                new WorldOptions(0L, false, false),
                acces -> acces.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT)
                        .value()
                        .createWorldDimensions());
    }

    private static void reglerLesOptions(Minecraft minecraft) {
        Options options = minecraft.options;
        options.hideGui = true;
        options.pauseOnLostFocus = false;
        options.tutorialStep = TutorialSteps.NONE;
        options.fov().set(70);
        options.renderDistance().set(4);
        options.cloudStatus().set(CloudStatus.OFF);
        options.particles().set(ParticleStatus.MINIMAL);
        options.entityShadows().set(false);
        options.bobView().set(false);
        options.fovEffectScale().set(0.0);
        options.screenEffectScale().set(0.0);
        options.enableVsync().set(false);
        options.framerateLimit().set(260);
        minecraft.getToasts().clear();
        minecraft.mouseHandler.releaseMouse();
        // ADR-192 D3 : le banc juge des images ; sur un rendu logiciel lent, des crans les dégraderaient.
        AxionRenderPass.quality().holdRender(true);
    }

    /** Sur le thread du serveur : décor, heure, caméra, assemblies derrière elle. */
    private static void mettreEnPlace(MinecraftServer serveur) {
        ServerLevel monde = serveur.overworld();
        surface(serveur);
        // Le décor vanilla de T-470, au nord : opaque, découpé, translucide. Rien d'animé, et aucune
        // source de lumière de bloc : Minecraft fait vaciller au hasard, à chaque tick, l'éclairage
        // qu'elles donnent (LightTexture.tick, Math.random) — au quatrième passage en CI, le
        // glowstone du décor changeait l'image d'une capture à l'autre.
        String[] blocs = {
            "stone", "glass", "oak_leaves[persistent=true]", "white_stained_glass", "red_concrete", "iron_bars", "cobweb"
        };
        for (int i = 0; i < blocs.length; i++) {
            commandes(serveur, "setblock " + (i - 3) + " " + surface + " -5 minecraft:" + blocs[i]);
        }
        commandes(serveur,
                "setblock -1 " + (surface + 1) + " -5 minecraft:tinted_glass",
                "setblock 1 " + (surface + 1) + " -5 minecraft:blue_stained_glass");
        // Derrière la caméra, au sud : hors de vue au nord comme à l'ouest.
        for (int i = 0; i < DERRIERE.size(); i++) {
            AssembliesDeTest.poser(monde, DERRIERE.get(i), placeDerriere(i), IDENTITE);
        }
    }

    /** {@return la hauteur du sol, l'heure et le joueur mis à leur place} Sur le thread du serveur. */
    static int surface(MinecraftServer serveur) {
        surface = serveur.overworld().getHeight(Heightmap.Types.MOTION_BLOCKING, 0, 0);
        commandes(serveur, "time set 6000", "weather clear", "tp @a 0.5 " + surface + " 0.5 180 15");
        return surface;
    }

    /** ADR-212 D8 : sur le thread du serveur, le chargement de la trajectoire du premier cube de la rangée, ou sa fin. */
    private static void demanderTrajectoire(MinecraftServer serveur, boolean demande) {
        ServerLevel monde = serveur.overworld();
        Vec3 ou = placeDerriere(0);
        AxionEntity cube = monde.getEntitiesOfClass(AxionEntity.class, new net.minecraft.world.phys.AABB(ou, ou).inflate(1.0))
                .get(0);
        dev.axion.api.assembly.Assembly vue = dev.axion.api.AxionApi.get().assemblies().byId(cube.getUUID()).orElseThrow();
        if (!demande) {
            vue.cancelTrajectoryLoading();
        } else if (!vue.requestTrajectoryLoading(1200)) {
            throw new IllegalStateException("le serveur refuse le chargement de la trajectoire");
        }
    }

    /**
     * {@return la place de la {@code i}-ième assembly de {@link #DERRIERE}} Une rangée à deux blocs d'écart ; le
     * capteur, dont le modèle en couvre cinq, a la sienne plus au sud : posé dans la rangée, il chevauchait le
     * maillon, et la physique les départageait d'une façon qui changeait d'une exécution à l'autre.
     */
    private static Vec3 placeDerriere(int i) {
        return "axion:test/capteur".equals(DERRIERE.get(i))
                ? new Vec3(9.5, surface, 10.5)
                : new Vec3(1.5 + 2 * i, surface, 6.5);
    }

    private static boolean scenePrete(Minecraft minecraft) {
        AxionRenderPass.FrameStats frame = AxionRenderPass.lastFrame();
        return minecraft.levelRenderer.hasRenderedAllChunks()
                && minecraft.player.position().distanceToSqr(0.5, surface, 0.5) < 1e-4
                && minecraft.level.getBlockState(new BlockPos(-3, surface, -5)).is(Blocks.STONE)
                && minecraft.level.getBlockState(new BlockPos(1, surface + 1, -5)).is(Blocks.BLUE_STAINED_GLASS)
                && frame.assemblies() == DERRIERE.size()
                && frame.withAsset() == DERRIERE.size();
    }

    /** {@return vrai si la dernière frame dessine {@code attendues} assemblies, toutes avec leur asset} */
    private static boolean dessinees(int attendues) {
        AxionRenderPass.FrameStats frame = AxionRenderPass.lastFrame();
        return frame.assemblies() == attendues && frame.withAsset() == attendues;
    }

    /**
     * ADR-155 : le bras skinné posé devant la caméra, son fond capturé avant lui, puis plié ; à la fin, la frame le
     * montre plié, skinné par le backend.
     */
    private static void plierLeBras() {
        stabiliser("le fond du bras");
        une("capturer le fond du bras", mc -> {
            fondBras = capturer(mc, "skin_fond.png");
            assembliesAvantBras = AxionRenderPass.lastFrame().assemblies();
        });
        serveur("poser le bras skinné", s -> bras = AssembliesDeTest.poser(
                s.overworld(), BRAS, positionPanneau(Z_PLAT), QUART_DE_TOUR_A_DROITE));
        jusqua("le bras rendu, ses clips liés", 120, mc -> mc.level.getEntity(bras.getId()) != null
                && dessinees(assembliesAvantBras + 1) && !bras.animation().clips().isEmpty());
        serveur("plier le bras", s -> bras.animation().play("plier", 0, 1f, 0f));
        jusqua("le bras skinné au rendu", 120, mc -> skinnes() == 1);
        stabiliser("le bras plié");
    }

    /**
     * ADR-155 : 64 bras de plus, plus loin que le premier, rendus puis pliés, jusqu'à ce que le plafond de skinning
     * du backend les départage.
     *
     * @param atteint vrai quand la frame montre le plafond atteint
     */
    private static void plierLesCopies(Predicate<Minecraft> atteint) {
        serveur("poser 64 bras de plus", s -> {
            brasCopies.clear();
            for (int rang = 0; rang < PLAFOND_SKINNES; rang++) {
                brasCopies.add(AssembliesDeTest.poser(s.overworld(), BRAS,
                        new Vec3(-6.5 - 2.0 * (rang / 10), surface, -8.5 + 2.0 * (rang % 10)), IDENTITE));
            }
        });
        jusqua("les bras rendus, leurs clips liés", 240, mc -> dessinees(assembliesAvantBras + 1 + PLAFOND_SKINNES)
                && brasCopies.stream().noneMatch(copie -> copie.animation().clips().isEmpty()));
        une("relever les plafonnés", mc -> {
            plafonnesAvant = plafonnes();
            plafonnesVanillaAvant = plafonnesVanilla();
        });
        serveur("plier tous les bras", s -> brasCopies.forEach(copie -> copie.animation().play("plier", 0, 1f, 0f)));
        jusqua("le plafond atteint", 120, atteint);
    }

    /**
     * ADR-155, tranche 6b : sur le bras plié, les overlays {@code bones}, {@code nodes} et {@code pivots} allumés
     * seuls, jugés, puis éteints.
     */
    private static void jugerLesOverlaysDuBras() {
        une("allumer les overlays de l'animation", mc -> overlaysDeLAnimation(true));
        stabiliser("les overlays de l'animation");
        une("juger les overlays de l'animation", mc -> jugerOverlaysDuBras(capturer(mc, "adr155_overlays.png"), derniereVue));
        une("éteindre les overlays de l'animation", mc -> overlaysDeLAnimation(false));
    }

    /**
     * Une tôle intacte, puis cognée sur sa tranche du haut : la bosse se voit (R-1240), et la cible de forme que le champ pilote
     * écarte son bord gauche (T-956). Au natif, ses os la plient ensuite : l'image du GPU, qui porte la cible, les os et le champ
     * dans le shader, est celle du calcul de référence au CPU (T-908). En dernier : l'observateur de T-410 tient la scène éveillée.
     */
    private static void cabosserLaTole() {
        stabiliser("le fond de la tôle");
        une("capturer le fond de la tôle", mc -> {
            fondTole = capturer(mc, "tole_fond.png");
            assembliesAvantTole = AxionRenderPass.lastFrame().assemblies();
        });
        serveur("poser la tôle", s -> tole = AssembliesDeTest.poser(
                s.overworld(), TOLE, positionPanneau(Z_TOLE), QUART_DE_TOUR_A_DROITE));
        jusqua("la tôle rendue, ses clips liés", 120, mc -> mc.level.getEntity(tole.getId()) != null
                && dessinees(assembliesAvantTole + 1) && tole.hasPhysicalBounds() && !tole.animation().clips().isEmpty());
        stabiliser("la tôle intacte");
        une("juger la tôle intacte", mc -> jugerToleIntacte(capturer(mc, "t910_intacte.png"), derniereVue));
        serveur("cogner la tôle", s -> cognerLaTole(COUP_SUR_LA_TOLE));
        jusqua("la bosse chez le client", 60, mc -> jauge("axion.render.deformed_assemblies") == 1
                && jauge("axion.render.morphed_assemblies") == 1);
        // L'élastique revient en 5 s au plus (deformation.elastic_release_s) : la bosse qui reste est celle qu'on juge.
        pendant("le retour de la tôle", 6 * 20);
        stabiliser("la tôle cabossée");
        une("juger la bosse et la cible de forme", mc -> jugerToleCabossee(capturer(mc, "t956_cabossee.png"), derniereVue));
        jugerLesOverlaysDuDommage();
        if (NATIF) {
            serveur("plier la tôle", s -> tole.animation().play("plier", 0, 1f, 0f));
            jusqua("la tôle skinnée au rendu", 120, mc -> skinnes() == 1);
            stabiliser("la tôle pliée, au GPU");
            une("capturer la tôle pliée au GPU", mc -> tolePliee = CapturesDuBanc.masque(fondTole, capturer(mc, "t908_tole_gpu.png")));
            une("forcer le skinning de la tôle au CPU", mc -> AxionRenderPass.quality()
                    .force(QualitySubsystem.SKINNING, QualityLevel.OFF));
            jusqua("la tôle skinnée au CPU", 60, mc -> sommetsSkinnesVanilla() > 0);
            stabiliser("la tôle pliée, au CPU");
            une("juger T-908 sur la tôle", mc -> jugerTolePliee(capturer(mc, "t908_tole_cpu.png")));
            une("rendre le skinning au gouverneur, après la tôle", mc -> AxionRenderPass.quality().auto(QualitySubsystem.SKINNING));
        }
        serveur("retirer la tôle", s -> tole.discard());
        jusqua("la tôle retirée", 60, mc -> mc.level.getEntity(tole.getId()) == null);
    }

    /** Les overlays de la déformation et du dommage (ADR-249), un par image : seuls ils se lisent, ensemble ils se couvrent. */
    private static final List<dev.axion.debug.DebugOverlays.Overlay> OVERLAYS_DU_DOMMAGE = List.of(
            dev.axion.debug.DebugOverlays.Overlay.DEFORM_LATTICE, dev.axion.debug.DebugOverlays.Overlay.DEFORM_HEAT,
            dev.axion.debug.DebugOverlays.Overlay.STRAIN, dev.axion.debug.DebugOverlays.Overlay.PARTS,
            dev.axion.debug.DebugOverlays.Overlay.DAMAGE_ZONES, dev.axion.debug.DebugOverlays.Overlay.SUBZONES);

    /**
     * ADR-249, sur la tôle cabossée : chacun de ses overlays, allumé seul, reçoit ses plages et change l'image ; éteint, il ne
     * laisse rien (R-2280). {@code impacts} se juge le dernier : il lui faut un coup reçu une fois allumé.
     */
    private static void jugerLesOverlaysDuDommage() {
        une("oublier les overlays d'avant", mc -> {
            overlaysDuDommage.setLength(0);
            overlaysDuDommageVus = 0;
        });
        for (dev.axion.debug.DebugOverlays.Overlay overlay : OVERLAYS_DU_DOMMAGE) {
            une("allumer " + overlay.commandName(), mc -> AxionRenderPass.setOverlay(overlay, true));
            stabiliser("l'overlay " + overlay.commandName());
            une("relever " + overlay.commandName(), mc -> releverOverlayDuDommage(mc, overlay));
            une("éteindre " + overlay.commandName(), mc -> AxionRenderPass.setOverlay(overlay, false));
        }
        dev.axion.debug.DebugOverlays.Overlay impacts = dev.axion.debug.DebugOverlays.Overlay.IMPACTS;
        une("allumer impacts", mc -> AxionRenderPass.setOverlay(impacts, true));
        serveur("cogner la tôle, l'overlay allumé", s -> cognerLaTole(COUP_SUR_LA_TOLE / 10f));
        jusqua("l'impact au rendu", 40, mc -> AxionRenderPass.debugRangesByOverlay().getOrDefault(impacts.rank(), 0) > 0);
        une("relever impacts", mc -> releverOverlayDuDommage(mc, impacts));
        une("éteindre impacts", mc -> AxionRenderPass.setOverlay(impacts, false));
        pendant("le retour de la tôle après ce coup", 6 * 20);
        stabiliser("les overlays du dommage éteints");
        une("juger les overlays du dommage", mc -> {
            int restent = AxionRenderPass.debugRangesByOverlay().values().stream().mapToInt(Integer::intValue).sum();
            RAPPORT.noter("ADR-249, overlays du dommage",
                    overlaysDuDommageVus == OVERLAYS_DU_DOMMAGE.size() + 1 && restent == 0,
                    overlaysDuDommage + " ; éteints, " + restent + " plage(s)");
        });
    }

    private static void releverOverlayDuDommage(Minecraft mc, dev.axion.debug.DebugOverlays.Overlay overlay) {
        int plages = AxionRenderPass.debugRangesByOverlay().getOrDefault(overlay.rank(), 0);
        int pixels = CapturesDuBanc.masque(toleCabosseeImage, capturer(mc, "adr249_" + overlay.commandName() + ".png")).nombre();
        overlaysDuDommageVus += plages > 0 && pixels > 0 ? 1 : 0;
        overlaysDuDommage.append(overlaysDuDommage.length() == 0 ? "" : ", ").append(overlay.commandName()).append(' ')
                .append(plages).append(" plage(s) et ").append(pixels).append(" px");
    }

    private static void cognerLaTole(float energie) {
        Vec3 tranche = tole.position().add(0.0, TOLE_HAUTEUR, 0.0);
        tole.queueHit(new DamageIntake.Hit(false, new double[] {tranche.x, tranche.y, tranche.z},
                new float[] {0f, 1f, 0f}, energie, 0f, dev.axion.physics.SimCommandStream.NO_SOURCE, 4, 1 << 1, 0,
                "axion:banc"));
    }

    private static long jauge(String nom) {
        return dev.axion.diag.JavaMetrics.GLOBAL.gauge(nom, "count").value();
    }

    /** {@return la boîte à l'écran d'une tôle dont le bord gauche est en {@code gauche}, dans le repère de l'asset} */
    private static int[] boiteDeLaTole(float gauche, CapturesDuBanc.Capture capture, Vue vue) {
        List<Vector3f> sommets = new ArrayList<>();
        for (float x : new float[] {gauche, TOLE_DEMI}) {
            for (float y : new float[] {0f, TOLE_HAUTEUR}) {
                for (float z : new float[] {-TOLE_EPAISSEUR, TOLE_EPAISSEUR}) {
                    sommets.add(new Vector3f(x, y, z));
                }
            }
        }
        return boiteProjetee(sommets, tole, capture, vue);
    }

    /** {@return la première ligne du masque dans la colonne de l'écran où tombe le milieu de la tranche du haut} */
    private static int hautAuMilieu(CapturesDuBanc.Masque masque, CapturesDuBanc.Capture capture, Vue vue) {
        int colonne = (int) Math.floor(projeter(
                vue, tole.position().add(0.0, TOLE_HAUTEUR, 0.0), capture.largeur(), capture.hauteur())[0]);
        for (int y = 0; y < capture.hauteur(); y++) {
            if (masque.change()[y * capture.largeur() + colonne]) {
                return y;
            }
        }
        return capture.hauteur();
    }

    /** T-910 : intacte, la tôle se dessine à ses cotes, et rien d'elle ne lit de champ ni de cible. */
    private static void jugerToleIntacte(CapturesDuBanc.Capture capture, Vue vue) {
        toleIntacte = CapturesDuBanc.masque(fondTole, capture);
        int[] attendue = boiteDeLaTole(-TOLE_DEMI, capture, vue);
        int ecart = ecart(toleIntacte, attendue);
        long deformees = jauge("axion.render.deformed_assemblies");
        long formes = jauge("axion.render.morphed_assemblies");
        RAPPORT.noter("T-910, tôle intacte", ecart <= ECART_BOITE && deformees == 0 && formes == 0, String.format(Locale.ROOT,
                "boîte %s, attendue %s (écart %d, %d tolérés) ; %d assembly déformée, %d à cible de forme",
                Arrays.toString(toleIntacte.boite()), Arrays.toString(attendue), ecart, ECART_BOITE, deformees, formes));
    }

    /**
     * R-1240 : la tranche du haut descend là où le coup est tombé. T-956 : la cible, à plein poids, porte le bord gauche à sa
     * place exacte ; le bord droit et le sol ne bougent pas.
     */
    private static void jugerToleCabossee(CapturesDuBanc.Capture capture, Vue vue) {
        toleCabosseeImage = capture;
        toleCabossee = CapturesDuBanc.masque(fondTole, capture);
        int avant = hautAuMilieu(toleIntacte, capture, vue);
        int apres = hautAuMilieu(toleCabossee, capture, vue);
        RAPPORT.noter("R-1240, bosse à l'écran", apres - avant >= BOSSE_VISIBLE, String.format(Locale.ROOT,
                "au milieu, le haut de la tôle passe de la ligne %d à la ligne %d : %d pixels de creux, %d exigés",
                avant, apres, apres - avant, BOSSE_VISIBLE));
        int[] attendue = boiteDeLaTole(-TOLE_DEMI - TOLE_PLI, capture, vue);
        int ecart = ecart(toleCabossee, attendue);
        RAPPORT.noter("T-956", ecart <= ECART_BOITE, String.format(Locale.ROOT,
                "cible de forme à plein poids : boîte %s, attendue %s (écart %d, %d tolérés) ; intacte : %s",
                Arrays.toString(toleCabossee.boite()), Arrays.toString(attendue), ecart, ECART_BOITE,
                Arrays.toString(toleIntacte.boite())));
    }

    /** T-908 : cible, os et champ composés par le shader couvrent les mêmes pixels que composés par la référence au CPU. */
    private static void jugerTolePliee(CapturesDuBanc.Capture auCpu) {
        CapturesDuBanc.Masque reference = CapturesDuBanc.masque(fondTole, auCpu);
        int differents = 0;
        int inclinee = 0;
        for (int i = 0; i < reference.change().length; i++) {
            differents += reference.change()[i] != tolePliee.change()[i] ? 1 : 0;
            inclinee += reference.change()[i] != toleCabossee.change()[i] ? 1 : 0;
        }
        double part = differents / (double) Math.max(1, reference.nombre());
        double tolerance = toleranceSilhouette();
        RAPPORT.noter("T-908, os, cible et champ", reference.nombre() > 0 && part <= tolerance
                && inclinee > 10 * Math.max(1, differents) && ecart(tolePliee, toleCabossee.boite()) >= BOSSE_VISIBLE,
                String.format(Locale.ROOT,
                        "GPU %d px, CPU %d px, %d différents (%.3f %%, %.3f %% tolérés) ; les os en ont déplacé %d",
                        tolePliee.nombre(), reference.nombre(), differents, part * 100.0, tolerance * 100.0, inclinee));
    }

    private static void overlaysDeLAnimation(boolean allumes) {
        AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.BONES, allumes);
        AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.NODES, allumes);
        AxionRenderPass.setOverlay(dev.axion.debug.DebugOverlays.Overlay.PIVOTS, allumes);
    }

    /** ADR-155 : le bras et ses copies retirés, la scène revenue à ce qu'elle dessinait avant eux. */
    private static void retirerLesBras() {
        serveur("retirer les bras", s -> {
            bras.discard();
            brasCopies.forEach(Entity::discard);
        });
        jusqua("les bras retirés", 120, mc -> AxionRenderPass.lastFrame().assemblies() == assembliesAvantBras);
    }

    /** {@return les retenus skinnés de la dernière frame : la jauge {@code axion.render.skinned}} */
    private static long skinnes() {
        return dev.axion.diag.JavaMetrics.GLOBAL.gauge("axion.render.skinned", "count").value();
    }

    /** {@return les retenus skinnés laissés au repos depuis le lancement : {@code axion.render.skinned_capped}} */
    private static long plafonnes() {
        return dev.axion.diag.JavaMetrics.GLOBAL.counter("axion.render.skinned_capped", "count").value();
    }

    /** {@return les sommets skinnés sur le CPU à la dernière frame : {@code axion.render.vanilla_skinned_vertices}} */
    /** ADR-192 D10 : la prise s'applique, cède au joueur, reprend, puis se rend ; l'API du client le dit. */
    private static void jugerPriseDeMod() {
        long sommets = sommetsSkinnesVanilla();
        boolean tenue = priseDeMod.granted() && priseDeMod.hold().orElseThrow().active() && sommets > 0
                && AxionApi.get().quality().subsystem("skinning").orElseThrow().forced();
        AxionRenderPass.quality().force(QualitySubsystem.SKINNING, QualityLevel.MEDIUM);
        QualityForceResult autre = AxionApi.get().forceQuality("axion_banc_bis", "skinning", 4);
        boolean devant = tenue && !priseDeMod.hold().orElseThrow().active()
                && autre.status() == QualityForceResult.Status.PLAYER_FORCED;
        AxionRenderPass.quality().auto(QualitySubsystem.SKINNING);
        boolean reprise = tenue && priseDeMod.hold().orElseThrow().active();
        priseDeMod.hold().ifPresent(QualityHold::release);
        boolean rendue = tenue && priseDeMod.hold().orElseThrow().released()
                && !AxionApi.get().quality().subsystem("skinning").orElseThrow().forced();
        RAPPORT.noter("ADR-192 D10, prise d'un mod", tenue && devant && reprise && rendue, String.format(Locale.ROOT,
                "%s %s, %d sommets au CPU ; devant le joueur : %s ; reprise : %b ; rendue : %b",
                priseDeMod.status(), priseDeMod.message(), sommets, autre.status(), reprise, rendue));
    }

    private static long sommetsSkinnesVanilla() {
        return dev.axion.diag.JavaMetrics.GLOBAL.gauge("axion.render.vanilla_skinned_vertices", "count").value();
    }

    /**
     * {@return les retenus laissés au repos par {@code render.vanilla_max_skinned_vertices} depuis le lancement :
     * {@code axion.render.vanilla_skinned_capped}}
     */
    private static long plafonnesVanilla() {
        return dev.axion.diag.JavaMetrics.GLOBAL.counter("axion.render.vanilla_skinned_capped", "count").value();
    }

    /**
     * {@return les bras que {@code render.vanilla_max_skinned_vertices} laisse skinner, au plus ceux que le natif
     * dote d'une palette (R-791) ; -1 tant que les sommets d'un bras ne sont pas relevés}
     */
    private static long brasSkinnesVanilla() {
        return sommetsParBras <= 0
                ? -1
                : Math.min(PLAFOND_SKINNES, AxionRenderPass.vanillaMaxSkinnedVertices() / sommetsParBras);
    }

    /**
     * T-908 au natif, partie skinning (ADR-155, tranche 5), et R-742 au vanilla (tranche 6a) : la silhouette du bras
     * plié couvre la boîte que projettent ses sommets skinnés par cette référence — chacun porté par ses os, au
     * coude plié d'un quart de tour autour de z, puis posé à la place du bras —, à {@link #ECART_BOITE} pixels
     * près. La déformation se compose avec les os sur la tôle ({@link #jugerTolePliee}).
     *
     * @param id l'identifiant noté au rapport
     * @param ou où le backend skinne : « au GPU », « sur le CPU »
     */
    private static void jugerBrasPlie(String id, String ou, CapturesDuBanc.Capture plie, Vue vue) {
        brasPlie = plie;
        CapturesDuBanc.Masque masque = CapturesDuBanc.masque(fondBras, plie);
        List<Vector3f> sommets = new ArrayList<>();
        for (float x : new float[] {-0.5f, 0.5f}) {
            for (float y : new float[] {0f, 2 * BRAS_SOCLE}) {
                for (float z : new float[] {-0.5f, 0.5f}) {
                    sommets.add(new Vector3f(x, y, z));
                }
            }
        }
        // Le coude pivote autour de (0, pied + segment, 0) : un sommet du milieu à moitié, du haut en entier.
        float coude = BRAS_PIED + BRAS_SEGMENT;
        for (float x : new float[] {-BRAS_DEMI, BRAS_DEMI}) {
            for (float z : new float[] {-BRAS_DEMI, BRAS_DEMI}) {
                for (int rang = 0; rang < 3; rang++) {
                    float y = BRAS_PIED + rang * BRAS_SEGMENT;
                    Vector3f repos = new Vector3f(x, y, z);
                    Vector3f plieCoude = new Vector3f(-(y - coude), coude + x, z);
                    float poids = rang * 0.5f;
                    sommets.add(new Vector3f(repos).mul(1 - poids).add(new Vector3f(plieCoude).mul(poids)));
                }
            }
        }
        int[] attendue = boiteProjetee(sommets, bras, plie, vue);
        int ecart = ecart(masque, attendue);
        RAPPORT.noter(id, masque.nombre() >= aire(attendue) / 4 && ecart <= ECART_BOITE, String.format(
                Locale.ROOT, "bras plié skinné %s : %d px, boîte %s ; référence projetée %s (écart %d, %d tolérés)",
                ou, masque.nombre(), Arrays.toString(masque.boite()), Arrays.toString(attendue), ecart, ECART_BOITE));
    }

    /** {@return la boîte à l'écran, en pixels, de sommets donnés dans le repère d'une assembly} */
    private static int[] boiteProjetee(List<Vector3f> sommets, AxionEntity assembly, CapturesDuBanc.Capture capture, Vue vue) {
        Quaternionf pose = assembly.bodyRotation();
        Vec3 origine = assembly.position();
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (Vector3f sommet : sommets) {
            Vector3f monde = pose.transform(new Vector3f(sommet));
            float[] ecran = projeter(vue, origine.add(monde.x, monde.y, monde.z), capture.largeur(), capture.hauteur());
            minX = Math.min(minX, ecran[0]);
            minY = Math.min(minY, ecran[1]);
            maxX = Math.max(maxX, ecran[0]);
            maxY = Math.max(maxY, ecran[1]);
        }
        return new int[] {
            (int) Math.ceil(minX - 0.5f), (int) Math.ceil(minY - 0.5f),
            (int) Math.floor(maxX - 0.5f), (int) Math.floor(maxY - 0.5f)
        };
    }

    /**
     * ADR-155, tranche 6b : allumés sur le bras plié, {@code bones}, {@code nodes} et {@code pivots} reçoivent chacun
     * sa plage du contexte de rendu ; et l'os de l'épaule au coude se voit à travers la peau — au milieu de la
     * colonne, où il passe, l'image n'est plus celle du bras sans overlay.
     */
    private static void jugerOverlaysDuBras(CapturesDuBanc.Capture avec, Vue vue) {
        java.util.Map<Integer, Integer> plages = AxionRenderPass.debugRangesByOverlay();
        int os = plages.getOrDefault(dev.axion.debug.DebugOverlays.Overlay.BONES.rank(), 0);
        int nodes = plages.getOrDefault(dev.axion.debug.DebugOverlays.Overlay.NODES.rank(), 0);
        int pivots = plages.getOrDefault(dev.axion.debug.DebugOverlays.Overlay.PIVOTS.rank(), 0);
        Vector3f milieu = bras.bodyRotation().transform(new Vector3f(0f, BRAS_PIED + BRAS_SEGMENT / 2, 0f));
        float[] ecran = projeter(vue, bras.position().add(milieu.x, milieu.y, milieu.z), avec.largeur(), avec.hauteur());
        int cx = (int) Math.floor(ecran[0]);
        int cy = (int) Math.floor(ecran[1]);
        int changes = 0;
        for (int y = Math.max(0, cy - 1); y <= Math.min(avec.hauteur() - 1, cy + 1); y++) {
            for (int x = Math.max(0, cx - 1); x <= Math.min(avec.largeur() - 1, cx + 1); x++) {
                if (avec.pixel(x, y) != brasPlie.pixel(x, y)) {
                    changes++;
                }
            }
        }
        RAPPORT.noter("ADR-155, overlays", os > 0 && nodes > 0 && pivots > 0 && changes > 0, String.format(Locale.ROOT,
                "plages reçues du rendu : bones %d, nodes %d, pivots %d ; au milieu de l'os, à travers la peau, %d pixel(s)"
                        + " changé(s) sur 9 autour de (%d, %d)", os, nodes, pivots, changes, cx, cy));
    }

    /**
     * T-493 (R-742) : au-delà de {@code render.vanilla_max_skinned_vertices}, les bras les plus lointains restent au
     * repos ; les sommets skinnés de la frame tiennent sous le plafond, et la métrique compte les bras laissés.
     */
    private static void jugerT493() {
        long plafond = AxionRenderPass.vanillaMaxSkinnedVertices();
        long attendus = brasSkinnesVanilla();
        long skinnes = skinnes();
        long sommets = sommetsSkinnesVanilla();
        long laisses = plafonnesVanilla() - plafonnesVanillaAvant;
        boolean vert = attendus > 0 && attendus < PLAFOND_SKINNES && skinnes == attendus
                && sommets == skinnes * sommetsParBras && sommets <= plafond && laisses > 0;
        RAPPORT.noter("T-493", vert, String.format(Locale.ROOT,
                "%d bras pliés en vue, %d sommets skinnés par bras : %d skinnés sur le CPU (%d attendus), %d sommets"
                        + " (render.vanilla_max_skinned_vertices = %d) ; %d laissé(s) au repos depuis le relevé",
                PLAFOND_SKINNES + 1, sommetsParBras, skinnes, attendus, sommets, plafond, laisses));
    }

    /**
     * T-541 (ADR-155 D7) : le repli UBO paginé donne l'image du chemin TBO, pixel pour pixel — sur 65 bras
     * pliés, dont les 64 palettes s'étalent dans la table, chacune dans sa page.
     */
    private static void jugerT541(CapturesDuBanc.Capture ubo) {
        int ecarts = CapturesDuBanc.masque(brasTbo, ubo).nombre();
        boolean replie = AxionRenderPass.paletteUbo();
        RAPPORT.noter("T-541", replie && ecarts == 0, String.format(Locale.ROOT,
                "palettes lues par pages d'UBO : %s ; %d pixel(s) différent(s) du chemin TBO (0 attendu)",
                replie ? "oui" : "non", ecarts));
    }

    /** T-542 (ADR-155 D7, R-791) : au-delà du plafond, la pose de repos s'applique et la métrique le compte. */
    private static void jugerT542() {
        long skinnes = skinnes();
        long plafonnes = plafonnes() - plafonnesAvant;
        RAPPORT.noter("T-542", skinnes == PLAFOND_SKINNES && plafonnes > 0, String.format(Locale.ROOT,
                "%d bras pliés en vue : %d skinnés (skinning à Q-3, %d instances), %d laissé(s) au repos"
                        + " depuis le relevé", PLAFOND_SKINNES + 1, skinnes, PLAFOND_SKINNES, plafonnes));
    }

    /** {@return la couche 0 de la glissière au client, telle que son plus récent snapshot la porte} */
    private static dev.axion.net.AnimationLayers.Layer coucheAuClient(Minecraft minecraft) {
        return minecraft.level.getEntity(glissiere.getId()) instanceof AxionEntity auClient
                ? auClient.animationState().layer(0)
                : dev.axion.net.AnimationLayers.Layer.EMPTY;
    }

    /**
     * ADR-155, tranche 4 : poussé, le coulisseau élargit la silhouette de la glissière d'au moins
     * {@link #ELARGISSEMENT} pixels ; arrêtée, la silhouette retrouve sa boîte du repos à un pixel près, et
     * l'image ne s'en écarte que des arrondis des matrices du natif — un cinquantième de la silhouette au plus.
     */
    private static void jugerAnimation(CapturesDuBanc.Capture arretee) {
        CapturesDuBanc.Masque repos = CapturesDuBanc.masque(fondGlissiere, reposGlissiere);
        CapturesDuBanc.Masque animee = CapturesDuBanc.masque(fondGlissiere, animeeGlissiere);
        CapturesDuBanc.Masque retour = CapturesDuBanc.masque(fondGlissiere, arretee);
        int restes = CapturesDuBanc.masque(reposGlissiere, arretee).nombre();
        int largeurRepos = repos.maxX() - repos.minX();
        int largeurAnimee = animee.maxX() - animee.minX();
        boolean visible = repos.nombre() > 0;
        boolean poussee = largeurAnimee >= largeurRepos + ELARGISSEMENT;
        boolean revenue = retour.nombre() > 0 && ecart(retour, repos.boite()) <= 1 && restes <= repos.nombre() / 50;
        RAPPORT.noter("ADR-155, animation", visible && poussee && revenue, String.format(Locale.ROOT,
                "au repos : %d px, boîte %s ; poussé : %d px, boîte %s (largeur %d → %d, %d attendus de plus) ;"
                        + " arrêtée : boîte %s, %d px différents du repos (%d tolérés)",
                repos.nombre(), Arrays.toString(repos.boite()), animee.nombre(), Arrays.toString(animee.boite()),
                largeurRepos, largeurAnimee, ELARGISSEMENT, Arrays.toString(retour.boite()), restes,
                repos.nombre() / 50));
    }

    /** {@return vrai si l'assembly {@code id} est au monde du client, et toutes dessinées avec leur asset} */
    private static boolean rendu(Minecraft minecraft, int attendues, int id) {
        AxionRenderPass.FrameStats frame = AxionRenderPass.lastFrame();
        return minecraft.level.getEntity(id) != null
                && frame.assemblies() == attendues
                && frame.withAsset() == attendues;
    }

    /** {@return le pied d'un panneau, à côté du cube, décalé le long de z} */
    private static Vec3 positionPanneau(double dz) {
        return positionCube().add(0.0, 0.0, dz);
    }

    /** {@return où lâcher l'assembly de T-410 : six blocs au-dessus du sol, à l'écart de la scène} */
    private static Vec3 positionChute() {
        return new Vec3(6.5, surface + 6.0, 6.5);
    }

    private static Vec3 positionCube() {
        return new Vec3(-3.5, surface, 0.5);
    }

    /** {@return où poser la charnière : plus loin que le cube, sur le côté, à un bloc et quart du sol} */
    private static Vec3 positionCharniere() {
        return new Vec3(-6.5, surface + 1.25, 3.0);
    }

    /** {@return vrai si b est à la butée au serveur : un demi-radian de rotation relative à la racine} */
    private static boolean aLaButee() {
        List<AxionEntity.BodyPose> corps = charniere.secondaryBodies();
        if (corps.size() != 1) {
            return false;
        }
        Quaternionf relative = charniere.bodyRotation().conjugate().mul(corps.get(0).rotation());
        double angle = 2 * Math.acos(Math.min(1.0, Math.abs(relative.w)));
        return Math.abs(angle - 0.5) < 0.03;
    }

    /** {@return vrai si le client tient le second corps de la charnière, prêt à le dessiner} */
    private static boolean corpsDessines(Minecraft minecraft) {
        return minecraft.level.getEntity(charniere.getId()) instanceof AxionEntity client
                && client.renderPose(0f).bodies().size() == 1;
    }

    /**
     * Les poses de la charnière au serveur : celle de son corps racine, et celle de {@code b}.
     *
     * @param racine position monde du corps racine
     * @param rotationRacine son orientation
     * @param b position monde de {@code b}
     * @param rotationB son orientation
     */
    private record PosesCharniere(Vec3 racine, Quaternionf rotationRacine, Vec3 b, Quaternionf rotationB) {

        static PosesCharniere de(AxionEntity charniere) {
            AxionEntity.BodyPose b = charniere.secondaryBodies().get(0);
            return new PosesCharniere(charniere.position(), charniere.bodyRotation(), new Vec3(b.x(), b.y(), b.z()),
                    new Quaternionf(b.rotation()));
        }
    }

    static void viser(float nouveauLacet, float nouveauTangage) {
        lacet = nouveauLacet;
        tangage = nouveauTangage;
        cameraFixee = true;
    }

    private static void fixerLaCamera(Minecraft minecraft) {
        if (cameraFixee && minecraft.player != null) {
            minecraft.player.setYRot(lacet);
            minecraft.player.yRotO = lacet;
            minecraft.player.setXRot(tangage);
            minecraft.player.xRotO = tangage;
            minecraft.player.setYHeadRot(lacet);
            minecraft.player.yHeadRotO = lacet;
        }
    }

    // --- Jugements -------------------------------------------------------------------------------

    private static void jugerBackend() {
        BackendSelection.Kind actif = AxionRenderPass.activeBackend();
        BackendSelection.Kind attendu = switch (BACKEND_DEMANDE == null ? "auto" : BACKEND_DEMANDE) {
            case "native" -> BackendSelection.Kind.NATIVE;
            case "vanilla" -> BackendSelection.Kind.VANILLA;
            default -> null;
        };
        RAPPORT.noter("backend", actif != null && (attendu == null || actif == attendu), String.format(Locale.ROOT,
                "backend %s actif, %s demandé", actif, BACKEND_DEMANDE == null ? "auto" : BACKEND_DEMANDE));
    }

    /**
     * T-490 : Oculus est chargé et son shaderpack en usage ; la sélection automatique — aucun backend
     * n'est imposé — a retenu le vanilla, pour cette raison, et le natif n'a jamais démarré.
     */
    private static void jugerT490() {
        String raison = raisonDuChoix();
        String attendue = BackendSelection.select("auto", true, true).reason();
        boolean oculus = ModList.get().isLoaded("oculus");
        boolean pack = shaderpackEnUsage();
        boolean vert = oculus && pack && BACKEND_DEMANDE == null
                && AxionRenderPass.activeBackend() == BackendSelection.Kind.VANILLA
                && attendue.equals(raison) && AxionRenderPass.nativeGlObjects() == 0;
        RAPPORT.noter("T-490", vert, String.format(Locale.ROOT,
                "Oculus %s, shaderpack %s ; backend %s demandé, %s retenu (« %s ») ; %d objet(s) GL du natif",
                oculus ? "chargé" : "ABSENT", pack ? "en usage" : "INACTIF",
                BACKEND_DEMANDE == null ? "auto" : BACKEND_DEMANDE, AxionRenderPass.activeBackend(), raison,
                AxionRenderPass.nativeGlObjects()));
    }

    /**
     * {@return vrai si Oculus dit un shaderpack en usage} Lu par réflexion sur l'API v0 d'Iris,
     * qu'Oculus embarque : le banc n'est pas compilé contre lui, et AXION n'en dépend pas.
     */
    private static boolean shaderpackEnUsage() {
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object instance = api.getMethod("getInstance").invoke(null);
            return (Boolean) api.getMethod("isShaderPackInUse").invoke(instance);
        } catch (ReflectiveOperationException absente) {
            return false;
        }
    }

    /**
     * Active ou coupe le shaderpack par l'API v0 d'Iris, comme le ferait le joueur (ADR-129). Par
     * réflexion : le banc n'est pas compilé contre Oculus.
     */
    private static void activerLeShaderpack(boolean actif) {
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object instance = api.getMethod("getInstance").invoke(null);
            Object config = api.getMethod("getConfig").invoke(instance);
            Class.forName("net.irisshaders.iris.api.v0.IrisApiConfig")
                    .getMethod("setShadersEnabledAndApply", boolean.class)
                    .invoke(config, actif);
        } catch (ReflectiveOperationException injoignable) {
            throw new IllegalStateException("API d'Iris injoignable", injoignable);
        }
    }

    /** {@return la raison du dernier choix de backend, telle que le runtime la tient} */
    private static String raisonDuChoix() {
        AxionRuntime runtime = RuntimeAccess.get();
        RenderCapabilities matrice = runtime == null ? null : runtime.renderCapabilities();
        return matrice == null ? "aucune" : matrice.selection().reason();
    }

    /**
     * R-1490, ADR-129 : pack coupé, le choix refait retient le natif pour la raison d'un
     * {@code auto} ordinaire, le natif tient ses objets GL et dessine le cube — à sa place, hors du
     * pack, donc avec son bleu ; pack rétabli, le vanilla revient pour la raison du shaderpack, et
     * le natif n'a plus aucun objet GL (R-744).
     */
    private static void jugerChangementDePack() {
        CapturesDuBanc.Masque masque = CapturesDuBanc.masque(packCoupeSans, packCoupeAvec);
        int[] attendu = boiteAttendue(vuePackCoupe, HUITIEME_DE_TOUR, packCoupeAvec.largeur(), packCoupeAvec.hauteur());
        int ecart = ecart(masque, attendu);
        int bleu = CapturesDuBanc.bleuMaximal(packCoupeAvec, masque);
        boolean natif = !packCoupeEnUsage && backendPackCoupe == BackendSelection.Kind.NATIVE
                && BackendSelection.select("auto", true, false).reason().equals(raisonPackCoupe) && objetsPackCoupe > 0;
        boolean dessine = masque.nombre() >= aire(attendu) / 2 && ecart <= ECART_BOITE && bleu > BLEU_DU_PACK;
        String raisonRetablie = raisonDuChoix();
        boolean retabli = shaderpackEnUsage() && AxionRenderPass.activeBackend() == BackendSelection.Kind.VANILLA
                && BackendSelection.select("auto", true, true).reason().equals(raisonRetablie)
                && AxionRenderPass.nativeGlObjects() == 0;
        RAPPORT.noter("R-1490, changement de shaderpack", natif && dessine && retabli, String.format(Locale.ROOT,
                "pack coupé (%s) : %s retenu (« %s »), %d objet(s) GL du natif ; cube : %d px, boîte %s pour %s"
                        + " attendue (écart %d), bleu le plus fort %d (hors du pack : plus de %d) ; pack rétabli (%s) :"
                        + " %s retenu (« %s »), %d objet(s) GL du natif",
                packCoupeEnUsage ? "ENCORE EN USAGE" : "plus en usage", backendPackCoupe, raisonPackCoupe,
                objetsPackCoupe, masque.nombre(), Arrays.toString(masque.boite()), Arrays.toString(attendu), ecart,
                bleu, BLEU_DU_PACK, shaderpackEnUsage() ? "en usage" : "INACTIF", AxionRenderPass.activeBackend(),
                raisonRetablie, AxionRenderPass.nativeGlObjects()));
    }

    /**
     * T-480 : sous le shaderpack, le cube est visible et orienté — sa silhouette tombe dans la boîte
     * de sa projection, droit puis tourné —, et c'est le shaderpack qui l'éclaire : ses pixels sortent
     * de ses programmes, au bleu nul, et la nuit l'assombrit par sa lightmap.
     */
    private static void jugerT480() {
        CapturesDuBanc.Masque masqueDroit = CapturesDuBanc.masque(fond, droit);
        CapturesDuBanc.Masque masqueTourne = CapturesDuBanc.masque(fond, tourne);
        int[] attenduDroit = boiteAttendue(vueDroit, IDENTITE, droit.largeur(), droit.hauteur());
        int[] attenduTourne = boiteAttendue(vueTourne, HUITIEME_DE_TOUR, tourne.largeur(), tourne.hauteur());
        int ecartDroit = ecart(masqueDroit, attenduDroit);
        int ecartTourne = ecart(masqueTourne, attenduTourne);
        boolean visible = masqueDroit.nombre() >= aire(attenduDroit) / 2 && ecartDroit <= ECART_BOITE;
        boolean orientee = masqueTourne.nombre() >= aire(attenduTourne) / 2 && ecartTourne <= ECART_BOITE;
        int bleuDroit = CapturesDuBanc.bleuMaximal(droit, masqueDroit);
        int bleuTourne = CapturesDuBanc.bleuMaximal(tourne, masqueTourne);
        boolean parLePack = bleuDroit >= 0 && bleuDroit <= BLEU_DU_PACK && bleuTourne >= 0 && bleuTourne <= BLEU_DU_PACK;
        double jour = CapturesDuBanc.luminance(tourne, masqueTourne);
        double nuit = CapturesDuBanc.luminance(minuit, masqueTourne);
        boolean eclairee = jour >= 20.0 && nuit < 0.8 * jour;
        RAPPORT.noter("T-480", visible && orientee && parLePack && eclairee, String.format(Locale.ROOT,
                "droit : %d px, boîte %s pour %s attendue (écart %d) ; tourné : %d px, boîte %s pour %s attendue"
                        + " (écart %d) ; bleu le plus fort du cube %d puis %d (%d au plus : sorti du shaderpack) ;"
                        + " midi %.1f, minuit %.1f",
                masqueDroit.nombre(), Arrays.toString(masqueDroit.boite()), Arrays.toString(attenduDroit), ecartDroit,
                masqueTourne.nombre(), Arrays.toString(masqueTourne.boite()), Arrays.toString(attenduTourne),
                ecartTourne, bleuDroit, bleuTourne, BLEU_DU_PACK, jour, nuit));
    }

    private static void jugerT470(CapturesDuBanc.Capture encore) {
        int instables = CapturesDuBanc.masque(avec, encore).nombre();
        int ecarts = CapturesDuBanc.masque(avec, sans).nombre();
        boolean dessinees = passesAvec.assemblies() == DERRIERE.size() && passesAvec.withAsset() == DERRIERE.size();
        RAPPORT.noter("T-470", dessinees && instables == 0 && ecarts == 0, String.format(Locale.ROOT,
                "%d assembly(s) dessinée(s) hors champ avec leur asset ; %d pixel(s) différent(s) avec et sans"
                        + " les passes d'AXION, %d entre deux captures avec (scène stable : 0 attendu)",
                passesAvec.withAsset(), ecarts, instables));
    }

    private static void jugerT474() {
        CapturesDuBanc.Masque masqueDroit = CapturesDuBanc.masque(fond, droit);
        CapturesDuBanc.Masque masqueTourne = CapturesDuBanc.masque(fond, tourne);
        int[] attenduDroit = boiteAttendue(vueDroit, IDENTITE, droit.largeur(), droit.hauteur());
        int[] attenduTourne = boiteAttendue(vueTourne, HUITIEME_DE_TOUR, tourne.largeur(), tourne.hauteur());
        int ecartDroit = ecart(masqueDroit, attenduDroit);
        int ecartTourne = ecart(masqueTourne, attenduTourne);
        boolean visible = masqueDroit.nombre() >= aire(attenduDroit) / 2 && ecartDroit <= ECART_BOITE;
        boolean orientee = masqueTourne.nombre() >= aire(attenduTourne) / 2 && ecartTourne <= ECART_BOITE;

        // Éclairée : le dessus et les côtés visibles du cube tourné n'ont pas la même luminance,
        // et la nuit l'assombrit.
        double[] faces = luminancesDesFaces(tourne, vueTourne);
        boolean ombree = faces.length > 1;
        for (int i = 1; i < faces.length; i++) {
            ombree &= Math.abs(faces[0] - faces[i]) >= 4.0;
        }
        double jour = CapturesDuBanc.luminance(tourne, masqueTourne);
        double nuit = CapturesDuBanc.luminance(minuit, masqueTourne);
        boolean assombrie = nuit < 0.8 * jour;

        RAPPORT.noter("T-474", visible && orientee && ombree && assombrie, String.format(Locale.ROOT,
                "droit : %d px, boîte %s pour %s attendue (écart %d) ; tourné : %d px, boîte %s pour %s attendue"
                        + " (écart %d) ; luminance du dessus puis des côtés %s ; midi %.1f, minuit %.1f",
                masqueDroit.nombre(), Arrays.toString(masqueDroit.boite()), Arrays.toString(attenduDroit), ecartDroit,
                masqueTourne.nombre(), Arrays.toString(masqueTourne.boite()), Arrays.toString(attenduTourne),
                ecartTourne, Arrays.toString(arrondir(faces)), jour, nuit));
    }

    /**
     * ADR-151 D9 : la silhouette de la charnière est la boîte des deux cubes à leurs poses du serveur, b penché.
     * Celle de l'asset au repos, b à l'horizontale, doit s'en écarter : sans quoi le jugement ne départagerait
     * pas un dessin par corps d'un dessin rigide.
     */
    private static void jugerD9(CapturesDuBanc.Capture capture, Vue vue) {
        CapturesDuBanc.Masque masque = CapturesDuBanc.masque(fondCharniere, capture);
        PosesCharniere p = posesCharniere;
        Vector3f decalage = new Quaternionf(p.rotationRacine()).transform(new Vector3f(2f, 0f, 0f));
        Vec3 bAuRepos = p.racine().add(decalage.x, decalage.y, decalage.z);
        int[] attendue = boiteDesCubes(vue, capture, p.racine(), p.rotationRacine(), p.b(), p.rotationB());
        int[] rigide = boiteDesCubes(vue, capture, p.racine(), p.rotationRacine(), bAuRepos, p.rotationRacine());
        int ecart = ecart(masque, attendue);
        int ecartRigide = ecart(masque, rigide);
        // ADR-151 D8 : le client tient aussi l'état du joint, ni rompu ni grippé.
        dev.axion.net.AssemblyState.JointBits joints =
                Minecraft.getInstance().level.getEntity(charniere.getId()) instanceof AxionEntity client
                        ? client.jointBits()
                        : dev.axion.net.AssemblyState.JointBits.NONE;
        boolean jointRecu = joints.count() == 1 && joints.flags(0) == 0;
        boolean vert = masque.nombre() >= aire(attendue) / 4 && ecart <= ECART_BOITE && ecartRigide > ECART_BOITE
                && jointRecu;
        RAPPORT.noter("ADR-151 D9", vert, String.format(Locale.ROOT,
                "%d px, boîte %s pour %s attendue, b à sa pose (écart %d) ; au repos, b à l'horizontale, %s"
                        + " (écart %d) ; joints au client : %s",
                masque.nombre(), Arrays.toString(masque.boite()), Arrays.toString(attendue), ecart,
                Arrays.toString(rigide), ecartRigide, joints));
    }

    private static void jugerT471() {
        long pendantLesPasses = GlStateCheck.errors() - erreursPassesAvant;
        long avantLesPasses = GlStateCheck.errorsBeforePasses() - erreursAvantPassesAvant;
        long total = erreursFrames + pendantLesPasses + avantLesPasses;
        RAPPORT.noter("T-471", framesComptees >= FRAMES_T471 && total == 0, String.format(Locale.ROOT,
                "%d frame(s) avec AXION, %d erreur(s) GL (%d dans ses passes) ; %d frame(s) sans AXION avant,"
                        + " %d erreur(s)",
                framesComptees, total, pendantLesPasses, FRAMES_SANS_AXION, erreursSansAxion));
    }

    private static void jugerT503EtT510() {
        int fermees = AxionRenderPass.nativeCloses() - fermetures;
        int laisses = AxionRenderPass.nativeGlObjectsLeftAtLastClose();
        int nouveaux = AxionRenderPass.backendStarts() - demarrages;
        int avant = objetsNatif.get(0);
        int apres = AxionRenderPass.nativeGlObjects();
        objetsNatif.add(apres);
        AxionRenderPass.FrameStats passe = AxionRenderPass.lastFrame();
        RAPPORT.noter("T-503", fermees == 1 && laisses == 0 && apres == avant && passe.withAsset() == passe.assemblies(),
                String.format(Locale.ROOT,
                        "rechargement des ressources : %d fermeture(s) du natif, %d objet(s) GL laissé(s) en vie ;"
                                + " %d objet(s) avant, %d reconstruit(s) ; %d assembly(s) sur %d redessinée(s) avec leur"
                                + " asset",
                        fermees, laisses, avant, apres, passe.withAsset(), passe.assemblies()));
        statsRelecture = AxionRenderPass.nativeShaderStats();
        BackendSelection.Kind actif = AxionRenderPass.activeBackend();
        RAPPORT.noter("T-510", nouveaux == 1 && actif == BackendSelection.Kind.NATIVE, String.format(Locale.ROOT,
                "%d démarrage(s) du backend au rechargement, shaders relus du JAR et recompilés ; backend %s",
                nouveaux, actif));
    }

    /**
     * ADR-146 §2 (§31.1) : sous le natif, le temps GPU des deux passes qui dessinent en GL est connu,
     * lu quelques frames après elles sans attendre le GPU. Les durées sont celles du poste ou du
     * rendu logiciel de la CI : elles ne se publient pas (R-2252), seul leur caractère connu est jugé.
     */
    private static void jugerTempsGpu() {
        long opaque = AxionRenderPass.gpuPassNanos(GpuPassTimings.Pass.OPAQUE);
        long translucide = AxionRenderPass.gpuPassNanos(GpuPassTimings.Pass.TRANSLUCENT);
        RAPPORT.noter("temps GPU par passe", opaque > 0 && translucide > 0, String.format(Locale.ROOT,
                "backend %s ; passe opaque : %s ; passe translucide : %s",
                AxionRenderPass.activeBackend(), connu(opaque), connu(translucide)));
    }

    /**
     * T-550 (amendement A1 d'ADR-121) : chacun des sept overlays a rendu au moins une plage au
     * dernier tick — colliders, AABB, axes et centre de masse du cube, ses contacts au sol et
     * leurs normales, les tuiles du monde autour de lui.
     */
    private static void jugerOverlays() {
        java.util.Map<Integer, Integer> plages = AxionRenderPass.debugRangesByOverlay();
        StringBuilder detail = new StringBuilder();
        boolean vert = true;
        for (dev.axion.debug.DebugOverlays.Overlay overlay : dev.axion.debug.DebugOverlays.Overlay.values()) {
            // Ni joint ni véhicule dans cette scène ; les overlays des roues se testent à part (ADR-159).
            if (overlay == dev.axion.debug.DebugOverlays.Overlay.JOINTS
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.LIMITS
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.RAYCASTS
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.WHEELS
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.SUSPENSION) {
                // Ils tracent des joints : jugés sur la charnière (ADR-151 D7).
                continue;
            }
            if (overlay.source() == dev.axion.debug.DebugOverlays.Source.RENDER) {
                // Ils tracent l'animation : jugés sur le bras plié (ADR-155, tranche 6b).
                continue;
            }
            if (overlay == dev.axion.debug.DebugOverlays.Overlay.SEATS
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.SUPPORTS) {
                // Aucun siège ni joueur porté dans cette scène : jugés sur le joueur assis (ADR-177 D1) et porté (ADR-178).
                continue;
            }
            if (overlay == dev.axion.debug.DebugOverlays.Overlay.RAILS
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.LEGS) {
                // Ni voie ni patte dans cette scène : ils tracent les bogies sur rail (ADR-218) et les pieds des
                // marcheurs (ADR-219), jugés sur leurs exemples (ExemplesRailsGameTests, DebugOverlaysTest).
                continue;
            }
            if (overlay == dev.axion.debug.DebugOverlays.Overlay.FORCES) {
                // Aucune force dans cette scène : jugé sur le bras tenu (ADR-204 D10).
                continue;
            }
            if (overlay == dev.axion.debug.DebugOverlays.Overlay.DEFORM_LATTICE
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.DEFORM_HEAT
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.STRAIN
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.IMPACTS
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.PARTS
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.DAMAGE_ZONES
                    || overlay == dev.axion.debug.DebugOverlays.Overlay.SUBZONES) {
                // Ni région de déformation, ni part, ni zone, ni choc dans cette scène : jugés sur la tôle cabossée (ADR-249).
                continue;
            }
            int n = plages.getOrDefault(overlay.rank(), 0);
            vert &= n > 0;
            detail.append(detail.length() == 0 ? "" : ", ").append(overlay.commandName()).append(' ').append(n);
        }
        RAPPORT.noter("overlays de debug", vert, "plages reçues : " + detail);
    }

    /**
     * ADR-151 D7 : allumés sur la charnière, {@code joints} et {@code limits} reçoivent chacun sa plage du
     * natif, et la dessinent ; une erreur au dessin se journalise, et le verdict « erreurs AXION » la voit.
     */
    private static void jugerD7() {
        java.util.Map<Integer, Integer> plages = AxionRenderPass.debugRangesByOverlay();
        int joints = plages.getOrDefault(dev.axion.debug.DebugOverlays.Overlay.JOINTS.rank(), 0);
        int limits = plages.getOrDefault(dev.axion.debug.DebugOverlays.Overlay.LIMITS.rank(), 0);
        RAPPORT.noter("ADR-151 D7", joints > 0 && limits > 0, String.format(Locale.ROOT,
                "plages reçues sur la charnière : joints %d, limits %d", joints, limits));
    }

    /** {@return ce qu'on sait d'un temps GPU de passe, sans le chiffre} */
    private static String connu(long nanos) {
        return nanos < 0 ? "hors du natif" : nanos == 0 ? "inconnu" : "connu";
    }

    /**
     * T-477 et T-532 (§19.13, ADR-154) : 200 copies en au plus 3 appels de dessin — l'écart d'appels avec la scène sans elles,
     * toutes dessinées.
     */
    private static void jugerT477() {
        int appels = AxionRenderPass.nativeDrawCalls();
        int dessinees = AxionRenderPass.lastFrame().assemblies() - dessineesSansCopies;
        int ecart = appels - appelsSansCopies;
        boolean vert = dessinees == copies.size() && appelsSansCopies >= 0 && ecart <= 3;
        RAPPORT.noter("T-477", vert, String.format(Locale.ROOT,
                "%d copies posées, %d dessinées ; %d appels de dessin sans elles, %d avec : %+d (au plus 3)",
                copies.size(), dessinees, appelsSansCopies, appels, ecart));
    }

    /**
     * T-478 et T-532 (§19.13, R-781, ADR-154) : le chemin non instancié, forcé par un seuil plus grand que toute série, rend
     * l'image du chemin instancié, pixel pour pixel.
     */
    private static void jugerT478(CapturesDuBanc.Capture direct, List<double[]> poses) {
        CapturesDuBanc.Masque ecart = CapturesDuBanc.masque(copiesInstanciees, direct);
        int appels = AxionRenderPass.nativeDrawCalls();
        int bougees = 0;
        double place = 0;
        double rotation = 0;
        for (int i = 0; i < poses.size(); i++) {
            double[] avant = i < posesInstanciees.size() ? posesInstanciees.get(i) : new double[7];
            double[] apres = poses.get(i);
            bougees += java.util.Arrays.equals(avant, apres) ? 0 : 1;
            for (int k = 0; k < apres.length; k++) {
                double pas = Math.abs(apres[k] - avant[k]);
                place = k < 3 ? Math.max(place, pas) : place;
                rotation = k < 3 ? rotation : Math.max(rotation, pas);
            }
        }
        // Deux chemins ne se comparent que sur la même scène : une copie qui bouge entre les deux images fausse le compte.
        boolean vert = ecart.nombre() == 0 && appels - appelsSansCopies >= copies.size()
                && poses.size() == copies.size() && bougees == 0;
        RAPPORT.noter("T-478", vert, String.format(Locale.ROOT,
                "chemin non instancié : %d appels de dessin (%+d sur la scène sans copies) ; %d pixel(s) différent(s)"
                        + " de l'image instanciée ; %d copie(s) bougée(s) d'une image à l'autre, de %.6f bloc et %.6f de"
                        + " quaternion au plus",
                appels, appels - appelsSansCopies, ecart.nombre(), bougees, place, rotation));
    }

    /**
     * {@return si toutes les copies dorment et si, au client, aucune n'a changé de pose depuis {@value #TICKS_IMMOBILES}
     * ticks} Une assembly endormie part à 2 Hz (R-1662) : deux périodes, et sa dernière pose est arrivée.
     */
    private static boolean copiesImmobiles(Minecraft mc) {
        List<double[]> poses = posesDesCopies(mc);
        boolean egales = poses.size() == posesSuivies.size();
        for (int i = 0; egales && i < poses.size(); i++) {
            egales = java.util.Arrays.equals(poses.get(i), posesSuivies.get(i));
        }
        if (!egales || !copies.stream().allMatch(AxionEntity::asleep)) {
            posesSuivies = poses;
            posesDepuis = ticks;
        }
        return poses.size() == copies.size() && ticks - posesDepuis >= TICKS_IMMOBILES;
    }

    /** {@return la place et la rotation de chaque copie, telles que le client les tient} */
    private static List<double[]> posesDesCopies(Minecraft mc) {
        List<double[]> poses = new ArrayList<>();
        for (AxionEntity copie : copies) {
            if (mc.level.getEntity(copie.getId()) instanceof AxionEntity vue) {
                var q = vue.orientation();
                poses.add(new double[] {vue.getX(), vue.getY(), vue.getZ(), q.x(), q.y(), q.z(), q.w()});
            }
        }
        return poses;
    }

    /**
     * T-907 et T-533 (§19.13, R-782, ADR-154) : le chemin indirect (GL 4.3) rend l'image du chemin instancié direct, pixel pour
     * pixel.
     */
    private static void jugerT907(CapturesDuBanc.Capture direct) {
        CapturesDuBanc.Masque ecart = CapturesDuBanc.masque(copiesIndirectes, direct);
        int appels = AxionRenderPass.nativeDrawCalls();
        RAPPORT.noter("T-907", ecart.nombre() == 0, String.format(Locale.ROOT,
                "chemin indirect : %d appels de dessin ; direct instancié : %d ; %d pixel(s) différent(s)",
                appelsIndirects, appels, ecart.nombre()));
    }

    /**
     * T-485 (§19.13) : 100 assemblies visibles — les appels de dessin et les triangles de la frame mesurés, publiés,
     * et tenus sous {@code budgets.max_triangles_frame} et {@code budgets.max_visible_instances}.
     */
    private static void jugerT485() {
        AxionRenderPass.FrameStats frame = AxionRenderPass.lastFrame();
        long triangles = AxionRenderPass.lastTriangles();
        long[] plafonds = AxionRenderPass.frameLimits();
        int appels = AxionRenderPass.nativeDrawCalls();
        boolean vert = frame.assemblies() - dessineesSansCopies == 100
                && appels > 0
                && triangles > 0 && triangles <= plafonds[0]
                && frame.assemblies() <= plafonds[1];
        RAPPORT.noter("T-485", vert, String.format(Locale.ROOT,
                "100 copies et %d assemblies de la scène : %d appels de dessin, %d triangles (plafond %d),"
                        + " %d assemblies dessinées (plafond %d)",
                dessineesSansCopies, appels, triangles, plafonds[0], frame.assemblies(), plafonds[1]));
    }

    /**
     * T-484 (R-750, palier 2) : sous le LOD forcé, les textures d'AXION tiennent au plus la moitié de leurs
     * octets — un mip retiré en rend les trois quarts —, toutes les assemblies dessinées avec leur asset.
     */
    private static void jugerT484() {
        long apres = AxionRenderPass.textureBytes();
        texturesForcees = apres;
        AxionRenderPass.FrameStats frame = AxionRenderPass.lastFrame();
        boolean vert = texturesAvant > 0 && apres > 0 && apres * 2 <= texturesAvant
                && frame.withAsset() == frame.assemblies();
        RAPPORT.noter("T-484", vert, String.format(Locale.ROOT,
                "LOD forcé : textures d'AXION %d → %d octets (%.0f %%) ; %d assemblies dessinées, %d avec leur asset",
                texturesAvant, apres, texturesAvant == 0 ? 0.0 : 100.0 * apres / texturesAvant,
                frame.assemblies(), frame.withAsset()));
    }

    /**
     * ADR-157 D1 : deux glissières jouent le même clip ; la première, devant la caméra, est retenue, la
     * seconde, derrière elle, est écartée. Avant ADR-157, une assembly animée était toujours retenue, sans
     * test : la seconde l'aurait été.
     */
    private static void jugerCullingAnime(Minecraft minecraft) {
        Integer devant = niveau(minecraft, glissiere);
        Integer derriere = niveau(minecraft, glissiereDerriere);
        boolean vert = devant != null && devant >= 0 && derriere != null && derriere < 0;
        RAPPORT.noter("ADR-157 D1", vert, String.format(Locale.ROOT,
                "deux glissières qui jouent « glisse » : devant la caméra %s, derrière elle %s — la première doit être"
                        + " retenue, la seconde écartée",
                devant == null ? "non candidate" : devant < 0 ? "écartée" : "retenue au niveau " + devant,
                derriere == null ? "non candidate" : derriere < 0 ? "écartée" : "retenue au niveau " + derriere));
    }

    /**
     * ADR-157 D2 : deux charnières, chacune de deux corps ; la première, devant la caméra, est retenue, la
     * seconde, derrière elle, est écartée. Avant ADR-157, une assembly dont les corps secondaires ont une pose
     * était toujours retenue, sans test : la seconde l'aurait été.
     */
    private static void jugerCullingArticule(Minecraft minecraft) {
        Integer devant = niveau(minecraft, charniere);
        Integer derriere = niveau(minecraft, charniereDerriere);
        boolean vert = devant != null && devant >= 0 && derriere != null && derriere < 0;
        RAPPORT.noter("ADR-157 D2", vert, String.format(Locale.ROOT,
                "deux charnières à deux corps : devant la caméra %s, derrière elle %s — la première doit être"
                        + " retenue, la seconde écartée",
                devant == null ? "non candidate" : devant < 0 ? "écartée" : "retenue au niveau " + devant,
                derriere == null ? "non candidate" : derriere < 0 ? "écartée" : "retenue au niveau " + derriere));
    }

    /** {@return vrai si le client a reçu cette valeur de la variable du panneau piloté (ADR-163 D3)} */
    private static boolean recue(Minecraft mc, int variable, float valeur) {
        return mc.level.getEntity(panneauPilote.getId()) instanceof AxionEntity auClient
                && auClient.renderPose(mc.getFrameTime()).variables().has(variable)
                && auClient.renderPose(mc.getFrameTime()).variables().value(variable) == valeur;
    }

    /**
     * Donne au gouverneur des préparations de rendu simulées, 16 ms l'une de l'autre sur une horloge en avance,
     * jusqu'à l'état voulu ; le rendu n'est lâché que le temps de la boucle.
     *
     * @return les crans pris à la fin
     */
    private static int menerLaChaine(long prepNanos, Predicate<QualityController> atteint) {
        QualityController qualite = AxionRenderPass.quality();
        qualite.holdRender(false);
        long horloge = System.nanoTime();
        for (int image = 0; image < 100_000 && !atteint.test(qualite); image++) {
            horloge += TimeUnit.MILLISECONDS.toNanos(16);
            qualite.observe(prepNanos, 0, horloge);
        }
        qualite.holdRender(true);
        return qualite.renderDepth();
    }

    /**
     * ADR-192 D3, étape 10 : sous la chaîne menée jusqu'aux détails, la grille annotée disparaît — les pixels qui
     * changent sont ceux que son extinction change, sa silhouette, et couvrent ceux que sa piste cache — ; les crans
     * rendus, le panneau retrouve son image. La silhouette se prend à l'extinction : cachée par sa piste, une partie
     * de la grille éteinte a la couleur du panneau derrière elle.
     */
    private static void jugerDetails() {
        CapturesDuBanc.Masque detail = CapturesDuBanc.masque(apparenceAllume, apparenceSansDetails);
        CapturesDuBanc.Masque silhouette = CapturesDuBanc.masque(apparenceAllume, apparenceEteint);
        CapturesDuBanc.Masque cachee = CapturesDuBanc.masque(apparenceTeint, apparenceCache);
        int communs = 0;
        int reunis = 0;
        int horsDeLaChaine = 0;
        for (int i = 0; i < detail.change().length; i++) {
            communs += detail.change()[i] && silhouette.change()[i] ? 1 : 0;
            reunis += detail.change()[i] || silhouette.change()[i] ? 1 : 0;
            horsDeLaChaine += cachee.change()[i] && !detail.change()[i] ? 1 : 0;
        }
        int ecart = CapturesDuBanc.masque(apparenceAllume, apparenceDetailsRendus).nombre();
        boolean vert = silhouette.nombre() > 0 && cachee.nombre() > 0 && communs * 100 >= reunis * 99
                && horsDeLaChaine * 100 <= cachee.nombre() && ecart * 100 <= silhouette.nombre();
        RAPPORT.noter("ADR-192 D3, détails", vert, String.format(Locale.ROOT,
                "%d crans pris jusqu'aux détails ; %d pixels changés sous la chaîne, %d à la grille éteinte, %d communs"
                        + " sur %d ; %d des %d pixels de la grille cachée par sa piste hors de ceux de la chaîne ;"
                        + " crans rendus, %d pixels d'écart avec le panneau d'avant",
                cransAuxDetails, detail.nombre(), silhouette.nombre(), communs, reunis, horsDeLaChaine,
                cachee.nombre(), ecart));
    }

    /** {@return la moyenne de chaque composante, rouge, vert, bleu, sur les pixels du masque} */
    private static double[] couleurMoyenne(CapturesDuBanc.Capture capture, CapturesDuBanc.Masque masque) {
        double[] somme = new double[3];
        for (int i = 0; i < masque.change().length; i++) {
            if (masque.change()[i]) {
                int abgr = capture.pixels()[i];
                somme[0] += abgr & 0xFF;
                somme[1] += (abgr >>> 8) & 0xFF;
                somme[2] += (abgr >>> 16) & 0xFF;
            }
        }
        int nombre = Math.max(1, masque.nombre());
        return new double[] {somme[0] / nombre, somme[1] / nombre, somme[2] / nombre};
    }

    /**
     * ADR-163 D3 : éteinte, la grille perd de sa luminance ; sans rouge, le panneau perd sa composante rouge et garde
     * les autres ; cachée, la grille disparaît de l'image. Chaque fois, l'image ne change que là où le canal agit.
     */
    private static void jugerApparence() {
        CapturesDuBanc.Masque eteinte = CapturesDuBanc.masque(apparenceAllume, apparenceEteint);
        double allumee = CapturesDuBanc.luminance(apparenceAllume, eteinte);
        double eteint = CapturesDuBanc.luminance(apparenceEteint, eteinte);
        boolean emission = eteinte.nombre() > 0 && allumee - eteint >= MARGE_ECLAIRAGE;

        CapturesDuBanc.Masque sansRouge = CapturesDuBanc.masque(apparenceEteint, apparenceTeint);
        double[] avant = couleurMoyenne(apparenceEteint, sansRouge);
        double[] apres = couleurMoyenne(apparenceTeint, sansRouge);
        boolean teinte = sansRouge.nombre() > 0 && apres[0] < avant[0] * 0.5
                && Math.abs(apres[1] - avant[1]) <= 3.0 && Math.abs(apres[2] - avant[2]) <= 3.0;

        CapturesDuBanc.Masque cachee = CapturesDuBanc.masque(apparenceTeint, apparenceCache);
        boolean visibilite = cachee.nombre() > 0;

        RAPPORT.noter("ADR-163 D3", emission && teinte && visibilite, String.format(Locale.ROOT,
                "grille éteinte : %d pixels, luminance %.1f → %.1f ; panneau sans rouge : %d pixels, rouge %.1f → %.1f,"
                        + " vert %.1f → %.1f, bleu %.1f → %.1f ; grille cachée : %d pixels changés",
                eteinte.nombre(), allumee, eteint, sansRouge.nombre(), avant[0], apres[0], avant[1], apres[1], avant[2],
                apres[2], cachee.nombre()));
    }

    /**
     * ADR-190 D2 : le puits du canal de test a reçu, du panneau dessiné, la valeur de sa piste (1 allumé, 0 éteint),
     * le nom de son node et une position près de lui ; le panneau retiré, plus aucun appel.
     */
    private static void jugerCanal() {
        boolean recu = canalAllume != null && canalEteint != null;
        boolean valeurs = recu && canalAllume.value() == 1.0 && canalEteint.value() == 0.0;
        boolean identite = recu && "grille_lumineuse".equals(canalAllume.node())
                && "axion:test/canal".equals(canalAllume.channel())
                && canalAllume.definitionId().equals(panneauPilote.definitionId());
        int apres = ControleursDeTest.APPELS_AU_CANAL.get();
        boolean silence = canalAuRetrait > 0 && apres == canalAuRetrait;
        RAPPORT.noter("ADR-190 D2", valeurs && identite && canalDistance < 2.0 && silence, String.format(Locale.ROOT,
                "allumé : %s ; éteint : %s ; à %.2f bloc de l'entité ; %d appels au retrait, %d ensuite",
                canalAllume, canalEteint == null ? "rien" : canalEteint.value(), canalDistance, canalAuRetrait, apres));
    }

    /** ADR-190 D3 : la plaque que le serveur écrit sur le panneau piloté. */
    private static final byte[] PLAQUE = "AX-190".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    private static dev.axion.api.assembly.CustomData donnees(net.minecraft.world.entity.Entity entite) {
        return dev.axion.api.AxionApi.get().assemblies().byEntity(entite).orElseThrow().customData();
    }

    private static List<String> plaques(AxionEntity panneau) {
        return ControleursDeTest.DONNEES_RECUES.getOrDefault(panneau.getUUID(), List.of());
    }

    /**
     * ADR-190 D3 : écrite au serveur, la plaque arrive au vrai client, qui la lit par l'API et ne peut ni la changer ni
     * l'ôter ; retirée au serveur, elle s'en va chez lui. L'écouteur du client a été appelé une fois pour chaque.
     */
    private static void jugerPlaque() {
        List<String> appels = plaques(panneauPilote);
        RAPPORT.noter("ADR-190 D3", "AX-190".equals(plaqueLue) && plaqueEnLectureSeule && plaqueRetiree
                && appels.equals(List.of("AX-190", "(retiré)")), String.format(Locale.ROOT,
                "lue chez le client : %s ; lecture seule : %s ; retirée : %s ; appels de l'écouteur : %s",
                plaqueLue, plaqueEnLectureSeule, plaqueRetiree, appels));
    }

    /**
     * T-365 : à chaque image, ce que le rendu a intégré pour chaque roue depuis l'image précédente, déroulé — d'une
     * image à l'autre, une roue tourne de bien moins d'un demi-tour —, et le chemin que la pose dessinée a parcouru.
     */
    private static void releverRoues(Minecraft mc) {
        if (!(mc.level.getEntity(vehiculeEssai.getId()) instanceof AxionEntity auClient)) {
            return;
        }
        AxionEntity.RenderPose pose = auClient.renderPose(mc.getFrameTime());
        double[] angles = auClient.wheelSpin().angles();
        Vec3 ici = new Vec3(pose.x(), pose.y(), pose.z());
        if (angleVu != null && angles.length == angleVu.length) {
            for (int roue = 0; roue < angles.length; roue++) {
                angleRoues[roue] += Math.IEEEremainder(angles[roue] - angleVu[roue], 2.0 * Math.PI);
            }
            distanceVue += ici.distanceTo(poseVue);
        } else {
            angleRoues = new double[angles.length];
            distanceVue = 0.0;
        }
        angleVu = angles;
        poseVue = ici;
    }

    /** T-365 : chaque roue a tourné, au rayon que lui donne la definition, de la distance que le client a dessinée. */
    private static void jugerT365(Minecraft mc) {
        com.google.gson.JsonArray roues = RuntimeAccess.get().definitions().get(vehiculeEssai.definitionId())
                .orElseThrow().root().getAsJsonArray("wheels");
        boolean vert = conducteurAssis && roues.size() == angleRoues.length && distanceVue > 3.0;
        StringBuilder rapports = new StringBuilder();
        for (int roue = 0; roue < angleRoues.length && roue < roues.size(); roue++) {
            double rayon = roues.get(roue).getAsJsonObject().get("radius").getAsDouble();
            double rapport = Math.abs(angleRoues[roue]) * rayon / distanceVue;
            vert &= Math.abs(rapport - 1.0) <= ECART_T365;
            rapports.append(rapports.length() == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%.3f", rapport));
        }
        RAPPORT.noter("T-365", vert, String.format(Locale.ROOT,
                "sur %.2f blocs de roue libre dessinés, angle × rayon / distance de chaque roue : %s (écart toléré %.0f %%)",
                distanceVue, rapports, ECART_T365 * 100));
    }

    /**
     * ADR-158 D3 : le passager est, chez le client, au siège que le serveur lui a donné et à la position où le
     * serveur le tient — le client l'a posé lui-même, de la table des sièges synchronisée et de ses poses de
     * corps. L'assembly au repos, les deux ne diffèrent que de la quantification des snapshots (1/1024 de bloc).
     */
    /** {@return le siège du passager chez le client, -1 s'il n'y est pas assis} */
    private static int passagerChezLeClient(Minecraft minecraft) {
        Entity auClient = minecraft.level.getEntity(passager.getId());
        return auClient != null && auClient.getVehicle() instanceof AxionEntity vehicule ? vehicule.seatOf(auClient) : -1;
    }

    /** Une impulsion de côté sur le plateau, une seule fois, par la file de commandes de la simulation. */
    private static dev.axion.physics.SimCommandStream lancerLePlateau(long tick) {
        dev.axion.physics.SimCommandStream commandes = new dev.axion.physics.SimCommandStream();
        if (!plateauLance && plateau != null && !plateau.isRemoved()) {
            plateauLance = true;
            commandes.applyImpulse(AssemblyRuntime.handleIndexOf(plateau), AssemblyRuntime.GENERATION, 9000f, 0f, 0f);
        }
        return commandes;
    }

    /**
     * ADR-178 D3, D4 (CAP-14) : la place du joueur dans le repère du plateau, relevée deux fois à 12 ticks d'écart, ne bouge
     * pas quand le plateau s'est déplacé d'au moins 0,8 bloc à l'horizontale ; au serveur, le joueur est là où son client le
     * voit.
     *
     * @param critere {@code null} au premier relevé, le critère à juger au second
     */
    private static void releverPorte(Minecraft minecraft, String critere) {
        dev.axion.forge.CarrySupports.Support support = dev.axion.forge.CarrySupports.of(minecraft.player);
        AxionEntity auClient = minecraft.level.getEntity(plateau.getId()) instanceof AxionEntity a ? a : null;
        double[] poses = auClient == null ? null : auClient.collisionPoses();
        if (critere == null) {
            porteAvant = support == null ? null : support.local();
            plateauAvant = poses == null ? null : new double[] {poses[0], poses[1], poses[2]};
            return;
        }
        boolean porte = support != null && support.local() != null && porteAvant != null && poses != null
                && plateauAvant != null;
        double parcouru = porte ? Math.hypot(poses[0] - plateauAvant[0], poses[2] - plateauAvant[2]) : Double.NaN;
        double derive = porte ? Math.hypot(support.local()[0] - porteAvant[0], support.local()[2] - porteAvant[2])
                : Double.NaN;
        net.minecraft.server.level.ServerPlayer auServeur = minecraft.getSingleplayerServer() == null ? null
                : minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
        // Le serveur tient la dernière position reçue : à l'horizontale, il doit suivre son client.
        double ecartServeur = auServeur == null ? Double.NaN
                : Math.hypot(auServeur.getX() - minecraft.player.getX(), auServeur.getZ() - minecraft.player.getZ());
        int liens = AxionRenderPass.debugRangesByOverlay()
                .getOrDefault(dev.axion.debug.DebugOverlays.Overlay.SUPPORTS.rank(), 0);
        // Porté sans bouger de lui-même, il ne marche pas : ses jambes restent au repos.
        float pas = minecraft.player.walkAnimation.speed();
        boolean vert = porte && parcouru >= 0.8 && derive <= 0.15 && ecartServeur <= 0.75 && liens > 0 && pas <= 0.1f;
        RAPPORT.noter(critere, vert, String.format(Locale.ROOT,
                "joueur (%s) debout sur la caisse lancée de côté : porté au début et à la fin : %s ; la caisse a avancé de"
                        + " %.2f bloc, sa place sur elle a dérivé de %.3f bloc (au moins 0,8 et au plus 0,15) ; au serveur, il"
                        + " est à %.3f bloc de son client à l'horizontale (au plus 0,75) ; overlay supports : %d lien(s) ; pas de ses"
                        + " jambes %.2f (au plus 0,10)",
                auServeur == null ? "?" : auServeur.gameMode.getGameModeForPlayer().getName(), porte, parcouru, derive,
                ecartServeur, liens, pas));
    }

    /** {@return l'angle du gond du bras porté, lu au serveur intégré} */
    private static double angleDuBras() {
        return brasPorte.sources().applyAsDouble("joint.gond.position");
    }

    /**
     * ADR-178 D6 : à chaque frame de la fenêtre, l'angle du bras au serveur, l'écart entre le bras que le client dessine et
     * celui du serveur, et si le client porte encore son joueur sur le bras.
     */
    private static void releverBras(Minecraft minecraft) {
        double angle = angleDuBras();
        angleMin = Math.min(angleMin, angle);
        angleMax = Math.max(angleMax, angle);
        double[] auServeur = brasPorte.collisionPoses();
        AxionEntity auClient = minecraft.level.getEntity(brasPorte.getId()) instanceof AxionEntity a ? a : null;
        double[] dessine = auClient == null ? null : auClient.collisionPoses();
        int b = dev.axion.entity.BodyFrame.POSE;
        if (auServeur == null || dessine == null || dessine.length < 2 * b) {
            ecartAuClient = Double.POSITIVE_INFINITY;
        } else {
            ecartAuClient = Math.max(ecartAuClient, Math.abs(dessine[b + 1] - auServeur[b + 1]));
        }
        dev.axion.forge.CarrySupports.Support support = dev.axion.forge.CarrySupports.of(minecraft.player);
        if (support == null || support.assembly().getId() != brasPorte.getId() || support.body() != 1) {
            nonPorte++;
        }
    }

    /**
     * ADR-178 D6, seconde précision du 2026-12-13 : sous le joueur du client, le bras se pose — sur vingt ticks, son angle tient à
     * un centième de radian et le ressort du régulateur ({@code k·Δθ}) y porte le poids du proxy fois le levier de l'arête où sa
     * boîte s'appuie, à 10 % près ; le client le porte tout du long, aucune de ses places n'est refusée, et le bras qu'il dessine
     * est à moins de deux centièmes de bloc de celui du serveur.
     */
    private static void jugerBrasPorte(Minecraft minecraft) {
        net.minecraft.server.level.ServerPlayer joueur = minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
        org.joml.Vector3f axe = brasPorte.bodyRotation().transform(new org.joml.Vector3f(1f, 0f, 0f));
        double levier = joueur.getX() - joueur.getBbWidth() / 2.0 - (brasPorte.getX() + axe.x);
        double poids = dev.axion.forge.AxionEntities.playerProxyMass() * 9.81 * levier;
        double ressort = 3000.0 * (reposDuBras - (angleMin + angleMax) / 2.0);
        long refus = ServerCarry.refusedPlaces() - refusAvant;
        boolean vert = angleMax - angleMin < 0.01 && poids > 0.0 && Math.abs(ressort - poids) <= 0.1 * poids
                && nonPorte == 0 && refus == 0 && ecartAuClient < 0.02;
        RAPPORT.noter("ADR-178 D6 (bras)", vert, String.format(Locale.ROOT,
                "joueur du client debout sur le bras tenu : sur 20 ticks, l'angle va de %.4f à %.4f rad (écart au plus 0,01) ;"
                        + " k·Δθ = %.1f N·m (repos à %.4f rad) pour m·g·r = %.1f N·m (à 10 %% près) ; frames sans support chez"
                        + " le client : %d ; places refusées : %d ; bras dessiné à %.4f bloc du serveur en hauteur (au plus 0,02)",
                angleMin, angleMax, ressort, reposDuBras, poids, nonPorte, refus, ecartAuClient));
    }

    /**
     * ADR-204 D10 : allumé sur le bras tenu, l'overlay {@code forces} a tracé la flèche du couple que son contrôleur a
     * posé au dernier tick, lue au serveur intégré : le client ne prédit pas ce bras.
     */
    private static void jugerOverlayForces() {
        int fleches = AxionRenderPass.debugRangesByOverlay()
                .getOrDefault(dev.axion.debug.DebugOverlays.Overlay.FORCES.rank(), 0);
        int forces = brasTenu.controllerForces().size();
        RAPPORT.noter("ADR-204 D10", fleches > 0 && forces > 0, "overlay forces : " + fleches + " flèche(s) tracée(s), "
                + forces + " force(s) de contrôleur au dernier tick du serveur");
    }

    /** {@return le niveau du propulseur fixe au serveur, 0 avant son premier rapport} */
    private static float niveauDeLaPortance() {
        float[] niveaux = propulseurFixe == null ? new float[0] : propulseurFixe.thrusterLevels();
        return niveaux.length == 0 ? 0f : niveaux[0];
    }

    /** ADR-177 D1 : l'overlay {@code seats} a tracé le siège du joueur assis. */
    private static void jugerOverlaySieges(Minecraft minecraft) {
        int plages = AxionRenderPass.debugRangesByOverlay().getOrDefault(dev.axion.debug.DebugOverlays.Overlay.SEATS.rank(), 0);
        RAPPORT.noter("ADR-177 D1", plages > 0, "overlay seats : " + plages + " siège(s) tracé(s) autour du joueur assis");
    }

    /** @param event avant le gestionnaire d'AXION : la matrice du dessin telle que Minecraft la donne */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void avantLOccupant(net.minecraftforge.client.event.RenderLivingEvent.Pre<?, ?> event) {
        if (releveOccupant && event.getEntity() == Minecraft.getInstance().player) {
            occupantAvant = new org.joml.Matrix4f(event.getPoseStack().last().pose());
            debutDessin = System.nanoTime();
        }
    }

    /**
     * Branche {@link #apresLOccupant} une fois le jeu lancé : {@code OccupantRender} pose l'échelle en {@code LOWEST}, et à
     * priorité égale Forge appelle dans l'ordre d'inscription. Inscrit par annotation, le relevé passait avant lui.
     */
    private static void ecouterApresAxion() {
        if (!apresAxionEcoute) {
            apresAxionEcoute = true;
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                    net.minecraftforge.eventbus.api.EventPriority.LOWEST, false,
                    net.minecraftforge.client.event.RenderLivingEvent.Pre.class, BancDeRendu::apresLOccupant);
        }
    }

    /** @param event après le gestionnaire d'AXION : la matrice dans laquelle l'occupant se dessine */
    private static void apresLOccupant(net.minecraftforge.client.event.RenderLivingEvent.Pre<?, ?> event) {
        if (releveOccupant && event.getEntity() == Minecraft.getInstance().player) {
            COUT_AVANT.add(System.nanoTime() - debutDessin);
            occupantApres = new org.joml.Matrix4f(event.getPoseStack().last().pose());
        }
    }

    /** @param event avant le gestionnaire d'AXION qui défait l'échelle */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void finDuDessin(net.minecraftforge.client.event.RenderLivingEvent.Post<?, ?> event) {
        if (releveOccupant && event.getEntity() == Minecraft.getInstance().player) {
            debutDessin = System.nanoTime();
        }
    }

    /** @param event après lui : le modèle garde la pose assise ou debout de l'image */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void poseDeLOccupant(net.minecraftforge.client.event.RenderLivingEvent.Post<?, ?> event) {
        if (releveOccupant && event.getEntity() == Minecraft.getInstance().player) {
            COUT_APRES.add(System.nanoTime() - debutDessin);
            occupantAssis = event.getRenderer().getModel().riding;
        }
    }

    /**
     * ADR-177 D1 : le dessin de l'occupant du siège {@code place} — à l'échelle du siège, autour de son point, et debout
     * quand le siège le dit.
     */
    private static void releverDessin(Minecraft minecraft, int place) {
        releveOccupant = false;
        float echelle = place == 0 ? 0.5f : 2f;
        boolean assis = place == 0;
        double mesuree = Double.NaN;
        double derive = Double.NaN;
        if (occupantAvant != null && occupantApres != null && minecraft.player.getVehicle() instanceof AxionEntity assembly) {
            org.joml.Vector3f avant = occupantAvant.getColumn(0, new org.joml.Vector3f());
            org.joml.Vector3f apres = occupantApres.getColumn(0, new org.joml.Vector3f());
            mesuree = apres.length() / avant.length();
            dev.axion.seat.SeatPlacement.Pose pose = assembly.seatPoseAt(place,
                    assembly.renderPose(minecraft.getFrameTime()));
            // Le point du siège, dans le repère du dessin, dont l'origine est aux pieds du passager.
            float hauteur = (float) (pose.y() - minecraft.player.getY());
            org.joml.Vector3f a = occupantAvant.transformPosition(new org.joml.Vector3f(0f, hauteur, 0f));
            org.joml.Vector3f b = occupantApres.transformPosition(new org.joml.Vector3f(0f, hauteur, 0f));
            derive = a.distance(b);
        }
        boolean juste = Math.abs(mesuree - echelle) < 1.0e-3 && derive < 2.0e-3
                && occupantAssis != null && occupantAssis == assis;
        dessinsJustes &= juste;
        DESSINS.add(String.format(Locale.ROOT, "siège %d : échelle %.4f (%.1f attendue), point du siège déplacé de %.4f m (au"
                + " plus 0,002), modèle %s (%s attendu)", place, mesuree, echelle, derive,
                occupantAssis == null ? "non dessiné" : occupantAssis ? "assis" : "debout", assis ? "assis" : "debout"));
    }

    /**
     * ADR-177 D1 : à la première personne, la caméra est à l'œil que le siège déclare ; avec les deux dessins relevés, et ce
     * que les gestionnaires d'AXION ont coûté par image (médiane, mesurée ici, sans critère).
     */
    private static void jugerOccupantRendu(Minecraft minecraft) {
        double ecart = Double.NaN;
        if (minecraft.player.getVehicle() instanceof AxionEntity assembly && assembly.seatOf(minecraft.player) == 0) {
            dev.axion.seat.SeatPlacement.Pose pose = assembly.seatPoseAt(0, assembly.renderPose(minecraft.getFrameTime()));
            float[] r = pose.rotation();
            org.joml.Vector3f oeil = new org.joml.Quaternionf(r[0], r[1], r[2], r[3])
                    .transform(new org.joml.Vector3f(OEIL_DECLARE[0], OEIL_DECLARE[1], OEIL_DECLARE[2]));
            ecart = minecraft.gameRenderer.getMainCamera().getPosition()
                    .distanceTo(new Vec3(pose.x() + oeil.x, pose.y() + oeil.y, pose.z() + oeil.z));
        }
        boolean vert = passagerAssis && dessinsJustes && DESSINS.size() == 2 && ecart < 2.0e-3;
        RAPPORT.noter("ADR-177 D1, rendu", vert, String.format(Locale.ROOT, "%s ; caméra à %.4f m de l'œil déclaré au siège 0"
                + " (au plus 0,002) ; coût mesuré par image et par occupant, médianes sur %d images : %d ns avant le dessin,"
                + " %d ns après", String.join(" ; ", DESSINS), ecart, COUT_AVANT.size(), mediane(COUT_AVANT),
                mediane(COUT_APRES)));
    }

    /**
     * ADR-177 D2 (CAP-56) : le mannequin du joueur du dépôt est celui du jeu — chaque sommet des deux modèles, aux trois poses, à
     * 1 mm — et le joueur assis, chez le client, y met ses pieds où le mannequin assis met les siens.
     */
    private static void jugerMannequin(Minecraft minecraft) {
        float decalage = (float) minecraft.player.getMyRidingOffset();
        StringBuilder detail = new StringBuilder();
        boolean vert = true;
        double pire = 0.0;
        for (Mannequin.Modele modele : Mannequin.Modele.values()) {
            byte[] depot = Mannequin.depot(modele);
            if (depot == null) {
                vert = false;
                detail.append(modele.fichier).append(" manque au dépôt : ./gradlew genMannequin ; ");
                continue;
            }
            for (Mannequin.Pose pose : Mannequin.Pose.values()) {
                java.util.Map<String, float[]> lu = Mannequin.sommets(depot, pose.clip);
                java.util.Map<String, float[]> jeu = Mannequin.sommetsDuJeu(
                        Mannequin.modeleEnPose(modele, pose, minecraft.player), pose, decalage);
                vert &= lu.keySet().equals(jeu.keySet());
                for (String partie : jeu.keySet()) {
                    float[] a = lu.get(partie);
                    float[] b = jeu.get(partie);
                    if (a == null || a.length != b.length) {
                        vert = false;
                        continue;
                    }
                    for (int i = 0; i < a.length; i++) {
                        pire = Math.max(pire, Math.abs(a[i] - b[i]));
                    }
                }
            }
            int[] texture = Mannequin.tailleDeLaTexture(depot);
            vert &= texture[0] == 64 && texture[1] == 64;
        }
        vert &= pire <= 1.0e-3;
        double ecartPieds = Double.NaN;
        double ecartCentre = Double.NaN;
        if (minecraft.player.getVehicle() instanceof AxionEntity assembly && Mannequin.depot(Mannequin.Modele.LARGE) != null) {
            dev.axion.seat.SeatPlacement.Pose siegeClient = assembly.seatPoseAt(assembly.seatOf(minecraft.player),
                    assembly.renderPose(minecraft.getFrameTime()));
            // L'origine de l'entité, telle que le fichier la pose sous le node SEAT, doit être la position du joueur assis.
            float[] origine = Mannequin.origine(Mannequin.depot(Mannequin.Modele.LARGE), "sit");
            ecartPieds = Math.abs(origine[1] - (minecraft.player.getY() - siegeClient.y()));
            ecartCentre = Math.hypot(origine[0] - (minecraft.player.getX() - siegeClient.x()),
                    origine[2] - (minecraft.player.getZ() - siegeClient.z()));
            vert &= ecartPieds <= 1.5e-3 && ecartCentre <= 1.5e-3;
        } else {
            vert = false;
        }
        RAPPORT.noter("ADR-177 D2", vert, String.format(Locale.ROOT,
                "mannequin large et fin, debout, accroupi et assis : au plus %.4f m d'écart avec les sommets du jeu (1 mm);"
                        + " joueur assis : à %.4f m en hauteur et %.4f m à l'horizontale de l'origine que le mannequin assis"
                        + " pose sous le node SEAT (au plus 1,5 mm) %s",
                pire, ecartPieds, ecartCentre, detail));
    }

    private static double ecartALaSortie(double x, double z) {
        return Math.hypot(x - sortieAttendue.x, z - sortieAttendue.z);
    }

    /**
     * ADR-158 D5 : le client prend la sortie que le serveur a choisie, et reste là où le serveur le tient. La sortie se
     * juge au plus près de la descente : posé en l'air, le joueur tombe ensuite, et une assembly plus large en dessous le
     * repousse (ADR-178 D5) — sur GitHub, de 7 à 9 cm, au bord de la caisse.
     */
    private static void jugerSortieClient(Minecraft minecraft) {
        net.minecraft.server.level.ServerPlayer tenu = minecraft.getSingleplayerServer() == null ? null
                : minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
        double accord = tenu == null ? Double.NaN
                : Math.hypot(minecraft.player.getX() - tenu.getX(), minecraft.player.getZ() - tenu.getZ());
        double horizontal = sortieLaPlusProche;
        boolean vert = passagerAssis && horizontal < 0.05 && accord < 0.05;
        dev.axion.seat.SeatPlacement.Pose assise = siege.seatPose(1);
        // Le quaternion de la caisse au repos : (0, 0, 0, 1) à plat.
        String repos = assise == null ? "?" : String.format(Locale.ROOT, "(%.3f, %.3f, %.3f, %.3f)", assise.rotation()[0],
                assise.rotation()[1], assise.rotation()[2], assise.rotation()[3]);
        // Un écart se diagnostique par ses positions : le joueur, la sortie attendue, le siège au serveur et chez le client,
        // le joueur au serveur.
        String positions = "";
        if (!vert) {
            AxionEntity.RenderPose auClient = minecraft.level.getEntity(siege.getId()) instanceof AxionEntity assembly
                    ? assembly.renderPose(1f) : null;
            dev.axion.seat.SeatPlacement.Pose siegeServeur = siege.seatPose(1);
            net.minecraft.server.level.ServerPlayer auServeur = minecraft.getSingleplayerServer() == null ? null
                    : minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
            positions = String.format(Locale.ROOT, " — client (%.3f, %.3f, %.3f), attendu (%.3f, %.3f, %.3f), siège au"
                            + " serveur %s, assembly chez le client %s, joueur au serveur %s",
                    minecraft.player.getX(), minecraft.player.getY(), minecraft.player.getZ(), sortieAttendue.x,
                    sortieAttendue.y, sortieAttendue.z,
                    siegeServeur == null ? "?" : String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", siegeServeur.x(),
                            siegeServeur.y(), siegeServeur.z()),
                    auClient == null ? "?" : String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", auClient.x(), auClient.y(),
                            auClient.z()),
                    auServeur == null ? "?" : String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", auServeur.getX(),
                            auServeur.getY(), auServeur.getZ()));
        }
        RAPPORT.noter("ADR-158 D5", vert, String.format(Locale.ROOT,
                "joueur assis : %s ; descendu au sneak, son client passe à %.3f bloc, à l'horizontale, de la sortie que le"
                        + " serveur a choisie (au plus 0,05), et finit à %.3f bloc de là où le serveur le tient (au plus"
                        + " 0,05) ; orientation de la caisse %s%s", passagerAssis, horizontal, accord, repos, positions));
    }

    private static void jugerSiegeClient(Minecraft minecraft) {
        Entity auClient = minecraft.level.getEntity(passager.getId());
        AxionEntity vehicule = auClient != null && auClient.getVehicle() instanceof AxionEntity v ? v : null;
        int place = vehicule == null ? -1 : vehicule.seatOf(auClient);
        double ecart = auClient == null || passagerServeur == null ? Double.NaN : auClient.position().distanceTo(passagerServeur);
        boolean vert = passagerAssis && place == 0 && ecart < 0.01;
        RAPPORT.noter("ADR-158 D3", vert, String.format(Locale.ROOT,
                "passager assis au serveur : %s ; chez le client au siège %d, à %.4f bloc de sa position au serveur"
                        + " (au plus 0,01)", passagerAssis, place, ecart));
    }

    /** {@return la décision du culling pour une assembly posée, côté client, ou {@code null}} */
    private static Integer niveau(Minecraft minecraft, AxionEntity posee) {
        return minecraft.level.getEntity(posee.getId()) instanceof AxionEntity client
                ? AxionRenderPass.decisionOf(client) : null;
    }

    /** {@return la décision du culling pour chaque assembly du client, par identifiant} */
    private static java.util.Map<Integer, Integer> decisions(Minecraft minecraft) {
        java.util.Map<Integer, Integer> decisions = new java.util.TreeMap<>();
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof AxionEntity assembly && AxionRenderPass.decisionOf(assembly) != null) {
                decisions.put(entity.getId(), AxionRenderPass.decisionOf(assembly));
            }
        }
        return decisions;
    }

    /**
     * T-475 (§19.13) : le LOD aux distances attendues — trois ballons retenus, de plus en plus loin, à des niveaux
     * qui ne décroissent pas, le plus lointain plus grossier que le plus proche. Les seuils au pixel près sont
     * jugés par T-522 : la taille apparente dépend de la fenêtre du banc.
     */
    private static void jugerT475(Minecraft minecraft) {
        Integer pres = niveau(minecraft, ballonPres);
        Integer milieu = niveau(minecraft, ballonMilieu);
        Integer loin = niveau(minecraft, ballonLoin);
        boolean vert = pres != null && milieu != null && loin != null && pres >= 0 && pres <= milieu
                && milieu <= loin && pres < loin;
        RAPPORT.noter("T-475", vert, String.format(Locale.ROOT,
                "fenêtre de %d px de haut ; ballon à %.0f bloc(s) : niveau %s ; à %.0f : niveau %s ; à %.0f : niveau %s",
                minecraft.getWindow().getHeight(),
                minecraft.player.position().distanceTo(ballonPres.position()), pres,
                minecraft.player.position().distanceTo(ballonMilieu.position()), milieu,
                minecraft.player.position().distanceTo(ballonLoin.position()), loin));
    }

    /** T-906 (C-64, R-770) : caméra immobile, le culling et le LOD ne changent pas d'un relevé à l'autre. */
    /** {@return les décisions du culling des trois ballons, du plus proche au plus loin} */
    private static List<Integer> niveaux(Minecraft minecraft) {
        return java.util.Arrays.asList(niveau(minecraft, ballonPres), niveau(minecraft, ballonMilieu),
                niveau(minecraft, ballonLoin));
    }

    /** {@return si le client tient le réglage de dessin que le serveur a posé sur cette assembly} */
    private static boolean reglageRecu(Minecraft minecraft, AxionEntity posee) {
        return minecraft.level.getEntity(posee.getId()) instanceof AxionEntity client
                && client.view().equals(posee.view());
    }

    /**
     * ADR-194 : le biais et la distance d'une assembly changent son dessin chez le client, chacune le sien — plus
     * grossier, disparue, plus fin —, et rendue à sa definition elle retrouve son niveau.
     */
    private static void jugerLeDessinParAssembly(List<Integer> rendus) {
        boolean decides = !niveauxDesBallons.contains(null) && !niveauxRegles.contains(null);
        boolean vert = decides && niveauxRegles.get(0) > niveauxDesBallons.get(0) && niveauxRegles.get(1) == -1
                && niveauxDesBallons.get(1) >= 0 && niveauxRegles.get(2) >= 0
                && niveauxRegles.get(2) < niveauxDesBallons.get(2) && rendus.equals(niveauxDesBallons);
        RAPPORT.noter("ADR-194, dessin par assembly", vert, String.format(Locale.ROOT,
                "niveaux (proche, milieu, loin) : %s ; réglés biais 3, distance 10, biais -2 : %s ; rendus : %s",
                niveauxDesBallons, niveauxRegles, rendus));
    }

    private static void jugerT906() {
        int changements = 0;
        for (int i = 1; i < releves.size(); i++) {
            if (!releves.get(i).equals(releves.get(i - 1))) {
                changements++;
            }
        }
        boolean vert = releves.size() >= 60 && !releves.get(0).isEmpty() && changements == 0;
        RAPPORT.noter("T-906", vert, String.format(Locale.ROOT,
                "%d relevés de %d assemblies décidées : %d changement(s) de décision", releves.size(),
                releves.isEmpty() ? 0 : releves.get(0).size(), changements));
    }

    private static void jugerT479() {
        BackendSelection.Kind actif = AxionRenderPass.activeBackend();
        List<String> provoquees = journal.erreursAttendues();
        AxionRenderPass.FrameStats passe = AxionRenderPass.lastFrame();
        boolean vert = actif == BackendSelection.Kind.VANILLA
                && provoquees.size() == 1
                && passe.assemblies() == DERRIERE.size() + 1
                && passe.withAsset() == passe.assemblies();
        RAPPORT.noter("T-479", vert, String.format(Locale.ROOT,
                "backend %s après le rechargement aux shaders refusés ; %d E-4001 au journal%s ; %d assembly(s)"
                        + " dessinée(s), %d avec leur asset",
                actif, provoquees.size(), provoquees.isEmpty() ? "" : " (« " + provoquees.get(0) + " »)",
                passe.assemblies(), passe.withAsset()));
        // ADR-127 §8 attribue T-511 à R-761, que T-479 mesure ici même.
        RAPPORT.noter("T-511", vert, "R-761, mesuré par T-479 : " + (vert ? "bascule sur vanilla sans crash" : "ÉCHEC"));
    }

    /**
     * T-491, T-491b, T-491c : la même scène dans les deux backends (§19.2bis) — mêmes instances, mêmes
     * boîtes à l'écran, couverture en pixels sous {@code render.backend_silhouette_tolerance} — et un
     * serveur que la bascule n'a pas touché (R-1494).
     */
    private static void jugerT491(AxionRenderPass.FrameStats passesVanilla) {
        CapturesDuBanc.Masque natif = CapturesDuBanc.masque(fond, silhouetteNatif);
        CapturesDuBanc.Masque vanilla = CapturesDuBanc.masque(fond, silhouetteVanilla);
        boolean memesInstances = passesNatif.assemblies() == passesVanilla.assemblies()
                && passesNatif.withAsset() == passesVanilla.withAsset();
        int ecartBoites = vanilla.nombre() == 0 ? Integer.MAX_VALUE : ecart(natif, vanilla.boite());
        RAPPORT.noter("T-491", memesInstances && ecartBoites <= ECART_BACKENDS, String.format(Locale.ROOT,
                "natif : %d assembly(s), %d avec leur asset, boîte %s ; vanilla : %d, %d, boîte %s (écart %d px)",
                passesNatif.assemblies(), passesNatif.withAsset(), Arrays.toString(natif.boite()),
                passesVanilla.assemblies(), passesVanilla.withAsset(), Arrays.toString(vanilla.boite()), ecartBoites));

        double tolerance = toleranceSilhouette();
        int pixelsNatif = natif.nombre();
        int pixelsVanilla = vanilla.nombre();
        double ecartRelatif = Math.abs(pixelsNatif - pixelsVanilla)
                / (double) Math.max(1, Math.max(pixelsNatif, pixelsVanilla));
        RAPPORT.noter("T-491c", pixelsNatif > 0 && ecartRelatif <= tolerance, String.format(Locale.ROOT,
                "couverture du cube : %d px en natif, %d px en vanilla, écart %.2f %% pour %.2f %% tolérés",
                pixelsNatif, pixelsVanilla, ecartRelatif * 100.0, tolerance * 100.0));

        boolean memeEtat = etatAvant != null && etatAvant.length > 4 && Arrays.equals(etatAvant, etatApres);
        RAPPORT.noter("T-491b", memeEtat, String.format(Locale.ROOT,
                "%d assembly(s) du serveur, NBT de %d octets avant la bascule, %d après : %s",
                assembliesComparees, etatAvant == null ? 0 : etatAvant.length, etatApres == null ? 0 : etatApres.length,
                memeEtat ? "identiques octet pour octet" : "DIFFÉRENTS"));
    }

    private static void jugerT492() {
        boolean natifConstant = objetsNatif.size() >= 3 && objetsNatif.get(0) > 0
                && objetsNatif.stream().allMatch(objets -> objets.equals(objetsNatif.get(0)));
        boolean vanillaVide = objetsVanilla.size() == 2 && objetsVanilla.stream().allMatch(objets -> objets == 0);
        RAPPORT.noter("T-492", natifConstant && vanillaVide, String.format(Locale.ROOT,
                "objets GL du natif à chaque passage sur lui %s, en vanilla %s ; %d fermeture(s) du natif",
                objetsNatif, objetsVanilla, AxionRenderPass.nativeCloses() - fermetures));
    }

    /**
     * T-481 : une bascule de backend à chaud ne laisse rien sur le GPU. T-492 compte les objets GL
     * du natif ; T-481 y ajoute les textures d'AXION, que les deux backends tiennent : à chaque
     * passage sur un même backend, une même scène en tient le même nombre, non nul — une fuite le
     * ferait croître d'un aller-retour à l'autre. Le natif en tient plus que vanilla : ses cartes
     * de normales et ORM (ADR-127 §5).
     */
    private static void jugerT481() {
        boolean natifConstant = texturesNatif.size() >= 2 && texturesNatif.get(0) > 0
                && texturesNatif.stream().allMatch(n -> n.equals(texturesNatif.get(0)));
        boolean vanillaConstant = texturesVanilla.size() >= 2 && texturesVanilla.get(0) > 0
                && texturesVanilla.stream().allMatch(n -> n.equals(texturesVanilla.get(0)));
        RAPPORT.noter("T-481", natifConstant && vanillaConstant && objetsVanilla.stream().allMatch(n -> n == 0),
                String.format(Locale.ROOT,
                        "textures d'AXION vivantes à chaque passage sur le natif %s, sur vanilla %s ;"
                                + " objets GL du natif en vanilla %s",
                        texturesNatif, texturesVanilla, objetsVanilla));
    }

    /** {@return {@code render.backend_silhouette_tolerance}, telle que le client la lit (§19.2bis)} */
    private static double toleranceSilhouette() {
        return ConfigLoader.load(Scope.CLIENT, FMLPaths.CONFIGDIR.get(), System.getProperties())
                .getFloat("render.backend_silhouette_tolerance");
    }

    /**
     * T-512 : au premier démarrage, cache neuf, la base et l'émission compilées au démarrage, la
     * variante CUTOUT compilée à la demande ; rien de refusé, rien en attente.
     */
    private static void jugerT512(AxionRenderPass.ShaderStats stats) {
        statsDemarrage = stats;
        boolean vert = stats != null
                && stats.cutoutReady()
                && stats.onDemand() == 1
                && stats.compiled() == 3
                && stats.cacheHits() == 0
                && stats.pending() == 0
                && stats.refused() == 0;
        RAPPORT.noter("T-512", vert, String.format(Locale.ROOT,
                "premier démarrage, cache neuf : %s", stats));
    }

    /**
     * T-905 : relu au rechargement — base, émission et CUTOUT, sans compilation ; puis, le cache
     * corrompu, tout recompilé et les fichiers remplacés, relisibles de nouveau.
     */
    private static void jugerT905(Minecraft minecraft) {
        boolean relu = statsRelecture != null
                && statsRelecture.cacheHits() == 3
                && statsRelecture.compiled() == 0
                && statsRelecture.cutoutReady();
        boolean recompile = statsRecompile != null
                && fichiersCorrompus == 3
                && statsRecompile.cacheHits() == 0
                && statsRecompile.cacheMisses() == 3
                && statsRecompile.compiled() == 3;
        int relisibles = cacheRelisible(minecraft);
        RAPPORT.noter("T-905", relu && recompile && relisibles == fichiersCorrompus, String.format(Locale.ROOT,
                "au rechargement %s ; %d fichier(s) corrompu(s), puis %s, %d fichier(s) relisible(s) de nouveau",
                statsRelecture, fichiersCorrompus, statsRecompile, relisibles));
    }

    /** R-761 : la variante refusée à la demande a fait basculer sur vanilla, une E-4001 de plus. */
    private static void jugerVarianteRefusee() {
        int provoquees = journal.erreursAttendues().size() - provoqueesAvant;
        BackendSelection.Kind actif = AxionRenderPass.activeBackend();
        AxionRenderPass.FrameStats passe = AxionRenderPass.lastFrame();
        boolean vert = actif == BackendSelection.Kind.VANILLA && provoquees == 1
                && passe.withAsset() == passe.assemblies();
        RAPPORT.noter("T-511", vert, String.format(Locale.ROOT,
                "R-761, variante refusée à la demande : backend %s, %d E-4001, %d assembly(s) sur %d dessinée(s)",
                actif, provoquees, passe.withAsset(), passe.assemblies()));
    }

    /** {@return le dossier du cache binaire des shaders du client} */
    private static Path dossierDuCache(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion").resolve("cache").resolve("shaders");
    }

    /** {@return les fichiers du cache des shaders, chacun un octet changé au milieu} */
    private static int corrompreLeCache(Minecraft minecraft) {
        int corrompus = 0;
        try (var fichiers = Files.list(dossierDuCache(minecraft))) {
            for (Path fichier : fichiers.filter(f -> f.toString().endsWith(".bin")).toList()) {
                byte[] octets = Files.readAllBytes(fichier);
                octets[octets.length / 2] ^= (byte) 0x5A;
                Files.write(fichier, octets);
                corrompus++;
            }
        } catch (IOException echec) {
            throw new UncheckedIOException("cache des shaders inaccessible", echec);
        }
        return corrompus;
    }

    /** {@return les fichiers du cache des shaders qui se relisent : magic, schéma, CRC justes} */
    private static int cacheRelisible(Minecraft minecraft) {
        int relisibles = 0;
        try (var fichiers = Files.list(dossierDuCache(minecraft))) {
            for (Path fichier : fichiers.filter(f -> f.toString().endsWith(".bin")).toList()) {
                if (ShaderBinaryFile.decode(Files.readAllBytes(fichier)).isPresent()) {
                    relisibles++;
                }
            }
        } catch (IOException echec) {
            return -1;
        }
        return relisibles;
    }

    /**
     * ADR-164 (R-570) : le filtrage anisotrope relu sur la dernière texture d'AXION téléversée vaut
     * {@code render.anisotropy} borné par le maximum du GPU. Sans l'extension, rien n'est posé.
     */
    private static void jugerAnisotropie() {
        float attendu = dev.axion.render.TextureRules.anisotropy(
                dev.axion.forge.client.TextureAnisotropy.requested(), dev.axion.forge.client.TextureAnisotropy.gpuMax());
        boolean avec = dev.axion.forge.client.TextureAnisotropy.supported();
        long posees = dev.axion.forge.client.TextureAnisotropy.applications();
        float pose = dev.axion.forge.client.TextureAnisotropy.level();
        float relu = dev.axion.forge.client.TextureAnisotropy.lastRead();
        boolean vert = avec ? posees > 0 && attendu > 1f && pose == attendu && relu == attendu : posees == 0 && pose == 1f;
        RAPPORT.noter("ADR-164", vert, String.format(Locale.ROOT,
                "%s : render.anisotropy = %d, maximum du GPU ×%.0f, posé ×%.0f sur %d texture(s), relu ×%.1f",
                avec ? "GPU avec filtrage anisotrope" : "GPU sans filtrage anisotrope",
                dev.axion.forge.client.TextureAnisotropy.requested(), dev.axion.forge.client.TextureAnisotropy.gpuMax(),
                pose, posees, relu));
    }

    /**
     * Les cartes de matériau : en natif, l'écart-type de luminance du panneau à relief domine
     * nettement celui du plat ; en vanilla, ils se confondent (R-1513).
     */
    private static void jugerCartes(CapturesDuBanc.Capture capture, Vue vue) {
        double relief = ecartDansLePanneau(capture, vue, Z_RELIEF);
        double plat = ecartDansLePanneau(capture, vue, Z_PLAT);
        boolean vert = NATIF ? relief >= 3.0 * plat + 4.0 : Math.abs(relief - plat) <= 2.0;
        RAPPORT.noter("cartes de matériau", vert, String.format(Locale.ROOT,
                "%s : écart-type de luminance %.1f sur le panneau à relief, %.1f sur le plat (%s)",
                NATIF ? "natif" : "vanilla", relief, plat,
                NATIF ? "le relief doit dominer : au moins 3 × le plat + 4" : "R-1513, sans effet : écart de 2 au plus"));
    }

    /**
     * Active ou retire le pack de test, recharge les ressources, et attend que la scène soit
     * redessinée par un backend neuf, le modèle ressource compris (T-483).
     */
    private static void changerDePack(boolean actif, String quoi) {
        une(quoi, mc -> {
            PackRepository depot = mc.getResourcePackRepository();
            depot.reload();
            packDisponible = depot.getAvailableIds().contains(PACK_DE_TEST);
            List<String> choisis = new ArrayList<>(depot.getSelectedIds());
            choisis.remove(PACK_DE_TEST);
            if (actif) {
                choisis.add(PACK_DE_TEST);
            }
            depot.setSelected(choisis);
            demarragesAvantRechargement = AxionRenderPass.backendStarts();
            rechargement = mc.reloadResourcePacks();
        });
        jusqua("le rechargement fini — " + quoi, 300, mc -> rechargement.isDone() && mc.getOverlay() == null);
        jusqua("la scène redessinée — " + quoi, 120, mc -> AxionRenderPass.backendStarts() > demarragesAvantRechargement
                && AxionRenderPass.lastFrame().assemblies() == DERRIERE.size() + 3
                && AxionRenderPass.lastFrame().withAsset() == DERRIERE.size() + 3);
    }

    /**
     * {@return la couleur moyenne au centre de la face est d'un cube unité posé en {@code positionPanneau(dz)},
     * tournée vers la caméra}
     */
    private static double[] couleurDeFace(CapturesDuBanc.Capture capture, Vue vue, double dz) {
        float[] centre = projeter(vue, positionPanneau(dz).add(0.5, 0.5, 0.0), capture.largeur(), capture.hauteur());
        return CapturesDuBanc.couleurAutour(capture, Math.round(centre[0]), Math.round(centre[1]), 3);
    }

    /**
     * ADR-150 D3 : chaque client compile ses modèles, ses resource packs d'abord. Le cube du mod est rouge,
     * celui du pack bleu : avant le pack et après, le rouge l'emporte ; avec, le bleu. Le serveur, qui ne lit
     * que {@code data/}, garde le rouge : seul le registre du client peut donner le bleu.
     */
    /**
     * T-410 : l'assembly est tombée chez le serveur, elle a quitté sa hauteur d'apparition chez le client,
     * et elle y finit où le serveur la pose, au pas de la quantification près (1/1024 de bloc).
     */
    private static void jugerT410(Minecraft minecraft, net.minecraft.world.entity.Entity client) {
        double depart = positionChute().y;
        boolean tombee = depart - chuteServeur >= 2.0;
        boolean deplacee = client != null && chuteClientDepart - client.getY() >= 2.0;
        boolean rejointe = client != null && Math.abs(client.getY() - chuteServeur) <= 0.01;
        RAPPORT.noter("T-410", tombee && deplacee && rejointe, String.format(Locale.ROOT,
                "lâchée à y = %.3f ; chez le serveur %.3f après %d tick(s) du serveur ; chez le client %.3f à"
                        + " l'apparition, %s à la fin ; jeu en pause : %s — elle doit tomber d'au moins 2 blocs, et le"
                        + " client la suivre à 0,01 près",
                depart, chuteServeur, chuteTickFin - chuteTickDepart, chuteClientDepart,
                client == null ? "absente" : String.format(Locale.ROOT, "%.3f", client.getY()), minecraft.isPaused()));
    }

    /**
     * ADR-150 D7 : ce que le rendu dessine de l'assembly lâchée vient de l'interpolation de 21.7. La pose
     * rendue y descend de deux blocs au moins ; d'une frame à l'autre, elle ne va jamais plus vite que la
     * chute ne le permet — {@code √(2 g h)}, à 50 % près pour la mesure des frames : un saut, une
     * téléportation le dépasseraient ; elle finit où le serveur pose l'assembly.
     */
    /**
     * {@return la frame de la pire vitesse rendue de D7, hors verdict : son rang, l'intervalle et la
     * descente depuis la précédente, et le mode d'interpolation des deux} De quoi distinguer un saut de
     * la pose d'un intervalle de frame minuscule.
     */
    private static String pireFrame(int index) {
        if (index <= 0) {
            return "";
        }
        double[] avant = chuteRendue.get(index - 1);
        double[] releve = chuteRendue.get(index);
        return String.format(Locale.ROOT, " (pire à la frame %d : poses à %.3f ms l'une de l'autre (débuts de frame à"
                        + " %.3f ms), %.4f bloc, mode %d puis %d)", index, (releve[0] - avant[0]) / 1e6,
                (releve[3] - avant[3]) / 1e6, avant[1] - releve[1], (int) avant[2], (int) releve[2]);
    }

    private static void jugerD7(Minecraft minecraft, net.minecraft.world.entity.Entity client) {
        double gravite = Math.abs(RuntimeAccess.get().outcome().config().getFloat("physics.gravity"));
        double vitesseMax = Math.sqrt(2 * gravite * Math.max(0, positionChute().y - chuteServeur));
        int premiere = -1;
        int sansInterpolation = 0;
        double pireVitesse = 0;
        int pire = -1;
        for (int index = 0; index < chuteRendue.size(); index++) {
            double[] releve = chuteRendue.get(index);
            if (releve[2] >= 0 && premiere < 0) {
                premiere = index;
            } else if (releve[2] < 0 && premiere >= 0) {
                sansInterpolation++;
            }
            if (index > 0 && premiere >= 0 && premiere < index) {
                double[] avant = chuteRendue.get(index - 1);
                double secondes = (releve[0] - avant[0]) / 1e9;
                if (secondes > 0 && Math.abs(releve[1] - avant[1]) / secondes > pireVitesse) {
                    pireVitesse = Math.abs(releve[1] - avant[1]) / secondes;
                    pire = index;
                }
            }
        }
        boolean vivante = premiere >= 0 && sansInterpolation == 0;
        double descente = vivante ? chuteRendue.get(premiere)[1] - chuteRendue.get(chuteRendue.size() - 1)[1] : 0;
        AxionEntity.RenderPose fin = client instanceof AxionEntity rendue
                ? rendue.renderPose(minecraft.getPartialTick()) : null;
        boolean rejointe = fin != null && fin.mode() != null && Math.abs(fin.y() - chuteServeur) <= 0.01;
        boolean sansSaut = pireVitesse <= 1.5 * vitesseMax;
        RAPPORT.noter("ADR-150 D7", vivante && descente >= 2.0 && sansSaut && rejointe, String.format(Locale.ROOT,
                "%d frame(s) relevée(s), interpolées dès la %d-e, %d sans interpolation ensuite ; descente rendue"
                        + " %.3f bloc ; vitesse rendue au plus %.2f m/s pour %.2f m/s de chute au plus ; à la fin"
                        + " %s pour %.3f chez le serveur — elle doit être interpolée, descendre de 2 blocs, ne"
                        + " jamais dépasser 1,5 fois la vitesse de chute, et finir à 0,01 près%s",
                chuteRendue.size(), premiere + 1, sansInterpolation, descente, pireVitesse, vitesseMax,
                fin == null ? "absente" : String.format(Locale.ROOT, "%.3f (%s)", fin.y(), fin.mode()),
                chuteServeur, pireFrame(pire)));
    }

    private static void jugerModeleDuPack(double[] apres) {
        boolean rougeAvant = duPackAvant[0] >= duPackAvant[2] + MARGE_D3;
        boolean bleuAvecPack = duPackAvecPack[2] >= duPackAvecPack[0] + MARGE_D3;
        boolean rougeApres = apres[0] >= apres[2] + MARGE_D3;
        RAPPORT.noter("ADR-150 D3", packDisponible && rougeAvant && bleuAvecPack && rougeApres, String.format(Locale.ROOT,
                "%s : %s ; face du modèle du pack avant %s, avec le pack %s, après %s — rouge, puis bleu"
                        + " (le modèle du resource pack l'emporte chez le client), puis rouge, à %d près",
                NATIF ? "natif" : "vanilla",
                packDisponible ? "pack de test disponible" : "PACK DE TEST INTROUVABLE (" + PACK_DE_TEST + ")",
                rgb(duPackAvant), rgb(duPackAvecPack), rgb(apres), MARGE_D3));
    }

    /**
     * T-713f : remet au seul serveur le contenu enregistré, plus — ou de nouveau sans — la definition et le
     * modèle absents chez le client, le cube du contenu de test sous un autre nom. Le registre réseau rebâti
     * repart vers les joueurs, comme après un rechargement (ADR-150 D5).
     */
    private static void donneesDuServeur(MinecraftServer serveur, boolean actif) {
        AxionRuntime runtime = RuntimeAccess.get();
        AssetSource modeles = RegisteredContent.source(ContentKind.MODEL);
        AssetSource definitions = RegisteredContent.source(ContentKind.DEFINITION);
        if (actif) {
            byte[] cube;
            try (var flux = BancDeRendu.class.getResourceAsStream(CUBE_DU_MOD)) {
                if (flux == null) {
                    throw new IllegalStateException("cube du contenu de test introuvable : " + CUBE_DU_MOD);
                }
                cube = flux.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            byte[] definition = ("{\"schema\": 1, \"asset\": \"" + ASSET_ABSENT + "\", \"kind\": \"rigid_object\"}")
                    .getBytes(StandardCharsets.UTF_8);
            modeles = avecUnFichierDePlus(modeles, CLE_MODELE_ABSENT, cube);
            definitions = avecUnFichierDePlus(definitions, CLE_DEFINITION_ABSENTE, definition);
        }
        runtime.onAssetReload(modeles);
        ServerSnapshot avant = runtime.netSnapshot();
        runtime.onDefinitionReload(definitions);
        AxionNetwork.onRegistryReloaded(avant, runtime.netSnapshot());
    }

    /** {@return la même source, plus un fichier} */
    private static AssetSource avecUnFichierDePlus(AssetSource source, String cle, byte[] contenu) {
        return new AssetSource() {
            @Override
            public List<String> list() {
                List<String> cles = new ArrayList<>(source.list());
                cles.add(cle);
                return cles;
            }

            @Override
            public byte[] read(String path) throws IOException {
                return cle.equals(path) ? contenu.clone() : source.read(path);
            }
        };
    }

    /**
     * {@return vrai quand le serveur tient la definition absente chez le client et son modèle compilé} Le modèle se
     * nomme par l'asset de la definition chargée, comme le rendu le cherche.
     */
    private static boolean modeleAbsentPret() {
        AxionRuntime runtime = RuntimeAccess.get();
        return runtime.definitions().get(ABSENT_CHEZ_LE_CLIENT)
                .map(definition -> definition.asset().equals(runtime.assets().resolve(definition.asset())))
                .orElse(false);
    }

    /** T-713f : ce que le serveur tient de l'assembly, relevé sur son thread. */
    private static void releverModeleAbsent(MinecraftServer serveur) {
        modeleAbsentLie = !modeleAbsent.isInert();
        modeleAbsentSimule = modeleAbsent.netState() != null;
        long attendue = RuntimeAccess.get().definitions().get(ABSENT_CHEZ_LE_CLIENT).orElseThrow().hash();
        modeleAbsentPersiste = modeleAbsent.saveWithoutId(new CompoundTag()).getLong("axion:def") == attendue;
    }

    /**
     * T-713f (cas 4 de 22.5.3, R-1640) : le client dessine l'assembly sans son modèle — la boîte de repli, une
     * assembly de plus sans une de plus avec son asset — et reste connecté ; le serveur la tient liée, en
     * rapporte l'état simulé, et la persiste avec sa definition.
     */
    private static void jugerT713f(Minecraft mc) {
        AxionRenderPass.FrameStats frame = AxionRenderPass.lastFrame();
        boolean repli = frame.assemblies() == avantModeleAbsent.assemblies() + 1
                && frame.withAsset() == avantModeleAbsent.withAsset();
        boolean connecte = mc.getConnection() != null && mc.player != null;
        AssetRegistry chezLeClient = RuntimeAccess.get().clientAssets();
        String asset = RuntimeAccess.get().definitions().get(ABSENT_CHEZ_LE_CLIENT).orElseThrow().asset();
        boolean absent = chezLeClient != null && !asset.equals(chezLeClient.resolve(asset));
        RAPPORT.noter("T-713f", repli && connecte && absent && modeleAbsentLie && modeleAbsentSimule
                && modeleAbsentPersiste, String.format(Locale.ROOT,
                "%s : modèle %s chez le client ; frame de %d assemblies dont %d avec leur asset (avant : %d et %d) ;"
                        + " client %s ; serveur : assembly %s, état simulé %s, NBT %s",
                NATIF ? "natif" : "vanilla", absent ? "absent" : "PRÉSENT", frame.assemblies(), frame.withAsset(),
                avantModeleAbsent.assemblies(), avantModeleAbsent.withAsset(), connecte ? "connecté" : "DÉCONNECTÉ",
                modeleAbsentLie ? "liée" : "INERTE", modeleAbsentSimule ? "rapporté" : "ABSENT",
                modeleAbsentPersiste ? "avec sa definition" : "SANS SA DEFINITION"));
    }

    /** {@return la couleur moyenne au centre de la face est du modèle ressource, tournée vers la caméra} */
    private static double[] couleurDeRessource(CapturesDuBanc.Capture capture, Vue vue) {
        float[] centre = projeter(vue, positionPanneau(Z_RELIEF).add(0.5, 0.5, 0.0), capture.largeur(), capture.hauteur());
        return CapturesDuBanc.couleurAutour(capture, Math.round(centre[0]), Math.round(centre[1]), 3);
    }

    /**
     * T-483 (§19.13, R-752) : un changement de resource pack reconstruit les ressources d'AXION.
     * Avec le pack de test, la texture de bois devient magenta : le bleu de la face monte ; le pack
     * retiré, la face revient au bois d'avant.
     */
    private static void jugerT483(double[] boisApres) {
        boolean change = boisAvecPack[2] >= boisAvant[2] + MONTEE_T483;
        boolean revenu = true;
        for (int canal = 0; canal < 3; canal++) {
            revenu &= Math.abs(boisApres[canal] - boisAvant[canal]) <= RETOUR_T483;
        }
        RAPPORT.noter("T-483", packDisponible && change && revenu, String.format(Locale.ROOT,
                "%s : %s ; face du modèle ressource avant le pack %s, avec %s, après %s — le bleu doit monter"
                        + " d'au moins %d avec le pack, et chaque canal revenir à %d près",
                NATIF ? "natif" : "vanilla",
                packDisponible ? "pack de test disponible" : "PACK DE TEST INTROUVABLE (" + PACK_DE_TEST + ")",
                rgb(boisAvant), rgb(boisAvecPack), rgb(boisApres), MONTEE_T483, RETOUR_T483));
    }

    private static String rgb(double[] couleur) {
        return String.format(Locale.ROOT, "(%.1f, %.1f, %.1f)", couleur[0], couleur[1], couleur[2]);
    }

    /**
     * T-476 (§19.13, R-1580) : la transparence ordonnée. Rouge devant, bleu derrière, sur l'axe de la
     * caméra : triés du plus loin au plus près, le bleu se dessine d'abord, le rouge s'y mêle
     * par-dessus, et au centre du panneau du fond le rouge l'emporte sur le bleu. Dans l'ordre
     * inverse, le bleu l'emporterait : c'est ce que le verdict distingue, dans chaque backend.
     */
    private static void jugerT476(CapturesDuBanc.Capture capture, Vue vue) {
        float[] centre = projeter(vue, positionCube().add(X_BLEU, 0.5, 0.0), capture.largeur(), capture.hauteur());
        int x = Math.round(centre[0]);
        int y = Math.round(centre[1]);
        double[] couleur = CapturesDuBanc.couleurAutour(capture, x, y, 3);
        RAPPORT.noter("T-476", couleur[0] >= couleur[2] + MARGE_T476, String.format(Locale.ROOT,
                "%s : au centre du panneau du fond (%d, %d), rouge %.1f, vert %.1f, bleu %.1f — le rouge du"
                        + " panneau de devant doit l'emporter d'au moins %d",
                NATIF ? "natif" : "vanilla", x, y, couleur[0], couleur[1], couleur[2], MARGE_T476));
    }

    /**
     * {@return l'écart-type de luminance au cœur de la face avant d'un panneau, telle qu'elle se
     * projette à l'écran — la moitié centrale de sa boîte, loin des bords}
     */
    private static double ecartDansLePanneau(CapturesDuBanc.Capture capture, Vue vue, double dz) {
        Vec3 pied = positionPanneau(dz);
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        // La face avant, tournée vers l'est : x = +0,05, y de 0 à 1, z de -0,5 à +0,5 autour du pied.
        for (double y : new double[] {0.0, 1.0}) {
            for (double z : new double[] {-0.5, 0.5}) {
                float[] ecran = projeter(vue, pied.add(0.05, y, z), capture.largeur(), capture.hauteur());
                minX = Math.min(minX, ecran[0]);
                minY = Math.min(minY, ecran[1]);
                maxX = Math.max(maxX, ecran[0]);
                maxY = Math.max(maxY, ecran[1]);
            }
        }
        float marqueX = (maxX - minX) / 4f;
        float marqueY = (maxY - minY) / 4f;
        return CapturesDuBanc.ecartTypeDeLuminance(capture,
                Math.round(minX + marqueX), Math.round(minY + marqueY),
                Math.round(maxX - marqueX), Math.round(maxY - marqueY));
    }

    /**
     * T-491d (R-1493) : chaque démarrage de backend depuis l'installation du journal y a laissé une
     * entrée, la dernière décrit le backend actif, et /axion status signale chacune des capacités
     * que ce backend n'a pas — indisponible ou pas encore livrée —, avec son repli.
     */
    private static void jugerT491d() {
        List<String> entrees = journal.entreesDuRendu();
        int demarres = AxionRenderPass.backendStarts() - demarragesALInstallation;
        AxionRuntime runtime = RuntimeAccess.get();
        RenderCapabilities matrice = runtime == null ? null : runtime.renderCapabilities();
        if (matrice == null) {
            RAPPORT.noter("T-491d, journal et statut", false, "aucune matrice de capacités au runtime");
            return;
        }
        List<String> description = matrice.describe();
        boolean actif = matrice.selection().kind() == AxionRenderPass.activeBackend();
        boolean journalComplet = demarres >= 1 && entrees.size() == demarres;
        boolean derniere = !entrees.isEmpty()
                && entrees.get(entrees.size() - 1).equals(JournalDuBanc.ENTREE_RENDU + String.join("\n  ", description));
        String statut = String.join("\n", sortieDuStatut);
        int absentes = 0;
        int signalees = 0;
        for (RenderCapabilities.Entry ligne : matrice.entries()) {
            if (ligne.availability() == RenderCapabilities.Availability.AVAILABLE) {
                continue;
            }
            signalees++;
            if (!statut.contains(ligne.capability().label() + " — " + ligne.detail())) {
                absentes++;
            }
        }
        boolean rapporte = statut.contains("  rendu : " + description.get(0))
                && description.subList(1, description.size()).stream().allMatch(l -> statut.contains("    " + l));
        RAPPORT.noter("T-491d, journal et statut", actif && journalComplet && derniere && rapporte && signalees > 0 && absentes == 0,
                String.format(Locale.ROOT,
                        "overlay : verdict C-73 ; backend %s ; journal : %d entrée(s) pour %d démarrage(s), la dernière %s ; /axion status :"
                                + " %d ligne(s), matrice %s, %d capacité(s) sans repli dit sur %d non disponible(s)",
                        matrice.selection().kind(), entrees.size(), demarres,
                        derniere ? "conforme à la matrice active" : "DIFFÉRENTE de la matrice active",
                        sortieDuStatut.size(), rapporte ? "reproduite" : "INCOMPLÈTE", absentes, signalees));
    }

    /**
     * T-904 (R-762) : une variante remise en service à la demande ne fait pas d'à-coup mesurable.
     * Deux critères, pour la remise en service compilée comme pour celle relue du cache :
     * <ul>
     *   <li>ce qu'AXION y ajoute lui-même — le temps que les variantes prennent au render thread —
     *       ne dépasse, à aucune frame, {@code budgets.render_prep_ns}, tout le budget de préparation
     *       du rendu d'une frame : mesuré directement, il ne dépend pas du bruit de la scène ;
     *   <li>aucune frame ne dure plus que la plus lente des frames témoins augmentée de ce budget.
     * </ul>
     * Le second seul ne suffit pas : au premier relevé, une relecture du cache prenait 3,6 ms au
     * render thread et passait sous des frames témoins bruitées (banc du 2026-10-12). La remise en
     * service compilée sans parallèle est relevée et jugée par les mêmes critères, sans entrer dans
     * le verdict : c'est le chemin d'un pilote sans compilation parallèle (ADR-127 §4).
     *
     * <p>Jugé sur un GPU matériel seulement (décision de Killian, 2026-10-12, ADR-127 §4) : sous un
     * rendu logiciel, la compilation se fait sur le CPU dans l'appel même, et une seule liaison y
     * dépasse le budget (llvmpipe en CI : 2,4 à 3,4 ms) — un chiffre de performance ne vaut que sur
     * du matériel (R-2230). Là, T-904 est mesuré et rapporté, non jugé.
     */
    private static void jugerT904() {
        long budget = ConfigLoader.load(Scope.COMMON, FMLPaths.CONFIGDIR.get(), System.getProperties())
                .getInt("budgets.render_prep_ns");
        long temoinMax = maximum(temoinT904.intervalles);
        long plafond = temoinMax + budget;
        boolean compileeSansACoup = sansACoup(compileeT904, budget, plafond);
        boolean relueSansACoup = sansACoup(relueT904, budget, plafond);
        String renderer = GL11.glGetString(GL11.GL_RENDERER);
        String detail = String.format(Locale.ROOT,
                "%s ; frames témoins : %d, médiane %.2f ms, la plus lente %.2f ms ; budget des variantes %.2f ms par"
                        + " frame (budgets.render_prep_ns), plafond des frames %.2f ms ; %s ; %s ; %s (hors verdict)",
                renderer, temoinT904.intervalles.size(), millis(mediane(temoinT904.intervalles)), millis(temoinMax),
                millis(budget), millis(plafond), decrire("compilée", compileeT904, budget, plafond),
                decrire("relue du cache", relueT904, budget, plafond),
                decrire("compilée sans parallèle", serielleT904, budget, plafond));
        if (logiciel(renderer)) {
            RAPPORT.nonJuge("T-904", "rendu logiciel, mesuré sans être jugé (ADR-127 §4) — " + detail);
        } else {
            RAPPORT.noter("T-904", compileeSansACoup && relueSansACoup, detail);
        }
    }

    /** {@return vrai si le renderer OpenGL est un rendu logiciel : llvmpipe, softpipe, SwiftShader} */
    private static boolean logiciel(String renderer) {
        String nom = renderer == null ? "" : renderer.toLowerCase(Locale.ROOT);
        return nom.contains("llvmpipe") || nom.contains("softpipe") || nom.contains("swiftshader");
    }

    /** {@return vrai si une série de T-904 tient ses deux critères} */
    private static boolean sansACoup(SerieT904 serie, long budget, long plafond) {
        return !serie.intervalles.isEmpty() && maximum(serie.variantes) <= budget && maximum(serie.intervalles) <= plafond;
    }

    /** {@return une série de T-904, dite en millisecondes, avec son jugement et sa frame la plus lente décomposée} */
    private static String decrire(String quoi, SerieT904 serie, long budget, long plafond) {
        return String.format(Locale.ROOT, "%s : %d frame(s), variantes au render thread %.3f ms au plus, frame la plus"
                        + " lente %.2f ms — %s%s", quoi, serie.intervalles.size(), millis(maximum(serie.variantes)),
                millis(maximum(serie.intervalles)), sansACoup(serie, budget, plafond) ? "sans à-coup" : "À-COUP",
                decomposer(serie));
    }

    /**
     * {@return ce qui remplit la frame la plus lente d'une série, hors verdict} Les passes d'AXION
     * comprennent les variantes ; les collectes de la JVM se mesurent à la milliseconde, et peuvent
     * chevaucher les passes ; « hors d'AXION » est ce qui reste de la frame une fois les passes ôtées.
     */
    private static String decomposer(SerieT904 serie) {
        if (serie.intervalles.isEmpty()) {
            return "";
        }
        int rang = 0;
        for (int i = 1; i < serie.intervalles.size(); i++) {
            if (serie.intervalles.get(i) > serie.intervalles.get(rang)) {
                rang = i;
            }
        }
        long frame = serie.intervalles.get(rang);
        long passe = serie.passes.get(rang);
        return String.format(Locale.ROOT, " (frame %d : passes d'AXION %.2f ms, dont variantes %.3f ms ; collectes de"
                        + " la JVM %.0f ms en %d ; hors d'AXION %.2f ms)", rang, millis(passe),
                millis(serie.variantes.get(rang)), millis(serie.collectesNanos.get(rang)),
                serie.collectes.get(rang), millis(frame - passe));
    }

    private static long maximum(List<Long> valeurs) {
        long maximum = 0;
        for (long valeur : valeurs) {
            maximum = Math.max(maximum, valeur);
        }
        return maximum;
    }

    private static long mediane(List<Long> valeurs) {
        if (valeurs.isEmpty()) {
            return 0;
        }
        List<Long> triees = new ArrayList<>(valeurs);
        triees.sort(null);
        return triees.get(triees.size() / 2);
    }

    private static double millis(long nanos) {
        return nanos / 1_000_000.0;
    }

    private static void jugerT472() {
        boolean actif = GlStateCheck.ENABLED && GlStateCheck.checks() > 0;
        RAPPORT.noter("T-472", actif && GlStateCheck.differences() == 0 && GlStateCheck.errors() == 0,
                String.format(Locale.ROOT,
                        "contrôle %s, %d passe(s) contrôlée(s), %d état(s) non restauré(s), %d erreur(s) GL"
                                + " dans les passes",
                        GlStateCheck.ENABLED ? "actif" : "INACTIF (axion.debug.gl absent)",
                        GlStateCheck.checks(), GlStateCheck.differences(), GlStateCheck.errors()));
    }

    private static void jugerT473() {
        List<String> horsDuFil = journal.horsDuFil();
        RAPPORT.noter("T-473", horsDuFil.isEmpty(), horsDuFil.isEmpty()
                ? "aucun appel GL signalé hors du render thread"
                : String.join(" | ", horsDuFil.subList(0, Math.min(5, horsDuFil.size()))));
        List<String> erreurs = journal.erreursAxion();
        RAPPORT.noter("erreurs AXION", erreurs.isEmpty(), erreurs.isEmpty()
                ? "aucune erreur d'AXION au journal"
                : erreurs.size() + " erreur(s), dont : " + erreurs.get(0));
    }

    // --- Projection ------------------------------------------------------------------------------

    /** {@return la boîte, en pixels inclus, que couvre le cube posé en {@link #positionCube()}} */
    private static int[] boiteAttendue(Vue vue, float[] rotation, int largeur, int hauteur) {
        Quaternionf q = new Quaternionf(rotation[0], rotation[1], rotation[2], rotation[3]);
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        // Le maillage du cube de test : [-0,5 ; 0,5] × [0 ; 1] × [-0,5 ; 0,5], origine au bas.
        for (float dx : new float[] {-0.5f, 0.5f}) {
            for (float dy : new float[] {0f, 1f}) {
                for (float dz : new float[] {-0.5f, 0.5f}) {
                    Vector3f coin = q.transform(new Vector3f(dx, dy, dz));
                    float[] ecran = projeter(vue, positionCube().add(coin.x, coin.y, coin.z), largeur, hauteur);
                    minX = Math.min(minX, ecran[0]);
                    minY = Math.min(minY, ecran[1]);
                    maxX = Math.max(maxX, ecran[0]);
                    maxY = Math.max(maxY, ecran[1]);
                }
            }
        }
        // Un pixel est couvert si son centre l'est.
        return new int[] {
            (int) Math.ceil(minX - 0.5f), (int) Math.ceil(minY - 0.5f),
            (int) Math.floor(maxX - 0.5f), (int) Math.floor(maxY - 0.5f)
        };
    }

    /**
     * {@return la boîte, en pixels inclus, que couvrent deux cubes de {@code test/deux_corps} :
     * {@code [-0,5 ; 0,5] × [0 ; 1] × [-0,5 ; 0,5]} autour de l'origine de chacun, à sa pose}
     */
    private static int[] boiteDesCubes(
            Vue vue, CapturesDuBanc.Capture capture, Vec3 a, Quaternionf rotationA, Vec3 b, Quaternionf rotationB) {
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        Vec3[] origines = {a, b};
        Quaternionf[] rotations = {rotationA, rotationB};
        for (int cube = 0; cube < 2; cube++) {
            for (float dx : new float[] {-0.5f, 0.5f}) {
                for (float dy : new float[] {0f, 1f}) {
                    for (float dz : new float[] {-0.5f, 0.5f}) {
                        Vector3f coin = new Quaternionf(rotations[cube]).transform(new Vector3f(dx, dy, dz));
                        float[] ecran = projeter(vue, origines[cube].add(coin.x, coin.y, coin.z), capture.largeur(),
                                capture.hauteur());
                        minX = Math.min(minX, ecran[0]);
                        minY = Math.min(minY, ecran[1]);
                        maxX = Math.max(maxX, ecran[0]);
                        maxY = Math.max(maxY, ecran[1]);
                    }
                }
            }
        }
        return new int[] {
            (int) Math.ceil(minX - 0.5f), (int) Math.ceil(minY - 0.5f),
            (int) Math.floor(maxX - 0.5f), (int) Math.floor(maxY - 0.5f)
        };
    }

    /** {@return la position à l'écran d'un point du monde, en pixels depuis le coin haut gauche} */
    private static float[] projeter(Vue vue, Vec3 point, int largeur, int hauteur) {
        Vector4f v = new Vector4f(
                (float) (point.x - vue.camera().x),
                (float) (point.y - vue.camera().y),
                (float) (point.z - vue.camera().z),
                1f);
        vue.pose().transform(v);
        vue.projection().transform(v);
        return new float[] {(v.x / v.w * 0.5f + 0.5f) * largeur, (0.5f - v.y / v.w * 0.5f) * hauteur};
    }

    /**
     * {@return la luminance au centre du dessus, puis de chaque face latérale tournée vers la
     * caméra, du cube tourné}
     */
    private static double[] luminancesDesFaces(CapturesDuBanc.Capture capture, Vue vue) {
        Quaternionf q = new Quaternionf(HUITIEME_DE_TOUR[0], HUITIEME_DE_TOUR[1], HUITIEME_DE_TOUR[2], HUITIEME_DE_TOUR[3]);
        Vector3f[] normales = {
            new Vector3f(0, 1, 0), new Vector3f(1, 0, 0), new Vector3f(-1, 0, 0), new Vector3f(0, 0, 1), new Vector3f(0, 0, -1)
        };
        List<Double> luminances = new ArrayList<>();
        for (Vector3f normale : normales) {
            Vector3f n = q.transform(new Vector3f(normale));
            Vector3f centre = q.transform(new Vector3f(normale).mul(0.5f)).add(0f, 0.5f, 0f);
            Vec3 point = positionCube().add(centre.x, centre.y, centre.z);
            Vec3 versCamera = vue.camera().subtract(point);
            if (n.x * versCamera.x + n.y * versCamera.y + n.z * versCamera.z <= 0) {
                continue;
            }
            float[] ecran = projeter(vue, point, capture.largeur(), capture.hauteur());
            luminances.add(CapturesDuBanc.luminanceAutour(capture, (int) ecran[0], (int) ecran[1], 2));
        }
        return luminances.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /** {@return le plus grand écart, en pixels, entre la boîte d'un masque et la boîte attendue} */
    private static int ecart(CapturesDuBanc.Masque masque, int[] attendue) {
        if (masque.nombre() == 0) {
            return Integer.MAX_VALUE;
        }
        int[] mesuree = masque.boite();
        int pire = 0;
        for (int i = 0; i < 4; i++) {
            pire = Math.max(pire, Math.abs(mesuree[i] - attendue[i]));
        }
        return pire;
    }

    private static int aire(int[] boite) {
        return Math.max(0, boite[2] - boite[0] + 1) * Math.max(0, boite[3] - boite[1] + 1);
    }

    private static double[] arrondir(double[] valeurs) {
        double[] arrondies = new double[valeurs.length];
        for (int i = 0; i < valeurs.length; i++) {
            arrondies[i] = Math.round(valeurs[i] * 10) / 10.0;
        }
        return arrondies;
    }

    // --- Outils ----------------------------------------------------------------------------------

    private static CapturesDuBanc.Capture capturer(Minecraft minecraft, String nom) {
        return CapturesDuBanc.capturer(minecraft, dossier(minecraft).resolve(nom));
    }

    static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-rendertest");
    }

    /** {@return les erreurs GL en attente, qu'on vide} */
    private static int viderErreursGl() {
        int erreurs = 0;
        while (erreurs < 64 && GL11.glGetError() != GL11.GL_NO_ERROR) {
            erreurs++;
        }
        return erreurs;
    }

    /** Exécute des commandes avec les droits du serveur, sans écho. Sur le thread du serveur. */
    private static void commandes(MinecraftServer serveur, String... lignes) {
        CommandSourceStack source = serveur.createCommandSourceStack().withSuppressedOutput();
        for (String ligne : lignes) {
            serveur.getCommands().performPrefixedCommand(source, ligne);
        }
    }

    /** {@return ce qu'une commande, exécutée avec les droits du serveur, répond ligne à ligne} Sur le thread du serveur. */
    private static List<String> sortieDe(MinecraftServer serveur, String ligne) {
        List<String> sortie = new ArrayList<>();
        CommandSource recueil = new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                sortie.add(message.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
        serveur.getCommands().performPrefixedCommand(serveur.createCommandSourceStack().withSource(recueil), ligne);
        return List.copyOf(sortie);
    }

    private static void terminer(Minecraft minecraft, String echec) {
        fini = true;
        compter = false;
        if (echec != null) {
            RAPPORT.noter("banc", false, echec);
        }
        RAPPORT.ecrire(
                dossier(minecraft).resolve("rapport.json"),
                (System.currentTimeMillis() - debut) / 1000.0,
                journal == null ? List.of() : journal.erreursAxion());
        LOGGER.info("AXION banc de rendu : rapport {}, arrêt du client", RAPPORT.vert() ? "vert" : "ROUGE");
        minecraft.stop();
    }

    // --- Construction du scénario ----------------------------------------------------------------

    static void etape(String nom, Pas pas) {
        SCENARIO.add(new Etape(nom, pas));
    }

    static void une(String nom, Consumer<Minecraft> action) {
        etape(nom, mc -> {
            action.accept(mc);
            return true;
        });
    }

    /** Laisse passer {@code ticksAttendus} ticks du client. */
    static void pendant(String quoi, int ticksAttendus) {
        pendant(quoi, ticksAttendus, mc -> {});
    }

    /** Laisse passer {@code ticksAttendus} ticks du client, en jouant {@code aChaqueFrame} à chacune de leurs frames. */
    private static void pendant(String quoi, int ticksAttendus, Consumer<Minecraft> aChaqueFrame) {
        long[] depuis = {-1};
        etape("attendre " + quoi, mc -> {
            if (depuis[0] < 0) {
                depuis[0] = ticks;
            }
            aChaqueFrame.accept(mc);
            return ticks - depuis[0] >= ticksAttendus;
        });
    }

    private static void frames(int nombre) {
        etape(nombre + " frame(s)", mc -> framesDansLEtape >= nombre);
    }

    /** Attend que l'image ne change plus : voir {@link #RELEVES_EGAUX}. */
    private static void stabiliser(String quoi) {
        CapturesDuBanc.Capture[] precedent = new CapturesDuBanc.Capture[1];
        int[] egaux = new int[1];
        int[] differents = new int[1];
        long[] dernierReleve = {Long.MIN_VALUE};
        etape("stabiliser " + quoi, mc -> {
            if (dernierReleve[0] != Long.MIN_VALUE && ticks - dernierReleve[0] < TICKS_ENTRE_RELEVES) {
                return false;
            }
            dernierReleve[0] = ticks;
            CapturesDuBanc.Capture releve = CapturesDuBanc.capturer(mc, null);
            int ecarts = precedent[0] == null ? -1 : CapturesDuBanc.masque(precedent[0], releve).nombre();
            precedent[0] = releve;
            if (ecarts == 0) {
                egaux[0]++;
            } else {
                egaux[0] = 0;
                differents[0] = ecarts;
            }
            if (egaux[0] >= RELEVES_EGAUX) {
                return true;
            }
            if (System.nanoTime() - debutEtape > STABILITE_MAX_S * 1_000_000_000L) {
                throw new IllegalStateException("l'image change encore au bout de " + STABILITE_MAX_S
                        + " s (" + differents[0] + " pixel(s) au dernier écart)");
            }
            return false;
        });
    }

    /**
     * T-904 : oublie la variante CUTOUT et relève les frames jusqu'à sa remise en service, puis
     * {@value #FRAMES_APRES_T904} de plus.
     */
    private static void remettreEnService(String quoi, boolean duCache, boolean serielle, Consumer<SerieT904> garder) {
        une("oublier CUTOUT — " + quoi, mc -> {
            AxionRenderPass.forceSerialShaderCompile(serielle);
            if (!AxionRenderPass.forgetCutoutShaderVariant(duCache)) {
                throw new IllegalStateException("la variante CUTOUT n'est pas prête : rien à remettre en service");
            }
            serieT904 = new SerieT904();
            garder.accept(serieT904);
        });
        jusqua("CUTOUT de nouveau prête — " + quoi, 60, mc -> {
            AxionRenderPass.ShaderStats stats = AxionRenderPass.nativeShaderStats();
            return stats != null && stats.cutoutReady();
        });
        frames(FRAMES_APRES_T904);
        une("fermer la série — " + quoi, mc -> {
            serieT904 = null;
            AxionRenderPass.forceSerialShaderCompile(false);
        });
    }

    /** Recharge les ressources du client, et attend la fin du rechargement. */
    private static void recharger(String quoi) {
        une("recharger " + quoi, mc -> {
            demarragesAvantRechargement = AxionRenderPass.backendStarts();
            rechargement = mc.reloadResourcePacks();
        });
        jusqua("le rechargement fini — " + quoi, 300, mc -> rechargement.isDone() && mc.getOverlay() == null);
    }

    /** Bascule sur vanilla par des shaders refusés au rechargement (T-479), puis relève le natif. */
    private static void basculerSurVanilla(String quoi) {
        une("refuser les shaders — " + quoi, mc -> {
            journal.attendre(E_4001);
            AxionRenderPass.forceShaderFailure(true);
        });
        recharger(quoi);
        jusqua("la scène redessinée en vanilla — " + quoi, 120, mc -> redessinee(BackendSelection.Kind.VANILLA));
        une("relever la bascule — " + quoi, mc -> {
            journal.attendre(null);
            AxionRenderPass.forceShaderFailure(false);
            objetsVanilla.add(AxionRenderPass.nativeGlObjects());
            texturesVanilla.add(AxionRenderPass.liveTextures());
        });
    }

    /** Revient au natif par un rechargement, puis relève ses objets GL (T-492). */
    private static void revenirAuNatif(String quoi) {
        recharger(quoi);
        jusqua("la scène redessinée en natif — " + quoi, 120, mc -> redessinee(BackendSelection.Kind.NATIVE));
        une("relever le natif — " + quoi, mc -> {
            objetsNatif.add(AxionRenderPass.nativeGlObjects());
            texturesNatif.add(AxionRenderPass.liveTextures());
        });
    }

    /** {@return vrai quand un backend neuf, du type attendu, a redessiné toute la scène, assets compris} */
    private static boolean redessinee(BackendSelection.Kind attendu) {
        AxionRenderPass.FrameStats frame = AxionRenderPass.lastFrame();
        return AxionRenderPass.backendStarts() > demarragesAvantRechargement
                && AxionRenderPass.activeBackend() == attendu
                && frame.assemblies() == DERRIERE.size() + 1
                && frame.withAsset() == frame.assemblies();
    }

    /**
     * {@return les assemblies du monde, dans l'ordre de leurs identifiants, telles qu'elles seraient
     * persistées : leur NBT, écrit octet par octet (T-491b)} Sur le thread du serveur.
     */
    private static byte[] etatDuServeur(MinecraftServer serveur) {
        List<AxionEntity> assemblies = new ArrayList<>();
        for (Entity entite : serveur.overworld().getAllEntities()) {
            if (entite instanceof AxionEntity assembly) {
                assemblies.add(assembly);
            }
        }
        assemblies.sort(Comparator.comparingInt(Entity::getId));
        assembliesComparees = assemblies.size();
        ByteArrayOutputStream octets = new ByteArrayOutputStream();
        try (DataOutputStream sortie = new DataOutputStream(octets)) {
            sortie.writeInt(assemblies.size());
            for (AxionEntity assembly : assemblies) {
                sortie.writeInt(assembly.getId());
                NbtIo.write(assembly.saveWithoutId(new CompoundTag()), sortie);
            }
        } catch (IOException echec) {
            throw new UncheckedIOException("état du serveur illisible", echec);
        }
        return octets.toByteArray();
    }

    static void jusqua(String nom, int secondes, Predicate<Minecraft> condition) {
        etape(nom, mc -> {
            if (condition.test(mc)) {
                return true;
            }
            if (System.nanoTime() - debutEtape > secondes * 1_000_000_000L) {
                throw new IllegalStateException("toujours pas au bout de " + secondes + " s");
            }
            return false;
        });
    }

    /**
     * ADR-191 D5 et D6 chez un client, qui n'a que la definition posée et la pose dessinée : sur le maillon posé
     * derrière la caméra, au repos, {@code socket("avant")} répond comme au serveur ; un rayon parti 5 cm au-dessus de
     * lui le touche des deux côtés ; un rayon parti 3 blocs au-dessus de son centre touche des deux côtés la même
     * assembly, à la même distance.
     */
    private static void jugerLeRayonEtLeSocketChezLeClient() {
        AxionEntity[] auServeur = new AxionEntity[1];
        Vec3[][] rayons = new Vec3[2][];
        dev.axion.api.physics.RayHit[] vus = new dev.axion.api.physics.RayHit[2];
        org.joml.Vector3d[] place = new org.joml.Vector3d[1];
        serveur("viser le maillon et lire son socket au serveur", s -> {
            for (Entity entite : s.overworld().getAllEntities()) {
                if (entite instanceof AxionEntity assembly && "axion:test/maillon".equals(assembly.definitionId())) {
                    auServeur[0] = assembly;
                }
            }
            net.minecraft.world.phys.AABB boite = auServeur[0].getBoundingBox();
            Vec3 centre = boite.getCenter();
            rayons[0] = new Vec3[] {new Vec3(centre.x, boite.maxY + 0.05, centre.z), centre};
            rayons[1] = new Vec3[] {centre.add(0.0, 3.0, 0.0), centre};
            for (int i = 0; i < rayons.length; i++) {
                vus[i] = ApiPubliqueGameTests.rayonsExacts().raycast(s.overworld(), rayons[i][0], rayons[i][1]).orElseThrow();
            }
            place[0] = ForgeAxionApi.view(auServeur[0]).socket("avant").orElseThrow().worldPosition();
        });
        une("juger ADR-191 D5 et D6 chez le client", mc -> {
            AxionEntity client = (AxionEntity) mc.level.getEntity(auServeur[0].getId());
            var socket = ForgeAxionApi.view(client).socket("avant").orElseThrow();
            double ecart = socket.worldPosition().distance(place[0]);
            boolean juste = socket.isValid() && ecart < 0.02 && vus[0].assembly().id().equals(client.getUUID());
            StringBuilder dit = new StringBuilder(
                    String.format(Locale.ROOT, "socket à %.4f m de sa place au serveur", ecart));
            for (int i = 0; i < rayons.length; i++) {
                var chezLeClient = ApiPubliqueGameTests.rayonsExacts().raycast(mc.level, rayons[i][0], rayons[i][1]);
                var serveurVu = vus[i];
                juste &= chezLeClient.isPresent()
                        && chezLeClient.get().assembly().id().equals(serveurVu.assembly().id())
                        && Math.abs(chezLeClient.get().distance() - serveurVu.distance()) < 0.02
                        && chezLeClient.get().normal().distanceTo(serveurVu.normal()) < 0.02;
                dit.append(i == 0 ? " ; rayon court : " : " ; rayon long : ").append(impact(serveurVu))
                        .append(" au serveur, ")
                        .append(chezLeClient.map(BancDeRendu::impact).orElse("rien")).append(" chez le client");
            }
            RAPPORT.noter("ADR-191 D5 et D6 chez le client", juste, dit.toString());
        });
    }

    /**
     * ADR-193 D2 chez un client, qui ne connaît les attaches que par ce que le serveur lui en envoie : un second maillon
     * attaché au maillon posé derrière la caméra, un rayon lancé sur lui en excluant le premier le touche avec
     * {@code ASSEMBLY} et le traverse avec {@code ENSEMBLE}. Le second maillon est retiré ensuite.
     */
    private static void jugerLEnsembleChezLeClient() {
        AxionEntity[] paire = new AxionEntity[2];
        serveur("poser un second maillon à côté du premier", s -> {
            for (Entity entite : s.overworld().getAllEntities()) {
                if (entite instanceof AxionEntity assembly && "axion:test/maillon".equals(assembly.definitionId())) {
                    paire[0] = assembly;
                }
            }
            paire[1] = AssembliesDeTest.poser(s.overworld(), "axion:test/maillon",
                    paire[0].position().add(0.0, 0.0, 1.5), IDENTITE);
        });
        jusqua("le second maillon simulé", 60, mc -> paire[1].hasPhysicalBounds());
        serveur("attacher les deux maillons", s -> {
            var attache = ForgeAxionApi.view(paire[0]).attachments().attach("avant", ForgeAxionApi.view(paire[1]),
                    "arriere", "rope");
            if (attache.status() != dev.axion.api.attach.AttachResult.Status.ATTACHED) {
                throw new IllegalStateException("maillons non attachés : " + attache.message());
            }
        });
        jusqua("le client connaît l'attache", 60, mc -> mc.level.getEntity(paire[0].getId()) instanceof AxionEntity a
                && mc.level.getEntity(paire[1].getId()) instanceof AxionEntity b && b.hasPhysicalBounds()
                && a.clientEnsemble().contains(b));
        une("juger ADR-193 D2 chez le client", mc -> {
            AxionEntity premier = (AxionEntity) mc.level.getEntity(paire[0].getId());
            AxionEntity second = (AxionEntity) mc.level.getEntity(paire[1].getId());
            Vec3 centre = second.getBoundingBox().getCenter();
            var exclue = ForgeAxionApi.view(premier);
            var seule = ApiPubliqueGameTests.rayonsExacts().raycast(mc.level, centre.add(0.0, 3.0, 0.0), centre,
                    exclue, dev.axion.api.physics.RayExclusion.ASSEMBLY);
            var ensemble = ApiPubliqueGameTests.rayonsExacts().raycast(mc.level, centre.add(0.0, 3.0, 0.0), centre,
                    exclue, dev.axion.api.physics.RayExclusion.ENSEMBLE);
            boolean juste = seule.isPresent() && seule.get().assembly().id().equals(second.getUUID())
                    && ensemble.isEmpty();
            RAPPORT.noter("ADR-193 D2 chez le client", juste, "second maillon attaché, le premier exclu : ASSEMBLY "
                    + seule.map(BancDeRendu::impact).orElse("rien") + ", ENSEMBLE "
                    + ensemble.map(BancDeRendu::impact).orElse("rien"));
        });
        serveur("retirer le second maillon", s -> paire[1].discard());
        jusqua("le second maillon retiré", 60, mc -> mc.level.getEntity(paire[1].getId()) == null);
    }

    /**
     * C-73 (ADR-192 D8, T-570) : l'overlay de diagnostic, montré par-dessus l'interface, écrit ses sections et les
     * dessine, dans la langue du jeu (D11) ; il indique le backend actif et ses capacités, disponibles ou non (la part
     * de T-491d qu'ADR-128 lui laisse).
     */
    private static void jugerLOverlayDeDiagnostic() {
        boolean[] interfaceCachee = new boolean[1];
        CapturesDuBanc.Capture[] sans = new CapturesDuBanc.Capture[1];
        une("montrer l'interface sans l'overlay", mc -> {
            interfaceCachee[0] = mc.options.hideGui;
            mc.options.hideGui = false;
            DiagnosticOverlay.forceShown(false);
        });
        frames(3);
        une("montrer l'overlay de diagnostic", mc -> {
            sans[0] = capturer(mc, "c73_sans.png");
            DiagnosticOverlay.forceShown(true);
        });
        frames(3);
        une("juger C-73", mc -> {
            List<String> lignes = DiagnosticOverlay.shownLines();
            var avec = capturer(mc, "c73_overlay.png");
            int pixels = CapturesDuBanc.masque(sans[0], avec).nombre();
            boolean ecrit = lignes.stream().anyMatch(l -> l.startsWith("FPS "))
                    && lignes.contains(I18n.get("axion.diag.overlay.title"))
                    && indiquees(lignes, RuntimeAccess.get().renderCapabilities())
                    && (lignes.contains(I18n.get("axion.diag.overlay.degradations"))
                            || lignes.contains(I18n.get("axion.diag.overlay.no_degradation")))
                    && lignes.contains(I18n.get("axion.diag.overlay.budgets"));
            int caches = DiagnosticOverlay.hiddenLines();
            boolean lisible = caches == 0 && lignes.stream().noneMatch(l -> l.indexOf('\u00a7') >= 0);
            RAPPORT.noter("C-73 : l'overlay de diagnostic", ecrit && lisible && pixels > 2_000,
                    pixels + " pixels changés ; " + caches + " ligne(s) cachée(s) ; langue "
                            + mc.getLanguageManager().getSelected() + " ; " + lignes);
        });
        jugerLaToucheDeLOverlay(interfaceCachee);
    }

    /**
     * ADR-192 D11 : la touche de l'overlay est dans les Contrôles du jeu, sans touche au départ ; liée, elle le montre
     * puis le cache, comme sous les doigts d'un joueur.
     */
    private static void jugerLaToucheDeLOverlay(boolean[] interfaceCachee) {
        boolean[] vu = new boolean[3];
        une("lier une touche à l'overlay", mc -> {
            vu[0] = Arrays.asList(mc.options.keyMappings).contains(DiagnosticOverlay.TOGGLE)
                    && DiagnosticOverlay.TOGGLE.isUnbound();
            DiagnosticOverlay.TOGGLE.setKey(InputConstants.getKey("key.keyboard.f8"));
            KeyMapping.resetMapping();
            DiagnosticOverlay.forceShown(null);
        });
        pendant("l'overlay sans appui", 5);
        une("appuyer sur la touche de l'overlay", mc -> {
            vu[1] = DiagnosticOverlay.shownLines().isEmpty();
            KeyMapping.click(DiagnosticOverlay.TOGGLE.getKey());
        });
        pendant("l'overlay après l'appui", 5);
        frames(3);
        une("appuyer de nouveau", mc -> {
            vu[2] = !DiagnosticOverlay.shownLines().isEmpty();
            KeyMapping.click(DiagnosticOverlay.TOGGLE.getKey());
        });
        pendant("l'overlay après le second appui", 5);
        frames(3);
        une("juger la touche de l'overlay", mc -> {
            boolean cache = DiagnosticOverlay.shownLines().isEmpty();
            RAPPORT.noter("ADR-192 D11 : la touche de l'overlay", vu[0] && vu[1] && vu[2] && cache,
                    "dans les Contrôles et sans touche : " + vu[0] + " ; caché avant : " + vu[1]
                            + " ; montré après un appui : " + vu[2] + " ; caché après le second : " + cache);
            DiagnosticOverlay.TOGGLE.setKey(InputConstants.UNKNOWN);
            KeyMapping.resetMapping();
            mc.options.hideGui = interfaceCachee[0];
        });
    }

    /** {@return vrai si les lignes disent le backend et nomment chacune des capacités de sa matrice} */
    private static boolean indiquees(List<String> lignes, RenderCapabilities matrice) {
        String tout = String.join("\n", lignes);
        return lignes.contains(matrice.backendLine(I18n::get))
                && matrice.entries().stream().allMatch(e -> tout.contains(e.capability().label(I18n::get)));
    }

    /** {@return un impact en une ligne : la definition touchée, la distance et la normale} */
    private static String impact(dev.axion.api.physics.RayHit touche) {
        return String.format(Locale.ROOT, "%s à %.4f m (normale %.3f %.3f %.3f)", touche.assembly().definition(),
                touche.distance(), touche.normal().x, touche.normal().y, touche.normal().z);
    }

    /** Confie une action au thread du serveur intégré, et attend qu'elle soit faite. */
    static void serveur(String nom, Consumer<MinecraftServer> action) {
        @SuppressWarnings("unchecked")
        CompletableFuture<Void>[] tache = new CompletableFuture[1];
        etape(nom, mc -> {
            MinecraftServer serveur = mc.getSingleplayerServer();
            if (tache[0] == null) {
                tache[0] = serveur.submit(() -> action.accept(serveur));
            }
            if (!tache[0].isDone()) {
                if (System.nanoTime() - debutEtape > 60_000_000_000L) {
                    throw new IllegalStateException("le serveur n'a pas répondu en 60 s");
                }
                return false;
            }
            tache[0].join();
            return true;
        });
    }
}
