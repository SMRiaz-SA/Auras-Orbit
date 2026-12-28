package torrstor

import (
	"io"
	"sync"
	"testing"
	"time"

	"github.com/anacrolix/torrent/metainfo"
	"server/settings"
)

func TestCacheCloseDefersFinalizationUntilCleanupDrains(t *testing.T) {
	previousSettings := settings.BTsets
	settings.BTsets = &settings.BTSets{}
	t.Cleanup(func() { settings.BTsets = previousSettings })

	cache := NewCache(1024, nil)
	cleanupStarted := make(chan struct{}, 2)
	allowCleanup := make(chan struct{})
	var hooks sync.Once
	cache.cleanupTestHook = func() {
		cleanupStarted <- struct{}{}
		<-allowCleanup
	}

	cleanupsDone := make(chan struct{})
	go func() {
		var tasks sync.WaitGroup
		tasks.Add(2)
		go func() {
			defer tasks.Done()
			cache.getRemPieces()
		}()
		go func() {
			defer tasks.Done()
			cache.cleanPieces()
		}()
		tasks.Wait()
		close(cleanupsDone)
	}()

	for count := 0; count < 2; count++ {
		select {
		case <-cleanupStarted:
		case <-time.After(5 * time.Second):
			close(allowCleanup)
			t.Fatal("cleanup worker did not reach its barrier")
		}
	}

	closeReturned := make(chan struct{})
	go func() {
		_ = cache.Close()
		close(closeReturned)
	}()
	select {
	case <-closeReturned:
	case <-time.After(5 * time.Second):
		close(allowCleanup)
		t.Fatal("Cache.Close waited on cleanup while called from native teardown")
	}

	cache.muPieces.RLock()
	piecesStillPresent := cache.pieces != nil
	cache.muPieces.RUnlock()
	if !piecesStillPresent {
		close(allowCleanup)
		t.Fatal("Cache.Close nilled pieces before active cleanup drained")
	}

	hooks.Do(func() { close(allowCleanup) })
	select {
	case <-cleanupsDone:
	case <-time.After(5 * time.Second):
		t.Fatal("cleanup workers did not finish after releasing the barrier")
	}

	cache.muPieces.RLock()
	piecesCleared := cache.pieces == nil
	cache.muPieces.RUnlock()
	if !piecesCleared {
		t.Fatal("last cleanup worker did not finalize the closed cache")
	}
}

func TestPieceReadWriteStatusAndCleanupAreSynchronized(t *testing.T) {
	previousSettings := settings.BTsets
	settings.BTsets = &settings.BTSets{}
	t.Cleanup(func() { settings.BTsets = previousSettings })

	cache := NewCache(1024, nil)
	cache.Init(&metainfo.Info{Name: "piece-state", PieceLength: 1024, Pieces: make([]byte, 20)}, metainfo.Hash{})
	piece := cache.pieceAt(0)
	if _, err := piece.WriteAt([]byte{1, 2, 3, 4}, 0); err != nil {
		t.Fatalf("initial piece write failed: %v", err)
	}

	start := make(chan struct{})
	ready := make(chan struct{}, 4)
	var workers sync.WaitGroup
	workers.Add(4)
	go func() {
		defer workers.Done()
		ready <- struct{}{}
		<-start
		for index := 0; index < 200; index++ {
			_, _ = piece.WriteAt([]byte{byte(index)}, int64(index%1024))
			if index%2 == 0 {
				_ = piece.MarkComplete()
			} else {
				_ = piece.MarkNotComplete()
			}
		}
	}()
	go func() {
		defer workers.Done()
		ready <- struct{}{}
		<-start
		for index := 0; index < 200; index++ {
			buffer := make([]byte, 1)
			_, err := piece.ReadAt(buffer, int64(index%1024))
			if err != nil && err != io.EOF {
				t.Errorf("piece read failed: %v", err)
				return
			}
			_ = piece.Completion()
		}
	}()
	go func() {
		defer workers.Done()
		ready <- struct{}{}
		<-start
		for index := 0; index < 200; index++ {
			_, _, _ = piece.state()
		}
	}()
	go func() {
		defer workers.Done()
		ready <- struct{}{}
		<-start
		_ = cache.getRemPieces()
	}()
	for count := 0; count < 4; count++ {
		select {
		case <-ready:
		case <-time.After(5 * time.Second):
			t.Fatal("piece state worker did not reach its start barrier")
		}
	}
	close(start)
	workers.Wait()
	if size, _, _ := piece.state(); size < 4 || size > cache.pieceLength {
		t.Fatalf("piece size is outside its bounds after concurrent updates: %d", size)
	}
}

func TestAdjustRAAndPrepareCloseSerializeWithActiveReader(t *testing.T) {
	previousSettings := settings.BTsets
	settings.BTsets = &settings.BTSets{}
	t.Cleanup(func() { settings.BTsets = previousSettings })

	cache := NewCache(1024, nil)
	reader := &Reader{cache: cache}
	reader.isUse.Store(false)
	cache.muReaders.Lock()
	cache.readers[reader] = struct{}{}
	cache.muReaders.Unlock()

	adjustStarted := make(chan struct{})
	allowAdjust := make(chan struct{})
	prepareStarted := make(chan struct{})
	cache.cleanupMu.Lock()
	cache.cleanupTestHook = func() {
		close(adjustStarted)
		<-allowAdjust
	}
	cache.prepareCloseTestHook = func() { close(prepareStarted) }
	cache.cleanupMu.Unlock()

	adjustDone := make(chan struct{})
	go func() {
		cache.AdjustRA(4096)
		close(adjustDone)
	}()
	select {
	case <-adjustStarted:
	case <-time.After(5 * time.Second):
		close(allowAdjust)
		t.Fatal("AdjustRA did not enter its cleanup lease")
	}

	closeDone := make(chan struct{})
	go func() {
		cache.PrepareClose()
		close(closeDone)
	}()
	select {
	case <-prepareStarted:
	case <-time.After(5 * time.Second):
		close(allowAdjust)
		t.Fatal("PrepareClose did not observe active AdjustRA work")
	}
	select {
	case <-closeDone:
		close(allowAdjust)
		t.Fatal("PrepareClose returned before active AdjustRA drained")
	default:
	}
	close(allowAdjust)
	select {
	case <-adjustDone:
	case <-time.After(5 * time.Second):
		t.Fatal("AdjustRA did not finish after its barrier opened")
	}
	select {
	case <-closeDone:
	case <-time.After(5 * time.Second):
		t.Fatal("PrepareClose did not finish after AdjustRA drained")
	}
}
