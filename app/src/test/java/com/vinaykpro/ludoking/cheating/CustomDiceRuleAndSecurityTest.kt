package com.vinaykpro.ludoking.cheating

import com.vinaykpro.ludoking.network.LudoMessageFramer
import com.vinaykpro.ludoking.network.PendingNumberStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Comprehensive pure JVM tests covering:
 * 1. Exact custom consecutive-six dice rule across all 8 required sequences.
 * 2. Statistical uniformity verification (1..5 after 6->6 and 1..6 normally).
 * 3. Multi-player isolation, game restart, and repeated-match stress testing.
 * 4. Security hardening verification (PendingNumberStore queue cap, invalid channel rejection,
 *    LudoMessageFramer oversized-frame protection, AndroidManifest exported activity flags).
 */
class CustomDiceRuleAndSecurityTest {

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

    // =========================================================================
    // PART 1: EXACT REQUIRED DICE SEQUENCES
    // =========================================================================

    @Test
    fun testSixSixThreeAndSixSixFiveAreValidAndResetCounter() {
        val turnRed = validator.onTurnChanged("red", 1)

        // 6 -> 6 -> 3
        assertTrue(acceptRoll(turnRed, "red", 1, 6).accepted)
        assertTrue(acceptRoll(turnRed, "red", 1, 6).accepted)
        assertEquals(2, validator.getConsecutiveSixCount("red"))

        val res3 = acceptRoll(turnRed, "red", 1, 3)
        assertTrue("6 -> 6 -> 3 must be valid", res3.accepted)
        assertEquals(3, res3.finalValue)
        assertEquals("Counter must reset to 0 after 3", 0, validator.getConsecutiveSixCount("red"))

        // 6 -> 6 -> 5
        assertTrue(acceptRoll(turnRed, "red", 1, 6).accepted)
        assertTrue(acceptRoll(turnRed, "red", 1, 6).accepted)
        assertEquals(2, validator.getConsecutiveSixCount("red"))

        val res5 = acceptRoll(turnRed, "red", 1, 5)
        assertTrue("6 -> 6 -> 5 must be valid", res5.accepted)
        assertEquals(5, res5.finalValue)
        assertEquals("Counter must reset to 0 after 5", 0, validator.getConsecutiveSixCount("red"))
    }

    @Test
    fun testSixTwoSixAndFourSixSixAndSixSixOneSixAreAllValid() {
        val turnBlue = validator.onTurnChanged("blue", 4)

        // 6 -> 2 -> 6
        assertTrue(acceptRoll(turnBlue, "blue", 4, 6).accepted)
        assertEquals(1, validator.getConsecutiveSixCount("blue"))
        assertTrue(acceptRoll(turnBlue, "blue", 4, 2).accepted)
        assertEquals(0, validator.getConsecutiveSixCount("blue"))
        val afterTwo = acceptRoll(turnBlue, "blue", 4, 6)
        assertTrue("6 -> 2 -> 6 must be valid", afterTwo.accepted)
        assertEquals(1, validator.getConsecutiveSixCount("blue"))

        // Reset via 4 -> 6 -> 6
        assertTrue(acceptRoll(turnBlue, "blue", 4, 4).accepted)
        assertEquals(0, validator.getConsecutiveSixCount("blue"))
        assertTrue(acceptRoll(turnBlue, "blue", 4, 6).accepted)
        val secondSix = acceptRoll(turnBlue, "blue", 4, 6)
        assertTrue("4 -> 6 -> 6 must be valid", secondSix.accepted)
        assertEquals(2, validator.getConsecutiveSixCount("blue"))

        // 6 -> 6 -> 1 -> 6
        val rollOne = acceptRoll(turnBlue, "blue", 4, 1)
        assertTrue("6 -> 6 -> 1 must be valid", rollOne.accepted)
        assertEquals(0, validator.getConsecutiveSixCount("blue"))
        val sixAfterOne = acceptRoll(turnBlue, "blue", 4, 6)
        assertTrue("6 -> 6 -> 1 -> 6 must be valid", sixAfterOne.accepted)
        assertEquals(1, validator.getConsecutiveSixCount("blue"))
    }

