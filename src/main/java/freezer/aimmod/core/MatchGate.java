package freezer.aimmod.core;

import freezer.aimmod.core.AimModels.*;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Pure-Java native Match & Lobby gate with 2.5s retroactive pre-hit staging buffer.
 * Zero log-file hacking needed inside the mod: fed directly by Fabric's
 * ClientReceiveMessageEvents.GAME (system messages only) + TITLE/SUBTITLE + GameMode checks.
 */
public final class MatchGate {
	private static final long ACTIVE_FIGHT_HOLD_MS = 3500L;
	private static final Pattern COUNTDOWN_NUM_PATTERN = Pattern.compile("[1-5](!|\\.)?");
	private static final Pattern LOBBY_FIGHTING_PATTERN = Pattern.compile("(?s).*fighting:\\s*\\d+.*");
	private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
	private static final Pattern FIELD_SPLIT_PATTERN = Pattern.compile("[|•,]");
	private static final Pattern TRAILING_PUNCT_PATTERN = Pattern.compile("[!.]+$");

	private boolean logInMatch;
	private long combatArmedUntilMs = -1L;
	private long activeFightUntilMs = -1L;
	private Boolean manualOverride; // null = auto, true = force match, false = force paused
	private int ignoredSwings;
	private int ignoredApproachSwings;
	private String lastTrigger = "Lobby";
	private String opponentName;
	private String kitName;
	private String matchOutcome; // "win" | "loss" | null
	private ScoreboardSignal scoreboardSignal = ScoreboardSignal.UNKNOWN;
	private String scoreboardTitle = "";
	private List<String> scoreboardLines = List.of();
	private String lastOverlayLine = "";
	private long lastCountdownMs = -1L;
	private final Deque<String> recentServerLines = new ArrayDeque<>(12);
	private final Deque<SwingRecord> stagedSwings = new ArrayDeque<>(4);

	private static final String[] LOBBY_ITEM_KEYWORDS = {
			"compass", "clock", "nether_star", "book", "paper", "player_head",
			"name_tag", "barrier", "comparator", "repeater", "redstone",
			"_dye", "glass_pane", "painting", "filled_map", "minecraft:map"
	};

	private static final String[] STRICT_PEARL_LOBBY_ITEMS = {
			"nether_star", "barrier", "clock", "player_head", "name_tag", "comparator", "repeater"
	};

	private static final String[] STRONG_DUEL_CUES = {
			"opponent", "time left", "duration", "match time",
			"your ping", "their ping", "enemy ping"
	};

	private static final String[] STRONG_LOBBY_CUES = {
			"lobby", "hub", "in queue", "queue:", "queued", "waiting",
			"select a", "server selector", "game menu", "spawn", "cosmetics",
			"players online", "online:"
	};

	private static final String[] OTHER_MATCH_CUES = {
			"alive:", "remaining", "round ", "border", "your bed", "bed:", "beds:", " vs "
	};

	private static final String[] UTILITY_ITEM_KEYWORDS = {
			"golden_apple", "ender_pearl", "potion", "bow", "crossbow", "fishing_rod",
			"shield", "snowball", "egg", "wind_charge", "cobweb", "bucket",
			"flint_and_steel", "totem", "cooked_", "steak", "bread", "carrot",
			"baked_potato", "melon_slice", "sweet_berries", "chorus_fruit", "apple",
			"stew", "firework_rocket", "end_crystal", "respawn_anchor", "glowstone",
			"obsidian", "tnt", "wool", "planks", "cobblestone", "end_stone",
			"terracotta", "concrete", "sandstone"
	};

	public static boolean isLobbyItem(String itemId) {
		if (itemId == null || itemId.isBlank()) return false;
		String lower = itemId.toLowerCase(Locale.ROOT);
		for (String kw : LOBBY_ITEM_KEYWORDS) {
			if (lower.contains(kw)) return true;
		}
		return false;
	}

	/** Stricter subset used for pearl-safe disarm so Hoplite/UHC compasses & books never kill a duel. */
	public static boolean isStrictLobbyItem(String itemId) {
		if (itemId == null || itemId.isBlank()) return false;
		String lower = itemId.toLowerCase(Locale.ROOT);
		for (String kw : STRICT_PEARL_LOBBY_ITEMS) {
			if (lower.contains(kw)) return true;
		}
		return false;
	}

