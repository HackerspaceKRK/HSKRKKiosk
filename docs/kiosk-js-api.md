# HSKRKKiosk — JavaScript API (`kiosk_*`)

The kiosk loads your website inside a full-screen WebView and exposes a native bridge so the page
can react to SIP calls and control device hardware (screen, proximity sensor) and a watchdog.

- All globals are prefixed `kiosk_` and installed on `window` **at document start**, so they are
  available before your own scripts run. (On older WebViews they are injected on page start instead.)
- All events are dispatched on `window` as `CustomEvent`s; read the payload from `event.detail`.
- The bridge is exposed to whatever page the WebView loads. It is intended for the trusted internal
  kiosk URL only — do not load untrusted content.

A quick existence check:

```js
if (typeof window.kiosk_set_brightness === 'function') {
  // running inside the kiosk
}
```

---

## Events (native → page)

Subscribe with `window.addEventListener(name, e => { ... e.detail ... })`.

| Event | `detail` | Fired when |
|-------|----------|------------|
| `kiosk_sip_registration` | `{ registered: boolean, code: number, text: string }` | SIP registration state changes (e.g. `200 OK` → `registered:true`, `403 Forbidden` → `registered:false`). |
| `kiosk_incoming_call` | `{ remoteUri: string }` | A call starts ringing. The screen is also turned on automatically. |
| `kiosk_call_answered` | `{ remoteUri: string }` | The call becomes active (media connected). |
| `kiosk_call_hangup` | `{ remoteUri: string }` | The call ends (remote BYE, reject, or local hangup). |
| `kiosk_proximity` | `{ value: number, near: boolean }` | A proximity sample. Streaming runs automatically for the whole app lifetime; emitted whenever the raw value changes. |
| `kiosk_screen_woken` | `{ source: string }` | The screen was turned back on. `source` is `"tap"` (the screen-off overlay was tapped) or `"incoming_call"` (an incoming SIP call woke the display). |

Example:

```js
window.addEventListener('kiosk_incoming_call', (e) => {
  console.log('ringing from', e.detail.remoteUri);
});
window.addEventListener('kiosk_sip_registration', (e) => {
  setRegistered(e.detail.registered, e.detail.text);
});
```

---

## SIP call control

The kiosk also shows a native answer/reject overlay, so these are optional — use them if you want
the website to drive the call UI itself.

| Function | Returns | Description |
|----------|---------|-------------|
| `kiosk_make_call(dest)` | — | Place an outgoing call. `dest` is a full SIP URI (`"sip:1001@pbx"`) or a bare extension (`"1001"`, expanded against the account domain). No-op if a call is already in progress. |
| `kiosk_answer_call()` | — | Answer the ringing call (SIP `200 OK`). |
| `kiosk_reject_call()` | — | Reject the ringing call (SIP `603 Decline`). |
| `kiosk_hangup_call()` | — | Hang up / cancel the active or outgoing call (SIP `BYE`/`CANCEL`). |

When you place a call with `kiosk_make_call`, `kiosk_call_answered` fires once the remote party
answers, and `kiosk_call_hangup` when it ends. The native overlay shows a "Calling…" screen with a
Cancel button.

---

## Audio devices & routing

```js
const devices = kiosk_list_audio_devices();
// => [
//   { id: 5,  type: "builtin_mic",     productName: "...", isSource: true,  isSink: false },
//   { id: 2,  type: "builtin_speaker", productName: "...", isSource: false, isSink: true  },
//   { id: 11, type: "usb_headset",     productName: "alufers mikrofoni", isSource: true, isSink: false },
// ]
```

| Function | Returns | Description |
|----------|---------|-------------|
| `kiosk_list_audio_devices()` | `Array<{id, type, productName, isSource, isSink}>` | The **real** Android audio devices (`AudioManager.getDevices`). `isSource:true` = can capture (microphone), `isSink:true` = can play out (speaker). `type` is a string such as `builtin_mic`, `builtin_speaker`, `builtin_earpiece`, `usb_headset`, `usb_device`, `wired_headset`, `bluetooth_sco`, … (`type_<n>` for anything unmapped). |
| `kiosk_set_audio_route(route)` | — | Choose where call audio goes. `route` is `"auto"`, `"headset"`, or `"speaker"` (case-insensitive; unknown values fall back to `auto`). Applies to the current call immediately and persists for later calls. |

Routes:

- **`auto`** (default) — if a USB/wired **output** headset is connected, route call audio to it;
  otherwise use the built-in speaker.
- **`headset`** — force the USB/wired headset (turns speakerphone off).
- **`speaker`** — force the built-in speaker/earpiece (turns speakerphone on).

```js
kiosk_set_audio_route('speaker');   // always use the internal speaker for output
```

> **How input device selection works.** This tablet is Android 10, and the SIP engine (pjsip) uses
> a single virtual "Android JNI" audio device, so the **capture device cannot be pinned** from the
> app — input follows Android's communication-audio policy. In practice a connected USB microphone
> is selected for capture automatically. A **capture-only** USB mic (no speaker) gives you
> *external mic + internal speaker* with no extra steps: it isn't an output device, so the route
> stays on the built-in speaker while Android captures from the USB mic.
>
> The `route` setting therefore controls the **output** side; the input follows the system. The
> `sip.audio_input_device_blacklist` config field is **ineffective on this hardware** (pjsip only ever
> reports the one "Android JNI" device) — leave it empty.

