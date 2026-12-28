package torr

import (
	"errors"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"

	"github.com/anacrolix/torrent"
	"github.com/anacrolix/torrent/bencode"
	"github.com/anacrolix/torrent/metainfo"

	"server/settings"
	"server/torr/state"
	"server/torr/storage/torrstor"
)

func TestRemoveTorrentRefusesOpenReaderThenSucceedsAfterClose(t *testing.T) {
	server, wrapped, file := newRemovalTestTorrent(t, "orbit-close-fixture.mp4")
	hash := wrapped.Hash()
	reader := wrapped.NewReader(file)
	if wrapped.GetCache().Readers() != 1 {
		t.Fatalf("expected one active stream reader, got %d", wrapped.GetCache().Readers())
	}

	if DropTorrent(hash.HexString()) {
		t.Fatal("native removal must refuse while a stream reader is active")
	}
	if RemTorrent(hash.HexString()) {
		t.Fatal("native remove-and-forget must refuse while a stream reader is active")
	}
	if server.GetTorrent(hash) != wrapped {
		t.Fatal("refused removal must preserve the active torrent")
	}

	wrapped.CloseReader(reader)
	if wrapped.GetCache().Readers() != 0 {
		t.Fatalf("stream reader did not drain, remaining=%d", wrapped.GetCache().Readers())
	}
	if !DropTorrent(hash.HexString()) {
		t.Fatal("native removal must succeed after the stream reader closes")
	}
	if server.GetTorrent(hash) != nil {
		t.Fatal("successful removal must remove the torrent from the server map")
	}
}

func TestTorrentCloseSerializesWithReaderAdmission(t *testing.T) {
	server, wrapped, file := newRemovalTestTorrent(t, "orbit-reader-admission.mp4")
	start := make(chan struct{})
	var operations sync.WaitGroup
	const readers = 32
	opened := make([]*torrstor.Reader, readers)
	operations.Add(readers + 1)
	var closeSucceeded bool
	for index := range opened {
		go func(index int) {
			defer operations.Done()
			<-start
			opened[index] = wrapped.NewReader(file)
		}(index)
	}
	go func() {
		defer operations.Done()
		<-start
		closeSucceeded = wrapped.Close()
	}()
	close(start)
	operations.Wait()

	admitted := 0
	for _, reader := range opened {
		if reader != nil {
			admitted++
		}
	}
	if closeSucceeded {
		if admitted != 0 {
			t.Fatalf("Close succeeded while %d concurrent readers were admitted", admitted)
		}
		if next := wrapped.NewReader(file); next != nil {
			wrapped.CloseReader(next)
			t.Fatal("NewReader admitted a stream after Close sealed reader admission")
		}
		if server.GetTorrent(wrapped.Hash()) != nil {
			t.Fatal("successful Close left the torrent in the server map")
		}
		return
	}
	if admitted == 0 {
		t.Fatal("Close refused even though no concurrent reader was admitted")
	}
	if wrapped.GetCache().Readers() != admitted {
		t.Fatalf("concurrent admitted readers were not retained, admitted=%d readers=%d", admitted, wrapped.GetCache().Readers())
	}
	for _, reader := range opened {
		if reader != nil {
			wrapped.CloseReader(reader)
		}
	}
	if !server.RemoveTorrent(wrapped.Hash()) {
		t.Fatal("Close must succeed after the admitted reader is closed")
	}
}

func TestPreloadKeepsTorrentProtectedUntilItsReadersDrain(t *testing.T) {
	server, wrapped, _ := newRemovalTestTorrentWithSize(t, "orbit-preload-removal.mp4", 20<<20, 1<<20)
	wrapped.muTorrent.Lock()
	wrapped.Stat = state.TorrentWorking
	wrapped.muTorrent.Unlock()

	preloadDone := make(chan struct{})
	go func() {
		wrapped.Preload(0, 12<<20)
		close(preloadDone)
	}()

	deadline := time.Now().Add(5 * time.Second)
	for wrapped.GetCache().Readers() == 0 && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}
	if wrapped.GetCache().Readers() == 0 {
		t.Fatal("preload did not admit its file readers")
	}
	if dropAllTorrent() {
		t.Fatal("removal succeeded while preload still owned readers")
	}
	if server.GetTorrent(wrapped.Hash()) != wrapped {
		t.Fatal("refused preload removal removed the active torrent")
	}
	if _, ok := server.client.Torrent(wrapped.Hash()); !ok {
		t.Fatal("refused preload reset dropped the native torrent")
	}

	clientClosed := make(chan struct{})
	go func() {
		server.client.Close()
		close(clientClosed)
	}()
	select {
	case <-preloadDone:
	case <-time.After(5 * time.Second):
		t.Fatal("preload did not return after its torrent client was closed")
	}
	select {
	case <-clientClosed:
	case <-time.After(5 * time.Second):
		t.Fatal("torrent client did not close after preload cancellation")
	}
	if wrapped.GetCache().Readers() != 0 {
		t.Fatalf("preload readers remained after cancellation: %d", wrapped.GetCache().Readers())
	}
	if !dropAllTorrent() {
		t.Fatal("removal did not succeed after preload ended")
	}
}

