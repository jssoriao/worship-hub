package dev.jssoriao.worshiphub.app.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.LocationDisabled
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jssoriao.worshiphub.app.AppModel
import dev.jssoriao.worshiphub.kit.isOnDevice
import dev.jssoriao.worshiphub.music.Analysis
import dev.jssoriao.worshiphub.music.Chart
import dev.jssoriao.worshiphub.music.ChordDisplay
import dev.jssoriao.worshiphub.music.SheetBlock
import dev.jssoriao.worshiphub.music.SheetItem
import dev.jssoriao.worshiphub.music.SheetRow
import dev.jssoriao.worshiphub.music.Sheets
import dev.jssoriao.worshiphub.music.Token
import dev.jssoriao.worshiphub.music.UnitId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import dev.jssoriao.worshiphub.app.ui.WorshipHubTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor

/** What the chart draws, built once per change of the files, the key or letters/numbers. */
private class Sheet(val blocks: List<SheetBlock>, val shown: Analysis?, val display: ChordDisplay) {
    val units: List<UnitId> = blocks.flatMap { b -> (0 until maxOf(1, b.rows.size)).map { UnitId(b.id, it) } }
    val index: Map<UnitId, Int> = units.withIndex().associate { it.value to it.index }
    val canFollow = blocks.any { it.t != null }
    fun block(id: Int) = blocks[id]
}

/** The chart's toolbar buttons: Follow (while the song plays here) and the View menu. */
@Composable
fun ChartActions(model: AppModel, state: ChartState, note: (String) -> Unit) {
    if (state.source == null) return
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val canFollow = remember(state.source) { (state.source as? Chart)?.sections?.any { it.t != null } ?: (state.source is Analysis) }
    if (state.isOpen && canFollow) {
        IconButton(
            onClick = { state.toggleFollow() },
            modifier = Modifier.semantics { stateDescription = if (state.follow) "On" else "Off" },
        ) {
            Icon(if (state.follow) Icons.Outlined.MyLocation else Icons.Outlined.LocationDisabled, contentDescription = if (state.follow) "Following the Song" else "Not Following")
        }
    }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.TextFields, contentDescription = "View") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // a choice closes the menu; the sizes leave it open, to step several times
            Choice("Letters", !state.numbers) { open = false; state.showNumbers(false) }
            Choice("Numbers", state.numbers, enabled = state.display.canNumber) { open = false; state.showNumbers(true) }
            HorizontalDivider()
            Choice("Scroll", !state.pages) { open = false; state.showPages(false) }
            Choice("Pages", state.pages) { open = false; state.showPages(true) }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Larger") }, enabled = state.scale < ChartState.MAX_SCALE, onClick = { state.resize(1.2f) })
            DropdownMenuItem(text = { Text("Smaller") }, enabled = state.scale > ChartState.MIN_SCALE, onClick = { state.resize(1 / 1.2f) })
            DropdownMenuItem(text = { Text("Normal Size") }, enabled = state.scale != 1f, onClick = { open = false; state.normalSize() })
            // a device song has no server copy to ask for
            if (!state.song.isOnDevice) {
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Refresh Song") }, enabled = !model.offline, leadingIcon = { Icon(Icons.Outlined.Refresh, null) }, onClick = {
                    open = false
                    scope.launch { note(model.refreshSong(state.song)) }
                })
            }
        }
    }
}

@Composable
private fun Choice(text: String, selected: Boolean, enabled: Boolean = true, choose: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        leadingIcon = { RadioButton(selected = selected, onClick = null, enabled = enabled) },
        enabled = enabled,
        onClick = choose,
    )
}

/**
 * A song's chart, in the key the song is played in (shared with the player), as letters or Nashville numbers. Drawn from
 * the song's analysis when an editor marked it ready for charts, else from its ChordPro chart. While the song plays: the
 * section being played has a bar down its side, the sung line a soft background and its words light up (always, also
 * with Follow off); with Follow on each section's top goes to the top of the screen and the sung line is kept in sight.
 */
