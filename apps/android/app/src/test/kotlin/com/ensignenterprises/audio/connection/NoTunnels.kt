package com.ensignenterprises.audio.connection

/** For home-only tests: opening a tunnel is a test failure. */
internal object NoTunnels : Tunnels {
    override fun newDeviceKey(): String = error("Unexpected tunnel")

    override fun checkAddress(address: String): Unit = error("Unexpected tunnel")

    override fun open(
        address: String,
        deviceKey: String,
    ): Tunnel = error("Unexpected tunnel")
}
