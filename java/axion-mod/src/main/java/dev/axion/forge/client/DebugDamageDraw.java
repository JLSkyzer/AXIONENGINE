package dev.axion.forge.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.axion.asset.GeometryTransfer;
import dev.axion.debug.DebugBoxes;
import dev.axion.debug.DebugGeometry;
import dev.axion.debug.DeformColors;
import dev.axion.debug.DebugOverlays;
import dev.axion.debug.ImpactTrail;
import dev.axion.definition.Damage;
import dev.axion.definition.Definition;
import dev.axion.forge.AssemblyRuntime;
import dev.axion.forge.AxionEntity;
import dev.axion.render.DeformGeometry;
import dev.axion.seat.SeatPlacement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Les overlays de la déformation et du dommage que Java place lui-même (C-67, §31.4, ADR-249) : les plages natives en repère
 * de part, {@code parts}, {@code damage_zones}, {@code subzones} et {@code impacts}. Lecture seule. Thread de rendu.
 */
final class DebugDamageDraw {

    /**
     * Un texte à écrire dans le monde.
     *
     * @param x position monde
     * @param y position monde
     * @param z position monde
     * @param text le texte
     * @param rgb sa couleur
     */
    record Label(double x, double y, double z, String text, int rgb) {}

    private static final int IMPACT_COLOR = 0xFF3030;
    private static final float IMPACT_CROSS = 0.08f;

    private final RenderBackend.Frame frame;
    private final VertexConsumer out;
    private final Vector3f scratch;
    private final List<Label> labels;

    DebugDamageDraw(RenderBackend.Frame frame, VertexConsumer out, Vector3f scratch, List<Label> labels) {
        this.frame = frame;
        this.out = out;
        this.scratch = scratch;
        this.labels = labels;
    }

    /** Émet des segments monde, relatifs à la caméra. */
    private void emit(float[] segments, int rgb) {
        PoseStack.Pose last = frame.pose().last();
        DebugOverlayRenderer.emit(out, last.pose(), last.normal(), scratch, segments, rgb);
    }

    /**
     * Les plages en repère de part d'une assembly, à la pose dessinée du node racine de la part de leur région.
     *
     * @return le nombre de plages dessinées
     */
    int partRanges(RenderBackend.Assembly assembly, List<DebugGeometry.Range> ranges) {
        DeformGeometry regions = AxionRenderPass.deformGeometryOf(assembly);
        if (regions == null) {
            return 0;
        }
        AxionEntity entity = assembly.entity();
        AxionEntity.RenderPose shown = entity.renderPose(frame.partialTick());
        Vec3 eye = frame.camera();
        int drawn = 0;
        for (DebugGeometry.Range range : ranges) {
            int region = DeformColors.region(range.flags());
            SeatPlacement.Pose at = region < regions.regionCount()
                    ? entity.nodePoseAt(regions.rootNode(region), shown) : null;
            if (at == null) {
                continue;
            }
            float[] q = at.rotation();
            PoseStack pose = frame.pose();
            pose.pushPose();
            pose.translate(at.x() - eye.x, at.y() - eye.y, at.z() - eye.z);
            pose.mulPose(new Quaternionf(q[0], q[1], q[2], q[3]));
            PoseStack.Pose last = pose.last();
            DebugOverlayRenderer.emitRange(out, last.pose(), last.normal(), scratch, range);
            pose.popPose();
            drawn++;
        }
        return drawn;
    }

    /** Les huit coins d'une boîte en repère local, portés dans le monde relatif à la caméra. */
    private float[] placed(float[] corners, double x, double y, double z, Quaternionf rotation) {
        Vec3 eye = frame.camera();
        float[] out = new float[24];
        Vector3f at = new Vector3f();
        for (int corner = 0; corner < 8; corner++) {
            rotation.transform(corners[corner * 3], corners[corner * 3 + 1], corners[corner * 3 + 2], at);
            out[corner * 3] = (float) (x - eye.x) + at.x;
            out[corner * 3 + 1] = (float) (y - eye.y) + at.y;
            out[corner * 3 + 2] = (float) (z - eye.z) + at.z;
        }
        return out;
    }

