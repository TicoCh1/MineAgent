# MoreScript noise algorithms ported to Python. Copyright (c) 2026 Tang.
# GPL-3.0-or-later. Modified 2026-09-06: bounded Python backend, no Lua/JNI.
# Floating point uses Python doubles; simplex need not be bit-identical to Rust f32.
import math
import struct
import itertools
import colorsys
import random

_MASK = (1 << 64) - 1
_MAGIC = 0x9E3779B97F4A7C15
PRIME_X = 0x5205402B9270C86F
PRIME_Y = 0x598CD327003817B5
PRIME_Z = 0x5BCC226E9FA0BACB
SEED_FLIP_3D = -0x52D547B2E96ED629
RSQUARED_3D = .75
floor_to_int = math.floor

def _hash(x, y, z, seed):
    value = struct.unpack('<Q', struct.pack('<d', x*127.1+y*311.7+z*74.7))[0]
    value = (value ^ (int(seed)*_MAGIC)) & _MASK
    value = ((value ^ (value >> 30))*0xBF58476D1CE4E5B9) & _MASK
    value = ((value ^ (value >> 27))*0x94D049BB133111EB) & _MASK
    value ^= value >> 31
    if value == 0: value = 6364136223846793005
    return (value & 0x7FFFFFFFFFFFFFFF)/float(0x7FFFFFFFFFFFFFFF)

def _cell(x, y, z, seed):
    h = ((int(x)*_MAGIC) ^ (int(y)*0xC6A4A7935BD1E995) ^ (int(z)*6364136223846793005) ^ int(seed)) & _MASK
    h ^= h >> 33
    h = (h*1442695040888963407) & _MASK
    h ^= h >> 29
    h = (h*0x6C62272E07BB0143) & _MASK
    h ^= h >> 27
    if h == 0: h = 6364136223846793005
    return tuple(((h >> i) & 65535)/65536 for i in (0,16,32))

def _grad33(x,y,z,seed):
    g = (_hash(x+.1,y,z,seed)*2-1, _hash(x,y+.1,z,seed)*2-1, _hash(x,y,z+.1,seed)*2-1)
    length = math.sqrt(sum(v*v for v in g))
    return g if length < .001 else tuple(v/length for v in g)

def _clamp(v, lo=0.0, hi=1.0): return max(lo,min(hi,v))
def _mix(a,b,t): return a+(b-a)*t

def _perlin(x,y,z,seed):
    p = (x*.1,y*.1,z*.1); base = tuple(math.floor(v) for v in p)
    f = tuple(p[i]-base[i] for i in range(3))
    smooth = tuple(v*v*v*(v*(v*6-15)+10) for v in f)
    n = {}
    for a,b,c in itertools.product((0,1), repeat=3):
        g = _grad33(base[0]+a,base[1]+b,base[2]+c,seed)
        n[a,b,c] = g[0]*(f[0]-a)+g[1]*(f[1]-b)+g[2]*(f[2]-c)
    planes = [_mix(_mix(n[0,0,c],n[1,0,c],smooth[0]),_mix(n[0,1,c],n[1,1,c],smooth[0]),smooth[1]) for c in (0,1)]
    return _mix(planes[0],planes[1],smooth[2])

