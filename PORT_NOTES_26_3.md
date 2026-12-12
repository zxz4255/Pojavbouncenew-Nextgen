# Port notes: Minecraft 26.3 / Nocturne worktree

## Scope in this archive

This is the complete client source project with the current source/resource changes. It includes the pre-existing project plus this port/integration work; the archive deliberately omits `.git/`, Gradle caches and generated `build/` output.

- **AutoMace**: RocketCycle is the default mode; the prior mode remains selectable. RocketCycle uses READY / LAUNCH / CLIMB / APPROACH / DROP / RECOVER phases and is scoped to player targets. This behavior was compiled, but not tested in a live world.
- **FlowFog**: instanced analytic drifting fog banks, scene-depth clipping and conservative empty-volume AABB clipping; 4–32 banks with fixed-size UBO data. The bank-bound cache is invalidated by block changes and periodically refreshed.
- **RainReflections / MirrorWorld**: block/material cache with an on-screen world-space reflection pass, optional player and classic `WorldLyrics` glyph data. The glyph capture is reset at the start of world-feature submission and consumed after `LevelRenderer.render`; the depth sampler is the main target's committed depth, not the temporary OIT water-mask depth. This frame order and the Minecraft 26.3 OIT path were checked in source, not in a live game.
- **SpiderLily**: GPU instancing with a CPU fallback, ground sampling, wind, footparting and combat-tinted blooms.
- **Nocturne GUI**: Dashboard, module settings, HUD editor, local JSON Profiles, Cosmetics Gallery and Music page. Nocturne is the default ClickGUI style. Music reuses the existing service manager; the QQ Music control is an official-site shortcut, not a native QQ Music client.
- **Gallery assets**: 27 card thumbnails and optional first-person item textures were reconstructed from video crops and rendered with vanilla item models. They are approximations derived from the recording, not original 3D model files. The source mapping and review sheet are in `Video_Reference_Analysis.zip`.

## Target toolchain

- Minecraft **26.3**
- Fabric Loader **0.19.5**; Fabric API **0.160.5+26.3**
- Fabric Loom **1.17.12**; Kotlin **2.4.20**
- Java **25**; Gradle wrapper **9.8**

For a normal local build, use the wrapper from the project root:

```sh
./gradlew build
```

The packaged source contains the existing project wrapper, version catalog, mixin configuration and resource metadata. A successful command is not asserted here as a distributable game-ready jar; see validation notes below.

## Validation performed

- A full direct Kotlin K2 compile of the 1,528 `.kt` source files and direct `javac --release 25` compile of 379 `.java` files completed successfully for the tree before the final Rain capture-lifecycle adjustment.
- After the final source changes, an incremental direct K2 compile of all 18 modified Kotlin files and a direct compile of all 379 Java files completed successfully. `javac` used `-proc:none`; this does **not** exercise the Gradle Mixin annotation-processing/remapping pipeline.
- `git diff --check` passed. 68 relevant JSON resource/mixin files parsed successfully.
- EGL/llvmpipe shader link checks passed for FlowFog (5296-byte `FlowFogData` block), RainReflections (7232-byte `RainReflectionData` block), and the SpiderLily shader program. A separate 64×64 Mesa software-render probe covered FlowFog's volume density, scene-depth occlusion and AABB clipping paths.
- Video-derived Gallery mappings were visually checked in a contact sheet; the Gold Sword thumbnail has a local cursor retouch. The input video frames themselves are unchanged.

## Not verified / known limits

- No complete Gradle `build`/remapped distributable jar was produced or verified in this session. A low-memory full Gradle compile path was previously stopped after severe memory pressure; the direct K2/Javac checks above are not a substitute for the Gradle pipeline.
- The `runClient` attempt was intercepted by a local Gradle init script and did **not** launch Minecraft. No in-game startup, mixin application, GUI interaction, rendering image, device compatibility or FPS test is claimed.
- Shader linking and the FlowFog pixel probe use Mesa llvmpipe and synthetic inputs; they do not prove real scene correctness or performance.
- The Rain depth source and OIT depth write were checked against the Minecraft 26.3 source/shaders. This is static source evidence only.
- The video analysis samples roughly every 0.4 seconds. It describes visible states and transition brackets, not precise click timing or animation curves. The two still references are insufficient to recover the original reflection shader or its parameters.
