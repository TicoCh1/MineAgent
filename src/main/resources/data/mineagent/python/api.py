# Python modelling API. MoreScript API behavior adapted under GPL-3.0-or-later.
# Copyright (c) 2026 Tang. Modified 2026-09-06 for explicit coordinates, bounded
# snapshots/plans, registered MineAgent tools and namespaced block-state strings.
import re
from collections import deque, Counter

def lerp(a,b,t): return a+(b-a)*t
def lerp3(x1,y1,z1,x2,y2,z2,t): return tuple(lerp(a,b,t) for a,b in zip((x1,y1,z1),(x2,y2,z2)))
def map_value(v,lo,hi,out_lo,out_hi):
    if lo==hi: raise ValueError('Cannot map a zero-width range')
    return lerp(out_lo,out_hi,(v-lo)/(hi-lo))
clamp=_clamp
deg_to_rad=math.radians
rad_to_deg=math.degrees
def sin_deg(v): return math.sin(math.radians(v))
def cos_deg(v): return math.cos(math.radians(v))
def atan2_deg(y,x): return math.degrees(math.atan2(y,x))
def distance_squared(x1,y1,z1,x2,y2,z2): return (x2-x1)**2+(y2-y1)**2+(z2-z1)**2
def distance(*v): return math.sqrt(distance_squared(*v))
def manhattan_distance(x1,y1,z1,x2,y2,z2): return abs(x2-x1)+abs(y2-y1)+abs(z2-z1)
def chebyshev_distance(x1,y1,z1,x2,y2,z2): return max(abs(x2-x1),abs(y2-y1),abs(z2-z1))
def horizontal_distance_squared(x1,y1,z1,x2,y2,z2): return (x2-x1)**2+(z2-z1)**2
def horizontal_distance(*v): return math.sqrt(horizontal_distance_squared(*v))
def rotate_x(x,y,z,cx,cy,cz,angle):
    c=cos_deg(angle); s=sin_deg(angle); return x,(y-cy)*c-(z-cz)*s+cy,(y-cy)*s+(z-cz)*c+cz
def rotate_y(x,y,z,cx,cy,cz,angle):
    c=cos_deg(angle); s=sin_deg(angle); return (x-cx)*c-(z-cz)*s+cx,y,(x-cx)*s+(z-cz)*c+cz
def rotate_z(x,y,z,cx,cy,cz,angle):
    c=cos_deg(angle); s=sin_deg(angle); return (x-cx)*c-(y-cy)*s+cx,(x-cx)*s+(y-cy)*c+cy,z
def rotate(x,y,z,cx,cy,cz,yaw,pitch): return rotate_x(*rotate_y(x,y,z,cx,cy,cz,yaw),cx,cy,cz,pitch)
def look_vector(yaw,pitch): return -sin_deg(yaw)*cos_deg(pitch),-sin_deg(pitch),cos_deg(yaw)*cos_deg(pitch)
def rgb(r,g,b): return (math.floor(_clamp(r,0,255)+.5)<<16)|(math.floor(_clamp(g,0,255)+.5)<<8)|math.floor(_clamp(b,0,255)+.5)
def unpack_rgb(value): return (value>>16)&255,(value>>8)&255,value&255
def rgb_to_hsl(r,g,b):
    h,l,s=colorsys.rgb_to_hls(*(_clamp(v,0,255)/255 for v in (r,g,b))); return h*360,s,l
def hsl_to_rgb(h,s,l): return tuple(math.floor(v*255+.5) for v in colorsys.hls_to_rgb((h%360)/360,_clamp(l),_clamp(s)))
def rgb_to_hsv(r,g,b):
    h,s,v=colorsys.rgb_to_hsv(*(_clamp(c,0,255)/255 for c in (r,g,b))); return h*360,s,v
