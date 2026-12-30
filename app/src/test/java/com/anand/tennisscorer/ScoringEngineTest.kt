
package com.anand.tennisscorer

import org.junit.Assert.*
import org.junit.Test

class ScoringEngineTest {

    @Test
    fun traditionalScoringAndGameWin() {
        val engine = ScoringEngine(
            "Singles", "Traditional", 1,
            listOf("Player 1", "Player 2")
        )

        repeat(3) {
            engine.awardPoint(0)
        }

        assertEquals("40", engine.pointDisplay(0))

        engine.awardPoint(0)

        assertEquals(1, engine.games[0])
        assertEquals(0, engine.games[1])
        assertEquals(4, engine.pointsWon[0])
        assertEquals(1, engine.gamesWon[0])
    }

    @Test
    fun traditionalDeuceAdvantageAndGameWin() {
        val engine = ScoringEngine(
            "Singles", "Traditional", 1,
            listOf("Player 1", "Player 2")
        )

        repeat(3) {
            engine.awardPoint(0)
            engine.awardPoint(1)
        }

        assertEquals("40", engine.pointDisplay(0))
        assertEquals("40", engine.pointDisplay(1))

        engine.awardPoint(0)

        assertEquals("AD", engine.pointDisplay(0))

        engine.awardPoint(1)

        assertEquals("40", engine.pointDisplay(0))
        assertEquals("40", engine.pointDisplay(1))

        engine.awardPoint(0)
        engine.awardPoint(0)

        assertEquals(1, engine.games[0])
    }

    @Test
    fun noAdScoringWinsAtDeuce() {
        val engine = ScoringEngine(
            "Singles", "No-Ad", 1,
            listOf("Player 1", "Player 2")
        )

        repeat(3) {
            engine.awardPoint(0)
            engine.awardPoint(1)
        }

        engine.awardPoint(1)

        assertEquals(1, engine.games[1])
        assertEquals(0, engine.games[0])
    }

    @Test
    fun singlesServingAlternatesAfterEachGame() {
        val engine = ScoringEngine(
            "Singles", "Traditional", 1,
            listOf("Player 1", "Player 2")
        )

        engine.configureSinglesFirstServer(0)

        assertEquals(0, engine.currentServerIndex)

        repeat(4) {
            engine.awardPoint(0)
        }

        assertEquals(1, engine.currentServerIndex)
        assertEquals("Player 2", engine.currentServerName)
    }

    @Test
    fun doublesServingFollowsConfiguredOrder() {
        val engine = ScoringEngine(
            "Doubles", "Traditional", 1,
            listOf("A1", "A2", "B1", "B2")
        )

        engine.configureServiceOrder(listOf(0, 2, 1, 3))

        assertEquals(0, engine.currentServerIndex)

        repeat(4) {
            engine.awardPoint(0)
        }

        assertEquals(2, engine.currentServerIndex)

        repeat(4) {
            engine.awardPoint(0)
        }

        assertEquals(1, engine.currentServerIndex)
    }

    @Test
    fun undoRestoresPreviousScoreAndStatistics() {
        val engine = ScoringEngine(
            "Singles", "Traditional", 1,
            listOf("Player 1", "Player 2")
        )

        engine.awardPoint(0)
        engine.awardPoint(0)

        assertEquals(2, engine.pointsWon[0])

        engine.undoLastPoint()

        assertEquals(1, engine.pointsWon[0])
        assertEquals("15", engine.pointDisplay(0))
        assertTrue(engine.canUndo)
    }

    @Test
    fun tieBreakStartsAtSixAllAndAwardsSet() {
        val engine = ScoringEngine(
            "Singles", "Traditional", 1,
            listOf("Player 1", "Player 2")
        )

        engine.configureSinglesFirstServer(0)

        // Reach 6-6 in games.
        repeat(6) {
            repeat(4) {
                engine.awardPoint(0)
            }

            repeat(4) {
                engine.awardPoint(1)
            }
        }

        assertEquals(6, engine.games[0])
        assertEquals(6, engine.games[1])
        assertTrue(engine.isTieBreak)

        // Win tie-break 7-0.
        repeat(7) {
            engine.awardPoint(0)
        }

        assertEquals(1, engine.setsWon[0])
        assertEquals(1, engine.completedSets.size)
        assertEquals(7, engine.tieBreakPointsWon[0])
        assertTrue(engine.matchComplete)
        assertEquals(0, engine.winner)
    }

    @Test
    fun undoRestoresTieBreakPoint() {
        val engine = ScoringEngine(
            "Singles", "Traditional", 1,
            listOf("Player 1", "Player 2")
        )

        engine.configureSinglesFirstServer(0)

        repeat(6) {
            repeat(4) { engine.awardPoint(0) }
            repeat(4) { engine.awardPoint(1) }
        }

        assertTrue(engine.isTieBreak)

        engine.awardPoint(0)

        assertEquals(1, engine.tieBreakPoints[0])

        engine.undoLastPoint()

        assertEquals(0, engine.tieBreakPoints[0])
        assertEquals(0, engine.tieBreakPointsWon[0])
        assertTrue(engine.isTieBreak)
    }
}
