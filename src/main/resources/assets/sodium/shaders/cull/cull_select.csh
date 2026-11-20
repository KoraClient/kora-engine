#version 430 core

// Kora: GPU occlusion culling (GpuOcclusionCuller). The first phase's draw lists: for each item (one region's batch in
// one pass), the commands of the sections the last test found visible, written in their order into the item's range of
// the draw buffer, and their number into the item's count, for glMultiDrawElementsIndirectCount. One work group per
// item; the order is kept, so a sorted pass draws in its sorted order.

layout(local_size_x = 64) in;

// The frame's commands as the CPU's batches hold them, each field an array at its own base: element counts, element
// offsets (64-bit, low word first), base vertices and sections (the section's index in its region).
layout(std430, binding = 0) readonly buffer Sources {
    uint sources[];
};

// Each item: its first command, its number of commands, its region's id, flags (bit 0: an opaque pass).
layout(std430, binding = 1) readonly buffer Items {
    uvec4 items[];
};

// Each section's visibility in the last test, by region id * 256 + section.
layout(std430, binding = 3) readonly buffer Visibility {
    uint visible[];
};

// DrawElementsIndirectCommands: count, instance count, first index, base vertex, base instance (the section's slot).
layout(std430, binding = 5) writeonly buffer Draws {
    uint draws[];
};

layout(std430, binding = 6) writeonly buffer Counts {
    uint counts[];
};

uniform uint u_PointersBase;
uniform uint u_BaseVertexBase;
uniform uint u_SectionsBase;
uniform uint u_CountsOffset;

shared uint s_scan[64];
shared uint s_written;

void main() {
    uint item = gl_WorkGroupID.x;
    uvec4 entry = items[item];
    uint first = entry.x;
    uint count = entry.y;
    uint regionSlot = entry.z << 8u;
    uint lane = gl_LocalInvocationID.x;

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
            slot = regionSlot | sources[u_SectionsBase + c];
            take = visible[slot] != 0u;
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
