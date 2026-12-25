package main

import (
	"fmt"
	"runtime"
	"strings"
	"sync/atomic"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	winmm         = windows.NewLazySystemDLL("winmm.dll")
	outGetNumDevs = winmm.NewProc("waveOutGetNumDevs")
	outGetDevCaps = winmm.NewProc("waveOutGetDevCapsW")
	outOpen       = winmm.NewProc("waveOutOpen")
	outPrepare    = winmm.NewProc("waveOutPrepareHeader")
	outUnprepare  = winmm.NewProc("waveOutUnprepareHeader")
	outWrite      = winmm.NewProc("waveOutWrite")
	outReset      = winmm.NewProc("waveOutReset")
	outClose      = winmm.NewProc("waveOutClose")
)

// WAVEOUTCAPSW
type waveCaps struct {
	mid, pid           uint16
	version            uint32
	name               [32]uint16
	formats            uint32
	channels, reserved uint16
	support            uint32
}

// WAVEFORMATEX
type waveFormat struct {
	tag, channels               uint16
	samplesPerSec, bytesPerSec  uint32
	blockAlign, bits, extraSize uint16
}

// WAVEHDR
type waveHeader struct {
	data            *byte
	length          uint32
	recorded        uint32
	user            uintptr
	flags           uint32
	loops           uint32
	next, reserved2 uintptr
}

const headerInQueue = 0x10

func outputs() []string {
	n, _, _ := outGetNumDevs.Call()
	names := make([]string, n)
	for i := range names {
		var c waveCaps
		if r, _, _ := outGetDevCaps.Call(uintptr(i), uintptr(unsafe.Pointer(&c)), unsafe.Sizeof(c)); r == 0 {
			names[i] = windows.UTF16ToString(c.name[:]) // Windows cuts these to 31 characters.
		}
	}
	return names
}

func findOutput(want string) (int, bool) {
	for i, n := range outputs() {
		if strings.Contains(strings.ToLower(n), strings.ToLower(want)) {
			return i, true
		}
	}
	return 0, false
}

const bufferCount = 16

type buffer struct {
	hdr  waveHeader
	data [maxFrame]byte
}

type waveOut struct {
	h       uintptr
	bufs    []*buffer
	next    int
	prefill int // Frames of silence queued before audio, to absorb jitter.
	pin     runtime.Pinner
}

func openWaveOut(id, rate, prefill int) (*waveOut, error) {
	f := waveFormat{tag: 1, channels: 1, samplesPerSec: uint32(rate), bytesPerSec: uint32(rate * 2), blockAlign: 2, bits: 16}
	w := &waveOut{prefill: prefill}
	if r, _, _ := outOpen.Call(uintptr(unsafe.Pointer(&w.h)), uintptr(id), uintptr(unsafe.Pointer(&f)), 0, 0, 0); r != 0 {
		return nil, fmt.Errorf("couldn't open the audio output (Windows error %d)", r)
	}
	for range bufferCount {
		b := &buffer{}
		// Windows holds these pointers between calls.
		w.pin.Pin(b)
		b.hdr.data = &b.data[0]
		b.hdr.length = maxFrame
		if r, _, _ := outPrepare.Call(w.h, uintptr(unsafe.Pointer(&b.hdr)), unsafe.Sizeof(b.hdr)); r != 0 {
			w.Close()
			return nil, fmt.Errorf("couldn't prepare audio (Windows error %d)", r)
		}
		w.bufs = append(w.bufs, b)
	}
	return w, nil
}

func (b *buffer) queued() bool { return atomic.LoadUint32(&b.hdr.flags)&headerInQueue != 0 }

func (w *waveOut) queued() (n int) {
	for _, b := range w.bufs {
		if b.queued() {
			n++
		}
	}
	return n
}

func (w *waveOut) Write(pcm []byte) error {
	n := w.queued()
	if n == 0 {
		silence := make([]byte, len(pcm))
		for range w.prefill {
			if err := w.enqueue(silence); err != nil {
				return err
			}
		}
	} else if n >= w.prefill*2+2 {
		return nil // The phone got ahead of the PC. Drop a frame so delay doesn't build up.
	}
	return w.enqueue(pcm)
}

func (w *waveOut) enqueue(pcm []byte) error {
	b := w.bufs[w.next]
	if b.queued() {
		return nil
	}
	w.next = (w.next + 1) % len(w.bufs)
	b.hdr.length = uint32(copy(b.data[:], pcm))
	if r, _, _ := outWrite.Call(w.h, uintptr(unsafe.Pointer(&b.hdr)), unsafe.Sizeof(b.hdr)); r != 0 {
		return fmt.Errorf("audio output stopped (Windows error %d)", r)
	}
	return nil
}

func (w *waveOut) Close() error {
	outReset.Call(w.h)
	for i := 0; w.queued() > 0 && i < 50; i++ {
		time.Sleep(10 * time.Millisecond)
	}
	for _, b := range w.bufs {
		outUnprepare.Call(w.h, uintptr(unsafe.Pointer(&b.hdr)), unsafe.Sizeof(b.hdr))
	}
	outClose.Call(w.h)
	w.pin.Unpin()
	return nil
}
