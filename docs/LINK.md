# Lapse link for Unbound, version 1

Lapse on the phone answers; Unbound on the tablet asks. Since Lapse 1.5.0 there is a third road,
through his Google Drive (see the end), and sessions carry the time of each picture (`frameAt`). The code is in `app/src/main/java/com/pierre/lapse/remote/`, and
`app/src/test/java/com/pierre/lapse/remote/PretendTablet.kt` is a small tablet that follows this
file, which may help when building Unbound's side.

Nothing happens until **Connect to Unbound** or **Find each other through Google Drive** is turned on
in Lapse's Settings. With both off, Lapse opens no connection and asks for no permission. With only
the second one on, Lapse listens on Wi-Fi and never uses Bluetooth.

## Roads

| | Bluetooth | Wi-Fi |
|---|---|---|
| What | Secure RFCOMM, bonded devices only | TCP on the local network |
| Name | Service `Lapse link`, UUID `6f1c2b7e-3a54-4d0b-9c1e-5a7d2f80b9a1` | NSD type `_lapse-link._tcp` |
| Pairing | Yes, once, with Pierre's Allow on the phone | Never |
| Encryption | Bluetooth's own (the devices are paired) | AES-256-GCM with the tablet's key |
| Videos | No: `video` gets `refused` `wifi-only` | Yes |

Both can be up at once. Lapse answers on the road a message came in on, and sends its own
`status` and `finished` on every road the tablet is connected on.

## Framing

Every message is a 4-byte big-endian length, then that many bytes. At most 1 MiB (1,048,576 bytes).
A longer length ends the connection.

- Bluetooth: the bytes are the JSON object in UTF-8.
- Wi-Fi: the bytes are a 12-byte random nonce, then the AES-256-GCM encrypted JSON, then the
  16-byte tag. The additional data is the message's running number as an **8-byte big-endian**
  number, counted from 0 for each direction separately. So the tablet's first Wi-Fi message is
  number 0, and Lapse's first answer is also number 0.
- A Wi-Fi message that does not decrypt, including a repeated or reordered one, ends the
  connection.

## Pairing and finding the phone

1. Pair the phone and tablet once in Android's Bluetooth settings.
2. The tablet connects over Bluetooth and sends `hello`. Lapse asks "Let *tablet* control Lapse?".
   On Allow it makes a random 32-byte key and sends it once in `welcome`. On Don't allow, or no
   answer within 60 seconds, or Lapse not on screen, it closes the connection without an answer.
3. Over Wi-Fi Lapse announces one service per allowed tablet, named `Lapse <id>`, with TXT record
   `id`: the first 8 hex characters of the SHA-256 of that tablet's key. The tablet looks for its
   own `id`.
4. On a Wi-Fi connection, the tablet must send its first encrypted message within 15 seconds.
   Lapse finds out which tablet it is by which key opens that message. A key alone never pairs a
   new tablet.
5. Before Pierre allows a tablet, anything but `hello` ends the Bluetooth connection with no answer.

## From the tablet

| Type | Fields | Answer |
|---|---|---|
| `hello` | `version` 1, `app` "Unbound", `device`; optional `rekey` true | `welcome` |
| `status` | none | `status` |
| `start` | `noteId`, `noteTitle`, optional `minutes` (1 to 600) | `status`, or `refused` |
| `pause` | none | `status` |
| `resume` | none | `status`, or `refused` `not-ready` if Lapse is not on screen |
| `stop` | none | `status`. Always saves, never throws away |
| `sessions` | `noteId` | `sessions` |
| `video` | `sessionId`, `from` (bytes) | `chunk` messages, or `refused` |

Unknown types, unknown fields and messages that are not JSON are ignored.

```json
{"type":"hello","version":1,"app":"Unbound","device":"Galaxy Tab S11"}
{"type":"status"}
{"type":"start","noteId":"01k2abcdefghjkmnpqrstvwxyz","noteTitle":"Physics, chapter 4","minutes":45}
{"type":"pause"}
{"type":"resume"}
{"type":"stop"}
{"type":"sessions","noteId":"01k2abcdefghjkmnpqrstvwxyz"}
{"type":"video","sessionId":"3f2b8c1e-5d4a-4f8e-9b7c-1a2b3c4d5e6f","from":262144}
```

## From the phone

```json
{"type":"welcome","version":1,"device":"Pierre's phone","key":"q83vEjRWeJq83vEjRWeJq83vEjRWeJq83vEjRWeJq80="}
{"type":"welcome","version":1,"device":"Pierre's phone"}
{"type":"status","state":"recording","elapsedMs":754000,"targetMs":2700000,"sessionId":"3f2b8c1e-5d4a-4f8e-9b7c-1a2b3c4d5e6f","noteId":"01k2abcdefghjkmnpqrstvwxyz"}
{"type":"status","state":"ready","elapsedMs":0,"targetMs":null,"sessionId":null,"noteId":null}
{"type":"finished","session":{"sessionId":"3f2b8c1e-5d4a-4f8e-9b7c-1a2b3c4d5e6f","noteId":"01k2abcdefghjkmnpqrstvwxyz","title":"Physics, chapter 4","startedAt":1767100000000,"focusedMs":2712000,"videoMs":18000,"bytes":24117248,"sha256":"9f2c0d6b5e8a4c3f1b7e2d9a0c6f4b8e1d3a5c7e9b2f4d6a8c0e2b4d6f8a0c2e","width":1080,"height":1440}}
{"type":"sessions","list":[{"sessionId":"3f2b8c1e-5d4a-4f8e-9b7c-1a2b3c4d5e6f","noteId":"01k2abcdefghjkmnpqrstvwxyz","title":"Physics, chapter 4","startedAt":1767100000000,"focusedMs":2712000,"videoMs":18000,"bytes":24117248,"sha256":"9f2c0d6b5e8a4c3f1b7e2d9a0c6f4b8e1d3a5c7e9b2f4d6a8c0e2b4d6f8a0c2e","width":1080,"height":1440}]}
{"type":"chunk","sessionId":"3f2b8c1e-5d4a-4f8e-9b7c-1a2b3c4d5e6f","from":262144,"last":false}
{"type":"refused","why":"not-ready","say":"Open Lapse on the phone and leave it on screen, then try again."}
```

