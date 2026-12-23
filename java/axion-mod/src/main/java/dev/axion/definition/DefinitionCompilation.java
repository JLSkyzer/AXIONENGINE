package dev.axion.definition;

import dev.axion.asset.AssetEntry;
import dev.axion.asset.AssetState;
import dev.axion.asset.DefinitionCompiler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.ToIntFunction;

/**
 * La compilation des definitions par le natif (étapes 4 et 5 de C-27, ADR-156 D2, D3, D5).
 *
 * <p>Chaque definition acceptée aux étapes 1 à 3 attend que son asset soit compilé, puis se compile
 * contre lui, sous le budget de la pompe d'assets ({@code budgets.asset_ns_per_tick}, R-474) : le
 * natif résout ses noms, forme ses corps et l'inscrit au registre de la session. Un refus — nom
 * introuvable, plafond, racine sous un node animé, asset indisponible — la retire de la registry
 * effective ({@link #effective()}), qui est celle que lisent l'apparition, le rendu et les commandes.
 *
 * <p>Un rechargement des definitions, des matériaux ou des assets repart de zéro ({@link #reset}) :
 * le registre natif est vidé de ce qu'il tenait, et tout attend de nouveau. Rien ne s'y compile contre
 * un asset ou un index de matériau périmé.
 *
 * <p>Les méthodes sont synchronisées : la pompe tourne au tick, un rechargement peut venir d'ailleurs.
 */
public final class DefinitionCompilation {

    private final DefinitionCompiler compiler;
    private final boolean withJoints;
    private final ToIntFunction<String> materialIndex;

    private DefinitionRegistry loaded = DefinitionRegistry.empty();
    private final SortedMap<String, Definition> pending = new TreeMap<>();
    private final Map<String, DefinitionCompiler.Summary> compiled = new HashMap<>();
    private final Map<String, Seating> seatings = new HashMap<>();
    /** Le nom de chaque node de l'asset d'une definition compilée, dans son ordre : ce que nomme un masque. */
    private final Map<String, List<String>> nodeNames = new HashMap<>();
    /** La pose de repos de chaque corps d'une definition compilée, dans le repère du corps racine (ADR-175 D2). */
    private final Map<String, BodyRests> bodyRests = new HashMap<>();
    private final Map<String, String> assetStamps = new HashMap<>();
    private final Map<String, Tuning> tunings = new HashMap<>();
    private final SortedMap<String, String> refused = new TreeMap<>();

    /** Le nombre de variantes d'échelle simultanées que le monde accepte par défaut (ADR-189 D2, Q2). */
    public static final int DEFAULT_MAX_VARIANTS = 64;

    /**
     * Une variante d'échelle d'instance (ADR-189 D2) : la definition de base à un facteur, compilée comme une autre sous
     * son identifiant {@link Definition#variantId}, tenue par autant d'instances que de {@code holders}.
     */
    private record Variant(String base, double factor, Definition definition, int holders) {

        Variant held(int count) {
            return new Variant(base, factor, definition, count);
        }
    }

    /** Les variantes d'échelle en vie, par identifiant. */
    private final SortedMap<String, Variant> variants = new TreeMap<>();

    private int maxVariants = DEFAULT_MAX_VARIANTS;

    /** Les assets dont les avertissements sont déjà au journal depuis le dernier {@link #reset}. */
    private final Set<String> warnedAssets = new HashSet<>();
    private final List<String> journal = new ArrayList<>();
    private DefinitionRegistry effective = loaded;

    /**
     * @param compiler le natif
     * @param withJoints faux si {@code modules.joints} est désactivé
     * @param materialIndex index d'un matériau physique dans la table de la session (ADR-149)
     */
    public DefinitionCompilation(
            DefinitionCompiler compiler, boolean withJoints, ToIntFunction<String> materialIndex) {
        this.compiler = compiler;
        this.withJoints = withJoints;
        this.materialIndex = materialIndex;
    }

