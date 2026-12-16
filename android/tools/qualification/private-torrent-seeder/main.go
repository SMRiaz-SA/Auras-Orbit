package main

import (
	"bytes"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"errors"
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
)

type seedStorage struct{ data []byte }

func (s *seedStorage) OpenTorrent(*metainfo.Info, metainfo.Hash) (storage.TorrentImpl, error) {
	return s, nil
}
func (s *seedStorage) Close() error { return nil }
func (s *seedStorage) Piece(p metainfo.Piece) storage.PieceImpl {
	return &seedPiece{io.NewSectionReader(bytes.NewReader(s.data), p.Offset(), p.Length())}
}

type seedPiece struct{ *io.SectionReader }

func (*seedPiece) WriteAt([]byte, int64) (int, error) { return 0, errors.New("read-only fixture") }
func (*seedPiece) MarkComplete() error                { return nil }
func (*seedPiece) MarkNotComplete() error             { return nil }
func (*seedPiece) Completion() storage.Completion {
	return storage.Completion{Complete: true, Ok: true}
}
func main() {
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
	info = []byte(fmt.Sprintf("d6:lengthi%de4:name11:fixture.mp412:piece lengthi16384e6:pieces%d:", len(data), len(pieces)))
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
	cfg.DefaultStorage = &seedStorage{data: data}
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
	<-interrupt
	listener.Close()
}
