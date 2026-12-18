package com.vocaease.patient.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vocaease.patient.core.security.ChunkedAesGcmFileStore
import com.vocaease.patient.core.security.StoreIoStep
import java.io.File
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AuthenticatedDraftStorageTest {
    private lateinit var database: VocaEaseDatabase
    private lateinit var root: File
    private lateinit var sessions: MutableAuthenticatedAccountSession
    private lateinit var provider: AccountScopedDraftStorageProvider
    private lateinit var fileStore: ChunkedAesGcmFileStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = VocaEaseDatabase.inMemory(context, allowMainThreadQueries = true)
        root = File(context.filesDir, "facade-${System.nanoTime()}")
        sessions = MutableAuthenticatedAccountSession()
        fileStore = ChunkedAesGcmFileStore(context, root)
        provider = AccountScopedDraftStorageProvider(database, fileStore, sessions)
    }

    @After
    fun tearDown() {
        database.close()
        runCatching { fileStore.destroyAccountEncryption(PATIENT_A_UUID) }
        runCatching { fileStore.destroyAccountEncryption(PATIENT_B_UUID) }
        root.deleteRecursively()
    }

    @Test
    fun facadeNeverAcceptsScopeAndOldLeaseFailsImmediatelyAfterLogoutOrSwitch() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val accountA = provider.current()
        insertDraft(accountA, "shared")

        sessions.clear()
        assertThrows(StaleAccountScopeException::class.java) {
            runBlocking { accountA.findDraft("shared") }
        }

        sessions.authenticate(PATIENT_B_UUID)
        val accountB = provider.current()
        assertEquals(null, accountB.findDraft("shared"))
        assertThrows(StaleAccountScopeException::class.java) {
            runBlocking { accountA.deleteDraft("shared") }
        }
        Unit
    }

    @Test
    fun mediaAndJobInsertionValidateParentInsideBoundAccountTransaction() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "d")

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                storage.insertMedia("missing", MediaType.AUDIO, "media/v1/${"a".repeat(32)}.vef", "audio/mp4", 1, "0".repeat(64), MediaValidationState.VALID)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { storage.insertUploadJob("missing", "ag", "vg", "submit") }
        }
        assertTrue(AccountScopedDraftStorage::class.java.methods.none { method -> method.parameters.any { it.name == "accountScope" } })
        Unit
    }

    @Test
    fun wrappedMasterIsRetainedWhileDraftExistsAndDestroyedOnlyAfterExplicitEmptyCheck() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        storage.encryptMedia(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3)
        insertDraft(storage, "d")

        assertEquals(false, storage.destroyEncryptionMaterialIfNoDrafts())
        assertEquals(1, storage.deleteDraft("d"))
        assertEquals(true, storage.destroyEncryptionMaterialIfNoDrafts())
        Unit
    }

    @Test
    fun inFlightFindEncryptAndCheckpointLinearizeBeforeLogoutAndAccountSwitch() = runBlocking {
        val linearSession = BlockingAuthenticatedAccountSession()
        val linearProvider = AccountScopedDraftStorageProvider(database, fileStore, linearSession)
        linearSession.authenticate(PATIENT_A_UUID)
        var storage = linearProvider.current()
        insertDraft(storage, "linear")
        storage.insertUploadJob("linear", "grant:linear:audio", "grant:linear:video", "submit:linear")

        suspend fun runWhileSwitchWaits(operation: suspend (AccountScopedDraftStorage) -> Unit) = coroutineScope {
            val oldStorage = storage
            val gate = linearSession.armNextOperation()
            val operationResult = async(Dispatchers.IO) { operation(oldStorage) }
            gate.entered.await()
            val switch = async(Dispatchers.Default) {
                linearSession.clear()
                linearSession.authenticate(PATIENT_B_UUID)
            }
            delay(100)
            assertFalse("账户切换不能越过已进入的存储操作", switch.isCompleted)
            gate.release.complete(Unit)
            operationResult.await()
            switch.await()
            assertThrows(StaleAccountScopeException::class.java) {
                runBlocking { oldStorage.findDraft("linear") }
            }
        }

        runWhileSwitchWaits { assertEquals("linear", it.findDraft("linear")?.draftId) }
        linearSession.authenticate(PATIENT_A_UUID)
        storage = linearProvider.current()
        lateinit var encrypted: EncryptedMediaAsset
        runWhileSwitchWaits { encrypted = it.encryptMedia(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3) }
        assertTrue(fileStore.encryptedMediaExists(PATIENT_A_UUID, encrypted.relativePath))
        assertFalse(fileStore.encryptedMediaExists(PATIENT_B_UUID, encrypted.relativePath))

        linearSession.authenticate(PATIENT_A_UUID)
        storage = linearProvider.current()
        val version = requireNotNull(storage.findUploadJob("linear")).operationVersion
        runWhileSwitchWaits {
            assertEquals(1, it.checkpointUpload("linear", version, pendingCheckpoint()))
        }
        Unit
    }

    @Test
    fun samePatientUuidReloginIssuesNewIncarnationAndInvalidatesOldFacade() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val old = provider.current()
        insertDraft(old, "same-patient")

        sessions.clear()
        sessions.authenticate(PATIENT_A_UUID)

        assertEquals("same-patient", provider.current().findDraft("same-patient")?.draftId)
        assertThrows(StaleAccountScopeException::class.java) {
            runBlocking { old.findDraft("same-patient") }
        }
        Unit
    }

    @Test
    fun 双媒体密文验证与Room发布保持原子且失败回滚新密文() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "recording-success")
        val successVideo = plainFile("success-video", 257)
        val successAudio = plainFile("success-audio", 129)

        storage.publishRecordingMedia("recording-success", successVideo, successAudio, 2_000)

        assertEquals(DraftState.REVIEW_READY, storage.findDraft("recording-success")?.state)
        val successMedia = database.mediaDao().observeForDraft(PATIENT_A_UUID, "recording-success").first()
        assertEquals(setOf(MediaType.AUDIO, MediaType.VIDEO), successMedia.map { it.type }.toSet())
        assertTrue(successMedia.all { it.validationState == MediaValidationState.VALID })
        assertEquals(successVideo.sha256(), successMedia.single { it.type == MediaType.VIDEO }.sha256)

        insertDraft(storage, "recording-failure")
        val existing = storage.encryptMedia(ByteArrayInputStream(byteArrayOf(9, 8, 7)), 3)
        storage.insertMedia(
            "recording-failure", MediaType.AUDIO, existing.relativePath, "audio/mp4", 3,
            byteArrayOf(9, 8, 7).sha256(), MediaValidationState.VALID,
        )
        val before = root.walkTopDown().count { it.extension == "vef" }
        assertThrows(android.database.sqlite.SQLiteConstraintException::class.java) {
            runBlocking {
                storage.publishRecordingMedia(
                    "recording-failure",
                    plainFile("failed-video", 311),
                    plainFile("failed-audio", 211),
                    1_000,
                )
            }
        }

        assertEquals(DraftState.RECORDING, storage.findDraft("recording-failure")?.state)
        assertEquals(before, root.walkTopDown().count { it.extension == "vef" })
        assertEquals(
            listOf(MediaType.AUDIO),
            database.mediaDao().observeForDraft(PATIENT_A_UUID, "recording-failure").first().map { it.type },
        )
        Unit
    }

    @Test
    fun 换号与同UUID新incarnation后迟到Finalize都不能发布() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val old = provider.current()
        insertDraft(old, "late-finalize")
        val video = plainFile("late-video", 64)
        val audio = plainFile("late-audio", 64)

        sessions.authenticate(PATIENT_B_UUID)
        assertThrows(StaleAccountScopeException::class.java) {
            runBlocking { old.publishRecordingMedia("late-finalize", video, audio, 1_000) }
        }
        sessions.authenticate(PATIENT_A_UUID)
        assertThrows(StaleAccountScopeException::class.java) {
            runBlocking { old.publishRecordingMedia("late-finalize", video, audio, 1_000) }
        }
        assertEquals(DraftState.RECORDING, provider.current().findDraft("late-finalize")?.state)
        Unit
    }

    @Test
    fun 取消与发布竞态时ReviewReady会原子回滚为失败并删除双密文() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "cancel-after-publish")
        storage.publishRecordingMedia(
            "cancel-after-publish",
            plainFile("cancel-video", 257),
            plainFile("cancel-audio", 129),
            2_000,
        )
        val before = root.walkTopDown().count { it.extension == "vef" }

        storage.markRecordingInterrupted("cancel-after-publish", 1_000, "录制已取消")

        assertEquals(DraftState.INTERRUPTED, storage.findDraft("cancel-after-publish")?.state)
        assertTrue(database.mediaDao().observeForDraft(PATIENT_A_UUID, "cancel-after-publish").first().isEmpty())
        assertEquals(before - 2, root.walkTopDown().count { it.extension == "vef" })
        Unit
    }

    @Test
    fun 回看加载要求当前账户恰好一份有效可读的音视频() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "review")
        storage.publishRecordingMedia("review", plainFile("review-video", 257), plainFile("review-audio", 129), 2_000)

        val snapshot = storage.loadReviewDraft("review")

        assertEquals(DraftState.REVIEW_READY, snapshot.state)
        assertEquals(setOf(MediaType.VIDEO, MediaType.AUDIO), snapshot.media.map { it.type }.toSet())
        assertTrue(snapshot.media.all { it.validationState == MediaValidationState.VALID && it.readableLength == it.sizeBytes })

        database.mediaDao().delete(PATIENT_A_UUID, "review", MediaType.AUDIO)
        assertThrows(ReviewMediaInvalidException::class.java) {
            runBlocking { storage.loadReviewDraft("review") }
        }
        Unit
    }

    @Test
    fun 确认提交原子转换并创建稳定幂等上传入口() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "enqueue")
        storage.publishRecordingMedia("enqueue", plainFile("enqueue-video", 257), plainFile("enqueue-audio", 129), 2_000)

        assertTrue(storage.enqueueReviewDraft("enqueue"))
        assertFalse(storage.enqueueReviewDraft("enqueue"))

        assertEquals(DraftState.READY_TO_UPLOAD, storage.findDraft("enqueue")?.state)
        val job = database.uploadDao().find(PATIENT_A_UUID, "enqueue")
        assertEquals("grant:enqueue:audio", job?.audioGrantKey)
        assertEquals("grant:enqueue:video", job?.videoGrantKey)
        assertEquals("submit:enqueue", job?.submitKey)
        Unit
    }

    @Test
    fun 上传解密副本必须同时匹配持久size和content摘要() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "upload-content-binding")
        storage.publishRecordingMedia(
            "upload-content-binding",
            plainFile("upload-content-video", 257),
            plainFile("upload-content-audio", 129),
            2_000,
        )
        assertTrue(storage.enqueueReviewDraft("upload-content-binding"))
        database.openHelper.writableDatabase.execSQL(
            "UPDATE media SET sha256=? WHERE account_scope=? AND draft_id=? AND type='AUDIO'",
            arrayOf("0".repeat(64), PATIENT_A_UUID, "upload-content-binding"),
        )
        val destination = plainFile("upload-content-destination", 1)

        assertThrows(ReviewMediaInvalidException::class.java) {
            runBlocking { storage.copyUploadMediaTo("upload-content-binding", MediaType.AUDIO, destination) }
        }
        assertFalse(destination.exists())
        Unit
    }

    @Test
    fun 删除intent在每个checkpoint前后崩溃都自动收敛且不撤销其他草稿reader() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "keep")
        storage.publishRecordingMedia("keep", plainFile("keep-video", 257), plainFile("keep-audio", 129), 2_000)
        val keepMedia = database.mediaDao().findAll(PATIENT_A_UUID, "keep").first()
        val keepReader = storage.encryptedMediaDataSource(keepMedia.encryptedRelativePath).also {
            it.open(androidx.media3.datasource.DataSpec(android.net.Uri.parse("vocaease://review/keep")))
        }
        val boundaries = UploadLocalActionStage.entries.flatMap { stage -> listOf(stage to true, stage to false) }
            .filter { (stage, _) -> stage != UploadLocalActionStage.INTENT_WRITTEN }
        boundaries.forEachIndexed { index, target ->
            val id = "delete-crash-$index"
            insertDraft(storage, id)
            storage.publishRecordingMedia(id, plainFile("$id-video", 257), plainFile("$id-audio", 129), 2_000)
            assertTrue(storage.enqueueReviewDraft(id))
            storage.requestQueuedUploadDelete(id)
            assertThrows(SimulatedLocalActionCrash::class.java) {
                runBlocking {
                    storage.resumeUploadLocalAction(id) { stage, before ->
                        if (stage == target.first && before == target.second) throw SimulatedLocalActionCrash()
                    }
                }
            }
            storage.resumeUploadLocalAction(id)
            assertEquals(null, storage.findDraft(id))
            assertEquals(null, database.uploadDao().find(PATIENT_A_UUID, id))
            assertTrue(database.mediaDao().findAll(PATIENT_A_UUID, id).isEmpty())
            assertEquals(null, database.uploadLocalActionDao().find(PATIENT_A_UUID, id))
        }
        assertEquals(1, keepReader.read(ByteArray(1), 0, 1))
        keepReader.close()
        Unit
    }

    @Test
    fun ANALYZING清理在每个checkpoint前后崩溃都从intent恢复且不再要求VALID媒体() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        val stages = listOf(
            UploadLocalActionStage.MEDIA_INVALIDATED,
            UploadLocalActionStage.AUDIO_DELETED,
            UploadLocalActionStage.VIDEO_DELETED,
            UploadLocalActionStage.MEDIA_ROWS_DELETED,
            UploadLocalActionStage.DRAFT_FINALIZED,
        )
        stages.flatMap { stage -> listOf(stage to true, stage to false) }.forEachIndexed { index, target ->
            val id = "cleanup-crash-$index"
            insertDraft(storage, id)
            storage.publishRecordingMedia(id, plainFile("$id-video", 257), plainFile("$id-audio", 129), 2_000)
            assertTrue(storage.enqueueReviewDraft(id))
            advanceJobToAnalyzing(id)
            storage.requestSubmittedUploadCleanup(id)
            assertThrows(SimulatedLocalActionCrash::class.java) {
                runBlocking {
                    storage.resumeUploadLocalAction(id) { stage, before ->
                        if (stage == target.first && before == target.second) throw SimulatedLocalActionCrash()
                    }
                }
            }
            storage.resumeUploadLocalAction(id)
            assertEquals(DraftState.SUBMITTED, storage.findDraft(id)?.state)
            assertEquals(UploadPipelineStage.ANALYZING, database.uploadDao().find(PATIENT_A_UUID, id)?.pipelineStage)
            assertTrue(database.mediaDao().findAll(PATIENT_A_UUID, id).isEmpty())
            assertEquals(null, database.uploadLocalActionDao().find(PATIENT_A_UUID, id))
        }
        Unit
    }

    @Test
    fun 公开清理入口不会重复获取账户锁且已提交任务不能走排队删除() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "cleanup-entry")
        storage.publishRecordingMedia(
            "cleanup-entry",
            plainFile("cleanup-entry-video", 257),
            plainFile("cleanup-entry-audio", 129),
            2_000,
        )
        assertTrue(storage.enqueueReviewDraft("cleanup-entry"))
        advanceJobToAnalyzing("cleanup-entry")

        kotlinx.coroutines.withTimeout(2_000) {
            storage.deleteSubmittedUploadMedia("cleanup-entry")
        }
        assertEquals(DraftState.SUBMITTED, storage.findDraft("cleanup-entry")?.state)
        assertTrue(database.mediaDao().findAll(PATIENT_A_UUID, "cleanup-entry").isEmpty())

        insertDraft(storage, "submitted-delete")
        storage.publishRecordingMedia(
            "submitted-delete",
            plainFile("submitted-delete-video", 257),
            plainFile("submitted-delete-audio", 129),
            2_000,
        )
        assertTrue(storage.enqueueReviewDraft("submitted-delete"))
        advanceJobToAnalyzing("submitted-delete")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { storage.requestQueuedUploadDelete("submitted-delete") }
        }
        assertEquals(DraftState.READY_TO_UPLOAD, storage.findDraft("submitted-delete")?.state)
        assertEquals(null, database.uploadLocalActionDao().find(PATIENT_A_UUID, "submitted-delete"))
        assertEquals(2, database.mediaDao().findAll(PATIENT_A_UUID, "submitted-delete").size)
        Unit
    }

    @Test
    fun cleanupIntent落盘后迟到worker检查点不能推进任务() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "late-worker-cleanup")
        storage.publishRecordingMedia(
            "late-worker-cleanup",
            plainFile("late-worker-video", 257),
            plainFile("late-worker-audio", 129),
            2_000,
        )
        assertTrue(storage.enqueueReviewDraft("late-worker-cleanup"))
        advanceJobToAnalyzing("late-worker-cleanup")
        storage.requestSubmittedUploadCleanup("late-worker-cleanup")
        val late = requireNotNull(database.uploadDao().find(PATIENT_A_UUID, "late-worker-cleanup"))

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { storage.checkpointUpload("late-worker-cleanup", late.operationVersion, late.toCheckpoint()) }
        }
        assertEquals(
            UploadLocalActionStage.INTENT_WRITTEN,
            database.uploadLocalActionDao().find(PATIENT_A_UUID, "late-worker-cleanup")?.stage,
        )
        assertEquals(UploadPipelineStage.ANALYZING, storage.findUploadJob("late-worker-cleanup")?.pipelineStage)
        Unit
    }

    @Test
    fun 准备重唱保留旧稿媒体与会话直至用户决定删除() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "rerecord")
        storage.publishRecordingMedia("rerecord", plainFile("rerecord-video", 257), plainFile("rerecord-audio", 129), 2_000)
        val old = database.mediaDao().observeForDraft(PATIENT_A_UUID, "rerecord").first()
        val before = storage.findDraft("rerecord")!!

        val reset = storage.prepareRerecord("rerecord")

        assertEquals(before.sessionId, reset.sessionId)
        assertEquals(before.creationKey, reset.creationKey)
        assertEquals(DraftState.REVIEW_READY, storage.findDraft("rerecord")?.state)
        assertEquals(old, database.mediaDao().observeForDraft(PATIENT_A_UUID, "rerecord").first())
        assertEquals(2, storage.loadReviewDraft("rerecord").media.size)
        storage.deleteReviewDraft("rerecord")
        assertTrue(database.mediaDao().observeForDraft(PATIENT_A_UUID, "rerecord").first().isEmpty())
        old.forEach { media ->
            assertThrows(com.vocaease.patient.core.security.EncryptedMediaException::class.java) {
                fileStore.open(PATIENT_A_UUID, media.encryptedRelativePath)
            }
        }
        Unit
    }

    @Test
    fun 删除A只撤销A的双媒体reader而B继续可读() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "reader-a")
        insertDraft(storage, "reader-b")
        storage.publishRecordingMedia(
            "reader-a", plainFile("reader-a-video", 257), plainFile("reader-a-audio", 129), 2_000,
        )
        storage.publishRecordingMedia(
            "reader-b", plainFile("reader-b-video", 257), plainFile("reader-b-audio", 129), 2_000,
        )
        val mediaA = database.mediaDao().findAll(PATIENT_A_UUID, "reader-a")
        val mediaB = database.mediaDao().findAll(PATIENT_A_UUID, "reader-b")
        val readersA = mediaA.map { media ->
            storage.encryptedMediaDataSource(media.encryptedRelativePath).also { source ->
                source.open(androidx.media3.datasource.DataSpec(android.net.Uri.parse("vocaease://review/a/${media.type}")))
            }
        }
        val readersB = mediaB.map { media ->
            storage.encryptedMediaDataSource(media.encryptedRelativePath).also { source ->
                source.open(androidx.media3.datasource.DataSpec(android.net.Uri.parse("vocaease://review/b/${media.type}")))
            }
        }

        storage.deleteReviewDraft("reader-a")

        readersA.forEach { source ->
            assertThrows(Exception::class.java) { source.read(ByteArray(1), 0, 1) }
            source.close()
        }
        readersB.forEach { source ->
            assertEquals(1, source.read(ByteArray(1), 0, 1))
            source.close()
        }
        assertTrue(mediaB.all { fileStore.encryptedMediaExists(PATIENT_A_UUID, it.encryptedRelativePath) })
        Unit
    }

    @Test
    fun 完整准备交接后的正常与中断草稿都可安全重录且非法SQL转换仍被拒绝() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()

        suspend fun exercise(draftId: String, songId: String, interrupted: Boolean, acknowledge: Boolean = true) {
            val creationKey = "session-create:${storage.accountScopeHash}:$draftId"
            val sessionId = "session-$draftId"
            storage.insertPreparationDraft(
                PreparationDraftSnapshot(
                    accountScopeHash = storage.accountScopeHash,
                    draftId = draftId,
                    songId = songId,
                    songTitle = "练习歌曲",
                    songArtist = "本地歌手",
                    songDurationSeconds = 120,
                    serverSessionId = null,
                    creationKey = creationKey,
                    status = PreparationDraftStatus.PENDING,
                    activeSongId = songId,
                    createdAt = 0,
                    expiresAt = DraftEntity.MAX_RETENTION_MILLIS,
                ),
            )
            storage.bindPreparationSession(
                draftId, PATIENT_A_UUID, sessionId, songId, "练习歌曲", "本地歌手", 120,
            )
            storage.markPreparationHandoffPending(draftId, sessionId) {}
            if (acknowledge) assertTrue(storage.acknowledgePreparationHandoff(draftId))
            val video = plainFile("$draftId-video", 257)
            val audio = plainFile("$draftId-audio", 129)
            if (interrupted) {
                storage.publishInterruptedRecordingMedia(
                    draftId, video, audio, 2_000, "录制被系统中断",
                )
            } else {
                storage.publishRecordingMedia(draftId, video, audio, 2_000)
            }
            val before = requireNotNull(storage.findDraft(draftId))
            val oldMedia = database.mediaDao().findAll(PATIENT_A_UUID, draftId)
            val oldReaders = oldMedia.associateWith { media ->
                storage.encryptedMediaDataSource(media.encryptedRelativePath).also { source ->
                    source.open(androidx.media3.datasource.DataSpec(android.net.Uri.parse("vocaease://review/$draftId/${media.type}")))
                }
            }

            val history = storage.loadPendingHistoryRecords().single { it.draftId == draftId }
            assertEquals(2, history.durationSeconds)
            assertEquals(before.expiresAt, history.expiresAtEpochMillis)
            assertEquals(if (interrupted) "INTERRUPTED" else "LOCAL_DRAFT", history.status.name)
            assertEquals(null, storage.findActivePreparationDraft(songId))
            assertEquals(before, storage.prepareRerecord(draftId))
            val preparation = requireNotNull(storage.findPreparationDraft(draftId))
            assertEquals(PreparationDraftStatus.HANDED_OFF, preparation.status)
            assertEquals(null, preparation.activeSongId)
            val next = storage.findOrCreatePreparationDraft(
                preparation.copy(
                    draftId = "$draftId-next", creationKey = "$creationKey-next", serverSessionId = null,
                    status = PreparationDraftStatus.PENDING, activeSongId = songId,
                ),
            )
            assertEquals("$draftId-next", next.draftId)
            assertEquals(before, storage.findDraft(draftId))
            assertEquals(2, storage.loadReviewDraft(draftId).media.size)
            oldReaders.forEach { (media, source) ->
                assertEquals(1, source.read(ByteArray(1), 0, 1))
                source.close()
                assertTrue(fileStore.encryptedMediaExists(PATIENT_A_UUID, media.encryptedRelativePath))
            }
            if (!interrupted) {
                assertTrue(storage.enqueueReviewDraft(draftId))
                val pending = storage.loadPendingHistoryRecords().single { it.draftId == draftId }
                assertEquals(2, pending.durationSeconds)
                assertEquals(null, pending.expiresAtEpochMillis)
            }
        }

        exercise("chain-review", "song-review", interrupted = false)
        exercise("chain-interrupted", "song-interrupted", interrupted = true)
        exercise("early", "early-song", interrupted = true, acknowledge = false)

        assertThrows(android.database.sqlite.SQLiteConstraintException::class.java) {
            database.openHelper.writableDatabase.execSQL(
                "UPDATE preparation_drafts SET status='PENDING', server_session_id=NULL " +
                    "WHERE account_scope=? AND draft_id='chain-review'",
                arrayOf(PATIENT_A_UUID),
            )
        }
        Unit
    }

    @Test
    fun 删除草稿的第二个密文失败时全部reader先撤销且可幂等重试() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        var deletes = 0
        val injectedStore = ChunkedAesGcmFileStore(
            context = ApplicationProvider.getApplicationContext(),
            rootDirectory = File(contextFiles(), "delete-failure-${System.nanoTime()}"),
            failureInjector = { step ->
                if (step == StoreIoStep.DELETE_MEDIA && ++deletes == 2) error("injected delete")
            },
        )
        val injectedProvider = AccountScopedDraftStorageProvider(database, injectedStore, sessions)
        val storage = injectedProvider.current()
        insertDraft(storage, "delete-failure")
        storage.publishRecordingMedia(
            "delete-failure", plainFile("delete-video", 257), plainFile("delete-audio", 129), 2_000,
        )
        val old = database.mediaDao().findAll(PATIENT_A_UUID, "delete-failure")
        val oldSource = storage.encryptedMediaDataSource(old.first().encryptedRelativePath)
        oldSource.open(androidx.media3.datasource.DataSpec(android.net.Uri.parse("vocaease://review/old")))

        assertThrows(Exception::class.java) { runBlocking { storage.deleteReviewDraft("delete-failure") } }

        assertTrue(database.mediaDao().findAll(PATIENT_A_UUID, "delete-failure").all {
            it.validationState == MediaValidationState.INVALID
        })
        assertThrows(Exception::class.java) { oldSource.read(ByteArray(1), 0, 1) }
        oldSource.close()
        assertEquals(DraftState.REVIEW_READY, storage.findDraft("delete-failure")?.state)

        storage.deleteReviewDraft("delete-failure")
        assertEquals(null, storage.findDraft("delete-failure"))
        assertTrue(database.mediaDao().findAll(PATIENT_A_UUID, "delete-failure").isEmpty())
        Unit
    }

    @Test
    fun 删除草稿Room提交失败时行保持INVALID并可安全重试() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "db-failure")
        storage.publishRecordingMedia(
            "db-failure", plainFile("db-video", 257), plainFile("db-audio", 129), 2_000,
        )
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_delete BEFORE DELETE ON drafts " +
                "WHEN OLD.draft_id = 'db-failure' " +
                "BEGIN SELECT RAISE(ABORT, 'injected'); END",
        )

        assertThrows(android.database.sqlite.SQLiteException::class.java) {
            runBlocking { storage.deleteReviewDraft("db-failure") }
        }
        assertEquals(DraftState.REVIEW_READY, storage.findDraft("db-failure")?.state)
        assertTrue(database.mediaDao().findAll(PATIENT_A_UUID, "db-failure").all {
            it.validationState == MediaValidationState.INVALID
        })
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_delete")

        storage.deleteReviewDraft("db-failure")
        assertEquals(null, storage.findDraft("db-failure"))
        Unit
    }

    @Test
    fun 七天清理只删除当前账户刚好到期的未入队本地态() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val accountA = provider.current()
        suspend fun add(id: String, state: DraftState, expiresAt: Long) = accountA.insertDraft(
            id, "song", "session-$id", "create-$id", state, 0, 0, expiresAt, null,
        )
        add("recording", DraftState.RECORDING, 100)
        add("review", DraftState.REVIEW_READY, 100)
        add("interrupted", DraftState.INTERRUPTED, 100)
        add("future", DraftState.REVIEW_READY, 101)
        add("failed", DraftState.FAILED, 100)
        add("ready-upload", DraftState.READY_TO_UPLOAD, 100)
        add("uploading", DraftState.UPLOADING, 100)
        add("submitted", DraftState.SUBMITTED, 100)

        sessions.authenticate(PATIENT_B_UUID)
        val accountB = provider.current()
        accountB.insertDraft("other", "song", "session-other", "create-other", DraftState.REVIEW_READY, 0, 0, 100, null)
        sessions.authenticate(PATIENT_A_UUID)

        assertEquals(3, provider.current().cleanupExpiredLocalDrafts(100))
        assertEquals(null, provider.current().findDraft("recording"))
        assertEquals(null, provider.current().findDraft("review"))
        assertEquals(null, provider.current().findDraft("interrupted"))
        listOf("future", "failed", "ready-upload", "uploading", "submitted").forEach {
            assertTrue(provider.current().findDraft(it) != null)
        }
        sessions.authenticate(PATIENT_B_UUID)
        assertTrue(provider.current().findDraft("other") != null)
        Unit
    }

    @Test
    fun 无可用媒体的中断草稿仍可加载身份以供重录或删除() = runBlocking {
        sessions.authenticate(PATIENT_A_UUID)
        val storage = provider.current()
        insertDraft(storage, "interrupted-empty")
        storage.markRecordingInterrupted("interrupted-empty", 0, "录制文件损坏")

        val review = storage.loadReviewDraft("interrupted-empty")

        assertEquals(DraftState.INTERRUPTED, review.state)
        assertTrue(review.media.isEmpty())
        Unit
    }

    private suspend fun insertDraft(storage: AccountScopedDraftStorage, id: String) = storage.insertDraft(
        draftId = id, songId = "song", sessionId = "session-$id", creationKey = "create-$id",
        state = DraftState.RECORDING, durationMs = 0, createdAt = 0, expiresAt = DraftEntity.MAX_RETENTION_MILLIS,
        interruptionReason = null,
    )

    private fun plainFile(prefix: String, size: Int) = File(root, "$prefix-${System.nanoTime()}.bin").apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(size) { index -> (index * 31).toByte() })
    }

    private fun contextFiles(): File = ApplicationProvider.getApplicationContext<Context>().filesDir

    private fun File.sha256() = readBytes().sha256()
    private fun ByteArray.sha256() = MessageDigest.getInstance("SHA-256").digest(this)
        .joinToString("") { "%02x".format(it) }

    private fun pendingCheckpoint() = UploadCheckpoint(
        overallState = UploadOverallState.PAUSED,
        audioGrantState = UploadStepState.PENDING,
        videoGrantState = UploadStepState.PENDING,
        audioUploadState = UploadStepState.PENDING,
        videoUploadState = UploadStepState.PENDING,
        audioReceiptState = UploadStepState.PENDING,
        videoReceiptState = UploadStepState.PENDING,
        audioConfirmState = UploadStepState.PENDING,
        videoConfirmState = UploadStepState.PENDING,
        submitState = UploadStepState.PENDING,
        audioAssetKey = null,
        videoAssetKey = null,
        audioObjectKey = null,
        videoObjectKey = null,
        audioReceipt = null,
        videoReceipt = null,
        audioConfirmedAt = null,
        videoConfirmedAt = null,
        attemptCount = 0,
        nextRetryAt = null,
        lastSafeError = null,
    )

    private suspend fun advanceJobToAnalyzing(draftId: String) {
        val initial = requireNotNull(database.uploadDao().find(PATIENT_A_UUID, draftId))
        val waitingNetwork = initial.copy(overallState = UploadOverallState.WAITING_NETWORK, pipelineStage = UploadPipelineStage.WAITING_NETWORK)
        val requestingAudio = waitingNetwork.copy(
            overallState = UploadOverallState.UPLOADING, pipelineStage = UploadPipelineStage.REQUESTING_AUDIO_GRANT,
            audioGrantState = UploadStepState.REQUESTING_GRANT,
        )
        val uploadingAudio = requestingAudio.copy(
            pipelineStage = UploadPipelineStage.UPLOADING_AUDIO, audioGrantState = UploadStepState.GRANT_READY,
            audioUploadState = UploadStepState.UPLOADING, audioAssetKey = "asset-a-$draftId", audioObjectKey = "object-a-$draftId",
        )
        val waitingAudio = uploadingAudio.copy(
            overallState = UploadOverallState.WAITING_CALLBACK, pipelineStage = UploadPipelineStage.WAITING_AUDIO_RECEIPT,
            audioUploadState = UploadStepState.UPLOADED, audioReceiptState = UploadStepState.WAITING_RECEIPT, progressPercent = 50,
        )
        val confirmingAudio = waitingAudio.copy(
            overallState = UploadOverallState.CONFIRMING, pipelineStage = UploadPipelineStage.CONFIRMING_AUDIO,
            audioConfirmState = UploadStepState.CONFIRMING,
        )
        val requestingVideo = confirmingAudio.copy(
            overallState = UploadOverallState.UPLOADING, pipelineStage = UploadPipelineStage.REQUESTING_VIDEO_GRANT,
            audioReceiptState = UploadStepState.RECEIPT_RECEIVED, audioConfirmState = UploadStepState.CONFIRMED,
            audioReceipt = "trusted", audioConfirmedAt = 1, videoGrantState = UploadStepState.REQUESTING_GRANT,
        )
        val uploadingVideo = requestingVideo.copy(
            pipelineStage = UploadPipelineStage.UPLOADING_VIDEO, videoGrantState = UploadStepState.GRANT_READY,
            videoUploadState = UploadStepState.UPLOADING, videoAssetKey = "asset-v-$draftId", videoObjectKey = "object-v-$draftId",
        )
        val waitingVideo = uploadingVideo.copy(
            overallState = UploadOverallState.WAITING_CALLBACK, pipelineStage = UploadPipelineStage.WAITING_VIDEO_RECEIPT,
            videoUploadState = UploadStepState.UPLOADED, videoReceiptState = UploadStepState.WAITING_RECEIPT, progressPercent = 100,
        )
        val confirmingVideo = waitingVideo.copy(
            overallState = UploadOverallState.CONFIRMING, pipelineStage = UploadPipelineStage.CONFIRMING_VIDEO,
            videoConfirmState = UploadStepState.CONFIRMING,
        )
        val submitting = confirmingVideo.copy(
            overallState = UploadOverallState.SUBMITTING, pipelineStage = UploadPipelineStage.SUBMITTING,
            videoReceiptState = UploadStepState.RECEIPT_RECEIVED, videoConfirmState = UploadStepState.CONFIRMED,
            videoReceipt = "trusted", videoConfirmedAt = 2, submitState = UploadStepState.SUBMITTING,
        )
        val analyzing = submitting.copy(
            overallState = UploadOverallState.ANALYZING, pipelineStage = UploadPipelineStage.ANALYZING,
            submitState = UploadStepState.SUBMITTED,
        )
        listOf(
            waitingNetwork, requestingAudio, uploadingAudio, waitingAudio, confirmingAudio,
            requestingVideo, uploadingVideo, waitingVideo, confirmingVideo, submitting, analyzing,
        ).forEach { checkpointJob(it) }
    }

    private suspend fun checkpointJob(job: UploadJobEntity): Int {
        val current = requireNotNull(database.uploadDao().find(job.accountScope, job.draftId))
        return database.uploadDao().checkpoint(
        accountScope = job.accountScope, draftId = job.draftId, overallState = job.overallState,
        pipelineStage = job.pipelineStage, audioGrantState = job.audioGrantState, videoGrantState = job.videoGrantState,
        audioUploadState = job.audioUploadState, videoUploadState = job.videoUploadState,
        audioReceiptState = job.audioReceiptState, videoReceiptState = job.videoReceiptState,
        audioConfirmState = job.audioConfirmState, videoConfirmState = job.videoConfirmState,
        submitState = job.submitState, audioGrantKey = job.audioGrantKey, videoGrantKey = job.videoGrantKey,
        submitKey = job.submitKey, audioAssetKey = job.audioAssetKey, videoAssetKey = job.videoAssetKey,
        audioObjectKey = job.audioObjectKey, videoObjectKey = job.videoObjectKey, audioReceipt = job.audioReceipt,
        videoReceipt = job.videoReceipt, audioConfirmedAt = job.audioConfirmedAt, videoConfirmedAt = job.videoConfirmedAt,
        attemptCount = job.attemptCount, nextRetryAt = job.nextRetryAt, lastSafeError = job.lastSafeError,
        progressPercent = job.progressPercent, receiptWaitAttempt = job.receiptWaitAttempt,
        expectedOperationVersion = current.operationVersion,
        expectedOverallState = current.overallState, expectedPipelineStage = current.pipelineStage,
        expectedAudioGrantState = current.audioGrantState, expectedVideoGrantState = current.videoGrantState,
        expectedAudioUploadState = current.audioUploadState, expectedVideoUploadState = current.videoUploadState,
        expectedAudioReceiptState = current.audioReceiptState, expectedVideoReceiptState = current.videoReceiptState,
        expectedAudioConfirmState = current.audioConfirmState, expectedVideoConfirmState = current.videoConfirmState,
        expectedSubmitState = current.submitState, expectedResumePipelineStage = current.resumePipelineStage,
        )
    }

    private fun UploadJobEntity.toCheckpoint() = UploadCheckpoint(
        overallState = overallState,
        pipelineStage = pipelineStage,
        audioGrantState = audioGrantState,
        videoGrantState = videoGrantState,
        audioUploadState = audioUploadState,
        videoUploadState = videoUploadState,
        audioReceiptState = audioReceiptState,
        videoReceiptState = videoReceiptState,
        audioConfirmState = audioConfirmState,
        videoConfirmState = videoConfirmState,
        submitState = submitState,
        audioAssetKey = audioAssetKey,
        videoAssetKey = videoAssetKey,
        audioObjectKey = audioObjectKey,
        videoObjectKey = videoObjectKey,
        audioReceipt = audioReceipt,
        videoReceipt = videoReceipt,
        audioConfirmedAt = audioConfirmedAt,
        videoConfirmedAt = videoConfirmedAt,
        attemptCount = attemptCount,
        nextRetryAt = nextRetryAt,
        lastSafeError = lastSafeError,
        progressPercent = progressPercent,
        receiptWaitAttempt = receiptWaitAttempt,
        resumePipelineStage = resumePipelineStage,
    )

    private companion object {
        const val PATIENT_A_UUID = "11111111-1111-4111-8111-111111111111"
        const val PATIENT_B_UUID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    }
}

private class SimulatedLocalActionCrash : RuntimeException()

private class BlockingAuthenticatedAccountSession : AuthenticatedAccountSession {
    private val mutex = Mutex()
    @Volatile private var lease: AuthenticatedAccountLease? = null
    private val nextGate = AtomicReference<OperationGate?>(null)

    suspend fun authenticate(patientId: String) = mutex.withLock {
        lease = AuthenticatedAccountLease(patientId)
    }

    suspend fun clear() = mutex.withLock {
        lease = null
    }

    fun armNextOperation(): OperationGate = OperationGate().also {
        check(nextGate.compareAndSet(null, it))
    }

    override fun current(): AuthenticatedAccountLease? = lease

    override suspend fun <T> withCurrentLease(
        expected: AuthenticatedAccountLease,
        operation: suspend () -> T,
    ): T = mutex.withLock {
        if (lease !== expected) throw StaleAccountScopeException()
        nextGate.getAndSet(null)?.let { gate ->
            gate.entered.complete(Unit)
            gate.release.await()
        }
        operation()
    }
}

private class OperationGate(
    val entered: CompletableDeferred<Unit> = CompletableDeferred(),
    val release: CompletableDeferred<Unit> = CompletableDeferred(),
)
