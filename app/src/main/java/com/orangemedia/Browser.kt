package com.orangemedia

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class SortBy(val label: String) { NAME("Name"), DATE("Date added"), SIZE("Size"), DURATION("Duration") }

class BrowserAction(
    val label: String,
    val icon: ImageVector,
    val needsSingle: Boolean = false,
    val onClick: (List<UiItem>) -> Unit,
)

private class MenuCallbacks(
    val onSelect: () -> Unit, val onRename: () -> Unit, val onDetails: () -> Unit, val onDelete: () -> Unit,
)

private fun Modifier.glass(selected: Boolean, shape: Shape): Modifier = composed {
    val a by animateFloatAsState(if (selected) 1f else 0f, label = "glass")
    this
        .drawWithContent {
            drawContent()
            if (a > 0f) {
                drawRect(Brush.verticalGradient(listOf(Orange.copy(alpha = 0.38f * a), Orange.copy(alpha = 0.08f * a))))
            }
        }
        .then(if (a > 0.01f) Modifier.border(2.dp, Orange.copy(alpha = a), shape) else Modifier)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaBrowser(
    items: List<UiItem>,
    loading: Boolean,
    emptyText: String,
    thumb: suspend (UiItem) -> Bitmap?,
    onRefresh: () -> Unit,
    onOpen: (UiItem) -> Unit,
    onRename: (UiItem) -> Unit,
    onDetails: (UiItem) -> Unit,
    onDelete: (List<UiItem>) -> Unit,
    modifier: Modifier = Modifier,
    extraActions: List<BrowserAction> = emptyList(),
) {
    var query by rememberSaveable { mutableStateOf("") }
    var sortBy by rememberSaveable { mutableStateOf(SortBy.DATE) }
    var asc by rememberSaveable { mutableStateOf(false) }
    var grid by rememberSaveable { mutableStateOf(true) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var sortMenu by remember { mutableStateOf(false) }

    val shown = remember(items, query, sortBy, asc) {
        val f = if (query.isBlank()) items else items.filter { it.name.contains(query.trim(), ignoreCase = true) }
        val base: Comparator<UiItem> = when (sortBy) {
            SortBy.NAME -> compareBy<UiItem, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
            SortBy.DATE -> compareBy<UiItem> { it.addedMs }
            SortBy.SIZE -> compareBy<UiItem> { it.size }
            SortBy.DURATION -> compareBy<UiItem> { it.durationMs }
        }
        f.sortedWith(if (asc) base else base.reversed())
    }
    val keys = remember(items) { items.map { it.key }.toSet() }
    val sel = selected.filter { it in keys }.toSet()
    val selItems = items.filter { it.key in sel }
    val selecting = sel.isNotEmpty()
    fun toggle(k: String) { selected = if (k in sel) sel - k else sel + k }

    BackHandler(selecting) { selected = emptySet() }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Search") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Clear") } },
                    shape = RoundedCornerShape(26.dp), modifier = Modifier.weight(1f),
                )
                Box {
                    IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort", tint = Orange) }
                    DropdownMenu(sortMenu, { sortMenu = false }, modifier = Modifier.background(Color(0xFF111111))) {
                        SortBy.values().forEach { s ->
                            DropdownMenuItem(
                                text = {
                                    val arrow = if (s == sortBy) (if (asc) "  ↑" else "  ↓") else ""
                                    Text(s.label + arrow, color = if (s == sortBy) Orange else Color.White)
                                },
                                onClick = { if (s == sortBy) asc = !asc else { sortBy = s; asc = s == SortBy.NAME }; sortMenu = false },
                            )
                        }
                    }
                }
                IconButton(onClick = { grid = !grid }) {
                    Icon(if (grid) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView, "Layout", tint = Orange)
                }
                IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, "Refresh", tint = Orange) }
            }

            when {
                loading && items.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Orange) }
                shown.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { Text(emptyText, color = TextDim) }
                else -> {
                    val bottomPad = if (selecting) 190.dp else 12.dp
                    fun menuFor(it: UiItem) = MenuCallbacks(
                        onSelect = { selected = sel + it.key }, onRename = { onRename(it) },
                        onDetails = { onDetails(it) }, onDelete = { onDelete(listOf(it)) },
                    )
                    if (grid) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(150.dp),
                            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 6.dp, bottom = bottomPad),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(shown, key = { it.key }) { item ->
                                GridTile(item, item.key in sel, selecting, thumb,
                                    onClick = { if (selecting) toggle(item.key) else onOpen(item) },
                                    onLong = { toggle(item.key) }, menu = menuFor(item))
                            }
                        }
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 6.dp, bottom = bottomPad),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(shown, key = { it.key }) { item ->
                                ListRow(item, item.key in sel, selecting, thumb,
                                    onClick = { if (selecting) toggle(item.key) else onOpen(item) },
                                    onLong = { toggle(item.key) }, menu = menuFor(item))
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = selecting, modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
        ) {
            SelectionPanel(
                count = sel.size, totalBytes = selItems.sumOf { it.size },
                allSelected = shown.all { it.key in sel },
                onSelectAll = { selected = shown.map { it.key }.toSet() },
                onDeselectAll = { selected = emptySet() },
                actions = buildList {
                    add(BrowserAction("Rename", Icons.Filled.Edit, true) { onRename(it[0]) })
                    add(BrowserAction("Details", Icons.Filled.Info, true) { onDetails(it[0]) })
                    addAll(extraActions)
                    add(BrowserAction("Delete", Icons.Filled.Delete) { onDelete(it) })
                },
                selItems = selItems,
            )
        }
    }
}

