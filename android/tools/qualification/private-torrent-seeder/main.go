package main

import (
	"bufio"
	"bytes"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"flag"
	"fmt"
	"github.com/anacrolix/torrent"
	"github.com/anacrolix/torrent/metainfo"
	"github.com/anacrolix/torrent/storage"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"sync"
	"time"
)

// readGate controls fixture payload reads only. Tracker and peer addresses stay fixed.
type readGate struct {
	mode    string
	resume  chan struct{}
	once    sync.Once
	start   sync.Once
	blocked sync.Once
}

type seedStorage struct {
	data []byte
	gate *readGate
}

func (s *seedStorage) OpenTorrent(*metainfo.Info, metainfo.Hash) (storage.TorrentImpl, error) {
	return s, nil
}
func (s *seedStorage) Close() error { return nil }
func (s *seedStorage) Piece(p metainfo.Piece) storage.PieceImpl {
	return &seedPiece{io.NewSectionReader(bytes.NewReader(s.data), p.Offset(), p.Length()), s.gate}
}

type seedPiece struct {
	*io.SectionReader
	gate *readGate
}

func (p *seedPiece) ReadAt(b []byte, offset int64) (int, error) {
	if p.gate.mode != "healthy" {
		p.gate.blocked.Do(func() { fmt.Println("ORBIT_PAYLOAD_BLOCKED") })
		if p.gate.mode == "delay" {
			p.gate.start.Do(func() {
				time.AfterFunc(10*time.Second, func() {
					p.gate.once.Do(func() { close(p.gate.resume) })
				})
			})
		}
		select {
		case <-p.gate.resume:
		case <-time.After(180 * time.Second):
			return 0, errors.New("fixture read gate timed out")
		}
	}
	return p.SectionReader.ReadAt(b, offset)
}

func (*seedPiece) WriteAt([]byte, int64) (int, error) { return 0, errors.New("read-only fixture") }
func (*seedPiece) MarkComplete() error                { return nil }
func (*seedPiece) MarkNotComplete() error             { return nil }
func (*seedPiece) Completion() storage.Completion {
	return storage.Completion{Complete: true, Ok: true}
}
func main() {
	mode := flag.String("mode", "healthy", "healthy, delay, or stall")
	nonce := flag.String("nonce", "", "optional local fixture identity")
	flag.Parse()
	if len(*nonce) > 32 || (*nonce != "" && !regexp.MustCompile("^[a-z0-9]+$").MatchString(*nonce)) {
		log.Fatal("invalid fixture identity")
	}
	if *mode != "healthy" && *mode != "delay" && *mode != "stall" {
		log.Fatal("invalid fixture mode")
	}
	gate := &readGate{mode: *mode, resume: make(chan struct{})}
	stop := make(chan struct{})
	go func() {
		scanner := bufio.NewScanner(os.Stdin)
		for scanner.Scan() {
			if scanner.Text() == "resume" {
				gate.once.Do(func() { close(gate.resume) })
			}
			if scanner.Text() == "stop" {
				close(stop)
				return
			}
		}
	}()
	dir, err := os.MkdirTemp("", "orbit-private-fixture-")
	if err != nil {
		log.Fatal(err)
	}
	defer os.RemoveAll(dir)
	data := make([]byte, 65536)
	for i := range data {
		data[i] = byte(i % 251)
	}
	if err = os.WriteFile(filepath.Join(dir, "fixture.mp4"), data, 0600); err != nil {
		log.Fatal(err)
	}
	pieces := []byte{}
	for i := 0; i < len(data); i += 16384 {
		h := sha1.Sum(data[i : i+16384])
		pieces = append(pieces, h[:]...)
	}
	var info []byte
	// Construct canonical bencoding without whitespace.
	identity := ""
	if *nonce != "" {
		identity = fmt.Sprintf("5:nonce%d:%s", len(*nonce), *nonce)
	}
	info = []byte(fmt.Sprintf("d6:lengthi%de4:name11:fixture.mp4%s12:piece lengthi16384e6:pieces%d:", len(data), identity, len(pieces)))
	info = append(info, pieces...)
	info = append(info, []byte("7:privatei1ee")...)
	tracker := "http://10.0.2.2:18764/announce"
	meta := []byte(fmt.Sprintf("d8:announce%d:%s4:info", len(tracker), tracker))
	meta = append(meta, info...)
	meta = append(meta, 'e')
	path := filepath.Join(dir, "fixture.torrent")
	if err = os.WriteFile(path, meta, 0600); err != nil {
		log.Fatal(err)
	}
	cfg := torrent.NewDefaultClientConfig()
	cfg.DataDir = dir
	cfg.DefaultStorage = &seedStorage{data: data, gate: gate}
	cfg.Seed = true
	cfg.NoDHT = true
	cfg.DisableIPv6 = true
	cfg.DisableUTP = true
	cfg.NoDefaultPortForwarding = true
	cfg.DisableTrackers = true
	cfg.SetListenAddr("127.0.0.1:18765")
	client, err := torrent.NewClient(cfg)
	if err != nil {
		log.Fatal(err)
	}
	defer client.Close()
	t, err := client.AddTorrentFromFile(path)
	if err != nil {
		log.Fatal(err)
	}
	<-t.GotInfo()
	t.DownloadAll()
	client.WaitAll()
	listener, err := net.Listen("tcp", "127.0.0.1:18764")
	if err != nil {
		log.Fatal(err)
	}
	infoHash := sha1.Sum(info)
	http.HandleFunc("/announce", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("info_hash") != string(infoHash[:]) {
			http.Error(w, "unknown fixture", 404)
			return
		}
		peer := []byte{10, 0, 2, 2, 0, 0}
		binary.BigEndian.PutUint16(peer[4:], 18765)
		fmt.Fprint(w, "d8:intervali60e5:peers6:")
		w.Write(peer)
		fmt.Fprint(w, "e")
	})
	fmt.Println("ORBIT_METAINFO_BASE64=" + base64.StdEncoding.EncodeToString(meta))
	go func() {
		if err := http.Serve(listener, nil); err != nil && err != http.ErrServerClosed {
			log.Print(err)
		}
	}()
	interrupt := make(chan os.Signal, 1)
	signal.Notify(interrupt, os.Interrupt)
	select {
	case <-interrupt:
	case <-stop:
	}
	listener.Close()
}