func TestTorrentResetRefusesActiveStreamAndPreservesNativeState(t *testing.T) {
	server, wrapped, file := newRemovalTestTorrent(t, "orbit-reset-active-stream.mp4")
	reader := wrapped.NewReader(file)
	if reader == nil {
		t.Fatal("stream reader admission failed")
	}

	if server.resetTorrents() {
		t.Fatal("reset succeeded while a stream reader was active")
	}
	if server.GetTorrent(wrapped.Hash()) != wrapped {
		t.Fatal("refused reset removed the wrapper from the server map")
	}
	if _, ok := server.client.Torrent(wrapped.Hash()); !ok {
		t.Fatal("refused reset dropped the native torrent")
	}

	wrapped.CloseReader(reader)
	if !server.resetTorrents() {
		t.Fatal("reset did not succeed after the last stream reader closed")
	}
	if server.GetTorrent(wrapped.Hash()) != nil {
		t.Fatal("successful reset left the wrapper in the server map")
	}
	if _, ok := server.client.Torrent(wrapped.Hash()); ok {
		t.Fatal("successful reset left the native torrent in the client")
	}
}

func TestLastReaderCloseRacesWithTorrentRemoval(t *testing.T) {
	server, wrapped, file := newRemovalTestTorrent(t, "orbit-last-reader-removal-race.mp4")
	reader := wrapped.NewReader(file)
	if reader == nil {
		t.Fatal("reader admission failed")
	}

	start := make(chan struct{})
	closed := make(chan struct{})
	removed := make(chan bool, 1)
	go func() {
		<-start
		wrapped.CloseReader(reader)
		close(closed)
	}()
	go func() {
		<-start
		removed <- server.RemoveTorrent(wrapped.Hash())
	}()
	close(start)

	select {
	case <-closed:
	case <-time.After(5 * time.Second):
		t.Fatal("last reader did not close")
	}
	var removeSucceeded bool
	select {
	case removeSucceeded = <-removed:
	case <-time.After(5 * time.Second):
		t.Fatal("removal did not finish after the last-reader close race")
	}
	if !removeSucceeded {
		if server.GetTorrent(wrapped.Hash()) != wrapped {
			t.Fatal("refused raced removal lost the live wrapper")
		}
		if _, ok := server.client.Torrent(wrapped.Hash()); !ok {
			t.Fatal("refused raced removal lost the native torrent")
		}
		if !server.RemoveTorrent(wrapped.Hash()) {
			t.Fatal("retry removal failed after the last reader closed")
		}
	}
	if server.GetTorrent(wrapped.Hash()) != nil {
		t.Fatal("removed wrapper remained in the server map")
	}
	if _, ok := server.client.Torrent(wrapped.Hash()); ok {
		t.Fatal("removed native torrent remained in the client")
	}
}

func TestStreamReturnsUnavailableWhenReaderAdmissionFails(t *testing.T) {
	_, wrapped, _ := newRemovalTestTorrent(t, "orbit-reader-admission-failure.mp4")
	wrapped.setCache(nil)
	request := httptest.NewRequest(http.MethodGet, "/stream?play", nil)
	response := httptest.NewRecorder()

	err := wrapped.Stream(0, request, response)
	if err == nil {
		t.Fatal("stream should report failed reader admission")
	}
	if response.Code != http.StatusServiceUnavailable {
		t.Fatalf("reader admission failure returned HTTP %d, want %d", response.Code, http.StatusServiceUnavailable)
	}
}

func TestTorrentMapSerializesConcurrentAddListGetAndRemove(t *testing.T) {
	server, wrapped, _ := newRemovalTestTorrent(t, "orbit-map-add-remove.mp4")
	hash := wrapped.Hash()
	spec := wrapped.TorrentSpec
	start := make(chan struct{})
	var operations sync.WaitGroup
	const iterations = 64
	operations.Add(3)
	go func() {
		defer operations.Done()
		<-start
		for index := 0; index < iterations; index++ {
			copySpec := *spec
			copySpec.InfoBytes = append([]byte(nil), spec.InfoBytes...)
			if _, err := NewTorrent(&copySpec, server); err != nil {
				t.Errorf("concurrent add %d failed: %v", index, err)
			}
		}
	}()
	go func() {
		defer operations.Done()
		<-start
		for index := 0; index < iterations; index++ {
			_ = server.GetTorrent(hash)
			_ = server.ListTorrents()
		}
	}()
	go func() {
		defer operations.Done()
		<-start
		for index := 0; index < iterations; index++ {
			_ = server.RemoveTorrent(hash)
		}
	}()
	close(start)
	operations.Wait()

	for _, current := range server.ListTorrents() {
		current.muTorrent.Lock()
		dropped := current.Torrent == nil || current.Stat == state.TorrentClosed
		current.muTorrent.Unlock()
		if dropped {
			t.Fatalf("torrent map contains a dropped torrent after concurrent add/remove for %s", hash.HexString())
		}
	}
}