@Composable
fun ChartPane(model: AppModel, state: ChartState, modifier: Modifier = Modifier, empty: (@Composable () -> Unit)? = null) {
    LaunchedEffect(state.song.id, model.chartRevision[state.song.id]) { state.load() }
    val source = state.source
    val plain = state.plainText
    if (source == null && plain != null) {
        PlainChart(plain, modifier)
        return
    }
    if (source == null) {
        when {
            state.loading -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = fillColor()) }
            state.problem != null -> {
                val scope = rememberCoroutineScope()
                CantLoad("the Chart", state.problem!!, modifier) { scope.launch { state.load() } }
            }
            else -> Empty("No Chart Yet", modifier = modifier, icon = Icons.Outlined.TextFields, actions = empty)
        }
        return
    }
    val key = state.shownKey
    val numbers = state.numbers
    // built once per change of what it is drawn from: building reads the whole analysis
    val sheet = remember(source, key, numbers) {
        val shown = state.shownAnalysis()
        Sheet(state.build(shown), shown, state.display)
    }
    var pinch by remember { mutableFloatStateOf(1f) }
    val scale = (state.scale * pinch).coerceIn(ChartState.MIN_SCALE, ChartState.MAX_SCALE)

    // what is being played, from the playhead: only these two change while it plays, not the sheet
    var nowBlock by remember { mutableStateOf<Int?>(null) }
    var nowLine by remember { mutableStateOf<UnitId?>(null) }
    LaunchedEffect(sheet, state.isOpen) {
        if (!state.isOpen) {
            nowBlock = null
            nowLine = null
            return@LaunchedEffect
        }
        snapshotFlow { Sheets.now(sheet.blocks, model.player.position) }.distinctUntilChanged().collect { (b, l) ->
            nowBlock = b
            nowLine = l
        }
    }

    var page by remember { mutableStateOf(0) }
    var pageCount by remember { mutableStateOf(1) }
    val unitPages = remember(sheet) { mutableStateMapOf<UnitId, Int>() }
    val turn = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    Column(modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth().clipToBounds().pointerInput(Unit) {
                // two fingers change the text size; one finger is left to the scroll
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var pinching = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            pinching = true
                            pinch *= event.calculateZoom()
                            event.changes.forEach { it.consume() }
                        }
                        if (event.changes.none { it.pressed }) break
                    }
                    if (pinching) {
                        state.pinched(pinch)
                        pinch = 1f
                    }
                }
            },
        ) {
            val railRoom = if (sheet.blocks.count { it.label.isNotEmpty() } >= 2) 40.dp else 0.dp
            if (state.pages) {
                TabletSheet {
                    PagedSheet(model, state, sheet, scale, railRoom, nowBlock, nowLine, page, turn, unitPages,
                        onPages = { pageCount = it },
                        settle = { page = it })
                }
            } else {
                ScrollSheet(model, state, sheet, scale, railRoom, nowBlock, nowLine)
            }
            SectionRail(sheet.blocks, Modifier.align(Alignment.CenterEnd).padding(end = 4.dp, top = 12.dp, bottom = 12.dp)) { block ->
                if (state.isOpen && state.follow && block.t != null) {
                    model.player.seek(block.t!!)
                } else if (state.pages) {
                    unitPages[UnitId(block.id, 0)]?.let { p -> scope.launch { turnTo(turn, p, page) { page = it } } }
                } else {
                    state.goTo = block.id
                }
            }
        }
        BottomBars(state, page, pageCount, pageTurn = { by ->
            val next = (page + by).coerceIn(0, pageCount - 1)
            scope.launch { turnTo(turn, next, page) { page = it } }
        })
    }

    // Pages: follow turns to the section's page, and to the next page when the sung line is there
    LaunchedEffect(nowBlock, nowLine, state.follow, state.pages) {
        if (!state.follow || !state.pages) return@LaunchedEffect
        val unit = nowLine?.takeIf { it.block == nowBlock } ?: nowBlock?.let { UnitId(it, 0) } ?: return@LaunchedEffect
        val p = unitPages[unit] ?: return@LaunchedEffect
        if (p != page) turnTo(turn, p, page) { page = it }
    }
}

private suspend fun turnTo(turn: Animatable<Float, *>, to: Int, from: Int, settle: (Int) -> Unit) {
    // the drag offset runs to the next page, then the page number changes (once, when it is there)
    turn.animateTo((from - to).toFloat())
    settle(to)
    turn.snapTo(0f)
}