	public static boolean isUtilityItem(String itemId) {
		if (itemId == null || itemId.isBlank()) return false;
		String lower = itemId.toLowerCase(Locale.ROOT);
		if (lower.equals("minecraft:air")
				|| lower.contains("sword")
				|| lower.contains("axe")
				|| lower.contains("mace")
				|| lower.contains("trident")
				|| lower.contains("stick")
				|| lower.contains("blaze_rod")
				|| lower.contains("shovel")
				|| lower.contains("hoe")) {
			return false;
		}
		for (String kw : UTILITY_ITEM_KEYWORDS) {
			if (lower.contains(kw)) return true;
		}
		return false;
	}

	public enum Transition {
		NONE, ENTERED_MATCH, LEFT_MATCH
	}

	public static String stripFormatting(String raw) {
		if (raw == null) return "";
		StringBuilder sb = new StringBuilder(raw.length());
		for (int i = 0; i < raw.length(); i++) {
			char c = raw.charAt(i);
			if (c == '§' && i + 1 < raw.length()) {
				i++;
				continue;
			}
			sb.append(c);
		}
		return sb.toString().trim();
	}

	public static boolean isPlayerChat(String clean) {
		if (clean == null || clean.isBlank()) return true;
		if (clean.startsWith("<") && clean.contains(">")) return true;
		String lower = clean.toLowerCase(Locale.ROOT);
		String[] structured = {
				"opponent:", "opponents:", "winner:", "loser:", "kit:", "mode:",
				"map:", "arena:", "server:", "match:", "duel:", "round ",
				"sending you to", "teleporting to", "returning to", "welcome to"
		};
		for (String p : structured) {
			if (lower.startsWith(p)) return false;
		}
		int colon = clean.indexOf(": ");
		if (colon > 0) {
			String prefix = clean.substring(0, colon).trim();
			int words = WHITESPACE_PATTERN.split(prefix).length;
			// Reject short chat prefixes including Unicode badges (e.g. "★ Player: victory!") to block spoofed system lines.
			if (words <= 4) {
				return true;
			}
		}
		return false;
	}

	public Transition onServerMessage(String rawText, AimConfig config, long nowMs) {
		return onServerMessage(rawText, false, config, nowMs);
	}

