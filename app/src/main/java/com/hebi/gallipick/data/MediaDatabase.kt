package com.hebi.gallipick.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.ScanPhase
import com.hebi.gallipick.domain.CleanupHistoryAction
import com.hebi.gallipick.domain.CleanupHistoryEntry
import com.hebi.gallipick.domain.ScanState
import com.hebi.gallipick.domain.PhotoAnalysisPhase
import com.hebi.gallipick.domain.PhotoAnalysisState
import com.hebi.gallipick.domain.OcrPhase
import com.hebi.gallipick.domain.OcrScanState
import com.hebi.gallipick.domain.PhotoOcrMetadata
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "media_cache")
internal data class CachedMedia(
    @PrimaryKey val uri: String,
    val id: Long,
    val volume: String,
    val displayName: String,
    val kind: String,
    val mimeType: String,
    val relativePath: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val dateTakenMs: Long,
    val dateAddedMs: Long,
    val dateModifiedMs: Long,
    val generationModified: Long,
    val isFavorite: Boolean,
    val isTrashed: Boolean,
    val fingerprint: String,
) {
    fun item(protected: Boolean = false) = MediaItem(
        uri, id, volume, displayName, MediaKind.valueOf(kind), mimeType, relativePath,
        sizeBytes, width, height, durationMs, dateTakenMs, dateAddedMs, dateModifiedMs,
        generationModified, isFavorite, protected, isTrashed,
    )

    companion object {
        fun from(item: MediaItem) = with(item) {
            CachedMedia(uri, id, volume, displayName, kind.name, mimeType, relativePath,
                sizeBytes, width, height, durationMs, dateTakenMs, dateAddedMs, dateModifiedMs,
                generationModified, isFavorite, isTrashed, fingerprint)
        }
    }
}

/** A null digest records a failed read; it can never qualify as a duplicate. */
@Entity(tableName = "media_hash", primaryKeys = ["uri", "fingerprint"])
internal data class CachedHash(
    val uri: String,
    val fingerprint: String,
    val sha256: String?,
    @ColumnInfo(defaultValue = "''") val volumeVersion: String = "",
)

@Entity(tableName = "photo_perceptual_hash", primaryKeys = ["uri", "fingerprint"])
internal data class CachedPhotoHash(
    val uri: String,
    val fingerprint: String,
    val volumeVersion: String,
    val phash: String?,
    val sharpnessScore: Double? = null,
    val exposureScore: Double? = null,
)

@Entity(tableName = "photo_ocr_index")
internal data class CachedOcrIndex(
    @PrimaryKey val uri: String,
    val fingerprint: String,
    val volumeVersion: String,
    val recognizedText: String,
    val status: String,
)

@Entity(tableName = "photo_ocr_session")
internal data class OcrScanSession(
    @PrimaryKey val id: Int = 1,
    val token: String = "",
    val phase: String = OcrPhase.IDLE.name,
    val completed: Int = 0,
    val total: Int = 0,
    val skipped: Int = 0,
    val message: String = "",
) {
    fun state() = OcrScanState(
        phase = runCatching { OcrPhase.valueOf(phase) }.getOrDefault(OcrPhase.IDLE),
        completed = completed, total = total, skipped = skipped, message = message,
    )
}

@Entity(tableName = "photo_review_choice", primaryKeys = ["groupId", "uri"])
internal data class CachedReviewChoice(
    val groupId: String,
    val uri: String,
    val fingerprint: String,
    val volumeVersion: String,
    val decision: String,
    val updatedAtMs: Long,
)

@Entity(tableName = "cleanup_history")
internal data class CachedCleanupHistory(
    @PrimaryKey val id: String,
    val occurredAtMs: Long,
    val action: String,
    val requestedCount: Int,
    val confirmedCount: Int,
    val confirmedBytes: Long,
) {
    fun entry() = CleanupHistoryEntry(
        id, occurredAtMs, CleanupHistoryAction.valueOf(action),
        requestedCount, confirmedCount, confirmedBytes
    )

    companion object {
        fun from(entry: CleanupHistoryEntry) = CachedCleanupHistory(
            entry.id, entry.occurredAtMs, entry.action.name,
            entry.requestedCount, entry.confirmedCount, entry.confirmedBytes
        )
    }
}

