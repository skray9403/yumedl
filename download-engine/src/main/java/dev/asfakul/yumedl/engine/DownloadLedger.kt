package dev.asfakul.yumedl.engine

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

enum class JobState { QUEUED, RUNNING, PAUSED, MUXING, NEEDS_VERIFICATION, COMPLETED, FAILED }

data class DownloadJobRecord(
    val jobId: String,
    val title: String,
    val sourceLabel: String,
    val targetUri: String,
    val profileId: String?,
    val validator: String?,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val state: JobState,
    val outputFilename: String,
)

class DownloadLedger(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE download_jobs (
                job_id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                source_label TEXT NOT NULL,
                target_uri TEXT NOT NULL,
                profile_id TEXT,
                validator TEXT,
                total_bytes INTEGER NOT NULL DEFAULT 0,
                downloaded_bytes INTEGER NOT NULL DEFAULT 0,
                state TEXT NOT NULL,
                output_filename TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE download_tracks (
                track_id TEXT PRIMARY KEY,
                job_id TEXT NOT NULL,
                track_type TEXT NOT NULL,
                track_uri TEXT NOT NULL,
                codec TEXT,
                part_path TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE download_chunks (
                job_id TEXT NOT NULL,
                chunk_index INTEGER NOT NULL,
                start_byte INTEGER NOT NULL,
                end_byte INTEGER NOT NULL,
                done INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (job_id, chunk_index)
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun upsertJob(job: DownloadJobRecord) {
        val values = ContentValues().apply {
            put("job_id", job.jobId)
            put("title", job.title)
            put("source_label", job.sourceLabel)
            put("target_uri", job.targetUri)
            put("profile_id", job.profileId)
            put("validator", job.validator)
            put("total_bytes", job.totalBytes)
            put("downloaded_bytes", job.downloadedBytes)
            put("state", job.state.name)
            put("output_filename", job.outputFilename)
            put("updated_at_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("download_jobs", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun markChunkDone(jobId: String, chunkIndex: Int, deltaBytes: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE download_chunks SET done = 1 WHERE job_id = ? AND chunk_index = ?", arrayOf(jobId, chunkIndex))
            db.execSQL(
                "UPDATE download_jobs SET downloaded_bytes = downloaded_bytes + ?, updated_at_ms = ? WHERE job_id = ?",
                arrayOf(deltaBytes, System.currentTimeMillis(), jobId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        const val DB_NAME = "yumedl_ledger.db"
        const val DB_VERSION = 1
    }
}