def hsv_to_rgb(h,s,v): return tuple(math.floor(c*255+.5) for c in colorsys.hsv_to_rgb((h%360)/360,_clamp(s),_clamp(v)))
def _oklab(value):
    rgb0=[c/255 for c in unpack_rgb(value)]; r,g,b=[c/12.92 if c<=.04045 else ((c+.055)/1.055)**2.4 for c in rgb0]
    l=(.4122214708*r+.5363325363*g+.0514459929*b)**(1/3)
    m=(.2119034982*r+.6806995451*g+.1073969566*b)**(1/3)
    s=(.0883024619*r+.2817188376*g+.6299787005*b)**(1/3)
    return .2104542553*l+.793617785*m-.0040720468*s,1.9779984951*l-2.428592205*m+.4505937099*s,.0259040371*l+.7827717662*m-.808675766*s

_DIRS=((1,0,0),(-1,0,0),(0,1,0),(0,-1,0),(0,0,1),(0,0,-1))
_AIR={'minecraft:air','minecraft:cave_air','minecraft:void_air'}
_LIMIT=65536

class Modelling:
    def __init__(self,data):
        self.data=data; self.operations=[]; self.pending={}; self.staged={}; self.warnings=[]; self.opaque=False; self.seen=set(); self.solid=set(data.get("solid_states",[]))
        self.blocks={k.removeprefix('minecraft:'):k for k in data.get('catalog',{})}
    def coord(self,pos):
        if isinstance(pos,str):
            if '~' in pos: raise ValueError('Player-relative ~ coordinates are forbidden')
            if pos.startswith('@'):
                m=re.fullmatch(r'@([A-Za-z0-9_]+)([+-].+)?',pos)
                if not m or m[1].lower() not in self.data.get('anchors',{}): raise ValueError('Unknown coordinate anchor: '+pos)
                base=self.data['anchors'][m[1].lower()]; delta=(0,0,0) if not m[2] else tuple(float(v) for v in m[2].split(','))
                pos=tuple(a+b for a,b in zip(base,delta)) if len(delta)==3 else ()
            else: pos=tuple(float(v) for v in pos.split(','))
        if not isinstance(pos,(list,tuple)) or len(pos)!=3 or any(isinstance(v,bool) or not isinstance(v,(int,float)) or not math.isfinite(v) or abs(v)>30000000 for v in pos): raise ValueError('Expected three finite absolute coordinates or a named anchor')
        if any(v!=int(v) for v in pos): raise ValueError('Block coordinates must be integers; mesh vertices may be fractional')
        return tuple(int(v) for v in pos)
    def _pos(self,pos): return ','.join(str(v) for v in self.coord(pos))
    def _state(self,state):
        if not isinstance(state,str) or not re.fullmatch(r'[a-z0-9_.:-]+(?:\[[a-z0-9_=,.-]+\])?',state): raise ValueError('Use a registered block-state string, not a numeric block ID or NBT')
        base=state.split('[')[0]; base=base if ':' in base else 'minecraft:'+base
        if base not in self.data.get('catalog',{}): raise ValueError('Unknown block: '+base)
        props=dict(self.data['catalog'][base]['defaults'])
        if '[' in state:
            for part in state.split('[',1)[1][:-1].split(','):
                k,v=part.split('='); allowed=self.data['catalog'][base]['properties']
                if k not in allowed or v not in allowed[k]: raise ValueError('Invalid block property: '+part)
                props[k]=v
        return base,props
    def _canonical(self,state):
        base,p=self._state(state); return base+('['+','.join(k+'='+p[k] for k in sorted(p))+']' if p else '')
    def _flush(self):
        if self.pending:
            self._append('mineagent_set_block',{'blocks':[{'pos':self._pos(p),'block':s} for p,s in self.pending.items()]})
            self.pending={}
    def _append(self,name,args):
        if len(self.operations)>=16: raise ValueError('A Python plan may contain at most 16 operations; split the script')
        self.operations.append({'name':name,'arguments':args})
    def _queue(self,name,args):
        self._flush(); self._append(name,args); self.opaque=True
    def set_block(self,*args):
        if len(args)==2: pos,state=args
        elif len(args)==4: pos,state=args[:3],args[3]
        else: raise ValueError('set_block(pos,state) or set_block(x,y,z,state)')
        pos=self.coord(pos); state=self._canonical(state)
        if len(self.seen)>=_LIMIT and pos not in self.seen: raise ValueError('A script may stage at most 65536 unique block positions')
        self.seen.add(pos); self.pending[pos]=state
        if self.is_selected(*pos): self.staged[pos]=state
    def shape(self,shape,origin=None,**options):
        args=dict(options,shape=shape)
        if origin is not None: args['origin']=self._pos(origin)
        for key in ('pos1','pos2'):
            if key in args: args[key]=self._pos(args[key])
        self._queue('mineagent_shape_generate',args)
    def box(self,pos1,pos2,**options): self.shape('box',pos1=pos1,pos2=pos2,**options)
    def sphere(self,origin,radius,**options): self.shape('sphere',origin,parameters={'radius':radius},**options)
    def ellipsoid(self,origin,radii,**options): self.shape('sphere',origin,parameters={'radius':1},scale=list(radii),**options)
    def cylinder(self,origin,radius,height,**options): self.shape('cylinder',origin,parameters={'radius':radius,'height':height},**options)
    def surface(self,origin,mode,points,**options): self._queue('mineagent_surface_generate',dict(options,origin=self._pos(origin),mode=mode,points=points))
    def mesh(self,origin,**options): self._queue('mineagent_mesh_fit',dict(options,origin=self._pos(origin)))
    def model_import(self,origin,model_file,**options): self.mesh(origin,model_file=model_file,**options)
    def line(self,pos1,pos2,block,thickness=0): self._queue('mineagent_line',dict(pos1=self._pos(pos1),pos2=self._pos(pos2),block=block,thickness=str(thickness)))
    def curve(self,points,block,thickness=0,degree=3): self._queue('mineagent_curve',dict(points=[self._pos(p) for p in points],block=block,thickness=str(thickness),degree=str(degree)))
    def tool(self,name,**arguments):
        if name not in ('replace','move','copy','paste','stack','rotate','flip','undo','redo'): raise ValueError('Unsupported Python edit tool: '+name)
        self._queue('mineagent_'+name,arguments)
    def _read(self,x,y,z):
        if self.opaque: raise ValueError('World-dependent reads after queued geometry/region tools require a new Python call and fresh snapshot')
        p=self.coord((x,y,z)); key=self._pos(p)
        if p in self.staged: return self.staged[p]
        if key not in self.data.get('world',{}): raise ValueError('Position is outside the requested read_bounds snapshot: '+key)
        return self.data['world'][key]['state']
    def get_block_state(self,x,y,z): return self._read(x,y,z)
    def get_block(self,x,y,z): return self._read(x,y,z).split('[')[0]
    def is_selected(self,x,y,z):
        p=self.coord((x,y,z)); b=self.data['bounds']; return b.get('unrestricted',False) or all(b['min'][i]<=p[i]<=b['max'][i] for i in range(3))
    def with_block_properties(self,state,props):
        base,p=self._state(state); p.update({k:str(v).lower() for k,v in props.items()})
        return self._canonical(base+'['+','.join(k+'='+v for k,v in p.items())+']') if p else base
    def with_block_property(self,state,property):
        k,v=property.split('=',1); return self.with_block_properties(state,{k:v})
    def list_block_properties(self,state): return {k:list(v) for k,v in self.data['catalog'][self._state(state)[0]]['properties'].items()}
    def get_block_property(self,state,name): return self._state(state)[1].get(name)
    def get_block_properties(self,x,y,z): return self._state(self._read(x,y,z))[1]
    def is_solid(self,state): return self._canonical(state) in self.solid
    def is_block_tagged(self,state,tag): return (tag if ':' in tag else 'minecraft:'+tag) in self.data['catalog'][self._state(state)[0]]['tags']
    def get_block_rgb(self,state): return self.data.get('colors',{}).get(self._state(state)[0])
    def find_closest_block_to_rgb(self,value,flags=0,index=1):
        if flags!=0: raise ValueError('Axiom-specific color flag bitmasks are not portable; use palette_query filters in MineAgent')
        if not 1<=index<=16: raise ValueError('Color result index must be 1..16')
        target=_oklab(value); eligible={k:v for k,v in self.data.get('colors',{}).items() if k in self.data.get('catalog',{}) and k not in _AIR}
        ranked=sorted(eligible,key=lambda k:(sum((a-b)**2 for a,b in zip(_oklab(eligible[k]),target)),k))
        if len(ranked)<index: raise ValueError('Not enough eligible palette entries')
        return ranked[index-1]
    def _light(self,x,y,z,key):
        self._read(x,y,z)
        if self.staged: raise ValueError('Light levels require a fresh snapshot after edits')
        return self.data['world'][self._pos((x,y,z))][key]
    def get_light_level(self,x,y,z): return self._light(x,y,z,'light')
    def get_block_light_level(self,x,y,z): return self._light(x,y,z,'block_light')
    def get_sky_light_level(self,x,y,z): return self._light(x,y,z,'sky_light')
    def get_highest_block_y_at(self,x,z):
        if self.opaque or self.staged: raise ValueError('Heightmap requires a fresh snapshot after edits')
        x,unused,z=self.coord((x,0,z)); key=str(x)+','+str(z)
        if key not in self.data.get('heightmap',{}): raise ValueError('Column is outside read_bounds')
        return self.data['heightmap'][key]
    def get_neighbors(self,x,y,z,include_vertical=False):
        dirs={'n':(0,0,-1),'s':(0,0,1),'e':(1,0,0),'w':(-1,0,0),'ne':(1,0,-1),'nw':(-1,0,-1),'se':(1,0,1),'sw':(-1,0,1)}
        if include_vertical: dirs.update(u=(0,1,0),d=(0,-1,0))
        return {k:self.get_block(x+a,y+b,z+c) for k,(a,b,c) in dirs.items()}
    def infer_stair_state(self,x,y,z,block):
        b=self._state(block)[0]; n={k:v==b for k,v in self.get_neighbors(x,y,z).items()}
        for a,c,f in (('n','w','north'),('n','e','east'),('s','w','west'),('s','e','south')):
            if n[a] and n[c]: return self.with_block_properties(block,{'shape':'outer_left','facing':f})
        for a,c,f in (('n','sw','west'),('n','se','east'),('s','nw','west'),('s','ne','east'),('w','ne','north'),('w','se','south'),('e','nw','north'),('e','sw','south')):
            if n[a] and n[c]: return self.with_block_properties(block,{'shape':'straight','facing':f})
        for a,c,f in (('ne','sw','south'),('nw','se','east')):
            if n[a] and n[c]: return self.with_block_properties(block,{'shape':'inner_left','facing':f})
        if n['n'] or n['s']: return self.with_block_properties(block,{'shape':'straight','facing':'west'})
        if n['e'] or n['w']: return self.with_block_properties(block,{'shape':'straight','facing':'north'})
        return self._canonical(block)
    def get_connected_blocks(self,x,y,z,block=None):
        start=self.coord((x,y,z)); target=self.get_block(*start) if block is None else self._state(block)[0]
        if self.get_block(*start)!=target: return []
        queue=deque([start]); visited={start}; result=[]; boundary=False
        while queue:
            p=queue.popleft(); result.append(p)
            for d in _DIRS:
                n=tuple(a+b for a,b in zip(p,d)); key=self._pos(n)
                if key not in self.data.get('world',{}) and n not in self.staged: boundary=True; continue
                if n not in visited and self.get_block(*n)==target:
                    visited.add(n); queue.append(n)
                    if len(visited)>_LIMIT: raise ValueError('Connected-component limit exceeded')
        if boundary: self.warnings.append('Connected-region traversal stopped at snapshot boundary; result may be truncated.')
        return result
    def flood_fill(self,x,y,z,block):
        cells=self.get_connected_blocks(x,y,z)
        for p in cells: self.set_block(p,block)
        return len(cells)
    def _gaps(self,x1,y1,z1,x2,y2,z2,iterations,closing):
        if not 0<=iterations<=16: raise ValueError('iterations must be 0..16')
        lo=tuple(min(a,b) for a,b in zip((x1,y1,z1),(x2,y2,z2))); hi=tuple(max(a,b) for a,b in zip((x1,y1,z1),(x2,y2,z2)))
        if math.prod(b-a+1 for a,b in zip(lo,hi))>_LIMIT: raise ValueError('Morphology bounds exceed 65536 cells')
        coords=list(itertools.product(*(range(a,b+1) for a,b in zip(lo,hi)))); total=0
        def neighbors(p): return [tuple(a+b for a,b in zip(p,d)) for d in _DIRS]
        for i in range(iterations):
            grid={p:self._read(*p) for p in coords}; air={p for p,v in grid.items() if v.split('[')[0] in _AIR}
            if closing:
                fills={}
                for p in air:
                    counts=Counter(grid[n] for n in neighbors(p) if n in grid and n not in air)
                    if counts: fills[p]=min(counts,key=lambda k:(-counts[k],k))
                changes={p:v for p,v in fills.items() if not any(n in air and n not in fills for n in neighbors(p))}
            else:
                eroded={p for p in grid if p not in air and any(n not in grid or n in air for n in neighbors(p))}
                changes={p:'minecraft:air' for p in eroded if not any(n in grid and n not in air and n not in eroded for n in neighbors(p))}
            for p,v in changes.items(): self.set_block(p,v)
            total+=len(changes)
            if not changes: break
        return total
    def close_gaps(self,*args): return self._gaps(*args,True)
    def open_gaps(self,*args): return self._gaps(*args,False)
    def finish(self): self._flush(); return self.operations

