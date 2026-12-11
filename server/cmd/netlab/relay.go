package main

import (
	"context"
	"crypto/tls"
	"net"
	"net/http"
	"time"

	"tailscale.com/derp/derpserver"
	"tailscale.com/net/stun"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
)

// relay serves the upstream DERP handler and STUN replies on the private WAN.
func relay(tcpAddr, udpAddr, certFile, keyFile string) error {
	var lc net.ListenConfig
	udp, err := lc.ListenPacket(context.Background(), "udp4", udpAddr)
	if err != nil {
		return err
	}
	defer func() { _ = udp.Close() }()
	go answerSTUN(udp)

	d := derpserver.New(key.NewNode(), logger.Discard)
	defer func() { _ = d.Close() }()
	mux := http.NewServeMux()
	mux.Handle("/derp", derpserver.Handler(d))
	mux.HandleFunc("GET /ready", func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	})
	protocols := new(http.Protocols)
	protocols.SetHTTP1(true) // DERP upgrades an HTTP/1.1 connection.
	srv := &http.Server{
		Addr:              tcpAddr,
		Handler:           mux,
		ReadHeaderTimeout: 5 * time.Second,
		Protocols:         protocols,
		TLSConfig:         &tls.Config{MinVersion: tls.VersionTLS12},
	}
	return srv.ListenAndServeTLS(certFile, keyFile)
}

func answerSTUN(udp net.PacketConn) {
	buf := make([]byte, 2048)
	for {
		n, addr, err := udp.ReadFrom(buf)
		if err != nil {
			return
		}
		if tx, err := stun.ParseBindingRequest(buf[:n]); err == nil {
			_, _ = udp.WriteTo(stun.Response(tx, addr.(*net.UDPAddr).AddrPort()), addr)
		}
	}
}
