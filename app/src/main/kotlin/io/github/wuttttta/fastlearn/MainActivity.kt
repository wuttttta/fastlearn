package io.github.wuttttta.fastlearn

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.security.advancedprotection.AdvancedProtectionManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

/** Set-up: turn the service on, enter the key, allow the microphone. Also shows how fast recent answers were. */
class MainActivity : ComponentActivity() {

    private lateinit var store: Store
    private val claude = Claude()
    private lateinit var website: Website
    private var inFront by mutableStateOf(false)
    private var hasKey by mutableStateOf(false)
    private var keyTrouble by mutableStateOf<String?>(null)
    private var hasMic by mutableStateOf(false)
    private var micRefused by mutableStateOf(false)
    private var bubbleOn by mutableStateOf(true)
    private var advancedProtection by mutableStateOf(false)
    private var timings by mutableStateOf(emptyList<Timing>())

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasMic = mayListen()
        micRefused = !hasMic
    }

    private fun mayListen() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keeps the key being typed out of screenshots and the recent-apps picture. The emulator test needs its pictures.
        if (!BuildConfig.DEBUG) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        store = Store(this)
        website = Website.of(this)
        setContent {
            val accent = Color(Palette.ACCENT)
            val colors = if (isSystemInDarkTheme()) {
                darkColorScheme(primary = Color(0xFFE8977A), onPrimary = Color(0xFF3B1608))
            } else {
                lightColorScheme(primary = accent)
            }
            MaterialTheme(colors) { Surface(Modifier.fillMaxSize()) { Screen() } }
        }
    }

    override fun onStart() {
        super.onStart()
        inFront = true
        website.refresh()
    }

    override fun onStop() {
        inFront = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        hasKey = store.key.load() != null
        keyTrouble = store.key.trouble
        hasMic = mayListen()
        bubbleOn = store.bubbleOn
        timings = store.timings()
        advancedProtection = Build.VERSION.SDK_INT >= 36 &&
            getSystemService(AdvancedProtectionManager::class.java)?.isAdvancedProtectionEnabled == true
    }

    @Composable
    private fun Screen() {
        var subject by rememberSaveable { mutableStateOf<String?>(null) }
        // Its own scroll position for each page.
        val scroll = key(subject) { rememberScrollState() }
        Column(
            Modifier.safeDrawingPadding().verticalScroll(scroll).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            subject?.let { id ->
                SubjectPage(store, claude, website, id, inFront) { subject = null }
                return@Column
            }
            Text("Fastlearn", style = MaterialTheme.typography.headlineMedium)
            val setUp = AppState.serviceConnected && hasKey && hasMic
            val subjects = @Composable {
                Section("What you're learning") { SubjectChooser(store, website) { subject = it } }
                Section("Notes on a website") {
                    WebsitePart(website) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://$it/"))) }
                }
            }
            // Once everything is set up, this is what the page is opened for.
            if (setUp) subjects()
            ServiceStep()
            KeyStep()
            MicStep()
            if (AppState.serviceConnected) BubbleStep()
            if (!setUp) subjects()
            if (timings.isNotEmpty()) Speed()
        }
    }

    @Composable
    private fun Section(title: String, content: @Composable () -> Unit) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }

    @Composable
    private fun ServiceStep() = Section("1. Turn on the bubble") {
        if (AppState.serviceConnected) {
            Text("The Fastlearn service is on.")
            return@Section
        }
        if (advancedProtection) {
            Text(
                "Advanced Protection is on. With it, Android 17 allows only certified accessibility tools " +
                    "(such as screen readers) to use this permission, so Fastlearn can't work. You would have to turn " +
                    "Advanced Protection off, which also removes its other protections.",
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text("Open Accessibility settings, tap \"Fastlearn bubble\" and turn it on.")
        Button({ startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Open Accessibility settings") }
        Text(
            "If Android says \"Restricted setting\": open App info below, tap the three dots at the top right, " +
                "choose \"Allow restricted settings\", then try again. The menu entry appears only after Android has refused once.",
        )
        AppInfoButton()
    }

    @Composable
    private fun AppInfoButton() = TextButton({
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }) { Text("Open App info") }

    @Composable
    private fun MicStep() = Section("3. Let it hear your questions") {
        if (hasMic) {
            Text("Fastlearn may use the microphone. It listens only during a session, and not while the button next to the bubble is red.")
            return@Section
        }
        Text("Your voice is turned into text on this phone and is not sent anywhere. Only the text of a question and a picture of the screen go to Claude.")
        Button({
            askPermissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
        }) { Text("Allow the microphone") }
        if (micRefused) {
            Text("If Android no longer asks, open App info, tap Permissions, then Microphone, and allow it while using the app.")
            AppInfoButton()
        }
    }

    @Composable
    private fun KeyStep() = Section("2. Your Claude API key") {
        var typed by remember { mutableStateOf("") }
        var message by remember { mutableStateOf<String?>(null) }
        var checking by remember { mutableStateOf(false) }
        var changing by remember { mutableStateOf(false) }

        Text(
            if (hasKey) {
                "A key is saved on this phone, encrypted. You don't need to enter it again, not even after an update."
            } else if (keyTrouble != null) {
                "A key is saved, but Android can't open it right now ($keyTrouble). Try restarting the phone. If that doesn't help, paste the key again."
            } else {
                "Create a key at platform.claude.com under API keys and paste it here. It is stored encrypted on this phone and sent only to the Claude API."
            },
        )
        if (hasKey && !changing) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ changing = true; message = null }) { Text("Change key") }
                TextButton({ store.key.clear(); hasKey = false; message = "The key was removed." }) { Text("Remove key") }
            }
            message?.let { Text(it) }
            return@Section
        }
        OutlinedTextField(
            value = typed,
            onValueChange = { typed = it; message = null },
            label = { Text("API key") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "API key" },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = typed.isNotBlank() && !checking,
                onClick = {
                    val key = typed.trim()
                    if (key.any { it !in '!'..'~' }) {
                        message = "That doesn't look like a key: it contains spaces or special characters."
                        return@Button
                    }
                    checking = true
                    message = "Checking the key…"
                    claude.checkKey(key) { problem ->
                        runOnUiThread {
                            checking = false
                            // A key is kept unless Claude itself refused it: being offline says nothing about it.
                            if (problem?.needsKey == true) {
                                message = "Claude did not accept this key. Copy it again, in full."
                            } else {
                                store.key.save(key)
                                hasKey = true
                                typed = ""
                                changing = false
                                message = if (problem == null) "The key works and is saved." else "Saved, but not checked: ${problem.text}"
                            }
                        }
                    }
                },
            ) { Text("Save key") }
            if (hasKey) {
                TextButton({ changing = false; typed = ""; message = null }) { Text("Keep the old key") }
            }
        }
        message?.let { Text(it) }
    }

    @Composable
    private fun BubbleStep() = Section("4. Use it") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Show the bubble", Modifier.weight(1f))
            Switch(bubbleOn, { bubbleOn = it; store.bubbleOn = it })
        }
        Text(
            "Tap the bubble once and just read. Whenever something is unclear, ask out loud: Claude sees your screen and " +
                "answers aloud. Say \"stop\" to interrupt. The small button next to the bubble turns the microphone off for a while. Tap the bubble again when you have finished.",
        )
        Text("Can't talk right now? Hold the bubble, then drag a box around the part you mean.")
        TextButton({
            getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(this, BubbleTile::class.java), getString(R.string.tile_label),
                Icon.createWithResource(this, R.drawable.ic_mark), mainExecutor,
            ) {}
        }) { Text("Add the Quick Settings tile") }
    }

    @Composable
    private fun Speed() = Section("Speed") {
        Text("Your waiting time for each question: from the end of your spoken question, or without the time you spent drawing the box.")
        val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        timings.forEach {
            Column {
                Text("${seconds(it.waited)} · ${it.network} · ${format.format(Date(it.at))}")
                Text(
                    "screenshot ${seconds(it.capture)}, preparing ${seconds(it.prepare)}, " +
                        "Claude ${seconds(it.firstWord - it.prepare)}, ${it.kilobytes} KB sent",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
