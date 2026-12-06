package org.mangadownloader.android

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val downloader: DownloaderViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receiveShare(intent)
        downloader.loadSharedLink()
        enableEdgeToEdge()
        setContent {
            val context = LocalContext.current
            val dark = isSystemInDarkTheme()
            val colors = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dark -> dynamicDarkColorScheme(context)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicLightColorScheme(context)
                dark -> darkColorScheme(primary = Color(0xFFA8CDC1), onPrimary = Color(0xFF12352D))
                else -> lightColorScheme(primary = Color(0xFF2C6757), primaryContainer = Color(0xFFB7EDDA))
            }
            MaterialTheme(colorScheme = colors) {
                DownloaderScreen(downloader)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveShare(intent)
    }

    private fun receiveShare(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            downloader.receiveSharedText(intent.getCharSequenceExtra(Intent.EXTRA_TEXT))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloaderScreen(viewModel: DownloaderViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val snackbars = remember { SnackbarHostState() }
    val noViewer = stringResource(R.string.no_archive_viewer)
    val titleStyle = MaterialTheme.typography.titleMedium
    val titleBarHeight = maxOf(64.dp, with(LocalDensity.current) { titleStyle.lineHeight.toDp() * 2 })
    var showExport by rememberSaveable { mutableStateOf(false) }
    var showRecent by rememberSaveable { mutableStateOf(false) }
    var showRange by rememberSaveable { mutableStateOf(false) }
    var folderSeries by rememberSaveable { mutableStateOf<String?>(null) }
    var startAfterFolder by rememberSaveable { mutableStateOf(false) }
    var editLink by rememberSaveable { mutableStateOf(false) }
    val series = state.series
    val canSelectMultiple = remember(series) { series?.chapters?.count { !it.locked }?.let { it > 1 } == true }
    var chapterQuery by rememberSaveable(series?.url) { mutableStateOf("") }
    val chapters = remember(series, chapterQuery) { series?.chapters.orEmpty().matching(chapterQuery) }
    val saveCbz = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ArchiveFormat.CBZ.mimeType)) { uri ->
        uri?.let(viewModel::saveArchive)
    }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ArchiveFormat.ZIP.mimeType)) { uri ->
        uri?.let(viewModel::saveArchive)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val target = folderSeries
        val start = startAfterFolder
        folderSeries = null
        startAfterFolder = false
        if (uri != null && viewModel.setFolder(target, uri) && start) viewModel.downloadChapters()
    }
    val chooseFolder = { start: Boolean ->
        focus.clearFocus()
        folderSeries = series?.url
        startAfterFolder = start
        pickFolder.launch(state.folder)
    }
    val canChangeSeries = !state.busy && state.archive == null
    val load = {
        focus.clearFocus()
        editLink = false
        viewModel.loadSeries()
    }
    val paste = {
        focus.clearFocus()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val clip = clipboard?.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text else null
        viewModel.pasteAndOpen(text)
    }
    LaunchedEffect(series) {
        if (series != null) {
            listState.scrollToItem(chapters.indexOfFirst { it.id == state.selected }.coerceAtLeast(0))
        }
    }
    LaunchedEffect(state.listing) {
        if (state.listing) editLink = false
    }
    BackHandler(state.multiSelect && canChangeSeries && !editLink && !showRecent && !showExport) {
        viewModel.setMultiSelect(false)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.app_name),
                        style = titleStyle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                expandedHeight = titleBarHeight,
                actions = {
                    IconButton(onClick = { focus.clearFocus(); showRecent = true }) {
                        ActionIcon(R.drawable.ic_history, stringResource(R.string.recent))
                    }
                    IconButton(
                        onClick = {
                            focus.clearFocus()
                            editLink = false
                            chapterQuery = ""
                            viewModel.resetScreen()
                        },
                        enabled = canChangeSeries && (state.url.isNotEmpty() || series != null || state.error != null),
                    ) {
                        ActionIcon(R.drawable.ic_restart_alt, stringResource(R.string.reset_screen))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
        bottomBar = {
            if ((state.series != null && !editLink) || state.archive != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                        DownloadActions(
                            state,
                            viewModel,
                            selectionVisible = chapters.any { it.id == state.selected && !it.locked },
                            startDownload = {
                                focus.clearFocus()
                                if (state.selectedChapters.size > 1 && state.folder == null) chooseFolder(true)
                                else viewModel.downloadChapters()
                            },
                            openSaved = { archive ->
                                if (!openArchive(context, archive)) scope.launch { snackbars.showSnackbar(noViewer) }
                            },
                            editExport = {
                                focus.clearFocus()
                                showExport = true
                            },
                        ) { name ->
                            if (name.endsWith(".zip")) saveZip.launch(name)
                            else saveCbz.launch(name)
                        }
                    }
                }
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
                if (series == null || editLink) {
                    LinkForm(state, canChangeSeries, viewModel::setUrl, load, paste)
                }
                state.error?.takeIf { (series == null || editLink) && state.archive == null }?.let { error ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.error_title), style = MaterialTheme.typography.titleMedium)
                            Text(error, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (series != null && !editLink) {
                    Column(
                        Modifier.padding(horizontal = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(series.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.chapters), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            if (state.multiSelect) {
                                TextButton(onClick = { viewModel.setMultiSelect(!state.multiSelect) }, enabled = canChangeSeries) {
                                    Text(stringResource(R.string.stop_selecting))
                                }
                            } else if (canSelectMultiple) {
                                IconButton(onClick = { viewModel.setMultiSelect(true) }, enabled = canChangeSeries) {
                                    ActionIcon(R.drawable.ic_checklist, stringResource(R.string.select_chapters))
                                }
                            }
                            if (!state.multiSelect) {
                                TextButton(onClick = { editLink = true }, enabled = canChangeSeries) {
                                    Text(stringResource(R.string.change_link))
                                }
                            }
                        }
                        if (state.multiSelect && series.chapters.any { !it.locked && it.number != null }) {
                            TextButton(onClick = { focus.clearFocus(); showRange = true }, enabled = canChangeSeries) {
                                Text(stringResource(R.string.select_range))
                            }
                        }
                        if (series.chapters.size > 1) {
                            OutlinedTextField(
                                value = chapterQuery,
                                onValueChange = { chapterQuery = it; scope.launch { listState.scrollToItem(0) } },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text(stringResource(R.string.chapter_search)) },
                                singleLine = true,
                                enabled = canChangeSeries,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                                leadingIcon = { ActionIcon(R.drawable.ic_search) },
                                trailingIcon = if (chapterQuery.isNotBlank()) {
                                    {
                                        IconButton(
                                            enabled = canChangeSeries,
                                            onClick = {
                                                chapterQuery = ""
                                                scope.launch { listState.scrollToItem(0) }
                                            },
                                        ) { ActionIcon(R.drawable.ic_close, stringResource(R.string.clear_search)) }
                                    }
                                } else null,
                            )
                        }
                        val notice = when (series.linkIssue) {
                            "locked" -> R.string.linked_chapter_locked
                            "unavailable" -> R.string.linked_chapter_unavailable
                            else -> null
                        }
                        if (notice != null) {
                            Surface(
                                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    stringResource(notice),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        state.nextChapter?.takeUnless { state.multiSelect }?.let { next ->
                            TextButton(onClick = {
                                focus.clearFocus()
                                chapterQuery = ""
                                viewModel.selectChapter(next.id)
                                scope.launch { listState.scrollToItem(series.chapters.indexOf(next)) }
                            }, enabled = canChangeSeries) {
                                Text(stringResource(R.string.next_chapter, next.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        HorizontalDivider(Modifier.padding(top = 4.dp))
                    }
                    if (chapters.isEmpty()) {
                        Text(
                            stringResource(R.string.no_chapter_matches),
                            Modifier.padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().weight(1f)
                            .then(if (state.multiSelect) Modifier else Modifier.selectableGroup()),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        items(chapters, key = { it.id }) { chapter ->
                            ChapterRow(
                                chapter = chapter,
                                selected = if (state.multiSelect) chapter.id in state.selectedChapters else state.selected == chapter.id,
                                enabled = canChangeSeries,
                                multiSelect = state.multiSelect,
                                longSelect = if (canSelectMultiple) {
                                    { focus.clearFocus(); viewModel.setMultiSelect(true, chapter.id) }
                                } else null,
                                select = { focus.clearFocus(); viewModel.selectChapter(chapter.id) },
                            )
                        }
                    }
                }
                if (series != null && editLink) {
                    TextButton(onClick = { editLink = false }, modifier = Modifier.align(Alignment.End).padding(end = 16.dp)) {
                        Text(stringResource(R.string.back_to_chapters))
                    }
                }
            }
        }
    }
    if (showExport && !state.busy && state.archive == null) {
        ExportOptions(
            state.format, state.png, viewModel::setExport,
            folderSet = state.folder != null,
            chooseFolder = if (series != null) {
                { showExport = false; chooseFolder(false) }
            } else null,
            forgetFolder = { viewModel.setFolder(series?.url, null) },
        ) { showExport = false }
    }
    if (showRange && state.multiSelect && canChangeSeries) {
        SelectRangeDialog(viewModel::selectRange) { showRange = false }
    }
    if (showRecent) {
        RecentSeriesSheet(state.recents, canChangeSeries, close = { showRecent = false }) {
            showRecent = false
            editLink = false
            viewModel.openRecent(it)
        }
    }
}

@Composable
private fun LinkForm(
    state: DownloaderState,
    canChange: Boolean,
    setUrl: (String) -> Unit,
    load: () -> Unit,
    paste: () -> Unit,
) {
    val canLoad = canChange && state.url.isNotBlank()
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = state.url,
                onValueChange = setUrl,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.link_label)) },
                placeholder = { Text("https://…") },
                enabled = canChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (canLoad) load() }),
            )
            if (state.url.isBlank()) {
                Button(onClick = paste, enabled = canChange, modifier = Modifier.fillMaxWidth()) {
                    ActionLabel(R.drawable.ic_content_paste, stringResource(R.string.paste_and_open))
                }
            } else {
                Button(onClick = load, enabled = canLoad, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.find_chapters))
                }
                TextButton(onClick = paste, enabled = canChange, modifier = Modifier.align(Alignment.End)) {
                    ActionLabel(R.drawable.ic_content_paste, stringResource(R.string.paste_and_open))
                }
            }
            if (state.listing) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.loading_chapters), style = MaterialTheme.typography.bodyMedium)
            }
            if (state.sharedLink != null) {
                Text(
                    stringResource(R.string.share_waiting),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun ChapterRow(
    chapter: Chapter,
    selected: Boolean,
    enabled: Boolean,
    multiSelect: Boolean,
    longSelect: (() -> Unit)?,
    select: () -> Unit,
) {
    val selectable = enabled && !chapter.locked
    ListItem(
        headlineContent = { Text(chapter.label) },
        supportingContent = if (chapter.locked || chapter.language.isNotBlank() || chapter.group.isNotBlank()) {
            { ChapterDetails(chapter, selected) }
        } else null,
        leadingContent = {
            if (multiSelect) Checkbox(checked = selected, onCheckedChange = null, enabled = selectable)
            else RadioButton(selected = selected, onClick = null, enabled = selectable)
        },
        colors = ListItemDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        ),
        modifier = Modifier.clip(MaterialTheme.shapes.medium).then(
            if (multiSelect) {
                Modifier.toggleable(selected, enabled = selectable, role = Role.Checkbox, onValueChange = { select() })
            } else {
                Modifier.semantics { this.selected = selected }
                    .combinedClickable(
                        enabled = selectable, role = Role.RadioButton, onClick = select, onLongClick = longSelect,
                        onLongClickLabel = stringResource(R.string.select_chapters),
                    )
            }
        ),
    )
}

@Composable
private fun ChapterDetails(chapter: Chapter, selected: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (chapter.language.isNotBlank()) {
            Surface(
                shape = MaterialTheme.shapes.extraSmall,
                color = if (selected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Text(
                    chapter.language.uppercase(Locale.ROOT),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        val detail = if (chapter.locked) stringResource(R.string.chapter_locked) else chapter.group
        if (detail.isNotBlank()) {
            Text(detail, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ActionIcon(@DrawableRes drawable: Int, description: String? = null) {
    Icon(painterResource(drawable), contentDescription = description, modifier = Modifier.size(24.dp))
}

@Composable
private fun ActionLabel(@DrawableRes drawable: Int, label: String) {
    Icon(painterResource(drawable), contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(label, textAlign = TextAlign.Center)
}

@Composable
private fun DownloadActions(
    state: DownloaderState,
    viewModel: DownloaderViewModel,
    selectionVisible: Boolean,
    startDownload: () -> Unit,
    openSaved: (SavedArchive) -> Unit,
    editExport: () -> Unit,
    save: (String) -> Unit,
) {
    Column(
        Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val progress = state.progress
        val archive = state.archive
        val saved = state.saved
        if (state.sharedLink != null) {
            Text(
                stringResource(R.string.share_waiting),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        state.error?.let { error ->
            Text(
                error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 4,
            )
        }
        when {
            progress != null -> {
                val message = when {
                    state.cancelling -> stringResource(R.string.cancelling)
                    progress.phase == "saving" -> stringResource(R.string.saving, state.format.name)
                    progress.phase == "packing" -> stringResource(R.string.packing)
                    progress.phase == "converting" -> stringResource(R.string.png_progress, progress.completed, progress.total)
                    progress.total > 0 -> stringResource(R.string.pages_progress, progress.completed, progress.total)
                    else -> stringResource(R.string.fetching_pages)
                }
                Text(
                    if (progress.chapters > 1) stringResource(R.string.batch_progress, progress.chapter, progress.chapters, message)
                    else message,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (progress.total > 0 && !state.cancelling) {
                    LinearProgressIndicator(
                        progress = { (progress.completed.toFloat() / progress.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                TextButton(onClick = viewModel::cancelDownload, enabled = !state.cancelling, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.cancel))
                }
            }
            archive != null -> {
                val format = ArchiveFormat.fromExtension(archive.extension)
                Text(
                    stringResource(if (state.saving) R.string.saving else R.string.archive_ready, format.name),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleSmall,
                )
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = viewModel::discardArchive, enabled = !state.saving) {
                        Text(stringResource(R.string.discard))
                    }
                    Button(onClick = { save(archive.name) }, enabled = !state.saving) {
                        ActionLabel(R.drawable.ic_download, stringResource(R.string.save, format.name))
                    }
                }
            }
            else -> {
                if (saved != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (state.savedCount > 1 || state.wasCancelled) {
                                pluralStringResource(R.plurals.archives_saved, state.savedCount, state.savedCount)
                            } else stringResource(R.string.saved, saved.name),
                            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        FilledTonalButton(onClick = { openSaved(saved) }) {
                            ActionLabel(R.drawable.ic_open_in_new, stringResource(R.string.open_archive))
                        }
                    }
                }
                if (state.wasCancelled) {
                    Text(
                        stringResource(R.string.cancelled),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                FilledTonalButton(onClick = editExport, modifier = Modifier.fillMaxWidth()) {
                    val pages = stringResource(if (state.png) R.string.pages_png else R.string.pages_original)
                    Icon(
                        painterResource(R.drawable.ic_tune),
                        contentDescription = stringResource(R.string.export_title),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.export_summary, state.format.name, pages), textAlign = TextAlign.Center)
                }
                val count = state.selectedChapters.size
                Button(
                    onClick = startDownload,
                    enabled = if (state.multiSelect) count > 0 else selectionVisible,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val label = when {
                        count > 1 -> pluralStringResource(R.plurals.download_chapters, count, count)
                        state.multiSelect && count == 0 -> stringResource(R.string.select_chapters)
                        else -> stringResource(R.string.download, state.format.name)
                    }
                    ActionLabel(R.drawable.ic_download, label)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecentSeriesSheet(
    recents: List<RecentSeries>,
    enabled: Boolean,
    close: () -> Unit,
    open: (RecentSeries) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(
            stringResource(R.string.recent_series),
            Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
            style = MaterialTheme.typography.headlineSmall,
        )
        if (recents.isEmpty()) {
            Text(stringResource(R.string.no_recents), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp))
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(recents, key = { it.url }) { recent ->
                    FilledTonalButton(
                        onClick = { open(recent) },
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        shape = MaterialTheme.shapes.large,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(recent.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                recent.lastChapter?.let { stringResource(R.string.last_saved_chapter, it) }
                                    ?: android.net.Uri.parse(recent.url).host.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun openArchive(context: Context, archive: SavedArchive): Boolean {
    val format = ArchiveFormat.fromExtension(archive.name.substringAfterLast('.'))
    val types = if (format == ArchiveFormat.CBZ) listOf(format.mimeType, "application/x-cbz") else listOf(format.mimeType)
    for (mimeType in types) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(archive.uri, mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            // Some readers register only the alternate CBZ MIME type.
        } catch (_: SecurityException) {
            return false
        }
    }
    return false
}

private fun List<Chapter>.matching(query: String): List<Chapter> {
    val input = query.trim()
    if (input.isEmpty()) return this
    val number = input.replace(',', '.').toDoubleOrNull()
    return if (number != null) filter { it.number == number }
    else filter { it.label.contains(input, ignoreCase = true) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportOptions(
    format: ArchiveFormat,
    png: Boolean,
    apply: (ArchiveFormat, Boolean) -> Unit,
    folderSet: Boolean,
    chooseFolder: (() -> Unit)?,
    forgetFolder: () -> Unit,
    close: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.align(Alignment.CenterHorizontally)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.export_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.archive_format), style = MaterialTheme.typography.titleSmall)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ArchiveFormat.entries.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = format == option,
                        onClick = { apply(option, png) },
                        shape = SegmentedButtonDefaults.itemShape(index, ArchiveFormat.entries.size),
                    ) { Text(option.name) }
                }
            }
            Text(stringResource(R.string.page_format), style = MaterialTheme.typography.titleSmall)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !png,
                    onClick = { apply(format, false) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text(stringResource(R.string.pages_original)) }
                SegmentedButton(
                    selected = png,
                    onClick = { apply(format, true) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text(stringResource(R.string.pages_png)) }
            }
            if (png) {
                Text(
                    stringResource(R.string.png_size_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (chooseFolder != null) {
                Text(stringResource(R.string.series_folder), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(if (folderSet) R.string.folder_set else R.string.folder_unset),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = chooseFolder, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (folderSet) R.string.change_folder else R.string.choose_folder))
                }
                if (folderSet) {
                    TextButton(onClick = forgetFolder) { Text(stringResource(R.string.forget_folder)) }
                }
            }
            Button(onClick = close, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.done))
            }
        }
    }
}

@Composable
private fun SelectRangeDialog(select: (Double, Double) -> Boolean, close: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.select_range)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it; invalid = false },
                label = { Text(stringResource(R.string.range_example)) },
                isError = invalid,
                supportingText = if (invalid) {
                    { Text(stringResource(R.string.range_error)) }
                } else null,
                singleLine = true,
            )
        },
        confirmButton = {
            Button(onClick = {
                val parts = input.trim().split('-', '–', '—')
                val start = parts.getOrNull(0)?.trim()?.replace(',', '.')?.toDoubleOrNull()
                val end = parts.getOrNull(1)?.trim()?.replace(',', '.')?.toDoubleOrNull()
                if (parts.size == 2 && start != null && end != null && start.isFinite() && end.isFinite()
                    && start <= end && select(start, end)
                ) close()
                else invalid = true
            }) { Text(stringResource(R.string.apply_range)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}
