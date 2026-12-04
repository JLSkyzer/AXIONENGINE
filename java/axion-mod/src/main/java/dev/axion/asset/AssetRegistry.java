package dev.axion.asset;

import dev.axion.asset.AssetCompiler.CompileStatus;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Orchestrateur d'assets (C-20).
 *
 * <p>Il décide <strong>quoi</strong> compiler et <strong>quand</strong>. La
 * compilation elle-même est ailleurs — côté natif, sur le pool de jobs — et
 * c'est ce partage qui permet à R-521 de tenir : rien ici ne bloque le thread
 * autoritatif, jamais.
 *
 * <p>Trois règles gouvernent son comportement :
 *
 * <ul>
 *   <li><strong>R-520</strong> : un rechargement de ressources ne recompile que
 *       les assets dont la clé a changé. Tout recompiler à chaque rechargement
 *       rendrait la commande inutilisable sur un pack un peu fourni ;
 *   <li><strong>R-521</strong> : le sondage se fait à chaque tick, sous le
 *       budget {@code budgets.asset_ns_per_tick}. Dépasser le budget est
 *       préférable à le respecter en abandonnant un travail — mais le
 *       dépassement est marqué, jamais ignoré ;
 *   <li><strong>R-522</strong> : un asset qui échoue est journalisé
 *       <strong>une fois</strong>, remplacé par l'asset de secours, et
 *       n'empêche jamais le chargement du monde.
 * </ul>
 */
public final class AssetRegistry {

    /** Identifiant de l'asset de secours, toujours disponible (R-522). */
    public static final String FALLBACK_ID = "axion:builtin/missing";

    /** Sans fichier d'options : aucun octet, ni dans la clé ni à la frontière. */
    private static final byte[] NO_OPTIONS = new byte[0];

    /**
     * Ce qui sépare le chemin d'un asset de l'échelle qu'une definition lui ajoute (ADR-188 D6) : la variante est une
     * entrée de plus du registre, à son propre identifiant, compilée de la même source avec le facteur en plus.
     */
    private static final String SCALE_MARK = "#scale=";

    /** Le nom que le texte des options donne au facteur d'une definition ; il appartient au moteur. */
    private static final String SCALE_KEY = "definition_scale";

    /** `E-3001` : asset requis indisponible au démarrage. */
    private static final int STARTUP_TIMEOUT_CODE = -3001;

    private final AssetSource source;
    private final AssetCompiler compiler;
    private final int compilerVersion;
    private final int abiVersion;
    private final LongSupplier clock;
    private final AssetCache cache;

    private final Map<String, AssetEntry> entries = new LinkedHashMap<>();
    /**
     * Les variantes à l'échelle d'une definition qu'on a demandées, par leur chemin (ADR-188 D6).
     *
     * <p>Une demande peut venir d'un autre thread que celui qui tient les entrées — la connexion qui reçoit les
     * definitions d'un serveur —, d'où ce dictionnaire concurrent ; l'entrée, elle, se crée au prochain passage du
     * thread propriétaire, par {@link #pump}.
     */
    private final Map<String, Variant> variants = new ConcurrentHashMap<>();
    /** Une variante a été demandée depuis le dernier passage : {@link #pump} doit en créer l'entrée. */
    private volatile boolean variantsToSync;
    private final List<String> diagnostics = new ArrayList<>();
    /**
     * Diagnostics déjà rendus au journal (ADR-148) : ceux du registre, puis ceux du cache. Les
     * listes gardent l'historique pour {@code /axion status} ; ces rangs disent où reprendre.
     */
    private int journaled;
    private int journaledCache;

    /**
     * Assets utilisables, publiés pour les autres threads (ADR-119 §8).
     *
     * <p>Les entrées vivent sur le thread qui recharge et sur le thread autoritatif ; le rendu
     * client les lit depuis le sien. Plutôt que de rendre toute l'orchestration concurrente,
     * seul ce qui sort d'ici l'est : un instantané immuable par asset, posé quand l'asset
     * devient utilisable et retiré dès qu'il cesse de l'être.
     */
    private final Map<String, Published> published = new ConcurrentHashMap<>();

