package com.vinaykpro.ludoking.cheating;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Centralized authoritative dice rule engine and validator enforcing the exact
 * custom consecutive-six rule across every player, game mode, and roll source
 * (normal random, bot, LAN Controller, or ability gesture):
 *
 * - First consecutive roll: unbiased random 1..6.
 * - Second consecutive roll: unbiased random 1..6.
 * - After two consecutive sixes, the next roll produces ONLY an unbiased random
 *   value from 1..5 (equal probability, never 6).
 * - Rolling any value 1..5 resets that player's consecutive-six counter to 0.
 * - Consecutive-six counters are maintained separately per player and reset on
 *   turn switches and match start/end.
 * - Stale turn callbacks and duplicate roll/controller events are rejected without
 *   double-counting or mutating another player's state.
 */
public class TurnSixRuleValidator {

    public static final int MAX_SIXES_PER_TURN = 2;

    /**
     * Random integer provider returning a uniformly distributed int in [0, bound).
     * Defaults to {@link SecureRandom}; injectable for deterministic unit testing.
     */
    public interface IntRollRandom {
        int nextInt(int bound);
    }

    public enum RollSource {
        RANDOM,
        CONTROLLER,
        ABILITY,
        OTHER
    }

    public enum RejectionReason {
        NONE,
        THIRD_CONSECUTIVE_SIX_BLOCKED,
        STALE_TURN,
        DUPLICATE_EVENT,
        INVALID_VALUE
    }

    public static final class ValidationResult {
        public final boolean accepted;
        public final int finalValue;
        public final boolean shouldForfeitTurn;
        @NonNull
        public final RejectionReason reason;
        public final int sixCountAfterRoll;
        public final long turnId;

        private ValidationResult(
                boolean accepted,
                int finalValue,
                boolean shouldForfeitTurn,
                @NonNull RejectionReason reason,
                int sixCountAfterRoll,
                long turnId
        ) {
            this.accepted = accepted;
            this.finalValue = finalValue;
            this.shouldForfeitTurn = shouldForfeitTurn;
            this.reason = reason;
            this.sixCountAfterRoll = sixCountAfterRoll;
            this.turnId = turnId;
        }
    }

    private static final SecureRandom DEFAULT_SECURE_RANDOM = new SecureRandom();
    private static final IntRollRandom DEFAULT_RANDOM_SOURCE = DEFAULT_SECURE_RANDOM::nextInt;

    private static final TurnSixRuleValidator INSTANCE = new TurnSixRuleValidator();

    public static TurnSixRuleValidator getInstance() {
        return INSTANCE;
    }

    private IntRollRandom randomSource = DEFAULT_RANDOM_SOURCE;
    private long currentTurnId = 0L;
    @Nullable
    private String currentPlayerColor = null;
    private int currentChannel = -1;
    private final Map<String, Integer> consecutiveSixesByPlayer = new HashMap<>();
    private long nextRollEventId = 1L;
    private final Set<Long> processedRollEventIds = new HashSet<>();
    private final Set<String> processedControllerRequestIds = new HashSet<>();

    /**
     * Overrides the random source (primarily for deterministic JVM unit tests).
     */
    public synchronized void setRandomSource(@Nullable IntRollRandom source) {
        this.randomSource = source != null ? source : DEFAULT_RANDOM_SOURCE;
    }

    /**
     * Restores the default cryptographically strong unbiased SecureRandom source.
     */
    public synchronized void resetRandomSource() {
        this.randomSource = DEFAULT_RANDOM_SOURCE;
    }

    /**
     * Resets all match-scoped turn and per-player consecutive-six state when a new match starts or ends.
     */
    public synchronized void resetMatch() {
        currentTurnId = 0L;
        currentPlayerColor = null;
        currentChannel = -1;
        consecutiveSixesByPlayer.clear();
        processedRollEventIds.clear();
        processedControllerRequestIds.clear();
    }

    /**
     * Called ONLY when the active turn genuinely transitions to the next player via switchPlayers().
     * Keeps each player's counter isolated and resets the incoming player's consecutive-six counter to 0.
     *
     * @return The new monotonic turn ID.
     */
    public synchronized long onTurnChanged(@Nullable String nextPlayerColor, int nextChannel) {
        currentTurnId++;
        currentPlayerColor = normalizeColor(nextPlayerColor);
        currentChannel = nextChannel;
        if (!currentPlayerColor.isEmpty()) {
            consecutiveSixesByPlayer.put(currentPlayerColor, 0);
        }
        processedRollEventIds.clear();
        return currentTurnId;
    }

    /**
     * Allocates a unique monotonic roll event ID to prevent duplicate callbacks from
     * counting or applying the same dice roll twice.
     */
    public synchronized long beginRollEvent() {
        return nextRollEventId++;
    }

    public synchronized long getCurrentTurnId() {
        return currentTurnId;
    }

    @Nullable
    public synchronized String getCurrentPlayerColor() {
        return currentPlayerColor;
    }

    public synchronized int getCurrentChannel() {
        return currentChannel;
    }

    /**
     * Returns the current active player's consecutive-six count (0, 1, or 2).
     */
    public synchronized int getSixCountInCurrentTurn() {
        return getConsecutiveSixCount(currentPlayerColor);
    }

    /**
     * Returns the consecutive-six counter for a specific player (0, 1, or 2).
     */
    public synchronized int getConsecutiveSixCount(@Nullable String playerColor) {
        String key = resolvePlayerKey(playerColor);
        if (key.isEmpty()) {
            return 0;
        }
        Integer count = consecutiveSixesByPlayer.get(key);
        return count != null ? Math.max(0, count) : 0;
    }

