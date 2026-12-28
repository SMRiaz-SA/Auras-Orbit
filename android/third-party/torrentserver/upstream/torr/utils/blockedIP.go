package utils

import (
	"bufio"
	"bytes"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"sort"
	"strings"

	"server/settings"

	"github.com/anacrolix/torrent/iplist"
)

const (
	orbitPeerBlocklistHeader = "# Auras Orbit peer exclusions v1"
	maxPeerBlocklistBytes    = 16 * 1024
)

type orbitIPBlocklist struct {
	ipv4 []iplist.Range
	ipv6 []iplist.Range
}

var orbitPublicIPv6Exceptions = mustParseOrbitRanges([]string{
	"2001:1::1/128", "2001:1::2/128", "2001:1::3/128", "2001:3::/32", "2001:4:112::/48",
	"2001:20::/28", "2001:30::/28",
})

func (list *orbitIPBlocklist) Lookup(ip net.IP) (iplist.Range, bool) {
	if ip == nil {
		return iplist.Range{}, false
	}
	if ipv4 := ip.To4(); ipv4 != nil {
		return lookupOrbitRanges(list.ipv4, ipv4)
	}
	if ipv6 := ip.To16(); ipv6 != nil {
		for _, exception := range orbitPublicIPv6Exceptions {
			if exception.Contains(ipv6) {
				return iplist.Range{}, false
			}
		}
		return lookupOrbitRanges(list.ipv6, ipv6)
	}
	return iplist.Range{}, false
}

func mustParseOrbitRanges(cidrs []string) []*net.IPNet {
	ranges := make([]*net.IPNet, 0, len(cidrs))
	for _, cidr := range cidrs {
		_, network, err := net.ParseCIDR(cidr)
		if err != nil {
			panic(fmt.Errorf("parse Orbit IP exception %q: %w", cidr, err))
		}
		ranges = append(ranges, network)
	}
	return ranges
}

func lookupOrbitRanges(ranges []iplist.Range, ip net.IP) (iplist.Range, bool) {
	index := sort.Search(len(ranges), func(index int) bool {
		return bytes.Compare(ranges[index].Last, ip) >= 0
	})
	if index >= len(ranges) || bytes.Compare(ranges[index].First, ip) > 0 {
		return iplist.Range{}, false
	}
	return ranges[index], true
}

func (list *orbitIPBlocklist) NumRanges() int {
	if list == nil {
		return 0
	}
	return len(list.ipv4) + len(list.ipv6)
}

func ReadBlockedIP() (iplist.Ranger, error) {
	if settings.Path == "" {
		return nil, errors.New("torrent blocklist path is empty")
	}
	path := filepath.Join(settings.Path, "blocklist")
	info, err := os.Stat(path)
	if err != nil {
		return nil, fmt.Errorf("read torrent blocklist: %w", err)
	}
	if !info.Mode().IsRegular() || info.Size() <= 0 || info.Size() > maxPeerBlocklistBytes {
		return nil, errors.New("torrent blocklist has an invalid file type or size")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, fmt.Errorf("read torrent blocklist: %w", err)
	}
	if len(data) == 0 || len(data) > maxPeerBlocklistBytes {
		return nil, errors.New("torrent blocklist has an invalid size")
	}

	scanner := bufio.NewScanner(bytes.NewReader(data))
	scanner.Buffer(make([]byte, 1024), maxPeerBlocklistBytes)
	var ipv4Ranges, ipv6Ranges []iplist.Range
	var previous4, previous6 net.IP
	headerSeen := false
	ipv6Started := false
	for lineNumber := 1; scanner.Scan(); lineNumber++ {
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		if strings.HasPrefix(line, "#") {
			if line != orbitPeerBlocklistHeader || headerSeen {
				return nil, fmt.Errorf("torrent blocklist has an invalid header on line %d", lineNumber)
			}
			headerSeen = true
			continue
		}
		if !headerSeen {
			return nil, fmt.Errorf("torrent blocklist header is missing before line %d", lineNumber)
		}
		parsedIP, network, parseErr := net.ParseCIDR(line)
		if parseErr != nil || network == nil || network.String() != line {
			return nil, fmt.Errorf("torrent blocklist has an invalid canonical CIDR on line %d", lineNumber)
		}
		first, mask, family := network.IP, network.Mask, 6
		if parsedIP.To4() != nil {
			first = network.IP.To4()
			family = 4
		} else {
			first = network.IP.To16()
		}
		if first == nil || len(first) != len(mask) {
			return nil, fmt.Errorf("torrent blocklist has an invalid address family on line %d", lineNumber)
		}
		last := append(net.IP(nil), first...)
		for index := range last {
			last[index] |= ^mask[index]
		}
		if family == 4 {
			if ipv6Started || (previous4 != nil && bytes.Compare(previous4, first) >= 0) {
				return nil, fmt.Errorf("torrent blocklist IPv4 ranges are unsorted or overlapping on line %d", lineNumber)
			}
			ipv4Ranges = append(ipv4Ranges, iplist.Range{
				First: first, Last: last, Description: "Orbit private or reserved IPv4 range",
			})
			previous4 = last
			continue
		}
		ipv6Started = true
		if previous6 != nil && bytes.Compare(previous6, first) >= 0 {
			return nil, fmt.Errorf("torrent blocklist IPv6 ranges are unsorted or overlapping on line %d", lineNumber)
		}
		ipv6Ranges = append(ipv6Ranges, iplist.Range{
			First: first, Last: last, Description: "Orbit private or reserved IPv6 range",
		})
		previous6 = last
	}
	if err := scanner.Err(); err != nil {
		return nil, fmt.Errorf("scan torrent blocklist: %w", err)
	}
	if !headerSeen || len(ipv4Ranges) < 17 || len(ipv6Ranges) < 14 {
		return nil, errors.New("torrent blocklist is missing required address families or ranges")
	}

	list := &orbitIPBlocklist{ipv4: ipv4Ranges, ipv6: ipv6Ranges}
	for _, address := range []string{
		"0.1.2.3", "10.0.0.1", "100.64.0.1", "127.0.0.1", "169.254.1.1", "172.16.0.1",
		"192.0.0.0", "192.0.0.7", "192.0.0.8", "192.0.0.11", "192.0.0.169", "192.0.0.170",
		"192.0.0.171", "192.0.0.172", "192.0.0.255",
		"192.0.2.1", "192.88.99.1", "192.168.0.1", "198.18.0.1", "198.51.100.1", "203.0.113.1",
		"224.0.0.1", "240.0.0.1", "::", "::1", "64:ff9b:1::1", "100::1", "2001::1",
		"100:0:0:1::1", "3fff::1", "5f00::1", "2001:db8::1", "2002::1", "fc00::1", "fe80::1",
		"fec0::1", "ff00::1",
	} {
		if _, blocked := list.Lookup(net.ParseIP(address)); !blocked {
			return nil, fmt.Errorf("torrent blocklist does not cover required address class %q", address)
		}
	}
	for _, address := range []string{
		"8.8.8.8", "1.1.1.1", "192.0.0.9", "192.0.0.10",
		"2001:1::1", "2001:1::2", "2001:1::3", "2001:3::1", "2001:4:112::1", "2001:20::1", "2001:30::1",
		"3fff:1000::1", "2001:4860:4860::8888", "2606:4700:4700::1111",
	} {
		if region, blocked := list.Lookup(net.ParseIP(address)); blocked {
			return nil, fmt.Errorf("torrent blocklist unexpectedly blocks public address %q in %s", address, region.String())
		}
	}
	return list, nil
}
