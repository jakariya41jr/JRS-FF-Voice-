package com.example

import com.example.audio.WavSynth
import com.example.backup.ArchiveEntryIndex
import com.example.backup.VoicePackPathHelper
import com.example.system.RootAccessState
import com.example.system.RootChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ExampleUnitTest {
    @Test
    fun `wav synth writes valid riff wave header`() {
        val tempFile = File.createTempFile("jrs_ff_voice_test", ".wav")
        try {
            val dur = WavSynth.writeChimePad(tempFile)
            assertTrue(dur > 0)
            assertTrue(tempFile.length() > 44)
            val bytes = tempFile.readBytes()
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `root checker starts in checking state without granting prematurely`() {
        val checker = RootChecker()
        assertEquals(RootAccessState.CHECKING, checker.rootState.value)
        assertFalse(checker.isRootGranted)
    }

    @Test
    fun `jrsff archive index strips bom normalizes paths and resolves root folder prefixes`() {
        val bomJson = "\uFEFF{\"cards\":[{\"name\":\"Rush\",\"audio\":\"./audio\\\\001.wav\"}]}"
        assertTrue(VoicePackPathHelper.stripUtf8Bom(bomJson).startsWith("{"))
        assertEquals("audio/001.wav", VoicePackPathHelper.normalizeArchivePath("./audio\\001.wav"))

        val index = ArchiveEntryIndex(
            listOf(
                "MyPack_v2/manifest.json",
                "MyPack_v2/audio/001.wav",
                "MyPack_v2/audio/002.m4a",
                "MyPack_v2/images/001.jpg"
            )
        )
        assertEquals("MyPack_v2", index.rootPrefix)
        assertEquals("MyPack_v2/manifest.json", index.findManifestEntry())
        assertEquals("MyPack_v2/audio/001.wav", index.resolveEntry("./audio\\001.wav", listOf("audio")))
        assertEquals("MyPack_v2/audio/002.m4a", index.resolveEntry("002.m4a", listOf("audio")))
        assertEquals("MyPack_v2/images/001.jpg", index.resolveEntry("images\\001.jpg", listOf("images")))
        assertNull(index.resolveEntry("images/missing.jpg", listOf("images")))
    }

    @Test
    fun `fallback audio collection and stem image pairing work without manifest`() {
        val index = ArchiveEntryIndex(
            listOf(
                "audio/001_booyah.wav",
                "audio/002_rush.m4a",
                "images/001_booyah.png"
            )
        )
        val audioEntries = index.collectAudioEntries()
        assertEquals(listOf("audio/001_booyah.wav", "audio/002_rush.m4a"), audioEntries)
        assertEquals("images/001_booyah.png", index.findMatchingImageForAudio("audio/001_booyah.wav"))
        assertNull(index.findMatchingImageForAudio("audio/002_rush.m4a"))
        assertEquals("001 booyah", VoicePackPathHelper.titleFromPath("audio/001_booyah.wav"))
    }

    @Test
    fun `real jrsff zip archive with manifest and missing image resolves cleanly via ZipFile`() {
        val packFile = File.createTempFile("funny_voice_pack_test", ".jrsff")
        try {
            val manifest = """
                {
                  "format": "jrsff",
                  "version": 1,
                  "app": "JRS FF VOICE",
                  "count": 2,
                  "cards": [
                    { "name": "আমি ও বিয়েতে আসতাছি রে", "audio": "audio\\001.wav", "image": "images\\001.jpg" },
                    { "name": "দিং দিং", "audio": "audio\\002.m4a" }
                  ]
                }
            """.trimIndent()

            ZipOutputStream(FileOutputStream(packFile)).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write("\uFEFF$manifest".toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("audio/001.wav"))
                zip.write(byteArrayOf(1, 2, 3, 4))
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("audio/002.m4a"))
                zip.write(byteArrayOf(5, 6, 7, 8))
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("images/001.jpg"))
                zip.write(byteArrayOf(9, 10))
                zip.closeEntry()
            }

            val entryNames = mutableListOf<String>()
            ZipFile(packFile).use { zip ->
                val e = zip.entries()
                while (e.hasMoreElements()) {
                    val entry = e.nextElement()
                    if (!entry.isDirectory) entryNames.add(entry.name)
                }
            }

            val index = ArchiveEntryIndex(entryNames)
            assertEquals("manifest.json", index.findManifestEntry())
            assertEquals("audio/001.wav", index.resolveEntry("audio\\001.wav", listOf("audio")))
            assertEquals("audio/002.m4a", index.resolveEntry("audio\\002.m4a", listOf("audio")))
            assertEquals("images/001.jpg", index.resolveEntry("images\\001.jpg", listOf("images")))
            assertNull(index.findMatchingImageForAudio("audio/002.m4a"))
            assertEquals(listOf("audio/001.wav", "audio/002.m4a"), index.collectAudioEntries())
        } finally {
            packFile.delete()
        }
    }

    @Test
    fun `root audio parser detects alsa loopback card and tinymix uplink controls`() {
        val procCards = """
             0 [lahainayupiksnd]: lahaina-yupik- - lahaina-yupik-snd-card
                                  lahaina-yupik-snd-card
             1 [Loopback       ]: Loopback - Loopback
                                  Loopback 1
        """.trimIndent()
        assertEquals(1, com.example.system.RootAudioParser.parseLoopbackCardIndex(procCards))
        assertNull(com.example.system.RootAudioParser.parseLoopbackCardIndex("0 [kona]: kona-snd"))

        val mixOut = """
            12\tBOOL\t1\tIncall_Music Audio Mixer MultiMedia1\tOff
            13\tINT\t1\tADC1 Volume\t84
        """.replace("\\t", "\t")
        assertEquals(
            "Incall_Music Audio Mixer MultiMedia1",
            com.example.system.RootAudioParser.parseIncallOrUplinkControl(mixOut)
        )
    }

    @Test
    fun `pcm soft peak limiter caps overdriven signal without hard clipping`() {
        val samples = shortArrayOf(1000, 32000, -32000)
        com.example.audio.PcmLimiterMath.applySteadyGainAndLimit(samples, samples.size, 2.5f)
        assertTrue(samples[0] in 2400..2600)
        assertTrue(samples[1] in 28000..32767)
        assertTrue(samples[2] in -32767..-28000)
    }

    @Test
    fun `root audio parser selects physical mic capture controls and excludes playback controls`() {
        val tinymixDump = """
            10\tINT\t1\tADC1 Volume\t18
            11\tINT\t1\tTX DEC0 Volume\t84
            12\tINT\t1\tRX0 Digital Volume\t84
            13\tINT\t1\tSpeaker Boost Volume\t10
            14\tBOOL\t1\tHPHL Switch\tOn
        """.trimIndent().replace("\\t", "\t")

        val controls = com.example.system.RootAudioParser.parsePhysicalMicControls(tinymixDump)
        assertEquals(listOf("ADC1 Volume", "TX DEC0 Volume"), controls.map { it.name })
    }

    @Test
    fun `pcm resampler downmixes stereo and resamples cleanly to 48khz mono`() {
        // Stereo 22050 Hz -> Mono 44100 Hz: 2 frames of (1000, 3000) and (5000, 7000)
        val stereo = shortArrayOf(1000, 3000, 5000, 7000)
        val resampled = com.example.audio.PcmResampler.toMonoAndResample(
            samples = stereo,
            sampleCount = stereo.size,
            srcRate = 22050,
            srcChannels = 2,
            dstRate = 44100
        )
        assertEquals(4, resampled.size)
        // Frame 0 average is (1000+3000)/2 = 2000; final frame average is (5000+7000)/2 = 6000
        assertEquals(2000.toShort(), resampled.first())
        assertEquals(6000.toShort(), resampled.last())

        // 1:1 mono passthrough keeps exact samples
        val monoIn = shortArrayOf(-1200, 450, 9999)
        val passthrough = com.example.audio.PcmResampler.toMonoAndResample(
            samples = monoIn,
            sampleCount = monoIn.size,
            srcRate = 48000,
            srcChannels = 1,
            dstRate = 48000
        )
        assertEquals(listOf<Short>(-1200, 450, 9999), passthrough.toList())
    }

    @Test
    fun `su binary candidate list covers standard magisk kernelsu and apatch paths`() {
        val paths = com.example.system.RootAudioParser.SU_CANDIDATE_PATHS
        assertTrue(paths.contains("su"))
        assertTrue(paths.contains("/system/bin/su"))
        assertTrue(paths.contains("/system/xbin/su"))
        assertTrue(paths.contains("/sbin/su"))
        assertTrue(paths.contains("/data/adb/ksu/bin/su"))
        assertTrue(paths.contains("/data/adb/ap/bin/su"))
        assertTrue(paths.contains("/su/bin/su"))
    }

    @Test
    fun `key verify mapper handles valid invalid expired banned device limit and network errors cleanly`() {
        val ops = TestSecurityCoreOps()
        val ok = com.example.auth.KeyVerifyMapper.evaluateRawResponse(
            httpCode = 200,
            rawBody = """{"ok":true,"valid":true,"token":"srv_tok_abc","durationHours":24,"maxDevices":1,"message":"Key verified"}""",
            fallbackCredential = "JRS-AUTO-1234",
            deviceHash = "dev_1",
            nowMillis = 1_000_000L,
            ops = ops
        )
        assertTrue(ok is com.example.auth.KeyVerifyResult.Success)
        val success = ok as com.example.auth.KeyVerifyResult.Success
        assertEquals("srv_tok_abc", success.session.token)
        assertEquals(24, success.session.durationHours)
        assertTrue(success.session.isValid(1_000_000L))
        assertFalse(success.session.isValid(1_000_000L + 24 * 3_600_000L + 1))

        val invalid = com.example.auth.KeyVerifyMapper.evaluateRawResponse(
            httpCode = 200,
            rawBody = """{"ok":false,"valid":false,"message":"Key invalid ba inactive"}""",
            ops = ops
        )
        assertTrue(invalid is com.example.auth.KeyVerifyResult.Rejected)
        assertEquals(
            com.example.auth.KeyVerifyMessages.INVALID_KEY,
            (invalid as com.example.auth.KeyVerifyResult.Rejected).message
        )
        assertTrue(invalid.shouldClearSavedKey)

        val expired = com.example.auth.KeyVerifyMapper.evaluateRawResponse(
            httpCode = 200,
            rawBody = """{"ok":false,"valid":false,"message":"Key expired"}""",
            ops = ops
        )
        assertTrue(expired is com.example.auth.KeyVerifyResult.Rejected)
        assertEquals(
            com.example.auth.KeyVerifyMessages.EXPIRED_KEY,
            (expired as com.example.auth.KeyVerifyResult.Rejected).message
        )
        assertTrue(expired.shouldClearSavedKey)

        val limit = com.example.auth.KeyVerifyMapper.evaluateRawResponse(
            httpCode = 403,
            rawBody = """{"ok":false,"valid":false,"deviceMismatch":true,"message":"Used on another device"}""",
            ops = ops
        )
        assertTrue(limit is com.example.auth.KeyVerifyResult.Rejected)
        assertEquals(
            com.example.auth.KeyVerifyMessages.DEVICE_LOCKED_MISMATCH,
            (limit as com.example.auth.KeyVerifyResult.Rejected).message
        )
        assertTrue(limit.shouldClearSavedKey)

        val banned = com.example.auth.KeyVerifyMapper.evaluateRawResponse(
            httpCode = 403,
            rawBody = """{"ok":false,"banned":true,"message":"Device banned"}""",
            ops = ops
        )
        assertTrue(banned is com.example.auth.KeyVerifyResult.Rejected)
        assertEquals(
            com.example.auth.KeyVerifyMessages.DEVICE_BANNED,
            (banned as com.example.auth.KeyVerifyResult.Rejected).message
        )

        val network = com.example.auth.KeyVerifyMapper.evaluateRawResponse(
            httpCode = 500,
            rawBody = """{"message":"Internal Server Error"}""",
            ops = ops
        )
        assertTrue(network is com.example.auth.KeyVerifyResult.NetworkError)
        assertEquals(
            com.example.auth.KeyVerifyMessages.NETWORK_ERROR,
            (network as com.example.auth.KeyVerifyResult.NetworkError).message
        )
    }

    @Test
    fun `session manager auth guard and network interceptors enforce token and expire cleanly`() {
        val ops = TestSecurityCoreOps()
        val sessionManager = com.example.auth.SessionManager(coreOps = ops)
        val authGuard = com.example.auth.AuthGuard(sessionManager)

        // Starts unauthenticated with zero persistent auto-login
        assertFalse(authGuard.hasValidAccess())
        assertNull(sessionManager.currentTokenOrNull())

        val validConfig = com.example.auth.RemoteRuntimeConfig(
            validated = true,
            banned = false,
            durationHours = 24,
            maxDevices = 1,
            totalSteps = 6,
            keyPrefix = "JRS-AUTO"
        )
        val activeSession = com.example.auth.AuthSession(
            token = "tok_live_999",
            credentialCode = "JRS-AUTO-999",
            deviceId = "dev_test",
            issuedAtMillis = System.currentTimeMillis(),
            expiresAtMillis = System.currentTimeMillis() + 60_000L,
            durationHours = 24,
            maxDevices = 1
        )
        sessionManager.startSession(activeSession, validConfig)
        assertTrue(authGuard.hasValidAccess())

        // AuthTokenInterceptor injects Bearer and X-Auth-Token headers automatically
        var capturedAuthHeader: String? = null
        var capturedCustomHeader: String? = null
        var invalidatedNotice: String? = null

        val tokenInterceptor = com.example.network.AuthTokenInterceptor(sessionManager, ops)
        val enforcementInterceptor = com.example.network.SessionEnforcementInterceptor(sessionManager, ops) {
            invalidatedNotice = it
        }

        val req = com.example.network.ApiRequest(
            url = "https://example.invalid/api/index",
            method = "POST",
            body = "{}",
            requiresAuthToken = true,
            deviceId = "dev_test"
        )

        val chain = com.example.network.RealNetworkChain(
            interceptors = listOf(tokenInterceptor, enforcementInterceptor),
            index = 0,
            request = req
        ) { forwarded ->
            capturedAuthHeader = forwarded.headers["Authorization"]
            capturedCustomHeader = forwarded.headers["X-Auth-Token"]
            com.example.network.ApiResponse(
                httpCode = 401,
                body = """{"ok":false,"expired":true,"message":"Token expired"}"""
            )
        }

        chain.proceed(req)
        assertEquals("Bearer tok_live_999", capturedAuthHeader)
        assertEquals("tok_live_999", capturedCustomHeader)

        // SessionEnforcementInterceptor must immediately clear session & lock AuthGuard on 401/expired
        assertFalse(authGuard.hasValidAccess())
        assertNull(sessionManager.currentTokenOrNull())
        assertEquals(com.example.auth.KeyVerifyMessages.EXPIRED_KEY, invalidatedNotice)
    }

    @Test
    fun `device fingerprint computes deterministic sha256 hash across reinstalls and separates distinct devices`() {
        val ops = TestSecurityCoreOps()
        val hashA1 = com.example.auth.DeviceFingerprint.computeHardwareHash(
            board = "kona",
            brand = "Redmi",
            device = "alioth",
            hardware = "qcom",
            model = "M2012K11AG",
            manufacturer = "Xiaomi",
            androidId = "9774d56d682e549c",
            ops = ops
        )
        val hashA2 = com.example.auth.DeviceFingerprint.computeHardwareHash(
            board = " KONA ",
            brand = "redmi",
            device = "alioth",
            hardware = "qcom",
            model = "m2012k11ag",
            manufacturer = "xiaomi",
            androidId = "9774D56D682E549C",
            ops = ops
        )
        val hashOtherDevice = com.example.auth.DeviceFingerprint.computeHardwareHash(
            board = "kona",
            brand = "Redmi",
            device = "alioth",
            hardware = "qcom",
            model = "M2012K11AG",
            manufacturer = "Xiaomi",
            androidId = "1122334455667788",
            ops = ops
        )
        assertEquals(64, hashA1.length)
        assertEquals(hashA1, hashA2)
        assertFalse(hashA1 == hashOtherDevice)
    }

    @Test
    fun `dynamic link parser syncs config and public_config schemas while blocking non-https urls`() {
        val directConfig = """
            {
              "youtube_url": "https://youtube.com/@updated_channel",
              "telegram_url": "https://t.me/updated_jrs",
              "website_url": "https://jakariya41jr.xyz",
              "get_key_url": "https://jrs-ff-voice-server.vercel.app/get-key"
            }
        """.trimIndent()

        val parsedDirect = com.example.auth.DynamicLinkParser.parseConfigResponse(
            rawJson = directConfig,
            fallbackGetKeyPortalUrl = "https://jrs-ff-voice-server.vercel.app"
        )!!
        assertEquals("https://youtube.com/@updated_channel", parsedDirect.youtubeUrl)
        assertEquals("https://t.me/updated_jrs", parsedDirect.telegramUrl)
        assertEquals("https://jakariya41jr.xyz", parsedDirect.websiteUrl)
        assertEquals("https://jrs-ff-voice-server.vercel.app/get-key", parsedDirect.getKeyUrl)

        val publicConfig = """
            {
              "ok": true,
              "banned": false,
              "links": {
                "telegramLink": "https://t.me/JRSFFVoice",
                "youtubeLink": "https://youtube.com/@jakariya41jr"
              }
            }
        """.trimIndent()

        val parsedPublic = com.example.auth.DynamicLinkParser.parseConfigResponse(
            rawJson = publicConfig,
            fallbackGetKeyPortalUrl = "https://jrs-ff-voice-server.vercel.app"
        )!!
        assertEquals("https://youtube.com/@jakariya41jr", parsedPublic.youtubeUrl)
        assertEquals("https://t.me/JRSFFVoice", parsedPublic.telegramUrl)
        assertNull(parsedPublic.websiteUrl)
        assertEquals("https://jrs-ff-voice-server.vercel.app", parsedPublic.getKeyUrl)

        assertNull(com.example.auth.DynamicLinkParser.sanitizeHttpsUrl(""))
        assertNull(com.example.auth.DynamicLinkParser.sanitizeHttpsUrl("http://insecure.example.com"))
        assertNull(com.example.auth.DynamicLinkParser.sanitizeHttpsUrl("javascript:alert(1)"))
        assertEquals(
            "https://example.com/path",
            com.example.auth.DynamicLinkParser.sanitizeHttpsUrl("  HTTPS://example.com/path  ")
        )
    }

    @Test
    fun `privilege resolution policy prioritizes root on rooted devices and safely falls back to shizuku or non-root`() {
        assertEquals(
            com.example.system.ActivePrivilegeBackend.ROOT,
            com.example.system.PrivilegeResolutionPolicy.resolveBackend(
                preference = com.example.system.PrivilegeModePreference.AUTO,
                isCheckingStartup = false,
                rootGranted = true,
                shizukuRunning = true,
                shizukuGranted = true
            )
        )

        assertEquals(
            com.example.system.ActivePrivilegeBackend.CHECKING,
            com.example.system.PrivilegeResolutionPolicy.resolveBackend(
                preference = com.example.system.PrivilegeModePreference.AUTO,
                isCheckingStartup = true,
                rootGranted = false,
                shizukuRunning = true,
                shizukuGranted = true
            )
        )

        assertEquals(
            com.example.system.ActivePrivilegeBackend.SHIZUKU,
            com.example.system.PrivilegeResolutionPolicy.resolveBackend(
                preference = com.example.system.PrivilegeModePreference.AUTO,
                isCheckingStartup = false,
                rootGranted = false,
                shizukuRunning = true,
                shizukuGranted = true
            )
        )

        assertEquals(
            com.example.system.ActivePrivilegeBackend.NONE,
            com.example.system.PrivilegeResolutionPolicy.resolveBackend(
                preference = com.example.system.PrivilegeModePreference.AUTO,
                isCheckingStartup = false,
                rootGranted = false,
                shizukuRunning = true,
                shizukuGranted = false
            )
        )

        assertEquals(
            com.example.system.ActivePrivilegeBackend.SHIZUKU,
            com.example.system.PrivilegeResolutionPolicy.resolveBackend(
                preference = com.example.system.PrivilegeModePreference.SHIZUKU,
                isCheckingStartup = false,
                rootGranted = true,
                shizukuRunning = true,
                shizukuGranted = true
            )
        )
        assertEquals(
            com.example.system.ActivePrivilegeBackend.NONE,
            com.example.system.PrivilegeResolutionPolicy.resolveBackend(
                preference = com.example.system.PrivilegeModePreference.SHIZUKU,
                isCheckingStartup = false,
                rootGranted = true,
                shizukuRunning = false,
                shizukuGranted = true
            )
        )

        assertEquals(
            com.example.system.ActivePrivilegeBackend.NONE,
            com.example.system.PrivilegeResolutionPolicy.resolveBackend(
                preference = com.example.system.PrivilegeModePreference.ROOT,
                isCheckingStartup = false,
                rootGranted = false,
                shizukuRunning = true,
                shizukuGranted = true
            )
        )

        assertEquals(
            com.example.system.PrivilegeModePreference.AUTO,
            com.example.system.PrivilegeModePreference.fromKey(null)
        )
        assertEquals(
            com.example.system.PrivilegeModePreference.SHIZUKU,
            com.example.system.PrivilegeModePreference.fromKey("shizuku")
        )
        assertEquals(
            com.example.system.PrivilegeModePreference.ROOT,
            com.example.system.PrivilegeModePreference.fromKey("root")
        )
    }

    @Test
    fun `library filter helper combines search pinned and custom folders accurately`() {
        val c1 = com.example.data.db.SoundCardEntity(
            id = 1L, title = "Rush Signal", filePath = "/a.wav", format = "WAV", isPinned = true
        )
        val c2 = com.example.data.db.SoundCardEntity(
            id = 2L, title = "Booyah Drop", filePath = "/b.mp3", format = "MP3", isPinned = false
        )
        val c3 = com.example.data.db.SoundCardEntity(
            id = 3L, title = "Funny Rush Laugh", filePath = "/c.ogg", format = "OGG", isPinned = true
        )
        val cards = listOf(c1, c2, c3)
        val refs = listOf(
            com.example.data.db.SoundCardFolderCrossRef(cardId = 1L, folderId = 10L),
            com.example.data.db.SoundCardFolderCrossRef(cardId = 2L, folderId = 10L),
            com.example.data.db.SoundCardFolderCrossRef(cardId = 3L, folderId = 10L),
            com.example.data.db.SoundCardFolderCrossRef(cardId = 3L, folderId = 20L),
            com.example.data.db.SoundCardFolderCrossRef(cardId = 999L, folderId = 10L)
        )
        val mapping = com.example.data.repository.LibraryFilterHelper.buildCardToFolderMap(refs)
        val counts = com.example.data.repository.LibraryFilterHelper.buildFolderCounts(refs, setOf(1L, 2L, 3L))

        assertEquals(setOf(10L, 20L), mapping[3L])
        assertEquals(3, counts[10L])
        assertEquals(1, counts[20L])

        // All sounds remains complete even with folder memberships
        val all = com.example.data.repository.LibraryFilterHelper.filterCards(cards, "", false, null, mapping)
        assertEquals(listOf(1L, 2L, 3L), all.map { it.id })

        // Folder + Pin + Search combine cleanly
        val combined = com.example.data.repository.LibraryFilterHelper.filterCards(cards, "rush", true, 10L, mapping)
        assertEquals(listOf(1L, 3L), combined.map { it.id })

        val folderAndQuery = com.example.data.repository.LibraryFilterHelper.filterCards(cards, "ogg", true, 20L, mapping)
        assertEquals(listOf(3L), folderAndQuery.map { it.id })
    }

    @Test
    fun `folder tab order helper reorders serializes and appends new folders cleanly`() {
        val fFunny = com.example.data.db.SoundFolderEntity(id = 1L, name = "Funny", colorIndex = 1)
        val fRush = com.example.data.db.SoundFolderEntity(id = 2L, name = "Rush", colorIndex = 2)
        val initial = com.example.data.repository.FolderTabOrderHelper.resolveOrderedKeys(
            storedOrder = emptyList(),
            folders = listOf(fFunny, fRush)
        )
        assertEquals(
            listOf(
                com.example.data.repository.FolderTabOrderHelper.KEY_ALL_SOUNDS,
                com.example.data.repository.FolderTabOrderHelper.KEY_PINNED,
                "folder:1",
                "folder:2"
            ),
            initial
        )

        // Move Funny to #1, Pinned to #2, Rush to #3, All Sounds to the end
        val desired = listOf(
            "folder:1",
            com.example.data.repository.FolderTabOrderHelper.KEY_PINNED,
            "folder:2",
            com.example.data.repository.FolderTabOrderHelper.KEY_ALL_SOUNDS
        )
        val serialized = com.example.data.repository.FolderTabOrderHelper.serialize(desired)
        val restored = com.example.data.repository.FolderTabOrderHelper.deserialize(serialized)
        assertEquals(desired, restored)

        // Deleting folder:2 drops stale key; adding folder:3 appends it without disturbing saved order
        val fSquad = com.example.data.db.SoundFolderEntity(id = 3L, name = "Squad", colorIndex = 3)
        val reconciled = com.example.data.repository.FolderTabOrderHelper.resolveOrderedKeys(
            storedOrder = restored,
            folders = listOf(fFunny, fSquad)
        )
        assertEquals(
            listOf(
                "folder:1",
                com.example.data.repository.FolderTabOrderHelper.KEY_PINNED,
                com.example.data.repository.FolderTabOrderHelper.KEY_ALL_SOUNDS,
                "folder:3"
            ),
            reconciled
        )
    }

    @Test
    fun `voice pack manifest helper deduplicates by sha256 or fallback and resolves folders`() {
        val tempAudio = File.createTempFile("jrs_hash_test", ".wav")
        try {
            WavSynth.writeChimePad(tempAudio)
            val sha1 = com.example.backup.VoicePackManifestHelper.computeSha256(tempAudio)
            val sha2 = com.example.backup.VoicePackManifestHelper.computeSha256(tempAudio)
            assertEquals(64, sha1?.length)
            assertEquals(sha1, sha2)

            val matchBySha = com.example.backup.VoicePackManifestHelper.findMatchingCardId(
                audioSha256 = sha1,
                title = "Different Renamed Title",
                durationMs = 0L,
                byteSize = 0L,
                existingBySha = mapOf(sha1!!.lowercase() to 42L),
                existingByFallback = emptyMap()
            )
            assertEquals(42L, matchBySha)

            val fb = com.example.backup.VoicePackManifestHelper.fallbackFingerprint("Rush Signal", 1250L, 4096L)
            val matchByMeta = com.example.backup.VoicePackManifestHelper.findMatchingCardId(
                audioSha256 = null,
                title = "  rush   signal  ",
                durationMs = 1280L,
                byteSize = 4096L,
                existingBySha = emptyMap(),
                existingByFallback = mapOf(fb to 7L)
            )
            assertEquals(7L, matchByMeta)

            val packFolders = listOf(
                com.example.backup.PackFolderSpec(key = "f_funny_1", name = "Funny", colorIndex = 1, sortOrder = 0)
            )
            val resolved = com.example.backup.VoicePackManifestHelper.resolveItemFolders(
                itemFolderKeys = listOf("f_funny_1"),
                itemFolderNames = listOf("Funny", "Squad"),
                packFolders = packFolders
            )
            assertEquals(listOf("Funny", "Squad"), resolved.map { it.name })
            assertEquals(1, resolved.first().colorIndex)

            val msg = com.example.backup.PackImportSummary(
                addedCount = 2,
                replacedCount = 0,
                skippedDuplicateCount = 3,
                foldersCreatedCount = 1,
                folderLinksRestoredCount = 4
            ).toUserMessage()
            assertTrue(msg.contains("New added: 2"))
            assertTrue(msg.contains("Duplicates skipped: 3"))
            assertTrue(msg.contains("Folder links restored: 4"))
        } finally {
            tempAudio.delete()
        }
    }

    @Test
    fun `overlay tab helper filters custom folders and falls back safely when folder deleted`() {
        val c1 = com.example.data.db.SoundCardEntity(
            id = 1L, title = "Pinned Rush", filePath = "/1.wav", format = "WAV", isPinned = true
        )
        val c2 = com.example.data.db.SoundCardEntity(
            id = 2L, title = "Funny Laugh", filePath = "/2.wav", format = "WAV", isPinned = false
        )
        val c3 = com.example.data.db.SoundCardEntity(
            id = 3L, title = "Squad Call", filePath = "/3.wav", format = "WAV", isPinned = false
        )
        val cards = listOf(c1, c2, c3)
        val mapping = mapOf(
            2L to setOf(10L),
            3L to setOf(10L, 20L)
        )

        val ordered = listOf(
            "folder:10",
            com.example.data.repository.FolderTabOrderHelper.KEY_PINNED,
            com.example.data.repository.FolderTabOrderHelper.KEY_ALL_SOUNDS
        )

        // Selected folder stays intact when still present
        assertEquals("folder:10", com.example.data.repository.OverlayTabHelper.resolveActiveTabKey("folder:10", ordered))
        // Deleted folder falls back safely to Pinned
        assertEquals(
            com.example.data.repository.FolderTabOrderHelper.KEY_PINNED,
            com.example.data.repository.OverlayTabHelper.resolveActiveTabKey("folder:999", ordered)
        )

        // Filtering per overlay tab
        assertEquals(
            listOf(1L),
            com.example.data.repository.OverlayTabHelper.filterForTab(
                cards, com.example.data.repository.FolderTabOrderHelper.KEY_PINNED, mapping
            ).map { it.id }
        )
        assertEquals(
            listOf(1L, 2L, 3L),
            com.example.data.repository.OverlayTabHelper.filterForTab(
                cards, com.example.data.repository.FolderTabOrderHelper.KEY_ALL_SOUNDS, mapping
            ).map { it.id }
        )
        assertEquals(
            listOf(2L, 3L),
            com.example.data.repository.OverlayTabHelper.filterForTab(cards, "folder:10", mapping).map { it.id }
        )

        // Accent color helper handles arbitrary/negative indices safely
        assertTrue(com.example.data.repository.OverlayTabHelper.accentHexFor(-1).startsWith("#"))
        assertEquals(
            com.example.data.repository.OverlayTabHelper.accentHexFor(0),
            com.example.data.repository.OverlayTabHelper.accentHexFor(6)
        )
    }

    @Test
    fun `session expiry formatter handles active expiring soon expired blocked and fallback states`() {
        val now = 1_766_000_000_000L
        val utc = java.util.TimeZone.getTimeZone("UTC")

        // 1. Active (> 1h remaining: 2d 5h)
        val activeSession = com.example.auth.AuthSession(
            token = "tok_1",
            credentialCode = "JRS-KEY",
            deviceId = "dev_1",
            issuedAtMillis = now,
            expiresAtMillis = now + (2 * 86_400_000L) + (5 * 3_600_000L),
            durationHours = 53,
            maxDevices = 1
        )
        val active = com.example.auth.SessionExpiryFormatter.format(
            session = activeSession,
            gateStatus = com.example.security.NativeGateStatus.GRANTED,
            nowMillis = now,
            timeZone = utc
        )
        assertEquals(com.example.auth.SessionExpiryState.ACTIVE, active.state)
        assertEquals("2d 5h remaining", active.headline)
        assertTrue(active.detail!!.startsWith("Expires "))

        // 2. Expiring soon (45 minutes left)
        val soonSession = activeSession.copy(expiresAtMillis = now + 45 * 60_000L)
        val soon = com.example.auth.SessionExpiryFormatter.format(
            session = soonSession,
            gateStatus = com.example.security.NativeGateStatus.GRANTED,
            nowMillis = now,
            timeZone = utc
        )
        assertEquals(com.example.auth.SessionExpiryState.EXPIRING_SOON, soon.state)
        assertEquals("45m remaining", soon.headline)

        // 3. Expired (timestamp passed OR native gate reports EXPIRED)
        val expiredByTime = com.example.auth.SessionExpiryFormatter.format(
            session = activeSession.copy(expiresAtMillis = now - 10_000L),
            gateStatus = com.example.security.NativeGateStatus.GRANTED,
            nowMillis = now,
            timeZone = utc
        )
        assertEquals(com.example.auth.SessionExpiryState.EXPIRED, expiredByTime.state)
        assertEquals("Expired", expiredByTime.headline)
        assertTrue(expiredByTime.detail!!.startsWith("Expired on "))

        val expiredByGate = com.example.auth.SessionExpiryFormatter.format(
            session = activeSession,
            gateStatus = com.example.security.NativeGateStatus.EXPIRED,
            nowMillis = now,
            timeZone = utc
        )
        assertEquals(com.example.auth.SessionExpiryState.EXPIRED, expiredByGate.state)
        assertEquals("Expired", expiredByGate.headline)

        // 4. Banned / Blocked
        val banned = com.example.auth.SessionExpiryFormatter.format(
            session = activeSession,
            gateStatus = com.example.security.NativeGateStatus.BANNED,
            nowMillis = now,
            timeZone = utc
        )
        assertEquals(com.example.auth.SessionExpiryState.EXPIRED, banned.state)
        assertEquals("Blocked", banned.headline)

        // 5. Fallback when server omits expiry timestamp
        val noExpirySession = activeSession.copy(expiresAtMillis = null, durationHours = 24)
        val fallback = com.example.auth.SessionExpiryFormatter.format(
            session = noExpirySession,
            gateStatus = com.example.security.NativeGateStatus.GRANTED,
            nowMillis = now,
            timeZone = utc
        )
        assertEquals(com.example.auth.SessionExpiryState.FALLBACK, fallback.state)
        assertEquals("Active session", fallback.headline)
        assertEquals("24h access plan", fallback.detail)

        // 6. Unauthenticated / bypassed state
        val unauth = com.example.auth.SessionExpiryFormatter.format(
            session = null,
            gateStatus = com.example.security.NativeGateStatus.UNAUTHENTICATED,
            nowMillis = now,
            timeZone = utc
        )
        assertEquals(com.example.auth.SessionExpiryState.FALLBACK, unauth.state)
        assertEquals("Session unavailable", unauth.headline)
    }

    @Test
    fun `auth guard blocks unauthenticated expired and banned native gate states`() {
        val ops = TestSecurityCoreOps()
        val sessionManager = com.example.auth.SessionManager(coreOps = ops)
        val guard = com.example.auth.AuthGuard(sessionManager)

        // Bypass attempt with no session committed
        var lockedMsg: String? = null
        assertFalse(guard.requireValidAccessOrLock { lockedMsg = it })
        assertNull(guard.currentSessionOrNull())

        // Start a valid session, then expire it
        val now = System.currentTimeMillis()
        val cfg = com.example.auth.RemoteRuntimeConfig(
            validated = true, banned = false, durationHours = 1, maxDevices = 1, totalSteps = 1, keyPrefix = "JRS"
        )
        val expiredSession = com.example.auth.AuthSession(
            token = "tok_exp",
            credentialCode = "JRS-EXP",
            deviceId = "dev_1",
            issuedAtMillis = now - 7_200_000L,
            expiresAtMillis = now - 1_000L,
            durationHours = 1,
            maxDevices = 1
        )
        assertFalse(sessionManager.startSession(expiredSession, cfg, nowMillis = now))
        assertEquals(com.example.auth.KeyVerifyMessages.EXPIRED_KEY, sessionManager.sessionNotice.value)
        assertFalse(guard.requireValidAccessOrLock { lockedMsg = it })
        assertNull(sessionManager.session.value)

        // Banned session is also rejected immediately before any session state is stored
        val bannedSession = expiredSession.copy(expiresAtMillis = now + 60_000L)
        assertFalse(sessionManager.startSession(bannedSession, cfg.copy(banned = true), nowMillis = now))
        assertEquals(com.example.auth.KeyVerifyMessages.DEVICE_BANNED, sessionManager.sessionNotice.value)
        assertFalse(guard.requireValidAccessOrLock { lockedMsg = it })
        assertNull(sessionManager.session.value)
    }

    @Test
    fun `root audio policy process unwraps InvocationTargetException with null outer message`() {
        val inner = SecurityException("Hidden API access blocked")
        val wrapped = java.lang.reflect.InvocationTargetException(inner)
        // Outer message of InvocationTargetException is null — exact bug from device logs
        assertNull(wrapped.message)
        val formatted = com.example.audio.RootAudioPolicyProcess.formatThrowable(wrapped)
        assertEquals("SecurityException: Hidden API access blocked", formatted)

        val emptyWrapped = java.lang.reflect.InvocationTargetException(IllegalStateException(""))
        assertEquals(
            "IllegalStateException: no detail",
            com.example.audio.RootAudioPolicyProcess.formatThrowable(emptyWrapped)
        )
    }

    @Test
    fun `privilege resolution policy handles temp root and shizuku fallback safely`() {
        // Temp Root / Shizuku mode always allows safe soundboard fallback
        assertTrue(
            com.example.system.PrivilegeResolutionPolicy.shouldUseSoundboardFallback(
                preference = com.example.system.PrivilegeModePreference.SHIZUKU,
                rootGranted = false,
                shizukuRunning = false,
                shizukuGranted = false
            )
        )
        assertTrue(
            com.example.system.PrivilegeResolutionPolicy.shouldUseSoundboardFallback(
                preference = com.example.system.PrivilegeModePreference.SHIZUKU,
                rootGranted = true,
                shizukuRunning = true,
                shizukuGranted = true
            )
        )
        // Permanent Root keeps strict root flow as default
        assertFalse(
            com.example.system.PrivilegeResolutionPolicy.shouldUseSoundboardFallback(
                preference = com.example.system.PrivilegeModePreference.ROOT,
                rootGranted = true,
                shizukuRunning = false,
                shizukuGranted = false
            )
        )
        // Auto-Detect falls back when root is missing
        assertTrue(
            com.example.system.PrivilegeResolutionPolicy.shouldUseSoundboardFallback(
                preference = com.example.system.PrivilegeModePreference.AUTO,
                rootGranted = false,
                shizukuRunning = true,
                shizukuGranted = false
            )
        )
        assertEquals("Temp Root / Shizuku Mode", com.example.system.PrivilegeModePreference.SHIZUKU.displayLabel)
        assertEquals("Permanent Root", com.example.system.PrivilegeModePreference.ROOT.displayLabel)
        assertEquals("Auto-Detect", com.example.system.PrivilegeModePreference.AUTO.displayLabel)
    }

    @Test
    fun `version comparator and force update parser enforce minimum version and https download url`() {
        // Integer versionCode always takes precedence
        assertTrue(com.example.auth.AppVersionComparator.isVersionOutdated(1, "1.0", minCode = 3, minName = "1.2"))
        assertFalse(com.example.auth.AppVersionComparator.isVersionOutdated(3, "1.2", minCode = 3, minName = "1.2"))
        // Semantic fallback handles multi-digit minor versions properly (1.2 < 1.10)
        assertTrue(com.example.auth.AppVersionComparator.isVersionOutdated(1, "1.1", minCode = null, minName = "1.2"))
        assertFalse(com.example.auth.AppVersionComparator.isVersionOutdated(1, "1.10", minCode = null, minName = "1.2"))

        // Explicit forceUpdate: true with valid https download URL
        val explicit = com.example.auth.ForceUpdateParser.parseIfRequired(
            httpCode = 200,
            rawJson = """{"forceUpdate":true,"minVersion":"1.2","minVersionCode":3,"downloadUrl":"https://jrs-ff-voice-server.vercel.app/download/latest.apk","message":"Please update now"}""",
            currentVersionCode = 1,
            currentVersionName = "1.0"
        )!!
        assertTrue(explicit.required)
        assertEquals(3, explicit.minVersionCode)
        assertEquals("1.2", explicit.minVersionName)
        assertEquals("https://jrs-ff-voice-server.vercel.app/download/latest.apk", explicit.downloadUrl)
        assertEquals("Please update now", explicit.message)

        // Unsafe http:// downloadUrl is stripped to null
        val unsafeUrl = com.example.auth.ForceUpdateParser.parseIfRequired(
            httpCode = 426,
            rawJson = """{"downloadUrl":"http://insecure.example.com/app.apk"}""",
            currentVersionCode = 1,
            currentVersionName = "1.0"
        )!!
        assertTrue(unsafeUrl.required)
        assertNull(unsafeUrl.downloadUrl)

        // Server only sends minVersion = "1.2" -> app 1.1 still triggers force update
        val byMinVersion = com.example.auth.ForceUpdateParser.parseIfRequired(
            httpCode = 200,
            rawJson = """{"ok":true,"minVersion":"1.2","download_url":"https://jrs-ff-voice-server.vercel.app/app.apk"}""",
            currentVersionCode = 2,
            currentVersionName = "1.1"
        )!!
        assertTrue(byMinVersion.required)

        // Up-to-date version passes with null
        assertNull(
            com.example.auth.ForceUpdateParser.parseIfRequired(
                httpCode = 200,
                rawJson = """{"ok":true,"forceUpdate":false,"minVersionCode":2,"minVersion":"1.2"}""",
                currentVersionCode = 3,
                currentVersionName = "1.3"
            )
        )
    }

    @Test
    fun `version interceptor sends version metadata and enforcement interceptor wipes session on force update`() {
        val ops = TestSecurityCoreOps()
        val sessionManager = com.example.auth.SessionManager(coreOps = ops)
        val guard = com.example.auth.AuthGuard(sessionManager)

        val activeSession = com.example.auth.AuthSession(
            token = "tok_active",
            credentialCode = "JRS-KEY",
            deviceId = "dev_1",
            issuedAtMillis = System.currentTimeMillis(),
            expiresAtMillis = System.currentTimeMillis() + 60_000L,
            durationHours = 24,
            maxDevices = 1
        )
        sessionManager.startSession(
            activeSession,
            com.example.auth.RemoteRuntimeConfig(
                validated = true, banned = false, durationHours = 24, maxDevices = 1, totalSteps = 1, keyPrefix = "JRS"
            )
        )
        assertTrue(guard.hasValidAccess())

        var capturedUrl = ""
        var capturedCodeHeader: String? = null
        var capturedNameHeader: String? = null
        var capturedUpdate: com.example.auth.ForceUpdateInfo? = null

        val req = com.example.network.ApiRequest(
            url = "https://example.invalid/config",
            method = "GET",
            requiresAuthToken = false,
            deviceId = "dev_1"
        )
        val chain = com.example.network.RealNetworkChain(
            interceptors = listOf(
                com.example.network.AppVersionInterceptor(versionCode = 1, versionName = "1.0"),
                com.example.network.SessionEnforcementInterceptor(
                    sessionManager = sessionManager,
                    coreOps = ops,
                    versionCode = 1,
                    versionName = "1.0",
                    onForceUpdateRequired = { capturedUpdate = it },
                    onSessionInvalidated = {}
                )
            ),
            index = 0,
            request = req
        ) { forwarded ->
            capturedUrl = forwarded.url
            capturedCodeHeader = forwarded.headers["X-App-Version-Code"]
            capturedNameHeader = forwarded.headers["X-App-Version-Name"]
            com.example.network.ApiResponse(
                httpCode = 200,
                body = """{"forceUpdate":true,"minVersionCode":3,"minVersion":"1.2","downloadUrl":"https://example.invalid/update.apk"}"""
            )
        }

        chain.proceed(req)
        assertEquals("1", capturedCodeHeader)
        assertEquals("1.0", capturedNameHeader)
        assertTrue(capturedUrl.contains("versionCode=1"))
        assertTrue(capturedUrl.contains("versionName=1.0"))
        assertFalse(guard.hasValidAccess())
        assertNull(sessionManager.currentTokenOrNull())
        assertEquals("1.2", capturedUpdate?.minVersionName)

        val injected = com.example.auth.AppVersionPayloadHelper.injectVersionIntoJsonBody(
            """{"action":"verifyKey"}""",
            versionCode = 2,
            versionName = "1.1"
        )!!
        assertTrue(injected.contains("\"versionCode\":2"))
        assertTrue(injected.contains("\"versionName\":\"1.1\""))
    }

    @Test
    fun `voice pack manager enforces jrsff extension strictly and rejects isfile`() {
        assertTrue(com.example.backup.VoicePackManager.isSupportedJrsffName("squad_pack.jrsff"))
        assertTrue(com.example.backup.VoicePackManager.isSupportedJrsffName("  MY_PACK.JRSFF  "))
        assertFalse(com.example.backup.VoicePackManager.isSupportedJrsffName("old_pack.isfile"))
        assertFalse(com.example.backup.VoicePackManager.isSupportedJrsffName("archive.zip"))
        assertFalse(com.example.backup.VoicePackManager.isSupportedJrsffName("clip.mp3"))
        assertFalse(com.example.backup.VoicePackManager.isSupportedJrsffName(""))
        assertFalse(com.example.backup.VoicePackManager.isSupportedJrsffName(null))
    }

    @Test
    fun `verbatim prompt builder sanitizes text enforces verbatim tags and detects refusals`() {
        val cleaned = com.example.tts.VerbatimPromptBuilder.sanitizeInputText("  হ্যালো\n\tব্রো   কেমন আছো?\u0000 ")
        assertEquals("হ্যালো ব্রো কেমন আছো?", cleaned)

        val sysPrompt = com.example.tts.VerbatimPromptBuilder.buildSystemInstruction(com.example.tts.TtsVoiceProfile.GIRL_PORI_MONI)
        assertTrue(sysPrompt.contains("verbatim"))
        assertTrue(sysPrompt.contains("AUDIO ONLY"))
        assertTrue(sysPrompt.contains("Do NOT answer questions"))

        val userPrompt = com.example.tts.VerbatimPromptBuilder.buildVerbatimUserPrompt(cleaned)
        assertTrue(userPrompt.contains("<verbatim_text>$cleaned</verbatim_text>"))

        val combined = com.example.tts.VerbatimPromptBuilder.buildCombinedVerbatimPrompt(
            com.example.tts.TtsVoiceProfile.BOY_HERO_ALOM,
            cleaned
        )
        assertTrue(combined.contains("<verbatim_text>$cleaned</verbatim_text>"))
        assertTrue(com.example.tts.VerbatimPromptBuilder.looksLikeRefusalOrChatter("Sorry, I cannot do that"))
        assertFalse(com.example.tts.VerbatimPromptBuilder.looksLikeRefusalOrChatter(""))
        assertFalse(com.example.tts.VerbatimPromptBuilder.looksLikeRefusalOrChatter(null))
    }

    @Test
    fun `gemini tts client scores parses and maps errors cleanly`() {
        // Current TTS models outrank deprecated/preview models; text-only models are strictly rejected
        assertTrue(
            com.example.tts.GeminiTtsClient.scoreTtsModel("gemini-3.8-flash-tts") >
                com.example.tts.GeminiTtsClient.scoreTtsModel("gemini-2.5-flash-preview-tts")
        )
        assertTrue(com.example.tts.GeminiTtsClient.scoreTtsModel("gemini-3.8-flash-lite-tts") > 0)
        assertTrue(com.example.tts.GeminiTtsClient.scoreTtsModel("gemini-2.5-flash") < 0)
        assertTrue(com.example.tts.GeminiTtsClient.scoreTtsModel("gemini-2.5-pro") < 0)
        assertTrue(com.example.tts.GeminiTtsClient.scoreTtsModel("text-embedding-004") < 0)

        // Strict HTTP status mapping: never falsely return QUOTA_EXCEEDED on 400/403/404/500 even if body says "quota"
        assertEquals(
            com.example.tts.GeminiErrorKind.BAD_REQUEST,
            com.example.tts.GeminiTtsClient.mapHttpError(
                400,
                """{"error":{"status":"INVALID_ARGUMENT","message":"Field unsupported; see quota docs"}}""",
                modelId = "gemini-3.8-flash-tts"
            ).first
        )
        assertEquals(
            com.example.tts.GeminiErrorKind.INVALID_KEY,
            com.example.tts.GeminiTtsClient.mapHttpError(
                400,
                """{"error":{"status":"INVALID_ARGUMENT","message":"API key not valid. Please pass a valid API key."}}"""
            ).first
        )
        assertEquals(
            com.example.tts.GeminiErrorKind.INVALID_KEY,
            com.example.tts.GeminiTtsClient.mapHttpError(401, """{"error":{"status":"UNAUTHENTICATED","message":"Invalid key"}}""").first
        )
        assertEquals(
            com.example.tts.GeminiErrorKind.PERMISSION_DENIED,
            com.example.tts.GeminiTtsClient.mapHttpError(403, """{"error":{"status":"PERMISSION_DENIED","message":"API disabled; quota unavailable"}}""").first
        )
        assertEquals(
            com.example.tts.GeminiErrorKind.QUOTA_EXCEEDED,
            com.example.tts.GeminiTtsClient.mapHttpError(429, """{"error":{"status":"RESOURCE_EXHAUSTED","message":"Rate limit exceeded"}}""").first
        )
        assertEquals(
            com.example.tts.GeminiErrorKind.MODEL_UNAVAILABLE,
            com.example.tts.GeminiTtsClient.mapHttpError(404, """{"error":{"status":"NOT_FOUND","message":"not found"}}""").first
        )
        assertEquals(
            com.example.tts.GeminiErrorKind.SERVER_ERROR,
            com.example.tts.GeminiTtsClient.mapHttpError(500, """{"error":{"status":"INTERNAL","message":"Internal error; check quota"}}""").first
        )
        assertEquals(
            com.example.tts.GeminiErrorKind.SERVER_ERROR,
            com.example.tts.GeminiTtsClient.mapHttpError(503, """{"error":{"status":"UNAVAILABLE","message":"unavailable"}}""").first
        )

        // Retry policy: transient 5xx/network only — never retry 400/401/403/404/429
        assertTrue(com.example.tts.GeminiTtsClient.isTransientError(com.example.tts.GeminiErrorKind.SERVER_ERROR, 500))
        assertTrue(com.example.tts.GeminiTtsClient.isTransientError(com.example.tts.GeminiErrorKind.SERVER_ERROR, 503))
        assertTrue(com.example.tts.GeminiTtsClient.isTransientError(com.example.tts.GeminiErrorKind.NETWORK_TIMEOUT, 0))
        assertFalse(com.example.tts.GeminiTtsClient.isTransientError(com.example.tts.GeminiErrorKind.BAD_REQUEST, 400))
        assertFalse(com.example.tts.GeminiTtsClient.isTransientError(com.example.tts.GeminiErrorKind.INVALID_KEY, 401))
        assertFalse(com.example.tts.GeminiTtsClient.isTransientError(com.example.tts.GeminiErrorKind.PERMISSION_DENIED, 403))
        assertFalse(com.example.tts.GeminiTtsClient.isTransientError(com.example.tts.GeminiErrorKind.MODEL_UNAVAILABLE, 404))
        assertFalse(com.example.tts.GeminiTtsClient.isTransientError(com.example.tts.GeminiErrorKind.QUOTA_EXCEEDED, 429))

        assertEquals("Gemini TTS (gemini-3.8-flash-tts)", com.example.tts.GeminiTtsClient.formatEngineLabel("models/gemini-3.8-flash-tts"))

        // Deterministic voice bindings for all 3 profiles: 2 Female (Kore, Aoede) + 1 Male (Charon)
        val girlA = com.example.tts.TtsVoiceProfile.GIRL_PORI_MONI
        val girlB = com.example.tts.TtsVoiceProfile.GIRL_TISHA_SOFT
        val boy = com.example.tts.TtsVoiceProfile.BOY_HERO_ALOM
        assertEquals(3, com.example.tts.TtsVoiceProfile.entries.size)
        assertEquals(2, com.example.tts.TtsVoiceProfile.entries.count { it.expectedGender == com.example.tts.VoiceGender.FEMALE })
        assertEquals(1, com.example.tts.TtsVoiceProfile.entries.count { it.expectedGender == com.example.tts.VoiceGender.MALE })
        assertEquals("পরি মনি (Girl 1)", girlA.displayName)
        assertEquals("তিশা (Girl 2)", girlB.displayName)
        assertEquals("হিরো আলম (Boy)", boy.displayName)
        assertEquals("Kore", girlA.geminiVoiceName)
        assertEquals("Aoede", girlB.geminiVoiceName)
        assertEquals("Charon", boy.geminiVoiceName)
        assertEquals(3, setOf(girlA.geminiVoiceName, girlB.geminiVoiceName, boy.geminiVoiceName).size)
        repeat(5) {
            assertEquals("Kore", com.example.tts.TtsVoiceProfile.boundVoiceNameFor(girlA))
            assertEquals("Aoede", com.example.tts.TtsVoiceProfile.boundVoiceNameFor(girlB))
            assertEquals("Charon", com.example.tts.TtsVoiceProfile.boundVoiceNameFor(boy))
        }
        // Legacy key migration remains deterministic & never crosses gender
        assertEquals(girlA, com.example.tts.TtsVoiceProfile.fromKey("girl_jannat"))
        assertEquals(girlB, com.example.tts.TtsVoiceProfile.fromKey("girl_maya"))
        assertEquals(girlB, com.example.tts.TtsVoiceProfile.fromKey("girl_tisha"))
        assertEquals(boy, com.example.tts.TtsVoiceProfile.fromKey("boy_jakariya"))
        assertEquals(boy, com.example.tts.TtsVoiceProfile.fromKey("boy_male_b"))
        // Offline TTS fallback pitch & rate remain fixed per profile
        assertEquals(1.22f, girlA.androidFallbackPitch, 0.0001f)
        assertEquals(1.00f, girlA.androidFallbackRate, 0.0001f)
        assertEquals(1.32f, girlB.androidFallbackPitch, 0.0001f)
        assertEquals(0.96f, girlB.androidFallbackRate, 0.0001f)
        assertEquals(0.88f, boy.androidFallbackPitch, 0.0001f)
        assertEquals(0.99f, boy.androidFallbackRate, 0.0001f)
    }

    @Test
    fun `tts audio cache bridge wraps raw pcm into valid riff wav and masks keys safely`() {
        assertEquals(24000, com.example.tts.TtsAudioCacheBridge.parseSampleRateFromMime("audio/L16;rate=24000"))
        assertEquals(16000, com.example.tts.TtsAudioCacheBridge.parseSampleRateFromMime("audio/pcm; rate=16000"))
        assertEquals(24000, com.example.tts.TtsAudioCacheBridge.parseSampleRateFromMime(null))

        val pcm = ByteArray(4800) { (it % 127).toByte() }
        assertFalse(com.example.tts.TtsAudioCacheBridge.isAlreadyWavContainer(pcm))
        val wav = com.example.tts.TtsAudioCacheBridge.wrapPcm16MonoToWav(pcm, sampleRate = 24000)
        assertTrue(com.example.tts.TtsAudioCacheBridge.isAlreadyWavContainer(wav))
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))

        assertEquals("", com.example.tts.GeminiKeyStorage.maskApiKey(""))
        assertEquals("••••••••", com.example.tts.GeminiKeyStorage.maskApiKey("short"))
        assertEquals("AIza••••••9xyz", com.example.tts.GeminiKeyStorage.maskApiKey("AIzaSyDummyKey1234569xyz"))
    }

    @Test
    fun `strict single voice locking enforces gender canonical ids and binding validation`() {
        val girlA = com.example.tts.TtsVoiceProfile.GIRL_PORI_MONI
        val girlB = com.example.tts.TtsVoiceProfile.GIRL_TISHA_SOFT
        val boy = com.example.tts.TtsVoiceProfile.BOY_HERO_ALOM

        assertEquals(com.example.tts.VoiceGender.FEMALE, girlA.expectedGender)
        assertEquals(com.example.tts.VoiceGender.FEMALE, girlB.expectedGender)
        assertEquals(com.example.tts.VoiceGender.MALE, boy.expectedGender)

        assertEquals(girlA, com.example.tts.TtsVoiceProfile.canonicalProfileForId("girl_pori_moni"))
        assertEquals(girlB, com.example.tts.TtsVoiceProfile.canonicalProfileForId("girl_tisha"))
        assertEquals(girlB, com.example.tts.TtsVoiceProfile.canonicalProfileForId("girl_maya"))
        assertEquals(boy, com.example.tts.TtsVoiceProfile.canonicalProfileForId("boy_hero_alom"))
        assertEquals(boy, com.example.tts.TtsVoiceProfile.canonicalProfileForId("boy_male_b"))
        assertEquals(girlA, com.example.tts.TtsVoiceProfile.canonicalProfileForId("পরি মনি (Girl 1)"))

        assertTrue(com.example.tts.TtsVoiceProfile.isVoiceBindingValid(girlA, "Kore"))
        assertFalse(com.example.tts.TtsVoiceProfile.isVoiceBindingValid(girlA, "Aoede"))
        assertFalse(com.example.tts.TtsVoiceProfile.isVoiceBindingValid(girlA, "Charon"))
        assertTrue(com.example.tts.TtsVoiceProfile.isVoiceBindingValid(girlB, "Aoede"))
        assertFalse(com.example.tts.TtsVoiceProfile.isVoiceBindingValid(girlB, "Kore"))
        assertFalse(com.example.tts.TtsVoiceProfile.isVoiceBindingValid(girlB, "Charon"))
        assertTrue(com.example.tts.TtsVoiceProfile.isVoiceBindingValid(boy, "Charon"))
        assertFalse(com.example.tts.TtsVoiceProfile.isVoiceBindingValid(boy, "Kore"))
        assertFalse(com.example.tts.TtsVoiceProfile.isVoiceBindingValid(boy, "Aoede"))

        val voices = listOf(
            com.example.tts.TtsAudioCacheBridge.OfflineVoiceDescriptor(
                name = "bn-bd-x-bnm-local",
                language = "bn",
                country = "BD",
                isNetworkRequired = false,
                quality = 500,
                features = setOf("gender=male")
            ),
            com.example.tts.TtsAudioCacheBridge.OfflineVoiceDescriptor(
                name = "bn-bd-x-bnc-local",
                language = "bn",
                country = "BD",
                isNetworkRequired = false,
                quality = 450,
                features = setOf("gender=female")
            ),
            com.example.tts.TtsAudioCacheBridge.OfflineVoiceDescriptor(
                name = "bn-bd-x-bnd-local",
                language = "bn",
                country = "BD",
                isNetworkRequired = false,
                quality = 400,
                features = setOf("gender=female")
            )
        )

        repeat(5) {
            val pickedGirlA = com.example.tts.TtsAudioCacheBridge.pickLockedOfflineVoiceCandidate(
                candidates = voices,
                targetLang = "bn",
                targetCountry = "BD",
                expectedGender = com.example.tts.VoiceGender.FEMALE,
                variantIndex = girlA.offlineVariantIndex
            )
            val pickedGirlB = com.example.tts.TtsAudioCacheBridge.pickLockedOfflineVoiceCandidate(
                candidates = voices,
                targetLang = "bn",
                targetCountry = "BD",
                expectedGender = com.example.tts.VoiceGender.FEMALE,
                variantIndex = girlB.offlineVariantIndex
            )
            val pickedBoy = com.example.tts.TtsAudioCacheBridge.pickLockedOfflineVoiceCandidate(
                candidates = voices,
                targetLang = "bn",
                targetCountry = "BD",
                expectedGender = com.example.tts.VoiceGender.MALE,
                variantIndex = boy.offlineVariantIndex
            )
            assertEquals("bn-bd-x-bnc-local", pickedGirlA?.name)
            assertEquals("bn-bd-x-bnd-local", pickedGirlB?.name)
            assertEquals("bn-bd-x-bnm-local", pickedBoy?.name)
        }

        // Strict opposite-gender rejection: return null if only opposite-gender voices exist
        val femaleOnly = voices.filter { it.features.contains("gender=female") }
        val maleOnly = voices.filter { it.features.contains("gender=male") }
        assertNull(
            com.example.tts.TtsAudioCacheBridge.pickLockedOfflineVoiceCandidate(
                candidates = femaleOnly,
                targetLang = "bn",
                targetCountry = "BD",
                expectedGender = com.example.tts.VoiceGender.MALE,
                variantIndex = 0
            )
        )
        assertNull(
            com.example.tts.TtsAudioCacheBridge.pickLockedOfflineVoiceCandidate(
                candidates = maleOnly,
                targetLang = "bn",
                targetCountry = "BD",
                expectedGender = com.example.tts.VoiceGender.FEMALE,
                variantIndex = 0
            )
        )
    }

    @Test
    fun `persistent fallback hmac device id is deterministic across clear data and recents invalidates session`() {
        val id1 = com.example.auth.DeviceFingerprint.computeFallbackHmacDeviceId(
            board = "taro",
            brand = "vivo",
            device = "PD2324",
            hardware = "qcom",
            model = "I2223",
            manufacturer = "vivo",
            androidId = "a1b2c3d4e5f60708"
        )
        val id2 = com.example.auth.DeviceFingerprint.computeFallbackHmacDeviceId(
            board = " TARO ",
            brand = "VIVO",
            device = "pd2324",
            hardware = "QCOM",
            model = "i2223",
            manufacturer = "Vivo",
            androidId = "A1B2C3D4E5F60708"
        )
        assertEquals(64, id1.length)
        assertEquals(id1, id2)

        val emptyHashOps = object : com.example.security.SecurityCoreOps by TestSecurityCoreOps() {
            override fun computeDeviceHash(
                board: String?,
                brand: String?,
                device: String?,
                hardware: String?,
                model: String?,
                manufacturer: String?,
                androidId: String?
            ): String = ""
        }
        val fallbackWhenNativeEmpty = com.example.auth.DeviceFingerprint.computeHardwareHash(
            board = "taro",
            brand = "vivo",
            device = "PD2324",
            hardware = "qcom",
            model = "I2223",
            manufacturer = "vivo",
            androidId = "a1b2c3d4e5f60708",
            ops = emptyHashOps
        )
        assertEquals(id1, fallbackWhenNativeEmpty)

        var persistedFlag: Boolean? = null
        val ops = TestSecurityCoreOps()
        val sessionManager = com.example.auth.SessionManager(
            coreOps = ops,
            onRequireReauthChanged = { required -> persistedFlag = required }
        )
        assertTrue(sessionManager.requireReauthOnNextOpen.value)
        assertFalse(sessionManager.activeSessionVerified.value)

        val now = 1_700_000_000_000L
        sessionManager.startSession(
            session = com.example.auth.AuthSession(
                token = "tok_test_valid",
                credentialCode = "JRS-TEST-1234",
                deviceId = id1,
                issuedAtMillis = now,
                expiresAtMillis = now + 3_600_000L,
                durationHours = 1,
                maxDevices = 1
            ),
            config = com.example.auth.RemoteRuntimeConfig(
                validated = true,
                banned = false,
                durationHours = 1,
                maxDevices = 1,
                totalSteps = 1,
                keyPrefix = "JRS-"
            ),
            nowMillis = now
        )
        assertTrue(sessionManager.activeSessionVerified.value)
        assertFalse(sessionManager.requireReauthOnNextOpen.value)
        assertEquals(false, persistedFlag)
        assertTrue(sessionManager.isCurrentlyAuthorized(now))

        sessionManager.invalidateForTaskRemoved()
        assertFalse(sessionManager.activeSessionVerified.value)
        assertTrue(sessionManager.requireReauthOnNextOpen.value)
        assertEquals(true, persistedFlag)
        assertFalse(sessionManager.isCurrentlyAuthorized(now))
        assertEquals(com.example.security.NativeGateStatus.UNAUTHENTICATED, sessionManager.checkAccessGate(now))
        assertNull(sessionManager.currentTokenOrNull(now))
    }

    @Test
    fun `root audio parser handles selinux modes and audio service check output`() {
        assertEquals("Enforcing", com.example.system.RootAudioParser.parseSelinuxMode("Enforcing\n"))
        assertEquals("Permissive", com.example.system.RootAudioParser.parseSelinuxMode("permissive"))
        assertEquals("Disabled", com.example.system.RootAudioParser.parseSelinuxMode("Disabled"))
        assertEquals("Unknown", com.example.system.RootAudioParser.parseSelinuxMode(""))

        assertTrue(com.example.system.RootAudioParser.parseAudioServiceFound("Service audio: found"))
        assertFalse(com.example.system.RootAudioParser.parseAudioServiceFound("Service audio: not found"))
        assertFalse(com.example.system.RootAudioParser.parseAudioServiceFound(""))
    }

    @Test
    fun `shizuku rebind backoff policy increases delays deterministically and clamps attempts`() {
        assertEquals(2_000L, com.example.system.ShizukuRebindBackoffPolicy.delayMsForAttempt(0))
        assertEquals(2_000L, com.example.system.ShizukuRebindBackoffPolicy.delayMsForAttempt(1))
        assertEquals(4_500L, com.example.system.ShizukuRebindBackoffPolicy.delayMsForAttempt(2))
        assertEquals(9_000L, com.example.system.ShizukuRebindBackoffPolicy.delayMsForAttempt(3))
        assertEquals(18_000L, com.example.system.ShizukuRebindBackoffPolicy.delayMsForAttempt(4))
        assertEquals(18_000L, com.example.system.ShizukuRebindBackoffPolicy.delayMsForAttempt(99))
    }

    @Test
    fun `diagnostic logger redacts secrets and detects aggressive oem roms accurately`() {
        val raw = "Failed AIzaSySecretKey1234567890 with Bearer tok_abcdefghijklmnop and x-auth-token: supersecret"
        val clean = com.example.system.DiagnosticLogger.sanitize(raw)
        assertFalse(clean.contains("AIzaSySecretKey1234567890"))
        assertFalse(clean.contains("tok_abcdefghijklmnop"))
        assertFalse(clean.contains("supersecret"))
        assertTrue(clean.contains("[REDACTED_KEY]"))
        assertTrue(clean.contains("[REDACTED]"))

        assertTrue(com.example.system.DiagnosticLogger.isAggressiveOemRom("vivo", "iQOO", "PD2324F_Funtouch"))
        assertTrue(com.example.system.DiagnosticLogger.isAggressiveOemRom("Xiaomi", "Redmi", "HyperOS"))
        assertFalse(com.example.system.DiagnosticLogger.isAggressiveOemRom("Google", "google", "AP4A.250105.002"))
    }

    @Test
    fun `looper fallback policy selects safe strategy and classifies mQueue NPE accurately`() {
        assertEquals(
            com.example.audio.LooperInitStrategy.REUSE_MAIN_LOOPER,
            com.example.audio.LooperFallbackPolicy.chooseStrategy(
                hasMainLooper = true,
                hasThreadLooper = true
            )
        )
        assertEquals(
            com.example.audio.LooperInitStrategy.PREPARE_THREAD_LOOPER,
            com.example.audio.LooperFallbackPolicy.chooseStrategy(
                hasMainLooper = true,
                hasThreadLooper = false
            )
        )
        assertEquals(
            com.example.audio.LooperInitStrategy.PREPARE_MAIN_LOOPER,
            com.example.audio.LooperFallbackPolicy.chooseStrategy(
                hasMainLooper = false,
                hasThreadLooper = false
            )
        )
        assertEquals(
            com.example.audio.LooperInitStrategy.PREPARE_MAIN_LOOPER,
            com.example.audio.LooperFallbackPolicy.chooseStrategy(
                hasMainLooper = false,
                hasThreadLooper = true
            )
        )

        val pocoAndroid12Error =
            "systemMain=NullPointerException: Attempt to read from field 'android.os.MessageQueue android.os.Looper.mQueue' on a null object reference in method 'void android.os.Handler.<init>(android.os.Looper, android.os.Handler\$Callback, boolean)'"
        assertTrue(com.example.audio.LooperFallbackPolicy.isLooperMQueueNpe(pocoAndroid12Error))
        assertFalse(com.example.audio.LooperFallbackPolicy.isLooperMQueueNpe("Permission denied"))

        val classified = com.example.audio.LooperFallbackPolicy.classifyContextFailure(pocoAndroid12Error)
        assertTrue(classified.contains("Looper", ignoreCase = true))
        assertTrue(classified.contains("mQueue", ignoreCase = true))

        val genericClassified = com.example.audio.LooperFallbackPolicy.classifyContextFailure("SecurityException: binder blocked")
        assertEquals("SELinux/binder denied context access", genericClassified)
    }

    @Test
    fun `su readiness backoff policy uses 250ms 500ms 1000ms delays and stops on grant or max attempts`() {
        assertEquals(3, com.example.system.SuReadinessBackoffPolicy.MAX_ATTEMPTS)
        assertEquals(250L, com.example.system.SuReadinessBackoffPolicy.delayMsForAttempt(0))
        assertEquals(250L, com.example.system.SuReadinessBackoffPolicy.delayMsForAttempt(1))
        assertEquals(500L, com.example.system.SuReadinessBackoffPolicy.delayMsForAttempt(2))
        assertEquals(1_000L, com.example.system.SuReadinessBackoffPolicy.delayMsForAttempt(3))
        assertEquals(1_000L, com.example.system.SuReadinessBackoffPolicy.delayMsForAttempt(99))

        assertTrue(com.example.system.SuReadinessBackoffPolicy.shouldRetry(attemptIndexZeroBased = 0, maxAttempts = 3, granted = false))
        assertTrue(com.example.system.SuReadinessBackoffPolicy.shouldRetry(attemptIndexZeroBased = 1, maxAttempts = 3, granted = false))
        assertFalse(com.example.system.SuReadinessBackoffPolicy.shouldRetry(attemptIndexZeroBased = 2, maxAttempts = 3, granted = false))
        assertFalse(com.example.system.SuReadinessBackoffPolicy.shouldRetry(attemptIndexZeroBased = 0, maxAttempts = 3, granted = true))
        assertFalse(com.example.system.SuReadinessBackoffPolicy.shouldRetry(attemptIndexZeroBased = -1, maxAttempts = 3, granted = false))
    }

    @Test
    fun `compact font scale guard clamps extreme accessibility scales while keeping readability`() {
        assertEquals(1.0f, com.example.ui.theme.clampCompactFontScale(1.0f), 0.0001f)
        assertEquals(1.15f, com.example.ui.theme.clampCompactFontScale(1.15f), 0.0001f)
        assertEquals(1.15f, com.example.ui.theme.clampCompactFontScale(1.45f), 0.0001f)
        assertEquals(1.15f, com.example.ui.theme.clampCompactFontScale(2.0f), 0.0001f)
        assertEquals(0.85f, com.example.ui.theme.clampCompactFontScale(0.6f), 0.0001f)
        assertEquals(1.0f, com.example.ui.theme.clampCompactFontScale(Float.NaN), 0.0001f)
    }

    @Test
    fun `root audio parser resolveRouteMode prevents false positives when binder audioService apkPath or tinyplay missing`() {
        // Complete requirements -> ROOT_AUDIOPOLICY
        assertEquals(
            com.example.system.VoiceChatRouteMode.ROOT_AUDIOPOLICY,
            com.example.system.RootAudioParser.resolveRouteMode(
                appProcessReady = true,
                apkPathPresent = true,
                binderReady = true,
                audioServiceReady = true,
                loopbackCardIndex = null,
                tinyplayAvailable = false
            )
        )

        // Missing binder -> must NOT report ROOT_AUDIOPOLICY
        assertEquals(
            com.example.system.VoiceChatRouteMode.SPEAKER_FALLBACK,
            com.example.system.RootAudioParser.resolveRouteMode(
                appProcessReady = true,
                apkPathPresent = true,
                binderReady = false,
                audioServiceReady = true,
                loopbackCardIndex = null,
                tinyplayAvailable = false
            )
        )

        // Missing AudioService -> must NOT report ROOT_AUDIOPOLICY
        assertEquals(
            com.example.system.VoiceChatRouteMode.SPEAKER_FALLBACK,
            com.example.system.RootAudioParser.resolveRouteMode(
                appProcessReady = true,
                apkPathPresent = true,
                binderReady = true,
                audioServiceReady = false,
                loopbackCardIndex = null,
                tinyplayAvailable = false
            )
        )

        // Missing apkPath -> falls back to ALSA_LOOPBACK only when both card and tinyplay exist
        assertEquals(
            com.example.system.VoiceChatRouteMode.ALSA_LOOPBACK,
            com.example.system.RootAudioParser.resolveRouteMode(
                appProcessReady = true,
                apkPathPresent = false,
                binderReady = true,
                audioServiceReady = true,
                loopbackCardIndex = 2,
                tinyplayAvailable = true
            )
        )

        // Loopback card present without tinyplay -> SPEAKER_FALLBACK (no false positive)
        assertEquals(
            com.example.system.VoiceChatRouteMode.SPEAKER_FALLBACK,
            com.example.system.RootAudioParser.resolveRouteMode(
                appProcessReady = false,
                apkPathPresent = true,
                binderReady = false,
                audioServiceReady = false,
                loopbackCardIndex = 2,
                tinyplayAvailable = false
            )
        )
    }

    @Test
    fun `shizuku service status exposes exact Running Binder Died and Stopped labels`() {
        val running = com.example.system.ShizukuServiceStatus(
            isRunning = true,
            isPermissionGranted = true,
            isBinderDead = false
        )
        assertEquals("Running", running.serviceStatusLabel)
        assertEquals("Permission Granted", running.permissionStatusLabel)

        val binderDied = com.example.system.ShizukuServiceStatus(
            isRunning = false,
            isPermissionGranted = false,
            isBinderDead = true
        )
        assertEquals("Binder Died", binderDied.serviceStatusLabel)
        assertEquals("Binder Died — Tap to Retry", binderDied.permissionStatusLabel)

        val stopped = com.example.system.ShizukuServiceStatus(
            isRunning = false,
            isPermissionGranted = false,
            isBinderDead = false
        )
        assertEquals("Stopped", stopped.serviceStatusLabel)
        assertEquals("Service Stopped", stopped.permissionStatusLabel)
    }

    @Test
    fun `native integrity and gate enums fail closed on unknown codes`() {
        assertEquals(
            com.example.security.NativeIntegrityStatus.UNAVAILABLE,
            com.example.security.NativeIntegrityStatus.fromCode(99)
        )
        assertEquals(
            com.example.security.NativeIntegrityStatus.PACKAGE_MISMATCH,
            com.example.security.NativeIntegrityStatus.fromCode(1)
        )
        assertEquals(
            com.example.security.NativeIntegrityStatus.SIGNATURE_MISMATCH,
            com.example.security.NativeIntegrityStatus.fromCode(2)
        )
        assertEquals(
            com.example.security.NativeIntegrityStatus.TAMPER_DETECTED,
            com.example.security.NativeIntegrityStatus.fromCode(3)
        )
        assertFalse(com.example.security.NativeIntegrityStatus.SIGNATURE_MISMATCH.isOk)
        assertTrue(com.example.security.NativeIntegrityStatus.VERIFIED.isOk)

        assertEquals(
            com.example.security.NativeGateStatus.TAMPERED,
            com.example.security.NativeGateStatus.fromCode(4)
        )
        assertEquals(
            com.example.security.NativeGateStatus.TAMPERED,
            com.example.security.NativeGateStatus.fromCode(-777)
        )
    }

    @Test
    fun `session manager and auth guard fail closed on tamper signature mismatch and clock rollback`() {
        val ops = TestSecurityCoreOps()
        val sessionManager = com.example.auth.SessionManager(coreOps = ops)
        val authGuard = com.example.auth.AuthGuard(sessionManager)
        val now = 1_766_000_000_000L

        val cfg = com.example.auth.RemoteRuntimeConfig(
            validated = true,
            banned = false,
            durationHours = 24,
            maxDevices = 1,
            totalSteps = 6,
            keyPrefix = "JRS"
        )
        val validSession = com.example.auth.AuthSession(
            token = "tok_sec_212",
            credentialCode = "JRS-212",
            deviceId = "dev_212",
            issuedAtMillis = now,
            expiresAtMillis = now + 86_400_000L,
            durationHours = 24,
            maxDevices = 1
        )

        // Normal valid session commits and passes
        assertTrue(sessionManager.startSession(validSession, cfg, nowMillis = now))
        assertTrue(sessionManager.isCurrentlyAuthorized(now + 1_000L))
        assertEquals("tok_sec_212", sessionManager.currentTokenOrNull(now + 1_000L))

        // Clock rollback behind issuance is rejected by the native-modeled guard
        assertEquals(
            com.example.security.NativeGateStatus.EXPIRED,
            sessionManager.checkAccessGate(now - 120_000L)
        )

        // Simulated signature mismatch locks gate closed and refuses new commits
        ops.simulateIntegrityFailure(com.example.security.NativeIntegrityStatus.SIGNATURE_MISMATCH)
        assertEquals(
            com.example.security.NativeGateStatus.TAMPERED,
            sessionManager.checkAccessGate(now)
        )
        assertNull(sessionManager.currentTokenOrNull(now))
        assertFalse(sessionManager.startSession(validSession, cfg))

        var lockedReason: String? = null
        assertFalse(authGuard.requireValidAccessOrLock { lockedReason = it })
        assertEquals(com.example.auth.KeyVerifyMessages.INTEGRITY_FAILED, lockedReason)

        // Formatter handles TAMPERED without crashing
        val display = com.example.auth.SessionExpiryFormatter.format(
            session = validSession,
            gateStatus = com.example.security.NativeGateStatus.TAMPERED,
            nowMillis = now
        )
        assertEquals(com.example.auth.SessionExpiryState.EXPIRED, display.state)
        assertEquals("Integrity Failed", display.headline)
    }

    @Test
    fun `login payload keeps key device_id package app_version and auth routing works without signature pinning`() {
        val ops = TestSecurityCoreOps()
        assertFalse(ops.isSignaturePinned())
        val sessionManager = com.example.auth.SessionManager(coreOps = ops)
        assertTrue(sessionManager.verifyAppIntegrity(context = null, allowDebuggable = false).isOk)

        val rawPayload = ops.buildVerifyPayload("JRS-KEY-1234", "dev_hash_xyz")
        val req = com.example.network.ApiRequest(
            url = "https://example.invalid/api/index",
            method = "POST",
            body = rawPayload,
            requiresAuthToken = false,
            deviceId = "dev_hash_xyz"
        )
        var forwardedBody = ""
        var forwardedPackageHeader: String? = null
        val chain = com.example.network.RealNetworkChain(
            interceptors = listOf(
                com.example.network.AppVersionInterceptor(
                    versionCode = 4,
                    versionName = "2.1.2",
                    packageName = "com.jrs.ffvoice"
                ),
                com.example.network.AuthTokenInterceptor(sessionManager, ops)
            ),
            index = 0,
            request = req
        ) { forwarded ->
            forwardedBody = forwarded.body.orEmpty()
            forwardedPackageHeader = forwarded.headers["X-App-Package"]
            com.example.network.ApiResponse(httpCode = 200, body = """{"ok":true,"valid":true,"token":"tok_ok"}""")
        }

        val resp = chain.proceed(req)
        assertEquals(200, resp.httpCode)
        assertEquals("com.jrs.ffvoice", forwardedPackageHeader)
        assertTrue(forwardedBody.contains("\"action\":\"verify_key\""))
        assertTrue(forwardedBody.contains("\"key\":\"JRS-KEY-1234\""))
        assertTrue(forwardedBody.contains("\"code\":\"JRS-KEY-1234\""))
        assertTrue(forwardedBody.contains("\"device_hash\":\"dev_hash_xyz\""))
        assertTrue(forwardedBody.contains("\"deviceId\":\"dev_hash_xyz\""))
        assertTrue(forwardedBody.contains("\"device_id\":\"dev_hash_xyz\""))
        assertTrue(forwardedBody.contains("\"package\":\"com.jrs.ffvoice\""))
        assertTrue(forwardedBody.contains("\"app_version\":\"2.1.2\""))
        assertTrue(forwardedBody.contains("\"appVersion\":\"2.1.2\""))
        assertTrue(forwardedBody.contains("\"versionName\":\"2.1.2\""))
        assertTrue(forwardedBody.contains("\"versionCode\":4"))

        // Second pass does not duplicate already-present fields
        val idempotent = com.example.auth.AppVersionPayloadHelper.injectVersionIntoJsonBody(
            rawBody = forwardedBody,
            versionCode = 4,
            versionName = "2.1.2",
            packageName = "com.jrs.ffvoice"
        )!!
        assertEquals(forwardedBody, idempotent)

        // Response parser preserves token, durationHours, maxDevices, and device hash
        val now = System.currentTimeMillis()
        val parsed = com.example.auth.KeyVerifyMapper.evaluateRawResponse(
            httpCode = resp.httpCode,
            rawBody = """{"ok":true,"valid":true,"token":"tok_ok","durationHours":12,"maxDevices":2}""",
            fallbackCredential = "JRS-KEY-1234",
            deviceHash = "dev_hash_xyz",
            nowMillis = now,
            ops = ops
        )
        assertTrue(parsed is com.example.auth.KeyVerifyResult.Success)
        val ok = parsed as com.example.auth.KeyVerifyResult.Success
        assertEquals("tok_ok", ok.session.token)
        assertEquals("dev_hash_xyz", ok.session.deviceId)
        assertEquals(12, ok.session.durationHours)
        assertEquals(2, ok.session.maxDevices)
        assertTrue(sessionManager.startSession(ok.session, ok.runtimeConfig, nowMillis = now))
        assertTrue(com.example.auth.AuthGuard(sessionManager).hasValidAccess())
    }
}


