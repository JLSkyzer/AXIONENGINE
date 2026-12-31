package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.render.GpuDegradation.Level;
import dev.axion.render.GpuDegradation.Transition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-484 — budget GPU dépassé : dégradation par paliers, journalisée (R-750, §19.12, R-1880). */
class GpuDegradationTest {

    private static final long BUDGET = 1_000;
    private static final long SECONDE = 1_000_000_000L;

    /** Une frame qui tient le budget sans rien décharger. */
    private static MeshCache.Residency tenue() {
        return new MeshCache.Residency(800, 0, false);
    }

    @Test
    @DisplayName("T-484 : sans dépassement, le palier reste nominal et rien ne se dit")
    void sansDepassementRienNeChange() {
        GpuDegradation gpu = new GpuDegradation(BUDGET);
        for (int i = 0; i < 100; i++) {
            assertNull(gpu.observe(tenue(), 0, i * SECONDE));
        }
        assertEquals(Level.NOMINAL, gpu.level());
    }

    @Test
    @DisplayName("T-484 : un dépassement résorbé par déchargement fait descendre au palier 1, cause dite")
    void premierPalier() {
        GpuDegradation gpu = new GpuDegradation(BUDGET);
        Transition descente = gpu.observe(new MeshCache.Residency(900, 2, true), 0, 0);
        assertEquals(Level.NOMINAL, descente.from());
        assertEquals(Level.UNLOADING, descente.to());
        assertTrue(descente.degrades());
        String journal = descente.describe();
        assertTrue(journal.contains("900") && journal.contains("1000") && journal.contains("2 asset(s)"),
                journal);
        // Un nouveau déchargement au même palier ne se redit pas : pas de journal à chaque frame.
        assertNull(gpu.observe(new MeshCache.Residency(950, 1, true), 0, SECONDE));
        assertEquals(Level.UNLOADING, gpu.level());
    }

    @Test
    @DisplayName("T-484 : des assets visibles laissent le budget dépassé — LOD forcé, palier par palier, 10 s entre deux")
    void lodForce() {
        GpuDegradation gpu = new GpuDegradation(BUDGET);
        MeshCache.Residency depasse = new MeshCache.Residency(1_500, 0, true);
        Transition premier = gpu.observe(depasse, 0, 0);
        assertEquals(Level.FORCED_LOD_1, premier.to(), "le levier suivant, aussitôt");
        assertEquals(1, gpu.level().lodBias());
        assertEquals(1, gpu.level().mipSkip());
        assertTrue(premier.describe().contains("LOD forcé de 1") && premier.describe().contains("1 mip"),
                premier.describe());
        assertNull(gpu.observe(depasse, 0, 9 * SECONDE), "les textures se rechargent : on attend 10 s");
        Transition second = gpu.observe(depasse, 0, 10 * SECONDE);
        assertEquals(Level.FORCED_LOD_2, second.to());
        assertEquals(2, gpu.level().mipSkip());
        Transition dernier = gpu.observe(depasse, 0, 20 * SECONDE);
        assertEquals(Level.UNRESOLVED, dernier.to());
        assertTrue(dernier.describe().contains("plus aucun levier"), dernier.describe());
        assertEquals(2, gpu.level().lodBias(), "le palier non résolu garde le LOD forcé");
        assertNull(gpu.observe(depasse, 0, 40 * SECONDE), "dit une fois");
    }

    @Test
    @DisplayName("T-1635 : après le LOD forcé, la déformation descend à Q-1 si elle rend de la mémoire, et remonte la première")
    void laDeformationRendSaMemoire() {
        GpuDegradation gpu = new GpuDegradation(BUDGET);
        MeshCache.Residency depasse = new MeshCache.Residency(1_500, 0, true);
        gpu.observe(depasse, 300, 0);
        gpu.observe(depasse, 300, 10 * SECONDE);
        assertEquals(Level.FORCED_LOD_2, gpu.level());
        assertFalse(gpu.squeezesDeformation());

        Transition levier = gpu.observe(depasse, 300, 20 * SECONDE);
        assertEquals(Level.DEFORMATION, levier.to());
        assertTrue(gpu.squeezesDeformation());
        assertEquals(2, gpu.level().lodBias(), "le LOD forcé reste");
        assertTrue(levier.describe().contains("déformation tenue à Q-1"), levier.describe());

        assertEquals(Level.UNRESOLVED, gpu.observe(depasse, 0, 30 * SECONDE).to(), "elle n'a plus rien à rendre");
        assertTrue(gpu.squeezesDeformation(), "et reste tenue");

        assertNull(gpu.observe(tenue(), 0, 31 * SECONDE));
        assertEquals(Level.DEFORMATION, gpu.observe(tenue(), 0, 61 * SECONDE).to());
        assertTrue(gpu.squeezesDeformation());
        assertEquals(Level.FORCED_LOD_2, gpu.observe(tenue(), 0, 71 * SECONDE).to());
        assertFalse(gpu.squeezesDeformation(), "rendue");
    }

