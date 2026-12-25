package main

import (
	"bufio"
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"time"
)

// Protocol shared with Wire.kt and MicService.kt in the Android app. See the README.

type hello struct {
	V        int      `json:"v"`
	Port     int      `json:"port"`
	IPs      []string `json:"ips"`
	Key      []byte   `json:"key"`
	WifiRate int      `json:"wifiRate"`
	BtRate   int      `json:"btRate"`
}

const maxFrame = 8192

// The phone never goes quiet: when muted it still sends silence.
const readTimeout = 4 * time.Second

func proof(key []byte) []byte {
	m := hmac.New(sha256.New, key)
	m.Write([]byte("phone-input wifi client"))
	return m.Sum(nil)
}

func newGCM(key []byte) (cipher.AEAD, error) {
	b, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(b)
}

func nonce(counter uint64) []byte {
	n := make([]byte, 12)
	binary.BigEndian.PutUint64(n[4:], counter)
	return n
}

func readFrame(r io.Reader) ([]byte, error) {
	var size [2]byte
	if _, err := io.ReadFull(r, size[:]); err != nil {
		return nil, err
	}
	n := binary.BigEndian.Uint16(size[:])
	if n == 0 || n > maxFrame {
		return nil, fmt.Errorf("bad frame size %d", n)
	}
	b := make([]byte, n)
	_, err := io.ReadFull(r, b)
	return b, err
}

// sink plays 16-bit mono PCM.
type sink interface {
	Write(pcm []byte) error
	Close() error
}

type options struct {
	btOnly   bool
	openSink func(rate int, link string) (sink, error)
	log      func(format string, args ...any)
}

// runSession handles one connected phone until either link drops.
func runSession(bt io.ReadWriteCloser, o options) error {
	defer bt.Close()
	r := bufio.NewReaderSize(bt, 4096)
	line, err := r.ReadSlice('\n')
	if err != nil {
		return fmt.Errorf("reading greeting: %w", err)
	}
	var h hello
	if err := json.Unmarshal(line, &h); err != nil {
		return fmt.Errorf("reading greeting: %w", err)
	}
	if h.V != 1 || len(h.Key) != 32 {
		return errors.New("the phone app and this helper don't match; update both")
	}

	if !o.btOnly {
		if conn := dialWifi(h); conn != nil {
			defer conn.Close()
			if _, err := io.WriteString(bt, "wifi\n"); err != nil {
				return err
			}
			gcm, err := newGCM(h.Key)
			if err != nil {
				return err
			}
			var counter uint64
			return play(h.WifiRate, "Wi-Fi", o, func() ([]byte, error) {
				conn.SetReadDeadline(time.Now().Add(readTimeout))
				f, err := readFrame(conn)
				if err != nil {
					return nil, err
				}
				pcm, err := gcm.Open(nil, nonce(counter), f, nil)
				counter++
				return pcm, err
			})
		}
		o.log("Can't reach the phone over Wi-Fi, so using Bluetooth audio")
	}
	if _, err := io.WriteString(bt, "bt\n"); err != nil {
		return err
	}
	return play(h.BtRate, "Bluetooth", o, func() ([]byte, error) { return readFrame(r) })
}

func dialWifi(h hello) net.Conn {
	for _, ip := range h.IPs {
		conn, err := net.DialTimeout("tcp", net.JoinHostPort(ip, strconv.Itoa(h.Port)), 1500*time.Millisecond)
		if err != nil {
			continue
		}
		conn.SetWriteDeadline(time.Now().Add(time.Second))
		if _, err := conn.Write(proof(h.Key)); err == nil {
			return conn
		}
		conn.Close()
	}
	return nil
}

func play(rate int, link string, o options, next func() ([]byte, error)) error {
	if rate < 8000 || rate > 48000 {
		return fmt.Errorf("unsupported sample rate %d", rate)
	}
	out, err := o.openSink(rate, link)
	if err != nil {
		return err
	}
	defer out.Close()
	o.log("Streaming over %s", link)
	for {
		pcm, err := next()
		if err != nil {
			return err
		}
		if err := out.Write(pcm); err != nil {
			return err
		}
	}
}
