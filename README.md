# Kora's engine: Celeritas for Minecraft 1.21.11

Kora's world renderer for 1.21.11 on Fabric: an unofficial build of [Celeritas](https://git.taumc.org/embeddedt/celeritas)
(embeddedt's fork of the last open-source Sodium) inside the Kora repository, made for the Kora client. Celeritas's
developers don't support third-party builds: report problems with this module to Kora, not to them.

- **Based on** upstream's `common` project and its `modern` project's `java` and `postmodern_java` source sets at commit
  [26f000239](https://git.taumc.org/embeddedt/celeritas/commit/26f000239eb8ddf7ee191f0ddf369147e3c92ef6) (2026-11-13),
  resolved for 1.21.11 on Fabric.
- **Built** as its own jar (`gradlew :engine:build`), which Kora's jar nests with Fabric's jar-in-jar, so the engine
  stays a separate LGPL library that can be swapped. It also builds alone, from its published source (below,
  "Building").

## License

LGPL-3.0, like upstream: see `COPYING.LESSER` and `COPYING`. Inside it, with their own licenses (their notices kept in
the files or in `src/main/resources/licenses/`):

| Code | License |
|---|---|
| `grondag.bitraster` (the software rasterizer for occlusion culling) | Apache-2.0 |
| Parts of the video settings screen, from Reese's Sodium Options (FlashyReese) | MIT (`licenses/rso.txt`) |
| AMD FidelityFX Super Resolution notice (upstream ships it with its shader code) | MIT (`licenses/fidelityfx-fsr.txt`) |

Kora's own code outside this module talks to the engine only through its API; it is not part of this library.

The jar carries the license texts (`COPYING`, `COPYING.LESSER`, and `licenses/` with bitraster's Apache-2.0 text,
`bitraster-apache-2.0.txt`), as upstream's jar does. **Its source, as built, goes with every build** (CLAUDE.md
decision 10): `engine/` with its history is published at https://github.com/KoraClient/kora-engine, which the jar's
`fabric.mod.json` gives as its homepage, sources and issue tracker, and the `engine/` a build was made from is pushed
there before the build goes to anyone. Players can swap the engine's jar for one built from modified source, which the
nested jar allows.

## Building

The module builds two ways, into the same jar:
- **In the Kora repository**, as a module of Kora's build: `gradlew :engine:build` (Kora's own build makes it too, and
  nests it).
- **On its own**, from its published source, https://github.com/KoraClient/kora-engine: `gradlew build`
  (`gradlew.bat build` on Windows) with a JDK 25 installed, which Loom needs Gradle to run on (the bytecode is Java
  21's). The jar is `build/libs/kora-engine-<version>.jar`.

`settings.gradle.kts`, `gradle.properties` (the versions of Minecraft, Fabric Loader, Fabric API and Loom) and the
Gradle wrapper are there for the second way. In the Kora repository the root build includes `engine/` itself, and its
settings check that these versions and this wrapper are the same as its own.

## How the module came from upstream

Upstream keeps every Minecraft version and loader in one tree with Stonecutter: version gates in comments
(`//? if >=1.21.11 {`), the branches that don't apply to the version the tree is switched to commented out. The import
is done by a tool, so anyone can repeat it from the same commit:

```
java tools/engine/ImportCeleritas.java <celeritas checkout at 26f000239> <empty folder>
```

It copies `common`'s `main`, `lwjglCommon` and `lwjgl3` source sets as they are (upstream doesn't gate them), and
`modern`'s `java` and `postmodern_java` sets (1.21.11 is "postmodern" in upstream's build) with every gate resolved for
1.21.11 on Fabric: the branch that applies kept and uncommented, the others and the gates dropped, then upstream's
renames for 1.21.5 and 1.21.11 (`ResourceLocation` to `Identifier`, `net.minecraft.Util` to `net.minecraft.util.Util`,
GlStateManager's package) and its swaps. The constants it resolves with are upstream's for a Fabric target
(`fabric`, no `forge` or `neoforge`), with upstream's own 1.21.11 values for `shaders` (off) and `settings_gui` (off),
and `ffapi` on: upstream's 1.21.1 code for the Fabric Rendering API is the starting point for 1.21.11's. The shader
(Iris) and Flywheel sets aren't imported: with Sodium installed, Iris does shaders, and Kora's engine steps aside.
Upstream generates `org.taumc.celeritas.lwjgl.GL11` to `GL46`, copies of LWJGL's GL constants, at build time; the import
points those references at LWJGL's own classes. Files left with no type once resolved (11 of them) aren't copied.

The import's commit holds exactly the tool's output; every change after it is Kora's, listed below.

## Changes from upstream

The commits after the import hold every change; in short:

- **No Lombok:** upstream generates getters, setters, constructors, a builder and equals/hashCode with Lombok at
  compile time; those 25 files now have the code written out, so the build needs no annotation processor. Two
  annotations that need a newer JetBrains annotations jar than the one Fabric Language Kotlin's Kotlin library brings
  (`@ApiStatus`, `@MustBeInvokedByOverriders`) became comments.
- **Back to 1.21.11 where upstream moved on to 26.1.** Upstream stopped building 1.21.11 in April 2026 (its last
  1.21.11 state, a0c0a9e4f, targeted NeoForge 21.11) and its postmodern code now assumes 26.1. Where a 26.1 API is
  used, the 1.21.11 call is restored, from that April state where it had one: the light block (`getLightBlock()`), the
  face shade (`getShade`, and directional diffuse from it), the fog (captured from FogRenderer, with a variable and a
  return-value injector instead of two per-frame `@Inject`s, and the fog colour in one reused array), the projection
  matrix (taken from `LevelRenderer.renderLevel`'s argument; 26.1's GameRendererMixin dropped) and the frame counter
  that upstream gates to 26.1, Blaze3D's encoder (GlCommandEncoder is the encoder itself on 1.21.11: 26.1's
  CommandEncoderMixin dropped), the lightmap (`lightTexture().getTextureView()`), the section layers
  (`sortOnUpload()`, `ItemBlockRenderTypes.getChunkRenderType` per block state), the model API (`BlockModelPart`,
  `BlockModelShaper.getBlockModel`, `collectParts(random, list)`), BakedQuad (vanilla's record: no per-vertex colours,
  normals or AO flag, which NeoForge adds), the leaves option (`ItemBlockRenderTypes.cutoutLeaves`), and NeoForge's
  extra arguments where vanilla has none (block-entity extraction, `tryExtractRenderState`).
- **Fabric, not NeoForge:** the main pass's lambda keeps its intermediary name (`method_62214`); smooth lighting
  follows vanilla's rule (the option, no light emission, the block's first model part asks for AO) instead of Forge's
  per-model override; WorldSlice drops `RenderAttachedBlockView`, which Fabric API no longer has.
