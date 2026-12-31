package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.render.DeformPage.Layer;
import dev.axion.render.DeformTestPages.Recorder;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1420 à T-1423 : les pages {@code DEFORM_OUT} lues, rangées, téléversées (14.6, T-912, T-913, T-852). */
class DeformStoreTest {

    private static final int[] RES_4 = {4, 4, 4};
    private static final int[] RES_6 = {6, 6, 6};
    private static final int[] CEILING = {64, 64, 64};

    private static DeformStore store(Recorder gpu) {
        return new DeformStore(gpu, 4, CEILING);
    }

    private static byte[] plastic(int assembly, int generation, int region, int[] res, int version, int seed) {
        return DeformTestPages.plastic(assembly, generation, region, res, 0.01f, version,
                node -> new int[] {(node + seed) % 100 - 50, 0, -node % 90});
    }

    @Test
    @DisplayName("T-1420 : un tampon abîmé s'arrête à la première page fautive, les précédentes sont lues")
    void parseRefusals() {
        byte[] good = plastic(1, 1, 0, RES_4, 1, 0);
        byte[] bad = DeformTestPages.page(1, 1, 0, 0, 0, Layer.PLASTIC, 0.01f, 1, RES_4, new byte[1024]);
        DeformPage.Parsed parsed = DeformPage.parse(DeformTestPages.concat(good, bad, good), 0, good.length * 2 + bad.length);
        assertEquals(1, parsed.pages().size(), "la page saine avant l'écart");
        assertTrue(parsed.refused());
        assertEquals(good.length, parsed.consumed());

        // Chaque champ hors borne : couche, nombre, région, page, pas, résolution, troncature.
        assertTrue(DeformPage.parse(withByte(good, 14, 9), 0, good.length).refused(), "couche inconnue");
        assertTrue(DeformPage.parse(withByte(good, 12, 0xFF, 13, 0xFF), 0, good.length).refused(), "count > 256");
        assertTrue(DeformPage.parse(withByte(good, 8, 0xFE), 0, good.length).refused(), "région 254");
        assertTrue(DeformPage.parse(withByte(good, 10, 16), 0, good.length).refused(), "page 16");
        assertTrue(DeformPage.parse(withByte(good, 16, 0, 17, 0, 18, 0, 19, 0), 0, good.length).refused(), "pas nul");
        assertTrue(DeformPage.parse(withByte(good, 19, 0x7F, 18, 0xC0), 0, good.length).refused(), "pas non fini");
        assertTrue(DeformPage.parse(withByte(good, 24, 1), 0, good.length).refused(), "résolution 1");
        assertTrue(DeformPage.parse(withByte(good, 25, 17), 0, good.length).refused(), "résolution 17");
        assertTrue(DeformPage.parse(withByte(good, 24, 17), 0, good.length).refused(), "résolution 17 en x");
        assertTrue(DeformPage.parse(withByte(good, 26, 17), 0, good.length).refused(), "résolution 17 en z");
        assertTrue(DeformPage.parse(withByte(good, 25, 1), 0, good.length).refused(), "résolution 1 en y");
        assertTrue(DeformPage.parse(withByte(good, 26, 1), 0, good.length).refused(), "résolution 1 en z");
        assertFalse(DeformPage.parse(withByte(good, 24, 16, 25, 16, 26, 16), 0, good.length).refused(), "résolution 16 permise");
        assertFalse(DeformPage.parse(withByte(good, 24, 2, 25, 2, 26, 2), 0, good.length).refused(), "résolution 2 permise");
        assertTrue(DeformPage.parse(good, 0, good.length - 1).refused(), "page tronquée");
        assertTrue(DeformPage.parse(good, 0, 31).refused(), "en-tête tronqué");
        assertFalse(DeformPage.parse(good, 0, good.length).refused());
        assertFalse(DeformPage.parse(good, 0, 0).refused(), "un tampon vide est lu jusqu'au bout");
    }

    private static byte[] withByte(byte[] page, int... pairs) {
        byte[] copy = page.clone();
        for (int at = 0; at < pairs.length; at += 2) {
            copy[pairs[at]] = (byte) pairs[at + 1];
        }
        return copy;
    }

