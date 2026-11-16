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

(Filled in as they're made.)
