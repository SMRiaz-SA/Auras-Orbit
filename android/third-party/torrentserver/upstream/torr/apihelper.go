package torr

import (
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"time"

	"github.com/anacrolix/torrent"
	"github.com/anacrolix/torrent/metainfo"

	"server/log"
	sets "server/settings"
)

var bts *BTServer

func InitApiHelper(bt *BTServer) {
	bts = bt
}

func LoadTorrent(tor *Torrent) *Torrent {
	if tor.TorrentSpec == nil {
		return nil
	}
	tr, err := NewTorrent(tor.TorrentSpec, bts)
	if err != nil {
		return nil
	}
	if !tr.WaitInfo() {
		return nil
	}
	tr.Title = tor.Title
	tr.Poster = tor.Poster
	tr.Data = tor.Data
	return tr
}

func AddTorrent(spec *torrent.TorrentSpec, title, poster string, data string) (*Torrent, error) {
	torr, err := NewTorrent(spec, bts)
	if err != nil {
		log.TLogln("error add torrent:", err)
		return nil, err
	}

	torDB := GetTorrentDB(spec.InfoHash)

	if torr.Title == "" {
		torr.Title = title
		if title == "" && torDB != nil {
			torr.Title = torDB.Title
		}
		if torr.Title == "" && torr.Torrent != nil && torr.Torrent.Info() != nil {
			torr.Title = torr.Info().Name
		}
	}
	if torr.Poster == "" {
		torr.Poster = poster
		if torr.Poster == "" && torDB != nil {
			torr.Poster = torDB.Poster
		}
	}
	if torr.Data == "" {
		torr.Data = data
		if torr.Data == "" && torDB != nil {
			torr.Data = torDB.Data
		}
	}

	return torr, nil
}

func SaveTorrentToDB(torr *Torrent) {
	log.TLogln("save to db:", torr.Hash())
	AddTorrentDB(torr)
}

func GetTorrent(hashHex string) *Torrent {
	hash := metainfo.NewHashFromHex(hashHex)
	tor := bts.GetTorrent(hash)
	if tor != nil {
		tor.AddExpiredTime(time.Minute)
		return tor
	}

	tr := GetTorrentDB(hash)
	if tr != nil {
		tor = tr
		go func() {
			log.TLogln("New torrent", tor.Hash())
			tr, _ := NewTorrent(tor.TorrentSpec, bts)
			if tr != nil {
				tr.Title = tor.Title
				tr.Poster = tor.Poster
				tr.Data = tor.Data
				tr.Size = tor.Size
				tr.Timestamp = tor.Timestamp
				tr.GotInfo()
			}
		}()
	}
	return tor
}

func SetTorrent(hashHex, title, poster, data string) *Torrent {
	hash := metainfo.NewHashFromHex(hashHex)
	torr := bts.GetTorrent(hash)
	torrDb := GetTorrentDB(hash)

	if title == "" && torr == nil && torrDb != nil {
		torr = GetTorrent(hashHex)
		torr.GotInfo()
		if torr.Torrent != nil && torr.Torrent.Info() != nil {
			title = torr.Info().Name
		}
	}

	if torr != nil {
		if title == "" && torr.Torrent != nil && torr.Torrent.Info() != nil {
			title = torr.Info().Name
		}
		torr.Title = title
		torr.Poster = poster
		torr.Data = data
	}

	if torrDb != nil {
		torrDb.Title = title
		torrDb.Poster = poster
		torrDb.Data = data
		AddTorrentDB(torrDb)
	}
	if torr != nil {
		return torr
	} else {
		return torrDb
	}
}

func RemTorrent(hashHex string) bool {
	if sets.ReadOnly {
		return false
	}
	if bts == nil {
		return false
	}
	hash := metainfo.NewHashFromHex(hashHex)
	if !bts.RemoveTorrent(hash) {
		// Close refuses while native stream readers still own the torrent. Keep its
		// persisted metadata and cache so the caller can retry after they drain.
		return false
	}
	if sets.BTsets.UseDisk && hashHex != "" && hashHex != "/" {
		name := filepath.Join(sets.BTsets.TorrentsSavePath, hashHex)
		ff, _ := os.ReadDir(name)
		for _, f := range ff {
			os.Remove(filepath.Join(name, f.Name()))
		}
		err := os.Remove(name)
		if err != nil {
			log.TLogln("Error remove cache:", err)
		}
	}
	RemTorrentDB(hash)
	return true
}

