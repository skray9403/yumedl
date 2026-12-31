package dev.asfakul.yumedl.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.asfakul.yumedl.engine.ActiveDownloadItem
import dev.asfakul.yumedl.engine.DownloadManager
import dev.asfakul.yumedl.network.CredentialVault
import dev.asfakul.yumedl.network.NetworkClient
import dev.asfakul.yumedl.source.DownloadCandidate
import dev.asfakul.yumedl.source.SavedSource
import dev.asfakul.yumedl.source.SourceStore
import dev.asfakul.yumedl.source.StreamTrack
import dev.asfakul.yumedl.source.UniversalAddOutcome
import dev.asfakul.yumedl.source.UniversalSourceKind
import dev.asfakul.yumedl.source.UniversalSourceSystem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

data class PendingSignIn(
    val kind: UniversalSourceKind,
    val normalizedUrl: String,
    val suggestedName: String,
    val isLan: Boolean,
)

data class GrabUiState(
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val candidates: List<DownloadCandidate> = emptyList(),
    val pendingSignIn: PendingSignIn? = null,
)

class YumeDlViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val sourceStore = SourceStore(File(appContext.filesDir, "yumedl_sources/sources.json"))
    private val vault = CredentialVault.create(appContext)
    private val downloadManager = DownloadManager.getInstance(appContext)

    val sources: StateFlow<List<SavedSource>> = sourceStore.sources
    val downloads: StateFlow<List<ActiveDownloadItem>> = downloadManager.items

    private val _grabState = MutableStateFlow(GrabUiState())
    val grabState: StateFlow<GrabUiState> = _grabState.asStateFlow()

    private var activeQueryJob: Job? = null

    private fun deviceId(): String {
        val prefs = appContext.getSharedPreferences("yumedl_prefs", Context.MODE_PRIVATE)
        return prefs.getString("device_id", null)
            ?: UUID.randomUUID().toString().also { prefs.edit().putString("device_id", it).apply() }
    }

    fun submitGrabInput(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        activeQueryJob?.cancel()
        activeQueryJob = viewModelScope.launch {
            _grabState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            val looksLikeUrl = trimmed.startsWith("http://", true) ||
                trimmed.startsWith("https://", true) ||
                trimmed.startsWith("stremio://", true) ||
                trimmed.startsWith("cloudstreamrepo://", true) ||
                (trimmed.contains('.') && !trimmed.contains(' ')) ||
                trimmed.contains("://")

            if (looksLikeUrl) {
                runUniversalAdd(trimmed, switchToCandidates = true)
            } else {
                val activeSources = sources.value.filter { it.enabled }
                if (activeSources.isEmpty()) {
                    _grabState.update {
                        it.copy(
                            isBusy = false,
                            errorMessage = "No sources added yet. Paste a direct media URL here, or add Stremio, CloudStream, Jellyfin, PeerTube, Internet Archive, or RSS sources in the Sources tab.",
                        )
                    }
                    return@launch
                }
                val results = UniversalSourceSystem.searchAllSources(
                    query = trimmed,
                    sources = activeSources,
                    remoteClient = NetworkClient.remote(appContext),
                    lanClient = NetworkClient.lan(appContext),
                    tokenLookup = { srcId -> vault.getSecret(srcId, "token") },
                )
                _grabState.update {
                    it.copy(
                        isBusy = false,
                        candidates = results,
                        statusMessage = if (results.isEmpty()) "No downloadable tracks found for \"$trimmed\" across ${activeSources.size} source(s)." else "Found ${results.size} result(s) for \"$trimmed\"",
                    )
                }
            }
        }
    }

    fun addSource(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        activeQueryJob?.cancel()
        activeQueryJob = viewModelScope.launch {
            _grabState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
            runUniversalAdd(trimmed, switchToCandidates = false)
        }
    }

    private suspend fun runUniversalAdd(trimmed: String, switchToCandidates: Boolean) {
        val outcome = UniversalSourceSystem.addOrResolve(
            rawInput = trimmed,
            remoteClient = NetworkClient.remote(appContext),
            lanClient = NetworkClient.lan(appContext),
        )
        when (outcome) {
            is UniversalAddOutcome.SourceAdded -> {
                sourceStore.upsert(outcome.source)
                _grabState.update {
                    it.copy(
                        isBusy = false,
                        statusMessage = outcome.summary,
                        errorMessage = null,
                    )
                }
            }
            is UniversalAddOutcome.DirectCandidates -> {
                _grabState.update {
                    it.copy(
                        isBusy = false,
                        candidates = outcome.candidates,
                        statusMessage = outcome.summary,
                        errorMessage = null,
                    )
                }
            }
            is UniversalAddOutcome.NeedsSignIn -> {
                _grabState.update {
                    it.copy(
                        isBusy = false,
                        pendingSignIn = PendingSignIn(
                            kind = outcome.kind,
                            normalizedUrl = outcome.normalizedUrl,
                            suggestedName = outcome.suggestedName,
                            isLan = outcome.isLan,
                        ),
                        statusMessage = null,
                        errorMessage = null,
                    )
                }
            }
            is UniversalAddOutcome.Error -> {
                _grabState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = outcome.message,
                        statusMessage = if (switchToCandidates) null else it.statusMessage,
                    )
                }
            }
        }
    }

    fun completeHomeServerSignIn(username: String, password: String, customName: String) {
        val pending = _grabState.value.pendingSignIn ?: return
        viewModelScope.launch {
            _grabState.update { it.copy(isBusy = true, errorMessage = null) }
            val client = if (pending.isLan) NetworkClient.lan(appContext) else NetworkClient.remote(appContext)
            runCatching {
                UniversalSourceSystem.signInJellyfin(
                    client = client,
                    kind = pending.kind,
                    baseUrl = pending.normalizedUrl,
                    displayName = customName.ifBlank { pending.suggestedName },
                    username = username,
                    password = password,
                    deviceId = deviceId(),
                    isLan = pending.isLan,
                )
            }.onSuccess { (source, token) ->
                vault.putSecret(source.id, "token", token)
                sourceStore.upsert(source)
                _grabState.update {
                    it.copy(
                        isBusy = false,
                        pendingSignIn = null,
                        statusMessage = "Signed in and added ${source.displayName}",
                    )
                }
            }.onFailure { err ->
                _grabState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = err.message ?: "Sign-in failed",
                    )
                }
            }
        }
    }

    fun dismissSignIn() {
        _grabState.update { it.copy(pendingSignIn = null) }
    }

    fun browseSource(source: SavedSource) {
        activeQueryJob?.cancel()
        activeQueryJob = viewModelScope.launch {
            _grabState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = "Loading ${source.displayName}…") }
            runCatching {
                UniversalSourceSystem.browseSource(
                    source = source,
                    allSources = sources.value,
                    remoteClient = NetworkClient.remote(appContext),
                    lanClient = NetworkClient.lan(appContext),
                    tokenLookup = { srcId -> vault.getSecret(srcId, "token") },
                )
            }.onSuccess { list ->
                _grabState.update {
                    it.copy(
                        isBusy = false,
                        candidates = list,
                        statusMessage = if (list.isEmpty()) "${source.displayName} returned no downloadable items." else "${source.displayName} · ${list.size} items",
                    )
                }
            }.onFailure { err ->
                _grabState.update {
                    it.copy(isBusy = false, errorMessage = "${source.displayName}: ${err.message}")
                }
            }
        }
    }

    fun toggleSourceEnabled(sourceId: String) {
        sourceStore.toggleEnabled(sourceId)
    }

    fun removeSource(sourceId: String) {
        vault.removeProfile(sourceId)
        sourceStore.remove(sourceId)
    }

    fun enqueueDownload(candidate: DownloadCandidate, track: StreamTrack) {
        downloadManager.enqueue(candidate, track)
    }

    fun pauseDownload(jobId: String) = downloadManager.pause(jobId)

    fun resumeOrRetryDownload(jobId: String) = downloadManager.resumeOrRetry(jobId)

    fun cancelAndRemoveDownload(jobId: String) = downloadManager.cancelAndRemove(jobId)
}
