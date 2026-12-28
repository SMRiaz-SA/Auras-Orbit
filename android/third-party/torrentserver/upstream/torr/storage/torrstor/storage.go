package torrstor

import (
	"sync"

	"server/torr/storage"

	"github.com/anacrolix/torrent/metainfo"
	ts "github.com/anacrolix/torrent/storage"
)

type Storage struct {
	storage.Storage

	caches   map[metainfo.Hash]*Cache
	capacity int64
	mu       sync.Mutex
}

func NewStorage(capacity int64) *Storage {
	stor := new(Storage)
	stor.capacity = capacity
	stor.caches = make(map[metainfo.Hash]*Cache)
	return stor
}

func (s *Storage) OpenTorrent(info *metainfo.Info, infoHash metainfo.Hash) (ts.TorrentImpl, error) {
	// capFunc := func() (int64, bool) {
	// 	return s.capacity, true
	// }
	s.mu.Lock()
	defer s.mu.Unlock()
	ch := NewCache(s.capacity, s)
	ch.Init(info, infoHash)
	s.caches[infoHash] = ch
	return ch, nil
	// return ts.TorrentImpl{
	// 	Piece:    ch.Piece,
	// 	Close:    ch.Close,
	// 	Capacity: &capFunc,
	// }, nil
}

func (s *Storage) CloseHash(hash metainfo.Hash) {
	s.mu.Lock()
	ch := s.caches[hash]
	delete(s.caches, hash)
	s.mu.Unlock()
	if ch != nil {
		ch.Close()
	}
}

func (s *Storage) Close() error {
	s.mu.Lock()
	caches := s.caches
	s.caches = make(map[metainfo.Hash]*Cache)
	s.mu.Unlock()
	for _, ch := range caches {
		ch.Close()
	}
	return nil
}

func (s *Storage) detachCache(hash metainfo.Hash, cache *Cache) {
	s.mu.Lock()
	if s.caches[hash] == cache {
		delete(s.caches, hash)
	}
	s.mu.Unlock()
}

func (s *Storage) GetCache(hash metainfo.Hash) *Cache {
	s.mu.Lock()
	cache := s.caches[hash]
	s.mu.Unlock()
	if cache != nil && cache.isClosed.Load() {
		return nil
	}
	return cache
}
