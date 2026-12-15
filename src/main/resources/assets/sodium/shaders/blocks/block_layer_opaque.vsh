#version 330 core

#ifdef LEGACY
#extension GL_EXT_gpu_shader4 : require
#endif

#import <sodium:include/fog.glsl>
#import <sodium:include/chunk_vertex.glsl>
#import <sodium:include/chunk_matrices.glsl>
#import <sodium:include/chunk_material.glsl>
#import <sodium:include/terrain_lighting.glsl>

// Avoid z-fighting between the solid and cutout copies of this program
// Kora: not with KORA_NO_INVARIANT (the default on NVIDIA's driver, KoraFlags.terrainInvariant): vanilla's terrain.vsh
// declares none, and NVIDIA places the same expression a last bit apart with it; the two programs' positions are the
// same without it there
#ifndef KORA_NO_INVARIANT
invariant gl_Position;
#endif

out vec4 v_Color;
out vec4 v_RdhFactor;
out vec2 v_QuadCoord;
out vec2 v_TexCoord;

#if defined(KORA_VANILLA_ORDER) && defined(USE_FOG_POSTMODERN)
// Kora: the section's visibility, one value for the draw as vanilla's ChunkVisibility (KoraFlags.VANILLA_ORDER)
flat out float v_ChunkVisibility;
#elif defined(USE_FOG) && defined(CHUNK_FADE_IN_DURATION_MS) && CHUNK_FADE_IN_DURATION_MS > 0
out float v_ChunkAgeMs;
#endif

out float v_MaterialMipBias;
#ifdef USE_FRAGMENT_DISCARD
#ifdef KORA_VANILLA_ORDER
// Kora: the cutout's threshold exactly the material's, as vanilla's ALPHA_CUTOUT (interpolated, it could land a last
// bit off it)
flat out float v_MaterialAlphaCutoff;
#else
out float v_MaterialAlphaCutoff;
#endif
#endif

#if defined(USE_FOG_POSTMODERN)
out float v_SphericalFragDistance;
out float v_CylindricalFragDistance;
#elif defined(USE_FOG)
out float v_FragDistance;
#endif

uniform int u_FogShape;

uniform vec3 u_RegionOffset;

#ifdef KORA_VANILLA_TRANSFORM
// Kora: the camera's offset within its block, (float) (block - camera), as vanilla's CameraOffset; u_RegionOffset is then
// the region's offset from the camera's block, whole blocks (KoraFlags.VANILLA_TRANSFORM)
uniform vec3 u_CameraOffset;
#endif

#if defined(USE_FOG) && defined(CHUNK_FADE_IN_DURATION_MS) && CHUNK_FADE_IN_DURATION_MS > 0
uniform float celeritas_ChunkAges[REGION_SIZE];
#endif

void main() {
    _vert_init();

    // Transform the chunk-local vertex position into world model space
    vec3 translation = u_RegionOffset + _get_draw_translation(_draw_id);
#ifdef KORA_VANILLA_TRANSFORM
    // Kora: in terrain.vsh's order, Position + (ChunkPosition - CameraBlockPos) + CameraOffset: the vertex plus its
    // section's whole-block offset from the camera's block (exact), then the camera's offset within its block
    vec3 position = _vert_position + translation + u_CameraOffset;
#else
    vec3 position = _vert_position + translation;
#endif

#if defined(USE_FOG_POSTMODERN)
    v_SphericalFragDistance = getFragDistance(FOG_SHAPE_SPHERICAL, position);
    v_CylindricalFragDistance = getFragDistance(FOG_SHAPE_CYLINDRICAL, position);
#elif defined(USE_FOG)
    v_FragDistance = getFragDistance(u_FogShape, position);
#endif

    // Transform the vertex position into model-view-projection space
    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(position, 1.0);

    // Add the light color to the vertex color, and pass the texture coordinates to the fragment shader
    vec4 lightColor = _light_color(_vert_tex_light_coord);
    v_Color = _vert_color * lightColor;
    v_RdhFactor = _vert_lit_rdh_factor(lightColor);

    int corner = _vert_corner;
    v_QuadCoord = vec2(corner >= 2 ? 1.0 : 0.0,
            corner == 1 || corner == 2 ? 1.0 : 0.0);
    v_TexCoord = _vert_tex_diffuse_coord;

    v_MaterialMipBias = _material_mip_bias(_material_params);
#ifdef USE_FRAGMENT_DISCARD
    v_MaterialAlphaCutoff = _material_alpha_cutoff(_material_params);
#endif
#if defined(KORA_VANILLA_ORDER) && defined(USE_FOG_POSTMODERN)
#if defined(CHUNK_FADE_IN_DURATION_MS) && CHUNK_FADE_IN_DURATION_MS > 0
    // Kora: exactly 1 once faded in, as vanilla's clamped visibility; vanilla mixes by it even then
    float age = celeritas_ChunkAges[_draw_id];
    v_ChunkVisibility = age >= float(CHUNK_FADE_IN_DURATION_MS) ? 1.0 : max(age, 0.0) / float(CHUNK_FADE_IN_DURATION_MS);
#else
    v_ChunkVisibility = 1.0;
#endif
#elif defined(USE_FOG) && defined(CHUNK_FADE_IN_DURATION_MS) && CHUNK_FADE_IN_DURATION_MS > 0
    v_ChunkAgeMs = celeritas_ChunkAges[_draw_id];
#endif
}
