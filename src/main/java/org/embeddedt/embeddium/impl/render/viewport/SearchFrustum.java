package org.embeddedt.embeddium.impl.render.viewport;

import org.embeddedt.embeddium.impl.render.viewport.frustum.SimpleFrustum;
import org.embeddedt.embeddium.impl.util.PositionUtil;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Kora: the terrain search's view when the search runs off the render thread (RenderSectionManager). A frame then
 * draws the search an earlier frame started, so the search must see everything the camera can see a frame later: its
 * frustum is turned out by a margin on every side, and its apex pulled back along the view, which moves every side plane
 * out by the pull times the sine of its half-angle. A frame whose camera has turned or moved more than the last search's
 * margins allow, changed its field of view, or entered another section searches on the render thread instead
 * ({@link #isWithinMargin}), as without this.
 * <p>
 * The margins follow the camera: twice its recent turn and move per frame (each the largest of the last frames', fading),
 * between {@link #MIN_MARGIN_DEGREES} and {@link #MAX_MARGIN_DEGREES} of turn and {@link #MIN_PULL_BACK} and
 * {@link #MAX_PULL_BACK} blocks of pull. A straight flight that doesn't turn widens the search by almost nothing; a camera
 * that starts turning faster than the margin searches on the render thread for a frame or two, until the margin follows.
 * A search made with no margins ({@link #widen}'s exact) is drawn only by frames with its very camera and view: the next
 * frame that moves or turns at all searches on the render thread.
 * <p>
 * The view direction and the field of view come from the frustum's view-projection matrix (projection times the
 * camera's rotation): its last row is the view direction, and its first two rows' lengths are the projection's scales,
 * one over the tangents of the half-angles. Viewports are handed out three in turn, as FrustumMixin's are: a search reads
 * its viewport until the next frame joins it, before the next search starts.
 */
public final class SearchFrustum {
    private static final double MIN_MARGIN_DEGREES = 0.1;
    private static final double MAX_MARGIN_DEGREES = 1.0;
    private static final double MIN_MARGIN = Math.toRadians(MIN_MARGIN_DEGREES);
    private static final double MAX_MARGIN = Math.toRadians(MAX_MARGIN_DEGREES);

    /** How far back along the view the search's frustum starts, in blocks. */
    private static final double MIN_PULL_BACK = 0.25;
    private static final double MAX_PULL_BACK = 2.0;

    /** How fast the recent motion fades, per search (each frame the camera moves). */
    private static final double MOTION_FADE = 0.98;

    /** A change of either half-angle's tangent beyond this share (a field of view effect, a zoom) is a new view. */
    private static final double FOV_TOLERANCE = 0.002;

    private final Viewport[] viewports = new Viewport[3];
    private final FrustumIntersection[] intersections = new FrustumIntersection[3];
    private final SimpleFrustum[] frustums = new SimpleFrustum[3];
    private final Matrix4f matrix = new Matrix4f();
    private int next;

    // The last search's camera, and the margins its frustum was widened by.
    private boolean hasSearch;
    private double searchX, searchY, searchZ;
    private int searchSectionX, searchSectionY, searchSectionZ;
    private double searchForwardX, searchForwardY, searchForwardZ;
    private double searchTanX, searchTanY;
    private double searchTurnMargin;
    private double searchMoveMargin;
    // Kora: a search for its own camera alone (widen's exact), and that camera's view-projection matrix, which a frame
    // must match to draw it.
    private boolean searchExact;
    private final Matrix4f searchMatrix = new Matrix4f();

    // The camera's recent turn (radians) and move (blocks) from one search to the next.
    private double recentTurn;
    private double recentMove;

    public SearchFrustum() {
        for (int i = 0; i < 3; i++) {
            this.intersections[i] = new FrustumIntersection();
            this.frustums[i] = new SimpleFrustum(this.intersections[i]);
        }
    }

    /**
     * {@return whether the last search, made with {@link #widen}, still covers this view} Its camera must be in the same
     * section, have moved and turned less than the last search's margins allow, and kept its field of view. Notes the
     * camera's motion since, for the next search's margins.
     */
    public boolean isWithinMargin(Viewport view) {
        Matrix4fc vp = view.getVpMatrix();

        if (!this.hasSearch || vp == null) {
            return false;
        }

        var transform = view.getTransform();
        double x = transform.x, y = transform.y, z = transform.z;

        double dx = x - this.searchX, dy = y - this.searchY, dz = z - this.searchZ;
        double move = Math.sqrt(dx * dx + dy * dy + dz * dz);

        double fx = vp.m03(), fy = vp.m13(), fz = vp.m23();
        double length = Math.sqrt(fx * fx + fy * fy + fz * fz);

        if (length == 0.0) {
            return false;
        }

        double cos = (fx * this.searchForwardX + fy * this.searchForwardY + fz * this.searchForwardZ) / length;
        double turn = Math.acos(Math.max(-1.0, Math.min(1.0, cos)));

        this.recentTurn = Math.max(turn, this.recentTurn * MOTION_FADE);
        this.recentMove = Math.max(move, this.recentMove * MOTION_FADE);

        if (this.searchExact) {
            return move == 0.0 && isSameView(this.searchMatrix, vp);
        }

        if (PositionUtil.posToSectionCoord(x) != this.searchSectionX || PositionUtil.posToSectionCoord(y) != this.searchSectionY
                || PositionUtil.posToSectionCoord(z) != this.searchSectionZ) {
            return false;
        }

        if (move > this.searchMoveMargin || turn > this.searchTurnMargin) {
            return false;
        }

        double tanX = halfAngleTangent(vp.m00(), vp.m10(), vp.m20());
        double tanY = halfAngleTangent(vp.m01(), vp.m11(), vp.m21());

        return Math.abs(tanX - this.searchTanX) <= this.searchTanX * FOV_TOLERANCE
                && Math.abs(tanY - this.searchTanY) <= this.searchTanY * FOV_TOLERANCE;
    }

    /**
     * {@return a viewport like {@code view} for the search, with its frustum widened by margins that follow the camera's
     * recent motion} Remembers the view and the margins as the last search's. Without a view-projection matrix the view
     * is returned as it is, and the next frame searches on the render thread.
     *
     * @param exact Kora: no margins: only a frame with this very camera and view draws the search (the raster's search
     *              while the camera holds still, which can then cull for this camera alone; RenderSectionManager)
     */
    public Viewport widen(Viewport view, boolean exact) {
        Matrix4fc vp = view.getVpMatrix();

        if (vp == null) {
            this.hasSearch = false;
            return view;
        }

        var transform = view.getTransform();

        double fx = vp.m03(), fy = vp.m13(), fz = vp.m23();
        double length = Math.sqrt(fx * fx + fy * fy + fz * fz);
        double tanX = halfAngleTangent(vp.m00(), vp.m10(), vp.m20());
        double tanY = halfAngleTangent(vp.m01(), vp.m11(), vp.m21());

        if (length == 0.0 || !(tanX > 0.0) || !(tanY > 0.0) || Double.isInfinite(tanX) || Double.isInfinite(tanY)) {
            this.hasSearch = false;
            return view;
        }

        fx /= length;
        fy /= length;
        fz /= length;

        double angleX = Math.atan(tanX), angleY = Math.atan(tanY);
        double sine = Math.sin(Math.min(angleX, angleY));

        // Twice the recent motion: the camera keeps the search's view for a frame as long as it doesn't speed up past it.
        double turnMargin = exact ? 0.0 : Math.max(MIN_MARGIN, Math.min(MAX_MARGIN, 2.0 * this.recentTurn));
        // Pulling the apex back moves the narrower side plane out by the pull times its half-angle's sine; the camera may
        // move half of that (the other half for the planes' turn and the matrix's float rounding).
        double pullBack = exact ? 0.0 : Math.max(MIN_PULL_BACK, Math.min(MAX_PULL_BACK, 4.0 * this.recentMove / sine));

        // Each clip-space side scaled down so the plane turns out by the margin: tan(a) / tan(a + margin).
        float scaleX = (float) (tanX / Math.tan(Math.min(angleX + turnMargin, Math.PI / 2 - 1.0e-3)));
        float scaleY = (float) (tanY / Math.tan(Math.min(angleY + turnMargin, Math.PI / 2 - 1.0e-3)));

        // The apex pulled back along the view: points are tested as if seen from behind the camera.
        this.matrix.set(vp)
                .translate((float) (fx * pullBack), (float) (fy * pullBack), (float) (fz * pullBack))
                .scaleLocal(scaleX, scaleY, 1.0f);

        int index = this.next;
        this.next = (index + 1) % 3;

        this.intersections[index].set(this.matrix);

        Viewport viewport = this.viewports[index];

        if (viewport == null) {
            viewport = new Viewport(this.frustums[index], new org.joml.Vector3d(transform.x, transform.y, transform.z), vp);
            this.viewports[index] = viewport;
        } else {
            viewport.set(this.frustums[index], transform.x, transform.y, transform.z, vp);
        }

        this.hasSearch = true;
        this.searchX = transform.x;
        this.searchY = transform.y;
        this.searchZ = transform.z;
        this.searchSectionX = PositionUtil.posToSectionCoord(transform.x);
        this.searchSectionY = PositionUtil.posToSectionCoord(transform.y);
        this.searchSectionZ = PositionUtil.posToSectionCoord(transform.z);
        this.searchForwardX = fx;
        this.searchForwardY = fy;
        this.searchForwardZ = fz;
        this.searchTanX = tanX;
        this.searchTanY = tanY;
        this.searchTurnMargin = turnMargin;
        this.searchMoveMargin = 0.5 * pullBack * sine;
        this.searchExact = exact;
        this.searchMatrix.set(vp);

        return viewport;
    }

    /**
     * {@return how far in blocks a camera may have moved from the last search's and still draw it ({@link #isWithinMargin}),
     * or zero if no frame will} Only frames whose camera is within it draw the search.
     */
    public double moveMargin() {
        return this.hasSearch ? this.searchMoveMargin : 0.0;
    }

    /** Forgets the last search, so the next frame searches on the render thread. */
    public void reset() {
        this.hasSearch = false;
    }

    /**
     * Kora: forgets the camera's recent motion, once it holds still (RenderSectionManager#setCameraStill): the next
     * search's margins are the smallest. The motion otherwise fades only as searches run, and a still camera searches
     * rarely, so a teleport's move would keep the margins (and the raster's erosion, which follows them) at their largest
     * for as long as the camera stood: past half a block, which takes walls one block thick out of the raster.
     */
    public void forgetMotion() {
        this.recentTurn = 0.0;
        this.recentMove = 0.0;
    }

    /**
     * Kora: how far apart two view-projection matrices may be, entry by entry, and still show the same view: a
     * hundred-thousandth, which turns the view by about a hundredth of a pixel at 1920 x 1080, or moves the eye by about
     * as much of a block. View bobbing settles by 0.6 a tick after the player stops walking and keeps changing the matrix
     * for ten seconds before its float reaches its floor; within this it is the same view after about a second.
     */
    public static final float VIEW_TOLERANCE = 1.0e-5f;

    /** Kora: whether two view-projection matrices show the same view, within {@link #VIEW_TOLERANCE}. */
    public static boolean isSameView(Matrix4fc a, Matrix4fc b) {
        return a.equals(b, VIEW_TOLERANCE);
    }

    /** One over the length of a projection row's rotation part: the tangent of that side's half-angle. */
    private static double halfAngleTangent(float a, float b, float c) {
        return 1.0 / Math.sqrt((double) a * a + (double) b * b + (double) c * c);
    }
}
