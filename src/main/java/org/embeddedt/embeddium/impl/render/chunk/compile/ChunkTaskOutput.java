package org.embeddedt.embeddium.impl.render.chunk.compile;

import org.embeddedt.embeddium.impl.render.chunk.RenderSection;

public abstract class ChunkTaskOutput {
    public final RenderSection render;
    public final int buildTime;
    // Kora: when the task that made this copied the world (ChangeTimes, only with -Dkbench.changeTimes=true; 0 otherwise)
    public long createdNanos;
    // Kora: the submission that made this (ChunkBuilderTask.submitted): which of two results with one buildTime is newer
    public long submitted;

    protected ChunkTaskOutput(RenderSection render, int buildTime) {
        this.render = render;
        this.buildTime = buildTime;
    }

    public void delete() {

    }
}
