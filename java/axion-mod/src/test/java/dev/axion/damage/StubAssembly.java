package dev.axion.damage;

import dev.axion.api.assembly.AnimationControl;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.CustomData;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.assembly.Transform;
import dev.axion.api.assembly.Variables;
import dev.axion.api.content.DefinitionRef;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.world.entity.Entity;

/**
 * Une assembly pour les essais qui n'en lisent rien : elle ne rend que son identifiant. Un {@code Proxy} ne convient pas : il charge
 * {@code Entity}, qui demande un Minecraft amorcé.
 */
public final class StubAssembly implements Assembly {

    private final UUID id = UUID.randomUUID();

    @Override
    public UUID id() {
        return id;
    }

    @Override
    public DefinitionRef definition() {
        return null;
    }

    @Override
    public Entity entity() {
        return null;
    }

    @Override
    public Transform transform() {
        return null;
    }

    @Override
    public AnimationControl animation() {
        return null;
    }

    @Override
    public CustomData customData() {
        return null;
    }

    @Override
    public Variables variables() {
        return null;
    }

    @Override
    public Parameters parameters() {
        return null;
    }

    @Override
    public Optional<dev.axion.api.vehicle.VehicleControl> vehicle() {
        return Optional.empty();
    }

    @Override
    public dev.axion.api.attach.Attachments attachments() {
        return null;
    }

    @Override
    public boolean isValid() {
        return true;
    }

    @Override
    public void remove() {}
}
