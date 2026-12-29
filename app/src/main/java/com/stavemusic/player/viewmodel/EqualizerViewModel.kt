package com.stavemusic.player.viewmodel

/**
 * Typealias per garantire la retrocompatibilità al 100% con il codice esistente
 * (es. PlayerScreen, SettingsScreen e suite di test EqualizerViewModelTest)
 * reindirizzando su AudioFxViewModel secondo lo Strangler Fig Pattern.
 */
typealias EqualizerViewModel = AudioFxViewModel
