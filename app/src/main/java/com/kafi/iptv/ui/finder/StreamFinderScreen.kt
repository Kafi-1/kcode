package com.kafi.iptv.ui.finder

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.kafi.iptv.R
import com.kafi.iptv.data.remote.StreamFinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Stream Finder — a browser-like full-screen WebView that surfaces the media URLs a
 * page requests, plus anything found by scanning its HTML/player config. The
 * top-right menu filters the captured links by kind (MP4 / HLS-DASH / VTT) and a
 * batch action probes up to 20 links, resolving HLS master/real-stream links and
 * short .ts segments. Only openly-served links are captured; nothing is bypassed.
 */
private enum class FinderFilter(val cat: String?) {
    ALL(null),
    MP4("MP4"),
    HLS("HLS"),
    VTT("VTT")
}

private data class CheckState(
    val checking: Boolean = false,
    val reachable: Boolean? = null,
    val info: StreamFinder.StreamInfo? = null
)

private const val MAX_CHECK = 20
private const val BRIDGE_NAME = "KafiFinder"

/** JS bridge so page scripts (XHR/fetch/player) can report media URLs. */
class StreamFinderBridge(private val onReport: (String, String) -> Unit) {
    @JavascriptInterface
    fun report(url: String?, source: String?) {
        if (!url.isNullOrBlank()) onReport(url, source.orEmpty())
    }
}

private const val DOM_HTML_JS =
    "(function(){try{return document.documentElement?document.documentElement.outerHTML:''}catch(e){return ''}})()"

/**
 * Runs inside the loaded page: wraps XHR/fetch and media element loads so
 * stream URLs (including extensionless manifests) reach the bridge.
 */
private const val HOOK_JS = """
(function(){
  try {
    if (window.__kafiHooked) return;
    window.__kafiHooked = true;
    function rep(u, s){ try { if (u && window.KafiFinder) KafiFinder.report(String(u), s); } catch(e){} }
    var open = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function(m, u){ rep(u, 'xhr'); return open.apply(this, arguments); };
    if (window.fetch) {
      var f = window.fetch;
      window.fetch = function(input, init){
        try { var u = typeof input === 'string' ? input : (input && input.url) || ''; rep(u, 'fetch'); } catch(e){}
        return f.apply(this, arguments);
      };
    }
    var sa = Element.prototype.setAttribute;
    Element.prototype.setAttribute = function(n, v){
      try { if (String(n).toLowerCase() === 'src') rep(v, 'page'); } catch(e){}
      return sa.apply(this, arguments);
    };
    var play = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function(){
      try { rep(this.currentSrc || this.src, 'player'); } catch(e){}
      return play.apply(this, arguments);
    };
  } catch(e) {}
})();
"""

