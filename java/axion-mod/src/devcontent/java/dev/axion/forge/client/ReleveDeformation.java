package dev.axion.forge.client;

import dev.axion.asset.GeometryTransfer;
import dev.axion.forge.AssemblyRuntime;
import dev.axion.forge.AxionEntity;
import dev.axion.render.DeformAsset;
import dev.axion.render.DeformCpu;
import dev.axion.render.DeformPage;
import dev.axion.render.DeformPage.Layer;
import dev.axion.render.DeformStore;
import dev.axion.render.DeformSurface;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL31;

/**
 * Ce que le rendu tient du champ de déformation, maillon par maillon, pour un film ou un essai : les pages reçues, puis par
 * assembly son champ, son niveau et ses régions actives. Une bosse que le natif a et que l'écran n'a pas se perd entre deux de
 * ces lignes (recette de M6, 2026-12-30).
 *
 * <p>Contenu de développement, jamais empaqueté ; dans ce paquet pour lire l'état du rendu. Fil de rendu seul.
 */
public final class ReleveDeformation {

    private ReleveDeformation() {}

    /**
     * {@return vrai si le rendu tient un champ pour cette assembly} Vrai aussi hors du cadre : c'est ce que la caméra
     * retrouvera en y revenant (A415).
     *
     * @param assembly l'assembly, côté client
     */
    public static boolean tient(AxionEntity assembly) {
        return DeformClient.store().hasField(AssemblyRuntime.handleIndexOf(assembly), AssemblyRuntime.GENERATION);
    }

    /** {@return vrai si ce client tient lui-même les champs d'un serveur distant (ADR-240)} */
    public static boolean distant() {
        return ClientDeformation.active();
    }

    /**
     * {@return le creux le plus profond que le rendu tient pour cette assembly, en mètres ; 0 sans champ}
     *
     * @param assembly l'assembly, côté client
     */
    public static double creux(AxionEntity assembly) {
        DeformClient.Prepared prepared = DeformClient.preparedFor(assembly);
        double plus = 0.0;
        for (int region = 0; prepared != null && region < prepared.asset().geometry().regionCount(); region++) {
            plus = Math.max(plus, creux(assembly, region));
        }
        return plus;
    }

    /**
     * {@return la somme des creux les plus profonds de chaque région, en mètres : une tôle arrivée à sa borne (R-1211) ne s'enfonce plus,
     * mais un choc plus fort en enfonce davantage autour}
     *
     * @param assembly l'assembly, côté client
     */
    public static double creuxCumules(AxionEntity assembly) {
        DeformClient.Prepared prepared = DeformClient.preparedFor(assembly);
        double somme = 0.0;
        for (int region = 0; prepared != null && region < prepared.asset().geometry().regionCount(); region++) {
            somme += creux(assembly, region);
        }
        return somme;
    }

    /**
     * {@return ce que le rendu lit du champ d'une assembly à cette image : son niveau (-1, aucun champ montré), ses nœuds, ses
     * résidus, et ses régions à champ élastique}
     *
     * @param assembly l'assembly, côté client
     */
    public static int[] etat(AxionEntity assembly) {
        DeformClient.Prepared prepared = DeformClient.preparedFor(assembly);
        int[] etat = {prepared == null ? -1 : prepared.level(), 0, 0, 0};
        for (int region = 0; prepared != null && region < prepared.asset().geometry().regionCount(); region++) {
            DeformStore.Shown vue = DeformClient.store().shown(prepared.index(), prepared.generation(), region, prepared.level());
            if (vue != null) {
                etat[1] += vue.res()[0] * vue.res()[1] * vue.res()[2];
                etat[2] += vue.residualCount();
                etat[3] += vue.elastic() ? 1 : 0;
            }
        }
        return etat;
    }

    private static float creux(AxionEntity assembly, int region) {
        return plusLong(DeformClient.store().plastic(
                AssemblyRuntime.handleIndexOf(assembly), AssemblyRuntime.GENERATION, region));
    }

    private static float plusLong(float[] vecteurs) {
        float plus = 0f;
        for (int i = 0; vecteurs != null && i + 2 < vecteurs.length; i += 3) {
            plus = Math.max(plus, longueur(vecteurs[i], vecteurs[i + 1], vecteurs[i + 2]));
        }
        return plus;
    }

