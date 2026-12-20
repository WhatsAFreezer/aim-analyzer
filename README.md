# Aim Analyzer

![Minecraft](https://img.shields.io/badge/Minecraft-26.3-55AA55)
![Fabric](https://img.shields.io/badge/Loader-Fabric%200.20.1+-DBD0B4)
![Java](https://img.shields.io/badge/Java-25-orange)
![License](https://img.shields.io/badge/License-CC0--1.0-blue)
[![Build](https://github.com/WhatsAFreezer/aim-analyzer/actions/workflows/build.yml/badge.svg)](https://github.com/WhatsAFreezer/aim-analyzer/actions/workflows/build.yml)

A native PvP aim analyzer, coach, sensitivity calibration lab, and post-fight replay mod for **Minecraft 26.3 (Fabric)**.

Everything runs client-side with zero external apps, zero custom packets, and zero in-world overlays — read-only during combat and designed for broad compatibility with optimization and HUD mods.

## Quickstart / Install

1. Install **Fabric Loader `>=0.20.1`** and **Fabric API `>=0.170.0`** for Minecraft **26.3** (Java **25**).
2. Download or build `aim-analyzer-<version>.jar` (**do not** install `*-sources.jar`).
3. Drop the JAR into your `.minecraft/mods/` folder (or your launcher instance's `mods/` folder).
4. Launch Minecraft and run `/aim demo` (or press `K`) to explore sample duels immediately, or just queue a PvP match.

## Features

- **Smart Auto Match & Active-Fight Detection**
  - Separates lobby idle time, duel lifecycle, and active melee exchanges using scoreboard cues, server chat/title parsing, incoming melee damage, lobby-item filtering, and distance-based engagement checks (post-click only, line-of-sight).
  - Ignores approach pre-swings, utility-item air clicks (gapples, pearls, potions, bows, blocks, etc.), countdown swings, and pearl/disengage clicks while preserving genuine close-range misses and opening contest swings.
- **PvP Coach & Modern 1.9+/1.21+ Mechanics**
  - Tracks and coaches sprint resets (W-tap / S-tap via actual movement keys), A/D strafe flow, hit-selecting, tight-window jump-resetting, axe shield stuns, exact vanilla crits (`!isSprinting`, `!BLINDNESS`, cooldown `> 90%`), asymmetric eye-level reach geometry, and per-swing weapon cooldowns.
  - Habit diagnoses, live coach drills with HUD progress, quiet clickable post-match debriefs, cross-match trend tracking, and Discord summary copy.
- **Settings Calibration Lab**
  - Cubic-aware sensitivity advisor with physical `cm/360°` guardrails, opt-in 4-step Auto-Step Sensitivity Test (never silently changes sensitivity on chat/teleport — always 1-click confirmed), sens/FOV leaderboards, and View Bobbing / Damage Tilt / Dynamic FOV (`0%`) audits.
  - One-click backup and revert for settings changes.
- **Swings Replay & Visualizations**
  - Interactive swing timeline, trajectory replay (`0.25x` slow-mo), miss-cause breakdown, velocity strip, reticle scatter, reach histogram, weapon breakdown, and 6-axis radar with inline Sessions Manager (filter, rename, two-click delete).
- **Compact Movable HUD & Autopilot**
  - Drag-and-drop corner HUD (`FIGHT` / `ARMED` / `FORCED` / `REC` / `PAUSE` / `IDLE` badges + optional drill tracker, opacity control) respecting F1/F3 and hiding in spectator/replay cameras.
  - Three playstyle presets (`PvP Servers`, `SMP / Survival`, `Practice`) with an Autopilot toggle and an `Advanced` drawer.

## Fair-Play Guarantee

Aim Analyzer is **read-only during combat/gameplay** and uses **only two non-cancellable client mixins**:
- `EntityTurnMixin` (`@At("TAIL")` on `Entity.turn`) — records angular deltas into an in-memory ring buffer.
- `MinecraftAttackMixin` (`@At("HEAD")` on `Minecraft.startAttack`) — snapshots attack timing and geometry for post-fight analysis.

It never modifies aim, reach, cooldowns, movement, inputs, or packets, never displays through-wall enemy proximity on the HUD, never records invisible players' names, and only writes vanilla client options when you explicitly opt in via Calibration Lab or `/aim applysens`.

## Controls & Commands

| Control | Action |
| --- | --- |
| `K` | Open Aim Analyzer dashboard |
| `F8` | Cycle manual match gate override (Auto / Force ON / Pause) |
| `/aim` | Open dashboard |
| `/aim demo` | Load a 25-swing sample duel and open dashboard |
| `/aim hud` | Toggle corner HUD on/off |
| `/aim reset` | Start a new empty session |
| `/aim coach` | Open PvP Coach tab |
| `/aim calibrate` | Open Settings Calibration Lab |
| `/aim applysens <5-200>` | Apply sensitivity (saves backup first) |
| `/aim copy` | Copy Discord match summary to clipboard |
| `/aim mode [auto\|strict\|always]` | Cycle mode (no arg) or set an explicit match gate mode |

## Requirements

- **Minecraft**: `26.3`
- **Fabric Loader**: `>=0.20.1`
- **Fabric API**: `>=0.170.0` (for `26.3`)
- **Java**: `25`

## Building

```bash
./gradlew test build
```

On Windows PowerShell:

```powershell
.\gradlew.bat test build
```

The mod JAR is output to `build/libs/aim-analyzer-<version>.jar` (ignore `*-sources.jar` when installing).

## License

Licensed under [CC0-1.0](LICENSE).
