"""Loopback-only protocol 774 receivers. Measure arrival of full 64-part bundles, not TCP reads."""

import argparse, json, multiprocessing as mp, select, socket, statistics, struct, time, uuid, zlib


def vi(n):
    return bytes([n]) if n < 128 else bytes([128 | n & 127]) + vi(n >> 7)


def read(b, i=0):
    if b[i] < 128:
        return b[i], i + 1
    n = 0
    for j in range(5):
        x = b[i + j]
        n |= (x & 127) << (7 * j)
        if x < 128:
            return n, i + j + 1
    raise ValueError("invalid VarInt")


def string(s):
    return vi(len(s)) + s.encode()


def console(s):
    with open("commands", "w") as f:
        print(s, file=f)


class Client:
    def __init__(self, i, layout):
        self.s = socket.create_connection(("127.0.0.1", 25987), 5)
        self.name = "Load%03d" % i
        self.group = (
            "near"
            if layout == "near" or i % 4 == 0
            else ("mid" if i % 4 == 1 else "far")
        )
        self.state = "login"
        self.compressed = False
        self.buf = b""
        self.ids = set()
        self.bundle = None
        self.groups = {}
        self.times = []
        self.motion_packets = 0
        self.deadline = 0
        self.amount = self.updates = 0
        self.confirmed = False
        self.send(0, vi(774) + string("localhost") + struct.pack(">H", 25987) + vi(2))
        self.send(0, string(self.name) + uuid.uuid4().bytes)

    def send(self, n, data=b""):
        body = vi(n) + data
        if self.compressed:
            body = b"\0" + body
        self.s.sendall(vi(len(body)) + body)

    def handle(self, p):
        n, i = read(p)
        if self.state == "login":
            if n == 3:
                self.compressed = True
            if n == 2:
                self.send(3)
                self.state = "config"
                self.send(0, string("en_us") + bytes([8, 0, 1, 127, 1, 0, 1, 0]))
            if n == 0:
                raise ValueError(p[:120])
        elif self.state == "config":
            if n == 14:
                self.send(7, vi(0))
            if n == 4:
                self.send(4, p[i:])
            if n == 5:
                self.send(5, p[i:])
            if n == 3:
                self.send(3)
                self.state = "play"
            if n == 2:
                raise ValueError(p[:120])
        elif n == 0:
            if self.bundle is None:
                self.bundle = []
            else:
                if self.bundle:
                    key = self.bundle[0]
                    if len(self.bundle) != 64 or len(set(self.bundle)) != 64:
                        raise ValueError(
                            ("incomplete stress64 bundle", len(self.bundle))
                        )
                    self.groups.setdefault(key, []).append(time.monotonic())
                self.bundle = None
        elif n == 0x46:
            tid, k = read(p, i)
            self.send(0, vi(tid))
            self.send(0x1D, p[k : k + 24] + b"\0")
            if not self.confirmed:
                self.confirmed = True
                dist = dict(near=8, mid=40, far=55)[self.group]
                console("tp %s 0.5 100 %s.5 180 0" % (self.name, dist))
        elif n == 0x2B:
            self.send(0x1B, p[i:])
        elif n == 0x3B:
            self.send(0x2C, p[i:])
        elif n == 0x0B:
            self.send(0x0A, struct.pack(">f", 8))
        elif n == 0x20:
            raise ValueError(p[:140])
        elif n == 1:
            eid, k = read(p, i)
            if read(p, k + 16)[0] == 72:
                self.ids.add(eid)

        elif n == 0x4B:
            count, k = read(p, i)
            for _ in range(count):
                eid, k = read(p, k)
                self.ids.discard(eid)
        elif n == 0x6F:
            self.times.append(time.monotonic() - struct.unpack_from(">q", p, i)[0] / 20)
        elif n in (0x23, 0x33, 0x34, 0x36, 0x7B):
            if read(p, i)[0] in self.ids:
                self.motion_packets += 1
        elif n == 0x61 and len(p) > 12:  # Ignore duration-only metadata.
            eid, _ = read(p, i)
            if eid in self.ids:
                self.updates += 1
                if self.bundle is None:
                    raise ValueError("unbundled transform")
                self.bundle.append(eid)

    def recv(self, mbps):
        data = self.s.recv(8192 if mbps else 262144)
        if mbps:
            self.deadline = max(self.deadline, time.monotonic() - 0.02) + len(
                data
            ) * 8 / (mbps * 1e6)
        if not data:
            raise EOFError(self.name)
        self.amount += len(data)
        b = self.buf + data
        i = 0
        while i < len(b):
            try:
                size, k = read(b, i)
            except IndexError:
                break
            if k + size > len(b):
                break
            end = k + size
            if self.compressed:
                length, k = read(b, k)
                if length:
                    self.handle(zlib.decompress(b[k:end]))
                else:
                    self.handle(b[k:end])
            else:
                self.handle(b[k:end])
            i = end
        self.buf = b[i:]