    private static float longueur(float x, float y, float z) {
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

    /**
     * Un sommet que le champ déplace.
     *
     * @param mesh rang de son mesh
     * @param region sa région
     * @param ecart son déplacement, en mètres
     * @param repos sa place au repos, dans l'espace de son mesh
     * @param deplacement ce que le champ lui ajoute
     */
    public record Sommet(int mesh, int region, float ecart, float[] repos, float[] deplacement) {}

    /**
     * {@return le sommet que le champ tenu par le rendu déplace le plus, calculé comme le shader ; {@code null} sans champ}
     *
     * @param assembly l'assembly, côté client
     */
    public static Sommet pire(AxionEntity assembly) {
        DeformClient.Prepared prepared = DeformClient.preparedFor(assembly);
        if (prepared == null) {
            return null;
        }
        GeometryTransfer geometry = prepared.asset().mesh();
        DeformSurface.Lattice[] champs = DeformCpu.lattices(prepared.asset().geometry(), DeformClient.store(),
                prepared.index(), prepared.generation(), prepared.level());
        Sommet pire = null;
        for (GeometryTransfer.Draw draw : geometry.draws()) {
            DeformAsset.Draw pose = prepared.asset().draw(draw.mesh(), draw.node(), draw.nodeFlags(), false);
            float[][] bouge = pose == null ? null
                    : DeformCpu.mesh(geometry, draw.mesh(), geometry.positions(), geometry.normals(), 0, pose, champs, null);
            int premier = geometry.meshes().get(draw.mesh()).vertexOffset();
            for (int i = 0; bouge != null && i < bouge[0].length; i += 3) {
                float[] repos = java.util.Arrays.copyOfRange(geometry.positions(), premier * 3 + i, premier * 3 + i + 3);
                float[] de = {bouge[0][i] - repos[0], bouge[0][i + 1] - repos[1], bouge[0][i + 2] - repos[2]};
                float ecart = longueur(de[0], de[1], de[2]);
                if (pire == null || ecart > pire.ecart()) {
                    pire = new Sommet(draw.mesh(), geometry.region(premier + i / 3), ecart, repos, de);
                }
            }
        }
        return pire;
    }

    /**
     * {@return ce que le shader lit d'autre que le miroir du CPU, région par région ; vide si les deux disent la même chose} Les
     * tampons sont relus au GPU : un pilote qui rend sa mémoire neuve à zéro cache une page jamais écrite, un autre l'affiche en
     * pointes (recette de M6, 2026-12-31). Vide aussi pour le backend vanilla, qui lit le miroir.
     *
     * @param assembly l'assembly, côté client
     */
    public static String ecartsAuGpu(AxionEntity assembly) {
        DeformClient.Prepared prepared = DeformClient.preparedFor(assembly);
        int[] tampons = tampons();
        if (prepared == null || tampons == null) {
            return "";
        }
        DeformStore store = DeformClient.store();
        StringBuilder ecarts = new StringBuilder();
        for (int region = 0; region < prepared.asset().geometry().regionCount(); region++) {
            DeformStore.Shown vue = store.shown(prepared.index(), prepared.generation(), region, prepared.level());
            if (vue == null) {
                continue;
            }
            int noeuds = vue.res()[0] * vue.res()[1] * vue.res()[2];
            float[] plastique = store.plastic(prepared.index(), prepared.generation(), region);
            ByteBuffer lu = relire(tampons, Layer.PLASTIC, vue.plasticBase(), noeuds);
            int faux = 0;
            float plus = 0f;
            for (int i = 0; i < noeuds; i++) {
                float[] v = new float[3];
                for (int c = 0; c < 3; c++) {
                    v[c] = lu.get(i * 4 + c) * vue.quantStep();
                }
                if (v[0] != plastique[i * 3] || v[1] != plastique[i * 3 + 1] || v[2] != plastique[i * 3 + 2]) {
                    faux++;
                    plus = Math.max(plus, longueur(v[0], v[1], v[2]));
                }
            }
            if (faux > 0) {
                ecarts.append(String.format(Locale.ROOT, "région %d : %d nœuds plastiques sur %d, jusqu'à %.3f m ; ", region, faux,
                        noeuds, plus));
            }
            if (vue.elastic()) {
                float[] elastique = store.elastic(prepared.index(), prepared.generation(), region);
                lu = relire(tampons, Layer.ELASTIC, vue.elasticBase(), noeuds);
                faux = 0;
                for (int i = 0; i < noeuds * 3; i++) {
                    // Le miroir rend l'élastique déjà décodé ; le même demi-flottant se relit ici.
                    if (demi(lu.getShort(i / 3 * 8 + i % 3 * 2)) != elastique[i]) {
                        faux++;
                    }
                }
                if (faux > 0) {
                    ecarts.append(String.format(Locale.ROOT, "région %d : %d composantes élastiques ; ", region, faux));
                }
            }
            int[][] residus = store.residuals(prepared.index(), prepared.generation(), region);
            if (vue.residualCount() > 0) {
                lu = relire(tampons, Layer.RESIDUAL, vue.residualBase(), vue.residualCount());
                faux = 0;
                for (int i = 0; i < vue.residualCount(); i++) {
                    if (lu.getInt(i * 8) != residus[i][0] || lu.get(i * 8 + 4) != residus[i][1]
                            || lu.get(i * 8 + 5) != residus[i][2] || lu.get(i * 8 + 6) != residus[i][3]) {
                        faux++;
                    }
                }
                if (faux > 0) {
                    ecarts.append(String.format(Locale.ROOT, "région %d : %d résidus ; ", region, faux));
                }
            }
        }
        return ecarts.toString();
    }

    /** Un demi-flottant IEEE 754, fini. */
    private static float demi(short bits) {
        int exposant = bits >> 10 & 0x1F;
        int mantisse = bits & 0x3FF;
        double valeur = exposant == 0 ? mantisse * Math.pow(2, -24) : (1024 + mantisse) * Math.pow(2, exposant - 25);
        return (float) (bits < 0 ? -valeur : valeur);
    }

    /** Les éléments d'une couche tels que le GPU les a, à partir d'un texel. */
    private static ByteBuffer relire(int[] tampons, Layer couche, int texel, int nombre) {
        int octets = couche.pageBytes() / DeformPage.PAGE_NODES;
        ByteBuffer lu = ByteBuffer.allocateDirect(nombre * octets).order(ByteOrder.LITTLE_ENDIAN);
        GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, tampons[couche.ordinal()]);
        GL15.glGetBufferSubData(GL31.GL_COPY_READ_BUFFER, (long) texel * octets, lu);
        GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
        return lu;
    }

