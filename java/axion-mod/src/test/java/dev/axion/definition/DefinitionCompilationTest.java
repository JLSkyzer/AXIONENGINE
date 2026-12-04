package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.asset.AnimClips;
import dev.axion.asset.AssetSource;
import dev.axion.asset.DefinitionCompiler;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-156 D3, D5 : la compilation des definitions, vue de Java, contre un faux natif. */
class DefinitionCompilationTest {

    private static final String PORTE = "mymod:axion/definitions/porte.json";
    private static final String CAISSE = "mymod:axion/definitions/caisse.json";
    private static final String MODELE = "mymod:axion/models/porte.glb";
    private static final byte[] A3D = {1, 2, 3};

    private static final DefinitionCompiler.Summary RESUME =
            new DefinitionCompiler.Summary(new int[] {0, 2}, 1, false, List.of(), AnimClips.NONE, new int[0]);

    /** Le natif simulé : une issue par empreinte, OK par défaut. */
    private static final class FakeCompiler implements DefinitionCompiler {
        final Map<Long, Result> results = new HashMap<>();
        final List<Long> compiled = new ArrayList<>();
        final List<Long> removed = new ArrayList<>();
        final List<Long> assets = new ArrayList<>();
        /** Les avertissements de l'asset, joints à chaque issue. */
        List<String> assetWarnings = List.of();

        @Override
        public Result compile(long definition, long assetId, byte[] a3d, byte[] defn) {
            compiled.add(definition);
            assets.add(assetId);
            return results.getOrDefault(definition, new Result(0, RESUME, -1, "")).withAssetWarnings(assetWarnings);
        }

        @Override
        public boolean remove(long definition) {
            removed.add(definition);
            return true;
        }
    }