_RAW_GRAD = [
            2.22474487139,       2.22474487139,      -1.0,                 0.0,
            2.22474487139,       2.22474487139,       1.0,                 0.0,
            3.0862664687972017,  1.1721513422464978,  0.0,                 0.0,
            1.1721513422464978,  3.0862664687972017,  0.0,                 0.0,
           -2.22474487139,       2.22474487139,      -1.0,                 0.0,
           -2.22474487139,       2.22474487139,       1.0,                 0.0,
           -1.1721513422464978,  3.0862664687972017,  0.0,                 0.0,
           -3.0862664687972017,  1.1721513422464978,  0.0,                 0.0,
           -1.0,                -2.22474487139,      -2.22474487139,       0.0,
            1.0,                -2.22474487139,      -2.22474487139,       0.0,
            0.0,                -3.0862664687972017, -1.1721513422464978,  0.0,
            0.0,                -1.1721513422464978, -3.0862664687972017,  0.0,
           -1.0,                -2.22474487139,       2.22474487139,       0.0,
            1.0,                -2.22474487139,       2.22474487139,       0.0,
            0.0,                -1.1721513422464978,  3.0862664687972017,  0.0,
            0.0,                -3.0862664687972017,  1.1721513422464978,  0.0,
           -2.22474487139,      -2.22474487139,      -1.0,                 0.0,
           -2.22474487139,      -2.22474487139,       1.0,                 0.0,
           -3.0862664687972017, -1.1721513422464978,  0.0,                 0.0,
           -1.1721513422464978, -3.0862664687972017,  0.0,                 0.0,
           -2.22474487139,      -1.0,                -2.22474487139,       0.0,
           -2.22474487139,       1.0,                -2.22474487139,       0.0,
           -1.1721513422464978,  0.0,                -3.0862664687972017,  0.0,
           -3.0862664687972017,  0.0,                -1.1721513422464978,  0.0,
           -2.22474487139,      -1.0,                 2.22474487139,       0.0,
           -2.22474487139,       1.0,                 2.22474487139,       0.0,
           -3.0862664687972017,  0.0,                 1.1721513422464978,  0.0,
           -1.1721513422464978,  0.0,                 3.0862664687972017,  0.0,
           -1.0,                 2.22474487139,      -2.22474487139,       0.0,
            1.0,                 2.22474487139,      -2.22474487139,       0.0,
            0.0,                 1.1721513422464978, -3.0862664687972017,  0.0,
            0.0,                 3.0862664687972017, -1.1721513422464978,  0.0,
           -1.0,                 2.22474487139,       2.22474487139,       0.0,
            1.0,                 2.22474487139,       2.22474487139,       0.0,
            0.0,                 3.0862664687972017,  1.1721513422464978,  0.0,
            0.0,                 1.1721513422464978,  3.0862664687972017,  0.0,
            2.22474487139,      -2.22474487139,      -1.0,                 0.0,
            2.22474487139,      -2.22474487139,       1.0,                 0.0,
            1.1721513422464978, -3.0862664687972017,  0.0,                 0.0,
            3.0862664687972017, -1.1721513422464978,  0.0,                 0.0,
            2.22474487139,      -1.0,                -2.22474487139,       0.0,
            2.22474487139,       1.0,                -2.22474487139,       0.0,
            3.0862664687972017,  0.0,                -1.1721513422464978,  0.0,
            1.1721513422464978,  0.0,                -3.0862664687972017,  0.0,
            2.22474487139,      -1.0,                 2.22474487139,       0.0,
            2.22474487139,       1.0,                 2.22474487139,       0.0,
            1.1721513422464978,  0.0,                 3.0862664687972017,  0.0,
            3.0862664687972017,  0.0,                 1.1721513422464978,  0.0,
        ]
_GRAD = [_RAW_GRAD[i % 192]/.2781926117527186 for i in range(1024)]
def grad(seed,x,y,z,dx,dy,dz):
    h = ((int(seed)^int(x)^int(y)^int(z))*0x53A3F72DEEC546F5) & _MASK
    h ^= h >> 58
    i = h & 1020
    return _GRAD[i]*dx+_GRAD[i|1]*dy+_GRAD[i|2]*dz

