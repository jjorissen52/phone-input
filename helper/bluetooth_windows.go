package main

import (
	"errors"
	"io"
	"unsafe"

	"golang.org/x/sys/windows"
)

// Must match SERVICE_ID in MicService.kt.
var micService = windows.GUID{Data1: 0x7a1c4f0e, Data2: 0x52d3, Data3: 0x4c0b,
	Data4: [8]byte{0x9d, 0x8e, 0x3b, 0x6f, 0x2a, 0x91, 0xc5, 0xd7}}

var (
	btAPI     = windows.NewLazySystemDLL("BluetoothApis.dll")
	findFirst = btAPI.NewProc("BluetoothFindFirstDevice")
	findNext  = btAPI.NewProc("BluetoothFindNextDevice")
	findClose = btAPI.NewProc("BluetoothFindDeviceClose")
)

// BLUETOOTH_DEVICE_SEARCH_PARAMS
type btSearch struct {
	size                                                     uint32
	authenticated, remembered, unknown, connected, doInquiry int32
	timeoutMultiplier                                        uint8
	radio                                                    windows.Handle
}

// BLUETOOTH_DEVICE_INFO
type btInfo struct {
	size                                 uint32
	address                              uint64
	class                                uint32
	connected, remembered, authenticated int32
	lastSeen, lastUsed                   windows.Systemtime
	name                                 [248]uint16
}

type device struct {
	name    string
	address uint64
	phone   bool
}

func pairedDevices() ([]device, error) {
	if err := findFirst.Find(); err != nil {
		return nil, errors.New("this version of Windows has no Bluetooth support")
	}
	s := btSearch{authenticated: 1, remembered: 1}
	s.size = uint32(unsafe.Sizeof(s))
	var d btInfo
	d.size = uint32(unsafe.Sizeof(d))
	h, _, err := findFirst.Call(uintptr(unsafe.Pointer(&s)), uintptr(unsafe.Pointer(&d)))
	if h == 0 {
		if errors.Is(err, windows.ERROR_NO_MORE_ITEMS) {
			return nil, nil
		}
		return nil, err
	}
	defer findClose.Call(h)
	var out []device
	for ok := uintptr(1); ok != 0; ok, _, _ = findNext.Call(h, uintptr(unsafe.Pointer(&d))) {
		if d.authenticated != 0 {
			const majorPhone = 2
			out = append(out, device{windows.UTF16ToString(d.name[:]), d.address, d.class>>8&0x1f == majorPhone})
		}
	}
	return out, nil
}

type btConn struct{ h windows.Handle }

func dialBluetooth(address uint64) (*btConn, error) {
	h, err := windows.Socket(windows.AF_BTH, windows.SOCK_STREAM, windows.BTHPROTO_RFCOMM)
	if err != nil {
		return nil, err
	}
	// With no port, Windows asks the phone which channel the service uses.
	if err := windows.Connect(h, &windows.SockaddrBth{BtAddr: address, ServiceClassId: micService}); err != nil {
		windows.Closesocket(h)
		return nil, err
	}
	windows.SetsockoptInt(h, windows.SOL_SOCKET, windows.SO_RCVTIMEO, int(readTimeout.Milliseconds()))
	return &btConn{h}, nil
}

func (c *btConn) Read(b []byte) (int, error) {
	if len(b) == 0 {
		return 0, nil
	}
	buf := windows.WSABuf{Len: uint32(len(b)), Buf: &b[0]}
	var n, flags uint32
	if err := windows.WSARecv(c.h, &buf, 1, &n, &flags, nil, nil); err != nil {
		return 0, err
	}
	if n == 0 {
		return 0, io.EOF
	}
	return int(n), nil
}

func (c *btConn) Write(b []byte) (int, error) {
	sent := 0
	for sent < len(b) {
		buf := windows.WSABuf{Len: uint32(len(b) - sent), Buf: &b[sent]}
		var n uint32
		if err := windows.WSASend(c.h, &buf, 1, &n, 0, nil, nil); err != nil {
			return sent, err
		}
		sent += int(n)
	}
	return sent, nil
}

func (c *btConn) Close() error { return windows.Closesocket(c.h) }
