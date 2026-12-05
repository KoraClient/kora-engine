package org.embeddedt.embeddium.impl.render.chunk.occlusion;

/**
 * KORA: what the engine keeps on every entity for its culling test (CeleritasWorldRenderer#isEntityVisible): the
 * occlusion verdict's stamps (OcclusionStamped), the section test's last answer (SectionAnswerKept), and the entity's
 * own inputs to the test, kept until what they read changes (CullInputs; the Close prompt's culling test). One interface
 * over the three, so the test asks one question of an entity where it asked two, and Entity is its only implementor:
 * implemented by a mixin on Entity (EntityOcclusionStampMixin), with no initializers. Render thread only, but for
 * {@link #kora$inputsChanged}, which an entity's own thread calls (the render thread for every entity the client draws).
 */
public interface EntityCullData extends OcclusionStamped, SectionAnswerKept {
    /** Its class's verdict (CullInputs.FRESH, KEPT or KEPT_LIVING), 0 until the test first asks. */
    byte kora$cullClass();

    void kora$setCullClass(byte verdict);

    /** The kept flags (CullInputs.VALID with GLOWING, NAME and FIRE), 0 since its synched data last changed. */
    int kora$cullFlags();

    void kora$setCullFlags(int flags);

    /** Its synched data changed (SynchedEntityData's set and assignValue, as each changes a value): the flags are read anew. */
    void kora$inputsChanged();

    /** Entity.getSharedFlag, as vanilla reads it. */
    boolean kora$sharedFlag(int flag);

    /** Entity.remainingFireTicks. */
    int kora$remainingFireTicks();

    /** The attributes' version its scale was read at (CullInputs), 0 for none. */
    long kora$scaleAt();

    float kora$scale();

    void kora$keepScale(long at, float scale);
}
