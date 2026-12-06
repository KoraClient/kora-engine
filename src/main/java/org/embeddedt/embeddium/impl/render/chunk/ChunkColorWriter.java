package org.embeddedt.embeddium.impl.render.chunk;

import org.embeddedt.embeddium.api.util.ColorABGR;
import org.embeddedt.embeddium.api.util.ColorMixer;

public enum ChunkColorWriter {
    SEPARATE_AO {
        @Override
        public int writeColor(int colorWithAlpha, float aoValue) {
            return ColorABGR.withAlpha(colorWithAlpha, aoValue);
        }
    },
    EMBEDDIUM {
        @Override
        public int writeColor(int colorWithAlpha, float aoValue) {
            return ColorMixer.mulSingleWithoutAlpha(colorWithAlpha, (int)(aoValue * 255));
        }
    },
    /**
     * Kora: vanilla 1.21.11's arithmetic, to the bit: {@code VertexConsumer.putBulkData} takes each channel of the tint
     * as {@code channel / 255.0F}, multiplies the vertex's shade by it and hands the product to
     * {@code ARGB.colorFromFloat}, which floors it times 255 ({@code ARGB.as8BitChannel}, {@code Mth.floor}); a fluid's
     * {@code LiquidBlockRenderer.vertex} the same through {@code setColor}. EMBEDDIUM rounds up where vanilla floors.
     * The alpha byte stays the color's, as EMBEDDIUM keeps it; each channel is masked as {@code ARGB.color} masks it.
     * The engine's KoraFlags.VANILLA_COLOR picks it (docs/close/PHASE1.md 13).
     */
    VANILLA {
        @Override
        public int writeColor(int colorWithAlpha, float aoValue) {
            int c0 = floorChannel(aoValue * ((colorWithAlpha & 0xFF) / 255.0F));
            int c1 = floorChannel(aoValue * (((colorWithAlpha >> 8) & 0xFF) / 255.0F));
            int c2 = floorChannel(aoValue * (((colorWithAlpha >> 16) & 0xFF) / 255.0F));

            return (colorWithAlpha & 0xFF000000) | (c2 << 16) | (c1 << 8) | c0;
        }
    };

    /** {@code ARGB.as8BitChannel} masked as {@code ARGB.color} masks it: {@code Mth.floor(f * 255.0F) & 0xFF}. */
    private static int floorChannel(float f) {
        float scaled = f * 255.0F;
        int i = (int) scaled;
        return (scaled < i ? i - 1 : i) & 0xFF;
    }

    public abstract int writeColor(int colorWithAlpha, float aoValue);
}
