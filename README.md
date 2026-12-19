# Aim Analyzer

A native, strictly read-only PvP aim analyzer, coach, sensitivity calibration lab, and post-fight replay mod for **Minecraft 26.3 (Fabric)**.

Everything runs client-side with zero external apps, zero custom packets, and zero in-world overlays — designed for broad compatibility with optimization and HUD mods.

## Features

- **Smart Auto Match & Active-Fight Detection**
  - Automatically separates lobby idle time, duel lifecycle, and active melee exchanges using scoreboard cues, server chat/title parsing, incoming damage, lobby-item filtering, and distance-based engagement checks.
  - Ignores approach pre-swings, utility-item air clicks (gapples, pearls, potions, bows, blocks, etc.), countdown swings, and pearl/disengage clicks while preserving genuine close-range misses and opening contest swings.
- **PvP Coach & Modern 1.9+/1.21+ Mechanics**
  - Tracks and coaches sprint resets (W-tap / S-tap), A/D strafe flow, hit-selecting, jump-resetting, axe shield stuns, exact vanilla crits (`!isSprinting`, `!BLINDNESS`, cooldown `> 90%`), eye-level reach geometry, and per-swing weapon cooldowns.
  - Habit diagnoses, live coach drills with HUD progress, quiet clickable post-match debriefs, cross-match trend tracking, and Discord summary copy.
- **Settings Calibration Lab**
  - Normalized sensitivity advisor with guardrails against recommending higher sens when already fast/shaky, opt-in 4-step cubic-scaled PSA calibration run, sens/FOV leaderboards, and View Bobbing / Damage Tilt / Dynamic FOV audits.
  - One-click backup and revert for every change (never modifies settings mid-fight).
- **Swings Replay & Visualizations**
  - Interactive swing timeline, trajectory replay, miss-cause breakdown, velocity strip, reticle scatter, reach histogram, weapon breakdown, and 6-axis radar with inline Sessions Manager.
- **Compact Movable HUD & Autopilot**
  - Drag-and-drop corner HUD (`FIGHT` / `READY` / `ON` / `PAUSE` / `LOBBY` badges + optional drill tracker) respecting F1/F3.
  - Three playstyle presets (`PvP Servers`, `SMP / Survival`, `Practice`) with an Autopilot toggle and an `Advanced` drawer.

## Fair-Play / Read-Only Guarantee

Aim Analyzer uses **only two non-cancellable client mixins**:
- `EntityTurnMixin` (`@At("TAIL")` on `Entity.turn`) — records angular deltas into an in-memory ring buffer.
- `MinecraftAttackMixin` (`@At("HEAD")` on `Minecraft.startAttack`) — snapshots attack timing and geometry for analysis.

It never modifies aim, reach, cooldowns, movement, inputs, or packets, and never renders ESP/in-world overlays.

## Controls

| Control | Action |
| --- | --- |
| `K` | Open Aim Analyzer dashboard |
| `F8` | Cycle manual match gate override (Auto / Force ON / Pause) |
| `/aim` | Open dashboard |
| `/aim coach` | Open PvP Coach tab |
| `/aim calibrate` | Open Settings Calibration Lab |
| `/aim applysens <5-200>` | Apply sensitivity (saves backup first) |
| `/aim copy` | Copy Discord match summary to clipboard |
| `/aim mode` | Cycle match gate mode |

## Requirements

- **Minecraft**: `26.3`
- **Fabric Loader**: `>=0.20.1`
- **Fabric API**: for `26.3`
- **Java**: `25`

## Building

```bash
./gradlew build
```

Run tests only:

```bash
./gradlew test
```

The built JAR is output to `build/libs/aim-analyzer-1.0.0.jar`.

On Windows PowerShell:

```powershell
.\gradlew.bat test build
```

## License

Licensed under [CC0-1.0](LICENSE).
