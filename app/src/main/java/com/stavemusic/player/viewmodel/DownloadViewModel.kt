package com.stavemusic.player.viewmodel

import androidx.lifecycle.ViewModel
import com.stavemusic.player.download.DownloadCoordinator
import com.stavemusic.player.model.Track
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * ViewModel dedicato alla gestione dei download offline e del monitoraggio dello storage locale.
 * Segue il pattern Strangler Fig disaccoppiando la logica dei download da MusicViewModel.
 *
 * ARCHITETTURA & SINGLE SOURCE OF TRUTH:
 * DownloadCoordinator funge da unica fonte di verità condivisa a livello applicativo.
 * DownloadViewModel espone i flussi di stato e i comandi operativi direttamente dal coordinatore,
 * garantendo che nessun dato di progresso o lista tracce venga duplicato o desincronizzato.
 */
class DownloadViewModel(
    private val downloadCoordinator: DownloadCoordinator
) : ViewModel() {

    /**
     * Lista di tutte le tracce attualmente scaricate e disponibili per l'ascolto offline.
     */
    val downloadedTracksList: StateFlow<List<Track>> get() = downloadCoordinator.downloadedTracksList

    /**
     * Insieme di ID dei brani scaricati per lookup istantaneo O(1).
     */
    val downloadedTrackIds: StateFlow<Set<String>> get() = downloadCoordinator.downloadedTrackIds

    /**
     * Insieme di ID dei brani attualmente in fase di download.
     */
    val downloadingTrackIds: StateFlow<Set<String>> get() = downloadCoordinator.downloadingTrackIds

    /**
     * Mappa con la percentuale di avanzamento per ciascun brano in download (0.0f .. 1.0f).
     */
    val downloadProgress: StateFlow<Map<String, Float>> get() = downloadCoordinator.downloadProgress

    /**
     * Accoda il download di un singolo brano in background tramite WorkManager.
     */
    fun downloadTrack(track: Track) {
        downloadCoordinator.downloadTrack(track)
    }

    /**
     * Accoda il download in blocco di una lista di brani (es. da un intero album o playlist).
     */
    fun downloadTracks(tracks: List<Track>) {
        downloadCoordinator.downloadTracks(tracks)
    }

    /**
     * Annulla un download in corso.
     */
    fun cancelDownload(trackId: String) {
        downloadCoordinator.cancelDownload(trackId)
    }

    /**
     * Elimina un brano scaricato dal disco e rimuove il riferimento dallo stato offline.
     */
    fun removeDownload(trackId: String) {
        downloadCoordinator.removeDownload(trackId)
    }

    /**
     * Ripulisce lo storage locale dei download rimuovendo file orfani o residui temporanei.
     */
    fun cleanStorage(onResult: (Long) -> Unit = {}) {
        downloadCoordinator.cleanStorage(onResult)
    }

    /**
     * Verifica rapida se un brano è scaricato in locale.
     */
    fun isDownloaded(trackId: String): Boolean = downloadCoordinator.downloadedTrackIds.value.contains(trackId)

    /**
     * Verifica rapida se un brano è attualmente in fase di download.
     */
    fun isDownloading(trackId: String): Boolean = downloadCoordinator.downloadingTrackIds.value.contains(trackId)

    /**
     * Restituisce il puntatore al file locale scaricato, se presente.
     */
    fun downloadedFile(trackId: String): File? = downloadCoordinator.downloadedFile(trackId)
}
