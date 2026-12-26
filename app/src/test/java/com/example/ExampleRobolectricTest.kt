package com.example

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.SoundEngine
import com.example.audio.WavSynth
import com.example.backup.DuplicateImportMode
import com.example.backup.PackInspectResult
import com.example.data.db.AppDatabase
import com.example.data.db.SoundCardEntity
import com.example.data.prefs.AppPreferences
import com.example.data.repository.FolderTabOrderHelper
import com.example.data.repository.SoundboardRepository
import com.example.system.RootChecker
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("JRS FF Voice", appName)
    }

    @Test
    fun `preferences persist master volume`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AppPreferences(context)
        prefs.setVolume(0.65f)
        assertEquals(0.65f, prefs.volume.value, 0.01f)
    }

    @Test
    fun `preferences persist custom filter tab order across restarts`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs1 = AppPreferences(context)
        val customOrder = listOf(
            "folder:10",
            FolderTabOrderHelper.KEY_PINNED,
            "folder:20",
            FolderTabOrderHelper.KEY_ALL_SOUNDS
        )
        prefs1.saveFilterTabOrder(customOrder)

        // Simulate app restart with a fresh AppPreferences instance reading SharedPreferences
        val prefs2 = AppPreferences(context)
        assertEquals(customOrder, prefs2.filterTabOrder.value)
    }

    @Test
    fun `preferences persist cached dynamic links and fall back when get key url is empty`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs1 = AppPreferences(context)
        prefs1.saveCachedDynamicLinks(
            com.example.auth.DynamicLinks(
                youtubeUrl = "https://youtube.com/@jrsff",
                telegramUrl = "https://t.me/jrsff",
                websiteUrl = "https://example.com/admin-site",
                getKeyUrl = ""
            )
        )

        val prefs2 = AppPreferences(context)
        val cached = prefs2.getCachedDynamicLinks()
        assertEquals("https://youtube.com/@jrsff", cached.youtubeUrl)
        assertEquals("https://t.me/jrsff", cached.telegramUrl)
        assertEquals("https://example.com/admin-site", cached.websiteUrl)
        assertEquals(
            com.example.auth.DynamicLinkParser.sanitizeHttpsUrl(com.example.network.BackendConfig.getKeyPortalUrl),
            cached.getKeyUrl
        )
    }

    @Test
    fun `export import roundtrip restores folders and repeated imports skip duplicates safely`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AppPreferences(context)
        val rootChecker = RootChecker()
        val soundEngine = SoundEngine(context, prefs, rootChecker)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = SoundboardRepository(context, db, prefs, soundEngine)
        val packFile = File(context.cacheDir, "roundtrip_test.jrsff")
        val sound1 = File(context.filesDir, "rt_sound_1.wav")
        val sound2 = File(context.filesDir, "rt_sound_2.wav")

        try {
            val dur1 = WavSynth.writeChimePad(sound1)
            val dur2 = WavSynth.writeBassHitPad(sound2)
            val card1Id = db.soundDao().insertCard(
                SoundCardEntity(
                    title = "Funny Laugh",
                    filePath = sound1.absolutePath,
                    format = "WAV",
                    durationMs = dur1,
                    isPinned = true
                )
            )
            val card2Id = db.soundDao().insertCard(
                SoundCardEntity(
                    title = "Rush Call",
                    filePath = sound2.absolutePath,
                    format = "WAV",
                    durationMs = dur2,
                    isPinned = false
                )
            )
            val funnyFolderId = repo.createFolder("Funny", colorIndex = 2)
            val rushFolderId = repo.createFolder("Rush", colorIndex = 4)
            repo.setCardInFolder(card1Id, funnyFolderId, included = true)
            repo.setCardInFolder(card1Id, rushFolderId, included = true)
            repo.setCardInFolder(card2Id, rushFolderId, included = true)

            val packUri = Uri.fromFile(packFile)
            val exported = repo.exportVoicePack(packUri)
            assertEquals(2, exported)
            assertTrue(packFile.exists() && packFile.length() > 100L)

            // Clear DB to simulate importing into a fresh library
            db.clearAllTables()
            assertEquals(0, db.soundDao().getAllCardsOnce().size)

            // Import #1: restores 2 clips, 2 folders, and 3 clip-to-folder links
            val inspect1 = repo.inspectVoicePack(packUri) as PackInspectResult.Success
            assertEquals(2, inspect1.pack.newCount)
            assertEquals(0, inspect1.pack.duplicateCount)
            assertEquals(2, inspect1.pack.folders.size)
            val sum1 = repo.mergeVoicePack(inspect1.pack, DuplicateImportMode.SKIP_DUPLICATES)
            assertEquals(2, sum1.addedCount)
            assertEquals(0, sum1.skippedDuplicateCount)
            assertEquals(2, sum1.foldersCreatedCount)
            assertEquals(3, sum1.folderLinksRestoredCount)
            assertEquals(2, db.soundDao().getAllCardsOnce().size)
            assertEquals(2, db.folderDao().getAllFoldersOnce().size)
            assertEquals(3, db.folderDao().getAllCrossRefsOnce().size)

            // Import #2 (exact same pack): zero new clips added!
            val inspect2 = repo.inspectVoicePack(packUri) as PackInspectResult.Success
            assertEquals(0, inspect2.pack.newCount)
            assertEquals(2, inspect2.pack.duplicateCount)
            val sum2 = repo.mergeVoicePack(inspect2.pack, DuplicateImportMode.SKIP_DUPLICATES)
            assertEquals(0, sum2.addedCount)
            assertEquals(2, sum2.skippedDuplicateCount)
            assertEquals(2, db.soundDao().getAllCardsOnce().size)

            // Remove one folder link manually, verify Pin stays true, then Import #3 restores the link without duplicating clip
            val funnyCard = db.soundDao().getAllCardsOnce().first { it.title == "Funny Laugh" }
            assertTrue(funnyCard.isPinned)
            val funnyFolder = db.folderDao().getAllFoldersOnce().first { it.name == "Funny" }
            db.folderDao().deleteCrossRef(funnyCard.id, funnyFolder.id)
            assertEquals(2, db.folderDao().getAllCrossRefsOnce().size)

            val inspect3 = repo.inspectVoicePack(packUri) as PackInspectResult.Success
            val sum3 = repo.mergeVoicePack(inspect3.pack, DuplicateImportMode.SKIP_DUPLICATES)
            assertEquals(0, sum3.addedCount)
            assertEquals(2, sum3.skippedDuplicateCount)
            assertEquals(1, sum3.folderLinksRestoredCount)
            assertEquals(2, db.soundDao().getAllCardsOnce().size)
            assertEquals(3, db.folderDao().getAllCrossRefsOnce().size)
            assertTrue(db.soundDao().getAllCardsOnce().first { it.title == "Funny Laugh" }.isPinned)
        } finally {
            db.close()
            packFile.delete()
            sound1.delete()
            sound2.delete()
        }
    }

    @Test
    fun `wav synth writes valid wav header`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val out = File(context.cacheDir, "test_chime.wav")
        val dur = WavSynth.writeChimePad(out)
        assertTrue(dur > 0)
        assertTrue(out.exists() && out.length() > 44)
        val header = out.readBytes().take(4).toByteArray().toString(Charsets.US_ASCII)
        assertEquals("RIFF", header)
        out.delete()
    }

    @Test
    fun `sound engine blocks injection mic and playback when access gate denies session`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AppPreferences(context)
        val rootChecker = RootChecker()
        var gateGranted = false
        val engine = SoundEngine(
            context = context,
            prefs = prefs,
            rootChecker = rootChecker,
            accessGateCheck = { gateGranted }
        )
        val audioFile = File(context.cacheDir, "gate_blocked_test.wav")
        try {
            WavSynth.writeChimePad(audioFile)
            val card = SoundCardEntity(
                id = 99L,
                title = "Blocked Clip",
                filePath = audioFile.absolutePath,
                format = "WAV",
                durationMs = 500L
            )
            org.junit.Assert.assertFalse(engine.setInjectionEnabled(true))
            org.junit.Assert.assertFalse(engine.setMyVoiceEnabled(true))
            org.junit.Assert.assertFalse(engine.playOrStopCard(card))
            assertEquals(null, engine.playingCardId.value)
        } finally {
            audioFile.delete()
        }
    }

    @Test
    fun `gemini tts client parses and prioritizes audio capable models json`() {
        val modelsJson = """
            {
              "models": [
                {
                  "name": "models/text-embedding-004",
                  "displayName": "Embedding",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/gemini-2.5-flash",
                  "displayName": "Gemini 2.5 Flash",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-2.5-flash-preview-tts",
                  "displayName": "Gemini 2.5 Flash Preview TTS",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-3.8-flash-tts",
                  "displayName": "Gemini 3.8 Flash TTS",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()
        val parsed = com.example.tts.GeminiTtsClient.parseModelListJson(modelsJson)
        assertEquals(2, parsed.size)
        assertEquals("gemini-3.8-flash-tts", parsed.first().modelId)

        repeat(3) {
            val girlPayload = com.example.tts.GeminiTtsClient.buildGeneratePayloadJson(
                modelId = "gemini-3.8-flash-tts",
                sanitizedText = "হ্যালো স্কোয়াড",
                profile = com.example.tts.TtsVoiceProfile.GIRL_PORI_MONI
            )
            val girlJson = org.json.JSONObject(girlPayload)
            assertTrue(!girlJson.has("systemInstruction"))
            val girlGenCfg = girlJson.getJSONObject("generationConfig")
            assertTrue(!girlGenCfg.has("temperature"))
            assertEquals("AUDIO", girlGenCfg.getJSONArray("responseModalities").getString(0))
            assertEquals(
                "Kore",
                girlGenCfg.getJSONObject("speechConfig")
                    .getJSONObject("voiceConfig")
                    .getJSONObject("prebuiltVoiceConfig")
                    .getString("voiceName")
            )
            assertEquals(
                "হ্যালো স্কোয়াড",
                girlJson.getJSONArray("contents")
                    .getJSONObject(0)
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
            )

            val boyPayload = com.example.tts.GeminiTtsClient.buildGeneratePayloadJson(
                modelId = "gemini-3.8-flash-tts",
                sanitizedText = "রেডি থেকো",
                profile = com.example.tts.TtsVoiceProfile.BOY_HERO_ALOM
            )
            val boyJson = org.json.JSONObject(boyPayload)
            assertEquals(
                "Charon",
                boyJson.getJSONObject("generationConfig")
                    .getJSONObject("speechConfig")
                    .getJSONObject("voiceConfig")
                    .getJSONObject("prebuiltVoiceConfig")
                    .getString("voiceName")
            )

            val girlBPayload = com.example.tts.GeminiTtsClient.buildGeneratePayloadJson(
                modelId = "gemini-3.8-flash-tts",
                sanitizedText = "আমি তিশা বলছি",
                profile = com.example.tts.TtsVoiceProfile.GIRL_TISHA_SOFT
            )
            val girlBJson = org.json.JSONObject(girlBPayload)
            assertEquals(
                "Aoede",
                girlBJson.getJSONObject("generationConfig")
                    .getJSONObject("speechConfig")
                    .getJSONObject("voiceConfig")
                    .getJSONObject("prebuiltVoiceConfig")
                    .getString("voiceName")
            )
        }
    }

    @Test
    fun `jrsff export import preserves thumbnail covers and keeps coverless clips compatible`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = AppPreferences(context)
        val rootChecker = RootChecker()
        val soundEngine = SoundEngine(context, prefs, rootChecker)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = SoundboardRepository(context, db, prefs, soundEngine)
        val packFile = File(context.cacheDir, "cover_roundtrip_test.jrsff")
        val soundWithCover = File(context.filesDir, "cover_audio.wav")
        val soundWithoutCover = File(context.filesDir, "nocover_audio.wav")
        val coverFile = File(context.filesDir, "test_cover.jpg")

        try {
            val dur1 = WavSynth.writeChimePad(soundWithCover)
            val dur2 = WavSynth.writeBassHitPad(soundWithoutCover)
            val bmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
            java.io.FileOutputStream(coverFile).use { fos ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, fos)
            }
            bmp.recycle()

            db.soundDao().insertCard(
                SoundCardEntity(
                    title = "With Cover",
                    filePath = soundWithCover.absolutePath,
                    format = "WAV",
                    durationMs = dur1,
                    thumbnailPath = coverFile.absolutePath
                )
            )
            db.soundDao().insertCard(
                SoundCardEntity(
                    title = "No Cover",
                    filePath = soundWithoutCover.absolutePath,
                    format = "WAV",
                    durationMs = dur2,
                    thumbnailPath = null
                )
            )

            val packUri = Uri.fromFile(packFile)
            assertEquals(2, repo.exportVoicePack(packUri))

            db.clearAllTables()
            val inspect = repo.inspectVoicePack(packUri) as PackInspectResult.Success
            assertEquals(2, inspect.pack.items.size)
            val summary = repo.mergeVoicePack(inspect.pack, DuplicateImportMode.SKIP_DUPLICATES)
            assertEquals(2, summary.addedCount)

            val restored = db.soundDao().getAllCardsOnce().associateBy { it.title }
            val restoredWithCover = restored.getValue("With Cover")
            val restoredWithoutCover = restored.getValue("No Cover")
            assertTrue(!restoredWithCover.thumbnailPath.isNullOrBlank())
            assertTrue(File(restoredWithCover.thumbnailPath!!).exists())
            assertEquals(null, restoredWithoutCover.thumbnailPath)
        } finally {
            db.close()
            packFile.delete()
            soundWithCover.delete()
            soundWithoutCover.delete()
            coverFile.delete()
        }
    }
}
