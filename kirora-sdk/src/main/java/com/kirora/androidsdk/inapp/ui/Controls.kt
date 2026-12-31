package com.kirora.androidsdk.inapp.ui

import android.app.AlertDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kirora.androidsdk.inapp.ANSWER_MAX
import com.kirora.androidsdk.inapp.Component
import com.kirora.androidsdk.inapp.MessageDisplay
import com.kirora.androidsdk.inapp.Option
import com.kirora.androidsdk.inapp.Questions
import kotlin.math.roundToInt

/** [question]'s name for screen readers, which says when it's required. */
private fun MessageDisplay.nameOf(question: Component.Question): String =
    if (question.required) "${question.label}, ${words.required}" else question.label

/** A control's name for screen readers: its label says it's required, where there is one. */
private fun MessageDisplay.controlName(question: Component.Question): String =
    if (question.showLabel) question.label else nameOf(question)

/** A question's label above it, marked when required, where it asks for one (correction 16). */
@Composable
private fun QuestionLabel(question: Component.Question) {
    if (!question.showLabel) return
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val style = composeText(question.style, 16, FontWeight.SemiBold, 1.375f, palette.text, palette.theme.fontFamily)
    // The required mark in the error colour, as the web draws it.
    val words = androidx.compose.ui.text.buildAnnotatedString {
        append(question.label)
        if (question.required) {
            pushStyle(androidx.compose.ui.text.SpanStyle(color = palette.error))
            append(" *")
            pop()
        }
    }
    BasicText(
        words,
        style = style,
        modifier = (LocalKeepClear.current?.label(question) ?: Modifier)
            .padding(bottom = 6.dp)
            .clearAndSetSemantics {
                contentDescription = display.nameOf(question)
            }
    )
}

/**
 * Why the step can't be left, under the control in the error colour (format 10.2): after the
 * design's 16 alert icon, 6 from the words, or for a checkbox, under its words without one.
 */
@Composable
private fun Problem(key: String, checkbox: Boolean = false) {
    val display = LocalDisplay.current
    val message = display.problems[key] ?: return
    val palette = LocalPalette.current
    val style = composeText(com.kirora.androidsdk.inapp.TextStyle(null, null, null, null, null, null, false, false), 14, FontWeight.Normal, 20f / 14f, palette.error, palette.theme.fontFamily)
    Row(
        Modifier
            .padding(top = if (checkbox) 4.dp else 6.dp, start = if (checkbox) 34.dp else 0.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!checkbox) {
            Canvas(Modifier.size(16.dp)) {
                val unit = size.minDimension / 24f
                val stroke = Stroke(width = 2 * unit, cap = StrokeCap.Round)
                drawCircle(palette.error, 9 * unit, center, style = stroke)
                drawLine(palette.error, androidx.compose.ui.geometry.Offset(12 * unit, 7.5f * unit), androidx.compose.ui.geometry.Offset(12 * unit, 12.5f * unit), 2 * unit, StrokeCap.Round)
                drawLine(palette.error, androidx.compose.ui.geometry.Offset(12 * unit, 16.2f * unit), androidx.compose.ui.geometry.Offset(12 * unit, 16.5f * unit), 2 * unit, StrokeCap.Round)
            }
        }
        BasicText(message, style = style)
    }
}

/**
 * For the control of the question kept under [key]: brings it into view, with the focus, when its problem is the
 * first in the way (format 10.2). Options and tick boxes take no focus from a touch, so scrolling
 * to them is a step of its own.
 */
@Composable
private fun problemTarget(key: String): Modifier {
    val display = LocalDisplay.current
    val focus = remember { FocusRequester() }
    val view = remember { BringIntoViewRequester() }
    val shown = display.problemsShown
    LaunchedEffect(shown) {
        if (shown == 0 || display.firstProblem != key || key !in display.problems) return@LaunchedEffect
        runCatching { focus.requestFocus() }
        view.bringIntoView()
    }
    return Modifier.bringIntoViewRequester(view).focusRequester(focus)
}

