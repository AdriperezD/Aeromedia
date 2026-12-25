package app.radiotube

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** Copies downloaded tracks to the phone's shared Music folder, one at a time, where any other app can see them. */
object MusicFolder {
    /** Android 10 is the first that can write Ogg, and that lets an app add music without a storage permission. */
    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    val supported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** How many tracks are still to be copied. */
    val pending = MutableStateFlow(0)

    private const val TAG = "RadioTube"
    private const val MAX_SAMPLE_BYTES = 1 shl 20
    private const val MAX_NAME_BYTES = 200
    private val FORBIDDEN = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

    private lateinit var app: Context
    private val worker = Executors.newSingleThreadExecutor()
    private var copied = 0
    private var skipped = 0
    private var failed = 0
    private var lastError = ""

    fun init(context: Context) {
        app = context.applicationContext
    }

    /** Copies these tracks' downloads. The ones whose copy is still in the Music folder are left alone. */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun copy(ids: List<String>) {
        pending.update { it + ids.size }
        for (id in ids) worker.execute { copy(id) }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copy(id: String) {
        try {
            val track = Library.get(id) ?: throw IOException("la pista ya no está en la biblioteca")
            if (track.music != null && exists(Uri.parse(track.music))) skipped++ else {
                val audio = Library.audioFile(track) ?: throw IOException("falta el archivo descargado")
                Library.setMusic(id, save(track, audio).toString())
                copied++
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not copy $id to the Music folder", e)
            failed++
            lastError = e.message.orEmpty()
        } finally {
            pending.update { it - 1 }
            if (pending.value == 0) report()
        }
    }

    private fun report() {
        Bus.notice.value = when {
            copied + skipped == 0 && failed == 1 -> "No se pudo copiar a Música: $lastError"
            failed > 0 -> "$copied copiadas a Música, " + (if (skipped > 0) "$skipped ya estaban, " else "") + "$failed fallidas"
            copied == 0 -> if (skipped == 1) "Ya estaba en Música" else "Ya estaban todas en Música"
            copied == 1 -> "Copiada a Música/Aeromedia"
            else -> "$copied pistas copiadas a Música/Aeromedia"
        }
        copied = 0
        skipped = 0
        failed = 0
    }

    /** Whether the copy is still there: the user may have deleted it with another app. */
    private fun exists(copy: Uri): Boolean =
        app.contentResolver.query(copy, arrayOf(MediaStore.Audio.Media._ID), null, null, null)?.use { it.moveToFirst() } ?: false

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun save(track: Track, audio: File): Uri {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(audio.path)
            val index = (0 until extractor.trackCount).firstOrNull { mime(extractor.getTrackFormat(it)).startsWith("audio/") }
                ?: throw IOException("la descarga no tiene audio")
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            val opus = mime(format) == MediaFormat.MIMETYPE_AUDIO_OPUS
            // Other apps take a .webm for a video, so the same audio moves to a music container.
            val container = if (opus) MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName(track) + if (opus) ".ogg" else ".m4a")
                put(MediaStore.Audio.Media.MIME_TYPE, if (opus) "audio/ogg" else "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Aeromedia")
                // Hidden from other apps until it is complete.
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val resolver = app.contentResolver
            val copy = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("Android no dejó crear el archivo")
            try {
                val target = resolver.openFileDescriptor(copy, "rw") ?: throw IOException("Android no dejó abrir el archivo")
                target.use { remux(extractor, format, it.fileDescriptor, container) }
                resolver.update(copy, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(copy, null, null)
                throw e
            }
            return copy
        } finally {
            extractor.release()
        }
    }

    private fun mime(format: MediaFormat) = format.getString(MediaFormat.KEY_MIME).orEmpty()

    /** Moves the selected track's samples to a new container as they are: nothing is re-encoded. */
    private fun remux(extractor: MediaExtractor, format: MediaFormat, target: FileDescriptor, container: Int) {
        val muxer = MediaMuxer(target, container)
        try {
            val out = muxer.addTrack(format)
            muxer.start()
            val buffer = ByteBuffer.allocateDirect(MAX_SAMPLE_BYTES)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.set(0, size, extractor.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(out, buffer, info)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    /** "Artist - Title", without what a file name cannot hold. The artist is left out when the title names it already. */
    internal fun fileName(track: Track): String {
        val full = if (track.artist.isEmpty() || track.title.contains(track.artist, ignoreCase = true)) track.title
        else "${track.artist} - ${track.title}"
        // Names starting with a dot are hidden files.
        var name = full.replace(FORBIDDEN, "_").trim().trimStart('.')
        while (name.toByteArray().size > MAX_NAME_BYTES) name = name.substring(0, name.offsetByCodePoints(name.length, -1))
        return name.trim().ifEmpty { track.id }
    }
}
