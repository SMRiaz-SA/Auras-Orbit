package torr

import (
	"fmt"
	"io"
	"sync"
	"time"

	"github.com/anacrolix/torrent"

	"server/log"
	"server/settings"
	"server/torr/state"
	utils2 "server/utils"
)

func (t *Torrent) Preload(index int, size int64) {
	if size <= 0 {
		return
	}
	if !t.beginOperation() {
		return
	}
	defer t.endOperation()

	t.muTorrent.Lock()
	t.PreloadSize = size
	t.muTorrent.Unlock()

	if t.CurrentStat() == state.TorrentGettingInfo {
		if !t.WaitInfo() {
			return
		}
		// wait change status
		time.Sleep(100 * time.Millisecond)
	}

	t.muTorrent.Lock()
	if t.Stat != state.TorrentWorking {
		t.muTorrent.Unlock()
		return
	}

	t.Stat = state.TorrentPreload
	t.muTorrent.Unlock()

	defer func() {
		t.muTorrent.Lock()
		if t.Stat == state.TorrentPreload {
			t.Stat = state.TorrentWorking
			// Очистка по окончании прелоада
			t.BitRate = ""
			t.DurationSeconds = 0
		}
		t.muTorrent.Unlock()
	}()

	file := t.findFileIndex(index)
	if file == nil {
		file = t.Files()[0]
	}

	if size > file.Length() {
		size = file.Length()
	}

	if t.Info() != nil {
		// Запуск лога в отдельном потоке
		go func() {
			for t.CurrentStat() == state.TorrentPreload {
				t.muTorrent.Lock()
				wrappedTorrent := t.Torrent
				preloadedBytes := t.PreloadedBytes
				preloadSize := t.PreloadSize
				downloadSpeed := t.DownloadSpeed
				t.muTorrent.Unlock()
				if wrappedTorrent == nil {
					return
				}
				status := wrappedTorrent.Stats()
				stat := fmt.Sprint(file.Torrent().InfoHash().HexString(), " ", utils2.Format(float64(preloadedBytes)), "/", utils2.Format(float64(preloadSize)), " Speed:", utils2.Format(downloadSpeed), " Peers:[", status.ConnectedSeeders, "]", status.ActivePeers, "/", status.TotalPeers)
				log.TLogln("Preload:", stat)
				t.AddExpiredTime(time.Second * time.Duration(settings.BTsets.TorrentDisconnectTimeout))
				time.Sleep(time.Second)
			}
		}()

		if t.CurrentStat() == state.TorrentClosed {
			log.TLogln("End preload: torrent closed")
			return
		}

		// startend -> 8/16 MB
		startend := t.Info().PieceLength
		if startend < 8<<20 {
			startend = 8 << 20
		}

		readerStart := t.NewReader(file)
		if readerStart == nil {
			log.TLogln("End preload: torrent closed before reader admission")
			return
		}
		defer t.CloseReader(readerStart)
		readerStart.SetResponsive()
		readerStart.SetReadahead(0)
		readerStartEnd := size - startend

		if readerStartEnd < 0 {
			// Если конец начального ридера оказался за началом
			readerStartEnd = size
		}
		if readerStartEnd > file.Length() {
			// Если конец начального ридера оказался после конца файла
			readerStartEnd = file.Length()
		}

		readerEndStart := file.Length() - startend
		readerEndEnd := file.Length()

		var wg sync.WaitGroup
		if readerEndStart > readerStartEnd {
			wg.Add(1)
			go func() {
				defer wg.Done()
				offset := int64(0)
				// Финальный ридер не входит в диапазон начального.
				if t.CurrentStat() != state.TorrentPreload {
					return
				}
				readerEnd := t.NewReader(file)
				if readerEnd == nil {
					return
				}
				defer t.CloseReader(readerEnd)
				readerEnd.SetResponsive()
				readerEnd.SetReadahead(0)
				readerEnd.Seek(readerEndStart, io.SeekStart)
				offset = readerEndStart
				tmp := make([]byte, 32768)
				for offset+int64(len(tmp)) < readerEndEnd {
					n, err := readerEnd.Read(tmp)
					if err != nil {
						break
					}
					offset += int64(n)
				}
			}()
		}

		pieceLength := t.Info().PieceLength
		readahead := pieceLength * 4
		if readerStartEnd < readahead {
			readahead = 0
		}
		readerStart.SetReadahead(readahead)
		offset := int64(0)
		tmp := make([]byte, 32768)
		for offset+int64(len(tmp)) < readerStartEnd {
			n, err := readerStart.Read(tmp)
			if err != nil {
				log.TLogln("Error preload:", err)
				return
			}
			offset += int64(n)
			if readahead > 0 && readerStartEnd-(offset+int64(len(tmp))) < readahead {
				readahead = 0
				readerStart.SetReadahead(0)
			}
		}

		wg.Wait()
	}
	log.TLogln("End preload:", file.Torrent().InfoHash().HexString(), "Peers:[", t.Torrent.Stats().ConnectedSeeders, "]", t.Torrent.Stats().ActivePeers, "/", t.Torrent.Stats().TotalPeers)
}

func (t *Torrent) findFileIndex(index int) *torrent.File {
	st := t.Status()
	var stFile *state.TorrentFileStat
	for _, f := range st.FileStats {
		if index == f.Id {
			stFile = f
			break
		}
	}
	if stFile == nil {
		return nil
	}
	for _, file := range t.Files() {
		if file.Path() == stFile.Path {
			return file
		}
	}
	return nil
}
