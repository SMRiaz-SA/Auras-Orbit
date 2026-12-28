package torrstor

import (
	"os"
	"path/filepath"
	"sort"
	"sync"
	"sync/atomic"
	"time"

	"github.com/anacrolix/torrent"

	"server/log"
	"server/settings"
	"server/torr/storage/state"
	"server/torr/utils"

	"github.com/anacrolix/torrent/metainfo"
	"github.com/anacrolix/torrent/storage"
)

type Cache struct {
	storage.TorrentImpl
	storage *Storage

	capacity   int64
	muCapacity sync.RWMutex
	filled     int64
	muFilled   sync.Mutex
	hash       metainfo.Hash

	pieceLength int64
	pieceCount  int

	pieces   map[int]*Piece
	muPieces sync.RWMutex

	readers   map[*Reader]struct{}
	muReaders sync.Mutex

	isRemove  bool
	muRemove  sync.Mutex
	isClosed  atomic.Bool
	torrentMu sync.RWMutex
	torrent   *torrent.Torrent

	cleanupMu            sync.Mutex
	cleanupCond          *sync.Cond
	cleanupClosing       bool
	cleanupActive        int
	closeRequested       bool
	closeFinalized       bool
	cleanupTestHook      func()
	prepareCloseTestHook func()
}

func NewCache(capacity int64, storage *Storage) *Cache {
	ret := &Cache{
		capacity: capacity,
		filled:   0,
		pieces:   make(map[int]*Piece),
		storage:  storage,
		readers:  make(map[*Reader]struct{}),
	}
	ret.cleanupCond = sync.NewCond(&ret.cleanupMu)

	return ret
}

func (c *Cache) Init(info *metainfo.Info, hash metainfo.Hash) {
	log.TLogln("Create cache for:", info.Name, hash.HexString())
	c.muCapacity.Lock()
	if c.capacity == 0 {
		c.capacity = info.PieceLength * 4
	}
	c.muCapacity.Unlock()

	c.pieceLength = info.PieceLength
	c.pieceCount = info.NumPieces()
	c.hash = hash

	if settings.BTsets.UseDisk {
		name := filepath.Join(settings.BTsets.TorrentsSavePath, hash.HexString())
		err := os.MkdirAll(name, 0o777)
		if err != nil {
			log.TLogln("Error create dir:", err)
		}
	}

	c.muPieces.Lock()
	for i := 0; i < c.pieceCount; i++ {
		c.pieces[i] = NewPiece(i, c)
	}
	c.muPieces.Unlock()
}

func (c *Cache) SetTorrent(torr *torrent.Torrent) {
	c.torrentMu.Lock()
	c.torrent = torr
	c.torrentMu.Unlock()
}

func (c *Cache) GetTorrent() *torrent.Torrent {
	c.torrentMu.RLock()
	defer c.torrentMu.RUnlock()
	return c.torrent
}

func (c *Cache) Piece(m metainfo.Piece) storage.PieceImpl {
	c.muPieces.RLock()
	defer c.muPieces.RUnlock()
	if val, ok := c.pieces[m.Index()]; ok {
		return val
	}
	return &PieceFake{}
}

func (c *Cache) Close() error {
	c.cleanupMu.Lock()
	c.cleanupClosing = true
	c.closeRequested = true
	c.isClosed.Store(true)
	finalize := c.cleanupActive == 0 && !c.closeFinalized
	if finalize {
		c.closeFinalized = true
	}
	c.cleanupCond.Broadcast()
	c.cleanupMu.Unlock()
	if finalize {
		c.finalizeClose()
	}
	return nil
}

// PrepareClose seals cache cleanup and waits for tasks that may still use the
// live torrent. Call it before dropping the native torrent, while its client
// lock is not held.
func (c *Cache) PrepareClose() {
	c.cleanupMu.Lock()
	c.cleanupClosing = true
	c.isClosed.Store(true)
	c.cleanupCond.Broadcast()
	if c.cleanupActive != 0 && c.prepareCloseTestHook != nil {
		hook := c.prepareCloseTestHook
		c.cleanupMu.Unlock()
		hook()
		c.cleanupMu.Lock()
	}
	for c.cleanupActive != 0 {
		c.cleanupCond.Wait()
	}
	c.cleanupMu.Unlock()
}

