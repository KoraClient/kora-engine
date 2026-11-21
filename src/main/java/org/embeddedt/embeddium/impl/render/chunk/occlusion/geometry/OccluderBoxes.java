package org.embeddedt.embeddium.impl.render.chunk.occlusion.geometry;

import grondag.bitraster.Constants;
import grondag.bitraster.PackedBox;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

public final class OccluderBoxes {
    /** Below this a box costs a rasterizer draw for negligible screen coverage. */
    private static final int MIN_VOLUME = 8;

    /** {@link BoxFinder} is far too large to allocate per section; build threads are pooled */
    private static final ThreadLocal<BoxFinder> FINDER = ThreadLocal.withInitial(() -> new BoxFinder(new AreaFinder()));

    // Kora: per axis, a region's extent: the box's own, or the layer past its low or its high face.
    private static final int INSIDE = 0;
    private static final int LOW = 1;
    private static final int HIGH = 2;

    private OccluderBoxes() {
    }

    /**
     * Kora: whether the block at a section-relative position just past the section (some coordinates -1 or 16, none
     * further out) is an opaque full cube, as {@code markOpaque} marks the section's own.
     */
    @FunctionalInterface
    public interface NeighborOpacity {
        boolean isOpaque(int x, int y, int z);
    }

    /**
     * The section's occluder boxes, packed by {@link PackedBox#packOccluder}, or null if it has none worth drawing.
     *
     * @param opacityBits one bit per block of the section, indexed {@code (y << 8) | (z << 4) | x}, set where opaque
     * @param neighbors   Kora: the opacity of the blocks just past the section, for the boxes' backed faces
     */
    public static int @Nullable [] from(long[] opacityBits, NeighborOpacity neighbors) {
        BoxFinder finder = FINDER.get();
        finder.findBoxes(opacityBits, 0);

        var found = finder.boxes;
        int count = found.size();

        if (count == 0) {
            return null;
        }

        int[] boxes = new int[count];
        int kept = 0;

        for (int range = PackedBox.RANGE_EXTREME; range >= PackedBox.RANGE_NEAR; range--) {
            for (int i = 0; i < count; i++) {
                int box = found.getInt(i);

                if (PackedBox.range(box) == range && volume(box) >= MIN_VOLUME) {
                    boxes[kept++] = toOccluder(box, opacityBits, neighbors);
                }
            }
        }

        if (kept == 0) {
            return null;
        }

        return kept == count ? boxes : Arrays.copyOf(boxes, kept);
    }

    /** A finder's box (y and z swapped) in world axes, with its backed faces. */
    private static int toOccluder(int box, long[] opacity, NeighborOpacity neighbors) {
        int x0 = PackedBox.x0(box), y0 = PackedBox.z0(box), z0 = PackedBox.y0(box);
        int x1 = PackedBox.x1(box), y1 = PackedBox.z1(box), z1 = PackedBox.y1(box);

        return PackedBox.packOccluder(x0, y0, z0, x1, y1, z1, PackedBox.range(box),
                backedFaces(opacity, neighbors, x0, y0, z0, x1, y1, z1));
    }

