package com.a0soft.gphone.om7ctl.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.a0soft.gphone.om7ctl.R
import com.a0soft.gphone.om7ctl.log.LogEntry
import com.a0soft.gphone.om7ctl.log.LogLevel
import com.a0soft.gphone.om7ctl.log.LogSubsystem
import com.a0soft.gphone.om7ctl.ui.LogSeverityFilter
import com.a0soft.gphone.om7ctl.ui.theme.Om7Colors
import kotlinx.coroutines.launch

@Composable
fun LogViewerScreen(
    entries: List<LogEntry>,
    severityFilter: LogSeverityFilter,
    selectedSubsystems: Set<LogSubsystem>,
    verboseEnabled: Boolean,
    onBack: () -> Unit,
    onSelectSeverity: (LogSeverityFilter) -> Unit,
    onToggleSubsystem: (LogSubsystem) -> Unit,
    onToggleVerbose: (Boolean) -> Unit,
    onClearLogs: () -> Unit,
    onShareEmail: (includeFullMac: Boolean) -> Unit,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var showVerbosityMenu by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var showShareDialog by remember { mutableStateOf(false) }

    val isAtBottom by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    val latestEntryId = entries.lastOrNull()?.id
    LaunchedEffect(latestEntryId) {
        if (entries.isNotEmpty() && isAtBottom) {
            listState.scrollToItem(entries.lastIndex)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Om7Colors.Background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Om7Colors.Surface)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = Om7Colors.OnSurface,
                    )
                }
                Text(
                    text = stringResource(R.string.logs_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = Om7Colors.OnSurface,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    IconButton(onClick = { showVerbosityMenu = true }) {
                        Icon(
                            imageVector = Icons.Filled.BugReport,
                            contentDescription = stringResource(R.string.logs_verbosity),
                            tint = if (verboseEnabled) Om7Colors.WarnAmber else Om7Colors.OnSurface,
                        )
                    }
                    DropdownMenu(
                        expanded = showVerbosityMenu,
                        onDismissRequest = { showVerbosityMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.logs_verbosity_standard)) },
                            onClick = {
                                onToggleVerbose(false)
                                showVerbosityMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.logs_verbosity_verbose)) },
                            onClick = {
                                onToggleVerbose(true)
                                showVerbosityMenu = false
                            },
                        )
                    }
                }
                IconButton(onClick = { showClearDialog = true }) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.logs_clear),
                        tint = Om7Colors.OnSurface,
                    )
                }
                IconButton(onClick = { showShareDialog = true }) {
                    Icon(
                        imageVector = Icons.Filled.Email,
                        contentDescription = stringResource(R.string.logs_share_email),
                        tint = Om7Colors.Primary,
                    )
                }
            }

            if (verboseEnabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Om7Colors.WarnAmber.copy(alpha = 0.18f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.logs_verbose_banner),
                        style = MaterialTheme.typography.labelSmall,
                        color = Om7Colors.WarnAmber,
                    )
                }
            }

            // Severity filter row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LogSeverityFilter.entries.forEach { sev ->
                    val label = when (sev) {
                        LogSeverityFilter.ALL -> stringResource(R.string.logs_filter_all)
                        LogSeverityFilter.INFO -> stringResource(R.string.logs_filter_info)
                        LogSeverityFilter.WARN -> stringResource(R.string.logs_filter_warn)
                        LogSeverityFilter.ERROR -> stringResource(R.string.logs_filter_error)
                    }
                    FilterChip(
                        selected = severityFilter == sev,
                        onClick = { onSelectSeverity(sev) },
                        label = { Text(label) },
                    )
                }
            }

            // All 6 subsystem filter chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LogSubsystem.entries.forEach { sub ->
                    FilterChip(
                        selected = sub in selectedSubsystems,
                        onClick = { onToggleSubsystem(sub) },
                        label = { Text(sub.tag) },
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            if (entries.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.logs_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Om7Colors.OnSurfaceMuted,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(entries, key = { it.id }) { entry ->
                        val color = when (entry.level) {
                            LogLevel.ERROR -> Om7Colors.ErrorRed
                            LogLevel.WARN -> Om7Colors.WarnAmber
                            LogLevel.INFO -> Om7Colors.OnSurface
                            LogLevel.DEBUG -> Om7Colors.DebugMuted
                        }
                        Text(
                            text = entry.formatLine(),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            color = color,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (entry.level == LogLevel.ERROR) Om7Colors.ErrorRed.copy(alpha = 0.08f)
                                    else Om7Colors.Background,
                                    RoundedCornerShape(2.dp),
                                )
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
            }
        }

        if (!isAtBottom && entries.isNotEmpty()) {
            FloatingActionButton(
                onClick = {
                    scope.launch { listState.animateScrollToItem(entries.lastIndex) }
                },
                containerColor = Om7Colors.Primary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.ArrowDownward,
                    contentDescription = stringResource(R.string.logs_jump_bottom),
                    tint = Om7Colors.Background,
                )
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(stringResource(R.string.logs_clear_title)) },
            text = { Text(stringResource(R.string.logs_clear_body)) },
            confirmButton = {
                TextButton(onClick = {
                    onClearLogs()
                    showClearDialog = false
                }) {
                    Text(stringResource(R.string.action_clear), color = Om7Colors.ErrorRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showShareDialog) {
        var includeFullMac by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showShareDialog = false },
            title = { Text(stringResource(R.string.logs_share_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.logs_share_body))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = includeFullMac,
                            onCheckedChange = { includeFullMac = it },
                        )
                        Text(
                            text = stringResource(R.string.logs_share_include_mac),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val mac = includeFullMac
                    showShareDialog = false
                    onShareEmail(mac)
                }) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showShareDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}
