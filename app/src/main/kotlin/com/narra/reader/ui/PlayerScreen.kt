package com.narra.reader.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.narra.reader.data.BookContent
import com.narra.reader.data.Library
import com.narra.reader.playback.PlaybackService
import com.narra.reader.playback.PlayerHub
import com.narra.reader.tts.TtsEngine
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Sheet { Chapters, Voice, Speed, Sleep }

@Composable
fun PlayerScreen(bookId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val library = remember { Library.get(context) }
    val books by library.books.collectAsStateWithLifecycle()
    val hub by PlayerHub.state.collectAsStateWithLifecycle()
    val book = books.firstOrNull { it.id == bookId }

    val content by produceState<BookContent?>(initialValue = null, bookId) {
        value = withContext(Dispatchers.IO) {
            try {
                library.content(bookId)
            } catch (e: Exception) {
                null
            }
        }
    }
    val savedSegment = remember(bookId) { library.savedSegment(bookId) }
    var sheet by remember { mutableStateOf<Sheet?>(null) }

    LaunchedEffect(bookId) {
        PlaybackService.send(context, PlaybackService.ACTION_OPEN) { putExtra(PlaybackService.EXTRA_BOOK, bookId) }
    }
    if (book == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val active = hub.bookId == bookId
    val segment = if (active) hub.segment else savedSegment
    val playing = active && hub.playing
    val preparing = active && hub.preparing && hub.playing
    val lang = if (active) hub.lang else book.lang
    val voice = if (active) hub.voice else library.voiceFor(book.lang)
    val speed = hub.speed
    val engine = hub.engine
    val data = content

    fun send(action: String, configure: android.content.Intent.() -> Unit = {}) =
        PlaybackService.send(context, action, configure)

    fun seek(target: Int, play: Boolean) {
        PlaybackService.send(context, PlaybackService.ACTION_OPEN) {
            putExtra(PlaybackService.EXTRA_BOOK, bookId)
            putExtra(PlaybackService.EXTRA_SEGMENT, target)
            putExtra(PlaybackService.EXTRA_PLAY, play)
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Top bar
        Row(
            modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(NarraIcons.Back, contentDescription = "Back to library", tint = MaterialTheme.colorScheme.onBackground)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (book.author.isNotBlank()) {
                    Text(
                        text = book.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(onClick = { sheet = Sheet.Chapters }) {
                Icon(NarraIcons.Chapters, contentDescription = "Chapters", tint = MaterialTheme.colorScheme.onBackground)
            }
        }

        // The text, with the sentence being read highlighted
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (data == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                ReadingText(
                    content = data,
                    segment = segment,
                    initialSegment = savedSegment,
                    onTapSentence = { index -> seek(index, true) }
                )
            }
        }

        // Controls
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 14.dp)) {
                val count = data?.segments?.size ?: 0
                val error = if (active) hub.error else null
                if (error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(6.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = data?.chapterTitleAt(segment) ?: "",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = if (data == null) "" else progressLabel(data, segment, speed),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }

                var dragValue by remember { mutableStateOf<Float?>(null) }
                Slider(
                    value = dragValue ?: segment.toFloat(),
                    onValueChange = { dragValue = it },
                    onValueChangeFinished = {
                        val target = dragValue
                        if (target != null) seek(target.roundToInt(), playing)
                        dragValue = null
                    },
                    valueRange = 0f..maxOf(1, count - 1).toFloat(),
                    enabled = count > 1,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { send(PlaybackService.ACTION_PREVIOUS_CHAPTER) }) {
                        Icon(NarraIcons.PreviousChapter, contentDescription = "Previous chapter", tint = MaterialTheme.colorScheme.onSurface)
                    }
                    IconButton(onClick = { send(PlaybackService.ACTION_PREVIOUS) }, modifier = Modifier.size(52.dp)) {
                        Icon(NarraIcons.Rewind, contentDescription = "Back one sentence", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(30.dp))
                    }
                    Surface(
                        onClick = { send(PlaybackService.ACTION_TOGGLE) },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(72.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (preparing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(30.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 3.dp
                                )
                            } else {
                                Icon(
                                    imageVector = if (playing) NarraIcons.Pause else NarraIcons.Play,
                                    contentDescription = if (playing) "Pause" else "Play",
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                        }
                    }
                    IconButton(onClick = { send(PlaybackService.ACTION_NEXT) }, modifier = Modifier.size(52.dp)) {
                        Icon(NarraIcons.Forward, contentDescription = "Forward one sentence", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(30.dp))
                    }
                    IconButton(onClick = { send(PlaybackService.ACTION_NEXT_CHAPTER) }) {
                        Icon(NarraIcons.NextChapter, contentDescription = "Next chapter", tint = MaterialTheme.colorScheme.onSurface)
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val voiceName = TtsEngine.voiceName(engine, lang, voice)
                    Pill(
                        label = formatSpeed(speed),
                        icon = null,
                        highlighted = false,
                        modifier = Modifier.weight(1f),
                        onClick = { sheet = Sheet.Speed }
                    )
                    Pill(
                        label = "$voiceName \u00B7 ${lang.uppercase()}",
                        icon = NarraIcons.Waves,
                        highlighted = false,
                        modifier = Modifier.weight(1.5f),
                        onClick = { sheet = Sheet.Voice }
                    )
                    val sleepMode = if (active) hub.sleepMode else 0
                    Pill(
                        label = when {
                            sleepMode > 0 -> "$sleepMode min"
                            sleepMode == -1 -> "Chapter"
                            else -> "Sleep"
                        },
                        icon = NarraIcons.Moon,
                        highlighted = sleepMode != 0,
                        modifier = Modifier.weight(1f),
                        onClick = { sheet = Sheet.Sleep }
                    )
                }
            }
        }
    }

    when (sheet) {
        Sheet.Chapters -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            SheetTitle("Chapters")
            val titles = data?.chapterTitles ?: emptyList()
            val currentChapter = data?.chapterOf(segment) ?: 0
            LazyColumn(
                state = rememberLazyListState(initialFirstVisibleItemIndex = (currentChapter - 2).coerceAtLeast(0)),
                contentPadding = PaddingValues(bottom = 32.dp)
            ) {
                items(titles.size) { index ->
                    SheetRow(
                        title = titles[index],
                        subtitle = null,
                        selected = index == currentChapter,
                        onClick = {
                            val start = data?.chapterStarts?.getOrNull(index)
                            if (start != null) seek(start, playing)
                            sheet = null
                        }
                    )
                }
            }
        }
        Sheet.Voice -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            SheetTitle("Voice")
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((code, label) in TtsEngine.ENGINES) {
                    Pill(
                        label = label,
                        icon = null,
                        highlighted = code == engine,
                        modifier = Modifier.weight(1f),
                        onClick = { send(PlaybackService.ACTION_ENGINE) { putExtra(PlaybackService.EXTRA_VALUE, code) } }
                    )
                }
            }
            Text(
                text = "Natural sounds the most human. If it stutters or leaves gaps on this phone, switch to Fast.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
            )
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((code, label) in TtsEngine.LANGUAGES) {
                    Pill(
                        label = label,
                        icon = null,
                        highlighted = code == lang,
                        modifier = Modifier.weight(1f),
                        onClick = { send(PlaybackService.ACTION_LANGUAGE) { putExtra(PlaybackService.EXTRA_VALUE, code) } }
                    )
                }
            }
            Text(
                text = "Pick the language the book is written in.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
            )
            val voiceOptions = TtsEngine.voices(engine, lang)
            LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                items(voiceOptions.size) { index ->
                    val option = voiceOptions[index]
                    SheetRow(
                        title = option.name,
                        subtitle = option.description,
                        selected = option.id == voice,
                        onClick = { send(PlaybackService.ACTION_VOICE) { putExtra(PlaybackService.EXTRA_VALUE, option.id) } }
                    )
                }
            }
        }
        Sheet.Speed -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            SheetTitle("Reading speed")
            var pending by remember { mutableStateOf(speed) }
            Text(
                text = formatSpeed(pending),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
            Slider(
                value = pending,
                onValueChange = { pending = (it * 20f).roundToInt() / 20f },
                onValueChangeFinished = { send(PlaybackService.ACTION_SPEED) { putExtra(PlaybackService.EXTRA_VALUE, pending) } },
                valueRange = 0.7f..2.0f,
                modifier = Modifier.padding(horizontal = 20.dp)
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 36.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (preset in listOf(0.8f, 1.0f, 1.2f, 1.5f, 2.0f)) {
                    Pill(
                        label = formatSpeed(preset),
                        icon = null,
                        highlighted = pending == preset,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            pending = preset
                            send(PlaybackService.ACTION_SPEED) { putExtra(PlaybackService.EXTRA_VALUE, preset) }
                        }
                    )
                }
            }
        }
        Sheet.Sleep -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            SheetTitle("Sleep timer")
            val sleepMode = if (active) hub.sleepMode else 0
            val options = listOf(0 to "Off", 15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes", 60 to "1 hour", -1 to "End of this chapter")
            Column(Modifier.padding(bottom = 32.dp)) {
                for ((mode, label) in options) {
                    SheetRow(
                        title = label,
                        subtitle = null,
                        selected = sleepMode == mode,
                        onClick = {
                            send(PlaybackService.ACTION_SLEEP) { putExtra(PlaybackService.EXTRA_VALUE, mode) }
                            sheet = null
                        }
                    )
                }
            }
        }
        null -> Unit
    }
}

