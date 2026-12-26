"""OAuth authorization for an explicit group of Plinket players."""

import re
import secrets
import sqlite3
import time
from hashlib import sha256
from html import escape

from mcp.server.auth.provider import (
    AccessToken, AuthorizationCode, AuthorizeError, OAuthClientInformationFull, OAuthToken,
    RefreshToken, RegistrationError, TokenError, construct_redirect_uri,
)
from starlette.responses import HTMLResponse, RedirectResponse

SCOPE = "plinket.playback"
LIFETIME = 30 * 86400
ACCESS = 900


def secret():
    return secrets.token_urlsafe(32)


def digest(value):
    return sha256(value.encode()).digest()


class Authorization:
    def __init__(self, origin, callback, database, players):
        self.origin = origin
        self.resource = origin + "/mcp"
        self.callback = callback
        self.players = players
        self.flows = {}
        self.codes = {}
        self.db = sqlite3.connect(database)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            PRAGMA foreign_keys=ON;
            CREATE TABLE IF NOT EXISTS clients(id TEXT PRIMARY KEY, metadata TEXT, expires INTEGER);
            CREATE TABLE IF NOT EXISTS grants(
                id TEXT PRIMARY KEY, client TEXT, resource TEXT, access BLOB UNIQUE, refresh BLOB UNIQUE,
                access_until INTEGER, expires INTEGER);
            CREATE TABLE IF NOT EXISTS devices(
                key BLOB PRIMARY KEY, id TEXT UNIQUE, platform TEXT,
                owner TEXT REFERENCES grants(id) ON DELETE CASCADE);
        """)
        players.db = self.db

    async def get_client(self, client_id):
        row = self.db.execute("SELECT metadata FROM clients WHERE id=? AND expires>?", (client_id, time.time())).fetchone()
        if row:
            client = OAuthClientInformationFull.model_validate_json(row[0])
            if list(map(str, client.redirect_uris)) == [self.callback]:
                return client

    async def register_client(self, client_info):
        if list(map(str, client_info.redirect_uris or [])) != [self.callback]:
            raise RegistrationError("invalid_redirect_uri", "Use the configured ChatGPT callback.")
        if client_info.scope != SCOPE or client_info.token_endpoint_auth_method not in (
            "none", "client_secret_post", "client_secret_basic"
        ):
            raise RegistrationError("invalid_client_metadata")
        now = int(time.time())
        with self.db:
            self.db.execute("DELETE FROM clients WHERE expires<=?", (now,))
            if self.db.execute("SELECT count(*) FROM clients").fetchone()[0] >= 1000:
                raise RegistrationError("invalid_client_metadata", "Registration capacity reached.")
            self.db.execute("INSERT INTO clients VALUES(?,?,?)",
                            (client_info.client_id, client_info.model_dump_json(), now + 2 * LIFETIME))

    async def authorize(self, client, params):
        if params.scopes is None:
            params = params.model_copy(update={"scopes": [SCOPE]})
        if (params.resource != self.resource or params.scopes != [SCOPE]
                or not re.fullmatch(r"[a-zA-Z0-9_-]{43}", params.code_challenge)):
            raise AuthorizeError("invalid_request", "Expected Plinket resource, playback scope and S256 challenge.")
        now = time.time()
        self.flows = {k: v for k, v in self.flows.items() if v[0] > now}
        self.codes = {k: v for k, v in self.codes.items() if v[0].expires_at > now}
        if len(self.flows) >= 256:
            raise AuthorizeError("temporarily_unavailable")
        ticket = secret()
        self.flows[ticket] = (now + 300, client.client_id, params, secret())
        return self.origin + "/connect/" + ticket

    async def consent(self, request):
        ticket = request.path_params["ticket"]
        flow = self.flows.get(ticket)
        if not flow or time.time() >= flow[0]:
            return HTMLResponse("Connection expired. Start again from ChatGPT.", 410)
        _, client_id, params, csrf = flow
        if request.method in ("GET", "HEAD"):
            response = HTMLResponse(f"""<!doctype html><html lang="en"><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>Connect Plinket</title>
