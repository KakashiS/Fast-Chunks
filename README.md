# Fast Chunks

Fast Chunks speeds up the way Beta 1.7.3 builds and refreshes the chunks you see, without changing how the game looks or how worlds are saved. It is a **client-side** mod: nothing is written to your world, and you can remove it at any time.

## What it does

In vanilla, the game builds the 3D mesh of every chunk on the main thread, about one chunk per frame. Changing render distance or loading a big area takes a long time and the game stutters while it works.

Fast Chunks changes this:

- **Background chunk building.** Meshes are built on worker threads. The main thread only uploads finished meshes. On my PC (Ryzen 7 7800X3D), refreshing already generated chunks ran at roughly 4,000-6,000 chunks per second instead of about 200 in vanilla, while keeping frame times stable. Results depend on your CPU.
- **Smart scheduling.** Nearby chunks are rebuilt first, and chunk work is fitted into the time each frame has to spare, so it does not cause long freezes.
- **Skips hidden blocks.** Vanilla solid blocks that are fully surrounded by other solid blocks are not rendered at all.
- **Safe lighting while generating.** At long render distances, new terrain generates faster than vanilla lighting can keep up, and the game throws away pending light updates ("More than 1000000 updates, aborting lighting updates"). This leaves permanent black patches in the world. Fast Chunks watches the light queue, pauses new chunk generation while it is too full, and helps it drain, so those patches no longer appear.
- **Optional frame limiter** and **generation pacing** (see settings).

## Requirements

- **[StationAPI](https://modrinth.com/mod/stationapi?l=babric)**
- **[Glass Config API](https://modrinth.com/mod/glass-config-api?l=babric)**
- **[SmoothBeta](https://modrinth.com/mod/smoothbeta)**
- **[Mod Menu Babric](https://modrinth.com/mod/modmenu-babric/versions?l=babric)**
(is recommended to open the settings screen)

## Settings

All settings are in the Fast Chunks config screen (Mod Menu).

| Setting | What it does |
|---|---|
| **Multithreaded Building** | Builds chunk meshes on background threads. Turn it off to build everything on the main thread (safe mode: scheduling and frame budgeting still work, but refresh is much slower). |
| **Worker Threads** | Number of building threads. `0` = automatic (based on your CPU, up to 3). `1`-`4` = fixed. Fewer threads leave more CPU for the rest of the game. |
| **Target FPS** | The frame rate the mod aims for while it builds chunks and generates new terrain (`30`-`1000`, default `200`). The lower the target, the more time each frame gives to chunk work: the world loads faster, but frames are less even. The higher the target, the smoother the frames, but the world loads more slowly. This is not an FPS cap. To limit your FPS, use the game's limiter, and keep the target at or below that limit. |
| **World Generation Share** | Maximum percent of frame time spent generating brand new chunks while the world fills in (`5`-`100`, default `50`). Lower values are smoother but fill the world more slowly. `100` = no limit. |
| **World Generation Rate** | Optional cap on new chunks generated per second (`0`-`500`). `0` = no cap. |


## Notes

- **New worlds:** generating terrain is still done by the game on the main thread, so filling a brand new world is limited by world generation, not by this mod. The big speedup is for refreshing already generated chunks.
- **Compatibility:** built to work with StationAPI block models. Mods that draw blocks with their own custom code may misbehave on worker threads. If you see missing or broken blocks, turn off *Multithreaded Building*.
- **[SmoothBeta](https://modrinth.com/mod/smoothbeta)** is strongly recommended. This mod does not replace SmoothBeta — it relies on the rendering optimizations SmoothBeta provides. While Fast Chunks can technically launch without it, performance will be severely degraded, and all default settings and timings are tuned specifically to run alongside SmoothBeta.
- You may notice occasional short hitches the first time a large area is drawn. That is the graphics driver creating new buffers and is not specific to this mod.


<iframe width="560" height="315" src="https://www.youtube-nocookie.com/embed/AaLEonxxbZs" title="Проигрыватель YouTube" frameborder="0" allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; web-share" allowfullscreen></iframe>
