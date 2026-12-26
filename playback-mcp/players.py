"""One live socket per player. No queue of commands survives a disconnect."""

import asyncio
import json
import re
import secrets
import time
from dataclasses import dataclass, field

from mcp.server.auth.middleware.auth_context import get_access_token
from mcp.server.auth.provider import TokenError
from mcp.server.fastmcp.exceptions import ToolError
from starlette.websockets import WebSocket, WebSocketDisconnect

from authorization import digest

PAIR_SECONDS = 300
COMMAND_SECONDS = 18
MAX_PLAYERS = 512


@dataclass
class Pairing:
    key: bytes
    platform: str
    code: str | None = field(default_factory=lambda: secrets.token_hex(6).upper())
    ready: asyncio.Event = field(default_factory=asyncio.Event)
    deadline: float = field(default_factory=lambda: time.monotonic() + PAIR_SECONDS)
    expiry: asyncio.TimerHandle = field(init=False)


@dataclass
class Player:
    socket: WebSocket
    key: bytes
    platform: str
    pending: tuple | None = None
    connected: bool = False

    def stop(self):
        if self.pending and not self.pending[1].done():
            self.pending[1].set_exception(ConnectionError())


class Players:
    def __init__(self):
        self.live = {}
        self.pairings = {}

    def forget(self, pairing):
        if self.pairings.get(pairing.key) is pairing:
            self.pairings.pop(pairing.key)
            pairing.expiry.cancel()
            pairing.ready.set()

    def pending_pairing(self, player, pair):
        pending = self.pairings.get(player.key)
        if pending and pending.deadline <= time.monotonic():
            self.forget(pending)
            pending = None
        if pending:
            return pending if pending.platform == player.platform else None
        if not pair or len(self.pairings) >= MAX_PLAYERS:
            return None
        pending = Pairing(player.key, player.platform)
        self.pairings[player.key] = pending
        pending.expiry = asyncio.get_running_loop().call_later(PAIR_SECONDS, self.forget, pending)
        return pending

    def claim(self, codes):
        if not 1 <= len(codes) <= 8 or len(set(codes)) != len(codes):
            return None
        available = {p.code: p for p in self.pairings.values() if p.code and p.deadline > time.monotonic()}
        if any(c not in available for c in codes):
            return None
        selected = [available[c] for c in codes]
        for pairing in selected:
            pairing.code = None
        return selected

    def bind(self, owner, pairings):
        if any(self.pairings.get(p.key) is not p or p.deadline <= time.monotonic() for p in pairings):
            raise TokenError("invalid_grant")
        for pairing in pairings:
            self.db.execute("INSERT INTO devices VALUES(?,?,?,?)",
                            (pairing.key, secrets.token_hex(8), pairing.platform, owner))
        for pairing in pairings:
            self.forget(pairing)

    def owner(self, key):
        row = self.db.execute("""SELECT owner FROM devices JOIN grants ON grants.id=devices.owner
                                 WHERE key=? AND expires>?""", (key, time.time())).fetchone()
        return row[0] if row else None

    def disconnect_revoked(self):
        for player in list(self.live.values()):
            if player.connected and not self.owner(player.key):
                player.stop()
                asyncio.create_task(player.socket.close(4003))

    async def connect(self, socket):
        if "origin" in socket.headers or socket.query_params or len(self.live) >= MAX_PLAYERS:
            return await socket.close()
        await socket.accept()
        try:
            hello = await asyncio.wait_for(socket.receive_json(), 8)
            if (not isinstance(hello, dict) or hello.get("platform") not in ("Mac", "iPhone", "iPad", "Android")
                    or not isinstance(hello.get("token"), str)
                    or not re.fullmatch(r"[a-zA-Z0-9_-]{32,96}", hello["token"])):
                return await socket.close(1008)
            player = Player(socket, digest(hello["token"]), hello["platform"])
            await self.serve(player, hello.get("pair") is True)
        except (WebSocketDisconnect, OSError):
            return
        except (ValueError, KeyError, TimeoutError):
            await socket.close(1008)

    def disconnect(self, key):
        if key in self.pairings:
            self.forget(self.pairings[key])
        with self.db:
            self.db.execute("DELETE FROM devices WHERE key=?", (key,))
            self.db.execute("DELETE FROM grants WHERE id NOT IN (SELECT owner FROM devices)")

    async def wait_for_pairing(self, player, pairing):
        socket = player.socket
        if pairing.code:
            await socket.send_json({"type": "code", "code": pairing.code})
        async with asyncio.TaskGroup() as tasks:
            waiting = tasks.create_task(pairing.ready.wait())
            incoming = tasks.create_task(socket.receive())
            done, pending = await asyncio.wait((waiting, incoming), return_when=asyncio.FIRST_COMPLETED)
            for task in pending:
                task.cancel()
        if incoming in done:
            frame = incoming.result()
            if frame["type"] == "websocket.disconnect":
                return False
            if json.loads(frame.get("text") or "null") == {"type": "disconnect"}:
                self.disconnect(player.key)
                await socket.close()
            else:
                await socket.close(1008)
            return False
        if not self.owner(player.key):
            await socket.send_json({"type": "revoked"})
            await socket.close(4003)
            return False
        return True

    async def serve(self, player, pair):
        socket, key = player.socket, player.key
        previous = self.live.get(key)
        self.live[key] = player
        try:
            if previous:
                previous.stop()
                await previous.socket.close(4001)
            if not self.owner(key):
                pairing = self.pending_pairing(player, pair)
                if not pairing:
                    await socket.send_json({"type": "revoked"})
                    return await socket.close(4003)
                if not await self.wait_for_pairing(player, pairing):
                    return
            if self.live.get(key) is not player or not self.owner(key):
                return
            tag = self.db.execute("SELECT id FROM devices WHERE key=?", (key,)).fetchone()[0][-4:]
            await socket.send_json({"type": "connected", "tag": tag})
            player.connected = True
            while self.live.get(key) is player:
                try:
                    message = await asyncio.wait_for(socket.receive_json(), 60)
                except TimeoutError:
                    if not self.owner(key):
                        return await socket.close(4003)
                    continue
                if not isinstance(message, dict):
                    return await socket.close(1008)
                if self.live.get(key) is not player:
                    return
                if not self.owner(key):
                    return await socket.close(4003)
                if message.get("type") == "disconnect":
                    self.disconnect(key)
                    return await socket.close()
                if player.pending:
                    expected, result = player.pending
                    if message.get("id") == expected and not result.done():
                        result.set_result(message)
        finally:
            if self.live.get(key) is player:
                self.live.pop(key)
            player.stop()

    def devices(self):
        token = get_access_token()
        if not token or not token.subject:
            raise ToolError("Connect Plinket first.")
        return self.db.execute("""SELECT devices.* FROM devices JOIN grants ON grants.id=devices.owner
            WHERE owner=? AND expires>? AND access=? AND access_until>?""",
            (token.subject, time.time(), digest(token.token), time.time())).fetchall()

    def listing(self):
        return [{"player": row["id"], "platform": row["platform"], "tag": row["id"][-4:],
                 "online": row["key"] in self.live and self.live[row["key"]].connected}
                for row in self.devices()]

    async def call(self, player_id, action, **args):
        device = next((row for row in self.devices() if row["id"] == player_id), None)
        player = self.live.get(device["key"]) if device else None
        if not player or not player.connected:
            raise ToolError("Player unavailable. Open Plinket and check list_players.")
        if player.pending:
            raise ToolError("This player is busy. Wait for the previous command.")
        key = secrets.token_hex(12)
        result = asyncio.get_running_loop().create_future()
        player.pending = (key, result)
        try:
            async with asyncio.timeout(COMMAND_SECONDS):
                await player.socket.send_json({"type": "command", "id": key, "action": action,
                    "expiresAt": int(time.time()) + COMMAND_SECONDS, **args})
                message = await result
                if not isinstance(message.get("result"), dict):
                    raise ToolError("Player could not complete this action. Check the queue or search again.")
                return message["result"]
        except (TimeoutError, OSError, WebSocketDisconnect, RuntimeError) as error:
            raise ToolError("No confirmation. Check now_playing before retrying.") from error
        finally:
            player.pending = None