- `welcome` has `key` (base64 of 32 bytes) only over Bluetooth, and only when the key is new:
  the first Allow, or an Allow after `hello` with `rekey` true (a tablet that lost its key).
- `status.state`: `closed` (Lapse is not on screen and nothing is running), `ready`, `recording`,
  `paused`, `saving`. `targetMs` is set for a goal session, otherwise null. `sessionId` and
  `noteId` are null when nothing runs.
- Lapse sends `status` by itself when the state changes, and every 10 seconds while recording.
- `finished` goes out only after the video is complete and its SHA-256 is measured. If no tablet
  is connected then, `sessions` lists it later.
- `sessions.list` has only sessions started from a tablet for that `noteId`, oldest first. A
  session without a video (camera off) has `videoMs` 0, `bytes` 0, `sha256` null, `width` and
  `height` 0.
- `frameAt` (since 1.5.0) in a session: for every picture of the video, in order, the milliseconds
  from `startedAt` to when it was taken, by the phone's clock, so breaks count. Unbound uses it to
  show the writing of the same moment. It is left out for sessions from before 1.5.0, and in
  `sessions` for all but the newest 100, so that a message stays under 1 MiB.
- `chunk`: right after this JSON comes a second framed message with the raw video bytes, at most
  256 KiB. `from` is where those bytes start. The last chunk has `last` true. Asking from the exact
  end gives one empty chunk with `last` true. To go on after a dropped connection, ask again from
  the byte where it stopped.

## Refusals

| `why` | When |
|---|---|
| `not-ready` | Lapse is not on screen, so Android does not let it start the camera |
| `busy` | A session is already running or saving |
| `no-camera` | The camera is on in Lapse but Lapse is not allowed to use it |
| `storage-full` | Less than 500 MB free on the phone |
| `not-found` | `start` without `noteId`, or a `video` that is not on the phone or starts past its end |
| `wifi-only` | `video` over Bluetooth |

`say` is always one plain sentence that Unbound can show Pierre as it is.

## What Lapse keeps

- `noteId` and `noteTitle` with each session it started, in `remote_sessions.json`, next to the
  sessions. `sessions.json` and the videos are never changed by the link, only read.
- Allowed tablets and their keys in the app's no-backup folder, so the keys stay out of cloud
  backups. Settings lists them, each with a Remove button. Removing ends its connections.

## Through Google Drive

Off until he turns on **Find each other through Google Drive** in Lapse and in Unbound, and signs in to
the same Google account in both. It replaces the Bluetooth pairing, and brings videos when the phone
and the tablet are on different networks. Start, pause and stop never go this way.

Both apps belong to the same Google Cloud project and ask only for `drive.appdata`, so they share one
hidden folder and see nothing else of his Drive. Unbound also keeps its sync there, under other names.
Lapse only ever touches names that start with `lapse/`. Every file is JSON except the videos.

| Name | Written by | What |
|---|---|---|
| `lapse/phone/<phone>` | Lapse | `version`, `app`, `device`, `allowed` and `denied`: lists of tablet IDs |
| `lapse/sessions/<phone>` | Lapse | `version`, `list`: its newest 60 sessions that belong to a note, as in `sessions` |
| `lapse/tablet/<id>` | Unbound | `version`, `app`, `phone`, `device`, `key` (base64 of 32 bytes), `asked` (ms) |
| `lapse/want/<session>` | Unbound | `version`, `tablet` (its ID), `asked` (ms) |
| `lapse/video/<session>` | Lapse | The video itself |

`<phone>` is a random ID that Lapse makes once. `<id>` is the same as the TXT record `id` on Wi-Fi: the
first 8 hex characters of the SHA-256 of the tablet's key.

1. The tablet lists `lapse/phone/`. He picks his phone. The tablet makes a random key and writes
   `lapse/tablet/<id>` for that phone.
2. Lapse, while it is on screen, reads it, **deletes it at once** so that the key does not stay in his
   Drive, and asks "Let *tablet* control Lapse?" as always. It then writes the ID to `allowed` or
   `denied`. A request that is older than 10 minutes, broken, or for another phone asks nobody.
3. From then on the tablet has a key, so Wi-Fi works as described above, without Bluetooth ever.
4. For a video, the tablet writes `lapse/want/<session>`. Lapse sends the video only then, only for an
   allowed tablet and only for a session that was started from a tablet, and deletes the request.
5. The tablet checks the size and the SHA-256, and deletes the video from his Drive. Lapse deletes what
   nobody fetched after 7 days.

Lapse looks every 6 seconds while it is on screen, and every 30 seconds while it records. It cannot
answer while it is closed. Turning the switch off deletes this phone's files from his Drive.
