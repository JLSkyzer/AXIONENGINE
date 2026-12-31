#version 330 core
// Sommets des surfaces d'AXION (C-63, ADR-127 §4-5) : format GPU du §19.4 (48 octets), bloc
// d'instance de 88 octets, diviseur 1 (InstanceLayout). Positions relatives à la caméra.

layout(location = 0) in vec3 a_position;
layout(location = 1) in vec4 a_normal;
layout(location = 2) in vec4 a_tangent;
layout(location = 3) in vec2 a_uv0;
layout(location = 5) in vec4 a_color;

layout(location = 9) in vec4 i_row0;
layout(location = 10) in vec4 i_row1;
layout(location = 11) in vec4 i_row2;
layout(location = 12) in vec4 i_tint;
layout(location = 13) in ivec2 i_lightmap;

#if defined(SKINNED) || defined(DEFORMED)
// Le bloc d'instance : palette, déformation, décalques, drapeaux (InstanceLayout, ADR-127 §9).
layout(location = 14) in uvec4 i_offsets;
#endif

#ifdef SKINNED
// Skinning (C-66, ADR-155) : quatre os par sommet, leurs poids en UNORM8 de somme 1 (R-140). La palette
// porte un mat4x3 par os, ses colonnes x, y, z puis sa translation, soit trois vec4 ; le premier vec4 de
// celle de l'instance est le premier mot de son bloc (palette_offset, R-780). Elle est dans un TBO
// (R-790), ou, en repli, dans la page d'un UBO que le dessin a liée (H-04).
layout(location = 6) in uvec4 a_bones;
layout(location = 7) in vec4 a_weights;

uniform samplerBuffer u_palette;
uniform int u_palette_ubo;
layout(std140) uniform AxionPalette {
    vec4 u_palette_page[1024];
};

vec4 palette_texel(int index) {
    return u_palette_ubo == 1 ? u_palette_page[index] : texelFetch(u_palette, index);
}

mat4 bone(uint index) {
    int at = int(i_offsets.x) + int(index) * 3;
    vec4 a = palette_texel(at);
    vec4 b = palette_texel(at + 1);
    vec4 c = palette_texel(at + 2);
    return mat4(vec4(a.xyz, 0.0), vec4(a.w, b.xy, 0.0), vec4(b.zw, c.x, 0.0), vec4(c.yzw, 1.0));
}
#endif

#ifdef MORPHED
// Cibles de forme (R-1261, ADR-247) : MorphAsset. D'abord un texel par sommet, du premier que l'une des cibles bouge au dernier :
// le rang de son premier déplacement et leur nombre ; puis deux texels par déplacement : la position et le rang de la cible, la
// normale. La cible bouge le sommet au repos, avant les os et le champ, comme le veut glTF.
uniform samplerBuffer u_morph;
// x : ce qu'il faut ajouter à gl_VertexID pour avoir la place du sommet dans l'en-tête ; y : les sommets de l'en-tête.
uniform ivec2 u_morph_range;
uniform vec4 u_morph_weights[16];

void morph(inout vec3 position, inout vec3 normal) {
    int at = gl_VertexID + u_morph_range.x;
    if (at < 0 || at >= u_morph_range.y) {
        return;
    }
    ivec2 list = ivec2(texelFetch(u_morph, at).xy);
    if (list.y == 0) {
        return;
    }
    vec3 turned = normal;
    for (int rank = 0; rank < list.y; rank++) {
        vec4 move = texelFetch(u_morph, list.x + rank * 2);
        int target = int(move.w);
        float weight = u_morph_weights[target >> 2][target & 3];
        position += weight * move.xyz;
        turned += weight * texelFetch(u_morph, list.x + rank * 2 + 1).xyz;
    }
    float size = length(turned);
    if (size > 0.0) {
        normal = turned / size;
    }
}
#endif

#ifdef DEFORMED
// Déformation continue (C-68, ADR-239, 14.2 et 14.6) : le champ de nœuds d'un lattice FFD trilinéaire par région.
// Le sommet porte sa région et son poids def_w (a_region) ; le bloc d'instance, le décalage de la table de ses régions
// (i_offsets.y, deform_offset). Le champ plastique est un TBO RGBA8I (entiers signés : RGBA8_SNORM n'est pas un format de TBO), l'élastique un TBO RGBA16F ; les résidus
// par sommet, sous DEFORMED_RESIDUAL, un TBO RG32UI trié par rang de sommet. Les nœuds d'une région se suivent :
// le nœud n est le texel base + n. Les huit nœuds d'une cellule servent au déplacement D et au gradient F.
layout(location = 8) in uvec2 a_region;

uniform isamplerBuffer u_deform_plastic;
uniform samplerBuffer u_deform_elastic;
#ifdef DEFORMED_RESIDUAL
uniform usamplerBuffer u_deform_residual;
#endif
// Du sommet à l'espace de sa part : les lignes 0 à 2 sont [M | t] ; l'inverse, M⁻¹, est aux lignes 3 à 5.
uniform vec4 u_deform_m[6];
// Le rang du sommet dans l'asset est gl_VertexID + u_deform_vertex_bias.
uniform int u_deform_vertex_bias;
// 0 : le node porte NO_DEFORM_NORMALS (R-1202), normales et tangentes restent celles de l'asset.
uniform int u_deform_normals;