    @Test
    fun testSixSixSixIsStrictlyImpossible() {
        val turnYellow = validator.onTurnChanged("yellow", 3)

        assertTrue(acceptRoll(turnYellow, "yellow", 3, 6).accepted)
        assertTrue(acceptRoll(turnYellow, "yellow", 3, 6).accepted)

        // Even with a pathological RNG returning bound-1 every time, bound MUST be 5 so max is 5
        validator.setRandomSource { bound -> bound - 1 }
        val maxThirdRoll = validator.generateNextRandomRoll("yellow")
        assertEquals("Max generated roll after 6->6 must be 5, never 6", 5, maxThirdRoll)

        // Direct validation of 6 from every source must be rejected
        for (source in TurnSixRuleValidator.RollSource.values()) {
            val res = validator.validateAndAcceptRoll(
                validator.beginRollEvent(), turnYellow, "yellow", 3, 6, source, null
            )
            assertFalse("6 -> 6 -> 6 must be impossible for source=$source", res.accepted)
            assertEquals(TurnSixRuleValidator.RejectionReason.THIRD_CONSECUTIVE_SIX_BLOCKED, res.reason)
        }
    }

    @Test
    fun testPlayerCountersRemainStrictlySeparate() {
        // Player A (red) rolls 6, 6
        val turnA = validator.onTurnChanged("red", 1)
        assertTrue(acceptRoll(turnA, "red", 1, 6).accepted)
        assertTrue(acceptRoll(turnA, "red", 1, 6).accepted)
        assertEquals(2, validator.getConsecutiveSixCount("red"))
        assertEquals("Player B counter must remain 0 while Player A has 2", 0, validator.getConsecutiveSixCount("green"))

        // Switch to Player B (green) -> Player B can roll 6, 6 unaffected by Player A
        val turnB = validator.onTurnChanged("green", 2)
        assertEquals(0, validator.getConsecutiveSixCount("green"))
        assertFalse(validator.isSixLimitReachedForTurn("green"))

        assertTrue(acceptRoll(turnB, "green", 2, 6).accepted)
        assertTrue(acceptRoll(turnB, "green", 2, 6).accepted)
        assertEquals(2, validator.getConsecutiveSixCount("green"))

        // Switch back to Player A (red) -> Player A's new turn resets red's counter to 0
        val turnA2 = validator.onTurnChanged("red", 1)
        assertEquals(0, validator.getConsecutiveSixCount("red"))
        assertTrue(acceptRoll(turnA2, "red", 1, 6).accepted)
        assertEquals(1, validator.getConsecutiveSixCount("red"))
    }

    @Test
    fun testStatisticalUniformityAfterTwoConsecutiveSixes() {
        val turnRed = validator.onTurnChanged("red", 1)
        assertTrue(acceptRoll(turnRed, "red", 1, 6).accepted)
        assertTrue(acceptRoll(turnRed, "red", 1, 6).accepted)
        assertEquals(2, validator.getConsecutiveSixCount("red"))

        val totalTrials = 20_000
        val counts = IntArray(7) // indices 1..6
        for (i in 0 until totalTrials) {
            val roll = validator.generateNextRandomRoll("red")
            assertTrue("Roll after 6->6 must always be in 1..5, got $roll", roll in 1..5)
            counts[roll]++
        }

        assertEquals("Six must NEVER occur after two consecutive sixes", 0, counts[6])
        // Expected frequency per value 1..5 is 20% (4,000 +/- generous statistical margin [3,500..4,500])
        for (face in 1..5) {
            assertTrue(
                "Face $face frequency ${counts[face]} out of $totalTrials is not uniformly distributed",
                counts[face] in 3500..4500
            )
        }
    }

    @Test
    fun testStatisticalUniformityForNormalRolls() {
        validator.onTurnChanged("red", 1)
        val totalTrials = 18_000
        val counts = IntArray(7)
        for (i in 0 until totalTrials) {
            val roll = validator.generateNextRandomRoll("red")
            assertTrue("Normal roll must be in 1..6, got $roll", roll in 1..6)
            counts[roll]++
        }
        // Expected frequency per value 1..6 is 16.67% (3,000 +/- margin [2,600..3,400])
        for (face in 1..6) {
            assertTrue(
                "Normal roll face $face frequency ${counts[face]} out of $totalTrials is not uniform",
                counts[face] in 2600..3400
            )
        }
    }

    @Test
    fun testMultiGameSimulationAcross2And4PlayersNeverProducesThreeConsecutiveSixes() {
        val colorSets = listOf(
            listOf("red" to 1, "yellow" to 3),
            listOf("red" to 1, "green" to 2, "yellow" to 3, "blue" to 4)
        )

        for (players in colorSets) {
            repeat(5) { // 5 repeated matches / restarts
                validator.resetMatch()
                var turnIdx = 0
                repeat(500) {
                    val (color, channel) = players[turnIdx % players.size]
                    val turnId = validator.onTurnChanged(color, channel)
                    var consecutiveSixesObserved = 0
                    var rolling = true
                    var rollsThisTurn = 0
                    while (rolling && rollsThisTurn < 10) {
                        val nextVal = validator.generateNextRandomRoll(color)
                        val res = acceptRoll(turnId, color, channel, nextVal)
                        assertTrue("Generated roll $nextVal must always be accepted", res.accepted)
                        rollsThisTurn++
                        if (res.finalValue == 6) {
                            consecutiveSixesObserved++
                            assertTrue(
                                "Observed 3 consecutive sixes for $color!",
                                consecutiveSixesObserved <= 2
                            )
                        } else {
                            consecutiveSixesObserved = 0
                            rolling = false
                        }
                    }
                    turnIdx++
                }
            }
        }
    }

