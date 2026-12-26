import asyncio
import base64
import hashlib
import json
import os
import re
import secrets
import socket
import unittest
from contextlib import AsyncExitStack
from urllib.parse import parse_qs, urlsplit

import httpx
import uvicorn
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client
from websockets.asyncio.client import connect

from gateway import application, CALLBACK, SCOPE


class GatewayTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        stack = self.stack = AsyncExitStack()
        self.addAsyncCleanup(stack.aclose)
        sock = socket.socket()
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        self.origin = f"http://127.0.0.1:{port}"
        self.resource = self.origin + "/mcp"
        self.ws = f"ws://127.0.0.1:{port}/player"
        self.app = application(self.origin, ":memory:")
        stack.callback(self.app.auth.db.close)
        server = uvicorn.Server(uvicorn.Config(self.app, log_level="error", ws="websockets-sansio"))
        task = asyncio.create_task(server.serve(sockets=[sock]))
        async def shutdown():
            server.should_exit = True
            await task
        stack.push_async_callback(shutdown)
        async with asyncio.timeout(5):
            while not server.started:
                if task.done():
                    await task
                await asyncio.sleep(.01)
        self.http = await stack.enter_async_context(httpx.AsyncClient(base_url=self.origin))

    async def device(self, platform="Mac", token=None, pair=None):
        ws = await self.stack.enter_async_context(connect(self.ws, proxy=None))
        await ws.send(json.dumps(dict(token=token or secrets.token_urlsafe(32), platform=platform, pair=not token if pair is None else pair)))
        return ws, json.loads(await asyncio.wait_for(ws.recv(), 3))

    async def begin_consent(self):
        client = (await self.http.post("/register", json=dict(redirect_uris=[CALLBACK],
            token_endpoint_auth_method="none", grant_types=["authorization_code", "refresh_token"]))).json()
        verifier = secrets.token_urlsafe(40)
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
        params = dict(client_id=client["client_id"], redirect_uri=CALLBACK, resource=self.resource)
        response = await self.http.get("/authorize", params=dict(params, response_type="code", scope=SCOPE,
            code_challenge=challenge, code_challenge_method="S256", state="return"))
        return response.headers["location"], dict(params, grant_type="authorization_code", code_verifier=verifier)

    async def consent(self, codes):
        url, exchange = await self.begin_consent()
        page = await self.http.get(url)
        csrf = re.search('name="csrf" value="([^"]+)"', page.text)[1]
        result = await self.http.post(page.url, headers={"origin": self.origin},
                                      data=dict(choice="allow", codes=codes, csrf=csrf))
        if result.status_code != 303:
            return result
        location = result.headers["location"]
        self.assertTrue(location.startswith(CALLBACK + "?"))
        args = parse_qs(urlsplit(location).query)
        self.assertEqual(args["iss"], [self.origin + "/"])
        self.assertEqual(args["state"], ["return"])
        return dict(exchange, code=args["code"][0])

    async def test_untrusted_or_missing_origin_cannot_redeem_a_valid_code(self):
        _, info = await self.device()
        url, _ = await self.begin_consent()
        page = await self.http.get(url)
        csrf = re.search('name="csrf" value="([^"]+)"', page.text)[1]
        data = dict(choice="allow", codes=info["code"], csrf=csrf)
        for headers in ({}, {"origin": "null"}, {"origin": "https://example.org"}):
            rejected = await self.http.post(url, headers=headers, data=data)
            self.assertEqual(rejected.status_code, 403)
        approved = await self.http.post(url, headers={"origin": self.origin}, data=data)
        self.assertEqual(approved.status_code, 303)

    @unittest.skipUnless(os.getenv("PLINKET_TEST_CHROME"), "Requires Playwright and Google Chrome")
    async def test_mobile_browser_can_submit_consent_with_another_tab_open(self):
        from playwright.async_api import async_playwright

        ws, info = await self.device("Android")
        url, exchange = await self.begin_consent()
        second_url, _ = await self.begin_consent()
        async with async_playwright() as pw:
            browser = await pw.chromium.launch(channel="chrome")
            context = await browser.new_context(is_mobile=True, has_touch=True)
            # An earlier version set a site-wide cookie that may still exist during the update.
            await context.add_cookies([dict(name="plinket_flow", value="old_tab", url=self.origin + "/")])
            await context.route(CALLBACK + "**", lambda route: route.fulfill(status=200, body="Test callback"))
            page = await context.new_page()
            await page.goto(url)
            other = await context.new_page()
            await other.goto(second_url)
            await page.get_by_label("Player codes").fill(info["code"])
            await page.get_by_role("button", name="Connect players").click()
            await page.wait_for_url(CALLBACK + "**")
            code = parse_qs(urlsplit(page.url).query)["code"][0]
            await browser.close()
        grant = await self.http.post("/token", data=dict(exchange, code=code))
        self.assertEqual(grant.status_code, 200)
        self.assertEqual(json.loads(await asyncio.wait_for(ws.recv(), 3))["type"], "connected")

    async def link(self, *devices):
        params = await self.consent(" ".join(code["code"] for _, code in devices))
        response = await self.http.post("/token", data=params)
        self.assertEqual(response.status_code, 200, response.text)
        for ws, _ in devices:
            self.assertEqual(json.loads(await asyncio.wait_for(ws.recv(), 3))["type"], "connected")
        return response.json(), params

    async def client(self, tokens):
        http = await self.clients.enter_async_context(httpx.AsyncClient(headers={
            "Authorization": "Bearer " + tokens["access_token"]}))
        read, write, _ = await self.clients.enter_async_context(streamable_http_client(self.resource, http_client=http))
        session = await self.clients.enter_async_context(ClientSession(read, write))
        await session.initialize()
        return session

    async def test_signed_in_client_can_only_control_selected_live_players(self):
        self.assertEqual((await self.http.post("/mcp", json={})).status_code, 401)
        mac, phone = await self.device(), await self.device("iPhone")
        tokens, params = await self.link(mac, phone)
        self.assertEqual((await self.http.post("/token", data=params)).status_code, 400)
        self.assertEqual((await self.consent(mac[1]["code"])).status_code, 403)
        async with AsyncExitStack() as stack:
            self.clients = stack
            await self.exercise(tokens, mac)

    async def exercise(self, tokens, mac):
        session = await self.client(tokens)
        tools = (await session.list_tools()).tools
        self.assertTrue(all(tool.meta["securitySchemes"][0]["scopes"] == [SCOPE] for tool in tools))
        result = await session.call_tool("list_players", {})
        self.assertIsNotNone(result.structuredContent, result.content)
        listing = result.structuredContent["players"]
        self.assertCountEqual([p["platform"] for p in listing], ["Mac", "iPhone"])
        player = next(p["player"] for p in listing if p["platform"] == "Mac")
        other, _ = await self.link(await self.device("Android"))
        other_session = await self.client(other)
        self.assertTrue((await other_session.call_tool("now_playing", {"player": player})).isError)
        for tool, args, expected in [
            ("search_music", dict(query="Moon"), "search"),
            ("play_music", dict(kind="song", item_id="23", mode="play"), "select"),
            ("control_playback", dict(action="pause"), "pause"),
        ]:
            call = asyncio.create_task(session.call_tool(tool, dict(player=player, **args)))
            frame = json.loads(await asyncio.wait_for(mac[0].recv(), 3))
            self.assertEqual(frame["action"], expected)
            await mac[0].send(json.dumps(dict(id=frame["id"], result={"title": "Moon"})))
            self.assertEqual((await call).structuredContent["title"], "Moon")
        await mac[0].close()
        self.assertTrue((await session.call_tool("now_playing", {"player": player})).isError)

    async def test_authentication_and_revocation(self):
        self.assertEqual((await self.http.post("/register", json={
            "redirect_uris": ["https://example.org/callback"]})).status_code, 400)
        _, refused = await self.device(token=secrets.token_urlsafe(32))
        self.assertEqual(refused["type"], "revoked")
        device = await self.device("iPad")
        params = await self.consent(device[1]["code"])
        self.assertEqual((await self.http.post("/token", data=dict(params, resource="https://example.org"))).status_code, 400)
        self.assertEqual((await self.http.post("/token", data=dict(params, code_verifier="x"*60))).status_code, 400)
        token = (await self.http.post("/token", data=params)).json()
        refresh = dict(client_id=params["client_id"], grant_type="refresh_token", refresh_token=token["refresh_token"])
        new = (await self.http.post("/token", data=refresh)).json()
        self.assertEqual((await self.http.post("/token", data=refresh)).status_code, 400)
        self.assertIsNone(await self.app.auth.load_access_token(token["access_token"]))
        revoked = await self.http.post("/revoke", data={"client_id": params["client_id"], "token": new["refresh_token"]})
        self.assertEqual(revoked.status_code, 200, revoked.text)
        self.assertIsNone(await self.app.auth.load_access_token(new["access_token"]))
        await asyncio.wait_for(device[0].wait_closed(), 2)

    async def test_player_can_resume_pairing_before_consent(self):
        token = secrets.token_urlsafe(32)
        ws, info = await self.device("Android", token, True)
        await ws.close()
        resumed = await self.device("Android", token)
        self.assertEqual(resumed[1], info)
        await self.link(resumed)

    async def test_offline_player_can_finish_exchange_once_and_reconnect(self):
        token = secrets.token_urlsafe(32)
        ws, info = await self.device("Android", token, True)
        params = await self.consent(info["code"])
        await ws.close()
        response = await self.http.post("/token", data=params)
        self.assertEqual(response.status_code, 200)
        self.assertEqual((await self.http.post("/token", data=params)).status_code, 400)
        self.assertEqual((await self.consent(info["code"])).status_code, 403)
        _, hello = await self.device("Android", token)
        self.assertEqual(hello["type"], "connected")

    async def test_consent_while_offline_can_finish_on_a_replacement_socket(self):
        token = secrets.token_urlsafe(32)
        ws, info = await self.device("Android", token, True)
        await ws.close()
        params = await self.consent(info["code"])
        resumed = await self.stack.enter_async_context(connect(self.ws, proxy=None))
        await resumed.send(json.dumps(dict(token=token, platform="Android", pair=False)))
        self.assertEqual((await self.consent(info["code"])).status_code, 403)
        self.assertEqual((await self.http.post("/token", data=params)).status_code, 200)
        self.assertEqual(json.loads(await asyncio.wait_for(resumed.recv(), 3))["type"], "connected")

    async def test_reconnect_cannot_extend_a_pending_pairing(self):
        token = secrets.token_urlsafe(32)
        ws, info = await self.device("iPhone", token, True)
        await ws.close()
        pending = next(iter(self.app.auth.players.pairings.values()))
        pending.deadline = 0
        _, hello = await self.device("iPhone", token)
        self.assertEqual(hello["type"], "revoked")
        self.assertEqual((await self.consent(info["code"])).status_code, 403)

    async def test_explicit_disconnect_cancels_consent_before_exchange(self):
        token = secrets.token_urlsafe(32)
        ws, info = await self.device("iPhone", token, True)
        params = await self.consent(info["code"])
        await ws.send('{"type":"disconnect"}')
        await asyncio.wait_for(ws.wait_closed(), 2)
        self.assertEqual((await self.http.post("/token", data=params)).status_code, 400)
        _, hello = await self.device("iPhone", token)
        self.assertEqual(hello["type"], "revoked")

    async def test_disconnect_cancels_pending_command_without_replay_on_reconnect(self):
        token = secrets.token_urlsafe(32)
        device = await self.device(token=token, pair=True)
        tokens, _ = await self.link(device)
        async with AsyncExitStack() as stack:
            self.clients = stack
            client = await self.client(tokens)
            result = await client.call_tool("list_players", {})
            player = result.structuredContent["players"][0]["player"]
            call = asyncio.create_task(client.call_tool("control_playback", {"action": "resume", "player": player}))
            await asyncio.wait_for(device[0].recv(), 2)
            await device[0].close()
            self.assertTrue((await asyncio.wait_for(call, 2)).isError)
            socket, hello = await self.device(token=token)
            self.assertEqual(hello["tag"], player[-4:])
            status = asyncio.create_task(client.call_tool("now_playing", {"player": player}))
            frame = json.loads(await asyncio.wait_for(socket.recv(), 2))
            self.assertEqual(frame["action"], "status")
            await socket.send(json.dumps(dict(id=frame["id"], result={"playing": False})))
            self.assertFalse((await status).structuredContent["playing"])
            await socket.send('{"type":"disconnect"}')
            await asyncio.wait_for(socket.wait_closed(), 2)
            self.assertIsNone(await self.app.auth.load_access_token(tokens["access_token"]))

    async def test_chatgpt_discovery_and_browser_boundaries(self):
        resource = (await self.http.get("/.well-known/oauth-protected-resource/mcp")).json()
        issuer = (await self.http.get("/.well-known/oauth-authorization-server")).json()
        self.assertEqual(resource["resource"], self.resource)
        self.assertEqual(resource["authorization_servers"], [issuer["issuer"]])
        self.assertTrue(issuer["authorization_response_iss_parameter_supported"])
        response = await self.http.post("/mcp", headers={"origin": "https://example.org"}, json={})
        self.assertEqual(response.status_code, 403)
        response = await self.http.post("/mcp", json={})
        self.assertIn("oauth-protected-resource/mcp", response.headers["www-authenticate"])
