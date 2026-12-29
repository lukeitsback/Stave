package com.stavemusic.player.util

import com.google.gson.Gson

/**
 * Application-wide [Gson] singleton.
 *
 * All modules that need JSON serialisation should use this instance instead of
 * creating their own [Gson] so that a single type-adapter cache is shared.
 */
val appGson: Gson = Gson()