    private static DefinitionRegistry registry(String... locations) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (String location : locations) {
            String json = location.equals(PORTE)
                    ? """
                      { "schema": 2, "asset": "mymod:models/porte.glb", "kind": "articulated",
                        "bodies": [ { "name": "cadre", "root_node": "cadre" } ],
                        "joints": [ { "name": "charniere", "type": "revolute", "a": "cadre", "b_node": "porte",
                                    "axis": [0, 1, 0] } ] }
                      """
                    : location.equals(CAISSE)
                            ? """
                              { "schema": 2, "asset": "mymod:models/porte.glb", "kind": "rigid_object" }
                              """
                            : """
                              { "schema": 2, "asset": "mymod:models/porte.glb", "kind": "articulated",
                                "bodies": [ { "name": "cadre" }, { "name": "battant" } ] }
                              """;
            files.put(location, json.getBytes(StandardCharsets.UTF_8));
        }
        AssetSource source = new AssetSource() {
            @Override
            public List<String> list() {
                return List.copyOf(files.keySet());
            }

            @Override
            public byte[] read(String path) {
                return files.get(path);
            }
        };
        return DefinitionRegistry.load(source, new DefinitionRules(true, Set.of(MODELE)::contains));
    }

    private static String id(String location) {
        return location.replace("axion/definitions/", "").replace(".json", "");
    }

    private static DefinitionCompilation.AssetStatus pret(String path) {
        return new DefinitionCompilation.AssetStatus(42L, A3D, false);
    }

    private static DefinitionCompilation.AssetStatus enCours(String path) {
        return new DefinitionCompilation.AssetStatus(42L, null, false);
    }

    @Test
    @DisplayName("ADR-156 D3 : une definition attend son asset, puis se compile contre lui")
    void attendSonAsset() {
        FakeCompiler natif = new FakeCompiler();
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registry(PORTE));

        assertFalse(compilation.pump(DefinitionCompilationTest::enCours, 0, System::nanoTime));
        assertFalse(compilation.isSettled());
        assertTrue(compilation.summary(id(PORTE)).isEmpty(), "rien tant que l'asset se compile");
        assertTrue(natif.compiled.isEmpty());

        assertTrue(compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime));
        assertTrue(compilation.isSettled());
        assertEquals(List.of(DefinitionIds.hash(id(PORTE))), natif.compiled, "par son empreinte");
        assertEquals(List.of(42L), natif.assets, "contre son asset");
        assertEquals(0, compilation.summary(id(PORTE)).orElseThrow().rootNode());
        assertTrue(compilation.effective().get(id(PORTE)).isPresent());
    }

    @Test
    @DisplayName("ADR-156 D4 : les tables refusées de l'asset vont au journal en le nommant, une fois par asset")
    void lesAvertissementsDeLAssetVontAuJournal() {
        FakeCompiler natif = new FakeCompiler();
        natif.assetWarnings = List.of("table ANIM refusée, asset au repos : section tronquée");
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registry(PORTE, CAISSE));
        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);

        List<String> journal = compilation.drainJournal();
        assertEquals(2, natif.compiled.size(), "les deux definitions de l'asset se compilent");
        List<String> lignes = journal.stream().filter(ligne -> ligne.contains("table ANIM refusée")).toList();
        assertEquals(1, lignes.size(), () -> "une fois pour l'asset partagé : " + journal);
        assertTrue(lignes.get(0).startsWith("AXION : asset "), lignes.get(0));
        assertTrue(lignes.get(0).contains("porte.glb"), "l'asset nommé : " + lignes.get(0));
        assertTrue(compilation.summary(id(PORTE)).isPresent(), "l'avertissement ne refuse pas la definition");

        // Une nouvelle compilation le redit, une fois.
        compilation.reset(registry(PORTE, CAISSE));
        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);
        assertEquals(1, compilation.drainJournal().stream().filter(ligne -> ligne.contains("table ANIM")).count());
    }

    @Test
    @DisplayName("R-580 : un refus du natif retire la definition, son chemin et son nom au journal")
    void refusDuNatif() {
        FakeCompiler natif = new FakeCompiler();
        natif.results.put(DefinitionIds.hash(id(PORTE)), new DefinitionCompiler.Result(
                DefinitionCompiler.E_DEFINITION_INVALID, null, 1, "aucun node de ce nom dans l'asset"));
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registry(PORTE, CAISSE));
        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);

        DefinitionRegistry effective = compilation.effective();
        assertTrue(effective.get(id(PORTE)).isEmpty(), "refusée");
        assertTrue(effective.get(id(CAISSE)).isPresent(), "l'autre se compile");
        String ligne = "E-7001 " + PORTE + " — $.joints[0].b_node « porte » : aucun node de ce nom dans l'asset";
        assertTrue(effective.refusals().contains(ligne), () -> String.join("\n", effective.refusals()));
        assertEquals(List.of(ligne), compilation.drainJournal());
        assertEquals(List.of(), compilation.drainJournal(), "une fois");
    }

    @Test
    @DisplayName("R-1640 : sans son asset, la definition est désactivée (E-3001)")
    void assetIndisponible() {
        FakeCompiler natif = new FakeCompiler();
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registry(CAISSE));
        compilation.pump(path -> new DefinitionCompilation.AssetStatus(0, null, true), 0, System::nanoTime);
        assertTrue(compilation.effective().get(id(CAISSE)).isEmpty());
        assertTrue(compilation.effective().refusals().get(0).startsWith("E-3001 " + CAISSE + " — $.asset"));
        assertTrue(natif.compiled.isEmpty());
    }

    @Test
    @DisplayName("R-580 : ce que Java refuse avant le natif l'est à son chemin, sans appel natif")
    void refusDeJava() {
        String fautive = "mymod:axion/definitions/fautive.json";
        FakeCompiler natif = new FakeCompiler();
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registry(fautive));
        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);
        assertTrue(natif.compiled.isEmpty());
        assertTrue(compilation.effective().refusals().get(0).startsWith("E-7001 " + fautive + " — $.bodies[1] : "));
    }

    @Test
    @DisplayName("ADR-156 D3 : un rechargement vide le registre natif, et tout attend de nouveau")
    void rechargement() {
        FakeCompiler natif = new FakeCompiler();
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registry(PORTE, CAISSE));
        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);
        assertEquals(2, compilation.compiledCount());

        DefinitionRegistry suivante = registry(CAISSE);
        compilation.reset(suivante);
        assertEquals(Set.of(DefinitionIds.hash(id(PORTE)), DefinitionIds.hash(id(CAISSE))), Set.copyOf(natif.removed));
        assertEquals(0, compilation.compiledCount());
        assertFalse(compilation.isSettled());
        assertTrue(compilation.effective() == suivante, "la registry chargée, telle quelle, en attendant");
    }

    @Test
    @DisplayName("R-474 : sous le budget, une compilation au moins par appel, la suite au suivant")
    void budget() {
        FakeCompiler natif = new FakeCompiler();
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registry(PORTE, CAISSE));
        long[] maintenant = {0};
        // Chaque lecture de l'horloge avance de 10 ns ; le budget en vaut 5.
        java.util.function.LongSupplier horloge = () -> maintenant[0] += 10;
        compilation.pump(DefinitionCompilationTest::pret, 5, horloge);
        assertEquals(1, natif.compiled.size(), "une au moins, pas davantage");
        compilation.pump(DefinitionCompilationTest::pret, 5, horloge);
        assertEquals(2, natif.compiled.size());
        assertTrue(compilation.isSettled());
    }

    @Test
    @DisplayName("R-930 : les avertissements de la compilation vont au journal ; un échec de la frontière refuse")
    void avertissementsEtEchecs() {
        FakeCompiler natif = new FakeCompiler();
        natif.results.put(DefinitionIds.hash(id(PORTE)), new DefinitionCompiler.Result(0,
                new DefinitionCompiler.Summary(new int[] {0}, 0, false, List.of("racine animée (R-930)"), AnimClips.NONE,
                        new int[0]), -1, ""));
        natif.results.put(DefinitionIds.hash(id(CAISSE)),
                new DefinitionCompiler.Result(-2002, null, -1, "tampon trop petit"));
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registry(PORTE, CAISSE));
        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);
        List<String> journal = compilation.drainJournal();
        assertTrue(journal.contains("AXION : definition " + id(PORTE) + " : racine animée (R-930)"), journal::toString);
        assertTrue(journal.contains("E-2002 " + CAISSE + " — $ : compilation impossible : tampon trop petit"),
                journal::toString);
        assertTrue(compilation.effective().get(id(PORTE)).isPresent());
        assertTrue(compilation.effective().get(id(CAISSE)).isEmpty());
    }

    /** Une definition de schéma 9 à l'échelle de sa definition, centre de masse à 1 bloc de haut. */
    private static DefinitionRegistry registreEchelle(double echelle) {
        String json = "{ \"schema\": 9, \"scale\": " + echelle + ", \"asset\": \"mymod:models/porte.glb\","
                + " \"kind\": \"rigid_object\", \"physics\": { \"center_of_mass\": [0.0, 1.0, 0.0] } }";
        AssetSource source = new AssetSource() {
            @Override
            public List<String> list() {
                return List.of(CAISSE);
            }

            @Override
            public byte[] read(String path) {
                return json.getBytes(StandardCharsets.UTF_8);
            }
        };
        return DefinitionRegistry.load(source, new DefinitionRules(true, Set.of(MODELE)::contains));
    }

    private static double hauteurDuCentre(Definition definition) {
        return definition.root().getAsJsonObject("physics").getAsJsonArray("center_of_mass").get(1).getAsDouble();
    }

    @Test
    @DisplayName("ADR-189 D2 : une variante d'échelle se compile sous son identifiant, à l'échelle composée, et se partage")
    void uneVarianteSeCompileEtSePartage() {
        FakeCompiler natif = new FakeCompiler();
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registreEchelle(0.5));
        assertTrue(compilation.effective().get(id(CAISSE)).isPresent(), "la definition à 0,5 est acceptée");

        assertEquals(id(CAISSE), compilation.acquire(id(CAISSE), 1.0), "à 1, la definition elle-même");
        assertEquals(0, compilation.variantCount());
        String variante = compilation.acquire(id(CAISSE), 2.0);
        assertEquals(id(CAISSE) + "#scale=1.0", variante, "0,5 × 2 : l'échelle effective nomme la variante");
        assertEquals(variante, compilation.acquire(id(CAISSE), 2.0), "le même facteur partage la variante");
        assertEquals(variante, compilation.acquire(id(CAISSE), 2.0004), "arrondi au millième : 2,000");
        assertEquals(1, compilation.variantCount());

        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);
        assertTrue(natif.compiled.contains(DefinitionIds.hash(variante)), "compilée sous sa propre empreinte");
        HeldDefinition tenue = compilation.held(variante).orElseThrow();
        HeldDefinition base = compilation.held(id(CAISSE)).orElseThrow();
        assertEquals(variante, tenue.definition().id());
        assertEquals(1.0, tenue.definition().scale(), "l'asset se lit à l'échelle composée");
        assertEquals(0.5, hauteurDuCentre(base.definition()), "la definition à 0,5 : 1 devient 0,5");
        assertEquals(1.0, hauteurDuCentre(tenue.definition()), "la variante double encore : 1, la taille d'origine");
        assertEquals(base.definition().sha256(), tenue.definition().sha256(),
                "l'empreinte est celle du document de l'auteur");
    }

    @Test
    @DisplayName("ADR-189 D2 : la dernière instance qui rend une variante la retire, du natif aussi")
    void laDerniereQuiRendLaRetire() {
        FakeCompiler natif = new FakeCompiler();
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registreEchelle(1.0));
        String variante = compilation.acquire(id(CAISSE), 3.0);
        compilation.acquire(id(CAISSE), 3.0);
        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);

        compilation.release(variante);
        assertEquals(1, compilation.variantCount(), "une instance la tient encore");
        assertTrue(compilation.held(variante).isPresent());
        compilation.release(variante);
        assertEquals(0, compilation.variantCount());
        assertTrue(compilation.held(variante).isEmpty(), "retirée");
        assertTrue(natif.removed.contains(DefinitionIds.hash(variante)), "et retirée du natif");
        compilation.release(variante);
        compilation.release(id(CAISSE));
        assertTrue(compilation.held(id(CAISSE)).isPresent(), "rendre la definition de base ne la retire pas");
    }

    @Test
    @DisplayName("ADR-189 D2 : au plafond de variantes, une échelle de plus est refusée en se nommant ; une connue passe")
    void lePlafondRefuse() {
        DefinitionCompilation compilation = new DefinitionCompilation(new FakeCompiler(), true, name -> 0);
        compilation.maxVariants(2);
        compilation.reset(registreEchelle(1.0));
        compilation.acquire(id(CAISSE), 2.0);
        compilation.acquire(id(CAISSE), 3.0);
        DefinitionCompilation.VariantRefusal refus = assertThrows(
                DefinitionCompilation.VariantRefusal.class, () -> compilation.acquire(id(CAISSE), 4.0));
        assertTrue(refus.getMessage().contains("content.max_scale_variants"), refus.getMessage());
        assertTrue(refus.getMessage().contains(id(CAISSE)), refus.getMessage());
        compilation.acquire(id(CAISSE), 2.0);
        compilation.release(id(CAISSE) + "#scale=3.0");
        compilation.acquire(id(CAISSE), 4.0);
        assertEquals(2, compilation.variantCount(), "une place rendue, une place reprise");
    }

    @Test
    @DisplayName("ADR-189 D1 : un facteur ou une échelle effective hors de 0,1 à 10, ou une definition inconnue, sont refusés")
    void lesBornesRefusent() {
        DefinitionCompilation compilation = new DefinitionCompilation(new FakeCompiler(), true, name -> 0);
        compilation.reset(registreEchelle(4.0));
        for (double facteur : new double[] {0.05, 11.0, 3.0, Double.NaN}) {
            assertThrows(DefinitionCompilation.VariantRefusal.class, () -> compilation.acquire(id(CAISSE), facteur),
                    "facteur " + facteur + " (definition à 4)");
        }
        assertThrows(DefinitionCompilation.VariantRefusal.class, () -> compilation.acquire("mymod:rien", 2.0));
        assertEquals(0, compilation.variantCount(), "aucun refus ne laisse de variante");
        assertEquals(id(CAISSE) + "#scale=8.0", compilation.acquire(id(CAISSE), 2.0), "4 × 2, sous la borne");
    }

    @Test
    @DisplayName("ADR-189 D2 : un rechargement refait les variantes de la definition rechargée, et abandonne celles sans base")
    void unRechargementRefaitLesVariantes() {
        FakeCompiler natif = new FakeCompiler();
        DefinitionCompilation compilation = new DefinitionCompilation(natif, true, name -> 0);
        compilation.reset(registreEchelle(1.0));
        String variante = compilation.acquire(id(CAISSE), 2.0);
        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);
        assertEquals(2.0, hauteurDuCentre(compilation.held(variante).orElseThrow().definition()));

        compilation.reset(registreEchelle(1.0));
        assertEquals(1, compilation.variantCount(), "la variante survit au rechargement");
        assertTrue(compilation.held(variante).isEmpty(), "mais attend de nouveau sa compilation");
        compilation.pump(DefinitionCompilationTest::pret, 0, System::nanoTime);
        assertTrue(compilation.held(variante).isPresent());

        compilation.reset(registry(PORTE));
        assertEquals(0, compilation.variantCount(), "sans sa definition de base, plus de variante");
    }

    @Test
    @DisplayName("budgets.asset_ns_per_tick : les definitions prennent le reste ; nul, elles restent sans limite")
    void leResteDuBudgetDuTick() {
        assertEquals(0, DefinitionCompilation.remaining(0, 5_000), "nul : sans limite, comme la passe des assets");
        assertEquals(600, DefinitionCompilation.remaining(1_000, 400));
        assertEquals(1, DefinitionCompilation.remaining(1_000, 1_000), "épuisé : jamais sans limite");
        assertEquals(1, DefinitionCompilation.remaining(1_000, 4_000));
    }
}