	public Transition onServerMessage(String rawText, boolean isOverlay, AimConfig config, long nowMs) {
		String clean = stripFormatting(rawText);
		if (clean.isEmpty() || isPlayerChat(clean)) return Transition.NONE;
		if (clean.startsWith("[Aim]") || clean.startsWith("[Coach]")) return Transition.NONE;

		if (isOverlay) {
			if (clean.equals(lastOverlayLine)) return Transition.NONE;
			lastOverlayLine = clean;
		}

		String lower = clean.toLowerCase(Locale.ROOT);
		boolean metaExtracted = false;
		String opp = extractField(clean, "opponent:", "you are fighting ");
		if (opp != null) { opponentName = opp; metaExtracted = true; }
		String kit = extractField(clean, "kit:", "mode:");
		if (kit != null) { kitName = kit; metaExtracted = true; }

		boolean wasInMatch = logInMatch
				|| (nowMs <= combatArmedUntilMs)
				|| (config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.IN_MATCH);

		// Pre-game countdown guard: keep gate in LOBBY until match actually starts!
		boolean isCountdown = lower.contains("starting in")
				|| lower.contains("starts in")
				|| lower.contains("prepare to fight")
				|| lower.contains("get ready")
				|| lower.contains("cages open in")
				|| COUNTDOWN_NUM_PATTERN.matcher(clean).matches();
		if (isCountdown) {
			lastCountdownMs = nowMs;
			if (!logInMatch && nowMs > combatArmedUntilMs) {
				lastTrigger = "Countdown";
			}
			if (!isOverlay) pushRecentLine(clean);
			return Transition.NONE;
		}

		// "GO!" / "START!" right after a countdown triggers match entry!
		if (lastCountdownMs > 0 && (nowMs - lastCountdownMs) <= 6000L
				&& (lower.equals("go!") || lower.equals("go") || lower.equals("start!") || lower.equals("start"))) {
			logInMatch = true;
			matchOutcome = null;
			lastCountdownMs = -1L;
			lastTrigger = "Started (go!)";
			pushRecentLine(clean);
			return wasInMatch ? Transition.NONE : Transition.ENTERED_MATCH;
		}

		for (String p : config.endPhrases) {
			if (p != null && !p.isBlank() && lower.contains(p.toLowerCase(Locale.ROOT))) {
				if (lower.contains("victory") || lower.contains("you won")) matchOutcome = "win";
				else if (lower.contains("defeat") || lower.contains("you died") || lower.contains("you lost") || lower.contains("eliminated")) matchOutcome = "loss";
				logInMatch = false;
				combatArmedUntilMs = -1L;
				activeFightUntilMs = -1L;
				scoreboardSignal = ScoreboardSignal.UNKNOWN;
				opponentName = null;
				kitName = null;
				lastCountdownMs = -1L;
				lastTrigger = "Ended (" + p + ")";
				pushRecentLine(clean);
				return wasInMatch ? Transition.LEFT_MATCH : Transition.NONE;
			}
		}
		for (String p : config.startPhrases) {
			if (p != null && !p.isBlank() && lower.contains(p.toLowerCase(Locale.ROOT))) {
				logInMatch = true;
				matchOutcome = null;
				lastCountdownMs = -1L;
				lastTrigger = "Started (" + p + ")";
				pushRecentLine(clean);
				return wasInMatch ? Transition.NONE : Transition.ENTERED_MATCH;
			}
		}
		if (!isOverlay || metaExtracted) {
			pushRecentLine(clean);
		}
		return Transition.NONE;
	}

	private void pushRecentLine(String clean) {
		if (recentServerLines.size() >= 10) recentServerLines.removeFirst();
		recentServerLines.addLast(clean.length() > 110 ? clean.substring(0, 107) + "..." : clean);
	}

	public Transition onScoreboardLines(String rawTitle, List<String> rawLines, AimConfig config, long nowMs) {
		String cleanTitle = stripFormatting(rawTitle);
		List<String> cleaned = new ArrayList<>();
		if (rawLines != null) {
			for (String line : rawLines) {
				String c = stripFormatting(line);
				if (!c.isEmpty()) {
					cleaned.add(c);
					if (cleaned.size() >= 10) break;
				}
			}
		}

		this.scoreboardTitle = cleanTitle;
		this.scoreboardLines = Collections.unmodifiableList(cleaned);

		for (String line : cleaned) {
			boolean isLobbyFightingCount = LOBBY_FIGHTING_PATTERN.matcher(line.toLowerCase(Locale.ROOT)).matches();
			String opp = isLobbyFightingCount
					? extractField(line, "opponent:", "vs ")
					: extractField(line, "opponent:", "fighting:", "vs ");
			if (opp != null) opponentName = opp;
			String kit = extractField(line, "kit:", "mode:", "ladder:");
			if (kit != null) kitName = kit;
		}

		StringBuilder combined = new StringBuilder();
		combined.append(cleanTitle.toLowerCase(Locale.ROOT));
		for (String line : cleaned) {
			combined.append('\n').append(line.toLowerCase(Locale.ROOT));
		}
		String text = combined.toString();

		ScoreboardSignal prevSignal = this.scoreboardSignal;
		ScoreboardSignal nextSignal;
		if (text.isBlank()) {
			nextSignal = ScoreboardSignal.UNKNOWN;
		} else {
			boolean hasQueueOrWait = text.contains("queue") || text.contains("waiting");
			boolean hasLobbyFightingCount = LOBBY_FIGHTING_PATTERN.matcher(text).matches();
			boolean hasStrongDuel = containsAny(text, STRONG_DUEL_CUES) || (text.contains("fighting") && !hasLobbyFightingCount);
			boolean hasStrongLobby = containsAny(text, STRONG_LOBBY_CUES) || hasLobbyFightingCount;
			boolean hasOtherMatch = containsAny(text, OTHER_MATCH_CUES);

			if (hasStrongDuel && !hasQueueOrWait) {
				nextSignal = ScoreboardSignal.IN_MATCH;
			} else if (hasOtherMatch && !hasQueueOrWait && !text.contains("lobby") && !text.contains("hub")) {
				nextSignal = ScoreboardSignal.IN_MATCH;
			} else if (hasStrongLobby) {
				nextSignal = ScoreboardSignal.LOBBY;
			} else {
				nextSignal = ScoreboardSignal.UNKNOWN;
			}
		}

		this.scoreboardSignal = nextSignal;
		if (!config.useScoreboardDetection) {
			return Transition.NONE;
		}

		boolean wasInMatch = logInMatch || (nowMs <= combatArmedUntilMs) || (prevSignal == ScoreboardSignal.IN_MATCH);
		if (nextSignal == ScoreboardSignal.LOBBY) {
			logInMatch = false;
			combatArmedUntilMs = -1L;
			activeFightUntilMs = -1L;
			opponentName = null;
			kitName = null;
			stagedSwings.clear();
			lastTrigger = "Scoreboard: Lobby";
			return wasInMatch ? Transition.LEFT_MATCH : Transition.NONE;
		}
		if (nextSignal == ScoreboardSignal.IN_MATCH) {
			matchOutcome = null;
			if (prevSignal != ScoreboardSignal.IN_MATCH) {
				lastTrigger = "Scoreboard: Match";
			}
			return wasInMatch ? Transition.NONE : Transition.ENTERED_MATCH;
		}
		return Transition.NONE;
	}