private fun captureHeaders(request: WebResourceRequest): Map<String, String> {
    val keep = setOf("referer", "user-agent", "cookie", "origin", "authorization")
    val out = LinkedHashMap<String, String>()
    for ((k, v) in request.requestHeaders) {
        if (k.lowercase() in keep && v.isNotBlank()) out[k] = v
    }
    return out
}

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StreamFinderScreen(onBack: () -> Unit, onPlay: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val copiedMsg = stringResource(R.string.copied)

    var input by remember { mutableStateOf("") }
    var committedUrl by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var pageLoading by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }
    var sourceText by remember { mutableStateOf("") }
    var toast by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf(FinderFilter.ALL) }
    var filterMenu by remember { mutableStateOf(false) }
    var showResults by remember { mutableStateOf(false) }
    var checkingAll by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    val found = remember { mutableStateListOf<StreamFinder.FoundStream>() }
    val results = remember { mutableStateMapOf<String, CheckState>() }
    val handler = remember { Handler(Looper.getMainLooper()) }
    val sheetState = rememberModalBottomSheetState()

    fun addFound(stream: StreamFinder.FoundStream) {
        val idx = found.indexOfFirst { it.url == stream.url }
        if (idx < 0) {
            found.add(stream)
        } else if (stream.headers.isNotEmpty()) {
            val existing = found[idx]
            val merged = existing.headers + stream.headers
            if (merged != existing.headers) found[idx] = existing.copy(headers = merged)
        }
    }

    fun ingest(rawUrl: String, source: String) {
        val u = rawUrl.trim()
        if (u.length < 6 || u.length > 2048) return
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return
        val kind = StreamFinder.kindOf(u) ?: StreamFinder.guessKind(u) ?: return
        addFound(StreamFinder.FoundStream(u, kind, source))
    }

    fun visible(): List<StreamFinder.FoundStream> {
        val q = query.trim().lowercase()
        return found.filter { s ->
            (filter.cat == null || StreamFinder.categoryOf(s.kind) == filter.cat) &&
                (q.isEmpty() || s.url.lowercase().contains(q) || s.kind.lowercase().contains(q))
        }
    }

    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.mediaPlaybackRequiresUserGesture = false
            // Media (audio/video) is "optionally blockable" mixed content, so
            // compatibility mode still lets HTTP streams load on HTTPS pages
            // while scripts/styles stay blocked.
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                settings.safeBrowsingEnabled = true
            }
            addJavascriptInterface(StreamFinderBridge { url, source ->
                handler.post { ingest(url, source) }
            }, BRIDGE_NAME)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val scheme = request.url.scheme?.lowercase()
                    return scheme != "http" && scheme != "https"
                }
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    val u = request.url.toString()
                    val kind = StreamFinder.kindOf(u) ?: StreamFinder.guessKind(u)
                    if (kind != null) {
                        val headers = captureHeaders(request)
                        handler.post {
                            addFound(StreamFinder.FoundStream(u, kind, "webview", headers))
                        }
                    }
                    return null
                }

                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    handler.post { pageLoading = true }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    handler.post {
                        pageLoading = false
                        committedUrl = url
                    }
                    // Hook XHR/fetch/media loads, then scan the rendered DOM so
                    // script-generated stream URLs are captured too.
                    view.evaluateJavascript(HOOK_JS, null)
                    view.evaluateJavascript(DOM_HTML_JS) { value ->
                        val html = runCatching { JSONArray("[$value]").optString(0) }.getOrNull().orEmpty()
                        if (html.isNotBlank()) {
                            scope.launch {
                                val streams = withContext(Dispatchers.IO) {
                                    StreamFinder.scanHtml(html, url)
                                }
                                streams.forEach { addFound(it) }
                            }
                        }
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { webView.destroy() }
    }

    fun load() {
        val target = input.trim()
        if (target.isBlank()) return
        val full = if (target.startsWith("http://") || target.startsWith("https://")) target else "https://$target"
        committedUrl = full
        webView.loadUrl(full)
    }

    fun scanSource() {
        val target = committedUrl.ifBlank { input.trim() }
        if (target.isBlank() || scanning) return
        scanning = true
        showSource = false
        scope.launch {
            val scan = runCatching { StreamFinder.fetchPage(target) }.getOrNull()
            scan?.streams?.forEach { addFound(it) }
            sourceText = scan?.html.orEmpty()
            showSource = scan != null
            scanning = false
        }
    }

    fun inspectOne(stream: StreamFinder.FoundStream) {
        if (results[stream.url]?.checking == true) return
        results[stream.url] = CheckState(checking = true)
        scope.launch {
            val info = runCatching { StreamFinder.inspect(stream.url, stream.headers) }.getOrNull()
            results[stream.url] = CheckState(checking = false, reachable = info != null, info = info)
        }
    }

    fun checkAll() {
        val targets = visible().take(MAX_CHECK)
        if (targets.isEmpty() || checkingAll) return
        checkingAll = true
        scope.launch {
            targets.forEach { results[it.url] = CheckState(checking = true) }
            coroutineScope {
                targets.map { s ->
                    async {
                        val ok = runCatching { StreamFinder.probe(s.url, s.headers) }.getOrDefault(false)
                        val info = if (ok && StreamFinder.categoryOf(s.kind) == "HLS") {
                            runCatching { StreamFinder.inspect(s.url, s.headers) }.getOrNull()
                        } else null
                        results[s.url] = CheckState(checking = false, reachable = ok, info = info)
                    }
                }.awaitAll()
            }
            checkingAll = false
        }
    }

    fun copy(text: String) {
        clipboard.setText(AnnotatedString(text))
        toast = copiedMsg
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.stream_finder), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    Box {
                        IconButton(onClick = { filterMenu = true }) {
                            Icon(Icons.Filled.MoreVert, stringResource(R.string.finder_filter))
                        }
                        DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                            FilterItem(FinderFilter.ALL, filter, stringResource(R.string.finder_all_streams)) { filter = it; filterMenu = false }
                            FilterItem(FinderFilter.MP4, filter, "MP4") { filter = it; filterMenu = false }
                            FilterItem(FinderFilter.HLS, filter, stringResource(R.string.finder_cat_hls)) { filter = it; filterMenu = false }
                            FilterItem(FinderFilter.VTT, filter, stringResource(R.string.finder_cat_vtt)) { filter = it; filterMenu = false }
                        }
                    }
                    BadgedBox(
                        badge = { if (found.isNotEmpty()) Badge { Text(found.size.toString()) } },
                        modifier = Modifier.padding(end = 6.dp)
                    ) {
                        IconButton(onClick = { showResults = true }) {
                            Icon(Icons.AutoMirrored.Filled.List, stringResource(R.string.finder_results))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text(stringResource(R.string.finder_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        cursorColor = MaterialTheme.colorScheme.primary
                    )
                )
                Button(
                    onClick = { load() },
                    enabled = input.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) { Text(stringResource(R.string.finder_go)) }
                IconButton(
                    onClick = { scanSource() },
                    enabled = !scanning && (committedUrl.isNotBlank() || input.isNotBlank())
                ) {
                    if (scanning) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Filled.Refresh, stringResource(R.string.scan_source))
                }
            }

            if (pageLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                    .background(Color.Black)
            ) {
                AndroidView(modifier = Modifier.fillMaxSize(), factory = { webView })
            }
        }
    }

    if (showResults) {
        ModalBottomSheet(onDismissRequest = { showResults = false }, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                Text(
                    stringResource(R.string.finder_webview_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.finder_search_hint)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        cursorColor = MaterialTheme.colorScheme.primary
                    )
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        stringResource(R.string.found_streams) + " (" + visible().size + ")",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (visible().isNotEmpty()) {
                        Text(
                            stringResource(R.string.copy_all),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable { copy(visible().joinToString("\n") { it.url }) }
                        )
                    }
                    Button(
                        onClick = { checkAll() },
                        enabled = !checkingAll && visible().isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) {
                        if (checkingAll) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text(stringResource(R.string.finder_check_max, MAX_CHECK))
                        }
                    }
                }

                if (visible().isEmpty()) {
                    Text(
                        stringResource(R.string.finder_no_match),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 460.dp)) {
                        items(visible(), key = { it.url }) { stream ->
                            StreamResultRow(
                                stream = stream,
                                state = results[stream.url],
                                onPlay = { onPlay(stream.url) },
                                onCopy = { copy(it) },
                                onDetails = { inspectOne(stream) }
                            )
                        }
                    }
                }

                if (sourceText.isNotBlank()) {
                    Text(
                        (if (showSource) "▾ " else "▸ ") + stringResource(R.string.page_source),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .clickable { showSource = !showSource }
                    )
                }
                Spacer(Modifier.size(24.dp))
            }
        }
    }

    toast?.let { msg ->
        Box(Modifier.fillMaxSize()) {
            Text(
                msg,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp)
            )
        }
    }
}

