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

public abstract class PackedBox {
	public static final int RANGE_NEAR = 0;
	public static final int RANGE_MID = 1;
	public static final int RANGE_FAR = 2;
	public static final int RANGE_EXTREME = 3;
	public static final int CHUNK_DIST_NEAR = 1;
	public static final int CHUNK_DIST_MID = 2;
	public static final int CHUNK_DIST_FAR = 8;
	public static final int SQUARE_CHUNK_DIST_NEAR = CHUNK_DIST_NEAR * CHUNK_DIST_NEAR * 3;
	public static final int SQUARE_CHUNK_DIST_MID = CHUNK_DIST_MID * CHUNK_DIST_MID * 3;
	public static final int SQUARE_CHUNK_DIST_FAR = CHUNK_DIST_FAR * CHUNK_DIST_FAR * 3;
	public static final int EMPTY_BOX = 0;
	private static final int SHIFT_X0 = 0;
	private static final int SHIFT_Y0 = SHIFT_X0 + 5;
	private static final int SHIFT_Z0 = SHIFT_Y0 + 5;
	private static final int SHIFT_X1 = SHIFT_Z0 + 5;
	private static final int SHIFT_Y1 = SHIFT_X1 + 5;
	private static final int SHIFT_Z1 = SHIFT_Y1 + 5;
	private static final int SHIFT_RANGE = SHIFT_Z1 + 5;
	public static final int FULL_BOX = pack(0, 0, 0, 16, 16, 16, RANGE_EXTREME);

	private PackedBox() {
	}

	public static int rangeFromSquareChunkDist(int squareChunkDist) {
		if (squareChunkDist <= SQUARE_CHUNK_DIST_MID) {
			return squareChunkDist > SQUARE_CHUNK_DIST_NEAR ? RANGE_MID : RANGE_NEAR;
		} else {
			return squareChunkDist > SQUARE_CHUNK_DIST_FAR ? RANGE_EXTREME : RANGE_FAR;
		}
	}

	public static int pack(int x0, int y0, int z0, int x1, int y1, int z1, int range) {
		return x0 | (y0 << SHIFT_Y0) | (z0 << SHIFT_Z0)
				| ((x1) << SHIFT_X1) | ((y1) << SHIFT_Y1) | ((z1) << SHIFT_Z1)
				| (range << SHIFT_RANGE);
	}

	public static int range(int packed) {
		return (packed >>> SHIFT_RANGE) & 3;
	}

	public static int x0(int packed) {
		return (packed & 31);
	}

	public static int y0(int packed) {
		return (packed >>> SHIFT_Y0) & 31;
	}

	public static int z0(int packed) {
		return (packed >>> SHIFT_Z0) & 31;
	}

	public static int x1(int packed) {
		return ((packed >>> SHIFT_X1) & 31);
	}

	public static int y1(int packed) {
		return ((packed >>> SHIFT_Y1) & 31);
	}

	public static int z1(int packed) {
		return ((packed >>> SHIFT_Z1) & 31);
	}

	public static String toString(int packed) {
		return "(" + x0(packed) + ", " + y0(packed) + ", " + z0(packed) + "), ("
				+ x1(packed) + ", " + y1(packed) + ", " + z1(packed) + ")";
	}

	// KORA: an occluder box, as a section's occluder data holds it after its bounds. A box inside a section starts at 0
	// to 15 and ends at 1 to 16 on each axis, so four bits hold each coordinate (the end less one), which leaves room
	// beside the range for six bits of backed faces: the faces whose outside the builder found opaque, in the face
	// flags of Constants (UP, DOWN, EAST, WEST, NORTH, SOUTH). BoxOccluder shrinks the other faces when the raster runs
	// for a camera that may move (BoxOccluder#occlude).
	private static final int SHIFT_OCCLUDER_X0 = 0;
	private static final int SHIFT_OCCLUDER_Y0 = 4;
	private static final int SHIFT_OCCLUDER_Z0 = 8;
	private static final int SHIFT_OCCLUDER_X1 = 12;
	private static final int SHIFT_OCCLUDER_Y1 = 16;
	private static final int SHIFT_OCCLUDER_Z1 = 20;
	private static final int SHIFT_OCCLUDER_RANGE = 24;
	private static final int SHIFT_OCCLUDER_BACKED = 26;

	/** Packs an occluder box; each start is 0 to 15, each end 1 to 16, and {@code backed} holds face flags only. */
	public static int packOccluder(int x0, int y0, int z0, int x1, int y1, int z1, int range, int backed) {
		return (x0 << SHIFT_OCCLUDER_X0) | (y0 << SHIFT_OCCLUDER_Y0) | (z0 << SHIFT_OCCLUDER_Z0)
				| ((x1 - 1) << SHIFT_OCCLUDER_X1) | ((y1 - 1) << SHIFT_OCCLUDER_Y1) | ((z1 - 1) << SHIFT_OCCLUDER_Z1)
				| (range << SHIFT_OCCLUDER_RANGE) | (backed << SHIFT_OCCLUDER_BACKED);
	}

	public static int occluderX0(int packed) {
		return (packed >>> SHIFT_OCCLUDER_X0) & 15;
	}

	public static int occluderY0(int packed) {
		return (packed >>> SHIFT_OCCLUDER_Y0) & 15;
	}

	public static int occluderZ0(int packed) {
		return (packed >>> SHIFT_OCCLUDER_Z0) & 15;
	}

	public static int occluderX1(int packed) {
		return ((packed >>> SHIFT_OCCLUDER_X1) & 15) + 1;
	}

	public static int occluderY1(int packed) {
		return ((packed >>> SHIFT_OCCLUDER_Y1) & 15) + 1;
	}

	public static int occluderZ1(int packed) {
		return ((packed >>> SHIFT_OCCLUDER_Z1) & 15) + 1;
	}

	public static int occluderRange(int packed) {
		return (packed >>> SHIFT_OCCLUDER_RANGE) & 3;
	}

	/** The faces whose outside is opaque, as face flags. */
	public static int occluderBacked(int packed) {
		return packed >>> SHIFT_OCCLUDER_BACKED;
	}
}