	private static boolean containsAny(String haystack, String[] needles) {
		for (String n : needles) {
			if (haystack.contains(n)) return true;
		}
		return false;
	}

	public List<SwingRecord> onPlayerDamaged(
			boolean hasNearbyOpponent,
			boolean inSpectatorOrCreative,
			AimConfig config,
			long nowMs
	) {
		pruneExpired(nowMs);
		if (config.matchGateMode == MatchGateMode.LOG_STRICT) {
			if (!logInMatch || !hasNearbyOpponent || manualOverride != null
					|| (config.pauseInSpectatorOrCreative && inSpectatorOrCreative)) {
				return List.of();
			}
			activeFightUntilMs = nowMs + ACTIVE_FIGHT_HOLD_MS;
			lastCountdownMs = -1L;
			List<SwingRecord> out = new ArrayList<>(stagedSwings.size());
			while (!stagedSwings.isEmpty()) {
				SwingRecord st = stagedSwings.removeFirst();
				if ((nowMs - st.timestampMs) <= 1500L) out.add(st);
				else ignoredSwings++;
			}
			return out;
		}
		if (config.matchGateMode != MatchGateMode.SMART_AUTO
				|| !config.armOnIncomingDamage
				|| manualOverride != null
				|| (config.pauseInSpectatorOrCreative && inSpectatorOrCreative)
				|| !hasNearbyOpponent
				|| (config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.LOBBY)) {
			return List.of();
		}

		combatArmedUntilMs = nowMs + config.combatTimeoutSec * 1000L;
		activeFightUntilMs = nowMs + ACTIVE_FIGHT_HOLD_MS;
		lastCountdownMs = -1L;
		boolean sbInMatch = config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.IN_MATCH;
		if (!logInMatch && !sbInMatch) {
			lastTrigger = "Incoming hit";
		}

		List<SwingRecord> out = new ArrayList<>(stagedSwings.size());
		while (!stagedSwings.isEmpty()) {
			SwingRecord st = stagedSwings.removeFirst();
			if ((nowMs - st.timestampMs) <= 2500L) out.add(st);
			else ignoredSwings++;
		}
		return out;
	}

