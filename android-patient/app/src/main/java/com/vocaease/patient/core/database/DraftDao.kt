package com.vocaease.patient.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

internal data class DraftHistoryRow(
    val sessionId: String,
    val draftId: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val createdAt: Long,
    val expiresAt: Long,
    val state: DraftState,
    val stage: UploadPipelineStage?,
)

@Dao
internal interface DraftDao {
    // 一次读取本机草稿和待上传任务。草稿必须与同账号、同歌曲、同会话的准备记录匹配。
    @Query(
        """
        SELECT d.session_id AS sessionId, d.draft_id AS draftId,
               p.song_title AS title, p.song_artist AS artist,
               d.duration_ms AS durationMs, d.created_at AS createdAt, d.expires_at AS expiresAt,
               d.state AS state, u.pipeline_stage AS stage
        FROM drafts d
        JOIN preparation_drafts p ON p.account_scope = d.account_scope AND p.draft_id = d.draft_id
             AND p.server_session_id = d.session_id AND p.creation_key = d.creation_key AND p.song_id = d.song_id
        LEFT JOIN upload_jobs u ON u.account_scope = d.account_scope AND u.draft_id = d.draft_id
        WHERE d.account_scope = :accountScope
          AND (u.draft_id IS NOT NULL OR d.state IN ('REVIEW_READY', 'INTERRUPTED'))
        ORDER BY d.created_at DESC, d.draft_id
        """,
    )
    suspend fun history(accountScope: String): List<DraftHistoryRow>

    @Query("UPDATE drafts SET playback_metadata_path=:path, playback_metadata_version=1 WHERE account_scope=:scope AND draft_id=:id AND state='RECORDING'")
    suspend fun updatePlaybackMetadata(scope:String,id:String,path:String):Int

    @Query("UPDATE drafts SET playback_metadata_path=NULL, playback_metadata_version=0 WHERE account_scope=:scope AND draft_id=:id")
    suspend fun clearPlaybackMetadata(scope:String,id:String):Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(draft: DraftEntity)

    @Query("SELECT * FROM drafts WHERE account_scope = :accountScope AND draft_id = :draftId")
    suspend fun find(accountScope: String, draftId: String): DraftEntity?

    @Query("SELECT * FROM drafts WHERE account_scope = :accountScope AND draft_id = :draftId")
    fun observe(accountScope: String, draftId: String): Flow<DraftEntity?>

    @Query("SELECT * FROM drafts WHERE account_scope = :accountScope ORDER BY created_at DESC")
    fun observeAll(accountScope: String): Flow<List<DraftEntity>>

    @Query(
        """
        UPDATE drafts
        SET state = :state,
            duration_ms = :durationMs,
            interruption_reason = :interruptionReason
        WHERE account_scope = :accountScope AND draft_id = :draftId
        """,
    )
    suspend fun updateState(
        accountScope: String,
        draftId: String,
        state: DraftState,
        durationMs: Long,
        interruptionReason: String?,
    ): Int

    @Query(
        """
        UPDATE drafts
        SET state = :toState, duration_ms = :durationMs, interruption_reason = :interruptionReason
        WHERE account_scope = :accountScope AND draft_id = :draftId AND state = :fromState
        """,
    )
    suspend fun transitionState(
        accountScope: String,
        draftId: String,
        fromState: DraftState,
        toState: DraftState,
        durationMs: Long,
        interruptionReason: String?,
    ): Int

    @Query("DELETE FROM drafts WHERE account_scope = :accountScope AND draft_id = :draftId")
    suspend fun delete(accountScope: String, draftId: String): Int

    @Query("DELETE FROM drafts WHERE account_scope = :accountScope AND expires_at <= :nowEpochMilliseconds")
    suspend fun deleteExpired(accountScope: String, nowEpochMilliseconds: Long): Int

    @Query(
        """
        SELECT * FROM drafts AS draft
        WHERE draft.account_scope = :accountScope
          AND draft.expires_at <= :nowEpochMilliseconds
          AND draft.state IN ('RECORDING', 'REVIEW_READY', 'INTERRUPTED')
          AND NOT EXISTS (
              SELECT 1 FROM upload_jobs AS job
              WHERE job.account_scope = draft.account_scope AND job.draft_id = draft.draft_id
          )
        ORDER BY draft.expires_at, draft.draft_id
        """,
    )
    suspend fun findExpiredLocal(
        accountScope: String,
        nowEpochMilliseconds: Long,
    ): List<DraftEntity>

    @Query("SELECT COUNT(*) FROM drafts WHERE account_scope = :accountScope")
    suspend fun count(accountScope: String): Int

    @Query("DELETE FROM drafts WHERE account_scope = :accountScope")
    suspend fun deleteAll(accountScope: String): Int

    @Query("SELECT draft_id FROM drafts WHERE account_scope = :accountScope ORDER BY draft_id")
    suspend fun findAllIds(accountScope: String): List<String>
}

@Dao
internal interface MediaDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(media: MediaEntity)

    @Query(
        """
        SELECT * FROM media
        WHERE account_scope = :accountScope AND draft_id = :draftId AND type = :type
        """,
    )
    suspend fun find(accountScope: String, draftId: String, type: MediaType): MediaEntity?

    @Query("SELECT * FROM media WHERE account_scope = :accountScope AND draft_id = :draftId ORDER BY type")
    suspend fun findAll(accountScope: String, draftId: String): List<MediaEntity>

    @Query("SELECT * FROM media WHERE account_scope = :accountScope AND draft_id = :draftId ORDER BY type")
    fun observeForDraft(accountScope: String, draftId: String): Flow<List<MediaEntity>>

    @Query(
        """
        UPDATE media SET validation_state = :validationState
        WHERE account_scope = :accountScope AND draft_id = :draftId AND type = :type
        """,
    )
    suspend fun updateValidation(
        accountScope: String,
        draftId: String,
        type: MediaType,
        validationState: MediaValidationState,
    ): Int

    @Query(
        "UPDATE media SET validation_state = :validationState " +
            "WHERE account_scope = :accountScope AND draft_id = :draftId",
    )
    suspend fun updateAllValidation(
        accountScope: String,
        draftId: String,
        validationState: MediaValidationState,
    ): Int

    @Query("DELETE FROM media WHERE account_scope = :accountScope AND draft_id = :draftId AND type = :type")
    suspend fun delete(accountScope: String, draftId: String, type: MediaType): Int

    @Query("DELETE FROM media WHERE account_scope = :accountScope AND draft_id = :draftId")
    suspend fun deleteAll(accountScope: String, draftId: String): Int

    @Query("DELETE FROM media WHERE account_scope = :accountScope")
    suspend fun deleteAllForAccount(accountScope: String): Int
}