@Composable
private fun FilterItem(
    value: FinderFilter,
    current: FinderFilter,
    label: String,
    onSelect: (FinderFilter) -> Unit
) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = { onSelect(value) },
        leadingIcon = {
            if (value == current) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary)
        }
    )
}

@Composable
private fun StreamResultRow(
    stream: StreamFinder.FoundStream,
    state: CheckState?,
    onPlay: () -> Unit,
    onCopy: (String) -> Unit,
    onDetails: () -> Unit
) {
    val copyHint = stringResource(R.string.finder_copy_hint)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val headerSuffix = if (stream.headers.isNotEmpty()) {
                    " • " + stringResource(R.string.finder_headers, stream.headers.size)
                } else ""
                val meta = stream.kind + " • " + stream.source + headerSuffix
                Text(
                    meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    stream.url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onPlay) { Icon(Icons.Filled.PlayArrow, "Play", tint = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = { onCopy(stream.url) }) { Icon(Icons.Filled.ContentCopy, "Copy", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }

        val st = state
        when {
            st?.checking == true -> {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.checking), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            st != null -> {
                Text(
                    stringResource(if (st.reachable == true) R.string.finder_reachable else R.string.finder_unreachable),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (st.reachable == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp)
                )
                val info = st.info
                when {
                    info == null -> Unit
                    info.format == "DASH" -> {
                        Text(
                            stringResource(R.string.finder_dash_manifest) +
                                (if (info.isMaster) " · " + stringResource(R.string.finder_master) else ""),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        if (info.notes.isNotEmpty()) {
                            Text(
                                stringResource(R.string.finder_representations, info.notes.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            info.notes.take(6).forEach { n ->
                                Text(n, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (info.variants.isNotEmpty()) {
                            Text(
                                stringResource(R.string.finder_real_stream) + " (" + info.variants.size + ") · " + copyHint,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            info.variants.take(6).forEach { v ->
                                Text(
                                    v,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable { onCopy(v) }
                                )
                            }
                        }
                        if (info.segments.isNotEmpty()) {
                            Text(
                                stringResource(R.string.finder_templates, info.segments.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            info.segments.take(3).forEach { s ->
                                Text(s, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    info.isMaster -> {
                        Text(
                            stringResource(R.string.finder_master) + " · " + stringResource(R.string.finder_real_stream) + " · " + copyHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        info.variants.take(6).forEach { v ->
                            Text(
                                v,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { onCopy(v) }
                            )
                        }
                    }
                    else -> {
                        Text(
                            stringResource(R.string.finder_segments, info.segments.size) + " · " + copyHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        info.segments.take(3).forEach { s ->
                            Text(
                                s,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { onCopy(s) }
                            )
                        }
                    }
                }
            }
            StreamFinder.categoryOf(stream.kind) != "MP4" -> {
                Text(
                    stringResource(R.string.finder_details),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .clickable(onClick = onDetails)
                )
            }
        }
    }
}
