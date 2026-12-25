package app.radiotube

import android.Manifest
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.Normalizer

/** What the screen knows about the player, mirrored from the service's MediaSession. */
class PlayerUi {
    var controller by mutableStateOf<MediaController?>(null)
    var currentId by mutableStateOf<String?>(null)
    var playing by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var live by mutableStateOf(false)
    var position by mutableLongStateOf(0)
    var duration by mutableLongStateOf(0)
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    var shuffle by mutableStateOf(false)

    val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = pull()
    }

    fun pull() {
        val c = controller ?: return
        currentId = c.currentMediaItem?.mediaId
        val state = c.playbackState
        playing = c.playWhenReady && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)
        buffering = c.playWhenReady && state == Player.STATE_BUFFERING
        live = c.isCurrentMediaItemLive
        position = c.currentPosition.coerceAtLeast(0)
        duration = c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0
        repeat = c.repeatMode
        shuffle = c.shuffleModeEnabled
    }

    /** Plays [track] inside the list it was tapped in ([context]: a playlist id, or null for the whole library). */
    fun play(track: Track, context: String?) {
        val c = controller ?: return
        Bus.error.value = null
        val state = c.playbackState
        if (currentId == track.id && context == Library.context && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)) {
            if (c.playWhenReady) c.pause() else c.play()
            return
        }
        // Every track starts from the beginning; a live stream starts at its live edge.
        val start = if (track.live) C.TIME_UNSET else 0L
        var list = context
        var queue = Library.queue(list)
        if (queue == null || queue.none { it.id == track.id }) {
            list = null
            queue = Library.tracks.value
        }
        Library.context = list
        val index = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        val queued = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }
        // With shuffle on, reload even the same list: that draws a new order starting at the tapped track.
        if (queued == queue.map { it.id } && !c.shuffleModeEnabled) c.seekTo(index, start)
        else c.setMediaItems(queue.map(Items::build), index, start)
        c.prepare()
        c.play()
    }

    fun toggle() {
        val c = controller ?: return
        Bus.error.value = null
        when {
            c.mediaItemCount == 0 -> (Library.lastPlayed ?: Library.tracks.value.firstOrNull())?.let { play(it, Library.context) }
            c.playbackState == Player.STATE_IDLE -> { c.prepare(); c.play() }
            c.playbackState == Player.STATE_ENDED -> { c.seekTo(0); c.play() }
            c.playWhenReady -> c.pause()
            else -> c.play()
        }
    }

    fun seek(fraction: Float) {
        val c = controller ?: return
        if (duration <= 0) return
        position = (duration * fraction).toLong()
        c.seekTo(position)
    }

    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun toggleShuffle() {
        val c = controller ?: return
        c.shuffleModeEnabled = !c.shuffleModeEnabled
    }
}

/**
 * Saves every YouTube link found in [text]: videos join the library (and [playlistId], if given), playlist links
 * are imported as lists. Returns a message for the user, or null when the text held no usable link.
 */
fun addLinks(text: String, name: String? = null, playlistId: String? = null): String? {
    val ids = Library.findIds(text)
    val lists = Library.findPlaylistIds(text)
    if (ids.isEmpty() && lists.isEmpty()) return null
    var added = 0
    for (id in ids) {
        if (Library.add(id, name.takeIf { ids.size == 1 })) added++
        if (playlistId != null) Library.setMember(playlistId, id, true)
        Yt.prefetch(id)
    }
    for (list in lists) Yt.importPlaylist(list, name.takeIf { ids.isEmpty() && lists.size == 1 })
    return when {
        lists.isNotEmpty() -> "Importando lista de YouTube…"
        added == 0 -> "Ya estaba en tu biblioteca"
        else -> "Añadido a Aeromedia"
    }
}

private const val IMPORT_PREFIX = "aeromedia-import:"

