package org.opentreadecg.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.opentreadecg.app.R
import org.opentreadecg.app.ui.Formatting
import org.opentreadecg.core.ftms.InclineScaleProfile

private enum class InclineChoice { STANDARD, MATRIX, CUSTOM }

@Composable
fun InclineProfileDialog(
    current: InclineScaleProfile,
    onSave: (InclineScaleProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    var choice by rememberSaveable {
        mutableStateOf(
            when (current) {
                InclineScaleProfile.Standard -> InclineChoice.STANDARD
                InclineScaleProfile.MatrixVision15Pct -> InclineChoice.MATRIX
                is InclineScaleProfile.Custom -> InclineChoice.CUSTOM
            },
        )
    }
    var factorText by rememberSaveable { mutableStateOf(Formatting.factor(current.factor)) }
    val factor = Formatting.parseInclineFactor(factorText)
    val selected = when (choice) {
        InclineChoice.STANDARD -> InclineScaleProfile.Standard
        InclineChoice.MATRIX -> InclineScaleProfile.MatrixVision15Pct
        InclineChoice.CUSTOM -> factor?.let(InclineScaleProfile::Custom)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.incline_dialog_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.incline_dialog_text), Modifier.padding(bottom = 8.dp))
                Column(Modifier.selectableGroup()) {
                    RadioRow(
                        stringResource(R.string.incline_standard),
                        stringResource(R.string.incline_standard_hint),
                        choice == InclineChoice.STANDARD,
                    ) { choice = InclineChoice.STANDARD }
                    RadioRow(
                        stringResource(R.string.incline_matrix),
                        stringResource(R.string.incline_matrix_hint),
                        choice == InclineChoice.MATRIX,
                    ) { choice = InclineChoice.MATRIX }
                    RadioRow(
                        stringResource(R.string.incline_custom),
                        stringResource(R.string.incline_custom_hint),
                        choice == InclineChoice.CUSTOM,
                    ) { choice = InclineChoice.CUSTOM }
                }
                if (choice == InclineChoice.CUSTOM) {
                    OutlinedTextField(
                        value = factorText,
                        onValueChange = { factorText = it.take(8) },
                        label = { Text(stringResource(R.string.incline_factor)) },
                        supportingText = { Text(stringResource(R.string.incline_factor_range)) },
                        isError = factor == null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { selected?.let(onSave) }, enabled = selected != null) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
fun RadioRow(title: String, hint: String?, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 14.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (hint != null) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