func ListTorrent() []*Torrent {
	btlist := bts.ListTorrents()
	dblist := ListTorrentsDB()

	for hash, t := range dblist {
		if _, ok := btlist[hash]; !ok {
			btlist[hash] = t
		}
	}
	var ret []*Torrent

	for _, t := range btlist {
		ret = append(ret, t)
	}

	sort.Slice(ret, func(i, j int) bool {
		if ret[i].Timestamp != ret[j].Timestamp {
			return ret[i].Timestamp > ret[j].Timestamp
		} else {
			return ret[i].Title > ret[j].Title
		}
	})

	return ret
}

func DropTorrent(hashHex string) bool {
	if bts == nil {
		return false
	}
	hash := metainfo.NewHashFromHex(hashHex)
	return bts.RemoveTorrent(hash)
}

func SetSettings(set *sets.BTSets) error {
	if sets.ReadOnly || bts == nil || !bts.beginSettingsReset() {
		return fmt.Errorf("settings reset is unavailable")
	}
	resetComplete := false
	defer func() {
		if resetComplete {
			bts.endSettingsReset()
		}
	}()
	previous := new(sets.BTSets)
	if sets.BTsets != nil {
		*previous = *sets.BTsets
	}
	log.TLogln("drop all torrents")
	if !dropAllTorrent() {
		log.TLogln("refuse settings reset while torrent readers or operations are active")
		resetComplete = true
		return fmt.Errorf("settings reset refused while torrent readers or operations are active")
	}
	sets.SetBTSets(set)
	time.Sleep(time.Second * 1)
	log.TLogln("disconect")
	if err := bts.Disconnect(); err != nil {
		sets.SetBTSets(previous)
		resetComplete = true
		return fmt.Errorf("disconnect failed during settings reset: %w", err)
	}
	log.TLogln("connect")
	if err := bts.Connect(); err != nil {
		sets.SetBTSets(previous)
		if restoreErr := bts.Connect(); restoreErr != nil {
			return fmt.Errorf("new settings connection failed: %v; previous settings reconnect failed: %w", err, restoreErr)
		}
		resetComplete = true
		return fmt.Errorf("new settings connection failed; previous settings restored: %w", err)
	}
	time.Sleep(time.Second * 1)
	log.TLogln("end set settings")
	resetComplete = true
	return nil
}

func SetDefSettings() error {
	if sets.ReadOnly || bts == nil || !bts.beginSettingsReset() {
		return fmt.Errorf("default settings reset is unavailable")
	}
	resetComplete := false
	defer func() {
		if resetComplete {
			bts.endSettingsReset()
		}
	}()
	previous := new(sets.BTSets)
	if sets.BTsets != nil {
		*previous = *sets.BTsets
	}
	log.TLogln("drop all torrents")
	if !dropAllTorrent() {
		log.TLogln("refuse default settings reset while torrent readers or operations are active")
		resetComplete = true
		return fmt.Errorf("default settings reset refused while torrent readers or operations are active")
	}
	sets.SetDefaultConfig()
	time.Sleep(time.Second * 1)
	log.TLogln("disconect")
	if err := bts.Disconnect(); err != nil {
		sets.SetBTSets(previous)
		resetComplete = true
		return fmt.Errorf("disconnect failed during default settings reset: %w", err)
	}
	log.TLogln("connect")
	if err := bts.Connect(); err != nil {
		sets.SetBTSets(previous)
		if restoreErr := bts.Connect(); restoreErr != nil {
			return fmt.Errorf("default settings connection failed: %v; previous settings reconnect failed: %w", err, restoreErr)
		}
		resetComplete = true
		return fmt.Errorf("default settings connection failed; previous settings restored: %w", err)
	}
	time.Sleep(time.Second * 1)
	log.TLogln("end set default settings")
	resetComplete = true
	return nil
}

func dropAllTorrent() bool {
	if bts == nil {
		return true
	}
	return bts.RemoveAllTorrents()
}

func Shutdown() {
	bts.Disconnect()
	sets.CloseDB()
	log.TLogln("Received shutdown. Quit")
}

func WriteStatus(w io.Writer) {
	bts.client.WriteStatus(w)
}

func Preload(torr *Torrent, index int) {
	cache := float32(sets.BTsets.CacheSize)
	preload := float32(sets.BTsets.PreloadCache)
	size := int64((cache / 100.0) * preload)
	if size <= 0 {
		return
	}
	if size > sets.BTsets.CacheSize {
		size = sets.BTsets.CacheSize
	}
	torr.Preload(index, size)
}
