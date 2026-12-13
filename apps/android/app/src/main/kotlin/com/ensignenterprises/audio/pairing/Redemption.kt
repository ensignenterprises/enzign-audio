package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.api.apis.DevicesApi
import com.ensignenterprises.audio.api.infrastructure.ApiClient
import com.ensignenterprises.audio.api.models.DeviceStatus
import com.ensignenterprises.audio.api.models.RedeemPairingRequest
import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.PendingApproval
import com.ensignenterprises.audio.connection.PinnedServer
import com.ensignenterprises.audio.connection.RemoteConnection
import com.ensignenterprises.audio.connection.Tunnels
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** Redeems a home-only code over pinned HTTPS. The device is approved at once. */
internal suspend fun redeemHome(
    qr: HomePairingCode,
    deviceName: String,
): PairingRecord {
    val device =
        qr.server
            .api(qr.server.client())
            .createService(DevicesApi::class.java)
            .redeemPairing(RedeemPairingRequest(code = qr.code, deviceName = deviceName, pairingId = qr.id))
    val record =
        device.lan?.takeIf {
            val returned = PinnedServer(it.address, it.pin)
            qr.server.origin == returned.origin && qr.server.pin == returned.pin
        } ?: throw IOException("Server did not return the pinned home connection")
    return PairingRecord(lan = record)
}

/**
 * Redeems a tailcat invite through a tunnel to its pairing-only address,
 * authenticated as a new device key that the server binds on success. The
 * server key in the invite authenticates the tunnel, so the returned home
 * address and pin need no further check. The device then waits for approval.
 */
internal suspend fun redeemRemote(
    qr: RemotePairingCode,
    deviceName: String,
    tunnels: Tunnels,
    now: Long,
): PairingRecord {
    val deviceKey = tunnels.newDeviceKey()
    val device =
        tunnels.open(qr.address, deviceKey).use { tunnel ->
            val client =
                OkHttpClient
                    .Builder()
                    .proxy(Proxy.NO_PROXY)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .retryOnConnectionFailure(false)
                    .readTimeout(REDEEM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .build()
            ApiClient(baseUrl = tunnel.baseUrl.resolve("api/v1").toString(), callFactory = client)
                .createService(DevicesApi::class.java)
                .redeemPairing(RedeemPairingRequest(code = qr.code, deviceName = deviceName))
        }
    return try {
        tunnels.checkAddress(device.serverAddress)
        val pending = device.status == DeviceStatus.pending // older servers omit it: approved
        PairingRecord(
            lan = device.lan,
            remote = RemoteConnection(device.serverAddress, deviceKey),
            pending = if (pending) PendingApproval(requireNotNull(device.fingerprint), now) else null,
        )
    } catch (error: IllegalArgumentException) {
        throw IOException("Server returned an invalid pairing", error)
    }
}

private const val REDEEM_TIMEOUT_SECONDS = 60L
