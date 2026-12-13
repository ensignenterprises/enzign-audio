package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"os"
	"strconv"

	"github.com/tailscale/tailcat"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"

	"github.com/ensignenterprises/enzign-audio/server/internal/apiclient"
)

const apiBase = "http://server/api/v1"

type deviceState struct {
	Key     key.NodePrivate
	Address tailcat.Addr
}

// pair creates a QR through the local admin API and redeems its encoded
// contents through the pairing listener using the app's own tailcat key.
func pair(ctx context.Context, socket, stateFile, host, derpPort, stunPort string) error {
	adminHTTP := &http.Client{Transport: &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return (&net.Dialer{}).DialContext(ctx, "unix", socket)
		},
	}}
	defer adminHTTP.CloseIdleConnections()
	admin, err := apiclient.NewClientWithResponses(apiBase, apiclient.WithHTTPClient(adminHTTP))
	if err != nil {
		return err
	}
	created, err := admin.CreatePairingWithResponse(ctx, apiclient.PairingRequest{ProfileName: "Owner"})
	if err != nil {
		return fmt.Errorf("create pairing: %w", err)
	}
	if created.JSON201 == nil {
		return fmt.Errorf("create pairing: %s", created.Status())
	}
	link, err := url.Parse(created.JSON201.Link)
	if err != nil || link.Scheme != "enzign-audio" || link.Host != "pair" {
		return errors.New("invalid QR payload")
	}
	addr := tailcat.Addr(link.Query().Get("addr"))
	if err := checkRelay(addr, host, derpPort, stunPort); err != nil {
		return fmt.Errorf("pairing address: %w", err)
	}

	private := key.NewNode()
	pairingNode := &tailcat.Client{Server: addr, Key: private, Logf: logger.Discard}
	defer func() { _ = pairingNode.Close() }()
	clientHTTP := tunnelHTTP(pairingNode)
	defer clientHTTP.CloseIdleConnections()
	client, err := apiclient.NewClientWithResponses(apiBase, apiclient.WithHTTPClient(clientHTTP))
	if err != nil {
		return err
	}
	redeemed, err := client.RedeemPairingWithResponse(ctx, apiclient.RedeemPairingRequest{
		Code:       link.Query().Get("code"),
		DeviceName: "Netlab phone",
	})
	if err != nil {
		return fmt.Errorf("redeem pairing: %w", err)
	}
	if redeemed.JSON200 == nil {
		return fmt.Errorf("redeem pairing: %s", redeemed.Status())
	}
	// Remote pairings wait for the admin, as Rain approves a friend's phone.
	if redeemed.JSON200.Status == nil || *redeemed.JSON200.Status != apiclient.Pending || redeemed.JSON200.Fingerprint == nil {
		return errors.New("redeem pairing: expected a pending device with a fingerprint")
	}
	approved, err := admin.ApproveDeviceWithResponse(ctx, redeemed.JSON200.DeviceId)
	if err != nil {
		return fmt.Errorf("approve device: %w", err)
	}
	if approved.StatusCode() != http.StatusNoContent {
		return fmt.Errorf("approve device: %s", approved.Status())
	}
	addr = tailcat.Addr(redeemed.JSON200.ServerAddress)
	if err := checkRelay(addr, host, derpPort, stunPort); err != nil {
		return fmt.Errorf("main address: %w", err)
	}
	state, err := json.Marshal(deviceState{Key: private, Address: addr})
	if err != nil {
		return err
	}
	return os.WriteFile(stateFile, state, 0o600) //nolint:gosec // path comes from the private lab script
}

func checkRelay(addr tailcat.Addr, host, derpPort, stunPort string) error {
	info, err := tailcat.ParseAddr(addr)
	if err != nil {
		return errors.New("invalid tailcat address")
	}
	if info.RegionID != 0 || len(info.Region) != 1 || len(info.Region[0].Nodes) != 1 {
		return errors.New("expected exactly one embedded custom relay node")
	}
	n := info.Region[0].Nodes[0]
	if n.HostName != host || strconv.Itoa(n.DERPPort) != derpPort || strconv.Itoa(n.STUNPort) != stunPort ||
		n.InsecureForTests || n.CertName != "" {
		return errors.New("unexpected custom relay endpoint or TLS settings")
	}
	return nil
}

func tunnelHTTP(node *tailcat.Client) *http.Client {
	return &http.Client{Transport: &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return node.DialTCPPort(ctx, 80)
		},
	}}
}
