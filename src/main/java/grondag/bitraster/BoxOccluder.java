/*
 *  Copyright 2019, 2020 grondag
 *
 *  Licensed under the Apache License, Version 2.0 (the "License"); you may not
 *  use this file except in compliance with the License.  You may obtain a copy
 *  of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 *  WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.  See the
 *  License for the specific language governing permissions and limitations under
 *  the License.
 */

package grondag.bitraster;

import static grondag.bitraster.Constants.CAMERA_PRECISION_BITS;
import static grondag.bitraster.Constants.CAMERA_PRECISION_UNITY;
import static grondag.bitraster.Constants.DOWN;
import static grondag.bitraster.Constants.EAST;
import static grondag.bitraster.Constants.NORTH;
import static grondag.bitraster.Constants.PROJECTED_VERTEX_STRIDE;
import static grondag.bitraster.Constants.SOUTH;
import static grondag.bitraster.Constants.UP;
import static grondag.bitraster.Constants.V000;
import static grondag.bitraster.Constants.V001;
import static grondag.bitraster.Constants.V010;
import static grondag.bitraster.Constants.V011;
import static grondag.bitraster.Constants.V100;
import static grondag.bitraster.Constants.V101;
import static grondag.bitraster.Constants.V110;
import static grondag.bitraster.Constants.V111;
import static grondag.bitraster.Constants.WEST;

import java.util.function.Consumer;

public abstract class BoxOccluder {
	/** How close face must be to trigger aggressive refresh of occlusion. */
	private static final int NEAR_RANGE = 8 << CAMERA_PRECISION_BITS;

	private final Matrix4L baseMvpMatrix = new Matrix4L();

	protected final AbstractRasterizer raster;
	private int occlusionVersion = 1;
	protected final BoxTest[] partiallyClearTests = new BoxTest[128];
	protected final BoxTest[] partiallyOccludedTests = new BoxTest[128];
	protected final BoxDraw[] boxDraws = new BoxDraw[128];
	private long viewX;
	private long viewY;
	private long viewZ;
	// Add these to region-relative box coordinates to get camera-relative coordinates
	// They are in camera fixed precision.
	protected int offsetX;
	protected int offsetY;
	protected int offsetZ;
	private int occlusionRange;
	private int regionSquaredChunkDist;
	private int viewVersion = -1;
	private int regionVersion = -1;
	private volatile boolean forceRedraw = false;
	private int maxSquaredChunkDistance;
	private boolean hasNearOccluders = false;
	private boolean drawNearOccluders = true;

	/**
	 * Outline of a box as seen from the camera side encoded by the face-visibility outcome: the union of the
	 * visible faces' quads with their shared edges removed, wound consistently with the quad tables below.
	 * Drawing or testing this one convex polygon replaces two or three overlapping quads. The quad tables
	 * remain as the fallback when a corner needs near-plane clipping.
	 */
	private static final int[][] SILHOUETTES = new int[64][];

	static {
		SILHOUETTES[UP] = new int[] { V110, V010, V011, V111 };
		SILHOUETTES[DOWN] = new int[] { V000, V100, V101, V001 };
		SILHOUETTES[EAST] = new int[] { V101, V100, V110, V111 };
		SILHOUETTES[WEST] = new int[] { V000, V001, V011, V010 };
		SILHOUETTES[NORTH] = new int[] { V100, V000, V010, V110 };
		SILHOUETTES[SOUTH] = new int[] { V001, V101, V111, V011 };
		SILHOUETTES[UP | EAST] = new int[] { V110, V010, V011, V111, V101, V100 };
		SILHOUETTES[UP | WEST] = new int[] { V011, V111, V110, V010, V000, V001 };
		SILHOUETTES[UP | NORTH] = new int[] { V010, V011, V111, V110, V100, V000 };
		SILHOUETTES[UP | SOUTH] = new int[] { V111, V110, V010, V011, V001, V101 };
		SILHOUETTES[DOWN | EAST] = new int[] { V101, V001, V000, V100, V110, V111 };
		SILHOUETTES[DOWN | WEST] = new int[] { V000, V100, V101, V001, V011, V010 };
		SILHOUETTES[DOWN | NORTH] = new int[] { V100, V101, V001, V000, V010, V110 };
		SILHOUETTES[DOWN | SOUTH] = new int[] { V001, V000, V100, V101, V111, V011 };
		SILHOUETTES[NORTH | EAST] = new int[] { V100, V000, V010, V110, V111, V101 };
		SILHOUETTES[NORTH | WEST] = new int[] { V010, V110, V100, V000, V001, V011 };
		SILHOUETTES[SOUTH | EAST] = new int[] { V111, V011, V001, V101, V100, V110 };
		SILHOUETTES[SOUTH | WEST] = new int[] { V001, V101, V111, V011, V010, V000 };
		SILHOUETTES[UP | EAST | NORTH] = new int[] { V011, V111, V101, V100, V000, V010 };
		SILHOUETTES[UP | WEST | NORTH] = new int[] { V111, V110, V100, V000, V001, V011 };
		SILHOUETTES[UP | EAST | SOUTH] = new int[] { V010, V011, V001, V101, V100, V110 };
		SILHOUETTES[UP | WEST | SOUTH] = new int[] { V110, V010, V000, V001, V101, V111 };
		SILHOUETTES[DOWN | EAST | NORTH] = new int[] { V001, V000, V010, V110, V111, V101 };
		SILHOUETTES[DOWN | WEST | NORTH] = new int[] { V101, V001, V011, V010, V110, V100 };
		SILHOUETTES[DOWN | EAST | SOUTH] = new int[] { V000, V100, V110, V111, V011, V001 };
		SILHOUETTES[DOWN | WEST | SOUTH] = new int[] { V100, V101, V111, V011, V010, V000 };
	}

