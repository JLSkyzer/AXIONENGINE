package dev.axion.forge;

import dev.axion.api.damage.DeformationView;
import dev.axion.api.damage.RegionView;
import dev.axion.bridge.NativeBridge;
import dev.axion.damage.SheetReading;
import dev.axion.definition.Damage;
import dev.axion.definition.Definition;
import dev.axion.forge.net.AxionNetwork;
import dev.axion.lifecycle.AxionRuntime;
import java.util.List;
import java.util.Objects;

/** La tôle d'une assembly vue de l'API (ADR-243 D16) : l'instantané pris à sa création, et l'entité pour ce qui agit. */
final class ForgeDeformationView implements DeformationView {

    /** De quoi tenir une dizaine de régions ; au-delà, un second appel à la bonne taille. */
    private static final int FIRST_BYTES = 512;

    private final AxionEntity entity;
    private final List<String> parts;
    private final SheetReading reading;

    private ForgeDeformationView(AxionEntity entity, List<String> parts, SheetReading reading) {
        this.entity = entity;
        this.parts = parts;
        this.reading = reading;
    }

    /**
     * {@return la tôle de l'assembly, telle que ce côté la tient à cet instant}
     *
     * @param entity l'assembly
     */
    static ForgeDeformationView of(AxionEntity entity) {
        if (!entity.level().isClientSide()) {
            AuthoritativeThread.require();
        }
        Definition definition = entity.document();
        List<String> parts = definition == null ? List.of() : Damage.partNames(definition.root());
        long context = context();
        if (context == 0L || entity.isRemoved()) {
            return new ForgeDeformationView(entity, parts, SheetReading.NONE);
        }
        byte[] block = new byte[FIRST_BYTES];
        int length = NativeBridge.readDeformation(context, handle(entity), block);
        if (length > block.length) {
            block = new byte[length];
            length = NativeBridge.readDeformation(context, handle(entity), block);
        }
        // Un code négatif : pas de région déclarée, ou un client qui ne tient pas encore ce champ.
        return new ForgeDeformationView(entity, parts,
                length < 0 ? SheetReading.NONE : SheetReading.decode(block, length, parts));
    }

    /**
     * Redresse la tôle d'une assembly et le dit aux joueurs qui la suivent (R-1299, ADR-240 D3). Thread autoritatif.
     *
     * @param entity l'assembly
     * @param part le rang de la part, ou {@link NativeBridge#ALL_PARTS}
     * @param amount la fraction rendue, de 0 exclu à 1 compris
     * @return le code du natif ; {@link NativeBridge#E_INVALID_HANDLE} sans région déclarée ou sans natif
     */
    static int straighten(AxionEntity entity, int part, float amount) {
        AuthoritativeThread.require();
        long context = context();
        if (context == 0L) {
            return NativeBridge.E_INVALID_HANDLE;
        }
        int code = NativeBridge.repairDeformation(context, handle(entity), part, amount);
        if (code == NativeBridge.OK) {
            AxionNetwork.deformationChanged(AssemblyRuntime.handleIndexOf(entity));
        }
        return code;
    }

    private static long context() {
        AxionRuntime runtime = RuntimeAccess.get();
        return runtime == null || runtime.outcome() == null ? 0L : runtime.outcome().context();
    }

    private static long handle(AxionEntity entity) {
        return NativeBridge.deformAssembly(AssemblyRuntime.handleIndexOf(entity), AssemblyRuntime.GENERATION);
    }

    @Override
    public List<RegionView> regions() {
        return reading.regions();
    }

    @Override
    public int activeLevel() {
        return reading.level();
    }

    @Override
    public float maxDisplacement(String part) {
        rank(part);
        return reading.maxDisplacement(part);
    }

    @Override
    public float meanDisplacement(String part) {
        rank(part);
        return reading.meanDisplacement(part);
    }

    @Override
    public float maxStrain(String part) {
        rank(part);
        return reading.maxStrain(part);
    }

    @Override
    public float[] sampleField(String region) {
        Objects.requireNonNull(region, "region");
        if (!entity.level().isClientSide()) {
            AuthoritativeThread.require();
        }
        for (int rank = 0; rank < reading.regions().size(); rank++) {
            RegionView view = reading.regions().get(rank);
            if (view.name().equals(region)) {
                float[] field = new float[view.nodes() * 3];
                int length = NativeBridge.readDeformField(context(), handle(entity), rank, field);
                if (length != field.length) {
                    throw new IllegalStateException("sampleField : l'assembly n'a plus la région « " + region
                            + " » de cette vue (" + length + ") ; en reprendre une");
                }
                return field;
            }
        }
        throw new IllegalArgumentException("sampleField : l'assembly n'a pas de région « " + region + " » ; régions : "
                + reading.regions().stream().map(RegionView::name).toList());
    }

    @Override
    public void restore(String part, float amount) {
        restore(rank(part), amount);
    }

    @Override
    public void restore(float amount) {
        restore(NativeBridge.ALL_PARTS, amount);
    }

    private void restore(int rank, float amount) {
        if (!(amount > 0f && amount <= 1f)) {
            throw new IllegalArgumentException("restore : une fraction de 0 exclu à 1 attendue, pas " + amount);
        }
        if (entity.level().isClientSide()) {
            throw new IllegalStateException("R-1755 : la tôle se redresse au serveur");
        }
        int code = straighten(entity, rank, amount);
        if (code == NativeBridge.E_DEFORM_MEMORY) {
            throw new IllegalStateException("restore : la mémoire manque pour réveiller le champ (E-8001)");
        }
    }

    /** Le rang d'une part de la definition ; refuse un nom qu'elle n'a pas, en citant les siens. */
    private int rank(String part) {
        Objects.requireNonNull(part, "part");
        int rank = parts.indexOf(part);
        if (rank < 0) {
            throw new IllegalArgumentException("deformation : l'assembly n'a pas de part « " + part + " » ; parts : "
                    + parts);
        }
        return rank;
    }
}
