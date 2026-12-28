package io.github.wuttttta.fastlearn

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlin.concurrent.thread

/** Reading a file goes on when the screen turns, so its state lives outside the screen. */
object Import {
    /** What is being read now, in words. */
    var busy by mutableStateOf<String?>(null)
    var problem by mutableStateOf<String?>(null)
    /** Too long to use whole: the user has to choose pages. Belongs to [draftFor]. */
    var draft by mutableStateOf<Draft?>(null)
    var draftFor = ""

    fun start(context: Context, subjects: Subjects, id: String, uri: Uri) {
        if (busy != null) return
        busy = "Reading the file…"
        problem = null
        val app = context.applicationContext
        thread(name = "import") {
            try {
                val read = MaterialReader.read(app, uri) { page, of -> busy = "Reading page $page of $of…" }
                val text = read.text()
                if (text.length <= (subjects.get(id)?.room ?: 0)) {
                    subjects.addMaterial(id, read.name, text)
                    Website.of(app).changedHere(id)
                } else {
                    draftFor = id
                    draft = read
                }
            } catch (e: Unreadable) {
                problem = e.message
            } finally {
                busy = null
            }
        }
    }
}

/** Part of the app's first page: choose what the questions are about. */
@Composable
fun SubjectChooser(store: Store, website: Website, open: (String) -> Unit) {
    AppState.subjectsVersion
    var chosen by remember { mutableStateOf(store.subject) }
    var naming by rememberSaveable { mutableStateOf(false) }
    fun choose(id: String?) {
        store.subject = id
        chosen = id
    }

    Text("Give Claude your own material and let it remember how you are doing. Choose a subject before you start listening.")
    @Composable
    fun Choice(id: String?, name: String) = Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).selectable(chosen == id, role = Role.RadioButton) { choose(id) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RadioButton(chosen == id, null)
            Text(name)
        }
        if (id != null) TextButton({ open(id) }) { Text("Details") }
    }
    Column {
        val all = store.subjects.all()
        if (all.isNotEmpty()) Choice(null, "No subject: nothing is remembered")
        all.forEach { Choice(it.id, it.name) }
    }
    Button({ naming = true }) { Text("New subject") }
    if (naming) {
        NameDialog("New subject", "Subject name", "", { naming = false }) { name ->
            val id = store.subjects.create(name)
            choose(id)
            website.changedHere(id)
            open(id)
        }
    }
}

