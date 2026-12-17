package com.example.treemp3

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

data class AudioTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val uri: String
)

@Entity(
    tableName = "groups",
    foreignKeys = [
        ForeignKey(
            entity = TrackGroup::class,
            parentColumns = ["id"],
            childColumns = ["parentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("parentId")]
)
data class TrackGroup(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val parentId: Long? = null
)

@Entity(
    tableName = "group_tracks",
    primaryKeys = ["groupId", "trackId"],
    foreignKeys = [
        ForeignKey(
            entity = TrackGroup::class,
            parentColumns = ["id"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class GroupTrackCrossRef(
    val groupId: Long,
    val trackId: Long
)

@Dao
interface GroupDao {
    @Query("SELECT * FROM groups WHERE parentId IS :parentId ORDER BY name COLLATE NOCASE")
    fun observeChildren(parentId: Long?): Flow<List<TrackGroup>>

    @Query("SELECT * FROM groups WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): TrackGroup?

    @Insert
    suspend fun insertGroup(group: TrackGroup): Long

    @Query("DELETE FROM groups WHERE id = :id")
    suspend fun deleteGroup(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTrackToGroup(ref: GroupTrackCrossRef)

    @Query("DELETE FROM group_tracks WHERE groupId = :groupId AND trackId = :trackId")
    suspend fun removeTrackFromGroup(groupId: Long, trackId: Long)

    @Query("SELECT trackId FROM group_tracks WHERE groupId = :groupId")
    fun observeTrackIds(groupId: Long): Flow<List<Long>>
}

@Database(
    entities = [TrackGroup::class, GroupTrackCrossRef::class],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun groupDao(): GroupDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "tree_mp3.db"
                ).build().also { instance = it }
            }
    }
}

fun scanLocalMp3(context: Context): List<AudioTrack> {
    val result = mutableListOf<AudioTrack>()
    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.MIME_TYPE,
        MediaStore.Audio.Media.DISPLAY_NAME
    )
    val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
    context.contentResolver.query(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        projection,
        selection,
        null,
        "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
    )?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
        val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
        val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
        val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
        val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)

        while (cursor.moveToNext()) {
            val mime = cursor.getString(mimeCol).orEmpty()
            val fileName = cursor.getString(nameCol).orEmpty()
            if (mime != "audio/mpeg" && !fileName.endsWith(".mp3", ignoreCase = true)) continue

            val id = cursor.getLong(idCol)
            val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
            result += AudioTrack(
                id = id,
                title = cursor.getString(titleCol) ?: fileName,
                artist = cursor.getString(artistCol)?.takeIf { it != "<unknown>" } ?: "Неизвестный исполнитель",
                durationMs = cursor.getLong(durCol),
                uri = uri.toString()
            )
        }
    }
    return result
}
