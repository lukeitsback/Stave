package com.stavemusic.player.security

import com.stavemusic.player.auth.LicenseManager
import com.stavemusic.player.download.DownloadStorage
import com.stavemusic.player.network.NetworkClient
import com.stavemusic.player.update.UpdateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityAuditVerificationTest {

    @Test
    fun testPathTraversalImmunity() {
        val maliciousPayloads = listOf(
            "../../../../../../etc/passwd",
            "..\\..\\..\\windows\\system32\\cmd.exe",
            "/%2e%2e/%2e%2e/data/data/com.stavemusic.player/shared_prefs",
            "track\u0000injection",
            "<script>alert('xss')</script>",
            "CON",
            "PRN",
            "AUX",
            "NUL",
            "../stave-library.db",
            "../../../files/downloads/corrupt"
        )

        for (payload in maliciousPayloads) {
            val stem = DownloadStorage.fileStem(payload)
            assertEquals("Lunghezza hash SHA-256 non conforme", 64, stem.length)
            assertTrue("L'hash contiene caratteri non esadecimali", stem.matches(Regex("^[0-9a-f]{64}$")))
            assertFalse("L'hash contiene caratteri di path traversal", stem.contains("/") || stem.contains("\\") || stem.contains("."))
        }
    }

    @Test
    fun testDeviceIdFingerprintFormatAndEntropy() {
        val rawInputs = listOf(
            "android_id_1234567890abcdef",
            "android_id_fedcba0987654321",
            "random_uuid_device_test"
        )

        val generatedIds = mutableSetOf<String>()
        val allowedCharset = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toSet()

        for (input in rawInputs) {
            val devId = LicenseManager.buildDeviceId(input)
            assertTrue("Formato Device ID non valido: $devId", devId.matches(Regex("^DEV-[A-Z2-9]{4}-[A-Z2-9]{4}$")))
            
            val cleanChars = devId.removePrefix("DEV-").replace("-", "").toSet()
            assertTrue("Il Device ID contiene caratteri fuori dal charset sicuro", allowedCharset.containsAll(cleanChars))
            
            // Verifica assenza di caratteri ambigui (0, 1, I, O)
            assertFalse(devId.contains('0') || devId.contains('1') || devId.contains('I') || devId.contains('O'))
            
            generatedIds.add(devId)
        }

        // Verifica che input diversi generino ID diversi
        assertEquals(rawInputs.size, generatedIds.size)
    }

    @Test
    fun testRouteBoundUrlClassificationSecurity() {
        // Indirizzi locali / LAN che non devono essere persistiti come stream su rete mobile
        assertTrue(NetworkClient.isRouteBoundLocalStreamUrl("http://127.0.0.1:8000/stream"))
        assertTrue(NetworkClient.isRouteBoundLocalStreamUrl("http://localhost:8000/stream"))
        assertTrue(NetworkClient.isRouteBoundLocalStreamUrl("http://10.0.2.2:8000/stream"))
        assertTrue(NetworkClient.isRouteBoundLocalStreamUrl("http://192.168.1.100:8000/stream"))
        assertTrue(NetworkClient.isRouteBoundLocalStreamUrl("http://172.20.0.1:8000/stream"))
        assertTrue(NetworkClient.isRouteBoundLocalStreamUrl("http://169.254.1.1:8000/stream"))

        // Endpoint pubblici HTTPS remoti
        assertFalse(NetworkClient.isRouteBoundLocalStreamUrl("https://api.example.com/api/audio"))
        assertFalse(NetworkClient.isRouteBoundLocalStreamUrl("https://api.deezer.com/stream"))
        assertFalse(NetworkClient.isRouteBoundLocalStreamUrl("https://audius.co/stream"))
    }

    @Test
    fun testKeystoreHelperFailsClosedWithoutStaticFallback() {
        KeystoreHelper.resetCacheForTesting()
        var masterThrew = false
        try {
            KeystoreHelper.getOrCreateMasterKey(null)
        } catch (_: KeystoreUnavailableException) {
            masterThrew = true
        }
        assertTrue("KeystoreHelper.getOrCreateMasterKey deve fallire fail-closed senza fallback statico", masterThrew)

        var namespaceThrew = false
        try {
            KeystoreHelper.getOrCreateNamespaceSecret(null)
        } catch (_: KeystoreUnavailableException) {
            namespaceThrew = true
        }
        assertTrue("KeystoreHelper.getOrCreateNamespaceSecret deve fallire fail-closed senza fallback statico", namespaceThrew)
    }

    @Test
    fun testUpdateManagerEnforcesHttpsAndMandatorySha256() {
        assertFalse(UpdateManager.isValidSha256(""))
        assertFalse(UpdateManager.isValidSha256("not-a-hash"))
        assertFalse(UpdateManager.isValidSha256("a".repeat(63)))
        assertTrue(UpdateManager.isValidSha256("0123456789abcdef".repeat(4)))

        // Rifiuta HTTP in chiaro e IP legacy Raspberry Pi
        assertTrue(
            UpdateManager.resolveHttpsUpdateUrls(
                rawUrl = "http://192.168.1.100:8000/api/app/download",
                preferredBase = "http://192.168.1.100:8000",
                remoteBase = "https://api.example.com"
            ).isEmpty()
        )
        assertTrue(
            UpdateManager.resolveHttpsUpdateUrls(
                rawUrl = "/api/app/download",
                preferredBase = "http://10.0.2.2:8000",
                remoteBase = "http://192.168.1.100:8000"
            ).isEmpty()
        )
        assertEquals(
            listOf("https://api.example.com/api/app/download"),
            UpdateManager.resolveHttpsUpdateUrls(
                rawUrl = "/api/app/download",
                preferredBase = "http://10.0.2.2:8000",
                remoteBase = "https://api.example.com"
            )
        )
    }

    @Test
    fun testSelfUpdateFlagSeparatesDirectAndPlayStoreFlavors() {
        assertTrue(UpdateManager.isSelfUpdateEnabled(flag = true))
        assertFalse(UpdateManager.isSelfUpdateEnabled(flag = false))
    }
}