func TestTorrentAddRemoveInterleavingLeavesMapAndNativeClientEmpty(t *testing.T) {
	server, wrapped, _ := newRemovalTestTorrent(t, "orbit-map-add-remove-barrier.mp4")
	hash := wrapped.Hash()
	if !server.RemoveTorrent(hash) {
		t.Fatal("could not remove fixture wrapper before re-add")
	}
	if _, ok := server.client.Torrent(hash); ok {
		t.Fatal("fixture native torrent remained after initial removal")
	}

	addSpec := *wrapped.TorrentSpec
	addSpec.InfoBytes = append([]byte(nil), wrapped.TorrentSpec.InfoBytes...)
	nativeAdded := make(chan struct{})
	allowPublish := make(chan struct{})
	var releasePublish sync.Once
	release := func() { releasePublish.Do(func() { close(allowPublish) }) }
	defer release()
	server.mu.Lock()
	server.afterNativeAddHook = func() {
		close(nativeAdded)
		<-allowPublish
	}
	removeStarted := make(chan struct{})
	server.beforeRemoveLockHook = func() { close(removeStarted) }
	server.mu.Unlock()

	addDone := make(chan *Torrent, 1)
	addErr := make(chan error, 1)
	go func() {
		added, err := NewTorrent(&addSpec, server)
		if err != nil {
			addErr <- err
			return
		}
		addDone <- added
	}()
	<-nativeAdded
	if _, ok := server.client.Torrent(hash); !ok {
		t.Fatal("native AddTorrentSpec did not publish into the client")
	}

	removeDone := make(chan bool, 1)
	go func() {
		removeDone <- server.RemoveTorrent(hash)
	}()
	<-removeStarted
	select {
	case <-removeDone:
		t.Fatal("removal crossed the paused native-add/map-publication critical section")
	default:
	}
	release()

	var added *Torrent
	select {
	case err := <-addErr:
		t.Fatalf("re-add failed: %v", err)
	case added = <-addDone:
	case <-time.After(5 * time.Second):
		t.Fatal("re-add did not finish after the publication barrier opened")
	}
	select {
	case removed := <-removeDone:
		if !removed {
			t.Fatal("serialized removal refused after the added wrapper was published")
		}
	case <-time.After(5 * time.Second):
		t.Fatal("removal did not finish after the add critical section ended")
	}
	server.mu.Lock()
	server.afterNativeAddHook = nil
	server.beforeRemoveLockHook = nil
	server.mu.Unlock()

	if server.GetTorrent(hash) != nil {
		t.Fatal("removed wrapper was republished in the server map")
	}
	if _, ok := server.client.Torrent(hash); ok {
		t.Fatal("removed torrent remained in the native client")
	}
	if added == nil || added.CurrentStat() != state.TorrentClosed {
		t.Fatal("returned wrapper did not observe the closed lifecycle state")
	}
}

func TestDynamicCacheCapacityIsSynchronizedWithAnActiveReader(t *testing.T) {
	_, wrapped, file := newRemovalTestTorrent(t, "orbit-dynamic-cache-capacity.mp4")
	reader := wrapped.NewReader(file)
	if reader == nil {
		t.Fatal("reader admission failed")
	}

	start := make(chan struct{})
	var operations sync.WaitGroup
	operations.Add(2)
	go func() {
		defer operations.Done()
		<-start
		for index := int64(1); index <= 80; index++ {
			wrapped.GetCache().AdjustRA(index * 1024)
			_ = wrapped.GetCache().GetCapacity()
		}
	}()
	go func() {
		defer operations.Done()
		<-start
		for index := int64(1); index <= 160; index++ {
			reader.SetReadahead(index * 2048)
			_ = reader.Readahead()
		}
	}()
	close(start)
	operations.Wait()
	if capacity := wrapped.GetCache().GetCapacity(); capacity <= 0 {
		t.Fatalf("dynamic cache capacity became invalid: %d", capacity)
	}
	wrapped.CloseReader(reader)
}

