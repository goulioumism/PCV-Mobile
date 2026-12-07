import struct, sys, collections

def blocks(path):
    data = open(path, 'rb').read()
    off = 0
    while off + 12 <= len(data):
        btype, blen = struct.unpack_from('<II', data, off)
        if blen < 12: break
        yield btype, data[off+8:off+blen-4]
        off += blen

def usb_packets(path):
    """Yield (ts, irp_id, info, endpoint, transfer, status, payload) from USBPcap."""
    for btype, body in blocks(path):
        if btype == 6:  # EPB
            iface, tsh, tsl, caplen, origlen = struct.unpack_from('<IIIII', body, 0)
            pkt = body[20:20+caplen]
        elif btype == 3:
            pkt = body[4:]
        else:
            continue
        if len(pkt) < 27: continue
        hlen, irp, status, func, info, bus, dev, ep, xfer, dlen = struct.unpack_from('<HQIHBHHBBI', pkt, 0)
        ts = (tsh << 32 | tsl) if btype == 6 else 0
        yield ts, irp, info, bus, dev, ep, xfer, status, pkt[hlen:hlen+dlen], pkt[:hlen]

if __name__ == '__main__':
    c = collections.Counter()
    for ts, irp, info, bus, dev, ep, xfer, st, pl, hdr in usb_packets(sys.argv[1]):
        c[(bus, dev, hex(ep), xfer, info & 1, len(pl))] += 1
    for k, v in sorted(c.items()): print(k, v)