@Entity(tableName = "photo_analysis_session")
internal data class PhotoAnalysisSession(
    @PrimaryKey val id: Int = 1,
    val token: String = "",
    val phase: String = PhotoAnalysisPhase.IDLE.name,
    val completed: Int = 0,
    val total: Int = 0,
    val skipped: Int = 0,
    val message: String = "",
) {
    fun state() = PhotoAnalysisState(
        phase = runCatching { PhotoAnalysisPhase.valueOf(phase) }.getOrDefault(PhotoAnalysisPhase.IDLE),
        completed = completed, total = total, skipped = skipped, message = message,
    )
}

@Entity(tableName = "media_volume_version")
internal data class MediaVolumeVersion(@PrimaryKey val volume: String, val version: String)

// Protection is deliberately independent of the replaceable media/hash cache.
@Entity(tableName = "protected_media")
internal data class ProtectedMedia(@PrimaryKey val uri: String)

@Entity(tableName = "protected_folder")
internal data class ProtectedFolder(@PrimaryKey val path: String)

@Entity(tableName = "scan_session")
internal data class ScanSession(
    @PrimaryKey val id: Int = 1,
    val token: String = "",
    val phase: String = ScanPhase.IDLE.name,
    val completed: Int = 0,
    val total: Int = 0,
    val skipped: Int = 0,
    val message: String = "",
    val currentUri: String = "",
    val currentAttempts: Int = 0,
) {
    fun state() = ScanState(
        phase = runCatching { ScanPhase.valueOf(phase) }.getOrDefault(ScanPhase.IDLE),
        completed = completed, total = total, skipped = skipped, message = message,
    )
}

@Dao
internal abstract class MediaDao {
    @Query("SELECT * FROM media_cache ORDER BY dateTakenMs DESC, dateAddedMs DESC")
    abstract fun observeMedia(): Flow<List<CachedMedia>>
    @Query("SELECT * FROM media_cache")
    abstract suspend fun allMedia(): List<CachedMedia>
    @Query("SELECT * FROM media_cache WHERE uri = :uri LIMIT 1")
    abstract suspend fun media(uri: String): CachedMedia?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertMedia(items: List<CachedMedia>)
    @Query("DELETE FROM media_cache")
    abstract suspend fun deleteMedia()
    @Query("DELETE FROM media_cache WHERE uri IN (:uris)")
    abstract suspend fun deleteMediaByUris(uris: List<String>)
    @Query("DELETE FROM media_hash WHERE uri IN (:uris)")
    abstract suspend fun invalidateHashesByUris(uris: List<String>)
    @Query("DELETE FROM photo_perceptual_hash WHERE uri IN (:uris)")
    abstract suspend fun invalidatePhotoHashesByUris(uris: List<String>)
    @Query("DELETE FROM photo_ocr_index WHERE uri IN (:uris)")
    abstract suspend fun invalidateOcrByUris(uris: List<String>)
    @Query("DELETE FROM media_hash WHERE NOT EXISTS (SELECT 1 FROM media_cache AS m WHERE m.uri = media_hash.uri AND m.fingerprint = media_hash.fingerprint AND m.isTrashed = 0)")
    abstract suspend fun pruneHashes()
    @Query("DELETE FROM media_hash WHERE uri IN (SELECT uri FROM media_cache WHERE volume IN (:volumes))")
    abstract suspend fun invalidateVolumeHashes(volumes: Set<String>)
    @Query("DELETE FROM photo_perceptual_hash WHERE NOT EXISTS (SELECT 1 FROM media_cache AS m WHERE m.uri = photo_perceptual_hash.uri AND m.fingerprint = photo_perceptual_hash.fingerprint AND m.isTrashed = 0)")
    abstract suspend fun prunePhotoHashes()
    @Query("DELETE FROM photo_perceptual_hash WHERE uri IN (SELECT uri FROM media_cache WHERE volume IN (:volumes))")
    abstract suspend fun invalidateVolumePhotoHashes(volumes: Set<String>)
    @Query("DELETE FROM photo_ocr_index WHERE NOT EXISTS (SELECT 1 FROM media_cache AS m WHERE m.uri = photo_ocr_index.uri AND m.fingerprint = photo_ocr_index.fingerprint AND m.isTrashed = 0)")
    abstract suspend fun pruneOcrIndex()
    @Query("DELETE FROM photo_ocr_index WHERE uri IN (SELECT uri FROM media_cache WHERE volume IN (:volumes))")
    abstract suspend fun invalidateVolumeOcrIndex(volumes: Set<String>)
    @Query("SELECT COUNT(*) FROM photo_ocr_index")
    abstract fun observeOcrCount(): Flow<Int>
    @Query("SELECT uri, fingerprint, volumeVersion, status FROM photo_ocr_index")
    abstract fun observeOcrMetadata(): Flow<List<PhotoOcrMetadata>>
    @Query("SELECT uri, fingerprint, volumeVersion, status FROM photo_ocr_index")
    abstract suspend fun ocrMetadata(): List<PhotoOcrMetadata>
    @Query("SELECT * FROM photo_ocr_index WHERE uri IN (:uris)")
    abstract suspend fun ocrBatch(uris: List<String>): List<CachedOcrIndex>
    @Query("SELECT * FROM photo_ocr_index")
    abstract suspend fun allOcrIndex(): List<CachedOcrIndex>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putOcrIndex(index: CachedOcrIndex)
    @Query("DELETE FROM photo_ocr_index")
    abstract suspend fun clearOcrIndex()
    @Query("DELETE FROM photo_ocr_index WHERE status = 'FAILED'")
    abstract suspend fun clearFailedOcrIndex()
    @Query("SELECT * FROM photo_ocr_session WHERE id = 1")
    abstract fun observeOcrSession(): Flow<OcrScanSession?>
    @Query("SELECT * FROM photo_ocr_session WHERE id = 1")
    abstract suspend fun ocrSession(): OcrScanSession?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setOcrSession(session: OcrScanSession)

