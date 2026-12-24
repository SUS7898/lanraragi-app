package com.sus7898.lrrviewer.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FiberNew
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sus7898.lrrviewer.data.FavoritesRepository
import com.sus7898.lrrviewer.data.ReadingProgress
import com.sus7898.lrrviewer.data.WriteAccess
import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.ui.common.RatingStars
import com.sus7898.lrrviewer.ui.common.formatDateTime

/**
 * Quick menu of an archive: long press on a library card, ⋮ on a continue-reading or history entry (where a long press
 * goes straight to the details). Read, details, rate, favourite, categories, NEW mark, mark as read, read from the start,
 * remove from history.
 * [archive] is null while the metadata loads, or when it failed ([error], the reduced sheet).
 *
 * The sheet opens at its full height, and "읽기" and "상세 보기" sit right below a fixed-height header: rows that appear once the
 * metadata arrives push nothing above them, so a tap never lands on a row that moved under the finger.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchiveQuickSheet(
    title: String,
    /** False for a tankoubon, which has no pages of its own. */
    readable: Boolean,
    /** 0-based page "이어 읽기" opens on; 0 = "읽기". */
    resumePage: Int,
    archive: Archive?,
    favorite: Boolean,
    favoritesSupported: Boolean,
    canEdit: Boolean,
    busy: Boolean,
    onRate: (Int?) -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleNew: () -> Unit,
    onOpenCategories: () -> Unit,
    onOpenDetail: () -> Unit,
    onRead: () -> Unit,
    onReadFromStart: () -> Unit,
    onDismiss: () -> Unit,
    progress: ReadingProgress? = null,
    loading: Boolean = false,
    error: String? = null,
    /** Null = finished already, or the number of pages is unknown. */
    onMarkCompleted: (() -> Unit)? = null,
    onRemoveProgress: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (progress != null) {
                val pages = if (progress.pageCount > 0) "${progress.page + 1} / ${progress.pageCount} 페이지" else "${progress.page + 1} 페이지"
                Text(
                    "$pages · ${formatDateTime(progress.lastReadAt / 1000)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (readable) {
                ListItem(
                    headlineContent = { Text(if (resumePage > 0) "이어 읽기 (${resumePage + 1}p)" else "읽기") },
                    leadingContent = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                    modifier = Modifier.clickableIf(error == null, onRead),
                )
            }
            ListItem(
                headlineContent = { Text("상세 보기") },
                leadingContent = { Icon(Icons.Filled.Info, contentDescription = null) },
                modifier = Modifier.clickableIf(true, onOpenDetail),
            )
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                error != null -> Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }

            if (archive != null && !archive.isTankoubon) {
                RatingStars(rating = archive.rating, enabled = canEdit && !busy, onRate = onRate, size = 44.dp)
                if (!canEdit) {
                    Text(
                        "평점·즐겨찾기·카테고리·신규 표시는 서버에 저장됩니다. ${WriteAccess.NEEDS_KEY}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (favoritesSupported) {
                    ListItem(
                        headlineContent = { Text(if (favorite) "즐겨찾기 해제" else "즐겨찾기에 추가") },
                        leadingContent = {
                            Icon(
                                if (favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                contentDescription = null,
                                tint = if (favorite) Color(0xFFE53935) else LocalContentColor.current,
                            )
                        },
                        modifier = Modifier.clickableIf(canEdit && !busy, onToggleFavorite),
                    )
                }
                ListItem(
                    headlineContent = { Text("카테고리에 추가…") },
                    leadingContent = { Icon(Icons.Filled.Folder, contentDescription = null) },
                    modifier = Modifier.clickableIf(canEdit && !busy, onOpenCategories),
                )
                ListItem(
                    headlineContent = { Text(if (archive.isnew) "신규 표시 해제" else "신규 표시") },
                    leadingContent = { Icon(Icons.Filled.FiberNew, contentDescription = null) },
                    modifier = Modifier.clickableIf(canEdit && !busy, onToggleNew),
                )
            }
            if (onMarkCompleted != null) {
                ListItem(
                    headlineContent = { Text("완독으로 표시") },
                    supportingContent = { Text("마지막 쪽까지 읽은 것으로 기록합니다") },
                    leadingContent = { Icon(Icons.Filled.DoneAll, contentDescription = null) },
                    modifier = Modifier.clickableIf(true, onMarkCompleted),
                )
            }
            if (readable && resumePage > 0) {
                ListItem(
                    headlineContent = { Text("처음부터 읽기") },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                    modifier = Modifier.clickableIf(error == null, onReadFromStart),
                )
            }
            if (progress != null && onRemoveProgress != null) {
                ListItem(
                    headlineContent = { Text("기록에서 삭제") },
                    supportingContent = { Text("이 기기의 읽기 기록만 지웁니다 (서버 진행률은 그대로)") },
                    leadingContent = { Icon(Icons.Filled.Delete, contentDescription = null) },
                    modifier = Modifier.clickableIf(true, onRemoveProgress),
                )
            }
            if (error != null && onRetry != null) {
                ListItem(
                    headlineContent = { Text("다시 시도") },
                    leadingContent = { Icon(Icons.Filled.Refresh, contentDescription = null) },
                    modifier = Modifier.clickableIf(true, onRetry),
                )
            }
        }
    }
}

/**
 * [ArchiveQuickSheet] bound to an [ArchiveQuickController], plus its snackbar notices (with "실행 취소").
 * Shared by the library, the history tab and the details screen so the sheet behaves the same in all of them.
 */
@Composable
fun ArchiveQuickSheetHost(
    quick: ArchiveQuickController,
    favorites: FavoritesRepository,
    snackbar: SnackbarHostState,
    onOpenDetail: (String) -> Unit,
    /** (archive id, page): -1 = where reading stopped, 0 = from the start. */
    onRead: (String, Int) -> Unit,
) {
    val state by quick.state.collectAsStateWithLifecycle()
    val fav by favorites.state.collectAsStateWithLifecycle()
    val notice by quick.notice.collectAsStateWithLifecycle()

    // Consumed in finally, whatever ends the snackbar (timeout, action, or this host leaving composition): otherwise a
    // cancelled "실행 취소" would come back later and could undo progress read in the meantime.
    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        try {
            val result = snackbar.showSnackbar(
                message = n.text,
                actionLabel = if (n.undoable) "실행 취소" else null,
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed && n.undoable) quick.undo(n.id)
        } finally {
            quick.consumeNotice(n.id)
        }
    }

    CategoryPickerDialog(quick.categories)

    val s = state ?: return
    ArchiveQuickSheet(
        title = s.title,
        readable = !s.isTankoubon,
        resumePage = s.resumePage,
        archive = s.archive,
        favorite = s.arcid in fav.ids,
        favoritesSupported = fav.supported,
        canEdit = quick.canEdit,
        busy = s.busy,
        onRate = quick::rate,
        onToggleFavorite = quick::toggleFavorite,
        onToggleNew = quick::toggleNew,
        onOpenDetail = { quick.close(); onOpenDetail(s.arcid) },
        onOpenCategories = quick::openCategories,
        onRead = { quick.close(); onRead(s.arcid, -1) },
        onReadFromStart = { quick.close(); onRead(s.arcid, 0) },
        onDismiss = quick::close,
        progress = s.progress,
        loading = s.loading,
        error = s.error,
        onMarkCompleted = if (s.canComplete) quick::markCompleted else null,
        onRemoveProgress = quick::removeProgress,
        onRetry = quick::retry,
    )
}

private fun Modifier.clickableIf(enabled: Boolean, onClick: () -> Unit): Modifier = this.clickable(enabled = enabled, onClick = onClick)
