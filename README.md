# Phone Input

Use an Android phone as a dictation keyboard and a microphone for a Windows PC.

- **Dictation:** the phone turns speech into text on the device, then types it as a Bluetooth keyboard. The PC needs no extra software.
- **Live microphone:** the phone streams audio over Wi-Fi, or over Bluetooth if Wi-Fi doesn't work. The PC needs the helper and VB-Cable.

It needs Android 12 or later and 64-bit Windows 10 or 11. Get both files from the [latest release](../../releases/latest).

## Set up dictation

1. On the phone, download `phone-input.apk` and open it. Allow installs from your browser if asked.
2. Open Phone Input and allow the permissions.
3. If the phone is already paired with the PC, remove it on both. Windows only notices the keyboard while pairing.
4. Tap **Pair new PC**. On the PC, go to Settings > Bluetooth & devices > Add device > Bluetooth, and pick the phone. Keep the app open.
5. When the app says the keyboard is connected, click into any text field on the PC and dictate.

Tap the microphone to start talking and the square to stop, or hold the microphone while you speak. Holding the empty text box works too. Words appear dimmed as you say them and turn solid once final. Pauses don't stop or send anything.

The arrow sends the text to the PC, even while you're still talking. The X throws away the recording and puts the text back as it was. Turn on **Send to PC when I stop talking** to send without tapping the arrow.

Dictation never presses Enter. Use the **⏎** button for that. Line breaks you type in the text box yourself are sent as Enter.

Windows must use the US keyboard layout. Accents are dropped, and emoji are skipped.

## Set up the live microphone

1. Run `phone-input-helper.exe` on the PC. It isn't signed, so Windows may warn you.
2. If it says [VB-Cable](https://vb-audio.com/Cable/) is missing, follow the steps it shows. Restart Windows if it doesn't continue by itself afterwards.
3. Turn on **Live microphone** in the app.
4. In your Windows app, choose **CABLE Output** as the microphone.

The PC must be paired with the phone, even when the audio goes over Wi-Fi. Dictation and the live microphone can't run at the same time.

Helper options: `-list` shows audio outputs and paired devices, `-bluetooth` never uses Wi-Fi, `-phone NAME` picks a phone, and `-output NAME` picks another audio output.

## Keep the same signing key

Without a saved key, each build is signed differently and you must uninstall the old app first. To avoid that, make a key once, on a computer with Java:

```bash
keytool -genkeypair -keystore debug.keystore -storepass android -keypass android -alias androiddebugkey -keyalg RSA -validity 10950 -dname "CN=Phone Input"
```

Save the file's base64 text as an Actions secret named `DEBUG_KEYSTORE_B64`. Don't commit the file.

## How the audio connection works

1. The helper connects to the phone's Bluetooth serial service.
2. The phone sends one line of JSON with its Wi-Fi addresses, a port, the sample rates and a random 256-bit key. The key is new for each connection.
3. The helper tries Wi-Fi. If it connects, it sends an HMAC-SHA256 made with the key, then writes `wifi` over Bluetooth. Otherwise it writes `bt`.
4. The phone sends 20 ms frames of 16-bit mono audio: a two-byte big-endian length, then the data. Wi-Fi frames are encrypted with AES-256-GCM, using a frame counter as the nonce. Bluetooth frames rely on Bluetooth's own encryption.