    @Query("SELECT * FROM photo_perceptual_hash")
    abstract fun observePhotoHashes(): Flow<List<CachedPhotoHash>>
    @Query("SELECT * FROM photo_perceptual_hash")
    abstract suspend fun allPhotoHashes(): List<CachedPhotoHash>
    @Query("SELECT * FROM photo_perceptual_hash WHERE uri = :uri AND fingerprint = :fingerprint LIMIT 1")
    abstract suspend fun photoHash(uri: String, fingerprint: String): CachedPhotoHash?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putPhotoHash(hash: CachedPhotoHash)
    @Query("DELETE FROM photo_perceptual_hash")
    abstract suspend fun clearPhotoHashes()
    @Query("DELETE FROM photo_perceptual_hash WHERE phash IS NULL")
    abstract suspend fun clearFailedPhotoHashes()
    @Query("SELECT * FROM photo_analysis_session WHERE id = 1")
    abstract fun observePhotoAnalysis(): Flow<PhotoAnalysisSession?>
    @Query("SELECT * FROM photo_analysis_session WHERE id = 1")
    abstract suspend fun photoAnalysisSession(): PhotoAnalysisSession?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setPhotoAnalysisSession(session: PhotoAnalysisSession)

    @Query("SELECT * FROM photo_review_choice ORDER BY updatedAtMs DESC")
    abstract fun observeReviewChoices(): Flow<List<CachedReviewChoice>>
    @Query("SELECT * FROM photo_review_choice ORDER BY updatedAtMs DESC")
    abstract suspend fun allReviewChoices(): List<CachedReviewChoice>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putReviewChoice(choice: CachedReviewChoice)
    @Query("DELETE FROM photo_review_choice WHERE groupId = :groupId")
    abstract suspend fun clearGroupReviewChoices(groupId: String): Int
    @Query("DELETE FROM photo_review_choice")
    abstract suspend fun clearReviewChoices(): Int

