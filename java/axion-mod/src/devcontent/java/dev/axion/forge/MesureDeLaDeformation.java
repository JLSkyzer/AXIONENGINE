package dev.axion.forge;

import com.google.gson.GsonBuilder;
import dev.axion.bridge.NativeBridge;
import dev.axion.forge.client.AxionRenderPass;
import dev.axion.forge.client.ReleveDeformation;
import dev.axion.quality.QualityLevel;
import dev.axion.quality.QualitySubsystem;
import dev.axion.render.GpuPassTimings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11;

/**
 * B-25 (PARTIE 30.2, R-1297) : le coût GPU d'un sommet déformé, mesuré en jeu sur le backend natif.
 *
 * <p>Quatre rangées de {@value #COPIES} plaques de {@value #SOMMETS} sommets, une par point cardinal autour de la caméra, qui n'en
 * voit qu'une à la fois : la plaque rigide, la même déformable et intacte, la même cabossée, la même cabossée sous une région de 16³
 * nœuds. Les plaques se voient par la tranche, pour que le temps de la passe soit celui des sommets et non des pixels. Chaque tour
 * mesure tous les cas l'un après l'autre ; une dérive de la carte les touche donc tous.
 *
 * <p>Le coût d'un sommet est l'écart au temps de la plaque intacte, rapporté aux sommets dessinés. Les échantillons bruts vont dans
 * {@code b25.json}, que {@code tools/bench/bench.py import-b25} archive (R-2231).
 *
 * <p>Contenu de développement, jamais empaqueté (R-1790).
 */
final class MesureDeLaDeformation {

    static final int COPIES = 32;
    static final int SOMMETS = 65 * 65;
    static final int TOURS = 6;
    private static final int FRAMES = 300;
    /** Un horodatage se lit jusqu'à {@link GpuPassTimings#DEPTH} frames plus tard : les premières frames d'une vue sont d'avant. */
    private static final int FRAMES_ECARTEES = 20;
    private static final double DISTANCE = 3.3;
    private static final double PAS = 0.03;
    private static final float COUP = 2.0e3f;
    /** Le retour élastique dure {@code deformation.elastic_release_s}, 5 s ; une seconde de marge. */
    private static final int TICKS_DU_RETOUR = 6 * 20;
    /** Le niveau demandé par une image part au natif au tick suivant ; quelques-uns de marge. */
    private static final int TICKS_DU_NIVEAU = 10;

    private static final float[] FACE_AU_NORD = {0f, 0f, 0f, 1f};
    private static final float[] FACE_A_L_EST = {0f, 0.70710678f, 0f, 0.70710678f};

    /** Une rangée : sa definition, la vue qui la montre et sa place. */
    private enum Rangee {
        RIGIDE("axion:test/mesure/plaque_rigide", 180f, 0, -1),
        INTACTE("axion:test/mesure/plaque_souple", 90f, -1, 0),
        CABOSSEE("axion:test/mesure/plaque_souple", 0f, 0, 1),
        FINE("axion:test/mesure/plaque_fine", -90f, 1, 0);

        private final String definition;
        private final float lacet;
        private final int x;
        private final int z;
        private final List<AxionEntity> posees = new ArrayList<>();

        Rangee(String definition, float lacet, int x, int z) {
            this.definition = definition;
            this.lacet = lacet;
            this.x = x;
            this.z = z;
        }
    }

    /**
     * Ce qu'on mesure : une rangée, et l'état du champ que le rendu doit y lire. La même bosse à chaque niveau de qualité
     * (R-2243), sur les deux finesses de région ; {@code Q3_REBOND}, pendant le retour élastique ; {@code REPAREE}, la même plaque
     * redressée.
     */
    private enum Cas {
        RIGIDE(Rangee.RIGIDE, 0, false, false),
        INTACTE(Rangee.INTACTE, 0, false, false),
        Q0(Rangee.CABOSSEE, 0, false, false),
        Q1(Rangee.CABOSSEE, 1, false, false),
        Q2(Rangee.CABOSSEE, 2, false, false),
        Q3(Rangee.CABOSSEE, 3, false, true),
        Q3_REBOND(Rangee.CABOSSEE, 3, true, true),
        Q4(Rangee.CABOSSEE, 4, false, true),
        FINE_Q1(Rangee.FINE, 1, false, false),
        FINE_Q2(Rangee.FINE, 2, false, false),
        FINE_Q3(Rangee.FINE, 3, false, true),
        FINE_Q4(Rangee.FINE, 4, false, true),
        REPAREE(Rangee.CABOSSEE, 0, false, false);

