package org.embeddedt.embeddium.impl.render.chunk;

import java.util.Arrays;
import java.util.Locale;

/**
 * Kora: how late a block change shows, for the bench (the World Changes prompt's 1.4, docs/blocks/PHASE0.md): for each
 * section, from the client applying a change to it (a rebuild scheduled, on the render thread) to the frame that uploads
 * a rebuild whose task copied the world after that change (its meshes are drawn in that frame). In frames, 0 when the
 * first frame after the change shows it, and in milliseconds to that upload.
 *
 * Three groups, by where the change was: near (within two sections of the camera's: decision 46's "sections around the
 * player", which must show in the first or second frame), far (seen, but farther: "as soon as the builders get to
 * them"), and unseen (in a section the last search didn't find visible: it waits, rightly, until one does; counted, not
 * timed). Only what changed during the capture. Only with {@code -Dkbench.changeTimes=true} (the bench recorder reads it
 * through reflection); otherwise every hook is one static check, and nothing is stamped.
 */
public final class ChangeTimes {
    public static final boolean ENABLED = Boolean.getBoolean("kbench.changeTimes");

    private static final int CAPACITY = 1 << 17;
    private static final int[] FRAMES = new int[CAPACITY];
    private static final long[] NANOS = new long[CAPACITY];
    private static final int[] FAR_FRAMES = new int[CAPACITY];
    private static int count;
    private static int farCount;
    private static int dropped;
    private static int unseen;
    private static long startNanos;
    private static boolean collecting;
    // the main view's frames, counted as each one sets up its terrain (SimpleWorldRenderer.setupTerrain, once a frame,
    // before it submits rebuilds and uploads the finished ones)
    private static int frame;
    // what the builders and the uploads did during the capture (docs/blocks/PHASE1.md 4), all on the render thread
    private static int nearSubmits;
    private static int otherSubmits;
    private static int sortSubmits;
    private static int cancelled;
    private static int results;
    private static int uploadFrames;
    private static int resultsMax;
    private static long uploadBytes;
    private static int compactions;
    private static int growths;
    private static long copyBytes;

    private ChangeTimes() {
    }

    /** A build or a sort was submitted: by near-first ([near]), or from the search's lists. */
    public static void submitted(boolean near, boolean sort) {
        if (!collecting) return;
        if (near) nearSubmits++;
        else if (sort) sortSubmits++;
        else otherSubmits++;
    }

    /** Near-first cancelled a build of a section that hadn't started. */
    public static void cancelled() {
        if (collecting) cancelled++;
    }

    /** [n] results passed the filter and are uploaded in this frame. */
    public static void uploaded(int n) {
        if (!collecting || n == 0) return;
        results += n;
        uploadFrames++;
        if (n > resultsMax) resultsMax = n;
    }

    /** [bytes] went into a geometry or index arena through the staging buffer. */
    public static void uploadedBytes(long bytes) {
        if (collecting) uploadBytes += bytes;
    }

    /** An arena was reallocated, at its own capacity (compacted) or larger ([grown]), copying its [bytes] of live data. */
    public static void resized(boolean grown, long bytes) {
        if (!collecting) return;
        if (grown) growths++;
        else compactions++;
        copyBytes += bytes;
    }

    /** A frame sets up its terrain. */
    public static void frame() {
        frame++;
    }

    /**
     * A rebuild was scheduled for [section], which the last search found [visible] or not, [near] the camera or not: its
     * oldest change not shown yet, if it has none.
     */
    public static void changed(RenderSection section, boolean visible, boolean near) {
        if (section.changeNanos == 0L) {
            section.changeNanos = System.nanoTime();
            // the next frame to set up its terrain is the first that could show it
            section.changeFrame = visible ? frame + 1 : -1;
            section.changeNear = near;
        }
    }