	public Transition onTeleportOrDeathOrWorldChange(boolean worldChanged, String reason, AimConfig config, long nowMs) {
		if (!worldChanged && !config.disarmOnTeleportOrDeath) {
			return Transition.NONE;
		}
		boolean wasInMatch = logInMatch
				|| (nowMs <= combatArmedUntilMs)
				|| (config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.IN_MATCH);
		combatArmedUntilMs = -1L;
		activeFightUntilMs = -1L;
		logInMatch = false;
		opponentName = null;
		kitName = null;
		lastCountdownMs = -1L;
		stagedSwings.clear();
		scoreboardSignal = ScoreboardSignal.UNKNOWN;
		if (worldChanged) {
			scoreboardTitle = "";
			scoreboardLines = List.of();
		}
		lastTrigger = reason;
		return wasInMatch ? Transition.LEFT_MATCH : Transition.NONE;
	}

	private static String extractField(String clean, String... prefixes) {
		String lower = clean.toLowerCase(Locale.ROOT);
		for (String p : prefixes) {
			int idx = lower.indexOf(p);
			if (idx >= 0) {
				String val = clean.substring(idx + p.length()).trim();
				String first = FIELD_SPLIT_PATTERN.split(val)[0].trim();
				first = TRAILING_PUNCT_PATTERN.matcher(first).replaceAll("");
				if (!first.isEmpty() && first.length() <= 28) return first;
			}
		}
		return null;
	}

	public void onServerChange() {
		logInMatch = false;
		combatArmedUntilMs = -1L;
		activeFightUntilMs = -1L;
		opponentName = null;
		kitName = null;
		matchOutcome = null;
		scoreboardSignal = ScoreboardSignal.UNKNOWN;
		scoreboardTitle = "";
		scoreboardLines = List.of();
		recentServerLines.clear();
		lastOverlayLine = "";
		lastCountdownMs = -1L;
		stagedSwings.clear();
		lastTrigger = "Server joined";
	}

	public void toggleF8Override() {
		if (manualOverride == null) manualOverride = Boolean.TRUE;
		else if (Boolean.TRUE.equals(manualOverride)) manualOverride = Boolean.FALSE;
		else manualOverride = null;
	}

	public void setManualOverride(Boolean value) {
		this.manualOverride = value;
	}

	public Boolean getManualOverride() {
		return manualOverride;
	}

	public MatchState effectiveState(boolean inWorld, boolean inSpectatorOrCreative, AimConfig config, long nowMs) {
		if (!inWorld) return MatchState.MENU;
		if (Boolean.TRUE.equals(manualOverride)) return MatchState.IN_MATCH;
		if (Boolean.FALSE.equals(manualOverride)) return MatchState.MANUAL_PAUSED;
		if (config.pauseInSpectatorOrCreative && inSpectatorOrCreative) return MatchState.LOBBY;

		return switch (config.matchGateMode) {
			case ALWAYS_IN_WORLD -> MatchState.IN_MATCH;
			case LOG_STRICT -> logInMatch ? MatchState.IN_MATCH : MatchState.LOBBY;
			case SMART_AUTO -> {
				if (config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.LOBBY) {
					yield MatchState.LOBBY;
				}
				boolean sbInMatch = config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.IN_MATCH;
				yield (logInMatch || sbInMatch || nowMs <= combatArmedUntilMs) ? MatchState.IN_MATCH : MatchState.LOBBY;
			}
		};
	}

	public String stateReason(boolean inWorld, boolean inSpectatorOrCreative, AimConfig config, long nowMs) {
		if (!inWorld) return "Main menu";
		if (Boolean.TRUE.equals(manualOverride)) return "Manual ON (F8)";
		if (Boolean.FALSE.equals(manualOverride)) return "Manual pause (F8)";
		if (config.pauseInSpectatorOrCreative && inSpectatorOrCreative) return "Spectator/Creative";
		return switch (config.matchGateMode) {
			case ALWAYS_IN_WORLD -> "Always on";
			case LOG_STRICT -> logInMatch ? lastTrigger : "Waiting for match";
			case SMART_AUTO -> {
				if (config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.LOBBY) {
					yield "Scoreboard: Lobby";
				}
				if (logInMatch) yield lastTrigger;
				if (config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.IN_MATCH) {
					yield "Scoreboard: Match";
				}
				if (nowMs <= combatArmedUntilMs) {
					long rem = (long) Math.ceil((combatArmedUntilMs - nowMs) / 1000.0);
					yield "Combat (" + rem + "s)";
				}
				yield "Lobby (paused)";
			}
		};
	}