    @Test
    @DisplayName("T-1421 : seules les pages sales partent, au plus le plafond par frame, le reste à la frame d'après (T-912, T-913)")
    void dirtyOnlyAndCap() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        // 6³ = 216 nœuds : une page ; 10³ = 1000 nœuds : quatre pages.
        int[] res10 = {10, 10, 10};
        byte[] both = DeformTestPages.concat(plastic(3, 1, 0, res10, 1, 0), plastic(3, 1, 1, RES_6, 1, 0));
        store.feed(both, 0, both.length, a -> 4);
        assertEquals(5, store.pending());

        assertEquals(2, store.drain(2), "le plafond de la frame");
        assertEquals(3, store.pending());
        assertEquals(2, gpu.writes.size());
        assertEquals(2, store.drain(2));
        assertEquals(1, store.pending(), "report, un écart d'une frame de plus");
        assertEquals(1, store.drain(256));
        assertEquals(0, store.pending());
        assertEquals(0, store.drain(256), "rien de sale : rien ne part (T-912)");
        assertEquals(5, gpu.writes.size());

        // Une seule page change : une seule page part.
        byte[] changed = DeformTestPages.page(3, 1, 0, 2, 256, Layer.PLASTIC, 0.01f, 2, res10, new byte[1024]);
        store.feed(changed, 0, changed.length, a -> 4);
        assertEquals(1, store.pending());
        assertEquals(1, store.drain(256));
        assertEquals(6, gpu.writes.size());
        assertEquals(6, store.counters().pagesReceived(), "cinq pages reçues, puis celle qui change");
    }

    @Test
    @DisplayName("T-1651, T-913 : une rafale de deux plafonds part en deux frames, même si le premier engin change encore")
    void deuxPlafondsEnDeuxFrames() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        // 10³ = 1000 nœuds : quatre pages par engin, deux engins, un plafond de quatre.
        int[] res10 = {10, 10, 10};
        byte[] burst = DeformTestPages.concat(plastic(3, 1, 0, res10, 1, 0), plastic(4, 1, 0, res10, 1, 0));
        store.feed(burst, 0, burst.length, a -> 4);
        assertEquals(4, store.drain(4), "le plafond de la frame");
        byte[] again = plastic(3, 1, 0, res10, 2, 1);
        store.feed(again, 0, again.length, a -> 4);
        assertEquals(4, store.drain(4));
        assertEquals(8, gpu.writes.stream().map(w -> w[1]).distinct().count(),
                "les quatre pages en attente du second engin sont parties à la frame d'après");
    }

    @Test
    @DisplayName("T-1652, T-913 : une page laissée par le plafond part à la frame d'après, même si les pages parties changent encore")
    void unePageEnAttenteNAttendQuUneFrame() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        // 16 × 16 × 8 = 2048 nœuds : huit pages d'une même région, un plafond de quatre.
        int[] res = {16, 16, 8};
        byte[] first = plastic(3, 1, 0, res, 1, 0);
        store.feed(first, 0, first.length, a -> 4);
        assertEquals(4, store.drain(4));
        assertEquals(4, store.pending());
        // À chaque frame suivante, les quatre premières pages changent : quatre pages neuves, pas plus que le plafond.
        for (int frame = 1; frame <= 5; frame++) {
            byte[] changed = DeformTestPages.concat(java.util.stream.IntStream.range(0, 4)
                    .mapToObj(page -> DeformTestPages.page(3, 1, 0, page, 256, Layer.PLASTIC, 0.01f, 2, res,
                            new byte[1024]))
                    .toArray(byte[][]::new));
            for (int page = 0; page < 4; page++) {
                changed[page * (DeformPage.HEADER_BYTES + 1024) + 20] = (byte) (1 + frame);
            }
            store.feed(changed, 0, changed.length, a -> 4);
            store.drain(4);
            assertEquals(8, gpu.writes.stream().map(w -> w[1]).distinct().count(),
                    "frame " + frame + " : les pages 4 à 7, sales depuis la frame 0, auraient dû partir à la frame 1");
        }
    }

    @Test
    @DisplayName("T-1421 : le contenu écrit au GPU est la page reçue, à la place que le pool donne, au-delà de la première page")
    void pagesBeyondFirst() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        int[] res10 = {10, 10, 10};
        byte[] bytes = plastic(0, 7, 0, res10, 1, 5);
        store.feed(bytes, 0, bytes.length, a -> 1);
        store.drain(256);
        DeformStore.Shown shown = store.shown(0, 7, 0, 1);
        assertNotNull(shown);
        assertArrayEquals(res10, shown.res());
        float[] plastic = store.plastic(0, 7, 0);
        assertEquals(3000, plastic.length);
        // Nœud 700, sur la troisième page : (700 + 5) % 100 - 50 = -45 pas ; z = -700 % 90 = -70.
        assertEquals(-45 * 0.01f, plastic[700 * 3], 1e-6f);
        assertEquals(-(700 % 90) * 0.01f, plastic[700 * 3 + 2], 1e-6f);
        int slot = shown.plasticBase() / DeformPage.PAGE_NODES;
        byte[] third = gpu.contents[0][slot + 2];
        assertNotNull(third, "la troisième page a été écrite");
        assertEquals((byte) ((700 + 5) % 100 - 50), third[(700 - 512) * 4]);
    }

    @Test
    @DisplayName("T-1422 : le changement de résolution se construit à côté, la vue ne disparaît jamais (T-852)")
    void promotionLeavesNoGap() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        byte[] first = plastic(2, 1, 0, RES_4, 1, 0);
        store.feed(first, 0, first.length, a -> 1);
        store.drain(256);
        assertArrayEquals(RES_4, store.shown(2, 1, 0, 1).res());

        // La vue passe à 6³ : trois pages arrivent par morceaux — la vue 4³ reste jusqu'à la dernière.
        int[] res10 = {10, 10, 10};
        byte[] wide = plastic(2, 1, 0, res10, 2, 3);
        int page = DeformPage.HEADER_BYTES + Layer.PLASTIC.pageBytes();
        for (int part = 0; part < 4; part++) {
            store.feed(wide, part * page, page, a -> 1);
            DeformStore.Shown shown = store.shown(2, 1, 0, 1);
            assertNotNull(shown, "jamais sans champ");
            assertArrayEquals(part < 3 ? RES_4 : res10, shown.res(), "page " + part);
        }
        assertEquals(1, store.counters().promotions());
        assertNull(store.shown(2, 1, 0, 0), "Q-0 : rien ne se montre");
        // L'ancienne vue a rendu sa place : une seule région tient le pool.
        store.drain(256);
        assertEquals(store.capacity(Layer.PLASTIC) - 4, store.freePages(Layer.PLASTIC), "seules les quatre pages de la vue 10³ sont tenues");
    }

    @Test
    @DisplayName("T-1422 : le pool plein ne loge pas la région, le compte le dit, les autres restent")
    void poolFull() {
        Recorder gpu = new Recorder();
        DeformStore store = new DeformStore(gpu, 2, new int[] {2, 2, 2});
        byte[] one = plastic(0, 1, 0, RES_4, 1, 0);
        byte[] two = plastic(0, 1, 1, RES_4, 1, 0);
        byte[] three = plastic(0, 1, 2, RES_4, 1, 0);
        store.feed(DeformTestPages.concat(one, two, three), 0, one.length * 3, a -> 3);
        assertEquals(1, store.counters().poolFull());
        assertNotNull(store.shown(0, 1, 0, 1));
        assertNotNull(store.shown(0, 1, 1, 1));
        assertNull(store.shown(0, 1, 2, 1), "pas de place : pas de champ montré");
        assertEquals(0, store.freePages(Layer.PLASTIC));
    }

    @Test
    @DisplayName("T-1422 : dix mille cycles de création et d'oubli ne fuient aucune place ni assembly")
    void noLeak() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        for (int cycle = 0; cycle < 10_000; cycle++) {
            byte[] bytes = plastic(cycle % 7, cycle + 1, cycle % 3, cycle % 2 == 0 ? RES_4 : RES_6, 1, cycle);
            store.feed(bytes, 0, bytes.length, a -> 3);
            store.drain(256);
            if (cycle % 5 == 0) {
                store.forget(cycle % 7);
            }
        }
        store.retainOnly(Set.of());
        assertEquals(0, store.assemblies());
        assertEquals(store.capacity(Layer.PLASTIC), store.freePages(Layer.PLASTIC), "toutes les places sont rendues");
    }

    /**
     * Ce qu'un long serveur fait aux pools : des engins qui naissent, se cabossent, changent de résolution avec la distance, parfois
     * avant que la nouvelle soit complète, perdent et retrouvent leurs couches fines avec le niveau, puis laissent leur index à un
     * autre. Un plafond serré ferait déborder le pool à la moindre place perdue.
     */
    @Test
    @DisplayName("T-903 : dix mille cycles de chocs, de changements de résolution et de niveau, sur les trois couches, ne fuient aucune page")
    void pagePoolsNeverLeak() {
        Recorder gpu = new Recorder();
        DeformStore store = new DeformStore(gpu, 4, new int[] {128, 128, 128});
        int[][] resolutions = {{10, 10, 10}, RES_6, {8, 8, 8}};
        for (int cycle = 0; cycle < 10_000; cycle++) {
            int assembly = cycle % 7;
            int visit = cycle / 7 % 3;
            int generation = cycle / 21 + 1;
            int region = visit % 2;
            int[] res = resolutions[visit];
            byte[] plastic = plastic(assembly, generation, region, res, cycle, cycle);
            // La troisième visite revient sur la région de la première, à une autre résolution ; une fois sur deux, elle n'arrive pas entière.
            boolean cut = visit == 2 && cycle % 2 == 0;
            store.feed(plastic, 0, cut ? DeformPage.HEADER_BYTES + Layer.PLASTIC.pageBytes() : plastic.length, a -> 2);
            byte[] elastic = DeformTestPages.elastic(assembly, generation, region, res, 0.01f, cycle, node -> new float[] {0.25f, 0.0f, 0.0f});
            store.feed(elastic, 0, elastic.length, a -> 2);
            byte[] residuals = DeformTestPages.residuals(assembly, generation, region, cycle % 5, res, 0.01f, cycle, new int[][] {{1, 2, 3, 4}}, 1);
            store.feed(residuals, 0, residuals.length, a -> 2);
            store.drain(3);
            if (cycle % 5 == 0) {
                store.forget((cycle + 3) % 7);
            }
            if (cycle % 50 == 0) {
                store.hold(cycle % 100 == 0 ? 1 : 4);
            }
        }
        assertTrue(store.counters().promotions() > 100, "la scène change bien de résolution : " + store.counters());
        assertEquals(0, store.counters().poolFull(), "aucun pool n'a débordé");
        store.hold(4);
        store.retainOnly(Set.of());
        assertEquals(0, store.assemblies());
        assertEquals(0, store.pending());
        assertEquals(0, store.drain(256));
        for (Layer layer : Layer.values()) {
            assertEquals(store.capacity(layer), store.freePages(layer), "toutes les places sont rendues : " + layer);
            assertEquals(gpu.capacity[layer.ordinal()], store.capacity(layer), "le GPU a la taille du pool : " + layer);
        }
    }

    @Test
    @DisplayName("T-1738 : le pool ne prête jamais une place déjà prise et compte toutes les autres, quel que soit l'ordre des retours")
    void aPlaceIsLentOnce() {
        java.util.Random random = new java.util.Random(1738);
        DeformStore.Slots slots = new DeformStore.Slots(16, 256);
        boolean[] taken = new boolean[256];
        java.util.List<int[]> lent = new java.util.ArrayList<>();
        for (int step = 0; step < 20_000; step++) {
            if (lent.isEmpty() || random.nextInt(5) < 3) {
                int pages = 1 + random.nextInt(16);
                int start = slots.allocate(pages);
                if (start < 0) {
                    int doubled = slots.doubled();
                    if (doubled > 0) {
                        slots.grow(doubled);
                    }
                } else {
                    for (int place = start; place < start + pages; place++) {
                        assertTrue(place < slots.capacity() && !taken[place], "la place " + place + " prêtée deux fois, au pas " + step);
                        taken[place] = true;
                    }
                    lent.add(new int[] {start, pages});
                }
            } else {
                int[] back = lent.remove(random.nextInt(lent.size()));
                java.util.Arrays.fill(taken, back[0], back[0] + back[1], false);
                slots.release(back[0], back[1]);
            }
            int used = lent.stream().mapToInt(run -> run[1]).sum();
            assertEquals(slots.capacity() - used, slots.freePages(), "les places libres, au pas " + step);
        }
        assertEquals(256, slots.capacity(), "la scène va jusqu'au plafond");
    }

    @Test
    @DisplayName("T-1423 : une génération d'assembly périmée, une région hors de l'asset, une assembly inconnue sont refusées")
    void staleAndUnknown() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        byte[] oldGen = plastic(5, 1, 0, RES_4, 1, 0);
        store.feed(oldGen, 0, oldGen.length, a -> 2);
        byte[] newGen = plastic(5, 2, 0, RES_4, 1, 9);
        store.feed(newGen, 0, newGen.length, a -> 2);
        assertNull(store.shown(5, 1, 0, 1), "l'index a été repris : l'ancienne génération n'a plus de champ");
        assertNotNull(store.shown(5, 2, 0, 1));

        long refused = store.counters().pagesRefused();
        byte[] outside = plastic(5, 2, 4, RES_4, 1, 0);
        store.feed(outside, 0, outside.length, a -> 2);
        byte[] unknown = plastic(9, 1, 0, RES_4, 1, 0);
        store.feed(unknown, 0, unknown.length, a -> -1);
        assertEquals(refused + 2, store.counters().pagesRefused());
        assertNull(store.shown(9, 1, 0, 1));
        assertFalse(store.hasField(9, 1));
        assertTrue(store.hasField(5, 2));
    }

    @Test
    @DisplayName("T-1423 : le demi-flottant du plateau se lit comme IEEE 754 binaire16, sous-normaux et infinis compris")
    void halfFloats() {
        assertEquals(0.0f, DeformStore.half(0x0000));
        assertEquals(1.0f, DeformStore.half(0x3C00));
        assertEquals(-2.0f, DeformStore.half(0xC000));
        assertEquals(0.5f, DeformStore.half(0x3800));
        assertEquals(65504.0f, DeformStore.half(0x7BFF));
        assertEquals((float) Math.pow(2, -14), DeformStore.half(0x0400), 0.0f, "le plus petit normal");
        assertEquals((float) Math.pow(2, -24), DeformStore.half(0x0001), 0.0f, "le plus petit sous-normal");
        assertEquals((float) (1023 * Math.pow(2, -24)), DeformStore.half(0x03FF), 0.0f);
        assertEquals(Float.POSITIVE_INFINITY, DeformStore.half(0x7C00));
        assertTrue(Float.isNaN(DeformStore.half(0x7E00)));
        for (int bits = 0; bits < 0x10000; bits++) {
            float value = DeformStore.half(bits);
            if (Float.isFinite(value)) {
                assertEquals((short) bits, DeformTestPages.toHalf(value), "aller-retour de " + Integer.toHexString(bits));
            }
        }
    }

    @Test
    @DisplayName("T-1423 : l'élastique ne se montre qu'à Q-2, les résidus à Q-3, et le natif zéro-remplit la queue des résidus")
    void layersByLevel() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        byte[] plastic = plastic(0, 1, 0, RES_4, 1, 0);
        byte[] elastic = DeformTestPages.elastic(0, 1, 0, RES_4, 0.01f, 1, node -> new float[] {0.25f, -0.5f, 0.125f});
        // Trois entrées annoncées par count, mais la troisième est nulle : un résidu qui vient de disparaître.
        byte[] residuals = DeformTestPages.residuals(0, 1, 0, 0, RES_4, 0.01f, 1,
                new int[][] {{4, 1, 2, 3}, {9, -1, 0, 5}, {12, 0, 0, 7}, {20, 0, 0, 0}}, 4);
        store.feed(DeformTestPages.concat(plastic, elastic, residuals), 0, plastic.length + elastic.length + residuals.length,
                a -> 1);
        store.drain(256);

        DeformStore.Shown q1 = store.shown(0, 1, 0, 1);
        assertFalse(q1.elastic());
        assertEquals(0, q1.residualCount());
        DeformStore.Shown q2 = store.shown(0, 1, 0, 2);
        assertTrue(q2.elastic());
        assertEquals(0, q2.residualCount(), "Q-2 : pas de résidus");
        DeformStore.Shown q3 = store.shown(0, 1, 0, 3);
        assertEquals(3, q3.residualCount(), "la suite s'arrête à la première entrée nulle, un déplacement sur z seul compte");
        assertArrayEquals(new int[] {4, 1, 2, 3}, store.residuals(0, 1, 0)[0]);
        assertArrayEquals(new int[] {9, -1, 0, 5}, store.residuals(0, 1, 0)[1]);
        assertArrayEquals(new int[] {12, 0, 0, 7}, store.residuals(0, 1, 0)[2]);
        float[] e = store.elastic(0, 1, 0);
        assertEquals(0.25f, e[0], 0.0f);
        assertEquals(-0.5f, e[1], 0.0f);
        assertEquals(0.125f, e[2], 0.0f);
    }

    /**
     * T-1622 : ce que le shader lit dans les tampons du GPU est ce que le CPU lit dans le miroir, nœud par nœud et résidu par
     * résidu.
     */
    private static void assertGpuReadsTheMirror(DeformStore store, Recorder gpu, int index, int region, String when) {
        DeformStore.Shown shown = store.shown(index, 1, region, 4);
        assertNotNull(shown, when);
        float[] plastic = store.plastic(index, 1, region);
        float[] elastic = store.elastic(index, 1, region);
        for (int node = 0; node < plastic.length / 3; node++) {
            for (int c = 0; c < 3; c++) {
                int texel = shown.plasticBase() + node;
                byte raw = gpu.contents[0][texel / DeformPage.PAGE_NODES][texel % DeformPage.PAGE_NODES * 4 + c];
                assertEquals(plastic[node * 3 + c], raw * shown.quantStep(), 0.0f, when + " : plastique du nœud " + node);
                if (shown.elastic()) {
                    texel = shown.elasticBase() + node;
                    byte[] page = gpu.contents[1][texel / DeformPage.PAGE_NODES];
                    int at = texel % DeformPage.PAGE_NODES * 8 + c * 2;
                    assertEquals(elastic[node * 3 + c], DeformStore.half((page[at] & 0xFF) | (page[at + 1] & 0xFF) << 8), 0.0f,
                            when + " : élastique du nœud " + node);
                }
            }
        }
        int[][] residuals = store.residuals(index, 1, region);
        assertEquals(residuals.length, shown.residualCount(), when);
        for (int rank = 0; rank < residuals.length; rank++) {
            int texel = shown.residualBase() + rank;
            byte[] page = gpu.contents[2][texel / DeformPage.PAGE_NODES];
            int at = texel % DeformPage.PAGE_NODES * 8;
            assertEquals(residuals[rank][0], page[at] & 0xFF, when + " : résidu " + rank);
            assertEquals(residuals[rank][3], page[at + 6], when + " : résidu " + rank);
        }
    }

    @Test
    @DisplayName("T-1635 : au-dessous de Q-2 l'élastique et les résidus rendent leur tampon, et y repartent du miroir à la remontée")
    void heldLayersGiveTheirMemoryBack() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        int[] res10 = {10, 10, 10};
        for (int assembly = 0; assembly < 6; assembly++) {
            feed(store, plastic(assembly, 1, 0, res10, 1, assembly));
            feed(store, elastic(assembly, 1, res10, 0.25f));
            feed(store, DeformTestPages.residuals(assembly, 1, 0, 0, res10, 0.01f, 1, new int[][] {{4, 1, 2, 3}, {9, -1, 0, 5}}, 2));
        }
        store.drain(256);
        int elastic = store.capacity(Layer.ELASTIC);
        assertTrue(elastic > 4, "le pool a grandi : " + elastic);
        long wanted = (long) (elastic - 4) * Layer.ELASTIC.pageBytes()
                + (long) (store.capacity(Layer.RESIDUAL) - 4) * Layer.RESIDUAL.pageBytes();
        assertEquals(wanted, store.reclaimable(1));
        assertEquals(0, store.reclaimable(3), "Q-3 lit les trois couches");

        store.hold(1);
        assertEquals(4, gpu.capacity[Layer.ELASTIC.ordinal()]);
        assertEquals(4, gpu.capacity[Layer.RESIDUAL.ordinal()]);
        assertEquals(0, store.reclaimable(1), "tout est rendu");
        for (int assembly = 0; assembly < 6; assembly++) {
            DeformStore.Shown shown = store.shown(assembly, 1, 0, 4);
            assertNotNull(shown, "la bosse reste (R-1231)");
            assertFalse(shown.elastic());
            assertEquals(0, shown.residualCount());
        }
        // Une page reçue pendant ce temps attend dans le miroir, sans place ni téléversement.
        feed(store, elastic(2, 1, res10, 0.5f));
        assertEquals(0, store.pending());
        assertEquals(4, gpu.capacity[Layer.ELASTIC.ordinal()]);

        store.hold(4);
        store.drain(256);
        for (int assembly = 0; assembly < 6; assembly++) {
            assertTrue(store.shown(assembly, 1, 0, 4).elastic());
            assertEquals(2, store.shown(assembly, 1, 0, 4).residualCount());
            assertGpuReadsTheMirror(store, gpu, assembly, 0, "assembly " + assembly + " remontée");
        }
        assertEquals(0.5f, store.elastic(2, 1, 0)[0], 0.0f);
    }

    private static void feed(DeformStore store, byte[] pages) {
        assertTrue(store.feed(pages, 0, pages.length, a -> 1));
    }

    private static byte[] elastic(int assembly, int generation, int[] res, float value) {
        return DeformTestPages.elastic(assembly, generation, 0, res, 0.01f, 1, node -> new float[] {value, -value, 0.125f});
    }

    private static byte[] flat(int assembly, int region, int[] res) {
        return DeformTestPages.plastic(assembly, 1, region, res, 0.01f, 2, node -> new int[3]);
    }

    private static byte[] still(int assembly, int[] res) {
        return DeformTestPages.elastic(assembly, 1, 0, res, 0.01f, 2, node -> new float[3]);
    }

    @Test
    @DisplayName("T-1740 : l'élastique revenu à zéro ne se lit plus et rend ses places ; un rebond neuf les reprend")
    void elasticAtRestIsNotRead() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        int[] res10 = {10, 10, 10};
        int elasticPage = DeformPage.HEADER_BYTES + Layer.ELASTIC.pageBytes();
        feed(store, plastic(0, 1, 0, res10, 1, 5));
        feed(store, elastic(0, 1, res10, 0.25f));
        store.drain(256);
        assertTrue(store.shown(0, 1, 0, 2).elastic());

        // Une page revenue sur quatre : la couche se lit encore, et le GPU lit des zéros là où elle est revenue.
        byte[] still = still(0, res10);
        assertTrue(store.feed(still, 0, elasticPage, a -> 1));
        store.drain(256);
        assertTrue(store.shown(0, 1, 0, 2).elastic());
        assertGpuReadsTheMirror(store, gpu, 0, 0, "une page revenue");

        long before = store.recordsVersion(0);
        assertTrue(store.feed(still, elasticPage, still.length - elasticPage, a -> 1));
        assertFalse(store.shown(0, 1, 0, 4).elastic(), "huit lectures de moins par sommet");
        assertNull(store.elastic(0, 1, 0));
        assertTrue(store.recordsVersion(0) != before, "l'enregistrement de la région est à refaire");
        assertEquals(store.capacity(Layer.ELASTIC), store.freePages(Layer.ELASTIC));
        assertEquals(0, store.drain(256), "des zéros que rien ne lit ne partent pas");
        assertGpuReadsTheMirror(store, gpu, 0, 0, "élastique au repos");

        feed(store, elastic(0, 1, res10, 0.5f));
        store.drain(256);
        assertTrue(store.shown(0, 1, 0, 2).elastic());
        assertGpuReadsTheMirror(store, gpu, 0, 0, "rebond neuf");

        // Le retour reçu pendant que le niveau n'a pas l'élastique : à la remontée, le vieux rebond ne revient pas.
        store.hold(1);
        feed(store, still);
        store.hold(4);
        assertFalse(store.shown(0, 1, 0, 4).elastic());
    }

    @Test
    @DisplayName("T-1741, INV-16 : réparée, une région n'a plus de champ au rendu ni l'assembly de variante déformée ; un choc neuf les rend")
    void repairedCostsNothing() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        feed(store, flat(0, 0, RES_4));
        assertEquals(0, store.assemblies(), "des zéros pour une assembly sans champ : rien à tenir");
        assertEquals(0, gpu.clears, "ni place prise un instant");

        byte[] dents = DeformTestPages.concat(plastic(0, 1, 0, RES_4, 1, 0), plastic(0, 1, 1, RES_6, 1, 0));
        byte[] residuals = DeformTestPages.residuals(0, 1, 0, 0, RES_4, 0.01f, 1, new int[][] {{4, 1, 2, 3}}, 1);
        store.feed(dents, 0, dents.length, a -> 2);
        store.feed(residuals, 0, residuals.length, a -> 2);
        store.drain(256);
        store.feed(flat(0, 0, RES_4), 0, flat(0, 0, RES_4).length, a -> 2);
        assertNotNull(store.shown(0, 1, 0, 3), "il reste un résidu à montrer");
        byte[] none = DeformTestPages.residuals(0, 1, 0, 0, RES_4, 0.01f, 2, new int[][] {}, 1);
        store.feed(none, 0, none.length, a -> 2);
        assertNull(store.shown(0, 1, 0, 3));
        assertNotNull(store.shown(0, 1, 1, 3), "l'autre région garde sa bosse");
        assertTrue(store.hasField(0, 1));

        store.feed(flat(0, 1, RES_6), 0, flat(0, 1, RES_6).length, a -> 2);
        assertFalse(store.hasField(0, 1));
        assertEquals(0, store.assemblies());
        for (Layer layer : Layer.values()) {
            assertEquals(store.capacity(layer), store.freePages(layer), layer + " : toutes les places sont rendues");
        }

        feed(store, plastic(0, 1, 0, RES_4, 3, 7));
        store.drain(256);
        assertTrue(store.hasField(0, 1));
        assertGpuReadsTheMirror(store, gpu, 0, 0, "choc neuf");
        // Réparée pendant que la vue change de résolution : la nouvelle, toute à zéro, la remplace puis s'en va.
        feed(store, flat(0, 0, RES_6));
        assertFalse(store.hasField(0, 1));
    }

    @Test
    @DisplayName("T-1741 : une tôle qui ne fait que fléchir se montre, son plastique à zéro, puis ne coûte plus rien")
    void bendingAloneIsShown() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        int[] res10 = {10, 10, 10};
        feed(store, DeformTestPages.concat(flat(0, 0, res10), elastic(0, 1, res10, 0.25f)));
        store.drain(256);
        assertTrue(store.shown(0, 1, 0, 2).elastic());
        assertGpuReadsTheMirror(store, gpu, 0, 0, "flexion seule");
        feed(store, still(0, res10));
        assertFalse(store.hasField(0, 1));
        assertEquals(store.capacity(Layer.PLASTIC), store.freePages(Layer.PLASTIC));
    }

    @Test
    @DisplayName("T-1622 : une page que le natif n'envoie pas est nulle au GPU comme au CPU, en mémoire neuve, reprise ou remplacée")
    void pagesNeverReceivedAreZero() {
        Recorder gpu = new Recorder();
        DeformStore store = store(gpu);
        int[] res10 = {10, 10, 10};
        int plasticPage = DeformPage.HEADER_BYTES + Layer.PLASTIC.pageBytes();
        int elasticPage = DeformPage.HEADER_BYTES + Layer.ELASTIC.pageBytes();
        byte[] plastic = plastic(0, 1, 0, res10, 1, 5);
        byte[] elastic = DeformTestPages.elastic(0, 1, 0, res10, 0.01f, 1, node -> new float[] {0.25f, -0.5f, 0.125f});
        // Un choc sur le nez : une page sur quatre, de chaque couche (R-1293).
        store.feed(plastic, plasticPage, plasticPage, a -> 1);
        store.feed(elastic, 2 * elasticPage, elasticPage, a -> 1);
        byte[] residuals = DeformTestPages.residuals(0, 1, 0, 0, res10, 0.01f, 1, new int[][] {{4, 1, 2, 3}, {9, -1, 0, 5}}, 2);
        store.feed(residuals, 0, residuals.length, a -> 1);
        store.drain(256);
        assertGpuReadsTheMirror(store, gpu, 0, 0, "mémoire neuve");

        // Un backend remplacé (R-752) repart d'une mémoire neuve lui aussi.
        Recorder next = new Recorder();
        store.attach(next);
        store.drain(256);
        assertGpuReadsTheMirror(store, next, 0, 0, "GPU remplacé");

        // Une place reprise garde ce que l'ancien champ y a laissé : tout le champ d'une assembly, puis une page d'une autre.
        store.feed(plastic, 0, plastic.length, a -> 1);
        store.feed(elastic, 0, elastic.length, a -> 1);
        store.drain(256);
        store.forget(0);
        byte[] other = plastic(1, 1, 0, res10, 1, 17);
        byte[] otherElastic = DeformTestPages.elastic(1, 1, 0, res10, 0.01f, 1, node -> new float[] {0.5f, 0.0f, -1.0f});
        store.feed(other, 0, plasticPage, a -> 1);
        store.feed(otherElastic, 0, elasticPage, a -> 1);
        store.drain(256);
        assertGpuReadsTheMirror(store, next, 1, 0, "place reprise");
    }
}
