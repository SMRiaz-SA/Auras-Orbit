package utils

import (
	"net"
	"os"
	"path/filepath"
	"testing"

	"server/settings"
)

const testOrbitBlocklist = `# Auras Orbit peer exclusions v1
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

func TestReadBlockedIPRequiresVersionedValidatedDualStackList(t *testing.T) {
	settings.Path = t.TempDir()
	if _, err := ReadBlockedIP(); err == nil {
		t.Fatal("missing blocklist must fail closed")
	}

	path := filepath.Join(settings.Path, "blocklist")
	for _, content := range []string{
		"",
		"# Auras Orbit peer exclusions v1\n",
		"# Auras Orbit peer exclusions v1\n127.0.0.0/8\nnot-a-cidr\n",
		"# unknown policy version\n127.0.0.0/8\n",
	} {
		if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
			t.Fatal(err)
		}
		if _, err := ReadBlockedIP(); err == nil {
			t.Fatalf("invalid blocklist should fail closed: %q", content)
		}
	}

	if err := os.WriteFile(path, []byte(testOrbitBlocklist), 0o600); err != nil {
		t.Fatal(err)
	}
	list, err := ReadBlockedIP()
	if err != nil {
		t.Fatal(err)
	}
	if got := list.NumRanges(); got != 36 {
		t.Fatalf("unexpected number of validated ranges: got %d, want 36", got)
	}
	for _, address := range []string{
		"127.0.0.1", "10.20.30.40", "169.254.169.254", "192.0.0.0", "192.0.0.7", "192.0.0.8",
		"192.0.0.11", "192.0.0.169", "192.0.0.170", "192.0.0.171", "192.0.0.172", "192.0.0.255",
		"::1", "fc00::1", "fe80::1", "100:0:0:1::1", "3fff::1", "5f00::1",
		"::ffff:127.0.0.1",
	} {
		if _, blocked := list.Lookup(net.ParseIP(address)); !blocked {
			t.Errorf("required private address was not blocked: %s", address)
		}
	}
	for _, address := range []string{
		"8.8.8.8", "1.1.1.1", "192.0.0.9", "192.0.0.10",
		"2001:1::1", "2001:1::2", "2001:1::3", "2001:3::1", "2001:4:112::1", "2001:20::1", "2001:30::1",
		"::ffff:8.8.8.8", "3fff:1000::1", "2001:4860:4860::8888", "2606:4700:4700::1111",
	} {
		if region, blocked := list.Lookup(net.ParseIP(address)); blocked {
			t.Errorf("public control address was unexpectedly blocked: %s (%s)", address, region.String())
		}
	}
}

func TestReadBlockedIPRejectsUnsortedOrOverlappingRanges(t *testing.T) {
	settings.Path = t.TempDir()
	path := filepath.Join(settings.Path, "blocklist")
	content := `# Auras Orbit peer exclusions v1
127.0.0.0/8
10.0.0.0/8
100.64.0.0/10
169.254.0.0/16
172.16.0.0/12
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
2001::/23
2001:db8::/32
2002::/16
fc00::/7
fe80::/10
fec0::/10
ff00::/8
`
	if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := ReadBlockedIP(); err == nil {
		t.Fatal("unsorted policy ranges must fail closed")
	}
}