    /**
     * Repart d'une registry chargée : le registre natif oublie ce qu'il tenait, et chaque definition
     * attend de nouveau sa compilation.
     *
     * @param registry les definitions acceptées aux étapes 1 à 3
     */
    public synchronized void reset(DefinitionRegistry registry) {
        for (String id : compiled.keySet()) {
            compiler.remove(DefinitionIds.hash(id));
        }
        compiled.clear();
        seatings.clear();
        nodeNames.clear();
        bodyRests.clear();
        assetStamps.clear();
        tunings.clear();
        refused.clear();
        pending.clear();
        warnedAssets.clear();
        loaded = registry;
        for (String id : registry.ids()) {
            registry.get(id).ifPresent(definition -> pending.put(id, definition));
        }
        // Une variante se refait de la definition rechargée ; si celle-ci a disparu, la variante disparaît avec elle.
        for (Map.Entry<String, Variant> entry : List.copyOf(variants.entrySet())) {
            Variant variant = entry.getValue();
            Definition base = registry.get(variant.base()).orElse(null);
            if (base == null) {
                variants.remove(entry.getKey());
                continue;
            }
            Definition rebuilt;
            try {
                rebuilt = base.scaledBy(variant.factor());
            } catch (IllegalArgumentException outOfRange) {
                variants.remove(entry.getKey());
                journal.add("AXION : échelle " + variant.factor() + " de « " + variant.base() + " » abandonnée au rechargement : "
                        + outOfRange.getMessage());
                continue;
            }
            variants.put(entry.getKey(), new Variant(variant.base(), variant.factor(), rebuilt, variant.holders()));
            pending.put(rebuilt.id(), rebuilt);
        }
        effective = registry;
    }