    /** Les tampons du backend natif, ou {@code null} : lus par réflexion, le rendu livré n'a pas à les exposer pour un film. */
    private static int[] tampons() {
        try {
            Field relais = DeformClient.class.getDeclaredField("GPU");
            relais.setAccessible(true);
            Object gpu = relais.get(null);
            Field cible = gpu.getClass().getDeclaredField("target");
            cible.setAccessible(true);
            if (!(cible.get(gpu) instanceof NativeDeform natif)) {
                return null;
            }
            Field tampons = NativeDeform.class.getDeclaredField("buffers");
            tampons.setAccessible(true);
            return (int[]) tampons.get(natif);
        } catch (ReflectiveOperationException change) {
            throw new IllegalStateException("le relevé ne connaît plus le chemin des tampons du GPU", change);
        }
    }

    /**
     * {@return une ligne pour le magasin, puis une par assembly}
     *
     * @param assemblies les assemblies à relever, côté client
     */
    public static List<String> lire(List<AxionEntity> assemblies) {
        List<String> lignes = new ArrayList<>();
        DeformStore store = DeformClient.store();
        lignes.add(String.format(Locale.ROOT, "magasin : %s, %d assemblies, %d pages en attente, niveau global %d",
                store.counters(), store.assemblies(), store.pending(), DeformClient.globalLevel()));
        lignes.add("pont : " + DeformFeedTick.state() + ", rejeu client " + ClientDeformation.active());
        for (AxionEntity assembly : assemblies) {
            int index = AssemblyRuntime.handleIndexOf(assembly);
            DeformClient.Prepared prepared = DeformClient.preparedFor(assembly);
            StringBuilder ligne = new StringBuilder(String.format(Locale.ROOT, "assembly %d : champ %s, niveau %d", index,
                    store.hasField(index, AssemblyRuntime.GENERATION), DeformClient.levelOf(assembly)));
            if (prepared != null) {
                int regions = prepared.asset().geometry().regionCount();
                ligne.append(", ").append(prepared.block().active()).append(" régions actives sur ").append(regions);
                for (int region = 0; region < regions; region++) {
                    float plus = creux(assembly, region);
                    float elastique = plusLong(store.elastic(index, AssemblyRuntime.GENERATION, region));
                    float pas = store.quantStep(index, AssemblyRuntime.GENERATION, region);
                    float residu = 0f;
                    int[][] residus = store.residuals(index, AssemblyRuntime.GENERATION, region);
                    for (int[] r : residus) {
                        residu = Math.max(residu, longueur(r[1], r[2], r[3]) * pas);
                    }
                    if (plus > 0f || elastique > 0f || residu > 0f) {
                        ligne.append(String.format(Locale.ROOT,
                                ", région %d : %.3f (élastique %.3f, %d résidus jusqu'à %.3f, %d déchirés)", region, plus,
                                elastique, residus.length, residu,
                                store.tornVertices(index, AssemblyRuntime.GENERATION, region).length));
                    }
                }
                Sommet pire = pire(assembly);
                if (pire != null) {
                    ligne.append(String.format(Locale.ROOT, ", pire sommet : %.3f, mesh %d, région %d, au repos %s, déplacé de %s",
                            pire.ecart(), pire.mesh(), pire.region(), java.util.Arrays.toString(pire.repos()),
                            java.util.Arrays.toString(pire.deplacement())));
                }
            }
            lignes.add(ligne.toString());
        }
        return lignes;
    }
}
