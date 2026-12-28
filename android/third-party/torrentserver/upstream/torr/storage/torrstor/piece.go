package torrstor

import (
	"sync"
	"time"

	"github.com/anacrolix/torrent"
	"github.com/anacrolix/torrent/storage"
	"server/settings"
)

type Piece struct {
	storage.PieceImpl `json:"-"`

	Id   int   `json:"-"`
	Size int64 `json:"size"`

	Complete bool         `json:"complete"`
	Accessed int64        `json:"accessed"`
	stateMu  sync.RWMutex `json:"-"`

	mPiece *MemPiece  `json:"-"`
	dPiece *DiskPiece `json:"-"`

	cache *Cache `json:"-"`
}

func NewPiece(id int, cache *Cache) *Piece {
	p := &Piece{
		Id:    id,
		cache: cache,
	}

	if !settings.BTsets.UseDisk {
		p.mPiece = NewMemPiece(p)
	} else {
		p.dPiece = NewDiskPiece(p)
	}
	return p
}

func (p *Piece) WriteAt(b []byte, off int64) (n int, err error) {
	if !settings.BTsets.UseDisk {
		return p.mPiece.WriteAt(b, off)
	} else {
		return p.dPiece.WriteAt(b, off)
	}
}

func (p *Piece) ReadAt(b []byte, off int64) (n int, err error) {
	if !settings.BTsets.UseDisk {
		return p.mPiece.ReadAt(b, off)
	} else {
		return p.dPiece.ReadAt(b, off)
	}
}

func (p *Piece) MarkComplete() error {
	p.stateMu.Lock()
	p.Complete = true
	p.stateMu.Unlock()
	return nil
}

func (p *Piece) MarkNotComplete() error {
	p.stateMu.Lock()
	p.Complete = false
	p.stateMu.Unlock()
	return nil
}

func (p *Piece) Completion() storage.Completion {
	p.stateMu.RLock()
	complete := p.Complete
	p.stateMu.RUnlock()
	return storage.Completion{
		Complete: complete,
		Ok:       true,
	}
}

func (p *Piece) state() (size int64, complete bool, accessed int64) {
	p.stateMu.RLock()
	defer p.stateMu.RUnlock()
	return p.Size, p.Complete, p.Accessed
}

func (p *Piece) setState(size int64, complete bool, accessed int64) {
	p.stateMu.Lock()
	p.Size = size
	p.Complete = complete
	p.Accessed = accessed
	p.stateMu.Unlock()
}

func (p *Piece) addWritten(n int, capacity int64) {
	p.stateMu.Lock()
	p.Size += int64(n)
	if p.Size > capacity {
		p.Size = capacity
	}
	p.Accessed = time.Now().Unix()
	p.stateMu.Unlock()
}

func (p *Piece) touch() {
	p.stateMu.Lock()
	p.Accessed = time.Now().Unix()
	p.stateMu.Unlock()
}

func (p *Piece) Release() {
	if !settings.BTsets.UseDisk {
		p.mPiece.Release()
	} else {
		p.dPiece.Release()
	}
	if p.cache != nil && p.cache.beginCleanup() {
		defer p.cache.endCleanup()
		goTorrent := p.cache.GetTorrent()
		if goTorrent == nil {
			return
		}
		nativePiece := goTorrent.Piece(p.Id)
		nativePiece.SetPriorityIfOpen(torrent.PiecePriorityNone)
		nativePiece.UpdateCompletionIfOpen()
	}
}
