package torrent

import (
	"net"
	"net/url"
	"testing"
)

func TestOrbitTrackerURLPinsNoPortTrackersToValidatedAddress(t *testing.T) {
	validatedIP := net.ParseIP("8.8.8.8")
	if validatedIP == nil {
		t.Fatal("test address is invalid")
	}
	tests := []struct {
		name     string
		scheme   string
		port     string
		wantPort string
	}{
		{name: "udp", scheme: "udp", wantPort: "80"},
		{name: "udp4", scheme: "udp4", wantPort: "80"},
		{name: "http", scheme: "http", wantPort: "80"},
		{name: "https", scheme: "https", wantPort: "443"},
		{name: "existing port", scheme: "udp", port: "6969", wantPort: "6969"},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			host := "tracker.example"
			if test.port != "" {
				host = net.JoinHostPort(host, test.port)
			}
			scraper := trackerScraper{u: url.URL{Scheme: test.scheme, Host: host, Path: "/announce"}}
			pinned, err := url.Parse(scraper.trackerUrl(validatedIP))
			if err != nil {
				t.Fatalf("parse pinned tracker URL: %v", err)
			}
			if pinned.Hostname() != validatedIP.String() || pinned.Port() != test.wantPort {
				t.Fatalf("tracker URL was not pinned: got %q, want IP %s and port %s",
					pinned.String(), validatedIP, test.wantPort)
			}
		})
	}
}