// ---- choicePicker (format 6.8) ---------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChoicePicker(picker: Component.ChoicePicker, modifier: Modifier) {
    val display = LocalDisplay.current
    val target = problemTarget(picker.key)
    val options = display.optionsOf(picker)
    @Suppress("UNCHECKED_CAST")
    val selected = (display.entry(picker.key) as? List<Any>) ?: emptyList()
    val full = picker.multiple && selected.size >= picker.maxSelections

    fun choose(option: Option) {
        val next: List<Any> = when {
            picker.multiple -> if (option.value in selected) selected - option.value else if (full) selected else selected + option.value
            // Activating the selected option leaves it selected (format 6.8).
            else -> listOf(option.value)
        }
        display.choose(picker.key, next, submit = picker.submitsOn(option))
    }

    val invalid = display.problems.containsKey(picker.key)
    Column(modifier.then(target).semantics { if (invalid) error(display.problems[picker.key].orEmpty()) }) {
        QuestionLabel(picker)
        when (picker.displayStyle) {
            "chips" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { option -> OptionBox(picker, option, option.value in selected, full, chip = true, invalid) { choose(option) } }
            }
            "stars" -> Stars(picker, selected.firstOrNull()) { choose(it) }
            "scale" -> Scale(picker, selected.firstOrNull()) { choose(it) }
            "emoji" -> Faces(picker, selected.firstOrNull()) { choose(it) }
            "dropdown" -> Dropdown(picker, selected.firstOrNull())
            else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { option -> OptionBox(picker, option, option.value in selected, full, chip = false, invalid) { choose(option) } }
            }
        }
        // An "Other" option's words, asked for while it's chosen (correction 16).
        options.firstOrNull { it.other != null && it.value in selected }?.other?.let { other ->
            Spacer(Modifier.height(8.dp))
            val words = display.entry(other.questionId) as? String ?: ""
            FieldBox(
                value = words,
                onChange = { display.enter(other.questionId, Questions.within(it, other.maxLength)) },
                placeholder = other.placeholder,
                label = other.placeholder ?: picker.label,
                keyboard = KeyboardType.Text,
                lines = 1,
                invalid = false,
                contentType = null,
                // Choosing it didn't submit, as its words come after.
                onDone = if (picker.submitOnChoose) display::submitNow else null
            )
        }
        Problem(picker.key)
    }
}

/** Whether choosing [option] answers the step at once: not one whose words are still to be typed. */
private fun Component.ChoicePicker.submitsOn(option: Option) = submitOnChoose && !multiple && option.other == null

/** At an option's start: a radio circle, or a tick box when several may be chosen, hollow until it's chosen. */
@Composable
private fun OptionMark(isSelected: Boolean, multiple: Boolean = false, invalid: Boolean = false) {
    val palette = LocalPalette.current
    val shape = if (multiple) RoundedCornerShape(minOf(palette.theme.borderRadius, 6).dp) else CircleShape
    Box(
        Modifier
            .padding(end = 12.dp)
            .size(22.dp)
            .background(if (isSelected) palette.accent else Color.Transparent, shape)
            .border(if (isSelected) 1.dp else 1.5.dp, if (isSelected) palette.accent else if (invalid) palette.error else palette.edge, shape),
        contentAlignment = Alignment.Center
    ) {
        if (isSelected) {
            if (multiple) Tick(palette.buttonText, Modifier.size(16.dp), 2.5f)
            else Box(Modifier.size(10.dp).background(palette.buttonText, CircleShape))
        }
    }
}

/**
 * An option as format 8.4 draws it, as the web does: a list row tinted with an accent edge when
 * chosen, a radio circle or tick box at its start; a chip filled with a tick. At 45% and disabled
 * when no more may be chosen.
 */