	/** Fair-play HUD status check: strictly based on recent combat events, ZERO entity proximity scan! */
	public boolean isActivelyTrading(AimConfig config, long nowMs) {
		if (Boolean.TRUE.equals(manualOverride)
				|| config.matchGateMode == MatchGateMode.ALWAYS_IN_WORLD
				|| !config.ignoreApproachSwings) {
			return true;
		}
		return nowMs <= activeFightUntilMs;
	}

	/** Fair-play state reason without live through-wall distance scanning. */
	public String stateReasonFairPlay(boolean inWorld, boolean inSpectatorOrCreative, AimConfig config, long nowMs) {
		String base = stateReason(inWorld, inSpectatorOrCreative, config, nowMs);
		if (effectiveState(inWorld, inSpectatorOrCreative, config, nowMs) == MatchState.IN_MATCH
				&& manualOverride == null
				&& config.matchGateMode != MatchGateMode.ALWAYS_IN_WORLD
				&& config.ignoreApproachSwings) {
			if (nowMs <= activeFightUntilMs) {
				return "Fighting";
			}
			if (lastCountdownMs > 0 && (nowMs - lastCountdownMs) <= 5500L) {
				return "Countdown (paused)";
			}
			return "Armed (waiting for trade)";
		}
		return base;
	}

	public boolean isActivelyFighting(float nearestOppDistBlocks, float maxReachBlocks, AimConfig config, long nowMs) {
		if (Boolean.TRUE.equals(manualOverride)
				|| config.matchGateMode == MatchGateMode.ALWAYS_IN_WORLD
				|| !config.ignoreApproachSwings) {
			return true;
		}
		if (!Float.isFinite(nearestOppDistBlocks)) {
			return false;
		}
		float reach = maxReachBlocks > 0.5f ? maxReachBlocks : 3.0f;
		if (nowMs <= activeFightUntilMs && nearestOppDistBlocks <= reach + 1.85f) {
			return true;
		}
		boolean inCountdown = lastCountdownMs > 0 && (nowMs - lastCountdownMs) <= 5500L;
		return !inCountdown && nearestOppDistBlocks <= reach + 0.90f;
	}

	public String stateReason(
			boolean inWorld,
			boolean inSpectatorOrCreative,
			float nearestOppDistBlocks,
			float maxReachBlocks,
			AimConfig config,
			long nowMs
	) {
		String base = stateReason(inWorld, inSpectatorOrCreative, config, nowMs);
		if (effectiveState(inWorld, inSpectatorOrCreative, config, nowMs) == MatchState.IN_MATCH
				&& manualOverride == null
				&& config.matchGateMode != MatchGateMode.ALWAYS_IN_WORLD
				&& config.ignoreApproachSwings) {
			if (isActivelyFighting(nearestOppDistBlocks, maxReachBlocks, config, nowMs)) {
				return "Fighting";
			}
			if (lastCountdownMs > 0 && (nowMs - lastCountdownMs) <= 5500L) {
				return "Countdown (paused)";
			}
			return "Approaching (paused)";
		}
		return base;
	}

	public void pruneExpired(long nowMs) {
		while (!stagedSwings.isEmpty() && (nowMs - stagedSwings.getFirst().timestampMs) > 2500L) {
			stagedSwings.removeFirst();
			ignoredSwings++;
		}
	}

	/**
	 * Processes a completed swing through the match gate and 2.5s retroactive staging buffer.
	 * Returns the list of swings to commit right now (empty if ignored or staged).
	 */
	public List<SwingRecord> filterSwing(
			SwingRecord swing,
			boolean inSpectatorOrCreative,
			AimConfig config,
			long nowMs
	) {
		return filterSwingInternal(swing, inSpectatorOrCreative, true, false, true, 2.5f, 3.0f, false, false, config, nowMs);
	}

	public List<SwingRecord> filterSwing(
			SwingRecord swing,
			boolean inSpectatorOrCreative,
			boolean serverHurtConfirmed,
			boolean holdingLobbyItem,
			boolean validPvpTarget,
			AimConfig config,
			long nowMs
	) {
		return filterSwingInternal(swing, inSpectatorOrCreative, serverHurtConfirmed, holdingLobbyItem, validPvpTarget, 2.5f, 3.0f, false, false, config, nowMs);
	}

