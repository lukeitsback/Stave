package com.stavemusic.player.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DownloadStorageInstrumentedTest {

    @Test
    fun partialDownloadIsKeptOnlyForTheSameSource() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trackId = "instrumented-${UUID.randomUUID()}"

        try {
            val first = DownloadStorage.preparePartialFile(
                context,
                trackId,
                "https://audio.example/first",
            )
            first.writeBytes(ByteArray(128) { 1 })

            val resumed = DownloadStorage.preparePartialFile(
                context,
                trackId,
                "https://audio.example/first",
            )
            assertEquals(128L, resumed.length())

            val switched = DownloadStorage.preparePartialFile(
                context,
                trackId,
                "https://audio.example/second",
            )
            assertFalse(switched.exists())
        } finally {
            DownloadStorage.remove(context, trackId)
        }
    }
}
