package com.stavemusic.player.diagnostics

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class AppDiagnosticsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        AppDiagnostics.resetForTesting()
    }

    @Test
    fun redactSensitiveData_stripsJwtBearerCookiesEmailsIpsAndQuerySecrets() {
        val sampleJwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJ1c2VyXzEyMyJ9.s3cr3tS1gn4tur3XYZ"
        val raw = buildString {
            appendLine("2026-12-02 12:34:56.789 [main] AUTH: Authorization: Bearer $sampleJwt")
            appendLine("Fallback header: Bearer opaque_token_998877")
            appendLine("Cookie: session_id=abc123; theme=dark")
            appendLine("Set-Cookie: refresh=xyz987; HttpOnly")
            appendLine("User email luca.rossi@example.com from 198.51.100.10 and 192.168.1.100")
            appendLine("IPv6 endpoints 2001:db8::1 and fe80::1ff:fe23:4567:890a and 2001:0db8:85a3:0000:0000:8a2e:0370:7334 and ::1")
            appendLine("URL https://api.example.com/api/audio?id=abc&sig=deadbeef123&token=tok_456&api_key=k_789")
            appendLine("""Payload {"password":"SuperSecret!","refresh_token":"rt_999"}""")
            appendLine("Kotlin ref MyClass::add at 12:34:56")
        }

        val redacted = AppDiagnostics.redactSensitiveData(raw)

        // Nessun dato sensibile deve sopravvivere
        assertFalse(redacted.contains(sampleJwt))
        assertFalse(redacted.contains("opaque_token_998877"))
        assertFalse(redacted.contains("session_id=abc123"))
        assertFalse(redacted.contains("refresh=xyz987"))
        assertFalse(redacted.contains("luca.rossi@example.com"))
        assertFalse(redacted.contains("198.51.100.10"))
        assertFalse(redacted.contains("192.168.1.100"))
        assertFalse(redacted.contains("2001:db8::1"))
        assertFalse(redacted.contains("fe80::1ff:fe23:4567:890a"))
        assertFalse(redacted.contains("2001:0db8:85a3:0000:0000:8a2e:0370:7334"))
        assertFalse(redacted.contains("deadbeef123"))
        assertFalse(redacted.contains("tok_456"))
        assertFalse(redacted.contains("k_789"))
        assertFalse(redacted.contains("SuperSecret!"))
        assertFalse(redacted.contains("rt_999"))

        // Segnaposto di redazione presenti e metadati diagnostici innocui preservati
        assertTrue(redacted.contains("[REDACTED_JWT]"))
        assertTrue(redacted.contains("Bearer [REDACTED]"))
        assertTrue(redacted.contains("[REDACTED_EMAIL]"))
        assertTrue(redacted.contains("[REDACTED_IP]"))
        assertTrue("Il timestamp non deve essere corrotto dalla regex IPv6", redacted.contains("12:34:56.789"))
        assertTrue("I riferimenti Kotlin :: non devono essere alterati", redacted.contains("MyClass::add"))
    }

    @Test
    fun asyncLogWriter_persistsRedactedEntriesOffMainThread() {
        val dir = tempFolder.newFolder("diag")
        AppDiagnostics.initializeForTesting(dir)

        AppDiagnostics.log(
            "network",
            "Richiesta fallita per mario@test.it verso 10.0.2.2 con Authorization: Bearer tok_secret_42 e sig=abcdef123"
        )
        AppDiagnostics.flushPendingForTesting()

        val logFile = dir.resolve("stave-diagnostics.txt")
        assertTrue("Il file diagnostico deve esistere dopo il flush", logFile.exists())
        val content = logFile.readText()
        assertTrue(content.contains("NETWORK:"))
        assertTrue(content.contains("[REDACTED_EMAIL]"))
        assertTrue(content.contains("[REDACTED_IP]"))
        assertTrue(content.contains("Bearer [REDACTED]"))
        assertFalse(content.contains("mario@test.it"))
        assertFalse(content.contains("10.0.2.2"))
        assertFalse(content.contains("tok_secret_42"))
        assertFalse(content.contains("abcdef123"))
    }

    @Test
    fun uncaughtCrashHandler_alwaysDelegatesToPreviousHandlerWithoutDeadlockWhenLockHeld() {
        val dir = tempFolder.newFolder("diag_crash")
        AppDiagnostics.initializeForTesting(dir)
        AppDiagnostics.log("auth", "Bearer leaked_before_crash")

        // Un altro thread trattiene fileLock simulando uno stallo di I/O durante il crash
        val lockAcquired = CountDownLatch(1)
        val releaseLock = CountDownLatch(1)
        val holder = thread(name = "LockHolder") {
            val lock = AppDiagnostics.acquireFileLockForTesting()
            lock.lock()
            try {
                lockAcquired.countDown()
                releaseLock.await(5, TimeUnit.SECONDS)
            } finally {
                lock.unlock()
            }
        }
        assertTrue(lockAcquired.await(2, TimeUnit.SECONDS))

        val delegated = AtomicBoolean(false)
        val delegatedError = AtomicReference<Throwable?>(null)
        val previousHandler = Thread.UncaughtExceptionHandler { _, error ->
            delegated.set(true)
            delegatedError.set(error)
        }

        val sampleCrash = IllegalStateException("Crash simulato con Bearer secret_jwt_token")
        try {
            AppDiagnostics.handleUncaughtCrash(Thread.currentThread(), sampleCrash, previousHandler)
        } finally {
            releaseLock.countDown()
            holder.join(2_000L)
        }

        assertTrue("Il crash handler precedente DEVE essere sempre invocato anche con lock conteso", delegated.get())
        assertSame(sampleCrash, delegatedError.get())
    }
}
