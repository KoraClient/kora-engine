#version 330 core

#ifdef LEGACY
#extension GL_EXT_gpu_shader4 : require
#endif

#import <sodium:include/fog.glsl>
#import <sodium:include/terrain_sampling.glsl>

in vec4 v_Color;
in vec4 v_RdhFactor;
in vec2 v_QuadCoord;
in vec2 v_TexCoord;

#if defined(KORA_VANILLA_ORDER) && defined(USE_FOG_POSTMODERN)
flat in float v_ChunkVisibility;
#elif defined(USE_FOG) && defined(CHUNK_FADE_IN_DURATION_MS) && CHUNK_FADE_IN_DURATION_MS > 0
in float v_ChunkAgeMs;
#endif

in float v_MaterialMipBias;
#ifdef USE_FRAGMENT_DISCARD
#ifdef KORA_VANILLA_ORDER
flat in float v_MaterialAlphaCutoff;
#else
in float v_MaterialAlphaCutoff;
#endif
#endif

#if defined(USE_FOG_POSTMODERN)
in float v_SphericalFragDistance;
in float v_CylindricalFragDistance;
#elif defined(USE_FOG)
in float v_FragDistance;
#endif

uniform sampler2D u_BlockTex; // The block texture

uniform int u_FogShape;
uniform vec4 u_FogColor; // The color of the shader fog

#ifdef USE_FOG_SMOOTH
uniform float u_FogStart; // The starting position of the shader fog
uniform float u_FogEnd; // The ending position of the shader fog
#endif

#ifdef USE_FOG_POSTMODERN
uniform float u_RenderDistFogStart;
uniform float u_RenderDistFogEnd;
uniform float u_EnvFogStart;
uniform float u_EnvFogEnd;
#endif

#if defined(USE_FOG_EXP) || defined(USE_FOG_EXP2)
uniform float u_FogDensity; // The density of the shader fog
#endif

#ifndef LEGACY
out vec4 fragColor; // The output fragment for the color framebuffer
#else
#define fragColor gl_FragColor
#endif

void main() {
#if defined(KORA_VANILLA_ORDER) && defined(USE_FOG_POSTMODERN)
    // Kora: terrain.fsh's arithmetic in its order (KoraFlags.VANILLA_ORDER): the sample times the vertex color, the
    // fade's mix of all four channels with the fog's color by the section's visibility (flat, as vanilla's uniform:
    // worked out from the age here, the compiler folded its division into the mix), the cutout test on that color's
    // alpha, then the fog. Upstream's order came out a last bit apart from vanilla's on NVIDIA's driver at every pixel,
    // a level apart after rounding at a few (TerrainCheck, docs/close/PHASE1.md 22)
    vec4 color = _sample_terrain(u_BlockTex, v_TexCoord, v_MaterialMipBias) * v_Color;
    color = mix(u_FogColor * vec4(1, 1, 1, color.a), color, v_ChunkVisibility);
#ifdef USE_FRAGMENT_DISCARD
    if (color.a < v_MaterialAlphaCutoff) {
        discard;
    }
#endif
    float fogValue = max(_linearFogValue(v_SphericalFragDistance, u_EnvFogStart, u_EnvFogEnd),
                         _linearFogValue(v_CylindricalFragDistance, u_RenderDistFogStart, u_RenderDistFogEnd));
    fragColor = vec4(mix(color.rgb, u_FogColor.rgb, fogValue * u_FogColor.a), color.a);
#else
    vec4 diffuseColor = _sample_terrain(u_BlockTex, v_TexCoord, v_MaterialMipBias);

#ifdef USE_FRAGMENT_DISCARD
    if (diffuseColor.a < v_MaterialAlphaCutoff) {
        discard;
    }
#endif

    vec4 m_color = v_Color;
#ifdef CELERITAS_BILINEAR_QUAD_COLOR
    // Apply correction factor to make the resulting color very close to what true bilinear interpolation would obtain
    // min(x, y) * (1 - max(x, y)) == min(x, y) - (x * y)
    // Kora: off, so a quad's colors (smooth lighting) vary across its two triangles as vanilla's do.
    float correctionWeight = min(v_QuadCoord.x, v_QuadCoord.y)
            - (v_QuadCoord.x * v_QuadCoord.y);
    m_color += v_RdhFactor * correctionWeight;
#endif

    // Apply per-vertex color. AO shade is applied ahead of time on the CPU.
    diffuseColor *= m_color;

#ifdef USE_FOG

#if defined(CHUNK_FADE_IN_DURATION_MS) && CHUNK_FADE_IN_DURATION_MS > 0
    // Make chunk fade in over a short duration
    diffuseColor = vec4(mix(u_FogColor.rgb, diffuseColor.rgb, (clamp(v_ChunkAgeMs, 0, CHUNK_FADE_IN_DURATION_MS) / CHUNK_FADE_IN_DURATION_MS)), diffuseColor.a);
#endif

#if defined(USE_FOG_POSTMODERN)
    float fogValue = max(_linearFogValue(v_CylindricalFragDistance, u_RenderDistFogStart, u_RenderDistFogEnd),
                         _linearFogValue(v_SphericalFragDistance, u_EnvFogStart, u_EnvFogEnd));

    fragColor = vec4(mix(diffuseColor.rgb, u_FogColor.rgb, fogValue * u_FogColor.a), diffuseColor.a);
#else // Legacy fog
    float fragDistance;
    if (u_FogShape == FOG_SHAPE_PLANAR) {
        fragDistance = gl_FragCoord.z / gl_FragCoord.w;
    } else {
        fragDistance = v_FragDistance;
    }
#if defined(USE_FOG_EXP2)
    fragColor = _exp2Fog(diffuseColor, fragDistance, u_FogColor, u_FogDensity);
#elif defined(USE_FOG_EXP)
    fragColor = _expFog(diffuseColor, fragDistance, u_FogColor, u_FogDensity);
#elif defined(USE_FOG_SMOOTH)
    fragColor = _linearFog(diffuseColor, fragDistance, u_FogColor, u_FogStart, u_FogEnd);
#endif
#endif

#else // No fog
    fragColor = diffuseColor;
#endif
#endif
}