@Composable
private fun ScrollSheet(model: AppModel, state: ChartState, sheet: Sheet, scale: Float, railRoom: androidx.compose.ui.unit.Dp, nowBlock: Int?, nowLine: UnitId?) {
    val list = rememberLazyListState()
    val density = LocalDensity.current
    var lastBlock by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(nowBlock, nowLine, state.follow) {
        if (!state.follow) return@LaunchedEffect
        val block = nowBlock ?: return@LaunchedEffect
        if (block != lastBlock) {
            lastBlock = block
            // a section starts: its top to the top of the screen
            sheet.index[UnitId(block, 0)]?.let { list.animateScrollToItem(it) }
            return@LaunchedEffect
        }
        // a section taller than the screen: the sung line comes up near the top before it would be hidden
        val line = nowLine?.takeIf { it.block == block } ?: return@LaunchedEffect
        val i = sheet.index[line] ?: return@LaunchedEffect
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == i }
        val bottom = info.viewportEndOffset - with(density) { 12.dp.toPx() }
        if (item == null || item.offset + item.size > bottom || item.offset < info.viewportStartOffset) {
            list.animateScrollToItem(i)
            list.animateScrollBy(-(info.viewportSize.height * 0.12f))
        }
    }
    LaunchedEffect(state.goTo) {
        val b = state.goTo ?: return@LaunchedEffect
        sheet.index[UnitId(b, 0)]?.let { list.animateScrollToItem(it) }
        state.goTo = null
    }
    LazyColumn(state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp + railRoom, top = 8.dp, bottom = 24.dp)) {
        items(sheet.units, key = { "${it.block}-${it.row}" }) { unit ->
            val block = sheet.block(unit.block)
            UnitView(model, state, sheet, block, unit, scale, current = state.isOpen && nowBlock == block.id, sung = state.isOpen && nowLine == unit,
                gapAbove = if (unit.row == 0 && unit.block > 0) 18.dp * scale else 0.dp)
        }
    }
}

/** One row of a block (the heading travels with the first), with the section's bar down its side. */
@Composable
private fun UnitView(
    model: AppModel,
    state: ChartState,
    sheet: Sheet,
    block: SheetBlock,
    unit: UnitId,
    scale: Float,
    current: Boolean,
    sung: Boolean,
    gapAbove: androidx.compose.ui.unit.Dp,
) {
    val bar = if (current) WorshipHubTheme.colors.highlight else MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.padding(top = gapAbove)) {
        // the bar runs the row's whole height
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(Modifier.width(if (current) 3.dp else 1.dp).fillMaxHeight().background(bar))
            Column(Modifier.padding(start = if (current) 8.dp else 10.dp, bottom = 6.dp * scale)) {
                if (unit.row == 0 && block.label.isNotEmpty()) Heading(block.label, scale, current, enabled = state.isOpen && block.t != null) { block.t?.let(state::playFrom) }
                block.rows.getOrNull(unit.row)?.let { item -> RowView(model, state, sheet, item, scale, sung) }
            }
        }
    }
}