    /**
     * Crée un orchestrateur.
     *
     * @param source d'où viennent les sources
     * @param compiler qui les compile
     * @param compilerVersion version du compilateur, entrant dans la clé
     * @param clock horloge en nanosecondes, pour tenir le budget
     */
    public AssetRegistry(
            AssetSource source, AssetCompiler compiler, int compilerVersion, LongSupplier clock) {
        this(source, compiler, compilerVersion, 0, clock, null);
    }

    /**
     * Cree un orchestrateur adosse a un cache.
     *
     * @param source d'ou viennent les sources
     * @param compiler qui les compile
     * @param compilerVersion version du compilateur, entrant dans la cle
     * @param abiVersion version de l'ABI, entrant dans la cle (C-25)
     * @param clock horloge en nanosecondes, pour tenir le budget
     * @param cache cache des assets compiles, ou {@code null}
     */
    public AssetRegistry(
            AssetSource source,
            AssetCompiler compiler,
            int compilerVersion,
            int abiVersion,
            LongSupplier clock,
            AssetCache cache) {
        this.source = source;
        this.compiler = compiler;
        this.compilerVersion = compilerVersion;
        this.abiVersion = abiVersion;
        this.clock = clock;
        this.cache = cache;
    }

    /**
     * Énumère les sources et met à jour le registre (C-20 étape 1, R-520).
     *
     * <p>Un asset dont la clé n'a pas changé <strong>reste où il en est</strong>
     * : c'est tout l'objet de R-520. Un asset dont la clé a changé repart de la
     * découverte, y compris s'il avait échoué — une source corrigée doit
     * reprendre sa chance.
     *
     * @return le nombre d'assets à recompiler
     */
    public int discover() {
        List<String> paths = source.list();
        Set<String> listed = Set.copyOf(paths);
        int changed = 0;

        for (String path : paths) {
            int format = SourceFormats.fromPath(path);
            if (format == SourceFormats.UNKNOWN) {
                // Un `.a3d` est déjà le résultat d'une compilation, et le reste
                // n'est pas une source de modèle. Les compter comme des échecs
                // remplirait le journal de faux problèmes. Un `.axion.json` et
                // les fichiers voisins (ADR-139) sont lus avec leur source,
                // ci-dessous.
                continue;
            }

            byte[] content;
            try {
                content = source.read(path);
            } catch (IOException failure) {
                fail(path, format, 0, "source illisible : " + failure);
                continue;
            }

            // ADR-135 : le `<modèle>.axion.json` voisin, s'il existe. Ses octets
            // entrent dans la clé : modifier les options recompile l'asset, comme
            // modifier la source (R-520, R-892).
            byte[] options = NO_OPTIONS;
            String optionsPath = AssetOptionsFiles.siblingOf(path);
            if (listed.contains(optionsPath)) {
                try {
                    options = source.read(optionsPath);
                } catch (IOException failure) {
                    // Compiler avec les défauts produirait un autre asset que
                    // celui que l'auteur a décrit, sans que rien ne le dise.
                    fail(path, format, 0, "options illisibles : " + failure);
                    continue;
                }
            }

            SortedMap<String, byte[]> siblings = siblingsOf(path, paths);
            if (install(path, format, content, options, siblings)) {
                changed++;
            }
        }

        // Une source disparue laisse son entrée derrière elle : la retirer est
        // ce qui distingue un pack rechargé d'un pack qui grossit sans fin. Une variante n'est pas une source : elle
        // suit la sienne, ci-dessous.
        entries.values().removeIf(entry -> {
            if (listed.contains(entry.path()) || variants.containsKey(entry.path())) {
                return false;
            }
            abandon(entry);
            return true;
        });
        published.keySet().removeIf(path -> !listed.contains(path) && !variants.containsKey(path));
        changed += syncVariants();
        return changed;
    }

    /** Met en accord avec leur asset toutes les variantes demandées ; vrai pour chacune qui attend sa compilation. */
    private int syncVariants() {
        variantsToSync = false;
        int waiting = 0;
        for (String variant : List.copyOf(variants.keySet())) {
            if (syncVariant(variant)) {
                waiting++;
            }
        }
        return waiting;
    }