---

## Screen & brightness

Backlight is controlled via root (sysfs); "screen off" turns the backlight fully off while the page
and touch stay active.

| Function | Description |
|----------|-------------|
| `kiosk_screen_on()` | Restore the backlight to the last brightness (full by default). |
| `kiosk_screen_off()` | Turn the backlight off (level 0). |
| `kiosk_set_brightness(fraction)` | Set brightness; `fraction` is **0.0–1.0** (mapped to the hardware 0–255 range). Values are clamped. |

```js
kiosk_set_brightness(0.3);   // 30%
kiosk_screen_off();          // backlight off
kiosk_screen_on();           // back to 30%
```

> An incoming SIP call always turns the screen on automatically.

> While the screen is off (via `kiosk_screen_off()`), the kiosk covers the page with an opaque
> overlay; **any tap turns the screen back on** (equivalent to `kiosk_screen_on()`), dismisses the
> overlay, and fires a `kiosk_screen_woken` event. Setting a non-zero brightness also clears it.

---

## Proximity sensor

The proximity sensor streams automatically as soon as the kiosk starts — there is nothing to start
or stop. Just listen for the `kiosk_proximity` event, which fires whenever the raw value changes.

Raw values: baseline (uncovered) ≈ 300; a near object jumps to tens of thousands. `near` in the
event is `true` above an internal threshold (~1500).

```js
window.addEventListener('kiosk_proximity', (e) => {
  if (e.detail.near) dimOrWake();
});
```

---

## Side RGB LEDs

The device has two side RGB LED driver chips (IS31FL3731-compatible, 144 PWM channels each).
`kiosk_set_leds()` writes individual channels via root. Consecutive channels are the R/G/B
sub-channels of each physical LED, so you typically write them in groups of three.

| Function | Description |
|----------|-------------|
| `kiosk_set_leds(writes)` | Set one or more LED PWM channels. `writes` is an array of `{ chip, channel, value }` objects. `chip` is `1` (one side) or `2` (the other); `channel` is `0–143`; `value` is `0–255` PWM. Multiple channels and both chips can be set in a single call. Invalid entries are skipped. |

Each chip is taken out of shutdown and put in picture mode (all LEDs enabled) automatically the
first time you write to it.

```js
// Light channels 0,1,2 on chip 1 (one physical RGB LED) full white, and turn off channel 5 on chip 2.
kiosk_set_leds([
  { chip: 1, channel: 0, value: 255 },
  { chip: 1, channel: 1, value: 255 },
  { chip: 1, channel: 2, value: 255 },
  { chip: 2, channel: 5, value: 0 },
]);
```

> Requires root (the device is rooted). The mapping of channel index → physical LED / colour is
> hardware-specific; sweep channels to discover it on your unit.

---

## Watchdog

A liveness watchdog for the page. After you enable it, you must call `kiosk_watchdog_feed()` at
least every **20 seconds**. If you don't, the kiosk assumes the page is wedged, **unloads it, and
re-fetches the config from scratch** (re-creating the WebView and re-registering SIP).

| Function | Description |
|----------|-------------|
| `kiosk_watchdog_enable()` | Start the 20 s watchdog. |
| `kiosk_watchdog_feed()` | Reset the 20 s timer. No effect if the watchdog isn't enabled. |

```js
kiosk_watchdog_enable();
setInterval(() => kiosk_watchdog_feed(), 5000); // feed comfortably within 20 s
```

---

## SIP config reference

The `sip` section of `cfg_<mac>.json`:

```json
{
  "url": "https://at.hskrk.pl",
  "screen_pinning": true,
  "sip": {
    "username": "1001",
    "password": "s3cret",
    "domain": "pbx.hskrk.internal",
    "port": 5060,
    "transport": "tcp",
    "enabled": true,
    "extra_call_options": {
      "99": {
        "camera_rtsp_url": "rtsp://10.12.20.5:8554/domofon",
        "door_open": { "url": "http://10.12.20.6/relay/0?turn=on", "method": "POST" }
      }
    }
  }
}
```

- `transport` — `"udp"` or `"tcp"`. **Prefer `"tcp"`**: in-dialog requests (e.g. the `BYE` that
  ends a call) reuse the existing connection back to the PBX, so calls tear down reliably even when
  the PBX advertises a non-routable contact. Over UDP such calls can leak on the server.
- `extra_call_options` — optional map keyed by the **peer number** (the user part before `@`, e.g.
  `"99"` matches `sip:99@pbx`). Applies to calls **to or from** that number, incoming or outgoing.
  Each value may contain:
  - `camera_rtsp_url` — an RTSP stream shown full-screen behind the call overlay while ringing **and**
    in-call (e.g. a door-station camera). Played muted so it never competes with call audio.
  - `door_open` — adds an **Open door** button to the call overlay that fires one HTTP request.
    `url` is required; `method` defaults to `"POST"` (any verb, e.g. `"GET"`).
- `audio_input_device_blacklist` — **ineffective on this hardware** and safe to omit. pjsip exposes a
  single "Android JNI" device, so there is no per-device input to skip (see *Audio devices & routing*).
