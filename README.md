# Fast Chunks

Fast Chunks speeds up the way Beta 1.7.3 builds and refreshes the chunks you see, without changing how the game looks or how worlds are saved. It is a **client-side** mod: nothing is written to your world, and you can remove it at any time.

## What it does

In vanilla, the game builds the 3D mesh of every chunk on the main thread, about one chunk per frame. Changing render distance or loading a big area takes a long time and the game stutters while it works.

Fast Chunks changes this:

- **Background chunk building.** Meshes are built on worker threads. The main thread only uploads finished meshes. On my PC (Ryzen 7 7800X3D), refreshing already generated chunks ran at roughly 3,000-3,500 chunks per second instead of about 200 in vanilla, while keeping frame times stable. Results depend on your CPU.
- **Smart scheduling.** Nearby chunks are rebuilt first, and chunk work is fitted into the time each frame has to spare, so it does not cause long freezes.
- **Skips hidden blocks.** Vanilla solid blocks that are fully surrounded by other solid blocks are not rendered at all.
- **Safe lighting while generating.** At long render distances, new terrain generates faster than vanilla lighting can keep up, and the game throws away pending light updates ("More than 1000000 updates, aborting lighting updates"). This leaves permanent black patches in the world. Fast Chunks watches the light queue, pauses new chunk generation while it is too full, and helps it drain, so those patches no longer appear.
- **Frame-time budgeting** and **generation pacing** (see settings).

## Requirements

- **[StationAPI](https://modrinth.com/mod/stationapi?l=babric)**
- **[Glass Config API](https://modrinth.com/mod/glass-config-api?l=babric)**
- **[SmoothBeta](https://modrinth.com/mod/smoothbeta)** *(strongly recommended)*
- **[Mod Menu Babric](https://modrinth.com/mod/modmenu-babric)** *(optional, to open the settings screen)*

## Settings

| Setting | What it does |
| --- | --- |
| **Multithreaded Building** | Builds chunk meshes on background threads (default `true`). Turn off for safe mode on the main thread - frame budgeting and hidden-block culling still work, but chunk updates are much slower. Only needed for troubleshooting or very old dual-core CPUs. |
| **Worker Threads** | Number of background building threads (`0`-`4`, default `0`). `0` = automatic (`CPU cores - 2`, up to `3`). Leave at `0` for most PCs; use `1`-`2` on low-end CPUs, or `4` only on 6+ core CPUs. |
| **Target FPS** | The frame rate the mod aims to maintain while loading and building chunks (`30`-`1000`, default `200`). **This is not an FPS cap** - it controls how much time per frame the mod spends on chunk work. Lower values (`60`-`120`) load chunks faster at the cost of lower/less even FPS while moving; higher values (`240`-`300+`) keep FPS higher and smoother, but chunks load more slowly. If you use an FPS limiter, set the cap with some headroom above your desired FPS (or leave it uncapped), as active chunk loading can dip FPS below a tight cap. |
| **World Generation Share** | Max percent of frame time spent generating **brand-new** terrain (`5`-`100`, default `50`; does not affect already generated chunks). Try `20`-`35` for smoother exploration, `50` for balance, or `80`-`100` for fastest terrain fill (`100` = no limit). |
| **World Generation Rate** | Optional hard cap on newly generated chunks per second (`0`-`500`, default `0` = no cap). Works alongside Generation Share (whichever is stricter applies). Try `200`-`400` to eliminate stutters when exploring or flying fast. |

### Quick Presets

| Goal | Target FPS | Worker Threads | Generation Share | Generation Rate |
| --- | --- | --- | --- | --- |
| **Balanced (default)** | `200` | `0` | `50` | `0` |
| **Smoother FPS while exploring** | `240`-`300` | `0` | `25`-`35` | `200`-`300` |
| **Fastest chunk loading** | `60`-`120` | `3`-`4` | `80`-`100` | `0` |
| **Low-end PC / laptop** | `60`-`100` | `1` | `20`-`30` | `100`-`150` |


## Notes


- **Single-player:** built and tested for single-player worlds.
- **FPS:** speeds up chunk loading and reduces stutters - it does not raise maximum FPS in an already loaded area.
- **New worlds:** terrain generation still runs on the main thread, so filling a brand-new world is limited by the game's world generator. The biggest speedup is for refreshing already generated chunks.
- **SmoothBeta:** Fast Chunks does not replace [SmoothBeta](https://modrinth.com/mod/smoothbeta) - it is designed to work alongside it, and default settings are tuned to run alongside it. It can launch without SmoothBeta, but performance will be much worse.
- **Compatibility:** supports StationAPI block models. Mods with custom block rendering may glitch on worker threads - if you see missing or broken blocks, turn off *Multithreaded Building*.
- **First-time hitches:** occasional short hitches when drawing a large area for the first time come from the graphics driver creating new buffers, not this mod.


<iframe width="560" height="315" src="https://www.youtube-nocookie.com/embed/AaLEonxxbZs" title="YouTube video player" frameborder="0" allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; web-share" allowfullscreen></iframe>