<style>body{{background:#100c19;color:#f8f4ff;font:17px/1.5 system-ui;max-width:31rem;margin:8vh auto;padding:1rem}}
h1,b{{color:#d8b8ff}}input,button{{font:inherit;padding:.7rem;border-radius:.6rem;border:none}}
input{{box-sizing:border-box;width:100%;margin:.5rem 0 1.5rem}}button{{background:#d8b8ff;cursor:pointer}}
button[value=cancel]{{background:transparent;color:inherit}}</style>
<b>Plinket_</b><h1>Connect to ChatGPT?</h1>
<p>For 30 days, ChatGPT can search your music, read track details and the queue, and start or change
playback on the players you select. Plinket sends commands and results through this service.
Your music server login and audio stay on your device.</p>
<p>Only continue if you started this connection. In Plinket, open Settings → Assistants → Pair player.
Enter a code from each player, separated by spaces. Keep Plinket open. Never share codes in chat.</p>
<form method="post"><input type="hidden" name="csrf" value="{escape(csrf)}">
<label>Player codes<input type="password" name="codes" required autocomplete="off" maxlength="160"></label>
<button name="choice" value="allow">Connect players</button>
<button name="choice" value="cancel" formnovalidate>Cancel</button></form></html>""")
            # A no-referrer document makes browsers send Origin: null on form submissions.
            response.headers["referrer-policy"] = "strict-origin"
            response.set_cookie("plinket_consent", csrf, httponly=True, secure=self.origin.startswith("https:"),
                                path=request.url.path, samesite="strict", max_age=300)
            return response
        form = await request.form()
        if (request.headers.get("origin") != self.origin or request.cookies.get("plinket_consent") != csrf
                or form.get("csrf") != csrf or not self.flows.pop(ticket, None)):
            return HTMLResponse("Couldn’t verify this tab. Start a new connection from ChatGPT "
                                "and finish in the same browser with cookies enabled.", 403)
        args = {"state": params.state, "iss": self.origin + "/"}
        if form.get("choice") != "allow":
            return RedirectResponse(construct_redirect_uri(self.callback, error="access_denied", **args), 303)
        selected = self.players.claim(str(form.get("codes", "")).upper().split())
        if not selected:
            return HTMLResponse("Invalid or expired player code. Start again from ChatGPT.", 403)
        code = secret()
        auth = AuthorizationCode(code=code, client_id=client_id, subject=secret(), expires_at=time.time() + 60,
                                 **params.model_dump(exclude={"state"}))
        self.codes[digest(code)] = (auth, selected)
        return RedirectResponse(construct_redirect_uri(self.callback, code=code, **args), 303)

    async def load_authorization_code(self, client, code):
        pair = self.codes.get(digest(code))
        if pair and pair[0].client_id == client.client_id and pair[0].expires_at > time.time():
            return pair[0]

    async def exchange_authorization_code(self, client, authorization_code):
        pair = self.codes.pop(digest(authorization_code.code), None)
        if not pair or pair[0] != authorization_code or pair[0].expires_at <= time.time():
            raise TokenError("invalid_grant")
        now = int(time.time())
        access, refresh = secret(), secret()
        with self.db:
            self.db.execute("DELETE FROM grants WHERE expires<=?", (now,))
            self.db.execute("INSERT INTO grants VALUES (?,?,?,?,?,?,?)", (
                authorization_code.subject, client.client_id, self.resource,
                digest(access), digest(refresh), now + ACCESS, now + LIFETIME))
            self.players.bind(authorization_code.subject, pair[1])
        return OAuthToken(access_token=access, refresh_token=refresh, expires_in=ACCESS, scope=SCOPE)

    async def load_refresh_token(self, client, refresh_token):
        row = self.db.execute("SELECT * FROM grants WHERE refresh=? AND client=? AND resource=? AND expires>?",
                              (digest(refresh_token), client.client_id, self.resource, time.time())).fetchone()
        if row:
            return RefreshToken(token=refresh_token, client_id=row["client"], scopes=[SCOPE],
                                resource=self.resource, subject=row["id"], expires_at=row["expires"])

    async def exchange_refresh_token(self, client, refresh_token, scopes):
        if scopes != [SCOPE]:
            raise TokenError("invalid_scope")
        now = int(time.time())
        access, refresh = secret(), secret()
        with self.db:
            cursor = self.db.execute("""UPDATE grants SET access=?,refresh=?,access_until=?
                WHERE refresh=? AND client=? AND expires>?""",
                (digest(access), digest(refresh), now + ACCESS, digest(refresh_token.token), client.client_id, now))
            if cursor.rowcount != 1:
                raise TokenError("invalid_grant")
        return OAuthToken(access_token=access, refresh_token=refresh, expires_in=ACCESS, scope=SCOPE)

    async def load_access_token(self, token):
        row = self.db.execute("SELECT * FROM grants WHERE access=? AND resource=? AND expires>? AND access_until>?",
                              (digest(token), self.resource, time.time(), time.time())).fetchone()
        if row:
            return AccessToken(token=token, client_id=row["client"], scopes=[SCOPE],
                               resource=self.resource, subject=row["id"], expires_at=row["access_until"])

    async def revoke_token(self, token):
        with self.db:
            self.db.execute("DELETE FROM grants WHERE access=? OR refresh=?", (digest(token.token), digest(token.token)))
        self.players.disconnect_revoked()