    /**
     * Pose l'entrée d'un chemin si sa clé a changé, et la sert du cache quand il l'a.
     *
     * @return vrai si l'entrée attend sa compilation
     */
    private boolean install(String path, int format, byte[] content, byte[] options,
            SortedMap<String, byte[]> siblings) {
        AssetKey key = AssetKey.of(content, siblings, options, compilerVersion, abiVersion);
        AssetEntry existing = entries.get(path);
        if (existing != null && key.equals(existing.key())) {
            // R-520 : rien n'a changé, rien n'est refait.
            return false;
        }
        if (existing != null) {
            abandon(existing);
        }

        AssetEntry entry = new AssetEntry(path, format, key, content, options, siblings);
        entries.put(path, entry);
        // L'ancien contenu n'est plus celui de la source : il cesse d'être servi.
        published.remove(path);

        // C-25 : une entree valide evite toute la compilation. C'est le
        // seul cas ou un asset atteint son contenu sans passer par le pool.
        byte[] cached = cache == null ? null : cache.get(key);
        if (cached != null) {
            // La clé ne tient qu'au contenu : une source aux mêmes octets sous un autre chemin
            // a pu écrire l'entrée, à son nom. L'A3D se reprend sous celui de cette entrée.
            try {
                cached = A3dSections.withAssetId(cached, entry.assetId());
            } catch (IllegalArgumentException illisible) {
                diagnostics.add(path + " — entrée du cache illisible, recompilée : "
                        + illisible.getMessage());
                cached = null;
            }
        }
        if (cached != null) {
            entry.transitionTo(AssetState.CACHED);
            entry.setCompiled(cached);
            publish(entry);
            return false;
        }
        return true;
    }

    /**
     * Le chemin sous lequel un asset se sert à l'échelle d'une definition (ADR-188 D6).
     *
     * <p>À l'échelle 1, c'est le chemin de l'asset lui-même : une definition qui n'échelonne pas ne change rien à ce qui
     * se compile, ni à la clé de cache.
     *
     * @param path chemin de l'asset
     * @param scale échelle de la definition, de 0,1 à 10
     * @return le chemin de l'asset, ou celui de sa variante
     */
    public static String variantPath(String path, double scale) {
        return scale == 1.0 ? path : path + SCALE_MARK + scale;
    }

    /**
     * Demande l'asset à l'échelle d'une definition, et le chemin sous lequel le lire.
     *
     * <p>La variante se compile de la même source et des mêmes options, plus le facteur : le natif cuit l'échelle dans
     * l'asset (sommets, nodes, clips, os), comme son option {@code scale}. Elle est une entrée du registre comme une
     * autre — clé de cache, journal, état — et se renouvelle avec sa source. Demander deux fois la même ne coûte rien.
     *
     * @param path chemin de l'asset
     * @param scale échelle de la definition, de 0,1 à 10 ; 1 rend le chemin de l'asset
     * @return le chemin à lire, à passer à {@link #entry} ou {@link #published}
     */
    public String scaled(String path, double scale) {
        String variant = variantPath(path, scale);
        if (scale != 1.0 && variants.putIfAbsent(variant, new Variant(path, scale)) == null) {
            variantsToSync = true;
        }
        return variant;
    }

    /**
     * {@return vrai si ce chemin est une variante demandée dont l'entrée n'est pas encore créée} Elle le sera au
     * prochain {@link #pump} : l'attendre, plutôt que de la tenir pour absente.
     *
     * @param path chemin de la ressource
     */
    public boolean isAwaited(String path) {
        return variantsToSync && variants.containsKey(path) && !entries.containsKey(path);
    }

    /**
     * Met une variante en accord avec son asset : la crée, la renouvelle si sa source a changé, la retire si elle a
     * disparu.
     *
     * @return vrai si la variante attend sa compilation
     */
    private boolean syncVariant(String path) {
        Variant variant = variants.get(path);
        AssetEntry base = entries.get(variant.base());
        if (base == null || base.key() == null) {
            // Une source disparue ou illisible ne laisse pas de variante derrière elle ; la definition qui la demande est
            // refusée (E-3001) comme pour l'asset.
            AssetEntry old = entries.remove(path);
            if (old != null) {
                abandon(old);
            }
            published.remove(path);
            return false;
        }
        byte[] options = withDefinitionScale(base.options(), variant.scale());
        if (options == null) {
            fail(path, base.format(), 0,
                    "options : « " + SCALE_KEY + " » est réservé au moteur, il ne s'écrit pas dans un fichier d'options");
            return false;
        }
        return install(path, base.format(), base.content(), options, base.siblings());
    }

