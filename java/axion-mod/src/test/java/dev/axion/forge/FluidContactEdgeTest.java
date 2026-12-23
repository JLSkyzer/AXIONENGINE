package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.axion.api.assembly.FluidContact;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-213 tranche 6, CAP-84 : un contact avec un fluide se dit au passage de la part immergée par 0, jamais à l'état. */
class FluidContactEdgeTest {

    @Test
    @DisplayName("T-1022 : 0 → plus de 0 entre, plus de 0 → 0 sort, le reste ne dit rien")
    void lesPassagesParZero() {
        assertEquals(FluidContact.Kind.ENTERED, AssemblyEvents.fluidEdge(0f, 0.01f));
        assertEquals(FluidContact.Kind.ENTERED, AssemblyEvents.fluidEdge(0f, 1f));
        assertEquals(FluidContact.Kind.LEFT, AssemblyEvents.fluidEdge(0.3f, 0f));
        assertEquals(FluidContact.Kind.LEFT, AssemblyEvents.fluidEdge(1f, 0f));
        assertNull(AssemblyEvents.fluidEdge(0f, 0f), "à sec, rien");
        assertNull(AssemblyEvents.fluidEdge(0.4f, 0.9f), "qui flotte ou coule, rien : le contact dure");
        assertNull(AssemblyEvents.fluidEdge(0.9f, 0.4f), "qui émerge sans sortir, rien");
    }

    @Test
    @DisplayName("T-1022 : une part inconnue (NaN) compte pour 0")
    void lInconnuCompteZero() {
        assertEquals(FluidContact.Kind.ENTERED, AssemblyEvents.fluidEdge(Float.NaN, 0.2f));
        assertEquals(FluidContact.Kind.LEFT, AssemblyEvents.fluidEdge(0.2f, Float.NaN));
        assertNull(AssemblyEvents.fluidEdge(Float.NaN, Float.NaN));
    }
}