func (c *Cache) beginCleanup() bool {
	c.cleanupMu.Lock()
	if c.cleanupClosing || c.isClosed.Load() {
		c.cleanupMu.Unlock()
		return false
	}
	c.cleanupActive++
	hook := c.cleanupTestHook
	c.cleanupMu.Unlock()
	if hook != nil {
		hook()
	}
	return true
}

func (c *Cache) endCleanup() {
	c.cleanupMu.Lock()
	c.cleanupActive--
	if c.cleanupActive == 0 {
		c.cleanupCond.Broadcast()
	}
	finalize := c.cleanupActive == 0 && c.closeRequested && !c.closeFinalized
	if finalize {
		c.closeFinalized = true
	}
	c.cleanupMu.Unlock()
	if finalize {
		c.finalizeClose()
	}
}

func (c *Cache) finalizeClose() {
	log.TLogln("Close cache for:", c.hash)
	if c.storage != nil {
		c.storage.detachCache(c.hash, c)
	}

	c.muPieces.RLock()
	pieces := make([]*Piece, 0, len(c.pieces))
	for _, piece := range c.pieces {
		pieces = append(pieces, piece)
	}
	c.muPieces.RUnlock()

	if settings.BTsets.RemoveCacheOnDrop {
		name := filepath.Join(settings.BTsets.TorrentsSavePath, c.hash.HexString())
		if name != "" && name != "/" {
			for _, piece := range pieces {
				if piece.dPiece != nil {
					os.Remove(piece.dPiece.name)
				}
			}
			os.Remove(name)
		}
	}

	c.muReaders.Lock()
	c.readers = nil
	c.muReaders.Unlock()
	c.muPieces.Lock()
	c.pieces = nil
	c.muPieces.Unlock()
	utils.FreeOSMemGC()
}

func (c *Cache) removePiece(piece *Piece) {
	if !c.isClosed.Load() {
		piece.Release()
	}
}

func (c *Cache) AdjustRA(readahead int64) {
	if !c.beginCleanup() {
		return
	}
	defer c.endCleanup()
	if settings.BTsets.CacheSize == 0 {
		c.muCapacity.Lock()
		c.capacity = readahead * 3
		c.muCapacity.Unlock()
	}
	for _, reader := range c.readerSnapshot() {
		reader.SetReadahead(readahead)
	}
}

func (c *Cache) GetState() *state.CacheState {
	cState := new(state.CacheState)
	if !c.beginCleanup() {
		return cState
	}
	defer c.endCleanup()
	goTorrent := c.GetTorrent()

	piecesState := make(map[int]state.ItemState, 0)
	var fill int64 = 0

	for _, p := range c.pieceSnapshot() {
		size, complete, _ := p.state()
		if size > 0 {
			fill += size
			piecesState[p.Id] = state.ItemState{
				Id:        p.Id,
				Size:      size,
				Length:    c.pieceLength,
				Completed: complete,
			}
			if goTorrent != nil {
				item := piecesState[p.Id]
				item.Priority = int(goTorrent.PieceState(p.Id).Priority)
				piecesState[p.Id] = item
			}
		}
	}

	readersState := make([]*state.ReaderState, 0)
	for _, r := range c.readerSnapshot() {
		if r.closed() {
			continue
		}
		rng := r.getPiecesRange()
		pc := r.getReaderPiece()
		readersState = append(readersState, &state.ReaderState{
			Start:  rng.Start,
			End:    rng.End,
			Reader: pc,
		})
	}

	c.muFilled.Lock()
	c.filled = fill
	c.muFilled.Unlock()
	cState.Capacity = c.GetCapacity()
	cState.PiecesLength = c.pieceLength
	cState.PiecesCount = c.pieceCount
	cState.Hash = c.hash.HexString()
	cState.Filled = fill
	cState.Pieces = piecesState
	cState.Readers = readersState
	return cState
}

