import socket
import threading
import unittest

from server import relay


def udp(bind="127.0.0.1"):
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind((bind, 0))
    sock.settimeout(2)
    return sock


class RelayTests(unittest.TestCase):
    def setUp(self):
        # The "tunnel server": echoes each datagram prefixed with the source port it saw.
        self.target = udp()
        self.stop = threading.Event()

        def echo():
            self.target.settimeout(0.2)
            while not self.stop.is_set():
                try:
                    data, source = self.target.recvfrom(2048)
                except socket.timeout:
                    continue
                self.target.sendto(str(source[1]).encode() + b":" + data, source)

        self.echo = threading.Thread(target=echo, daemon=True)
        self.echo.start()
        self.now = [0.0]
        self.relay = relay.Relay(udp(), (socket.AF_INET, self.target.getsockname()),
                                 idle_seconds=60, max_clients=2, clock=lambda: self.now[0])
        self.address = self.relay.listen.getsockname()
        self.serving = threading.Thread(target=self.relay.serve, args=(self.stop.is_set,), daemon=True)
        self.serving.start()

    def tearDown(self):
        self.stop.set()
        self.serving.join(3)
        self.echo.join(3)
        self.relay.close()
        self.target.close()

    def roundtrip(self, client, payload):
        client.sendto(payload, self.address)
        data, source = client.recvfrom(2048)
        self.assertEqual(source, self.address)
        port, _, echoed = data.partition(b":")
        self.assertEqual(echoed, payload)
        return int(port)

    def test_each_client_keeps_its_own_stable_upstream(self):
        first, second = udp(), udp()
        try:
            a1 = self.roundtrip(first, b"handshake")
            b1 = self.roundtrip(second, b"other")
            a2 = self.roundtrip(first, b"data")
            self.assertEqual(a1, a2)
            self.assertNotEqual(a1, b1)
        finally:
            first.close()
            second.close()

    def test_client_limit_drops_new_clients_until_idle_ones_expire(self):
        clients = [udp(), udp(), udp()]
        try:
            self.roundtrip(clients[0], b"one")
            self.roundtrip(clients[1], b"two")
            clients[2].sendto(b"three", self.address)
            with self.assertRaises(socket.timeout):
                clients[2].recvfrom(2048)
            self.now[0] = 120.0
            self.roundtrip(clients[2], b"three again")
        finally:
            for client in clients:
                client.close()

    def test_one_host_cannot_take_every_client_slot(self):
        limited = relay.Relay(udp(), (socket.AF_INET, self.target.getsockname()),
                              max_clients=8, max_per_host=2, clock=lambda: self.now[0])
        try:
            self.assertIsNotNone(limited._open(("192.0.2.1", 1000)))
            self.assertIsNotNone(limited._open(("192.0.2.1", 1001)))
            self.assertIsNone(limited._open(("192.0.2.1", 1002)))
            # Other players still get in.
            self.assertIsNotNone(limited._open(("192.0.2.2", 1000)))
        finally:
            limited.close()

    def test_address_parsing(self):
        self.assertEqual(relay.split_address("vpn.example.com:51820"), ("vpn.example.com", 51820))
        self.assertEqual(relay.split_address("[2001:db8::1]:443"), ("2001:db8::1", 443))
        for bad in ("vpn.example.com", "host:0", "host:70000", ":51820", "[::1]"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                relay.split_address(bad)


if __name__ == "__main__":
    unittest.main()