        private final Rangee rangee;
        private final int niveau;
        private final boolean elastique;
        private final boolean residus;
        private final List<long[]> gpu = new ArrayList<>();
        private final List<long[]> preparation = new ArrayList<>();
        private int[] etat = {0, 0, 0, 0};
        private boolean conforme = true;

        Cas(Rangee rangee, int niveau, boolean elastique, boolean residus) {
            this.rangee = rangee;
            this.niveau = niveau;
            this.elastique = elastique;
            this.residus = residus;
        }

        private String nom() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private static int surface;

    private MesureDeLaDeformation() {}

    /** Les étapes, après le monde chargé et les réglages figés. */
    static void scenario(RapportDuBanc rapport) {
        BancDeRendu.serveur("poser les quatre rangées", MesureDeLaDeformation::poser);
        BancDeRendu.jusqua("les plaques reçues", 300, mc -> mc.levelRenderer.hasRenderedAllChunks()
                && AxionRenderPass.lastFrame().withAsset() == AxionRenderPass.lastFrame().assemblies()
                && Arrays.stream(Rangee.values()).allMatch(rangee -> rangee.posees.stream()
                        .allMatch(plaque -> mc.level.getEntity(plaque.getId()) != null)));
        // Une première passe non mesurée : les variantes du shader se compilent à la demande, la variante de base dessine d'ici là.
        cogner(Rangee.FINE, Rangee.CABOSSEE);
        for (Rangee rangee : Rangee.values()) {
            regarder(rangee);
            BancDeRendu.pendant("les variantes de la rangée " + rangee, 20);
        }
        BancDeRendu.jusqua("les variantes prêtes", 120, mc -> {
            AxionRenderPass.ShaderStats stats = AxionRenderPass.nativeShaderStats();
            return stats != null && stats.pending() == 0;
        });
        reparer(Rangee.CABOSSEE, Rangee.FINE);
        // Le tour 0 est de chauffe, entier et non retenu : le GPU n'y a pas encore pris sa fréquence.
        for (int tour = 0; tour <= TOURS; tour++) {
            boolean retenu = tour > 0;
            mesurer(Cas.RIGIDE, retenu);
            mesurer(Cas.INTACTE, retenu);
            cogner(Rangee.FINE, Rangee.CABOSSEE);
            mesurer(Cas.Q3_REBOND, retenu);
            BancDeRendu.pendant("le retour élastique", TICKS_DU_RETOUR);
            mesurer(Cas.Q3, retenu);
            mesurer(Cas.FINE_Q3, retenu);
            // Les niveaux descendent ensuite : les résidus ne survivent pas sous Q-3 et ne se reconstruisent pas.
            regler(QualityLevel.ULTRA);
            mesurer(Cas.Q4, retenu);
            mesurer(Cas.FINE_Q4, retenu);
            regler(QualityLevel.MEDIUM);
            mesurer(Cas.Q2, retenu);
            mesurer(Cas.FINE_Q2, retenu);
            regler(QualityLevel.LOW);
            mesurer(Cas.Q1, retenu);
            mesurer(Cas.FINE_Q1, retenu);
            regler(QualityLevel.OFF);
            mesurer(Cas.Q0, retenu);
            // Chaque tour repart de plaques droites : sur une tôle déjà saturée, un coup de plus ne laisse aucun résidu.
            regler(QualityLevel.LOW);
            reparer(Rangee.CABOSSEE, Rangee.FINE);
            mesurer(Cas.REPAREE, retenu);
        }
        BancDeRendu.une("rendre la qualité de la déformation", mc -> AxionRenderPass.quality().auto(QualitySubsystem.DEFORMATION));
        BancDeRendu.une("juger B-25", mc -> juger(rapport, BancDeRendu.dossier(mc).resolve("b25.json")));
    }

    private static void poser(MinecraftServer serveur) {
        surface = BancDeRendu.surface(serveur);
        for (Rangee rangee : Rangee.values()) {
            for (int i = 0; i < COPIES; i++) {
                double cote = (i - (COPIES - 1) / 2.0) * PAS;
                Vec3 place = new Vec3(0.5 + rangee.x * DISTANCE + (rangee.x == 0 ? cote : 0.0), surface,
                        0.5 + rangee.z * DISTANCE + (rangee.z == 0 ? cote : 0.0));
                rangee.posees.add(AssembliesDeTest.poser(serveur.overworld(), rangee.definition, place,
                        rangee.x == 0 ? FACE_A_L_EST : FACE_AU_NORD));
            }
        }
    }

