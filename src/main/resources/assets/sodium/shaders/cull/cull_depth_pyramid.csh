#version 430 core

// Kora: GPU occlusion culling (GpuOcclusionCuller). One level of the depth pyramid: each texel holds the farthest
// depth of the texels it covers one level down (the depth buffer itself for level 0), so a box whose nearest point is
// farther than a texel's value is behind everything drawn there. A level is half the one below, rounded down; where
// the level below has an odd size, its last row and column belong to the last texel, so every texel of the depth
// buffer is covered by exactly one texel of each level.

layout(local_size_x = 8, local_size_y = 8) in;

// Level 0's source: the depth buffer, through a sampler object with no depth comparison.
uniform sampler2D u_Depth;

// The other levels' source: the level below.
layout(r32f, binding = 0) uniform readonly image2D u_Source;

layout(r32f, binding = 1) uniform writeonly image2D u_Destination;

uniform ivec2 u_SourceSize;
uniform ivec2 u_DestinationSize;
uniform int u_FromDepth;

float sourceDepth(ivec2 position) {
    if (u_FromDepth != 0) {
        return texelFetch(u_Depth, position, 0).r;
    }

    return imageLoad(u_Source, position).r;
}

void main() {
    ivec2 destination = ivec2(gl_GlobalInvocationID.xy);

    if (any(greaterThanEqual(destination, u_DestinationSize))) {
        return;
    }

    ivec2 first = destination * 2;
    ivec2 last = first + 1;

    // The last texel of an axis takes the rest of the level below (an odd row or column, or all of it at size 1).
    if (destination.x == u_DestinationSize.x - 1) {
        last.x = u_SourceSize.x - 1;
    }
    if (destination.y == u_DestinationSize.y - 1) {
        last.y = u_SourceSize.y - 1;
    }

    last = min(last, u_SourceSize - 1);

    float farthest = 0.0;

    for (int y = first.y; y <= last.y; y++) {
        for (int x = first.x; x <= last.x; x++) {
            farthest = max(farthest, sourceDepth(ivec2(x, y)));
        }
    }

    imageStore(u_Destination, destination, vec4(farthest));
}
