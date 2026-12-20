package com.narra.reader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.narra.reader.data.ImportState
import com.narra.reader.data.Library
import com.narra.reader.playback.PlaybackService
import com.narra.reader.playback.PlayerHub
import com.narra.reader.ui.LibraryScreen
import com.narra.reader.ui.NarraTheme
import com.narra.reader.ui.PlayerScreen
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val incoming = MutableStateFlow<Uri?>(null)

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            handleIntent(intent)
            askForNotifications()
        }
        setContent {
            NarraTheme {
                val uri by incoming.collectAsStateWithLifecycle()
                NarraApp(incoming = uri, onIncomingHandled = { incoming.value = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val data = intent.data
            if (data != null) incoming.value = data
        }
    }

    /** Lets the lock-screen player show on Android 13 and newer. Asked once. */
    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val prefs = getSharedPreferences("narra", MODE_PRIVATE)
        if (!granted && !prefs.getBoolean("asked_notifications", false)) {
            prefs.edit().putBoolean("asked_notifications", true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun NarraApp(incoming: Uri?, onIncomingHandled: () -> Unit) {
    val context = LocalContext.current
    val library = remember { Library.get(context) }
    val books by library.books.collectAsStateWithLifecycle()
    val progress by library.progress.collectAsStateWithLifecycle()
    val importState by library.importState.collectAsStateWithLifecycle()
    val player by PlayerHub.state.collectAsStateWithLifecycle()
    var openId by rememberSaveable { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) library.importBook(uri)
    }

    LaunchedEffect(incoming) {
        if (incoming != null) {
            library.importBook(incoming)
            onIncomingHandled()
        }
    }
    LaunchedEffect(importState) {
        val state = importState
        if (state is ImportState.Done) {
            openId = state.bookId
            library.clearImportState()
        }
    }

    BackHandler(enabled = openId != null) { openId = null }

    Surface(color = MaterialTheme.colorScheme.background) {
        Crossfade(targetState = openId, label = "screen") { id ->
            if (id == null) {
                LibraryScreen(
                    books = books,
                    progress = progress,
                    player = player,
                    onOpen = { openId = it },
                    onAdd = { picker.launch(arrayOf("*/*")) },
                    onDelete = { book ->
                        PlaybackService.send(context, PlaybackService.ACTION_CLOSE_BOOK) {
                            putExtra(PlaybackService.EXTRA_BOOK, book.id)
                        }
                        library.delete(book.id)
                    },
                    onTogglePlay = { PlaybackService.send(context, PlaybackService.ACTION_TOGGLE) }
                )
            } else {
                PlayerScreen(bookId = id, onBack = { openId = null })
            }
        }
    }

    when (val state = importState) {
        is ImportState.Working -> Dialog(
            onDismissRequest = { },
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
        ) {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(horizontal = 24.dp, vertical = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.width(18.dp))
                    Text(
                        text = "Preparing \u201C${state.name}\u201D\u2026",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        is ImportState.Failed -> AlertDialog(
            onDismissRequest = { library.clearImportState() },
            title = { Text("Couldn\u2019t add this book") },
            text = { Text(state.message) },
            confirmButton = { TextButton(onClick = { library.clearImportState() }) { Text("OK") } }
        )
        else -> Unit
    }
}
