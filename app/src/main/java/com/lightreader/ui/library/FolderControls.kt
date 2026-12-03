package com.lightreader.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.lightreader.R
import com.lightreader.core.util.AppStrings

/** 文件夹导航和批量整理。文件夹跨书籍/漫画保存，各书架只显示自己的书。 */
@Composable
internal fun FolderControls(state: LibraryViewModel.UiState, vm: LibraryViewModel) {
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var oldName by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var selecting by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(setOf<Long>()) }
    var moving by remember { mutableStateOf(false) }
    var dissolving by remember { mutableStateOf(false) }
    BackHandler(enabled = state.selectedFolder != null) { vm.selectFolder(null) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    LazyRow(modifier = Modifier.weight(1f), contentPadding = PaddingValues(start = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { com.lightreader.ui.components.AppChip(selected = state.selectedFolder == null, onClick = { vm.selectFolder(null) }, label = AppStrings.get(R.string.folder_all)) }
        item { com.lightreader.ui.components.AppChip(selected = state.selectedFolder == "", onClick = { vm.selectFolder("") }, label = AppStrings.get(R.string.folder_unfiled)) }
        items(state.folders, key = { it }) { folder ->
            com.lightreader.ui.components.AppChip(selected = state.selectedFolder == folder, onClick = { vm.selectFolder(folder) }, label =
                "$folder (${state.shelfBooks.count { it.folderName == folder }})")
        }
    }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.padding(end = 8.dp)) { Text(AppStrings.get(R.string.gallery_manage)) }
    }
    if (expanded) LazyRow(contentPadding = PaddingValues(horizontal = 12.dp)) {
        item { TextButton(onClick = { oldName = null; name = ""; editing = true }) { Text(AppStrings.get(R.string.folder_new)) } }
        item { TextButton(onClick = { chosen = emptySet(); selecting = true }, enabled = state.shelfBooks.isNotEmpty()) { Text(AppStrings.get(R.string.folder_organize)) } }
        if (!state.selectedFolder.isNullOrEmpty()) {
            item { TextButton(onClick = { oldName = state.selectedFolder; name = state.selectedFolder; editing = true }) { Text(AppStrings.get(R.string.folder_rename)) } }
            item { TextButton(onClick = { dissolving = true }) { Text(AppStrings.get(R.string.folder_dissolve)) } }
        }
    }
    if (editing) Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        OutlinedTextField(value = name, onValueChange = { name = it.take(60) },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text(AppStrings.get(R.string.folder_name)) })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { editing = false }) { Text(AppStrings.get(R.string.action_cancel)) }
            TextButton(enabled = name.isNotBlank() && name.trim() !in state.folders,
                onClick = { vm.saveFolder(oldName, name); editing = false }) { Text(AppStrings.get(R.string.folder_save)) }
        }
    }
    if (dissolving) AlertDialog(
        onDismissRequest = { dissolving = false }, title = { Text(AppStrings.get(R.string.folder_dissolve)) },
        text = { Text(AppStrings.get(R.string.folder_dissolve_hint)) },
        confirmButton = { TextButton(onClick = { state.selectedFolder?.let(vm::dissolveFolder); dissolving = false }) { Text(AppStrings.get(R.string.folder_dissolve)) } },
        dismissButton = { TextButton(onClick = { dissolving = false }) { Text(AppStrings.get(R.string.action_cancel)) } },
    )
    if (selecting) AlertDialog(
        onDismissRequest = { selecting = false },
        title = { Text(AppStrings.get(R.string.folder_select)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(state.shelfBooks, key = { it.id }) { book ->
                    Row(Modifier.fillMaxWidth().clickable { chosen = if (book.id in chosen) chosen - book.id else chosen + book.id }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = book.id in chosen, onCheckedChange = null)
                        Column(Modifier.weight(1f)) {
                            Text(book.title, maxLines = 2)
                            Text(book.folderName ?: AppStrings.get(R.string.folder_unfiled), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = chosen.isNotEmpty(), onClick = { selecting = false; moving = true }) { Text(AppStrings.get(R.string.folder_move)) } },
        dismissButton = { TextButton(onClick = { selecting = false }) { Text(AppStrings.get(R.string.action_cancel)) } },
    )
    if (moving) MoveToFolderDialog(state.folders, { moving = false }) { folder -> vm.moveBooks(chosen.toList(), folder); moving = false }
}

@Composable
internal fun MoveToFolderDialog(folders: List<String>, onDismiss: () -> Unit, onSelect: (String?) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(AppStrings.get(R.string.folder_move)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item { TextButton(onClick = { onSelect(null) }) { Text(AppStrings.get(R.string.folder_unfiled)) } }
                items(folders, key = { it }) { folder -> TextButton(onClick = { onSelect(folder) }) { Text(folder) } }
                if (folders.isEmpty()) item { Text(AppStrings.get(R.string.folder_create_hint)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(AppStrings.get(R.string.action_cancel)) } },
    )
}