    /** A rebuild of [section] whose task was made at [createdNanos] is uploaded in this frame. */
    public static void built(RenderSection section, long createdNanos) {
        long change = section.changeNanos;
        if (change == 0L || createdNanos < change) {
            return;
        }
        section.changeNanos = 0L;
        // only what changed during the capture
        if (!collecting || change < startNanos) {
            return;
        }
        if (section.changeFrame < 0) {
            unseen++;
        } else if (!section.changeNear) {
            if (farCount < CAPACITY) FAR_FRAMES[farCount++] = frame - section.changeFrame;
        } else if (count == CAPACITY) {
            dropped++;
        } else {
            FRAMES[count] = frame - section.changeFrame;
            NANOS[count] = System.nanoTime() - change;
            count++;
        }
    }

    /** A capture starts: the changes made from here on are counted. */
    public static void start() {
        count = 0;
        farCount = 0;
        dropped = 0;
        unseen = 0;
        nearSubmits = 0;
        otherSubmits = 0;
        sortSubmits = 0;
        cancelled = 0;
        results = 0;
        uploadFrames = 0;
        resultsMax = 0;
        uploadBytes = 0L;
        compactions = 0;
        growths = 0;
        copyBytes = 0L;
        startNanos = System.nanoTime();
        collecting = true;
    }

    /**
     * A capture ends: "near,frames_p50,frames_p90,frames_max,ms_p50,ms_p90,ms_max,frames_0,frames_1,frames_2_3,frames_4_up,
     * far,far_frames_p50,far_frames_p90,far_frames_max,unseen,near_submits,other_submits,sort_submits,cancelled,results,
     * upload_frames,results_max,upload_kb,compactions,growths,copy_kb": the near changes' times (the four after them: how
     * many showed 0, 1, 2 to 3 and 4 or more frames late), the far ones' in frames, and how many were unseen; then the
     * builds submitted by near-first, the other builds and the sorts submitted from the search's lists, the builds
     * near-first cancelled before they started, the results uploaded, the frames that uploaded any and the most in one,
     * the kilobytes uploaded, and the arenas reallocated at their own size (compacted) or grown, with the kilobytes those
     * copied.
     */
    public static String finish() {
        collecting = false;
        StringBuilder out = new StringBuilder(128);
        int n = count;
        if (n == 0) {
            out.append("0,,,,,,,0,0,0,0");
        } else {
            int[] frames = Arrays.copyOf(FRAMES, n);
            long[] nanos = Arrays.copyOf(NANOS, n);
            Arrays.sort(frames);
            Arrays.sort(nanos);
            int zero = 0, one = 0, few = 0, many = 0;
            for (int f : frames) {
                if (f <= 0) zero++;
                else if (f == 1) one++;
                else if (f <= 3) few++;
                else many++;
            }
            out.append(String.format(Locale.ROOT, "%d,%d,%d,%d,%.3f,%.3f,%.3f,%d,%d,%d,%d", n + dropped,
                    frames[n / 2], frames[Math.min(n - 1, (int) (n * 0.9))], frames[n - 1],
                    nanos[n / 2] / 1.0e6, nanos[Math.min(n - 1, (int) (n * 0.9))] / 1.0e6, nanos[n - 1] / 1.0e6,
                    zero, one, few, many));
        }
        int f = farCount;
        if (f == 0) {
            out.append(",0,,,");
        } else {
            int[] far = Arrays.copyOf(FAR_FRAMES, f);
            Arrays.sort(far);
            out.append(String.format(Locale.ROOT, ",%d,%d,%d,%d", f, far[f / 2], far[Math.min(f - 1, (int) (f * 0.9))], far[f - 1]));
        }
        out.append(',').append(unseen);
        out.append(String.format(Locale.ROOT, ",%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d", nearSubmits, otherSubmits, sortSubmits,
                cancelled, results, uploadFrames, resultsMax, uploadBytes / 1024, compactions, growths, copyBytes / 1024));
        return out.toString();
    }
}
