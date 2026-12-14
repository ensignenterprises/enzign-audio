package com.ensignenterprises.audio.api.apis

import com.ensignenterprises.audio.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import com.squareup.moshi.Json

import com.ensignenterprises.audio.api.models.DeviceList
import com.ensignenterprises.audio.api.models.PairedDevice
import com.ensignenterprises.audio.api.models.Pairing
import com.ensignenterprises.audio.api.models.PairingRequest
import com.ensignenterprises.audio.api.models.Problem
import com.ensignenterprises.audio.api.models.RedeemPairingRequest

interface DevicesApi {
    /**
     * POST devices/{deviceId}/approval
     * Approve a pending device
     * Requires an admin. Lets a device paired over tailcat use the server. Approving an approved device succeeds. To dismiss a pending device, revoke it.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: The device is approved.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *
     * @param deviceId
     * @return [Unit]
     */
    @POST("devices/{deviceId}/approval")
    suspend fun approveDevice(@Path("deviceId") deviceId: kotlin.String)

    /**
     * POST devices/pairings
     * Create a single-use pairing code
     * Requires an admin. Creates a code valid for five minutes, or for validMinutes when pairing over tailcat. With remote access enabled, it starts tailcat on demand unless homeOnly is true. Home-only codes are redeemed over pinned HTTPS. Show link as a QR code or share it privately; the app redeems it once. A device paired over tailcat waits for approval (approveDevice).
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 201: The pairing code and the address that accepts it.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *  - 429: RFC 9457 problem details.
     *  - 503: RFC 9457 problem details.
     *
     * @param pairingRequest
     * @return [Pairing]
     */
    @POST("devices/pairings")
    suspend fun createPairing(@Body pairingRequest: PairingRequest): Pairing

    /**
     * GET devices
     * List paired devices
     * Requires an admin. Devices are ordered by pairing time.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 200: All paired devices.
     *  - 403: RFC 9457 problem details.
     *
     * @return [DeviceList]
     */
    @GET("devices")
    suspend fun listDevices(): DeviceList

    /**
     * POST devices/pairings/redeem
     * Redeem a pairing code
     * Redeem a tailcat code on its pairing-only tailcat address, or a home-only code on the advertised HTTPS origin after verifying the QR code&#39;s pin. Send pairingId for home-only codes. The code is consumed by its first correct use.
     * Responses:
     *  - 200: The device is paired.
     *  - 400: RFC 9457 problem details.
     *  - 403: RFC 9457 problem details.
     *  - 409: RFC 9457 problem details.
     *
     * @param redeemPairingRequest
     * @return [PairedDevice]
     */
    @POST("devices/pairings/redeem")
    suspend fun redeemPairing(@Body redeemPairingRequest: RedeemPairingRequest): PairedDevice

    /**
     * DELETE devices/{deviceId}
     * Revoke a paired device
     * Requires an admin. Revokes access on both transports and cancels active requests from the device.
     * Responses:
     *  - 401: The LAN HTTPS request did not provide a valid device credential.
     *  - 204: The device was revoked.
     *  - 403: RFC 9457 problem details.
     *  - 404: RFC 9457 problem details.
     *
     * @param deviceId
     * @return [Unit]
     */
    @DELETE("devices/{deviceId}")
    suspend fun revokeDevice(@Path("deviceId") deviceId: kotlin.String)

}