func (c *Cache) cleanPieces() {
	if !c.beginCleanup() {
		return
	}
	defer c.endCleanup()
	if c.isClosed.Load() {
		return
	}
	c.muRemove.Lock()
	if c.isRemove || c.isClosed.Load() {
		c.muRemove.Unlock()
		return
	}
	c.isRemove = true
	c.muRemove.Unlock()
	defer func() {
		c.muRemove.Lock()
		c.isRemove = false
		c.muRemove.Unlock()
	}()

	remPieces := c.getRemPiecesLocked()
	c.muFilled.Lock()
	filled := c.filled
	c.muFilled.Unlock()
	capacity := c.GetCapacity()
	if filled > capacity {
		rems := (filled-capacity)/c.pieceLength + 1
		for _, p := range remPieces {
			if c.isClosed.Load() {
				return
			}
			c.removePiece(p)
			rems--
			if rems <= 0 {
				utils.FreeOSMemGC()
				return
			}
		}
	}
}

func (c *Cache) getRemPieces() []*Piece {
	if !c.beginCleanup() {
		return nil
	}
	defer c.endCleanup()
	return c.getRemPiecesLocked()
}

func (c *Cache) getRemPiecesLocked() []*Piece {
	if c.isClosed.Load() {
		return nil
	}
	piecesRemove := make([]*Piece, 0)
	fill := int64(0)

	ranges := make([]Range, 0)
	for _, r := range c.readerSnapshot() {
		if r.closed() {
			continue
		}
		r.checkReader()
		if r.isUse.Load() {
			ranges = append(ranges, r.getPiecesRange())
		}
	}
	ranges = mergeRange(ranges)

	for id, p := range c.pieceMapSnapshot() {
		if c.isClosed.Load() {
			return nil
		}
		size, _, _ := p.state()
		if size > 0 {
			fill += size
		}
		if len(ranges) > 0 {
			if !inRanges(ranges, id) {
				if size > 0 && !c.isIdInFileBE(ranges, id) {
					piecesRemove = append(piecesRemove, p)
				}
			}
		} else {
			// on preload clean
			if size > 0 && !c.isIdInFileBE(ranges, id) {
				piecesRemove = append(piecesRemove, p)
			}
		}
	}

	if !c.isClosed.Load() {
		c.clearPriority()
		c.setLoadPriority(ranges)
	}

	accessed := make(map[*Piece]int64, len(piecesRemove))
	for _, piece := range piecesRemove {
		_, _, accessed[piece] = piece.state()
	}
	sort.Slice(piecesRemove, func(i, j int) bool {
		return accessed[piecesRemove[i]] < accessed[piecesRemove[j]]
	})

	c.muFilled.Lock()
	c.filled = fill
	c.muFilled.Unlock()
	return piecesRemove
}

func (c *Cache) setLoadPriority(ranges []Range) {
	if !c.beginCleanup() {
		return
	}
	defer c.endCleanup()
	if c.isClosed.Load() {
		return
	}
	goTorrent := c.GetTorrent()
	if goTorrent == nil {
		return
	}
	readers := c.readerSnapshot()
	for _, r := range readers {
		if c.isClosed.Load() {
			return
		}
		if r.closed() || !r.isUse.Load() {
			continue
		}
		if c.isIdInFileBE(ranges, r.getReaderPiece()) {
			continue
		}
		readerPos := r.getReaderPiece()
		readerRAHPos := r.getReaderRAHPiece()
		end := r.getPiecesRange().End
		count := settings.BTsets.ConnectionsLimit / len(readers) // max concurrent loading blocks
		limit := 0
		for i := readerPos; i < end && limit < count; i++ {
			piece := c.pieceAt(i)
			if piece == nil {
				continue
			}
			_, complete, _ := piece.state()
			if complete {
				continue
			}
			if c.isClosed.Load() {
				return
			}
			priority := torrent.PiecePriorityNone
			setPriority := true
			if i == readerPos {
				priority = torrent.PiecePriorityNow
			} else if i == readerPos+1 {
				priority = torrent.PiecePriorityNext
			} else if i > readerPos && i <= readerRAHPos {
				priority = torrent.PiecePriorityReadahead
			} else if i > readerRAHPos && i <= readerRAHPos+5 && goTorrent.PieceState(i).Priority != torrent.PiecePriorityHigh {
				priority = torrent.PiecePriorityHigh
			} else if i > readerRAHPos+5 && goTorrent.PieceState(i).Priority != torrent.PiecePriorityNormal {
				priority = torrent.PiecePriorityNormal
			} else {
				setPriority = false
			}
			if setPriority {
				goTorrent.Piece(i).SetPriorityIfOpen(priority)
			}
			limit++
		}
	}
}