    /** Ce qu'une assembly offre à {@code parts} et aux zones. */
    private record Model(List<String> nodes, int[] parents, List<String> partNames, int[] partRoots,
            List<GeometryTransfer.Draw> draws, BodyParts bodies) {}

    private Model modelOf(RenderBackend.Assembly assembly, Definition definition) {
        AxionEntity entity = assembly.entity();
        int[] parents = AxionRenderPass.nodeParentsOf(entity);
        if (assembly.asset() == null || parents == null) {
            return null;
        }
        List<String> nodes = entity.assetNodeNames();
        List<String> partNames = Damage.partNames(definition.root());
        int[] roots = new int[partNames.size()];
        int rank = 0;
        if (definition.root().get("parts") instanceof com.google.gson.JsonArray parts) {
            for (com.google.gson.JsonElement element : parts) {
                if (element instanceof com.google.gson.JsonObject part && part.get("root_node") != null
                        && part.get("name") != null) {
                    roots[rank++] = nodes.indexOf(part.get("root_node").getAsString());
                }
            }
        }
        return new Model(nodes, parents, partNames, roots, assembly.draws(),
                BodyParts.of(AssemblyPlacement.of(frame.partialTick(), entity), assembly.rig()));
    }

    /** Les boîtes, portées dans le monde, des dessins que {@code kept} retient : une par corps. */
    private List<float[]> boxesOf(RenderBackend.Assembly assembly, Model model,
            java.util.function.IntPredicate kept) {
        Map<AssemblyPlacement, double[]> boxes = new HashMap<>();
        GeometryTransfer geometry = assembly.asset().mesh();
        for (GeometryTransfer.Draw draw : model.draws()) {
            float[] bounds = draw.node() >= 0 && kept.test(draw.node()) ? geometry.meshBounds(draw.mesh()) : null;
            if (bounds != null) {
                DebugBoxes.include(boxes.computeIfAbsent(model.bodies().at(draw), key -> DebugBoxes.empty()), bounds,
                        model.bodies().model(draw));
            }
        }
        List<float[]> out = new ArrayList<>();
        boxes.forEach((at, box) -> {
            if (!DebugBoxes.isEmpty(box)) {
                out.add(placed(DebugBoxes.cornersOf(box), at.x(), at.y(), at.z(), at.rotation()));
            }
        });
        return out;
    }

    /**
     * {@code parts} : l'emprise de chaque part à sa pose dessinée, colorée par son étape, à son nom.
     *
     * @return le nombre de parts dessinées
     */
    int parts(RenderBackend.Assembly assembly) {
        AxionEntity entity = assembly.entity();
        Definition definition = entity.readDefinition();
        Model model = definition == null ? null : modelOf(assembly, definition);
        if (model == null) {
            return 0;
        }
        int drawn = 0;
        for (int part = 0; part < model.partNames().size(); part++) {
            int rank = part;
            List<float[]> boxes = boxesOf(assembly, model,
                    node -> DebugBoxes.owner(node, model.parents(), model.partRoots()) == rank);
            if (boxes.isEmpty()) {
                continue;
            }
            int color = DebugBoxes.stageColor(entity.partStage(part));
            boxes.forEach(corners -> emit(DebugBoxes.edges(corners), color));
            label(boxes, model.partNames().get(part), color);
            drawn++;
        }
        return drawn;
    }

