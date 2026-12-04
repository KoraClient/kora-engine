package org.embeddedt.embeddium.impl.render.chunk.occlusion;

/**
 * KORA: an entity's last answer from the engine's section test (SimpleWorldRenderer#isBoxVisible), kept with what it
 * was asked: the sections its box covered, and the published search whose sections it read
 * (RenderListManager#visibilityGeneration). Implemented by a mixin on Entity; render thread only.
 */
public interface SectionAnswerKept {
    /** The answer kept for that search and those sections: 1 visible, 0 not, -1 none kept for them. */
    int kora$sectionAnswer(int generation, int x0, int y0, int z0, int x1, int y1, int z1);

    void kora$keepSectionAnswer(int generation, int x0, int y0, int z0, int x1, int y1, int z1, boolean visible);
}
