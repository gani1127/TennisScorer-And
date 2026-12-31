
package com.anand.tennisscorer

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.text.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anand.tennisscorer.ui.theme.TennisScorerTheme
import org.json.JSONArray
import org.json.JSONObject

private val TennisGreen = Color(0xFF188A45)

class MainActivity : ComponentActivity() {
    /** Receives decoded Bluetooth remote click counts while the live match is open. */
    var remoteActionHandler: ((Int) -> Unit)? = null

    private val remoteHandler = Handler(Looper.getMainLooper())
    private var remoteClickCount = 0
    private var finishRemoteClicks: Runnable? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val isVolumeKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (isVolumeKey && remoteActionHandler != null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                remoteClickCount++
                finishRemoteClicks?.let { remoteHandler.removeCallbacks(it) }
                val finish = Runnable {
                    val count = remoteClickCount
                    remoteClickCount = 0
                    finishRemoteClicks = null
                    if (count in 1..4) remoteActionHandler?.invoke(count)
                }
                finishRemoteClicks = finish
                remoteHandler.postDelayed(finish, 450L)
            }
            // Consume both key-down and key-up so the phone volume is not changed.
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        finishRemoteClicks?.let { remoteHandler.removeCallbacks(it) }
        finishRemoteClicks = null
        remoteActionHandler = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            TennisScorerTheme {
                TennisScorerApp()
            }
        }
    }
}