    private static void regler(QualityLevel niveau) {
        BancDeRendu.une("régler la déformation à " + niveau,
                mc -> AxionRenderPass.quality().force(QualitySubsystem.DEFORMATION, niveau));
    }

    private static void regarder(Rangee rangee) {
        BancDeRendu.une("regarder la rangée " + rangee, mc -> BancDeRendu.viser(rangee.lacet, 10f));
    }

    /**
     * Frappe des rangées au niveau haut, chacune regardée avant : le niveau d'un engin suit l'image, et un choc reçu hors de
     * l'image se joue au dernier niveau connu, sans rebond ni résidus. La dernière rangée reste regardée.
     */
    private static void cogner(Rangee... rangees) {
        regler(QualityLevel.HIGH);
        for (Rangee rangee : rangees) {
            regarder(rangee);
            BancDeRendu.pendant("le niveau haut de la rangée " + rangee, TICKS_DU_NIVEAU);
        }
        BancDeRendu.serveur("cogner les plaques", s -> {
            for (Rangee rangee : rangees) {
                float[] normale = rangee.x == 0 ? new float[] {1f, 0f, 0f} : new float[] {0f, 0f, 1f};
                for (AxionEntity plaque : rangee.posees) {
                    Vec3 centre = plaque.position();
                    plaque.queueHit(new DamageIntake.Hit(false, new double[] {centre.x, centre.y + 1.0, centre.z}, normale, COUP, 0f,
                            dev.axion.physics.SimCommandStream.NO_SOURCE, 4, 1 << 1, 0, "axion:banc"));
                }
            }
        });
    }

    /** Redresse les plaques, et attend que le rendu n'ait plus rien d'elles : ni page, ni variante déformée (INV-16, T-1741). */
    private static void reparer(Rangee... rangees) {
        BancDeRendu.serveur("réparer les plaques", s -> {
            long contexte = RuntimeAccess.get().outcome().context();
            for (Rangee rangee : rangees) {
                for (AxionEntity plaque : rangee.posees) {
                    int code = NativeBridge.repairDeformation(contexte, NativeBridge.deformAssembly(
                            AssemblyRuntime.handleIndexOf(plaque), AssemblyRuntime.GENERATION), NativeBridge.ALL_PARTS, 1f);
                    if (code != NativeBridge.OK) {
                        throw new IllegalStateException("réparation refusée, code " + code);
                    }
                }
            }
        });
        BancDeRendu.jusqua("les plaques réparées au rendu", 30, mc -> Arrays.stream(rangees).flatMap(rangee -> rangee.posees.stream())
                .noneMatch(plaque -> mc.level.getEntity(plaque.getId()) instanceof AxionEntity vue && ReleveDeformation.tient(vue)));
    }

    private static void mesurer(Cas cas, boolean retenu) {
        regarder(cas.rangee);
        BancDeRendu.pendant("le niveau et les pages de la rangée " + cas.rangee, TICKS_DU_NIVEAU);
        long[] gpu = new long[FRAMES];
        long[] preparation = new long[FRAMES];
        int[] vues = {0};
        BancDeRendu.etape("mesurer « " + cas.nom() + " »", mc -> {
            int rang = vues[0]++ - FRAMES_ECARTEES;
            if (rang >= 0) {
                gpu[rang] = AxionRenderPass.gpuPassNanos(GpuPassTimings.Pass.OPAQUE);
                preparation[rang] = AxionRenderPass.framePrepNanos();
            }
            if (rang < FRAMES - 1) {
                return false;
            }
            if (retenu) {
                releverLEtat(mc, cas);
                cas.gpu.add(gpu.clone());
                cas.preparation.add(preparation.clone());
            }
            return true;
        });
    }