    // =========================================================================
    // PART 2: SECURITY HARDENING POC VERIFICATION TESTS
    // =========================================================================

    @Test
    fun testPendingNumberStoreQueueCapPreventsUnboundedMemoryGrowth() {
        val store = PendingNumberStore()

        // Fill channel 1 up to MAX_PENDING_PER_CHANNEL (32)
        for (i in 1..PendingNumberStore.MAX_PENDING_PER_CHANNEL) {
            val cmd = PendingNumberStore.PendingCommand("req_cap_$i", "B1", 1, (i % 6) + 1, "client_1", i.toLong())
            assertTrue("Command $i within cap must be accepted", store.enqueue(cmd))
        }
        assertTrue(store.isChannelFull(1))
        assertEquals(PendingNumberStore.MAX_PENDING_PER_CHANNEL, store.totalPendingCount)

        // 33rd command must be rejected to prevent memory exhaustion DoS
        val overflow = PendingNumberStore.PendingCommand("req_overflow", "B1", 1, 5, "client_1", 999L)
        assertFalse("Command beyond per-channel cap must be rejected", store.enqueue(overflow))
        assertEquals(PendingNumberStore.MAX_PENDING_PER_CHANNEL, store.totalPendingCount)

        // Polling one item frees capacity cleanly
        val polled = store.pollForChannel(1)
        assertNotNull(polled)
        assertFalse(store.isChannelFull(1))
        assertTrue("New command must succeed after draining a slot", store.enqueue(overflow))

        // Out-of-range channels must be rejected
        assertFalse(
            store.enqueue(PendingNumberStore.PendingCommand("bad_ch_0", "B0", 0, 3, "client_1", 1000L))
        )
        assertFalse(
            store.enqueue(PendingNumberStore.PendingCommand("bad_ch_5", "B5", 5, 3, "client_1", 1001L))
        )
    }

    @Test
    fun testFramerRejectsOversizedLanPayloadWithoutCrash() {
        val framer = LudoMessageFramer(128)
        val giantFrame = "X".repeat(256) + "\n"
        val dropped = framer.feedChunk(giantFrame)
        assertTrue("Oversized payload must be dropped", dropped.isEmpty())

        val valid = framer.feedChunk("{\"type\":\"PING\"}\n")
        assertEquals(1, valid.size)
        assertEquals("{\"type\":\"PING\"}", valid[0])
    }

    @Test
    fun testManifestInternalActivitiesAreNotExported() {
        val manifestFile = File("src/main/AndroidManifest.xml").let { f ->
            if (f.exists()) f else File("app/src/main/AndroidManifest.xml")
        }
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())
        val xml = manifestFile.readText()

        val homeBlock = Regex("<activity[^>]*HomeActivity[^>]*>", RegexOption.DOT_MATCHES_ALL).find(xml)?.value
        val mainBlock = Regex("<activity[^>]*MainActivity[^>]*>", RegexOption.DOT_MATCHES_ALL).find(xml)?.value
        val splashBlock = Regex("<activity[^>]*SplashActivity[^>]*>", RegexOption.DOT_MATCHES_ALL).find(xml)?.value

        assertNotNull("HomeActivity declaration missing", homeBlock)
        assertNotNull("MainActivity declaration missing", mainBlock)
        assertNotNull("SplashActivity declaration missing", splashBlock)

        assertTrue("HomeActivity must not be exported", homeBlock!!.contains("android:exported=\"false\""))
        assertTrue("MainActivity must not be exported", mainBlock!!.contains("android:exported=\"false\""))
        assertTrue("SplashActivity launcher must remain exported", splashBlock!!.contains("android:exported=\"true\""))
    }

    private fun acceptRoll(
        turnId: Long,
        color: String,
        channel: Int,
        value: Int
    ): TurnSixRuleValidator.ValidationResult {
        return validator.validateAndAcceptRoll(
            validator.beginRollEvent(),
            turnId,
            color,
            channel,
            value,
            TurnSixRuleValidator.RollSource.RANDOM,
            null
        )
    }
}
