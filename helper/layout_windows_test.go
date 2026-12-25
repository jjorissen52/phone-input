package main

import (
	"testing"
	"unsafe"
)

// Sizes of the 64-bit Windows structures these must match.
func TestStructSizes(t *testing.T) {
	for name, s := range map[string][2]uintptr{
		"BLUETOOTH_DEVICE_SEARCH_PARAMS": {unsafe.Sizeof(btSearch{}), 40},
		"BLUETOOTH_DEVICE_INFO":          {unsafe.Sizeof(btInfo{}), 560},
		"WAVEOUTCAPSW":                   {unsafe.Sizeof(waveCaps{}), 84},
		"WAVEHDR":                        {unsafe.Sizeof(waveHeader{}), 48},
	} {
		if s[0] != s[1] {
			t.Errorf("%s is %d bytes, want %d", name, s[0], s[1])
		}
	}
}