    /** Le refus d'une variante d'échelle : plafond atteint, facteur hors bornes, definition inconnue (ADR-189 D2). */
    public static final class VariantRefusal extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** @param message ce qui est refusé, et pourquoi */
        public VariantRefusal(String message) {
            super(message);
        }
    }

    /**
     * Règle le plafond de variantes d'échelle simultanées ({@code content.max_scale_variants}, ADR-189 D2).
     *
     * @param max le plafond, 1 au moins
     */
    public synchronized void maxVariants(int max) {
        this.maxVariants = Math.max(1, max);
    }

    /**
     * Prend une variante d'échelle d'une definition pour une instance (ADR-189 D2) : elle se crée si aucune instance ne
     * la tient, se compile comme une definition, et se partage entre les instances du même facteur.
     *
     * @param baseId identifiant de la definition de base
     * @param factor le facteur d'instance, de 0,1 à 10 ; il est arrondi au millième
     * @return l'identifiant à lire ({@link #held}) : celui de la definition elle-même à 1, sinon celui de la variante
     * @throws VariantRefusal si la definition est inconnue, si le facteur ou l'échelle effective sort de 0,1 à 10, ou si
     *     le monde tient déjà le plafond de variantes et que celle-ci serait une de plus
     */
    public synchronized String acquire(String baseId, double factor) {
        double rounded = Definition.roundedFactor(factor);
        Definition base = loaded.get(baseId).orElseThrow(() -> new VariantRefusal("definition « " + baseId + " » inconnue"));
        if (rounded == 1.0) {
            return baseId;
        }
        Definition scaled;
        try {
            scaled = base.scaledBy(rounded);
        } catch (IllegalArgumentException outOfRange) {
            throw new VariantRefusal(outOfRange.getMessage());
        }
        Variant existing = variants.get(scaled.id());
        if (existing != null) {
            variants.put(scaled.id(), existing.held(existing.holders() + 1));
            return scaled.id();
        }
        if (variants.size() >= maxVariants) {
            throw new VariantRefusal("plafond de " + maxVariants + " échelles différentes atteint (content.max_scale_variants) :"
                    + " « " + baseId + " » à " + rounded + " serait une de plus");
        }
        variants.put(scaled.id(), new Variant(baseId, rounded, scaled, 1));
        pending.put(scaled.id(), scaled);
        return scaled.id();
    }

    /**
     * Rend une variante d'échelle que prenait une instance ; la dernière à la rendre la retire, avec sa compilation.
     *
     * @param id ce que {@link #acquire} a rendu ; la definition de base elle-même ne se rend pas, c'est sans effet
     */
    public synchronized void release(String id) {
        Variant variant = variants.get(id);
        if (variant == null) {
            return;
        }
        if (variant.holders() > 1) {
            variants.put(id, variant.held(variant.holders() - 1));
            return;
        }
        variants.remove(id);
        pending.remove(id);
        if (compiled.remove(id) != null) {
            compiler.remove(DefinitionIds.hash(id));
        }
        seatings.remove(id);
        nodeNames.remove(id);
        bodyRests.remove(id);
        assetStamps.remove(id);
        tunings.remove(id);
        if (refused.remove(id) != null) {
            effective = loaded.without(refused);
        }
    }

    /**
     * {@return les definitions des variantes d'échelle en vie} Ce dont le registre d'assets doit tenir la variante.
     */
    public synchronized List<Definition> variantDefinitions() {
        List<Definition> out = new ArrayList<>();
        for (Variant variant : variants.values()) {
            out.add(variant.definition());
        }
        return out;
    }

    /** {@return le nombre de variantes d'échelle en vie} */
    public synchronized int variantCount() {
        return variants.size();
    }

    /**
     * {@return la definition d'un identifiant : celle du registre, ou une variante d'échelle en vie}
     *
     * @param id identifiant de la definition, ou de sa variante
     */
    private Definition definitionOf(String id) {
        Variant variant = variants.get(id);
        return variant != null ? variant.definition() : loaded.get(id).orElse(null);
    }

    /**
     * L'asset d'une definition, vu de sa compilation.
     *
     * @param assetId identifiant de l'asset, celui que porte son en-tête
     * @param compiled son conteneur compilé, ou {@code null} tant qu'il ne l'est pas
     * @param unavailable il n'existe pas, ou sa compilation a échoué
     */
    public record AssetStatus(long assetId, byte[] compiled, boolean unavailable) {

        /** {@return l'état d'un asset dont l'entrée n'est pas encore créée : la definition l'attend, elle n'est pas refusée} */
        public static AssetStatus waiting() {
            return new AssetStatus(0, null, false);
        }

        /**
         * {@return l'état d'une entrée du registre d'assets}
         *
         * @param entry l'entrée, ou {@code null} si le registre n'a pas cet asset
         */
        public static AssetStatus of(AssetEntry entry) {
            return entry == null
                    ? new AssetStatus(0, null, true)
                    : new AssetStatus(entry.assetId(), entry.compiled(), entry.state() == AssetState.FAILED);
        }
    }

    /**
     * {@return le budget qui reste à la passe des definitions après celle des assets, pour {@link #pump}}
     *
     * @param budgetNanos {@code budgets.asset_ns_per_tick} ; {@code 0} ou moins, sans limite
     * @param spentNanos ce que la passe des assets a pris
     */
    public static long remaining(long budgetNanos, long spentNanos) {
        // Un budget épuisé laisse une nanoseconde : zéro le dirait sans limite.
        return budgetNanos <= 0 ? 0 : Math.max(1, budgetNanos - spentNanos);
    }

    /**
     * Compile les definitions en attente dont l'asset est compilé.
     *
     * @param assets l'état d'un asset par son chemin ({@code <ns>:axion/<chemin>})
     * @param budgetNanos budget de l'appel ; {@code 0} ou moins, sans limite. Une compilation au
     *     moins se fait à chaque appel qui en a une à faire
     * @param clock horloge, en nanosecondes
     * @return vrai si une definition a été compilée ou refusée
     */
    public synchronized boolean pump(Function<String, AssetStatus> assets, long budgetNanos, LongSupplier clock) {
        long start = clock.getAsLong();
        int done = 0;
        for (Definition definition : List.copyOf(pending.values())) {
            AssetStatus asset = assets.apply(definition.assetKey());
            byte[] a3d = asset.compiled();
            if (a3d == null && !asset.unavailable()) {
                continue;
            }
            if (done > 0 && budgetNanos > 0 && clock.getAsLong() - start >= budgetNanos) {
                break;
            }
            done++;
            pending.remove(definition.id());
            if (a3d == null) {
                // R-1640 côté serveur : sans son asset, la definition est désactivée (E-3001).
                refuse(definition, "E-3001", "$.asset", "asset « " + definition.asset() + " » indisponible");
                continue;
            }
            compile(definition, asset.assetId(), a3d);
        }
        if (done > 0) {
            effective = loaded.without(refused);
        }
        return done > 0;
    }

    private void compile(Definition definition, long assetId, byte[] a3d) {
        DefinitionEncoder.Encoded encoded;
        try {
            encoded = DefinitionEncoder.encode(
                    definition, withJoints, loaded.collisionGroups(), materialIndex, loaded.tires());
        } catch (DefinitionException refusal) {
            refuse(definition, refusal.codeName(), refusal.path(), refusal.getMessage());
            return;
        }
        DefinitionCompiler.Result result = compiler.compile(definition.hash(), assetId, a3d, encoded.bytes());
        // ADR-156 D4 : les tables que l'asset a refusées, une fois par asset et par compilation, en le nommant.
        if (!result.assetWarnings().isEmpty() && warnedAssets.add(definition.asset())) {
            for (String warning : result.assetWarnings()) {
                journal.add("AXION : asset " + definition.asset() + " : " + warning);
            }
        }
        if (result.compiled()) {
            Seating seating;
            try {
                seating = Seating.of(definition.root(), encoded.references(), result.summary().nodes());
            } catch (IllegalArgumentException unresolved) {
                // Le natif a rendu un résumé sans le node d'une référence : la frontière a failli.
                compiler.remove(definition.hash());
                refuse(definition, "E-" + (-DefinitionCompiler.E_DEFINITION_INVALID), "$",
                        "compilation impossible : " + unresolved.getMessage());
                return;
            }
            compiled.put(definition.id(), result.summary());
            seatings.put(definition.id(), seating);
            nodeNames.put(definition.id(), nodeNamesOf(a3d));
            bodyRests.put(definition.id(), bodyRestsOf(a3d, result.summary().roots()));
            assetStamps.put(definition.id(), stampOf(a3d));
            tunings.put(definition.id(), Tuning.of(definition.id(), definition.root(), loaded.extensions()));
            for (String warning : result.summary().warnings()) {
                journal.add("AXION : definition " + definition.id() + " : " + warning);
            }
            for (String warning : seating.warnings()) {
                journal.add("AXION : definition " + definition.id() + " : " + warning);
            }
            for (String warning : LegCommands.warnings(definition.root())) {
                journal.add("AXION : definition " + definition.id() + " : " + warning);
            }
        } else if (result.refused()) {
            refuse(definition, "E-" + (-result.code()), encoded.locate(result.reference()), result.message());
        } else {
            // La frontière a échoué, pas la definition : elle reste inutilisable, et le journal le dit.
            refuse(definition, "E-" + (-result.code()), "$", "compilation impossible : " + result.message());
        }
    }

    private void refuse(Definition definition, String code, String path, String message) {
        String line = code + " " + definition.location() + " — " + path + " : " + message;
        refused.put(definition.id(), line);
        journal.add(line);
    }

    /** {@return la registry que lisent l'apparition, le rendu et les commandes : la chargée, moins les refus de la compilation} */
    public synchronized DefinitionRegistry effective() {
        return effective;
    }

    /**
     * {@return le résumé d'une definition compilée, ou vide si elle attend ou a été refusée}
     *
     * @param id identifiant de la definition
     */
    public synchronized Optional<DefinitionCompiler.Summary> summary(String id) {
        return Optional.ofNullable(compiled.get(id));
    }

    /**
     * {@return le nom de chaque node de l'asset d'une definition compilée, dans l'ordre de sa section {@code NODE}, ou
     * vide si elle attend ou a été refusée} Ce que nomme le masque d'une couche d'animation (ADR-174 D4).
     *
     * @param id identifiant de la definition
     */
    public synchronized Optional<List<String>> nodeNames(String id) {
        return Optional.ofNullable(nodeNames.get(id));
    }

    /**
     * {@return tout ce qu'une assembly lit d'une definition compilée, d'une même compilation, ou vide si elle attend ou a
     * été refusée} Une assembly le garde (ADR-175 D4) : un rechargement qui suit ne change rien pour elle.
     *
     * @param id identifiant de la definition
     */
    public synchronized Optional<HeldDefinition> held(String id) {
        Definition definition = definitionOf(id);
        DefinitionCompiler.Summary summary = compiled.get(id);
        Seating seating = seatings.get(id);
        Tuning tuning = tunings.get(id);
        if (definition == null || summary == null || seating == null || tuning == null) {
            return Optional.empty();
        }
        return Optional.of(new HeldDefinition(definition, summary, seating, tuning,
                nodeNames.getOrDefault(id, List.of()), bodyRests.getOrDefault(id, BodyRests.NONE),
                Ignition.variable(definition.root(), seating.variables()),
                ElectricMotors.variables(definition.root(), seating.variables()), EnergySpec.of(definition.root()),
                assetStamps.getOrDefault(id, "")));
    }

    /**
     * {@return l'empreinte du modèle compilé d'une definition (ADR-175 D5), ou vide si elle attend ou a été refusée}
     *
     * @param id identifiant de la definition
     */
    public synchronized Optional<String> assetStamp(String id) {
        return Optional.ofNullable(assetStamps.get(id));
    }

    private static String stampOf(byte[] a3d) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(a3d));
        } catch (java.security.NoSuchAlgorithmException absent) {
            // SHA-256 est exigé de toute plateforme Java.
            throw new IllegalStateException(absent);
        }
    }

    /**
     * {@return la pose de repos de chaque corps d'une definition compilée, ou vide si elle attend ou a été refusée}
     * Ce que prend un corps que la sauvegarde ne connaissait pas (ADR-175 D2).
     *
     * @param id identifiant de la definition
     */
    public synchronized Optional<BodyRests> bodyRests(String id) {
        return Optional.ofNullable(bodyRests.get(id));
    }

    private static BodyRests bodyRestsOf(byte[] a3d, int[] roots) {
        try {
            return BodyRests.of(dev.axion.asset.A3dSections.section(a3d, "NODE"), roots);
        } catch (IllegalArgumentException | IllegalStateException unreadable) {
            return BodyRests.NONE;
        }
    }

    private static List<String> nodeNamesOf(byte[] a3d) {
        try {
            return dev.axion.physics.AssemblyBodies.names(dev.axion.asset.A3dSections.section(a3d, "NODE"));
        } catch (IllegalArgumentException | IllegalStateException unreadable) {
            return List.of();
        }
    }

    /**
     * {@return les sièges et les interactions d'une definition compilée, ou vide si elle attend ou a
     * été refusée (ADR-158 D1)}
     *
     * @param id identifiant de la definition
     */
    public synchronized Optional<Seating> seating(String id) {
        return Optional.ofNullable(seatings.get(id));
    }

    /**
     * {@return les paramètres réglables d'une definition compilée, ou vide si elle attend ou a été refusée (ADR-167
     * D1)} Une même table tant que la definition n'est pas recompilée.
     *
     * @param id identifiant de la definition
     */
    public synchronized Optional<Tuning> tuning(String id) {
        return Optional.ofNullable(tunings.get(id));
    }

    /** {@return vrai si aucune definition n'attend plus son asset} */
    public synchronized boolean isSettled() {
        return pending.isEmpty();
    }

    /** {@return le nombre de definitions compilées} */
    public synchronized int compiledCount() {
        return compiled.size();
    }

    /** {@return le nombre de definitions que leur compilation a refusées} */
    public synchronized int refusedCount() {
        return refused.size();
    }

    /** {@return les lignes consignées depuis l'appel précédent — refus et avertissements —, puis les oublie} */
    public synchronized List<String> drainJournal() {
        List<String> lines = List.copyOf(journal);
        journal.clear();
        return lines;
    }
}
