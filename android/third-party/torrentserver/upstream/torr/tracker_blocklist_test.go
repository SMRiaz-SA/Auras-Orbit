package torr

import (
	"bufio"
	"context"
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"server/settings"
	"server/torr/storage/torrstor"
	"server/torr/utils"

	"github.com/anacrolix/torrent"
	"github.com/anacrolix/torrent/iplist"
	"github.com/anacrolix/torrent/metainfo"
	"github.com/anacrolix/torrent/tracker"
)

const trackerTestBlocklist = `# Auras Orbit peer exclusions v1
0.0.0.0/8
10.0.0.0/8
100.64.0.0/10
127.0.0.0/8
169.254.0.0/16
172.16.0.0/12
192.0.0.0/29
192.0.0.8/32
192.0.0.11/32
192.0.0.12/30
192.0.0.16/28
192.0.0.32/27
192.0.0.64/26
192.0.0.128/25
192.0.2.0/24
192.88.99.0/24
192.168.0.0/16
198.18.0.0/15
198.51.100.0/24
203.0.113.0/24
224.0.0.0/4
240.0.0.0/4
::/128
::1/128
64:ff9b:1::/48
100::/64
100:0:0:1::/64
2001::/23
2001:db8::/32
2002::/16
3fff::/20
5f00::/16
fc00::/7
fe80::/10
fec0::/10
ff00::/8
`

func TestNativeTrackerBlocklistPositiveControlAndPrivateDenial(t *testing.T) {
	var requests atomic.Int32
	trackerServer := httptest.NewServer(http.HandlerFunc(func(response http.ResponseWriter, request *http.Request) {
		requests.Add(1)
		response.Header().Set("Content-Type", "application/octet-stream")
		_, _ = fmt.Fprint(response, "d8:intervali60e5:peers0:e")
	}))
	defer trackerServer.Close()

	// Positive control: the exact local fixture is reachable when the engine is explicitly
	// constructed without an IP blocklist.
	client := newTrackerTestClient(t, nil)
	addTrackerTestTorrent(t, client, trackerServer.URL+"/announce")
	select {
	case <-waitForTrackerHit(&requests):
	case <-time.After(3 * time.Second):
		client.Close()
		t.Fatal("positive-control local tracker was not reached without a blocklist")
	}
	client.Close()
	requests.Store(0)

	// The production reader parses the same versioned file Android writes before native start.
	settings.Path = t.TempDir()
	if err := os.WriteFile(filepath.Join(settings.Path, "blocklist"),
		[]byte(trackerTestBlocklist), 0o600); err != nil {
		t.Fatal(err)
	}
	blocklist, err := utils.ReadBlockedIP()
	if err != nil {
		t.Fatalf("production blocklist rejected: %v", err)
	}
	client = newTrackerTestClient(t, blocklist)
	addTrackerTestTorrent(t, client, trackerServer.URL+"/announce")
	time.Sleep(600 * time.Millisecond)
	client.Close()
	if got := requests.Load(); got != 0 {
		t.Fatalf("private local tracker received %d requests with the validated blocklist", got)
	}
}

func TestNativeServerConnectFailsClosedWhenBlocklistIsMissing(t *testing.T) {
	settings.Path = t.TempDir()
	server := NewBTS()
	if err := server.Connect(); err == nil {
		server.Disconnect()
		t.Fatal("native client started without its required peer/tracker blocklist")
	}
	if server.client != nil {
		t.Fatal("native client was created after blocklist loading failed")
	}
}