	public BoxOccluder(AbstractRasterizer raster) {
		this.raster = raster;

		partiallyClearTests[0] = (x0, y0, z0, x1, y1, z1) -> {
			return false;
		};

		partiallyClearTests[UP] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V110, V010, V011, V111);
		};

		partiallyClearTests[DOWN] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			return raster.isQuadPartiallyClear(V000, V100, V101, V001);
		};

		partiallyClearTests[EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V101, V100, V110, V111);
		};

		partiallyClearTests[WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			return raster.isQuadPartiallyClear(V000, V001, V011, V010);
		};

		partiallyClearTests[NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyClear(V100, V000, V010, V110);
		};

		partiallyClearTests[SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V001, V101, V111, V011);
		};

		// NB: Split across two quads to give more evenly-sized test regions vs potentially one big and one very small
		partiallyClearTests[UP | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V110, V010, V011, V111)
					|| raster.isQuadPartiallyClear(V101, V100, V110, V111);
		};

		partiallyClearTests[UP | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V110, V010, V011, V111)
					|| raster.isQuadPartiallyClear(V000, V001, V011, V010);
		};

		partiallyClearTests[UP | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V110, V010, V011, V111)
					|| raster.isQuadPartiallyClear(V100, V000, V010, V110);
		};

		partiallyClearTests[UP | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V110, V010, V011, V111)
					|| raster.isQuadPartiallyClear(V001, V101, V111, V011);
		};

		partiallyClearTests[DOWN | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V000, V100, V101, V001)
					|| raster.isQuadPartiallyClear(V101, V100, V110, V111);
		};

		partiallyClearTests[DOWN | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			return raster.isQuadPartiallyClear(V000, V100, V101, V001)
					|| raster.isQuadPartiallyClear(V000, V001, V011, V010);
		};

		partiallyClearTests[DOWN | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyClear(V000, V100, V101, V001)
					|| raster.isQuadPartiallyClear(V100, V000, V010, V110);
		};

		partiallyClearTests[DOWN | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V000, V100, V101, V001)
					|| raster.isQuadPartiallyClear(V001, V101, V111, V011);
		};

		partiallyClearTests[NORTH | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V100, V000, V010, V110)
					|| raster.isQuadPartiallyClear(V101, V100, V110, V111);
		};

		partiallyClearTests[NORTH | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyClear(V100, V000, V010, V110)
					|| raster.isQuadPartiallyClear(V000, V001, V011, V010);
		};

		partiallyClearTests[SOUTH | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V001, V101, V111, V011)
					|| raster.isQuadPartiallyClear(V101, V100, V110, V111);
		};

		partiallyClearTests[SOUTH | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V001, V101, V111, V011)
					|| raster.isQuadPartiallyClear(V000, V001, V011, V010);
		};

		// NB: When three faces are visible, omit nearest vertex and draw two quads instead of three.

		partiallyClearTests[UP | EAST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V011, V111, V101, V100)
					|| raster.isQuadPartiallyClear(V100, V000, V010, V011);
		};

		partiallyClearTests[UP | WEST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V111, V110, V100, V000)
					|| raster.isQuadPartiallyClear(V000, V001, V011, V111);
		};

		partiallyClearTests[UP | EAST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyClear(V010, V011, V001, V101)
					|| raster.isQuadPartiallyClear(V101, V100, V110, V010);
		};

		partiallyClearTests[UP | WEST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V110, V010, V000, V001)
					|| raster.isQuadPartiallyClear(V001, V101, V111, V110);
		};

		partiallyClearTests[DOWN | EAST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V001, V000, V010, V110)
					|| raster.isQuadPartiallyClear(V110, V111, V101, V001);
		};

		partiallyClearTests[DOWN | WEST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyClear(V101, V001, V011, V010)
					|| raster.isQuadPartiallyClear(V010, V110, V100, V101);
		};

		partiallyClearTests[DOWN | EAST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V000, V100, V110, V111)
					|| raster.isQuadPartiallyClear(V111, V011, V001, V000);
		};

		partiallyClearTests[DOWN | WEST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyClear(V100, V101, V111, V011)
					|| raster.isQuadPartiallyClear(V011, V010, V000, V100);
		};

		////

		partiallyOccludedTests[0] = (x0, y0, z0, x1, y1, z1) -> {
			return false;
		};

		partiallyOccludedTests[UP] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V110, V010, V011, V111);
		};

		partiallyOccludedTests[DOWN] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			return raster.isQuadPartiallyOccluded(V000, V100, V101, V001);
		};

		partiallyOccludedTests[EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V101, V100, V110, V111);
		};

		partiallyOccludedTests[WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			return raster.isQuadPartiallyOccluded(V000, V001, V011, V010);
		};

		partiallyOccludedTests[NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyOccluded(V100, V000, V010, V110);
		};

		partiallyOccludedTests[SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V001, V101, V111, V011);
		};

		// NB: Split across two quads to give more evenly-sized test regions vs potentially one big and one very small
		partiallyOccludedTests[UP | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V110, V010, V011, V111)
					|| raster.isQuadPartiallyOccluded(V101, V100, V110, V111);
		};

		partiallyOccludedTests[UP | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V110, V010, V011, V111)
					|| raster.isQuadPartiallyOccluded(V000, V001, V011, V010);
		};

		partiallyOccludedTests[UP | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V110, V010, V011, V111)
					|| raster.isQuadPartiallyOccluded(V100, V000, V010, V110);
		};

		partiallyOccludedTests[UP | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V110, V010, V011, V111)
					|| raster.isQuadPartiallyOccluded(V001, V101, V111, V011);
		};

		partiallyOccludedTests[DOWN | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V000, V100, V101, V001)
					|| raster.isQuadPartiallyOccluded(V101, V100, V110, V111);
		};

		partiallyOccludedTests[DOWN | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			return raster.isQuadPartiallyOccluded(V000, V100, V101, V001)
					|| raster.isQuadPartiallyOccluded(V000, V001, V011, V010);
		};

		partiallyOccludedTests[DOWN | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyOccluded(V000, V100, V101, V001)
					|| raster.isQuadPartiallyOccluded(V100, V000, V010, V110);
		};

		partiallyOccludedTests[DOWN | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V000, V100, V101, V001)
					|| raster.isQuadPartiallyOccluded(V001, V101, V111, V011);
		};

		partiallyOccludedTests[NORTH | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V100, V000, V010, V110)
					|| raster.isQuadPartiallyOccluded(V101, V100, V110, V111);
		};

		partiallyOccludedTests[NORTH | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyOccluded(V100, V000, V010, V110)
					|| raster.isQuadPartiallyOccluded(V000, V001, V011, V010);
		};

		partiallyOccludedTests[SOUTH | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V001, V101, V111, V011)
					|| raster.isQuadPartiallyOccluded(V101, V100, V110, V111);
		};

		partiallyOccludedTests[SOUTH | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V001, V101, V111, V011)
					|| raster.isQuadPartiallyOccluded(V000, V001, V011, V010);
		};

		// NB: When three faces are visible, omit nearest vertex and draw two quads instead of three.

		partiallyOccludedTests[UP | EAST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V011, V111, V101, V100)
					|| raster.isQuadPartiallyOccluded(V100, V000, V010, V011);
		};

		partiallyOccludedTests[UP | WEST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V111, V110, V100, V000)
					|| raster.isQuadPartiallyOccluded(V000, V001, V011, V111);
		};

		partiallyOccludedTests[UP | EAST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyOccluded(V010, V011, V001, V101)
					|| raster.isQuadPartiallyOccluded(V101, V100, V110, V010);
		};

		partiallyOccludedTests[UP | WEST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V110, V010, V000, V001)
					|| raster.isQuadPartiallyOccluded(V001, V101, V111, V110);
		};

		partiallyOccludedTests[DOWN | EAST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V001, V000, V010, V110)
					|| raster.isQuadPartiallyOccluded(V110, V111, V101, V001);
		};

		partiallyOccludedTests[DOWN | WEST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			return raster.isQuadPartiallyOccluded(V101, V001, V011, V010)
					|| raster.isQuadPartiallyOccluded(V010, V110, V100, V101);
		};

		partiallyOccludedTests[DOWN | EAST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V000, V100, V110, V111)
					|| raster.isQuadPartiallyOccluded(V111, V011, V001, V000);
		};

		partiallyOccludedTests[DOWN | WEST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			return raster.isQuadPartiallyOccluded(V100, V101, V111, V011)
					|| raster.isQuadPartiallyOccluded(V011, V010, V000, V100);
		};

		////

		boxDraws[0] = (x0, y0, z0, x1, y1, z1) -> {
			// NOOP
		};

		boxDraws[UP] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V110, V010, V011, V111);
		};

		boxDraws[DOWN] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.drawQuad(V000, V100, V101, V001);
		};

		boxDraws[EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V101, V100, V110, V111);
		};

		boxDraws[WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.drawQuad(V000, V001, V011, V010);
		};

		boxDraws[NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.drawQuad(V100, V000, V010, V110);
		};

		boxDraws[SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V001, V101, V111, V011);
		};

		// NB: Split across two quads to give more evenly-sized test regions vs potentially one big and one very small
		boxDraws[UP | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V110, V010, V011, V111);
			raster.drawQuad(V101, V100, V110, V111);
		};

		boxDraws[UP | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V110, V010, V011, V111);
			raster.drawQuad(V000, V001, V011, V010);
		};

		boxDraws[UP | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V110, V010, V011, V111);
			raster.drawQuad(V100, V000, V010, V110);
		};

		boxDraws[UP | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V110, V010, V011, V111);
			raster.drawQuad(V001, V101, V111, V011);
		};

		boxDraws[DOWN | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V000, V100, V101, V001);
			raster.drawQuad(V101, V100, V110, V111);
		};

		boxDraws[DOWN | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.drawQuad(V000, V100, V101, V001);
			raster.drawQuad(V000, V001, V011, V010);
		};

		boxDraws[DOWN | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.drawQuad(V000, V100, V101, V001);
			raster.drawQuad(V100, V000, V010, V110);
		};

		boxDraws[DOWN | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V000, V100, V101, V001);
			raster.drawQuad(V001, V101, V111, V011);
		};

		boxDraws[NORTH | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V100, V000, V010, V110);
			raster.drawQuad(V101, V100, V110, V111);
		};

		boxDraws[NORTH | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.drawQuad(V100, V000, V010, V110);
			raster.drawQuad(V000, V001, V011, V010);
		};

		boxDraws[SOUTH | EAST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V001, V101, V111, V011);
			raster.drawQuad(V101, V100, V110, V111);
		};

		boxDraws[SOUTH | WEST] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V001, V101, V111, V011);
			raster.drawQuad(V000, V001, V011, V010);
		};

		// NB: When three faces are visible, omit nearest vertex and draw two quads instead of three.

		boxDraws[UP | EAST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V011, V111, V101, V100);
			raster.drawQuad(V100, V000, V010, V011);
		};

		boxDraws[UP | WEST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V111, V110, V100, V000);
			raster.drawQuad(V000, V001, V011, V111);
		};

		boxDraws[UP | EAST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.drawQuad(V010, V011, V001, V101);
			raster.drawQuad(V101, V100, V110, V010);
		};

		boxDraws[UP | WEST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V110, V010, V000, V001);
			raster.drawQuad(V001, V101, V111, V110);
		};

		boxDraws[DOWN | EAST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V001, V000, V010, V110);
			raster.drawQuad(V110, V111, V101, V001);
		};

		boxDraws[DOWN | WEST | NORTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V110, x1, y1, z0);
			raster.drawQuad(V101, V001, V011, V010);
			raster.drawQuad(V010, V110, V100, V101);
		};

		boxDraws[DOWN | EAST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V001, x0, y0, z1);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V110, x1, y1, z0);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V000, V100, V110, V111);
			raster.drawQuad(V111, V011, V001, V000);
		};

		boxDraws[DOWN | WEST | SOUTH] = (x0, y0, z0, x1, y1, z1) -> {
			raster.setupVertex(V000, x0, y0, z0);
			raster.setupVertex(V010, x0, y1, z0);
			raster.setupVertex(V011, x0, y1, z1);
			raster.setupVertex(V100, x1, y0, z0);
			raster.setupVertex(V101, x1, y0, z1);
			raster.setupVertex(V111, x1, y1, z1);
			raster.drawQuad(V100, V101, V111, V011);
			raster.drawQuad(V011, V010, V000, V100);
		};
	}

	@Override
	public final String toString() {
		return String.format("OcclusionVersion:%d  viewX:%d  viewY:%d  viewZ:%d  offsetX:%d  offsetY:%d  offsetZ:%d viewVersion:%d  regionVersion:%d  forceRedraw:%b  matrix:%s",
				occlusionVersion, viewX, viewY, viewZ, offsetX, offsetY, offsetZ, viewVersion, regionVersion, forceRedraw, raster.mvpMatrix.toString());
	}

	public void copyFrom(BoxOccluder source) {
		baseMvpMatrix.copyFrom(source.baseMvpMatrix);
		raster.copyFrom(source.raster);
		viewX = source.viewX;
		viewY = source.viewY;
		viewZ = source.viewZ;

		offsetX = source.offsetX;
		offsetY = source.offsetY;
		offsetZ = source.offsetZ;

		occlusionRange = source.occlusionRange;

		viewVersion = source.viewVersion;
		regionVersion = source.regionVersion;
		occlusionVersion = source.occlusionVersion;
		maxSquaredChunkDistance = source.maxSquaredChunkDistance;

		forceRedraw = source.forceRedraw;
	}

	/**
	 * Incremented each time the occluder is cleared and redrawn.
	 * Previously tested regions can reuse test results if their version matches.
	 * However, they must still be drawn (if visible) if indicated by {@link #clearSceneIfNeeded(int, int)}.
	 */
	public final int occlusionVersion() {
		return occlusionVersion;
	}

	/**
	 * For perspective occluders, controls if near occluders are drawn.
	 * Has no effect on testing.  Meant to reduce flickering and gaps
	 * when the camera is moving around nearby terrain. Defaults to true
	 * and setting persists until it is changed again.
	 */
	public void drawNearOccluders(boolean val) {
		drawNearOccluders = val;
	}

	/** Current buffer width in pixels. */
	public final int bufferWidth() {
		return raster.pixelWidth;
	}

	/** Current buffer height in pixels. */
	public final int bufferHeight() {
		return raster.pixelHeight;
	}

	/**
	 * Changes the buffer size; call before {@link #prepareScene} since the buffer is discarded.
	 * @param tileWidth tiles across, see {@link Constants#DEFAULT_SIZE_TILES}
	 * @param tileHeight tiles down, likewise
	 */
	public final void resizeBuffer(int tileWidth, int tileHeight) {
		if (tileWidth != raster.tileWidth() || tileHeight != raster.tileHeight()) {
			raster.resize(tileWidth, tileHeight);
			forceRedraw = true;
		}
	}

	/**
	 * Force update to new version.
	 */
	public final void invalidate() {
		forceRedraw = true;
	}

	public final void prepareRegion(int originX, int originY, int originZ, int occlusionRange, int squaredChunkDistance) {
		this.occlusionRange = occlusionRange;
		regionSquaredChunkDist = squaredChunkDistance;

		// PERF: could perhaps reuse CameraRelativeCenter values in BuildRenderRegion that are used by Frustum
		offsetX = (int) (((long) originX << CAMERA_PRECISION_BITS) - viewX);
		offsetY = (int) (((long) originY << CAMERA_PRECISION_BITS) - viewY);
		offsetZ = (int) (((long) originZ << CAMERA_PRECISION_BITS) - viewZ);

		raster.setRegionOffset(offsetX, offsetY, offsetZ);
	}

	/**
	 * Check if needs redrawn and prep for redraw if so.
	 * When false, regions should be drawn only if their occluder version is not current.
	 */
	public final boolean prepareScene(int viewVersion, double cameraX, double cameraY, double cameraZ, Consumer<Matrix4L> modelMatrixSetter, Consumer<Matrix4L> projectionMatrixSetter) {
		if (this.viewVersion != viewVersion) {
			final Matrix4L baseMvpMatrix = this.baseMvpMatrix;
			final Matrix4L tempMatrix = raster.mvpMatrix;

			baseMvpMatrix.loadIdentity();

			projectionMatrixSetter.accept(tempMatrix);
			baseMvpMatrix.multiply(tempMatrix);

			modelMatrixSetter.accept(tempMatrix);
			baseMvpMatrix.multiply(tempMatrix);

			viewX = Math.round(cameraX * CAMERA_PRECISION_UNITY);
			viewY = Math.round(cameraY * CAMERA_PRECISION_UNITY);
			viewZ = Math.round(cameraZ * CAMERA_PRECISION_UNITY);

			raster.setMatrix(baseMvpMatrix);
		}

		if (forceRedraw || this.viewVersion != viewVersion) {
			this.viewVersion = viewVersion;
			raster.clear();
			forceRedraw = false;
			hasNearOccluders = false;
			maxSquaredChunkDistance = 0;
			++occlusionVersion;
			return true;
		} else {
			return false;
		}
	}

	/**
	 * True if occlusion includes geometry within the near region.
	 * When true, simple movement distance test isn't sufficient for knowing if redraw is needed.
	 */
	public final boolean hasNearOccluders() {
		return hasNearOccluders;
	}

	//final MicroTimer timer = new MicroTimer("boxTests.apply", 500000);

	public abstract boolean isBoxVisible(int packedBox, int fuzz);

	/**
	 * Does not rely on winding order but instead the distance from
	 * plane with known facing to camera position.
	 *
	 * <p>Not suitable for orthographic perspective.
	 */
	protected final boolean isBoxVisibleFromPerspective(int packedBox, int fuzz) {
		final int x0 = PackedBox.x0(packedBox) - fuzz;
		final int y0 = PackedBox.y0(packedBox) - fuzz;
		final int z0 = PackedBox.z0(packedBox) - fuzz;
		final int x1 = PackedBox.x1(packedBox) + fuzz;
		final int y1 = PackedBox.y1(packedBox) + fuzz;
		final int z1 = PackedBox.z1(packedBox) + fuzz;

		final int offsetX = this.offsetX;
		final int offsetY = this.offsetY;
		final int offsetZ = this.offsetZ;

		int outcome = 0;

		// if camera below top face can't be seen
		if (offsetY < -(y1 << CAMERA_PRECISION_BITS)) {
			outcome |= UP;
		} else if (offsetY > -(y0 << CAMERA_PRECISION_BITS)) {
			outcome |= DOWN;
		}

		if (offsetX < -(x1 << CAMERA_PRECISION_BITS)) {
			outcome |= EAST;
		} else if (offsetX > -(x0 << CAMERA_PRECISION_BITS)) {
			outcome |= WEST;
		}

		if (offsetZ < -(z1 << CAMERA_PRECISION_BITS)) {
			outcome |= SOUTH;
		} else if (offsetZ > -(z0 << CAMERA_PRECISION_BITS)) {
			outcome |= NORTH;
		}

		//timer.start();
		//final boolean result = partiallyClearTests[outcome].apply(x0, y0, z0, x1, y1, z1);
		//timer.stop(false);

		//final int size = (raster.maxPixelY - raster.minPixelY) * (raster.maxPixelX - raster.minPixelX);

		// Small regions ~ 20% of elapsed time, generally fast
		//timer.stop(size <= 576);

		// Very large regions are expensive but rare < 5% of elapsed time
		//timer.stop(size > 500000);

		// Small to moderate are 80% of elapsed time, doesn't seem to be much variation in time
		//timer.stop(size < 100000);

		final int[] silhouette = SILHOUETTES[outcome];

		if (silhouette != null && raster.setupBoxVertices(silhouette, x0, y0, z0, x1, y1, z1)) {
			return raster.isAnyVertexPixelClear(silhouette, silhouette.length)
					|| raster.isPolygonPartiallyClear(silhouette, silhouette.length);
		}

		return partiallyClearTests[outcome].apply(x0, y0, z0, x1, y1, z1);
	}

	/**
	 * Cheap sufficient test: the centre of a convex box projects inside the box's silhouette, so a clear pixel
	 * there proves the box visible with one transform. False only means the full test is still needed.
	 */
	public final boolean isBoxCenterClear(int packedBox) {
		final float cx = (PackedBox.x0(packedBox) + PackedBox.x1(packedBox)) * 0.5f;
		final float cy = (PackedBox.y0(packedBox) + PackedBox.y1(packedBox)) * 0.5f;
		final float cz = (PackedBox.z0(packedBox) + PackedBox.z1(packedBox)) * 0.5f;
		return raster.isPointClear(cx, cy, cz);
	}

	public final boolean isEmptyRegionVisible(int originX, int originY, int originZ, int fuzz) {
		prepareRegion(originX, originY, originZ, 0, 0);
		return isBoxVisible(PackedBox.FULL_BOX, fuzz);
	}

	/**
	 * KORA: {@link #isBoxVisibleFromPerspective} without fuzz, for a search drawn from a camera that may have moved
	 * ({@link #setErosion}): a box any part of which falls off the buffer, or past the near plane, is visible. The buffer
	 * can't vouch for that part, and from the other camera it may be on screen and in the open.
	 */
	protected final boolean isBoxVisibleOrClipped(int packedBox) {
		final int x0 = PackedBox.x0(packedBox);
		final int y0 = PackedBox.y0(packedBox);
		final int z0 = PackedBox.z0(packedBox);
		final int x1 = PackedBox.x1(packedBox);
		final int y1 = PackedBox.y1(packedBox);
		final int z1 = PackedBox.z1(packedBox);

		final int offsetX = this.offsetX;
		final int offsetY = this.offsetY;
		final int offsetZ = this.offsetZ;

		int outcome = 0;

		if (offsetY < -(y1 << CAMERA_PRECISION_BITS)) {
			outcome |= UP;
		} else if (offsetY > -(y0 << CAMERA_PRECISION_BITS)) {
			outcome |= DOWN;
		}

		if (offsetX < -(x1 << CAMERA_PRECISION_BITS)) {
			outcome |= EAST;
		} else if (offsetX > -(x0 << CAMERA_PRECISION_BITS)) {
			outcome |= WEST;
		}

		if (offsetZ < -(z1 << CAMERA_PRECISION_BITS)) {
			outcome |= SOUTH;
		} else if (offsetZ > -(z0 << CAMERA_PRECISION_BITS)) {
			outcome |= NORTH;
		}

		final int[] silhouette = SILHOUETTES[outcome];

		// no silhouette: the camera is inside the box
		if (silhouette == null || !raster.setupBoxVertices(silhouette, x0, y0, z0, x1, y1, z1)
				|| !raster.areVerticesOnBuffer(silhouette, silhouette.length)) {
			return true;
		}

		return raster.isAnyVertexPixelClear(silhouette, silhouette.length)
				|| raster.isPolygonPartiallyClear(silhouette, silhouette.length);
	}

	private final int[] ownTileBounds = new int[4];

	/** KORA: the least erosion an entity's own occluders are drawn with ({@link #isBoxVisibleWithOwnOccluders}). */
	private static final float OWN_EROSION_FLOOR = 0.0625f;

	/**
	 * KORA: the occlusion culling of an entity or block entity (EntityOcclusion): whether any pixel of a box in whole
	 * blocks, from (originX, originY, originZ) and as large as the packed box says, is clear, first against the buffer as
	 * it is (occluders the search has drawn, all in sections nearer the camera, so in front of the box), then, if that
	 * leaves it visible, with occluders from the box's own sections drawn for this test alone: those that lie wholly
	 * between the camera and the box on some axis, from the search's camera and from any camera within the erosion of it.
	 * Such an occluder is in front of the box on every ray from those cameras, though the search draws its section only
	 * after testing the box (a section's occluders may lie behind what's in it): walls in an entity's own section hide it.
	 * They're drawn clipped to the box's own tiles, which are put back after. A box any part of which falls off the
	 * buffer or past the near plane is visible.
	 *
	 * @param squaredChunkDist the squared distance in sections from the camera's section to the box's nearest
	 * @param sectionCount how many sections' occluders {@code sectionOrigins} (x, y, z in blocks, three each) and
	 *                     {@code sectionData} (each a section's bounds, then its occluder boxes) hold
	 */
	public final boolean isBoxVisibleWithOwnOccluders(int originX, int originY, int originZ, int packedBox, int squaredChunkDist,
			int sectionCount, int[] sectionOrigins, int[][] sectionData) {
		prepareRegion(originX, originY, originZ, PackedBox.rangeFromSquareChunkDist(squaredChunkDist), squaredChunkDist);

		if (!isBoxVisibleOrClipped(packedBox)) {
			return false;
		}

		if (sectionCount == 0) {
			return true;
		}

		// the box's silhouette, on the buffer whole, or no test of it can hide it
		final int x0 = PackedBox.x0(packedBox), y0 = PackedBox.y0(packedBox), z0 = PackedBox.z0(packedBox);
		final int x1 = PackedBox.x1(packedBox), y1 = PackedBox.y1(packedBox), z1 = PackedBox.z1(packedBox);
		int outcome = 0;

		if (offsetY < -(y1 << CAMERA_PRECISION_BITS)) {
			outcome |= UP;
		} else if (offsetY > -(y0 << CAMERA_PRECISION_BITS)) {
			outcome |= DOWN;
		}

		if (offsetX < -(x1 << CAMERA_PRECISION_BITS)) {
			outcome |= EAST;
		} else if (offsetX > -(x0 << CAMERA_PRECISION_BITS)) {
			outcome |= WEST;
		}

		if (offsetZ < -(z1 << CAMERA_PRECISION_BITS)) {
			outcome |= SOUTH;
		} else if (offsetZ > -(z0 << CAMERA_PRECISION_BITS)) {
			outcome |= NORTH;
		}

		final int[] silhouette = SILHOUETTES[outcome];

		if (silhouette == null || !raster.setupBoxVertices(silhouette, x0, y0, z0, x1, y1, z1)
				|| !raster.areVerticesOnBuffer(silhouette, silhouette.length)) {
			return true;
		}

		final int[] bounds = ownTileBounds;
		raster.vertexTileBounds(silhouette, silhouette.length, bounds);
		raster.saveTilesAndClip(bounds[0], bounds[1], bounds[2], bounds[3]);

		try {
			// the box in world blocks, and the cameras that may draw the search: within the erosion of its own
			final int bx0 = originX + x0, by0 = originY + y0, bz0 = originZ + z0;
			final int bx1 = originX + x1, by1 = originY + y1, bz1 = originZ + z1;
			final double cx = (double) viewX / CAMERA_PRECISION_UNITY;
			final double cy = (double) viewY / CAMERA_PRECISION_UNITY;
			final double cz = (double) viewZ / CAMERA_PRECISION_UNITY;
			// At least OWN_EROSION_FLOOR, as for a camera that may have moved that far: the boxes are then grown past their
			// backed faces into the opaque blocks there, as at any erosion, where the raw boxes a wall is built of leave its
			// corners and seams open (the 3.3 path's search for a still camera, whose erosion is zero, hid about half the
			// boxes the modern path's did). What that hides is hidden from every camera within the floor of the search's,
			// its own among them (tools/engine/check-entity-culling.ps1); a full block's growth at zero erosion wasn't.
			final float erosion = Math.max(this.erosion, OWN_EROSION_FLOOR);
			boolean drew = false;

			for (int s = 0; s < sectionCount; s++) {
				final int[] data = sectionData[s];
				final int sx = sectionOrigins[s * 3], sy = sectionOrigins[s * 3 + 1], sz = sectionOrigins[s * 3 + 2];
				prepareRegion(sx, sy, sz, PackedBox.RANGE_NEAR, 0);

				for (int i = 1; i < data.length; i++) {
					final int box = data[i];
					final int backed = PackedBox.occluderBacked(box);
					// what the raster may draw for the box: a block past each backed face at most (occludeEroded)
					final int ox0 = sx + PackedBox.occluderX0(box) - ((backed & WEST) != 0 ? 1 : 0);
					final int oy0 = sy + PackedBox.occluderY0(box) - ((backed & DOWN) != 0 ? 1 : 0);
					final int oz0 = sz + PackedBox.occluderZ0(box) - ((backed & NORTH) != 0 ? 1 : 0);
					final int ox1 = sx + PackedBox.occluderX1(box) + ((backed & EAST) != 0 ? 1 : 0);
					final int oy1 = sy + PackedBox.occluderY1(box) + ((backed & UP) != 0 ? 1 : 0);
					final int oz1 = sz + PackedBox.occluderZ1(box) + ((backed & SOUTH) != 0 ? 1 : 0);

					final boolean between = (cx + erosion <= bx0 && ox1 <= bx0) || (cx - erosion >= bx1 && ox0 >= bx1)
							|| (cy + erosion <= by0 && oy1 <= by0) || (cy - erosion >= by1 && oy0 >= by1)
							|| (cz + erosion <= bz0 && oz1 <= bz0) || (cz - erosion >= bz1 && oz0 >= bz1);

					if (!between) {
						continue;
					}

					occludeEroded(box, erosion);
					drew = true;
				}
			}

			if (!drew) {
				return true;
			}

			prepareRegion(originX, originY, originZ, PackedBox.rangeFromSquareChunkDist(squaredChunkDist), squaredChunkDist);
			return isBoxVisibleOrClipped(packedBox);
		} finally {
			raster.restoreTilesAndUnclip();
		}
	}

	/**
	 * KORA: how far, in blocks, a camera that draws this search's result may be from the camera the search ran for
	 * (zero when it's the same camera). {@link #occlude} then shrinks each occluder box by it on the faces its section's
	 * build found exposed, and grows it into the opaque blocks past its other faces as far as its section goes, so
	 * that what the buffer holds, grown by the distance, lies within opaque blocks. A ray from the search's camera that
	 * meets what the buffer holds passes, from a camera within the distance, within the distance of where it met it,
	 * so through an opaque block: what the buffer hides from the one camera is hidden from the other. A backed face on
	 * its section's side isn't grown, since the box would then cover the neighbouring section, which may be tested after
	 * it and lies behind it only on the rays through this one.
	 */
	private float erosion;

	public final void setErosion(float erosion) {
		this.erosion = erosion;
	}

	public final float erosion() {
		return erosion;
	}

	/**
	 * Does not rely on winding order but instead the distance from
	 * plane with known facing to camera position.
	 */
	public abstract void occludeBox(float x0, float y0, float z0, float x1, float y1, float z1);

	/** KORA: a region-relative position in camera fixed precision; whole blocks convert exactly. */
	private static int fixed(float v) {
		return (int) (v * CAMERA_PRECISION_UNITY);
	}

	/**
	 * Does not rely on winding order but instead the distance from
	 * plane with known facing to camera position.
	 *
	 * <p>Will not be suitable for orthographic projection.
	 */
	protected void occludeFromPerspective(float x0, float y0, float z0, float x1, float y1, float z1) {
		final int offsetX = this.offsetX;
		final int offsetY = this.offsetY;
		final int offsetZ = this.offsetZ;

		int outcome = 0;

		boolean hasNear = true;

		final int top = fixed(y1) + offsetY;

		// NB: entirely possible for neither top or bottom to be visible.
		// This happens when camera is between them.

		if (top < 0) {
			// camera above top face
			outcome |= UP;
			hasNear &= top > -NEAR_RANGE;
		} else {
			final int bottom = fixed(y0) + offsetY;

			if (bottom > 0) {
				// camera below bottom face
				outcome |= DOWN;
				hasNear &= bottom < NEAR_RANGE;
			}
		}

		final int east = fixed(x1) + offsetX;

		if (east < 0) {
			outcome |= EAST;
			hasNear &= east > -NEAR_RANGE;
		} else {
			final int west = fixed(x0) + offsetX;

			if (west > 0) {
				outcome |= WEST;
				hasNear &= west < NEAR_RANGE;
			}
		}

		final int south = fixed(z1) + offsetZ;

		if (south < 0) {
			outcome |= SOUTH;
			hasNear &= south > -NEAR_RANGE;
		} else {
			final int north = fixed(z0) + offsetZ;

			if (north > 0) {
				outcome |= NORTH;
				hasNear &= north < NEAR_RANGE;
			}
		}

		if (hasNear) {
			if (drawNearOccluders) {
				hasNearOccluders |= hasNear;
			} else {
				return;
			}
		}

		final int[] silhouette = SILHOUETTES[outcome];

		if (silhouette != null && raster.setupBoxVertices(silhouette, x0, y0, z0, x1, y1, z1)) {
			raster.drawPolygon(silhouette, silhouette.length);
		} else {
			// some vertex needs near clipping, which only the quad path handles
			boxDraws[outcome].apply(x0, y0, z0, x1, y1, z1);
		}
	}

	/** Draws a section's occluder boxes: {@code visData} holds its bounds, then boxes packed by {@link PackedBox#packOccluder}. */
	public final void occlude(int[] visData) {
		final int occlusionRange = this.occlusionRange;
		final int limit = visData.length;

		if (limit > 1) {
			boolean updateDist = false;
			final float erosion = this.erosion;

			for (int i = 1; i < limit; i++) {
				final int box = visData[i];

				if (occlusionRange > PackedBox.occluderRange(box)) {
					break;
				}

				updateDist = true;
				if (AbstractRasterizer.STATS) {
					switch (PackedBox.occluderRange(box)) {
						case PackedBox.RANGE_NEAR -> AbstractRasterizer.STAT_D_RANGE0++;
						case PackedBox.RANGE_MID -> AbstractRasterizer.STAT_D_RANGE1++;
						case PackedBox.RANGE_FAR -> AbstractRasterizer.STAT_D_RANGE2++;
						default -> AbstractRasterizer.STAT_D_RANGE3++;
					}
				}

				if (erosion == 0f) {
					occludeBox(PackedBox.occluderX0(box), PackedBox.occluderY0(box), PackedBox.occluderZ0(box),
							PackedBox.occluderX1(box), PackedBox.occluderY1(box), PackedBox.occluderZ1(box));
				} else {
					occludeEroded(box, erosion);
				}
			}

			if (updateDist && maxSquaredChunkDistance < regionSquaredChunkDist) {
				maxSquaredChunkDistance = regionSquaredChunkDist;
			}
		}
	}

	/** KORA: draws an occluder box with its faces moved for a camera that may move by {@code erosion} ({@link #erosion}). */
	private void occludeEroded(int box, float erosion) {
		final int backed = PackedBox.occluderBacked(box);
		final int ix0 = PackedBox.occluderX0(box);
		final int iy0 = PackedBox.occluderY0(box);
		final int iz0 = PackedBox.occluderZ0(box);
		final int ix1 = PackedBox.occluderX1(box);
		final int iy1 = PackedBox.occluderY1(box);
		final int iz1 = PackedBox.occluderZ1(box);

		// An exposed face moves in by the erosion. A backed face moves out to a block past itself less the erosion, so
		// grown by the erosion it reaches through the opaque layer the build found there and no further; on its section's
		// side it stays put, which the layer covers while the erosion is at most a block (past that it moves in, as inside).
		final float grow = 1f - erosion;
		final float side = Math.min(0f, grow);

		final float x0 = ix0 - ((backed & WEST) == 0 ? -erosion : ix0 > 0 ? grow : side);
		final float x1 = ix1 + ((backed & EAST) == 0 ? -erosion : ix1 < 16 ? grow : side);
		final float y0 = iy0 - ((backed & DOWN) == 0 ? -erosion : iy0 > 0 ? grow : side);
		final float y1 = iy1 + ((backed & UP) == 0 ? -erosion : iy1 < 16 ? grow : side);
		final float z0 = iz0 - ((backed & NORTH) == 0 ? -erosion : iz0 > 0 ? grow : side);
		final float z1 = iz1 + ((backed & SOUTH) == 0 ? -erosion : iz1 < 16 ? grow : side);

		// a box thinner than twice the erosion between exposed faces covers nothing
		if (x0 < x1 && y0 < y1 && z0 < z1) {
			occludeBox(x0, y0, z0, x1, y1, z1);
		}
	}

	@FunctionalInterface
	protected interface BoxTest {
		boolean apply(int x0, int y0, int z0, int x1, int y1, int z1);
	}

	@FunctionalInterface
	protected interface BoxDraw {
		void apply(float x0, float y0, float z0, float x1, float y1, float z1);
	}

	public final int maxSquaredChunkDistance() {
		return maxSquaredChunkDistance;
	}
}
