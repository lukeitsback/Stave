package com.stavemusic.player.party

import android.net.Uri
import com.google.gson.JsonObject
import com.stavemusic.player.model.Track
import com.stavemusic.player.playback.StreamUrlCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class PartyCoordinatorTest {

    private val streamCache = StreamUrlCache(prefsProvider = { null }, isOnWifi = { true })

    private fun newCoordinator(
        scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
        canUseParty: () -> Boolean = { true },
        relayConfig: PartyRelayConfig = PartyRelayConfig("", ""),
        searchTracks: suspend (String) -> List<Track> = { emptyList() },
        transportFactory: ((String, String, String, Boolean, PartyTransportListener) -> PartyTransport)? = null,
        localParticipantId: String = "p_${System.nanoTime()}"
    ): PartyCoordinator = PartyCoordinator(
        scope = scope,
        streamCache = streamCache,
        getPlayer = { null },
        getCurrentTrack = { null },
        isLiked = { false },
        isPlaying = { false },
        getProgressSeconds = { 0 },
        playTrackFromParty = { _, _ -> },
        togglePlayPauseAction = {},
        resolveAudioUrl = { null },
        buildMediaItem = { _, _ -> androidx.media3.common.MediaItem.Builder().build() },
        onPlaybackError = {},
        onTrackChanged = {},
        onQueueChanged = {},
        onProgressChanged = {},
        canUseParty = canUseParty,
        searchTracks = searchTracks,
        relayConfigProvider = { relayConfig },
        transportFactory = transportFactory,
        ioDispatcher = Dispatchers.Unconfined,
        localParticipantId = localParticipantId
    )

    private class InMemoryPartyBroker {
        private val peers = mutableMapOf<String, MutableList<Pair<String, PartyTransportListener>>>()

        fun createTransport(
            roomCode: String,
            participantId: String,
            listener: PartyTransportListener
        ): PartyTransport = object : PartyTransport {
            override fun connect() {
                peers.getOrPut(roomCode) { mutableListOf() }.add(participantId to listener)
                listener.onChannelJoined()
            }

            override fun sendBroadcast(event: String, payload: JsonObject): Boolean {
                val targets = peers[roomCode].orEmpty().filter { it.first != participantId }
                targets.forEach { (_, targetListener) ->
                    targetListener.onBroadcast(event, payload.deepCopy())
                }
                return true
            }

            override fun updateBackgroundMode(isBackground: Boolean) {}

            override fun disconnect(code: Int, reason: String) {
                peers[roomCode]?.removeAll { it.first == participantId }
                listener.onDisconnected(code, reason, expected = true)
            }
        }
    }

    @Test
    fun testDefaultPartyState() {
        val coordinator = newCoordinator()
        val state = coordinator.partyState.value
        assertFalse(state.isConnected)
        assertFalse(state.isHost)
        assertNull(coordinator.partyInviteCode.value)
    }

    @Test
    fun testUpdatePartySearch_usesInjectedCatalogSearch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val expected = listOf(Track(id = "dz_1", title = "Blu Celeste", artist = "Blanco"))
            val coordinator = newCoordinator(
                scope = scope,
                searchTracks = { q -> if (q == "Blanco") expected else emptyList() }
            )

            coordinator.updatePartySearch("Blanco")
            assertEquals("Blanco", coordinator.partySearchQuery.value)
            delay(380L)
            assertEquals(expected, coordinator.partySearchResults.value)

            coordinator.updatePartySearch("")
            assertEquals("", coordinator.partySearchQuery.value)
            assertTrue(coordinator.partySearchResults.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun testClearPartyError() {
        val coordinator = newCoordinator()
        coordinator.joinParty("12", "Guest")
        assertTrue(coordinator.partyState.value.error != null)
        coordinator.clearPartyError()
        assertNull(coordinator.partyState.value.error)
    }

    @Test
    fun testProGate_blocksPartyCreationForFreeUsers() {
        val coordinator = newCoordinator(canUseParty = { false })
        coordinator.createParty("Host Test")
        assertFalse(coordinator.partyState.value.isConnected)
        assertFalse(coordinator.partyState.value.isConnecting)
        assertTrue(coordinator.partyState.value.error?.contains("Stave Pro") == true)
    }

    @Test
    fun testMissingRelayConfig_showsActionableError() {
        val coordinator = newCoordinator(
            relayConfig = PartyRelayConfig(supabaseUrl = "", anonKey = "")
        )
        coordinator.createParty("Luca")
        assertFalse(coordinator.partyState.value.isConnected)
        assertEquals(PartyCoordinator.MISSING_RELAY_CONFIG_ERROR, coordinator.partyState.value.error)

        coordinator.joinParty("ABC234", "Marco")
        assertFalse(coordinator.partyState.value.isConnected)
        assertEquals(PartyCoordinator.MISSING_RELAY_CONFIG_ERROR, coordinator.partyState.value.error)
    }

    @Test
    fun testJoinParty_invalidCodeLength() {
        val coordinator = newCoordinator()
        coordinator.joinParty("123", "Guest")
        assertFalse(coordinator.partyState.value.isConnecting)
        assertTrue(coordinator.partyState.value.error?.contains("6 caratteri") == true)
    }

    @Test
    fun testHandlePartyInvite_nullUriHandledGracefully() {
        val coordinator = newCoordinator()
        coordinator.handlePartyInvite(null)
        assertNull(coordinator.partyInviteCode.value)
        coordinator.consumePartyInvite()
        assertNull(coordinator.partyInviteCode.value)
    }

    @Test
    fun testEndToEndHostAndGuest_overInMemoryRelayBroker() {
        val broker = InMemoryPartyBroker()
        val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val guestScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val host = newCoordinator(
                scope = hostScope,
                localParticipantId = "host_phone",
                transportFactory = { room, pid, _, _, listener -> broker.createTransport(room, pid, listener) }
            )
            val guest = newCoordinator(
                scope = guestScope,
                localParticipantId = "guest_phone",
                transportFactory = { room, pid, _, _, listener -> broker.createTransport(room, pid, listener) }
            )

            host.createParty("Luca")
            assertTrue(host.partyState.value.isConnected)
            assertTrue(host.partyState.value.isHost)
            val roomCode = host.partyState.value.roomCode
            assertEquals(PartyHostEngine.ROOM_CODE_LENGTH, roomCode.length)

            guest.joinParty(roomCode, "Marco")
            assertTrue(guest.partyState.value.isConnected)
            assertFalse(guest.partyState.value.isHost)
            assertEquals(2, host.partyState.value.participants.size)
            assertEquals(2, guest.partyState.value.participants.size)

            // Zero-trust: con allowGuestControls = false l'ospite non può aggiungere tracce
            val t1 = Track(id = "t1", title = "Back 2 Back", artist = "thasup", durationSeconds = 175)
            guest.addTrackToParty(t1)
            assertTrue(host.partyState.value.queue.isEmpty())

            // L'host abilita i controlli agli invitati: l'ospite aggiunge un brano e entrambi lo vedono
            host.setPartyGuestControls(true)
            assertTrue(guest.partyState.value.allowGuestControls)
            guest.addTrackToParty(t1)
            assertEquals(1, host.partyState.value.queue.size)
            assertEquals("t1", host.partyState.value.queue.first().track.id)
            assertEquals(1, guest.partyState.value.queue.size)
            assertEquals("Marco", guest.partyState.value.queue.first().addedByName)

            // L'host chiude la stanza: l'ospite riceve party_terminated e si disconnette
            host.leaveParty()
            assertFalse(host.partyState.value.isConnected)
            assertFalse(guest.partyState.value.isConnected)
            assertTrue(guest.partyState.value.error?.contains("terminato") == true)
        } finally {
            hostScope.cancel()
            guestScope.cancel()
        }
    }

    @Test
    fun testLeaveParty_resetsState() {
        val coordinator = newCoordinator()
        coordinator.updatePartySearch("query")
        assertEquals("query", coordinator.partySearchQuery.value)

        coordinator.leaveParty()
        assertEquals("", coordinator.partySearchQuery.value)
        assertTrue(coordinator.partySearchResults.value.isEmpty())
        assertFalse(coordinator.partyState.value.isConnected)
    }

    @Test
    fun testSetPartyListenAlong_ignoredWhenDisconnected() {
        val coordinator = newCoordinator()
        coordinator.setPartyListenAlong(true)
        assertFalse(coordinator.partyState.value.listenAlongEnabled)
    }

    @Test
    fun testHandlePartyInvite_androidUriReturnsNullOnJvmStubGracefully() {
        val coordinator = newCoordinator()
        val fakeUri = Uri.parse("stave://party?code=abc234")
        coordinator.handlePartyInvite(fakeUri)
        // JVM unit test returns default null for Uri.parse(); ensure no crash occurs.
    }

    @Test
    fun testGuestReceiveStateFromBackgroundTransportThread_marshalsPlayerAccessToMainDispatcher() {
        val mainThreadId = AtomicLong(-1L)
        val mainExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "stave-test-main").also { mainThreadId.set(it.id) }
        }
        val readerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "stave-test-okhttp-reader")
        }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val guestScope = CoroutineScope(SupervisorJob() + mainDispatcher)
        val pauseCalls = AtomicInteger(0)
        val wrongThreadError = AtomicReference<Throwable?>(null)
        val connectCalls = AtomicInteger(0)
        val capturedListeners = mutableListOf<PartyTransportListener>()
        val mainReadyLatch = CountDownLatch(1)

        val strictMainThreadPlayer = Proxy.newProxyInstance(
            androidx.media3.common.Player::class.java.classLoader,
            arrayOf(androidx.media3.common.Player::class.java)
        ) { _, method, _ ->
            if (Thread.currentThread().id != mainThreadId.get()) {
                val err = IllegalStateException("Player is accessed on the wrong thread (${method.name})")
                wrongThreadError.compareAndSet(null, err)
                throw err
            }
            when (method.name) {
                "pause" -> {
                    pauseCalls.incrementAndGet()
                    null
                }
                "getCurrentMediaItem" -> null
                "getPlayWhenReady" -> false
                "isPlaying" -> false
                "getPlaybackState" -> androidx.media3.common.Player.STATE_IDLE
                "getCurrentPosition" -> 0L
                "getDuration" -> 0L
                "getVolume" -> 1f
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    else -> null
                }
            }
        } as androidx.media3.common.Player

        try {
            // Prime main executor so mainThreadId is recorded before joining.
            mainExecutor.execute { mainReadyLatch.countDown() }
            assertTrue(mainReadyLatch.await(5, TimeUnit.SECONDS))

            val guest = PartyCoordinator(
                scope = guestScope,
                streamCache = streamCache,
                getPlayer = { strictMainThreadPlayer },
                getCurrentTrack = { null },
                isLiked = { false },
                isPlaying = { false },
                getProgressSeconds = { 0 },
                playTrackFromParty = { _, _ -> },
                togglePlayPauseAction = {},
                resolveAudioUrl = { null },
                buildMediaItem = { _, _ -> androidx.media3.common.MediaItem.Builder().build() },
                onPlaybackError = {},
                onTrackChanged = {},
                onQueueChanged = {},
                onProgressChanged = {},
                relayConfigProvider = { PartyRelayConfig("", "") },
                transportFactory = { _, _, _, _, listener ->
                    connectCalls.incrementAndGet()
                    capturedListeners.add(listener)
                    object : PartyTransport {
                        override fun connect() {}
                        override fun sendBroadcast(event: String, payload: JsonObject): Boolean = true
                        override fun updateBackgroundMode(isBackground: Boolean) {}
                        override fun disconnect(code: Int, reason: String) {}
                    }
                },
                ioDispatcher = Dispatchers.Unconfined,
                elapsedRealtimeMs = { 10_000L },
                localParticipantId = "guest_phone_1"
            )

            // Join from the simulated main thread (matches real UI call).
            val joinDone = CountDownLatch(1)
            mainExecutor.execute {
                guest.joinParty("ABC234", "Luca")
                joinDone.countDown()
            }
            assertTrue(joinDone.await(5, TimeUnit.SECONDS))
            assertEquals(1, pauseCalls.get())
            assertEquals(1, capturedListeners.size)
            val firstListener = capturedListeners[0]

            val stateJson = """
                {
                  "type": "state",
                  "hostId": "desk_host_1",
                  "serverSentAtMs": ${System.currentTimeMillis()},
                  "roomCode": "ABC234",
                  "participants": [
                    {"id": "desk_host_1", "name": "Desktop", "isHost": true, "joinedAt": 1.0},
                    {"id": "guest_phone_1", "name": "Luca", "isHost": false, "joinedAt": 2.0}
                  ],
                  "queue": [],
                  "currentQueueItemId": null,
                  "isPlaying": false,
                  "positionSeconds": 0,
                  "positionMs": 0,
                  "playbackUpdatedAtMs": ${System.currentTimeMillis()},
                  "allowGuestControls": false,
                  "revision": 2
                }
            """.trimIndent()
            val statePayload = com.google.gson.JsonParser.parseString(stateJson).asJsonObject

            // Deliver onChannelJoined + onBroadcast("state") from the OkHttp reader background thread.
            val readerError = AtomicReference<Throwable?>(null)
            val readerDone = CountDownLatch(1)
            readerExecutor.execute {
                try {
                    firstListener.onChannelJoined()
                    firstListener.onBroadcast("state", statePayload)
                } catch (t: Throwable) {
                    readerError.set(t)
                } finally {
                    readerDone.countDown()
                }
            }
            assertTrue(readerDone.await(5, TimeUnit.SECONDS))

            // Drain main executor so marshaled callbacks finish.
            val drainLatch = CountDownLatch(1)
            mainExecutor.execute { drainLatch.countDown() }
            assertTrue(drainLatch.await(5, TimeUnit.SECONDS))

            assertNull("Reader thread must not receive Player thread exception: ${readerError.get()}", readerError.get())
            assertNull("Player must only be accessed on main thread: ${wrongThreadError.get()}", wrongThreadError.get())
            assertTrue(guest.partyState.value.isConnected)
            assertFalse(guest.partyState.value.isReconnecting)
            assertEquals(2, guest.partyState.value.participants.size)
            assertTrue("player.pause() must run on main thread when applying empty state", pauseCalls.get() >= 2)

            // Trigger onNetworkRouteChanged from background thread: must marshal safely and create a new transport.
            val routeDone = CountDownLatch(1)
            readerExecutor.execute {
                guest.onNetworkRouteChanged()
                routeDone.countDown()
            }
            assertTrue(routeDone.await(5, TimeUnit.SECONDS))
            val drainRoute = CountDownLatch(1)
            mainExecutor.execute { drainRoute.countDown() }
            assertTrue(drainRoute.await(5, TimeUnit.SECONDS))

            assertEquals(2, connectCalls.get())
            val secondListener = capturedListeners[1]

            // Reconnect completes on the second transport.
            val secondJoinDone = CountDownLatch(1)
            readerExecutor.execute {
                secondListener.onChannelJoined()
                secondListener.onBroadcast("state", statePayload.deepCopy().apply { addProperty("revision", 3) })
                secondJoinDone.countDown()
            }
            assertTrue(secondJoinDone.await(5, TimeUnit.SECONDS))
            val drainSecond = CountDownLatch(1)
            mainExecutor.execute { drainSecond.countDown() }
            assertTrue(drainSecond.await(5, TimeUnit.SECONDS))
            assertTrue(guest.partyState.value.isConnected)
            assertFalse(guest.partyState.value.isReconnecting)

            // A stale onDisconnected from the OLD first transport must be ignored after reconnect.
            val staleDone = CountDownLatch(1)
            readerExecutor.execute {
                firstListener.onDisconnected(1006, "stale_close", expected = false)
                staleDone.countDown()
            }
            assertTrue(staleDone.await(5, TimeUnit.SECONDS))
            val drainStale = CountDownLatch(1)
            mainExecutor.execute { drainStale.countDown() }
            assertTrue(drainStale.await(5, TimeUnit.SECONDS))

            assertTrue(guest.partyState.value.isConnected)
            assertFalse("Stale disconnect from previous socket must not trigger reconnect", guest.partyState.value.isReconnecting)

            val leaveDone = CountDownLatch(1)
            mainExecutor.execute {
                guest.leaveParty()
                leaveDone.countDown()
            }
            assertTrue(leaveDone.await(5, TimeUnit.SECONDS))
        } finally {
            guestScope.cancel()
            mainDispatcher.close()
            mainExecutor.shutdownNow()
            readerExecutor.shutdownNow()
        }
    }
}
