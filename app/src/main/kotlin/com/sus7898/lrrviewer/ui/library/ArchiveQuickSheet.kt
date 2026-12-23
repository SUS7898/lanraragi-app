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
import androidx.compose.material.icons.filled.Info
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
import com.sus7898.lrrviewer.data.api.Archive
import com.sus7898.lrrviewer.ui.common.RatingStars
import com.sus7898.lrrviewer.ui.common.formatDateTime

/**
 * Quick menu of an archive: long press on a library card, ⋮ on a continue-reading or history entry (where a long press
 * goes straight to the details). Details, rate, favourite, NEW flag, mark as read, read from the start, remove from history.
 * [archive] is null while the metadata loads, or when it failed ([error], the reduced sheet).
 *
 * The sheet opens at its full height, and "상세 보기" sits right below a fixed-height header: rows that appear once the
 * metadata arrives push nothing above them, so a tap never lands on a row that moved under the finger.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchiveQuickSheet(
    title: String,
    archive: Archive?,
    favorite: Boolean,
    favoritesSupported: Boolean,
    canEdit: Boolean,
    busy: Boolean,
    onRate: (Int?) -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleNew: () -> Unit,
    onOpenDetail: () -> Unit,
    onReadFromStart: () -> Unit,
    onDismiss: () -> Unit,
    progress: ReadingProgress? = null,
    loading: Boolean = false,
    error: String? = null,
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
                        "평점·즐겨찾기·NEW는 서버에 저장되므로 설정에서 API 키를 입력해야 바꿀 수 있습니다.",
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
                    headlineContent = { Text(if (archive.isnew) "NEW 표시 해제" else "NEW 표시") },
                    leadingContent = { Icon(Icons.Filled.FiberNew, contentDescription = null) },
                    modifier = Modifier.clickableIf(canEdit && !busy, onToggleNew),
                )
            }
            // Needs a page count: the history row's, else the server's.
            val canComplete = progress != null && !progress.isCompleted && error == null &&
                (progress.pageCount > 0 || (archive?.pagecount ?: 0) > 0)
            if (canComplete && onMarkCompleted != null) {
                ListItem(
                    headlineContent = { Text("완독으로 표시") },
                    supportingContent = { Text("이어 읽기에서 빠집니다") },
                    leadingContent = { Icon(Icons.Filled.DoneAll, contentDescription = null) },
                    modifier = Modifier.clickableIf(true, onMarkCompleted),
                )
            }
            if (archive != null && !archive.isTankoubon) {
                ListItem(
                    headlineContent = { Text("처음부터 읽기") },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                    modifier = Modifier.clickableIf(true, onReadFromStart),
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
 * Shared by the library and the history tab so the sheet behaves the same in both.
 */
@Composable
fun ArchiveQuickSheetHost(
    quick: ArchiveQuickController,
    favorites: FavoritesRepository,
    snackbar: SnackbarHostState,
    onOpenDetail: (String) -> Unit,
    onReadFromStart: (String) -> Unit,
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

    val s = state ?: return
    ArchiveQuickSheet(
        title = s.title,
        archive = s.archive,
        favorite = s.arcid in fav.ids,
        favoritesSupported = fav.supported,
        canEdit = quick.canEdit,
        busy = s.busy,
        onRate = quick::rate,
        onToggleFavorite = quick::toggleFavorite,
        onToggleNew = quick::toggleNew,
        onOpenDetail = { quick.close(); onOpenDetail(s.arcid) },
        onReadFromStart = { quick.close(); onReadFromStart(s.arcid) },
        onDismiss = quick::close,
        progress = s.progress,
        loading = s.loading,
        error = s.error,
        onMarkCompleted = quick::markCompleted,
        onRemoveProgress = quick::removeProgress,
        onRetry = quick::retry,
    )
}

private fun Modifier.clickableIf(enabled: Boolean, onClick: () -> Unit): Modifier = this.clickable(enabled = enabled, onClick = onClick)