func TestTorrentMapResetSerializesWithConcurrentLookupsAndRemoval(t *testing.T) {
	server, wrapped, _ := newRemovalTestTorrent(t, "orbit-map-reset.mp4")
	hash := wrapped.Hash()
	start := make(chan struct{})
	var operations sync.WaitGroup
	const iterations = 128
	operations.Add(3)
	go func() {
		defer operations.Done()
		<-start
		for index := 0; index < iterations; index++ {
			server.resetTorrents()
		}
	}()
	go func() {
		defer operations.Done()
		<-start
		for index := 0; index < iterations; index++ {
			_ = server.GetTorrent(hash)
			_ = server.ListTorrents()
		}
	}()
	go func() {
		defer operations.Done()
		<-start
		for index := 0; index < iterations; index++ {
			_ = server.RemoveTorrent(hash)
		}
	}()
	close(start)
	operations.Wait()
	if got := len(server.ListTorrents()); got != 0 {
		t.Fatalf("torrent map contains %d entries after concurrent reset and removal", got)
	}
}

func TestSettingsResetGateBlocksTorrentPublicationAcrossReconnectGap(t *testing.T) {
	server, wrapped, _ := newRemovalTestTorrent(t, "orbit-settings-reset-gap.mp4")
	addSpec := *wrapped.TorrentSpec
	addSpec.InfoBytes = append([]byte(nil), wrapped.TorrentSpec.InfoBytes...)

	if !server.beginSettingsReset() {
		t.Fatal("settings reset gate was already held")
	}
	if !server.RemoveAllTorrents() {
		server.endSettingsReset()
		t.Fatal("initial reset failed")
	}
	if _, err := NewTorrent(&addSpec, server); err == nil {
		t.Fatal("NewTorrent published during the settings disconnect/reconnect gap")
	} else if !errors.Is(err, errSettingsResetInProgress) {
		// The check uses a fresh error value; assert the public contract by text.
		if err.Error() != errSettingsResetInProgress.Error() {
			t.Fatalf("NewTorrent returned unexpected reset-gate error: %v", err)
		}
	}
	if len(server.ListTorrents()) != 0 {
		t.Fatal("settings reset gate allowed wrapper publication")
	}
	if _, ok := server.client.Torrent(wrapped.Hash()); ok {
		t.Fatal("settings reset gate allowed native torrent publication")
	}

	server.endSettingsReset()
	added, err := NewTorrent(&addSpec, server)
	if err != nil {
		t.Fatalf("torrent add did not resume after settings reset: %v", err)
	}
	if added == nil || server.GetTorrent(wrapped.Hash()) != added {
		t.Fatal("torrent was not published after settings reset completed")
	}
}

func newRemovalTestTorrent(t *testing.T, name string) (*BTServer, *Torrent, *torrent.File) {
	return newRemovalTestTorrentWithSize(t, name, 16*1024, 16*1024)
}

func newRemovalTestTorrentWithSize(t *testing.T, name string, length, pieceLength int64) (*BTServer, *Torrent, *torrent.File) {
	t.Helper()
	client := newTrackerTestClient(t, nil)

	previousBTsets := settings.BTsets
	settings.BTsets = &settings.BTSets{}
	t.Cleanup(func() { settings.BTsets = previousBTsets })
	previousReadOnly := settings.ReadOnly
	settings.ReadOnly = false
	t.Cleanup(func() { settings.ReadOnly = previousReadOnly })
	t.Cleanup(client.Close)

	info := &metainfo.Info{
		Name:        name,
		Length:      length,
		PieceLength: pieceLength,
		Pieces:      make([]byte, ((length+pieceLength-1)/pieceLength)*20),
	}
	infoBytes, err := bencode.Marshal(info)
	if err != nil {
		t.Fatalf("encode torrent info: %v", err)
	}
	hash := metainfo.HashBytes(infoBytes)
	spec := &torrent.TorrentSpec{InfoHash: hash, InfoBytes: infoBytes}
	goTorrent, _, err := client.AddTorrentSpec(spec)
	if err != nil {
		t.Fatalf("add close fixture torrent: %v", err)
	}
	select {
	case <-goTorrent.GotInfo():
	case <-time.After(5 * time.Second):
		t.Fatal("close fixture torrent info did not load")
	}
	if goTorrent.Info() == nil || len(goTorrent.Files()) != 1 {
		t.Fatal("close fixture torrent did not expose its single file")
	}

	server := NewBTS()
	server.client = client
	previousServer := bts
	bts = server
	t.Cleanup(func() { bts = previousServer })
	cache := torrstor.NewCache(0, nil)
	cache.Init(goTorrent.Info(), hash)
	cache.SetTorrent(goTorrent)
	wrapped := &Torrent{TorrentSpec: spec, Torrent: goTorrent, bt: server, cache: cache}
	server.mu.Lock()
	server.torrents[hash] = wrapped
	server.mu.Unlock()
	return server, wrapped, goTorrent.Files()[0]
}
