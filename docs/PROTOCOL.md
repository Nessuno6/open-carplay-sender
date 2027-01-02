# Wireless CarPlay protocol, as this app implements it

This describes the phone's side of wireless CarPlay: what DriveBeam sends, what it expects back, and why. It is written from the code in this repository, so it covers what the app does, not everything CarPlay can do.

It is **not** an official specification. Apple shares its CarPlay and accessory specifications only with MFi licensees. This description was pieced together from open-source receivers, the published HomeKit pairing protocol and how receivers behave, so details can be wrong or differ between cars.

**How sure is it?** Parts are marked like this:

| Mark | Meaning |
|---|---|
| **Tested** | Used in working sessions against DiPlay, an open-source receiver running on a tablet |
| **Unit-tested** | Only exercised against the mock receiver in `core-protocol/src/test` |
| **Car-specific** | Added for a BMW or Mini head unit. [Section 15](#15-bmw-and-mini-differences) says what a real Mini has confirmed |
| **Assumed** | Our best understanding, without confirmation |

Contents: [Overview](#1-overview) · [Bluetooth](#2-bluetooth-and-iap2) · [Wi-Fi](#3-joining-the-cars-wi-fi) · [Finding the receiver](#4-finding-the-airplay-service) · [Control connection](#5-the-control-connection) · [Pairing](#6-pairing) · [Encryption](#7-encryption) · [Session setup](#8-session-setup) · [Video](#9-video) · [Audio](#10-audio) · [Commands](#11-commands-and-ownership) · [Input](#12-touch-knob-and-buttons) · [iAP2 over Wi-Fi](#13-iap2-after-the-wi-fi-handover) · [Keeping alive](#14-keeping-the-session-alive-and-ending-it) · [BMW and Mini](#15-bmw-and-mini-differences) · [Not implemented](#16-not-implemented-or-unknown) · [Code map](#17-where-to-find-it-in-the-code)

## 1. Overview

CarPlay uses two protocols one after the other. **iAP2**, Apple's accessory protocol, runs over Bluetooth and hands over the car's Wi-Fi details. **AirPlay**, in a CarPlay variant, then runs over Wi-Fi and carries everything else.

```mermaid
sequenceDiagram
    participant P as Phone (this app)
    participant C as Car
    Note over P,C: Bluetooth RFCOMM, iAP2
    P->>C: Link setup, identification, authentication
    P->>C: 0x5702 Request Wi-Fi details
    C->>P: 0x5703 SSID and passphrase
    C-->>P: 0x4301 AirPlay address (some cars never send it)
    Note over P,C: The phone joins the car's Wi-Fi
    P->>C: mDNS: find _airplay._tcp, advertise _carplay-ctrl._tcp
    Note over P,C: TCP control connection, usually port 7000
    P->>C: GET /info
    P->>C: POST /pair-setup (first time), POST /pair-verify
    Note over P,C: The control connection is encrypted from here on
    P->>C: GET /info (again, now trusted)
    P->>C: SETUP session
    P->>C: RECORD
    P->>C: SETUP screen (type 110)
    P->>C: H.264 video (TCP), audio (UDP)
    C->>P: Touch, knob, buttons, microphone
```

The phone is the client on every TCP connection in the AirPlay part. The one exception is the small `_carplay-ctrl._tcp` server in [section 4](#4-finding-the-airplay-service).

A receiver on the same network can also be used without Bluetooth, by connecting straight to its AirPlay port. The session then starts at [section 5](#5-the-control-connection).

## 2. Bluetooth and iAP2

### Services

The phone publishes three RFCOMM service records and keeps them published for as long as it waits, as an iPhone does. Some cars connect for about 250 ms to probe, disconnect, and come straight back.

| Service | UUID | Side |
|---|---|---|
| Wireless iAP | `00000000-deca-fade-deca-deafdecacafe` | Phone |
| CarPlay | `2d8d2466-e14d-451c-88bc-7301abea291a` | Phone |
| Wireless iAP v2 | `02030302-1d19-415f-86f2-22a2106a0a77` | Phone |
| iAP2 accessory | `00000000-deca-fade-deca-deafdecacaff` | Car |

Either side may open the connection. The app waits 2.5 seconds for the car and then dials the car's accessory service, unless **Wait for car to connect** is on. A BYD Sealion 7 and a Geely Cityray take the call and hang up at once without sending anything; the BYD only worked when it connected by itself, and the Geely after removing the pairing on both sides and pairing again from the car. After three such calls the app calls only once a minute and keeps listening. Status: **Unit-tested**. A paired device counts as a head unit if it publishes the accessory UUID.

### Link layer

The link starts with a fixed detection sequence, which the phone echoes: `FF 55 02 00 EE 10`. Some cars skip it and start with a SYN packet, which is accepted too.

After that, everything is sent in packets. Integers are big-endian.

| Offset | Size | Field |
|---|---|---|
| 0 | 2 | Start marker `FF 5A` |
| 2 | 2 | Total packet length |
| 4 | 1 | Flags: `0x80` SYN, `0x40` ACK, `0x20` EAK, `0x10` RST, `0x08` SLP |
| 5 | 1 | Sequence number |
| 6 | 1 | Acknowledged sequence number |
| 7 | 1 | Session id |
| 8 | 1 | Header checksum |
| 9 | n | Payload, followed by a 1-byte payload checksum. Both are absent if there is no payload |

A checksum makes the sum of the bytes it covers, including itself, zero modulo 256.

The car's SYN carries its link parameters: version, window size, maximum packet size, timeouts and a list of sessions. The phone accepts them unchanged by sending the same payload back with SYN and ACK set. It uses the session whose type is 0, the control session. RFCOMM is already reliable, so a gap in the sequence numbers ends the link instead of triggering a retransmission.

### Control messages

Control messages form a byte stream inside the control session, so one may span several packets:

```
40 40 | length (u16) | message id (u16) | parameters...
parameter: length (u16, including these 4 bytes) | parameter id (u16) | data
```

A parameter may itself contain a list of parameters, called a group. Strings are UTF-8 and end with a zero byte.

| Id | Direction | Meaning |
|---|---|---|
| `0x1D00` | Phone → car | Start identification |
| `0x1D01` | Car → phone | Identification. Parameter 0 is the name, 6 the message ids the car sends, 7 the ids it accepts |
| `0x1D02` / `0x1D03` | Phone → car | Identification accepted / rejected |
| `0xAA00` | Phone → car | Request the authentication certificate |
| `0xAA01` | Car → phone | Certificate, in parameter 0 |
| `0xAA02` | Phone → car | Challenge, in parameter 0 |
| `0xAA03` | Car → phone | Signed response |
| `0xAA05` / `0xAA04` | Phone → car | Authentication succeeded / failed |
| `0x4E09` | Phone → car | Device name |
| `0x4E0A` | Phone → car | Device language |
| `0x4E0C` | Phone → car | Device UUID, which links the Bluetooth and Wi-Fi sides |
| `0x4E0D` | Phone → car | Wireless CarPlay available: parameter 0 is 1 |
| `0x4E0E` | Phone → car | The phone's Bluetooth address as text, parameter 0. Only for cars that list it. An Ottocast Mini Cube 3.0 (AirPlay 475.8) and a tablet (320.17.6) that list it never got it and switched their Wi-Fi off, the first one 12.2 seconds after `0x4E0D` in 25 of 25 sessions. That this message prevents it is **Assumed** |
| `0x5702` | Phone → car | Request the car's Wi-Fi details |
| `0x5703` | Car → phone | Parameters: 0 BSSID, 1 SSID, 2 passphrase, 3 security type, 4 channel |
| `0x4300` | Phone → car | CarPlay availability: group 1 holding parameter 0 = 1 |
| `0x4301` | Car → phone | Start session, see below |
| `0x5000` / `0x5002` | Car → phone | Start / stop song information. Group 0 lists the wanted attributes of the song, group 1 those of the player, as empty parameters |
| `0x5001` | Phone → car | Song information, see [section 13](#13-iap2-after-the-wi-fi-handover) |

The app never sends the two refusals, `0x1D03` and `0xAA04`.

`0x4301` tells the phone where to connect. Group 1 holds the SSID (0), passphrase (1), channel (2) and one or more addresses (3). Parameter 2 is the port, 7000 if absent, and parameter 4 is the car's long-term public key as 64 hex digits.

### Order of messages

1. `0x1D00` → wait for `0x1D01` → `0x1D02`
2. `0xAA00` → wait for `0xAA01` → `0xAA02` → wait for `0xAA03` → `0xAA05`. The challenge is 20 bytes for an RSA certificate and 32 bytes otherwise.
3. `0x4E0C`, if the car lists it or lists nothing
4. `0x4E09`, if the car lists it
5. `0x5702`, then `0x4E0D`, then wait for `0x5703`. `0x5702` is repeated every 4 seconds, because an iPhone sends `0x4E0D` first and a car may ignore a request that comes before it (**Assumed**)
6. `0x4300`, if the car lists it or lists nothing
7. Wait up to 1.5 seconds for `0x4301`, then join the Wi-Fi either way. The Bluetooth link stays open and a later `0x4301` is still used.

The whole exchange up to step 6 has 30 seconds.

**Cars that list `0x4301` but not `0x5703`.** What a car lists is not all it does. A BYD Sealion 7 answers `0x5702` with `0x5703` although it lists neither (seen six times out of six). It sends `0x4301` in some connections, but not in all. An XPeng G6 with the same kind of list does not answer `0x5702`. Such cars get `0x5702` once, `0x4E0D` and `0x4300` in a row, and whichever of `0x5703` and a `0x4301` with Wi-Fi details comes first is used. That `0x4300` makes an XPeng send `0x4301` is **Assumed**.

**Here the car authenticates itself, not the phone.** That is why no Apple certificate or chip is needed in the phone. The app asks for the certificate because cars expect it, but it does not check it, so this step proves nothing about the car.

Status: **Tested** for the basic exchange. `0x4E0C` and starting without detection are **Car-specific**.

## 3. Joining the car's Wi-Fi

| SSID | How the phone joins |
|---|---|
| Starts with `DIRECT-xy` | Wi-Fi Direct, which needs no prompt. If that fails, as a normal access point |
| Anything else | Android's network request, for which Android asks the user to confirm |

If the normal join fails, the app tries once more, treating the network as hidden and ignoring the BSSID.

All later sockets are bound to this network, so the phone keeps its mobile data connection. The car is assumed to be the Wi-Fi Direct group owner, or otherwise the DHCP server or gateway.

## 4. Finding the AirPlay service

If the car sent `0x4301` with an address, that is used first. Otherwise the app looks for the service in three ways.

**mDNS.** It asks for `_airplay._tcp`, `_carplay-ctrl._tcp` and the list of all services, both directly to the gateway and by multicast to `224.0.0.251:5353`.

**An invitation from the car** (**Car-specific**). The phone advertises `_carplay-ctrl._tcp` with these TXT values and listens on a random TCP port:

| Key | Value |
|---|---|
| `id` | The phone's real Bluetooth address, so the car can match it to the Bluetooth link |
| `srcvers` | `366.0` |
| `flags` | `0x4` |
| `model` | `iPhone14,2` |

The car then connects and sends `GET /ctrl-int/1/connect`. The phone answers `200 OK` and looks for the AirPlay service again. Android hides the real Bluetooth address from apps, so it is read through Shizuku or entered in Settings. Without it a random address is used, which the car may ignore.

Some receivers advertise `_carplay-ctrl._tcp` themselves. That service is not the one for sessions: it answered `/info` with `200` and no body. The app ignores it when it looks for an address, and goes on to the next address if `/info` is empty or unreadable.

**Guessing.** If nothing answers, common ports on the gateway are scanned once.

Addresses are tried in this order for up to 25 seconds: `0x4301`, mDNS, open ports from the scan, then ports 7000, 5000 and 7001 on the gateway. This search uses only IPv4 addresses.

## 5. The control connection

The control connection is TCP and carries RTSP/1.0 messages, one request at a time:

```
SETUP rtsp://192.168.5.1:7000/1234567 RTSP/1.0
CSeq: 7
User-Agent: OpenCarPlaySender/0.2
Content-Type: application/x-apple-binary-plist
Content-Length: 312
```

Bodies are Apple **binary property lists**, except during pairing. A normal request may take 10 seconds.

### `GET /info`

It is sent twice: before pairing, when the answer cannot be trusted and serves only to identify the car, and again once encrypted. The app reads:

| Key | Use |
|---|---|
| `name`, `deviceID`, `model`, `sourceVersion` | Identity. Pairings are stored under `deviceID`, or `name` if it is missing |
| `displays` | The entry with `type` 110, or the first: `uuid`, `widthPixels`, `heightPixels`, `widthPhysical`, `heightPhysical`, `maxFPS` |
| `hidDevices` | Input devices, each with a `uuid` and a `hidDescriptor` |
| `audioFormats` | Per stream: `type`, `audioType`, `audioOutputFormats`, `audioInputFormats` |
| `modes` | Who owns the screen and sound at first. Only logged |
| `keepAliveSendStatsAsBody` | Chooses the keep-alive form in [section 14](#14-keeping-the-session-alive-and-ending-it) |

Some receivers answer the first `/info` with 455 (seen with AirPlay 320.17.6 and 450.14.1). On 401, 403, 455 or 470 the app pairs without it and stores the pairing under the car's Bluetooth address, or its network address without Bluetooth. If pairing gets 455 too, it tries again for up to 25 seconds. Status: pairing first is confirmed with an Ottocast CPA-300 adapter (AirPlay 320.17.6), which paired and encrypted without `/info`.

That adapter answers 455 to the encrypted `/info` too. The app then goes on to the session SETUP and asks again afterwards, as it does for a Mini. It then answers in full, sets up the screen stream and takes the video, for up to 84 seconds so far: **confirmed** with that adapter. But its screen stays black, and it takes the screen back and asks for CarPlay every three seconds. The cause is not known yet.

Some cars leave out `displays` (**Car-specific**). The app then asks again with a `qualifier` list naming the keys it wants, then with the headers of an older AirPlay client, and again after the session SETUP. If the display is still missing it assumes 800×480 at 60 fps.

## 6. Pairing

Pairing is the HomeKit Accessory Protocol (HAP) scheme. Bodies are TLV8: one byte tag, one byte length, value. Values over 255 bytes are split into consecutive items with the same tag.

| Tag | Meaning | Tag | Meaning |
|---|---|---|---|
| `0x00` | Method | `0x05` | Encrypted data |
| `0x01` | Identifier | `0x06` | State (step number) |
| `0x02` | Salt | `0x07` | Error |
| `0x03` | Public key | `0x0A` | Signature |
| `0x04` | Proof | `0x13` | Flags |

### Pair-Setup: once per car

`POST /pair-setup`, three round trips. Both sides exchange long-term Ed25519 keys, protected by SRP-6a with the 3072-bit group, SHA-512, user name `Pair-Setup` and a setup code.

| Step | Sender | Contents |
|---|---|---|
| M1 | Phone | State 1, method |
| M2 | Car | State 2, salt, SRP public key |
| M3 | Phone | State 3, SRP public key, proof |
| M4 | Car | State 4, proof |
| M5 | Phone | State 5, encrypted: identifier, long-term key, signature |
| M6 | Car | State 6, encrypted: identifier, long-term key, signature |

M5 and M6 use the nonces `PS-Msg05` and `PS-Msg06`. Keys are derived from the SRP session key:

| Key | HKDF salt | HKDF info |
|---|---|---|
| Encryption | `Pair-Setup-Encrypt-Salt` | `Pair-Setup-Encrypt-Info` |
| Phone's signature | `Pair-Setup-Controller-Sign-Salt` | `Pair-Setup-Controller-Sign-Info` |
| Car's signature | `Pair-Setup-Accessory-Sign-Salt` | `Pair-Setup-Accessory-Sign-Info` |

Each side signs its derived signature key, its identifier and its public key, joined together.

CarPlay receivers all use the same setup code, `3939`. Pair-Setup therefore does not prove which car this is: the app trusts the key it sees first and refuses a different one later. If `0x4301` supplied a key, the car must have exactly that one.

### Pair-Verify: every connection

`POST /pair-verify`, two round trips. Each side creates a temporary X25519 key and proves that it holds its long-term key.

| Step | Sender | Contents |
|---|---|---|
| M1 | Phone | State 1, temporary public key |
| M2 | Car | State 2, temporary public key, encrypted: identifier, signature |
| M3 | Phone | State 3, encrypted: identifier, signature |
| M4 | Car | State 4 |

The nonces are `PV-Msg02` and `PV-Msg03`, and the key is derived with `Pair-Verify-Encrypt-Salt` and `Pair-Verify-Encrypt-Info`. Each side signs its own temporary key, its identifier and the other side's temporary key, in that order.

If a known car answers with an error, it has forgotten the phone. The app pairs again and checks that the car still has the same key.

### Headers

Pairing requests carry `X-Apple-HKP`, `X-Apple-Client-Name`, `X-Apple-Device-ID`, and for Pair-Verify also `X-Apple-PD: 1`. Receivers disagree about which `X-Apple-HKP` value they accept (**Car-specific**), so on a 400, 403 or 470 answer the app tries the next variant of M1:

1. HKP 2, method 0
2. HKP 3, method 0
3. HKP 2, method 1
4. HKP 4, method 0, flags `10 00 00 00`

The value that worked is used for the rest of the pairing. For a car it already knows, the app tries Pair-Verify with HKP 2 and then 3. What the values mean to the receiver is **Assumed**.

## 7. Encryption

Everything after Pair-Verify uses ChaCha20-Poly1305 with 32-byte keys. They come from the X25519 shared secret through HKDF-SHA512:

| Used for | Salt | Info |
|---|---|---|
| Control, phone → car | `Control-Salt` | `Control-Write-Encryption-Key` |
| Control, car → phone | `Control-Salt` | `Control-Read-Encryption-Key` |
| Events, car → phone | `Events-Salt` | `Events-Write-Encryption-Key` |
| Events, phone → car | `Events-Salt` | `Events-Read-Encryption-Key` |
| Any stream, phone → car | `DataStream-Salt` + id | `DataStream-Output-Encryption-Key` |
| Any stream, car → phone | `DataStream-Salt` + id | `DataStream-Input-Encryption-Key` |

`id` is the stream's `streamConnectionID` as unsigned decimal text. It is the only thing that makes stream keys differ, and packet counters restart at zero, so **every stream needs a new random id**. Reusing one would reuse a key and nonce.

Nonces are 12 bytes: four zero bytes, then an 8-byte little-endian counter, or 8 ASCII characters during pairing.

**Framing on TCP.** The control connection, the event connection and the iAP2 stream are cut into blocks of up to 1024 bytes of plaintext:

```
plaintext length (u16, little-endian) | ciphertext | tag (16 bytes)
```

The length field is authenticated too. Each direction has its own counter, one step per block. Video and audio have their own formats, described below.

## 8. Session setup

Requests use a random session path such as `/1234567`. Status: **Tested**.

1. **Clock.** The phone opens a UDP port and answers clock requests on it, see below.
2. **`SETUP` session.** The body describes the phone: `deviceID`, `macAddress`, `name`, `model`, `osName`, `osVersion`, `sourceVersion` (`980.67.2`), `sessionUUID`, `timingPort` and `features` (`viewAreas`). The answer holds `eventPort` and sometimes `keepAlivePort`.
3. **Event connection.** The phone connects to `eventPort`. The car sends its commands here, and each is answered with an empty `200 OK`, except `changeModes`, see [section 11](#11-commands-and-ownership).
4. **`RECORD`**, without a body.
5. **`SETUP` screen**, with one stream: `type` 110, `streamConnectionID` and the display's `uuid`. The answer holds the stream's `dataPort`.
6. **Video connection.** The phone connects to `dataPort` over TCP.
7. **`modesChanged`**, claiming the screen for the phone and leaving the sound with the car.
8. **`SETUP` iAP2**, type 130, see [section 13](#13-iap2-after-the-wi-fi-handover).
9. Audio streams follow when there is something to play.

Each SETUP answer lists only the accepted streams. A missing entry means the car refused that stream, even though the status is 200.

### Clock

The car asks for the phone's time so that it can follow the timestamps in the streams. Packets are 32 bytes and big-endian:

| Offset | Size | Request | Answer |
|---|---|---|---|
| 0 | 1 | | `0x80` |
| 1 | 1 | `210` | `211` |
| 2 | 2 | | `7` |
| 4 | 4 | | `0` |
| 8 | 8 | | Copy of the request's bytes 24 to 31 |
| 16 | 8 | | Time the request arrived |
| 24 | 8 | Time it was sent | Time the answer was sent |

Times are NTP format: seconds since 1900 in the upper 32 bits, the fraction in the lower 32. Requests from any address other than the car's are ignored.

## 9. Video

Video is H.264 over one TCP connection. Each packet starts with a 128-byte little-endian header:

| Offset | Size | Field |
|---|---|---|
| 0 | 4 | Body size, including the 16-byte tag if encrypted |
| 4 | 2 | Type |
| 6 | 2 | Flags, always 0 here |
| 8 | 8 | NTP timestamp |
| 16 | 112 | Zero |

| Type | Body | Encrypted |
|---|---|---|
| 0 | One frame. NAL units with 4-byte big-endian lengths, not start codes | Yes |
| 1 | Codec configuration, an `avcC` record with the SPS and PPS | No |
| 2 | Empty keep-alive | No |
| 5 | Keep-alive with statistics as a binary plist | No |

The whole header is authenticated along with an encrypted frame. The counter moves only for type 0 packets; counting the others would break decryption.

The type 1 packet comes first and is sent again if the encoder's configuration changes. When the network falls behind, the app drops whole frames until the next keyframe, because a decoder cannot use a stream with gaps. The car can ask for a keyframe with `forceKeyFrame`.

**Encoder settings.** The display's own size, or smaller if the phone's encoder cannot manage it; at most 60 fps; 2 to 16 Mbit/s depending on size; no B-frames; a keyframe at least every 10 seconds. If the picture stands still for 200 ms, the last frame is sent again.

Status: **Tested**. Types 2 and 5 are **Car-specific**.

## 10. Audio

Each kind of sound has its own stream, opened with SETUP when it starts and closed with TEARDOWN when it ends. The data goes over UDP.

| Type | `audioType` | Carries | `audioLatencyMs` |
|---|---|---|---|
| 102 | `media` | Music and other media | 250 |
| 101 | `default` | Navigation prompts, notifications | 120 |
| 100 | `speechRecognition` | Assistant, with the car's microphone | 240 |
| 100 | `telephony` | Internet calls, with the car's microphone | 240 |

If the car offers no suitable 101 or 102 stream, type 100 is used for prompts or media instead. Normal mobile calls use type 100 `telephony` too if the user turns that on. Otherwise, and whenever they are on a headset or the car's Bluetooth, they stay where they are. Emergency calls are never touched.

### Opening a stream

The SETUP entry holds `type`, `audioType`, `audioFormat`, `streamConnectionID` and `audioLatencyMs`. Media adds `spf`, the samples per packet. A stream with a microphone adds `input: true` and `dataPort`, the phone's UDP port for the microphone. The answer holds the car's `dataPort` and optionally `controlPort`.

`audioFormat` must be **exactly one bit** from the masks the car listed in `/info`:

| Bit | Format | Samples per packet |
|---|---|---|
| `0x800000` | AAC-LC, 48 kHz stereo | 1024 |
| `0x400000` | AAC-LC, 44.1 kHz stereo | 1024 |
| `0x40000000` | Opus, 48 kHz mono | 960 |
| `0x20000000` | Opus, 24 kHz mono | 480 |
| `0x10000000` | Opus, 16 kHz mono | 320 |
| `0x8000` / `0x4000` | PCM, 48 kHz stereo / mono | 240 / 480 |
| `0x800` / `0x400` | PCM, 44.1 kHz stereo / mono | 220 / 441 |
| `0x200` / `0x100` | PCM, 32 kHz stereo / mono | 320 / 320 |
| `0x80` / `0x40` | PCM, 24 kHz stereo / mono | 240 / 480 |
| `0x20` / `0x10` | PCM, 16 kHz stereo / mono | 320 / 320 |
| `0x8` / `0x4` | PCM, 8 kHz stereo / mono | 160 / 160 |

The app prefers AAC-LC for media and Opus for voice, and uses PCM if nothing better is offered. AAC frames have no ADTS header. PCM is 16-bit **big-endian**.

### One main channel

Music (type 102) and speech (type 100) share the car's main sound. A Mini (EntryEVO) answered `400` to five of five SETUPs for speech while music was open. So the app closes the music first, waits for the answer, opens speech, and opens the music again afterwards. Type 101 is separate and stays as it is. If the car still refuses, the app goes on to the next format the car listed, and then tries again with `vocoderInfo` if the car lists that in `extendedFeatures`. Status: **Unit-tested**, and how another phone-side project treats BMW units.

### Packet format

Both directions use the same layout, with one audio frame per packet:

| Part | Size | Contents |
|---|---|---|
| RTP header | 12 | `0x80`, payload type, sequence (u16), timestamp (u32), SSRC (u32), big-endian |
| Ciphertext | n | The audio frame |
| Tag | 16 | |
| Counter | 8 | Little-endian, starts at 0. It is also the nonce |

For music, only bytes 4 to 11 of the header, the timestamp and SSRC, are authenticated. Speech (types 100 and 101) is signed with the **whole header** for receivers below AirPlay 500, and from then on as the car's microphone signs: a Mini (280) and a BYD (450) sign their microphone so, and the Mini played no speech that was signed like music. Signed with the whole header, calls on type 100 were heard in the Mini, in both directions. Type 101 stayed silent there either way. The timestamp counts samples at the format's own rate. The app uses the stream type as payload type, which is **Assumed** to be right for real cars.

**Announcements that are accepted but not heard.** A Mini answers the SETUP of type 101 with 200 and a `dataPort`, but without the `controlPort` it gives for music. It lists the stream with a `sampleTime` in its answers to `/feedback`, yet nothing was heard. Type 100 gets no `controlPort` either, but works for calls. For receivers below AirPlay 500 the app therefore mixes announcements and the assistant's answers into the music stream. Status: **Unit-tested**. In a Mini the assistant's answer went out this way; navigation is not confirmed yet.

If the car gave a `controlPort`, the app also sends it a 20-byte timing packet once a second: `80 D4` (`90 D4` the first time), sequence, RTP time, NTP time, next RTP time. Whether any car needs this is unknown.

### Microphone

The car sends microphone packets to the port the phone named. The app uses one port for both directions, like an iPhone, so a car that answers where the sound comes from is heard too. Packets are recognised by the car's address and by decrypting correctly, not by their source port. Some receivers start recording only after the first packet from the phone, so the app starts sending a very quiet signal at once. Speech asks for Opus at 24 kHz first, as an iPhone does for Siri.

If no packet can be read within a second, the assistant gets the phone's own microphone instead.

A Mini (EntryEVO) sends 50 packets a second as soon as the stream opens, from its own `dataPort` and with a timestamp and SSRC of 0 in the first one. They are encrypted with the usual input key and nonce, but the signed part (the AAD) is the **whole 12-byte header**, not just the timestamp and SSRC. **Confirmed in a Mini F60** with beta.7: every one of more than 2,000 packets opened. `MicrophoneOpener` finds this by itself on the first packet. For other cars it also tries other keys, signed parts and nonces, and recognises Opus that is not encrypted. If none fits, the log describes the packets.

Status: **Tested** for AAC-LC media, Opus prompts and the assistant with microphone. Internet calls are implemented, but the repository has no record of a test. [car-audio-research.md](car-audio-research.md) has the detailed notes and sources.

## 11. Commands and ownership

Commands are `POST /command` with a plist `{type, params}`. The phone sends them on the control connection, the car on the event connection.

| From the car | Meaning |
|---|---|
| `hidSendReport` | Input. Holds the device's `uuid` and a `hidReport` |
| `forceKeyFrame` | Send a keyframe now |
| `setNightMode` | `nightMode` is true or false. What `/info` says as `nightMode` counts until then; a Mini said it only there. Changes between the light and dark look, unless the user chose one |
| `requestSiri` | Voice button: `siriAction` 1 touched, 2 held, 3 released. The app starts the assistant on 2. A Mini sends only 1 and 3 for a short press, which starts the car's own voice control |
| `changeModes` | The car wants the screen or sound, or gives it back |
| `setLimitedUI` | The car asks for a simpler display while driving. Only logged |
| `requestUI` | One of the car's own buttons: show the app for `url`, such as `mobilephone:` or `maps:`. Needs Shizuku |
| `iAPSendMessage` | iAP2 data, see [section 13](#13-iap2-after-the-wi-fi-handover) |

| From the phone | Meaning |
|---|---|
| `modesChanged` | Who owns the screen and sound now, and whether there is speech or a call |
| `iAPSendMessage` | iAP2 data |
| `duckAudio` / `unduckAudio` | Lower or restore the car's own sound: `durationMs`, `volume` in dB. Implemented, but not used: the app lowers the music itself while navigation speaks, by 12 dB, before it sends it |
| `requestUI` | No `params`. Asks the car to show its own screen; CarPlay and its sound go on. The app's button for it shows `oemIconLabel` and `oemIcon` from `/info`. When the user returns, the car sends `requestUI` or `changeModes`. **Not tested in a car** |

### Ownership

Screen and sound each belong to the phone or the car at any moment. The car asks with `changeModes`. The phone answers that request with `status` 0 and, in `params`, who owns what now, and then sends `modesChanged` with the same content. Every other command from the car gets an empty answer. The app answered `changeModes` with nothing until beta.14, which a Mini accepts; the answer with content comes from [another open-source sender](https://github.com/wangxso/mcarplay/pull/234). Status: **Unit-tested**.

On `requestUI` the app also sends the video configuration and a keyframe again, in case the car closed its decoder. That did not help the Ottocast CPA-300, whose screen stayed black.

An iPhone is [said](https://github.com/wangxso/mcarplay/pull/234) to go further: when the car takes the screen, it closes the video connection and sends `TEARDOWN` for stream type 110 only, and sets up a new stream with a new `streamConnectionID` once it has the screen again. The app does the same, but only for that adapter (`manufacturer` Samuncle, `model` Angle). The adapter accepts each new stream, but still took the screen back within a second. A BYD Sealion 7 (`model` MTCA05) gets the same treatment: after it had taken or borrowed the screen, its owner tapped CarPlay in vain and had to reconnect. Status there: **Unit-tested**.

If `requestUI` without `url` comes while the phone already has the screen, the car evidently does not show it. The app then sends `modesChanged` twice, giving the screen away and taking it back, and on a second request within a minute starts the video on a new stream. Status: **Unit-tested**.

| Field | Values |
|---|---|
| `resourceID` | 1 screen, 2 main audio |
| `entity`, `permanentEntity` | 1 phone, 2 car. Who has it now, and who gets it back after a loan |
| `transferType` | 1 take, 2 give back, 3 borrow, 4 return |
| `appStateID` | 1 speech, 2 phone call, 3 turn-by-turn navigation (always "nobody"). Its `entity` is 0 for nobody, 1 for the phone. Until beta.14 the app wrongly said 2, the car, for a call and speech that were not going on |
| `speechMode` | -1 none, 1 speaking, 2 listening |

If the car takes or borrows the sound, for example for its radio, the app closes the media stream until the car returns it.

## 12. Touch, knob and buttons

Each entry in `hidDevices` has a standard USB HID report descriptor, and `hidSendReport` delivers reports in that format. The app reads the descriptor instead of assuming a layout, so touchscreens, knobs and steering-wheel buttons all work the same way.

| HID usage | Becomes |
|---|---|
| Digitizer: tip switch or touch, contact id, X, Y | Multi-touch, scaled to the display |
| Generic desktop: wheel | Knob rotation |
| Generic desktop: hat switch, or signed X and Y without touch | Up, down, left, right |
| Button 1, consumer: menu pick | Select |
| Consumer: AC home, AC back | Home, back |
| Consumer: play, pause, play/pause, next, previous | Media buttons |
| Consumer: voice command | Assistant |
| Telephony: hook switch, drop | Answer, hang up |

Reports say what is held, not what changed, and repeat it. A button counts as pressed only when it changes from released to held. Descriptors come from the car, so oversized or broken ones are rejected.

Status: **Tested** with touch. The descriptor variants are **Unit-tested**.

## 13. iAP2 after the Wi-Fi handover

Some cars want a second iAP2 link over Wi-Fi and drop the session without it. The link layer, identification and authentication are the same as over Bluetooth. Afterwards the phone sends `0x4E0C`, `0x4E09` and `0x4E0A` if the car listed them, and answers the car's subscription to song information.

**Song information.** A car subscribes with `0x5000`, here or over Bluetooth, and shows a placeholder such as "NowPlaying" until it gets `0x5001`. The phone answers at once, again when something changes, and every second with the position alone. It sends only what the car asked for:

| Group | Parameter | Value |
|---|---|---|
| 0, song | 0 | Identifier (u64) |
| | 1, 6, 12 | Title, album, artist (text) |
| | 4 | Length in ms (u32) |
| 1, player | 0 | 0 stopped, 1 playing, 2 paused (u8) |
| | 1 | Position in ms (u32) |
| | 7 | Name of the app (text) |

Covers, which take a file transfer session, are not sent. Status: **Unit-tested**; the numbers agree in three open-source receivers.

There are two ways to carry the link, and the app is ready for both:

- **Stream type 130.** A SETUP entry with `type` 130, a `streamConnectionID` and `clientTypeUUID` `E9459FD0-BCAD-4C45-820F-1E72447EF2F2`. The phone connects to the returned `dataPort` over TCP, using the block framing from [section 7](#7-encryption). Receivers that do not want it refuse, and the session goes on.
- **`iAPSendMessage` commands**, on older receivers. The data is in `params.data`, sent over the control connection one way and the event connection the other.

Status: **Unit-tested** and **Car-specific**. DiPlay does not use either with this app.

## 14. Keeping the session alive and ending it

While streaming, the phone sends:

| What | How often | Why |
|---|---|---|
| `POST /feedback`, empty | Every second | Keeps the session alive and detects a dead connection |
| Video packet type 5 or 2 | Every second | Some cars drop the session after about 10 seconds without it. Type 5 if `/info` has `keepAliveSendStatsAsBody` |
| 4 zero bytes over UDP | Every 5 seconds | Only if the session SETUP returned a `keepAlivePort` |

The feedback answer may take 20 seconds, to ride out short Wi-Fi problems.

The car ends a session by closing the event or video connection. The phone ends it with `TEARDOWN` on the session path, waiting at most a second. `TEARDOWN` with a `streams` list closes only the streams of those types.

After a failure, Bluetooth sessions are retried after 2 seconds. A car that presents a different key than before is not retried, because that needs the user's decision.

## 15. BMW and Mini differences

These are the places where BMW and Mini head units (NBT Evo, EntryNav2, EntryEVO) are known or expected to differ. Most are also unit-tested.

**Seen in a real car.** With beta.20, a Mini F60 with an EntryEVO unit (AirPlay 280.33.8, 1180x480 screen) connected over Bluetooth and Wi-Fi, verified an existing pairing, showed the launcher and accepted the music stream. In that log:

- The car never sent `0x4301` or a `_carplay-ctrl._tcp` invitation. The app found it through mDNS.
- `/info` listed the display and input devices only after the session SETUP.
- The car refused iAP2 on stream type 130 and used `iAPSendMessage` instead. It closed the Bluetooth link once that worked.
- It named no `keepAlivePort`.
- The first connection was closed by the car after about 12 seconds on a slow Wi-Fi start. The automatic retry worked.
- A later session ran for 69 minutes until the car ended it, with no dropped video frames and about 50 accepted prompt streams.
- **It accepts CarPlay only together with a Bluetooth link.** After its Bluetooth link had closed, the car answered `/info`, pairing and the session SETUP, but then hung up, 17 times in a row. With a new link it connected within seconds. So when the link closes before CarPlay runs and the car connects again, the app drops everything and starts over with the new link.
- It can open a different iAP2 link first, for media. That one names itself "BMW Group Infotainment System" and lists neither `0x5702` nor `0x5703`. The car closed it after four seconds and then opened the CarPlay link.
- Before it ends a session, it takes the screen with `changeModes` and stops its iAP2 updates.

The car's microphone packets can be read (beta.7), but an assistant understanding them and going back to the car's own screen are not confirmed yet.

| Behaviour | What the app does |
|---|---|
| Looks for both the CarPlay and Wireless iAP services before offering CarPlay | Publishes both, all the time |
| Connects briefly over Bluetooth, then again | Waits for the second connection right away |
| Starts with SYN, or repeats it later | Accepts both, and answers each SYN with SYN+ACK |
| May never send `0x4301` | Joins the Wi-Fi and searches for the service |
| Waits for `_carplay-ctrl._tcp` before offering AirPlay | Advertises it with the real Bluetooth address |
| Uses a `DIRECT-` name for a normal access point | Falls back to a normal join |
| Answers 403 without the right `X-Apple-HKP` | Tries several values |
| Leaves `displays` out of `/info` | Asks in other ways, then assumes 800×480 |
| Needs iAP2 over Wi-Fi | Offers type 130 and `iAPSendMessage` |
| Drops the session after about 10 seconds | Sends the keep-alives above |

If you try the app in one of these cars, a log from **Settings → Diagnostics → Report a problem** is the best way to improve this table.

## 16. Not implemented or unknown

- **Wired CarPlay** over USB.
- **Older authentication** (MFi-SAP), used by some older receivers.
- **A second screen**, such as the instrument cluster (stream type 111).
- **AAC-ELD** audio. A car offering only that for voice gets no voice stream.
- **Buffered audio** (stream type 103) and **audio retransmission**.
- **H.265** video.
- **Turn-by-turn state**, which cars can show in their instruments.
- **IPv6** addresses from `0x4301` or mDNS are skipped.
- Whether real cars need timing packets on the audio `controlPort`, and which RTP payload type and SSRC they expect.
- Whether any car needs the screen stream to be set up anew after it took the screen. Other projects report that for a VW Passat and a Mercedes.

## 17. Where to find it in the code

Paths are under `core-protocol/src/main/kotlin/dev/carplaysender/protocol/` unless another module is named.

| Topic | Files |
|---|---|
| Bluetooth services and dialling | `android-transport`: `BluetoothBootstrapLink.kt` |
| iAP2 link, messages, handover | `iap2/Iap2DeviceLink.kt`, `Iap2LinkPacket.kt`, `Iap2ControlSession.kt`, `Iap2Bootstrap.kt`, `Iap2Constants.kt` |
| iAP2 over Wi-Fi | `iap2/Iap2Tunnel.kt`, `session/Iap2CommandTransport.kt` |
| Wi-Fi join and discovery | `android-transport`: `CarNetwork.kt`, `CarPlayCtrlAdvertiser.kt`; `net/MdnsProbe.kt` |
| Choosing an address, retries | `app`: `SenderController.kt` |
| RTSP and binary plists | `rtsp/RtspMessage.kt`, `session/RtspClient.kt`, `bplist/` |
| Pairing and encryption | `crypto/` |
| Session, commands, keep-alive | `session/CarPlaySession.kt`, `EventChannel.kt`, `MediaClock.kt`, `ReceiverInfo.kt` |
| Video | `session/VideoStream.kt`, `rtsp/CarPlayVideoHeader.kt`; `android-transport`: `ScreenEncoder.kt` |
| Audio | `session/AudioModels.kt`, `AudioPacketCodec.kt`, `AudioStream.kt`; `app`: `CarAudioController.kt` |
| Input | `hid/HidReportParser.kt`; `display-common`: `HidTouchTranslator.kt`, `HidKeyTranslator.kt` |
| A receiver to test against | `core-protocol/src/test`: `MockReceiver.kt` |