@Composable
private fun Heading(label: String, scale: Float, current: Boolean, enabled: Boolean, play: () -> Unit) {
    Text(
        label.uppercase(),
        Modifier.heightIn(min = 28.dp).clickable(enabled = enabled, onClickLabel = "Play from here", onClick = play).padding(vertical = 4.dp),
        fontSize = (13 * scale).sp,
        fontWeight = FontWeight.SemiBold,
        color = if (current) WorshipHubTheme.colors.highlight else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun RowView(model: AppModel, state: ChartState, sheet: Sheet, item: SheetItem, scale: Float, sung: Boolean) {
    when (item) {
        is SheetItem.ChartRow -> LineView(item.line, sheet.display, scale)
        is SheetItem.AnalysisRow -> when (val row = item.row) {
            is SheetRow.Chords -> Box(Modifier.clickable(enabled = state.isOpen) { state.playFrom(row.t) }) {
                ChordRow(row.chords, row.starts, sheet.shown, scale)
            }
            is SheetRow.Line -> Box(Modifier.clickable(enabled = state.isOpen) { state.playFrom(row.t) }) {
                SungLine(model, row.tokens, sheet.shown, scale, sung)
            }
            is SheetRow.Section -> {}
        }
    }
}

/** chords: the brand as readable text (gold fails on the Light page) */
private val chordColor @Composable get() = WorshipHubTheme.colors.highlight

/** A ChordPro line: chords over the words. It wraps like text: every word is a piece, and a chord rides on the word it starts on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineView(line: List<dev.jssoriao.worshiphub.music.ChartSegment>, display: ChordDisplay, scale: Float) {
    val kind = Chart.kind(line)
    data class Piece(val chord: String, val tag: String?, val text: String)
    val pieces = remember(line, display) {
        val out = mutableListOf<Piece>()
        for (segment in line) {
            val chord = if (segment.chord.isEmpty()) "" else display.show(segment.chord, segment.key)
            val tag = if (segment.change == true) segment.key?.let(display::tag) else null
            // the chord sits on the first word; the other words of the segment wrap on their own
            val words = segment.text.split(" ")
            words.forEachIndexed { i, word ->
                val spaced = if (i < words.size - 1) "$word " else word
                if (i == 0) out.add(Piece(chord, tag, spaced)) else if (spaced.isNotEmpty()) out.add(Piece("", null, spaced))
            }
        }
        out
    }
    FlowRow(verticalArrangement = Arrangement.spacedBy((4 * scale).dp)) {
        for (piece in pieces) {
            Column {
                if (kind != Chart.LineKind.Words) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        piece.tag?.let { KeyTag(it, scale) }
                        Text(
                            if (piece.chord.isEmpty()) " " else piece.chord + if (kind == Chart.LineKind.Chords) "  " else " ",
                            fontSize = (15 * scale).sp, fontWeight = FontWeight.Bold, color = chordColor,
                        )
                    }
                }
                if (kind != Chart.LineKind.Chords) Text(piece.text.ifEmpty { " " }, fontSize = (17 * scale).sp)
            }
        }
    }
}

/** A row of chords with no words. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChordRow(names: List<String>, starts: List<Double>, shown: Analysis?, scale: Float) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy((14 * scale).dp), verticalArrangement = Arrangement.spacedBy((4 * scale).dp)) {
        names.forEachIndexed { k, name ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                shown?.keyMarker(starts[k])?.let { KeyTag(it.key, scale) }
                Text(name, fontSize = (15 * scale).sp, fontWeight = FontWeight.Bold, color = chordColor)
            }
        }
    }
}

/**
 * A sung line: chords over the letters they sit on. The line being sung has a soft background and its words light up as
 * they are sung: only this line reads the playhead, so the rest of the chart does not redraw while it plays.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SungLine(model: AppModel, tokens: List<Token>, shown: Analysis?, scale: Float, current: Boolean) {
    val position = if (current) model.player.position else -1.0
    Box(
        Modifier.fillMaxWidth()
            .background(if (current) WorshipHubTheme.colors.brand.copy(alpha = if (WorshipHubTheme.colors.dark) 0.16f else 0.12f) else Color.Transparent, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy((6 * scale).dp), verticalArrangement = Arrangement.spacedBy((4 * scale).dp)) {
            for (token in tokens) {
                val sung = current && position >= token.t
                Row(verticalAlignment = Alignment.Bottom) {
                    for (segment in token.segments) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                for (chord in segment.chords) {
                                    shown?.keyMarker(chord.t)?.let { KeyTag(it.key, scale) }
                                    Text(chord.name + " ", fontSize = (15 * scale).sp, fontWeight = FontWeight.Bold, color = chordColor)
                                }
                                if (segment.chords.isEmpty()) Text(" ", fontSize = (15 * scale).sp, fontWeight = FontWeight.Bold)
                            }
                            Text(
                                segment.text.ifEmpty { " " },
                                fontSize = (17 * scale).sp,
                                color = if (sung) WorshipHubTheme.colors.highlight else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** "Key A" in front of the chord a new key starts at. */
@Composable
private fun KeyTag(key: String, scale: Float) {
    Text(
        "Key $key",
        Modifier.padding(end = 4.dp).background(WorshipHubTheme.colors.brand.copy(alpha = 0.15f), RoundedCornerShape(50)).padding(horizontal = 4.dp),
        fontSize = (11 * scale).sp,
        fontWeight = FontWeight.SemiBold,
    )
}

// Pages

/**
 * Rows in columns as tall as the screen (two columns to a page on a wide screen), pages side by side. A swipe turns the page,
 * and the page number changes when the swipe ends, not halfway.
 */
@Composable
private fun PagedSheet(
    model: AppModel,
    state: ChartState,
    sheet: Sheet,
    scale: Float,
    railRoom: androidx.compose.ui.unit.Dp,
    nowBlock: Int?,
    nowLine: UnitId?,
    page: Int,
    turn: Animatable<Float, *>,
    unitPages: MutableMap<UnitId, Int>,
    onPages: (Int) -> Unit,
    settle: (Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val width = constraints.maxWidth.toFloat()
        val perPage = if (maxWidth > 900.dp) 2 else 1
        var pages by remember { mutableStateOf(1) }
        val pad = with(density) { 16.dp.roundToPx() }
        val gap = with(density) { 28.dp.roundToPx() }
        val rail = with(density) { railRoom.roundToPx() }
        Layout(
            content = {
                for (unit in sheet.units) {
                    val block = sheet.block(unit.block)
                    UnitView(model, state, sheet, block, unit, scale, current = state.isOpen && nowBlock == block.id, sung = state.isOpen && nowLine == unit,
                        gapAbove = if (unit.row == 0) 12.dp * scale else 0.dp)
                }
            },
            modifier = Modifier.fillMaxSize().pointerInput(page, pages) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        // a fifth of the page is enough to turn it
                        val by = when {
                            turn.value < -0.2f && page < pages - 1 -> 1
                            turn.value > 0.2f && page > 0 -> -1
                            else -> 0
                        }
                        scope.launch { turnTo(turn, page + by, page, settle) }
                    },
                    onHorizontalDrag = { change, dx ->
                        change.consume()
                        scope.launch { turn.snapTo((turn.value + dx / width).coerceIn(-1f, 1f)) }
                    },
                )
            },
        ) { measurables, constraints ->
            val columnWidth = maxOf(80, (constraints.maxWidth - 2 * pad - rail - gap * (perPage - 1)) / perPage)
            val height = constraints.maxHeight
            val placeables = measurables.map { it.measure(Constraints(maxWidth = columnWidth)) }
            val spots = ArrayList<Pair<Int, Int>>(placeables.size)
            var column = 0
            var y = pad
            var inColumn = 0
            placeables.forEachIndexed { k, p ->
                if (inColumn > 0 && y + p.height > height - pad) {
                    column++
                    y = pad
                    inColumn = 0
                }
                val pg = column / perPage
                val x = pg * constraints.maxWidth + pad + (column % perPage) * (columnWidth + gap)
                spots.add(x to y)
                unitPages[sheet.units[k]] = pg
                y += p.height
                inColumn++
            }
            val count = column / perPage + 1
            if (count != pages) {
                pages = count
                onPages(count)
            }
            layout(constraints.maxWidth, height) {
                val shift = ((-page + turn.value) * constraints.maxWidth).roundToInt()
                placeables.forEachIndexed { k, p ->
                    val (x, yy) = spots[k]
                    // only what is near the page on screen is drawn
                    if (abs(x + shift) < constraints.maxWidth * 2) p.place(x + shift, yy)
                }
            }
        }
    }
}

