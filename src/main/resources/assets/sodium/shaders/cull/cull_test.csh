#version 430 core

// Kora: GPU occlusion culling (GpuOcclusionCuller). Tests each command's section against the depth pyramid of what the
// opaque passes have drawn so far (the sections the last test found visible), and writes the second draw lists: for an
// opaque item the commands of sections now visible that weren't drawn yet, for a later pass's item those of every
// section now visible, compacted in order into the item's range with the item's count, as cull_select writes the first.
// Each section's result goes to the next visibility buffer. A section counts as hidden only when its whole box, grown
// by a block, lies behind everything drawn over it, so nothing that shows is left out. One work group per item.

layout(local_size_x = 64) in;

layout(std430, binding = 0) readonly buffer Sources {
    uint sources[];
};

layout(std430, binding = 1) readonly buffer Items {
    uvec4 items[];
};

// Each region's origin relative to the camera, by region id (written for the regions drawn this frame).
layout(std430, binding = 2) readonly buffer Regions {
    vec4 regionOrigins[];
};

// What the first phase drew: the last test's visibility, by region id * 256 + section.
layout(std430, binding = 3) readonly buffer DrawnVisibility {
    uint drawn[];
};

layout(std430, binding = 4) writeonly buffer NextVisibility {
    uint visibleNext[];
};

layout(std430, binding = 5) writeonly buffer Draws {
    uint draws[];
};

layout(std430, binding = 6) writeonly buffer Counts {
    uint counts[];
};

// The depth pyramid: level 0 is half the depth buffer's size, each texel the farthest depth below it.
uniform sampler2D u_Pyramid;

uniform mat4 u_ViewProjection;
uniform ivec2 u_PyramidSize;
uniform int u_PyramidLevels;
uniform vec2 u_ScreenSize;

uniform uint u_PointersBase;
uniform uint u_BaseVertexBase;
uniform uint u_SectionsBase;
uniform uint u_CountsOffset;

// Models can reach a little past their block (and the depth has finite precision): the box is grown by this much.
const float MARGIN = 1.0;

// A box corner this close to the camera plane, or behind it, keeps the section: its projection isn't bounded.
const float NEAR_W = 0.05;

shared uint s_scan[64];
shared uint s_written;

bool isVisible(vec3 boxMin, vec3 boxMax) {
    vec3 ndcMin = vec3(1.0e30);
    vec3 ndcMax = vec3(-1.0e30);

    for (int i = 0; i < 8; i++) {
        vec3 corner = vec3((i & 1) != 0 ? boxMax.x : boxMin.x,
                           (i & 2) != 0 ? boxMax.y : boxMin.y,
                           (i & 4) != 0 ? boxMax.z : boxMin.z);
        vec4 clip = u_ViewProjection * vec4(corner, 1.0);

        if (clip.w <= NEAR_W) {
            return true;
        }

        vec3 ndc = clip.xyz / clip.w;
        ndcMin = min(ndcMin, ndc);
        ndcMax = max(ndcMax, ndc);
    }

    // Wholly off the screen: nothing of it can show.
    if (ndcMax.x < -1.0 || ndcMin.x > 1.0 || ndcMax.y < -1.0 || ndcMin.y > 1.0) {
        return false;
    }

    // The box's nearest depth, as the depth buffer stores it (OpenGL's default depth range).
    float nearest = ndcMin.z * 0.5 + 0.5;

    if (nearest <= 0.0) {
        return true;
    }

    vec2 uvMin = clamp(ndcMin.xy * 0.5 + 0.5, 0.0, 1.0);
    vec2 uvMax = clamp(ndcMax.xy * 0.5 + 0.5, 0.0, 1.0);

    // The pyramid's level-0 texels under the box: depth buffer pixels, halved.
    ivec2 lowest = clamp(ivec2(floor(uvMin * u_ScreenSize)) >> 1, ivec2(0), u_PyramidSize - 1);
    ivec2 highest = clamp(ivec2(floor(uvMax * u_ScreenSize)) >> 1, ivec2(0), u_PyramidSize - 1);

    // The level where the box spans at most eight texels each way (at most nine read, where it straddles them, and the
    // first texel that shows the box ends the loop): fine enough that the sky beside a ridge doesn't keep the sections
    // behind it. The test runs when a still view settles, not every frame, so the reads cost little. A box too large
    // for the pyramid's coarsest level is by the camera: it's kept.
    ivec2 span = highest - lowest + 1;
    int level = max(int(ceil(log2(float(max(span.x, span.y))))) - 3, 0);

    if (level >= u_PyramidLevels) {
        return true;
    }

    ivec2 levelSize = max(u_PyramidSize >> level, ivec2(1));
    ivec2 first = min(lowest >> level, levelSize - 1);
    ivec2 last = min(highest >> level, levelSize - 1);

    for (int y = first.y; y <= last.y; y++) {
        for (int x = first.x; x <= last.x; x++) {
            // Something drawn there is farther than the box's nearest point: the box can show.
            if (nearest <= texelFetch(u_Pyramid, ivec2(x, y), level).r) {
                return true;
            }
        }
    }

    return false;
}

void main() {
    uint item = gl_WorkGroupID.x;
    uvec4 entry = items[item];
    uint first = entry.x;
    uint count = entry.y;
    uint region = entry.z;
    bool opaque = (entry.w & 1u) != 0u;
    uint lane = gl_LocalInvocationID.x;
    vec3 regionOrigin = regionOrigins[region].xyz;

    if (lane == 0u) {
        s_written = 0u;
    }

    barrier();

    for (uint chunk = 0u; chunk < count; chunk += 64u) {
        uint i = chunk + lane;
        uint c = first + i;
        uint slot = 0u;
        bool take = false;

        if (i < count) {
            uint section = sources[u_SectionsBase + c];
            slot = (region << 8u) | section;

            // LocalSectionIndex's packing: x in bits 5-7, y in bits 0-1, z in bits 2-4.
            vec3 sectionOffset = vec3((uvec3(section) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u)) * 16.0;
            vec3 origin = regionOrigin + sectionOffset;

            bool visible = isVisible(origin - MARGIN, origin + (16.0 + MARGIN));
            visibleNext[slot] = visible ? 1u : 0u;
            take = visible && (!opaque || drawn[slot] == 0u);
        }

        // Each command's place among the chunk's taken ones: an inclusive prefix sum.
        s_scan[lane] = take ? 1u : 0u;
        barrier();

        for (uint offset = 1u; offset < 64u; offset <<= 1u) {
            uint add = lane >= offset ? s_scan[lane - offset] : 0u;
            barrier();
            s_scan[lane] += add;
            barrier();
        }

        uint written = s_written;
        uint total = s_scan[63];

        if (take) {
            uint o = (first + written + s_scan[lane] - 1u) * 5u;
            draws[o] = sources[c];
            draws[o + 1u] = 1u;
            draws[o + 2u] = sources[u_PointersBase + c * 2u] >> 2u;
            draws[o + 3u] = sources[u_BaseVertexBase + c];
            draws[o + 4u] = slot;
        }

        barrier();

        if (lane == 0u) {
            s_written = written + total;
        }

        barrier();
    }

    if (lane == 0u) {
        counts[u_CountsOffset + item] = s_written;
    }
}
