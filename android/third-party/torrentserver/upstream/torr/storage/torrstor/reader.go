package torrstor

import (
	"io"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/anacrolix/torrent"

	"server/log"
	"server/settings"
)

type Reader struct {
	torrent.Reader
	offset    int64
	readahead int64
	file      *torrent.File

	cache    *Cache
	isClosed bool

	///Preload
	lastAccess int64
	isUse      atomic.Bool
	ioMu       sync.Mutex
	mu         sync.Mutex
}

func newReader(file *torrent.File, cache *Cache) *Reader {
	r := new(Reader)
	r.file = file
	r.Reader = file.NewReader()

	r.SetReadahead(0)
	r.cache = cache
	r.isUse.Store(true)

	cache.muReaders.Lock()
	cache.readers[r] = struct{}{}
	cache.muReaders.Unlock()
	return r
}

func (r *Reader) Seek(offset int64, whence int) (n int64, err error) {
	r.ioMu.Lock()
	defer r.ioMu.Unlock()
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.isClosed {
		return 0, io.EOF
	}
	switch whence {
	case io.SeekStart:
		r.offset = offset
	case io.SeekCurrent:
		r.offset += offset
	case io.SeekEnd:
		r.offset = r.file.Length() + offset
	}
	r.readerOnLocked()
	n, err = r.Reader.Seek(offset, whence)
	r.offset = n
	r.lastAccess = time.Now().Unix()
	return
}

func (r *Reader) Read(p []byte) (n int, err error) {
	r.ioMu.Lock()
	defer r.ioMu.Unlock()
	r.mu.Lock()
	err = io.EOF
	if r.isClosed {
		r.mu.Unlock()
		return
	}
	if r.file.Torrent() != nil && r.file.Torrent().Info() != nil {
		r.readerOnLocked()
		r.mu.Unlock()
		n, err = r.Reader.Read(p)
		r.mu.Lock()

		// samsung tv fix xvid/divx
		if r.offset == 0 && len(p) >= 192 {
			str := strings.ToLower(string(p[112:116]))
			if str == "xvid" || str == "divx" {
				p[112] = 0x4D // M
				p[113] = 0x50 // P
				p[114] = 0x34 // 4
				p[115] = 0x56 // V
			}
			str = strings.ToLower(string(p[188:192]))
			if str == "xvid" || str == "divx" {
				p[188] = 0x4D // M
				p[189] = 0x50 // P
				p[190] = 0x34 // 4
				p[191] = 0x56 // V
			}
		}

		r.offset += int64(n)
		r.lastAccess = time.Now().Unix()
		r.mu.Unlock()
	} else {
		log.TLogln("Torrent closed and readed")
		r.mu.Unlock()
	}
	return
}

func (r *Reader) SetReadahead(length int64) {
	r.ioMu.Lock()
	defer r.ioMu.Unlock()
	r.mu.Lock()
	defer r.mu.Unlock()
	r.setReadaheadLocked(length)
}

func (r *Reader) setReadaheadLocked(length int64) {
	if r.cache != nil {
		capacity := r.cache.GetCapacity()
		if length > capacity {
			length = capacity
		}
	}
	if r.isUse.Load() {
		r.Reader.SetReadahead(length)
	}
	r.readahead = length
}

func (r *Reader) Offset() int64 {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.offset
}

func (r *Reader) Readahead() int64 {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.readahead
}

func (r *Reader) closed() bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.isClosed
}

func (r *Reader) Close() {
	r.ioMu.Lock()
	defer r.ioMu.Unlock()
	r.mu.Lock()
	defer r.mu.Unlock()
	// file reader close in gotorrent
	// this struct close in cache
	r.isClosed = true
	if len(r.file.Torrent().Files()) > 0 {
		r.Reader.Close()
	}
}

func (r *Reader) getPiecesRange() Range {
	r.mu.Lock()
	defer r.mu.Unlock()
	startOff, endOff := r.getOffsetRange()
	return Range{r.getPieceNum(startOff), r.getPieceNum(endOff), r.file}
}

func (r *Reader) getReaderPiece() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.getPieceNum(r.offset)
}

func (r *Reader) getReaderRAHPiece() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.getPieceNum(r.offset + r.readahead)
}

func (r *Reader) getPieceNum(offset int64) int {
	return int((offset + r.file.Offset()) / r.cache.pieceLength)
}

func (r *Reader) getOffsetRange() (int64, int64) {
	prc := int64(settings.BTsets.ReaderReadAHead)
	readers := int64(r.getUseReaders())
	if readers == 0 {
		readers = 1
	}

	capacity := r.cache.GetCapacity()
	beginOffset := r.offset - (capacity/readers)*(100-prc)/100
	endOffset := r.offset + (capacity/readers)*prc/100

	if beginOffset < 0 {
		beginOffset = 0
	}

	if endOffset > r.file.Length() {
		endOffset = r.file.Length()
	}
	return beginOffset, endOffset
}

func (r *Reader) checkReader() {
	r.ioMu.Lock()
	defer r.ioMu.Unlock()
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.isClosed {
		return
	}
	if time.Now().Unix() > r.lastAccess+60 && len(r.cache.readerSnapshot()) > 1 {
		r.readerOffLocked()
	} else {
		r.readerOnLocked()
	}
}

func (r *Reader) readerOnLocked() {
	if !r.isUse.Load() {
		if pos, err := r.Reader.Seek(0, io.SeekCurrent); err == nil && pos == 0 {
			r.Reader.Seek(r.offset, io.SeekStart)
		}
		r.setReadaheadLocked(r.readahead)
		r.isUse.Store(true)
	}
}

func (r *Reader) readerOffLocked() {
	if r.isUse.Load() {
		r.setReadaheadLocked(0)
		r.isUse.Store(false)
		if r.offset > 0 {
			r.Reader.Seek(0, io.SeekStart)
		}
	}
}

func (r *Reader) getUseReaders() int {
	readers := 0
	if r.cache != nil {
		r.cache.muReaders.Lock()
		defer r.cache.muReaders.Unlock()
		// isUse is atomic because Reader.Read may reactivate a reader without
		// taking cache.muReaders.
		for reader := range r.cache.readers {
			if reader.isUse.Load() {
				readers++
			}
		}
	}
	return readers
}
