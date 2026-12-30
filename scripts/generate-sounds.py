"""Creates the original alarm sounds. Pure synthesis: no samples, no recordings."""
import numpy as np, wave, sys, os
SR=44100
def t(d): return np.arange(int(SR*d))/SR
def env(n,a=.004,r=.012):
    e=np.ones(n); A=int(a*SR); R=int(r*SR); e[:A]=np.linspace(0,1,A); e[-R:]=np.linspace(1,0,R); return e
def square(f,d,h=9):
    x=t(d); y=sum(np.sin(2*np.pi*f*k*x)/k for k in range(1,h+1,2)); return y*env(len(x))
def sil(d): return np.zeros(int(SR*d))
def drive(y,g): return np.tanh(y/np.max(np.abs(y))*g)
def bell(f,d,decay,partials):
    x=t(d); y=np.zeros_like(x)
    for m,a in partials: y+=a*np.sin(2*np.pi*f*m*x)*np.exp(-x*decay*(0.6+0.4*m))
    y[:60]*=np.linspace(0,1,60); return y
def electronic():
    unit=np.concatenate([square(2093,.09),sil(.03),square(2637,.09),sil(.03),square(3136,.13),sil(.13)])
    return drive(np.concatenate([unit,unit,unit,sil(.2)]),2.6)
def classic():
    # Twin-bell clock: a hammer alternating between two bells about 22 times a second.
    d=2.4; out=np.zeros(int(SR*(d+.6))); hit=1/22; P=[(1,1),(2.32,.7),(3.9,.55),(5.2,.35)]
    for i in range(int(d/hit)):
        b=bell(1180 if i%2 else 1420,.35,9,P)*(1 if i%2 else .92); s=int(i*hit*SR); out[s:s+len(b)]+=b[:len(out)-s]
    out[-600:]*=np.linspace(1,0,600); return drive(out,4.5)
def phone():
    # Mechanical phone: two strikes groups, "ring-ring ... pause".
    P=[(1,1),(2.0,.55),(2.76,.6),(4.1,.35)]; out=np.zeros(int(SR*3.0))
    for g in (0,.62):
        for i in range(10):
            b=bell(1050 if i%2 else 1330,.5,6,P); s=int((g+i*.042)*SR); out[s:s+len(b)]+=b[:len(out)-s]
    out[-600:]*=np.linspace(1,0,600); return drive(out,6)
def emergency():
    seg=[]
    for f in (2960,2350): seg+= [square(f,.24),sil(.02)]
    beeps=np.concatenate([np.concatenate([square(3000,.07),sil(.05)]) for _ in range(5)]+[sil(.12)])
    return drive(np.concatenate(seg*3+[sil(.08),beeps]),2.8)
def confirm():
    P=[(1,1),(2,.25),(3,.08)]; out=np.zeros(int(SR*1.3))
    for f,s in ((523.25,0),(659.25,.16),(783.99,.32)):
        b=bell(f,.9,4.5,P); i=int(s*SR); out[i:i+len(b)]+=b[:len(out)-i]
    out[-800:]*=np.linspace(1,0,800); return out/np.max(np.abs(out))*.6
def save(p,y,peak):
    y=y/np.max(np.abs(y))*peak; d=(y*32767).astype('<i2')
    with wave.open(p,'wb') as w: w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR); w.writeframes(d.tobytes())
    s=np.abs(np.fft.rfft(y)); f=np.fft.rfftfreq(len(y),1/SR); dom=f[np.argmax(s)]
    band=(f>1500)&(f<5000)
    print(f"{os.path.basename(p):22} {len(y)/SR:4.2f}s peak={np.max(np.abs(y)):.2f} rms={20*np.log10(np.sqrt(np.mean(y**2))):6.1f}dBFS main={dom:6.0f}Hz 1.5-5kHz={100*np.sum(s[band]**2)/np.sum(s**2):3.0f}% ends={y[0]:.3f}/{y[-1]:.3f} {os.path.getsize(p)//1024}KB")
r=sys.argv[1]; s=sys.argv[2]
for d in (r,s): os.makedirs(d,exist_ok=True)
save(f"{r}/alarm_electronic.wav",electronic(),.98); save(f"{r}/alarm_classic.wav",classic(),.98)
save(f"{r}/alarm_telephone.wav",phone(),.98); save(f"{r}/alarm_emergency.wav",emergency(),.98); save(f"{s}/confirm.wav",confirm(),.6)
