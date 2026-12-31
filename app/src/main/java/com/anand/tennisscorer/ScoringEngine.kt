package com.anand.tennisscorer

import org.json.JSONArray
import org.json.JSONObject

data class SetResult(
    val teamAGames: Int,
    val teamBGames: Int
)

class ScoringEngine(
    val matchType: String,
    val scoringFormat: String,
    val maximumSets: Int,
    playerNames: List<String>,
    teamNames: List<String>? = null,
    val maximumGames: Int = 6
) {

    var playerNames: List<String> = playerNames.toList()
        private set

    private var teamNames: List<String>? = teamNames?.toList()

    var games = mutableListOf(0, 0)
        private set

    var setsWon = mutableListOf(0, 0)
        private set

    var points = mutableListOf(0, 0)
        private set

    var tieBreakPoints = mutableListOf(0, 0)
        private set

    var isTieBreak = false
        private set

    var completedSets = mutableListOf<SetResult>()
        private set

    var matchComplete = false
        private set

    var winner: Int? = null
        private set

    // Service order:
    // Singles:
    // 0 = Player 1
    // 1 = Player 2
    //
    // Doubles:
    // 0 = Team A Player 1
    // 1 = Team A Player 2
    // 2 = Team B Player 1
    // 3 = Team B Player 2

    var serviceOrder: List<Int>? = null
        private set

    private var serviceGameIndex = 0
    private var gamePointCount = 0

    // Statistics

    private var recordedPointsWon = mutableListOf(0, 0)
    private var recordedGamesWon = mutableListOf(0, 0)
    private var recordedTieBreakPointsWon = mutableListOf(0, 0)

    val pointsWon: List<Int>
        get() = recordedPointsWon.toList()

    val gamesWon: List<Int>
        get() = recordedGamesWon.toList()

    val tieBreakPointsWon: List<Int>
        get() = recordedTieBreakPointsWon.toList()

    // Undo snapshot

    private data class Snapshot(
        val games: List<Int>,
        val setsWon: List<Int>,
        val points: List<Int>,
        val tieBreakPoints: List<Int>,
        val isTieBreak: Boolean,
        val completedSets: List<SetResult>,
        val matchComplete: Boolean,
        val winner: Int?,
        val serviceGameIndex: Int,
        val gamePointCount: Int,
        val pointsWon: List<Int>,
        val gamesWon: List<Int>,
        val tieBreakPointsWon: List<Int>
    )

    private val history = mutableListOf<Snapshot>()
    private val redoHistory = mutableListOf<Snapshot>()

    // MARK: Service Setup

    fun configureServiceOrder(order: List<Int>) {

        if (
            matchType != "Doubles" ||
            order.size != 4 ||
            order.toSet() != setOf(0, 1, 2, 3)
        ) {
            return
        }

        serviceOrder = order.toList()
        serviceGameIndex = 0
        gamePointCount = 0
        history.clear()
    }

    fun configureSinglesFirstServer(playerIndex: Int) {

        if (
            matchType != "Singles" ||
            playerIndex !in 0..1
        ) {
            return
        }

        serviceOrder = listOf(
            playerIndex,
            1 - playerIndex
        )

        serviceGameIndex = 0
        gamePointCount = 0
        history.clear()
    }

    // MARK: Current Server

    val currentServerIndex: Int?
        get() {

            val order = serviceOrder ?: return null

            if (
                !(
                        (matchType == "Singles" && order.size == 2) ||
                                (matchType == "Doubles" && order.size == 4)
                        )
            ) {
                return null
            }

            if (isTieBreak) {

                val totalPoints =
                    tieBreakPoints[0] + tieBreakPoints[1]

                val position =
                    if (totalPoints == 0) {
                        0
                    } else {
                        1 + ((totalPoints - 1) / 2)
                    }

                return order[
                    (serviceGameIndex + position) % order.size
                ]
            }

            return order[serviceGameIndex % order.size]
        }

    val currentServerName: String?
        get() {
            val index = currentServerIndex ?: return null
            return playerNames.getOrNull(index)
        }

    // First serve of every game is from the deuce court.

    val currentServingSide: String
        get() {

            val pointsPlayed =
                if (isTieBreak) {
                    tieBreakPoints[0] + tieBreakPoints[1]
                } else {
                    gamePointCount
                }

            return if (pointsPlayed % 2 == 0) {
                "Deuce Court (Right)"
            } else {
                "Ad Court (Left)"
            }
        }

    // MARK: Award Point

    fun awardPoint(player: Int) {

        if (player !in 0..1 || matchComplete) {
            return
        }

        saveSnapshot()

        if (!isTieBreak) {
            gamePointCount++
        }

        recordedPointsWon[player]++

        if (isTieBreak) {
            awardTieBreakPoint(player)
        } else {
            awardRegularPoint(player)
        }
    }

    // MARK: Regular Scoring

    private fun awardRegularPoint(player: Int) {

        val opponent = 1 - player

        if (scoringFormat == "No-Ad") {

            if (points[0] == 3 && points[1] == 3) {
                winGame(player)
                return
            }

            if (points[player] == 3) {
                winGame(player)
                return
            }

            points[player]++
            return
        }

        if (points[player] == 3) {

            if (points[opponent] < 3) {

                winGame(player)

            } else if (points[opponent] == 3) {

                points[player] = 4

            } else {

                points[opponent] = 3
            }

        } else if (points[player] == 4) {

            winGame(player)

        } else if (points[opponent] == 4) {

            points[opponent] = 3

        } else {

            points[player]++
        }
    }

    // MARK: Tie-Break Scoring

    private fun awardTieBreakPoint(player: Int) {

        tieBreakPoints[player]++

        recordedTieBreakPointsWon[player]++

        val opponent = 1 - player

        if (
            tieBreakPoints[player] >= 7 &&
            tieBreakPoints[player] - tieBreakPoints[opponent] >= 2
        ) {

            games[player]++

            incrementGamesWon(player)

            completeSet(player)
        }
    }

    // MARK: Win Game

    private fun winGame(player: Int) {

        games[player]++

        incrementGamesWon(player)

        points = mutableListOf(0, 0)

        gamePointCount = 0

        // Advance server after every completed game.

        serviceGameIndex++

        if (
            games[player] >= maximumGames &&
            games[player] - games[1 - player] >= 2
        ) {

            completeSet(player)

        } else if (
            games[0] == maximumGames &&
            games[1] == maximumGames
        ) {

            isTieBreak = true
            tieBreakPoints = mutableListOf(0, 0)
        }
    }

    private fun incrementGamesWon(player: Int) {
        recordedGamesWon[player]++
    }

    // MARK: Complete Set

    private fun completeSet(player: Int) {

        // Tie-break game also advances service rotation.

        if (isTieBreak) {
            serviceGameIndex++
        }

        completedSets.add(
            SetResult(
                teamAGames = games[0],
                teamBGames = games[1]
            )
        )

        setsWon[player]++

        games = mutableListOf(0, 0)
        points = mutableListOf(0, 0)
        tieBreakPoints = mutableListOf(0, 0)

        isTieBreak = false

        val requiredSets = (maximumSets / 2) + 1

        if (setsWon[player] >= requiredSets) {

            matchComplete = true
            winner = player
        }
    }

    // MARK: Undo

    private fun saveSnapshot() {

        redoHistory.clear()
        history.add(
            Snapshot(
                games = games.toList(),
                setsWon = setsWon.toList(),
                points = points.toList(),
                tieBreakPoints = tieBreakPoints.toList(),
                isTieBreak = isTieBreak,
                completedSets = completedSets.toList(),
                matchComplete = matchComplete,
                winner = winner,
                serviceGameIndex = serviceGameIndex,
                gamePointCount = gamePointCount,
                pointsWon = recordedPointsWon.toList(),
                gamesWon = recordedGamesWon.toList(),
                tieBreakPointsWon = recordedTieBreakPointsWon.toList()
            )
        )
    }

    fun undoLastPoint() {
        if (history.isEmpty()) return
        redoHistory.add(currentSnapshot())
        restoreSnapshot(history.removeAt(history.lastIndex))
    }

    fun redoLastPoint() {
        if (redoHistory.isEmpty()) return
        history.add(currentSnapshot())
        restoreSnapshot(redoHistory.removeAt(redoHistory.lastIndex))
    }

    private fun currentSnapshot(): Snapshot = Snapshot(
        games = games.toList(), setsWon = setsWon.toList(), points = points.toList(),
        tieBreakPoints = tieBreakPoints.toList(), isTieBreak = isTieBreak,
        completedSets = completedSets.toList(), matchComplete = matchComplete, winner = winner,
        serviceGameIndex = serviceGameIndex, gamePointCount = gamePointCount,
        pointsWon = recordedPointsWon.toList(), gamesWon = recordedGamesWon.toList(),
        tieBreakPointsWon = recordedTieBreakPointsWon.toList()
    )

    private fun restoreSnapshot(previous: Snapshot) {
        games = previous.games.toMutableList()
        setsWon = previous.setsWon.toMutableList()
        points = previous.points.toMutableList()
        tieBreakPoints = previous.tieBreakPoints.toMutableList()
        isTieBreak = previous.isTieBreak
        completedSets = previous.completedSets.toMutableList()
        matchComplete = previous.matchComplete
        winner = previous.winner
        serviceGameIndex = previous.serviceGameIndex
        gamePointCount = previous.gamePointCount
        recordedPointsWon = previous.pointsWon.toMutableList()
        recordedGamesWon = previous.gamesWon.toMutableList()
        recordedTieBreakPointsWon = previous.tieBreakPointsWon.toMutableList()
    }

    val canUndo: Boolean get() = history.isNotEmpty()
    val canRedo: Boolean get() = redoHistory.isNotEmpty()

    /** Swaps court sides while keeping each team's score and statistics attached to it. */
    fun swapSides() {
        fun swapped(values: List<Int>) = listOf(values[1], values[0])
        games = swapped(games).toMutableList()
        setsWon = swapped(setsWon).toMutableList()
        points = swapped(points).toMutableList()
        tieBreakPoints = swapped(tieBreakPoints).toMutableList()
        recordedPointsWon = swapped(recordedPointsWon).toMutableList()
        recordedGamesWon = swapped(recordedGamesWon).toMutableList()
        recordedTieBreakPointsWon = swapped(recordedTieBreakPointsWon).toMutableList()
        completedSets = completedSets.map { SetResult(it.teamBGames, it.teamAGames) }.toMutableList()
        winner = winner?.let { 1 - it }

        if (matchType == "Doubles" && playerNames.size >= 4) {
            playerNames = playerNames.subList(2, 4) + playerNames.subList(0, 2)
        } else if (playerNames.size >= 2) {
            playerNames = listOf(playerNames[1], playerNames[0])
        }
        teamNames = teamNames?.let { if (it.size >= 2) listOf(it[1], it[0]) else it }
        serviceOrder = serviceOrder?.map { index ->
            if (matchType == "Doubles") when (index) { 0 -> 2; 1 -> 3; 2 -> 0; else -> 1 }
            else 1 - index
        }

        fun transform(s: Snapshot) = s.copy(
            games = swapped(s.games), setsWon = swapped(s.setsWon), points = swapped(s.points),
            tieBreakPoints = swapped(s.tieBreakPoints),
            completedSets = s.completedSets.map { SetResult(it.teamBGames, it.teamAGames) },
            winner = s.winner?.let { 1 - it }, pointsWon = swapped(s.pointsWon),
            gamesWon = swapped(s.gamesWon), tieBreakPointsWon = swapped(s.tieBreakPointsWon)
        )
        for (i in history.indices) history[i] = transform(history[i])
        for (i in redoHistory.indices) redoHistory[i] = transform(redoHistory[i])
    }

    // MARK: Point Display

    fun pointDisplay(player: Int): String {

        if (player !in 0..1) {
            return "-"
        }

        if (isTieBreak) {
            return tieBreakPoints[player].toString()
        }

        if (scoringFormat == "Traditional") {

            if (points[0] == 3 && points[1] == 3) {
                return "40"
            }

            if (points[player] == 4) {
                return "AD"
            }
        }

        val values = listOf("0", "15", "30", "40")

        return values[points[player]]
    }

    // MARK: Score Display

    val gameDisplay: String
        get() =
            if (isTieBreak) {
                "Tie-Break"
            } else {
                "${games[0]} - ${games[1]}"
            }

    val setDisplay: String
        get() = "${setsWon[0]} - ${setsWon[1]}"

    // MARK: Team Names

    fun displayTeamName(team: Int): String {

        if (team !in 0..1) {
            return "Unknown Team"
        }

        val fallback =
            if (team == 0) "Team A" else "Team B"

        val name = teamNames?.getOrNull(team)
            ?.trim()

        return if (name.isNullOrEmpty()) {
            fallback
        } else {
            name
        }
    }

    // MARK: Match Winner

    val matchWinnerName: String?
        get() {

            val winningTeam = winner ?: return null

            if (matchType == "Doubles") {
                return playerNames.getOrNull(winningTeam) ?: displayTeamName(winningTeam)
            }

            if (playerNames.getOrNull(winningTeam) == null) {
                return null
            }

            return displayTeamName(winningTeam)
        }

    // ---------------------------------------------------------
    // PERSISTENCE: save and restore the complete scoring state,
    // including the undo snapshots and doubles service rotation.
    // ---------------------------------------------------------

    fun exportState(): String {
        val root = JSONObject()
        root.put("maximumGames", maximumGames)
        root.put("games", intArrayJson(games))
        root.put("setsWon", intArrayJson(setsWon))
        root.put("points", intArrayJson(points))
        root.put("tieBreakPoints", intArrayJson(tieBreakPoints))
        root.put("isTieBreak", isTieBreak)
        root.put("completedSets", setsJson(completedSets))
        root.put("matchComplete", matchComplete)
        root.put("winner", winner ?: JSONObject.NULL)
        root.put("serviceOrder", serviceOrder?.let { intArrayJson(it) } ?: JSONObject.NULL)
        root.put("serviceGameIndex", serviceGameIndex)
        root.put("gamePointCount", gamePointCount)
        root.put("pointsWon", intArrayJson(recordedPointsWon))
        root.put("gamesWon", intArrayJson(recordedGamesWon))
        root.put("tieBreakPointsWon", intArrayJson(recordedTieBreakPointsWon))

        val undoArray = JSONArray()
        history.forEach { undoArray.put(snapshotToJson(it)) }
        root.put("undoHistory", undoArray)
        val redoArray = JSONArray()
        redoHistory.forEach { redoArray.put(snapshotToJson(it)) }
        root.put("redoHistory", redoArray)
        return root.toString()
    }

    fun restoreState(serialized: String) {
        val root = JSONObject(serialized)
        games = jsonIntList(root.getJSONArray("games")).toMutableList()
        setsWon = jsonIntList(root.getJSONArray("setsWon")).toMutableList()
        points = jsonIntList(root.getJSONArray("points")).toMutableList()
        tieBreakPoints = jsonIntList(root.getJSONArray("tieBreakPoints")).toMutableList()
        isTieBreak = root.optBoolean("isTieBreak", false)
        completedSets = jsonSets(root.optJSONArray("completedSets")).toMutableList()
        matchComplete = root.optBoolean("matchComplete", false)
        winner = if (root.isNull("winner")) null else root.optInt("winner")
        serviceOrder = if (root.isNull("serviceOrder")) null
        else jsonIntList(root.getJSONArray("serviceOrder"))
        serviceGameIndex = root.optInt("serviceGameIndex", 0)
        gamePointCount = root.optInt("gamePointCount", 0)
        recordedPointsWon = jsonIntList(root.getJSONArray("pointsWon")).toMutableList()
        recordedGamesWon = jsonIntList(root.getJSONArray("gamesWon")).toMutableList()
        recordedTieBreakPointsWon =
            jsonIntList(root.getJSONArray("tieBreakPointsWon")).toMutableList()

        history.clear()
        val undoArray = root.optJSONArray("undoHistory") ?: JSONArray()
        for (index in 0 until undoArray.length()) {
            history.add(jsonToSnapshot(undoArray.getJSONObject(index)))
        }
        redoHistory.clear()
        val redoArray = root.optJSONArray("redoHistory") ?: JSONArray()
        for (index in 0 until redoArray.length()) {
            redoHistory.add(jsonToSnapshot(redoArray.getJSONObject(index)))
        }
    }

    private fun snapshotToJson(snapshot: Snapshot): JSONObject {
        val json = JSONObject()
        json.put("games", intArrayJson(snapshot.games))
        json.put("setsWon", intArrayJson(snapshot.setsWon))
        json.put("points", intArrayJson(snapshot.points))
        json.put("tieBreakPoints", intArrayJson(snapshot.tieBreakPoints))
        json.put("isTieBreak", snapshot.isTieBreak)
        json.put("completedSets", setsJson(snapshot.completedSets))
        json.put("matchComplete", snapshot.matchComplete)
        json.put("winner", snapshot.winner ?: JSONObject.NULL)
        json.put("serviceGameIndex", snapshot.serviceGameIndex)
        json.put("gamePointCount", snapshot.gamePointCount)
        json.put("pointsWon", intArrayJson(snapshot.pointsWon))
        json.put("gamesWon", intArrayJson(snapshot.gamesWon))
        json.put("tieBreakPointsWon", intArrayJson(snapshot.tieBreakPointsWon))
        return json
    }

    private fun jsonToSnapshot(json: JSONObject): Snapshot {
        return Snapshot(
            games = jsonIntList(json.getJSONArray("games")),
            setsWon = jsonIntList(json.getJSONArray("setsWon")),
            points = jsonIntList(json.getJSONArray("points")),
            tieBreakPoints = jsonIntList(json.getJSONArray("tieBreakPoints")),
            isTieBreak = json.optBoolean("isTieBreak", false),
            completedSets = jsonSets(json.optJSONArray("completedSets")),
            matchComplete = json.optBoolean("matchComplete", false),
            winner = if (json.isNull("winner")) null else json.optInt("winner"),
            serviceGameIndex = json.optInt("serviceGameIndex", 0),
            gamePointCount = json.optInt("gamePointCount", 0),
            pointsWon = jsonIntList(json.getJSONArray("pointsWon")),
            gamesWon = jsonIntList(json.getJSONArray("gamesWon")),
            tieBreakPointsWon = jsonIntList(json.getJSONArray("tieBreakPointsWon"))
        )
    }

    private fun intArrayJson(values: List<Int>): JSONArray {
        val array = JSONArray()
        values.forEach { array.put(it) }
        return array
    }

    private fun jsonIntList(array: JSONArray): List<Int> {
        return (0 until array.length()).map { array.getInt(it) }
    }

    private fun setsJson(values: List<SetResult>): JSONArray {
        val array = JSONArray()
        values.forEach {
            array.put(
                JSONObject()
                    .put("teamAGames", it.teamAGames)
                    .put("teamBGames", it.teamBGames)
            )
        }
        return array
    }

    private fun jsonSets(array: JSONArray?): List<SetResult> {
        if (array == null) return emptyList()
        return (0 until array.length()).map {
            val item = array.getJSONObject(it)
            SetResult(
                teamAGames = item.getInt("teamAGames"),
                teamBGames = item.getInt("teamBGames")
            )
        }
    }

}