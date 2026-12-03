package com.example.addon;

import dev.axion.api.AxionApi;
import dev.axion.api.content.ContentRegistrar;
import dev.axion.api.content.DefinitionSection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * This mod's own sections in definitions: how many slots an assembly holds, at the root of its definition or on one of
 * its parts. AXION loads the definition only if this mod admits the sections. The addon guide quotes it.
 */
public final class ExampleSections {

    private ExampleSections() {}

    // --8<-- [start:register]
    /** Registers the validator of every {@code custom.example_addon} section. */
    public static void register(ContentRegistrar registrar) {
        registrar.registerDefinitionSection(ExampleSections::refusal);
    }
    // --8<-- [end:register]

    // --8<-- [start:validate]
    /** Admits {@code {"slots": n}}, n a whole number from 1 to 27; everything else refuses the definition. */
    static Optional<String> refusal(DefinitionSection section) {
        if (section.key().equals(ExampleAddon.MOD_ID) && section.value() instanceof Map<?, ?> map
                && map.keySet().equals(Set.of("slots")) && map.get("slots") instanceof Double slots
                && slots == Math.rint(slots) && slots >= 1 && slots <= 27) {
            return Optional.empty();
        }
        return Optional.of("expected \"" + ExampleAddon.MOD_ID + "\": {\"slots\": n}, n from 1 to 27");
    }
    // --8<-- [end:validate]

    // --8<-- [start:read]
    /** {@return the slots of a loaded definition: its own, plus its parts'} */
    public static int slots(String definitionId) {
        return AxionApi.get().content().sections(definitionId, ExampleAddon.MOD_ID).stream()
                .mapToInt(section -> ((Double) ((Map<?, ?>) section.value()).get("slots")).intValue())
                .sum();
    }
    // --8<-- [end:read]
}
