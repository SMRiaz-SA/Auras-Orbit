package utils

import (
	"context"
	"errors"
	"fmt"
	"net"
	"strconv"
	"time"

	"github.com/anacrolix/torrent/iplist"
)

// TrackerIPResolver resolves hostnames for the tracker egress guard.
type TrackerIPResolver interface {
	LookupIPAddr(context.Context, string) ([]net.IPAddr, error)
}

// TrackerContextDialer dials an already-resolved tracker destination.
type TrackerContextDialer interface {
	DialContext(context.Context, string, string) (net.Conn, error)
}

// NewTrackerDialContext resolves each tracker transport dial, rejects a DNS result
// containing any blocked address, then connects only to a validated numeric IP.
// The custom resolver and dialer parameters make the policy deterministic in tests.
func NewTrackerDialContext(blocklist iplist.Ranger, resolver TrackerIPResolver,
	dialer TrackerContextDialer) func(context.Context, string, string) (net.Conn, error) {
	if resolver == nil {
		resolver = net.DefaultResolver
	}
	if dialer == nil {
		dialer = &net.Dialer{Timeout: 15 * time.Second}
	}
	return func(ctx context.Context, network, address string) (net.Conn, error) {
		if blocklist == nil {
			return nil, errors.New("tracker IP blocklist is unavailable")
		}
		if network != "tcp" && network != "tcp4" && network != "tcp6" {
			return nil, fmt.Errorf("unsupported tracker dial network %q", network)
		}
		host, port, err := net.SplitHostPort(address)
		if err != nil || host == "" {
			return nil, errors.New("invalid tracker dial address")
		}
		if number, parseErr := strconv.Atoi(port); parseErr != nil || number < 1 || number > 65535 {
			return nil, errors.New("invalid tracker dial port")
		}

		var addresses []net.IPAddr
		if literal := net.ParseIP(host); literal != nil {
			addresses = []net.IPAddr{{IP: literal}}
		} else {
			addresses, err = resolver.LookupIPAddr(ctx, host)
			if err != nil {
				return nil, fmt.Errorf("resolve tracker destination: %w", err)
			}
		}
		if len(addresses) == 0 {
			return nil, errors.New("tracker destination has no addresses")
		}

		candidates := make([]net.IP, 0, len(addresses))
		for _, resolved := range addresses {
			if resolved.Zone != "" || resolved.IP == nil || resolved.IP.To16() == nil {
				return nil, errors.New("tracker destination returned an invalid address")
			}
			ip := append(net.IP(nil), resolved.IP...)
			if _, blocked := blocklist.Lookup(ip); blocked {
				return nil, errors.New("tracker destination is blocked")
			}
			if (network == "tcp4" && ip.To4() == nil) || (network == "tcp6" && ip.To4() != nil) {
				continue
			}
			duplicate := false
			for _, candidate := range candidates {
				if candidate.Equal(ip) {
					duplicate = true
					break
				}
			}
			if !duplicate {
				candidates = append(candidates, ip)
			}
		}
		if len(candidates) == 0 {
			return nil, errors.New("tracker destination has no address for dial network")
		}

		var lastErr error
		for _, candidate := range candidates {
			// The dial target is an IP literal, so net.Dialer cannot perform a second,
			// attacker-controlled DNS lookup between validation and connection.
			if _, blocked := blocklist.Lookup(candidate); blocked {
				return nil, errors.New("tracker destination is blocked")
			}
			conn, dialErr := dialer.DialContext(ctx, network,
				net.JoinHostPort(candidate.String(), port))
			if dialErr == nil {
				return conn, nil
			}
			lastErr = dialErr
		}
		return nil, fmt.Errorf("dial validated tracker destination: %w", lastErr)
	}
}
