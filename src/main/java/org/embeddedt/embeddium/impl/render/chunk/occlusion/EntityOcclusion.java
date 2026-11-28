package org.embeddedt.embeddium.impl.render.chunk.occlusion;

import java.util.Arrays;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * KORA: occlusion culling of entities and block entities (CLAUDE.md decision 30; docs/entities/PHASE1.md).
 *
 * <p>An entity or block entity is skipped only when every pixel of its box lies behind opaque blocks drawn in front of
 * it, by the raster that culls sections (RasterOccluder). While it extracts a frame, the render thread records each
 * candidate's box, in whole blocks and grown for what is drawn past the culling box (shadow, fire) and for how far the
 * entity may move before a later frame draws (the engine's EntityRendererMixin, CeleritasWorldRenderer). The next search
 * tests them on the search thread, each just before it reaches the first section at the box's own distance
 * (OcclusionCuller): the search visits sections in Manhattan order from the camera's section, and along any ray from the
 * camera the sections met lie ever farther in that order, so every occluder drawn by then lies in front of the box on
 * every ray through it. A box those leave visible is tested again with occluders from its own sections drawn for its test
 * alone: those wholly between the cameras and it on some axis, in front of it on every ray though their section comes
 * later (BoxOccluder#isBoxVisibleWithOwnOccluders), after its outer layers inside opaque blocks are trimmed off
 * ({@link #trimInsideOpaque}): walls in an entity's own section, round a barn's mobs, hide them. The frame that joins the
 * search stamps the hidden ones, and extraction skips a stamped one while it still lies inside the box that was tested.
 * tools/engine/check-entity-culling.ps1 checks all of it on random worlds, with rays from moved cameras.
 *
 * <p>A verdict can only hide, and only while it holds: each joined search stamps anew (an older stamp then matches
 * nothing), an entity that moved out of its tested box is drawn, and a frame draws a search's verdicts only where it
 * draws that search's sections (the camera within the search's margin, as the raster's shrunk occluders allow). A
 * search without the raster (on the modern path, one run on the render thread) stamps nothing, so its frame draws all.
 *
 * <p>Render thread only, but for the candidates a search holds from its submission to its join.
 */
public final class EntityOcclusion {
    private EntityOcclusion() {
    }

    /** Boxes are tested as the raster's packed boxes, whose sizes go up to 31 blocks on an axis; larger ones are drawn. */
    static final int MAX_BOX_SIZE = 31;

    /**
     * KORA: -Dkora.entities.culling.debug=true logs each terrain search as it's submitted (RenderSectionManager: on the
     * render thread or off it, with the raster or not, the camera still or not) and as it's joined (here: whether it
     * tested its candidates, how many it had and hid): which search's verdicts stand once the camera stands, for `hidden`'s
     * lost verdicts (docs/hud/PHASE4.md 3.5, docs/blockentities/PHASE0.md). For the checks only: it logs from the render
     * thread.
     */
    public static final boolean DEBUG = Boolean.getBoolean("kora.entities.culling.debug");
    public static final org.apache.logging.log4j.Logger DEBUG_LOG = org.apache.logging.log4j.LogManager.getLogger("Kora");

    /**
     * KORA: a search tests the candidates recorded by the frame before its submission, which that frame drew with an
     * earlier search's sections: those only a later search's sections show (a barn's mobs, once the last uploads opened
     * the barn's sections to the search) and those that came into view or were spawned since, it never tests; and a
     * search on the render thread tests none where the raster runs for the entities alone (the modern path: only off the
     * render thread). While the camera moves more searches follow; while it stands none may (once every section is
     * uploaded nothing marks the graph dirty), and those would be drawn every frame until it moves: `hidden`'s barns in
     * one launch out of a few (docs/hud/PHASE4.md 3.5, docs/blockentities/PHASE1.md). So a search marks every candidate it
     * tested with its stamp, a frame counts the candidates it records without the current one, and
     * RenderSectionManager#setCameraStill asks for one more search while the camera stands and the last frame counted
     * any (at most four a second), which takes that frame's candidates: once the camera stands, the verdicts in use are
     * for everything it draws. -Dkora.entities.culling.retest=false: as before.
     */
    public static final boolean RETEST = !"false".equals(System.getProperty("kora.entities.culling.retest"));
    // The candidates recorded since the last join that no search since tested; whether the last join tested its
    // candidates, and whether it ran on the render thread.
    private static int untestedRecorded;
    private static boolean lastJoinTested, lastJoinInline;

    /**
     * How many candidates were recorded since the last call that no search since the last join tested, when another
     * search would test them: the last join tested its candidates, or ran on the render thread, where the raster may not
     * run for the entities alone; not after a search off it that couldn't test (its camera in an unloaded section or
     * inside blocks), which another would only repeat. Clears the count.
     */
    public static int takeUntestedRecorded() {
        int untested = untestedRecorded;
        untestedRecorded = 0;
        return lastJoinTested || lastJoinInline ? untested : 0;
    }

    // Kora's startup always sets these (configure); the check tool, without the game, reads the dev flags.
    private static boolean enabled = !"false".equals(System.getProperty("kora.entities.culling"));
    private static boolean cullPlayers = "true".equals(System.getProperty("kora.entities.culling.players"));

    /**
     * Set by Kora from its options file at startup (entities.culling, entities.culling.players), before any world; off
     * whatever they say when entities and block entities aren't stamped. Returns whether the culling runs.
     */
    public static boolean configure(boolean enabled, boolean cullPlayers) {
        EntityOcclusion.enabled = enabled && isStamped();
        EntityOcclusion.cullPlayers = cullPlayers;
        return EntityOcclusion.enabled;
    }

    /**
     * Whether the engine's entity cull mixins stamp entities and block entities: not when they're turned off in its
     * config file (`mixin.features.render.entity.cull=false`, the kora-terrain reference), and then nothing is culled.
     */
    private static boolean isStamped() {
        return OcclusionStamped.class.isAssignableFrom(Entity.class) && OcclusionStamped.class.isAssignableFrom(BlockEntity.class);
    }

    public static boolean enabled() {
        return enabled;
    }

    public static boolean cullPlayers() {
        return cullPlayers;
    }

    /** One search's candidates: boxes in whole blocks, from (x0, y0, z0) inclusive to (x1, y1, z1) exclusive. */
    public static final class Candidates {
        int count;
        int[] x0 = new int[256], y0 = new int[256], z0 = new int[256];
        int[] x1 = new int[256], y1 = new int[256], z1 = new int[256];
        /** Each candidate's Manhattan distance in sections from the camera's section to the box (the search sets it). */
        int[] level = new int[256];
        boolean[] hidden = new boolean[256];
        Object[] owners = new Object[256];
        /** Whether a search tested these (a search without the raster leaves them untested: nothing hidden). */
        boolean tested;

        void add(Object owner, int x0, int y0, int z0, int x1, int y1, int z1) {
            int i = this.count;

            if (i == this.owners.length) {
                int n = i * 2;
                this.x0 = Arrays.copyOf(this.x0, n);
                this.y0 = Arrays.copyOf(this.y0, n);
                this.z0 = Arrays.copyOf(this.z0, n);
                this.x1 = Arrays.copyOf(this.x1, n);
                this.y1 = Arrays.copyOf(this.y1, n);
                this.z1 = Arrays.copyOf(this.z1, n);
                this.level = Arrays.copyOf(this.level, n);
                this.hidden = Arrays.copyOf(this.hidden, n);
                this.owners = Arrays.copyOf(this.owners, n);
            }

            this.x0[i] = x0;
            this.y0[i] = y0;
            this.z0[i] = z0;
            this.x1[i] = x1;
            this.y1[i] = y1;
            this.z1[i] = z1;
            this.hidden[i] = false;
            this.owners[i] = owner;
            this.count = i + 1;
        }

        public int count() {
            return this.count;
        }

        void clear() {
            Arrays.fill(this.owners, 0, this.count, null);
            this.count = 0;
            this.tested = false;
        }
    }

    // The candidates this frame's extraction records, and a cleared one for the next frame to record into.
    private static Candidates filling = new Candidates();
    private static Candidates spare = new Candidates();
    private static boolean takenThisFrame;
    // The stamp of the verdicts in use; zero (an entity never stamped) never is one.
    private static int stamp = 1;

    public static int currentStamp() {
        return stamp;
    }

    /** A terrain search is being submitted: it takes the candidates recorded since the last one (the last frame's). */
    public static Candidates takeForSearch() {
        Candidates taken = filling;
        filling = spare != null ? spare : new Candidates();
        spare = null;
        filling.clear();
        takenThisFrame = true;
        return taken;
    }

    /**
     * A terrain search was joined: its hidden candidates get a new stamp, which every other's then lacks. [frame] and
     * [inline] (the search's frame, and whether it ran on the render thread) are for the debug log.
     */
    public static void publish(Candidates searched, int frame, boolean inline) {
        stamp = stamp == Integer.MAX_VALUE ? 1 : stamp + 1;
        // what the frames before recorded was counted against the last stamp: the next frame counts against this one
        untestedRecorded = 0;
        lastJoinTested = searched.tested;
        lastJoinInline = inline;

        if (DEBUG) {
            int hidden = 0;
            for (int i = 0, n = searched.count; i < n; i++) {
                if (searched.hidden[i]) {
                    hidden++;
                }
            }
            DEBUG_LOG.info("Kora culling: search of frame {} joined ({}), {}: {} candidates, {} hidden, stamp {}", frame,
                    inline ? "on the render thread" : "off it", searched.tested ? "tested" : "not tested", searched.count,
                    searched.tested ? hidden : 0, stamp);
        }

        if (searched.tested) {
            for (int i = 0, n = searched.count; i < n; i++) {
                var owner = (OcclusionStamped) searched.owners[i];
                owner.kora$setTested(stamp);

                if (searched.hidden[i]) {
                    owner.kora$setOccluded(stamp,
                            searched.x0[i], searched.y0[i], searched.z0[i], searched.x1[i], searched.y1[i], searched.z1[i]);
                }
            }
        }

        searched.clear();
        spare = searched;
    }

    /** The terrain setup of a frame is done: candidates recorded before it that no search took are dropped. */
    public static void endTerrainSetup() {
        if (!takenThisFrame) {
            filling.clear();
        }

        takenThisFrame = false;

        if (DEBUG) {
            countFrame();
        }
    }

    /** Whether a stamped owner is hidden in this frame: its stamp current, and the box given inside the tested one. */
    public static boolean isHidden(OcclusionStamped owner, double x0, double y0, double z0, double x1, double y1, double z1) {
        return owner.kora$occlusionStamp() == stamp && owner.kora$insideOccludedBox(x0, y0, z0, x1, y1, z1);
    }

    /** Records an entity's box (in blocks, already grown) for the next search, rounded out to whole blocks. */
    public static void recordEntity(OcclusionStamped owner, double x0, double y0, double z0, double x1, double y1, double z1) {
        int bx0 = (int) Math.floor(x0), by0 = (int) Math.floor(y0), bz0 = (int) Math.floor(z0);
        int bx1 = (int) Math.ceil(x1), by1 = (int) Math.ceil(y1), bz1 = (int) Math.ceil(z1);

        if (bx1 - bx0 > MAX_BOX_SIZE || by1 - by0 > MAX_BOX_SIZE || bz1 - bz0 > MAX_BOX_SIZE) {
            if (DEBUG) {
                countTooLarge++;
            }
            return;
        }

        filling.add(owner, bx0, by0, bz0, bx1, by1, bz1);
        noteUntested(owner);
    }

    // Counts a candidate no search since the last join tested (RETEST).
    private static void noteUntested(OcclusionStamped owner) {
        if (owner.kora$testedStamp() != stamp) {
            untestedRecorded++;

            if (DEBUG) {
                countUntested++;
            }
        }
    }

    // KORA: the debug counters of CeleritasWorldRenderer#isEntityVisible's ways out (DEBUG), logged once a second: drawn
    // without a record (no culling for it: glowing, a name shown, a display entity), outside every visible section,
    // recorded (and of those hidden, and untested: RETEST), too large to record. Render thread only.
    public static long countEarly, countOutside, countRecorded, countHidden, countTooLarge;

    // KORA: the performance overlay counts the entities hidden while it shows them (Kora's EngineBridge.countHidden): one
    // static read where an entity is hidden, nothing else, while it doesn't.
    public static boolean counting;
    private static long countUntested, countFrames, countLogged;

    /** The frame's extraction is done (DEBUG): the counters logged once a second, as averages a frame. */
    public static void countFrame() {
        countFrames++;
        long now = System.nanoTime();

        if (now - countLogged >= 1_000_000_000L) {
            if (countFrames > 0 && countLogged != 0) {
                DEBUG_LOG.info("Kora culling: entities a frame: {} drawn unrecorded, {} outside the visible sections, {} recorded ({} hidden), {} too large; candidates untested {}",
                        countEarly / countFrames, countOutside / countFrames, countRecorded / countFrames, countHidden / countFrames,
                        countTooLarge / countFrames, countUntested / countFrames);
            }
            countEarly = countOutside = countRecorded = countHidden = countTooLarge = countUntested = countFrames = 0;
            countLogged = now;
        }
    }

    /** Records a block entity at (x, y, z) for the next search: its block and one block around it. */
    public static void recordBlockEntity(OcclusionStamped owner, int x, int y, int z) {
        filling.add(owner, x - 1, y - 1, z - 1, x + 2, y + 2, z + 2);
        noteUntested(owner);
    }

    /**
     * Trims a box (whole blocks, from box[0..2] inclusive to box[3..5] exclusive) by each outer layer of blocks that lies
     * wholly inside the given sections' occluder boxes, as long as one does: no camera outside an opaque block sees what's
     * inside it, so the rest of the box shows all it can. A box rounded out to whole blocks reaches into the floor under an
     * entity and the walls beside it, and a wall the box reaches into can't be drawn as lying in front of it
     * (BoxOccluder#isBoxVisibleWithOwnOccluders). The occluder boxes, as built, hold only opaque blocks.
     *
     * @return false if nothing is left: the box lies inside opaque blocks
     */
    public static boolean trimInsideOpaque(int[] box, int sectionCount, int[] sectionOrigins, int[][] sectionData) {
        if (sectionCount == 0) {
            return true;
        }

        boolean trimmed = true;

        // at most two layers a side: a box rounded out reaches a block at most into what's around it
        for (int pass = 0; pass < 2 && trimmed; pass++) {
            trimmed = false;

            for (int side = 0; side < 6; side++) {
                int axis = side >> 1;
                boolean low = (side & 1) == 0;

                if (box[axis] >= box[axis + 3]) {
                    return false;
                }

                int layer = low ? box[axis] : box[axis + 3] - 1;

                if (isLayerOpaque(box, axis, layer, sectionCount, sectionOrigins, sectionData)) {
                    if (low) box[axis]++; else box[axis + 3]--;
                    trimmed = true;
                }
            }
        }

        return box[0] < box[3] && box[1] < box[4] && box[2] < box[5];
    }

    private static boolean isLayerOpaque(int[] box, int axis, int layer, int sectionCount, int[] sectionOrigins, int[][] sectionData) {
        int x0 = axis == 0 ? layer : box[0], x1 = axis == 0 ? layer + 1 : box[3];
        int y0 = axis == 1 ? layer : box[1], y1 = axis == 1 ? layer + 1 : box[4];
        int z0 = axis == 2 ? layer : box[2], z1 = axis == 2 ? layer + 1 : box[5];

        for (int y = y0; y < y1; y++) {
            for (int z = z0; z < z1; z++) {
                for (int x = x0; x < x1; x++) {
                    if (!isOpaque(x, y, z, sectionCount, sectionOrigins, sectionData)) {
                        return false;
                    }
                }
            }
        }

        return true;
    }

    private static boolean isOpaque(int x, int y, int z, int sectionCount, int[] sectionOrigins, int[][] sectionData) {
        for (int s = 0; s < sectionCount; s++) {
            int lx = x - sectionOrigins[s * 3], ly = y - sectionOrigins[s * 3 + 1], lz = z - sectionOrigins[s * 3 + 2];

            if ((lx | ly | lz) < 0 || lx >= 16 || ly >= 16 || lz >= 16) {
                continue;
            }

            int[] data = sectionData[s];

            for (int i = 1; i < data.length; i++) {
                int b = data[i];

                if (lx >= grondag.bitraster.PackedBox.occluderX0(b) && lx < grondag.bitraster.PackedBox.occluderX1(b)
                        && ly >= grondag.bitraster.PackedBox.occluderY0(b) && ly < grondag.bitraster.PackedBox.occluderY1(b)
                        && lz >= grondag.bitraster.PackedBox.occluderZ0(b) && lz < grondag.bitraster.PackedBox.occluderZ1(b)) {
                    return true;
                }
            }

            return false;
        }

        return false;
    }
}