- **The Fabric Rendering API on Fabric API 0.141** (`render/frapi/`): models that aren't vanilla's (connected textures,
  a mod's own) run through Indigo's terrain pipeline (`AbstractTerrainRenderContext`: emitQuads, tinting, Indigo's AO and
  shading) with Celeritas's light cache, into Celeritas's buffers; vanilla's models keep Celeritas's own path. Upstream's
  1.21.11 code targeted the API before its 1.21.5 rework.
- **Stepping aside** (`util/KoraEngineSwitch`): with Sodium or VulkanMod installed, or `-Dkora.engine=false`, no mixin
  applies and nothing initializes. With Sodium, Fabric Loader doesn't load this jar at all: Sodium declares that it
  breaks `embeddium` (this module's mod id), and Kora nests it as an optional jar. So Kora's own code never loads a class
  from here (`compat/Compat.kt` decides from Fabric's mod list).
- **The access widener** keeps the 82 of its 153 entries that exist on 1.21.11 (upstream shares one file between all
  its Fabric targets, 1.16 to 1.21.1), plus the particle's position (for the particle culling below).
- **Looks like 1.21.11's vanilla** (found by Phase 1's frozen shots against vanilla):
  - the terrain fog is linear between its start and end, as 1.21.11's `linear_fog_value` is; upstream kept the
    `smoothstep` of vanilla's fog before 1.21.6, which left too little fog near its start (under water most of all);
  - upstream's colour correction that makes a quad's colours vary bilinearly is off (`CELERITAS_BILINEAR_QUAD_COLOR`,
    not defined): vanilla's smooth lighting varies across a quad's two triangles;
  - globally rendered block entities (beacons, end gateways, structure blocks) are extracted once: vanilla's own
    extraction already takes them from the level's set, so the engine extracts only its culled list;
  - smooth lighting is vanilla's (Phase 2; `AoFaceData`, `ArrayLightDataCache`, `LightDataAccess`, `BlockRenderer`,
    `FluidRenderer`, `SodiumGameOptions`). Upstream's corrections to vanilla's ambient occlusion each change the look,
    so the engine samples as `ModelBlockRenderer.AmbientOcclusionRenderStorage.calculate` does:
    - a diagonal corner is reached through the block one step out from each side, not the side block itself
      (upstream's fixes for MC-148689 and MC-12558);
    - a corner neither side reaches takes the first side's values, for all four corners (upstream took the second
      side's for two of them);
    - a corner with no light takes the centre's light, not the darkest lit corner's;
    - emissive blocks count as full bright before the four corners are averaged, not after;
    - light emitters shade the faces beside them as any block does (upstream's "FIX: Do not apply AO from blocks that
      emit light");
    - the centre's light is the block in front of a cubic face even when that block is opaque;
    - shades are stored on a 1/4095 scale, so vanilla's 0.2 and 1.0 come back exactly;
  - quads aren't reoriented (upstream's fix for MC-138211), so they split along vanilla's diagonal, and a quad is
    shaded by its light face, not its normal (`use_quad_normals_for_shading_kora`, off);
  - fluids are lit flat, as vanilla always lights them (upstream smooth-lit water with AO on), with the level's shade
    for each face: upstream drew a fluid's bottom face at full brightness where vanilla's is half, and in dimensions
    with constant ambient light it multiplied the sides by a further 0.9;
  - biome tints are vanilla's at every Biome Blend radius (Phase 2; `BlendedColorProvider`, `ColorProviderRegistry`,
    `biome/BiomeColorCache`, `world/biome/BiomeSlice`; checked by `tools/engine/check-biomes.ps1`: the lookup against
    vanilla's own `BiomeManager`, the average against `calculateBlockTint`'s sum, written out since it needs a live
    level; and by the frozen shots of a biome border at Biome Blend 0, 2 and 7):
    - one color per block, as vanilla tints every face of a block with the color at its position; upstream blended
      the neighbours' colors at each vertex, which drew smooth gradients across biome borders where vanilla steps a
      block at a time;
    - the color at a block is vanilla's `ClientLevel.calculateBlockTint`: each channel summed over the (2r + 1)²
      columns at the block's height, divided once and truncated; upstream's box blur truncated after each of its two
      passes, through a reciprocal multiplier, and could be one off. The sums still slide a column at a time, so the
      cost doesn't grow with the radius;
    - vanilla's own block colors for every block: upstream replaced them for grass, leaves and water with plain biome
      color getters (for its per-vertex blend), which lost vanilla's rules that tall grass's and large ferns' upper
      halves take the color of the block below and that pink petals' tint index 0 stays white;
    - which biome a block is in, at a border: above the world's top section and below its bottom one, the nearest
      layer of biomes in the world, as `ChunkAccess.getNoiseBiome` clamps the height (upstream took plains there, for
      the top and bottom two blocks); and the seeded fuzz in doubles, summed z, y, x, as vanilla's
      `BiomeManager.getFiddledDistance` does, vanilla's arithmetic by construction (upstream's floats gave the same
      biome in all 4,665,600 lookups the check tried, so this closes a gap only in principle).
- **Translucent faces that turn away from the camera are left out** (Phase 2; `ChunkBuildBuffers`, `SortState`,
  `TranslucentQuadRecorder`, `ChunkMeshBufferBuilder`, `ChunkPrimitiveType`, `QuadPrimitiveType`, `BatchAssembler`,
  `DefaultChunkRenderer`). Upstream drew every translucent quad and let the GPU discard the back-facing ones after
  shading their vertices, for example a water surface's downward copy, which shows only from below. A section whose
  quads need no camera-dependent order, which is any order or one order per facing for parallel quads, is now meshed
  with its quads grouped by facing. Within a facing the order is kept. The sorted pass then culls facings as the opaque
  passes do. Sections that need their sorted order are drawn as before.