    @Query("SELECT * FROM cleanup_history ORDER BY occurredAtMs DESC, id DESC")
    abstract fun observeCleanupHistory(): Flow<List<CachedCleanupHistory>>
    @Query("SELECT * FROM cleanup_history ORDER BY occurredAtMs DESC, id DESC")
    abstract suspend fun allCleanupHistory(): List<CachedCleanupHistory>
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertCleanupHistory(entry: CachedCleanupHistory): Long
    @Query("DELETE FROM cleanup_history WHERE id = :id")
    abstract suspend fun deleteCleanupHistory(id: String): Int
    @Query("DELETE FROM cleanup_history")
    abstract suspend fun clearCleanupHistory(): Int

    @Query("SELECT * FROM media_volume_version")
    abstract fun observeVolumeVersions(): Flow<List<MediaVolumeVersion>>
    @Query("SELECT * FROM media_volume_version")
    abstract suspend fun allVolumeVersions(): List<MediaVolumeVersion>
    @Query("SELECT version FROM media_volume_version WHERE volume = :volume LIMIT 1")
    abstract suspend fun volumeVersion(volume: String): String?
    @Query("DELETE FROM media_volume_version")
    abstract suspend fun deleteVolumeVersions()
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertVolumeVersions(versions: List<MediaVolumeVersion>)

    /** Atomic authoritative snapshot: only changed rows are written, stale permissions are removed. */
    @Transaction
    open suspend fun replaceAccessible(items: List<CachedMedia>, versions: Map<String, String>) {
        val previousVersions = allVolumeVersions().associate { it.volume to it.version }
        val invalidatedVolumes = MediaCachePolicy.invalidatedVolumes(previousVersions, versions)
        val delta = MediaCatalogDiff.between(allMedia(), items)
        if (delta.isEmpty && previousVersions == versions) return

        if (invalidatedVolumes.isNotEmpty()) {
            invalidateVolumeHashes(invalidatedVolumes)
            invalidateVolumePhotoHashes(invalidatedVolumes)
            invalidateVolumeOcrIndex(invalidatedVolumes)
        }
        // A reused URI/ID/volume can retain the same apparent fingerprint: never reuse its proofs.
        delta.invalidatedProofUris.chunked(400).forEach { uris ->
            invalidateHashesByUris(uris)
            invalidatePhotoHashesByUris(uris)
            invalidateOcrByUris(uris)
        }
        delta.removedUris.chunked(400).forEach { uris -> deleteMediaByUris(uris) }
        delta.changed.chunked(400).forEach { rows -> insertMedia(rows) }

        if (!delta.isEmpty || previousVersions != versions) {
            pruneHashes()
            prunePhotoHashes()
            pruneOcrIndex()
        }
        if (previousVersions != versions) {
            deleteVolumeVersions()
            insertVolumeVersions(versions.map { (volume, version) -> MediaVolumeVersion(volume, version) })
        }
    }

    @Query("SELECT * FROM media_hash")
    abstract fun observeHashes(): Flow<List<CachedHash>>
    @Query("SELECT * FROM media_hash")
    abstract suspend fun allHashes(): List<CachedHash>
    @Query("SELECT * FROM media_hash WHERE uri = :uri AND fingerprint = :fingerprint LIMIT 1")
    abstract suspend fun hash(uri: String, fingerprint: String): CachedHash?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putHash(hash: CachedHash)
    @Query("DELETE FROM media_hash")
    abstract suspend fun clearHashes()
    @Query("DELETE FROM media_hash WHERE sha256 IS NULL")
    abstract suspend fun clearFailedHashes()