/**
 * On a tablet the pages are a sheet of paper (Light) or of night blue (Dark), like the web's Pages mode: its text, line and
 * chord colours come from the sheet tokens. A phone keeps the page colours.
 */
@Composable
private fun TabletSheet(content: @Composable () -> Unit) {
    if (androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp < 600) return content()
    val c = WorshipHubTheme.colors
    val scheme = MaterialTheme.colorScheme.copy(
        background = c.sheet, surface = c.sheet, onSurface = c.sheetForeground, onSurfaceVariant = c.sheetMuted, outlineVariant = c.sheetLine,
    )
    MaterialTheme(colorScheme = scheme) {
        Box(Modifier.fillMaxSize().background(c.sheet)) {
            CompositionLocalProvider(LocalContentColor provides c.sheetForeground) { content() }
        }
    }
}
@Composable
private fun BottomBars(state: ChartState, page: Int, pageCount: Int, pageTurn: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
        if (state.pages && pageCount > 1) {
            Pill {
                IconButton(onClick = { pageTurn(-1) }, enabled = page > 0) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page") }
                Text("${minOf(page, pageCount - 1) + 1} / $pageCount", style = MaterialTheme.typography.labelLarge)
                IconButton(onClick = { pageTurn(1) }, enabled = page < pageCount - 1) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page") }
            }
        }
        // the key, within reach of the thumb; the player follows it
        Pill {
            IconButton(onClick = { state.moveKey(-1) }) { Icon(Icons.Outlined.Remove, contentDescription = "Key down") }
            Text(state.keyText, Modifier.widthIn(min = 72.dp).semantics { contentDescription = "Key ${state.keyText}" }, style = MaterialTheme.typography.labelLarge, maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            IconButton(onClick = { state.moveKey(1) }) { Icon(Icons.Outlined.Add, contentDescription = "Key up") }
        }
    }
}