func (c *Cache) isIdInFileBE(ranges []Range, id int) bool {
	// keep 8/16 MB
	FileRangeNotDelete := int64(c.pieceLength)
	if FileRangeNotDelete < 8<<20 {
		FileRangeNotDelete = 8 << 20
	}

	for _, rng := range ranges {
		ss := int(rng.File.Offset() / c.pieceLength)
		se := int((rng.File.Offset() + FileRangeNotDelete) / c.pieceLength)

		es := int((rng.File.Offset() + rng.File.Length() - FileRangeNotDelete) / c.pieceLength)
		ee := int((rng.File.Offset() + rng.File.Length()) / c.pieceLength)

		if id >= ss && id < se || id > es && id <= ee {
			return true
		}
	}
	return false
}

//////////////////
// Reader section
////////

func (c *Cache) NewReader(file *torrent.File) *Reader {
	return newReader(file, c)
}

func (c *Cache) Readers() int {
	if c == nil {
		return 0
	}
	c.muReaders.Lock()
	defer c.muReaders.Unlock()
	if c.readers == nil {
		return 0
	}
	return len(c.readers)
}

func (c *Cache) readerSnapshot() []*Reader {
	c.muReaders.Lock()
	defer c.muReaders.Unlock()
	readers := make([]*Reader, 0, len(c.readers))
	for reader := range c.readers {
		readers = append(readers, reader)
	}
	return readers
}

func (c *Cache) pieceSnapshot() []*Piece {
	c.muPieces.RLock()
	defer c.muPieces.RUnlock()
	pieces := make([]*Piece, 0, len(c.pieces))
	for _, piece := range c.pieces {
		pieces = append(pieces, piece)
	}
	return pieces
}

func (c *Cache) pieceMapSnapshot() map[int]*Piece {
	c.muPieces.RLock()
	defer c.muPieces.RUnlock()
	pieces := make(map[int]*Piece, len(c.pieces))
	for index, piece := range c.pieces {
		pieces[index] = piece
	}
	return pieces
}

func (c *Cache) pieceAt(index int) *Piece {
	c.muPieces.RLock()
	defer c.muPieces.RUnlock()
	return c.pieces[index]
}

func (c *Cache) CloseReader(r *Reader) {
	if r == nil {
		return
	}
	r.Close()
	c.muReaders.Lock()
	delete(c.readers, r)
	c.muReaders.Unlock()
	go c.getRemPieces()
}

func (c *Cache) clearPriority() {
	if !c.beginCleanup() {
		return
	}
	defer c.endCleanup()
	goTorrent := c.GetTorrent()
	if goTorrent == nil {
		return
	}
	time.Sleep(time.Second)
	if c.isClosed.Load() {
		return
	}
	ranges := make([]Range, 0)
	for _, r := range c.readerSnapshot() {
		if c.isClosed.Load() {
			return
		}
		if r.closed() {
			continue
		}
		r.checkReader()
		if r.isUse.Load() {
			ranges = append(ranges, r.getPiecesRange())
		}
	}
	ranges = mergeRange(ranges)

	for id := range c.pieceMapSnapshot() {
		if c.isClosed.Load() {
			return
		}
		if len(ranges) > 0 {
			if !inRanges(ranges, id) {
				if goTorrent.PieceState(id).Priority != torrent.PiecePriorityNone {
					goTorrent.Piece(id).SetPriorityIfOpen(torrent.PiecePriorityNone)
				}
			}
		} else {
			if goTorrent.PieceState(id).Priority != torrent.PiecePriorityNone {
				goTorrent.Piece(id).SetPriorityIfOpen(torrent.PiecePriorityNone)
			}
		}
	}
}

func (c *Cache) GetCapacity() int64 {
	if c == nil {
		return 0
	}
	c.muCapacity.RLock()
	defer c.muCapacity.RUnlock()
	return c.capacity
}