def _simplex_base(seed, xr, yr, zr):
    xrb = floor_to_int(xr)
    yrb = floor_to_int(yr)
    zrb = floor_to_int(zr)
    xi = (xr - xrb)
    yi = (yr - yrb)
    zi = (zr - zrb)
    xrbp = xrb * PRIME_X
    yrbp = yrb * PRIME_Y
    zrbp = zrb * PRIME_Z
    seed2 = seed ^ SEED_FLIP_3D
    xn = int(-0.5 - xi)
    yn = int(-0.5 - yi)
    zn = int(-0.5 - zi)
    x0 = xi + xn
    y0 = yi + yn
    z0 = zi + zn
    a0 = RSQUARED_3D - x0 * x0 - y0 * y0 - z0 * z0
    value = (a0 * a0) * (a0 * a0) * grad(seed, xrbp + (xn & PRIME_X), yrbp + (yn & PRIME_Y), zrbp + (zn & PRIME_Z), x0, y0, z0)
    x1 = xi - 0.5
    y1 = yi - 0.5
    z1 = zi - 0.5
    a1 = RSQUARED_3D - x1 * x1 - y1 * y1 - z1 * z1
    value += (a1 * a1) * (a1 * a1) * grad(seed2, xrbp + PRIME_X, yrbp + PRIME_Y, zrbp + PRIME_Z, x1, y1, z1)
    xaf0 = ((xn | 1) << 1) * x1
    yaf0 = ((yn | 1) << 1) * y1
    zaf0 = ((zn | 1) << 1) * z1
    xaf1 = (-2 - (xn << 2)) * x1 - 1.0
    yaf1 = (-2 - (yn << 2)) * y1 - 1.0
    zaf1 = (-2 - (zn << 2)) * z1 - 1.0
    skip5 = False
    a2 = xaf0 + a0
    if a2 > 0.0:
        x2 = x0 - (xn | 1)
        y2 = y0
        z2 = z0
        value += (a2 * a2) * (a2 * a2) * grad(seed, xrbp + (~xn & PRIME_X), yrbp + (yn & PRIME_Y), zrbp + (zn & PRIME_Z), x2, y2, z2)
    else:
        a3 = yaf0 + zaf0 + a0
        if a3 > 0.0:
            x3 = x0
            y3 = y0 - (yn | 1)
            z3 = z0 - (zn | 1)
            value += (a3 * a3) * (a3 * a3) * grad(seed, xrbp + (xn & PRIME_X), yrbp + (~yn & PRIME_Y), zrbp + (~zn & PRIME_Z), x3, y3, z3)
        a4 = xaf1 + a1
        if a4 > 0.0:
            x4 = (xn | 1) + x1
            y4 = y1
            z4 = z1
            value += (a4 * a4) * (a4 * a4) * grad(seed2, xrbp + (xn & ((PRIME_X * 2))), yrbp + PRIME_Y, zrbp + PRIME_Z, x4, y4, z4)
            skip5 = True
    skip9 = False
    a6 = yaf0 + a0
    if a6 > 0.0:
        x6 = x0
        y6 = y0 - (yn | 1)
        z6 = z0
        value += (a6 * a6) * (a6 * a6) * grad(seed, xrbp + (xn & PRIME_X), yrbp + (~yn & PRIME_Y), zrbp + (zn & PRIME_Z), x6, y6, z6)
    else:
        a7 = xaf0 + zaf0 + a0
        if a7 > 0.0:
            x7 = x0 - (xn | 1)
            y7 = y0
            z7 = z0 - (zn | 1)
            value += (a7 * a7) * (a7 * a7) * grad(seed, xrbp + (~xn & PRIME_X), yrbp + (yn & PRIME_Y), zrbp + (~zn & PRIME_Z), x7, y7, z7)
        a8 = yaf1 + a1
        if a8 > 0.0:
            x8 = x1
            y8 = (yn | 1) + y1
            z8 = z1
            value += (a8 * a8) * (a8 * a8) * grad(seed2, xrbp + PRIME_X, yrbp + (yn & ((PRIME_Y * 2))), zrbp + PRIME_Z, x8, y8, z8)
            skip9 = True
    skip_d = False
    aa = zaf0 + a0
    if aa > 0.0:
        xa = x0
        ya = y0
        za = z0 - (zn | 1)
        value += (aa * aa) * (aa * aa) * grad(seed, xrbp + (xn & PRIME_X), yrbp + (yn & PRIME_Y), zrbp + (~zn & PRIME_Z), xa, ya, za)
    else:
        ab = xaf0 + yaf0 + a0
        if ab > 0.0:
            xb = x0 - (xn | 1)
            yb = y0 - (yn | 1)
            zb = z0
            value += (ab * ab) * (ab * ab) * grad(seed, xrbp + (~xn & PRIME_X), yrbp + (~yn & PRIME_Y), zrbp + (zn & PRIME_Z), xb, yb, zb)
        ac = zaf1 + a1
        if ac > 0.0:
            xc = x1
            yc = y1
            zc = (zn | 1) + z1
            value += (ac * ac) * (ac * ac) * grad(seed2, xrbp + PRIME_X, yrbp + PRIME_Y, zrbp + (zn & ((PRIME_Z * 2))), xc, yc, zc)
            skip_d = True
    if not skip5:
        a5 = yaf1 + zaf1 + a1
        if a5 > 0.0:
            x5 = x1
            y5 = (yn | 1) + y1
            z5 = (zn | 1) + z1
            value += (a5 * a5) * (a5 * a5) * grad(seed2, xrbp + PRIME_X, yrbp + (yn & ((PRIME_Y * 2))), zrbp + (zn & ((PRIME_Z * 2))), x5, y5, z5)
    if not skip9:
        a9 = xaf1 + zaf1 + a1
        if a9 > 0.0:
            x9 = (xn | 1) + x1
            y9 = y1
            z9 = (zn | 1) + z1
            value += (a9 * a9) * (a9 * a9) * grad(seed2, xrbp + (xn & ((PRIME_X * 2))), yrbp + PRIME_Y, zrbp + (zn & ((PRIME_Z * 2))), x9, y9, z9)
    if not skip_d:
        ad = xaf1 + yaf1 + a1
        if ad > 0.0:
            xd = (xn | 1) + x1
            yd = (yn | 1) + y1
            zd = z1
            value += (ad * ad) * (ad * ad) * grad(seed2, xrbp + (xn & ((PRIME_X * 2))), yrbp + (yn & ((PRIME_Y * 2))), zrbp + PRIME_Z, xd, yd, zd)
    return value