    @Test
    @DisplayName("T-1635 : une déformation qui n'a rien à rendre se passe, à la descente comme à la remontée")
    void sansRienARendreLePalierSePasse() {
        GpuDegradation gpu = new GpuDegradation(BUDGET);
        MeshCache.Residency depasse = new MeshCache.Residency(1_500, 0, true);
        gpu.observe(depasse, 0, 0);
        gpu.observe(depasse, 0, 10 * SECONDE);
        assertEquals(Level.UNRESOLVED, gpu.observe(depasse, 0, 20 * SECONDE).to());
        assertFalse(gpu.squeezesDeformation());
        assertNull(gpu.observe(tenue(), 0, 21 * SECONDE));
        assertEquals(Level.FORCED_LOD_2, gpu.observe(tenue(), 0, 51 * SECONDE).to());
    }

    @Test
    @DisplayName("T-484 : un dépassement résorbé par déchargement ne force pas le LOD")
    void dechargementSansLodForce() {
        GpuDegradation gpu = new GpuDegradation(BUDGET);
        assertEquals(Level.UNLOADING, gpu.observe(new MeshCache.Residency(900, 2, true), 0, 0).to());
        assertEquals(0, gpu.level().lodBias());
        assertEquals(0, gpu.level().mipSkip());
    }

    @Test
    @DisplayName("T-484 : la remontée attend 30 s sous le seuil, un palier à la fois, 10 s au moins entre deux (SM-02)")
    void remonteeAvecHysteresis() {
        GpuDegradation gpu = new GpuDegradation(BUDGET);
        gpu.observe(new MeshCache.Residency(1_500, 0, true), 0, 0);
        assertEquals(Level.FORCED_LOD_1, gpu.level());

        long calme = SECONDE;
        assertNull(gpu.observe(tenue(), 0, calme), "début du calme");
        assertNull(gpu.observe(tenue(), 0, calme + 29 * SECONDE), "29 s : trop tôt");
        Transition premiere = gpu.observe(tenue(), 0, calme + 30 * SECONDE);
        assertEquals(Level.FORCED_LOD_1, premiere.from());
        assertEquals(Level.UNLOADING, premiere.to(), "un seul palier à la fois");
        assertEquals(0, gpu.level().mipSkip(), "les textures retrouvent leurs mips");
        assertNull(gpu.observe(tenue(), 0, calme + 35 * SECONDE), "moins de 10 s après la précédente");
        Transition seconde = gpu.observe(tenue(), 0, calme + 40 * SECONDE);
        assertEquals(Level.NOMINAL, seconde.to());
        assertNull(gpu.observe(tenue(), 0, calme + 60 * SECONDE), "au nominal, plus rien à remonter");
    }

    @Test
    @DisplayName("T-484 : un dépassement pendant le calme le remet à zéro")
    void unDepassementRemetLeCalmeAZero() {
        GpuDegradation gpu = new GpuDegradation(BUDGET);
        gpu.observe(new MeshCache.Residency(900, 1, true), 0, 0);
        gpu.observe(tenue(), 0, SECONDE);
        gpu.observe(new MeshCache.Residency(950, 1, true), 0, 25 * SECONDE);
        assertNull(gpu.observe(tenue(), 0, 26 * SECONDE));
        assertNull(gpu.observe(tenue(), 0, 50 * SECONDE), "24 s de calme depuis le dépassement");
        assertEquals(Level.NOMINAL, gpu.observe(tenue(), 0, 56 * SECONDE).to());
    }
}