func TestNoPortHTTPTrackerDialFiltersDNSAndRedirectDestinations(t *testing.T) {
	settings.Path = t.TempDir()
	if err := os.WriteFile(filepath.Join(settings.Path, "blocklist"),
		[]byte(trackerTestBlocklist), 0o600); err != nil {
		t.Fatal(err)
	}
	blocklist, err := utils.ReadBlockedIP()
	if err != nil {
		t.Fatalf("production blocklist rejected: %v", err)
	}

	resolver := staticTrackerResolver{
		"private.tracker.test":  {net.ParseIP("127.0.0.1")},
		"mixed.tracker.test":    {net.ParseIP("8.8.8.8"), net.ParseIP("127.0.0.1")},
		"public.tracker.test":   {net.ParseIP("8.8.8.8")},
		"redirect.tracker.test": {net.ParseIP("127.0.0.1")},
	}

	privateDialer := &scriptedTrackerDialer{}
	privateTracker := tracker.Announce{
		TrackerUrl:         "http://private.tracker.test/announce",
		HostHeader:         "private.tracker.test",
		TrackerDialContext: utils.NewTrackerDialContext(blocklist, resolver, privateDialer),
	}
	if _, err := privateTracker.Do(); err == nil {
		t.Fatal("no-port tracker resolving to a private address must be rejected")
	}
	if len(privateDialer.calls) != 0 {
		t.Fatalf("private DNS target was dialed: %v", privateDialer.calls)
	}
	mixedDialer := &scriptedTrackerDialer{}
	mixedTracker := tracker.Announce{
		TrackerUrl:         "http://mixed.tracker.test/announce",
		HostHeader:         "mixed.tracker.test",
		TrackerDialContext: utils.NewTrackerDialContext(blocklist, resolver, mixedDialer),
	}
	if _, err := mixedTracker.Do(); err == nil {
		t.Fatal("DNS answer containing a private address must be rejected as a whole")
	}
	if len(mixedDialer.calls) != 0 {
		t.Fatalf("mixed private/public DNS answer allowed a dial: %v", mixedDialer.calls)
	}

	publicDialer := &scriptedTrackerDialer{responses: []string{trackerHTTPResponse(200, "", "d8:intervali60e5:peers0:e")}}
	publicTracker := tracker.Announce{
		TrackerUrl:         "http://public.tracker.test/announce",
		HostHeader:         "public.tracker.test",
		TrackerDialContext: utils.NewTrackerDialContext(blocklist, resolver, publicDialer),
	}
	if _, err := publicTracker.Do(); err != nil {
		t.Fatalf("public no-port tracker control failed: %v", err)
	}
	if len(publicDialer.calls) != 1 || publicDialer.calls[0] != "8.8.8.8:80" {
		t.Fatalf("public tracker was not pinned to its validated literal: %v", publicDialer.calls)
	}

	redirectDialer := &scriptedTrackerDialer{responses: []string{
		trackerHTTPResponse(302, "http://redirect.tracker.test/announce", ""),
	}}
	redirectTracker := tracker.Announce{
		TrackerUrl:         "http://public.tracker.test/announce",
		HostHeader:         "public.tracker.test",
		TrackerDialContext: utils.NewTrackerDialContext(blocklist, resolver, redirectDialer),
	}
	if _, err := redirectTracker.Do(); err == nil {
		t.Fatal("tracker redirect to a private DNS target must be rejected")
	}
	if len(redirectDialer.calls) != 1 || redirectDialer.calls[0] != "8.8.8.8:80" {
		t.Fatalf("redirect attempted to dial a private target: %v", redirectDialer.calls)
	}
}

func TestHTTPTrackerRequiresTrustedTLSCertificate(t *testing.T) {
	server := httptest.NewTLSServer(http.HandlerFunc(func(response http.ResponseWriter, _ *http.Request) {
		response.Header().Set("Content-Type", "application/octet-stream")
		_, _ = io.WriteString(response, "d8:intervali60e5:peers0:e")
	}))
	defer server.Close()
	endpoint, err := url.Parse(server.URL)
	if err != nil {
		t.Fatalf("parse HTTPS test tracker URL: %v", err)
	}
	trustedRoots := x509.NewCertPool()
	trustedRoots.AddCert(server.Certificate())
	blocklist := allowAllTrackerAddresses{}
	trackerURL := "https://127.0.0.1:" + endpoint.Port() + "/announce"
	makeAnnounce := func(roots *x509.CertPool) tracker.Announce {
		return tracker.Announce{
			TrackerUrl:         trackerURL,
			HostHeader:         "127.0.0.1:" + endpoint.Port(),
			ServerName:         "127.0.0.1",
			TLSClientConfig:    &tls.Config{RootCAs: roots},
			TrackerDialContext: utils.NewTrackerDialContext(blocklist, nil, nil),
		}
	}
	if _, err := makeAnnounce(trustedRoots).Do(); err != nil {
		t.Fatalf("tracker with an explicitly trusted certificate failed: %v", err)
	}
	if _, err := makeAnnounce(x509.NewCertPool()).Do(); err == nil {
		t.Fatal("self-signed tracker certificate must fail when its root is untrusted")
	}
}

