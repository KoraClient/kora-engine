package org.embeddedt.embeddium.impl.biome;

import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import org.embeddedt.embeddium.impl.common.util.MathUtil;
import org.embeddedt.embeddium.impl.util.color.BoxBlur.ColorBuffer;
import org.embeddedt.embeddium.impl.util.position.PositionalSupplier;
import org.embeddedt.embeddium.impl.util.position.SectionPos;

public abstract class BiomeColorCache<BIOME, RESOLVER> {
    private static final int NEIGHBOR_BLOCK_RADIUS = 2;
    private final PositionalSupplier<BIOME> biomeData;

    private final Reference2ReferenceOpenHashMap<RESOLVER, Slice[]> slices;
    private long populateStamp;

    private final int blendRadius;

    // Kora: per-channel sums along X for averageAsVanilla, one slice at a time.
    private final int[] sumR, sumG, sumB;

    private int minX, minY, minZ;
    private int maxX, maxY, maxZ;

    private final int sizeXZ, sizeY;

    public BiomeColorCache(PositionalSupplier<BIOME> biomeData, int blendRadius) {
        this.biomeData = biomeData;
        this.blendRadius = Math.min(14, blendRadius);

        this.sizeXZ = 16 + ((NEIGHBOR_BLOCK_RADIUS + this.blendRadius) * 2);
        this.sizeY = 16 + (NEIGHBOR_BLOCK_RADIUS * 2);

        this.slices = new Reference2ReferenceOpenHashMap<>();
        this.populateStamp = 1;

        this.sumR = new int[sizeXZ * sizeXZ];
        this.sumG = new int[sizeXZ * sizeXZ];
        this.sumB = new int[sizeXZ * sizeXZ];
    }

    public void update(SectionPos origin) {
        this.minX = (origin.minX() - NEIGHBOR_BLOCK_RADIUS) - this.blendRadius;
        this.minY = (origin.minY() - NEIGHBOR_BLOCK_RADIUS);
        this.minZ = (origin.minZ() - NEIGHBOR_BLOCK_RADIUS) - this.blendRadius;

        this.maxX = (origin.maxX() + NEIGHBOR_BLOCK_RADIUS) + this.blendRadius;
        this.maxY = (origin.maxY() + NEIGHBOR_BLOCK_RADIUS);
        this.maxZ = (origin.maxZ() + NEIGHBOR_BLOCK_RADIUS) + this.blendRadius;

        this.populateStamp++;
    }

    public int getColor(RESOLVER resolver, int blockX, int blockY, int blockZ) {
        var relX = MathUtil.clamp(blockX, this.minX, this.maxX) - this.minX;
        var relY = MathUtil.clamp(blockY, this.minY, this.maxY) - this.minY;
        var relZ = MathUtil.clamp(blockZ, this.minZ, this.maxZ) - this.minZ;

        var sliceArray = this.slices.get(resolver);

        if (sliceArray == null) {
            sliceArray = this.initializeSlices();
            this.slices.put(resolver, sliceArray);
        }

        var slice = sliceArray[relY];

        if (slice.lastPopulateStamp < this.populateStamp) {
            this.updateColorBuffers(relY, resolver, slice);
        }

        var buffer = slice.getBuffer();

        return buffer.get(relX, relZ);
    }

    private Slice[] initializeSlices() {
        var slice = new Slice[this.sizeY];

        for (int y = 0; y < this.sizeY; y++) {
            slice[y] = new Slice(this.sizeXZ);
        }

        return slice;
    }

    protected abstract int resolveColor(RESOLVER resolver, BIOME biome, int relativeX, int relativeY, int relativeZ);

