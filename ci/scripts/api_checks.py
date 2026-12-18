#!/usr/bin/env python3
"""API behaviour checks for the Y'all Street backend (stdlib only, Python >= 3.9).

Usage: api_checks.py BASE_URL [--label NAME] [--junit PATH]

Covers authentication, trading and consistency of cash/positions/orders, plus STOMP-over-WebSocket
connectivity. It only talks to the URL it is given and only trades with the seeded demo account inside
the disposable CI database; no real market data or financial system is involved.

Environment (all optional):
  CI_TRADE_USER / CI_TRADE_PASSWORD  seeded demo account (dev Flyway seed: alice / password123)
  CI_TRADE_SYMBOL                    seeded symbol to trade (default AAPL)
  CI_WS_ORIGIN                       Origin header for /ws (default http://localhost:8083)
"""
import base64
import json
import os
import secrets
import socket
import struct
import sys
import time
import urllib.error
import urllib.request
from decimal import Decimal
from urllib.parse import urlparse
from xml.sax.saxutils import escape

TRADE_USER = os.environ.get("CI_TRADE_USER", "alice")
TRADE_PASSWORD = os.environ.get("CI_TRADE_PASSWORD", "password123")
UNAFFORDABLE_QUANTITY = 10_000_000  # far above the starting cash at any realistic price
TRADE_SYMBOL = os.environ.get("CI_TRADE_SYMBOL", "AAPL")
WS_ORIGIN = os.environ.get("CI_WS_ORIGIN", "http://localhost:8083")

results = []  # (name, ok, detail)


def record(name, ok, detail=""):
    results.append((name, bool(ok), detail))
    print(f"[api] {'PASS' if ok else 'FAIL'} {name}" + (f" - {detail}" if detail and not ok else ""), flush=True)
    return bool(ok)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


OPENER = urllib.request.build_opener(NoRedirect)