    @Query("SELECT * FROM protected_media")
    abstract fun observeProtection(): Flow<List<ProtectedMedia>>
    @Query("SELECT * FROM protected_folder")
    abstract fun observeFolders(): Flow<List<ProtectedFolder>>
    @Query("SELECT * FROM protected_media")
    abstract suspend fun allProtection(): List<ProtectedMedia>
    @Query("SELECT * FROM protected_folder")
    abstract suspend fun allFolders(): List<ProtectedFolder>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun protect(item: ProtectedMedia)
    @Query("DELETE FROM protected_media WHERE uri = :uri")
    abstract suspend fun unprotect(uri: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun protectFolder(folder: ProtectedFolder)
    @Query("DELETE FROM protected_folder WHERE path = :path")
    abstract suspend fun unprotectFolder(path: String)

    @Query("SELECT * FROM scan_session WHERE id = 1")
    abstract fun observeScan(): Flow<ScanSession?>
    @Query("SELECT * FROM scan_session WHERE id = 1")
    abstract suspend fun session(): ScanSession?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun setSession(session: ScanSession)
}

@Database(
    entities = [CachedMedia::class, CachedHash::class, ProtectedMedia::class,
        ProtectedFolder::class, ScanSession::class, MediaVolumeVersion::class,
        CachedPhotoHash::class, PhotoAnalysisSession::class, CachedCleanupHistory::class,
        CachedReviewChoice::class, CachedOcrIndex::class, OcrScanSession::class],
    version = 8,
    exportSchema = false,
)
internal abstract class MediaDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    companion object {
        private val migration1To2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS media_volume_version (volume TEXT NOT NULL PRIMARY KEY, version TEXT NOT NULL)")
                db.execSQL("ALTER TABLE media_hash ADD COLUMN volumeVersion TEXT NOT NULL DEFAULT ''")
            }
        }

        private val migration2To3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS photo_perceptual_hash (uri TEXT NOT NULL, fingerprint TEXT NOT NULL, volumeVersion TEXT NOT NULL, phash TEXT, PRIMARY KEY(uri, fingerprint))")
                db.execSQL("CREATE TABLE IF NOT EXISTS photo_analysis_session (id INTEGER NOT NULL PRIMARY KEY, token TEXT NOT NULL, phase TEXT NOT NULL, completed INTEGER NOT NULL, total INTEGER NOT NULL, skipped INTEGER NOT NULL, message TEXT NOT NULL)")
            }
        }

        private val migration3To4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE photo_perceptual_hash ADD COLUMN sharpnessScore REAL")
            }
        }

        private val migration4To5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS cleanup_history " +
                        "(id TEXT NOT NULL PRIMARY KEY, occurredAtMs INTEGER NOT NULL, " +
                        "action TEXT NOT NULL, requestedCount INTEGER NOT NULL, " +
                        "confirmedCount INTEGER NOT NULL, confirmedBytes INTEGER NOT NULL)"
                )
            }
        }

        private val migration5To6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE photo_perceptual_hash ADD COLUMN exposureScore REAL")
            }
        }

        private val migration6To7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS photo_review_choice (" +
                        "groupId TEXT NOT NULL, uri TEXT NOT NULL, " +
                        "fingerprint TEXT NOT NULL, volumeVersion TEXT NOT NULL, " +
                        "decision TEXT NOT NULL, updatedAtMs INTEGER NOT NULL, " +
                        "PRIMARY KEY(groupId, uri))"
                )
            }
        }

        private val migration7To8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS photo_ocr_index (" +
                        "uri TEXT NOT NULL PRIMARY KEY, fingerprint TEXT NOT NULL, " +
                        "volumeVersion TEXT NOT NULL, recognizedText TEXT NOT NULL, " +
                        "status TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS photo_ocr_session (" +
                        "id INTEGER NOT NULL PRIMARY KEY, token TEXT NOT NULL, " +
                        "phase TEXT NOT NULL, completed INTEGER NOT NULL, " +
                        "total INTEGER NOT NULL, skipped INTEGER NOT NULL, " +
                        "message TEXT NOT NULL)"
                )
            }
        }

        @Volatile private var instance: MediaDatabase? = null
        fun get(context: Context): MediaDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext,
                MediaDatabase::class.java, "gallipick-local.db").addMigrations(migration1To2, migration2To3, migration3To4, migration4To5, migration5To6, migration6To7, migration7To8).build().also { instance = it }
        }
    }
}
