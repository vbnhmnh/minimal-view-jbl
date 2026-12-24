import struct,time,os,sys
fd=os.open('f.fifo',os.O_RDWR); f=os.fdopen(fd,'rb',0)
def rd(n):
    b=b''
    while len(b)<n: b+=f.read(n-len(b))
    return b
log=[];pcm=b'';t=time.time();clock=0
while True:
    h=rd(8); assert h[:2]==b'LS',h; n=struct.unpack('<I',h[4:])[0]; d=rd(n)
    if h[2]==2: pcm+=d; clock=max(clock,time.time())+n/176400; time.sleep(max(0,clock-time.time()))
    else: log.append((h[2],d and struct.unpack('<I',d)[0]))
    if h[2]==5 and len([x for x in log if x[0]==5])==2: break
import array; a=array.array('h',pcm); z=sum(1 for i in range(2,len(a),2) if a[i-2]<0<=a[i]); print('goi',log,'khung',len(a)//2,'dinh',max(a),'Hz',round(z/(len(a)/2/44100),1))