    /**
     * Generates the next unbiased random dice roll for the specified player:
     * - If the player has rolled fewer than 2 consecutive sixes: uniform random 1..6.
     * - If the player has already rolled 2 consecutive sixes: uniform random 1..5 (never 6).
     */
    public synchronized int generateNextRandomRoll(@Nullable String playerColor) {
        int consecutiveSixes = getConsecutiveSixCount(playerColor);
        int bound = (consecutiveSixes >= MAX_SIXES_PER_TURN) ? 5 : 6;
        int raw = randomSource.nextInt(bound);
        int normalized = Math.floorMod(raw, bound);
        return normalized + 1;
    }

    /**
     * Single source of truth indicating whether the player currently has two consecutive sixes
     * and therefore cannot roll a third consecutive 6 on their next roll.
     */
    public synchronized boolean isSixLimitReachedForTurn(@Nullable String playerColor) {
        if (currentTurnId <= 0L) {
            return false;
        }
        String norm = normalizeColor(playerColor);
        if (currentPlayerColor != null && !currentPlayerColor.isEmpty() && !norm.isEmpty()) {
            if (!currentPlayerColor.equals(norm)) {
                return false;
            }
        }
        return getConsecutiveSixCount(norm.isEmpty() ? currentPlayerColor : norm) >= MAX_SIXES_PER_TURN;
    }

    /**
     * Validates and atomically records a candidate dice result BEFORE it is displayed or committed.
     *
     * Rules enforced:
     * - Any candidate value == 6 when the player already has 2 consecutive sixes is strictly rejected.
     * - Any accepted 6 increments that player's consecutive-six counter (0 -> 1 -> 2).
     * - Any accepted 1..5 resets that player's consecutive-six counter to 0.
     */
    @NonNull
    public synchronized ValidationResult validateAndAcceptRoll(
            long rollEventId,
            long expectedTurnId,
            @Nullable String playerColor,
            int channel,
            int candidateValue,
            @NonNull RollSource source,
            @Nullable String controllerRequestId
    ) {
        String normPlayer = resolvePlayerKey(playerColor);
        int currentConsecutiveSixes = getConsecutiveSixCount(normPlayer);

        // 1. Prevent duplicate roll callbacks from counting/applying twice
        if (rollEventId <= 0L || !processedRollEventIds.add(rollEventId)) {
            return new ValidationResult(false, -1, false, RejectionReason.DUPLICATE_EVENT, currentConsecutiveSixes, currentTurnId);
        }

        // 2. Reject stale results intended for an earlier turn or different player/channel
        if (currentTurnId <= 0L || expectedTurnId != currentTurnId) {
            return new ValidationResult(false, -1, false, RejectionReason.STALE_TURN, currentConsecutiveSixes, currentTurnId);
        }
        if (currentPlayerColor != null && !currentPlayerColor.isEmpty() && !currentPlayerColor.equals(normPlayer)) {
            return new ValidationResult(false, -1, false, RejectionReason.STALE_TURN, currentConsecutiveSixes, currentTurnId);
        }
        if (currentChannel > 0 && channel > 0 && currentChannel != channel) {
            return new ValidationResult(false, -1, false, RejectionReason.STALE_TURN, currentConsecutiveSixes, currentTurnId);
        }

        // 3. Prevent duplicate Controller requestId replay/callbacks
        if (controllerRequestId != null && !controllerRequestId.trim().isEmpty()) {
            if (!processedControllerRequestIds.add(controllerRequestId.trim())) {
                return new ValidationResult(false, -1, false, RejectionReason.DUPLICATE_EVENT, currentConsecutiveSixes, currentTurnId);
            }
        }

        // 4. Value bounds validation
        if (candidateValue < 1 || candidateValue > 6) {
            return new ValidationResult(false, -1, false, RejectionReason.INVALID_VALUE, currentConsecutiveSixes, currentTurnId);
        }

        // 5. Authoritative custom consecutive-six rule across all roll sources
        if (candidateValue == 6) {
            if (currentConsecutiveSixes >= MAX_SIXES_PER_TURN) {
                return new ValidationResult(
                        false,
                        -1,
                        false,
                        RejectionReason.THIRD_CONSECUTIVE_SIX_BLOCKED,
                        currentConsecutiveSixes,
                        currentTurnId
                );
            }
            int updatedCount = currentConsecutiveSixes + 1;
            if (!normPlayer.isEmpty()) {
                consecutiveSixesByPlayer.put(normPlayer, updatedCount);
            }
            return new ValidationResult(true, 6, false, RejectionReason.NONE, updatedCount, currentTurnId);
        }

        // Any roll from 1..5 resets this player's consecutive-six counter to 0
        if (!normPlayer.isEmpty()) {
            consecutiveSixesByPlayer.put(normPlayer, 0);
        }
        return new ValidationResult(true, candidateValue, false, RejectionReason.NONE, 0, currentTurnId);
    }

    @NonNull
    private String resolvePlayerKey(@Nullable String playerColor) {
        String norm = normalizeColor(playerColor);
        if (!norm.isEmpty()) {
            return norm;
        }
        return currentPlayerColor != null ? currentPlayerColor : "";
    }

    @NonNull
    private static String normalizeColor(@Nullable String color) {
        return color == null ? "" : color.trim().toLowerCase(Locale.US);
    }
}