def get_simplex_noise(x,y,z,seed):
    s=(x+y)*-.21132486540518713; zz=z*.577350269189626
    return _simplex_base(int(seed),x+s+zz,y+s+zz,-(x+y)*.577350269189626+zz)*.5+.5

def get_perlin_noise(x,y,z,seed): return _perlin(x,y,z,seed)*.5+.5
def get_white_noise(x,y,z,seed): return _hash(x,y,z,seed)

def _cells(x,y,z,seed,radius=1,jitter=1,edge=False):
    base=tuple(math.floor(v) for v in (x,y,z)); f=tuple(v-b for v,b in zip((x,y,z),base))
    for dx,dy,dz in itertools.product(range(-radius,radius+1),repeat=3):
        h=_cell(base[0]+dx,base[1]+dy,base[2]+dz,seed)
        yield tuple(d+(v*2-1 if edge else v)*jitter-frac for d,v,frac in zip((dx,dy,dz),h,f))

def get_worley_noise(x,y,z,seed,frequency=1,w1=1,w2=.5,w3=.25,jitter=1):
    ds=sorted(math.sqrt(sum(v*v for v in p)) for p in _cells(x*frequency,y*frequency,z*frequency,seed,jitter=jitter))
    total=w1+w2+w3
    return ds[0] if total==0 else (ds[0]*w1+ds[1]*w2+ds[2]*w3)/total

def get_voronoi_edge_jitter(x,y,z,seed,jitter=1):
    ds=sorted(math.sqrt(sum(v*v for v in p)) for p in _cells(x,y,z,seed,jitter=jitter,edge=True))
    return _clamp(ds[1]-ds[0])
get_voronoi_edge_noise=get_voronoi_edge_jitter

def _noise(kind,x,y,z,seed):
    fns=(get_perlin_noise,get_simplex_noise,get_white_noise,get_worley_noise)
    if kind not in range(4): raise ValueError('noise_type must be 0=Perlin,1=Simplex,2=White,3=Worley')
    return fns[kind](x,y,z,seed)

def _fbm(x,y,z,seed,noise_type,octaves,persistence,lacunarity,style):
    total=weight=0; amp=freq=1
    for i in range(max(1,min(12,int(octaves)))):
        n=_noise(noise_type,x*freq,y*freq,z*freq,(int(seed)+i*_MAGIC)&_MASK)
        v=abs(n*2-1) if style==1 else 1-abs(n*2-1) if style==2 else n
        total+=v*amp; weight+=amp; amp*=persistence; freq*=lacunarity
    return _clamp(total/weight if weight else .5)
def get_fbm_noise(x,y,z,seed,noise_type=1,octaves=4,persistence=.5,lacunarity=2): return _fbm(x,y,z,seed,noise_type,octaves,persistence,lacunarity,0)
def get_turbulence_noise(x,y,z,seed,noise_type=1,octaves=4,persistence=.5,lacunarity=2): return _fbm(x,y,z,seed,noise_type,octaves,persistence,lacunarity,1)
def get_ridge_noise(x,y,z,seed,noise_type=1,octaves=4,persistence=.5,lacunarity=2): return _fbm(x,y,z,seed,noise_type,octaves,persistence,lacunarity,2)
def get_domain_warp_noise(x,y,z,seed,noise_type=1,frequency=1,strength=1):
    s=(int(seed)*_MAGIC)&_MASK; f=frequency
    return _noise(noise_type,x*f+_noise(noise_type,y*f,z*f,x*f,s+1)*strength,y*f+_noise(noise_type,z*f,x*f,y*f,s+2)*strength,z*f+_noise(noise_type,x*f,y*f,z*f,s+3)*strength,s)
def get_curl_noise(x,y,z,seed,noise_type=1,frequency=1):
    p=[x,y,z]; diff=[]; s=(int(seed)*_MAGIC)&_MASK
    for i in range(3):
        a=p.copy(); b=p.copy(); a[i]+=.01; b[i]-=.01
        diff.append(_noise(noise_type,*(v*frequency for v in b),s)-_noise(noise_type,*(v*frequency for v in a),s))
    v=(diff[1]-diff[2],diff[2]-diff[0],diff[0]-diff[1]); length=max(.001,math.sqrt(sum(c*c for c in v)))
    return tuple(c/length for c in v)
