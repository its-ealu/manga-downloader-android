package org.mangadownloader.android

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import bridge.Bridge
import bridge.Download
import bridge.Listing
import bridge.Progress
import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class Chapter(
    val id: Int,
    val label: String,
    val locked: Boolean,
    val number: Double?,
    val language: String,
    val group: String,
)

internal data class Series(
    val title: String,
    val chapters: List<Chapter>,
    val linked: Int,
    val url: String,
    val linkIssue: String,
)

internal data class DownloadProgress(
    val phase: String,
    val completed: Int = 0,
    val total: Int = 0,
    val chapter: Int = 1,
    val chapters: Int = 1,
)

internal data class SavedArchive(val name: String, val uri: Uri)

internal enum class ArchiveFormat(val extension: String, val mimeType: String) {
    CBZ("cbz", "application/vnd.comicbook+zip"),
    ZIP("zip", "application/zip");

    companion object {
        fun fromExtension(extension: String?) = entries.firstOrNull { it.extension == extension } ?: CBZ
    }
}

internal data class DownloaderState(
    val url: String = "",
    val series: Series? = null,
    val selected: Int? = null,
    val multiSelect: Boolean = false,
    val selectedChapters: Set<Int> = emptySet(),
    val folder: Uri? = null,
    val listing: Boolean = false,
    val progress: DownloadProgress? = null,
    val cancelling: Boolean = false,
    val archive: File? = null,
    val saving: Boolean = false,
    val saved: SavedArchive? = null,
    val savedCount: Int = 0,
    val wasCancelled: Boolean = false,
    val error: String? = null,
    val format: ArchiveFormat = ArchiveFormat.CBZ,
    val png: Boolean = false,
    val sharedLink: String? = null,
    val recents: List<RecentSeries> = emptyList(),
    val nextChapter: Chapter? = null,
) {
    val busy: Boolean get() = listing || progress != null || saving
}

