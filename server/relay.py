#!/usr/bin/env python3
"""UDP relay for WhiteGame's Host Relay Path.

Forwards datagrams between WhiteGame clients and one fixed WireGuard or AmneziaWG endpoint.
Each client address gets its own upstream socket, so the tunnel server sees a stable source
per client and every reply reaches the client that caused it. Packets stay encrypted end to
end: the relay never holds keys and cannot read or change tunnel traffic.

Only the configured target is ever contacted, and only known clients receive replies, so the
relay cannot be used to reach other hosts or to reflect traffic at third parties.
"""
from __future__ import annotations

import argparse
import logging
import selectors
import socket
import time
from dataclasses import dataclass, field
from typing import Callable

LOG = logging.getLogger("whitegame.relay")
MAX_DATAGRAM = 65535


def split_address(text: str) -> tuple[str, int]:
    """Parses host:port or [v6]:port."""
    value = text.strip()
    if value.startswith("["):
        host, _, rest = value[1:].partition("]")
        port = rest.removeprefix(":")
    else:
        host, _, port = value.rpartition(":")
    if not host or not port.isdigit() or not 0 < int(port) < 65536:
        raise ValueError(f"expected host:port, got {text!r}")
    return host, int(port)


def resolve(text: str) -> tuple[int, tuple]:
    host, port = split_address(text)
    family, _, _, _, address = socket.getaddrinfo(host, port, type=socket.SOCK_DGRAM)[0]
    return family, address


@dataclass
class Session:
    client: tuple
    upstream: socket.socket
    last_seen: float = field(default=0.0)


class Relay:
    def __init__(self, listen: socket.socket, target: tuple[int, tuple], idle_seconds: float = 180.0,
                 max_clients: int = 1024, clock: Callable[[], float] = time.monotonic,
                 max_per_host: int = 16):
        self.listen = listen
        self.target_family, self.target = target
        self.idle_seconds = idle_seconds
        self.max_clients = max_clients
        # One address sending from many ports must not take every slot from other players.
        self.max_per_host = max_per_host
        self.clock = clock
        self.sessions: dict[tuple, Session] = {}
        self.selector = selectors.DefaultSelector()
        listen.setblocking(False)
        self.selector.register(listen, selectors.EVENT_READ, None)

    def serve(self, should_stop: Callable[[], bool] = lambda: False) -> None:
        while not should_stop():
            for key, _ in self.selector.select(timeout=1.0):
                if key.data is None:
                    self._from_clients()
                else:
                    self._from_target(key.data)
            self.expire()

    def close(self) -> None:
        for session in list(self.sessions.values()):
            self._drop(session)
        self.selector.close()
        self.listen.close()

    def expire(self) -> None:
        now = self.clock()
        for session in list(self.sessions.values()):
            if now - session.last_seen > self.idle_seconds:
                self._drop(session)

    def _from_clients(self) -> None:
        while True:
            try:
                data, client = self.listen.recvfrom(MAX_DATAGRAM)
            except (BlockingIOError, InterruptedError):
                return
            except OSError as error:
                # A previous send to a vanished client can surface here as ICMP; keep serving.
                LOG.debug("client socket error: %s", error)
                continue
            session = self.sessions.get(client) or self._open(client)
            if session is None:
                continue
            session.last_seen = self.clock()
            try:
                session.upstream.send(data)
            except OSError as error:
                LOG.debug("upstream send failed for %s: %s", client, error)

    def _from_target(self, session: Session) -> None:
        while True:
            try:
                data = session.upstream.recv(MAX_DATAGRAM)
            except (BlockingIOError, InterruptedError):
                return
            except OSError as error:
                LOG.debug("upstream error for %s: %s", session.client, error)
                return
            session.last_seen = self.clock()
            try:
                self.listen.sendto(data, session.client)
            except OSError as error:
                LOG.debug("client send failed for %s: %s", session.client, error)

    def _open(self, client: tuple) -> Session | None:
        if len(self.sessions) >= self.max_clients:
            self.expire()
        if len(self.sessions) >= self.max_clients:
            LOG.warning("client limit %s reached; dropping %s", self.max_clients, client)
            return None
        if sum(1 for known in self.sessions if known[0] == client[0]) >= self.max_per_host:
            LOG.warning("per-host limit %s reached for %s", self.max_per_host, client[0])
            return None
        upstream = socket.socket(self.target_family, socket.SOCK_DGRAM)
        upstream.setblocking(False)
        # connect() makes the kernel discard datagrams from anyone but the target.
        upstream.connect(self.target)
        session = Session(client, upstream, self.clock())
        self.sessions[client] = session
        self.selector.register(upstream, selectors.EVENT_READ, session)
        LOG.info("new client %s (%s active)", client[0], len(self.sessions))
        return session

    def _drop(self, session: Session) -> None:
        self.sessions.pop(session.client, None)
        self.selector.unregister(session.upstream)
        session.upstream.close()


def open_listener(text: str) -> socket.socket:
    family, address = resolve(text)
    listener = socket.socket(family, socket.SOCK_DGRAM)
    if family == socket.AF_INET6:
        # "[::]:port" also accepts IPv4 clients where the system allows dual stack.
        listener.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
    listener.bind(address)
    return listener


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description="Forward WireGuard UDP from this host to one tunnel endpoint.")
    parser.add_argument("--listen", required=True, help="address:port to accept clients on, e.g. 0.0.0.0:51820")
    parser.add_argument("--target", required=True, help="the real tunnel endpoint, e.g. vpn.example.com:51820")
    parser.add_argument("--idle", type=float, default=180.0, help="seconds before a silent client is forgotten")
    parser.add_argument("--max-clients", type=int, default=1024)
    parser.add_argument("--max-per-host", type=int, default=16, help="sessions one client address may hold")
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")

    # The target is resolved once; restart the relay if its address changes.
    target = resolve(args.target)
    relay = Relay(open_listener(args.listen), target, args.idle, args.max_clients, max_per_host=args.max_per_host)
    LOG.info("relaying %s -> %s", args.listen, target[1])
    try:
        relay.serve()
    except KeyboardInterrupt:
        pass
    finally:
        relay.close()


if __name__ == "__main__":
    main()
