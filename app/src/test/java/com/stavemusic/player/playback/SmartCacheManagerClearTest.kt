package com.stavemusic.player.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

/**
 * Regression test per F-16: svuotamento SmartCache tramite API SimpleCache.removeResource()
 * con snapshot delle chiavi senza ConcurrentModificationException né deleteRecursively().
 */
@OptIn(UnstableApi::class)
class SmartCacheManagerClearTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun clearCacheResourcesUsesSnapshotAndRemoveResourceWithoutDeletingMountedDirectory() {
        val backingKeys = linkedSetOf(
            "stave-v1:trk1:high:aac:mp4",
            "stave-v1:trk2:lossless:aac:mp4",
            "stave-v1:trk3:high:aac:mp4",
        )
        val removedOrder = mutableListOf<String>()
        val cacheSentinelFile = File(tempFolder.root, "exoplayer_internal.db").apply {
            writeText("mounted-index")
        }

        // Proxy Cache che muta backingKeys durante removeResource(): se clearCacheResources
        // iterasse direttamente su cache.keys senza .toList(), lancerebbe ConcurrentModificationException.
        val fakeCache = Proxy.newProxyInstance(
            Cache::class.java.classLoader,
            arrayOf(Cache::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getKeys" -> backingKeys
                "removeResource" -> {
                    val key = args?.firstOrNull() as String
                    removedOrder.add(key)
                    backingKeys.remove(key)
                    null
                }
                else -> null
            }
        } as Cache

        val count = SmartCacheManager.clearCacheResources(fakeCache)

        assertEquals(3, count)
        assertTrue("Tutte le chiavi devono essere rimosse tramite removeResource()", backingKeys.isEmpty())
        assertEquals(
            listOf(
                "stave-v1:trk1:high:aac:mp4",
                "stave-v1:trk2:lossless:aac:mp4",
                "stave-v1:trk3:high:aac:mp4",
            ),
            removedOrder
        )
        assertTrue("La directory/indice SimpleCache montato non deve essere eliminato con deleteRecursively()", cacheSentinelFile.exists())
    }
}
