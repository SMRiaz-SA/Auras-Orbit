package torr

import (
	"errors"
	"sync"
	"time"

	"github.com/anacrolix/torrent"
	"github.com/anacrolix/torrent/metainfo"

	"server/log"
	"server/settings"
	"server/torr/state"
	cacheSt "server/torr/storage/state"
	"server/torr/storage/torrstor"
	"server/torr/utils"
)

type Torrent struct {
	Title  string
	Poster string
	Data   string
	*torrent.TorrentSpec

	Stat                  state.TorrentStat
	Timestamp             int64
	Size                  int64
	readerMu              sync.Mutex
	readerAdmissionClosed bool
	activeOperations      int
	expirationMu          sync.Mutex
	cacheMu               sync.RWMutex

	*torrent.Torrent
	muTorrent sync.Mutex

	bt    *BTServer
	cache *torrstor.Cache

	lastTimeSpeed       time.Time
	DownloadSpeed       float64
	UploadSpeed         float64
	BytesReadUsefulData int64
	BytesWrittenData    int64

	PreloadSize    int64
	PreloadedBytes int64

	DurationSeconds float64
	BitRate         string

	expiredTime time.Time

	closed <-chan struct{}

	progressTicker *time.Ticker
}

var errSettingsResetInProgress = errors.New("torrent client settings reset in progress")

func NewTorrent(spec *torrent.TorrentSpec, bt *BTServer) (*Torrent, error) {
	// https://github.com/anacrolix/torrent/issues/747
	if bt == nil {
		return nil, errors.New("BT client not connected")
	}
	// Map publication, torrent-spec preparation, and AddTorrentSpec must be
	// serialized with Close. Otherwise removal can drop the native torrent after
	// AddTorrentSpec returns but before this wrapper is visible, and this function
	// can publish the already-dropped torrent back into the map.
	bt.mu.Lock()
	defer bt.mu.Unlock()
	if bt.client == nil {
		return nil, errors.New("BT client not connected")
	}
	if bt.settingsResetInProgress {
		return nil, errSettingsResetInProgress
	}
	if existing, ok := bt.torrents[spec.InfoHash]; ok {
		return existing, nil
	}

	switch settings.BTsets.RetrackersMode {
	case 1:
		spec.Trackers = append(spec.Trackers, [][]string{utils.GetDefTrackers()}...)
	case 2:
		spec.Trackers = nil
	case 3:
		spec.Trackers = [][]string{utils.GetDefTrackers()}
	}

	trackers := utils.GetTrackerFromFile()
	if len(trackers) > 0 {
		spec.Trackers = append(spec.Trackers, [][]string{trackers}...)
	}

	goTorrent, _, err := bt.client.AddTorrentSpec(spec)
	if err != nil {
		return nil, err
	}
	if bt.afterNativeAddHook != nil {
		bt.afterNativeAddHook()
	}

	torr := new(Torrent)
	torr.Torrent = goTorrent
	torr.Stat = state.TorrentAdded
	torr.lastTimeSpeed = time.Now()
	torr.bt = bt
	torr.closed = goTorrent.Closed()
	torr.TorrentSpec = spec
	torr.AddExpiredTime(time.Minute)
	torr.Timestamp = time.Now().Unix()

	bt.torrents[spec.InfoHash] = torr
	go torr.watch()
	return torr, nil
}

func (t *Torrent) WaitInfo() bool {
	if !t.beginOperation() {
		return false
	}
	defer t.endOperation()

	t.muTorrent.Lock()
	goTorrent := t.Torrent
	t.muTorrent.Unlock()
	if goTorrent == nil {
		return false
	}

	// Close torrent if not info while 5 minutes
	tm := time.NewTimer(time.Minute * 5)
	defer tm.Stop()

	select {
	case <-goTorrent.GotInfo():
		var storage *torrstor.Storage
		if t.bt != nil {
			t.bt.mu.RLock()
			storage = t.bt.storage
			t.bt.mu.RUnlock()
		}
		if storage != nil {
			if cache := storage.GetCache(t.Hash()); cache != nil {
				cache.SetTorrent(goTorrent)
				t.muTorrent.Lock()
				isCurrent := t.Torrent == goTorrent
				t.muTorrent.Unlock()
				if isCurrent {
					t.setCache(cache)
				}
			}
		}
		return true
	case <-t.closed:
		return false
	case <-tm.C:
		return false
	}
}

func (t *Torrent) GotInfo() bool {
	if !t.beginOperation() {
		return false
	}

	t.muTorrent.Lock()
	if t.Torrent == nil || t.Stat == state.TorrentClosed {
		t.muTorrent.Unlock()
		t.endOperation()
		return false
	}
	// assume we have info in preload state
	// and dont override with TorrentWorking
	if t.Stat == state.TorrentPreload {
		t.muTorrent.Unlock()
		t.endOperation()
		return true
	}
	t.Stat = state.TorrentGettingInfo
	t.muTorrent.Unlock()
	if t.WaitInfo() {
		t.muTorrent.Lock()
		t.Stat = state.TorrentWorking
		t.muTorrent.Unlock()
		t.AddExpiredTime(time.Minute * 5)
		t.endOperation()
		return true
	} else {
		t.endOperation()
		t.Close()
		return false
	}
}