@Composable
private fun OptionBox(picker: Component.ChoicePicker, option: Option, isSelected: Boolean, full: Boolean, chip: Boolean, invalid: Boolean, onClick: () -> Unit) {
    val palette = LocalPalette.current
    val disabled = full && !isSelected
    val radius = if (chip) 999 else palette.theme.borderRadius
    val shape = RoundedCornerShape(radius.dp)
    val filled = isSelected && chip
    val style = composeText(picker.style, palette.baseSize, FontWeight.Normal, 22f / 16f, if (filled) palette.buttonText else palette.text, palette.theme.fontFamily)
    val modifier = Modifier
        .then(if (chip) Modifier else Modifier.fillMaxWidth())
        .alpha(if (disabled) 0.45f else 1f)
        .clip(shape)
        .background(if (filled) palette.accent else if (isSelected) palette.soft else Color.Transparent, shape)
        .border(1.dp, if (isSelected) palette.accent else palette.edge, shape)
        .semantics {
            role = if (picker.multiple) Role.Checkbox else Role.RadioButton
            selected = isSelected
            if (picker.multiple) toggleableState = ToggleableState(isSelected)
            if (disabled) disabled()
        }
        .clickable(enabled = !disabled, onClick = onClick)
        .defaultMinSize(minHeight = TOUCH, minWidth = TOUCH)
        .padding(horizontal = 16.dp, vertical = if (chip) 10.dp else 12.dp)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (chip) Arrangement.Center else Arrangement.Start) {
        if (chip && isSelected) {
            Tick(palette.buttonText, Modifier.padding(end = 6.dp).size(16.dp))
        }
        if (!chip) {
            OptionMark(isSelected, picker.multiple, invalid)
        }
        if (!chip && option.detail != null) {
            // Its detail at the end, such as a price (format 6.19).
            BasicText(picker.style.transform(option.label), style = style, modifier = Modifier.weight(1f).padding(end = 12.dp))
            BasicText(option.detail, style = style)
        } else {
            BasicText(picker.style.transform(option.label), style = style)
        }
    }
}