    /**
     * {@code damage_zones} et {@code subzones} : l'emprise de chaque zone de tête ou de chaque zone qui a une parente, à son
     * nom, et un trait d'une sous-zone à sa parente.
     *
     * @return le nombre de zones dessinées
     */
    int zones(RenderBackend.Assembly assembly, boolean heads, boolean subzones, int[] counts) {
        AxionEntity entity = assembly.entity();
        Definition definition = entity.readDefinition();
        Model model = definition == null ? null : modelOf(assembly, definition);
        if (model == null) {
            return 0;
        }
        List<Damage.Zone> declared = Damage.zones(definition.root());
        if (declared.isEmpty()) {
            return 0;
        }
        List<String> names = declared.stream().map(Damage.Zone::name).toList();
        List<DebugBoxes.Zone> zones = declared.stream().map(zone -> new DebugBoxes.Zone(zone.name(),
                zone.node() == null ? -1 : model.nodes().indexOf(zone.node()),
                zone.part() == null ? -1 : model.partNames().indexOf(zone.part()),
                zone.parent() == null ? -1 : names.indexOf(zone.parent()))).toList();
        DeformGeometry regions = AxionRenderPass.deformGeometryOf(assembly);
        AxionEntity.RenderPose shown = entity.renderPose(frame.partialTick());
        List<List<float[]>> boxes = new ArrayList<>();
        for (int rank = 0; rank < zones.size(); rank++) {
            boxes.add(zoneBoxes(assembly, model, zones, declared, regions, shown, rank, new HashSet<>()));
        }
        int drawn = 0;
        for (int rank = 0; rank < zones.size(); rank++) {
            boolean child = zones.get(rank).parent() >= 0;
            if (child ? !subzones : !heads) {
                continue;
            }
            List<float[]> own = boxes.get(rank);
            if (own.isEmpty()) {
                continue;
            }
            int color = DebugBoxes.zoneColor(declared.get(rank).index());
            own.forEach(corners -> emit(DebugBoxes.edges(corners), color));
            label(own, zones.get(rank).name(), color);
            if (child && !boxes.get(zones.get(rank).parent()).isEmpty()) {
                float[] from = centre(own);
                float[] to = centre(boxes.get(zones.get(rank).parent()));
                emit(new float[] {from[0], from[1], from[2], to[0], to[1], to[2]}, color);
            }
            counts[child ? 1 : 0]++;
            drawn++;
        }
        return drawn;
    }

    /**
     * L'emprise d'une zone : sa région, sinon son node, sinon sa part ; une zone qui ne nomme rien prend celle de ses
     * enfants.
     */
    private List<float[]> zoneBoxes(RenderBackend.Assembly assembly, Model model, List<DebugBoxes.Zone> zones,
            List<Damage.Zone> declared, DeformGeometry regions, AxionEntity.RenderPose shown, int rank,
            Set<Integer> visited) {
        if (!visited.add(rank)) {
            return List.of();
        }
        String region = declared.get(rank).region();
        if (region != null) {
            List<float[]> out = new ArrayList<>();
            for (int at : regions == null ? new int[0] : regions.regionsNamed(region)) {
                SeatPlacement.Pose pose = assembly.entity().nodePoseAt(regions.rootNode(at), shown);
                if (pose == null) {
                    continue;
                }
                DeformGeometry.Region box = regions.regions().get(at);
                float[] q = pose.rotation();
                out.add(placed(DebugBoxes.corners(box.center(), box.half(), box.axes()), pose.x(), pose.y(), pose.z(),
                        new Quaternionf(q[0], q[1], q[2], q[3])));
            }
            return out;
        }
        DebugBoxes.Zone zone = zones.get(rank);
        if (zone.node() >= 0) {
            return boxesOf(assembly, model, node -> DebugBoxes.under(node, zone.node(), model.parents()));
        }
        if (zone.part() >= 0) {
            return boxesOf(assembly, model,
                    node -> DebugBoxes.owner(node, model.parents(), model.partRoots()) == zone.part());
        }
        List<float[]> out = new ArrayList<>();
        for (int child : DebugBoxes.children(zones, rank)) {
            out.addAll(zoneBoxes(assembly, model, zones, declared, regions, shown, child, visited));
        }
        return out;
    }

    private static float[] centre(List<float[]> boxes) {
        float[] sum = new float[3];
        for (float[] corners : boxes) {
            for (int i = 0; i < corners.length; i++) {
                sum[i % 3] += corners[i];
            }
        }
        for (int c = 0; c < 3; c++) {
            sum[c] /= boxes.size() * 8;
        }
        return sum;
    }

