package com.stavemusic.player.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.stavemusic.player.account.AuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Resolves a profile avatar URL/path/URI into a Coil image model off the main thread.
 *
 * Remote (`http`/`https`) and `content://` URIs are returned immediately without disk I/O.
 * Local filesystem paths and `file://` URIs are unwrapped and checked on [Dispatchers.IO],
 * returning a [java.io.File] when readable or `null` when missing.
 */
@Composable
fun rememberAvatarImageModel(rawAvatarUrl: String?): Any? {
    val trimmed = remember(rawAvatarUrl) { rawAvatarUrl?.trim().orEmpty() }
    val immediateModel = remember(trimmed) {
        trimmed.takeIf {
            it.startsWith("http://", ignoreCase = true) ||
                it.startsWith("https://", ignoreCase = true) ||
                it.startsWith("content://", ignoreCase = true)
        }
    }
    val model by produceState<Any?>(
        initialValue = immediateModel,
        key1 = trimmed
    ) {
        value = when {
            trimmed.isEmpty() -> null
            immediateModel != null -> immediateModel
            else -> withContext(Dispatchers.IO) {
                AuthManager.resolveAvatarImageModel(trimmed)
            }
        }
    }
    return model
}
