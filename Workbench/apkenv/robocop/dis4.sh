cd "$(dirname "$0")"
str() { python3 - "$1" <<'PY'
import sys,struct
data=open("apkenv","rb").read()
# map vaddr->offset via program headers
import subprocess
a=int(sys.argv[1],16)
e_phoff=struct.unpack_from("<I",data,0x1c)[0]; n=struct.unpack_from("<H",data,0x2c)[0]
for i in range(n):
    t,off,va,pa,fs,ms,fl,al=struct.unpack_from("<8I",data,e_phoff+32*i)
    if t==1 and va<=a<va+fs:
        o=off+a-va; print(hex(a), data[o:data.index(b"\0",o)].decode("latin1")); break
PY
}
word() { python3 -c "
import struct,sys;d=open('apkenv','rb').read()
a=int('$1',16)
ph=struct.unpack_from('<I',d,0x1c)[0];n=struct.unpack_from('<H',d,0x2c)[0]
for i in range(n):
  t,off,va,pa,fs,ms,fl,al=struct.unpack_from('<8I',d,ph+32*i)
  if t==1 and va<=a<va+fs: print(hex(struct.unpack_from('<I',d,off+a-va)[0]))"; }
w=$(word 6dba8); str $(printf %x $((w + 0x6d4d4)))
# what branches to 6d4b0?
arm-linux-gnueabi-objdump -d --start-address=0x6cb78 --stop-address=0x6de60 apkenv | grep -E "6d4b0 <" 