// DeformRegionTable : 96 octets. grid = A·p + b en nœuds ; shape = résolution x, y, z puis drapeaux (1 élastique,
// 2 résidus, 4 sans champ) ; base = premiers texels plastique, élastique, résidus puis nombre de résidus ;
// params.x = pas de quantification.
struct DeformRegion {
    vec4 grid[3];
    uvec4 shape;
    uvec4 base;
    vec4 params;
};
layout(std140) uniform AxionDeform {
    DeformRegion u_regions[682];
};

#ifdef DEFORMED_TORN
// R-1281, ADR-246 : 1 si le résidu du sommet porte le drapeau de déchirure (bit 0 de l'octet 7 de l'entrée, bits 24 à 31 de
// entry.y), sinon 0. Le fragment ne prend le matériau du bord déchiré que si ses trois sommets le sont.
float g_torn = 0.0;
#endif

void deform(inout vec3 position, inout vec3 normal, inout vec3 tangent, float weight) {
    DeformRegion r = u_regions[i_offsets.y + a_region.x];
    if ((r.shape.w & 4u) != 0u) {
        return;
    }
    mat3 to_part = transpose(mat3(u_deform_m[0].xyz, u_deform_m[1].xyz, u_deform_m[2].xyz));
    mat3 from_part = transpose(mat3(u_deform_m[3].xyz, u_deform_m[4].xyz, u_deform_m[5].xyz));
    vec3 part = to_part * position + vec3(u_deform_m[0].w, u_deform_m[1].w, u_deform_m[2].w);

    // La cellule, bornée à la boîte : un sommet au-delà prend la cellule la plus proche, ramené à son bord.
    vec3 grid = vec3(dot(r.grid[0].xyz, part) + r.grid[0].w, dot(r.grid[1].xyz, part) + r.grid[1].w,
            dot(r.grid[2].xyz, part) + r.grid[2].w);
    vec3 high = vec3(r.shape.xyz) - 1.0;
    vec3 inside = clamp(grid, vec3(0.0), high);
    vec3 cell = min(floor(inside), high - 1.0);
    vec3 at = inside - cell;
    uint row = r.shape.x;
    uint slab = r.shape.x * r.shape.y;
    uint first = uint(cell.x) + row * uint(cell.y) + slab * uint(cell.z);

    // Huit lectures par couche, partagées entre D et F (R-1241).
    vec3 d[8];
    for (int c = 0; c < 8; c++) {
        uint node = first + uint(c & 1) + row * uint((c >> 1) & 1) + slab * uint((c >> 2) & 1);
        vec3 value = vec3(texelFetch(u_deform_plastic, int(r.base.x + node)).xyz) * r.params.x;
        if ((r.shape.w & 1u) != 0u) {
            value += texelFetch(u_deform_elastic, int(r.base.y + node)).xyz;
        }
        d[c] = value;
    }
    vec3 moved = vec3(0.0);
    for (int c = 0; c < 8; c++) {
        float share = 1.0;
        share *= (c & 1) != 0 ? at.x : 1.0 - at.x;
        share *= (c & 2) != 0 ? at.y : 1.0 - at.y;
        share *= (c & 4) != 0 ? at.z : 1.0 - at.z;
        moved += d[c] * share;
    }
    // La pente du déplacement le long de chaque axe de la boîte.
    vec3 slope[3];
    for (int axis = 0; axis < 3; axis++) {
        int bit = 1 << axis;
        vec3 total = vec3(0.0);
        for (int c = 0; c < 8; c++) {
            if ((c & bit) != 0) {
                continue;
            }
            float share = 1.0;
            if (axis != 0) {
                share *= (c & 1) != 0 ? at.x : 1.0 - at.x;
            }
            if (axis != 1) {
                share *= (c & 2) != 0 ? at.y : 1.0 - at.y;
            }
            if (axis != 2) {
                share *= (c & 4) != 0 ? at.z : 1.0 - at.z;
            }
            total += (d[c | bit] - d[c]) * share;
        }
        slope[axis] = total;
    }
    position += weight * (from_part * moved);

#ifdef DEFORMED_RESIDUAL
    if ((r.shape.w & 2u) != 0u) {
        uint wanted = uint(gl_VertexID + u_deform_vertex_bias);
        int low = 0;
        int top = int(r.base.w) - 1;
        for (int probe = 0; probe < 16 && low <= top; probe++) {
            int mid = (low + top) >> 1;
            uvec4 entry = texelFetch(u_deform_residual, int(r.base.z) + mid);
            if (entry.x == wanted) {
                int bits = int(entry.y);
                ivec3 q = ivec3((bits << 24) >> 24, (bits << 16) >> 24, (bits << 8) >> 24);
                position += from_part * (vec3(q) * r.params.x);
#ifdef DEFORMED_TORN
                g_torn = float((bits >> 24) & 1);
#endif
                break;
            }
            if (entry.x < wanted) {
                low = mid + 1;
            } else {
                top = mid - 1;
            }
        }
    }
#endif

    if (u_deform_normals == 0) {
        return;
    }
    // F = I + w · M⁻¹ (Σ pente ⊗ ligne) M ; n' = cof(F)·n, t' = F·t (R-1200). det F ≤ 0 : le repos est gardé (R-1201).
    mat3 gradient = mat3(
            slope[0] * r.grid[0].x + slope[1] * r.grid[1].x + slope[2] * r.grid[2].x,
            slope[0] * r.grid[0].y + slope[1] * r.grid[1].y + slope[2] * r.grid[2].y,
            slope[0] * r.grid[0].z + slope[1] * r.grid[1].z + slope[2] * r.grid[2].z);
    mat3 f = mat3(1.0) + weight * (from_part * gradient * to_part);
    vec3 ca = cross(f[1], f[2]);
    vec3 cb = cross(f[2], f[0]);
    vec3 cc = cross(f[0], f[1]);
    float determinant = dot(f[0], ca);
    vec3 turned = mat3(ca, cb, cc) * normal;
    float length_turned = length(turned);
    if (determinant > 0.0 && length_turned > 0.0) {
        normal = turned / length_turned;
        vec3 pushed = f * tangent;
        float length_pushed = length(pushed);
        if (length_pushed > 0.0) {
            tangent = pushed / length_pushed;
        }
    }
}
#endif