def worker(ids, args, begin, q):
    clients = {}
    now = time.monotonic
    reset = False
    while now() < begin + args.seconds:
        if ids and now() >= args.start + ids[0] * 0.16:
            c = Client(ids.pop(0), args.layout)
            clients[c.s] = c
        if now() >= begin and not reset:
            reset = True
            for c in clients.values():
                if len(c.ids) != args.parts:
                    raise ValueError((c.name, len(c.ids)))
                c.groups.clear()
                c.times.clear()
                c.motion_packets = 0
                c.amount = c.updates = 0
        rate = args.mbps if reset else 0
        due = [s for s, c in clients.items() if c.deadline <= now()]
        for s in select.select(due, [], [], 0.002 if rate else 0.015)[0]:
            clients[s].recv(rate)
    for c in clients.values():
        if len(c.groups) * 64 != args.parts:
            raise ValueError((c.name, "missing rigs", len(c.groups)))
        q.put(
            (
                c.name,
                c.group,
                len(c.ids),
                c.amount,
                c.updates,
                c.motion_packets,
                c.times,
                list(c.groups.values()),
            )
        )
        c.s.close()


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("players", type=int, choices=range(1, 65))
    p.add_argument("layout", choices=["near", "mixed"])
    p.add_argument("--seconds", type=int, default=18)
    p.add_argument(
        "--mbps",
        type=float,
        default=0,
        help="Per-client reader limit during measurement",
    )
    p.add_argument("--parts", type=int, default=512)
    a = p.parse_args()
    if not 3 <= a.seconds <= 60 or not 0 <= a.mbps <= 100:
        p.error("invalid measurement bounds")
    q = mp.Queue()
    a.start = time.monotonic() + 0.2
    begin = a.start + a.players * 0.16 + 6
    count = min(5, a.players)
    jobs = [
        mp.Process(target=worker, args=(list(range(i, a.players, count)), a, begin, q))
        for i in range(count)
    ]
    for j in jobs:
        j.start()
    time.sleep(max(0, begin + a.seconds - 0.8 - time.monotonic()))
    console("mspt")
    data = []
    for _ in range(a.players):
        data.append(q.get(timeout=6))
    for j in jobs:
        j.join(3)
    for g in ("near", "mid", "far"):
        rows = [r for r in data if r[1] == g]
        if not rows:
            continue
        gaps = sorted(
            round(1000 * (v - u), 2)
            for *_, groups in rows
            for frames in groups
            for u, v in zip(frames, frames[1:])
        )
        print(
            json.dumps(
                dict(
                    group=g,
                    clients=len(rows),
                    parts=sorted(set(r[2] for r in rows)),
                    mbps=round(sum(r[3] for r in rows) * 8 / a.seconds / 1e6, 3),
                    metadata=sum(r[4] for r in rows),
                    motion_packets=sum(r[5] for r in rows),
                    hz=round(
                        statistics.mean(len(v) for r in rows for v in r[-1])
                        / a.seconds,
                        2,
                    ),
                    drift_ms=[
                        round((t[-1] - t[0]) * 1000) if len(t) > 1 else None
                        for *_, t, _frames in rows
                    ],
                    p50=gaps[len(gaps) // 2],
                    p95=gaps[int(0.95 * len(gaps))],
                    p99=gaps[int(0.99 * len(gaps))],
                    worst=gaps[-1],
                    over250=sum(v > 250 for v in gaps),
                    over500=sum(v > 500 for v in gaps),
                )
            )
        )
