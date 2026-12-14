// Command netlab runs the private DERP/STUN fixture and stand-in app used by
// tests/netlab. The Enzign Archive server runs as its own production binary.
package main

import (
	"context"
	"fmt"
	"os"
	"time"
)

func main() {
	if err := run(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, "netlab:", err)
		os.Exit(1)
	}
}

func run(args []string) error {
	if len(args) == 5 && args[0] == "relay" {
		return relay(args[1], args[2], args[3], args[4])
	}
	ctx, cancel := context.WithTimeout(context.Background(), 50*time.Second)
	defer cancel()
	switch {
	case len(args) == 6 && args[0] == "pair":
		return pair(ctx, args[1], args[2], args[3], args[4], args[5])
	case len(args) == 4 && args[0] == "play":
		return play(ctx, args[1], args[2], args[3])
	default:
		return fmt.Errorf("usage: netlab relay TCP UDP CERT KEY | pair SOCKET STATE HOST DERP_PORT STUN_PORT | play STATE WAV PATH")
	}
}
