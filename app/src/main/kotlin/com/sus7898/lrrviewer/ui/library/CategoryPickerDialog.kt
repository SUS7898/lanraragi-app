package com.sus7898.lrrviewer.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** [CategoryPicker] on screen: one check box per static category and a field for a new one. */
@Composable
fun CategoryPickerDialog(picker: CategoryPicker) {
    val state by picker.state.collectAsStateWithLifecycle()
    val s = state ?: return
    var name by rememberSaveable(s.arcid) { mutableStateOf("") }
    val create = { picker.create(name) { name = "" } }
    AlertDialog(
        onDismissRequest = picker::close,
        title = { Text("카테고리") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val error = s.error
                when {
                    s.loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
                    error != null -> {
                        Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = picker::retry) { Text("다시 시도") }
                    }
                    else -> {
                        if (s.categories.isEmpty()) Text("아직 카테고리가 없습니다.", style = MaterialTheme.typography.bodyMedium)
                        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                            s.categories.forEach { c ->
                                val checked = s.arcid in c.archives
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .toggleable(value = checked, enabled = c.id !in s.busy, role = Role.Checkbox) { picker.toggle(c.id) },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Checkbox(checked = checked, onCheckedChange = null, enabled = c.id !in s.busy)
                                    Text((if (c.pinned) "📌 " else "") + c.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it },
                                label = { Text("새 카테고리…") },
                                singleLine = true,
                                enabled = !s.creating,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { create() }),
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = create, enabled = name.isNotBlank() && !s.creating) { Text("만들기") }
                        }
                        s.failure?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = picker::close) { Text("닫기") } },
    )
}
