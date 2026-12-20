package com.narra.reader.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.narra.reader.data.Book
import com.narra.reader.playback.PlayerState

fun coverColors(seed: String): List<Color> {
    val hue = ((seed.hashCode() and 0x7FFFFFFF) % 360).toFloat()
    return listOf(
        Color.hsv(hue, 0.52f, 0.62f),
        Color.hsv((hue + 38f) % 360f, 0.66f, 0.30f)
    )
}

@Composable
fun BookCover(title: String, author: String, modifier: Modifier = Modifier, corner: Dp = 14.dp, showText: Boolean = true) {
    val colors = remember(title) { coverColors(title) }
    Box(
        modifier = modifier
            .aspectRatio(0.69f)
            .clip(RoundedCornerShape(corner))
            .background(Brush.linearGradient(colors))
    ) {
        // A soft highlight along the spine.
        Box(
            Modifier
                .fillMaxHeight()
                .width(if (showText) 10.dp else 4.dp)
                .background(Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.Transparent)))
        )
        if (showText) {
            Column(
                modifier = Modifier.fillMaxSize().padding(start = 18.dp, end = 12.dp, top = 16.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                    lineHeight = 21.sp,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis
                )
                if (author.isNotBlank()) {
                    Text(
                        text = author,
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun LibraryScreen(
    books: List<Book>,
    progress: Map<String, Float>,
    player: PlayerState,
    onOpen: (String) -> Unit,
    onAdd: () -> Unit,
    onDelete: (Book) -> Unit,
    onTogglePlay: () -> Unit
) {
    var pendingDelete by remember { mutableStateOf<Book?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            if (books.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = onAdd,
                    icon = { Icon(NarraIcons.Add, contentDescription = null) },
                    text = { Text("Add book") },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            }
        },
        bottomBar = {
            val playingId = player.bookId
            if (playingId != null) {
                MiniPlayer(player = player, onOpen = { onOpen(playingId) }, onTogglePlay = onTogglePlay)
            }
        }
    ) { padding ->
        if (books.isEmpty()) {
            EmptyLibrary(padding, onAdd)
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(148.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = padding.calculateTopPadding() + 12.dp,
                    bottom = padding.calculateBottomPadding() + 96.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.padding(top = 12.dp, bottom = 6.dp)) {
                        Text("Narra", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onBackground)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (books.size == 1) "1 book, ready to listen" else "${books.size} books, ready to listen",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                items(books, key = { it.id }) { book ->
                    BookCard(
                        book = book,
                        fraction = progress[book.id] ?: 0f,
                        onClick = { onOpen(book.id) },
                        onLongClick = { pendingDelete = book }
                    )
                }
            }
        }
    }

    val doomed = pendingDelete
    if (doomed != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove this book?") },
            text = { Text("\u201C${doomed.title}\u201D will be removed from Narra. The original file on your phone is not touched.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    onDelete(doomed)
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun BookCard(book: Book, fraction: Float, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column {
        BookCover(
            title = book.title,
            author = book.author,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = book.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val percent = (fraction * 100).toInt().coerceIn(0, 100)
        val language = if (book.lang == "es") "Espa\u00F1ol" else "English"
        Text(
            text = if (percent > 0) "$percent% \u00B7 $language" else "New \u00B7 $language",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            gapSize = 0.dp,
            drawStopIndicator = {}
        )
    }
}

@Composable
private fun EmptyLibrary(padding: PaddingValues, onAdd: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(96.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(NarraIcons.Waves, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp))
        }
        Spacer(Modifier.height(28.dp))
        Text("Narra", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Add a book and listen to it in a natural voice. Everything happens on your phone, even offline.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = onAdd, contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp)) {
            Icon(NarraIcons.Add, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("Add your first book")
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = "PDF \u00B7 EPUB \u00B7 MOBI \u00B7 AZW3 \u00B7 TXT",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MiniPlayer(player: PlayerState, onOpen: () -> Unit, onTogglePlay: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BookCover(title = player.title, author = "", modifier = Modifier.height(48.dp), corner = 6.dp, showText = false)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = player.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (player.playing) "Playing" else "Paused",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onTogglePlay) {
                if (player.preparing && player.playing) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = if (player.playing) NarraIcons.Pause else NarraIcons.Play,
                        contentDescription = if (player.playing) "Pause" else "Play",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