type allowAllTrackerAddresses struct{}

func (allowAllTrackerAddresses) Lookup(net.IP) (iplist.Range, bool) {
	return iplist.Range{}, false
}

func (allowAllTrackerAddresses) NumRanges() int { return 0 }

type staticTrackerResolver map[string][]net.IP

func (resolver staticTrackerResolver) LookupIPAddr(_ context.Context, host string) ([]net.IPAddr, error) {
	addresses, ok := resolver[host]
	if !ok {
		return nil, fmt.Errorf("unknown test tracker host %q", host)
	}
	results := make([]net.IPAddr, 0, len(addresses))
	for _, address := range addresses {
		results = append(results, net.IPAddr{IP: address})
	}
	return results, nil
}

type scriptedTrackerDialer struct {
	calls     []string
	responses []string
}

func (dialer *scriptedTrackerDialer) DialContext(_ context.Context, _, address string) (net.Conn, error) {
	dialer.calls = append(dialer.calls, address)
	index := len(dialer.calls) - 1
	if index >= len(dialer.responses) {
		return nil, fmt.Errorf("no scripted response for %s", address)
	}
	client, server := net.Pipe()
	go func(response string) {
		defer server.Close()
		if _, err := http.ReadRequest(bufio.NewReader(server)); err != nil {
			return
		}
		_, _ = io.WriteString(server, response)
	}(dialer.responses[index])
	return client, nil
}

func trackerHTTPResponse(status int, location, body string) string {
	statusText := "OK"
	if status == 302 {
		statusText = "Found"
	}
	response := fmt.Sprintf("HTTP/1.1 %d %s\r\nContent-Length: %d\r\nConnection: close\r\n",
		status, statusText, len(body))
	if location != "" {
		response += "Location: " + location + "\r\n"
	}
	return response + "\r\n" + body
}

func waitForTrackerHit(requests *atomic.Int32) <-chan struct{} {
	hit := make(chan struct{}, 1)
	go func() {
		deadline := time.After(3 * time.Second)
		for requests.Load() == 0 {
			select {
			case <-deadline:
				return
			default:
				time.Sleep(10 * time.Millisecond)
			}
		}
		hit <- struct{}{}
	}()
	return hit
}

func newTrackerTestClient(t *testing.T, blocklist iplist.Ranger) *torrent.Client {
	t.Helper()
	config := torrent.NewDefaultClientConfig()
	config.DataDir = t.TempDir()
	config.DefaultStorage = torrstor.NewStorage(0)
	config.DisableIPv6 = true
	config.DisablePEX = true
	config.DisableTCP = true
	config.DisableUTP = true
	config.NoDHT = true
	config.NoDefaultPortForwarding = true
	config.ListenPort = 0
	config.IPBlocklist = blocklist
	client, err := torrent.NewClient(config)
	if err != nil {
		t.Fatalf("create tracker policy test client: %v", err)
	}
	return client
}

func addTrackerTestTorrent(t *testing.T, client *torrent.Client, trackerURL string) {
	t.Helper()
	var hash metainfo.Hash
	hash[0] = 42
	_, _, err := client.AddTorrentSpec(&torrent.TorrentSpec{
		InfoHash: hash,
		Trackers: [][]string{{trackerURL}},
	})
	if err != nil {
		t.Fatalf("add tracker policy test torrent: %v", err)
	}
}