/** The web's chevron, `M6 9l6 6 6-6` on a 24 grid, in [color]. */
@Composable
internal fun Chevron(color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val unit = size.minDimension / 24f
        val path = Path().apply {
            moveTo(6 * unit, 9 * unit)
            lineTo(12 * unit, 15 * unit)
            lineTo(18 * unit, 9 * unit)
        }
        drawPath(path, color, style = Stroke(width = 2 * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** The web's tick, `M5 12.5l4.5 4.5L19 7.5` on a 24 grid, in [color]. */
@Composable
internal fun Tick(color: Color, modifier: Modifier, width: Float = 2f) {
    Canvas(modifier) {
        val unit = size.minDimension / 24f
        val path = Path().apply {
            moveTo(5 * unit, 12.5f * unit)
            lineTo(9.5f * unit, 17 * unit)
            lineTo(19 * unit, 7.5f * unit)
        }
        drawPath(path, color, style = Stroke(width = width * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** One star per option, every star up to the selected one filled (format 6.8). */
@Composable
private fun Stars(picker: Component.ChoicePicker, chosen: Any?, choose: (Option) -> Unit) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val at = picker.options.indexOfFirst { it.value == chosen }
    StarRows {
        picker.options.forEachIndexed { index, option ->
            val filled = at >= 0 && index <= at
            Box(
                Modifier
                    .semantics {
                        role = Role.RadioButton
                        selected = index == at
                        contentDescription = option.label
                        stateDescription = display.words.stars(index + 1)
                    }
                    .clickable { choose(option) },
                contentAlignment = Alignment.Center
            ) {
                if (filled) Glyph(STAR, palette.accent, 36.dp, filled = true)
                Glyph(STAR, if (filled) palette.accent else palette.edge, 36.dp, width = 1.5f)
            }
        }
    }
}

/**
 * Up to 20 stars, each [TOUCH] square. Where that's too wide for one line they share the width, at
 * least [LEAST_STAR] each, and only past that take more lines.
 */
@Composable
private fun StarRows(content: @Composable () -> Unit) {
    Layout(content) { stars, constraints ->
        val full = TOUCH.roundToPx()
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth else full * stars.size
        val shared = room / stars.size
        val width = if (shared in LEAST_STAR.roundToPx() until full) shared else full
        val columns = (room / width).coerceIn(1, stars.size)
        val placed = stars.map { it.measure(Constraints.fixed(width, full)) }
        val rows = (stars.size + columns - 1) / columns
        layout(constraints.constrainWidth(columns * width), constraints.constrainHeight(rows * full)) {
            placed.forEachIndexed { index, star -> star.placeRelative(index % columns * width, index / columns * full) }
        }
    }
}

private val LEAST_STAR = 44.dp

/** The star every SDK draws, on a 24 grid. */
private const val STAR = "M12 2.5l2.94 5.96 6.56.95-4.75 4.63 1.12 6.54L12 17.5l-5.87 3.08 1.12-6.54L2.5 9.41l6.56-.95z"

/**
 * The options as equal cells on one row, drawn apart, or where that would make them under 32 wide,
 * joined; only cells that would then be under 24 wide wrap, spread evenly (correction 24).
 */
@Composable
private fun Scale(picker: Component.ChoicePicker, chosen: Any?, choose: (Option) -> Unit) {
    val palette = LocalPalette.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val rows = scaleRows(picker.options.size, maxWidth.value)
        val gap = if (rows.joined) 0.dp else SCALE_GAP.dp
        val corner = RoundedCornerShape(palette.theme.borderRadius.dp)
        val plain = composeText(picker.style, palette.baseSize, FontWeight.Normal, 22f / 16f, palette.text, palette.theme.fontFamily)
            .copy(textAlign = TextAlign.Center)
        // Joined cells are narrow: a label too wide for one, as at a large text size, is drawn smaller.
        val shrink = if (!rows.joined) 1f else remember(picker, plain, maxWidth, density) {
            val widest = picker.options.maxOf { measurer.measure(it.label, plain, softWrap = false).size.width }
            with(density) { ((maxWidth / rows.columns - 4.dp).toPx() / widest.coerceAtLeast(1)).coerceAtMost(1f) }
        }
        val style = if (shrink < 1f) plain.copy(fontSize = with(density) { (plain.fontSize.toPx() * shrink).toSp() }) else plain
        Column {
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                picker.options.chunked(rows.columns).forEach { row ->
                    Row(
                        if (rows.joined) Modifier.clip(corner).border(1.dp, palette.edge, corner) else Modifier,
                        horizontalArrangement = Arrangement.spacedBy(gap)
                    ) {
                        row.forEachIndexed { index, option ->
                            val isSelected = option.value == chosen
                            val fill = if (isSelected) palette.accent else Color.Transparent
                            val look = when {
                                !rows.joined -> Modifier.clip(corner).background(fill, corner)
                                    .border(1.dp, if (isSelected) palette.accent else palette.edge, corner)
                                index == 0 -> Modifier.background(fill)
                                // Joined cells share one line between them.
                                else -> Modifier.background(fill).drawBehind {
                                    val x = if (layoutDirection == LayoutDirection.Ltr) 0.5.dp.toPx() else size.width - 0.5.dp.toPx()
                                    drawLine(palette.edge, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                                }
                            }
                            Box(
                                Modifier
                                    .weight(1f)
                                    .then(look)
                                    .semantics {
                                        role = Role.RadioButton
                                        selected = isSelected
                                    }
                                    .clickable { choose(option) }
                                    .defaultMinSize(minHeight = TOUCH),
                                contentAlignment = Alignment.Center
                            ) { BasicText(option.label, style = if (isSelected) style.copy(color = palette.buttonText) else style, softWrap = !rows.joined) }
                        }
                        // The last row's cells stay the width of the others.
                        repeat(rows.columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (picker.minLabel != null || picker.maxLabel != null) {
                val caption = composeText(picker.style, 14, FontWeight.Normal, 1.43f, palette.muted, palette.theme.fontFamily).copy(fontSize = palette.scaled(14).sp)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText(picker.minLabel.orEmpty(), style = caption)
                    BasicText(picker.maxLabel.orEmpty(), style = caption.copy(textAlign = TextAlign.End))
                }
            }
        }
    }
}

private const val SCALE_GAP = 4

/** How a scale's cells are laid out: [columns] in a row, [joined] with no gap or drawn apart. */
internal data class ScaleRows(val columns: Int, val joined: Boolean)

/** The rows for [count] cells in [width]. */
internal fun scaleRows(count: Int, width: Float): ScaleRows {
    val apart = ((width + SCALE_GAP) / (32 + SCALE_GAP)).toInt().coerceAtLeast(1)
    if (count <= apart) return ScaleRows(maxOf(1, count), joined = false)
    // A 360-wide phone gives 0 to 10 exactly 24 each, before rounding to pixels.
    if (width / count >= 23.9f) return ScaleRows(count, joined = true)
    val rows = (count + apart - 1) / apart
    return ScaleRows((count + rows - 1) / rows, joined = false)
}

/** The contract's faces, unhappy to happy: 3 or 5 of them (correction 16). */
private val FACES_3 = listOf("\uD83D\uDE1E", "\uD83D\uDE10", "\uD83D\uDE0A")
private val FACES_5 = listOf("\uD83D\uDE20", "\uD83D\uDE1E", "\uD83D\uDE10", "\uD83D\uDE42", "\uD83D\uDE04")

/**
 * The faces in 48 squares, as the web draws them: the chosen one on a soft tint with an accent
 * edge, and once one is chosen, the others at half strength (correction 16).
 */
@Composable
private fun Faces(picker: Component.ChoicePicker, chosen: Any?, choose: (Option) -> Unit) {
    val palette = LocalPalette.current
    val faces = if (picker.options.size == 3) FACES_3 else FACES_5
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        picker.options.forEachIndexed { index, option ->
            val isSelected = option.value == chosen
            val shape = RoundedCornerShape(10.dp)
            Box(
                Modifier
                    // Narrower where five don't fit, so the last is never squeezed out.
                    .weight(1f, fill = false)
                    .widthIn(max = TOUCH)
                    .fillMaxWidth()
                    .height(TOUCH)
                    .alpha(if (chosen != null && !isSelected) 0.5f else 1f)
                    .clip(shape)
                    .background(if (isSelected) palette.soft else Color.Transparent, shape)
                    .border(1.dp, if (isSelected) palette.accent else Color.Transparent, shape)
                    .semantics {
                        role = Role.RadioButton
                        selected = isSelected
                        contentDescription = option.label
                    }
                    .clickable { choose(option) },
                contentAlignment = Alignment.Center
            ) {
                BasicText(faces[index], style = androidx.compose.ui.text.TextStyle(fontSize = 28.sp, lineHeight = 28.sp))
            }
        }
    }
}

/**
 * The selected label in a control like a text field; activating it opens the platform's own list,
 * emptied by choosing its placeholder when the question isn't required (format 6.8).
 */
@Composable
private fun Dropdown(picker: Component.ChoicePicker, chosen: Any?) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val context = LocalContext.current
    val shape = RoundedCornerShape(palette.theme.borderRadius.dp)
    val option = picker.options.firstOrNull { it.value == chosen }
    val textSize = maxOf(16, palette.baseSize)
    val style = composeText(picker.style, textSize, FontWeight.Normal, 1.3f, palette.text, palette.theme.fontFamily).copy(fontSize = (picker.style.fontSize ?: textSize).sp)
    var open by remember { mutableStateOf(false) }
    if (open) {
        DisposableEffect(Unit) {
            display.covered(true)
            onDispose { display.covered(false) }
        }
        ChoiceDialog(picker, option, style, onDismiss = { open = false }) { chosenOption ->
            open = false
            // The placeholder, offered first when the question isn't required, empties the answer.
            display.choose(picker.key, listOfNotNull(chosenOption?.value), submit = chosenOption != null && picker.submitsOn(chosenOption))
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, if (display.problems.containsKey(picker.key)) palette.error else palette.edge, shape)
            .semantics {
                role = Role.DropdownList
                contentDescription = display.controlName(picker)
                option?.let { stateDescription = it.label }
            }
            .clickable { open = true }
            .defaultMinSize(minHeight = TOUCH)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                option?.label ?: picker.placeholder ?: display.words.choose,
                style = if (option == null) style.copy(color = palette.text.copy(alpha = 0.65f)) else style,
                modifier = Modifier.weight(1f)
            )
            Canvas(Modifier.size(16.dp)) {
                val path = Path().apply {
                    moveTo(size.width * 0.2f, size.height * 0.35f)
                    lineTo(size.width * 0.5f, size.height * 0.65f)
                    lineTo(size.width * 0.8f, size.height * 0.35f)
                }
                drawPath(path, palette.text, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/**
 * The dropdown's choices in a dialog in the message's colours: the placeholder first when the
 * question isn't required, and above 10 options a search field, with "No matches" (as on the web).
 */
@Composable
private fun ChoiceDialog(
    picker: Component.ChoicePicker,
    chosen: Option?,
    style: androidx.compose.ui.text.TextStyle,
    onDismiss: () -> Unit,
    onChoose: (Option?) -> Unit
) {
    val palette = LocalPalette.current
    val words = LocalDisplay.current.words
    var query by remember { mutableStateOf("") }
    val searching = picker.options.size > 10
    val shown = if (query.isBlank()) picker.options else picker.options.filter { it.label.contains(query.trim(), ignoreCase = true) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        val shape = RoundedCornerShape(palette.theme.borderRadius.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .clip(shape)
                .background(palette.background, shape)
                .padding(vertical = 8.dp)
        ) {
            BasicText(
                picker.label,
                style = style.copy(fontWeight = FontWeight.SemiBold, color = palette.text),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() }
            )
            if (searching) {
                val edge = RoundedCornerShape(palette.theme.borderRadius.dp)
                BasicTextField(
                    query,
                    { query = it },
                    singleLine = true,
                    textStyle = style.copy(color = palette.text),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.accent),
                    modifier = Modifier
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .fillMaxWidth()
                        .border(1.dp, palette.edge, edge)
                        .defaultMinSize(minHeight = TOUCH),
                    decorationBox = { inner ->
                        Box(Modifier.semantics { if (query.isNotEmpty()) text = AnnotatedString(words.search) }.padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) BasicText(words.search, style = style.copy(color = palette.muted))
                            inner()
                        }
                    }
                )
            }
            // Up to 250 options: only those in view are composed.
            LazyColumn(Modifier.weight(1f, fill = false)) {
                if (!picker.required && query.isBlank()) {
                    item { Choice(picker.placeholder ?: words.choose, style, selected = chosen == null, muted = true) { onChoose(null) } }
                }
                items(shown) { option -> Choice(option.label, style, selected = option == chosen, muted = false) { onChoose(option) } }
                if (shown.isEmpty()) item {
                    BasicText(
                        words.noMatches,
                        style = style.copy(color = palette.muted),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        }
    }
}

@Composable
private fun Choice(label: String, style: androidx.compose.ui.text.TextStyle, selected: Boolean, muted: Boolean, choose: () -> Unit) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = choose)
            .defaultMinSize(minHeight = TOUCH)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OptionMark(selected)
        BasicText(
            label,
            style = style.copy(color = if (muted) palette.muted else palette.text, fontWeight = if (selected) FontWeight.SemiBold else style.fontWeight),
            modifier = Modifier.weight(1f)
        )
    }
}

// ---- textField (format 6.9) ------------------------------------------------------------------

/** The countries of a phone field, light or dark as its message is. Closes with the message. */
@Composable
private fun CountryList(countries: List<Pair<String, String>>, chosen: Pair<String, String>, choose: (Pair<String, String>) -> Unit, closed: () -> Unit) {
    val display = LocalDisplay.current
    val context = LocalContext.current
    val dark = LocalPalette.current.dark
    val latestChoose by rememberUpdatedState(choose)
    val latestClosed by rememberUpdatedState(closed)
    DisposableEffect(display) {
        display.covered(true)
        onDispose { display.covered(false) }
    }
    DisposableEffect(context, dark) {
        val theme = if (dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        val dialog = AlertDialog.Builder(context, theme)
            .setTitle(display.words.country)
            .setSingleChoiceItems(countries.map { "${it.first}  +${it.second}" }.toTypedArray(), countries.indexOf(chosen)) { dialog, which ->
                latestChoose(countries[which])
                dialog.dismiss()
            }
            .setOnDismissListener { latestClosed() }
            .show()
        onDispose {
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
    }
}

@Composable
internal fun MessageTextField(field: Component.TextField, modifier: Modifier) {
    val display = LocalDisplay.current
    val palette = LocalPalette.current
    val target = problemTarget(field.questionId)
    val invalid = display.problems.containsKey(field.questionId)
    var choosing by remember { mutableStateOf(false) }
    val typedKey = field.typedKey
    val countryKey = field.countryKey
    val countries = field.countries
    val country = countries?.let { list ->
        val code = display.entry(countryKey) as? String ?: field.defaultCountry ?: list.first().first
        list.firstOrNull { it.first == code } ?: list.first()
    }
    val typed = (if (countries != null) display.entry(typedKey) else display.entry(field.questionId)) as? String ?: ""
    fun store(text: String, chosen: Pair<String, String>?) {
        if (countries != null) {
            display.enter(typedKey, text)
            chosen?.let { display.enter(countryKey, it.first) }
            display.enter(field.questionId, Questions.phoneNumber(text, chosen))
        } else {
            display.enter(field.questionId, text)
        }
    }
    if (choosing && countries != null && country != null) {
        CountryList(countries, country, choose = { store(typed, it) }, closed = { choosing = false })
    }
    Column(modifier) {
        QuestionLabel(field)
        // A phone number's country sits inside the field's edge, before the number (as the web draws it).
        val lead: (@Composable () -> Unit)? = if (countries != null && country != null) {
            {
                val style = composeText(field.style, maxOf(16, palette.baseSize), FontWeight.Normal, 1.3f, palette.text, palette.theme.fontFamily)
                val edge = palette.edge
                Row(
                    Modifier
                        .semantics {
                            role = Role.DropdownList
                            contentDescription = display.words.country
                            stateDescription = "${country.first} +${country.second}"
                        }
                        .clickable { choosing = true }
                        .drawBehind {
                            val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) size.width - 0.5.dp.toPx() else 0.5.dp.toPx()
                            drawLine(edge, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        }
                        .defaultMinSize(minHeight = TOUCH)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BasicText("${country.first} +${country.second}", style = style, modifier = Modifier.padding(end = 6.dp))
                    Chevron(palette.text, Modifier.size(16.dp))
                }
            }
        } else null
        FieldBox(
            value = typed,
            onChange = { text ->
                // Every answer fits Kirora's limit of 1,000 characters; text fields keep to their own maxLength.
                val limited = Questions.within(text, if (field.inputType == "text") field.maxLength else ANSWER_MAX)
                store(limited, country)
            },
            placeholder = field.placeholder,
            label = display.controlName(field),
            keyboard = when (field.inputType) {
                "email" -> KeyboardType.Email
                "phone" -> KeyboardType.Phone
                "number" -> when {
                    // Number keyboards often have no minus sign.
                    (field.minValue ?: 0.0) < 0 -> KeyboardType.Text
                    field.decimalPlaces > 0 -> KeyboardType.Decimal
                    else -> KeyboardType.Number
                }
                else -> KeyboardType.Text
            },
            lines = field.lines,
            invalid = invalid,
            problem = display.problems[field.questionId],
            contentType = when (field.autocomplete ?: field.inputType) {
                "email" -> ContentType.EmailAddress
                "tel", "phone" -> ContentType.PhoneNumber
                "given-name" -> ContentType.PersonFirstName
                "family-name" -> ContentType.PersonLastName
                else -> null
            },
            modifier = Modifier.fillMaxWidth().then(target),
            lead = lead
        )
        Problem(field.questionId)
    }
}

/** A field with its border, placeholder and error state (format 8.4): never smaller than 16. */
@Composable
private fun FieldBox(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String?,
    label: String,
    keyboard: KeyboardType,
    lines: Int,
    invalid: Boolean,
    contentType: ContentType?,
    modifier: Modifier = Modifier.fillMaxWidth(),
    problem: String? = null,
    /** What the keyboard's Done does; null for the keyboard's own choice. */
    onDone: (() -> Unit)? = null,
    lead: (@Composable () -> Unit)? = null
) {
    val palette = LocalPalette.current
    val display = LocalDisplay.current
    val shape = RoundedCornerShape(palette.theme.borderRadius.dp)
    val size = maxOf(16, palette.baseSize)
    val style = androidx.compose.ui.text.TextStyle(color = palette.text, fontSize = size.sp, fontFamily = fontFamily(palette.theme.fontFamily))
    BasicTextField(
        value = value,
        onValueChange = onChange,
        textStyle = style,
        singleLine = lines == 1,
        minLines = lines,
        maxLines = if (lines == 1) 1 else lines,
        cursorBrush = SolidColor(palette.accent),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Unspecified),
        keyboardActions = if (onDone != null) KeyboardActions(onDone = { onDone() }) else KeyboardActions.Default,
        modifier = modifier
            .onFocusChanged { display.focused(it.isFocused) }
            .semantics {
                contentType?.let { this.contentType = it }
                if (invalid) error(problem ?: label)
            },
        decorationBox = { inner ->
            Row(
                Modifier
                    // Its name, read with what was typed: a description on the field would be read instead of it.
                    .semantics { if (value.isNotEmpty() || placeholder != label) text = AnnotatedString(label) }
                    .clip(shape)
                    .border(if (invalid) 2.dp else 1.dp, if (invalid) palette.error else palette.edge, shape),
                verticalAlignment = Alignment.CenterVertically
            ) {
                lead?.invoke()
                Box(
                    Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = TOUCH)
                        .padding(horizontal = if (lead != null) 14.dp else 12.dp, vertical = 12.dp),
                    contentAlignment = if (lines == 1) Alignment.CenterStart else Alignment.TopStart
                ) {
                    if (value.isEmpty() && placeholder != null) {
                        BasicText(placeholder, style = style.copy(color = palette.text.copy(alpha = 0.65f)))
                    }
                    inner()
                }
            }
        }
    )
}

// ---- checkbox (format 6.12) ------------------------------------------------------------------

@Composable
internal fun MessageCheckbox(checkbox: Component.Checkbox, modifier: Modifier) {
    val display = LocalDisplay.current
    val palette = LocalPalette.current
    val target = problemTarget(checkbox.questionId)
    // It starts unticked, so a tick is always the customer's own choice.
    val ticked = display.entry(checkbox.questionId) == true
    val invalid = display.problems.containsKey(checkbox.questionId)
    val body = variant("body")
    val style = composeText(checkbox.style, body.size, body.weight, body.lineHeight, palette.text, palette.theme.fontFamily)
    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .then(target)
                .semantics(mergeDescendants = true) {
                    role = Role.Checkbox
                    toggleableState = ToggleableState(ticked)
                    // No mark is drawn after its words, so it's said here.
                    contentDescription = display.nameOf(checkbox)
                    if (invalid) error(display.problems[checkbox.questionId].orEmpty())
                }
                .clickable { display.enter(checkbox.questionId, !ticked) }
                .defaultMinSize(minHeight = TOUCH)
                // The box beside the first line of its words, which may run to several: 24 by 24
                // inside a 44 tap area (the Questions board).
                .padding(top = 11.dp),
            verticalAlignment = Alignment.Top
        ) {
            val shape = RoundedCornerShape(6.dp)
            Box(
                Modifier
                    .alignBy { it.measuredHeight / 2 }
                    .size(24.dp)
                    .clip(shape)
                    .background(if (ticked) palette.accent else Color.Transparent, shape)
                    .border(if (invalid) 2.dp else if (ticked) 1.dp else 1.5.dp, if (invalid) palette.error else if (ticked) palette.accent else palette.edge, shape),
                contentAlignment = Alignment.Center
            ) {
                if (ticked) Tick(palette.buttonText, Modifier.size(16.dp), width = 2.6f)
            }
            Spacer(Modifier.width(12.dp))
            val density = LocalDensity.current
            // Level with the box, whichever is taller.
            val words = Modifier.alignBy { density.middleOfCapitals(it[FirstBaseline].toFloat(), style.fontSize).roundToInt() }
            val spans = checkbox.spans
            if (spans != null) {
                BasicText(spans(spans, checkbox.id ?: checkbox.questionId, checkbox.style.uppercase, palette, display), style = style, modifier = words)
            } else {
                BasicText(checkbox.style.transform(checkbox.label), style = style, modifier = words)
            }
        }
        Problem(checkbox.questionId, checkbox = true)
    }
}
