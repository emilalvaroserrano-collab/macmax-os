# Wire captures

Real `BidiGenerateContent` frames from `models/gemini-live-1`, captured 2026-12-20 with a raw
WebSocket client (key sent only as the `x-goog-api-key` header, never in the frames). One
exchange: setup, a silent `realtimeInput` audio frame, a text turn asking for the weather, the
model's `toolCall`, our `toolResponse`, then the spoken answer.

| File | What |
|---|---|
| `setup.json` | Client setup (MINIMAL thinking, `BLOCKING` tool, compression, resumption, transcriptions) |
| `setupComplete.json` | Server handshake reply |
| `realtimeInput.json` | 100 ms of 16 kHz PCM16 silence |
| `clientContent.json` | Text turn |
| `toolCall.json` / `toolResponse.json` | One function-call round trip (ids match) |
| `serverContent.json` | Model audio turn (24 kHz PCM) |
| `serverContent-transcript.json` | Output transcription fragment |
| `serverContent-turnComplete.json` | Turn end + `usageMetadata` |

Long base64 audio payloads are replaced with `<base64, N chars>`; everything else is verbatim.
Not seen in this short session: `goAway`, `sessionResumptionUpdate`, `toolCallCancellation`.
`WireCodecTest.capturedFramesParse` parses these files.