    /** Un nom au-dessus du plus haut coin de ses boîtes. */
    private void label(List<float[]> boxes, String text, int rgb) {
        float[] centre = centre(boxes);
        float top = Float.NEGATIVE_INFINITY;
        for (float[] corners : boxes) {
            for (int i = 1; i < corners.length; i += 3) {
                top = Math.max(top, corners[i]);
            }
        }
        Vec3 eye = frame.camera();
        labels.add(new Label(centre[0] + eye.x, top + eye.y + 0.1, centre[2] + eye.z, text, rgb));
    }

    /**
     * {@code impacts} : le point de chaque impact des 3 dernières secondes et un trait le long de sa normale, de la longueur
     * de son énergie.
     *
     * @return le nombre d'impacts dessinés
     */
    int impacts(List<ImpactTrail.Impact> alive, String dimension) {
        int drawn = 0;
        for (ImpactTrail.Impact impact : alive) {
            if (!impact.dimension().equals(dimension)) {
                continue;
            }
            Vec3 point = new Vec3(impact.x(), impact.y(), impact.z());
            Vector3f normal = new Vector3f(impact.nx(), impact.ny(), impact.nz());
            if (impact.region() != ImpactTrail.WORLD) {
                SeatPlacement.Pose at = poseOf(impact.entity(), impact.region());
                if (at == null) {
                    continue;
                }
                float[] q = at.rotation();
                Quaternionf rotation = new Quaternionf(q[0], q[1], q[2], q[3]);
                Vector3f turned = rotation.transform(new Vector3f((float) point.x, (float) point.y, (float) point.z));
                point = new Vec3(at.x() + turned.x, at.y() + turned.y, at.z() + turned.z);
                rotation.transform(normal);
            }
            Vec3 eye = frame.camera();
            float x = (float) (point.x - eye.x);
            float y = (float) (point.y - eye.y);
            float z = (float) (point.z - eye.z);
            float length = (float) ImpactTrail.length(impact.energy());
            float c = IMPACT_CROSS;
            emit(new float[] {
                x, y, z, x + normal.x * length, y + normal.y * length, z + normal.z * length,
                x - c, y, z, x + c, y, z, x, y - c, z, x, y + c, z, x, y, z - c, x, y, z + c,
            }, IMPACT_COLOR);
            drawn++;
        }
        return drawn;
    }

    private SeatPlacement.Pose poseOf(int entityId, int region) {
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            if (assembly.entity().getId() != entityId) {
                continue;
            }
            DeformGeometry regions = AxionRenderPass.deformGeometryOf(assembly);
            return regions == null || region >= regions.regionCount() ? null : assembly.entity()
                    .nodePoseAt(regions.rootNode(region), assembly.entity().renderPose(frame.partialTick()));
        }
        return null;
    }

    /** {@return vrai si un overlay allumé demande les assets des assemblies} */
    static boolean needsAssets(DebugOverlays overlays) {
        return overlays.isOn(DebugOverlays.Overlay.DEFORM_LATTICE) || overlays.isOn(DebugOverlays.Overlay.DEFORM_HEAT)
                || overlays.isOn(DebugOverlays.Overlay.STRAIN) || overlays.isOn(DebugOverlays.Overlay.PARTS)
                || overlays.isOn(DebugOverlays.Overlay.DAMAGE_ZONES) || overlays.isOn(DebugOverlays.Overlay.SUBZONES)
                || overlays.isOn(DebugOverlays.Overlay.IMPACTS);
    }

    /** L'identifiant des plages de la déformation d'une assembly (ADR-240 : le même en solo et chez un client distant). */
    static List<DebugGeometry.Range> rangesOf(DebugGeometry geometry, AxionEntity entity) {
        return geometry.partRangesOf(AssemblyRuntime.handleIndexOf(entity), AssemblyRuntime.GENERATION);
    }
}
