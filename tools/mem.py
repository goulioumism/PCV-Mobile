import sys, os, struct, json
sys.path.insert(0, os.path.dirname(__file__))
from pcap import usb_packets

# Correct framing: route u32, cmd u16, len u16 (= 4 + payload), first report carries 56 payload bytes, continuation 60.
def messages(path):
    pend = {}; t0 = None
    for ts, irp, info, bus, dev, ep, xfer, st, pl, hdr in usb_packets(path):
        if xfer != 1 or len(pl) != 64: continue
        if t0 is None: t0 = ts
        d = 'IN' if ep & 0x80 else 'OUT'
        route = struct.unpack_from('<I', pl, 0)[0]
        p = pend.get(d)
        if p and p['route'] == route and len(p['data']) < p['need']:
            p['data'] += pl[4:4 + min(60, p['need'] - len(p['data']))]
        else:
            cmd, ln = struct.unpack_from('<HH', pl, 4)
            need = max(0, ln - 4)
            p = {'route': route, 'cmd': cmd, 'need': need, 'data': pl[8:8 + min(56, need)], 't': (ts - t0) / 1e6}
            pend[d] = p
        if len(p['data']) >= p['need']:
            yield d, p['t'], p['route'], p['cmd'], bytes(p['data'])
            pend[d] = None

if __name__ == '__main__':
    path = sys.argv[1]
    reqs = {}
    log = []
    for d, t, r, c, data in messages(path):
        if c in (0x2102,): continue
        if d == 'OUT':
            reqs[r] = (t, c, data)
            if c not in (3, 6, 5, 0xea):
                log.append(f'{t:8.3f} OUT c={c:04x} {data.hex(" ")}')
        else:
            q = reqs.pop(r, None)
            if q is None:
                log.append(f'{t:8.3f} IN unmatched c={c:04x} {data.hex(" ")}'); continue
            qt, qc, qd = q
            if qc in (3, 6):
                addr, cnt = struct.unpack_from('<IH', qd)
                log.append(f'{qt:8.3f} READ{"F" if qc == 3 else "X"} {addr:05x} n={cnt:3d} st={data[0]:02x} | {data[1:1+40].hex(" ")}')
            elif qc in (5, 0xea):
                pass
            else:
                log.append(f'{t:8.3f} IN  c={c:04x} {data.hex(" ")}')
    print('\n'.join(log))