	public List<SwingRecord> filterSwing(
			SwingRecord swing,
			boolean inSpectatorOrCreative,
			boolean serverHurtConfirmed,
			boolean holdingLobbyItem,
			boolean validPvpTarget,
			float nearestOppDistBlocks,
			float maxReachBlocks,
			boolean holdingUtilityItem,
			AimConfig config,
			long nowMs
	) {
		return filterSwingInternal(
				swing, inSpectatorOrCreative, serverHurtConfirmed, holdingLobbyItem, validPvpTarget,
				nearestOppDistBlocks, maxReachBlocks, holdingUtilityItem, config.ignoreApproachSwings, config, nowMs
		);
	}

	private List<SwingRecord> filterSwingInternal(
			SwingRecord swing,
			boolean inSpectatorOrCreative,
			boolean serverHurtConfirmed,
			boolean holdingLobbyItem,
			boolean validPvpTarget,
			float nearestOppDistBlocks,
			float maxReachBlocks,
			boolean holdingUtilityItem,
			boolean applyApproachFilter,
			AimConfig config,
			long nowMs
	) {
		pruneExpired(nowMs);
		if (Boolean.FALSE.equals(manualOverride) || (config.pauseInSpectatorOrCreative && inSpectatorOrCreative)) {
			ignoredSwings++;
			return List.of();
		}
		if (Boolean.TRUE.equals(manualOverride) || config.matchGateMode == MatchGateMode.ALWAYS_IN_WORLD) {
			return flushPlus(swing, 2500L);
		}
		if (config.matchGateMode == MatchGateMode.LOG_STRICT && !logInMatch) {
			ignoredSwings++;
			return List.of();
		}

		// SMART_AUTO v2 with lobby item, scoreboard, server hurt confirmation, and engagement filtering
		if (config.matchGateMode == MatchGateMode.SMART_AUTO) {
			if (config.ignoreLobbyItems && holdingLobbyItem) {
				ignoredSwings++;
				return List.of();
			}
			if (config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.LOBBY) {
				ignoredSwings++;
				return List.of();
			}
		}

		long timeoutMs = config.combatTimeoutSec * 1000L;
		boolean scoreboardInMatch = config.useScoreboardDetection && scoreboardSignal == ScoreboardSignal.IN_MATCH;
		boolean matchActive = (config.matchGateMode == MatchGateMode.LOG_STRICT)
				? logInMatch
				: (logInMatch || scoreboardInMatch || nowMs <= combatArmedUntilMs);
		boolean isHit = swing.verdict != Verdict.MISS;
		boolean isContactMiss = swing.missReason == MissReason.SHIELD_BLOCKED
				|| swing.missReason == MissReason.IFRAME_WASTE;
		boolean canArm = config.autoArmOnHit
				&& isHit
				&& validPvpTarget
				&& (!config.requireServerHurtConfirm || serverHurtConfirmed);
		float reach = maxReachBlocks > 0.5f ? maxReachBlocks : 3.0f;

		if (matchActive) {
			if (isHit) {
				if (!validPvpTarget) {
					ignoredSwings++;
					return List.of();
				}
				if (canArm || !config.requireServerHurtConfirm) {
					combatArmedUntilMs = nowMs + timeoutMs;
					activeFightUntilMs = nowMs + ACTIVE_FIGHT_HOLD_MS;
					lastCountdownMs = -1L;
				} else if (serverHurtConfirmed) {
					activeFightUntilMs = nowMs + ACTIVE_FIGHT_HOLD_MS;
					lastCountdownMs = -1L;
				}
				return flushPlus(swing, applyApproachFilter ? 1500L : 2500L);
			}
			if (isContactMiss && validPvpTarget) {
				combatArmedUntilMs = nowMs + timeoutMs;
				activeFightUntilMs = nowMs + ACTIVE_FIGHT_HOLD_MS;
				lastCountdownMs = -1L;
				return flushPlus(swing, applyApproachFilter ? 1500L : 2500L);
			}
			if (!applyApproachFilter) {
				return flushPlus(swing, 2500L);
			}

			// Miss while inside a match with approach filtering enabled: distinguish real fighting vs approaching/baiting
			boolean fightingRecently = nowMs <= activeFightUntilMs;
			if (lastCountdownMs > 0 && (nowMs - lastCountdownMs) <= 5500L && !fightingRecently) {
				ignoredSwings++;
				ignoredApproachSwings++;
				return List.of();
			}
			if (holdingUtilityItem) {
				ignoredSwings++;
				ignoredApproachSwings++;
				return List.of();
			}
			float maxDist = fightingRecently ? (reach + 1.85f) : (reach + 0.90f);
			if (!Float.isFinite(nearestOppDistBlocks) || nearestOppDistBlocks > maxDist) {
				ignoredSwings++;
				ignoredApproachSwings++;
				return List.of();
			}
			if (fightingRecently) {
				return flushPlus(swing, 1500L);
			}
			if (nearestOppDistBlocks <= reach + 0.20f) {
				if (swing.hasTarget) {
					activeFightUntilMs = nowMs + 2000L;
					lastCountdownMs = -1L;
					return flushPlus(swing, 1500L);
				}
				ignoredSwings++;
				ignoredApproachSwings++;
				return List.of();
			}
			// First-hit contest edge: reach + 0.20 .. reach + 0.90
			if (!swing.hasTarget) {
				ignoredSwings++;
				ignoredApproachSwings++;
				return List.of();
			}
			if (!stagedSwings.isEmpty()) {
				stagedSwings.removeFirst();
				ignoredSwings++;
				ignoredApproachSwings++;
			}
			stagedSwings.addLast(swing);
			return List.of();
		}

		// Unarmed SMART_AUTO
		if (canArm) {
			combatArmedUntilMs = nowMs + timeoutMs;
			activeFightUntilMs = nowMs + ACTIVE_FIGHT_HOLD_MS;
			lastCountdownMs = -1L;
			lastTrigger = serverHurtConfirmed ? "Hurt confirmed" : "Combat latch";
			return flushPlus(swing, 2500L);
		}

		// Unconfirmed hit (e.g. PvP-disabled lobby player or NPC) must NOT arm or stage.
		if (isHit) {
			ignoredSwings++;
			return List.of();
		}

		if (applyApproachFilter && (holdingUtilityItem || !Float.isFinite(nearestOppDistBlocks) || nearestOppDistBlocks > reach + 0.90f)) {
			ignoredSwings++;
			ignoredApproachSwings++;
			return List.of();
		}

		// Stage unarmed miss up to 2 swings / 2.5s in case this was the opening whiff of a fight!
		if (config.autoArmOnHit) {
			if (stagedSwings.size() >= 2) {
				stagedSwings.removeFirst();
				ignoredSwings++;
			}
			stagedSwings.addLast(swing);
			return List.of();
		}

		ignoredSwings++;
		return List.of();
	}

	private List<SwingRecord> flushPlus(SwingRecord current, long maxAgeMs) {
		List<SwingRecord> out = new ArrayList<>(stagedSwings.size() + 1);
		while (!stagedSwings.isEmpty()) {
			SwingRecord st = stagedSwings.removeFirst();
			if ((current.timestampMs - st.timestampMs) <= maxAgeMs) out.add(st);
			else ignoredSwings++;
		}
		out.add(current);
		return out;
	}

	public int getIgnoredSwings() { return ignoredSwings; }
	public int getIgnoredApproachSwings() { return ignoredApproachSwings; }
	public int getStagedCount() { return stagedSwings.size(); }
	public String getOpponentName() { return opponentName; }
	public String getKitName() { return kitName; }
	public String getMatchOutcome() { return matchOutcome; }
	public ScoreboardSignal getScoreboardSignal() { return scoreboardSignal; }
	public String getScoreboardTitle() { return scoreboardTitle; }
	public List<String> getScoreboardLines() { return scoreboardLines; }
	public List<String> getRecentServerLines() { return new ArrayList<>(recentServerLines); }
}
