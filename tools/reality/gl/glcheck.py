# Checks the reality shaders (RealityGl.kt) with glslangValidator; prep.py exports them for the WebGL harness.
import os,re,subprocess,sys,tempfile
ROOT=os.path.join(os.path.dirname(os.path.abspath(__file__)),"..","..","..")
src=open(os.path.join(ROOT,'app/src/main/java/app/kite/probe/ui/RealityGl.kt')).read()
rig=open(os.path.join(ROOT,'app/src/main/java/app/kite/probe/domain/usecase/QuadRig.kt')).read()
consts=dict(re.findall(r'const val (\w+) = ([\d.]+)f',rig))
ww=dict(re.findall(r'const val (\w+) = ([\d.]+)f',open(os.path.join(ROOT,'app/src/main/java/app/kite/probe/domain/usecase/WorldWindow.kt')).read()))
local=dict(re.findall(r'const val (\w+) = (\d+)\n',src)); local.update((k,repr(float(v))) for k,v in re.findall(r'const val (\w+) = ([\d.]+)f\n',src))
shape=dict(re.findall(r'const val (\w+) = ([\d.]+)f',open(os.path.join(ROOT,'app/src/main/java/app/kite/probe/domain/usecase/SurroundShape.kt')).read()))
pins=dict(re.findall(r'const val (\w+) = (-?[\d.]+)f?\n',open(os.path.join(ROOT,'app/src/main/java/app/kite/probe/domain/usecase/PinWarp.kt')).read()))
bowl=dict(re.findall(r'const val (\w+) = ([\d.]+)f',open(os.path.join(ROOT,'app/src/main/java/app/kite/probe/domain/usecase/AlignOrbit.kt')).read()))
# A constant taken from SurroundShape or the editor's Bowl (the seams, D178).
local.update((k,repr(float(shape[v]))) for k,v in re.findall(r'const val (\w+) = SurroundShape\.(\w+)\n',src))
local.update((k,repr(float(bowl[v]))) for k,v in re.findall(r'const val (\w+) = Bowl\.(\w+)\n',src))
def sub(t):
    def f(m):
        e=m.group(1)
        if e in local: return local[e]
        if e in sh: return sh[e]
        if e.startswith('WorldWindow.'): return repr(float(ww[e.split('.')[1]]))
        if e.startswith('SurroundShape.'): return repr(float(shape[e.split('.')[1]]))
        if e.startswith('PinWarp.'): return pins[e.split('.')[1]]
        if e.startswith('CameraShader.'): return local[e.split('.')[1]]
        mm=re.fullmatch(r'QuadRig\.(\w+)(?: ([-+]) ([\d.]+)f)?',e)
        v=float(consts[mm.group(1)])
        if mm.group(2): v=v+float(mm.group(3)) if mm.group(2)=='+' else v-float(mm.group(3))
        return repr(float(v))
    return re.sub(r'\$\{([^}]+)\}',f,t)
sh={}
for name,body in re.findall(r'(?:const )?val (\w+) = """(.*?)"""',src,re.S):
    sh[name]=sub(body)  # a shader may take an earlier one (\${VIEW_DEPTH})
H="#version 300 es\nprecision highp float;\nprecision highp int;\n"
progs={k.lower()+'.frag':sh['COMMON']+sh[k] for k in ['DRONE_FS','MEM_FS','STAT_FS','SEAM_FS','ENV_FS','OCC_FS','OBS_FS','WALLS_FS','SKY_RAW_FS','SKY_FS']}; progs['raw.frag']=sh['RAW_FS']; progs['splat.vert']=sh['SPLAT_VS']; progs['splat.frag']=sh['SPLAT_FS']; progs['compose.frag']=sh['COMPOSE_FS']; progs['mesh.vert']=sh['MESH_VS']; progs['mesh.frag']=sh['COMMON']+sh['MESH_FS']; progs['over.frag']=sh['OVER_FS']; progs['occl.vert']=sh['OCCL_VS']; progs['occl.frag']=sh['OCCL_FS']; progs['shape.frag']=sh['SHAPE_VIEW_FS']; progs['side.frag']=sh['SIDE_FS']; progs['real.frag']=sh['REAL_FS']
# The alignment editor draws with the same camera block (AlignRender.kt).
ed={k:sub(v) for k,v in re.findall(r'(?:const )?val (\w+) = """(.*?)"""',open(os.path.join(ROOT,'app/src/main/java/app/kite/probe/ui/AlignRender.kt')).read(),re.S) if k!='HEAD'}
editor='#define FRAME_TOP_FIRST\n'+sh['CAMS']+sh['STITCH']+ed['SURFACE']
progs['align.vert']=ed['VS']; progs['align.frag']=editor+ed['TOP_FS']; progs['bowl.frag']=editor+ed['BOWL_FS']
ok=True
for n,b in progs.items():
    open(os.path.join(tempfile.gettempdir(),f'kite-{n}'),'w').write(H+b)
    r=subprocess.run(['glslangValidator',os.path.join(tempfile.gettempdir(),f'kite-{n}')],capture_output=True,text=True)
    print(n,'OK' if r.returncode==0 else r.stdout[-1500:]); ok&=r.returncode==0
sys.exit(0 if ok else 1)