    /** L'état du champ à la fin de la série : un cas qui n'a pas lu ce qu'il devait lire ne mesure rien. */
    private static void releverLEtat(Minecraft mc, Cas cas) {
        for (AxionEntity plaque : cas.rangee.posees) {
            int[] etat = mc.level.getEntity(plaque.getId()) instanceof AxionEntity vue
                    ? ReleveDeformation.etat(vue) : new int[] {-1, 0, 0, 0};
            cas.etat = etat;
            cas.conforme &= cas.niveau == 0 ? etat[1] == 0
                    : etat[0] == cas.niveau && etat[1] > 0 && etat[2] > 0 == cas.residus && etat[3] > 0 == cas.elastique;
        }
    }

    private static void juger(RapportDuBanc rapport, Path fichier) {
        Map<Cas, Double> medianes = new EnumMap<>(Cas.class);
        StringBuilder detail = new StringBuilder();
        boolean conformes = true;
        for (Cas cas : Cas.values()) {
            medianes.put(cas, mediane(cas.gpu.stream().flatMapToLong(Arrays::stream).toArray()));
            conformes &= cas.conforme && medianes.get(cas) > 0;
        }
        double sommets = (double) COPIES * SOMMETS;
        for (Cas cas : Cas.values()) {
            detail.append(String.format(Locale.ROOT, "%s%s %.1f µs (%+.3f ns par sommet ; niveau %d, %d nœuds, %d résidus%s%s)",
                    detail.isEmpty() ? "" : ", ", cas.nom(), medianes.get(cas) / 1e3,
                    (medianes.get(cas) - medianes.get(Cas.INTACTE)) / sommets, cas.etat[0], cas.etat[1], cas.etat[2],
                    cas.etat[3] > 0 ? ", élastique" : "", cas.conforme ? "" : ", ÉTAT INATTENDU"));
        }
        ecrire(fichier);
        rapport.noter("B-25", conformes, detail.toString());
        double ecart = Math.abs(medianes.get(Cas.INTACTE) - medianes.get(Cas.RIGIDE));
        double bruit = Math.max(etendue(Cas.RIGIDE), etendue(Cas.INTACTE));
        rapport.noter("T-910, coût d'une tôle intacte", ecart <= bruit, String.format(Locale.ROOT,
                "rigide %.1f µs, déformable et intacte %.1f µs : écart %.2f µs, quand la même rangée varie de %.2f µs d'un tour à l'autre",
                medianes.get(Cas.RIGIDE) / 1e3, medianes.get(Cas.INTACTE) / 1e3, ecart / 1e3, bruit / 1e3));
    }

    /** {@return l'écart entre le tour le plus lent et le plus rapide d'un cas, en nanosecondes} */
    private static double etendue(Cas cas) {
        double[] tours = cas.gpu.stream().mapToDouble(MesureDeLaDeformation::mediane).sorted().toArray();
        return tours[tours.length - 1] - tours[0];
    }

    private static double mediane(long[] valeurs) {
        long[] triees = valeurs.clone();
        Arrays.sort(triees);
        int milieu = triees.length / 2;
        return triees.length % 2 == 1 ? triees[milieu] : (triees[milieu - 1] + triees[milieu]) / 2.0;
    }

    private static void ecrire(Path fichier) {
        Map<String, Object> racine = new LinkedHashMap<>();
        racine.put("version", 1);
        racine.put("gpu", GL11.glGetString(GL11.GL_RENDERER));
        racine.put("pilote", GL11.glGetString(GL11.GL_VERSION));
        racine.put("jvm", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        racine.put("copies", COPIES);
        racine.put("sommets_par_copie", SOMMETS);
        racine.put("frames_ecartees", FRAMES_ECARTEES);
        List<Map<String, Object>> cas = new ArrayList<>();
        for (Cas un : Cas.values()) {
            Map<String, Object> releve = new LinkedHashMap<>();
            releve.put("cas", un.nom());
            releve.put("conforme", un.conforme);
            releve.put("niveau", un.etat[0]);
            releve.put("noeuds", un.etat[1]);
            releve.put("residus", un.etat[2]);
            releve.put("elastique", un.etat[3] > 0);
            releve.put("gpu_ns", un.gpu);
            releve.put("preparation_ns", un.preparation);
            cas.add(releve);
        }
        racine.put("releves", cas);
        try {
            Files.createDirectories(fichier.getParent());
            Files.writeString(fichier, new GsonBuilder().disableHtmlEscaping().create().toJson(racine) + "\n", StandardCharsets.UTF_8);
        } catch (IOException echec) {
            throw new UncheckedIOException("mesure de B-25 impossible à écrire : " + fichier, echec);
        }
    }
}
