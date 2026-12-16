package com.dchernykh.chronometer.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType

/**
 * A setting that is a whole number of a range, typed in digits only, at most [digits] of them.
 * Cleared, the field stays empty and reads 0: a "0" before the cursor would make 3 typed read 30.
 * A number out of [range] is marked, and [note], when given, is said under the field.
 */
@Composable
fun WholeNumberField(
    value: Int,
    range: IntRange,
    digits: Int,
    label: String,
    tag: String,
    onChange: (Int) -> Unit,
    note: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value = if (value == 0) "" else value.toString(),
        onValueChange = { typed -> onChange(typed.filter(Char::isDigit).take(digits).toIntOrNull() ?: 0) },
        label = { Text(label) },
        supportingText = note,
        isError = value !in range,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}
