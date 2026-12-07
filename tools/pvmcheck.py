import sys, os, struct
sys.path.insert(0, os.path.dirname(__file__))
from mem import messages

cap, pvm = sys.argv[1], sys.argv[2]
fram, flash = {}, {}
reqs = {}
for d, t, r, c, data in messages(cap):
    if d == 'OUT' and c in (3, 6): reqs[r] = (c, data)
    elif d == 'IN' and r in reqs:
        qc, qd = reqs.pop(r); addr, cnt = struct.unpack_from('<IH', qd)
        if data[0] == 0 and len(data) == cnt + 1:
            m = fram if qc == 3 else flash
            for i, b in enumerate(data[1:]): m[addr + i] = b

def rd(m, a, n): return bytes(m.get(a + i, 0xEE) for i in range(n))
p = open(pvm, 'rb').read()
ver, f4, tl, nlen, noff = struct.unpack_from('<5I', p, 0)
print('hdr', ver, hex(f4), hex(tl), hex(nlen), hex(noff))
cnt, lst = struct.unpack_from('<II', p, tl)
print('tables', cnt, hex(lst))
dcnt, dlst = struct.unpack_from('<II', bytes(rd(fram, 0x6000, 8)), 0)
for i in range(cnt):
    tid, xa, ya, da = struct.unpack_from('<4I', p, lst + 16 * i)
    did, dxa, dya, dda = struct.unpack_from('<4I', rd(fram, (dlst & 0x7fffffff) + 16 * i, 16), 0)
    xa_, ya_, da_ = xa & 0x7fffffff, ya & 0x7fffffff, da & 0x7fffffff
    xn, yn = p[xa_], p[ya_]
    size = xn * yn
    pdata = p[da_:da_ + size]
    ddata = rd(fram, dda & 0x7fffffff, size)
    pxa = p[xa_:xa_ + 196]; dx = rd(fram, dxa & 0x7fffffff, 196)
    pya = p[ya_:ya_ + 196]; dy = rd(fram, dya & 0x7fffffff, 196)
    print(f'{tid:08x} dev {did:08x} x {xa:08x}/{dxa:08x} ch {p[xa_+1]:02x} n{xn} y ch {p[ya_+1]:02x} n{yn} data {da:08x}/{dda:08x} '
          f'axisX={pxa == dx} axisY={pya == dy} data={pdata == ddata}')
print('notes', p[noff:noff + nlen] == rd(fram, 0x7800, 256))
a, b = p[noff:noff + nlen], rd(fram, 0x7800, 256)
for i in range(0, 256, 32):
    if a[i:i+32] != b[i:i+32]: print(' pvm', hex(i), a[i:i+32].hex(), '\n dev', hex(i), b[i:i+32].hex())
print('0x14', p[0x14:0x1f].hex(), 'flash7018', rd(flash, 0x7018, 11).hex())
print('0x1f', p[0x1f:0x2e].hex(), 'fram6a3c', rd(fram, 0x6a3c, 15).hex())
print('0x2e', p[0x2e:0x30].hex())
print('flash20000', rd(flash, 0x20000, 22).hex())
