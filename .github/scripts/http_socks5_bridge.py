#!/usr/bin/env python3
"""HTTP CONNECT -> SOCKS5 bridge (the wazi-egress bridge.rs pattern, portable).

The OpenCode engine (Bun) rejects SOCKS5 proxy URLs ("UnsupportedProxyProtocol")
and its gateway upstream parser only accepts http(s):// — so a SOCKS5-only
tunnel (wireproxy, psiphon's local socks, tor) can never carry the engine
directly. This bridge is a loopback HTTP proxy whose upstream is a SOCKS5
server, giving every SOCKS5 transport an engine-compatible http:// front:

    engine/HTTP_PROXY=http://127.0.0.1:<bridge_port>
        -> CONNECT tunnel
        -> upstream socks5://[user:pass@]host:port
        -> tunnel exit

Only CONNECT is implemented (the engine's HTTPS traffic is all CONNECT).

Usage:
    http_socks5_bridge.py <bridge_port> <socks_host> <socks_port> [user pass]
"""

import asyncio
import sys

SOCKS5_TIMEOUT = 30


async def socks5_connect(up_host: str, up_port: int, user, password,
                         target_host: str, target_port: int):
    reader, writer = await asyncio.wait_for(
        asyncio.open_connection(up_host, up_port), SOCKS5_TIMEOUT)

    if user is not None:
        # RFC 1929 username/password auth negotiation.
        writer.write(b"\x05\x01\x02")
    else:
        writer.write(b"\x05\x01\x00")
    await writer.drain()
    greeting = await asyncio.wait_for(reader.readexactly(2), SOCKS5_TIMEOUT)
    if greeting[0] != 5:
        raise ValueError("upstream is not SOCKS5")
    method = greeting[1]
    if method == 2 and user is not None:
        u = user.encode() if user is not None else b""
        p = password.encode() if password is not None else b""
        if len(u) > 255 or len(p) > 255:
            raise ValueError("socks credentials too long")
        writer.write(bytes([1, len(u)]) + u + bytes([len(p)]) + p)
        await writer.drain()
        verdict = await asyncio.wait_for(reader.readexactly(2), SOCKS5_TIMEOUT)
        if verdict[1] != 0:
            raise ValueError("socks5 auth rejected")
    elif method == 0xFF:
        raise ValueError("socks5: no acceptable auth method")

    # CONNECT request (domain-name form, works for both v4/v6 targets).
    host_bytes = target_host.encode()
    if len(host_bytes) > 255:
        raise ValueError("target host too long")
    if not 0 < target_port < 65536:
        raise ValueError("target port out of range")
    writer.write(bytes([5, 1, 0, 3, len(host_bytes)]) + host_bytes
                 + target_port.to_bytes(2, "big"))
    await writer.drain()
    head = await asyncio.wait_for(reader.readexactly(4), SOCKS5_TIMEOUT)
    if head[1] != 0:
        raise ValueError(f"socks5 connect failed (code {head[1]})")
    atyp = head[3]
    if atyp == 1:
        await reader.readexactly(4 + 2)
    elif atyp == 3:
        n = (await reader.readexactly(1))[0]
        await reader.readexactly(n + 2)
    elif atyp == 4:
        await reader.readexactly(16 + 2)
    else:
        raise ValueError("socks5 unknown address type in reply")
    return reader, writer


async def pump(left, right):
    try:
        while True:
            data = await left.read(65536)
            if not data:
                break
            right.write(data)
            await right.drain()
    except Exception:
        pass
    finally:
        try:
            left.close()
            right.close()
        except Exception:
            pass


async def handle_client(client_reader, client_writer, up_host, up_port, user, password):
    try:
        request_line = await asyncio.wait_for(client_reader.readline(), 30)
        parts = request_line.decode("latin1", "replace").split()
        if len(parts) < 2 or parts[0].upper() != "CONNECT":
            client_writer.write(b"HTTP/1.1 405 Method Not Allowed\r\n\r\n")
            await client_writer.drain()
            client_writer.close()
            return
        host_port = parts[1]
        if ":" in host_port:
            host, port_text = host_port.rsplit(":", 1)
            port = int(port_text)
        else:
            host, port = host_port, 443
        # Drain headers until the blank line.
        while True:
            line = await asyncio.wait_for(client_reader.readline(), 15)
            if line in (b"\r\n", b"\n", b""):
                break
        try:
            upstream_reader, upstream_writer = await socks5_connect(
                up_host, up_port, user, password, host, port)
        except Exception as exc:
            try:
                client_writer.write(
                    b"HTTP/1.1 502 Bad Gateway\r\n"
                    b"content-type: text/plain\r\nconnection: close\r\n\r\n"
                    + f"bridge: {exc}\n".encode())
                await client_writer.drain()
                client_writer.close()
            except Exception:
                pass
            return
        client_writer.write(b"HTTP/1.1 200 Connection Established\r\n\r\n")
        await client_writer.drain()
        await asyncio.gather(pump(client_reader, upstream_writer),
                             pump(upstream_reader, client_writer))
    except Exception:
        try:
            client_writer.close()
        except Exception:
            pass


async def main():
    if len(sys.argv) < 4:
        print(__doc__)
        return 2
    bridge_port = int(sys.argv[1])
    up_host = sys.argv[2]
    up_port = int(sys.argv[3])
    user = sys.argv[4] if len(sys.argv) > 4 and sys.argv[4] != "-" else None
    password = sys.argv[5] if len(sys.argv) > 5 and sys.argv[5] != "-" else None
    server = await asyncio.start_server(
        lambda r, w: handle_client(r, w, up_host, up_port, user, password),
        "127.0.0.1", bridge_port)
    print(f"bridge listening on http://127.0.0.1:{bridge_port} "
          f"-> socks5://{user or ''}@{up_host}:{up_port}", flush=True)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    try:
        raise SystemExit(asyncio.run(main()) or 0)
    except KeyboardInterrupt:
        raise SystemExit(0)
