package dev.asfakul.yumedl.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.asfakul.yumedl.engine.DownloadManager
import dev.asfakul.yumedl.engine.JobState
import dev.asfakul.yumedl.engine.MediaMuxPipeline
import dev.asfakul.yumedl.engine.MuxDecision
import dev.asfakul.yumedl.source.DownloadCandidate
import dev.asfakul.yumedl.source.SourceCategory
import dev.asfakul.yumedl.source.StreamProtocol
import dev.asfakul.yumedl.source.UniversalSourceKind
import dev.asfakul.yumedl.ui.YumeDlViewModel
import dev.asfakul.yumedl.ui.components.ConnectedButtonGroup
import dev.asfakul.yumedl.ui.components.ExpressiveAvatar
import dev.asfakul.yumedl.ui.components.ExpressiveBadgeShape
import dev.asfakul.yumedl.ui.components.SegmentedListCard
import dev.asfakul.yumedl.ui.components.SplitDownloadButton
import dev.asfakul.yumedl.ui.components.WavyLinearProgressIndicator
import dev.asfakul.yumedl.ui.theme.M3eSeed
import dev.asfakul.yumedl.ui.theme.YumeDlTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YumeDlApp(
    initialSharedUrl: String? = null,
    vm: YumeDlViewModel = viewModel(),
) {
    var seed by remember { mutableStateOf(M3eSeed.COBALT_INDIGO) }
    var darkTheme by remember { mutableStateOf(true) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf(initialSharedUrl.orEmpty()) }
    var filterIndex by remember { mutableIntStateOf(0) }
    var sourceInput by remember { mutableStateOf("") }
    var sheetCandidate by remember { mutableStateOf<DownloadCandidate?>(null) }
    var selectedTrackIndex by remember { mutableIntStateOf(0) }

    val sources by vm.sources.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val grabState by vm.grabState.collectAsStateWithLifecycle()

    LaunchedEffect(initialSharedUrl) {
        if (!initialSharedUrl.isNullOrBlank()) {
            query = initialSharedUrl
            vm.submitGrabInput(initialSharedUrl)
        }
    }

    YumeDlTheme(seed = seed, darkTheme = darkTheme) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            bottomBar = {
                val activeCount = downloads.count { it.state == JobState.RUNNING || it.state == JobState.QUEUED || it.state == JobState.MUXING }
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    tonalElevation = 0.dp,
                ) {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Rounded.Explore, contentDescription = "Grab") },
                        label = { Text("Grab") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = {
                            if (activeCount > 0) {
                                BadgedBox(badge = { Badge { Text("$activeCount") } }) {
                                    Icon(Icons.Rounded.Download, contentDescription = "Queue")
                                }
                            } else {
                                Icon(Icons.Rounded.Download, contentDescription = "Queue")
                            }
                        },
                        label = { Text("Queue") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = {
                            if (sources.isNotEmpty()) {
                                BadgedBox(badge = { Badge { Text("${sources.count { it.enabled }}") } }) {
                                    Icon(Icons.Rounded.Layers, contentDescription = "Sources")
                                }
                            } else {
                                Icon(Icons.Rounded.Layers, contentDescription = "Sources")
                            }
                        },
                        label = { Text("Sources") },
                    )
                }
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = when (selectedTab) {
                                0 -> "Grab"
                                1 -> "Queue"
                                else -> "Sources"
                            },
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "${sources.count { it.enabled }} active sources · Downloads/YumeDL",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        M3eSeed.entries.forEach { s ->
                            Box(
                                modifier = Modifier
                                    .size(if (seed == s) 22.dp else 18.dp)
                                    .clip(CircleShape)
                                    .background(s.swatch)
                                    .clickable { seed = s },
                            )
                        }
                        IconButton(onClick = { darkTheme = !darkTheme }) {
                            Icon(
                                imageVector = if (darkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                contentDescription = "Toggle theme",
                            )
                        }
                    }
                }

                grabState.errorMessage?.let { err ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                    ) {
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                grabState.statusMessage?.let { msg ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                    ) {
                        Text(
                            text = msg,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                when (selectedTab) {
                    0 -> {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Paste media/source URL or search…") },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            trailingIcon = {
                                if (grabState.isBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                } else if (query.isNotBlank()) {
                                    IconButton(onClick = { vm.submitGrabInput(query) }) {
                                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Go")
                                    }
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { vm.submitGrabInput(query) }),
                            shape = RoundedCornerShape(28.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                unfocusedBorderColor = Color.Transparent,
                                focusedBorderColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(12.dp))
                        ConnectedButtonGroup(
                            options = listOf("All", "Yumeiro", "Open", "Self-Hosted"),
                            selectedIndex = filterIndex,
                            onSelect = { filterIndex = it },
                        )
                        Spacer(Modifier.height(14.dp))

                        val filtered = grabState.candidates.filter { cand ->
                            when (filterIndex) {
                                1 -> cand.category == SourceCategory.YUMEIRO_CORE
                                2 -> cand.category == SourceCategory.OPEN_FEDERATED || cand.category == SourceCategory.FEEDS_PLAYLISTS
                                3 -> cand.category == SourceCategory.SELF_HOSTED_HTTP || cand.category == SourceCategory.LAN_BINARY
                                else -> true
                            }
                        }

                        if (filtered.isEmpty() && !grabState.isBusy) {
                            EmptyStateCard(
                                title = if (sources.isEmpty()) "No sources added yet" else "Ready to search or grab",
                                body = if (sources.isEmpty()) {
                                    "Paste any direct MP4/MKV/HLS (.m3u8), Internet Archive, PeerTube, RSS, or Stremio/CloudStream link above — or add sources in the Sources tab."
                                } else {
                                    "Search across your ${sources.count { it.enabled }} enabled source(s), paste a direct link above, or tap any source in the Sources tab to browse."
                                },
                                actionLabel = if (sources.isEmpty()) "Open Sources" else null,
                                onAction = if (sources.isEmpty()) ({ selectedTab = 2 }) else null,
                            )
                        } else {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                contentPadding = PaddingValues(bottom = 16.dp),
                            ) {
                                itemsIndexed(filtered, key = { _, it -> it.id }) { idx, item ->
                                    val firstTrack = item.tracks.firstOrNull()
                                    val badge = when (item.category) {
                                        SourceCategory.YUMEIRO_CORE -> "YUM"
                                        SourceCategory.SELF_HOSTED_HTTP -> "NAS"
                                        SourceCategory.OPEN_FEDERATED -> "OPEN"
                                        SourceCategory.FEEDS_PLAYLISTS -> "FEED"
                                        SourceCategory.LAN_BINARY -> "LAN"
                                    }
                                    val shape = when (item.category) {
                                        SourceCategory.YUMEIRO_CORE -> ExpressiveBadgeShape.COOKIE
                                        SourceCategory.SELF_HOSTED_HTTP -> ExpressiveBadgeShape.ARCH
                                        SourceCategory.OPEN_FEDERATED -> ExpressiveBadgeShape.CLOVER
                                        else -> ExpressiveBadgeShape.SQUIRCLE
                                    }
                                    SegmentedListCard(
                                        isFirst = idx == 0,
                                        isLast = idx == filtered.lastIndex,
                                        onClick = {
                                            selectedTrackIndex = 0
                                            sheetCandidate = item
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            ExpressiveAvatar(
                                                label = badge,
                                                shape = shape,
                                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    item.title,
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = 15.sp,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    item.sourceLabel,
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                Spacer(Modifier.height(4.dp))
                                                Text(
                                                    text = "${item.tracks.size} track(s) · ${firstTrack?.protocol?.name ?: "HTTP"}",
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                            Surface(
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                modifier = Modifier.size(38.dp),
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Download,
                                                        contentDescription = "Choose track & download",
                                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        if (downloads.isEmpty()) {
                            EmptyStateCard(
                                title = "Download queue is empty",
                                body = "Resolved downloads will run here with real byte progress, speed, pause/resume, and save atomically to Downloads/YumeDL.",
                                actionLabel = "Go to Grab",
                                onAction = { selectedTab = 0 },
                            )
                        } else {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                contentPadding = PaddingValues(bottom = 16.dp),
                            ) {
                                itemsIndexed(downloads, key = { _, it -> it.jobId }) { idx, job ->
                                    val isRunning = job.state == JobState.RUNNING || job.state == JobState.QUEUED || job.state == JobState.MUXING
                                    SegmentedListCard(
                                        isFirst = idx == 0,
                                        isLast = idx == downloads.lastIndex,
                                        onClick = {
                                            when (job.state) {
                                                JobState.RUNNING, JobState.QUEUED -> vm.pauseDownload(job.jobId)
                                                JobState.PAUSED, JobState.FAILED -> vm.resumeOrRetryDownload(job.jobId)
                                                else -> Unit
                                            }
                                        },
                                    ) {
                                        Column(modifier = Modifier.padding(16.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        job.title,
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = 15.sp,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        "${job.sourceLabel} · ${job.outputFilename}",
                                                        fontSize = 12.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    if (job.state != JobState.COMPLETED) {
                                                        IconButton(
                                                            onClick = {
                                                                if (isRunning) vm.pauseDownload(job.jobId)
                                                                else vm.resumeOrRetryDownload(job.jobId)
                                                            },
                                                        ) {
                                                            Icon(
                                                                imageVector = when {
                                                                    isRunning -> Icons.Rounded.Pause
                                                                    job.state == JobState.FAILED -> Icons.Rounded.Refresh
                                                                    else -> Icons.Rounded.PlayArrow
                                                                },
                                                                contentDescription = if (isRunning) "Pause" else "Resume",
                                                                tint = MaterialTheme.colorScheme.primary,
                                                            )
                                                        }
                                                    }
                                                    IconButton(onClick = { vm.cancelAndRemoveDownload(job.jobId) }) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Close,
                                                            contentDescription = "Cancel or remove",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(Modifier.height(10.dp))
                                            WavyLinearProgressIndicator(progress = job.progress, isActive = isRunning)
                                            Spacer(Modifier.height(6.dp))
                                            Text(
                                                text = job.statusNote.ifBlank {
                                                    "${(job.progress * 100).toInt()}% · ${DownloadManager.formatBytes(job.downloadedBytes)}"
                                                },
                                                fontSize = 12.sp,
                                                color = if (job.state == JobState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text("Add Anything (UniversalAdd)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(
                                    "Stremio manifest/stremio://, CloudStream repo.json/short code, Jellyfin/Emby LAN URL, PeerTube host, archive.org, RSS, M3U, or HTTP directory.",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(10.dp))
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = sourceInput,
                                        onValueChange = { sourceInput = it },
                                        placeholder = { Text("Paste URL or repo code…") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(20.dp),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = {
                                            if (sourceInput.isNotBlank()) {
                                                vm.addSource(sourceInput)
                                                sourceInput = ""
                                            }
                                        }),
                                        modifier = Modifier.weight(1f),
                                    )
                                    Button(
                                        enabled = sourceInput.isNotBlank() && !grabState.isBusy,
                                        onClick = {
                                            vm.addSource(sourceInput)
                                            sourceInput = ""
                                        },
                                        shape = RoundedCornerShape(20.dp),
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = "Add source")
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        if (sources.isEmpty()) {
                            EmptyStateCard(
                                title = "No sources installed",
                                body = "Paste a Stremio add-on, CloudStream repository, Jellyfin/Emby server, PeerTube instance, archive.org, RSS feed, or M3U playlist above to get started.",
                                actionLabel = null,
                                onAction = null,
                            )
                        } else {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                contentPadding = PaddingValues(bottom = 16.dp),
                            ) {
                                itemsIndexed(sources, key = { _, it -> it.id }) { idx, src ->
                                    val kind = src.kindEnum()
                                    val shape = when (kind) {
                                        UniversalSourceKind.STREMIO_ADDON -> ExpressiveBadgeShape.COOKIE
                                        UniversalSourceKind.CLOUDSTREAM_REPO -> ExpressiveBadgeShape.CLOVER
                                        UniversalSourceKind.JELLYFIN, UniversalSourceKind.EMBY -> ExpressiveBadgeShape.ARCH
                                        else -> ExpressiveBadgeShape.SQUIRCLE
                                    }
                                    SegmentedListCard(
                                        isFirst = idx == 0,
                                        isLast = idx == sources.lastIndex,
                                        onClick = {
                                            vm.browseSource(src)
                                            selectedTab = 0
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            ExpressiveAvatar(
                                                label = kind.badge,
                                                shape = shape,
                                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(src.displayName, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                                Text(
                                                    "${kind.label} · ${src.description.ifBlank { src.baseUrl }}",
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Switch(
                                                checked = src.enabled,
                                                onCheckedChange = { vm.toggleSourceEnabled(src.id) },
                                            )
                                            IconButton(onClick = { vm.removeSource(src.id) }) {
                                                Icon(
                                                    imageVector = Icons.Rounded.DeleteOutline,
                                                    contentDescription = "Remove source",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            sheetCandidate?.let { cand ->
                val tracks = cand.tracks
                val chosenTrack = tracks.getOrNull(selectedTrackIndex) ?: tracks.firstOrNull()
                if (chosenTrack != null) {
                    val muxDecision = MediaMuxPipeline.evaluateCodecGate(
                        videoCodec = chosenTrack.videoCodec,
                        audioCodec = chosenTrack.audioCodec,
                        drmScheme = chosenTrack.drmScheme,
                    )
                    ModalBottomSheet(
                        onDismissRequest = { sheetCandidate = null },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                        ) {
                            Text(cand.title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text(cand.sourceLabel, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(12.dp))

                            tracks.take(6).forEachIndexed { idx, track ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { selectedTrackIndex = idx }
                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(
                                        selected = idx == selectedTrackIndex,
                                        onClick = { selectedTrackIndex = idx },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(track.label, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                        val sizeLabel = track.contentLength?.let { " · ${DownloadManager.formatBytes(it)}" }.orEmpty()
                                        Text(
                                            "${track.protocol.name}$sizeLabel",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Text("Transport & Codec Gate", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    val note = when (muxDecision) {
                                        MuxDecision.REJECT_WIDEVINE_DRM -> "Widevine DRM detected — download blocked."
                                        MuxDecision.FALLBACK_RAW_CONTAINER_WITH_SIDECAR -> "Preserves original container + sidecar subtitles."
                                        else -> if (chosenTrack.protocol == StreamProtocol.HLS) {
                                            "HLS segment download + disguised-header sanitizer → Downloads/YumeDL"
                                        } else {
                                            "OkHttp 4× Range (206 + ETag verified) → Downloads/YumeDL"
                                        }
                                    }
                                    Text(note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                            SplitDownloadButton(
                                primaryLabel = if (muxDecision == MuxDecision.REJECT_WIDEVINE_DRM) "Blocked (DRM)" else "Download to YumeDL",
                                onPrimaryClick = {
                                    if (muxDecision != MuxDecision.REJECT_WIDEVINE_DRM) {
                                        vm.enqueueDownload(cand, chosenTrack)
                                        sheetCandidate = null
                                        selectedTab = 1
                                    }
                                },
                                onMenuClick = {
                                    if (tracks.size > 1) {
                                        selectedTrackIndex = (selectedTrackIndex + 1) % tracks.size
                                    }
                                },
                            )
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }
            }

            grabState.pendingSignIn?.let { pending ->
                var serverName by remember(pending.normalizedUrl) { mutableStateOf(pending.suggestedName) }
                var username by remember(pending.normalizedUrl) { mutableStateOf("") }
                var password by remember(pending.normalizedUrl) { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { vm.dismissSignIn() },
                    title = { Text("Sign in to ${pending.kind.label}") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(pending.normalizedUrl, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(
                                value = serverName,
                                onValueChange = { serverName = it },
                                label = { Text("Display name") },
                                singleLine = true,
                            )
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it },
                                label = { Text("Username") },
                                singleLine = true,
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text("Password") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                            )
                        }
                    },
                    confirmButton = {
                        Button(
                            enabled = username.isNotBlank() && !grabState.isBusy,
                            onClick = { vm.completeHomeServerSignIn(username, password, serverName) },
                        ) {
                            Text("Sign in")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { vm.dismissSignIn() }) {
                            Text("Cancel")
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun EmptyStateCard(
    title: String,
    body: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            Text(body, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(14.dp))
                FilledTonalButton(onClick = onAction, shape = RoundedCornerShape(18.dp)) {
                    Text(actionLabel)
                }
            }
        }
    }
}