@Composable
fun TennisScorerApp() {

    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences("tennis_scorer_storage", Context.MODE_PRIVATE)
    }

    var currentScreen by remember { mutableStateOf("home") }
    var activeMatchId by remember { mutableStateOf("") }
    var historyRefresh by remember { mutableIntStateOf(0) }
    var activeMatchesRefresh by remember { mutableIntStateOf(0) }
    var pendingReplacementId by remember { mutableStateOf<String?>(null) }
    var showSamePlayerError by remember { mutableStateOf(false) }
    var pendingPdfBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pendingCsvText by remember { mutableStateOf<String?>(null) }
    var pendingTransferJson by remember { mutableStateOf<String?>(null) }

    val createPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri: Uri? ->
        val bytes = pendingPdfBytes
        if (uri != null && bytes != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    output.write(bytes)
                }
            } catch (error: Exception) {
                android.widget.Toast.makeText(
                    context,
                    "Could not save PDF: ${error.localizedMessage}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
        pendingPdfBytes = null
    }

    val createCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri: Uri? ->
        val csv = pendingCsvText
        if (uri != null && csv != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    output.write(csv.toByteArray(Charsets.UTF_8))
                }
                android.widget.Toast.makeText(
                    context, "Match history CSV exported", android.widget.Toast.LENGTH_SHORT
                ).show()
            } catch (error: Exception) {
                android.widget.Toast.makeText(
                    context, "Could not save CSV: ${error.localizedMessage}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
        pendingCsvText = null
    }

    val createTransferLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        val json = pendingTransferJson
        if (uri != null && json != null) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    output.write(json.toByteArray(Charsets.UTF_8))
                }
                android.widget.Toast.makeText(
                    context, "Unfinished match exported", android.widget.Toast.LENGTH_SHORT
                ).show()
            } catch (error: Exception) {
                android.widget.Toast.makeText(
                    context, "Could not export match: ${error.localizedMessage}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
        pendingTransferJson = null
    }

    val importTransferLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val jsonText = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: throw IllegalArgumentException("Unable to read selected file")
                val imported = parseTransferredMatch(jsonText)
                val active = readActiveMatches(preferences)
                if (active.any { it.optString("id") == imported.optString("id") }) {
                    throw IllegalArgumentException("This match is already on this device")
                }
                active.add(0, imported)
                writeActiveMatches(preferences, active)
                activeMatchesRefresh++
                android.widget.Toast.makeText(
                    context, "Match imported. You can continue it from this device.",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            } catch (error: Exception) {
                android.widget.Toast.makeText(
                    context, "Could not import match: ${error.localizedMessage}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    var matchType by remember { mutableStateOf("Singles") }
    var scoringFormat by remember { mutableStateOf("Traditional") }
    var sets by remember { mutableIntStateOf(1) }
    var gamesPerSet by remember { mutableIntStateOf(6) }
    var matchName by remember { mutableStateOf("") }
    // Color belongs to the team identity, not the court position.
    var leftSideColor by remember { mutableStateOf("blue") }

    var player1 by remember { mutableStateOf("") }
    var player2 by remember { mutableStateOf("") }
    var player3 by remember { mutableStateOf("") }
    var player4 by remember { mutableStateOf("") }

    var team1Name by remember { mutableStateOf("Team A") }
    var team2Name by remember { mutableStateOf("Team B") }

    var firstServerIndex by remember { mutableIntStateOf(0) }

    var scoringEngine by remember {
        mutableStateOf<ScoringEngine?>(null)
    }

    var scoreRefresh by remember {
        mutableIntStateOf(0)
    }

    fun saveCurrentMatch(engine: ScoringEngine) {
        val names = if (matchType == "Singles") {
            listOf(player1.trim(), player2.trim())
        } else {
            listOf(player1.trim(), player2.trim(), player3.trim(), player4.trim())
        }
        val payload = JSONObject()
            .put("id", activeMatchId)
            .put("matchType", matchType)
            .put("scoringFormat", scoringFormat)
            .put("maximumSets", sets)
            .put("gamesPerSet", gamesPerSet)
            .put("matchName", matchName.trim())
            .put("leftSideColor", leftSideColor)
            .put("playerNames", JSONArray(names))
            .put("teamNames", JSONArray(listOf(
                team1Name.ifBlank { "Team A" }.trim(),
                team2Name.ifBlank { "Team B" }.trim()
            )))
            .put("engineState", engine.exportState())
            .put("updatedAt", System.currentTimeMillis())

        val activeRecords = readActiveMatches(preferences)
        val index = activeRecords.indexOfFirst { it.optString("id") == activeMatchId }

        if (engine.matchComplete) {
            val historyRecords = readHistory(preferences)
            val historyIndex = historyRecords.indexOfFirst { it.optString("id") == activeMatchId }
            val record = createHistoryRecord(payload, engine)
            if (historyIndex >= 0) historyRecords[historyIndex] = record
            else historyRecords.add(0, record)
            writeHistory(preferences, historyRecords)

            activeRecords.removeAll { it.optString("id") == activeMatchId }
        } else {
            if (index >= 0) activeRecords[index] = payload
            else activeRecords.add(0, payload)
        }

        writeActiveMatches(preferences, activeRecords)
        activeMatchesRefresh++
        historyRefresh++
    }

    fun startNewMatchNow() {
        val playerNames = if (matchType == "Singles") {
            listOf(player1.trim(), player2.trim())
        } else {
            listOf(player1.trim(), player2.trim(), player3.trim(), player4.trim())
        }

        val engine = ScoringEngine(
            matchType = matchType,
            scoringFormat = scoringFormat,
            maximumSets = sets,
            maximumGames = gamesPerSet,
            playerNames = playerNames,
            teamNames = listOf(
                team1Name.ifBlank { "Team A" }.trim(),
                team2Name.ifBlank { "Team B" }.trim()
            )
        )

        if (matchType == "Singles") {
            engine.configureSinglesFirstServer(firstServerIndex)
        } else {
            val serviceOrder = when (firstServerIndex) {
                0 -> listOf(0, 2, 1, 3)
                1 -> listOf(1, 2, 0, 3)
                2 -> listOf(2, 0, 3, 1)
                else -> listOf(3, 0, 2, 1)
            }
            engine.configureServiceOrder(serviceOrder)
        }

        scoringEngine = engine
        activeMatchId = System.currentTimeMillis().toString()
        leftSideColor = "blue"
        scoreRefresh++
        saveCurrentMatch(engine)
        currentScreen = "live"
    }

    fun resumeSavedMatch(matchId: String): Boolean {
        val payload = readActiveMatches(preferences)
            .firstOrNull { it.optString("id") == matchId } ?: return false
        return try {
            matchType = payload.getString("matchType")
            scoringFormat = payload.getString("scoringFormat")
            sets = payload.getInt("maximumSets")
            gamesPerSet = payload.optInt("gamesPerSet", 6).coerceAtLeast(1)
            matchName = payload.optString("matchName", "")
            leftSideColor = payload.optString("leftSideColor", "blue")
            val names = payload.getJSONArray("playerNames")
            player1 = names.optString(0)
            player2 = names.optString(1)
            player3 = names.optString(2)
            player4 = names.optString(3)
            val teams = payload.getJSONArray("teamNames")
            team1Name = teams.optString(0, "Team A")
            team2Name = teams.optString(1, "Team B")
            activeMatchId = payload.optString("id", System.currentTimeMillis().toString())

            val engine = ScoringEngine(
                matchType = matchType,
                scoringFormat = scoringFormat,
                maximumSets = sets,
                maximumGames = gamesPerSet,
                playerNames = if (matchType == "Singles") listOf(player1, player2)
                else listOf(player1, player2, player3, player4),
                teamNames = listOf(team1Name, team2Name)
            )
            engine.restoreState(payload.getString("engineState"))
            scoringEngine = engine
            scoreRefresh++
            true
        } catch (_: Exception) {
            false
        }
    }

    // Handle the Android system Back button according to the app's navigation.
    // Home is the root screen, so Android's normal back behaviour applies there.
    BackHandler(enabled = currentScreen != "home") {
        currentScreen = when (currentScreen) {
            "live" -> "home"
            "setup" -> "home"
            "continue", "history" -> "home"
            else -> "home"
        }
    }

    val canStart = if (matchType == "Singles") {
        player1.isNotBlank() && player2.isNotBlank()
    } else {
        player1.isNotBlank() &&
                player2.isNotBlank() &&
                player3.isNotBlank() &&
                player4.isNotBlank()
    }

    when (currentScreen) {

        "home" -> {
            HomeScreen(
                unfinishedMatchCount = readActiveMatches(preferences).size,
                onNewMatch = {
                    currentScreen = "setup"
                },
                onContinue = {
                    activeMatchesRefresh++
                    currentScreen = "continue"
                },
                onHistory = {
                    historyRefresh++
                    currentScreen = "history"
                }
            )
        }

        "setup" -> {
            MatchSetupScreen(
                matchType = matchType,
                onMatchTypeChange = {
                    matchType = it
                    firstServerIndex = 0
                },
                scoringFormat = scoringFormat,
                onScoringChange = {
                    scoringFormat = it
                },
                matchName = matchName,
                onMatchNameChange = { matchName = it },
                sets = sets,
                onSetsChange = { sets = it },
                gamesPerSet = gamesPerSet,
                onGamesPerSetChange = { gamesPerSet = it },
                player1 = player1,
                onPlayer1Change = {
                    player1 = it
                },
                player2 = player2,
                onPlayer2Change = {
                    player2 = it
                },
                player3 = player3,
                onPlayer3Change = {
                    player3 = it
                },
                player4 = player4,
                onPlayer4Change = {
                    player4 = it
                },
                team1Name = team1Name,
                onTeam1Change = {
                    team1Name = it
                },
                team2Name = team2Name,
                onTeam2Change = {
                    team2Name = it
                },
                firstServerIndex = firstServerIndex,
                onSwapTeamA = {
                    val old = player1; player1 = player2; player2 = old
                    if (firstServerIndex == 0) firstServerIndex = 1 else if (firstServerIndex == 1) firstServerIndex = 0
                },
                onSwapTeamB = {
                    val old = player3; player3 = player4; player4 = old
                    if (firstServerIndex == 2) firstServerIndex = 3 else if (firstServerIndex == 3) firstServerIndex = 2
                },
                onFirstServerChange = {
                    firstServerIndex = it
                },
                canStart = canStart,
                onBack = {
                    currentScreen = "home"
                },
                onStart = {
                    val teamAPlayer1 = player1.trim()
                    val teamAPlayer2 = player2.trim()
                    val teamBPlayer1 = player3.trim()
                    val teamBPlayer2 = player4.trim()

                    val samePlayerInTeamA = teamAPlayer1.equals(teamAPlayer2, ignoreCase = true)
                    val samePlayerInTeamB = teamBPlayer1.equals(teamBPlayer2, ignoreCase = true)

                    if (matchType == "Doubles" && (samePlayerInTeamA || samePlayerInTeamB)) {
                        showSamePlayerError = true
                    } else {
                        val requestedPlayers = if (matchType == "Singles") {
                            listOf(player1.trim(), player2.trim())
                        } else {
                            listOf(player1.trim(), player2.trim(), player3.trim(), player4.trim())
                        }
                        val requestedTeams = listOf(
                            team1Name.ifBlank { "Team A" }.trim(),
                            team2Name.ifBlank { "Team B" }.trim()
                        )

                        // Compare names without regard to order. This also catches a
                        // match when Team A and Team B have been swapped in setup,
                        // while the same players are still participating.
                        fun normalizedNameSet(values: List<String>): List<String> =
                            values.map { it.trim().lowercase() }.sorted()

                        val duplicate = readActiveMatches(preferences).firstOrNull { existing ->
                            val existingPlayers = existing.optJSONArray("playerNames")
                            val existingTeams = existing.optJSONArray("teamNames")
                            val oldPlayers = if (existingPlayers == null) emptyList()
                            else (0 until existingPlayers.length()).map { existingPlayers.optString(it) }
                            val oldTeams = if (existingTeams == null) emptyList()
                            else (0 until existingTeams.length()).map { existingTeams.optString(it) }

                            existing.optString("matchType") == matchType &&
                                    normalizedNameSet(oldPlayers) == normalizedNameSet(requestedPlayers) &&
                                    normalizedNameSet(oldTeams) == normalizedNameSet(requestedTeams)
                        }

                        if (duplicate != null) {
                            pendingReplacementId = duplicate.optString("id")
                        } else {
                            startNewMatchNow()
                        }
                    }
                }
            )
        }

        "live" -> {

            scoringEngine?.let { engine ->

                LiveMatchScreen(
                    engine = engine,
                    matchName = matchName,
                    leftSideColor = leftSideColor,
                    matchType = matchType,
                    playerNames = if (matchType == "Singles") {
                        listOf(player1, player2)
                    } else {
                        listOf(
                            player1,
                            player2,
                            player3,
                            player4
                        )
                    },
                    teamNames = listOf(
                        team1Name.ifBlank { "Team A" },
                        team2Name.ifBlank { "Team B" }
                    ),
                    refreshKey = scoreRefresh,
                    onPoint = { team ->

                        engine.awardPoint(team)
                        saveCurrentMatch(engine)
                        scoreRefresh++

                    },
                    onUndo = {
                        engine.undoLastPoint()
                        saveCurrentMatch(engine)
                        scoreRefresh++
                    },
                    onRedo = {
                        engine.redoLastPoint()
                        saveCurrentMatch(engine)
                        scoreRefresh++
                    },
                    onSwapSides = {
                        engine.swapSides()
                        leftSideColor = if (leftSideColor == "blue") "orange" else "blue"
                        // Keep the app-level names in sync with the engine for persistence.
                        if (matchType == "Singles") {
                            val old = player1; player1 = player2; player2 = old
                        } else {
                            val old1 = player1; val old2 = player2
                            player1 = player3; player2 = player4
                            player3 = old1; player4 = old2
                        }
                        val oldTeam = team1Name; team1Name = team2Name; team2Name = oldTeam
                        saveCurrentMatch(engine)
                        scoreRefresh++
                    }
                )
            }
        }

        "continue" -> {
            val refreshActiveMatches = activeMatchesRefresh
            ContinueMatchesScreen(
                matches = readActiveMatches(preferences),
                onResume = { id ->
                    if (resumeSavedMatch(id)) currentScreen = "live"
                },
                onDelete = { id ->
                    val updated = readActiveMatches(preferences)
                    updated.removeAll { it.optString("id") == id }
                    writeActiveMatches(preferences, updated)
                    activeMatchesRefresh++
                },
                onExport = { match ->
                    try {
                        pendingTransferJson = createMatchTransferJson(match)
                        val names = match.optJSONArray("playerNames") ?: JSONArray()
                        val filenameBase = names.optString(0, "Match")
                            .replace(Regex("[^A-Za-z0-9_-]"), "_").take(30)
                        createTransferLauncher.launch("TennisScorer_${filenameBase}.json")
                    } catch (error: Exception) {
                        android.widget.Toast.makeText(
                            context, "Could not prepare match: ${error.localizedMessage}",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                },
                onImport = { importTransferLauncher.launch(arrayOf("application/json", "text/*")) }
            )
        }

        "history" -> {
            val refreshHistory = historyRefresh
            MatchHistoryScreen(
                records = readHistory(preferences),
                onExportCsv = { records ->
                    try {
                        pendingCsvText = createMatchHistoryCsv(records)
                        createCsvLauncher.launch("TennisScorer_Match_History.csv")
                    } catch (error: Exception) {
                        android.widget.Toast.makeText(
                            context, "Could not create CSV: ${error.localizedMessage}",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                },
                onExportPdf = { record ->
                    try {
                        pendingPdfBytes = createMatchPdf(record)
                        val safeName = record.optString("participants", "Match")
                            .replace(Regex("[^A-Za-z0-9_-]"), "_")
                            .take(40)
                        createPdfLauncher.launch("TennisScorer_${safeName}.pdf")
                    } catch (error: Exception) {
                        android.widget.Toast.makeText(
                            context,
                            "Could not create PDF: ${error.localizedMessage}",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                },
                onDelete = { id ->
                    val updated = readHistory(preferences)
                    updated.removeAll { it.optString("id") == id }
                    writeHistory(preferences, updated)
                    historyRefresh++
                }
            )
        }
    }

    if (showSamePlayerError) {
        AlertDialog(
            onDismissRequest = { showSamePlayerError = false },
            title = { Text("Duplicate player in team") },
            text = {
                Text(
                    "The same player cannot occupy both positions on the same doubles team. " +
                            "Please enter two different players for each team."
                )
            },
            confirmButton = {
                TextButton(onClick = { showSamePlayerError = false }) {
                    Text("OK")
                }
            }
        )
    }

    pendingReplacementId?.let { duplicateId ->
        AlertDialog(
            onDismissRequest = { pendingReplacementId = null },
            title = { Text("Match already exists") },
            text = {
                Text(
                    "An unfinished match with the same team names and player names is already saved. " +
                            "Do you want to replace that match with a new one?"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val updated = readActiveMatches(preferences)
                        updated.removeAll { it.optString("id") == duplicateId }
                        writeActiveMatches(preferences, updated)
                        activeMatchesRefresh++
                        pendingReplacementId = null
                        startNewMatchNow()
                    }
                ) {
                    Text("Replace existing")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingReplacementId = null }) {
                    Text("Cancel")
                }
            }
        )
    }

}

// ---------------------------------------------------------
// HOME SCREEN
// ---------------------------------------------------------

@Composable
fun HomeScreen(
    unfinishedMatchCount: Int,
    onNewMatch: () -> Unit,
    onContinue: () -> Unit,
    onHistory: () -> Unit
) {

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {

        Spacer(modifier = Modifier.height(65.dp))

        Text(
            text = "🎾",
            fontSize = 60.sp
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "TennisScorer",
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold
        )

        Text(
            text = "Your personal tennis scoreboard",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(45.dp))

        HomeMenuButton(
            title = "New Match",
            subtitle = "Start singles or doubles",
            icon = "＋",
            onClick = onNewMatch
        )

        Spacer(modifier = Modifier.height(15.dp))

        HomeMenuButton(
            title = "Continue Match",
            subtitle = if (unfinishedMatchCount == 0) {
                "No unfinished matches"
            } else {
                "$unfinishedMatchCount unfinished match(es) saved"
            },
            icon = "▶",
            onClick = onContinue
        )

        Spacer(modifier = Modifier.height(15.dp))

        HomeMenuButton(
            title = "Match History",
            subtitle = "View completed matches",
            icon = "◷",
            onClick = onHistory
        )

        Spacer(modifier = Modifier.weight(1f))

        Text(
            text = "Made for the love of tennis 🎾",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp
        )

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
fun HomeMenuButton(
    title: String,
    subtitle: String,
    icon: String,
    onClick: () -> Unit
) {

    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {

        Row(
            modifier = Modifier.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {

            Text(
                text = icon,
                color = TennisGreen,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(48.dp)
            )

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    title,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                "›",
                fontSize = 28.sp
            )
        }
    }
}

// ---------------------------------------------------------
// MATCH SETUP SCREEN - SCROLLABLE WITH FIXED START BUTTON
// ---------------------------------------------------------

@Composable
fun MatchSetupScreen(
    matchName: String,
    onMatchNameChange: (String) -> Unit,
    matchType: String,
    onMatchTypeChange: (String) -> Unit,
    scoringFormat: String,
    onScoringChange: (String) -> Unit,
    sets: Int,
    onSetsChange: (Int) -> Unit,
    gamesPerSet: Int,
    onGamesPerSetChange: (Int) -> Unit,
    player1: String,
    onPlayer1Change: (String) -> Unit,
    player2: String,
    onPlayer2Change: (String) -> Unit,
    player3: String,
    onPlayer3Change: (String) -> Unit,
    player4: String,
    onPlayer4Change: (String) -> Unit,
    team1Name: String,
    onTeam1Change: (String) -> Unit,
    team2Name: String,
    onTeam2Change: (String) -> Unit,
    firstServerIndex: Int,
    onFirstServerChange: (Int) -> Unit,
    onSwapTeamA: () -> Unit,
    onSwapTeamB: () -> Unit,
    canStart: Boolean,
    onBack: () -> Unit,
    onStart: () -> Unit
) {

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
    ) {

        // Header remains visible
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {

            Text(
                text = "New Match",
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp
            )
        }

        // Scrollable configuration fields
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {

            SetupSectionTitle("Match Type")

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {

                SelectionButton(
                    text = "Singles",
                    selected = matchType == "Singles",
                    modifier = Modifier.weight(1f)
                ) {
                    onMatchTypeChange("Singles")
                }

                SelectionButton(
                    text = "Doubles",
                    selected = matchType == "Doubles",
                    modifier = Modifier.weight(1f)
                ) {
                    onMatchTypeChange("Doubles")
                }
            }

            SetupSectionTitle("Match Name (Optional)")
            OutlinedTextField(
                value = matchName,
                onValueChange = onMatchNameChange,
                label = { Text("e.g. Weekend Club Match") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            SetupSectionTitle("Team Names")

            OutlinedTextField(
                value = team1Name,
                onValueChange = onTeam1Change,
                label = {
                    Text("Team 1 name")
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = team2Name,
                onValueChange = onTeam2Change,
                label = {
                    Text("Team 2 name")
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            SetupSectionTitle("Players")

            if (matchType == "Singles") {

                PlayerField(
                    "Player 1",
                    player1,
                    onPlayer1Change
                )

                PlayerField(
                    "Player 2",
                    player2,
                    onPlayer2Change
                )

            } else {

                Text(
                    text = team1Name.ifBlank { "Team A" },
                    fontWeight = FontWeight.Bold
                )

                PlayerField(
                    "Player A1",
                    player1,
                    onPlayer1Change
                )

                PlayerField(
                    "Player A2",
                    player2,
                    onPlayer2Change
                )
                TextButton(onClick = onSwapTeamA, modifier = Modifier.align(Alignment.End)) {
                    Text("⇅ Swap Team A players")
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp)
                )

                Text(
                    text = team2Name.ifBlank { "Team B" },
                    fontWeight = FontWeight.Bold
                )

                PlayerField(
                    "Player B1",
                    player3,
                    onPlayer3Change
                )

                PlayerField(
                    "Player B2",
                    player4,
                    onPlayer4Change
                )
                TextButton(onClick = onSwapTeamB, modifier = Modifier.align(Alignment.End)) {
                    Text("⇅ Swap Team B players")
                }
            }

            SetupSectionTitle("First Server")

            val serverNames = if (matchType == "Singles") {

                listOf(
                    player1.ifBlank { "Player 1" },
                    player2.ifBlank { "Player 2" }
                )

            } else {

                listOf(
                    player1.ifBlank { "Team A - Player 1" },
                    player2.ifBlank { "Team A - Player 2" },
                    player3.ifBlank { "Team B - Player 1" },
                    player4.ifBlank { "Team B - Player 2" }
                )
            }

            serverNames.forEachIndexed { index, name ->

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {

                    RadioButton(
                        selected = firstServerIndex == index,
                        onClick = {
                            onFirstServerChange(index)
                        }
                    )

                    Text(name)
                }
            }

            SetupSectionTitle("Scoring Format")

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {

                SelectionButton(
                    text = "Traditional",
                    selected = scoringFormat == "Traditional",
                    modifier = Modifier.weight(1f)
                ) {
                    onScoringChange("Traditional")
                }

                SelectionButton(
                    text = "No-Ad",
                    selected = scoringFormat == "No-Ad",
                    modifier = Modifier.weight(1f)
                ) {
                    onScoringChange("No-Ad")
                }
            }

            SetupSectionTitle("Match Format")

            listOf(
                1 to "1 Set Match",
                3 to "Best of 3 Sets",
                5 to "Best of 5 Sets"
            ).forEach { (value, label) ->

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {

                    RadioButton(
                        selected = sets == value,
                        onClick = {
                            onSetsChange(value)
                        }
                    )

                    Text(label)
                }
            }

            SetupSectionTitle("Games Per Set")
            Text(
                text = "A set requires a 2-game lead. At a tie of one game below the selected target, the next game is played; at the selected target-all score, a tie-break starts.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            listOf(4, 6, 8, 10).forEach { value ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = gamesPerSet == value,
                        onClick = { onGamesPerSetChange(value) }
                    )
                    Text("$value games (tie-break at $value–$value)")
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }

        // Fixed Start Match button
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shadowElevation = 8.dp,
            color = MaterialTheme.colorScheme.surface
        ) {

            Button(
                onClick = onStart,
                enabled = canStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = 16.dp,
                        vertical = 10.dp
                    )
                    .height(54.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = TennisGreen
                ),
                shape = RoundedCornerShape(10.dp)
            ) {

                Text(
                    text = "START MATCH",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }
        }
    }
}

// ---------------------------------------------------------
// LIVE MATCH SCREEN
// ---------------------------------------------------------

@Composable
fun LiveMatchScreen(
    engine: ScoringEngine,
    matchName: String,
    leftSideColor: String,
    matchType: String,
    playerNames: List<String>,
    teamNames: List<String>,
    refreshKey: Int,
    onPoint: (Int) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSwapSides: () -> Unit
) {

    // Reading refreshKey causes Compose to redraw after scoring.
    val refreshToken = refreshKey
    val context = LocalContext.current

    val teamA = teamNames.getOrElse(0) { "Team A" }
    val teamB = teamNames.getOrElse(1) { "Team B" }

    val playerA = playerNames.getOrElse(0) { teamA }
    val playerB = playerNames.getOrElse(1) { teamB }

    // Keep the team identifier visible alongside the player name on the live scoreboard.
    // Singles uses one player per side; doubles lists both players for each team.
    val scoreboardNameA = if (matchType == "Singles") {
        "$teamA/$playerA"
    } else {
        "$teamA/${playerA} & ${playerNames.getOrElse(1) { "Player 2" }}"
    }
    val scoreboardNameB = if (matchType == "Singles") {
        "$teamB/$playerB"
    } else {
        "$teamB/${playerNames.getOrElse(2) { "Player 3" }} & ${playerNames.getOrElse(3) { "Player 4" }}"
    }

    val server = engine.currentServerName ?: "Not configured"

    // Keep one TextToSpeech engine for the lifetime of this live-match screen.
    var speechReady by remember { mutableStateOf(false) }
    val speechEngine = remember { mutableStateOf<TextToSpeech?>(null) }

    DisposableEffect(context) {
        val tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val languageStatus = speechEngine.value?.setLanguage(Locale.US)
                    ?: TextToSpeech.LANG_NOT_SUPPORTED
                speechReady = languageStatus >= TextToSpeech.LANG_AVAILABLE
            } else {
                speechReady = false
            }
        }
        speechEngine.value = tts
        onDispose {
            tts.stop()
            tts.shutdown()
            speechEngine.value = null
            speechReady = false
        }
    }

    fun announceCurrentScore() {
        val serverIndex = engine.currentServerIndex ?: return
        val servingTeam = if (matchType == "Singles") {
            serverIndex.coerceIn(0, 1)
        } else {
            if (serverIndex < 2) 0 else 1
        }
        val receivingTeam = 1 - servingTeam
        val servingName = if (matchType == "Singles") {
            if (servingTeam == 0) playerA else playerB
        } else {
            if (servingTeam == 0) teamA else teamB
        }
        val receivingName = if (matchType == "Singles") {
            if (receivingTeam == 0) playerA else playerB
        } else {
            if (receivingTeam == 0) teamA else teamB
        }
        val announcement = "Match score. $servingName, ${engine.pointDisplay(servingTeam)}. " +
                "$receivingName, ${engine.pointDisplay(receivingTeam)}. " +
                "Games. $servingName, ${engine.games[servingTeam]}. " +
                "$receivingName, ${engine.games[receivingTeam]}. " +
                "Set score. $servingName, ${engine.setsWon[servingTeam]}. " +
                "$receivingName, ${engine.setsWon[receivingTeam]}."
        speechEngine.value?.let { tts ->
            if (speechReady) {
                tts.stop()
                tts.speak(announcement, TextToSpeech.QUEUE_FLUSH, null, "tennis_score_announcement")
            }
        }
    }

    val activity = context as? MainActivity
    val latestOnPoint by rememberUpdatedState(onPoint)
    val latestOnUndo by rememberUpdatedState(onUndo)
    val latestAnnounce by rememberUpdatedState(::announceCurrentScore)

    DisposableEffect(activity, engine) {
        activity?.remoteActionHandler = { clickCount ->
            when (clickCount) {
                1 -> if (!engine.matchComplete) latestOnPoint(0)
                2 -> if (!engine.matchComplete) latestOnPoint(1)
                3 -> if (engine.canUndo) latestOnUndo()
                4 -> latestAnnounce()
            }
        }
        onDispose {
            if (activity?.remoteActionHandler != null) {
                activity.remoteActionHandler = null
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {

            Text(
                text = if (matchName.isBlank()) "$matchType Match" else matchName,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp
            )

            Spacer(modifier = Modifier.weight(1f))

            TextButton(
                onClick = { announceCurrentScore() },
                enabled = speechReady && engine.currentServerIndex != null
            ) {
                Text("🔊 SCORE", fontWeight = FontWeight.SemiBold)
            }
        }

        Text(
            text = "Bluetooth remote: 1 click = ${if (matchType == "Singles") playerA else teamA}; 2 = ${if (matchType == "Singles") playerB else teamB}; 3 = Undo; 4 = Announce score",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(18.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            )
        ) {

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {

                if (engine.maximumSets > 1) {
                    Text(
                        text = "SETS",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = engine.setDisplay,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                Text(
                    text = if (engine.isTieBreak) {
                        "TIE-BREAK"
                    } else {
                        "GAMES: ${engine.gameDisplay}"
                    },
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Card(
            modifier = Modifier.fillMaxWidth()
        ) {

            Column(
                modifier = Modifier.padding(16.dp)
            ) {

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {

                    Text(
                        text = "TEAM / PLAYER",
                        modifier = Modifier.weight(2f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        text = "POINTS",
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp)
                )

                ScoreboardTeamRow(
                    name = scoreboardNameA,
                    point = engine.pointDisplay(0),
                    games = engine.games[0],
                    sets = engine.setsWon[0],
                    showSets = engine.maximumSets > 1,
                    teamColor = if (leftSideColor == "blue") Color(0xFF1976D2) else Color(0xFFEF6C00)
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp)
                )

                ScoreboardTeamRow(
                    name = scoreboardNameB,
                    point = engine.pointDisplay(1),
                    games = engine.games[1],
                    sets = engine.setsWon[1],
                    showSets = engine.maximumSets > 1,
                    teamColor = if (leftSideColor == "blue") Color(0xFFEF6C00) else Color(0xFF1976D2)
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            )
        ) {

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {

                Text(
                    text = "CURRENT SERVER",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = "🎾 $server",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(5.dp))

                Text(
                    text = engine.currentServingSide,
                    fontSize = 13.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        Text(
            text = "AWARD POINT",
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Place both teams side by side for quicker point entry.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = { onPoint(0) },
                enabled = !engine.matchComplete,
                modifier = Modifier
                    .weight(1f)
                    .height(64.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (leftSideColor == "blue") Color(0xFF1976D2) else Color(0xFFEF6C00)
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    text = scoreboardNameA,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    fontSize = 14.sp
                )
            }

            Button(
                onClick = { onPoint(1) },
                enabled = !engine.matchComplete,
                modifier = Modifier
                    .weight(1f)
                    .height(64.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (leftSideColor == "blue") Color(0xFFEF6C00) else Color(0xFF1976D2)
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    text = scoreboardNameB,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    fontSize = 14.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            OutlinedButton(onClick = onSwapSides, shape = RoundedCornerShape(10.dp)) {
                Text("⇄ SWAP SIDES", fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
        ) {
            OutlinedButton(
                onClick = onUndo,
                enabled = engine.canUndo,
                shape = RoundedCornerShape(10.dp)
            ) { Text("UNDO", fontWeight = FontWeight.SemiBold) }
            OutlinedButton(
                onClick = onRedo,
                enabled = engine.canRedo,
                shape = RoundedCornerShape(10.dp)
            ) { Text("REDO", fontWeight = FontWeight.SemiBold) }
        }

        if (engine.matchComplete) {
            Spacer(modifier = Modifier.height(18.dp))
            Text("FINAL MATCH STATISTICS", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(10.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp)) {
                    StatisticRow("Points won", engine.pointsWon[0].toString(), engine.pointsWon[1].toString())
                    StatisticRow("Games won", engine.gamesWon[0].toString(), engine.gamesWon[1].toString())
                    StatisticRow("Sets won", engine.setsWon[0].toString(), engine.setsWon[1].toString())
                    StatisticRow("Tie-break points won", engine.tieBreakPointsWon[0].toString(), engine.tieBreakPointsWon[1].toString())
                }
            }
        }

        if (engine.completedSets.isNotEmpty()) {

            Text(
                text = "COMPLETED SETS",
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )

            engine.completedSets.forEachIndexed { index, set ->

                Text(
                    text = "Set ${index + 1}: ${set.teamAGames} - ${set.teamBGames}",
                    modifier = Modifier.padding(5.dp),
                    fontSize = 15.sp
                )
            }
        }

        if (engine.matchComplete) {

            Spacer(modifier = Modifier.height(16.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = TennisGreen
                )
            ) {

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    Text(
                        text = "🏆 MATCH COMPLETE",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Text(
                        text = "${engine.matchWinnerName} wins!",
                        color = Color.White,
                        fontSize = 18.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(25.dp))
    }
}

// ---------------------------------------------------------
// SCOREBOARD TEAM ROW
// ---------------------------------------------------------

@Composable
fun ScoreboardTeamRow(
    name: String,
    point: String,
    games: Int,
    sets: Int,
    showSets: Boolean,
    teamColor: Color
) {

    Column {

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {

            Text(
                text = name,
                modifier = Modifier.weight(2f),
                fontWeight = FontWeight.SemiBold,
                color = teamColor
            )

            Text(
                text = point,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = teamColor
            )
        }

        Text(
            text = if (showSets) "Games: $games  |  Sets: $sets" else "Games: $games",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ---------------------------------------------------------
// STATISTICS ROW
// ---------------------------------------------------------

@Composable
fun StatisticRow(
    label: String,
    teamA: String,
    teamB: String
) {

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {

        Text(
            text = label,
            modifier = Modifier.weight(2f),
            fontSize = 14.sp
        )

        Text(
            text = teamA,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.Bold
        )

        Text(
            text = teamB,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.Bold
        )
    }
}

// ---------------------------------------------------------
// REUSABLE SETUP COMPONENTS
// ---------------------------------------------------------

@Composable
fun SetupSectionTitle(title: String) {

    Text(
        text = title,
        fontWeight = FontWeight.Bold,
        fontSize = 17.sp,
        modifier = Modifier.padding(
            top = 22.dp,
            bottom = 10.dp
        )
    )
}

@Composable
fun PlayerField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit
) {

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = {
            Text(label)
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        singleLine = true
    )
}

@Composable
fun SelectionButton(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {

    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) {
                TennisGreen
            } else {
                Color.Transparent
            },
            contentColor = if (selected) {
                Color.White
            } else {
                MaterialTheme.colorScheme.onSurface
            }
        )
    ) {

        Text(
            text,
            fontWeight = FontWeight.SemiBold
        )
    }
}


// ---------------------------------------------------------
// MATCH STORAGE AND HISTORY
// ---------------------------------------------------------

private const val MATCH_TRANSFER_FORMAT = "TennisScorerMatch"
private const val MATCH_TRANSFER_VERSION = 1

private fun createMatchTransferJson(match: JSONObject): String {
    require(!match.optString("id").isBlank()) { "Match ID is missing" }
    require(match.optString("engineState").isNotBlank()) { "Match score state is missing" }
    val state = JSONObject(match.getString("engineState"))
    require(!state.optBoolean("matchComplete", false)) { "Completed matches cannot be transferred" }
    return JSONObject()
        .put("format", MATCH_TRANSFER_FORMAT)
        .put("version", MATCH_TRANSFER_VERSION)
        .put("match", JSONObject(match.toString()))
        .toString(2)
}

private fun parseTransferredMatch(jsonText: String): JSONObject {
    val root = JSONObject(jsonText)
    require(root.optString("format") == MATCH_TRANSFER_FORMAT) {
        "This is not a Tennis Scorer match transfer file"
    }
    require(root.optInt("version", -1) == MATCH_TRANSFER_VERSION) {
        "Unsupported match transfer file version"
    }
    val match = root.getJSONObject("match")
    require(match.optString("id").isNotBlank()) { "Match ID is missing" }
    val matchType = match.getString("matchType")
    require(matchType == "Singles" || matchType == "Doubles") { "Invalid match type" }
    val scoringFormat = match.getString("scoringFormat")
    require(scoringFormat == "Traditional" || scoringFormat == "No-Ad") { "Invalid scoring format" }
    val maximumSets = match.getInt("maximumSets")
    require(maximumSets == 1 || maximumSets == 3 || maximumSets == 5) { "Invalid match length" }
    val gamesPerSet = match.optInt("gamesPerSet", 6)
    require(gamesPerSet in 1..20) { "Invalid games-per-set setting" }
    val names = match.getJSONArray("playerNames")
    require(names.length() == if (matchType == "Singles") 2 else 4) { "Player details are incomplete" }
    for (i in 0 until names.length()) require(names.optString(i).isNotBlank()) { "Player names cannot be blank" }
    val teams = match.getJSONArray("teamNames")
    require(teams.length() >= 2) { "Team details are incomplete" }
    val engineState = match.getString("engineState")
    val engine = ScoringEngine(
        matchType = matchType,
        scoringFormat = scoringFormat,
        maximumSets = maximumSets,
        maximumGames = match.optInt("gamesPerSet", 6),
        playerNames = (0 until names.length()).map { names.optString(it) },
        teamNames = listOf(teams.optString(0), teams.optString(1))
    )
    engine.restoreState(engineState)
    require(!engine.matchComplete) { "Completed matches cannot be imported" }
    return JSONObject(match.toString()).put("updatedAt", System.currentTimeMillis())
}

private fun readActiveMatches(
    preferences: android.content.SharedPreferences
): MutableList<JSONObject> {
    val serialized = preferences.getString("active_matches", null)
    if (serialized != null) {
        return try {
            val array = JSONArray(serialized)
            MutableList(array.length()) { index -> array.getJSONObject(index) }
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    // One-time migration from the earlier single-active-match storage.
    val legacy = preferences.getString("active_match", null)
    if (!legacy.isNullOrBlank()) {
        return try {
            val migrated = mutableListOf(JSONObject(legacy))
            writeActiveMatches(preferences, migrated)
            preferences.edit().remove("active_match").apply()
            migrated
        } catch (_: Exception) {
            mutableListOf()
        }
    }
    return mutableListOf()
}

private fun writeActiveMatches(
    preferences: android.content.SharedPreferences,
    records: List<JSONObject>
) {
    val array = JSONArray()
    records.forEach { array.put(it) }
    preferences.edit()
        .putString("active_matches", array.toString())
        .remove("active_match")
        .apply()
}

private fun readHistory(preferences: android.content.SharedPreferences): MutableList<JSONObject> {
    val serialized = preferences.getString("match_history", "[]") ?: "[]"
    return try {
        val array = JSONArray(serialized)
        MutableList(array.length()) { index -> array.getJSONObject(index) }
    } catch (_: Exception) {
        mutableListOf()
    }
}

private fun writeHistory(
    preferences: android.content.SharedPreferences,
    records: List<JSONObject>
) {
    val array = JSONArray()
    records.forEach { array.put(it) }
    preferences.edit().putString("match_history", array.toString()).apply()
}

private fun createHistoryRecord(
    payload: JSONObject,
    engine: ScoringEngine
): JSONObject {
    val names = payload.getJSONArray("playerNames")
    val teams = payload.getJSONArray("teamNames")
    val participants = if (payload.getString("matchType") == "Singles") {
        "${names.optString(0)} vs ${names.optString(1)}"
    } else {
        "${teams.optString(0)} vs ${teams.optString(1)}"
    }
    val setScores = engine.completedSets.joinToString(", ") {
        "${it.teamAGames}-${it.teamBGames}"
    }
    return JSONObject()
        .put("id", payload.optString("id"))
        .put("matchType", payload.optString("matchType"))
        .put("matchName", payload.optString("matchName", ""))
        .put("gamesPerSet", payload.optInt("gamesPerSet", 6))
        .put("participants", participants)
        .put("winner", engine.matchWinnerName ?: "Winner")
        .put("setScores", setScores)
        .put("scoringFormat", payload.optString("scoringFormat"))
        .put("maximumSets", payload.optInt("maximumSets", 1))
        .put("playerNames", names)
        .put("teamNames", teams)
        .put("engineState", engine.exportState())
        .put("completedAt", System.currentTimeMillis())
}

@Composable
fun ContinueMatchesScreen(
    matches: List<JSONObject>,
    onResume: (String) -> Unit,
    onDelete: (String) -> Unit,
    onExport: (JSONObject) -> Unit,
    onImport: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            text = "Continue Match",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Your unfinished matches are saved here. You can start other matches without losing these.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 14.dp)
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(onClick = onImport, modifier = Modifier.weight(1f)) {
                Text("Import JSON")
            }
        }

        if (matches.isEmpty()) {
            Text(
                text = "No unfinished matches. Start a new match to see it listed here.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 18.dp)
            )
        } else {
            matches.forEach { match ->
                val id = match.optString("id")
                val matchType = match.optString("matchType", "Singles")
                val names = match.optJSONArray("playerNames") ?: JSONArray()
                val teams = match.optJSONArray("teamNames") ?: JSONArray()
                val participants = if (matchType == "Singles") {
                    "${names.optString(0, "Player 1")} vs ${names.optString(1, "Player 2")}"
                } else {
                    "${teams.optString(0, "Team A")} vs ${teams.optString(1, "Team B")}"
                }
                val scoring = match.optString("scoringFormat", "Traditional")
                val maxSets = match.optInt("maximumSets", 1)

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        if (match.optString("matchName").isNotBlank()) {
                            Text(match.optString("matchName"), fontWeight = FontWeight.Bold, color = TennisGreen)
                        }
                        Text(
                            text = participants,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "$matchType • $scoring • " +
                                    when (maxSets) {
                                        3 -> "Best of 3 sets"
                                        5 -> "Best of 5 sets"
                                        else -> "1 set"
                                    } + " • ${match.optInt("gamesPerSet", 6)} games per set",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 5.dp)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { onExport(match) }) {
                                Text("Export JSON")
                            }
                            TextButton(onClick = { onDelete(id) }) {
                                Text("Delete")
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = { onResume(id) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = TennisGreen
                                )
                            ) {
                                Text("Continue")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MatchHistoryScreen(
    records: List<JSONObject>,
    onExportCsv: (List<JSONObject>) -> Unit,
    onExportPdf: (JSONObject) -> Unit,
    onDelete: (String) -> Unit
) {
    var expandedMatchId by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text(
            text = "Match History",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(12.dp))

        if (records.isNotEmpty()) {
            Button(
                onClick = { onExportCsv(records) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = TennisGreen)
            ) {
                Text("Export All Matches to CSV")
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (records.isEmpty()) {
            Text(
                text = "No completed matches yet. Completed matches will appear here.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 20.dp)
            )
        } else {
            records.forEach { record ->
                val id = record.optString("id")
                val expanded = expandedMatchId == id
                val engine = try {
                    JSONObject(record.optString("engineState", "{}"))
                } catch (_: Exception) {
                    JSONObject()
                }
                val names = record.optJSONArray("playerNames") ?: JSONArray()
                val teams = record.optJSONArray("teamNames") ?: JSONArray()
                val isSingles = record.optString("matchType", "Singles") == "Singles"
                val sideA = if (isSingles) names.optString(0, "Player 1") else teams.optString(0, "Team A")
                val sideB = if (isSingles) names.optString(1, "Player 2") else teams.optString(1, "Team B")
                val points = engine.optJSONArray("pointsWon") ?: JSONArray()
                val games = engine.optJSONArray("gamesWon") ?: JSONArray()
                val sets = engine.optJSONArray("setsWon") ?: JSONArray()
                val tieBreaks = engine.optJSONArray("tieBreakPointsWon") ?: JSONArray()
                val completedAt = record.optLong("completedAt", 0L)
                val completedDate = if (completedAt > 0L) {
                    DateFormat.getDateTimeInstance().format(java.util.Date(completedAt))
                } else "Date unavailable"
                val formatText = when (record.optInt("maximumSets", 1)) {
                    3 -> "Best of 3 sets"
                    5 -> "Best of 5 sets"
                    else -> "1 set"
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        if (record.optString("matchName").isNotBlank()) {
                            Text(record.optString("matchName"), fontWeight = FontWeight.Bold, color = TennisGreen)
                        }
                        Text(
                            text = record.optString("participants"),
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                        Text(
                            text = "${record.optString("matchType")} • Winner: ${record.optString("winner")}",
                            modifier = Modifier.padding(top = 5.dp)
                        )
                        Text(
                            text = "Sets: ${record.optString("setScores", "Not available")}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 3.dp)
                        )

                        if (expanded) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                            Text("MATCH DETAILS", fontWeight = FontWeight.Bold, color = TennisGreen)
                            Text("Completed: $completedDate", modifier = Modifier.padding(top = 5.dp))
                            Text("Format: ${record.optString("scoringFormat", "Traditional")} • $formatText")
                            Text("Games per set: ${record.optInt("gamesPerSet", 6)}")
                            Text("Side A: $sideA")
                            Text("Side B: $sideB")
                            Text("Winner: ${record.optString("winner")}", fontWeight = FontWeight.SemiBold)

                            Spacer(modifier = Modifier.height(10.dp))
                            Text("FINAL STATISTICS", fontWeight = FontWeight.Bold, color = TennisGreen)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Statistic", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1.5f))
                                Text("Side A", fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                                Text("Side B", fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                            }
                            @Composable
                            fun statRow(label: String, a: Int, b: Int) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(label, modifier = Modifier.weight(1.5f))
                                    Text(a.toString(), textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                                    Text(b.toString(), textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                                }
                            }
                            statRow("Points won", points.optInt(0, 0), points.optInt(1, 0))
                            statRow("Games won", games.optInt(0, 0), games.optInt(1, 0))
                            statRow("Sets won", sets.optInt(0, 0), sets.optInt(1, 0))
                            statRow("Tie-break points", tieBreaks.optInt(0, 0), tieBreaks.optInt(1, 0))

                            Spacer(modifier = Modifier.height(10.dp))
                            Text("SET-BY-SET RESULTS", fontWeight = FontWeight.Bold, color = TennisGreen)
                            val completedSets = engine.optJSONArray("completedSets") ?: JSONArray()
                            if (completedSets.length() == 0) {
                                Text("Set details are not available.", modifier = Modifier.padding(top = 4.dp))
                            } else {
                                for (index in 0 until completedSets.length()) {
                                    val set = completedSets.optJSONObject(index) ?: JSONObject()
                                    Text(
                                        "Set ${index + 1}: ${set.optInt("teamAGames", 0)}-${set.optInt("teamBGames", 0)}",
                                        modifier = Modifier.padding(top = 3.dp)
                                    )
                                }
                            }
                            if (!isSingles && names.length() >= 4) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text("PLAYERS", fontWeight = FontWeight.Bold, color = TennisGreen)
                                Text("$sideA: ${names.optString(0)}, ${names.optString(1)}")
                                Text("$sideB: ${names.optString(2)}, ${names.optString(3)}")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { expandedMatchId = if (expanded) "" else id }) {
                                Text(if (expanded) "Hide Details" else "View Details")
                            }
                            TextButton(onClick = { onExportPdf(record) }) {
                                Text("Export PDF")
                            }
                            TextButton(onClick = { onDelete(id) }) {
                                Text("Delete")
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------
// MATCH HISTORY CSV EXPORT
// ---------------------------------------------------------

private fun csvCell(value: String): String {
    val escaped = value.replace("\"", "\"\"")
    return if (escaped.contains(',') || escaped.contains('\"') ||
        escaped.contains('\n') || escaped.contains('\r')) "\"$escaped\"" else escaped
}

private fun createMatchHistoryCsv(records: List<JSONObject>): String {
    val headers = listOf(
        "Date", "Match Name", "Match Type", "Scoring", "Games Per Set", "Team A / Player 1",
        "Team B / Player 2", "Winner", "Set Score", "Set Results",
        "Points Won A", "Points Won B", "Games Won A", "Games Won B",
        "Tie-break Points Won A", "Tie-break Points Won B"
    )
    val rows = mutableListOf(headers.joinToString(",") { csvCell(it) })

    records.forEach { record ->
        val names = record.optJSONArray("playerNames") ?: JSONArray()
        val teams = record.optJSONArray("teamNames") ?: JSONArray()
        val isSingles = record.optString("matchType", "Singles") == "Singles"
        val sideA = if (isSingles) names.optString(0, "Player 1") else teams.optString(0, "Team A")
        val sideB = if (isSingles) names.optString(1, "Player 2") else teams.optString(1, "Team B")
        val engine = try { JSONObject(record.optString("engineState", "{}")) }
        catch (_: Exception) { JSONObject() }
        val points = engine.optJSONArray("pointsWon") ?: JSONArray()
        val games = engine.optJSONArray("gamesWon") ?: JSONArray()
        val tieBreaks = engine.optJSONArray("tieBreakPointsWon") ?: JSONArray()
        val setsWon = engine.optJSONArray("setsWon") ?: JSONArray()
        val completedAt = record.optLong("completedAt", 0L)
        val date = if (completedAt > 0L) {
            DateFormat.getDateTimeInstance().format(java.util.Date(completedAt))
        } else ""
        val setResults = record.optString("setScores", "")
        val setScore = "${setsWon.optInt(0, 0)}-${setsWon.optInt(1, 0)}"
        val values = listOf(
            date, record.optString("matchName", ""), record.optString("matchType"), record.optString("scoringFormat"),
            record.optInt("gamesPerSet", 6).toString(), sideA, sideB, record.optString("winner"), setScore, setResults,
            points.optInt(0, 0).toString(), points.optInt(1, 0).toString(),
            games.optInt(0, 0).toString(), games.optInt(1, 0).toString(),
            tieBreaks.optInt(0, 0).toString(), tieBreaks.optInt(1, 0).toString()
        )
        rows.add(values.joinToString(",") { csvCell(it) })
    }
    return "\uFEFF" + rows.joinToString("\r\n")
}

// ---------------------------------------------------------
// MATCH PDF EXPORT
// ---------------------------------------------------------

private fun createMatchPdf(record: JSONObject): ByteArray {
    val document = PdfDocument()
    val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
    val page = document.startPage(pageInfo)
    val canvas = page.canvas
    val margin = 42f
    var y = 58f

    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(24, 138, 69)
        textSize = 23f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.DKGRAY
        textSize = 13f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    val valuePaint = Paint(bodyPaint).apply {
        textSize = 14f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    fun line(text: String, paint: Paint = bodyPaint, gap: Float = 23f) {
        canvas.drawText(text.take(90), margin, y, paint)
        y += gap
    }

    val teams = record.optJSONArray("teamNames") ?: JSONArray()
    val names = record.optJSONArray("playerNames") ?: JSONArray()
    val teamA = if (record.optString("matchType") == "Singles") names.optString(0, "Player 1") else teams.optString(0, "Team A")
    val teamB = if (record.optString("matchType") == "Singles") names.optString(1, "Player 2") else teams.optString(1, "Team B")
    val engine = JSONObject(record.optString("engineState", "{}"))

    line("TENNIS SCORER", titlePaint, 31f)
    line("COMPLETED MATCH SCORECARD", headingPaint, 28f)
    if (record.optString("matchName").isNotBlank()) {
        line("Match name: ${record.optString("matchName")}", valuePaint, 25f)
    }
    line("Winner: ${record.optString("winner", "Unknown")}", valuePaint, 27f)
    line("Match: ${record.optString("matchType", "Tennis")} • ${record.optString("scoringFormat", "Traditional")} scoring")
    val completedAt = record.optLong("completedAt", 0L)
    val dateText = if (completedAt > 0) DateFormat.getDateTimeInstance().format(java.util.Date(completedAt)) else "Not available"
    line("Completed: $dateText")
    line("Format: ${when (record.optInt("maximumSets", 1)) { 3 -> "Best of 3 sets"; 5 -> "Best of 5 sets"; else -> "1 set match" }}")
    line("Games per set: ${record.optInt("gamesPerSet", 6)}")

    y += 10f
    line("FINAL SCORE", headingPaint, 25f)
    val setsWon = engine.optJSONArray("setsWon") ?: JSONArray()
    line("$teamA: ${setsWon.optInt(0)} sets", valuePaint)
    line("$teamB: ${setsWon.optInt(1)} sets", valuePaint)

    y += 7f
    line("SET-BY-SET RESULTS", headingPaint, 24f)
    val completedSets = engine.optJSONArray("completedSets") ?: JSONArray()
    if (completedSets.length() == 0) {
        line("No set details available")
    } else {
        for (index in 0 until completedSets.length()) {
            val set = completedSets.getJSONObject(index)
            line("Set ${index + 1}: ${set.optInt("teamAGames")}-${set.optInt("teamBGames")}")
        }
    }

    y += 9f
    line("MATCH STATISTICS", headingPaint, 25f)
    val points = engine.optJSONArray("pointsWon") ?: JSONArray()
    val games = engine.optJSONArray("gamesWon") ?: JSONArray()
    val tieBreaks = engine.optJSONArray("tieBreakPointsWon") ?: JSONArray()
    line("Statistic                         $teamA                    $teamB", headingPaint, 22f)
    line("Points won                       ${points.optInt(0)}                           ${points.optInt(1)}")
    line("Games won                       ${games.optInt(0)}                           ${games.optInt(1)}")
    line("Sets won                          ${setsWon.optInt(0)}                           ${setsWon.optInt(1)}")
    line("Tie-break points won       ${tieBreaks.optInt(0)}                           ${tieBreaks.optInt(1)}")

    y += 15f
    line("Generated by TennisScorer", headingPaint, 18f)

    document.finishPage(page)
    val output = java.io.ByteArrayOutputStream()
    document.writeTo(output)
    document.close()
    return output.toByteArray()
}

// ---------------------------------------------------------
// PLACEHOLDER SCREEN
// ---------------------------------------------------------

@Composable
fun PlaceholderScreen(
    title: String,
    message: String,
    onBack: () -> Unit
) {

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
    ) {

        Spacer(modifier = Modifier.height(30.dp))

        Text(
            title,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(message)
    }
}

