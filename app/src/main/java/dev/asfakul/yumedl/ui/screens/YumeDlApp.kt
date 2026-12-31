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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.asfakul.yumedl.engine.MediaMuxPipeline
import dev.asfakul.yumedl.engine.MuxDecision
import dev.asfakul.yumedl.source.DrmScheme
import dev.asfakul.yumedl.ui.components.ConnectedButtonGroup
import dev.asfakul.yumedl.ui.components.ExpressiveAvatar
import dev.asfakul.yumedl.ui.components.ExpressiveBadgeShape
import dev.asfakul.yumedl.ui.components.SegmentedListCard
import dev.asfakul.yumedl.ui.components.SplitDownloadButton
import dev.asfakul.yumedl.ui.components.WavyLinearProgressIndicator
import dev.asfakul.yumedl.ui.theme.M3eSeed
import dev.asfakul.yumedl.ui.theme.YumeDlTheme

data class SampleCandidateUi(
    val id: String,
    val title: String,
    val source: String,
    val categoryIndex: Int,
    val badge: String,
    val shape: ExpressiveBadgeShape,
    val badgeBg: Color,
    val badgeFg: Color,
    val transportTag: String,
    val specLabel: String,
    val videoCodec: String,
    val audioCodec: String,
)

data class QueueItemUi(
    val id: String,
    val title: String,
    val source: String,
    val progress: Float,
    val speedLabel: String,
    val isActive: Boolean,
    val muxNote: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YumeDlApp(initialSharedUrl: String? = null) {
    var seed by remember { mutableStateOf(M3eSeed.COBALT_INDIGO) }
    var darkTheme by remember { mutableStateOf(true) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf(initialSharedUrl.orEmpty()) }
    var filterIndex by remember { mutableIntStateOf(0) }
    var sheetItem by remember { mutableStateOf<SampleCandidateUi?>(null) }
    var preferOriginalContainer by remember { mutableStateOf(false) }

    val catalog = remember {
        listOf(
            SampleCandidateUi("spring", "Spring — Blender Open Movie", "PeerTube · video.blender.org", 1, "OPEN", ExpressiveBadgeShape.COOKIE, Color(0xFF1A3A28), Color(0xFF9CD67D), "HLS → media3-muxer", "2160p 4K HEVC", "hevc", "aac"),
            SampleCandidateUi("ia_notld", "Night of the Living Dead (1968)", "Internet Archive · archive.org", 1, "IA", ExpressiveBadgeShape.CLOVER, Color(0xFF1F3B68), Color(0xFFA8C7FA), "OkHttp 4× Range", "1080p Original · SHA-1", "h264", "aac"),
            SampleCandidateUi("nas_pe", "Planet Earth — Home NAS", "Jellyfin · Home Server (LAN)", 2, "NAS", ExpressiveBadgeShape.ARCH, Color(0xFF472C5B), Color(0xFFE0B8F6), "OkHttp 4× Range", "2160p Remux · AC-3", "hevc", "ac-3"),
            SampleCandidateUi("minio_s3", "2026 Studio Master — MinIO S3", "S3 SigV4 · media.home.arpa", 2, "S3", ExpressiveBadgeShape.SQUIRCLE, Color(0xFF4D3816), Color(0xFFFFD485), "OkHttp SigV4 Range", "Original Master", "hevc", "aac"),
            SampleCandidateUi("rss_pod", "Android Developers Backstage #214", "RSS Feed · Unmetered Auto-DL", 3, "RSS", ExpressiveBadgeShape.COOKIE, Color(0xFF4D2920), Color(0xFFFFB59D), "Hardened XmlPullParser", "1080p MP4 + VTT", "h264", "aac"),
        )
    }

    val queue = remember {
        mutableStateListOf(
            QueueItemUi("q1", "Spring — Blender Open Movie", "PeerTube · UIDT", 0.68f, "14.6 MB/s", true, "media3-muxer → MP4"),
            QueueItemUi("q2", "Planet Earth — Home NAS", "Jellyfin LAN", 0.42f, "Paused", false, "AC-3 → raw .ts + .srt"),
            QueueItemUi("q3", "Night of the Living Dead (1968)", "Internet Archive", 1.0f, "Saved to Downloads/YumeDL", false, "SHA-1 verified"),
        )
    }

    var lanPermissionEnabled by remember { mutableStateOf(false) }
    var unmeteredOnlyFeeds by remember { mutableStateOf(true) }

    YumeDlTheme(seed = seed, darkTheme = darkTheme) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 0.dp) {
                    NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Icon(Icons.Rounded.Explore, contentDescription = "Grab") }, label = { Text("Grab") })
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = {
                            BadgedBox(badge = { Badge { Text("${queue.count { it.progress < 1f }}") } }) {
                                Icon(Icons.Rounded.Download, contentDescription = "Queue")
                            }
                        },
                        label = { Text("Queue") },
                    )
                    NavigationBarItem(selected = selectedTab == 2, onClick = { selectedTab = 2 }, icon = { Icon(Icons.Rounded.Layers, contentDescription = "Sources") }, label = { Text("Sources") })
                }
            },
        ) { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(text = when (selectedTab) { 0 -> "Grab"; 1 -> "Queue"; else -> "Sources" }, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                        Text(text = "Tier 1 · Downloads/YumeDL", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        M3eSeed.entries.forEach { s ->
                            Box(modifier = Modifier.size(if (seed == s) 22.dp else 18.dp).clip(CircleShape).background(s.swatch).clickable { seed = s })
                        }
                        IconButton(onClick = { darkTheme = !darkTheme }) {
                            Icon(imageVector = if (darkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, contentDescription = "Toggle theme")
                        }
                    }
                }

                when (selectedTab) {
                    0 -> {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Search sources or paste URL…") },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            singleLine = true,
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
                        ConnectedButtonGroup(options = listOf("All", "Open & Fediverse", "Self-Hosted", "Feeds"), selectedIndex = filterIndex, onSelect = { filterIndex = it })
                        Spacer(Modifier.height(14.dp))
                        val filtered = catalog.filter { item ->
                            (filterIndex == 0 || item.categoryIndex == filterIndex) &&
                                (query.isBlank() || item.title.contains(query, ignoreCase = true) || item.source.contains(query, ignoreCase = true))
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                            itemsIndexed(filtered, key = { _, it -> it.id }) { idx, item ->
                                SegmentedListCard(isFirst = idx == 0, isLast = idx == filtered.lastIndex, onClick = { sheetItem = item }) {
                                    Row(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                        ExpressiveAvatar(label = item.badge, shape = item.shape, containerColor = item.badgeBg, contentColor = item.badgeFg)
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                            Text(item.source, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Spacer(Modifier.height(4.dp))
                                            Text(text = "${item.transportTag} · ${item.specLabel}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                        }
                                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(38.dp)) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(imageVector = Icons.Rounded.Download, contentDescription = "Configure download", tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                            itemsIndexed(queue, key = { _, it -> it.id }) { idx, job ->
                                SegmentedListCard(
                                    isFirst = idx == 0,
                                    isLast = idx == queue.lastIndex,
                                    onClick = {
                                        if (job.progress < 1f) {
                                            queue[idx] = job.copy(isActive = !job.isActive, speedLabel = if (!job.isActive) "12.4 MB/s" else "Paused")
                                        }
                                    },
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(job.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                                Text("${job.source} · ${job.muxNote}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            if (job.progress < 1f) {
                                                Icon(imageVector = if (job.isActive) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = if (job.isActive) "Pause" else "Resume", tint = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                        Spacer(Modifier.height(10.dp))
                                        WavyLinearProgressIndicator(progress = job.progress, isActive = job.isActive)
                                        Spacer(Modifier.height(6.dp))
                                        Text(text = "${(job.progress * 100).toInt()}% · ${job.speedLabel}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            item {
                                SegmentedListCard(isFirst = true, isLast = false, onClick = { unmeteredOnlyFeeds = !unmeteredOnlyFeeds }) {
                                    Row(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("RSS Unmetered-Only Auto-DL", fontWeight = FontWeight.SemiBold)
                                            Text("Max 5 items/poll · 1 GiB file cap · 2 GiB free floor", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Switch(checked = unmeteredOnlyFeeds, onCheckedChange = { unmeteredOnlyFeeds = it })
                                    }
                                }
                            }
                            item {
                                SegmentedListCard(isFirst = false, isLast = true, onClick = { lanPermissionEnabled = !lanPermissionEnabled }) {
                                    Row(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Tier 2 LAN Binary Module (SMB / SFTP)", fontWeight = FontWeight.SemiBold)
                                            Text("Opt-in dynamic feature · SMB2/3 signing · SFTP TOFU pin", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Switch(checked = lanPermissionEnabled, onCheckedChange = { lanPermissionEnabled = it })
                                    }
                                }
                            }
                        }
                    }
                }
            }

            sheetItem?.let { item ->
                val muxDecision = MediaMuxPipeline.evaluateCodecGate(item.videoCodec, item.audioCodec, DrmScheme.NONE)
                ModalBottomSheet(onDismissRequest = { sheetItem = null }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                        Text(item.title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(item.source, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text("Honest Codec Gate", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                val note = when (muxDecision) {
                                    MuxDecision.REMUX_MP4 -> if (preferOriginalContainer) "Original container selected (zero-copy)." else "media3-muxer zero-copy → standalone .mp4"
                                    MuxDecision.REMUX_WEBM -> "media3-muxer zero-copy → standalone .webm"
                                    MuxDecision.FALLBACK_RAW_CONTAINER_WITH_SIDECAR -> "${item.audioCodec.uppercase()} detected → saves raw .ts / original container + sidecar .srt (no lossy re-encode)."
                                    MuxDecision.REJECT_WIDEVINE_DRM -> "Widevine DRM detected — download blocked."
                                }
                                Text(note, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        SplitDownloadButton(
                            primaryLabel = if (preferOriginalContainer) "Download Original" else "Download to YumeDL",
                            onPrimaryClick = {
                                queue.add(0, QueueItemUi("q_${System.currentTimeMillis()}", item.title, item.source, 0.08f, "Starting UIDT…", true, if (muxDecision == MuxDecision.FALLBACK_RAW_CONTAINER_WITH_SIDECAR) "raw .ts + .srt" else "media3-muxer → MP4"))
                                sheetItem = null
                                selectedTab = 1
                            },
                            onMenuClick = { preferOriginalContainer = !preferOriginalContainer },
                        )
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}
