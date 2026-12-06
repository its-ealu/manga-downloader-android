package org.mangadownloader.android

import android.app.Application
import android.content.Context
import android.net.Uri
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

internal data class DownloadProgress(val phase: String, val completed: Int = 0, val total: Int = 0)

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
    val listing: Boolean = false,
    val progress: DownloadProgress? = null,
    val cancelling: Boolean = false,
    val archive: File? = null,
    val saving: Boolean = false,
    val saved: SavedArchive? = null,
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
            it.copy(series = null, selected = null, nextChapter = null, listing = true, saved = null, wasCancelled = false, error = null)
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
                    it.copy(series = series, selected = selected, nextChapter = next, listing = false, recents = history)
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
        currentState.update { it.copy(selected = id, saved = null, wasCancelled = false, error = null) }
    }

    fun downloadChapter() {
        val current = currentState.value
        val source = listing ?: return
        val id = current.selected ?: return
        val series = current.series ?: return
        val chapter = series.chapters.firstOrNull { it.id == id } ?: return
        if (current.busy || current.archive != null) return

        val attempt = try {
            source.newDownload(id, current.format.extension, current.png)
        } catch (error: Exception) {
            currentState.update { it.copy(error = error.message ?: error.toString()) }
            return
        }
        download = attempt
        currentState.update {
            it.copy(progress = DownloadProgress("fetching"), saved = null, wasCancelled = false, error = null)
        }
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    File(attempt.run(cacheDir.absolutePath, object : Progress {
                        override fun update(phase: String, completed: Int, total: Int) {
                            currentState.update { it.copy(progress = DownloadProgress(phase, completed, total)) }
                        }
                    }))
                }
                if (currentState.value.cancelling) {
                    removeArchive(file)
                    currentState.update { it.copy(wasCancelled = true) }
                } else {
                    savedState["archive"] = file.absolutePath
                    savedState["archiveChapter"] = RecentSeries(
                        series.url, series.title, chapter.label, chapter.number, chapter.language, chapter.group,
                    )
                        .toJson().toString()
                    currentState.update { it.copy(archive = file) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentState.update {
                    if (it.cancelling) it.copy(wasCancelled = true)
                    else it.copy(error = error.message ?: error.toString())
                }
            } finally {
                download = null
                currentState.update { it.copy(progress = null, cancelling = false) }
            }
            loadSharedLink()
        }
    }

    fun cancelDownload() {
        val attempt = download ?: return
        currentState.update { it.copy(cancelling = true) }
        attempt.cancel()
    }

    fun saveArchive(uri: Uri) {
        val file = currentState.value.archive ?: return
        if (currentState.value.saving) return
        currentState.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open the selected file")
                    output.use { destination -> file.inputStream().use { it.copyTo(destination) } }
                    removeArchive(file)
                }
                savedState.remove<String>("archive")
                val chapter = savedState.remove<String>("archiveChapter")
                    ?.let { runCatching { RecentSeries.fromJson(JSONObject(it)) }.getOrNull() }
                val history = chapter?.let(recents::remember)
                currentState.update {
                    it.copy(
                        archive = null,
                        saved = SavedArchive(file.name, uri),
                        saving = false,
                        recents = history ?: it.recents,
                        nextChapter = nextAfter(it.series, chapter),
                    )
                }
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
