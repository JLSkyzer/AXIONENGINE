package dev.axion.forge.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.axion.AxionMod;
import dev.axion.asset.GeometryTransfer;
import dev.axion.forge.AxionEntity;
import dev.axion.render.BackendSelection;
import dev.axion.render.CpuSkinning;
import dev.axion.render.DepthOrder;
import dev.axion.render.EntityShader;
import dev.axion.render.MeshLook;
import dev.axion.render.NodeLooks;
import dev.axion.render.RenderAsset;
import dev.axion.render.SurfacePass;
import dev.axion.render.TextureBinding;
import dev.axion.render.TextureRegion;
import dev.axion.render.TornMaterials;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Backend VANILLA_CONSUMER (C-61, ADR-118) : rend à travers les {@code RenderType} et
 * {@code VertexConsumer} de Minecraft, sans aucun appel OpenGL direct (R-741).
 *
 * <p>Chaque assembly est dessinée avec la géométrie que le natif a décodée (ADR-119) : un dessin
 * par mesh de node visible, à sa transformation de repos, sous la position interpolée de
 * l'entité. Chaque mesh y prend l'apparence de son matériau (ADR-122 §7) : sa texture d'albedo,
 * filtrée comme à son téléversement — texture individuelle, ou tuile de l'atlas de l'asset dont
 * ses coordonnées de texture sont ramenées à la place (T-c) —, ou la texture neutre ; la couleur de ses sommets, établie au
 * chargement ; la pleine lumière s'il est sans éclairage. Les sommets passent par les shaders
 * d'entité de Minecraft, ce qui leur donne la lumière du monde (lightmap) et l'ombrage
 * directionnel des entités vanilla.
 *
 * <p>Passe 1, les surfaces opaques, passe 2, les surfaces découpées, puis passe 5, l'émission
 * (§19.10) : dans chaque passe, un lot par type de rendu. L'émission s'additionne par-dessus la
 * surface, sans lumière du monde ; celle d'une surface translucide, dessinée avant elle (R-1570),
 * en est atténuée — approximation déclarée. Passe 4, plus tard dans la frame : les surfaces
 * translucides, du plus loin au plus près, en lots consécutifs dont Minecraft trie les quads.
 *
 * <p>Tant que rien n'est prêt — chargement en arrière-plan, échec, multijoueur —, l'assembly est
 * dessinée comme la <b>boîte</b> de T1, aux dimensions de son entité : rien ne disparaît, et la
 * boîte dit qu'il manque quelque chose.
 *
 * <p>Un mesh skinné dont l'assembly porte une palette d'os se skinne sur le CPU, à l'émission de ses sommets
 * (R-742) : chacun porté par ses os dans l'espace de l'asset, puis posé à la racine de l'assembly, sans sa
 * matrice de dessin que glTF ignore — comme le backend natif le fait sur le GPU (C-66). Sans palette, ou
 * au-delà de {@code render.vanilla_max_skinned_vertices}, il se dessine au repos.
 *
 * <p>Le maillage tourne avec le corps, autour de son origine — celle de l'asset, au bas-centre
 * —, à l'orientation interpolée entre deux ticks, posé par {@link AssemblyPlacement}. La
 * hitbox vanilla, elle, reste alignée sur les axes : c'est l'AABB qui enclôt le corps tourné
 * (R-702, ADR-120).
 */
final class VanillaConsumerBackend implements RenderBackend {

    /**
     * Texture neutre (ADR-122 §7) : blanche, la couleur vient du matériau et des sommets.
     *
     * <p>Le constructeur est marqué déprécié, mais il vient de Minecraft 1.20.1 et existe dans
     * toute la branche Forge 47 ; {@code fromNamespaceAndPath}, rétroporté de 1.21, n'est
     * vérifié que dans la version de compilation (47.4.23), alors que le mod accepte
     * {@code [47,)}. Le remplacer risquerait un {@code NoSuchMethodError} sur une 47
     * antérieure.
     */
    private static final ResourceLocation WHITE =
            new ResourceLocation(AxionMod.MODID, "textures/misc/white.png");

