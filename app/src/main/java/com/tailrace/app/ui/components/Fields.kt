package com.tailrace.app.ui.components

import com.tailrace.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.animateContentSize
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.tailrace.app.ui.theme.Dimens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import com.tailrace.app.ui.theme.ShapeTokens
import com.tailrace.app.ui.theme.Spacing
import com.tailrace.app.ui.theme.extendedColors
import com.tailrace.app.ui.theme.mono

/**
 * Filled 16dp field with an external label, as in the design: the label sits above the field
 * and turns primary while focused; the field gets a 2dp primary outline.
 */
@Composable
fun LabeledField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    @DrawableRes leadingIcon: Int? = null,
    trailing: @Composable (() -> Unit)? = null,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    isError: Boolean = false,
    supportingText: String? = null,
    keyboardType: KeyboardType = KeyboardType.Uri,
    imeAction: ImeAction = ImeAction.Done,
    readOnly: Boolean = false,
    lineLimits: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
    /** What may be typed: a keystroke it turns down never shows. */
    inputTransformation: InputTransformation? = null,
    /** A password: shown as dots, with a password keyboard that doesn't learn it. */
    secret: Boolean = false,
    enabled: Boolean = true,
    onKeyboardAction: KeyboardActionHandler? = null,
) {
    // By what is in it, not by the app's language: a link keeps its slashes in place in Arabic too.
    val style = textStyle.copy(textDirection = TextDirection.Content)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scheme = MaterialTheme.colorScheme
    // The keyboard slides in after focus, and an error message can appear while typing. Once
    // either settles, scroll the whole field (label to error text) into view, not just the box.
    val wholeField = remember { BringIntoViewRequester() }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val hasMessage = supportingText != null
    var fieldSize by remember { mutableStateOf(IntSize.Zero) }
    val breathingRoom = with(density) { Spacing.l.toPx() }
    LaunchedEffect(focused, hasMessage) {
        if (!focused) return@LaunchedEffect
        snapshotFlow { ime.getBottom(density) }.collectLatest { bottom ->
            if (bottom > 0 || hasMessage) {
                delay(KEYBOARD_SETTLE_MS)
                // A little space below, so the field doesn't sit flush against the keyboard.
                wholeField.bringIntoView(Rect(0f, 0f, fieldSize.width.toFloat(), fieldSize.height + breathingRoom))
            }
        }
    }
    val accent = when {
        isError -> scheme.error
        focused -> scheme.primary
        else -> scheme.onSurfaceVariant
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { fieldSize = it }
            .bringIntoViewRequester(wholeField),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs + Spacing.xs / 2),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = accent,
            modifier = Modifier.padding(start = Spacing.l),
        )
        TextField(
            state = state,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Dimens.FieldHeight)
                .then(
                    if (focused || isError) Modifier.border(FocusBorder, accent, ShapeTokens.Field) else Modifier,
                )
                .semantics {
                    contentDescription = label
                    if (isError && supportingText != null) error(supportingText)
                },
            enabled = enabled,
            textStyle = style,
            lineLimits = lineLimits,
            readOnly = readOnly,
            inputTransformation = inputTransformation,
            outputTransformation = if (secret) SecretDots else null,
            isError = isError,
            placeholder = placeholder?.let { { Text(it, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            leadingIcon = leadingIcon?.let { { Icon(painterResource(it), contentDescription = null) } },
            trailingIcon = trailing,
            shape = ShapeTokens.Field,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (secret) KeyboardType.Password else keyboardType,
                imeAction = imeAction,
                autoCorrectEnabled = false,
            ),
            onKeyboardAction = onKeyboardAction,
            interactionSource = interaction,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.extendedColors.field,
                unfocusedContainerColor = MaterialTheme.extendedColors.field,
                errorContainerColor = MaterialTheme.extendedColors.field,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                errorIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
        )
        if (supportingText != null) {
            Text(
                text = supportingText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) scheme.error else scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.l),
            )
        }
    }
}

/**
 * [LabeledField] for text kept outside the field (a view model's): each edit is reported through
 * [onValueChange], and a [value] the field didn't type itself (a link pasted from a chip, a search
 * cleared, a form started over) replaces what it shows. An edit that comes back from the owner
 * while the user types on is recognised as such, so fast typing never loses a keystroke.
 */
@Composable
fun LabeledField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    @DrawableRes leadingIcon: Int? = null,
    trailing: @Composable (() -> Unit)? = null,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    isError: Boolean = false,
    supportingText: String? = null,
    keyboardType: KeyboardType = KeyboardType.Uri,
    imeAction: ImeAction = ImeAction.Done,
    readOnly: Boolean = false,
    lineLimits: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
    inputTransformation: InputTransformation? = null,
    secret: Boolean = false,
    enabled: Boolean = true,
    onKeyboardAction: KeyboardActionHandler? = null,
) {
    val state = rememberTextFieldState(value)
    val currentValue by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    // What the field reported that the owner hasn't handed back yet, oldest first.
    val reported = remember { ArrayDeque<String>() }
    LaunchedEffect(value) {
        val shown = state.text.toString()
        val echo = reported.indexOf(value)
        when {
            value == shown -> reported.clear()
            // An earlier edit handed back while the user typed on: not a change from outside.
            echo >= 0 -> repeat(echo + 1) { reported.removeFirst() }
            else -> {
                reported.clear()
                state.setTextAndPlaceCursorAtEnd(value)
            }
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { text ->
            if (text != currentValue) {
                if (reported.size >= MAX_REPORTED_ECHOES) reported.removeFirst()
                reported.addLast(text)
                currentOnValueChange(text)
            }
        }
    }
    LabeledField(
        state = state,
        label = label,
        modifier = modifier,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailing = trailing,
        textStyle = textStyle,
        isError = isError,
        supportingText = supportingText,
        keyboardType = keyboardType,
        imeAction = imeAction,
        readOnly = readOnly,
        lineLimits = lineLimits,
        inputTransformation = inputTransformation,
        secret = secret,
        enabled = enabled,
        onKeyboardAction = onKeyboardAction,
    )
}

/** Read-only single-line mono value (URLs, hashes). */
@Composable
fun MonoBox(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.extendedColors.cardInset,
    /** When set, a long press copies (this is called) and a tap shows the whole text. */
    onCopy: (() -> Unit)? = null,
    copyLabel: String? = null,
) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val interaction = if (onCopy == null) {
        Modifier
    } else {
        Modifier.combinedClickable(
            onClickLabel = stringResource(if (expanded) R.string.show_less_text else R.string.show_all_text),
            onClick = { expanded = !expanded },
            onLongClickLabel = copyLabel,
            onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onCopy()
            },
        )
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.ReadOnlyFieldHeight)
            .clip(ShapeTokens.Inset)
            .background(color)
            .then(interaction)
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
            .padding(horizontal = Spacing.l - Spacing.xs / 2, vertical = Spacing.m),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.mono,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val FocusBorder = Dimens.FocusBorder

/** Wait for the keyboard animation to stop before scrolling, so the final position is used. */
private const val KEYBOARD_SETTLE_MS = 80L
private const val MAX_REPORTED_ECHOES = 32

/** Every character as a dot, the same count, so the cursor stays where it is. */
private val SecretDots = OutputTransformation {
    if (length > 0) replace(0, length, "\u2022".repeat(length))
}