def call(base, method, path, body=None, token=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    for key, value in (headers or {}).items():
        req.add_header(key, value)
    try:
        with OPENER.open(req, timeout=15) as resp:
            status, raw, hdrs = resp.status, resp.read(), resp.headers
    except urllib.error.HTTPError as err:
        status, raw, hdrs = err.code, err.read(), err.headers
    try:
        parsed = json.loads(raw, parse_float=Decimal) if raw else None
    except ValueError:
        parsed = raw.decode(errors="replace")
    return status, parsed, hdrs


def dec(value):
    return Decimal(str(value))


def login(base, user, password):
    status, body, _ = call(base, "POST", "/yall/users/login", {"username": user, "password": password})
    return status, (body or {}).get("token") if isinstance(body, dict) else None


def cash_of(base, token):
    status, home, _ = call(base, "GET", "/yall/home", token=token)
    return status, home


def position_qty(base, token, symbol):
    status, body, _ = call(base, "GET", "/yall/portfolio", token=token)
    if status != 200:
        return None
    for pos in body.get("positions", []):
        if pos["symbol"] == symbol:
            return dec(pos["quantity"])
    return Decimal(0)


def order_ids(base, token):
    status, body, _ = call(base, "GET", "/yall/orders", token=token)
    if status != 200 or not isinstance(body, list):
        return None
    return {str(o.get("orderId", o.get("id"))): o for o in body}


# ---------- minimal RFC 6455 client, enough for STOMP text frames ----------
def ws_open(base, path, origin):
    url = urlparse(base)
    sock = socket.create_connection((url.hostname, url.port or 80), timeout=10)
    key = base64.b64encode(os.urandom(16)).decode()
    sock.sendall((
        f"GET {path} HTTP/1.1\r\nHost: {url.hostname}:{url.port}\r\nUpgrade: websocket\r\n"
        f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n"
        f"Origin: {origin}\r\nSec-WebSocket-Protocol: v12.stomp\r\n\r\n").encode())
    head = b""
    while b"\r\n\r\n" not in head:
        chunk = sock.recv(1)
        if not chunk:
            break
        head += chunk
    return sock, head.split(b"\r\n", 1)[0].decode(errors="replace")


def ws_send(sock, text):
    payload = text.encode()
    mask = os.urandom(4)
    header = bytearray([0x81])
    if len(payload) < 126:
        header.append(0x80 | len(payload))
    else:
        header += bytes([0x80 | 126]) + struct.pack("!H", len(payload))
    masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    sock.sendall(bytes(header) + mask + masked)


def recv_exact(sock, n):
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("socket closed")
        buf += chunk
    return buf


def ws_recv(sock, timeout):
    sock.settimeout(timeout)
    b1, b2 = recv_exact(sock, 2)
    opcode, length = b1 & 0x0F, b2 & 0x7F
    if length == 126:
        length = struct.unpack("!H", recv_exact(sock, 2))[0]
    elif length == 127:
        length = struct.unpack("!Q", recv_exact(sock, 8))[0]
    payload = recv_exact(sock, length)
    if opcode == 8:
        raise ConnectionError("websocket closed by server")
    return payload.decode(errors="replace")


def stomp_frame(command, headers, body=""):
    lines = [command] + [f"{k}:{v}" for k, v in headers.items()]
    return "\n".join(lines) + "\n\n" + body + "\0"


def stomp_expect(sock, command, timeout=8):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            text = ws_recv(sock, max(0.5, deadline - time.time())).lstrip("\n")
        except socket.timeout:
            return ""
        if text.startswith(command):
            return text
        if text.startswith("ERROR"):
            return text
    return ""


def check_stomp(base, token, relay_label):
    host = urlparse(base).hostname
    try:
        sock, status_line = ws_open(base, "/ws", WS_ORIGIN)
    except OSError as err:
        return record(f"STOMP {relay_label}: websocket handshake", False, str(err))
    try:
        ok = "101" in status_line
        record(f"STOMP {relay_label}: websocket upgrade", ok, status_line)
        if not ok:
            return False
        ws_send(sock, stomp_frame("CONNECT", {"accept-version": "1.2", "host": host, "heart-beat": "0,0",
                                               "Authorization": "Bearer " + token}))
        connected = stomp_expect(sock, "CONNECTED").startswith("CONNECTED")
        record(f"STOMP {relay_label}: authenticated CONNECT", connected)
        if not connected:
            return False
        ws_send(sock, stomp_frame("SUBSCRIBE", {"id": "sub-ci", "destination": f"/topic/prices.{TRADE_SYMBOL}",
                                                 "receipt": "r-ci"}))
        # The in-memory broker may not emit RECEIPT frames; a rejected subscription is answered with ERROR.
        reply = stomp_expect(sock, "RECEIPT", timeout=3)
        record(f"STOMP {relay_label}: price topic SUBSCRIBE accepted", not reply.startswith("ERROR"), reply[:120])
        ws_send(sock, stomp_frame("DISCONNECT", {"receipt": "bye"}))
        return True
    except (ConnectionError, socket.timeout, OSError) as err:
        return record(f"STOMP {relay_label}: session", False, str(err))
    finally:
        sock.close()


def check_stomp_rejects_anonymous(base):
    try:
        sock, status_line = ws_open(base, "/ws", WS_ORIGIN)
    except OSError as err:
        return record("STOMP rejects CONNECT without a token", False, str(err))
    try:
        ws_send(sock, stomp_frame("CONNECT", {"accept-version": "1.2", "host": "ci", "heart-beat": "0,0"}))
        try:
            reply = stomp_expect(sock, "CONNECTED")
        except ConnectionError:
            reply = "closed"
        return record("STOMP rejects CONNECT without a token", not reply.startswith("CONNECTED"), reply[:80])
    finally:
        sock.close()


def run(base, label):
    suffix = secrets.token_hex(4)
    health_status, health, _ = call(base, "GET", "/actuator/health")
    record("actuator health is UP", health_status == 200 and isinstance(health, dict) and health.get("status") == "UP",
           f"{health_status} {health}")
    status, _, _ = call(base, "GET", "/")
    record("static root is served", status == 200, str(status))

    # --- authentication ---
    status, _, _ = call(base, "GET", "/yall/portfolio")
    record("protected endpoint rejects anonymous request", status in (401, 403), str(status))
    status, _, _ = call(base, "POST", "/yall/users/login", {"username": TRADE_USER, "password": secrets.token_hex(8)})
    record("login rejects a wrong password", status == 401, str(status))
    status, token = login(base, TRADE_USER, TRADE_PASSWORD)
    if not record("login succeeds for seeded demo user", status == 200 and token, str(status)):
        return
    status, me, _ = call(base, "GET", "/yall/users/me", token=token)
    record("/yall/users/me returns the signed-in user", status == 200 and isinstance(me, dict) and
           me.get("username") == TRADE_USER, str(status))

    new_user = f"ci_{suffix}"
    new_password = secrets.token_urlsafe(14)
    status, _, _ = call(base, "POST", "/yall/users/register", {
        "username": new_user, "email": f"{new_user}@example.test", "password": new_password,
        "dateOfBirth": "01/01/1990"})
    record("registration creates a user", status in (200, 201), str(status))
    status, dup, _ = call(base, "POST", "/yall/users/register", {
        "username": new_user, "email": f"{new_user}@example.test", "password": new_password,
        "dateOfBirth": "01/01/1990"})
    record("duplicate registration is rejected", status in (400, 409), str(status))
    status, new_token = login(base, new_user, new_password)
    record("new user can sign in", status == 200 and new_token, str(status))

    # --- trading: an order the account cannot afford is rejected, in any market session, and nothing changes ---
    # New users start with a funded account, so "unfunded" is an order whose cost exceeds that balance. The backend
    # validates buying power before queueing (market closed) and again at execution, so the expected answer is the
    # same 409 INSUFFICIENT_FUNDS whether the market is open or closed; 202 PENDING here would be a real defect.
    if new_token:
        _, home_before = cash_of(base, new_token)
        orders_before = order_ids(base, new_token)
        qty_before = position_qty(base, new_token, TRADE_SYMBOL)
        status, body, _ = call(base, "POST", "/yall/orders/buy", {"symbol": TRADE_SYMBOL, "quantity": UNAFFORDABLE_QUANTITY},
                               token=new_token)
        record("unaffordable buy is rejected (INSUFFICIENT_FUNDS)", status == 409 and isinstance(body, dict) and
               body.get("code") == "INSUFFICIENT_FUNDS", f"{status} {body}")
        _, home = cash_of(base, new_token)
        orders_after = order_ids(base, new_token)
        record("rejected buy leaves cash and position unchanged",
               bool(home_before) and bool(home) and dec(home["cashBalance"]) == dec(home_before["cashBalance"])
               and position_qty(base, new_token, TRADE_SYMBOL) == qty_before)
        record("rejected buy queues no PENDING order",
               orders_after is not None and not any(o.get("status") == "PENDING" for o in orders_after.values())
               and (orders_before is None or set(orders_after) - set(orders_before) <=
                    {k for k, o in orders_after.items() if o.get("status") == "REJECTED"}))
    status, _, _ = call(base, "POST", "/yall/orders/buy", {"symbol": TRADE_SYMBOL, "quantity": 0}, token=token)
    record("non-positive quantity is rejected", status == 400, str(status))
    status, _, _ = call(base, "POST", "/yall/orders/buy", {"symbol": TRADE_SYMBOL, "quantity": 1})
    record("anonymous trade is rejected", status in (401, 403), str(status))

    # --- trading: seeded demo account, balances must stay consistent ---
    _, home0 = cash_of(base, token)
    cash0 = dec(home0["cashBalance"])
    qty0 = position_qty(base, token, TRADE_SYMBOL)
    key = f"ci-{suffix}-buy"
    status, buy, hdrs = call(base, "POST", "/yall/orders/buy", {"symbol": TRADE_SYMBOL, "quantity": 1}, token=token,
                             headers={"Idempotency-Key": key})
    if status == 201 and isinstance(buy, dict) and buy.get("status") == "EXECUTED":
        total = dec(buy["totalAmount"])
        _, home1 = cash_of(base, token)
        record("executed BUY debits exactly the order total", dec(home1["cashBalance"]) == cash0 - total,
               f"{cash0} - {total} != {home1['cashBalance']}")
        record("executed BUY adds exactly one share", position_qty(base, token, TRADE_SYMBOL) == qty0 + 1)
        orders = order_ids(base, token)
        record("executed BUY appears in order history as EXECUTED",
               orders is not None and orders.get(str(buy["orderId"]), {}).get("status") == "EXECUTED")
        status2, replay, hdrs2 = call(base, "POST", "/yall/orders/buy", {"symbol": TRADE_SYMBOL, "quantity": 1},
                                      token=token, headers={"Idempotency-Key": key})
        _, home_r = cash_of(base, token)
        record("idempotent replay does not trade twice",
               hdrs2.get("Idempotent-Replayed") == "true" and dec(home_r["cashBalance"]) == dec(home1["cashBalance"]),
               f"{status2}")
        status, sell, _ = call(base, "POST", "/yall/orders/sell", {"symbol": TRADE_SYMBOL, "quantity": 1}, token=token,
                               headers={"Idempotency-Key": f"ci-{suffix}-sell"})
        if record("SELL executes", status == 201 and sell.get("status") == "EXECUTED", f"{status} {sell}"):
            _, home2 = cash_of(base, token)
            record("round trip leaves cash = start - buy + sell",
                   dec(home2["cashBalance"]) == cash0 - total + dec(sell["totalAmount"]))
            record("round trip restores the original position", position_qty(base, token, TRADE_SYMBOL) == qty0)
            if home2.get("valuationComplete"):
                record("account value = cash + equity",
                       abs(dec(home2["currentTotalAccountValue"]) - dec(home2["cashBalance"]) - dec(home2["equityValue"]))
                       <= Decimal("0.05"))
    elif status == 202 and isinstance(buy, dict) and buy.get("status") == "PENDING":
        # Market closed: the order is queued, no cash or shares may move until it executes.
        _, home1 = cash_of(base, token)
        record("queued BUY leaves cash untouched", dec(home1["cashBalance"]) == cash0)
        record("queued BUY leaves position untouched", position_qty(base, token, TRADE_SYMBOL) == qty0)
        orders = order_ids(base, token)
        record("queued BUY appears in order history as PENDING",
               orders is not None and orders.get(str(buy["orderId"]), {}).get("status") == "PENDING")
        status, _, _ = call(base, "POST", f"/yall/orders/{buy['orderId']}/cancel", token=token)
        record("queued BUY can be cancelled", status == 200, str(status))
        _, home2 = cash_of(base, token)
        record("cancelled order leaves cash untouched", dec(home2["cashBalance"]) == cash0)
    else:
        record("BUY returns EXECUTED (201) or PENDING (202)", False, f"{status} {buy}")

    # --- websocket / STOMP ---
    check_stomp(base, token, label)
    check_stomp_rejects_anonymous(base)

    # --- logout revokes the token ---
    status, throwaway = login(base, TRADE_USER, TRADE_PASSWORD)
    if throwaway:
        status, _, _ = call(base, "POST", "/yall/users/logout", token=throwaway)
        record("logout succeeds", status in (200, 204), str(status))
        status, _, _ = call(base, "GET", "/yall/users/me", token=throwaway)
        record("revoked token is rejected", status in (401, 403), str(status))


def write_junit(path, label):
    failures = [r for r in results if not r[1]]
    cases = []
    for name, ok, detail in results:
        case = f'<testcase classname="api.{escape(label)}" name="{escape(name)}">'
        if not ok:
            case += f'<failure message="{escape(detail or "check failed", {chr(34): "&quot;"})}"/>'
        cases.append(case + "</testcase>")
    with open(path, "w", encoding="utf-8") as fh:
        fh.write(f'<?xml version="1.0" encoding="UTF-8"?><testsuite name="api-checks-{escape(label)}" '
                 f'tests="{len(results)}" failures="{len(failures)}">' + "".join(cases) + "</testsuite>")


def main():
    args = sys.argv[1:]
    if not args:
        print(__doc__)
        return 2
    base = args[0].rstrip("/")
    label = args[args.index("--label") + 1] if "--label" in args else "default"
    junit = args[args.index("--junit") + 1] if "--junit" in args else None
    try:
        run(base, label)
    except Exception as err:  # keep the report usable if the service dies mid-run
        record("api checks completed without unexpected error", False, repr(err))
    if junit:
        write_junit(junit, label)
    failed = [r for r in results if not r[1]]
    print(f"[api] {len(results) - len(failed)}/{len(results)} checks passed for '{label}'.")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