@Composable
private fun SelectionPanel(
    count: Int, totalBytes: Long, allSelected: Boolean, onSelectAll: () -> Unit, onDeselectAll: () -> Unit,
    actions: List<BrowserAction>, selItems: List<UiItem>,
) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        Modifier.fillMaxWidth().padding(10.dp).clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xE61C1C1C), Color(0xE6000000))))
            .border(1.dp, Orange.copy(alpha = 0.7f), shape).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("$count selected", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(formatSize(totalBytes), color = Orange, fontSize = 14.sp)
            }
            TextButton(onClick = onSelectAll, enabled = !allSelected) { Text("Select all", color = if (allSelected) TextDim else Orange) }
            TextButton(onClick = onDeselectAll) { Text("Deselect all", color = Orange) }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            actions.forEach { a ->
                val enabled = !a.needsSingle || selItems.size == 1
                Column(
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled) { a.onClick(selItems) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val c = if (enabled) (if (a.label == "Delete") Color(0xFFFF5252) else Orange) else Color(0xFF555555)
                    Icon(a.icon, a.label, tint = c)
                    Text(a.label, fontSize = 11.sp, color = if (enabled) Color.White else Color(0xFF555555))
                }
            }
        }
    }
}

@Composable
private fun Thumb(item: UiItem, loader: suspend (UiItem) -> Bitmap?, modifier: Modifier) {
    var bmp by remember(item.key) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.key) { bmp = withContext(Dispatchers.IO) { runCatching { loader(item) }.getOrNull() } }
    Box(modifier.background(Color(0xFF151515)), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(if (item.isVideo) Icons.Filled.Videocam else Icons.Filled.MusicNote, null, tint = Orange.copy(alpha = 0.55f))
    }
}

@Composable
private fun CheckMark(selected: Boolean, selectionMode: Boolean, modifier: Modifier) {
    if (!selected && !selectionMode) return
    Box(modifier.size(24.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().border(2.dp, Color.White.copy(alpha = 0.6f), CircleShape))
        AnimatedVisibility(selected, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(Orange), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, null, tint = Color.Black, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun ItemMenuButton(m: MenuCallbacks, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }, modifier = Modifier.size(34.dp).background(Color(0x66000000), CircleShape)) {
            Icon(Icons.Filled.MoreVert, "Menu", tint = Color.White, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(open, { open = false }, modifier = Modifier.background(Color(0xFF111111))) {
            DropdownMenuItem(text = { Text("Select") }, onClick = { open = false; m.onSelect() })
            DropdownMenuItem(text = { Text("Rename") }, onClick = { open = false; m.onRename() })
            DropdownMenuItem(text = { Text("Details") }, onClick = { open = false; m.onDetails() })
            DropdownMenuItem(text = { Text("Delete", color = Color(0xFFFF5252)) }, onClick = { open = false; m.onDelete() })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridTile(
    item: UiItem, selected: Boolean, selectionMode: Boolean, thumb: suspend (UiItem) -> Bitmap?,
    onClick: () -> Unit, onLong: () -> Unit, menu: MenuCallbacks,
) {
    val scale by animateFloatAsState(if (selected) 0.94f else 1f, label = "scale")
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape).background(Color(0xFF0E0E0E)).glass(selected, shape)
            .combinedClickable(onClick = onClick, onLongClick = onLong)
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(1.4f)) {
                Thumb(item, thumb, Modifier.fillMaxSize())
                if (item.durationMs > 0) {
                    Text(
                        formatDuration(item.durationMs), fontSize = 10.sp,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp)
                            .background(Color(0xAA000000), RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            Column(Modifier.padding(8.dp)) {
                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                Text("${item.ext} · ${formatSize(item.size)}", color = TextDim, fontSize = 11.sp)
            }
        }
        CheckMark(selected, selectionMode, Modifier.align(Alignment.TopStart).padding(8.dp))
        ItemMenuButton(menu, Modifier.align(Alignment.TopEnd).padding(4.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListRow(
    item: UiItem, selected: Boolean, selectionMode: Boolean, thumb: suspend (UiItem) -> Bitmap?,
    onClick: () -> Unit, onLong: () -> Unit, menu: MenuCallbacks,
) {
    val scale by animateFloatAsState(if (selected) 0.985f else 1f, label = "scale")
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape).background(Color(0xFF0E0E0E)).glass(selected, shape)
            .combinedClickable(onClick = onClick, onLongClick = onLong).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(10.dp))) {
            Thumb(item, thumb, Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
            Text("${item.ext} · ${formatSize(item.size)} · ${formatDuration(item.durationMs)}", color = TextDim, fontSize = 12.sp)
            Text(formatDate(item.addedMs), color = TextDim, fontSize = 11.sp)
        }
        CheckMark(selected, selectionMode, Modifier.padding(end = 6.dp))
        ItemMenuButton(menu, Modifier)
    }
}