@Composable
private fun NameDialog(title: String, label: String, start: String, close: () -> Unit, done: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(start) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Field(name, { name = it }, label, Modifier.fillMaxWidth(), oneLine = true) },
        confirmButton = { TextButton({ close(); done(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
private fun Field(value: String, change: (String) -> Unit, label: String, modifier: Modifier, oneLine: Boolean = false, numbers: Boolean = false, secret: Boolean = false) =
    OutlinedTextField(
        value, change, modifier.semantics { contentDescription = label }, label = { Text(label) }, singleLine = oneLine,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = when {
            numbers -> KeyboardOptions(keyboardType = KeyboardType.Number)
            secret -> KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
            else -> KeyboardOptions.Default
        },
    )

@Composable
private fun Part(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    content()
}

/** Optional: the same subjects on a website, where they can be edited at the same time. */
@Composable
fun WebsitePart(website: Website, visit: (String) -> Unit) {
    var link by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val host = website.host
    if (host != null) {
        Text("Connected to $host. What you change there counts from your next question on, and what you or Claude write here appears there.")
        website.trouble?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ visit(host) }) { Text("Open the website") }
            TextButton({ website.disconnect(); message = null }) { Text("Disconnect") }
        }
    } else {
        Text(
            "Optional: write and correct your notes on a website while Fastlearn uses them. Paste the private link for Fastlearn here. " +
                "Your subjects, with their material and notes, are then kept on that website as well as on this phone.",
        )
        Field(link, { link = it; message = null }, "Private link", Modifier.fillMaxWidth(), oneLine = true, secret = true)
        Button({
            message = "Connecting…"
            website.connect(link) { problem, badLink ->
                message = problem
                // The text is hidden, so a second link would be pasted behind the bad one without anyone noticing.
                if (problem == null || badLink) link = ""
            }
        }, enabled = link.isNotBlank() && !website.connecting) { Text("Connect") }
    }
    message?.let { Text(it) }
}

/** Tells the screen and the website about a change made on this phone. */
private fun Website.changedHere(id: String, now: Boolean = true) {
    AppState.subjectsChanged()
    changed(id, now)
}

/** Everything about one subject. While the page is [visible], it shows changes on the website as they are made. */
@Composable
fun SubjectPage(store: Store, claude: Claude, website: Website, id: String, visible: Boolean, back: () -> Unit) {
    AppState.subjectsVersion
    DisposableEffect(id, visible, website.host) {
        val following = if (visible) website.follow(id) else null
        onDispose { following?.close() }
    }
    val subject = store.subjects.get(id)
    if (subject == null) { // just deleted
        LaunchedEffect(id) { back() }
        return
    }
    BackHandler(onBack = back)
    TextButton(back) { Text("‹ Back") }
    Text(subject.name, style = MaterialTheme.typography.headlineMedium)
    if (subject.apart && website.host != null) Apart(store.subjects, website, subject)
    About(store.subjects, website, subject)
    MyNotes(store.subjects, website, subject)
    MaterialPart(store.subjects, website, subject)
    NotesPart(store, claude, website, subject)
    Manage(store, website, subject, back)
}

@Composable
private fun Apart(subjects: Subjects, website: Website, subject: Subject) {
    Text("This subject was deleted on ${website.host}. It is only on this phone now.")
    Button({
        subjects.unlink(subject.id, apart = false)
        website.changedHere(subject.id)
    }) { Text("Put it on the website again") }
}

@Composable
private fun About(subjects: Subjects, website: Website, subject: Subject) = Part("What Claude should know") {
    var about by rememberSaveable(subject.id) { mutableStateOf(subject.about) }
    var stored by rememberSaveable(subject.id) { mutableStateOf(subject.about) }
    if (subject.about != stored) { // changed on the website
        stored = subject.about
        about = subject.about
    }
    Field(about, {
        about = it
        stored = it
        subjects.describe(subject.id, it)
        website.changedHere(subject.id, now = false)
    }, "About you", Modifier.fillMaxWidth())
    Text("For example: your level, what you are working towards, when the exam is, how you like things explained.", style = MaterialTheme.typography.bodySmall)
}

/** The user's own page. Claude writes on it only when asked to. */
@Composable
private fun MyNotes(subjects: Subjects, website: Website, subject: Subject) = Part("My notes") {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    /** The page as it was when the editing began. */
    var seen by rememberSaveable { mutableStateOf("") }
    val draft = editing
    if (draft != null) {
        Field(draft, { editing = it }, "My notes", Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                subjects.saveMine(subject.id, seen, draft)
                website.changedHere(subject.id)
                editing = null
            }) { Text("Save my notes") }
            TextButton({ editing = null }) { Text("Cancel") }
        }
        return@Part
    }
    if (subject.mine.isBlank()) {
        Text("Your own page. During a session, say \"write that down\" and Claude adds it here. You can also ask it to correct or remove something.")
    } else {
        SelectionContainer { Text(subject.mine) }
    }
    TextButton({ seen = subject.mine; editing = subject.mine }) { Text(if (subject.mine.isBlank()) "Start writing" else "Edit my notes") }
}

@Composable
private fun MaterialPart(subjects: Subjects, website: Website, subject: Subject) = Part("Your material") {
    val context = LocalContext.current
    var pasting by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Import.start(context, subjects, subject.id, uri)
    }
    subject.materials.forEach {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(it.name, Modifier.weight(1f))
            TextButton({ subjects.removeMaterial(subject.id, it.id); website.changedHere(subject.id) }) { Text("Remove") }
        }
    }
    Text(
        if (subject.materials.isEmpty()) {
            "Notes, a chapter, a list of topics: Claude uses them when it answers. There is room for about 80 full pages."
        } else {
            "${percent(subject.used)} of the room is used."
        },
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ pick.launch(arrayOf("*/*")) }, enabled = Import.busy == null) { Text("Add a file") }
        TextButton({ pasting = true }) { Text("Paste text") }
    }
    Import.busy?.let { Text(it) }
    Import.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    if (pasting) PasteDialog(subjects, website, subject) { pasting = false }
    Import.draft?.takeIf { Import.draftFor == subject.id }?.let { PagesDialog(subjects, website, subject, it) }
}

