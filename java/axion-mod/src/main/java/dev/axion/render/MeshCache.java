package dev.axion.render;

import dev.axion.asset.AssetLoader;
import dev.axion.asset.AssetRegistry.Published;
import dev.axion.asset.GeometryTransfer;
import dev.axion.asset.MaterialTransfer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Maillages, matériaux et textures des assets, chargés pour le rendu client (ADR-119, ADR-122,
 * C-61 T2, C-26).
 *
 * <p>Chaque asset publié ({@link Published}) est chargé une fois par le natif, qui en décode la
 * géométrie, la pose de repos et la table des matériaux ; ses textures sont préparées à la suite,
 * puis téléversées. Le cache garde le résultat, le <b>handle</b> natif qui va avec et les
 * textures enregistrées. Trois threads s'y croisent, et la classe est construite autour d'eux :
 *
 * <ul>
 *   <li><b>le thread de rendu</b> appelle {@link #get} à chaque frame. Il ne bloque jamais : une
 *       table concurrente lui répond, et un asset absent est demandé puis remplacé, le temps du
 *       chargement, par la boîte de repli (décision 2 d'ADR-119). C'est lui aussi qui téléverse
 *       et libère les textures : il est seul à toucher au contexte graphique (R-751) ;
 *   <li><b>le thread de fond</b> exécute les chargements, établit l'apparence des meshes —
 *       matériau, couleurs de sommets — et prépare les textures — lecture, contrôles, découpe,
 *       atlas des petites textures (T-c), mipmaps. Un gros modèle s'y décode sans à-coup à
 *       l'écran ;
 *   <li><b>le thread qui arrête</b> — rendu à la sortie d'un monde, serveur intégré à l'arrêt
 *       du jeu — rend tous les handles par {@link #releaseAll} ou {@link #close}, avant la
 *       fermeture du natif (R-321, R-322).
 * </ul>
 *
 * <p>Tout ce qui touche un handle natif passe sous un même verrou : le chargement, la lecture des
 * matériaux et des textures embarquées, le retrait d'un asset remplacé, la libération. Une
 * libération attend donc le chargement en vol, puis rend aussi son handle. Une <b>époque</b>,
 * incrémentée à chaque libération, fait abandonner les chargements demandés avant elle ; un
 * chargement supplanté rend son handle et abandonne ses textures. Aucun chemin ne laisse un
 * handle vivant hors de {@link #live}, ni une texture enregistrée hors d'un asset prêt.
 *
 * <p>Deux publications de même clé désignent le même conteneur compilé (C-25) : l'asset déjà
 * chargé est gardé, sans rechargement. Un échec est rapporté une fois, et n'est pas retenté pour
 * le même contenu — le décodage est déterministe. Une texture refusée ne bloque pas l'asset : la
 * texture neutre la remplace, et le refus est rapporté une fois.
 */
public final class MeshCache implements ShownModels.Assets<RenderAsset> {

    private final AssetLoader loader;
    private final TexturePipeline textures;
    private final Executor executor;
    private final Executor renderThread;
    private final Consumer<String> diagnostics;

    /** État de chaque chemin d'asset. Lu sans verrou par le thread de rendu. */
    private final Map<String, State> states = new ConcurrentHashMap<>();

    /** Garde les appels natifs, {@link #live} et les écritures de l'époque. */
    private final Object nativeLock = new Object();

    /** Handles natifs vivants, rendus par la libération. Sous {@link #nativeLock}. */
    private final Set<Handle> live = new HashSet<>();

    /** Numéro du dernier chargement demandé : il rend uniques les noms de ses textures. */
    private final AtomicLong loads = new AtomicLong();

    /**
     * Budget de mémoire GPU des assets prêts, par chemin (R-750, ADR-133 D3) : chacun y compte ses
     * textures, et sa dernière frame vue. Il se lit et s'écrit sous son propre verrou ; l'arrêt du
     * natif le vide depuis un autre thread.
     */
    private final GpuBudget<String> residency;

    /** Frame courante du budget, avancée par {@link #enforceBudget}. Fil de rendu seul. */
    private long frame;

    /** Incrémentée à chaque libération ; écrite sous {@link #nativeLock}. */
    private volatile long epoch;

    /** Vrai après {@link #close} : plus aucun chargement. */
    private volatile boolean closed;

    /**
     * Vrai : les cartes de normales et ORM sont chargées aussi — le backend natif est actif
     * (ADR-127 §5) ; le vanilla ne s'en sert pas (R-1513).
     */
    private volatile boolean materialMaps;

    /** Mips les plus fins retirés aux textures (R-750, LOD forcé). */
    private volatile int mipSkip;

    /**
     * Crée un cache vide.
     *
     * @param loader chargeur natif
     * @param textures préparation, téléversement et libération des textures
     * @param executor exécute les chargements, hors du thread de rendu
     * @param renderThread exécute les téléversements et les libérations de textures sur le fil de
     *     rendu
     * @param diagnostics reçoit les échecs, chacun une fois
     * @param gpuBudgetBytes {@code budgets.gpu_mem_bytes} : textures et maillages des deux backends
     */
    public MeshCache(
            AssetLoader loader,
            TexturePipeline textures,
            Executor executor,
            Executor renderThread,
            Consumer<String> diagnostics,
            long gpuBudgetBytes) {
        this.loader = loader;
        this.textures = textures;
        this.executor = executor;
        this.renderThread = renderThread;
        this.diagnostics = diagnostics;
        this.residency = new GpuBudget<>(gpuBudgetBytes);
    }

    /**
     * {@return l'asset prêt, ou {@code null} s'il ne l'est pas}
     *
     * <p>Appelé par le thread de rendu ; ne bloque jamais. Un asset absent, ou chargé depuis un
     * autre contenu, est demandé au thread de fond.
     *
     * @param path chemin de l'asset
     * @param source contenu publié de l'asset
     */
    public RenderAsset get(String path, Published source) {
        if (closed) {
            return null;
        }
        State current = states.get(path);
        if (current != null && sameContent(current.source, source)) {
            if (current instanceof Ready ready) {
                synchronized (residency) {
                    residency.seen(path, frame);
                }
                return ready.asset;
            }
            return null;
        }
        schedule(path, source, current);
        return null;
    }

    /**
     * {@return l'asset prêt de ce contenu, s'il est encore tenu ; {@code null} sinon} Prêt, ou gardé pendant que son
     * chemin charge un contenu neuf (CAP-33) : une assembly dont le modèle change continue de dessiner l'ancien
     * jusqu'à ce que le neuf soit prêt, au lieu de la boîte de repli. Ne demande aucun chargement ; un asset servi
     * ainsi compte comme vu à la frame, et n'est pas déchargé pour le budget. Appelé sur le fil de rendu.
     *
     * @param path le chemin de l'asset
     * @param source le contenu qu'on a dessiné jusqu'ici
     */
    public RenderAsset held(String path, Published source) {
        if (closed) {
            return null;
        }
        State current = states.get(path);
        Ready ready = current instanceof Ready r ? r : current instanceof Loading loading ? loading.stale : null;
        if (ready == null || !sameContent(ready.source, source)) {
            return null;
        }
        synchronized (residency) {
            residency.seen(path, frame);
        }
        return ready.asset;
    }

    /**
     * Charge, ou non, les cartes de normales et ORM : le backend natif s'en sert, le vanilla non
     * (R-1513). Un changement rend tout, comme {@link #releaseAll} : chaque asset se recharge avec les
     * textures que le nouveau backend demande. Appelé sur le fil de rendu.
     *
     * @param on vrai pour les charger
     */
    public void setMaterialMaps(boolean on) {
        if (materialMaps != on) {
            materialMaps = on;
            releaseAll();
        }
    }

    /**
     * Retire les {@code skip} mips les plus fins des textures d'AXION (R-750, LOD forcé, ADR-154). Un
     * changement rend tout, comme {@link #releaseAll} : chaque asset se recharge, ses textures à la
     * nouvelle taille. Appelé sur le fil de rendu.
     *
     * @param skip mips à retirer, 0 pour aucun
     */
    public void setMipSkip(int skip) {
        if (mipSkip != skip) {
            mipSkip = skip;
            textures.setMipSkip(skip);
            releaseAll();
        }
    }

    /** {@return les mips les plus fins retirés aux textures} */
    public int mipSkip() {
        return mipSkip;
    }

    /**
     * Rend tous les handles et libère toutes les textures — sortie d'un monde, rechargement des
     * ressources (R-752). Appelé sur le fil de rendu. Le cache reste utilisable : le prochain
     * {@link #get} recharge ce qu'il demande.
     */
    public void releaseAll() {
        List<String> registered;
        synchronized (nativeLock) {
            epoch++;
            registered = releaseLocked();
        }
        registered.forEach(textures::release);
    }

    /**
     * Rend tous les handles et refuse tout chargement ultérieur (arrêt du natif). Appelé depuis
     * n'importe quel thread : les textures sont libérées sur le fil de rendu, s'il tourne encore.
     */
    public void close() {
        List<String> registered;
        synchronized (nativeLock) {
            closed = true;
            epoch++;
            registered = releaseLocked();
        }
        if (!registered.isEmpty()) {
            submit(renderThread, () -> registered.forEach(textures::release));
        }
    }

    /** {@return le nombre de handles natifs détenus} */
    public int liveHandles() {
        synchronized (nativeLock) {
            return live.size();
        }
    }

    /** {@return les octets GPU des textures des assets prêts (R-750)} */
    public long textureBytes() {
        synchronized (residency) {
            return residency.chargedBytes();
        }
    }

    /**
     * Ce que la tenue du budget GPU a fait à une frame.
     *
     * @param bytes octets GPU tenus après elle : textures, et maillages du backend
     * @param evicted assets déchargés pour tenir le budget
     * @param exceeded le budget était dépassé — tenu par des déchargements, ou pas même par eux,
     *     tous les assets étant visibles
     */
    public record Residency(long bytes, int evicted, boolean exceeded) {}

    /**
     * Tient {@code budgets.gpu_mem_bytes} (R-750, ADR-133 D3), une fois par frame et avant tout
     * dessin, sur le fil de rendu : tant que textures et maillages le dépassent, l'asset le moins
     * récemment vu parmi ceux qu'aucun {@link #get} de la frame n'a servis est déchargé en entier —
     * maillage du backend, textures, handle natif. Il se recharge au prochain {@link #get} qui le
     * demande. Un asset vu à la frame courante ne l'est jamais. Puis la frame avance.
     *
     * @param meshBytes octets GPU des maillages du backend, relus après chaque déchargement
     * @param evict décharge le maillage d'un asset du backend
     * @return ce qui a été fait
     */
    public Residency enforceBudget(LongSupplier meshBytes, Consumer<RenderAsset> evict) {
        int evicted = 0;
        boolean exceeded = false;
        while (true) {
            String candidate;
            synchronized (residency) {
                if (!residency.exceededBy(residency.chargedBytes() + meshBytes.getAsLong())) {
                    break;
                }
                exceeded = true;
                candidate = residency.evictionCandidate(frame);
                if (candidate == null) {
                    break;
                }
                residency.discharge(candidate);
            }
            if (states.get(candidate) instanceof Ready ready && states.remove(candidate, ready)) {
                evict.accept(ready.asset);
                ready.registered.forEach(textures::release);
                // Le handle se rend sous le verrou natif, que tient un chargement en vol : hors du
                // fil de rendu, pour ne pas l'attendre.
                submit(executor, () -> retire(ready.handle));
            }
            evicted++;
        }
        frame++;
        return new Residency(textureBytes() + meshBytes.getAsLong(), evicted, exceeded);
    }

    /** {@return le nombre de textures enregistrées par les assets prêts} */
    public int liveTextures() {
        int count = 0;
        for (State state : states.values()) {
            if (state instanceof Ready ready) {
                count += ready.registered.size();
            }
        }
        return count;
    }

    /**
     * {@return vrai pour le même conteneur compilé : même publication, ou même clé (C-25)}
     *
     * @param held publication tenue
     * @param wanted publication courante
     */
    public static boolean sameContent(Published held, Published wanted) {
        return held == wanted
                || (held.key() != null
                        && held.key().equals(wanted.key())
                        && held.assetId() == wanted.assetId());
    }

    /**
     * Fil de rendu, pendant la collecte d'une frame : pose un chargement à la place de
     * {@code previous} et le confie au thread de fond. Un asset remplacé rend son handle là-bas,
     * et ses textures au passage suivant du fil de rendu.
     */
    private void schedule(String path, Published source, State previous) {
        // CAP-33 : l'asset prêt de l'ancien contenu reste tenu, et dessiné, jusqu'à ce que le nouveau s'installe ou
        // échoue ; un chargement supplanté passe le sien au suivant.
        Ready stale = previous instanceof Ready ready ? ready : previous instanceof Loading prior ? prior.stale : null;
        Loading loading = new Loading(source, epoch, loads.incrementAndGet(), stale);
        boolean installed = previous == null
                ? states.putIfAbsent(path, loading) == null
                : states.replace(path, previous, loading);
        if (!installed) {
            // Une libération est passée entre-temps ; la frame suivante redemandera.
            return;
        }
        if (!submit(executor, () -> load(path, loading))) {
            settleFailed(path, loading, "chargement impossible, exécuteur arrêté");
        }
    }

    private static boolean submit(Executor target, Runnable task) {
        try {
            target.execute(task);
            return true;
        } catch (RejectedExecutionException refused) {
            return false;
        }
    }

    /**
     * Thread de fond : charge dans le natif, prépare les textures hors du verrou — l'atlas de
     * l'asset, puis les textures individuelles —, puis confie le téléversement au fil de rendu.
     */
    private void load(String path, Loading loading) {
        Decoded decoded = loadNative(path, loading);
        if (decoded == null) {
            return;
        }
        List<MeshLook> looks = looks(path, loading, decoded);
        if (looks == null) {
            return;
        }
        Set<Integer> reported = new HashSet<>(decoded.refused);
        List<Pending> pending = new ArrayList<>();
        List<Staged> staged = new ArrayList<>();
        try {
            for (TexturePipeline.Request request : decoded.requests) {
                int rank = request.key().origin();
                try {
                    TexturePipeline.Image image = textures.decode(request);
                    pending.add(new Pending(request, image));
                    String note = image.sampling().note();
                    if (note != null && reported.add(rank)) {
                        diagnostics.accept(path + " — texture " + rank + " : " + note);
                    }
                } catch (TextureRefusal refusal) {
                    refuse(path, rank, refusal.getMessage(), reported);
                } catch (RuntimeException failure) {
                    refuse(path, rank, "préparation impossible : " + failure, reported);
                }
            }
            try {
                atlas(path, loading, decoded, looks, pending, staged);
            } catch (RuntimeException failure) {
                // Les pages déjà composées restent ; le reste se prépare une à une.
                diagnostics.accept(path + " — atlas impossible : " + failure + " ; textures préparées une à une");
            }
            for (Pending one : pending) {
                if (one.taken) {
                    continue;
                }
                one.taken = true;
                try {
                    TexturePipeline.Prepared prepared = textures.prepare(one.request, one.image);
                    staged.add(new Staged(prepared, List.of(one.request.key()), null));
                } catch (RuntimeException failure) {
                    refuse(path, one.request.key().origin(), "préparation impossible : " + failure, reported);
                }
            }
        } finally {
            // Les images rangées dans un atlas, qui les a seulement lues, et celles qu'un échec a
            // laissées en route.
            for (Pending one : pending) {
                if (!one.taken || one.packed) {
                    textures.close(one.image);
                }
            }
        }
        if (!submit(renderThread, () -> install(path, loading, decoded, looks, staged))) {
            staged.forEach(stage -> textures.discard(stage.prepared));
            retire(decoded.handle);
            settleFailed(path, loading, "téléversement impossible, fil de rendu arrêté");
        }
    }

    /**
     * Thread de fond : l'atlas de l'asset (ADR-122 T-c). Les textures de côtés ≤ 256 que tous
     * leurs meshes lisent dans {@code [0, 1]} s'y rangent, par filtrage — au plus proche, puis
     * linéaire —, dès qu'un filtrage en réunit deux. Une page qui ne se compose pas laisse ses
     * textures se préparer une à une, signalé une fois.
     */
    private void atlas(
            String path,
            Loading loading,
            Decoded decoded,
            List<MeshLook> looks,
            List<Pending> pending,
            List<Staged> staged) {
        Set<TextureKey> unrepeated = AtlasPlan.unrepeated(decoded.mesh, looks);
        int levels = -1;
        int pages = 0;
        boolean failed = false;
        for (boolean blur : new boolean[] {false, true}) {
            List<Pending> group = new ArrayList<>();
            for (Pending one : pending) {
                if (unrepeated.contains(one.request.key())
                        && one.image.sampling().blur() == blur
                        && AtlasLayout.fits(one.image.width(), one.image.height())) {
                    group.add(one);
                }
            }
            if (group.size() < 2) {
                continue;
            }
            if (levels < 0) {
                levels = Math.max(0, Math.min(4, textures.mipmapSetting()));
            }
            int[] widths = new int[group.size()];
            int[] heights = new int[group.size()];
            for (int index = 0; index < group.size(); index++) {
                widths[index] = group.get(index).image.width();
                heights[index] = group.get(index).image.height();
            }
            for (AtlasLayout.Page page : AtlasLayout.pack(widths, heights, levels)) {
                List<TexturePipeline.Image> images = new ArrayList<>();
                List<TextureKey> keys = new ArrayList<>();
                for (AtlasLayout.Tile tile : page.tiles()) {
                    images.add(group.get(tile.index()).image);
                    keys.add(group.get(tile.index()).request.key());
                }
                String location = TextureLocations.atlas(path, loading.serial, pages++);
                TexturePipeline.Prepared prepared;
                try {
                    prepared = textures.atlas(location, blur, page, images);
                } catch (RuntimeException failure) {
                    if (!failed) {
                        failed = true;
                        diagnostics.accept(path + " — atlas impossible : " + failure
                                + " ; textures préparées une à une");
                    }
                    continue;
                }
                staged.add(new Staged(prepared, List.copyOf(keys), page));
                for (AtlasLayout.Tile tile : page.tiles()) {
                    Pending one = group.get(tile.index());
                    one.taken = true;
                    one.packed = true;
                }
            }
        }
    }

    /**
     * Thread de fond, hors du verrou : l'apparence de chaque mesh. Un mesh sans matériau dans la
     * table est rapporté une fois — sauf si la table elle-même l'a été, illisible.
     *
     * @return les apparences, ou {@code null} si le chargement s'arrête là
     */
    private List<MeshLook> looks(String path, Loading loading, Decoded decoded) {
        MeshLooks.Result result;
        try {
            result = MeshLooks.of(decoded.mesh, decoded.materials);
        } catch (RuntimeException malformed) {
            // Un mesh qui désigne hors de ses sommets : un défaut de la frontière, qui doit se voir.
            retire(decoded.handle);
            settleFailed(path, loading, "apparence impossible : " + malformed);
            return null;
        }
        if (result.note() != null && decoded.materialsRead) {
            diagnostics.accept(path + " — " + result.note());
        }
        return result.looks();
    }

    /**
     * Thread de fond, sous {@link #nativeLock} : chargement natif, géométrie, table des
     * matériaux, octets des textures embarquées — tout ce qui exige un handle vivant.
     *
     * @return ce qui a été lu, ou {@code null} si le chargement s'arrête là
     */
    private Decoded loadNative(String path, Loading loading) {
        synchronized (nativeLock) {
            if (closed || loading.epoch != epoch) {
                // Demandé avant une libération : rien n'est chargé, la demande s'efface.
                states.remove(path, loading);
                return null;
            }
            AssetLoader.Loaded loaded;
            try {
                loaded = loader.load(loading.source.assetId(), loading.source.a3d());
            } catch (RuntimeException | UnsatisfiedLinkError failure) {
                settleFailed(path, loading, "chargement natif impossible : " + failure);
                return null;
            }
            if (!loaded.ok()) {
                settleFailed(path, loading, "chargement natif refusé, code " + loaded.code());
                return null;
            }
            Handle handle = new Handle(loaded.index(), loaded.generation());
            live.add(handle);
            reportWarnings(path, handle);
            GeometryTransfer mesh;
            try {
                mesh = GeometryTransfer.parse(loaded.transfer());
            } catch (IllegalArgumentException malformed) {
                unloadLocked(handle);
                settleFailed(path, loading, "géométrie illisible : " + malformed.getMessage());
                return null;
            }
            MaterialTransfer read = readMaterials(path, handle);
            MaterialTransfer materials = read == null ? MaterialTransfer.empty() : read;
            Set<Integer> refused = new HashSet<>();
            List<TexturePipeline.Request> requests = requests(path, loading, handle, materials, refused);
            return new Decoded(mesh, materials, read != null, handle, requests, refused);
        }
    }

    /**
     * Sous {@link #nativeLock} : les avertissements de l'asset (ADR-156 D4) — une table refusée sans que
     * l'asset le soit —, au journal en le nommant, une fois par chargement. Illisibles, ils ne
     * l'empêchent pas de s'afficher.
     */
    private void reportWarnings(String path, Handle handle) {
        AssetLoader.FetchedWarnings warnings;
        try {
            warnings = loader.warnings(handle.index(), handle.generation());
        } catch (RuntimeException | UnsatisfiedLinkError failure) {
            diagnostics.accept(path + " — avertissements illisibles : " + failure);
            return;
        }
        if (!warnings.ok()) {
            diagnostics.accept(path + " — avertissements refusés, code " + warnings.code());
            return;
        }
        for (String line : warnings.lines()) {
            diagnostics.accept(path + " — avertissement : " + line);
        }
    }

    /**
     * Sous {@link #nativeLock} : la table des matériaux. Illisible, elle n'empêche pas l'asset de
     * s'afficher — avec le matériau par défaut, et un diagnostic.
     *
     * @return la table, ou {@code null} si elle est illisible, ce qui a été rapporté
     */
    private MaterialTransfer readMaterials(String path, Handle handle) {
        AssetLoader.FetchedMaterials fetched;
        try {
            fetched = loader.materials(handle.index(), handle.generation());
        } catch (RuntimeException | UnsatisfiedLinkError failure) {
            diagnostics.accept(path + " — matériaux illisibles : " + failure + " ; matériau par défaut");
            return null;
        }
        if (!fetched.ok()) {
            diagnostics.accept(path + " — matériaux refusés, code " + fetched.code() + " ; matériau par défaut");
            return null;
        }
        return fetched.transfer();
    }

    /**
     * Sous {@link #nativeLock} : une demande par texture à préparer. Les octets des textures
     * embarquées se lisent ici, tant que le handle vit, une fois par image, quel que soit le nombre
     * de ses variantes ; le chemin d'une ressource se résout et se contrôle (R-531). Une variante
     * dont une image manque est abandonnée : son refus est rapporté sous le rang de l'image.
     */
    private List<TexturePipeline.Request> requests(
            String path, Loading loading, Handle handle, MaterialTransfer materials, Set<Integer> refused) {
        List<TexturePipeline.Request> requests = new ArrayList<>();
        Map<Integer, byte[]> embedded = new HashMap<>();
        for (TextureKey key : TexturePlan.keys(materials, materialMaps)) {
            TexturePipeline.Source image = null;
            if (!key.white()) {
                image = source(path, handle, materials, key.rank(), embedded, refused);
                if (image == null) {
                    continue;
                }
            }
            TexturePipeline.Source mask = null;
            if (key.masked()) {
                mask = source(path, handle, materials, key.mask(), embedded, refused);
                if (mask == null) {
                    continue;
                }
            }
            requests.add(new TexturePipeline.Request(
                    TextureLocations.registered(path, loading.serial, key), key, image, mask));
        }
        return requests;
    }

    /**
     * Sous {@link #nativeLock} : d'où lire l'image d'un rang, ou {@code null} si elle est refusée,
     * ce qui a été rapporté.
     */
    private TexturePipeline.Source source(
            String path,
            Handle handle,
            MaterialTransfer materials,
            int rank,
            Map<Integer, byte[]> embedded,
            Set<Integer> refused) {
        MaterialTransfer.Texture texture = materials.textures().get(rank);
        if (texture.embedded()) {
            if (!embedded.containsKey(rank)) {
                embedded.put(rank, readEmbedded(path, handle, rank, refused));
            }
            byte[] png = embedded.get(rank);
            return png == null ? null : new TexturePipeline.Source(texture, png, null);
        }
        try {
            return new TexturePipeline.Source(texture, null, TextureLocations.resolveResource(path, texture.path()));
        } catch (IllegalArgumentException invalid) {
            refuse(path, rank, invalid.getMessage(), refused);
            return null;
        }
    }

    /** Sous {@link #nativeLock} : les octets d'une texture embarquée, ou {@code null}. */
    private byte[] readEmbedded(String path, Handle handle, int rank, Set<Integer> refused) {
        try {
            AssetLoader.FetchedTexture fetched = loader.texture(handle.index(), handle.generation(), rank);
            if (fetched.ok()) {
                return fetched.png();
            }
            refuse(path, rank, "octets refusés par le natif, code " + fetched.code(), refused);
        } catch (RuntimeException | UnsatisfiedLinkError failure) {
            refuse(path, rank, "octets illisibles : " + failure, refused);
        }
        return null;
    }

    /** Rapporte une texture refusée, une fois par rang. */
    private void refuse(String path, int rank, String reason, Set<Integer> reported) {
        if (reported.add(rank)) {
            diagnostics.accept(path + " — texture " + rank + " : " + reason + " ; texture neutre");
        }
    }

    /**
     * Fil de rendu : téléverse les textures et installe l'asset, s'il est encore attendu. Supplanté
     * ou libéré entre-temps, il abandonne ses textures et rend son handle.
     */
    private void install(String path, Loading loading, Decoded decoded, List<MeshLook> looks, List<Staged> staged) {
        if (closed || loading.epoch != epoch || states.get(path) != loading) {
            staged.forEach(stage -> textures.discard(stage.prepared));
            submit(executor, () -> retire(decoded.handle));
            return;
        }
        Map<TextureKey, TextureRegion> uploaded = new HashMap<>();
        List<String> registered = new ArrayList<>();
        long gpuBytes = 0;
        for (Staged stage : staged) {
            TextureBinding binding = stage.prepared.binding();
            long bytes = stage.prepared.gpuBytes();
            try {
                textures.upload(stage.prepared);
            } catch (RuntimeException failure) {
                textures.discard(stage.prepared);
                diagnostics.accept(path + " — " + stage.describe()
                        + " : téléversement impossible : " + failure + " ; texture neutre");
                continue;
            }
            gpuBytes += bytes;
            registered.add(binding.location());
            for (int index = 0; index < stage.keys.size(); index++) {
                uploaded.put(stage.keys.get(index), stage.page == null
                        ? TextureRegion.whole(binding)
                        : stage.page.region(stage.page.tiles().get(index), binding));
            }
        }
        RenderAsset asset = new RenderAsset(decoded.mesh, decoded.materials, looks, uploaded,
                decoded.handle.index(), decoded.handle.generation());
        Ready ready = new Ready(loading.source, asset, decoded.handle, List.copyOf(registered));
        if (!states.replace(path, loading, ready)) {
            // Fermé depuis un autre thread entre le contrôle et l'installation.
            ready.registered.forEach(textures::release);
            submit(executor, () -> retire(decoded.handle));
            return;
        }
        if (loading.stale != null) {
            // Sur le fil de rendu, après les dessins de la frame qui a pu lier l'ancien asset.
            loading.stale.registered.forEach(textures::release);
            Handle handle = loading.stale.handle;
            submit(executor, () -> retire(handle));
        }
        // Un asset sans texture y compte aussi, pour zéro octet : ses maillages restent à décharger.
        synchronized (residency) {
            residency.discharge(path);
            residency.charge(path, gpuBytes);
        }
    }

    /** Remplace un chargement par un échec, et le rapporte s'il était encore attendu. */
    private void settleFailed(String path, Loading loading, String reason) {
        if (states.replace(path, loading, new Failed(loading.source))) {
            diagnostics.accept(path + " — " + reason + " ; boîte de repli affichée");
            if (loading.stale != null) {
                synchronized (residency) {
                    residency.discharge(path);
                }
                releaseStale(loading);
            }
        }
    }

    /**
     * Rend l'ancien asset qu'un chargement tenait (CAP-33) : ses textures sur le fil de rendu, la frame finie — ou sur
     * place s'il refuse —, son handle sur le thread de fond ; refusé, le handle reste dans {@code live}, rendu à la
     * prochaine libération.
     */
    private void releaseStale(Loading loading) {
        Ready stale = loading.stale;
        Runnable release = () -> stale.registered.forEach(textures::release);
        if (!submit(renderThread, release)) {
            release.run();
        }
        submit(executor, () -> retire(stale.handle));
    }

    /** Rend le handle d'un asset remplacé ou abandonné. */
    private void retire(Handle handle) {
        synchronized (nativeLock) {
            unloadLocked(handle);
        }
    }

    /** Rend un handle, une seule fois. Sous {@link #nativeLock}. */
    private void unloadLocked(Handle handle) {
        if (!live.remove(handle)) {
            return;
        }
        int code = loader.unload(handle.index(), handle.generation());
        if (code != 0) {
            diagnostics.accept("handle de maillage " + handle + " non rendu, code " + code);
        }
    }

    /**
     * Rend tous les handles et oublie tout. Sous {@link #nativeLock}.
     *
     * @return les textures enregistrées des assets prêts, à libérer sur le fil de rendu
     */
    private List<String> releaseLocked() {
        for (Handle handle : List.copyOf(live)) {
            unloadLocked(handle);
        }
        List<String> registered = new ArrayList<>();
        for (State state : states.values()) {
            if (state instanceof Ready ready) {
                registered.addAll(ready.registered);
            } else if (state instanceof Loading loading && loading.stale != null) {
                registered.addAll(loading.stale.registered);
            }
        }
        states.clear();
        synchronized (residency) {
            residency.clear();
        }
        return registered;
    }

    /** Un handle d'asset natif (DM-01). */
    private record Handle(int index, int generation) {}

    /**
     * Ce que le thread de fond a lu sous le verrou.
     *
     * @param materials table des matériaux ; vide si elle est illisible
     * @param materialsRead faux si la table était illisible, ce qui a déjà été rapporté
     * @param refused rangs déjà rapportés comme refusés, à ne pas rapporter une seconde fois
     */
    private record Decoded(
            GeometryTransfer mesh,
            MaterialTransfer materials,
            boolean materialsRead,
            Handle handle,
            List<TexturePipeline.Request> requests,
            Set<Integer> refused) {}

    /**
     * Une texture décodée, en attente de préparation.
     *
     * <p>{@code taken} : une préparation l'a prise, ou un atlas l'a rangée ; {@code packed} :
     * rangée dans un atlas, qui l'a seulement lue — elle reste à rendre.
     */
    private static final class Pending {
        final TexturePipeline.Request request;
        final TexturePipeline.Image image;
        boolean taken;
        boolean packed;

        Pending(TexturePipeline.Request request, TexturePipeline.Image image) {
            this.request = request;
            this.image = image;
        }
    }

    /**
     * Une texture préparée, et les clés sous lesquelles l'asset la retrouvera.
     *
     * @param prepared texture individuelle, ou page d'atlas
     * @param keys sa clé ; pour une page, celle de chaque tuile, dans l'ordre des tuiles
     * @param page disposition de la page ; {@code null} pour une texture individuelle
     */
    private record Staged(TexturePipeline.Prepared prepared, List<TextureKey> keys, AtlasLayout.Page page) {

        /** {@return ce qu'un diagnostic en nomme} */
        String describe() {
            if (page == null) {
                return "texture " + keys.get(0).origin();
            }
            List<Integer> ranks = new ArrayList<>();
            for (TextureKey key : keys) {
                ranks.add(key.origin());
            }
            return "atlas des textures " + ranks;
        }
    }

    /**
     * État d'un chemin. Comparé par <b>identité</b> : les remplacements conditionnels de la
     * table ne doivent réussir que sur l'état exact qu'on a lu.
     */
    private abstract static class State {
        final Published source;

        State(Published source) {
            this.source = source;
        }
    }

    /**
     * Chargement demandé, à l'époque où il l'a été, sous son numéro, avec l'asset prêt de l'ancien contenu du même
     * chemin, tenu jusqu'à ce qu'il s'installe ou échoue ({@code null} sans).
     */
    private static final class Loading extends State {
        final long epoch;
        final long serial;
        final Ready stale;

        Loading(Published source, long epoch, long serial, Ready stale) {
            super(source);
            this.epoch = epoch;
            this.serial = serial;
            this.stale = stale;
        }
    }

    /** Asset prêt, le handle qui le retient dans le natif, et ses textures enregistrées. */
    private static final class Ready extends State {
        final RenderAsset asset;
        final Handle handle;
        final List<String> registered;

        Ready(Published source, RenderAsset asset, Handle handle, List<String> registered) {
            super(source);
            this.asset = asset;
            this.handle = handle;
            this.registered = registered;
        }
    }

    /** Échec pour ce contenu : la boîte de repli le remplace. */
    private static final class Failed extends State {
        Failed(Published source) {
            super(source);
        }
    }
}
