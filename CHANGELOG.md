# Changelog

## 1.1.2

Compatibility hardening, found in a cross-audit against the [AxiomWorldEditGui](https://github.com/Vivegass/AxiomWorldEditGui) addon and verified against the Axiom 6.1.5 / 6.2.0 bytecode. Same jars run on Axiom 6.1.5 and 6.2.0.

- **Tick spread tracking (`TickSpreadTracker`)**: a tracking session is now valid only while its history entry is the *topmost* entry of Axiom's `Dispatcher.history`. If another mod inserts entries into the history buffer directly (bypassing `Dispatcher.push`), the session is closed cleanly instead of recording server-verified block updates into a buried entry — no more corrupted undo/redo of the entries above it. Undo handling is fixed as well: an `undo` that exits early (no permission, nothing to undo, a different entry reverted) can no longer silently drop or misrestore the session.
- **Global presets (`GlobalPresets`)**: tools from third-party addons may return a `null` `keybindId()`/`name()`; saving such a preset no longer throws a `NullPointerException` inside `CompoundTag.putString`. The `Id` tag is simply omitted, and preset lookup matches by Class first, then Id, then Name — with every comparison null-safe on the tool's side.
- **Tool Options (`ToolOptionsWindowMixin`)**: the *Utilities* section injection is pinned to the first `Tool.displayImguiOptions()` call (`ordinal = 0`), so a future Axiom version rendering tool options twice per frame can no longer duplicate the section (and its ImGui ids).
- **Block pipette (`WorldRenderHookMixin`)**: while picking, the active tool's own cursor preview is suppressed, so the pipette no longer draws a double outline on top of the tool preview — the pipette outline is now the single authoritative overlay.

## 1.1.1

Bug fixes for the automatic block updates feature — all contributed by [@Spagles](https://github.com/Spagles) in [PR #1](https://github.com/Vivegass/axiom-utilities/pull/1). Thank you!

- **Tick packets are cancelled on undo and world changes**: queued *Tick blocks* packets no longer fire after `Ctrl+Z` or after leaving a world, so the server no longer re-floods an already reverted area.
- **Correct neighbour predicates during shape updates**: automatic block updates now read the blocks placed by the same stroke instead of the pre-stroke world, so waterlogged blocks, concrete powder, coral and similar react correctly.
- **Pre-1.21.2 build height bound fixed** (1.20.1 / 1.21.1): the topmost build layer now receives automatic updates.
- **Update cascades are deduplicated** and skip tick position tracking entirely when *Tick blocks* is off.
- **Axiom 6.2.0 support**: the Axiom dependency is widened to `>=6.1.5 <6.3`. All mixins and reflective hooks were audited against the Axiom 6.2.0 bytecode — no signature changes were required, so the same jars run on Axiom 6.1.5 and 6.2.0.

## 1.1.0

New Utilities features, and builds for eight Minecraft versions.

- **Utilities UI group**: options in Tool Options are reorganized under a unified *Utilities* section with *Placement* and *Updates* subgroups.
- **Target fluids & non-solid blocks**: per-tool toggles in *Placement* let brush cursors and strokes land directly on water/lava and grass/plants instead of passing through them (saved in `placement.json` and Global Presets).
- **Automatic block updates & fluid/gravity ticks**: new *Updates* subgroup with *Trigger block updates* (cascading neighbor shape updates clear floating grass, double plants and fences in the same Undo step) and *Tick blocks* (triggers fluid flow and falling blocks with automatic spread tracking for full `Ctrl+Z` Undo support).
- **Multi-version support**: builds for Minecraft 1.20.1, 1.21.1, 1.21.4, 1.21.8, 1.21.11, 26.1, 26.2 and 26.3 (Axiom 6.1.x).

## 1.0.0+mc26.3

First public release, for Minecraft 26.3 and Axiom 6.1.x.

- **Offset target point** for every Axiom tool, under *Placement* in Tool Options (per tool).
- **Paint in air next to blocks** for Painter, Noise Painter and Gradient Painter, with *Layer thickness* 1–6.
- **Global presets**: save and load brush settings, placement, tool mask and active block; pick what to save and what to load; list or block-tile view; loads on click.
- **Block pipette** in the Select Block dialog: click a block in the world to pick it, `Esc` cancels.
- Settings from the pre-release builds ("Axiom Brush Offset") are moved to `config/axiom-utilities/` automatically.
