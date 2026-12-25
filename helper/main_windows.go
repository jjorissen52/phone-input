// Phone Input helper: plays the phone's microphone into a virtual audio cable.
package main

import (
	"bufio"
	"flag"
	"fmt"
	"os"
	"strings"
	"time"

	"golang.org/x/sys/windows"
)

func logf(format string, args ...any) {
	fmt.Printf("%s  %s\n", time.Now().Format("15:04:05"), fmt.Sprintf(format, args...))
}

// fail keeps the window open, since most people start this by double-clicking it.
func fail(format string, args ...any) {
	fmt.Printf(format+"\n\nPress Enter to close.\n", args...)
	bufio.NewReader(os.Stdin).ReadString('\n')
	os.Exit(1)
}

const cablePage = "https://vb-audio.com/Cable/"

// waitForOutput explains what's missing, then carries on by itself once it's installed.
func waitForOutput(name string) {
	fmt.Printf("One more thing to install: this PC has no audio output called %q.\n\n", name)
	fmt.Println("The free VB-Cable driver adds it, so other apps can use your phone as a microphone.")
	fmt.Println("Dictation doesn't need this program or VB-Cable.")
	fmt.Println()
	fmt.Println("  1. Press Enter here to open", cablePage)
	fmt.Println("  2. Download VB-Cable for Windows and extract the whole zip.")
	fmt.Println("  3. Right-click VBCABLE_Setup_x64.exe, choose Run as administrator, then Install Driver.")
	fmt.Println()
	fmt.Println("You can leave this window open. It continues once VB-Cable is ready.")
	fmt.Println("If nothing happens after installing, restart Windows and run this program again.")
	fmt.Println()

	go func() {
		in := bufio.NewReader(os.Stdin)
		for {
			if _, err := in.ReadString('\n'); err != nil {
				return
			}
			verb, _ := windows.UTF16PtrFromString("open")
			page, _ := windows.UTF16PtrFromString(cablePage)
			if err := windows.ShellExecute(0, verb, page, nil, nil, windows.SW_SHOWNORMAL); err != nil {
				fmt.Println("Couldn't open the browser. Go to", cablePage)
			}
		}
	}()
	for {
		time.Sleep(2 * time.Second)
		if _, ok := findOutput(name); ok {
			logf("Found %s", name)
			return
		}
	}
}

func main() {
	output := flag.String("output", "CABLE Input", "part of the name of the audio output to play into")
	phone := flag.String("phone", "", "part of the paired phone's name (default: every paired phone)")
	btOnly := flag.Bool("bluetooth", false, "always send audio over Bluetooth, never Wi-Fi")
	list := flag.Bool("list", false, "list audio outputs and paired Bluetooth devices, then exit")
	flag.Parse()

	if *list {
		fmt.Println("Audio outputs:")
		for _, n := range outputs() {
			fmt.Println("  " + n)
		}
		fmt.Println("Paired Bluetooth devices:")
		devices, err := pairedDevices()
		if err != nil {
			fmt.Println("  unavailable:", err)
		}
		for _, d := range devices {
			fmt.Printf("  %s (phone: %v)\n", d.name, d.phone)
		}
		return
	}

	if _, ok := findOutput(*output); !ok {
		waitForOutput(*output)
	}
	var data windows.WSAData
	if err := windows.WSAStartup(0x0202, &data); err != nil {
		fail("Windows networking didn't start: %v", err)
	}

	o := options{btOnly: *btOnly, log: logf, openSink: func(rate int, link string) (sink, error) {
		id, ok := findOutput(*output) // Looked up each time, since the numbering can change.
		if !ok {
			return nil, fmt.Errorf("audio output %q has gone", *output)
		}
		prefill := 3 // 60 ms
		if link == "Bluetooth" {
			prefill = 6 // 120 ms
		}
		return openWaveOut(id, rate, prefill)
	}}

	fmt.Println("Phone Input helper. Leave this window open while you use the microphone.")
	fmt.Println("In your Windows apps, choose \"CABLE Output\" as the microphone.")
	fmt.Println()
	last := ""
	say := func(s string) {
		if s != last {
			logf("%s", s)
			last = s
		}
	}
	for {
		devices, err := pairedDevices()
		if err != nil {
			say("Bluetooth problem: " + err.Error())
		}
		found := false
		for _, d := range devices {
			if *phone == "" && !d.phone || !strings.Contains(strings.ToLower(d.name), strings.ToLower(*phone)) {
				continue
			}
			found = true
			conn, err := dialBluetooth(d.address)
			if err != nil {
				say(fmt.Sprintf("Waiting for %s. Turn on Live microphone in the phone app.", d.name))
				continue
			}
			last = ""
			logf("Connected to %s", d.name)
			logf("Disconnected: %v", runSession(conn, o))
		}
		if !found && err == nil {
			say("No paired phone found. Pair it in Windows Settings > Bluetooth & devices.")
		}
		time.Sleep(3 * time.Second)
	}
}