@Composable
private fun Pill(content: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(50)) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

// Sections at the side

/**
 * The song's sections down the side, short ("V1", "C"): a touch opens the full list (with each one's first words, as a
 * song has several of the same name), and a drag along the strip jumps as it goes. The list closes with its × button, a
 * tap anywhere outside it, or Back.
 */
@Composable
private fun SectionRail(blocks: List<SheetBlock>, modifier: Modifier, go: (SheetBlock) -> Unit) {
    val named = remember(blocks) { blocks.filter { it.label.isNotEmpty() } }
    if (named.size < 2) return
    var open by remember { mutableStateOf(false) }
    if (open) {
        BackHandler { open = false }
        // a tap anywhere outside the list closes it (and does nothing else)
        Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { open = false })
    }
    Box(modifier, contentAlignment = Alignment.CenterEnd) {
        AnimatedVisibility(visible = !open, enter = fadeIn(), exit = fadeOut()) {
            Strip(named, open = { open = true }, go = go)
        }
        AnimatedVisibility(
            visible = open,
            enter = scaleIn(initialScale = 0.9f, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0.5f)) + fadeIn(),
            exit = scaleOut(targetScale = 0.9f, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0.5f)) + fadeOut(),
        ) {
            Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 6.dp, shadowElevation = 6.dp, modifier = Modifier.width(260.dp).heightIn(max = 420.dp)) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Sections", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = { open = false }) { Icon(Icons.Outlined.Close, contentDescription = "Close") }
                    }
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        for (block in named) {
                            Column(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                                    go(block)
                                    open = false
                                }.padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(block.label, style = MaterialTheme.typography.titleSmall)
                                if (block.preview.isNotEmpty()) Text(block.preview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Strip(named: List<SheetBlock>, open: () -> Unit, go: (SheetBlock) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxHeight()) {
        val density = LocalDensity.current
        val step = ((maxHeight - 12.dp) / maxOf(1, named.size)).coerceIn(12.dp, 26.dp)
        val stepPx = with(density) { step.toPx() }
        Box(Modifier.fillMaxHeight(), contentAlignment = Alignment.Center) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.width(36.dp)
                    .semantics { contentDescription = "Sections" }
                    // a drag along the strip jumps through the sections as it goes; a tap opens the list
                    .pointerInput(named) {
                        var last = -1
                        detectVerticalDragGestures(onDragEnd = { last = -1 }) { change, _ ->
                            val i = (change.position.y / stepPx).toInt()
                            if (i in named.indices && i != last) {
                                last = i
                                go(named[i])
                            }
                        }
                    }
                    .clickable(onClickLabel = "Show the sections", onClick = open),
            ) {
                Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    for (block in named) {
                        Box(Modifier.heightIn(min = step, max = step).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(Sheets.short(block.label), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** A chart with no chords or directives: the text as written, monospaced so spaced-out chords stay above their words. */
@Composable
private fun PlainChart(text: String, modifier: Modifier) {
    androidx.compose.foundation.layout.Box(modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())) {
        Text(text, Modifier.padding(16.dp), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
    }
}
