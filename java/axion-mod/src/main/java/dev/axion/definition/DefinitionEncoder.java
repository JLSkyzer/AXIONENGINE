package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.physics.AssemblyJoints;
import dev.axion.physics.BodyDescription;
import dev.axion.physics.JointDescription;
import dev.axion.physics.SimCommandStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * {@code DEFN} : une definition acceptée aux étapes 1 à 3, telle que le natif la compile contre son
 * asset (étape 4 de C-27, ADR-156 D2).
 *
 * <p>Java tranche ce qui relève du JSON et des registres de données : la description DM-08 de chaque
 * corps, les réglages des joints, le matériau de chaque part, les groupes de collision en bits. Le
 * natif résout tout ce qui désigne l'asset : chaque nom de node, de clip ou d'os y est une référence,
 * l'empreinte FNV-1a 64 de son nom et sa catégorie. Le texte des noms ne passe pas ; un refus du natif
 * rend le rang de la référence fautive, que {@link Encoded#locate} ramène à son chemin JSON.
 *
 * <p>Disposition, celle d'{@code ax_model::dm::definition}, little-endian et sans remplissage :
 * <pre>
 * en-tête       148 o : "DEFN", version u16, drapeaux u16, groupes u32, filtre u32, masse f32,
 *                       références u32, corps u16, joints u16, points u16, parts u16,
 *                       couplages u16, 0 u16 (ADR-188 D3, version 7),
 *                       DM-08 de l'assembly entière, DM-08 d'un corps implicite
 * référence      16 o : empreinte u64, catégorie u8, 7 octets à zéro
 * corps          64 o : DM-08, rang de la référence de son root_node (u32, -1 : racine de l'asset), 0 u32
 * joint         160 o : JointDescription, b_node au rang de sa référence, corps b à 0xFFFF
 * point           8 o : f32, f32
 * couplage      16 o : CouplingDesc (ADR-188), rangs de deux joints
 * part            8 o : rang de la référence de son root_node u32, matériau u16 (0xFFFF sans), drapeaux u16
 * véhicule          : si {@link #FLAG_VEHICLE}, voir {@link VehicleSpec} (ADR-159)
 * chenilles         : si {@link #FLAG_TRACKS}, voir {@link Tracks} (ADR-217)
 * surfaces          : si {@link #FLAG_MOVING_SURFACES}, voir {@link MovingSurfaces} (ADR-216 D5)
 * dommage           : si {@link #FLAG_DAMAGE} (ADR-236 D6) : zones u16, parts u16, puis les zones, 32 o chacune (node u32, part u16,
 *                     parent u16, multiplicateur f32, multiplicateur de déformation f32, empreinte de la région u64, 8 o à zéro),
 *                     puis une entrée de 20 o par part du DEFN (santé f32, propagation f32, trois seuils f32)
 * suivi             : si {@link #FLAG_FOLLOW} (ADR-242 D3), voir {@link Follow} : nodes u16, drapeaux u16, gain de traînée f32,
 *                     plafond f32, 4 o à zéro, puis le rang de la référence de chaque node (u32)
 * joints menés      : si {@link #FLAG_JOINT_DRIVES} (ADR-242 D8) : entrées u16, 2 o à zéro, puis le rang du joint (u16) et 2 o à zéro
 * rechanges         : si {@link #FLAG_VARIANTS} (R-1275), voir {@link PartVariants} : entrées u16, 2 o à zéro, puis, pour chaque
 *                     collider de rechange, 8 o : rang de la référence de son node u32, part u16, étape u8, 0
 * </pre>
 */
public final class DefinitionEncoder {

    /**
     * Version du format : 17 depuis les colliders de rechange, à la fin, la part rigide et la definition qui ne se déforme pas
     * (R-595, R-1275), 16 depuis les sections de ce que la tôle emporte et des joints qu'une animation mène, à la fin
     * (ADR-242 D3, D8), 15 depuis la section de dommage, à la fin (ADR-236 D6), 14 depuis les parts de véhicule, 12 depuis la section des températures du moteur et des propulseurs, après les enveloppes de la section véhicule (ADR-214 D6), 11 depuis la section des surfaces mobiles, à la fin (ADR-216 D5), 10 depuis la section chenilles (ADR-217), et les rails puis les pattes d'un marcheur en fin de
     * section véhicule (ADR-218, ADR-219), 9 depuis l'équilibre d'un deux-roues (ADR-215), 8 depuis le véhicule
     * sans roue et ses propulseurs (ADR-204 D3), 7 depuis les couplages de joints
     * (ADR-188 D3), 3 depuis les correcteurs de la section véhicule (ADR-159, tranche 3).
     */
    public static final int VERSION = 17;

    /** Taille de l'en-tête, en octets. */
    public static final int HEADER_BYTES = 36 + 2 * BodyDescription.WIRE_BYTES;

    /** Taille d'une référence, en octets. */
    public static final int REFERENCE_BYTES = 16;

    /** Taille d'un corps, en octets. */
    public static final int BODY_BYTES = BodyDescription.WIRE_BYTES + 8;

    /** Taille d'un couplage, en octets (ADR-188 D3). */
    public static final int COUPLING_BYTES = 16;

    /** Taille d'une part, en octets. */
    public static final int PART_BYTES = 8;

    /** Les corps de l'assembly se touchent entre eux ({@code physics.self_collision}). */
    static final int FLAG_SELF_COLLISION = 1;

    /** Une section véhicule suit les parts (ADR-159). */
    static final int FLAG_VEHICLE = 2;

    /** Une section chenilles suit la section véhicule (ADR-217) ; elle demande {@link #FLAG_VEHICLE}. */
    static final int FLAG_TRACKS = 4;

    /** Une section des surfaces mobiles termine le {@code DEFN} (ADR-216 D5) ; elle ne demande pas de véhicule. */
    static final int FLAG_MOVING_SURFACES = 8;

    /** Une section de dommage termine le DEFN (ADR-236 D6) : les zones, la santé et les seuils des parts. */
    static final int FLAG_DAMAGE = 16;

    /** Une section {@code FOLLOW} suit celle du dommage (ADR-242 D3) : les nodes que la tôle emporte. */
    static final int FLAG_FOLLOW = 32;

    /** Une section {@code JOINT_DRIVES} suit {@code FOLLOW} (ADR-242 D8) : les joints qu'une animation mène (R-932). */
    static final int FLAG_JOINT_DRIVES = 64;

    /** La definition ne se déforme pas ({@code deformation.enabled: false}, R-595) : son dommage compte, sa tôle ne bouge pas. */
    static final int FLAG_NO_DEFORMATION = 128;

    /** Une section {@code VARIANTS} termine le DEFN (R-1275) : les colliders de rechange des parts. */
    static final int FLAG_VARIANTS = 256;

    /** Taille d'une zone de dommage, en octets. */
    public static final int DAMAGE_ZONE_BYTES = 32;

    /** Taille de la santé et des seuils d'une part, en octets. */
    public static final int DAMAGE_PART_BYTES = 20;

    /** La part porte au moins une région de déformation (R-623). */
    static final int PART_DEFORMABLE = 1;

    /** La part reste rigide ({@code no_deform}, R-595) : ses régions, s'il y en a, ne reçoivent rien. */
    static final int PART_RIGID = 2;

    /** Catégorie d'une référence à un node. */
    static final int CATEGORY_NODE = 0;

    /** Catégorie d'une référence à un clip d'animation. */
    static final int CATEGORY_CLIP = 1;

    /** Catégorie d'une référence à un os. */
    static final int CATEGORY_BONE = 2;

    /** Catégorie d'une référence : un node de rôle socket (ADR-171 D2), {@code reference_category::SOCKET}. */
    static final int CATEGORY_SOCKET = 3;

    /** Aucun rang, sur 32 bits : la racine de l'asset pour le corps racine. */
    private static final int NONE_U32 = -1;

    /** Aucun rang, ni matériau, sur 16 bits. */
    private static final int NONE_U16 = 0xFFFF;

    private DefinitionEncoder() {}

    /**
     * Un {@code DEFN} et ses références.
     *
     * @param bytes les octets
     * @param references les références à l'asset, dans l'ordre de leurs rangs
     */
    public record Encoded(byte[] bytes, List<DefinitionChecker.AssetReference> references) {

        /** Copie les octets : un tableau partagé se modifierait sous les pieds du natif. */
        public Encoded {
            bytes = bytes.clone();
            references = List.copyOf(references);
        }

        /** {@return une copie des octets} */
        @Override
        public byte[] bytes() {
            return bytes.clone();
        }

        /**
         * {@return le chemin JSON et le nom de la référence de rang {@code rank}, pour un message ; le
         * document entier si le rang n'en désigne aucune}
         *
         * @param rank rang rendu par le natif, {@code -1} sans
         */
        public String locate(int rank) {
            if (rank < 0 || rank >= references.size()) {
                return "$";
            }
            DefinitionChecker.AssetReference reference = references.get(rank);
            return reference.path() + " « " + reference.name() + " »";
        }
    }

    /**
     * Écrit le {@code DEFN} d'une definition acceptée, sans aucun pneu déclaré.
     *
     * @param definition la definition
     * @param withJoints faux si le module joints est désactivé
     * @param groups le registre contre lequel elle a été validée
     * @param materialIndex index d'un matériau physique dans la table de la session
     * @return le {@code DEFN} et ses références
     * @throws DefinitionException voir l'autre forme
     */
    public static Encoded encode(
            Definition definition,
            boolean withJoints,
            CollisionGroupRegistry groups,
            ToIntFunction<String> materialIndex)
            throws DefinitionException {
        return encode(definition, withJoints, groups, materialIndex, TireProfiles.empty());
    }

    /**
     * Écrit le {@code DEFN} d'une definition acceptée.
     *
     * @param definition la definition
     * @param withJoints faux si le module joints est désactivé ({@code modules.joints}) : ni joint ni
     *     corps implicite
     * @param groups le registre contre lequel elle a été validée, qui résout ses groupes en bits
     * @param materialIndex index d'un matériau physique dans la table de la session (ADR-149)
     * @param tires les pneus que ses roues nomment (ADR-159 Q1)
     * @return le {@code DEFN} et ses références
     * @throws DefinitionException {@code E-7001} pour ce que Java rendait inerte à l'apparition et
     *     que le natif ne peut pas trancher : un corps autre que le premier sans {@code root_node}, un
     *     joint incohérent au schéma 1, un joint dont {@code a} ne nomme aucun corps
     */
    public static Encoded encode(
            Definition definition,
            boolean withJoints,
            CollisionGroupRegistry groups,
            ToIntFunction<String> materialIndex,
            TireProfiles tires)
            throws DefinitionException {
        JsonObject root = definition.root();
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        Map<String, Integer> byPath = new HashMap<>();
        for (int rank = 0; rank < references.size(); rank++) {
            byPath.put(references.get(rank).path(), rank);
        }

        int bodyType = definition.kind() == AssemblyKind.STATIC
                ? SimCommandStream.BODY_STATIC
                : SimCommandStream.BODY_DYNAMIC;
        BodyDescription physics = BodyDescription.of(root, bodyType);
        boolean selfCollision = root.get("physics") instanceof JsonObject block
                && block.get("self_collision") != null
                && block.get("self_collision").getAsBoolean();

        // ADR-151 D2 : chaque corps déclaré à son root_node ; le premier peut prendre la racine de
        // l'asset. Sa masse déclarée lui est propre, celle de l'assembly se répartit entre les autres.
        JsonArray bodies = root.get("bodies") instanceof JsonArray declared ? declared : new JsonArray();
        List<BodyDescription> descriptions = new ArrayList<>();
        List<Integer> bodyRoots = new ArrayList<>();
        Map<String, Integer> ranks = new HashMap<>();
        for (int i = 0; i < bodies.size(); i++) {
            JsonObject body = bodies.get(i).getAsJsonObject();
            float mass = body.has("mass") ? body.get("mass").getAsFloat() : 0.0f;
            Integer reference = byPath.get("$.bodies[" + i + "].root_node");
            if (reference == null && i > 0) {
                throw DefinitionException.invalid("$.bodies[" + i + "]",
                        "seul le premier corps peut se passer de root_node : il prend la racine de l'asset");
            }
            bodyRoots.add(reference == null ? NONE_U32 : reference);
            BodyDescription description = i == 0 ? physics.asRootBody(mass) : physics.asSecondaryBody(mass);
            // ADR-213 D1 : l'échelle de gravité propre à un corps l'emporte sur celle de physics.
            if (body.get("gravity_scale") instanceof JsonPrimitive gravity) {
                description = description.withGravityScale(gravity.getAsFloat());
            }
            descriptions.add(description);
            if (body.get("name") instanceof JsonPrimitive name) {
                ranks.put(name.getAsString(), i);
            }
        }

        // ADR-151 D3, D7 : les joints, leur b_node en référence ; le natif tranche le corps b.
        List<JointDescription> joints = new ArrayList<>();
        List<float[]> jamPoints = new ArrayList<>();
        if (withJoints && !bodies.isEmpty() && root.get("joints") instanceof JsonArray declared) {
            for (int k = 0; k < declared.size(); k++) {
                JsonObject joint = declared.get(k).getAsJsonObject();
                String path = "$.joints[" + k + "]";
                AssemblyJoints.Fault fault = AssemblyJoints.check(joint);
                if (fault != null) {
                    throw DefinitionException.invalid(path + "." + fault.field(), fault.message());
                }
                Integer bodyA = ranks.get(joint.get("a").getAsString());
                if (bodyA == null) {
                    throw DefinitionException.invalid(path + ".a", "ne nomme aucun corps déclaré");
                }
                Integer bNode = byPath.get(path + ".b_node");
                if (bNode == null) {
                    throw DefinitionException.invalid(path + ".b_node", "champ obligatoire d'un joint");
                }
                joints.add(AssemblyJoints.transcribe(joint, bodyA, NONE_U16, bNode, jamPoints));
            }
        }

        // ADR-188 D3 : les couplages lient des joints encodés ; sans eux, aucun.
        List<double[]> couplings = joints.isEmpty() ? List.of() : Couplings.of(root);

        // ADR-149 D2, R-623 : chaque part par son root_node, son matériau et sa déformabilité.
        List<int[]> parts = new ArrayList<>();
        // ADR-236 D6 : le rang de chaque part dans le DEFN, qui saute les parts sans root_node, et sa déclaration.
        Map<String, Integer> partRanks = new HashMap<>();
        List<JsonObject> partDeclarations = new ArrayList<>();
        // R-595 : la definition qui ne se déforme pas, les parts rigides ; R-1275 : les colliders de rechange, par part puis étape.
        boolean deforms = DeformRules.enabled(root);
        List<PartVariants.Spare> spares = new ArrayList<>();
        if (root.get("parts") instanceof JsonArray declared) {
            for (int i = 0; i < declared.size(); i++) {
                if (!(declared.get(i) instanceof JsonObject part)) {
                    continue;
                }
                Integer reference = byPath.get("$.parts[" + i + "].root_node");
                if (reference == null) {
                    // Sans racine, la part ne désigne aucun collider.
                    continue;
                }
                int material = part.get("material") instanceof JsonPrimitive name
                        ? materialIndex.applyAsInt(name.getAsString())
                        : NONE_U16;
                boolean rigid = DeformRules.rigid(part);
                boolean regions = part.get("deform_regions") instanceof JsonArray named && !named.isEmpty();
                int flags = (deforms && !rigid && regions ? PART_DEFORMABLE : 0) | (rigid ? PART_RIGID : 0);
                spares.addAll(PartVariants.of(root, i, parts.size(), byPath));
                if (part.get("name") instanceof JsonPrimitive partName) {
                    partRanks.put(partName.getAsString(), parts.size());
                }
                partDeclarations.add(part);
                parts.add(new int[] {reference, material, flags});
            }
        }
        List<Damage.Zone> zones = Damage.zones(root);
        boolean damage = !zones.isEmpty() || partDeclarations.stream().anyMatch(part -> Damage.health(part) > 0f);

        boolean vehicle = VehicleSpec.declared(root);
        boolean tracked = vehicle && Tracks.declared(root);
        boolean surfaces = MovingSurfaces.declared(root);
        // ADR-242 : ce que la tôle emporte, et les joints qu'une animation mène ; le suivi demande une part déformable.
        boolean deformable = parts.stream().anyMatch(part -> (part[2] & PART_DEFORMABLE) != 0);
        List<Integer> followed = Follow.declared(root, deformable) ? Follow.nodes(references) : List.of();
        List<Integer> driven = joints.isEmpty() ? List.of() : Follow.drives(root);
        int size = HEADER_BYTES
                + references.size() * REFERENCE_BYTES
                + bodies.size() * BODY_BYTES
                + joints.size() * JointDescription.BYTES
                + jamPoints.size() * JointDescription.JAM_POINT_BYTES
                + couplings.size() * COUPLING_BYTES
                + parts.size() * PART_BYTES
                + (vehicle ? VehicleSpec.size(root) : 0)
                + (tracked ? Tracks.size(root) : 0)
                + (surfaces ? MovingSurfaces.size(root) : 0)
                + (damage ? 4 + zones.size() * DAMAGE_ZONE_BYTES + parts.size() * DAMAGE_PART_BYTES : 0)
                + (followed.isEmpty() ? 0 : Follow.size(followed.size()))
                + (driven.isEmpty() ? 0 : Follow.drivesSize(driven.size()))
                + (spares.isEmpty() ? 0 : PartVariants.size(spares.size()));
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        out.put("DEFN".getBytes(StandardCharsets.US_ASCII));
        out.putShort((short) VERSION);
        out.putShort((short) ((selfCollision ? FLAG_SELF_COLLISION : 0) | (vehicle ? FLAG_VEHICLE : 0)
                | (tracked ? FLAG_TRACKS : 0) | (surfaces ? FLAG_MOVING_SURFACES : 0) | (damage ? FLAG_DAMAGE : 0)
                | (followed.isEmpty() ? 0 : FLAG_FOLLOW) | (driven.isEmpty() ? 0 : FLAG_JOINT_DRIVES)
                | (deforms ? 0 : FLAG_NO_DEFORMATION) | (spares.isEmpty() ? 0 : FLAG_VARIANTS)));
        out.putInt(groups.membership(root));
        out.putInt(groups.filter(root));
        out.putFloat(physics.mass());
        out.putInt(references.size());
        out.putShort((short) bodies.size());
        out.putShort((short) joints.size());
        out.putShort((short) jamPoints.size());
        out.putShort((short) parts.size());
        out.putShort((short) couplings.size());
        out.putShort((short) 0);
        physics.writeTo(out);
        physics.asSecondaryBody(0.0f).writeTo(out);
        for (DefinitionChecker.AssetReference reference : references) {
            out.putLong(DefinitionIds.hash(reference.name()));
            out.put((byte) switch (reference.category()) {
                case NODE -> CATEGORY_NODE;
                case SOCKET_NODE -> CATEGORY_SOCKET;
                case CLIP -> CATEGORY_CLIP;
                default -> CATEGORY_BONE;
            });
            out.put(new byte[7]);
        }
        for (int i = 0; i < descriptions.size(); i++) {
            descriptions.get(i).writeTo(out);
            out.putInt(bodyRoots.get(i));
            out.putInt(0);
        }
        for (JointDescription joint : joints) {
            joint.writeTo(out);
        }
        for (float[] point : jamPoints) {
            out.putFloat(point[0]);
            out.putFloat(point[1]);
        }
        for (double[] coupling : couplings) {
            out.put((byte) coupling[0]);
            out.put((byte) 0);
            out.putShort((short) coupling[1]);
            out.putShort((short) coupling[2]);
            out.putShort((short) 0);
            out.putFloat((float) coupling[3]);
            out.putInt(0);
        }
        for (int[] part : parts) {
            out.putInt(part[0]);
            out.putShort((short) part[1]);
            out.putShort((short) part[2]);
        }
        if (vehicle) {
            VehicleSpec.write(root, tires, byPath, out);
        }
        if (tracked) {
            Tracks.write(root, tires, byPath, out);
        }
        if (surfaces) {
            MovingSurfaces.write(root, byPath, out);
        }
        if (damage) {
            writeDamage(zones, partDeclarations, partRanks, byPath, out);
        }
        if (!followed.isEmpty()) {
            Follow.write(root, followed, out);
        }
        if (!driven.isEmpty()) {
            Follow.writeDrives(driven, out);
        }
        if (!spares.isEmpty()) {
            PartVariants.write(spares, out);
        }
        return new Encoded(out.array(), references);
    }

    /**
     * Écrit la section de dommage (ADR-236 D6) : les zones dans l'ordre de la definition, puis, pour chaque part du DEFN, sa
     * santé, ce qu'elle transmet et ses seuils.
     */
    private static void writeDamage(List<Damage.Zone> zones, List<JsonObject> parts, Map<String, Integer> partRanks,
            Map<String, Integer> byPath, ByteBuffer out) {
        Map<String, Integer> zoneRanks = new HashMap<>();
        for (int rank = 0; rank < zones.size(); rank++) {
            zoneRanks.putIfAbsent(zones.get(rank).name(), rank);
        }
        out.putShort((short) zones.size());
        out.putShort((short) parts.size());
        for (Damage.Zone zone : zones) {
            Integer node = byPath.get("$.damage_zones[" + zone.index() + "].node");
            Integer part = zone.part() == null ? null : partRanks.get(zone.part());
            Integer parent = zone.parent() == null ? null : zoneRanks.get(zone.parent());
            out.putInt(node == null ? NONE_U32 : node);
            out.putShort((short) (part == null ? NONE_U16 : part));
            out.putShort((short) (parent == null ? NONE_U16 : parent));
            out.putFloat(zone.multiplier());
            out.putFloat(zone.deformMultiplier());
            out.putLong(zone.region() == null ? 0L : DefinitionIds.hash(zone.region()));
            out.putLong(0L);
        }
        for (JsonObject part : parts) {
            Damage.Stages stages = Damage.stages(part);
            out.putFloat(Damage.health(part));
            out.putFloat(Damage.propagation(part));
            out.putFloat(stages.scratched());
            out.putFloat(stages.damaged());
            out.putFloat(stages.heavy());
        }
    }
}