    /**
     * Kora: the faces of a box that the raster may leave in place, or grow by up to a block, when it shrinks occluders
     * for a camera that may move (BoxOccluder#occlude), as face flags. Grown a block past each such face, the box must
     * hold only opaque blocks: the layer past the face, and where two or three such faces meet, the blocks past the edge
     * or corner between them. A face whose layer isn't all opaque isn't backed; where an edge or a corner isn't, the
     * smallest of its faces is left out.
     */
    private static int backedFaces(long[] opacity, NeighborOpacity neighbors, int x0, int y0, int z0, int x1, int y1, int z1) {
        int backed = 0;

        for (int axis = 0; axis < 3; axis++) {
            for (int side = LOW; side <= HIGH; side++) {
                int cx = axis == 0 ? side : INSIDE;
                int cy = axis == 1 ? side : INSIDE;
                int cz = axis == 2 ? side : INSIDE;

                if (regionOpaque(opacity, neighbors, x0, y0, z0, x1, y1, z1, cx, cy, cz)) {
                    backed |= faces(cx, cy, cz);
                }
            }
        }

        // edges first, then corners: leaving a face out only ever removes checks
        for (int past = 2; past <= 3 && backed != 0; past++) {
            for (int cx = INSIDE; cx <= HIGH; cx++) {
                for (int cy = INSIDE; cy <= HIGH; cy++) {
                    for (int cz = INSIDE; cz <= HIGH; cz++) {
                        if ((cx != INSIDE ? 1 : 0) + (cy != INSIDE ? 1 : 0) + (cz != INSIDE ? 1 : 0) != past) {
                            continue;
                        }

                        int faces = faces(cx, cy, cz);

                        if ((backed & faces) == faces && !regionOpaque(opacity, neighbors, x0, y0, z0, x1, y1, z1, cx, cy, cz)) {
                            backed &= ~smallestFace(faces, x1 - x0, y1 - y0, z1 - z0);
                        }
                    }
                }
            }
        }

        return backed;
    }

    /** The face flags of the faces a region lies past. */
    private static int faces(int cx, int cy, int cz) {
        return (cx == LOW ? Constants.WEST : cx == HIGH ? Constants.EAST : 0)
                | (cy == LOW ? Constants.DOWN : cy == HIGH ? Constants.UP : 0)
                | (cz == LOW ? Constants.NORTH : cz == HIGH ? Constants.SOUTH : 0);
    }

    /** Of the given faces of a box with the given extents, the one of least area. */
    private static int smallestFace(int faces, int dx, int dy, int dz) {
        int best = 0;
        int bestArea = Integer.MAX_VALUE;

        if ((faces & (Constants.WEST | Constants.EAST)) != 0 && dy * dz < bestArea) {
            best = faces & (Constants.WEST | Constants.EAST);
            bestArea = dy * dz;
        }

        if ((faces & (Constants.DOWN | Constants.UP)) != 0 && dx * dz < bestArea) {
            best = faces & (Constants.DOWN | Constants.UP);
            bestArea = dx * dz;
        }

        if ((faces & (Constants.NORTH | Constants.SOUTH)) != 0 && dx * dy < bestArea) {
            best = faces & (Constants.NORTH | Constants.SOUTH);
        }

        return best;
    }

    /** Whether every block of a region next to the box is opaque; per axis the region takes the extent given. */
    private static boolean regionOpaque(long[] opacity, NeighborOpacity neighbors, int x0, int y0, int z0, int x1, int y1, int z1,
                                        int cx, int cy, int cz) {
        int xa = cx == LOW ? x0 - 1 : cx == HIGH ? x1 : x0;
        int xb = cx == LOW ? x0 : cx == HIGH ? x1 + 1 : x1;
        int ya = cy == LOW ? y0 - 1 : cy == HIGH ? y1 : y0;
        int yb = cy == LOW ? y0 : cy == HIGH ? y1 + 1 : y1;
        int za = cz == LOW ? z0 - 1 : cz == HIGH ? z1 : z0;
        int zb = cz == LOW ? z0 : cz == HIGH ? z1 + 1 : z1;

        for (int y = ya; y < yb; y++) {
            for (int z = za; z < zb; z++) {
                for (int x = xa; x < xb; x++) {
                    if (!isOpaque(opacity, neighbors, x, y, z)) {
                        return false;
                    }
                }
            }
        }

        return true;
    }

    private static boolean isOpaque(long[] opacity, NeighborOpacity neighbors, int x, int y, int z) {
        if (((x | y | z) & ~15) == 0) {
            int index = (y << 8) | (z << 4) | x;
            return (opacity[index >>> 6] & (1L << index)) != 0;
        }

        return neighbors.isOpaque(x, y, z);
    }

    private static int volume(int box) {
        return (PackedBox.x1(box) - PackedBox.x0(box))
                * (PackedBox.y1(box) - PackedBox.y0(box))
                * (PackedBox.z1(box) - PackedBox.z0(box));
    }
}