    private void updateColorBuffers(int relY, RESOLVER resolver, Slice slice) {
        int worldY = this.minY + relY;

        //? if <1.15
        /*BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();*/

        int firstSeenColor = 0;

        boolean uniqueColor = true;

        for (int worldZ = this.minZ; worldZ <= this.maxZ; worldZ++) {
            for (int worldX = this.minX; worldX <= this.maxX; worldX++) {
                BIOME biome = this.biomeData.getAt(worldX, worldY, worldZ);

                int relativeX = worldX - this.minX;
                int relativeZ = worldZ - this.minZ;

                // Opaque like the blurred colors. Biome colors written as plain integers in data packs decode with
                // zero alpha, which would make tinted translucent geometry such as water invisible when unblurred.
                int color = this.resolveColor(resolver, biome, worldX, worldY, worldZ) | 0xFF000000;

                if (firstSeenColor == 0) {
                    firstSeenColor = color;
                } else if (firstSeenColor != color) {
                    uniqueColor = false;
                }

                slice.buffer.set(relativeX, relativeZ, color);
            }
        }

        // Skip blurring if all the values are the same anyway
        if (!uniqueColor && this.blendRadius > 0) {
            this.averageAsVanilla(slice.buffer);
        }

        slice.lastPopulateStamp = this.populateStamp;
    }

    /**
     * Kora: each block's color as vanilla's {@code ClientLevel.calculateBlockTint} works it out: every channel summed
     * over the (2r + 1)² columns around the block at its height, then divided once, truncated. Upstream's two-pass box
     * blur truncated after each pass, with a reciprocal multiplier, and could miss vanilla's color by one. These sums
     * are exact integers, so they can slide as upstream's did (a pass along X, then along Z, a column in and a column
     * out per step, no division in between) and the work doesn't grow with the radius; the window is clamped at the
     * slice's edge, which only the margin beyond what a section reads ever touches.
     */
    private void averageAsVanilla(ColorBuffer buffer) {
        int size = this.sizeXZ;
        int last = size - 1;
        int radius = this.blendRadius;
        int[] sumR = this.sumR, sumG = this.sumG, sumB = this.sumB;

        for (int z = 0; z < size; z++) {
            int row = z * size;
            int r = 0, g = 0, b = 0;

            for (int dx = -radius; dx <= radius; dx++) {
                int color = buffer.get(MathUtil.clamp(dx, 0, last), z);
                r += (color >> 16) & 0xFF;
                g += (color >> 8) & 0xFF;
                b += color & 0xFF;
            }

            for (int x = 0; x < size; x++) {
                sumR[row + x] = r;
                sumG[row + x] = g;
                sumB[row + x] = b;

                int out = buffer.get(Math.max(x - radius, 0), z);
                int in = buffer.get(Math.min(x + radius + 1, last), z);
                r += ((in >> 16) & 0xFF) - ((out >> 16) & 0xFF);
                g += ((in >> 8) & 0xFF) - ((out >> 8) & 0xFF);
                b += (in & 0xFF) - (out & 0xFF);
            }
        }

        int count = (radius * 2 + 1) * (radius * 2 + 1);

        for (int x = 0; x < size; x++) {
            int r = 0, g = 0, b = 0;

            for (int dz = -radius; dz <= radius; dz++) {
                int index = MathUtil.clamp(dz, 0, last) * size + x;
                r += sumR[index];
                g += sumG[index];
                b += sumB[index];
            }

            for (int z = 0; z < size; z++) {
                buffer.set(x, z, 0xFF000000 | ((r / count) & 0xFF) << 16 | ((g / count) & 0xFF) << 8 | ((b / count) & 0xFF));

                int out = Math.max(z - radius, 0) * size + x;
                int in = Math.min(z + radius + 1, last) * size + x;
                r += sumR[in] - sumR[out];
                g += sumG[in] - sumG[out];
                b += sumB[in] - sumB[out];
            }
        }
    }

    private static class Slice {
        private final ColorBuffer buffer;
        private long lastPopulateStamp;

        private Slice(int size) {
            this.buffer = new ColorBuffer(size, size);
        }

        public ColorBuffer getBuffer() {
            return this.buffer;
        }
    }
}