class MainActivity : ComponentActivity() {
    private val ui = PlayerUi()
    private var future: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (savedInstanceState == null) {
            handleShare(intent)
            Library.lastPlayed?.takeIf { it.local == null }?.let { Yt.prefetch(it.id) }
        }
        setContent { RadioTubeScreen(ui) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        if (text.startsWith(IMPORT_PREFIX)) {
            importList(text.removePrefix(IMPORT_PREFIX))
            return
        }
        val message = addLinks(text) ?: "Eso no parece un enlace de YouTube"
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    /**
     * Bulk import of a ready-made list, for tools that already know each video (for instance a Spotify library
     * matched to YouTube on a computer). The payload is base64 JSON:
     * {"source": key that identifies the list, "name": ..., "tracks": [{"id", "title", "artist", "duration" in s}]}.
     * Sending the same source again adds whatever is new to the same list.
     */
    private fun importList(payload: String) {
        val message = try {
            val json = JSONObject(String(Base64.decode(payload.trim(), Base64.DEFAULT)))
            val array = json.getJSONArray("tracks")
            val tracks = (0 until array.length()).map { array.getJSONObject(it) }
                .filter { it.optString("id").length == 11 }
                .map {
                    val title = it.optString("title")
                    Track(
                        id = it.getString("id"), title = title.ifEmpty { "YouTube · ${it.getString("id")}" }.take(160),
                        artist = it.optString("artist"), durationMs = (it.optDouble("duration", 0.0) * 1000).toLong(),
                        custom = title.isNotEmpty(),
                    )
                }
            if (tracks.isEmpty()) "La lista no trae ninguna pista" else {
                val total = Library.importPlaylist(json.getString("source"), json.optString("name"), tracks)
                "Lista importada: $total pistas"
            }
        } catch (e: Exception) {
            "No se pudo leer la lista"
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val pending = MediaController.Builder(this, token).buildAsync()
        future = pending
        pending.addListener({
            if (future !== pending || pending.isCancelled) return@addListener
            val controller = try { pending.get() } catch (e: Exception) { return@addListener }
            controller.addListener(ui.listener)
            ui.controller = controller
            ui.pull()
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        ui.controller?.removeListener(ui.listener)
        ui.controller = null
        future?.let { MediaController.releaseFuture(it) }
        future = null
        super.onStop()
    }
}

private fun clock(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** A search sent to YouTube: still running while both [results] and [error] are null. */
private data class WebSearch(val query: String, val results: List<Track>? = null, val error: String? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RadioTubeScreen(ui: PlayerUi) {
    val context = LocalContext.current
    val tracks by Library.tracks.collectAsState()
    val playlists by Library.playlists.collectAsState()
    val status by Yt.status.collectAsState()
    val error by Bus.error.collectAsState()
    val notice by Bus.notice.collectAsState()
    val downloads by Downloads.progress.collectAsState()
    val copying by MusicFolder.pending.collectAsState()
    var downloading by remember { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var creatingList by remember { mutableStateOf(false) }
    var editingListId by remember { mutableStateOf<String?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var web by remember { mutableStateOf<WebSearch?>(null) }
    val scope = rememberCoroutineScope()

    val selected = playlists.firstOrNull { it.id == selectedId }
    val shown = if (selected == null) tracks else selected.trackIds.mapNotNull { id -> tracks.firstOrNull { it.id == id } }
    // The search narrows what is on screen; the list itself (queue, downloads) stays whole.
    val results = remember(shown, query) { searchTracks(shown, query) }

    fun searchYouTube() {
        val q = query.trim()
        if (q.isEmpty() || (web?.query == q && web?.error == null)) return
        web = WebSearch(q)
        scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { Yt.search(q) } }
            // A newer search (or closing the search) wins over this one.
            if (web?.query != q) return@launch
            web = found.fold(
                { WebSearch(q, results = it) },
                { WebSearch(q, error = it.message ?: "No se pudo buscar en YouTube.") },
            )
        }
    }

    fun closeSearch() {
        searching = false
        query = ""
        web = null
    }

    LaunchedEffect(ui.controller) {
        while (true) {
            ui.pull()
            delay(500)
        }
    }
    LaunchedEffect(notice) {
        notice?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            Bus.notice.value = null
        }
    }

    Box(Modifier.fillMaxSize()) {
        AeroBackground()
        // With edge-to-edge drawing the keyboard covers the screen instead of shrinking it, so make room by hand.
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Header(
                    status ?: when {
                        downloads.isNotEmpty() -> "Descargando · quedan ${downloads.size}"
                        copying > 0 -> "Copiando a Música · quedan $copying"
                        else -> null
                    }
                )
                // While searching the player steps aside so the results have room; the playing row still shows it.
                if (!searching) {
                    NowPlaying(ui, tracks.firstOrNull { it.id == ui.currentId }, error, hasTracks = tracks.isNotEmpty())
                }
                Row(Modifier.padding(top = 16.dp, bottom = 8.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Mi biblioteca", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Light,
                        style = TextStyle(shadow = Aero.TitleShadow), modifier = Modifier.weight(1f),
                    )
                    Orb(34.dp, if (searching) OrbGreen else OrbGlass, onClick = {
                        if (searching) closeSearch() else searching = true
                    }) { GlyphIcon(Glyph.Search, 16.dp, if (searching) Color.White else Aero.Navy) }
                    Spacer(Modifier.width(8.dp))
                    if (shown.isNotEmpty()) {
                        Orb(34.dp, OrbGlass, onClick = { downloading = true }) { GlyphIcon(Glyph.Download, 15.dp, Aero.Navy) }
                        Spacer(Modifier.width(10.dp))
                        Text(if (query.isBlank()) "${shown.size}" else "${results.size}/${shown.size}", color = Color.White.copy(alpha = 0.9f), fontSize = 14.sp, style = TextStyle(shadow = Aero.TitleShadow))
                    }
                }
                if (searching) SearchBar(query, onChange = { query = it }, onSearch = ::searchYouTube, onClose = ::closeSearch)
            }
            // Lists: tap to open one, hold to rename or delete it.
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 10.dp),
            ) {
                item(key = "all") { AeroChip("Todas", selected == null, onClick = { selectedId = null }) }
                items(playlists, key = { it.id }) { list ->
                    AeroChip(
                        "${list.name} · ${list.trackIds.size}", selected?.id == list.id,
                        onClick = { selectedId = list.id }, onLongClick = { editingListId = list.id },
                    )
                }
                item(key = "new") { AeroChip("+ Lista", false, onClick = { creatingList = true }) }
            }
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                when {
                    searching && query.isNotBlank() -> LazyColumn(
                        contentPadding = PaddingValues(bottom = 120.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(results, key = { it.id }) { track ->
                            TrackRow(
                                track = track,
                                current = track.id == ui.currentId,
                                playing = track.id == ui.currentId && ui.playing && !ui.buffering,
                                download = downloads[track.id],
                                onClick = { ui.play(track, selected?.id) },
                                onLongClick = { editingId = track.id },
                            )
                        }
                        if (results.isEmpty()) item(key = "none") {
                            SectionNote("Nada ${if (selected == null) "en tu biblioteca" else "en «${selected.name}»"} coincide con «${query.trim()}».")
                        }
                        item(key = "web") {
                            YouTubeHeader(
                                query.trim(), web?.takeIf { it.query == query.trim() },
                                into = selected?.name, onSearch = ::searchYouTube,
                            )
                        }
                        val found = web?.takeIf { it.query == query.trim() }?.results.orEmpty()
                        items(found, key = { "yt-" + it.id }) { hit ->
                            val saved = tracks.firstOrNull { it.id == hit.id }
                            val inList = selected == null || hit.id in selected.trackIds
                            TrackRow(
                                track = saved ?: hit,
                                current = hit.id == ui.currentId,
                                playing = hit.id == ui.currentId && ui.playing && !ui.buffering,
                                download = downloads[hit.id],
                                badge = when {
                                    saved == null -> null
                                    selected != null && inList -> "En «${selected.name}»"
                                    else -> "En tu biblioteca"
                                },
                                onClick = {
                                    // Playing a result saves it, into the open list when there is one.
                                    if (Library.addFound(hit, selected?.id)) {
                                        Bus.notice.value = if (selected == null) "Añadido a tu biblioteca" else "Añadido a «${selected.name}»"
                                    }
                                    ui.play(Library.get(hit.id) ?: hit, selected?.id)
                                },
                                onLongClick = { if (saved != null) editingId = hit.id },
                            )
                        }
                    }
                    tracks.isEmpty() -> EmptyNote(
                        "Tu biblioteca está vacía",
                        "Con el botón verde pega un enlace o importa la música del móvil. También puedes pulsar Compartir en YouTube y elegir Aeromedia.",
                    )
                    shown.isEmpty() -> EmptyNote(
                        "Esta lista está vacía",
                        "Mantén pulsada una pista en «Todas» para meterla aquí, o pega un enlace con el botón verde.",
                    )
                    results.isEmpty() -> EmptyNote(
                        "Sin resultados",
                        "Ninguna pista ${if (selected == null) "de tu biblioteca" else "de «${selected.name}»"} coincide con «${query.trim()}».",
                    )
                    else -> LazyColumn(
                        contentPadding = PaddingValues(bottom = 120.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(results, key = { it.id }) { track ->
                            TrackRow(
                                track = track,
                                current = track.id == ui.currentId,
                                playing = track.id == ui.currentId && ui.playing && !ui.buffering,
                                download = downloads[track.id],
                                onClick = { ui.play(track, selected?.id) },
                                onLongClick = { editingId = track.id },
                            )
                        }
                    }
                }
            }
        }
        Orb(
            size = 64.dp, colors = OrbGreen, onClick = { adding = true },
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 20.dp, bottom = 20.dp),
        ) { GlyphIcon(Glyph.Plus, 26.dp) }
    }

    if (adding) AddDialog(selected, onDismiss = { adding = false }, onImport = { adding = false; importing = true })
    if (importing) ImportDialog(selected, tracks, onDismiss = { importing = false })
    tracks.firstOrNull { it.id == editingId }?.let { track -> EditDialog(track, playlists, downloads[track.id], onDismiss = { editingId = null }) }
    if (downloading) DownloadDialog(selected?.name ?: "Todas", shown, downloads, onDismiss = { downloading = false })
    if (creatingList) PlaylistDialog(null, onDismiss = { creatingList = false }, onCreated = { selectedId = it })
    playlists.firstOrNull { it.id == editingListId }?.let { list -> PlaylistDialog(list, onDismiss = { editingListId = null }) }
}

@Composable
private fun Header(status: String?) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 14.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("Aero", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Light, style = TextStyle(shadow = Aero.TitleShadow))
                Text("media", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.SemiBold, style = TextStyle(shadow = Aero.TitleShadow))
            }
            Text(
                status ?: "Tu música de YouTube, solo el sonido",
                color = Color.White.copy(alpha = 0.92f), fontSize = 13.sp, style = TextStyle(shadow = Aero.TitleShadow),
            )
        }
    }
}