internal class DownloaderViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val cacheDir = application.cacheDir
    private val resolver = application.contentResolver
    private val preferences = application.getSharedPreferences("export", Context.MODE_PRIVATE)
    private val folders = application.getSharedPreferences("seriesFolders", Context.MODE_PRIVATE)
    private val recents = RecentSeriesStore(application.getSharedPreferences("history", Context.MODE_PRIVATE))
    private val currentState = MutableStateFlow(
        DownloaderState(
            url = savedState.get<String>("url").orEmpty(),
            archive = savedState.get<String>("archive")?.let(::File)?.takeIf(File::isFile),
            format = ArchiveFormat.fromExtension(preferences.getString("format", null)),
            png = preferences.getBoolean("png", false),
            sharedLink = savedState.get<String>("sharedLink"),
            recents = recents.read(),
        )
    )
    val state = currentState.asStateFlow()
    private var listing: Listing? = null
    private var download: Download? = null

    fun setUrl(url: String) {
        savedState["url"] = url
        currentState.update { it.copy(url = url) }
    }

    fun resetScreen() {
        val current = currentState.value
        if (current.busy || current.archive != null) return
        listing = null
        savedState.remove<String>("url")
        savedState.remove<String>("sharedLink")
        currentState.update {
            DownloaderState(format = it.format, png = it.png, recents = it.recents)
        }
    }

    fun receiveSharedText(text: CharSequence?) {
        val url = text?.let(::sharedHttpsLink)
        if (url == null) {
            currentState.update { it.copy(error = getApplication<Application>().getString(R.string.share_requires_link)) }
            return
        }
        savedState["sharedLink"] = url
        currentState.update { it.copy(sharedLink = url) }
        loadSharedLink()
    }

    fun pasteAndOpen(text: CharSequence?) {
        val url = text?.let(::sharedHttpsLink)
        if (url == null) {
            currentState.update { it.copy(error = getApplication<Application>().getString(R.string.clipboard_requires_link)) }
            return
        }
        setUrl(url)
        loadSeries()
    }

    fun loadSharedLink() {
        val current = currentState.value
        val url = current.sharedLink ?: return
        if (current.busy || current.archive != null) return
        savedState.remove<String>("sharedLink")
        currentState.update { it.copy(sharedLink = null) }
        setUrl(url)
        loadSeries()
    }

    fun setExport(format: ArchiveFormat, png: Boolean) {
        if (currentState.value.busy || currentState.value.archive != null) return
        preferences.edit().putString("format", format.extension).putBoolean("png", png).apply()
        currentState.update { it.copy(format = format, png = png) }
    }

    fun openRecent(recent: RecentSeries) {
        val current = currentState.value
        if (current.busy || current.archive != null) return
        setUrl(recent.url)
        loadSeries(resume = true)
    }

    fun loadSeries(resume: Boolean = false) {
        val current = currentState.value
        if (current.busy || current.archive != null || current.url.isBlank()) return

        listing = null
        currentState.update {
            it.copy(
                series = null, selected = null, selectedChapters = emptySet(), multiSelect = false,
                folder = null, nextChapter = null, listing = true, saved = null, savedCount = 0,
                wasCancelled = false, error = null,
            )
        }
        viewModelScope.launch {
            try {
                val (source, series, aliases) = withContext(Dispatchers.IO) {
                    val source = Bridge.open(current.url)
                    val aliases = current.recents.map { it.url }.filter(source::matchesSeriesURL).toSet()
                    Triple(source, parseSeries(source.details()), aliases)
                }
                listing = source
                val recent = RecentSeries(series.url, series.title)
                val history = recents.remember(recent, aliases)
                val next = nextAfter(series, history.first())
                val selected = if (resume) next?.id ?: series.linked.takeIf { it >= 0 }
                else series.linked.takeIf { it >= 0 }
                currentState.update {
                    it.copy(
                        series = series, selected = selected, nextChapter = next, listing = false,
                        recents = history, folder = folders.getString(series.url, null)?.let(Uri::parse),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentState.update { it.copy(listing = false, error = error.message ?: error.toString()) }
            }
            loadSharedLink()
        }
    }

    fun selectChapter(id: Int) {
        currentState.update {
            if (it.busy || it.archive != null || it.series?.chapters?.none { chapter -> chapter.id == id && !chapter.locked } != false) {
                return@update it
            }
            val selection = if (id in it.selectedChapters) it.selectedChapters - id else it.selectedChapters + id
            if (it.multiSelect) it.copy(selectedChapters = selection, saved = null, savedCount = 0, wasCancelled = false, error = null)
            else it.copy(selected = id, saved = null, savedCount = 0, wasCancelled = false, error = null)
        }
    }

    fun setMultiSelect(enabled: Boolean, id: Int? = currentState.value.selected) {
        currentState.update {
            if (it.busy || it.archive != null) it
            else it.copy(
                multiSelect = enabled, selectedChapters = if (enabled) setOfNotNull(id) else emptySet(),
                saved = null, savedCount = 0, wasCancelled = false, error = null,
            )
        }
    }

    fun selectRange(start: Double, end: Double): Boolean {
        val current = currentState.value
        if (current.busy || current.archive != null || !current.multiSelect) return false
        val ids = current.series?.chapters.orEmpty()
            .filter { !it.locked && it.number != null && it.number in start..end }
            .map { it.id }
        if (ids.isEmpty()) return false
        currentState.update { it.copy(selectedChapters = it.selectedChapters + ids) }
        return true
    }

    fun setFolder(seriesUrl: String?, uri: Uri?): Boolean {
        val current = currentState.value
        if (seriesUrl == null || current.series?.url != seriesUrl || current.busy || current.archive != null) return false
        if (uri != null) {
            try {
                resolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                currentState.update { it.copy(error = getApplication<Application>().getString(R.string.folder_permission_error)) }
                return false
            }
        }
        folders.edit().putString(seriesUrl, uri?.toString()).apply()
        val previous = current.folder
        if (previous != null && previous != uri && previous.toString() !in folders.all.values) {
            runCatching {
                resolver.releasePersistableUriPermission(
                    previous, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        currentState.update { it.copy(folder = uri, error = null) }
        return true
    }

    fun downloadChapters() {
        val current = currentState.value
        val source = listing ?: return
        val series = current.series ?: return
        val selection = if (current.multiSelect) current.selectedChapters else setOfNotNull(current.selected)
        val chapters = series.chapters.filter { !it.locked && it.id in selection }
        if (current.busy || current.archive != null || chapters.isEmpty()) return
        if (chapters.size > 1 && current.folder == null) return

        currentState.update {
            it.copy(progress = DownloadProgress("fetching", chapters = chapters.size), saved = null, savedCount = 0,
                wasCancelled = false, error = null)
        }
        viewModelScope.launch {
            try {
                for ((index, chapter) in chapters.withIndex()) {
                    if (currentState.value.cancelling) break
                    val progress = DownloadProgress("fetching", chapter = index + 1, chapters = chapters.size)
                    val attempt = source.newDownload(chapter.id, current.format.extension, current.png)
                    download = attempt
                    currentState.update { it.copy(progress = progress) }
                    val file = withContext(Dispatchers.IO) {
                        File(attempt.run(cacheDir.absolutePath, object : Progress {
                            override fun update(phase: String, completed: Int, total: Int) {
                                currentState.update {
                                    it.copy(progress = progress.copy(phase = phase, completed = completed, total = total))
                                }
                            }
                        }))
                    }
                    download = null
                    if (currentState.value.cancelling) {
                        removeArchive(file)
                        break
                    }
                    val recent = RecentSeries(series.url, series.title, chapter.label, chapter.number, chapter.language, chapter.group)
                    val folder = current.folder
                    if (folder == null) {
                        keepArchive(file, recent, chapter.id)
                        break
                    }
                    currentState.update { it.copy(progress = progress.copy(phase = "saving")) }
                    val uri = try {
                        withContext(Dispatchers.IO) { saveToFolder(folder, file, current.format) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        keepArchive(file, recent, chapter.id)
                        throw IOException(getApplication<Application>().getString(R.string.folder_save_error), error)
                    }
                    removeArchive(file)
                    recordSave(file, uri, recent, chapter.id)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentState.update {
                    if (it.cancelling && it.archive == null) it
                    else it.copy(error = error.message ?: error.toString())
                }
            } finally {
                download = null
                currentState.update { it.copy(progress = null, wasCancelled = it.cancelling, cancelling = false) }
            }
            loadSharedLink()
        }
    }

    private fun saveToFolder(folder: Uri, file: File, format: ArchiveFormat): Uri {
        val directory = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val uri = DocumentsContract.createDocument(resolver, directory, format.mimeType, file.name)
            ?: throw IOException("Could not create an archive")
        try {
            copyArchive(file, uri)
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            throw error
        }
        return uri
    }

    private fun copyArchive(file: File, uri: Uri) {
        val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open the selected file")
        output.use { destination -> file.inputStream().use { it.copyTo(destination) } }
    }

    private fun keepArchive(file: File, chapter: RecentSeries, id: Int) {
        savedState["archive"] = file.absolutePath
        savedState["archiveChapter"] = chapter.toJson().toString()
        savedState["archiveChapterId"] = id
        currentState.update { it.copy(archive = file) }
    }

    private fun recordSave(file: File, uri: Uri, chapter: RecentSeries?, id: Int?) {
        val history = chapter?.let(recents::remember)
        currentState.update {
            val selection = if (id != null) it.selectedChapters - id else it.selectedChapters
            it.copy(
                archive = null, saved = SavedArchive(file.name, uri), saving = false,
                savedCount = it.savedCount + 1, selectedChapters = selection,
                multiSelect = it.multiSelect && selection.isNotEmpty(),
                recents = history ?: it.recents, nextChapter = nextAfter(it.series, chapter),
            )
        }
    }

    fun cancelDownload() {
        if (currentState.value.progress == null) return
        currentState.update { it.copy(cancelling = true) }
        download?.cancel()
    }

    fun saveArchive(uri: Uri) {
        val file = currentState.value.archive ?: return
        if (currentState.value.saving) return
        currentState.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    copyArchive(file, uri)
                    removeArchive(file)
                }
                savedState.remove<String>("archive")
                val chapter = savedState.remove<String>("archiveChapter")
                    ?.let { runCatching { RecentSeries.fromJson(JSONObject(it)) }.getOrNull() }
                val id = savedState.remove<Int>("archiveChapterId")
                recordSave(file, uri, chapter, id)
                loadSharedLink()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentState.update { it.copy(saving = false, error = error.message ?: error.toString()) }
            }
        }
    }

    fun discardArchive() {
        val file = currentState.value.archive ?: return
        if (currentState.value.saving) return
        removeArchive(file)
        savedState.remove<String>("archive")
        savedState.remove<String>("archiveChapter")
        savedState.remove<Int>("archiveChapterId")
        currentState.update { it.copy(archive = null, error = null) }
        loadSharedLink()
    }

    override fun onCleared() {
        download?.cancel()
    }

    private fun removeArchive(file: File) {
        file.delete()
        file.parentFile?.delete()
    }
}

private fun nextAfter(series: Series?, recent: RecentSeries?): Chapter? {
    if (series == null || recent?.lastChapter == null) return null
    val number = recent.lastNumber
    if (number != null) {
        val next = series.chapters.firstOrNull { !it.locked && it.number != null && it.number > number } ?: return null
        val translations = series.chapters.filter { !it.locked && it.number == next.number && it.language == recent.language }
        return translations.firstOrNull { it.group == recent.group } ?: translations.firstOrNull() ?: next
    }
    val position = series.chapters.indexOfFirst { it.label == recent.lastChapter }
    return if (position >= 0) series.chapters.drop(position + 1).firstOrNull { !it.locked } else null
}

private val httpsLinks = Regex("""https://[^\s<>"“”]+""", RegexOption.IGNORE_CASE)

private fun sharedHttpsLink(text: CharSequence): String? =
    httpsLinks.findAll(text).firstNotNullOfOrNull { match ->
        val link = match.value.trimEnd('.', ',', ';', ')', ']', '}', '\'')
        val uri = runCatching { URI(link) }.getOrNull()
        if (uri?.host.isNullOrEmpty() || uri?.userInfo != null) null
        else "https://" + link.substringAfter("://")
    }

private fun parseSeries(details: String): Series {
    val series = JSONObject(details)
    val entries = series.getJSONArray("chapters")
    val chapters = List(entries.length()) { index ->
        val entry = entries.getJSONObject(index)
        Chapter(
            entry.getInt("id"), entry.getString("label"), entry.getBoolean("locked"),
            entry.optDouble("number").takeIf(Double::isFinite),
            entry.optString("language"), entry.optString("group"),
        )
    }
    return Series(
        title = series.getString("title"),
        chapters = chapters,
        linked = series.getInt("linked"),
        url = series.getString("url"),
        linkIssue = series.optString("linkIssue"),
    )
}
