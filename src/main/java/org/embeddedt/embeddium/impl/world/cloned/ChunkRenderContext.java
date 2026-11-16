package org.embeddedt.embeddium.impl.world.cloned;

import org.embeddedt.embeddium.api.MeshAppender;

import java.util.List;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

public class ChunkRenderContext {
    private final SectionPos origin;
    private final ClonedChunkSection[] sections;
    private final BoundingBox volume;
    private final List<MeshAppender> meshAppenders;

    public ChunkRenderContext(SectionPos origin, ClonedChunkSection[] sections, BoundingBox volume, List<MeshAppender> meshAppenders) {
        this.origin = origin;
        this.sections = sections;
        this.volume = volume;
        this.meshAppenders = meshAppenders;
    }

    public SectionPos getOrigin() {
        return this.origin;
    }

    public ClonedChunkSection[] getSections() {
        return this.sections;
    }

    public BoundingBox getVolume() {
        return this.volume;
    }

    public List<MeshAppender> getMeshAppenders() {
        return this.meshAppenders;
    }
}
