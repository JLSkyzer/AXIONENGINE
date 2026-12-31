package dev.axion.render;

import dev.axion.render.DeformPage.Layer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Le champ de déformation tel que le rendu le tient (C-68, ADR-239) : le miroir Java de ce que le natif a
 * déposé dans {@code DEFORM_OUT}, et la comptabilité des pages du GPU. Logique pure — le collage GL
 * ({@code NativeDeform}) n'est qu'un {@link Uploader}.
 *
 * <p><b>Pool.</b> Chaque couche (plastique {@code RGBA8I}, élastique {@code RGBA16F}, résidus
 * {@code RG32UI}) a son pool de pages de {@link DeformPage#PAGE_NODES} éléments. Les pages d'une région
 * occupent une <em>suite</em> de places contiguës : le nœud {@code n} d'une région est donc le texel
 * {@code base + n}, sans table de pages dans le shader. Le pool grandit par doublement jusqu'à son plafond ;
 * plein, une région n'est pas montrée et le compteur {@link Counters#poolFull()} le dit — un champ déjà
 * visible n'est jamais simplifié pour faire de la place (R-1231).
 *
 * <p><b>Upload.</b> {@link #drain} téléverse les pages marquées sales, première arrivée première servie, au plus
 * {@code render.max_deform_pages_per_frame} par frame ; les autres attendent la frame suivante, l'écart est
 * d'une frame (14.6). La file est celle des <b>pages</b> : une page qui change encore après son envoi repasse derrière celles qui
 * attendent, et un engin qui change à chaque frame n'affame personne (T-1651, T-1652).
 *
 * <p><b>Changement de résolution.</b> Un changement de niveau change la vue (R-1229) : la nouvelle vue se bâtit
 * à côté de l'ancienne, qui reste montrée jusqu'à ce que toutes les pages plastiques de la nouvelle soient là.
 * Le champ ne disparaît jamais le temps du changement (R-1231, T-852).
 *
 * <p><b>Une page jamais reçue est nulle.</b> Le natif n'envoie que les pages qu'un choc touche (R-1293) : les autres ne viennent
 * jamais. Le miroir les lit à zéro ; un tampon GPU neuf, lui, contient n'importe quoi, et une place reprise ce que son ancien
 * champ y a laissé. Chaque suite de places prise est donc effacée avant de servir (R-1240, T-1622).
 *
 * <p><b>Couches tenues.</b> Au-dessous de Q-2 l'élastique ne se lit pas, au-dessous de Q-3 les résidus non plus
 * ({@link #shown}) : {@link #hold} rend alors leur tampon au GPU (R-750, T-1635). Le miroir garde tout ; le niveau remonté,
 * les couches y repartent.
 *
 * <p><b>Au repos.</b> Un rebond éteint, une tôle réparée arrivent en pages de zéros. Une couche qui n'a plus que cela rend ses
 * places et ne se lit plus ; une région dont aucune couche ne porte rien n'a plus de champ, et une assembly sans région déformée
 * plus de variante déformée (INV-16, T-1740, T-1741).
 *
 * <p>Render thread seul, comme tout ce qui touche au GPU (INV-12).
 */
public final class DeformStore {

    /** Où les pages vont : le tampon GPU d'une couche. */
    public interface Uploader {

        /**
         * Agrandit le tampon d'une couche, son contenu gardé.
         *
         * @param layer la couche
         * @param pages sa nouvelle taille, en pages
         */
        void grow(Layer layer, int pages);

        /**
         * Écrit une page entière.
         *
         * @param layer la couche
         * @param slot la place de la page dans le pool de la couche
         * @param page ses {@link Layer#pageBytes()} octets
         */
        void write(Layer layer, int slot, byte[] page);

        /**
         * Met des places à zéro : une suite qui vient d'être prise, ou que le GPU de remplacement n'a jamais écrite.
         *
         * @param layer la couche
         * @param slot la première place
         * @param pages leur nombre
         */
        void clear(Layer layer, int slot, int pages);

        /**
         * Remplace le tampon d'une couche par un neuf, plus petit, son contenu perdu.
         *
         * @param layer la couche
         * @param pages sa nouvelle taille, en pages
         */
        void shrink(Layer layer, int pages);
    }

    /**
     * Ce que le store a compté depuis sa création.
     *
     * @param pagesReceived pages lues dans {@code DEFORM_OUT}
     * @param pagesRefused pages écartées : tampon abîmé, région hors de l'asset, assembly périmée
     * @param pagesUploaded pages téléversées
     * @param poolFull régions que le pool plein n'a pas pu loger
     * @param promotions changements de résolution menés à terme
     */
    public record Counters(long pagesReceived, long pagesRefused, long pagesUploaded, long poolFull, long promotions) {}

    /** L'état d'une région pour le dessin. */
    public record Shown(
            int[] res, float quantStep, int plasticBase, int elasticBase, int residualBase, int residualCount,
            boolean elastic, int version) {}

    /** Un pool de places contiguës, première place libre, voisines fusionnées. */
    static final class Slots {
        private final TreeMap<Integer, Integer> free = new TreeMap<>();
        private int capacity;
        private final int ceiling;

        Slots(int initial, int ceiling) {
            this.capacity = initial;
            this.ceiling = ceiling;
            free.put(0, initial);
        }

        int capacity() {
            return capacity;
        }

        /** {@return la première place de {@code pages} places contiguës, ou -1 si le pool ne les a pas} */
        int allocate(int pages) {
            for (Map.Entry<Integer, Integer> hole : free.entrySet()) {
                // La longueur se lit avant le retrait : un TreeMap peut ranger le trou suivant dans l'entrée qu'il retire.
                int start = hole.getKey();
                int length = hole.getValue();
                if (length >= pages) {
                    free.remove(start);
                    if (length > pages) {
                        free.put(start + pages, length - pages);
                    }
                    return start;
                }
            }
            return -1;
        }

        /** Rend des places ; les trous voisins fusionnent. */
        void release(int start, int pages) {
            int from = start;
            int length = pages;
            Map.Entry<Integer, Integer> before = free.floorEntry(start);
            if (before != null && before.getKey() + before.getValue() == start) {
                from = before.getKey();
                length += before.getValue();
                free.remove(before.getKey());
            }
            Integer after = free.get(start + pages);
            if (after != null) {
                free.remove(start + pages);
                length += after;
            }
            free.put(from, length);
        }

        /** {@return la taille que le pool aurait en doublant, ou -1 s'il est au plafond} */
        int doubled() {
            return capacity >= ceiling ? -1 : Math.min(ceiling, capacity * 2);
        }

        void grow(int pages) {
            release(capacity, pages - capacity);
            capacity = pages;
        }

        int freePages() {
            int total = 0;
            for (int hole : free.values()) {
                total += hole;
            }
            return total;
        }
    }

    /** Une page en file ; deux entrées sont la même si elles visent la même place de la même résolution. */
    private record Waiting(Gen gen, int layer, int page) {}

    /** Une résolution d'une région : ses pages, leur miroir, leurs places. */
    private static final class Gen {
        final int[] res;
        final int nodes;
        final int pages;
        float quantStep;
        int version;
        final byte[][][] mirror = new byte[3][DeformPage.MAX_PAGES][];
        final int[] received = new int[3];
        /** Les pages qui portent autre chose que des zéros, un bit chacune. */
        final int[] filled = new int[3];
        final int[] dirty = new int[3];
        final int[] slot = {-1, -1, -1};
        final int[] slotPages = new int[3];
        final int[] counts = new int[DeformPage.MAX_PAGES];

        Gen(int[] res) {
            this.res = res.clone();
            this.nodes = res[0] * res[1] * res[2];
            this.pages = (nodes + DeformPage.PAGE_NODES - 1) / DeformPage.PAGE_NODES;
        }

        boolean plasticComplete() {
            return received[0] == (1 << pages) - 1;
        }

        boolean atRest() {
            return (filled[0] | filled[1] | filled[2]) == 0;
        }

        int residualCount() {
            int total = 0;
            for (int count : counts) {
                total += count;
            }
            return total;
        }
    }

    private static final class Field {
        Gen live;
        Gen next;
    }

    private static final class Assembly {
        final int generation;
        final Field[] regions = new Field[DeformPage.MAX_REGIONS];
        long recordsVersion;
        /** La présence d'un champ affiché : pour le choix de la variante. */
        int shown;

        Assembly(int generation) {
            this.generation = generation;
        }
    }

    private final Slots[] pools = new Slots[3];
    private final int[] initial = new int[3];
    private final int[] ceilings = new int[3];
    /** Les couches qui ont des places au GPU ; le plastique, toujours. */
    private final boolean[] held = {true, true, true};
    private Uploader uploader;
    private final Map<Integer, Assembly> assemblies = new HashMap<>();
    /** Les pages à téléverser, la plus ancienne d'abord ; {@link Gen#dirty} dit lesquelles comptent encore. */
    private final LinkedHashSet<Waiting> waiting = new LinkedHashSet<>();
    private long pagesReceived;
    private long pagesRefused;
    private long pagesUploaded;
    private long poolFull;
    private long promotions;
    private long version;

    /**
     * @param uploader le GPU
     * @param initialPages la taille de départ de chaque pool, en pages
     * @param ceilingPages le plafond de chaque pool, en pages (plastique, élastique, résidus)
     */
    public DeformStore(Uploader uploader, int initialPages, int[] ceilingPages) {
        this.uploader = uploader;
        for (Layer layer : Layer.values()) {
            int ceiling = Math.max(1, ceilingPages[layer.ordinal()]);
            ceilings[layer.ordinal()] = ceiling;
            initial[layer.ordinal()] = Math.min(initialPages, ceiling);
            pools[layer.ordinal()] = new Slots(initial[layer.ordinal()], ceiling);
            uploader.grow(layer, pools[layer.ordinal()].capacity());
        }
    }

    /** {@return vrai si ce niveau de rendu lit cette couche} */
    private static boolean reads(int level, Layer layer) {
        return switch (layer) {
            case PLASTIC -> true;
            case ELASTIC -> level >= 2;
            case RESIDUAL -> level >= 3;
        };
    }

    /**
     * Ne garde au GPU que les couches que ce niveau lit. Une couche rendue libère son tampon ; reprise, elle y repart du
     * miroir, à la prochaine frame.
     *
     * @param level le niveau le plus haut que le rendu montrera, de 0 à 4
     */
    public void hold(int level) {
        for (Layer layer : Layer.values()) {
            int at = layer.ordinal();
            boolean wanted = reads(level, layer);
            if (held[at] == wanted) {
                continue;
            }
            held[at] = wanted;
            for (Assembly assembly : assemblies.values()) {
                for (Field field : assembly.regions) {
                    if (field == null) {
                        continue;
                    }
                    for (Gen gen : new Gen[] {field.live, field.next}) {
                        if (gen != null && wanted) {
                            restore(gen, at, assembly);
                        } else if (gen != null) {
                            gen.slot[at] = -1;
                            gen.slotPages[at] = 0;
                            gen.dirty[at] = 0;
                        }
                    }
                }
                assembly.recordsVersion = ++version;
            }
            if (!wanted) {
                pools[at] = new Slots(initial[at], ceilings[at]);
                uploader.shrink(layer, initial[at]);
            }
        }
    }

    /** Redonne ses places à une couche que le miroir a gardée. */
    private void restore(Gen gen, int layer, Assembly assembly) {
        if (gen.received[layer] == 0) {
            return;
        }
        int last = 31 - Integer.numberOfLeadingZeros(gen.received[layer]);
        // Une suite neuve remet en file tout ce que le miroir tient.
        ensureRun(gen, layer, runPages(gen, layer, last), assembly);
    }

    /** Met une page en file ; déjà en file, elle y garde sa place. */
    private void mark(Gen gen, int layer, int page) {
        gen.dirty[layer] |= 1 << page;
        waiting.add(new Waiting(gen, layer, page));
    }

    /** {@return les octets que {@link #hold} rendrait au GPU en ne gardant que ce que ce niveau lit} */
    public long reclaimable(int level) {
        long bytes = 0;
        for (Layer layer : Layer.values()) {
            int at = layer.ordinal();
            if (held[at] && !reads(level, layer)) {
                bytes += (long) (pools[at].capacity() - initial[at]) * layer.pageBytes();
            }
        }
        return bytes;
    }

    /**
     * Change de GPU : les tampons du nouveau reprennent la taille des pools, et chaque page tenue y repart à la prochaine
     * frame. Le backend natif se remplace sans que le champ se perde, que le miroir garde.
     *
     * @param next le nouvel {@code Uploader}
     */
    public void attach(Uploader next) {
        this.uploader = next;
        for (Layer layer : Layer.values()) {
            uploader.grow(layer, pools[layer.ordinal()].capacity());
        }
        for (Assembly assembly : assemblies.values()) {
            for (Field field : assembly.regions) {
                if (field == null) {
                    continue;
                }
                for (Gen gen : new Gen[] {field.live, field.next}) {
                    if (gen == null) {
                        continue;
                    }
                    for (int layer = 0; layer < 3; layer++) {
                        gen.dirty[layer] = 0;
                        for (int page = 0; held[layer] && page < DeformPage.MAX_PAGES; page++) {
                            if ((gen.received[layer] >> page & 1) != 0) {
                                mark(gen, layer, page);
                            }
                        }
                        if (gen.slot[layer] >= 0) {
                            uploader.clear(Layer.values()[layer], gen.slot[layer], gen.slotPages[layer]);
                        }
                    }
                }
            }
        }
    }

    /**
     * Prend les pages d'un tampon {@code DEFORM_OUT}.
     *
     * @param bytes le tampon
     * @param offset sa première page
     * @param length ses octets
     * @param regionCount les régions de chaque asset, pour refuser une région hors de l'asset : appelé avec
     *     l'index d'assembly de la page ; {@code -1} : l'assembly est inconnue du rendu, ses pages sont ignorées
     * @return vrai si le tampon s'est lu jusqu'au bout
     */
    public boolean feed(byte[] bytes, int offset, int length, java.util.function.IntUnaryOperator regionCount) {
        DeformPage.Parsed parsed = DeformPage.parse(bytes, offset, length);
        for (DeformPage page : parsed.pages()) {
            pagesReceived++;
            int regions = regionCount.applyAsInt(page.assemblyIndex());
            if (regions < 0 || page.region() >= regions) {
                pagesRefused++;
                continue;
            }
            apply(page);
        }
        if (parsed.refused()) {
            pagesRefused++;
        }
        return !parsed.refused();
    }

    private void apply(DeformPage page) {
        Assembly assembly = assemblies.get(page.assemblyIndex());
        if (assembly != null && assembly.generation != page.assemblyGeneration()) {
            // L'index a été repris par une autre assembly : le champ de la précédente n'est plus à personne.
            release(page.assemblyIndex(), assembly);
            assembly = null;
        }
        if ((assembly == null || assembly.regions[page.region()] == null) && atRest(page)) {
            return;
        }
        if (assembly == null) {
            assembly = new Assembly(page.assemblyGeneration());
            assemblies.put(page.assemblyIndex(), assembly);
        }
        Field field = assembly.regions[page.region()];
        if (field == null) {
            field = new Field();
            assembly.regions[page.region()] = field;
        }
        Gen target;
        if (field.live == null) {
            field.live = new Gen(page.res());
            assembly.shown++;
            target = field.live;
            assembly.recordsVersion = ++version;
        } else if (Arrays.equals(field.live.res, page.res())) {
            target = field.live;
            // La vue est revenue à la résolution montrée : celle qu'on bâtissait à côté ne servira pas.
            if (field.next != null) {
                free(field.next);
                field.next = null;
            }
        } else {
            if (field.next == null || !Arrays.equals(field.next.res, page.res())) {
                if (field.next != null) {
                    free(field.next);
                }
                field.next = new Gen(page.res());
            }
            target = field.next;
        }
        store(target, page, assembly);
        if (field.next != null && field.next.plasticComplete()) {
            free(field.live);
            field.live = field.next;
            field.next = null;
            promotions++;
            assembly.recordsVersion = ++version;
        }
        if (field.next == null && field.live.atRest()) {
            free(field.live);
            assembly.regions[page.region()] = null;
            assembly.shown--;
            assembly.recordsVersion = ++version;
            if (assembly.shown == 0) {
                assemblies.remove(page.assemblyIndex());
            }
        }
    }

    /** {@return vrai si cette page ne porte que du repos} Le zéro négatif d'un {@code f16} en est un. */
    private static boolean atRest(DeformPage page) {
        byte[] data = page.data();
        if (page.layer() == Layer.RESIDUAL) {
            return effectiveResiduals(data, page.count()) == 0;
        }
        int odd = page.layer() == Layer.ELASTIC ? 0x7F : 0xFF;
        for (int at = 0; at < data.length; at += 2) {
            if (data[at] != 0 || (data[at + 1] & odd) != 0) {
                return false;
            }
        }
        return true;
    }

    /** Une couche dont la dernière page est revenue au repos : ses places retournent au pool, son miroir s'oublie. */
    private void settle(Gen gen, int layer, Assembly assembly) {
        if (gen.slot[layer] >= 0) {
            pools[layer].release(gen.slot[layer], gen.slotPages[layer]);
            gen.slot[layer] = -1;
            gen.slotPages[layer] = 0;
            assembly.recordsVersion = ++version;
        }
        gen.dirty[layer] = 0;
        gen.received[layer] = 0;
        gen.filled[layer] = 0;
        Arrays.fill(gen.mirror[layer], null);
        if (layer == Layer.RESIDUAL.ordinal()) {
            Arrays.fill(gen.counts, 0);
        }
    }

    private void store(Gen gen, DeformPage page, Assembly assembly) {
        int layer = page.layer().ordinal();
        if (layer != Layer.RESIDUAL.ordinal() && page.page() >= gen.pages) {
            pagesRefused++;
            return;
        }
        int bit = 1 << page.page();
        boolean rest = atRest(page);
        if (rest && layer != Layer.PLASTIC.ordinal() && (gen.filled[layer] & ~bit) == 0) {
            settle(gen, layer, assembly);
            return;
        }
        // Un champ se dessine depuis ses places plastiques : une tôle qui ne fait que fléchir en a aussi, à zéro.
        if (!ensureRun(gen, Layer.PLASTIC.ordinal(), gen.pages, assembly)
                || held[layer] && !ensureRun(gen, layer, runPages(gen, layer, page.page()), assembly)) {
            return;
        }
        gen.mirror[layer][page.page()] = page.data();
        gen.received[layer] |= bit;
        gen.filled[layer] = rest ? gen.filled[layer] & ~bit : gen.filled[layer] | bit;
        if (held[layer]) {
            mark(gen, layer, page.page());
        }
        gen.quantStep = page.quantStep();
        gen.version = page.version();
        if (layer == Layer.RESIDUAL.ordinal()) {
            gen.counts[page.page()] = effectiveResiduals(page.data(), page.count());
        }
    }

    /** Le drapeau d'un résidu, à l'octet 7 de l'entrée : le sommet est dans une cellule déchirée (schéma 2, ADR-246). */
    public static final int RESIDUAL_TORN = 1;

    /**
     * Les entrées de résidu d'une page qui comptent : le natif rend la page à zéro au-delà de ses entrées, et
     * {@code count} peut inclure ces zéros quand un résidu vient de disparaître. Une entrée vraie a un déplacement
     * non nul ou son drapeau de déchirure : la suite se lit jusqu'à la première qui n'a ni l'un ni l'autre, et la
     * recherche par dichotomie du shader ne voit ainsi qu'une suite triée.
     */
    static int effectiveResiduals(byte[] data, int count) {
        for (int entry = 0; entry < count; entry++) {
            if (data[entry * 8 + 4] == 0 && data[entry * 8 + 5] == 0 && data[entry * 8 + 6] == 0
                    && (data[entry * 8 + 7] & RESIDUAL_TORN) == 0) {
                return entry;
            }
        }
        return count;
    }

    /** {@return le nombre que codent ces 16 bits, un {@code f16} IEEE 754} */
    static float half(int bits) {
        int sign = (bits >>> 15) & 1;
        int exponent = (bits >>> 10) & 0x1F;
        int fraction = bits & 0x3FF;
        float value;
        if (exponent == 0) {
            value = fraction * 5.9604645E-8f;
        } else if (exponent == 31) {
            value = fraction == 0 ? Float.POSITIVE_INFINITY : Float.NaN;
        } else {
            value = Float.intBitsToFloat(((exponent + 112) << 23) | (fraction << 13));
        }
        return sign == 1 ? -value : value;
    }

    private static int runPages(Gen gen, int layer, int page) {
        return layer == Layer.RESIDUAL.ordinal() ? Math.max(page + 1, 1) : gen.pages;
    }

    /** Fait que la couche de la résolution ait une suite de {@code pages} places au moins. */
    private boolean ensureRun(Gen gen, int layer, int pages, Assembly assembly) {
        if (gen.slot[layer] >= 0 && gen.slotPages[layer] >= pages) {
            return true;
        }
        int wanted = layer == Layer.RESIDUAL.ordinal() ? Math.min(DeformPage.MAX_PAGES, Math.max(pages, gen.slotPages[layer] * 2)) : pages;
        Slots pool = pools[layer];
        int start = pool.allocate(wanted);
        while (start < 0) {
            int doubled = pool.doubled();
            if (doubled < 0) {
                poolFull++;
                return false;
            }
            pool.grow(doubled);
            uploader.grow(Layer.values()[layer], doubled);
            start = pool.allocate(wanted);
        }
        int old = gen.slot[layer];
        int oldPages = gen.slotPages[layer];
        gen.slot[layer] = start;
        gen.slotPages[layer] = wanted;
        uploader.clear(Layer.values()[layer], start, wanted);
        if (old >= 0) {
            pool.release(old, oldPages);
        }
        // Une nouvelle suite se remplit entière : ce que le miroir tient est à renvoyer.
        for (int page = 0; page < DeformPage.MAX_PAGES; page++) {
            if (gen.mirror[layer][page] != null) {
                mark(gen, layer, page);
            }
        }
        assembly.recordsVersion = ++version;
        return true;
    }

    private void free(Gen gen) {
        for (int layer = 0; layer < 3; layer++) {
            if (gen.slot[layer] >= 0) {
                pools[layer].release(gen.slot[layer], gen.slotPages[layer]);
                gen.slot[layer] = -1;
            }
            // Ses pages en file ne comptent plus : le prochain envoi les en retire.
            gen.dirty[layer] = 0;
        }
    }

    /**
     * Téléverse les pages sales, au plus {@code max}, les plus anciennes d'abord.
     *
     * @param max {@code render.max_deform_pages_per_frame}
     * @return les pages téléversées
     */
    public int drain(int max) {
        int done = 0;
        java.util.Iterator<Waiting> pages = waiting.iterator();
        while (pages.hasNext() && done < max) {
            Waiting next = pages.next();
            pages.remove();
            Gen gen = next.gen();
            int layer = next.layer();
            if ((gen.dirty[layer] >> next.page() & 1) == 0) {
                continue;
            }
            gen.dirty[layer] &= ~(1 << next.page());
            byte[] data = gen.mirror[layer][next.page()];
            if (data != null && gen.slot[layer] >= 0) {
                uploader.write(Layer.values()[layer], gen.slot[layer] + next.page(), data);
                done++;
            }
        }
        pagesUploaded += done;
        return done;
    }

    /** {@return les pages encore à téléverser} */
    public int pending() {
        int total = 0;
        for (Waiting page : waiting) {
            total += page.gen().dirty[page.layer()] >> page.page() & 1;
        }
        return total;
    }

    /**
     * Oublie une assembly : ses places reviennent aux pools.
     *
     * @param index son index dans la table de handles du natif
     */
    public void forget(int index) {
        Assembly assembly = assemblies.get(index);
        if (assembly != null) {
            release(index, assembly);
        }
    }

    private void release(int index, Assembly assembly) {
        for (Field field : assembly.regions) {
            if (field != null) {
                if (field.live != null) {
                    free(field.live);
                }
                if (field.next != null) {
                    free(field.next);
                }
            }
        }
        assemblies.remove(index);
    }

    /**
     * Ne garde que les assemblies données : les autres sont oubliées.
     *
     * @param live les index d'assembly vivants
     * @return celles qui ont été oubliées
     */
    public int retainOnly(java.util.Set<Integer> live) {
        List<Integer> gone = new ArrayList<>();
        for (Integer index : assemblies.keySet()) {
            if (!live.contains(index)) {
                gone.add(index);
            }
        }
        gone.forEach(this::forget);
        return gone.size();
    }

    /**
     * {@return le champ d'une région tel qu'il se dessine, ou {@code null} : elle n'a pas de champ montré}
     *
     * @param index index d'assembly
     * @param generation sa génération
     * @param region rang de la région
     * @param level niveau de rendu, de 0 à 4 : au-dessous de 2 l'élastique ne se lit pas, au-dessous de 3 les résidus non
     *     plus ; 0, rien ne se montre
     */
    public Shown shown(int index, int generation, int region, int level) {
        Assembly assembly = assemblies.get(index);
        if (assembly == null || assembly.generation != generation || level <= 0 || region >= DeformPage.MAX_REGIONS) {
            return null;
        }
        Field field = assembly.regions[region];
        if (field == null || field.live == null || field.live.slot[0] < 0) {
            return null;
        }
        Gen gen = field.live;
        boolean elastic = level >= 2 && gen.slot[1] >= 0 && gen.received[1] != 0;
        int residuals = level >= 3 && gen.slot[2] >= 0 ? gen.residualCount() : 0;
        return new Shown(gen.res.clone(), gen.quantStep,
                gen.slot[0] * DeformPage.PAGE_NODES,
                elastic ? gen.slot[1] * DeformPage.PAGE_NODES : 0,
                residuals > 0 ? gen.slot[2] * DeformPage.PAGE_NODES : 0,
                residuals, elastic, gen.version);
    }

    /**
     * {@return vrai si l'assembly a un champ montré} Une assembly intacte n'en a aucun : ni page, ni variante
     * déformée (T-808).
     */
    public boolean hasField(int index, int generation) {
        Assembly assembly = assemblies.get(index);
        return assembly != null && assembly.generation == generation && assembly.shown > 0;
    }

    /** {@return un nombre qui change quand les places ou les résolutions d'une assembly changent} */
    public long recordsVersion(int index) {
        Assembly assembly = assemblies.get(index);
        return assembly == null ? 0 : assembly.recordsVersion;
    }

    /** {@return les nœuds plastiques d'une région, en mètres, trois par nœud ; {@code null} sans champ} */
    public float[] plastic(int index, int generation, int region) {
        Assembly assembly = assemblies.get(index);
        if (assembly == null || assembly.generation != generation || region >= DeformPage.MAX_REGIONS) {
            return null;
        }
        Field field = assembly.regions[region];
        if (field == null || field.live == null) {
            return null;
        }
        return vectors(field.live, 0);
    }

    /** {@return les nœuds élastiques d'une région, en mètres ; {@code null} sans} */
    public float[] elastic(int index, int generation, int region) {
        Assembly assembly = assemblies.get(index);
        if (assembly == null || assembly.generation != generation || region >= DeformPage.MAX_REGIONS) {
            return null;
        }
        Field field = assembly.regions[region];
        if (field == null || field.live == null || field.live.received[1] == 0) {
            return null;
        }
        return vectors(field.live, 1);
    }

    /** {@return la résolution montrée d'une région, ou {@code null}} */
    public int[] resolution(int index, int generation, int region) {
        Assembly assembly = assemblies.get(index);
        if (assembly == null || assembly.generation != generation || region >= DeformPage.MAX_REGIONS) {
            return null;
        }
        Field field = assembly.regions[region];
        return field == null || field.live == null ? null : field.live.res.clone();
    }

    /** {@return les résidus d'une région : par entrée, le rang de sommet puis trois pas ; vide sans} */
    public int[][] residuals(int index, int generation, int region) {
        Assembly assembly = assemblies.get(index);
        if (assembly == null || assembly.generation != generation || region >= DeformPage.MAX_REGIONS) {
            return new int[0][];
        }
        Field field = assembly.regions[region];
        if (field == null || field.live == null) {
            return new int[0][];
        }
        Gen gen = field.live;
        List<int[]> entries = new ArrayList<>();
        for (int page = 0; page < DeformPage.MAX_PAGES; page++) {
            byte[] data = gen.mirror[2][page];
            for (int at = 0; data != null && at < gen.counts[page]; at++) {
                int o = at * 8;
                int vertex = (data[o] & 0xFF) | (data[o + 1] & 0xFF) << 8 | (data[o + 2] & 0xFF) << 16 | (data[o + 3] & 0xFF) << 24;
                entries.add(new int[] {vertex, data[o + 4], data[o + 5], data[o + 6]});
            }
        }
        return entries.toArray(new int[0][]);
    }

    /**
     * {@return les rangs de sommet que le natif déclare déchirés, croissants ; vide sans} Le masque tient dans les
     * résidus : un sommet déchiré a toujours une entrée, drapeau {@link #RESIDUAL_TORN} levé (ADR-246).
     */
    public int[] tornVertices(int index, int generation, int region) {
        Assembly assembly = assemblies.get(index);
        if (assembly == null || assembly.generation != generation || region >= DeformPage.MAX_REGIONS) {
            return new int[0];
        }
        Field field = assembly.regions[region];
        if (field == null || field.live == null) {
            return new int[0];
        }
        Gen gen = field.live;
        int[] found = new int[16];
        int count = 0;
        for (int page = 0; page < DeformPage.MAX_PAGES; page++) {
            byte[] data = gen.mirror[2][page];
            for (int at = 0; data != null && at < gen.counts[page]; at++) {
                int o = at * 8;
                if ((data[o + 7] & RESIDUAL_TORN) != 0) {
                    if (count == found.length) {
                        found = Arrays.copyOf(found, count * 2);
                    }
                    found[count++] = (data[o] & 0xFF) | (data[o + 1] & 0xFF) << 8 | (data[o + 2] & 0xFF) << 16
                            | (data[o + 3] & 0xFF) << 24;
                }
            }
        }
        return Arrays.copyOf(found, count);
    }

    private static float[] vectors(Gen gen, int layer) {
        float[] out = new float[gen.nodes * 3];
        for (int node = 0; node < gen.nodes; node++) {
            byte[] data = gen.mirror[layer][node / DeformPage.PAGE_NODES];
            if (data == null) {
                continue;
            }
            int at = node % DeformPage.PAGE_NODES;
            for (int c = 0; c < 3; c++) {
                if (layer == 0) {
                    out[node * 3 + c] = data[at * 4 + c] * gen.quantStep;
                } else {
                    int bits = (data[at * 8 + c * 2] & 0xFF) | (data[at * 8 + c * 2 + 1] & 0xFF) << 8;
                    out[node * 3 + c] = half(bits);
                }
            }
        }
        return out;
    }

    /** {@return le pas de quantification d'une région montrée, 0 sans champ} */
    public float quantStep(int index, int generation, int region) {
        Assembly assembly = assemblies.get(index);
        if (assembly == null || assembly.generation != generation || region >= DeformPage.MAX_REGIONS) {
            return 0.0f;
        }
        Field field = assembly.regions[region];
        return field == null || field.live == null ? 0.0f : field.live.quantStep;
    }

    /** {@return les places libres d'un pool, en pages} */
    public int freePages(Layer layer) {
        return pools[layer.ordinal()].freePages();
    }

    /** {@return la taille actuelle d'un pool, en pages} */
    public int capacity(Layer layer) {
        return pools[layer.ordinal()].capacity();
    }

    /** {@return les assemblies qui ont un champ, montré ou en train de se bâtir} */
    public int assemblies() {
        return assemblies.size();
    }

    /** {@return les compteurs depuis la création} */
    public Counters counters() {
        return new Counters(pagesReceived, pagesRefused, pagesUploaded, poolFull, promotions);
    }
}