func (t *Torrent) CurrentStat() state.TorrentStat {
	t.muTorrent.Lock()
	defer t.muTorrent.Unlock()
	return t.Stat
}

func (t *Torrent) AddExpiredTime(duration time.Duration) {
	t.expirationMu.Lock()
	defer t.expirationMu.Unlock()
	t.expiredTime = time.Now().Add(duration)
}

func (t *Torrent) watch() {
	t.progressTicker = time.NewTicker(time.Second)
	defer t.progressTicker.Stop()

	for {
		select {
		case <-t.progressTicker.C:
			go t.progressEvent()
		case <-t.closed:
			return
		}
	}
}

func (t *Torrent) progressEvent() {
	if t.expired() {
		if t.TorrentSpec != nil {
			log.TLogln("Torrent close by timeout", t.TorrentSpec.InfoHash.HexString())
		}
		t.bt.RemoveTorrent(t.Hash())
		return
	}

	t.muTorrent.Lock()
	if t.Torrent != nil && t.Torrent.Info() != nil {
		st := t.Torrent.Stats()
		deltaDlBytes := st.BytesRead.Int64() - t.BytesReadUsefulData
		deltaUpBytes := st.BytesWritten.Int64() - t.BytesWrittenData
		deltaTime := time.Since(t.lastTimeSpeed).Seconds()

		t.DownloadSpeed = float64(deltaDlBytes) / deltaTime
		t.UploadSpeed = float64(deltaUpBytes) / deltaTime

		t.BytesReadUsefulData = st.BytesRead.Int64()
		t.BytesWrittenData = st.BytesWritten.Int64()

		if cache := t.currentCache(); cache != nil {
			t.PreloadedBytes = cache.GetState().Filled
		}
	} else {
		t.DownloadSpeed = 0
		t.UploadSpeed = 0
	}
	t.muTorrent.Unlock()

	t.lastTimeSpeed = time.Now()
	t.updateRA()
}

func (t *Torrent) updateRA() {
	adj := int64(32 << 20) // 32 MB fixed RA for smoother playback on variable peer speeds
	if cache := t.currentCache(); cache != nil {
		go cache.AdjustRA(adj)
	}
}

func (t *Torrent) expired() bool {
	t.readerMu.Lock()
	if t.activeOperations > 0 {
		t.readerMu.Unlock()
		return false
	}
	cache := t.currentCache()
	readers := 0
	if cache != nil {
		readers = cache.Readers()
	}
	t.readerMu.Unlock()
	if readers != 0 {
		return false
	}

	t.muTorrent.Lock()
	stat := t.Stat
	t.muTorrent.Unlock()
	t.expirationMu.Lock()
	expired := t.expiredTime.Before(time.Now())
	t.expirationMu.Unlock()
	return expired && (stat == state.TorrentWorking || stat == state.TorrentClosed)
}

func (t *Torrent) Files() []*torrent.File {
	if t.Torrent != nil && t.Torrent.Info() != nil {
		files := t.Torrent.Files()
		return files
	}
	return nil
}

func (t *Torrent) Hash() metainfo.Hash {
	if t.Torrent != nil {
		t.Torrent.InfoHash()
	}
	if t.TorrentSpec != nil {
		return t.TorrentSpec.InfoHash
	}
	return [20]byte{}
}

func (t *Torrent) Length() int64 {
	if t.Info() == nil {
		return 0
	}
	return t.Torrent.Length()
}

func (t *Torrent) NewReader(file *torrent.File) *torrstor.Reader {
	t.readerMu.Lock()
	defer t.readerMu.Unlock()
	cache := t.currentCache()
	if t.readerAdmissionClosed || file == nil || cache == nil {
		return nil
	}
	reader := cache.NewReader(file)
	return reader
}

// beginOperation protects work that may be preparing a reader (for example,
// resolving torrent metadata or preloading a file) before a cache reader has
// been admitted. Close refuses until every operation has ended.
func (t *Torrent) beginOperation() bool {
	t.readerMu.Lock()
	defer t.readerMu.Unlock()
	if t.readerAdmissionClosed {
		return false
	}
	t.activeOperations++
	return true
}

func (t *Torrent) endOperation() {
	t.readerMu.Lock()
	defer t.readerMu.Unlock()
	if t.activeOperations > 0 {
		t.activeOperations--
	}
}

func (t *Torrent) CloseReader(reader *torrstor.Reader) {
	t.readerMu.Lock()
	if cache := t.currentCache(); cache != nil {
		cache.CloseReader(reader)
	}
	t.readerMu.Unlock()
	t.AddExpiredTime(time.Second * time.Duration(settings.BTsets.TorrentDisconnectTimeout))
}

func (t *Torrent) GetCache() *torrstor.Cache {
	return t.currentCache()
}

