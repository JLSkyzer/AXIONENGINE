package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.assembly.Parameters;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-229, CAP-102 : {@code energy.stores[].feed} — ce qui se lit, ce qui se refuse, le débit d'instance qui suit son nom, et
 * ce qui coule entre deux extrémités attachées.
 */
class EnergyFeedsTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/reservoir.glb")::contains);
    private static final ToDoubleFunction<String> FICHE = name -> Double.NaN;

    private static JsonObject reservoir() {
        return JsonParser.parseString("""
                {
                  "schema": 18,
                  "asset": "mymod:models/reservoir.glb",
                  "kind": "vehicle",
                  "physics": { "mass": 60.0, "collides_with": ["world"] },
                  "sockets": [ { "name": "pylone", "accepts": ["rigid"] }, { "name": "autre", "accepts": ["rigid"] } ],
                  "energy": { "stores": [
                    { "name": "appoint", "carrier": "axion:kerosene", "capacity": 600, "unit_mass": 0.8,
                      "feed": { "socket": "pylone", "rate": 3.5 } },
                    { "name": "reste", "capacity": 5 } ] }
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/reservoir.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static JsonObject feed(JsonObject root) {
        return root.getAsJsonObject("energy").getAsJsonArray("stores").get(0).getAsJsonObject().getAsJsonObject("feed");
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = reservoir();
        mutation.accept(root);
        return assertThrows(DefinitionException.class, () -> read(root)).path();
    }

    private static EnergyFeeds.End bout(String socket, ToDoubleFunction<String> parameters, EnergySpec.Store... stores) {
        return new EnergyFeeds.End(new EnergySpec(List.of(stores), -1, -1), socket, parameters);
    }

    private static EnergySpec.Store reserve(String name, String carrier, float limit) {
        return new EnergySpec.Store(name, carrier, 100f, 0f, limit);
    }

    private static EnergySpec.Store versee(String name, String carrier, String socket, float rate) {
        return new EnergySpec.Store(name, carrier, 100f, 0f, 0f, new EnergyFeeds.Feed(socket, rate));
    }

    @Test
    @DisplayName("ADR-229 : une réserve dit par quel socket elle se vide, et à quel débit ; sans feed, elle garde tout")
    void seLit() throws DefinitionException {
        EnergySpec energy = EnergySpec.of(read(reservoir()).root());
        assertEquals(new EnergyFeeds.Feed("pylone", 3.5f), energy.stores().get(0).feed());
        assertNull(energy.stores().get(1).feed());
        assertTrue(EnergyFeeds.feeds(energy, "pylone"));
        assertFalse(EnergyFeeds.feeds(energy, "autre"));
    }

    @Test
    @DisplayName("ADR-229 : refus nommés — un socket inconnu, un débit nul, négatif ou démesuré, un champ manquant, le"
            + " schéma 17")
    void refus() {
        assertEquals("$.energy.stores[0].feed.socket", refus(root -> feed(root).addProperty("socket", "pylonne")));
        assertEquals("$.energy.stores[0].feed.rate", refus(root -> feed(root).addProperty("rate", 0)));
        assertEquals("$.energy.stores[0].feed.rate", refus(root -> feed(root).addProperty("rate", -1)));
        assertEquals("$.energy.stores[0].feed.rate", refus(root -> feed(root).addProperty("rate", 1.0e6)));
        assertEquals("$.energy.stores[0].feed.rate", refus(root -> feed(root).remove("rate")));
        assertEquals("$.energy.stores[0].feed.socket", refus(root -> feed(root).remove("socket")));
        assertEquals("$.energy.stores[0].feed", refus(root -> root.addProperty("schema", 17)));
    }

    @Test
    @DisplayName("ADR-229 : le débit est un paramètre d'instance, de 0 (robinet fermé) à 10⁵, qui suit le nom de sa réserve")
    void parametre() throws DefinitionException {
        Tuning tuning = Tuning.of("mymod:reservoir", read(reservoir()).root(), VehicleExtensions.current());
        Tuning.Parameter debit = tuning.parameters().get(tuning.indexOf(Parameters.storeFeed("appoint")));
        assertEquals(3.5, debit.base());
        assertTrue(debit.limit().contains(0.0));
        assertTrue(debit.limit().contains(EnergyFeeds.MAX_RATE));
        assertFalse(debit.limit().contains(-0.1));
        assertEquals(-1, tuning.indexOf(Parameters.storeFeed("reste")), "une réserve qui garde tout n'a pas de débit");
        Revisions revisions = Revisions.of(JsonParser.parseString("{\"schema\": 18, \"revision\": 2, \"migrations\":"
                + " [{\"from\": 1, \"rename\": {\"stores\": {\"appoint\": \"largable\"}}}]}").getAsJsonObject());
        assertEquals("energy.largable.feed", revisions.migrations().get(0).of("parameters").get("energy.appoint.feed"));
    }

    @Test
    @DisplayName("ADR-229 : ce qui coule — les réserves qui acceptent ce type, dans les deux sens, à leur limite")
    void entreDeuxExtremites() {
        EnergyFeeds.End cuve = bout("pylone", FICHE, versee("appoint", "axion:kerosene", "pylone", 3.5f));
        EnergyFeeds.End porteur = bout("aile", FICHE, reserve("eau", "axion:water", 0f),
                reserve("principal", "axion:kerosene", 2f), reserve("tout", null, 0f));
        EnergyFeeds.Wire wire = EnergyFeeds.between(cuve, porteur);
        assertEquals(List.of(new EnergyFeeds.Flow(0, 0, 0b110, 3.5f)), wire.flows(), "ni l'eau");
        assertEquals(List.of(0f), wire.limitsA());
        assertEquals(List.of(0f, 2f, 0f), wire.limitsB());
        assertEquals(List.of(new EnergyFeeds.Flow(1, 0, 0b110, 3.5f)), EnergyFeeds.between(porteur, cuve).flows(),
                "l'extrémité b donne aussi");
        // Un autre socket, un type que personne n'accepte, aucune réserve en face : rien.
        assertEquals(EnergyFeeds.Wire.NONE, EnergyFeeds.between(
                bout("autre", FICHE, versee("appoint", "axion:kerosene", "pylone", 3.5f)), porteur));
        assertEquals(EnergyFeeds.Wire.NONE, EnergyFeeds.between(cuve,
                bout("aile", FICHE, reserve("eau", "axion:water", 0f))));
        assertEquals(EnergyFeeds.Wire.NONE, EnergyFeeds.between(cuve, bout("aile", FICHE)));
        // Sans type, elle ne va que dans une réserve sans type : la règle d'un plein.
        assertEquals(0b100, EnergyFeeds.between(bout("pylone", FICHE, versee("appoint", null, "pylone", 1f)), porteur)
                .flows().get(0).targets());
    }

    @Test
    @DisplayName("ADR-229 : le débit effectif est celui du paramètre ; à 0, rien ne coule")
    void debitEffectif() {
        EnergyFeeds.End porteur = bout("aile", FICHE, reserve("principal", "axion:kerosene", 0f));
        Map<Double, Integer> attendus = Map.of(0.0, 0, 1.25, 1);
        attendus.forEach((debit, nombre) -> {
            EnergyFeeds.Wire wire = EnergyFeeds.between(bout("pylone",
                    name -> name.equals("energy.appoint.feed") ? debit : Double.NaN,
                    versee("appoint", "axion:kerosene", "pylone", 3.5f)), porteur);
            assertEquals(nombre, wire.flows().size());
            wire.flows().forEach(flow -> assertEquals(debit.floatValue(), flow.rate()));
        });
    }
}
