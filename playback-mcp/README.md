# Plinket playback MCP

This service connects ChatGPT to the players you select. Plinket must be running,
signed in and connected. You need a build with **Settings → Assistants**.
A suspended phone or tablet may need you to reopen Plinket. The gateway cannot
wake an app or start one that was quit.

## Pair players

1. In a ChatGPT workspace with custom MCP support, add **Plinket** with the
   Streamable HTTP URL `https://plinketmcp.4z.nu/mcp`. Choose OAuth and dynamic
   client registration. Start the connection yourself.
2. On each player, open **Settings → Assistants → Pair player**. On the Plinket
   consent page at `https://plinketmcp.4z.nu`, enter the one-time codes separated
   by spaces. You can connect up to eight players at once. Codes expire in five
   minutes. If switching to the browser suspends Plinket, reopen it after
   confirming. Never put a code or your music server password in chat.
3. Check that the player shows **Connected** and its four-character identifier.
   Enable Plinket for your assistant if it is available in its plugin list.
4. Try “Find songs by Lumen Harbor on my iPad”, “Play the second one”, “Queue
   the album Tidal Lights next”, “What’s playing?” or “Pause the iPad”.
   Substitute an artist and album in your library.

Use **Disconnect** in Plinket to stop control on that player. Signing out also
disconnects it. To change the group, disconnect the integration in ChatGPT and
pair all desired players again. The authorization expires after 30 days.

## What crosses the network

Only paired players accept commands. Each opens an outbound WebSocket to
`wss://plinketmcp.4z.nu/player`. The gateway sees platform names, random IDs,
searches, commands, matching track, album and playlist metadata, current track
and up to ten upcoming tracks. Results go to the connected assistant. The
gateway keeps pending requests in memory, without a playback history or library
database. SQLite holds OAuth registrations, grants, device identifiers, platform
labels and token hashes. Protect the state volume. Expired grants cannot be used
and are pruned on new authorizations.

The app talks directly to its music server. Its address, login, signed stream
URLs, cover art and audio are excluded from tool responses. A device credential
is saved in Keychain on Apple or protected by Android Keystore before the
code is displayed. The same credential can resume a pending pairing within
its original five minutes. Commands require a connected, authorized player.
Disconnecting offline forgets the local credential immediately. The old
player may remain listed as offline until the grant expires or is revoked.

## Tool behavior

- `list_players` returns the platform, identifier suffix, full player ID and
  connection state. Every other tool requires an explicit player ID.
- `search_music` looks for songs and albums on the selected server and matches
  playlists by name. `play_music` accepts only matches from the latest search
  on that connection. Choose `play`, `next` or `append`. An empty queue starts
  playing in any of these modes.
- `now_playing` reads the native queue. `control_playback` supports pause,
  resume, next, previous, shuffle and repeat. `seek` takes absolute seconds.
- Playback state reflects the player's intent. A stream can still buffer or
  fail. Only one request per player runs at a time. Commands expire after 18
  seconds and are never replayed on reconnect. Check the current state after
  a timeout before deciding whether to repeat an action.

## Test and run

Use Python 3.13 and a separate environment. From this directory run

```sh
python3.13 -m venv ../build/mcp-venv
. ../build/mcp-venv/bin/activate
pip install --require-hashes -r requirements.txt
python -m unittest -v
PLINKET_ORIGIN=http://127.0.0.1:8765 PLINKET_DATABASE=:memory: python gateway.py
```

The tests use loopback, simulated players and an MCP SDK client. With Google
Chrome installed, run `pip install playwright` in the test environment and
`PLINKET_TEST_CHROME=1 python -m unittest -v` to exercise the mobile consent
form in Chrome. The tests intercept the callback without contacting ChatGPT.

For live hosting, build the Dockerfile with this directory as its context. Tag the image
`plinket-mcp:<commit>` on the Coolify host and substitute the commit for
`PLINKET_IMAGE_TAG` in the Compose template. Keep the existing named volume on
updates. Use one worker and one instance because player sockets and pending
authorizations are process-local. Route HTTPS and WebSocket upgrades to port
8765. Keep access logs disabled on the proxy for these paths.

The gateway pins the ChatGPT callback and requires PKCE S256. If ChatGPT shows
a callback-specific URL, set `PLINKET_CALLBACK` to that exact HTTPS URL.
Check [OpenAI's OAuth guide](https://developers.openai.com/plugins/build/auth/)
for callback selection. Verify both discovery documents, the unauthenticated
401 challenge at `/mcp`, and the player WebSocket after deployment.
