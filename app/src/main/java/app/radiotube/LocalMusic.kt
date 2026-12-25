package app.radiotube

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.FileNotFoundException
import java.io.IOException

/** The music already on the phone. Tracks imported from here play from the original file, which is never copied or changed. */
object LocalMusic {
    private const val TAG = "RadioTube"

    /** What the user must grant before other apps' music can be listed and played. */
    val PERMISSION =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    fun allowed(context: Context) =
        ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Blocking. Every song Android knows of, by title. Ringtones, alarms and voice notes do not count as music. */
    fun songs(context: Context): List<Track> {
        val audio = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION,
        )
        val cursor = context.contentResolver.query(
            audio, columns, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, MediaStore.Audio.Media.DEFAULT_SORT_ORDER,
        ) ?: throw IOException("Android no dejó leer la música")
        return cursor.use {
            List(it.count) { row ->
                it.moveToPosition(row)
                val id = it.getLong(0)
                Track(
                    // The colon keeps these ids apart from YouTube's, which never have one.
                    id = "local:$id",
                    title = it.getString(1).orEmpty().ifBlank { "Pista sin título" }.take(160),
                    artist = it.getString(2).orEmpty().takeIf { name -> name != MediaStore.UNKNOWN_STRING }.orEmpty(),
                    durationMs = it.getLong(3),
                    local = ContentUris.withAppendedId(audio, id).toString(),
                )
            }
        }
    }

    /**
     * The [songs] still to be imported: not in [already], and not a copy that Aeromedia itself put in the Music
     * folder for one of the [library] tracks.
     */
    fun importable(songs: List<Track>, library: List<Track>, already: Set<String>): List<Track> {
        // The same file can be named through different volumes, but its number is always the same.
        val copies = library.mapNotNullTo(HashSet()) { t -> t.music?.let { "local:" + ContentUris.parseId(Uri.parse(it)) } }
        return songs.filter { it.id !in already && it.id !in copies }
    }

    /** Blocking. Fails with a message for the user when the file is gone or the permission was taken back. */
    @Throws(FileNotFoundException::class)
    fun requireReadable(context: Context, song: Uri) {
        try {
            context.contentResolver.openFileDescriptor(song, "r")?.close() ?: throw IOException("no descriptor")
        } catch (e: Exception) {
            // The player shows the root cause to the user, so the technical one goes to the log instead.
            // This type of error is also the one ExoPlayer gives up on at once instead of retrying for a while.
            Log.w(TAG, "cannot read $song", e)
            throw FileNotFoundException(
                if (allowed(context)) "El archivo ya no está en el móvil." else "Aeromedia no tiene permiso para leer la música del móvil.",
            )
        }
    }
}