def get_gabor_noise(x,y,z,seed,frequency=1,anisotropy=1,direction=0,kernel_width=1):
    if kernel_width<=0: raise ValueError('kernel_width must be positive')
    total=weight=0
    for sx,sy,sz in _cells(x*frequency,y*frequency,z*frequency,seed):
        w=math.exp(-(sx*sx*anisotropy+sy*sy+sz*sz)/(2*kernel_width*kernel_width))
        total+=w*math.cos((sx*math.cos(direction)+sz*math.sin(direction))*2*math.pi); weight+=w
    return _clamp(total/weight*.5+.5) if weight else .5

def _bspline(t):
    t=abs(t)
    return t*t*(t*.5-1)+2/3 if t<1 else (2-t)**3/6 if t<2 else 0

def get_wavelet_noise(x,y,z,seed,octaves=4,persistence=.5,lacunarity=2):
    total=weight=0; amp=freq=1
    for i in range(max(1,min(12,int(octaves)))):
        p=(x*freq,y*freq,z*freq); b=tuple(math.floor(v) for v in p); f=tuple(v-u for v,u in zip(p,b)); val=0
        for dx,dy,dz in itertools.product(range(-1,3),repeat=3):
            h=_cell(b[0]+dx,b[1]+dy,b[2]+dz,int(seed)+i*_MAGIC)[0]
            val+=h*_bspline(f[0]-dx)*_bspline(f[1]-dy)*_bspline(f[2]-dz)
        total+=val*amp; weight+=amp; amp*=persistence; freq*=lacunarity
    return _clamp(total/weight,-1,1) if weight else .5

def get_blue_noise(x,y,z,seed,radius=1):
    radius=radius if radius>0 else 1
    best=min(math.sqrt(sum(v*v for v in p)) for p in _cells(x,y,z,seed,radius=2))
    return _clamp(1-best/(radius*.5))
def get_lattice_convolution_noise(x,y,z,seed,cell_size=4,kernel_radius=1,kernel_count=3):
    if kernel_radius<=0 or kernel_radius>4 or not 1<=kernel_count<=32: raise ValueError('kernel_radius must be (0,4], kernel_count 1..32')
    cell_size=cell_size if cell_size>0 else 4; p=(x/cell_size,y/cell_size,z/cell_size); b=tuple(math.floor(v) for v in p); f=tuple(v-u for v,u in zip(p,b)); total=weight=0; r=math.ceil(kernel_radius)
    for dx,dy,dz in itertools.product(range(-r,r+1),repeat=3):
        for k in range(kernel_count):
            h=_cell(b[0]+dx,b[1]+dy,b[2]+dz,int(seed)+k)
            d2=sum((frac-(d+v*2-1))**2 for frac,d,v in zip(f,(dx,dy,dz),h))
            w=math.exp(-d2/(2*kernel_radius*kernel_radius)); n=_cell(b[0]+dx,b[1]+dy,b[2]+dz,int(seed)+k+12345)[0]
            total+=n*w; weight+=w
    return _clamp(total/weight*.5+.5) if weight else .5

def get_phasor_noise(x,y,z,seed,count=4,frequency=1,anisotropy=1,spiral=0):
    count=max(1,min(20,int(count))); re=im=0
    for i in range(count):
        f=frequency*(i+1); h=_cell(math.floor(x*f),math.floor(y*f),math.floor(z*f),int(seed)+i)[0]
        phase=(x*f+y*anisotropy*f+z*f+h*2*math.pi+spiral*i)*2*math.pi; a=1/math.sqrt(i+1)
        re+=math.cos(phase)*a; im+=math.sin(phase)*a
    return _clamp(math.hypot(re,im)/math.sqrt(count))
def get_pink_noise(x,y,z,seed,beta=1):
    total=weight=0
    for o in range(8):
        f=2**o; amp=1/f**beta; total+=_hash(x*f,y*f,z*f,int(seed)+o*1234567)*amp; weight+=amp
    return _clamp(total/weight)

# Upstream delegates these two functions to closed Axiom classes. These are explicit
# MineAgent implementations (seeded compact-support fields), not claimed numeric ports.
def get_metaball_noise(x,y,z,seed,range=1,jitter=1):
    radius=float(range)
    if not 0<radius<=4: raise ValueError('metaball range must be (0,4]')
    return _clamp(sum(max(0,1-sum(v*v for v in p)/(radius*radius))**2 for p in _cells(x,y,z,seed,math.ceil(radius),jitter)))
def get_splatter_noise(x,y,z,seed):
    return _clamp(get_metaball_noise(x,y,z,seed,.65,1)*1.5)