@Composable
private fun NowPlaying(ui: PlayerUi, track: Track?, error: String?, hasTracks: Boolean) {
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(28.dp)).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork(track, Modifier.size(92.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    track?.title ?: "Nada sonando",
                    color = Aero.Navy, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val line = when {
                    error != null -> error
                    track == null -> if (hasTracks) "Toca una pista para empezar" else "Añade tu primera pista con el botón verde"
                    ui.buffering -> "Sintonizando…"
                    else -> track.artist.ifEmpty { track.origin }
                }
                Text(
                    line, color = if (error != null) Aero.Danger else Aero.Sub, fontSize = 13.sp, lineHeight = 17.sp,
                    maxLines = if (error != null) 3 else 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        val seekable = track != null && !ui.live && ui.duration > 0
        AeroSeekBar(
            fraction = if (ui.live) 1f else if (ui.duration > 0) ui.position.toFloat() / ui.duration else 0f,
            enabled = seekable, onSeek = ui::seek,
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
            Text(if (track == null) "–:––" else if (ui.live) "" else clock(ui.position), color = Aero.Sub, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(
                when {
                    ui.live -> "● EN DIRECTO"
                    ui.duration > 0 -> clock(ui.duration)
                    track != null && track.durationMs > 0 -> clock(track.durationMs)
                    else -> "–:––"
                },
                color = if (ui.live) Aero.Danger else Aero.Sub, fontSize = 12.sp, fontWeight = if (ui.live) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            val repeating = ui.repeat != Player.REPEAT_MODE_OFF
            Orb(40.dp, if (repeating) OrbGreen else OrbGlass, onClick = ui::cycleRepeat) {
                GlyphIcon(if (ui.repeat == Player.REPEAT_MODE_ONE) Glyph.RepeatOne else Glyph.Repeat, 18.dp, if (repeating) Color.White else Aero.Navy)
            }
            Orb(50.dp, OrbBlue, onClick = { ui.controller?.seekToPrevious() }) { GlyphIcon(Glyph.Previous, 20.dp) }
            Orb(72.dp, OrbBlue, onClick = ui::toggle) { GlyphIcon(if (ui.playing) Glyph.Pause else Glyph.Play, 30.dp) }
            Orb(50.dp, OrbBlue, onClick = { ui.controller?.seekToNext() }) { GlyphIcon(Glyph.Next, 20.dp) }
            Orb(40.dp, if (ui.shuffle) OrbGreen else OrbGlass, onClick = ui::toggleShuffle) {
                GlyphIcon(Glyph.Shuffle, 18.dp, if (ui.shuffle) Color.White else Aero.Navy)
            }
        }
    }
}

/** Behind every cover; it is all there is to see when a track has none. */
private val COVER_SKY = Brush.verticalGradient(listOf(Color(0xFF8FDCFF), Color(0xFF1479D6)))

/** Cover art under glass: white rim plus a diagonal reflection. */
@Composable
private fun Artwork(track: Track?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier
            .clip(shape)
            .drawWithContent {
                drawRect(COVER_SKY)
                drawContent()
                drawRect(
                    Brush.linearGradient(
                        0f to Color.White.copy(alpha = 0.55f), 0.45f to Color.White.copy(alpha = 0.10f), 0.46f to Color.Transparent,
                        start = Offset.Zero, end = Offset(size.width, size.height),
                    )
                )
            }
            .border(2.dp, Color.White.copy(alpha = 0.95f), shape),
        contentAlignment = Alignment.Center,
    ) {
        if (track == null) {
            GlyphIcon(Glyph.Play, 34.dp, Color.White.copy(alpha = 0.9f))
        } else {
            var fallback by remember(track.id) { mutableStateOf(false) }
            AsyncImage(
                model = if (fallback) track.thumb else track.thumbLarge,
                contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                onError = { fallback = true },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrackRow(
    track: Track, current: Boolean, playing: Boolean, download: Int?, onClick: () -> Unit, onLongClick: () -> Unit,
    badge: String? = null,
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .glass(shape, tint = if (current) Color(0xFFE9FFD0) else Color.White, strength = if (current) 1.25f else 1f)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val thumb = RoundedCornerShape(13.dp)
        AsyncImage(
            model = track.thumb, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.height(50.dp).aspectRatio(16f / 9f).clip(thumb).background(COVER_SKY).border(1.5.dp, Color.White.copy(alpha = 0.95f), thumb),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, color = Aero.Navy, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = buildList {
                if (track.artist.isNotEmpty()) add(track.artist)
                when {
                    track.live -> add("En directo")
                    track.durationMs > 0 -> add(clock(track.durationMs))
                }
                if (badge != null) add(badge)
            }.joinToString(" · ").ifEmpty { track.origin }.let {
                when (download) {
                    null -> it
                    Downloads.QUEUED -> "En cola para descargar"
                    else -> "Descargando · $download %"
                }
            }
            Text(detail, color = Aero.Sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (track.file != null) {
            Spacer(Modifier.width(8.dp))
            GlyphIcon(Glyph.Download, 14.dp, Color(0xFF3FA516))
            if (!current) Spacer(Modifier.width(6.dp))
        }
        if (current) {
            Spacer(Modifier.width(8.dp))
            Equalizer(active = playing)
            Spacer(Modifier.width(6.dp))
        }
    }
}

/** Lowercase, without accents or extra spaces, so «cancion» finds «Canción». */
private fun fold(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(DIACRITICS, "").lowercase().replace(SPACES, " ").trim()

private val DIACRITICS = Regex("\\p{Mn}+")
private val SPACES = Regex("\\s+")

/** The tracks whose title (or artist) holds every word of [query], in their original order. */
fun searchTracks(tracks: List<Track>, query: String): List<Track> {
    val words = fold(query).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return tracks
    return tracks.filter { track ->
        val haystack = fold(track.title + " " + track.artist)
        words.all { it in haystack }
    }
}

@Composable
private fun SearchBar(query: String, onChange: (String) -> Unit, onSearch: () -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        AeroField(
            query, onChange, "Buscar aquí o en YouTube", modifier = Modifier.weight(1f), focusRequester = focus,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            // The library filters as you type; the keyboard's search key goes on to YouTube.
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus(); onSearch() }),
        )
        Spacer(Modifier.width(10.dp))
        Orb(40.dp, OrbGlass, onClick = onClose) { GlyphIcon(Glyph.Close, 14.dp, Aero.Navy) }
    }
}

/** The «En YouTube» part of the search results: the button that sends the search, or how it went. */
@Composable
private fun YouTubeHeader(query: String, search: WebSearch?, into: String?, onSearch: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text(
            "En YouTube", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Light,
            style = TextStyle(shadow = Aero.TitleShadow), modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        )
        when {
            search == null -> AeroPill("Buscar «$query» en YouTube", OrbGreen, onClick = onSearch, modifier = Modifier.fillMaxWidth())
            search.error != null -> {
                SectionNote(search.error)
                Spacer(Modifier.height(8.dp))
                AeroPill("Reintentar", OrbGlass, onClick = onSearch, modifier = Modifier.fillMaxWidth())
            }
            search.results == null -> SectionNote("Buscando en YouTube…")
            search.results.isEmpty() -> SectionNote("YouTube no ha encontrado nada para «$query».")
            else -> SectionNote("Toca un resultado para guardarlo ${if (into == null) "en tu biblioteca" else "en «$into»"} y escucharlo.")
        }
    }
}

@Composable
private fun SectionNote(text: String) {
    Text(
        text, color = Aero.Sub, fontSize = 13.sp, lineHeight = 18.sp,
        modifier = Modifier.fillMaxWidth().glass(RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

@Composable
private fun EmptyNote(title: String, text: String) {
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(24.dp)).padding(horizontal = 22.dp, vertical = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = Aero.Navy, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(text, color = Aero.Sub, fontSize = 14.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
    }
}

private fun clipboardText(context: Context): String {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    return manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
}

@Composable
private fun AddDialog(into: Playlist?, onDismiss: () -> Unit, onImport: () -> Unit) {
    val context = LocalContext.current
    var link by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    AeroDialog(if (into == null) "Añadir música" else "Añadir a ${into.name}", onDismiss) {
        Spacer(Modifier.height(14.dp))
        AeroField(link, { link = it; invalid = false }, "Enlace de vídeo o de playlist", singleLine = false)
        Spacer(Modifier.height(10.dp))
        AeroField(name, { name = it }, "Nombre (opcional)")
        if (invalid) {
            Spacer(Modifier.height(8.dp))
            Text("Usa un enlace de vídeo, Short, directo o playlist de YouTube.", color = Aero.Danger, fontSize = 13.sp)
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AeroPill("Pegar", OrbGlass, onClick = {
                val pasted = clipboardText(context)
                if (pasted.isNotBlank()) { link = pasted.trim(); invalid = false }
            })
            AeroPill("Añadir", OrbGreen, modifier = Modifier.weight(1f), onClick = {
                if (addLinks(link, name, into?.id) == null) invalid = true else onDismiss()
            })
        }
        Spacer(Modifier.height(10.dp))
        AeroPill("Importar música del móvil", OrbBlue, modifier = Modifier.fillMaxWidth(), onClick = onImport)
    }
}

/** Picks songs from the phone's own music and saves them in the library, and in [into] too when a list is open. */
@Composable
private fun ImportDialog(into: Playlist?, library: List<Track>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(LocalMusic.allowed(context)) }
    var refused by remember { mutableStateOf(false) }
    var songs by remember { mutableStateOf<List<Track>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it; refused = !it }
    LaunchedEffect(allowed) {
        if (!allowed) {
            request.launch(LocalMusic.PERMISSION)
            return@LaunchedEffect
        }
        val already = into?.trackIds?.toSet() ?: library.mapTo(HashSet()) { it.id }
        withContext(Dispatchers.IO) { runCatching { LocalMusic.importable(LocalMusic.songs(context), library, already) } }
            .onSuccess { songs = it }
            .onFailure { problem = "No se pudo leer la música del móvil: ${it.message}" }
    }
    AeroDialog("Música del móvil", onDismiss) {
        Spacer(Modifier.height(10.dp))
        val found = songs
        val note = when {
            refused -> "Para importar tus canciones, Aeromedia necesita permiso para leer la música del móvil. Puedes dárselo en los ajustes, en Permisos."
            problem != null -> problem
            found == null -> "Buscando canciones…"
            found.isEmpty() -> "No hay canciones nuevas que importar."
            else -> null
        }
        if (note != null) Text(note, color = Aero.Sub, fontSize = 14.sp, lineHeight = 19.sp)
        if (refused) {
            Spacer(Modifier.height(16.dp))
            AeroPill("Abrir los ajustes", OrbBlue, modifier = Modifier.fillMaxWidth(), onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                onDismiss()
            })
        }
        if (found.isNullOrEmpty()) return@AeroDialog
        val all = chosen.size == found.size
        AeroChip(
            if (all) "Desmarcar todas" else "Marcar todas · ${found.size}", all, active = OrbGreen,
            onClick = { chosen = if (all) emptySet() else found.mapTo(HashSet()) { it.id } },
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.heightIn(max = 340.dp)) {
            items(found, key = { it.id }) { song ->
                SongRow(song, song.id in chosen, onChange = { chosen = if (it) chosen + song.id else chosen - song.id })
            }
        }
        Spacer(Modifier.height(14.dp))
        AeroPill(
            when (chosen.size) {
                0 -> "Marca las que quieras importar"
                1 -> "Importar 1 canción"
                else -> "Importar ${chosen.size} canciones"
            },
            if (chosen.isEmpty()) OrbGlass else OrbGreen, modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (chosen.isEmpty()) return@AeroPill
                Library.addAll(found.filter { it.id in chosen }, into?.id)
                val where = if (into == null) "a tu biblioteca" else "a «${into.name}»"
                Bus.notice.value = if (chosen.size == 1) "1 canción añadida $where" else "${chosen.size} canciones añadidas $where"
                onDismiss()
            },
        )
    }
}

@Composable
private fun SongRow(song: Track, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The whole row is the switch, so the box itself takes no taps.
        Checkbox(checked, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = Color(0xFF3FA516), uncheckedColor = Aero.Sub))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, color = Aero.Navy, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(song.artist, clock(song.durationMs)).filter { it.isNotEmpty() }.joinToString(" · "),
                color = Aero.Sub, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditDialog(track: Track, playlists: List<Playlist>, download: Int?, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(track.title) }
    AeroDialog("Editar pista", onDismiss) {
        Spacer(Modifier.height(14.dp))
        AeroField(name, { name = it }, "Nombre")
        if (playlists.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Text("En estas listas", color = Aero.Sub, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (list in playlists) {
                    val member = track.id in list.trackIds
                    AeroChip(list.name, member, active = OrbGreen, onClick = { Library.setMember(list.id, track.id, !member) })
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        if (track.file != null && MusicFolder.supported) {
            AeroPill("Copiar a la carpeta Música", OrbGreen, modifier = Modifier.fillMaxWidth(), onClick = {
                MusicFolder.copy(listOf(track.id)); onDismiss()
            })
            Spacer(Modifier.height(10.dp))
        }
        when {
            download != null -> AeroPill("Cancelar descarga", OrbGlass, modifier = Modifier.fillMaxWidth(), onClick = {
                Downloads.cancel(listOf(track.id)); onDismiss()
            })
            track.file != null -> AeroPill("Borrar descarga · ${megabytes(listOf(track))}", OrbGlass, modifier = Modifier.fillMaxWidth(), onClick = {
                Library.removeDownload(track.id); onDismiss()
            })
            track.local == null && !track.live -> AeroPill("Descargar para oír sin conexión", OrbGreen, modifier = Modifier.fillMaxWidth(), onClick = {
                Downloads.start(listOf(track.id)); onDismiss()
            })
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AeroPill("Eliminar", OrbRed, onClick = { Library.remove(track.id); onDismiss() })
            AeroPill("Guardar", OrbBlue, modifier = Modifier.weight(1f), onClick = {
                if (name.trim() != track.title) Library.rename(track.id, name)
                onDismiss()
            })
        }
    }
}

private fun megabytes(tracks: List<Track>): String {
    val bytes = tracks.sumOf { Library.audioFile(it)?.length() ?: 0L }
    return if (bytes >= 1 shl 30) "%.1f GB".format(bytes / 1073741824.0) else "${(bytes + 524288) / 1048576} MB"
}

/** Download, or free up, everything in the list on screen. */
@Composable
private fun DownloadDialog(listName: String, tracks: List<Track>, downloads: Map<String, Int>, onDismiss: () -> Unit) {
    val saved = tracks.filter { it.file != null }
    // Tracks imported from the phone are already there: nothing to download or to free up.
    val imported = tracks.count { it.local != null }
    val busy = tracks.filter { it.id in downloads }
    val pending = tracks.filter { it.file == null && it.local == null && !it.live && it.id !in downloads }
    AeroDialog("Descargas · $listName", onDismiss) {
        Spacer(Modifier.height(10.dp))
        Text(
            if (imported == tracks.size) "Toda esta música ya está en el móvil: no hay nada que descargar." else buildList {
                add("${saved.size} de ${tracks.size - imported} pistas de YouTube guardadas en el móvil" + if (saved.isEmpty()) "." else " (${megabytes(saved)}).")
                if (busy.isNotEmpty()) add("${busy.size} descargándose.")
                if (imported > 0) add(if (imported == 1) "1 más es música del móvil." else "$imported más son música del móvil.")
                add("Las descargadas suenan sin conexión; los directos no se pueden descargar.")
            }.joinToString(" "),
            color = Aero.Sub, fontSize = 14.sp, lineHeight = 19.sp,
        )
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (pending.isNotEmpty()) {
                AeroPill(
                    if (pending.size == 1) "Descargar 1 pista" else "Descargar ${pending.size} pistas", OrbGreen,
                    modifier = Modifier.fillMaxWidth(), onClick = { Downloads.start(pending.map { it.id }); onDismiss() },
                )
            }
            if (busy.isNotEmpty()) {
                AeroPill("Cancelar las descargas en curso", OrbGlass, modifier = Modifier.fillMaxWidth(), onClick = {
                    Downloads.cancel(busy.map { it.id }); onDismiss()
                })
            }
            if (saved.isNotEmpty() && MusicFolder.supported) {
                AeroPill(
                    if (saved.size == 1) "Copiar 1 pista a Música" else "Copiar ${saved.size} pistas a Música", OrbBlue,
                    modifier = Modifier.fillMaxWidth(), onClick = { MusicFolder.copy(saved.map { it.id }); onDismiss() },
                )
            }
            if (saved.isNotEmpty()) {
                AeroPill("Borrar las descargas de esta lista", OrbRed, modifier = Modifier.fillMaxWidth(), onClick = {
                    saved.forEach { Library.removeDownload(it.id) }; onDismiss()
                })
            }
            if (pending.isEmpty() && busy.isEmpty() && saved.isEmpty()) {
                AeroPill("Cerrar", OrbGlass, modifier = Modifier.fillMaxWidth(), onClick = onDismiss)
            }
        }
    }
}

/** Creates a list ([existing] null), optionally from a YouTube playlist link, or edits one. */
@Composable
private fun PlaylistDialog(existing: Playlist?, onDismiss: () -> Unit, onCreated: (String) -> Unit = {}) {
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var link by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    // Imported lists bring their tracks with them, so by default they take them away again.
    var withTracks by remember { mutableStateOf(existing?.source != null) }
    AeroDialog(if (existing == null) "Nueva lista" else "Editar lista", onDismiss) {
        Spacer(Modifier.height(14.dp))
        AeroField(name, { name = it; problem = null }, "Nombre de la lista")
        if (existing == null) {
            Spacer(Modifier.height(10.dp))
            AeroField(link, { link = it; problem = null }, "Playlist de YouTube (opcional)", singleLine = false)
        }
        problem?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = Aero.Danger, fontSize = 13.sp)
        }
        Spacer(Modifier.height(18.dp))
        if (existing == null) {
            AeroPill("Crear", OrbGreen, modifier = Modifier.fillMaxWidth(), onClick = {
                if (link.isNotBlank()) {
                    val source = Library.findPlaylistIds(link).firstOrNull()
                    if (source == null) {
                        problem = "Eso no es un enlace de playlist de YouTube."
                    } else {
                        Yt.importPlaylist(source, name)
                        onDismiss()
                    }
                } else {
                    val id = Library.createPlaylist(name)
                    if (id == null) problem = "Ponle un nombre a la lista." else { onCreated(id); onDismiss() }
                }
            })
        } else {
            existing.source?.let { source ->
                AeroPill("Traer lo nuevo de YouTube", OrbGlass, modifier = Modifier.fillMaxWidth(), onClick = {
                    Yt.importPlaylist(source)
                    onDismiss()
                })
                Spacer(Modifier.height(10.dp))
            }
            AeroChip("Al eliminar, borrar también sus pistas", withTracks, active = OrbRed, onClick = { withTracks = !withTracks })
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AeroPill("Eliminar", OrbRed, onClick = { Library.deletePlaylist(existing.id, withTracks); onDismiss() })
                AeroPill("Guardar", OrbBlue, modifier = Modifier.weight(1f), onClick = {
                    Library.renamePlaylist(existing.id, name)
                    onDismiss()
                })
            }
        }
    }
}