@Composable
private fun ReadingText(content: BookContent, segment: Int, initialSegment: Int, onTapSentence: (Int) -> Unit) {
    val listState: LazyListState = rememberLazyListState(initialFirstVisibleItemIndex = (initialSegment - 1).coerceAtLeast(0))
    var follow by remember { mutableStateOf(true) }
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    val topOffset = with(LocalDensity.current) { 96.dp.roundToPx() }

    LaunchedEffect(dragged) {
        if (dragged) follow = false
    }
    LaunchedEffect(segment, follow) {
        if (follow && content.segments.isNotEmpty()) {
            listState.animateScrollToItem(segment.coerceIn(0, content.segments.size - 1), -topOffset)
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 26.dp, end = 26.dp, top = 12.dp, bottom = 260.dp)
        ) {
            items(count = content.segments.size) { index ->
                val item = content.segments[index]
                val isCurrent = index == segment
                val color by animateColorAsState(
                    targetValue = when {
                        isCurrent -> MaterialTheme.colorScheme.onBackground
                        index < segment -> MaterialTheme.colorScheme.onBackground.copy(alpha = 0.34f)
                        else -> MaterialTheme.colorScheme.onBackground.copy(alpha = 0.56f)
                    },
                    label = "sentence"
                )
                val interaction = remember { MutableInteractionSource() }
                Text(
                    text = item.text,
                    color = color,
                    fontFamily = FontFamily.Serif,
                    fontWeight = if (item.heading) FontWeight.SemiBold else FontWeight.Normal,
                    fontSize = if (item.heading) 25.sp else 20.sp,
                    lineHeight = if (item.heading) 32.sp else 30.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(interactionSource = interaction, indication = null) {
                            follow = true
                            onTapSentence(index)
                        }
                        .padding(
                            top = if (item.heading) 30.dp else if (item.paraStart) 18.dp else 3.dp,
                            bottom = if (item.heading) 6.dp else 3.dp
                        )
                )
            }
        }

        if (!follow) {
            Surface(
                onClick = { follow = true },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shadowElevation = 6.dp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(NarraIcons.ArrowDown, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Back to current sentence", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun Pill(label: String, icon: ImageVector?, highlighted: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (highlighted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        modifier = modifier.height(44.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SheetTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 14.dp)
    )
}

@Composable
private fun SheetRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else androidx.compose.ui.graphics.Color.Transparent)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (selected) {
            Spacer(Modifier.width(12.dp))
            Icon(NarraIcons.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
    }
}

private fun formatSpeed(speed: Float): String {
    val hundredths = (speed * 100).roundToInt()
    val whole = hundredths / 100
    val fraction = hundredths % 100
    val digits = if (fraction % 10 == 0) (fraction / 10).toString() else fraction.toString().padStart(2, '0')
    return "$whole.$digits\u00D7"
}

private fun progressLabel(content: BookContent, segment: Int, speed: Float): String {
    val total = content.totalChars
    if (total <= 0) return ""
    val done = content.charsBefore(segment)
    val percent = (done * 100L / total).toInt()
    // Roughly 900 characters a minute at normal speed.
    val minutes = ((total - done) / (900f * speed)).roundToInt()
    val left = when {
        minutes < 1 -> "almost done"
        minutes < 60 -> "$minutes min left"
        else -> "${minutes / 60} h ${minutes % 60} min left"
    }
    return "$percent% \u00B7 $left"
}
