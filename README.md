# Kora's engine: Celeritas for Minecraft 1.21.11

Kora's world renderer for 1.21.11 on Fabric: an unofficial build of [Celeritas](https://git.taumc.org/embeddedt/celeritas)
(embeddedt's fork of the last open-source Sodium) inside the Kora repository, made for the Kora client. Celeritas's
developers don't support third-party builds: report problems with this module to Kora, not to them.

- **Based on** upstream's `common` project and its `modern` project's `java` and `postmodern_java` source sets at commit
  [26f000239](https://git.taumc.org/embeddedt/celeritas/commit/26f000239eb8ddf7ee191f0ddf369147e3c92ef6) (2026-11-13),
  resolved for 1.21.11 on Fabric.
- **Built** as its own jar (`gradlew :engine:build`), which Kora's jar nests with Fabric's jar-in-jar, so the engine
  stays a separate LGPL library that can be swapped.

## License

LGPL-3.0, like upstream: see `COPYING.LESSER` and `COPYING`. Inside it, with their own licenses (their notices kept in
the files or in `src/main/resources/licenses/`):

| Code | License |
|---|---|
| `grondag.bitraster` (the software rasterizer for occlusion culling) | Apache-2.0 |
| Parts of the video settings screen, from Reese's Sodium Options (FlashyReese) | MIT (`licenses/rso.txt`) |
| AMD FidelityFX Super Resolution notice (upstream ships it with its shader code) | MIT (`licenses/fidelityfx-fsr.txt`) |

Kora's own code outside this module talks to the engine only through its API; it is not part of this library.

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
  applies and nothing initializes.
- **The access widener** keeps the 82 of its 153 entries that exist on 1.21.11 (upstream shares one file between all
  its Fabric targets, 1.16 to 1.21.1).
- **Left out for now:** upstream's video settings screen for 26.1 (vanilla's video settings stay as they are, CLAUDE.md
  decision 6; Celeritas's options are its config file), the NeoForge geometry event, and upstream's 26.1-only
  non-terrain work (allocation-free particles, text, model parts and baked quads in immediate mode, entity culling by
  visible sections, geometric buffer growth, biome colour lookups), which Phase 1's non-terrain step brings back on
  1.21.11.
