import struct,time,os,sys
f=os.fdopen(os.open('f.fifo',os.O_RDWR),'rb',0); clock=0; end=time.time()+float(sys.argv[1])
def rd(n):
    b=b''
    while len(b)<n: b+=f.read(n-len(b))
    return b
while time.time()<end:
    h=rd(8); n=struct.unpack('<I',h[4:])[0]; rd(n)
    if h[2]==2: clock=max(clock,time.time())+n/176400; time.sleep(max(0,clock-time.time()))