func (t *Torrent) currentCache() *torrstor.Cache {
	t.cacheMu.RLock()
	defer t.cacheMu.RUnlock()
	return t.cache
}

func (t *Torrent) setCache(cache *torrstor.Cache) {
	t.cacheMu.Lock()
	t.cache = cache
	t.cacheMu.Unlock()
}

func (t *Torrent) drop() {
	t.muTorrent.Lock()
	defer t.muTorrent.Unlock()
	if t.Torrent != nil {
		t.Torrent.Drop()
		t.Torrent = nil
	}
}

func (t *Torrent) Close() bool {
	if t.bt != nil {
		t.bt.mu.Lock()
		defer t.bt.mu.Unlock()
	}
	return t.closeWithServerLock()
}

// closeWithServerLock requires bt.mu to be held when t.bt is non-nil. The
// lock order is always bt.mu then readerMu, matching NewTorrent's map update
// and preventing a new wrapper from racing removal of the old native torrent.
func (t *Torrent) closeWithServerLock() bool {
	t.readerMu.Lock()
	defer t.readerMu.Unlock()
	return t.closeWithReaderLock()
}

// closeWithReaderLock requires the server lock (when present) and readerMu.
func (t *Torrent) closeWithReaderLock() bool {
	cache := t.currentCache()
	if t.activeOperations > 0 || cache != nil && cache.Readers() > 0 {
		return false
	}
	t.readerAdmissionClosed = true
	if cache != nil {
		cache.PrepareClose()
	}
	t.muTorrent.Lock()
	t.Stat = state.TorrentClosed
	t.muTorrent.Unlock()

	if t.bt != nil {
		if current, ok := t.bt.torrents[t.Hash()]; ok && current == t {
			delete(t.bt.torrents, t.Hash())
		}
	}

	t.drop()
	return true
}

func (t *Torrent) Status() *state.TorrentStatus {
	t.muTorrent.Lock()
	defer t.muTorrent.Unlock()

	st := new(state.TorrentStatus)

	st.Stat = t.Stat
	st.StatString = t.Stat.String()
	st.Title = t.Title
	st.Poster = t.Poster
	st.Data = t.Data
	st.Timestamp = t.Timestamp
	st.TorrentSize = t.Size
	st.BitRate = t.BitRate
	st.DurationSeconds = t.DurationSeconds

	if t.TorrentSpec != nil {
		st.Hash = t.TorrentSpec.InfoHash.HexString()
	}
	if t.Torrent != nil {
		st.Name = t.Torrent.Name()
		st.Hash = t.Torrent.InfoHash().HexString()
		st.LoadedSize = t.Torrent.BytesCompleted()

		st.PreloadedBytes = t.PreloadedBytes
		st.PreloadSize = t.PreloadSize
		st.DownloadSpeed = t.DownloadSpeed
		st.UploadSpeed = t.UploadSpeed

		tst := t.Torrent.Stats()
		st.BytesWritten = tst.BytesWritten.Int64()
		st.BytesWrittenData = tst.BytesWrittenData.Int64()
		st.BytesRead = tst.BytesRead.Int64()
		st.BytesReadData = tst.BytesReadData.Int64()
		st.BytesReadUsefulData = tst.BytesReadUsefulData.Int64()
		st.ChunksWritten = tst.ChunksWritten.Int64()
		st.ChunksRead = tst.ChunksRead.Int64()
		st.ChunksReadUseful = tst.ChunksReadUseful.Int64()
		st.ChunksReadWasted = tst.ChunksReadWasted.Int64()
		st.PiecesDirtiedGood = tst.PiecesDirtiedGood.Int64()
		st.PiecesDirtiedBad = tst.PiecesDirtiedBad.Int64()
		st.TotalPeers = tst.TotalPeers
		st.PendingPeers = tst.PendingPeers
		st.ActivePeers = tst.ActivePeers
		st.ConnectedSeeders = tst.ConnectedSeeders
		st.HalfOpenPeers = tst.HalfOpenPeers
		st.Trackers = flattenStringArray(t.TorrentSpec.Trackers)

		if t.Torrent.Info() != nil {
			st.TorrentSize = t.Torrent.Length()

			files := t.Files()
			for i, f := range files {
				st.FileStats = append(st.FileStats, &state.TorrentFileStat{
					Id:     i,
					Path:   f.Path(),
					Length: f.Length(),
				})
			}
		}
	}

	return st
}

func (t *Torrent) CacheState() *cacheSt.CacheState {
	if !t.beginOperation() {
		return nil
	}
	defer t.endOperation()
	t.muTorrent.Lock()
	goTorrent := t.Torrent
	t.muTorrent.Unlock()
	cache := t.currentCache()
	if goTorrent != nil && cache != nil {
		st := cache.GetState()
		st.Torrent = t.Status()
		return st
	}
	return nil
}

func flattenStringArray(arr [][]string) []string {
	var result []string
	for _, subArray := range arr {
		result = append(result, subArray...)
	}
	return result
}
