package com.valoser.futacha.shared.ai

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.serialization.json.Json

/** One analysis result (Phase 14 stage 4, 11-S10). [value] is the result's JSON. */
@Entity(tableName = "analysis_result", indices = [Index("createdAt")])
internal data class AiAnalysisResultEntity(
    @PrimaryKey val key: String,
    val createdAt: Long,
    val value: String,
)

@Dao
internal abstract class AiAnalysisResultDao {
    @Query("SELECT * FROM analysis_result WHERE `key` = :key")
    abstract suspend fun get(key: String): AiAnalysisResultEntity?

    @Upsert
    abstract suspend fun upsert(entity: AiAnalysisResultEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertIfAbsent(entities: List<AiAnalysisResultEntity>)

    @Query("DELETE FROM analysis_result WHERE `key` = :key")
    abstract suspend fun delete(key: String)

    /** Keeps the newest [maxEntries] rows (the oldest by createdAt go, as the JSON cache dropped its first). */
    @Query(
        "DELETE FROM analysis_result WHERE `key` NOT IN " +
            "(SELECT `key` FROM analysis_result ORDER BY createdAt DESC, rowid DESC LIMIT :maxEntries)"
    )
    abstract suspend fun trim(maxEntries: Int)

    @Transaction
    open suspend fun put(entity: AiAnalysisResultEntity, maxEntries: Int) {
        upsert(entity)
        trim(maxEntries)
    }
}

/** A cache, not user data: it lives in cacheDir (the system may clear it) and starts empty when it cannot be read. */
@Database(entities = [AiAnalysisResultEntity::class], version = 1, exportSchema = true)
internal abstract class AiAnalysisCacheDatabase : RoomDatabase() {
    abstract fun results(): AiAnalysisResultDao

    companion object {
        const val FILE_NAME = "openai-analysis-v2.db"
    }
}

/** [AiAnalysisCacheBackend] over the table. */
internal class RoomAiAnalysisCacheBackend(private val dao: AiAnalysisResultDao) : AiAnalysisCacheBackend {
    override suspend fun get(key: String): AiCachedResult? = dao.get(key)?.let {
        runCatching { AiCachedResult(it.createdAt, Json.parseToJsonElement(it.value)) }.getOrNull()
    }

    override suspend fun put(key: String, entry: AiCachedResult, maxEntries: Int) =
        dao.put(entry.toEntity(key), maxEntries)

    override suspend fun remove(key: String) = dao.delete(key)

    override suspend fun importIfAbsent(entries: Map<String, AiCachedResult>) =
        dao.insertIfAbsent(entries.map { (key, value) -> value.toEntity(key) })

    private fun AiCachedResult.toEntity(key: String) = AiAnalysisResultEntity(key, createdAt, value.toString())
}