    /**
     * Les options d'un asset, plus le facteur d'une definition.
     *
     * <p>Sans fichier d'options, le texte ne porte que la version et le facteur : les {@code extras} du glTF gardent la
     * parole. Avec un fichier, le facteur entre en tête de son objet, tout le reste intact.
     *
     * @param options le texte du fichier d'options voisin, vide sans fichier
     * @param scale le facteur
     * @return les nouvelles options, ou {@code null} si le fichier n'est pas un objet ou écrit déjà le facteur
     */
    static byte[] withDefinitionScale(byte[] options, double scale) {
        String entry = '"' + SCALE_KEY + "\":" + scale;
        if (options.length == 0) {
            return ("{\"schema\":1," + entry + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        String text = new String(options, java.nio.charset.StandardCharsets.UTF_8);
        if (text.contains('"' + SCALE_KEY + '"')) {
            return null;
        }
        int open = 0;
        while (open < text.length() && Character.isWhitespace(text.charAt(open))) {
            open++;
        }
        if (open == text.length() || text.charAt(open) != '{') {
            return null;
        }
        int next = open + 1;
        while (next < text.length() && Character.isWhitespace(text.charAt(next))) {
            next++;
        }
        boolean empty = next < text.length() && text.charAt(next) == '}';
        return (text.substring(0, open + 1) + entry + (empty ? "" : ",") + text.substring(open + 1))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Une variante demandée : l'asset dont elle part, et le facteur qu'elle y ajoute. */
    private record Variant(String base, double scale) {}

    /**
     * Lit les fichiers voisins possibles d'une source (ADR-139).
     *
     * <p>Un voisin illisible part absent, comme dans {@code axion-cli} dont la lecture échoue
     * (R-830) : la compilation fait ce qu'elle ferait sans lui, et la ressource est déjà
     * signalée par la source qui l'a énumérée. Il entre quand même dans la clé, pour que la
     * source se recompile quand il redevient lisible.
     *
     * @param path chemin de la source
     * @param paths ressources énumérées
     * @return les voisins par nom relatif au répertoire de la source
     */
    private SortedMap<String, byte[]> siblingsOf(String path, List<String> paths) {
        SortedMap<String, byte[]> siblings = new TreeMap<>();
        for (String sibling : AssetSiblings.candidatesOf(path, paths)) {
            byte[] bytes;
            try {
                bytes = source.read(sibling);
            } catch (IOException unreadable) {
                bytes = null;
            }
            siblings.put(AssetSiblings.relative(path, sibling), bytes);
        }
        return siblings;
    }

    /**
     * Cesse d'attendre le travail en vol d'une entrée : le compilateur oublie ce qu'il
     * gardait pour le poursuivre.
     */
    private void abandon(AssetEntry entry) {
        if (entry.state() == AssetState.COMPILING) {
            compiler.abandon(entry.jobId());
        }
    }

    /**
     * Fait avancer les compilations, sous budget (R-521).
     *
     * <p>Le budget est vérifié <strong>entre</strong> deux assets, jamais au
     * milieu d'un : abandonner une soumission à moitié faite laisserait un
     * travail en vol que personne ne sonderait plus. Un tick peut donc dépasser
     * son budget de la durée d'une soumission, et le dépassement est rapporté.
     *
     * @param budgetNanos budget du tick, en nanosecondes ; {@code 0} lève toute
     *     limite, ce qu'emploie la barrière de démarrage de R-521
     * @return ce que le tick a fait
     */
    public PumpResult pump(long budgetNanos) {
        long start = clock.getAsLong();
        int submitted = 0;
        int completed = 0;
        if (variantsToSync) {
            // Les variantes demandées depuis le dernier passage prennent leur entrée ici, sur le thread qui les tient.
            syncVariants();
        }

        for (AssetEntry entry : entries.values()) {
            if (budgetNanos > 0 && clock.getAsLong() - start >= budgetNanos) {
                break;
            }
            switch (entry.state()) {
                case DISCOVERED -> {
                    if (submit(entry)) {
                        submitted++;
                    }
                }
                case COMPILING -> {
                    if (advance(entry)) {
                        completed++;
                    }
                }
                default -> {
                    // Rien à faire : l'asset est prêt, relâché, ou refusé.
                }
            }
        }

        long elapsed = clock.getAsLong() - start;
        return new PumpResult(submitted, completed, elapsed, budgetNanos > 0 && elapsed > budgetNanos);
    }

    /**
     * Attend que tout soit compilé, sans dépasser un délai (R-521).
     *
     * <p>C'est la barrière du démarrage d'un serveur dédié : sans elle, le
     * monde se chargerait avant ses assets, et les premières entités
     * apparaîtraient inertes sans que rien n'explique pourquoi.
     *
     * <p>Au-delà du délai, les assets encore en attente sont
     * <strong>désactivés</strong> avec {@code E-3001} plutôt que d'être
     * attendus indéfiniment : un serveur qui ne démarre jamais est pire qu'un
     * serveur auquel il manque une pièce.
     *
     * @param timeoutNanos délai maximal, en nanosecondes
     * @return vrai si tout a abouti dans le délai
     */
    public boolean awaitSettled(long timeoutNanos) {
        long start = clock.getAsLong();
        while (!isSettled()) {
            if (clock.getAsLong() - start >= timeoutNanos) {
                for (AssetEntry entry : entries.values()) {
                    if (entry.state().isPending()) {
                        abandon(entry);
                        entry.forceFailed();
                        fail(entry, STARTUP_TIMEOUT_CODE, "non compilé dans le délai de démarrage");
                    }
                }
                return false;
            }
            // Budget levé : la barrière est précisément le moment où le temps
            // passé en compilation est celui qu'on accepte de passer.
            pump(0);
        }
        return true;
    }

    private boolean submit(AssetEntry entry) {
        entry.transitionTo(AssetState.QUEUED);
        int job = compiler.submit(
                entry.assetId(),
                entry.format(),
                entry.content(),
                entry.options(),
                entry.siblings()::get);
        if (job <= 0) {
            fail(entry, job, "compilation refusée");
            return false;
        }
        entry.startCompiling(job);
        return true;
    }

    private boolean advance(AssetEntry entry) {
        CompileStatus status = compiler.poll(entry.jobId());
        switch (status.state()) {
            case COMPILED -> {
                entry.transitionTo(AssetState.COMPILED);
                entry.setCompiled(status.payload());
                // ADR-148 : chaque avertissement une fois par compilation — ce sondage n'a lieu
                // qu'une fois.
                for (String warning : status.lines()) {
                    diagnostics.add(entry.path() + " — avertissement : " + warning);
                }
                if (cache != null && entry.key() != null) {
                    cache.put(entry.key(), status.payload());
                }
                publish(entry);
                return true;
            }
            case FAILED -> {
                // ADR-148 D3 : le motif de l'échec, pas seulement son code.
                String reason = status.lines().isEmpty()
                        ? "compilation échouée"
                        : "compilation échouée (" + String.join(" ; ", status.lines()) + ")";
                fail(entry, status.error(), reason);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /** Publie le contenu compilé d'une entrée devenue utilisable. */
    private void publish(AssetEntry entry) {
        published.put(entry.path(), new Published(entry.assetId(), entry.key(), entry.compiled()));
    }

    private void fail(AssetEntry entry, int code, String reason) {
        entry.transitionTo(AssetState.FAILED);
        published.remove(entry.path());
        // R-522 : journalisé **une fois**. Un asset refusé le reste jusqu'au
        // prochain rechargement, et répéter son message à chaque tick noierait
        // tout le reste.
        if (entry.markLogged()) {
            diagnostics.add(entry.path() + " — " + reason + ", code " + code
                    + " ; remplacé par " + FALLBACK_ID);
        }
    }

    private void fail(String path, int format, int code, String reason) {
        AssetEntry entry = entries.computeIfAbsent(
                path,
                key -> new AssetEntry(path, format, null, new byte[0], NO_OPTIONS, new TreeMap<>()));
        fail(entry, code, reason);
    }

    /** {@return les entrées du registre, dans l'ordre de découverte} */
    public List<AssetEntry> entries() {
        return List.copyOf(entries.values());
    }

    /**
     * {@return l'entrée d'un chemin, ou {@code null}}
     *
     * @param path chemin de la ressource
     */
    public AssetEntry entry(String path) {
        return entries.get(path);
    }

    /**
     * {@return l'identifiant à employer pour un chemin}
     *
     * <p>Un asset refusé rend l'asset de secours (R-522) : le monde se charge,
     * la pièce manquante se voit, et rien ne s'arrête.
     *
     * @param path chemin de la ressource
     */
    public String resolve(String path) {
        AssetEntry entry = entries.get(path);
        return entry != null && entry.state().isUsable() ? path : FALLBACK_ID;
    }

    /** {@return vrai si aucun asset n'attend plus rien} */
    public boolean isSettled() {
        if (variantsToSync) {
            return false;
        }
        // Une boucle plutôt qu'un flux : le tick à vide la parcourt, souvent avant que la JVM l'ait compilée.
        for (AssetEntry entry : entries.values()) {
            if (entry.state().isPending()) {
                return false;
            }
        }
        return true;
    }

    /** {@return les diagnostics accumules, chacun emis une seule fois} */
    public List<String> diagnostics() {
        List<String> all = new ArrayList<>(diagnostics);
        if (cache != null) {
            all.addAll(cache.diagnostics());
        }
        return List.copyOf(all);
    }

    /**
     * {@return les diagnostics consignés depuis l'appel précédent, puis les tient pour rendus}
     *
     * <p>ADR-148 : la couche Forge les journalise à la fin de chaque tick serveur et après la
     * barrière de démarrage — les refus et avertissements d'un rechargement compris, que la
     * barrière seule ne voyait pas. {@link #diagnostics()} garde l'historique.
     */
    public List<String> drainJournal() {
        List<String> fresh = new ArrayList<>(diagnostics.subList(journaled, diagnostics.size()));
        journaled = diagnostics.size();
        if (cache != null) {
            List<String> cached = cache.diagnostics();
            fresh.addAll(cached.subList(journaledCache, cached.size()));
            journaledCache = cached.size();
        }
        return fresh;
    }

    /**
     * Force la recompilation de tous les assets, cache compris.
     *
     * <p>C'est ce que fait {@code /axion assets reload} : les sources n'ont pas
     * change — {@code /reload} s'en charge —, mais leur resultat, si. On
     * l'emploie apres une correction du compilateur, ou pour repartir d'un
     * cache dont on doute.
     *
     * @return le nombre d'assets a recompiler
     */
    public int forceRecompile() {
        int count = 0;
        for (AssetEntry entry : entries.values()) {
            abandon(entry);
            entry.reset();
            count++;
        }
        published.clear();
        return count;
    }

    /**
     * {@return le contenu publié d'un chemin, ou {@code null} s'il n'est pas utilisable}
     *
     * <p>Lisible depuis n'importe quel thread : c'est par là que le rendu client atteint les
     * assets compilés (ADR-119 §8), sans jamais toucher aux entrées.
     *
     * @param path chemin de la ressource
     */
    public Published published(String path) {
        return published.get(path);
    }

    /** {@return le cache adosse a l'orchestrateur, ou {@code null}} */
    public AssetCache cache() {
        return cache;
    }

    /**
     * Un asset utilisable, tel qu'il est publié aux autres threads.
     *
     * <p>Immuable une fois publié. Le tableau n'est pas recopié : il ne doit pas être modifié.
     *
     * @param assetId identifiant natif de l'asset
     * @param key clé de cache du contenu : même clé, même conteneur compilé (C-25)
     * @param a3d conteneur A3D compilé
     */
    public record Published(long assetId, AssetKey key, byte[] a3d) {}

    /**
     * Ce qu'un tick de sondage a fait.
     *
     * @param submitted compilations lancées
     * @param completed compilations abouties ou refusées
     * @param elapsedNanos durée mesurée du tick
     * @param overBudget le budget du tick a été dépassé
     */
    public record PumpResult(int submitted, int completed, long elapsedNanos, boolean overBudget) {

        /** {@return vrai si le tick n'a rien eu à faire} */
        public boolean isIdle() {
            return submitted == 0 && completed == 0;
        }
    }
}
