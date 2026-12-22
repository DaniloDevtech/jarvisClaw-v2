package com.farzanshibu.meowclaw.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.farzanshibu.meowclaw.graph
import com.farzanshibu.meowclaw.llm.llama.GgufKind
import com.farzanshibu.meowclaw.llm.llama.HfGguf
import com.farzanshibu.meowclaw.llm.llama.HfGgufFile
import com.farzanshibu.meowclaw.llm.llama.HfRepo
import com.farzanshibu.meowclaw.llm.llama.LlamaFileState
import com.farzanshibu.meowclaw.llm.llama.LocalGguf
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * M1 — Local models page. Hugging Face GGUF search + download manager.
 * Companion files (mmproj projector, MTP head) are separate rows of the same
 * repo and land in the same folder, which is how llama.cpp pairs them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LlamaModelsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val g = context.graph
    val c = Brutal.colors
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val states by g.llamaModels.states.collectAsStateWithLifecycle()
    val settings by g.settings.settings.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<HfRepo>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }
    var expandedRepo by remember { mutableStateOf<String?>(null) }
    var repoFiles by remember { mutableStateOf<List<HfGgufFile>>(emptyList()) }
    var loadingFiles by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }

    val local = remember(refreshTick, states) { g.llamaModels.localFiles() }
    val localByRepo = remember(local) { local.groupBy { it.repoId } }

    Box(Modifier.fillMaxSize().background(c.paper)) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            ScreenHeader("Local models", c.green, onBack)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Section(
    "llama.cpp",
    c.green,
    "GGUF models from Hugging Face, stored on this phone. Serving them inside the app arrives in the next update.",
) {
    val selected = settings.llamaModelPath
    val serverState by com.farzanshibu.meowclaw.llm.llama.LlamaServerService.state
        .collectAsStateWithLifecycle()
    if (selected.isBlank()) {
        Text("No model selected yet.", fontSize = 13.sp, color = c.muted)
    } else {
        Text(selected.substringAfterLast('/'), fontWeight = FontWeight.Black, color = c.ink)
        Text(selected, fontSize = 11.sp, color = c.muted)
        Spacer(Modifier.height(8.dp))
        when (val st = serverState) {
            com.farzanshibu.meowclaw.llm.llama.ServerState.Running -> {
                StatusLine(true, "Server running on port ${settings.llamaPort}")
                BrutalButton({
                    com.farzanshibu.meowclaw.llm.llama.LlamaServerService.stop(context)
                }, Modifier.fillMaxWidth(), fill = c.red) { Text("STOP SERVER") }
            }
            com.farzanshibu.meowclaw.llm.llama.ServerState.Starting ->
                ProgressLine("Starting llama.cpp server…", null)
            is com.farzanshibu.meowclaw.llm.llama.ServerState.Failed -> {
                Text("Server failed: ${st.reason}", color = c.red, fontSize = 12.sp)
                BrutalButton({
                    com.farzanshibu.meowclaw.llm.llama.LlamaServerService.start(context, selected, settings.llamaPort)
                }, Modifier.fillMaxWidth(), fill = c.orange) { Text("RETRY") }
            }
            com.farzanshibu.meowclaw.llm.llama.ServerState.Stopped -> {
                BrutalButton({
                    com.farzanshibu.meowclaw.llm.llama.LlamaServerService.start(context, selected, settings.llamaPort)
                }, Modifier.fillMaxWidth(), fill = c.green) { Text("START SERVER") }
            }
        }
    }
}

                Section(
                    "Hugging Face · GGUF search",
                    c.blue,
                    "Pick a repo to see its files — model, vision projector (mmproj) and MTP head.",
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BrutalTextField(query, { query = it }, "Search, e.g. Qwen3.5 2B GGUF", Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        BrutalButton({
                            val q = query.trim()
                            if (q.isNotEmpty()) {
                                searching = true
                                searched = false
                                expandedRepo = null
                                repoFiles = emptyList()
                                scope.launch {
                                    results = HfGguf.search(q)
                                    searching = false
                                    searched = true
                                    if (results.isEmpty()) snackbar.showSnackbar("No GGUF repos found for \"$q\"")
                                }
                            }
                        }, enabled = !searching && query.isNotBlank(), fill = c.blue) {
                            Text(if (searching) "…" else "SEARCH")
                        }
                    }
                    if (searched && results.isEmpty()) {
                        Text("No results.", fontSize = 13.sp, color = c.muted)
                    }
                    results.forEach { repo ->
                        val isExpanded = expandedRepo == repo.id
                        Column(
                            Modifier.fillMaxWidth().padding(end = 3.dp, bottom = 3.dp)
                                .brutal(if (isExpanded) c.yellow else c.surface, c.ink, c.shadow, 10.dp, shadowOffset = 0.dp, border = 2.dp)
                                .clickable {
                                    if (isExpanded) {
                                        expandedRepo = null
                                        repoFiles = emptyList()
                                    } else {
                                        expandedRepo = repo.id
                                        loadingFiles = true
                                        repoFiles = emptyList()
                                        scope.launch {
                                            repoFiles = HfGguf.files(repo.id)
                                            loadingFiles = false
                                            if (repoFiles.isEmpty()) snackbar.showSnackbar("No .gguf files in ${repo.id}")
                                        }
                                    }
                                }
                                .padding(12.dp),
                        ) {
                            Text(
                                repo.id,
                                fontWeight = FontWeight.Black, fontSize = 13.sp,
                                color = if (isExpanded) c.onAccent else c.ink,
                            )
                            Text(
                                "${formatCount(repo.downloads)} downloads · ${formatCount(repo.likes)} likes",
                                fontSize = 11.sp, color = if (isExpanded) c.onAccent else c.muted,
                            )
                            if (isExpanded) {
                                Spacer(Modifier.height(8.dp))
                                if (loadingFiles) {
                                    Text("Loading files…", fontSize = 12.sp, color = c.onAccent)
                                } else {
                                    repoFiles.forEach { f ->
                                        val state = states[f.key] ?: g.llamaModels.stateOf(f.key)
                                        RepoFileRow(
                                            f = f,
                                            state = state,
                                            onDownload = { g.llamaModels.download(f) },
                                            onCancel = { g.llamaModels.cancel(f.key) },
                                            onDelete = { g.llamaModels.delete(f.key); refreshTick++ },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Section("On this device", c.green, "Downloaded GGUF files, grouped by repository.") {
                    if (local.isEmpty()) {
                        Text("Nothing downloaded yet. Search above.", fontSize = 13.sp, color = c.muted)
                    } else {
                        localByRepo.forEach { (repoId, files) ->
                            val hasProjector = files.any { it.kind == GgufKind.MMPROJ }
                            val hasMtp = files.any { it.kind == GgufKind.MTP }
                            Column(
                                Modifier.fillMaxWidth().padding(end = 3.dp, bottom = 3.dp)
                                    .brutal(c.surface, c.ink, c.shadow, 10.dp, shadowOffset = 0.dp, border = 2.dp)
                                    .padding(12.dp),
                            ) {
                                Text(repoId, fontWeight = FontWeight.Black, fontSize = 13.sp, color = c.ink)
                                Spacer(Modifier.height(4.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    if (hasProjector) Tag("vision (mmproj)", c.pink)
                                    if (hasMtp) Tag("MTP head", c.purple)
                                }
                                Spacer(Modifier.height(6.dp))
                                files.forEach { file ->
                                    LocalFileRow(
                                        file = file,
                                        selected = settings.llamaModelPath == file.file.absolutePath,
                                        onUse = {
                                            g.settings.update { it.copy(llamaModelPath = file.file.absolutePath) }
                                            scope.launch { snackbar.showSnackbar("Selected ${file.fileName}") }
                                        },
                                        onDelete = { g.llamaModels.delete(file.key); refreshTick++ },
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepoFileRow(
    f: HfGgufFile,
    state: LlamaFileState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = Brutal.colors
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp)
            .brutal(c.paper, c.ink, c.shadow, 8.dp, shadowOffset = 0.dp, border = 2.dp)
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.fileName, fontWeight = FontWeight.Bold, fontSize = 12.5.sp, color = c.ink)
                Text(f.sizeLabel, fontSize = 11.sp, color = c.muted)
            }
            Spacer(Modifier.width(8.dp))
            when (state) {
                is LlamaFileState.Downloading -> Box(
                    Modifier.size(36.dp).clickable { onCancel() },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Close, "Cancel", tint = c.ink) }
                LlamaFileState.Ready -> Box(
                    Modifier.size(36.dp).clickable { onDelete() },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Delete, "Delete", tint = c.red) }
                is LlamaFileState.Failed -> BrutalIconButton(Icons.Rounded.CloudDownload, "Retry", { onDownload() }, fill = c.orange, size = 36.dp)
                else -> BrutalIconButton(Icons.Rounded.CloudDownload, "Download", { onDownload() }, fill = c.green, size = 36.dp)
            }
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            when (f.kind) {
                GgufKind.MODEL -> Tag("model", c.blue)
                GgufKind.MMPROJ -> Tag("vision projector", c.pink)
                GgufKind.MTP -> Tag("MTP head", c.purple)
            }
        }
        when (state) {
            is LlamaFileState.Downloading -> LlamaProgress(
                "${(state.progress * 100).roundToInt()}% · ${state.bytes / 1_000_000} / ${state.total / 1_000_000} MB",
                state.progress,
            )
            is LlamaFileState.Failed -> Text("Failed: ${state.message}", color = c.red, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            else -> Unit
        }
    }
}

@Composable
private fun LocalFileRow(
    file: LocalGguf,
    selected: Boolean,
    onUse: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = Brutal.colors
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp)
            .brutal(if (selected) c.yellow else c.paper, c.ink, c.shadow, 8.dp, shadowOffset = 0.dp, border = 2.dp)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(file.fileName, fontWeight = FontWeight.Bold, fontSize = 12.5.sp, color = if (selected) c.onAccent else c.ink)
            Text(file.sizeLabel, fontSize = 11.sp, color = if (selected) c.onAccent else c.muted)
        }
        Spacer(Modifier.width(8.dp))
        when (file.kind) {
            GgufKind.MODEL -> if (selected) {
                Tag("selected", c.green)
            } else {
                BrutalButton({ onUse() }, fill = c.green, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("USE", fontSize = 12.sp)
                }
            }
            GgufKind.MMPROJ -> Tag("mmproj", c.pink)
            GgufKind.MTP -> Tag("MTP", c.purple)
        }
        Spacer(Modifier.width(6.dp))
        Box(Modifier.size(32.dp).clickable { onDelete() }, contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Delete, "Delete", tint = if (selected) c.onAccent else c.red)
        }
    }
}

@Composable
private fun LlamaProgress(label: String, progress: Float) {
    val c = Brutal.colors
    Spacer(Modifier.height(6.dp))
    Text(label, fontSize = 12.sp, fontFamily = Brutal.Mono, fontWeight = FontWeight.Bold, color = c.ink)
    Spacer(Modifier.height(4.dp))
    val mod = Modifier.fillMaxWidth().height(12.dp).brutal(c.surface, c.ink, c.shadow, 6.dp, shadowOffset = 0.dp, border = 2.dp)
    androidx.compose.material3.LinearProgressIndicator(
        progress = { progress }, modifier = mod, color = c.green, trackColor = c.surface,
    )
}

private fun formatCount(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1e6)
    n >= 1_000 -> "%.1fK".format(n / 1e3)
    else -> n.toString()
}
