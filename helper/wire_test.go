package main

import (
	"bufio"
	"bytes"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"io"
	"net"
	"testing"
)

func testKey() []byte {
	k := make([]byte, 32)
	for i := range k {
		k[i] = byte(i)
	}
	return k
}

func seal(t *testing.T, n uint64, pcm []byte) []byte {
	t.Helper()
	g, err := newGCM(testKey())
	if err != nil {
		t.Fatal(err)
	}
	return frame(g.Seal(nil, nonce(n), pcm, nil))
}

func frame(b []byte) []byte {
	return append(binary.BigEndian.AppendUint16(nil, uint16(len(b))), b...)
}

// Values computed with Python's hmac and cryptography. The Android WireTest checks the same ones.
func TestVectors(t *testing.T) {
	for name, c := range map[string]struct {
		got  []byte
		want string
	}{
		"proof":  {proof(testKey()), "bf00fa36a0d064b0301068c94876c769f32acf29d06b01b0b2b53300ba36ebe1"},
		"frame0": {seal(t, 0, []byte{1, 2, 3, 4}), "00140fbeb6da1fae63d09ec22e424fabc046f9a8a286"},
		"frame1": {seal(t, 1, []byte{1, 2, 3, 4}), "001414d4bcf81603b035a1f94dcd5744e505e19deb0d"},
	} {
		if g := hex.EncodeToString(c.got); g != c.want {
			t.Errorf("%s: got %s, want %s", name, g, c.want)
		}
	}
}

type memSink struct{ buf bytes.Buffer }

func (m *memSink) Write(b []byte) error { m.buf.Write(b); return nil }
func (m *memSink) Close() error         { return nil }

func session(t *testing.T, btOnly bool, port int, phone func(bt net.Conn, choice string)) (got, link string, rate int, err error) {
	t.Helper()
	pc, ph := net.Pipe()
	go func() {
		defer ph.Close()
		b, _ := json.Marshal(hello{1, port, []string{"127.0.0.1"}, testKey(), 48000, 16000})
		ph.Write(append(b, '\n'))
		choice, _ := bufio.NewReader(ph).ReadString('\n')
		phone(ph, choice)
	}()
	out := &memSink{}
	err = runSession(pc, options{btOnly: btOnly, log: t.Logf, openSink: func(r int, l string) (sink, error) {
		rate, link = r, l
		return out, nil
	}})
	return out.buf.String(), link, rate, err
}

func TestWifiSession(t *testing.T) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	got, link, rate, err := session(t, false, l.Addr().(*net.TCPAddr).Port, func(_ net.Conn, choice string) {
		c, err := l.Accept()
		if err != nil {
			t.Error(err)
			return
		}
		defer c.Close()
		p := make([]byte, 32)
		io.ReadFull(c, p)
		if choice != "wifi\n" || !bytes.Equal(p, proof(testKey())) {
			t.Errorf("bad handshake: %q", choice)
		}
		c.Write(seal(t, 0, []byte("abcd")))
		c.Write(seal(t, 1, []byte("efgh")))
		c.Write(seal(t, 1, []byte("evil"))) // A replayed frame must be rejected.
	})
	if got != "abcdefgh" || link != "Wi-Fi" || rate != 48000 || err == nil {
		t.Fatalf("got %q %s %d %v", got, link, rate, err)
	}
}

func TestBluetoothAudio(t *testing.T) {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := l.Addr().(*net.TCPAddr).Port
	l.Close() // Nothing listens here now, so Wi-Fi must fail.
	for _, btOnly := range []bool{false, true} {
		got, link, rate, _ := session(t, btOnly, port, func(bt net.Conn, choice string) {
			if choice != "bt\n" {
				t.Errorf("choice %q", choice)
			}
			bt.Write(frame([]byte("abcd")))
		})
		if got != "abcd" || link != "Bluetooth" || rate != 16000 {
			t.Fatalf("btOnly=%v: got %q %s %d", btOnly, got, link, rate)
		}
	}
}