@Composable
private fun PasteDialog(subjects: Subjects, website: Website, subject: Subject, close: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    val fits = text.length <= subject.room
    AlertDialog(
        onDismissRequest = {}, // a touch outside must not lose the text
        title = { Text("Paste text") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(name, { name = it }, "Title", Modifier.fillMaxWidth(), oneLine = true)
                Field(text, { text = it }, "Text", Modifier.fillMaxWidth().heightIn(max = 260.dp))
                if (!fits) Text("Too long: this needs ${percent(text.length)} of the room and ${percent(subject.room)} is free.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton({
                subjects.addMaterial(subject.id, name.trim().ifEmpty { "Pasted text" }, text)
                website.changedHere(subject.id)
                close()
            }, enabled = text.isNotBlank() && fits) { Text("Add") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

/** For a file that doesn't fit whole. */
@Composable
private fun PagesDialog(subjects: Subjects, website: Website, subject: Subject, draft: Draft) {
    val room = subject.room
    var from by remember(draft) { mutableStateOf("1") }
    var to by remember(draft) { mutableStateOf(draft.lastThatFits(1, room).toString()) }
    val first = from.toIntOrNull()?.takeIf { it in 1..draft.pages.size }
    val last = to.toIntOrNull()?.takeIf { first != null && it in first..draft.pages.size }
    val limit = remember(draft, first, room) { first?.let { draft.lastThatFits(it, room) } ?: 0 }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Which ${draft.unit}s?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("“${draft.name}” is too long to use whole. It has ${draft.pages.size} ${draft.unit}s. Choose the ones you are working on; you can change them later.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(from, { from = it }, "From", Modifier.weight(1f), oneLine = true, numbers = true)
                    Field(to, { to = it }, "To", Modifier.weight(1f), oneLine = true, numbers = true)
                }
                Text(
                    when {
                        first == null -> "The file has ${draft.unit}s 1 to ${draft.pages.size}."
                        limit == 0 -> "Not even this ${draft.unit} fits. Remove some other material first."
                        else -> "Starting at ${draft.unit} $first, there is room up to ${draft.unit} $limit."
                    },
                )
            }
        },
        confirmButton = {
            TextButton({
                if (first != null && last != null) {
                    subjects.addMaterial(subject.id, "${draft.name}, ${draft.unit}s $first–$last", draft.text(first, last))
                    website.changedHere(subject.id)
                }
                Import.draft = null
            }, enabled = first != null && last != null && last <= limit) { Text("Add") }
        },
        dismissButton = { TextButton({ Import.draft = null }) { Text("Cancel") } },
    )
}

@Composable
private fun NotesPart(store: Store, claude: Claude, website: Website, subject: Subject) = Part("Learning notes") {
    val subjects = store.subjects
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val draft = editing
    if (draft != null) {
        Field(draft, { editing = it }, "Notes", Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ subjects.saveNotes(subject.id, draft); website.changedHere(subject.id); editing = null }) { Text("Save") }
            TextButton({ editing = null }) { Text("Cancel") }
        }
        return@Part
    }
    if (subject.notes.isBlank()) {
        Text("After each session Claude writes here what you asked, what was difficult and what you understand now, and reads it before the next one.")
    } else {
        SelectionContainer { Text(subject.notes) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ editing = subject.notes }) { Text(if (subject.notes.isBlank()) "Write them yourself" else "Edit") }
        if (subjects.hasEarlierNotes(subject.id)) {
            TextButton({ subjects.undoNotes(subject.id); website.changedHere(subject.id) }) { Text("Undo last change") }
        }
    }
    val waiting = subjects.waiting(subject.id).size
    if (waiting > 0) {
        Text(if (waiting == 1) "One question is not in the notes yet." else "$waiting questions are not in the notes yet.")
        TextButton({
            message = "Writing…"
            Notetaker(subjects, store, claude, website).update(subject.id) { message = it?.text }
        }) { Text("Add them now") }
    }
    message?.let { Text(it) }
}

@Composable
private fun Manage(store: Store, website: Website, subject: Subject, back: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ naming = true }) { Text("Rename") }
        TextButton({ asking = true }) { Text("Delete subject", color = MaterialTheme.colorScheme.error) }
    }
    if (naming) {
        NameDialog("Rename", "Subject name", subject.name, { naming = false }) {
            store.subjects.rename(subject.id, it)
            website.changedHere(subject.id)
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Delete “${subject.name}”?") },
            text = { Text("Its material and notes are deleted for good, from this phone" + (website.host?.takeIf { !subject.apart }?.let { " and from $it" } ?: "") + ".") },
            confirmButton = {
                TextButton({
                    if (store.subject == subject.id) store.subject = null
                    store.subjects.delete(subject.id)
                    asking = false
                    back()
                    AppState.subjectsChanged()
                    website.refresh()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ asking = false }) { Text("Cancel") } },
        )
    }
}

private fun percent(length: Int) = "${(length * 100L / Subjects.ROOM).coerceAtLeast(if (length > 0) 1 else 0)}%"