# Preserve upstream spellings as Python aliases; no Lua parser/runtime is loaded.
_ALIASES={
 'getBlock':'get_block','getBlockState':'get_block_state','setBlock':'set_block','withBlockProperty':'with_block_property',
 'getHighestBlockYAt':'get_highest_block_y_at','isSolid':'is_solid','isBlockTagged':'is_block_tagged','getBlockRGB':'get_block_rgb',
 'findClosestBlockToRGB':'find_closest_block_to_rgb','getBlockProperty':'get_block_property','isSelected':'is_selected',
 'getNeighbors':'get_neighbors','inferStairState':'infer_stair_state','listBlockProperties':'list_block_properties',
 'withBlockProperties':'with_block_properties','getConnectedBlocks':'get_connected_blocks','getBlockProperties':'get_block_properties',
 'getLightLevel':'get_light_level','getBlockLightLevel':'get_block_light_level','getSkyLightLevel':'get_sky_light_level',
 'closeGaps':'close_gaps','openGaps':'open_gaps','floodFill':'flood_fill',
 'getPerlinNoise':'get_perlin_noise','getSimplexNoise':'get_simplex_noise','getWhiteNoise':'get_white_noise',
 'getFBMNoise':'get_fbm_noise','getTurbulenceNoise':'get_turbulence_noise','getRidgeNoise':'get_ridge_noise',
 'getDomainWarpNoise':'get_domain_warp_noise','getCurlNoise':'get_curl_noise','getWorleyNoise':'get_worley_noise',
 'getVoronoiEdgeNoise':'get_voronoi_edge_noise','getVoronoiEdgeJitter':'get_voronoi_edge_jitter',
 'getGaborNoise':'get_gabor_noise','getWaveletNoise':'get_wavelet_noise','getBlueNoise':'get_blue_noise',
 'getLatticeConvolutionNoise':'get_lattice_convolution_noise','getPhasorNoise':'get_phasor_noise','getPinkNoise':'get_pink_noise',
 'getMetaballNoise':'get_metaball_noise','getSplatterNoise':'get_splatter_noise',
 'rotateX':'rotate_x','rotateY':'rotate_y','rotateZ':'rotate_z','lookVector':'look_vector',
 'distanceSquared':'distance_squared','manhattanDistance':'manhattan_distance','chebyshevDistance':'chebyshev_distance',
 'horizontalDistance':'horizontal_distance','horizontalDistanceSquared':'horizontal_distance_squared',
 'degToRad':'deg_to_rad','radToDeg':'rad_to_deg','sinDeg':'sin_deg','cosDeg':'cos_deg','atan2Deg':'atan2_deg',
 'unpackRGB':'unpack_rgb','rgbToHSL':'rgb_to_hsl','hslToRGB':'hsl_to_rgb','rgbToHSV':'rgb_to_hsv','hsvToRGB':'hsv_to_rgb','map':'map_value'}
_PURE={'lerp','lerp3','clamp','rotate','distance','rgb'} | set(_ALIASES.values())
_METHODS={k for k in Modelling.__dict__ if not k.startswith('_')} - {'finish'}
