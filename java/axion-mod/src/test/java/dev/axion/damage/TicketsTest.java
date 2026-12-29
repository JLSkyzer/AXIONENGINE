package dev.axion.damage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.damage.DamageOutcome;
import dev.axion.api.damage.PartHit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1506 : le résultat complet d'un impact, que le mod d'armes lit (ADR-243 D5). */
class TicketsTest {

    private static final AABB BOITE = new AABB(0, 0, 0, 4, 2, 2);
    private static final Vec3 DESSUS = new Vec3(0, 1, 0);

    @Test
    @DisplayName("T-1506 : sans rapport de part, l'impact a manqué : toute l'énergie reste")
    void rienNeEstTouche() {
        DamageOutcome out = Tickets.outcome(800f, List.of(), rang -> "?", new Vec3(2, 2, 1), DESSUS, BOITE, Optional.empty(),
                false);
        assertEquals(DamageOutcome.Status.MISSED, out.status());
        assertEquals(800f, out.energyIn());
        assertEquals(0f, out.energyAbsorbed());
        assertEquals(800f, out.energyRemaining());
        assertFalse(out.through());
        assertTrue(out.exitPoint().isEmpty());
        assertTrue(out.parts().isEmpty());
    }

    @Test
    @DisplayName("T-1506 : l'absorbé est la somme des parts, borné par l'entrée ; le reste en est la différence")
    void l_absorbe() {
        List<Tickets.Part> reports = List.of(new Tickets.Part(0, 0, 1, 0.8f, 300f), new Tickets.Part(2, 1, 2, 0.4f, 200f));
        DamageOutcome out = Tickets.outcome(1000f, reports, rang -> "part" + rang, new Vec3(2, 2, 1), DESSUS, BOITE,
                Optional.empty(), false);
        assertEquals(DamageOutcome.Status.APPLIED, out.status());
        assertEquals(500f, out.energyAbsorbed());
        assertEquals(500f, out.energyRemaining());
        assertFalse(out.through(), "aucune part détruite : le coup n'a pas traversé");
        assertEquals(List.of("part0", "part2"), out.parts().stream().map(PartHit::part).toList());
        assertTrue(out.exitPoint().isEmpty());
        // Un absorbé plus grand que l'entrée (arrondis, énergie propagée) ne rend jamais de reste négatif.
        DamageOutcome trop = Tickets.outcome(100f, reports, rang -> "p", new Vec3(2, 2, 1), DESSUS, BOITE, Optional.empty(),
                false);
        assertEquals(100f, trop.energyAbsorbed());
        assertEquals(0f, trop.energyRemaining());
    }

    @Test
    @DisplayName("T-1506 : une part détruite fait dire « traversé » et donne le point de sortie, de l'autre côté de la boîte")
    void traversee() {
        List<Tickets.Part> reports = List.of(new Tickets.Part(1, 2, PartHit.DESTROYED, 0f, 900f));
        // Entrée par le dessus (y = 2) : le rayon descend et ressort sous la boîte (y = 0), à la même abscisse.
        DamageOutcome out = Tickets.outcome(1000f, reports, rang -> "toit", new Vec3(2, 2, 1), DESSUS, BOITE,
                Optional.empty(), false);
        assertTrue(out.through());
        Vec3 sortie = out.exitPoint().orElseThrow();
        assertEquals(2.0, sortie.x, 1e-9);
        assertEquals(0.0, sortie.y, 1e-9);
        assertEquals(1.0, sortie.z, 1e-9);
    }

    @Test
    @DisplayName("T-1506 : sans normale, ou hors de la boîte, il n'y a pas de point de sortie")
    void pasDeSortie() {
        assertTrue(Tickets.exit(new Vec3(2, 2, 1), Vec3.ZERO, BOITE).isEmpty());
        assertTrue(Tickets.exit(new Vec3(20, 2, 1), DESSUS, BOITE).isEmpty(), "le rayon passe à côté");
        Vec3 lateral = Tickets.exit(new Vec3(4, 1, 1), new Vec3(1, 0, 0), BOITE).orElseThrow();
        assertEquals(0.0, lateral.x, 1e-9, "entré par la face est, ressorti par la face ouest");
    }

    @Test
    @DisplayName("T-1506 : l'auteur et la fusion passent tels quels dans le résultat")
    void auteurEtFusion() {
        UUID auteur = new UUID(1, 2);
        DamageOutcome out = Tickets.outcome(10f, List.of(new Tickets.Part(0, 0, 1, 1f, 10f)), rang -> "p", Vec3.ZERO, DESSUS,
                BOITE, Optional.of(auteur), true);
        assertEquals(Optional.of(auteur), out.author());
        assertTrue(out.merged());
    }

    @Test
    @DisplayName("T-1506 : un ticket se résout une fois, appelle ce qui attend, et celui qui arrive après")
    void leTicket() {
        Tickets.Ticket ticket = new Tickets.Ticket();
        assertFalse(ticket.isDone());
        assertTrue(ticket.outcome().isEmpty());
        List<DamageOutcome> vus = new ArrayList<>();
        List<RuntimeException> fautes = new ArrayList<>();
        ticket.whenDone(vus::add).whenDone(out -> {
            throw new IllegalStateException("faute d'un mod");
        }).whenDone(vus::add);
        DamageOutcome premier = Tickets.empty(DamageOutcome.Status.APPLIED, 5f, Optional.empty());
        ticket.resolve(premier, fautes::add);
        assertEquals(List.of(premier, premier), vus, "la faute d'une action n'empêche pas les autres");
        assertEquals(1, fautes.size());
        ticket.resolve(Tickets.empty(DamageOutcome.Status.LOST, 9f, Optional.empty()), fautes::add);
        assertEquals(premier, ticket.outcome().orElseThrow(), "une seule résolution");
        ticket.whenDone(vus::add);
        assertEquals(3, vus.size(), "un ticket résolu appelle aussitôt");
    }
}
