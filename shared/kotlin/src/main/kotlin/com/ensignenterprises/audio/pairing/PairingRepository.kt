package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.models.Profile
import com.ensignenterprises.audio.api.models.ProfileRole
import com.ensignenterprises.audio.connection.AwayQuality
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.LocalEngine
import com.ensignenterprises.audio.connection.ON_DEVICE
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.Tunnels
import com.ensignenterprises.audio.downloads.DownloadPlace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.util.UUID

internal class PairingRepository(
    private val store: CredentialStore,
    private val scope: CoroutineScope,
    private val tunnels: Tunnels,
    private val approvalPollMillis: Long = 5_000,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val stopPlayback: suspend (DeviceConnection) -> Unit = {},
    private val readProfile: suspend (DeviceConnection) -> Profile? = { it.profiles.getMe().profile },
    private val engine: LocalEngine? = null,
    private val downloads: DownloadPlace? = null,
    /** Holds a folder for each saved server with what can be downloaded again. */
    private val cacheFolder: File? = null,
    private val quality: AwayQuality? = null,
) {
    private val mutex = Mutex()
    private val redeemMutex = Mutex()
    private var maintenance: Job? = null
    private val mutableState = MutableStateFlow<PairingState>(PairingState.Restoring)
    val state = mutableState.asStateFlow()
    private val mutableSaved = MutableStateFlow(PairingIndex())
    val saved = mutableSaved.asStateFlow()

    val connection get() = (state.value as? PairingState.Connected)?.connection

    /** Whether this build can keep a library on the device. */
    val playsOnDevice get() = engine != null

    private val current: DeviceConnection?
        get() =
            when (val session = state.value) {
                is PairingState.Connected -> session.connection
                is PairingState.AwaitingApproval -> session.connection
                else -> null
            }

    init {
        scope.launch {
            serialized {
                attempt {
                    val index = store.readIndex() ?: migrate()
                    mutableSaved.value = index
                    downloads?.sweep(index.records.mapTo(HashSet()) { it.id })
                    sweepCache()
                    index.active?.let { open(it.id, if (it.onDevice) null else store.read(it.id)) }
                        ?: publish(PairingState.Unpaired())
                }.onFailure { publish(PairingState.Unpaired(LostConnection.STORAGE)) }
                attempt { engine?.sweep() }
            }
        }
    }

    suspend fun pair(
        text: String,
        deviceName: String,
    ) {
        redeemMutex.withLock {
            val qr = PairingCode.parse(text)
            if (qr is RemotePairingCode) tunnels.checkAddress(qr.address)
            serialized {
                requireRoom()
            }
            val record =
                when (qr) {
                    is HomePairingCode -> redeemHome(qr, deviceName)
                    is RemotePairingCode -> withContext(io) { redeemRemote(qr, deviceName, tunnels, now()) }
                }
            withContext(NonCancellable) {
                serialized {
                    val entry = record.savedPairing()
                    val next = PairingIndex(saved.value.records + entry, entry.id)
                    val previous = saved.value
                    writeNew(entry.id, record, next)
                    try {
                        closeCurrent()
                    } catch (error: IOException) {
                        storage {
                            store.writeIndex(previous)
                            store.clear(entry.id)
                        }
                        throw error
                    }
                    mutableSaved.value = next
                    open(entry.id, record)
                }
            }
        }
    }

    /** Opens the library inside this app, listing it the first time. */
    suspend fun openOnDevice() {
        val entry =
            serialized {
                saved.value.records.find(SavedPairing::onDevice) ?: run {
                    requireRoom()
                    val entry = SavedPairing(UUID.randomUUID().toString(), ON_DEVICE, null)
                    onDeviceRecord(entry.id) // If the engine can't start, list nothing.
                    entry.also { save(saved.value.copy(records = saved.value.records + it)) }
                }
            }
        switchTo(entry.id)
    }

    private fun requireRoom() {
        if (saved.value.records.size >= MAX_SAVED_PAIRINGS) throw PairingLimitReached()
        if (state.value == PairingState.Unpaired(LostConnection.STORAGE) && store.readIndex() == null) {
            throw IOException("Pairing storage needs attention")
        }
    }

    /**
     * Android supplies the screen-lock challenge. A cached member must still prove
     * its current role before its connection is exposed to the app.
     */
    suspend fun switchTo(
        id: String,
        verify: (suspend (SavedPairing) -> Boolean)? = null,
    ) {
        serialized {
            if (id == saved.value.activeId && current != null) return@serialized
            val entry = saved.value.records.find { it.id == id } ?: return@serialized
            // The phone's own library has no household admin to protect.
            val unlock = verify.takeUnless { entry.onDevice }
            val record = if (entry.onDevice) onDeviceRecord(id) else storage { store.read(id) }
            if (record == null) {
                removeLocked(id, LostConnection.STORAGE)
                return@serialized
            }
            val unlocked = unlock != null && (entry.role == ProfileRole.admin || record.pending != null)
            if (unlocked && !checkNotNull(unlock)(entry)) return@serialized
            val previous = saved.value.activeId
            val oldConnection = current
            val previousState = state.value
            var candidate: DeviceConnection? = null
            try {
                closeCurrent()
                publish(PairingState.Restoring)
                val target = connect(id, record)
                candidate = target
                // An unreachable server can't confirm a member, so ask for the screen lock instead.
                val profile =
                    if (expired(record)) {
                        val answer = attempt { readProfile(target) }
                        if (answer.refused()) {
                            removeLocked(id, LostConnection.NOT_APPROVED)
                            return@serialized
                        }
                        // Without an answer it opens as still waiting, like any pending profile.
                        answer.getOrNull()?.also { markApproved(id, target) }
                    } else if (unlock != null && !unlocked) {
                        readOrNull(target)
                    } else {
                        null
                    }
                val refreshed = if (profile == null) entry else entry.withProfile(profile)
                if (unlock != null && !unlocked && profile?.role != ProfileRole.member) {
                    if (profile != null) updateProfile(entry, profile)
                    if (!unlock(refreshed)) return@serialized
                }
                val next = PairingIndex(saved.value.records.map { if (it.id == id) refreshed else it }, id)
                storage { store.writeIndex(next) }
                mutableSaved.value = next
                publish(stateFor(target), refresh = profile == null)
                candidate = null
            } catch (error: HttpException) {
                if (error.code() != 401) throw IOException("Could not verify the saved profile", error)
                removeLocked(id, LostConnection.REVOKED)
                if (previous == null) publish(PairingState.Unpaired(LostConnection.REVOKED))
            } finally {
                candidate?.let(::release)
                if (state.value == PairingState.Restoring) {
                    val restored = oldConnection?.record
                    if (previous != null && restored != null) {
                        open(previous, restored)
                    } else {
                        publish(previousState)
                    }
                }
            }
        }
    }

    suspend fun remove(id: String) = serialized { removeLocked(id, null) }

    // The approval screen can only cancel the exact connection that opened it.
    suspend fun cancelPending(connection: DeviceConnection) =
        serialized {
            if ((state.value as? PairingState.AwaitingApproval)?.connection === connection) {
                saved.value.activeId?.let { removeLocked(it, null) }
            }
        }

    suspend fun forgetUnreadable() =
        serialized {
            if (state.value != PairingState.Unpaired(LostConnection.STORAGE) || saved.value.records.isNotEmpty()) return@serialized
            storage { store.clear(LEGACY_PAIRING_ID) }
            save(PairingIndex())
            publish(PairingState.Unpaired())
        }

    suspend fun refreshActiveProfile() {
        connection?.let { refreshProfile(it) }
    }

    fun networkChanged() {
        current?.networkChanged()
    }

    private fun migrate(): PairingIndex {
        val legacy = store.read(LEGACY_PAIRING_ID) ?: return PairingIndex().also(store::writeIndex)
        val info = legacy.savedPairing()
        val index = PairingIndex(listOf(info), info.id)
        writeNew(info.id, legacy, index)
        attempt { store.clear(LEGACY_PAIRING_ID) }
        return index
    }

    private fun writeNew(
        id: String,
        record: PairingRecord,
        index: PairingIndex,
    ) {
        storage {
            store.write(id, record)
            try {
                store.writeIndex(index)
            } catch (error: Exception) {
                attempt { store.clear(id) }
                throw error
            }
        }
    }

    private suspend fun open(
        id: String,
        record: PairingRecord?,
    ) {
        when {
            // Its credential changes at every start, so a record is never reused.
            saved.value.records.any { it.id == id && it.onDevice } ->
                attempt { onDeviceRecord(id) }
                    .onSuccess { publish(stateFor(connect(id, it))) }
                    .onFailure { publish(PairingState.Unpaired(LostConnection.ON_DEVICE)) }
            record == null -> removeLocked(id, LostConnection.STORAGE)
            else -> publish(stateFor(connect(id, record)))
        }
    }

    private fun onDeviceRecord(id: String): PairingRecord {
        val local = engine ?: throw IOException("No library engine")
        return PairingRecord(lan = local.open(), onDeviceId = id)
    }

    /** The server said no. A failure proves nothing yet: it may be restarting, or the phone offline. */
    private fun Result<Profile?>.refused(): Boolean {
        val error = exceptionOrNull() ?: return getOrNull() == null
        return error is HttpException && (error.code() == 401 || error.code() == 403)
    }

    private fun expired(record: PairingRecord) = record.pending?.let { now() - it.sinceMillis >= PENDING_TTL_MILLIS } == true

    private fun stateFor(connection: DeviceConnection): PairingState =
        connection.record.pending?.let { PairingState.AwaitingApproval(connection, it.fingerprint) }
            ?: PairingState.Connected(connection)

    private fun publish(
        next: PairingState,
        refresh: Boolean = true,
    ) {
        maintenance?.cancel()
        mutableState.value = next
        maintenance =
            when (next) {
                is PairingState.AwaitingApproval -> scope.launch(io) { awaitApproval(next.connection) }
                is PairingState.Connected ->
                    if (refresh) scope.launch(io) { refreshProfile(next.connection) } else null
                else -> null
            }
    }

    private suspend fun awaitApproval(connection: DeviceConnection) {
        var pause = approvalPollMillis
        var unanswered = 0
        while ((state.value as? PairingState.AwaitingApproval)?.connection === connection) {
            // The server may have approved this device while the app was closed.
            val answer = attempt { readProfile(connection) }
            val profile = answer.getOrNull()
            if (profile != null) {
                approve(connection, profile)
                return
            }
            unanswered = if (answer.refused()) 0 else unanswered + 1
            if (expired(connection.record) && (answer.refused() || unanswered >= MAX_UNANSWERED)) {
                serialized {
                    if (current === connection) {
                        saved.value.activeId?.let { removeLocked(it, LostConnection.NOT_APPROVED) }
                    }
                }
                return
            }
            delay(pause)
            pause = minOf(pause * 2, 60_000)
        }
    }

    private suspend fun approve(
        connection: DeviceConnection,
        profile: Profile,
    ) = serialized {
        if ((state.value as? PairingState.AwaitingApproval)?.connection !== connection) return@serialized
        val entry = checkNotNull(saved.value.active)
        markApproved(entry.id, connection)
        updateProfile(entry, profile)
        publish(PairingState.Connected(connection), refresh = false)
    }

    private fun markApproved(
        id: String,
        connection: DeviceConnection,
    ) {
        attempt { store.write(id, connection.record.copy(pending = null)) }
        // A cancelled switch can restore this same open connection.
        connection.markApproved()
    }

    private suspend fun refreshProfile(connection: DeviceConnection) {
        val profile = attempt { readProfile(connection) }.getOrNull() ?: return
        serialized {
            if (current === connection) saved.value.active?.let { updateProfile(it, profile) }
        }
    }

    private fun updateProfile(
        entry: SavedPairing,
        profile: Profile,
    ) {
        if (entry.onDevice) return
        val updated = entry.withProfile(profile)
        val next = saved.value.copy(records = saved.value.records.map { if (it.id == entry.id) updated else it })
        if (next != saved.value) {
            attempt { store.writeIndex(next) }
            mutableSaved.value = next
        }
    }

    private fun connect(
        id: String,
        record: PairingRecord,
    ): DeviceConnection =
        DeviceConnection(
            record,
            tunnels,
            // The library inside this app plays without a connection, and is as quick to ask.
            downloads?.of(id)?.takeIf { record.onDeviceId == null },
            cacheFolder?.resolve(id)?.takeIf { record.onDeviceId == null },
            quality,
        ) {
            // Nobody can revoke the app's own library, and removing it deletes files.
            if (record.onDeviceId == null) scope.launch { serialized { removeLocked(id, LostConnection.REVOKED) } }
        }

    private suspend fun removeLocked(
        id: String,
        reason: LostConnection?,
    ) {
        val old = saved.value
        val entry = old.records.find { it.id == id } ?: return
        if (entry.onDevice) deleteOnDevice(id)
        val active = old.activeId == id
        val next = PairingIndex(old.records.filterNot { it.id == id }, old.activeId.takeUnless { active })
        val cleared = attempt { if (!entry.onDevice) store.clear(id) }
        if (reason == null && cleared.isFailure) throw IOException("Could not remove profile", cleared.exceptionOrNull())
        val savedIndex = attempt { store.writeIndex(next) }
        if (active) closeCurrent()
        downloads?.remove(id)
        cacheFolder?.resolve(id)?.deleteRecursively()
        mutableSaved.value = next
        if (active) {
            val error = if (cleared.isFailure || savedIndex.isFailure) LostConnection.STORAGE else reason
            publish(PairingState.Unpaired(error))
        }
        if (reason == null && savedIndex.isFailure) throw IOException("Could not update saved profiles", savedIndex.exceptionOrNull())
    }

    /** Deletes before unlisting, so an app closed in between still lists what is left. */
    private suspend fun deleteOnDevice(id: String) {
        val active = saved.value.activeId == id
        if (active) closeCurrent()
        attempt { engine?.deleteLibrary() }.onFailure {
            if (active) open(id, null)
            throw IOException("Could not delete the on-device library", it)
        }
        if (active) publish(PairingState.Restoring)
    }

    private suspend fun closeCurrent() {
        val connection = current ?: return
        stopPlayback(connection)
        maintenance?.cancel()
        release(connection)
    }

    private fun release(connection: DeviceConnection) {
        attempt(connection::close)
        if (connection.onDevice) attempt { engine?.close() }
    }

    /** A file in use or an app closed midway can leave a removed server's folder. */
    private fun sweepCache() {
        val ids = saved.value.records.map(SavedPairing::id)
        cacheFolder
            ?.listFiles()
            .orEmpty()
            .filter { it.name !in ids }
            .forEach(File::deleteRecursively)
    }

    private fun save(index: PairingIndex) {
        storage { store.writeIndex(index) }
        mutableSaved.value = index
    }

    private suspend fun <T> serialized(block: suspend () -> T): T = withContext(io) { mutex.withLock { block() } }

    private inline fun <T> storage(block: () -> T): T = attempt(block).getOrElse { throw IOException("Pairing storage failed", it) }

    private inline fun <T> attempt(block: () -> T): Result<T> =
        runCatching(block).onFailure { if (it is CancellationException || it !is Exception) throw it }

    // HTTP errors still reach the caller, so a 401 removes the revoked pairing.
    private suspend fun readOrNull(connection: DeviceConnection): Profile? =
        try {
            readProfile(connection)
        } catch (_: IOException) {
            null
        }

    private companion object {
        const val PENDING_TTL_MILLIS = 24 * 60 * 60 * 1000L

        /**
         * About four minutes of checks. A server drops a dismissed device's key, so over a tunnel
         * that looks the same as a server that is away.
         */
        const val MAX_UNANSWERED = 8
    }
}