    /**
     * La texture neutre, liée comme une ressource vanilla : au plus proche, sans mipmap. Le backend
     * natif lie la même.
     */
    static final TextureBinding NEUTRAL = new TextureBinding(WHITE.toString(), false, false);

    /** Couleur de la boîte de repli (RGB). */
    private static final float RED = 0.35f;
    private static final float GREEN = 0.55f;
    private static final float BLUE = 0.95f;

    /** Ombrage par face de la boîte : sans éclairage propre, il donne à lire le volume. */
    private static final float SHADE_TOP = 1.0f;
    private static final float SHADE_X = 0.8f;
    private static final float SHADE_Z = 0.65f;
    private static final float SHADE_BOTTOM = 0.5f;

    /** Éclairement minimal de la boîte, pour qu'elle reste lisible dans le noir. */
    private static final float MIN_LIGHT = 0.3f;

    /** En deçà, une normale transformée n'a plus de direction exploitable. */
    private static final float MIN_NORMAL_LENGTH_SQUARED = 1e-12f;

    /** La transformation de repos d'un mesh skinné : l'identité, sa palette le porte dans l'espace de l'asset. */
    private static final float[] SKINNED_REST = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f};

    @Override
    public BackendSelection.Kind kind() {
        return BackendSelection.Kind.VANILLA;
    }

    @Override
    public void renderOpaque(Frame frame) {
        List<Placed> placed = new ArrayList<>();
        boolean anyBox = false;
        for (Assembly assembly : frame.assemblies()) {
            if (assembly.asset() != null) {
                placed.add(new Placed(assembly.asset(),
                        BodyParts.of(AssemblyPlacement.of(frame.partialTick(), assembly.entity()), assembly.rig()),
                        assembly.draws(), assembly.skin(), assembly.looks(), assembly.entity()));
            } else {
                anyBox = true;
            }
        }
        if (!placed.isEmpty()) {
            drawSurfaces(frame, placed, SurfacePass.OPAQUE);
            drawSurfaces(frame, placed, SurfacePass.CUTOUT);
            drawEmission(frame, placed);
        }
        if (anyBox) {
            drawBoxes(frame);
        }
    }

    @Override
    public void renderTranslucent(Frame frame) {
        List<Part> parts = new ArrayList<>();
        for (Assembly assembly : frame.assemblies()) {
            RenderAsset asset = assembly.asset();
            if (asset == null) {
                continue;
            }
            Placed placed = null;
            for (int rank = 0; rank < assembly.draws().size(); rank++) {
                GeometryTransfer.Draw draw = assembly.draws().get(rank);
                MeshLook look = asset.look(draw.mesh());
                if (look.pass() != SurfacePass.TRANSLUCENT || !look.visible() || NodeLooks.hidden(assembly.looks(), rank)) {
                    continue;
                }
                if (placed == null) {
                    placed = new Placed(asset,
                            BodyParts.of(AssemblyPlacement.of(frame.partialTick(), assembly.entity()), assembly.rig()),
                            assembly.draws(), assembly.skin(), assembly.looks(), assembly.entity());
                }
                parts.add(Part.of(placed, draw, rank, look, asset.albedo(draw.mesh())));
            }
        }
        if (parts.isEmpty()) {
            return;
        }
        double[] distances = new double[parts.size()];
        for (int rank = 0; rank < distances.length; rank++) {
            distances[rank] = squaredDistance(parts.get(rank), frame.camera());
        }
        // Dans l'ordre de profondeur, un lot par suite de surfaces de même type : changer de type
        // vide le lot, et le tri des quads ne vaut qu'au sein d'un lot.
        RenderType current = null;
        VertexConsumer out = null;
        List<Part> torn = new ArrayList<>();
        for (int rank : DepthOrder.farToNear(distances)) {
            Part part = parts.get(rank);
            boolean doubleSided = part.look().doubleSided();
            RenderType type = AxionRenderTypes.entity(
                    bound(part.region()),
                    EntityShader.of(SurfacePass.TRANSLUCENT, doubleSided),
                    doubleSided);
            if (type != current) {
                if (current != null) {
                    frame.buffers().endBatch(current);
                }
                current = type;
                out = frame.buffers().getBuffer(type);
            }
            drawPart(frame, part, out, false, Triangles.UNTORN);
            addTorn(torn, part);
        }
        frame.buffers().endBatch(current);
        // Les triangles déchirés viennent après : leur texture est une autre, donc un autre lot (ADR-246).
        drawTorn(frame, torn);
    }

    /**
     * {@return la distance au carré, de la caméra au centre d'un mesh posé}
     *
     * <p>Même chaîne que le dessin : transformation de repos du node dans le repère de son corps,
     * orientation du corps, position du corps relative à la caméra.
     */
    private static double squaredDistance(Part part, Vec3 camera) {
        float[] m = part.model();
        float[] c = part.look().center();
        // mat4x3 colonne-major (ADR-119) : trois axes puis la translation.
        Vector3f center = new Vector3f(
                m[0] * c[0] + m[3] * c[1] + m[6] * c[2] + m[9],
                m[1] * c[0] + m[4] * c[1] + m[7] * c[2] + m[10],
                m[2] * c[0] + m[5] * c[1] + m[8] * c[2] + m[11]);
        AssemblyPlacement at = part.at();
        at.rotation().transform(center);
        double x = at.x() - camera.x + center.x();
        double y = at.y() - camera.y + center.y();
        double z = at.z() - camera.z + center.z();
        return x * x + y * y + z * z;
    }

    /** Les surfaces d'une passe, passe 1 ou 2. */
    private static void drawSurfaces(Frame frame, List<Placed> placed, SurfacePass pass) {
        Map<RenderType, List<Part>> batches = new LinkedHashMap<>();
        for (Placed assembly : placed) {
            RenderAsset asset = assembly.asset();
            for (int rank = 0; rank < assembly.draws().size(); rank++) {
                GeometryTransfer.Draw draw = assembly.draws().get(rank);
                MeshLook look = asset.look(draw.mesh());
                if (look.pass() != pass || !look.visible() || NodeLooks.hidden(assembly.looks(), rank)) {
                    continue;
                }
                TextureRegion albedo = asset.albedo(draw.mesh());
                RenderType type = AxionRenderTypes.entity(
                        bound(albedo), EntityShader.of(pass, look.doubleSided()), look.doubleSided());
                batches.computeIfAbsent(type, unused -> new ArrayList<>())
                        .add(Part.of(assembly, draw, rank, look, albedo));
            }
        }
        drawBatches(frame, batches, false);
    }

    /**
     * Passe 5 : l'émission des surfaces qui émettent — leur texture d'émission, ou du blanc —,
     * additive, par-dessus.
     */
    private static void drawEmission(Frame frame, List<Placed> placed) {
        Map<RenderType, List<Part>> batches = new LinkedHashMap<>();
        for (Placed assembly : placed) {
            RenderAsset asset = assembly.asset();
            for (int rank = 0; rank < assembly.draws().size(); rank++) {
                GeometryTransfer.Draw draw = assembly.draws().get(rank);
                MeshLook look = asset.look(draw.mesh());
                if (!look.visible() || !asset.emits(draw.mesh()) || NodeLooks.hidden(assembly.looks(), rank)) {
                    continue;
                }
                TextureRegion emission = asset.emission(draw.mesh());
                RenderType type = AxionRenderTypes.entity(bound(emission), EntityShader.EYES, look.doubleSided());
                batches.computeIfAbsent(type, unused -> new ArrayList<>())
                        .add(Part.of(assembly, draw, rank, look, emission));
            }
        }
        drawBatches(frame, batches, true);
    }

    /** {@return la texture que lie le type de rendu : celle de la région, ou la neutre} */
    private static TextureBinding bound(TextureRegion region) {
        return region == null ? NEUTRAL : region.binding();
    }

    /**
     * Dessine des lots, un par type de rendu : alterner les types d'un mesh à l'autre viderait le
     * tampon partagé à chaque changement.
     *
     * @param emission vrai pour l'émission : couleur émissive, pleine lumière
     */
    private static void drawBatches(Frame frame, Map<RenderType, List<Part>> batches, boolean emission) {
        List<Part> torn = new ArrayList<>();
        for (Map.Entry<RenderType, List<Part>> batch : batches.entrySet()) {
            VertexConsumer out = frame.buffers().getBuffer(batch.getKey());
            for (Part part : batch.getValue()) {
                // R-1281 : un triangle dont les trois sommets sont déchirés passe au matériau du bord déchiré ; l'émission
                // du matériau d'origine ne le couvre plus.
                drawPart(frame, part, out, emission, Triangles.UNTORN);
                if (!emission) {
                    addTorn(torn, part);
                }
            }
            frame.buffers().endBatch(batch.getKey());
        }
        drawTorn(frame, torn);
    }

    /**
     * Quels triangles d'un mesh un dessin émet (R-1281, ADR-246).
     */
    private enum Triangles {
        /** Tous : le mesh n'a pas de matériau déchiré à montrer. */
        ALL,
        /** Ceux dont un sommet au moins n'est pas déchiré : le matériau d'origine ; tous, sans matériau déchiré. */
        UNTORN,
        /** Ceux dont les trois sommets sont déchirés : le matériau du bord déchiré. */
        TORN
    }

    /**
     * Ajoute à {@code torn} le dessin du matériau déchiré de {@code part}, s'il y en a un à montrer : le modèle en déclare
     * un et un sommet du mesh est déchiré.
     */
    private static void addTorn(List<Part> torn, Part part) {
        RenderAsset asset = part.assembly().asset();
        RenderAsset.TornLook look = asset.torn(part.draw().mesh());
        if (look == null || DeformClient.cpuTorn(
                DeformClient.preparedFor(part.assembly().entity()), asset, part.draw().mesh()) == null) {
            return;
        }
        torn.add(Part.of(part.assembly(), part.draw(), part.rank(), look.look(), look.albedo()));
    }

    /** Dessine les triangles déchirés : un lot par type de rendu, la texture du bord déchiré. */
    private static void drawTorn(Frame frame, List<Part> torn) {
        if (torn.isEmpty()) {
            return;
        }
        Map<RenderType, List<Part>> batches = new LinkedHashMap<>();
        for (Part part : torn) {
            boolean doubleSided = part.look().doubleSided();
            RenderType type = AxionRenderTypes.entity(
                    bound(part.region()), EntityShader.of(part.look().pass(), doubleSided), doubleSided);
            batches.computeIfAbsent(type, unused -> new ArrayList<>()).add(part);
        }
        for (Map.Entry<RenderType, List<Part>> batch : batches.entrySet()) {
            VertexConsumer out = frame.buffers().getBuffer(batch.getKey());
            for (Part part : batch.getValue()) {
                drawPart(frame, part, out, false, Triangles.TORN);
            }
            frame.buffers().endBatch(batch.getKey());
        }
    }

    /**
     * Dessine un mesh à la pose du corps qui porte son node, à sa transformation de repos dans le
     * repère de ce corps (ADR-151 D9) ; ou, skinné sur le CPU, à la racine de l'assembly (R-742).
     *
     * <p>Les types de rendu d'entité sont en quads : chaque triangle y entre comme un quad
     * dégénéré {@code (a, b, c, c)}, dont le second triangle n'a pas d'aire.
     *
     * @param emission vrai pour son émission : couleur émissive, pleine lumière
     * @param which les triangles à émettre : ceux du matériau d'origine ou ceux du bord déchiré (R-1281)
     */
    private static void drawPart(Frame frame, Part part, VertexConsumer out, boolean emission, Triangles which) {
        GeometryTransfer mesh = part.assembly().asset().mesh();
        GeometryTransfer.Mesh desc = mesh.meshes().get(part.draw().mesh());
        AssemblyPlacement at = part.at();
        MeshLook look = part.look();
        int light = emission || look.fullbright() ? LightTexture.FULL_BRIGHT : at.light();

        PoseStack pose = frame.pose();
        pose.pushPose();
        at.apply(pose, frame.camera());

        // mat4x3 colonne-major (ADR-119) : trois axes puis la translation. Le constructeur
        // de JOML prend lui aussi les colonnes dans l'ordre.
        float[] m = part.model();
        Matrix4f model = new Matrix4f(
                m[0], m[1], m[2], 0.0f,
                m[3], m[4], m[5], 0.0f,
                m[6], m[7], m[8], 0.0f,
                m[9], m[10], m[11], 1.0f);
        PoseStack.Pose last = pose.last();
        last.pose().mul(model);
        // Normales : inverse-transposée, juste même sous une échelle non uniforme.
        last.normal().mul(model.normal(new Matrix3f()));
        // Une transformation miroir retourne les faces : l'ordre des sommets la compense.
        boolean mirrored = model.determinant3x3() < 0.0f;

        Matrix4f position = last.pose();
        Matrix3f normal = last.normal();
        Vector3f scratch = new Vector3f();
        TextureRegion region = part.region();
        int[] indices = mesh.indices();
        int base = desc.vertexOffset();
        // Les sommets du repos, ou ceux que la palette a portés : ces derniers commencent au premier du mesh.
        Vertices vertices = new Vertices(mesh.positions(), mesh.normals(), 0, mesh.uvs());
        if (part.skinned()) {
            // Abîmé, le mesh se dessine découpé : ses sommets ajoutés suivent les os eux aussi.
            CpuSkinning.Skinned skinned = part.assembly().skin().mesh(mesh,
                    DeformClient.drawnMesh(part.assembly().entity(), part.draw().mesh()));
            vertices = new Vertices(skinned.positions(), skinned.normals(), base, mesh.uvs());
        }
        // C-68, R-1243 : le champ de déformation, après le skinning (R-792), sur le CPU et dans la limite que
        // render.vanilla_max_deformed_vertices laisse à la frame. Sans champ montré, rien n'est calculé (T-808).
        DeformClient.Prepared prepared = DeformClient.preparedFor(part.assembly().entity());
        if (prepared != null) {
            // R-1261 : les cibles de forme bougent le sommet au repos ; skinné, il les a reçues avant ses os.
            float[][] shaped = part.skinned() ? null : DeformClient.cpuShape(prepared, part.draw().mesh());
            if (shaped != null) {
                vertices = new Vertices(shaped[0], shaped[1], base, mesh.uvs());
            }
            float[][] moved = DeformClient.cpuMesh(prepared, part.assembly().asset(), part.draw().mesh(),
                    part.draw().node(), part.draw().nodeFlags(), part.skinned(), vertices.positions(), vertices.normals(),
                    vertices.first());
            if (moved != null) {
                vertices = new Vertices(moved[0], moved[1], base, mesh.uvs());
                // ADR-234 D11 : abîmé, le mesh se dessine découpé à la maille du champ, sur les mêmes sommets.
                desc = mesh.meshes().get(prepared.asset().drawn(part.draw().mesh()));
            }
        }
        int end = desc.indexOffset() + desc.indexCount();
        // R-1281 : les sommets déchirés ; sans matériau déchiré déclaré, rien ne change de matériau.
        boolean[] torn = which == Triangles.ALL || part.assembly().asset().torn(part.draw().mesh()) == null
                ? null
                : DeformClient.cpuTorn(prepared, part.assembly().asset(), part.draw().mesh());
        if (which == Triangles.TORN && torn == null) {
            pose.popPose();
            return;
        }
        // ADR-217 D6 : la texture qui défile (une bande de chenille) décale les coordonnées avant la tuile.
        float[] scroll = NodeLooks.scroll(part.assembly().looks(), part.rank());
        for (int i = desc.indexOffset(); i < end; i += 3) {
            int a = indices[i];
            int b = indices[i + 1];
            int c = indices[i + 2];
            // Trois sommets déchirés : le triangle est de bord déchiré ; un seul intact, et il garde son matériau.
            if (TornMaterials.skips(torn, a, b, c, which == Triangles.TORN)) {
                continue;
            }
            if (mirrored) {
                int swap = b;
                b = c;
                c = swap;
            }
            // ADR-163 D3 : la couleur multipliée par la teinte du dessin, et par son émission pour la passe 5.
            float[] looks = part.assembly().looks();
            int colorA = NodeLooks.tinted(emission ? look.emissiveColor() : look.colorOf(a), looks, part.rank(), emission);
            int colorB = NodeLooks.tinted(emission ? look.emissiveColor() : look.colorOf(b), looks, part.rank(), emission);
            int colorC = NodeLooks.tinted(emission ? look.emissiveColor() : look.colorOf(c), looks, part.rank(), emission);
            vertex(out, position, normal, scratch, vertices, region, scroll, base + a, colorA, light);
            vertex(out, position, normal, scratch, vertices, region, scroll, base + b, colorB, light);
            vertex(out, position, normal, scratch, vertices, region, scroll, base + c, colorC, light);
            vertex(out, position, normal, scratch, vertices, region, scroll, base + c, colorC, light);
        }
        pose.popPose();
    }

    /**
     * Les sommets d'un mesh à émettre.
     *
     * @param positions positions, trois flottants par sommet
     * @param normals normales, de même
     * @param first le sommet qu'occupe la première place de ces deux tableaux : zéro s'ils sont ceux de la
     *     géométrie, le premier du mesh s'il a été skinné
     * @param uvs coordonnées de texture de la géométrie, deux flottants par sommet
     */
    private record Vertices(float[] positions, float[] normals, int first, float[] uvs) {}

    /**
     * Émet un sommet.
     *
     * @param region place de l'image dans la texture liée ; {@code null} pour la texture neutre
     * @param scroll le décalage de texture du dessin, {@code {u, v}}, avant la tuile
     * @param vertex rang du sommet dans le tableau des sommets
     * @param color couleur ARGB du sommet
     */
    private static void vertex(
            VertexConsumer out,
            Matrix4f position,
            Matrix3f normal,
            Vector3f scratch,
            Vertices vertices,
            TextureRegion region,
            float[] scroll,
            int vertex,
            int color,
            int light) {
        float[] positions = vertices.positions();
        float[] normals = vertices.normals();
        float[] uvs = vertices.uvs();
        int at = vertex - vertices.first();

        // Le format d'entité stocke la normale sur trois octets, sans la renormaliser : elle
        // doit sortir unitaire de la transformation.
        scratch.set(normals[at * 3], normals[at * 3 + 1], normals[at * 3 + 2]).mul(normal);
        if (scratch.lengthSquared() < MIN_NORMAL_LENGTH_SQUARED) {
            scratch.set(0.0f, 1.0f, 0.0f).mul(normal);
        }
        scratch.normalize();

        float u = uvs[vertex * 2] + scroll[0];
        float v = uvs[vertex * 2 + 1] + scroll[1];
        if (region != null) {
            u = region.u(u);
            v = region.v(v);
        }
        out.vertex(position, positions[at * 3], positions[at * 3 + 1], positions[at * 3 + 2])
                .color((color >>> 16) & 0xFF, (color >>> 8) & 0xFF, color & 0xFF, color >>> 24)
                .uv(u, v)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(light)
                .normal(scratch.x(), scratch.y(), scratch.z())
                .endVertex();
    }

    /**
     * Les masques d'eau de l'image (ADR-213 D8) : les dessins déclarés n'écrivent que la profondeur, par le type de
     * rendu du masque du bateau de Minecraft, pour que l'eau dessinée ensuite ne traverse pas l'intérieur d'une coque.
     * Quel que soit le backend des surfaces, ils passent par les tampons de Minecraft.
     *
     * @param frame l'image
     * @param masks pour chaque assembly de {@code frame.assemblies()}, le drapeau de chacun de ses dessins, ou
     *     {@code null}
     */
    static void drawWaterMasks(Frame frame, List<boolean[]> masks) {
        RenderType type = RenderType.waterMask();
        VertexConsumer out = null;
        for (int index = 0; index < frame.assemblies().size() && index < masks.size(); index++) {
            boolean[] flags = masks.get(index);
            Assembly assembly = frame.assemblies().get(index);
            RenderAsset asset = assembly.asset();
            if (flags == null || asset == null) {
                continue;
            }
            Placed placed = new Placed(asset,
                    BodyParts.of(AssemblyPlacement.of(frame.partialTick(), assembly.entity()), assembly.rig()),
                    assembly.draws(), assembly.skin(), null, assembly.entity());
            for (int rank = 0; rank < assembly.draws().size() && rank < flags.length; rank++) {
                if (!flags[rank]) {
                    continue;
                }
                GeometryTransfer.Draw draw = assembly.draws().get(rank);
                if (out == null) {
                    out = frame.buffers().getBuffer(type);
                }
                drawPart(frame, Part.of(placed, draw, rank, asset.look(draw.mesh()), null), out, false, Triangles.ALL);
            }
        }
        if (out != null) {
            frame.buffers().endBatch(type);
        }
    }

    /** Boîtes de repli des assemblies sans géométrie prête, en un lot. */
    private static void drawBoxes(Frame frame) {
        RenderType type = RenderType.debugQuads();
        VertexConsumer out = frame.buffers().getBuffer(type);
        for (Assembly assembly : frame.assemblies()) {
            if (assembly.asset() == null) {
                drawBox(frame, assembly.entity(), out);
            }
        }
        frame.buffers().endBatch(type);
    }

    private static void drawBox(Frame frame, AxionEntity assembly, VertexConsumer out) {
        AssemblyPlacement at = AssemblyPlacement.of(frame.partialTick(), assembly);
        float half = assembly.getBbWidth() / 2.0f;
        float height = assembly.getBbHeight();

        int level = Math.max(LightTexture.block(at.light()), LightTexture.sky(at.light()));
        float light = MIN_LIGHT + (1.0f - MIN_LIGHT) * level / 15.0f;

        PoseStack pose = frame.pose();
        pose.pushPose();
        at.apply(pose, frame.camera());
        Matrix4f m = pose.last().pose();

        float x0 = -half;
        float x1 = half;
        float z0 = -half;
        float z1 = half;
        float y0 = 0.0f;
        float y1 = height;

        quad(out, m, light * SHADE_TOP, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0);
        quad(out, m, light * SHADE_BOTTOM, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
        quad(out, m, light * SHADE_Z, x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0);
        quad(out, m, light * SHADE_Z, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
        quad(out, m, light * SHADE_X, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
        quad(out, m, light * SHADE_X, x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1);

        pose.popPose();
    }

    private static void quad(
            VertexConsumer out,
            Matrix4f m,
            float shade,
            float ax, float ay, float az,
            float bx, float by, float bz,
            float cx, float cy, float cz,
            float dx, float dy, float dz) {
        float r = RED * shade;
        float g = GREEN * shade;
        float b = BLUE * shade;
        out.vertex(m, ax, ay, az).color(r, g, b, 1.0f).endVertex();
        out.vertex(m, bx, by, bz).color(r, g, b, 1.0f).endVertex();
        out.vertex(m, cx, cy, cz).color(r, g, b, 1.0f).endVertex();
        out.vertex(m, dx, dy, dz).color(r, g, b, 1.0f).endVertex();
    }

    /**
     * Une assembly prête, ses corps posés une fois pour la frame (ADR-151 D9), et sa palette d'os pour le
     * skinning sur le CPU, ou {@code null} (R-742) ; et son entité, que lit la déformation (C-68).
     */
    private record Placed(RenderAsset asset, BodyParts bodies, List<GeometryTransfer.Draw> draws, CpuSkinning skin,
            float[] looks, AxionEntity entity) {

        /** {@return vrai si ce dessin se skinne : son mesh l'est, et l'assembly porte une palette} */
        boolean skinned(GeometryTransfer.Draw draw) {
            return skin != null && asset.mesh().meshes().get(draw.mesh()).has(GeometryTransfer.MESH_SKINNED);
        }
    }

    /**
     * Un mesh à dessiner : son assembly, son dessin au repos, son apparence, où lire sa texture pour ce
     * dessin — albedo ou émission ; {@code null} pour la texture neutre —, la pose de son corps et sa
     * transformation de repos dans le repère de ce corps ; s'il se skinne, la racine et l'identité.
     */
    private record Part(
            Placed assembly, GeometryTransfer.Draw draw, int rank, MeshLook look, TextureRegion region,
            AssemblyPlacement at, float[] model, boolean skinned) {

        static Part of(Placed assembly, GeometryTransfer.Draw draw, int rank, MeshLook look, TextureRegion region) {
            if (assembly.skinned(draw)) {
                return new Part(assembly, draw, rank, look, region, assembly.bodies().assembly(), SKINNED_REST, true);
            }
            return new Part(assembly, draw, rank, look, region, assembly.bodies().at(draw),
                    assembly.bodies().model(draw), false);
        }
    }
}