uniform mat4 u_projection;
uniform mat4 u_view;
// Plage des UV du mesh : début, étendue (ADR-122 §4) ; puis tuile de la texture : décalage u, v,
// échelle u, v (TextureRegion).
uniform vec2 u_uv_range;
uniform vec4 u_uv_region;
// Décalage de texture du dessin, en unités de texture (ADR-217 D6) : la bande d'une chenille qui défile.
uniform vec2 u_uv_scroll;
// 1 si le matériau porte VERTEX_COLOR : la couleur des sommets module l'albedo.
uniform int u_vertex_color;

// Les trois programmes partagent ces sommets : l'émission retombe exactement sur la profondeur que
// la surface a écrite.
invariant gl_Position;

out vec3 v_position;
out vec3 v_normal;
// Tangente du repère des cartes de normales, et son sens (w), en axes du monde.
out vec4 v_tangent;
out vec2 v_uv;
// Coordonnées dans la plage du mesh, avant toute tuile : chaque carte y applique la sienne.
out vec2 v_uv_raw;
out vec4 v_color;
out vec2 v_lightmap;
out float v_sky;
#ifdef DEFORMED_TORN
out float v_torn;
#endif

void main() {
    mat4 model = transpose(mat4(i_row0, i_row1, i_row2, vec4(0.0, 0.0, 0.0, 1.0)));
    vec3 position = a_position;
    vec3 normal = a_normal.xyz;
    vec3 tangent = a_tangent.xyz;
#ifdef MORPHED
    morph(position, normal);
#endif
#ifdef SKINNED
    // Le sommet d'abord porté par ses os, dans l'espace de l'asset ; puis l'instance le pose (R-792).
    mat4 skin = a_weights.x * bone(a_bones.x) + a_weights.y * bone(a_bones.y)
            + a_weights.z * bone(a_bones.z) + a_weights.w * bone(a_bones.w);
    position = (skin * vec4(position, 1.0)).xyz;
    normal = mat3(skin) * normal;
    tangent = mat3(skin) * tangent;
#endif
#ifdef DEFORMED
    // Puis le champ de déformation, sur la position skinnée : le creux ne suit pas les os (R-792).
    if (a_region.x != 255u) {
        deform(position, normal, tangent, float(a_region.y) / 255.0);
    }
#endif
    vec4 relative = model * vec4(position, 1.0);
    v_position = relative.xyz;
    gl_Position = u_projection * u_view * relative;
    // Inverse-transposée : une normale juste sous une échelle non uniforme.
    v_normal = transpose(inverse(mat3(model))) * normal;
    v_tangent = vec4(mat3(model) * tangent, a_tangent.w);
    vec2 uv = u_uv_range.x + a_uv0 * u_uv_range.y + u_uv_scroll;
    v_uv = u_uv_region.xy + uv * u_uv_region.zw;
    v_uv_raw = uv;
    v_color = (u_vertex_color == 1 ? a_color : vec4(1.0)) * i_tint;
    // Comme Minecraft : niveaux × 16, lus au centre des texels de la lightmap.
    v_lightmap = clamp(vec2(i_lightmap) / 256.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
    v_sky = clamp(float(i_lightmap.y) / 240.0, 0.0, 1.0);
#ifdef DEFORMED_TORN
    v_torn = g_torn;
#endif
}
