package com.vinaykpro.ludoking.cheating

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM unit tests verifying the centralized custom consecutive-six dice rule
 * across ALL roll sources (RANDOM, CONTROLLER, ABILITY, OTHER), per-player counter
 * isolation, reset-to-0 on rolls 1..5, unbiased random 1..5 generation after two
 * consecutive sixes, duplicate callback protection, and stale-turn rejection.
 */
class TurnSixRuleValidatorTest {

    private lateinit var validator: TurnSixRuleValidator

    @Before
    fun setUp() {
        validator = TurnSixRuleValidator.getInstance()
        validator.resetRandomSource()
        validator.resetMatch()
    }

    @After
    fun tearDown() {
        validator.resetRandomSource()
        validator.resetMatch()
    }

    @Test
    fun testThirdConsecutiveSixBlockedAcrossRandomRollsAndRandomGeneratorUses1To5() {
        val turnId = validator.onTurnChanged("red", 1)

        // Roll 1: 6 -> accepted (consecutive = 1)
        val r1 = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "red", 1, 6, TurnSixRuleValidator.RollSource.RANDOM, null
        )
        assertTrue(r1.accepted)
        assertEquals(6, r1.finalValue)
        assertEquals(1, r1.sixCountAfterRoll)

        // Roll 2: 6 -> accepted (consecutive = 2)
        val r2 = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "red", 1, 6, TurnSixRuleValidator.RollSource.RANDOM, null
        )
        assertTrue(r2.accepted)
        assertEquals(6, r2.finalValue)
        assertEquals(2, r2.sixCountAfterRoll)
        assertTrue(validator.isSixLimitReachedForTurn("red"))

        // Roll 3: direct 6 candidate -> strictly blocked (never accepted, no turn forfeit)
        val r3Blocked = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "red", 1, 6, TurnSixRuleValidator.RollSource.RANDOM, null
        )
        assertFalse("Third consecutive six must never be accepted", r3Blocked.accepted)
        assertFalse("Custom rule rolls 1..5 instead of forfeiting turn", r3Blocked.shouldForfeitTurn)
        assertEquals(TurnSixRuleValidator.RejectionReason.THIRD_CONSECUTIVE_SIX_BLOCKED, r3Blocked.reason)
        assertEquals(-1, r3Blocked.finalValue)

        // Random generator after 6 -> 6 MUST only produce 1..5
        val nextRoll = validator.generateNextRandomRoll("red")
        assertTrue("Generated roll after two consecutive sixes must be in 1..5", nextRoll in 1..5)
        val r3Valid = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "red", 1, nextRoll, TurnSixRuleValidator.RollSource.RANDOM, null
        )
        assertTrue(r3Valid.accepted)
        assertEquals(nextRoll, r3Valid.finalValue)
        assertEquals("Rolling 1..5 must reset consecutive-six counter to 0", 0, r3Valid.sixCountAfterRoll)
    }

    @Test
    fun testThirdConsecutiveSixBlockedAcrossMixedRandomControllerAndAbility() {
        val turnId = validator.onTurnChanged("red", 1)

        // 1st six via RANDOM
        val r1 = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "red", 1, 6, TurnSixRuleValidator.RollSource.RANDOM, null
        )
        assertTrue(r1.accepted)

        // 2nd six via ABILITY long-press
        val r2 = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "red", 1, 6, TurnSixRuleValidator.RollSource.ABILITY, null
        )
        assertTrue(r2.accepted)
        assertEquals(2, validator.sixCountInCurrentTurn)

        // 3rd consecutive six via CONTROLLER must STILL be blocked
        val r3Controller = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "red", 1, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "ctrl_req_3"
        )
        assertFalse(r3Controller.accepted)
        assertEquals(TurnSixRuleValidator.RejectionReason.THIRD_CONSECUTIVE_SIX_BLOCKED, r3Controller.reason)

        // 3rd consecutive six via ABILITY must also be blocked
        val r3Ability = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "red", 1, 6, TurnSixRuleValidator.RollSource.ABILITY, null
        )
        assertFalse(r3Ability.accepted)
        assertEquals(TurnSixRuleValidator.RejectionReason.THIRD_CONSECUTIVE_SIX_BLOCKED, r3Ability.reason)
    }

    @Test
    fun testControllerOnlyThreeConsecutiveSixesBlocked() {
        val turnId = validator.onTurnChanged("blue", 4)

        val c1 = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "blue", 4, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "req_1"
        )
        assertTrue(c1.accepted)

        val c2 = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "blue", 4, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "req_2"
        )
        assertTrue(c2.accepted)

        val c3 = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "blue", 4, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "req_3"
        )
        assertFalse(c3.accepted)
        assertEquals(TurnSixRuleValidator.RejectionReason.THIRD_CONSECUTIVE_SIX_BLOCKED, c3.reason)
    }

    @Test
    fun testNonSixRollResetsConsecutiveCounterSoSixSixOneSixIsValid() {
        val turnRed = validator.onTurnChanged("red", 1)

        // 6 -> consecutive = 1
        assertTrue(
            validator.validateAndAcceptRoll(
                validator.beginRollEvent(), turnRed, "red", 1, 6, TurnSixRuleValidator.RollSource.RANDOM, null
            ).accepted
        )
        assertEquals(1, validator.getConsecutiveSixCount("red"))

        // 6 -> consecutive = 2
        assertTrue(
            validator.validateAndAcceptRoll(
                validator.beginRollEvent(), turnRed, "red", 1, 6, TurnSixRuleValidator.RollSource.RANDOM, null
            ).accepted
        )
        assertEquals(2, validator.getConsecutiveSixCount("red"))
        assertTrue(validator.isSixLimitReachedForTurn("red"))

        // 1 (e.g., capture or home completion granting bonus roll) -> resets consecutive counter to 0
        val rollOne = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnRed, "red", 1, 1, TurnSixRuleValidator.RollSource.RANDOM, null
        )
        assertTrue(rollOne.accepted)
        assertEquals(0, rollOne.sixCountAfterRoll)
        assertEquals(0, validator.getConsecutiveSixCount("red"))
        assertFalse(validator.isSixLimitReachedForTurn("red"))

        // Subsequent 6 -> VALID because counter was reset by 1!
        val rollSixAfterOne = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnRed, "red", 1, 6, TurnSixRuleValidator.RollSource.RANDOM, null
        )
        assertTrue("6 -> 6 -> 1 -> 6 must be valid", rollSixAfterOne.accepted)
        assertEquals(1, rollSixAfterOne.sixCountAfterRoll)

        // Turn rotates to green -> green starts independently at 0
        val turnGreen = validator.onTurnChanged("green", 2)
        assertEquals(0, validator.getConsecutiveSixCount("green"))
        val greenFirstSix = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnGreen, "green", 2, 6, TurnSixRuleValidator.RollSource.RANDOM, null
        )
        assertTrue(greenFirstSix.accepted)
        assertEquals(1, greenFirstSix.sixCountAfterRoll)
    }

    @Test
    fun testStaleAsyncControllerOrTurnCallbackCannotApplyToDifferentTurn() {
        val turnRed = validator.onTurnChanged("red", 1)
        val turnYellow = validator.onTurnChanged("yellow", 3)

        val staleByTurnId = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnRed, "red", 1, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "stale_req"
        )
        assertFalse(staleByTurnId.accepted)
        assertFalse(staleByTurnId.shouldForfeitTurn)
        assertEquals(TurnSixRuleValidator.RejectionReason.STALE_TURN, staleByTurnId.reason)
        assertEquals(0, validator.sixCountInCurrentTurn)

        val wrongPlayer = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnYellow, "red", 1, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "wrong_player_req"
        )
        assertFalse(wrongPlayer.accepted)
        assertEquals(TurnSixRuleValidator.RejectionReason.STALE_TURN, wrongPlayer.reason)
        assertEquals(0, validator.sixCountInCurrentTurn)
    }

    @Test
    fun testDuplicateRollEventAndDuplicateControllerRequestRejectedWithoutDoubleCounting() {
        val turnId = validator.onTurnChanged("yellow", 3)
        val eventId = validator.beginRollEvent()

        val first = validator.validateAndAcceptRoll(
            eventId, turnId, "yellow", 3, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "dup_ctrl_1"
        )
        assertTrue(first.accepted)
        assertEquals(1, validator.sixCountInCurrentTurn)

        val dupEvent = validator.validateAndAcceptRoll(
            eventId, turnId, "yellow", 3, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "other_req"
        )
        assertFalse(dupEvent.accepted)
        assertEquals(TurnSixRuleValidator.RejectionReason.DUPLICATE_EVENT, dupEvent.reason)
        assertEquals(1, validator.sixCountInCurrentTurn)

        val dupRequest = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnId, "yellow", 3, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "dup_ctrl_1"
        )
        assertFalse(dupRequest.accepted)
        assertEquals(TurnSixRuleValidator.RejectionReason.DUPLICATE_EVENT, dupRequest.reason)
        assertEquals(1, validator.sixCountInCurrentTurn)
    }

    @Test
    fun testGlobalLimitHelperSynchronizesAbilityWithRandomAndController() {
        val turnRed = validator.onTurnChanged("red", 1)
        assertFalse(validator.isSixLimitReachedForTurn("red"))

        assertTrue(
            validator.validateAndAcceptRoll(
                validator.beginRollEvent(), turnRed, "red", 1, 6, TurnSixRuleValidator.RollSource.RANDOM, null
            ).accepted
        )
        assertFalse(validator.isSixLimitReachedForTurn("red"))

        assertTrue(
            validator.validateAndAcceptRoll(
                validator.beginRollEvent(), turnRed, "red", 1, 6, TurnSixRuleValidator.RollSource.CONTROLLER, "ctrl_mix_2"
            ).accepted
        )
        assertTrue("Global limit helper must now report limit reached for red", validator.isSixLimitReachedForTurn("red"))

        val blocked = validator.validateAndAcceptRoll(
            validator.beginRollEvent(), turnRed, "red", 1, 6, TurnSixRuleValidator.RollSource.ABILITY, null
        )
        assertFalse(blocked.accepted)
        assertEquals(TurnSixRuleValidator.RejectionReason.THIRD_CONSECUTIVE_SIX_BLOCKED, blocked.reason)
        assertEquals(2, validator.sixCountInCurrentTurn)

        validator.onTurnChanged("green", 2)
        assertFalse(validator.isSixLimitReachedForTurn("green"))
        assertEquals(0, validator.sixCountInCurrentTurn)
    }
}