- **Animated textures drawn only when seen, on 1.21.11** (Phase 2; `api/render/texture/SpriteUtil`,
  `render/texture/`, `mixin/features/textures/animations/tracking/`). The option `animate_only_visible_textures` (on by
  default) did nothing: upstream's tracking mixins are in its `modern_java` source set, which the import doesn't bring
  over, and `SpriteUtil` was left with stubs, so no section recorded its animated sprites and vanilla drew every
  animated sprite into its atlas on every tick. 1.21.11 animates sprites on the GPU (`TextureAtlas.cycleAnimationFrames`:
  a render pass per mip level, a draw per sprite whose frame changed and per interpolated sprite), so the port is new
  code in upstream's design: `SpriteUtil` marks a sprite as seen, the visible sections' sprites are marked every frame
  (upstream's sprite ticker), and so is any sprite whose coordinates are read (`getU0`, `getU`), looked up by name
  (`TextureAtlas.getSprite`), or drawn as a baked quad outside the terrain (`ItemRenderer.renderQuadList`,
  `ModelBlockRenderer`). Every animation still ticks as vanilla's, so its frame is vanilla's; one nothing marked since
  the last tick skips only its draw into the atlas, and is drawn at the first tick after it is seen again. Upstream
  (CPU uploads before 1.21.11) kept the frame counters the same way.
- **Mods that hook vanilla's section draw still see it** (Phase 2; `LevelRendererMixin`, `util/KoraFlags`). The engine
  draws terrain in place of the main pass's calls to `ChunkSectionsToRender.renderGroup`, so mods injected into that
  method never ran. Distant Horizons draws its fade between its far terrain and the real chunks at the head of the
  translucent and tripwire groups, and without it its far terrain showed over near chunks at the edge of the render
  distance. With Distant Horizons loaded, vanilla's renderGroup now runs on the engine's empty section list, which has
  an empty draw list for every layer, just before the engine draws each group. Without it the call is skipped, since
  it allocates. The engine's switches live in `util/KoraFlags`, not in the mixins: a static field with an initializer
  in a mixin that also has instance field initializers made Mixin drop the instance ones.
- **Fixed for 1.21.11:** the block atlas's texture is looked up by its location (`TextureAtlas.LOCATION_BLOCKS`), not
  by 26.1's atlas id, which registered an empty texture; the section buffer pool's mixin is gone (1.21.11's pool is an
  `ArrayDeque`, which takes no buffers, where 26.1's `ArrayBlockingQueue` refused a capacity of zero).
- **Celeritas's non-terrain work on 1.21.11** (Phase 1's non-terrain step; each package can be turned off in
  `config/embeddium-mixins.properties`, which the bench's `kora-terrain` reference does): particles rotated in scalars
  and written a vertex at a time, with one rotation reused on the render thread, and skipped in hidden sections; text
  written a vertex at a time; model parts posed without a quaternion per part; the buffer builder's `addVertex` with a
  matrix and both `putBulkData` forms (1.21.11's, where 26.1 has NeoForge's `putBakedQuad`) without vectors or arrays
  per quad, keeping JOML's arithmetic order so the output is the same to the bit; entities culled by hidden sections;
  geometric buffer growth; biome colours without a method reference per lookup. Where upstream wraps a call with
  MixinExtras' `@WrapOperation` on a per-frame path (particles, entity culling), a value injector reading the local does
  the same without the `Operation`, which boxes its arguments into an array per call; entity culling applies to the
  entity's own box and leaves the two leash tests vanilla's. The scratch rotations fall back to a new one off the render
  thread (model baking poses parts on worker threads), but the particles': any other thread extracting particles gets a
  rotation of its own, made once (a `ThreadLocal`; Kora's particle threads, the Close prompt's 1.1, extract the particles
  that override `extract` through it).
- **No allocations per frame** (CLAUDE.md decision 3; Phase 1's allocation probe, measured with JFR's allocation
  samples filtered to the engine's frames, `tools/bench/JfrTop.java --stacks`: the engine's own code allocated 5.2 KB
  per frame on a still vista and 16.6 KB flying before, nothing after; what remains under its frames is vanilla's code
  it calls, chunk data copied to mesh new sections and vanilla's block-entity render states):
  - per frame: the camera state, the chunk matrices and camera, the block-entity context and pose stack are refilled
    instead of allocated; three viewports are handed out in turn (a frame's searches finish before the next frame
    starts its own); one empty `ChunkSectionsToRender` serves until the atlas changes; the chunk event handlers, the
    tree-sort trigger and the region update are made once; the render lists, the culled block entities (and each
    section's list of them) and the sections to sort are walked by index; the block-entity extraction hook and the
    frame's start and end (the render-ahead fences) are variable injectors, not `@Inject`s;
  - per draw: uniforms are uploaded from native memory kept for the purpose (no memory stack frame and `FloatBuffer`
    per upload); a pass's program is looked up once (no options record and list per pass); the batch cache's keys are
    kept; the debug group's label is built once (it was built every frame, debug output on or off); the terrain's
    targets are bound as Blaze3D's `createRenderPass` binds them, through the encoder (`celeritas$beginTarget`), without
    the `RenderPass` object and its two hash maps per pass;
  - per search (most frames while the camera moves): two collectors are used in turn, each keeping its render lists,
    rebuild queues, candidate arrays and results (`ChunkRebuildLists` holds the overflow counts as an `int[]`); an
    inline search runs without a future or capturing lambdas; the sprite ticker fills one of two sets, and walks a
    built section's sprites by index when a region's change makes it gather them again (Phase 2: `addAll`'s iterator was
    one object per section); the visibility snapshot's record is kept with its recycled array; the camera position
    (`RenderSectionManager`) is one of two vectors used in turn (Phase 2: a new one each frame the camera moved), and a
    rebuild task, which reads it later on a builder thread, gets its own copy;
  - fences are polled with `glClientWaitSync(…, 0, 0)` instead of `glGetSynci` (no `glGet*` per frame).
- **Section ages set only when they change** (Phase 2; `DefaultChunkShaderInterface`): the chunk fade-in's
  `celeritas_ChunkAges` (256 ages a region) was worked out and uploaded for every region in every pass each frame. When a
  region's newest section is older than the maximum age, every age is that maximum, and a program that already holds
  it is left as it is (`RenderRegion.getNewestSectionLoadTime`); the values drawn are the same.
- **OpenGL paths** (CLAUDE.md decision 13): `-Dkora.engine.gl=3.3` makes the engine's capability checks
  (`LWJGL3Service`) see an OpenGL 3.3 driver with none of the 4.x features as extensions, so it takes its 3.3 paths
  (the fallback staging buffer instead of persistent mapped buffers, and so on); Kora's `-Dkora.gl.context=3.3` asks for
  vanilla's 3.3 context to go with it. Without them, Kora asks for the newest context (4.6 down to 3.3) and the engine
  uses what the driver has.
- **The raster occlusion culling gets its matrix** (Phase 2, docs/PHASE2.md 1): upstream's 26.1 code builds the viewport
  without the frustum's view-projection matrix, so the raster (`use_raster_occlusion_culling`, off by default) never
  ran. `FrustumMixin` now hands over vanilla's `Frustum.matrix`, which `Viewport` copies into its own matrix on each
  refill, so nothing is allocated. `-Dkora.engine.rasterFullPass=true` holds the raster's budget at a full pass
  (`OcclusionCuller`), to count what it can leave out.
- **GPU occlusion culling** (Phase 2, docs/PHASE2.md 1; Kora's own, not upstream's): with OpenGL 4.3, buffer storage
  (4.4 or `ARB_buffer_storage`) and indirect draws with a count (4.6 or `ARB_indirect_parameters`) the graphics card
  leaves out the sections that terrain drawn in the same frame hides. `-Dkora.engine.gpuCulling=false` turns it off; on
  the 3.3 path (and on a Mac, which stops at 4.1) the engine draws from its own lists, with the raster while still
  (below).
  - New: `render/chunk/cull/GpuOcclusionCuller` and three compute shaders, `assets/sodium/shaders/cull/`
    (`cull_select.csh`, `cull_depth_pyramid.csh`, `cull_test.csh`).
  - How: the terrain is drawn as items, one region's batch in one pass. When the items or the camera change, their
    commands are copied as the batches hold them (four copies per item, one per field: counts, offsets, base vertices,
    sections) into a persistently mapped ring (four segments, each with its fence), with a table of the items and the
    regions' origins relative to the camera. A compute pass (`cull_select`, one work group per item) writes the first
    draw lists into a buffer on the GPU: each item's commands of the sections the last test found visible, in their
    order (a prefix sum per 64 commands), and their number. The opaque passes draw them with
    `glMultiDrawElementsIndirectCount`, so the GPU walks only the commands it draws. Then, if the camera, the projection
    or any batch changed since the last test, a depth pyramid is built from the depth just drawn (each texel the
    farthest of those it covers, odd edges included; six levels at most, a dispatch each) and every section's box, grown
    by a block on each side since block models can reach outside their section, is tested against it, at the pyramid
    level where the box spans at most eight texels each way, a box too big for the coarsest level (one by the camera)
    being kept (`cull_test`, which writes the second lists the same way): the opaque passes draw again with
    the sections found visible that weren't drawn the first time, and the translucent and tripwire groups draw every
    section found visible. A section is left out only when its whole box lies behind depth the same frame has drawn,
    so nothing vanilla would show goes missing. When the items (each batch compared by identity: a rebuilt batch is a
    new object), the camera and the projection are as they were, nothing is copied, selected or tested: the first lists
    still hold every visible command and are drawn again. `-Dkora.engine.gpuCullingInMotion=false` culls only once the
    camera has stood still for 100 ms (`RenderSectionManager.renderTerrainCulled`), drawing from the CPU's lists while it
    moves.
  - Changed: `DirectMultiDrawBatch` keeps each command's section (`pSection`, set by `BatchAssembler` through
    `MultiDrawBatch.setSection`; with the GPU culler a merged command never spans two sections: the merges across
    sections, below, are made only without it); `DrawCommandList` and `GLRenderDevice`
    (`multiDrawElementsIndirectCount`, 4.6's entry point or the extension's); `DefaultChunkRenderer`
    (`renderTerrainCulled`, `drawSecondPhase` and `drawLaterPasses` record and draw the frame's items, set up per pass
    as `render` does); `RenderSectionManager.renderTerrainCulled` and `drawRecordedPasses`;
    `SimpleWorldRenderer.drawTerrainCulled` and `drawRecordedLayers` (a frame counter; the pass lists made once);
    `LevelRendererMixin` hands the opaque group's depth texture (Blaze3D's `GlTextureView`) to the engine, then has
    Blaze3D's encoder forget its applied program (the compute passes bind theirs without it), and draws the later
    groups from the recording, falling back to the per-layer draws when culling isn't there.
- **The raster only while the camera holds still** (Phase 2, docs/PHASE2.md 1; Kora's own): where the GPU can't cull,
  the raster occlusion culling runs in the searches made while the view has stood still for 100 ms, not in those
  made while it moves, where it costs the render thread most (`RenderSectionManager.setCameraStill`, called each frame
  from `SimpleWorldRenderer.prepareFrame`; the first such frame searches again when the last search ran without it).
  The chunk builds make the raster's occluders whenever a search can use them (`buildsRasterOccluders`). The options
  file's `use_raster_occlusion_culling` keeps upstream's raster in every search; `-Dkora.engine.stillRaster=true|false`
  sets Kora's either way. Changed: `OcclusionCuller.findVisible`, `SectionLattice.findVisible` and
  `RenderListManager.startGraphUpdate` take whether the search may use the raster.
  - **For that view alone** (after Phase 2's closing): a search off the render thread is drawn by later frames, so a
    still search's raster was drawn for a frame or two by a camera that had started to move. The search made with the
    raster while still is now exact (`SearchFrustum.widen`'s `exact`: no margins), and the first frame whose view
    differs at all searches on the render thread (`SearchFrustum.isWithinMargin` compares the camera and the
    view-projection matrix). Still means the view itself is unchanged, the matrix too (`SimpleWorldRenderer.prepareFrame`):
    view bobbing settles after the player stops, and field-of-view effects play, without the camera moving or turning; a
    view that changes after a still search searches again at once (`setCameraStill`). Unchanged means within
    `SearchFrustum.VIEW_TOLERANCE` (a hundred-thousandth an entry) of the matrix as of its last change: compared exactly,
    bobbing's float kept the view changing for ten seconds after a stop.
- **The raster with shrunk occluders, in motion** (Phase 2, docs/PHASE2.md 1; Kora's own, on grondag's bitraster; on by
  default where the raster runs while still, `-Dkora.engine.rasterInMotion=false` turns it off): the raster in every
  search off the render thread, the camera moving or not. Such a search is drawn by a later frame, whose camera may have moved by up to the search's margin
  (`SearchFrustum.moveMargin`), so the raster may hide only what stays hidden from there. It draws each occluder box
  shrunk by that distance (`RenderSectionManager.rasterErosion`: the margin, half of it again for view bobbing, and a
  sixty-fourth of a block) on its exposed faces, and grown into the opaque blocks past its backed faces by a block less
  the distance, within its section (`BoxOccluder.occlude`, `setErosion`). Grown by the distance again, what the buffer
  holds lies within opaque blocks, so a ray from the search's camera that meets it passes, from any camera within the
  distance, through an opaque block: what it hides from the one is hidden from the other. A box the buffer can't hold
  whole (off it, or past the near plane) counts as visible (`BoxOccluder.isBoxVisibleOrClipped`). The chunk builds mark
  each box's backed faces: those it can grow a block past and hold only opaque blocks, its section's own and the next
  sections' from the build's world slice, with the edges and corners between two or three backed faces
  (`OccluderBoxes`; a face on its section's side stays where it is, since grown it would cover a section tested after
  it). Boxes are packed with four bits a coordinate and six for the backed faces (`PackedBox.packOccluder`), and the
  rasterizer takes positions as floats. Such a search tests every section but draws occluders only out to a distance
  (`OcclusionCuller.findVisible`'s draw limit, its buffer sized to it): drawing is most of the raster's cost, and in
  flight what hides anything lies far off. The distance follows how long before the render thread came to join it the
  last search ended (`RenderListManager.lastSearchSlackNanos`, `RenderSectionManager.nextRasterDrawLimit`);
  `-Dkora.engine.rasterDrawLimit=<squared distance in sections>` holds it, for measuring. Searches on the render thread
  keep the raster only while still. `tools/engine/CheckOccluders.java` checks the backed faces, the shrunk boxes and
  the raster's result from moved cameras on random worlds.
- **The section search off the render thread** (Phase 2, docs/PHASE2.md 1; Kora's own on upstream's asynchronous
  search): while the camera moves little, each frame draws the search the frame before started on the search thread
  (`RenderSectionManager`: the terrain manager is asynchronous, `-Dkora.engine.asyncSearch=false` keeps every search on
  the render thread). New: `render/viewport/SearchFrustum` (the search's frustum turned out and its apex pulled back by
  margins that follow the camera's recent motion; whether the last search still covers a frame) and
  `render/chunk/lists/SearchHandoff` (the search thread, handed one search at a time without allocating: upstream's
  executor and `CompletableFuture` made two objects a frame; `SectionGraph.handOff` and `joinHandedOff`, used when
  there's no shadow pass). Changed: `RenderListManager.startGraphUpdate` takes whether to search inline and whether the
  result may be drawn from a camera up to a block away, which `OcclusionCuller`'s angle refinement then allows for (a
  straight-through connection is dropped only when its axis falls short by more than two blocks).
- **Entities in hidden sections, nothing a pixel shows left out** (the Entities prompt's Phase 1, docs/entities/PHASE1.md;
  CLAUDE.md decision 23): the box `CeleritasWorldRenderer.isEntityVisible` tests holds what an entity draws past its
  culling box, its shadow (the renderer's radius times the entity's scale, and down to a block below the feet while it's
  in the air: `EntityRendererMixin` shadows `shadowRadius`) and its fire when burning; display entities are never skipped
  (a text or item display may be scaled past the box its maker set).
- **Occlusion culling of entities and block entities** (the Entities prompt's Phase 1; decision 30; Kora's own, on the
  section search's raster): an entity or vanilla block entity is skipped only when every pixel of its box lies behind
  opaque blocks drawn in front of it; players and mannequins only with Kora's `entities.culling.players`; off with
  `entities.culling=false` or Entity Culling installed (Kora sets it at startup, `EntityOcclusion.configure`).
  - New: `render/chunk/occlusion/EntityOcclusion` (the candidates the render thread records while it extracts a frame,
    handed to the next terrain search and stamped on their owners when the search is joined; the trim of a box's outer
    layers inside opaque blocks), `OcclusionStamped` and the mixins `EntityOcclusionStampMixin` and
    `BlockEntityOcclusionStampMixin` (each owner's stamp, and for entities the box the hiding search tested, which the
    entity must still lie in).
  - How: `OcclusionCuller` tests each candidate just before the search reaches the first section at the box's own
    Manhattan distance from the camera's section (every occluder drawn by then lies nearer on every ray through the
    box); one those leave visible is tested again with its own sections' occluders that lie wholly between the cameras
    and it on some axis, drawn clipped to its own tiles and put back after (`BoxOccluder.isBoxVisibleWithOwnOccluders`;
    `AbstractRasterizer`'s tile clip, `saveTilesAndClip`, `restoreTilesAndUnclip`, `vertexTileBounds`), after its outer
    layers inside opaque blocks are trimmed off. Those occluders are drawn as for an erosion of at least a sixteenth of a
    block, grown past their backed faces (`OWN_EROSION_FLOOR`): at zero erosion, the 3.3 path's search for a still
    camera, the raw boxes left a wall's corners and seams open and hid about half of what the modern path did. Where the raster culls sections (the 3.3 path) it serves both; elsewhere
    (the modern path, where the GPU culls sections) the chunk builds make occluders for it too (`buildsOccluders`) and it
    runs for the entities alone in the searches off the render thread, drawing every visible section's occluders untested
    (`OcclusionCuller.findVisible`'s `rasterCullsSections`, `RasterOccluder.occludeSectionAt` at a section's own distance).
    A camera that comes to rest forgets its motion and searches once (`SearchFrustum.forgetMotion`,
    `RenderSectionManager.setCameraStill`): a teleport's move otherwise kept the margins, and the erosion that follows
    them, past half a block, which takes walls a block thick out of the raster. `tools/engine/CheckEntityCulling.java`
    checks it on random worlds with closed rooms, by rays from moved cameras.
  - Changed: `CeleritasWorldRenderer.isEntityVisible` (the verdict, and the box recorded) and `renderBlockEntityList`;
    `RenderListManager.startGraphUpdate` (takes the candidates and whether the raster culls sections; publishes the
    verdicts at the join); `SectionLattice.findVisible` and `installedSlot`; `OcclusionCuller.findVisible` and its
    search loop; `RenderSectionManager.createTerrainRenderList`; `ModernRenderSectionManager.createRebuildTask`;
    `SimpleWorldRenderer.setupTerrain` (`EntityOcclusion.endTerrainSetup`).
  - Once the camera stands, the verdicts in use cover what it draws (the frame-time prompt's Block entities, its first
    item; docs/blockentities/PHASE1.md 1): a search tests the candidates the frame before its submission recorded, drawn
    from an earlier search's sections, so it never tests what only its own sections show (and a search on the render
    thread tests none where the raster runs for the entities alone); while the camera stands no other search may follow.
    Each candidate a search tested carries its stamp (`OcclusionStamped.kora$testedStamp`, an int more on the stamp
    mixins), a frame counts the candidates it records without the current one (`EntityOcclusion.takeUntestedRecorded`),
    and `RenderSectionManager.setCameraStill` asks for one more search while the camera stands and the last frame counted
    any, at most every 250 ms. `-Dkora.entities.culling.retest=false`: as before.
  - For the checks (the frame-time prompt's Block entities, 2026-11-25): `-Dkora.entities.culling.debug=true` logs each
    terrain search as it's submitted (`RenderSectionManager.createTerrainRenderList`: on the render thread or off it, the
    raster for sections, for entities or none, the camera still or moving) and as it's joined (`EntityOcclusion.publish`,
    which now takes the search's frame and whether it ran inline: tested or not, its candidates, how many it hid), each
    search asked for by the above, and once a second the entities a frame by their way through
    `CeleritasWorldRenderer.isEntityVisible` and the untested candidates (`EntityOcclusion.countFrame`), to find which
    search's verdicts stand once the camera stands (`hidden`'s lost verdicts, docs/hud/PHASE4.md 3.5).
  - An entity's answer from the section test kept (the Reuse prompt's culling work kept, docs/reuse/PHASE1.md): new
    `render/chunk/occlusion/SectionAnswerKept`, implemented by `EntityOcclusionStampMixin` (the search the answer read and
    the sections the box covered, six ints, an int and a boolean more per entity); `SimpleWorldRenderer.isBoxVisible`
    gains an overload for it, its loop moved to `isSectionRangeVisible`; `RenderListManager` counts every visibility it
    publishes (`visibilityGeneration`: a joined search, a new manager, one destroyed); `CeleritasWorldRenderer.isEntityVisible`
    asks the overload. The answer is a function of the sections and the published snapshot alone, so it's the same
    answer, and Kora's reuse compare checks it (`-Dkora.reuse.compare=true`, `KoraFlags.REUSE_COMPARE`: every kept answer
    used is asked again, a difference logged). `-Dkora.engine.keptSections=false` (`util/KoraFlags.KEEP_SECTION_ANSWERS`):
    asked every frame, as upstream.
  - An entity's own inputs to the culling test kept (the Close prompt's culling test, docs/close/PHASE1.md 3): new
    `render/chunk/occlusion/EntityCullData` (the stamp's, the kept answer's and the inputs' interfaces in one, so a test
    asks one `instanceof` where it asked two), implemented by `EntityOcclusionStampMixin` (Kora's verdict for the
    entity's class, a byte; whether it glows, shows its name and carries the burning flag, an int; its scale and the
    attribute count it was read at, a float and a long; `remainingFireTicks` and `getSharedFlag` shadowed), and
    `render/chunk/occlusion/CullInputs` (the verdicts, the flags, the count and the compare). The flags hold until the
    entity's synched data changes: new `mixin/features/render/entity/cull/EntityInputsDataMixin` clears them in
    `SynchedEntityData.set` and `assignValue` (an argument injector at `DataItem.setValue`). The scale holds until any
    attribute changes, anywhere: new `AttributeVersionMixin` there counts each change (a variable injector at
    `AttributeMap.onAttributeModified`'s head). `CeleritasWorldRenderer.isEntityVisible` reads them where the class's
    verdict allows: Kora's `reuse/KeptCullInputs`, handed in at startup through `CullInputs.configure`, keeps a class's
    inputs only where its classes declare none of the methods the kept answers follow but vanilla's own and no other
    mod's mixin changes one of them (decision 47). Elsewhere, and for players, it asks the entity every frame as before.
    Burning is worked out as `displayFireAnimation` does, from the kept flag and the entity's own fields. Kora's reuse
    compare checks every kept answer used against vanilla's methods asked anew (`-Dkora.reuse.compare=true`, kind "cull
    inputs", with a self-test that plants a difference). `-Dkora.engine.keptInputs=false`
    (`util/KoraFlags.KEEP_CULL_INPUTS`): asked every frame, as before.
- **The world's change count** (the frame-time prompt's Block entities, Phase 4; docs/blockentities/PHASE4.md): new
  `render/chunk/WorldChanges`, a count bumped by every section marked dirty (`SimpleWorldRenderer.scheduleRebuildForChunk`,
  where vanilla's block and light changes land), every chunk's blocks or light arriving or leaving
  (`ChunkTracker.onChunkStatusAdded`, `onChunkStatusRemoved`), a reload and a change of world (`SimpleWorldRenderer.reload`,
  `setWorld`). Kora keeps values read from the world with it (a block entity's light, a chest's other half): they hold
  while it doesn't move.
- **The render-ahead limit's waits timed for Frame pacing** (docs/framepacing/PHASE0.md): with
  `-Dkora.framepacing.debug=true` (`util/KoraFlags.FRAME_PACING_DEBUG`), `render/frame/RenderAheadManager` times each
  `glClientWaitSync` on the frame four back and keeps their count, total and longest for Kora's log of each second
  (`framepacing/FramePacingDebug`). Without the flag the wait is upstream's. Upstream's NVIDIA workaround
  (`compatibility/workarounds/nvidia/NvidiaWorkarounds`, the command line rewritten so the driver's Minecraft profile
  doesn't apply) is here as upstream has it: logged by `Workarounds.init` and never installed, here or there.
- **How late a block change shows, for the bench** (the World Changes prompt's 1.4, docs/blocks/PHASE0.md): with
  `-Dkbench.changeTimes=true` only, new `render/chunk/ChangeTimes` keeps, for each section, its oldest change not drawn
  yet (`RenderSection.changeNanos`, `changeFrame`, from `RenderSectionManager.scheduleSectionForRebuild`), stamps each
  meshing task when it copies the world (`ChunkBuilderMeshingTask`, into `ChunkTaskOutput.createdNanos`), counts the
  frames as `SimpleWorldRenderer.setupTerrain` begins, and at each upload (`processChunkBuildResults`) counts a change
  as shown when the uploaded rebuild's task copied the world after it: in frames and milliseconds. Since
  docs/blocks/PHASE1.md 4.3 it also counts the builds and sorts submitted (`submitRebuildTasks`, `submitNearRebuilds`),
  the builds cancelled, the results uploaded and their frames (`processChunkBuildResults`), the bytes uploaded and the
  arenas reallocated with the bytes they copied (`gl/arena/GlBufferArena.tryUpload` and `ensureCapacity`). The bench
  recorder reads it through reflection. Without the flag every hook is one static check and nothing is stamped.
- **Near changes first** (the World Changes prompt's 1.4, decision 46; docs/blocks/PHASE1.md): a change in a section
  within two sections of the camera's (`RenderSectionManager.NEAR_SECTIONS`, the change timer's "near") goes to a set
  of its own in `scheduleSectionForRebuild`, even when its rebuild was already pending, and `updateChunks` submits it
  before anything else (`submitNearRebuilds`): outside the frame's scheduling budget, at
  `ChunkBuilder.NEAR_PRIORITY` plus its squared distance (ahead of every deferred job, behind the important ones the
  render thread waits on), never awaited; a build of the section not started yet is cancelled, one already running
  finishes and shows what it holds until the newer result replaces it. Upstream it went into the current rebuild lists
  only while no search was due and fewer sections waited than the budget, and otherwise waited for the next search to
  list it: a frame or more later. `-Dkora.engine.nearFirst=false` gives upstream's way;
  `-Dkora.engine.nearFirst.unseen=false` takes near sections the last search didn't find visible out of it (they wait
  for a search that finds them, as upstream), for measuring.
- **A section keeps its newest result** (docs/blocks/PHASE1.md 3.3): every submission is numbered on the render thread
  (`ChunkBuilderTask.submitted`, carried by its output; `RenderSection.lastSubmission` and `lastBuiltSubmission`), and
  `filterChunkBuildResults` and the "latest" test compare those numbers. Upstream compared `buildTime`, the last
  search's frame, which two builds of a section share when no search ran between them: of two such results finishing
  in one frame it kept the older, and it uploaded an older one finishing after the newer, so the section showed the
  older state until its next change.
- **The renderer started once per world change** (the World Changes prompt's 1.5, docs/transitions/PHASE1.md 2;
  `LevelRendererMixin`, `SimpleWorldRenderer.getRendererStarts`, `util/KoraFlags.RESTART_ONCE`): `setLevel` gives the
  engine its new world, which makes a renderer, and then calls `allChanged` itself, whose reload upstream answered with
  a second renderer at once (ten more builder threads started and stopped, every buffer made again). That
  `allChanged` doesn't reload when `setWorld` has just made the world's renderer; any later one does.
  `-Dkora.engine.restartOnce=false` gives upstream's way.
- **Fast leaves' face culling read at each test** (the World Changes prompt's close, docs/world-changes/STATUS.md row
  29; `BlockOcclusionCache`): upstream read vanilla's Cutout Leaves flag (`ItemBlockRenderTypes.cutoutLeaves`) once, as
  each builder's cache was made. Vanilla sets it in `allChanged`, so the renderer started once per world change, made
  before a launch's first `allChanged`, read Java's default (false): its builders culled faces against leaves as Fast
  leaves do while the leaves drew as cutout, and canopies in the launch's first world were hollow until the next reload.
  Upstream's second renderer had always been made after `allChanged`.
- **The staging buffer kept for a world's stay** (docs/transitions/PHASE1.md 5; `SimpleWorldRenderer.keptStaging`,
  `RenderRegionManager.nextStaging`, `util/KoraFlags.KEEP_STAGING`): upstream made the uploads' 16 MB mapped staging
  buffer with every renderer and deleted it with it; the world renderer makes one at its world's first renderer and
  hands it to every renderer until the world goes (a disconnect). `-Dkora.engine.keepStaging=false` gives upstream's way.
- **The terrain's sub-draws merged across sections** (the Close prompt's step 8, docs/close/PHASE1.md 9;
  `render/chunk/multidraw/BatchAssembler`, `util/KoraFlags.MERGE_DRAWS`): on a renderer without the GPU culler (the 3.3
  path, or `-Dkora.engine.gpuCulling=false`), an unsorted pass's run that picks up at the vertex where the previous
  command ends is merged into it even when that command began in an earlier section (upstream merged a section's own
  runs only), while the command holds at most 16,384 primitives, which the shared index buffer's first growth already
  holds, so it never grows for them. The vertices carry their section (the shader reads its translation and fade-in age
  by the vertex's draw id; a pulled vertex is found by `gl_VertexID`, which counts the base vertex in), so the merged
  command draws the same primitives in the same order, in fewer sub-draws of the driver's `glMultiDrawElementsBaseVertex`.
  `fillSingleRun` goes through `writeUnsorted` too, and the last command's end is kept across sections; new
  `MultiDrawBatch.lastElementCount`; `DefaultChunkRenderer.getRegionBatch` asks for the merges where `gpuCuller` is null.
  Off by default since the Close prompt's window 5 (docs/close/PHASE1.md 18.6: its shot check failed, on the switch's
  own launch, and the merges were at most 0.13% of the sub-draws), so a section's runs only, as upstream;
  `-Dkora.engine.mergeDraws=true` turns it on. For the checks,
  `-Dkora.engine.drawStats=true` (`util/KoraFlags.DRAW_STATS`, new `render/chunk/multidraw/DrawStats`) logs once a
  second the unsorted passes' multi-draws and sub-draws as `DefaultChunkRenderer.render` draws them, and of the batches
  built, their sub-draws, those without the merges, and those if every adjacent command were merged in buffer order.
- **The sections' fade-in ages left saturated once the fade is over** (the Close prompt's step 8, docs/close/PHASE1.md
  9; `render/chunk/shader/DefaultChunkShaderInterface`, `util/KoraFlags.FADE_AGES`): every region drawn in every pass
  worked out and uploaded its 256 sections' ages (`celeritas_ChunkAges`) until its newest section was 30 seconds old;
  in a moving view, where sections keep loading, nearly every region did, twice for the opaque passes with GPU culling
  (29 us a frame of `fly-32`'s render thread). The fragment shader fades by `clamp(v_ChunkAgeMs, 0,
  CHUNK_FADE_IN_DURATION_MS)`, so past the fade's time every age gives the clamp's bound exactly: once a region's newest
  section is a second past the fade time its pass compiles with, it gets the saturated ages, set once for the regions
  drawn after it with the same, as upstream's 30 seconds did. `-Dkora.engine.fadeAges=false`: 30 seconds, as before.
- **A region's last batch kept in a field** (the Close prompt's step 8, docs/close/PHASE1.md 9;
  `render/chunk/data/SectionRenderDataStorage`, `util/KoraFlags.LAST_BATCH`): every region in every pass looked its
  cached batch up in the storage's map every frame (13 us a frame of `fly-32`, 7.7 of `terrain-32`, in the GPU culler's
  recording). The key and batch the last lookup or store used are kept in two fields beside the map, which every store
  sets and every clear empties, so a lookup with the renderer's same key object reads them and gets the map's own
  entry. `-Dkora.engine.lastBatch=false`: every lookup through the map, as upstream.
- **The search hand-off's two threads spin before they park** (the Close prompt's step 8, docs/close/PHASE1.md 11;
  `render/chunk/lists/SearchHandoff`, `util/KoraFlags.SEARCH_SPIN_NANOS`): the search thread parked between searches and
  the render thread parked in the join while the search ran, and a parked thread runs again only some tens of
  microseconds after it's unparked. In `walk-16` the terrain setup (the pass timers' `world.cull`) was 14.5% of the
  frame with almost none of it running (3 us of Java samples): the render thread waiting for a search the search thread
  had started late. Each side now spins up to 100 microseconds (`Thread.onSpinWait`) for the field the other writes, then
  parks as before; none under eight processors, as the particles' threads. `-Dkora.engine.searchSpin=<microseconds>`, 0
  or false: they park at once, as before.
- **The search reaches the sections vanilla's does** (the Close prompt's section 3, docs/close/PHASE1.md 13;
  `render/chunk/occlusion/OcclusionCuller`, `SectionLattice`, `lists/SectionGraph`, `RenderSectionManager`,
  `util/KoraFlags.VANILLA_DISTANCE`): upstream's search took a section whose nearest point lies within a circle of the
  render distance in blocks, and fewer than that many blocks up or down. Vanilla takes a chunk whose distance in chunks
  from the camera's, less one on each axis, is under the render distance (`ChunkTrackingView.isInViewDistance`:
  `max(0, |dx| - 1)² + max(0, |dz| - 1)² < d²`), and sections at most the render distance up or down
  (`SectionOcclusionGraph`), the seeds from above or below the world at any height. The ring between the two lies wholly
  past the end of the render distance's fog (cylindrical, ending at the distance in blocks), so vanilla draws it in the
  fog's color, and it shows wherever it stands against the sky: the bench world's town, high above the frozen shots'
  garden, behind the cloud at the top edge of seven shots (`day`, `night`, `glowing`, `frames`, `mobs`, `translucent`,
  `pack-day`). The search's own visit state now tests vanilla's rule
  (`OcclusionCuller.isInVanillaDistance`, before the frustum), with the region pre-cull's reach widened to the render
  distance plus two chunks, or unlimited from outside the world's height; the shadow pass's search (its own visit state)
  keeps upstream's circle. `-Dkora.engine.vanillaDistance=false`: the circle, as upstream.
- **A vertex's color is vanilla's to the bit** (the Close prompt's section 3, docs/close/PHASE1.md 13;
  `render/chunk/ChunkColorWriter.VANILLA`, `modern/.../pipeline/BlockRenderer`, `FluidRenderer`,
  `util/KoraFlags.VANILLA_COLOR`): upstream multiplied a tint's channel by the vertex's shade in integers, rounding up
  (`((channel * (int) (shade * 255)) + 255) >> 8`), where vanilla floors the float product
  (`VertexConsumer.putBulkData`: `Mth.floor((shade * (channel / 255.0F)) * 255.0F)`, as `ARGB.colorFromFloat` has it;
  `LiquidBlockRenderer.vertex` the same through `setColor`). On 53.5% of the channel values and shades vanilla's lighting
  makes they land a level apart (never on an untinted face): a grass, leaf or water face a level off at most of its
  shades. `VANILLA` does vanilla's arithmetic in vanilla's order; a fluid's sides also take the level's shade for UP times
  their own, as vanilla's `k * ar * f` has it (1.0 but in the Nether's light, 0.9). `-Dkora.engine.vanillaColor=false`:
  upstream's arithmetic.
- **A vertex's position is worked out as vanilla's** (the Close prompt's section 3, docs/close/PHASE1.md 13.5;
  `shaders/blocks/block_layer_opaque.vsh`, `render/chunk/DefaultChunkRenderer`, `shader/ChunkShaderInterface`,
  `DefaultChunkShaderInterface`, `ChunkShaderOptions`, `util/KoraFlags.VANILLA_TRANSFORM`): upstream added one float to
  the vertex, the region's offset less the camera's fraction, the fraction first rounded to 1/65,536 of a block
  (`CameraTransform`'s precision modifier of 128 blocks). Vanilla's `terrain.vsh` adds the section's offset from the
  camera's block (whole blocks, exact) and then the camera's offset within its block, `(float) (block - camera)`
  (`GlobalSettingsUniform`). Upstream's terrain sat up to 7.6e-6 blocks from vanilla's on each axis, each vertex rounded
  in another order besides, so a pixel on an edge, a face's or a texel's, could take the other side's color. Programs
  compiled with `KORA_VANILLA_TRANSFORM` take `u_CameraOffset` and a region offset from the camera's block; a program
  without the uniform (a shader pack's) gets upstream's. `-Dkora.engine.vanillaTransform=false`: upstream's arithmetic.
- **A fluid's quads are vanilla's** (the Close prompt's section 3, docs/close/PHASE1.md 13.6;
  `modern/.../pipeline/FluidRenderer`, `util/KoraFlags.VANILLA_FLUID`): upstream split a fluid's top face along the
  diagonal its corners' heights picked, where vanilla's `LiquidBlockRenderer` always splits it from the north-west
  corner to the south-east one (a flowing surface whose corners aren't in one plane is another surface split the other
  way); upstream wrote a side's vertices starting at its second corner, and its back face by the top face's flip, both
  split along the other diagonal; and it summed a south or east side's inset as `s + (1 - 0.001)`, where vanilla's
  `(s + 1) - 0.001` can land a last bit away. Each is vanilla's now: the top face's order, the sides' order with their
  back faces in reverse, and vanilla's sum. Kora had already left out upstream's other choice of diagonal, by the
  corners' light (`BlockRenderer`'s reorienting). `-Dkora.engine.vanillaFluid=false`: upstream's quads.
- **The atlas is sampled as vanilla samples it** (the Close prompt's section 3, docs/close/PHASE1.md 19;
  `shaders/include/terrain_sampling.glsl`, `render/chunk/shader/ChunkShaderOptions`, `util/KoraFlags.VANILLA_SAMPLING`):
  with Texture Filtering at RGSS or Nearest, upstream's emulated filters worked their own way to vanilla's look. Its RGSS
  took each of its four taps once at the fractional level of detail, so the hardware blended the two levels with its own
  few bits of fraction, where vanilla's `terrain.fsh` (`sampleRGSS`) takes four taps from each of the two whole levels
  with `textureLod` and mixes them in floats; upstream worked the level and the blend toward the nearest texel out in
  another order, and its nearest texel's read shortened a footprint longer than the sprite's padding (Kora builds the
  padded variant, `TerrainSampling.Padded`, which clamps no tap). On far, shrunken terrain a channel landed a level apart
  on a share of the pixels, and a cutout texel's alpha could fall on the other side of the test (a leaf's pixel against
  the sky). `KORA_VANILLA_SAMPLING` compiles vanilla's two functions in, their arithmetic in vanilla's order, with two
  exact shortcuts: the nearest texel alone where the blend toward the filtered color is 0 (near terrain, as vanilla's
  `mix` with 0 gives), and one level alone where the two levels' mix is 0. The cost is the second level's four taps where
  terrain is shrunk between two levels (upstream's one fetch per tap blended them in the hardware).
  `-Dkora.engine.vanillaSampling=false`: upstream's sampling.
- **The terrain's `gl_Position` isn't `invariant` on NVIDIA's driver** (the Close prompt's section 3, docs/close/PHASE1.md
  20; `shaders/blocks/block_layer_opaque.vsh`, `render/chunk/shader/ChunkShaderOptions`,
  `util/KoraFlags.terrainInvariant`): upstream declares it `invariant` against z-fighting between its solid and cutout
  programs, which draw a cutout block's opaque quads and its overlays in the same plane. Vanilla's `terrain.vsh`
  declares nothing, and NVIDIA's compiler places the same expression a last bit apart with the qualifier: drawn in a
  hidden context with vanilla's transform, the qualifier alone put the interpolated texture coordinates of 310,602 of
  1,412,239 pixels apart, on 3.3 and 4.6 alike, where the same program drawn twice, and drawn with the cutout program's
  extra output, put none apart. With it, every frozen shot of window 7's A held runs of pixels a level apart on floors
  and walls. Programs compiled with `KORA_NO_INVARIANT` leave it out: by default on NVIDIA's driver, where that check
  proved the two programs' positions the same without it; on any other driver nothing has proved that, and upstream's
  qualifier stays. Decided once, at the first program's compile (the log's `Kora: the terrain's gl_Position` line).
  `-Dkora.engine.invariant=true`: the qualifier on every driver; `=false`: on none.
- **A rotated face is lit as vanilla lights it** (the Close prompt's section 3, docs/close/PHASE1.md 20;
  `model/light/smooth/SmoothLightPipeline`, `util/KoraFlags.VANILLA_ROTATED`): with smooth lighting, a quad whose normal
  lies along no axis (a rotated element's face: a lectern's top board) took upstream's own blend of the occlusion of
  every axis its normal has a part of, a quarter of it the brightest. Vanilla lights it as any face: by its direction (the
  axis nearest its normal), from the block's own plane (`faceCubic` needs the quad flat along that axis), each vertex
  weighted across the face by the quad's bounds (`faceShape`), the result clamped. The engine does that now with the
  sampling every other face has had since Phase 2 (`AoFaceData`); the frozen shots' four lecterns were up to 9 levels
  brighter than vanilla's. `-Dkora.engine.vanillaRotated=false`: upstream's blend.
- **A partial face is weighted by its own bounds, as vanilla weights it** (the Close prompt's section 3,
  docs/close/PHASE1.md 20; `model/light/smooth/SmoothLightPipeline`, `util/KoraFlags.VANILLA_BOUNDS`): with smooth
  lighting, upstream clamped each vertex to the block before working out its corner weights, so an element reaching out
  of its block (an extended piston's arm, 4 texels into the base) was lit as if it ended at the block's edge. Vanilla
  weights each vertex where it lies (`faceShape`, unclamped: weights below 0 or past 1 there), clamps the result after,
  and gives a face that reaches every edge (`facePartial` false) its corners' values unweighted. The engine does that
  now for the aligned partial faces and the faces not parallel to their block's; which block's light such a face takes
  is decided as before (vanilla's `faceCubic`). The frozen shots' piston arms were 2 to 3 levels darker than vanilla's.
  `-Dkora.engine.vanillaBounds=false`: upstream's clamp.
- **Each vertex weighted at its index's corner of the bounds, as vanilla weights it** (the Close prompt's section 3,
  docs/close/PHASE1.md 22; `model/light/smooth/SmoothLightPipeline`, `util/KoraFlags.VANILLA_CORNERS`): vanilla's
  `AmbientOcclusionRenderStorage.calculate` doesn't weight a vertex where it lies. It weights vertex `i` of a face at
  the corner of the quad's bounds that `FaceInfo` names for that index (for UP, `i` = 0 to 3 at min x and min z, min x
  and max z, max x and max z, max x and min z), and gives a full face's vertex `i` that corner of the block. For a face
  whose vertices are the corners of its bounds in that order, the two are the same point; for two of a lectern's board's
  faces they aren't. The board, turned 22.5 degrees about x, has side faces whose vertices lie on their bounds' edges,
  not at their corners. And `FaceBakery` winds no face of an element with a rotation of its own into `FaceInfo`'s order
  (`recalculateWinding`), so on a lectern turned east, south or west the blockstate's turn leaves the board's top and
  underside with each vertex at another corner than its index names. Window 8's frozen shots left both 2 levels from
  vanilla's. The engine weights each vertex at that corner now, for the aligned partial faces, the faces not parallel to
  their block's and the rotated ones, with VANILLA_BOUNDS and VANILLA_ROTATED. `-Dkora.engine.vanillaCorners=false`:
  each vertex where it lies, as window 8 had it.
- **A section's copy goes with any change to it** (the Close prompt's section 3, docs/close/PHASE1.md 22;
  `render/chunk/RenderSectionManager`, `modern/render/chunk/ModernRenderSectionManager`,
  `world/cloned/ClonedChunkSectionCache`, `util/KoraFlags.FRESH_COPIES`): the builders read a section's neighbors from
  copies kept in `ClonedChunkSectionCache`, and a copy was dropped only through a section of the engine's, as its
  blocks or light changed. A column gets its sections only once it and its eight neighbors hold blocks and light
  (`ChunkTracker`), but a neighbor that has them copies it as its own build reads it: a block placed or light changed
  there in between reached `scheduleSectionForRebuild`, found no section and left the copy, which every later build
  beside it read for as long as builds kept reading it. The section beside it then showed the old blocks' occlusion or
  light until its next change; vanilla copies the sections anew for each frame's builds. The frozen shots' `frames`
  puts its stone blocks up while the garden loads after `hidden`, and in 4 of about 71 of Kora's launches the middle
  block's face lacked its neighbor's occlusion, a quarter brighter at its edge (none of vanilla's). Such a change now
  drops the copy too (`untrackedSectionChanged`); the next build that reads it copies it again.
  `-Dkora.engine.freshCopies=false`: the copy kept, as upstream; `-Dkora.engine.freshCopies.debug=true` logs once a
  second those changes and how many found a copy (`world/cloned/FreshCopies`).
- **The terrain's fragment arithmetic in vanilla's order** (the Close prompt's section 3, docs/close/PHASE1.md 22.4;
  `shaders/blocks/block_layer_opaque.vsh` and `.fsh`, `render/chunk/shader/ChunkShaderOptions`,
  `util/KoraFlags.VANILLA_ORDER`): upstream's fragment shader tests the cutout on the sample's alpha, multiplies by the
  vertex color, mixes the three color channels toward the fog's color by the section's visibility, worked out at every
  fragment from its interpolated age (`clamp(age, 0, duration) / duration`), then applies the fog. Vanilla's
  `terrain.fsh` multiplies the sample by the vertex color, mixes all four channels with the fog's color (its alpha the
  color's) by `ChunkVisibility`, a uniform exactly 1 once a section has faded in, tests the cutout on that color's
  alpha against the material's constant, then applies the fog. Drawn side by side from the same inputs in a hidden
  context (`tools/close/TerrainCheck.java`), the two programs' inputs and every step before the fade were the same to
  the bit, and the color after it a last bit apart at nearly every pixel: NVIDIA's compiler folded the division into
  the mix, and vanilla's mix by exactly 1 isn't exact either, but rounds its own way. After the 8-bit rounding, up to 13
  pixels a view were a level apart, and one leaf texel fell on the other side of the cutout test, the threshold
  interpolated from three equal values a last bit under 0.5. `KORA_VANILLA_ORDER` compiles `terrain.fsh`'s arithmetic
  in its order, with the visibility a flat value from the vertex shader (exactly 1 once the section's age reaches the
  fade's time, as vanilla clamps it) and the threshold flat: the same to the bit as vanilla's program in every probe,
  view and kind, on 3.3 and 4.6. `-Dkora.engine.vanillaOrder=false`: upstream's order.
- **The LWJGL service chosen as its comment says** (the Vulkan prompt's Phase 1, docs/vulkan/PHASE1.md;
  `lwjgl/LWJGLServiceProvider`, `lwjgl/LWJGLServiceFactory`): upstream's `LWJGLServiceProvider` says it loads the
  service through ServiceLoader, picking the highest priority, but its code picks `LWJGL3Service` by reflection, or
  `LWJGL2Service` without LWJGL 3. That's still the default; a `LWJGLServiceFactory` registered through ServiceLoader
  with a priority above 0, the highest winning, is handed it and may wrap or replace it. Kora registers one, its count
  of the engine's calls (`-Dkora.engine.countCalls=true`, Kora's `engine/EngineCalls`), and its Vulkan prompt's Phase 3
  adds its Vulkan layer (docs/vulkan/PHASE0.md 3.4). Without those every factory answers 0, and the engine calls the
  default as upstream's does.
- **Every OpenGL call through the service or the encoder** (the Vulkan prompt's Phase 3, docs/vulkan/PHASE3.md;
  `lwjgl/LWJGLService`, `lwjgl/lwjgl3/LWJGL3Service`, `lwjgl/GLExtension`, `lwjgl/LWJGLServiceFactory`,
  `lwjgl/LWJGLServiceProvider`, `blaze3d/CeleritasCommandEncoder`, `mixin/core/GlCommandEncoderMixin`,
  `render/terrain/PostmodernRenderPassConfigurationBuilder`, `mixin/terrain/LevelRendererMixin`,
  `render/chunk/cull/GpuOcclusionCuller`, `gl/device/GLRenderDevice`, `util/KoraFlags`,
  `compatibility/environment/GLContextInfo`, `compatibility/checks/LateDriverScanner`, `fabric.mod.json`), so that
  Kora's Vulkan layer gets them all:
  - The service gains twenty methods for what called LWJGL's classes directly: program uniforms, sampler objects,
    storage-buffer ranges and clears, a mapped range's address, textures made by direct state access or storage, image
    units, compute dispatches and barriers, and the indirect count (OpenGL 4.6's entry point or the extension's, as
    `GLRenderDevice` chose it), with `GLExtension.ARB_indirect_parameters`. `LWJGL3Service` makes the LWJGL calls their
    callers made.
  - The GPU culler's 119 calls, the indirect count, the vendor read for the terrain's `invariant` and the driver
    checks' strings go through the service.
  - The terrain pass's binds of the atlas and the lightmap (the texture, its sampler object, its levels) and the
    culler's read of the depth texture's name go through Blaze3D's encoder (`celeritas$bindTexture`,
    `celeritas$unbindTexture`, `celeritas$textureName`), which `GlCommandEncoderMixin` answers with the calls the
    pass made itself.
  - A factory that replaces the default (`wrapsDefault()` false) is chosen before the default is made:
    `LWJGL3Service`'s construction reads the OpenGL context, which Vulkan mode doesn't have.
  - `fabric.mod.json`'s `custom` holds `"kora:vulkan-layer": 1`, the version of these changes Kora reads before it
    chooses Vulkan with the engine on: Kora runs an engine without it on OpenGL, and its log says why.
  - On OpenGL every call is the one it was. The pulled vertex fetch (`-Dceleritas.preferVertexPulling`) still binds
    its units through `GlStateManager` (`ModernChunkRenderer`); Kora runs OpenGL with it.
- **Left out for now:** upstream's video settings screen for 26.1 (vanilla's video settings stay as they are, CLAUDE.md
  decision 6; Celeritas's options are its config file) and the NeoForge geometry event.
