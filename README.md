<p align="center">
  <img src="publishing/icon-512.png" width="128" alt="Axiom Utilities icon">
</p>

<h1 align="center">Axiom Utilities</h1>

<p align="center">
  Quality-of-life addon for the <a href="https://modrinth.com/mod/axiom">Axiom</a> editor.<br>
  <sub>Unofficial. Not affiliated with or endorsed by Moulberry or the Axiom project.</sub>
</p>

<p align="center">
  <img src="publishing/media/demo.gif" width="600" alt="Painting into the air next to the terrain">
</p>

<p align="center">
  <a href="https://modrinth.com/mod/axiom-utilities">Modrinth</a> ·
  <a href="https://github.com/Vivegass/axiom-utilities/releases">Releases</a>
</p>

## Features

Everything lives inside Axiom's own **Tool Options** window and **Select Block** dialog — no new keybinds, no extra screens. All options sit under a unified **Utilities** section, split into **Placement** and **Updates** subgroups.

### Offset target point — for every tool
The Modelling and Shape tools have an *Offset target point* checkbox that aims at the block **next to** the face you look at instead of the block itself. Axiom Utilities adds that checkbox to every other tool (under **Placement**), remembered per tool.

| Off (Axiom default) | On |
|---|---|
| ![Offset off](publishing/media/offset-off.webp) | ![Offset on](publishing/media/offset-on.webp) |

### Paint in air next to blocks
Painter, Noise Painter and Gradient Painter normally only recolour existing blocks. Tick **Paint in air next to blocks** and they paint into the air layer that touches the surface instead, keeping all their settings — block percentages, noise, gradients, masks. **Layer thickness** (1–6) controls how far from the surface the layer reaches.

![Paint in air next to blocks](publishing/media/paint-in-air-terrain.webp)

### Target fluids & non-solid blocks
Brushes normally pass straight through water, lava, grass and plants — the cursor snaps to the solid block behind them. The **Placement** subgroup adds per-tool toggles that let the cursor and strokes land directly on **fluids** and **non-solid blocks** instead: paint on top of a lake, fill tall grass with noise, or build a shape on a flower field. Saved per tool in `placement.json` and included in Global Presets.

### Automatic block updates & fluid/gravity ticks
The **Updates** subgroup adds two per-tool toggles:

- **Trigger block updates** — placed blocks fire cascading neighbor shape updates, so floating grass, double plants, fences and similar clear themselves in the same action and stay inside one Undo step.
- **Tick blocks** — placed blocks receive fluid flow and falling-block ticks, with automatic spread tracking: the whole flowing river or collapsing sand column is part of one `Ctrl+Z`.

### Global presets
A **Global presets** section at the bottom of Tool Options saves the current state and brings it back in one click:

- **Brush settings** — everything in the tool's options (shape, size, blocks and percentages, noise, gradient, …)
- **Placement** — the options above
- **Tool mask** — the mask or mask script from the Tool Masks window (the window is reopened on load, since Axiom masks only apply while it is open)
- **Active block**

Tick what goes into a preset when saving, and what to apply when loading. Picking a preset loads it immediately and switches to its tool. Two views:

- **List** — a dropdown, like Axiom's own presets
- **Blocks** — a grid of tiles showing the preset's main block with the tool's icon in the corner; hover for the name, right click to overwrite or delete

Presets are plain files in `config/axiom-utilities/presets/`, so they are easy to back up or share.

### Block pipette
The **Select Block** dialog (opened from any block list — Painter, Gradient Painter, Noise Painter, …) gets a **Pick from world (pipette)** button. Click it, then click any block in the world to put it into that slot, including its block state. `Esc` cancels.

![Pipette](publishing/media/pipette.webp)

## Requirements

| | |
|---|---|
| Minecraft | 1.20.1, 1.21.1, 1.21.4, 1.21.8, 1.21.11, 26.1, 26.2 and 26.3 (one jar per version) |
| Loader | Fabric Loader 0.16+ |
| Axiom | 6.1.x – 6.2.x (built and tested against 6.1.5 and 6.2.0) |
| Java | 17 for 1.20.1 · 21 for 1.21.x · 25 for 26.x |
| Side | client only |

Axiom Utilities hooks into Axiom's internals, so it is pinned to Axiom 6.1.x – 6.2.x. If a newer Axiom breaks it, the game still starts — the affected feature just stops showing up — until an update is released.

## Installation

1. Install Fabric Loader and Axiom for your Minecraft version (1.20.1 – 26.3).
2. Download the jar matching your version, `axiom-utilities-<version>+mc<version>.jar`, from [Modrinth](https://modrinth.com/mod/axiom-utilities) or [Releases](https://github.com/Vivegass/axiom-utilities/releases) and drop it into your `mods` folder.

Settings are stored in `config/axiom-utilities/` (`placement.json` and `presets/`).

## Building

The mod builds for eight Minecraft versions (`1.20.1`, `1.21.1`, `1.21.4`, `1.21.8`, `1.21.11`, `26.1`, `26.2`, `26.3`) from a single code base with a multi-version Gradle + Stonecutter setup. Common code is written in a Java 17+ compatible syntax — the lowest runtime in the matrix; version-specific differences are handled by Stonecutter.

1. Put the `Axiom-6.1.x-for-MC<version>.jar` / `Axiom-6.2.x-for-MC<version>.jar` files into `libs/` (Axiom is not redistributable, so they are not in this repository). If several Axiom versions are present, the build picks the newest one.
2. Run `./build.sh` (Git Bash on Windows works) — it builds the whole version matrix. Set `JAVA_HOME`, `PRISM` or `AXIOM` if your paths differ.
3. Jars are written per version: `versions/<mc>/build/libs/axiom-utilities-<version>+mc<mc>.jar`.

Mod version, author and links live in `mod.properties`; `fabric.mod.json` is generated per version. The icon is drawn by `tools/make_icon.py` (Pillow).

Releases are uploaded from `publish/`: `./gradlew publishMods` is a dry run by default, `-Prelease` uploads to CurseForge and Modrinth, and `-PmcVersion=<mc>` publishes a single jar instead of the whole matrix. See the header of `publish/build.gradle.kts` for details.

## Credits

- **[Vivegass](https://github.com/Vivegass)** — author and maintainer.
- **[Spagles](https://github.com/Spagles)** — fixed pending tick packets surviving undo and world changes, neighbour predicates during shape updates and the pre-1.21.2 build height ([PR #1](https://github.com/Vivegass/axiom-utilities/pull/1)).

## License

[MIT](LICENSE). Axiom itself is a separate, proprietary mod by Moulberry and is not included.
