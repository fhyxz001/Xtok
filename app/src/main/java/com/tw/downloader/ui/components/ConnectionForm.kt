package com.tw.downloader.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.tw.downloader.ui.theme.*

@Composable
internal fun ConnectionField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: String? = null,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange, singleLine = true, enabled = enabled,
        label = { Text(label) },
        placeholder = { Text(placeholder, color = TextTertiary, style = MaterialTheme.typography.bodyMedium) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        supportingText = supportingText?.let { { Text(it, color = TextSecondary) } },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Surface, unfocusedContainerColor = Surface,
            focusedBorderColor = Accent, unfocusedBorderColor = Border,
            focusedLabelColor = ActionInk, unfocusedLabelColor = TextSecondary,
        ),
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun ConnectionSwitch(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
        SwitchIndicator(checked, enabled)
    }
}

@Composable
internal fun SaveConnectionButton(saving: Boolean = false, onSave: () -> Unit) {
    Button(onClick = onSave, enabled = !saving, shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(if (saving) "正在保存…" else "保存", style = MaterialTheme.typography.titleMedium)
    }
}

/** Six boxes over one real text field, so the number pad, paste and screen readers keep working. */
@Composable
internal fun PairCodeField(code: String, enabled: Boolean, failed: Boolean, onChange: (String) -> Unit) {
    val shake = remember { Animatable(0f) }
    LaunchedEffect(failed) {
        if (failed) for (offset in listOf(9f, -8f, 6f, -4f, 0f)) shake.animateTo(offset, tween(48))
    }
    BasicTextField(
        value = code,
        onValueChange = { text -> onChange(text.filter { it in '0'..'9' }.take(6)) },
        enabled = enabled, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        cursorBrush = SolidColor(Color.Transparent),
        modifier = Modifier.fillMaxWidth().graphicsLayer { translationX = shake.value * density }
            .semantics { contentDescription = "6 位配对码" },
        decorationBox = { field ->
            Box {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(6) { index ->
                        val digit = code.getOrNull(index)
                        val line by animateColorAsState(when {
                            failed -> Error
                            enabled && index == code.length -> Accent
                            digit != null -> BorderStrong
                            else -> Border
                        }, label = "pair code border")
                        val size by animateFloatAsState(if (digit == null) .6f else 1f,
                            spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), label = "pair code digit")
                        Box(Modifier.weight(1f).height(54.dp).background(SurfaceVariant, MaterialTheme.shapes.small)
                            .border(1.5.dp, line, MaterialTheme.shapes.small), contentAlignment = Alignment.Center) {
                            Text(digit?.toString().orEmpty(), style = MaterialTheme.typography.headlineLarge, color = TextPrimary,
                                modifier = Modifier.graphicsLayer { scaleX = size; scaleY = size })
                        }
                    }
                }
                Box(Modifier.matchParentSize().graphicsLayer { alpha = 0f }) { field() }
            }
        },
    )
}
