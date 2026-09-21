# Restricted CPython plan worker. This is a modelling language surface, not a
# general-purpose OS shell or an unrestricted pip environment.
import ast
import sys
import json
import os
import time
import builtins
import inspect

def _memory_limit():
    limit=512*1024*1024
    if os.name=='nt':
        import ctypes
        from ctypes import wintypes
        class Basic(ctypes.Structure):
            _fields_=[('ProcessTime',ctypes.c_longlong),('JobTime',ctypes.c_longlong),('Flags',wintypes.DWORD),('MinWorking',ctypes.c_size_t),('MaxWorking',ctypes.c_size_t),('Active',wintypes.DWORD),('Affinity',ctypes.c_size_t),('Priority',wintypes.DWORD),('Scheduling',wintypes.DWORD)]
        class IO(ctypes.Structure):
            _fields_=[(n,ctypes.c_ulonglong) for n in ('ReadOps','WriteOps','OtherOps','ReadBytes','WriteBytes','OtherBytes')]
        class Extended(ctypes.Structure):
            _fields_=[('Basic',Basic),('IO',IO),('ProcessMemory',ctypes.c_size_t),('JobMemory',ctypes.c_size_t),('PeakProcess',ctypes.c_size_t),('PeakJob',ctypes.c_size_t)]
        kernel=ctypes.WinDLL('kernel32',use_last_error=True)
        kernel.CreateJobObjectW.restype=wintypes.HANDLE
        kernel.CreateJobObjectW.argtypes=[ctypes.c_void_p,wintypes.LPCWSTR]
        kernel.SetInformationJobObject.argtypes=[wintypes.HANDLE,ctypes.c_int,ctypes.c_void_p,wintypes.DWORD]
        kernel.AssignProcessToJobObject.argtypes=[wintypes.HANDLE,wintypes.HANDLE]
        kernel.GetCurrentProcess.restype=wintypes.HANDLE
        job=kernel.CreateJobObjectW(None,None); info=Extended(); info.Basic.Flags=0x100; info.ProcessMemory=limit
        if not job or not kernel.SetInformationJobObject(job,9,ctypes.byref(info),ctypes.sizeof(info)) or not kernel.AssignProcessToJobObject(job,kernel.GetCurrentProcess()):
            raise RuntimeError('Cannot establish Python worker memory limit: '+str(ctypes.get_last_error()))
        return job  # Keep the job handle alive for the process lifetime.
    else:
        import resource
        resource.setrlimit(resource.RLIMIT_AS,(limit,limit))
        resource.setrlimit(resource.RLIMIT_CPU,(12,12))

_CONTAINER_METHODS={'append','extend','insert','pop','remove','clear','copy','count','index','sort','reverse','add','discard','update','union','intersection','difference','keys','values','items','get','setdefault','lower','upper','split','join','replace','startswith','endswith','strip','removeprefix','removesuffix'}
_MATH={n for n in dir(math) if not n.startswith('_')}
_RANDOM={'seed','random','uniform','randint','randrange','choice','choices','sample','shuffle','gauss','triangular'}
def _attribute(value,name):
    if name.startswith('_'): raise ValueError('Private attributes are unavailable')
    if isinstance(value,Modelling) and name in _METHODS: return getattr(value,name)
    if value is math and name in _MATH: return getattr(value,name)
    if value is random and name in _RANDOM: return getattr(value,name)
    if type(value) is dict and name in value: return value[name]
    if type(value) in (list,tuple,dict,set,str) and name in _CONTAINER_METHODS: return getattr(value,name)
    raise ValueError('Attribute is outside the modelling API: '+name)

_ALLOWED_NODES={
 'Module','Expr','Assign','AnnAssign','AugAssign','Name','Load','Store','Constant','List','Tuple','Dict','Set',
 'Subscript','Slice','Attribute','Call','keyword','BinOp','UnaryOp','BoolOp','Compare','IfExp','If','For','While',
 'Break','Continue','Pass','FunctionDef','arguments','arg','Return','Lambda','ListComp','SetComp','DictComp','GeneratorExp','comprehension',
 'JoinedStr','FormattedValue','Starred','Assert','Import','ImportFrom','alias',
 'Add','Sub','Mult','Div','FloorDiv','Mod','Pow','LShift','RShift','BitOr','BitXor','BitAnd','Invert','Not','UAdd','USub',
 'And','Or','Eq','NotEq','Lt','LtE','Gt','GtE','Is','IsNot','In','NotIn'}

class Guard(ast.NodeTransformer):
    def generic_visit(self,node):
        if type(node).__name__ not in _ALLOWED_NODES: raise ValueError('Unsupported Python construct: '+type(node).__name__)
        return super().generic_visit(node)
    def visit_Name(self,node):
        if node.id.startswith('_'): raise ValueError('Private/runtime names are unavailable')
        if node.id in ('mc','math','random','include') and isinstance(node.ctx,ast.Store): raise ValueError('Cannot replace reserved API name: '+node.id)
        return node
    def visit_arg(self,node):
        if node.arg.startswith('_') or node.arg in ('mc','math','random','include'): raise ValueError('Invalid function argument name')
        return self.generic_visit(node)
    def visit_FunctionDef(self,node):
        if node.name.startswith('_') or node.name in ('mc','math','random','include') or node.decorator_list or getattr(node,'type_params',[]): raise ValueError('Function name/decorators are outside the modelling API')
        return self.generic_visit(node)
    def visit_Attribute(self,node):
        if not isinstance(node.ctx,ast.Load) or node.attr.startswith('_'): raise ValueError('Attribute writes/private attributes are unavailable')
        return ast.copy_location(ast.Call(func=ast.Name(id='_attribute',ctx=ast.Load()),args=[self.visit(node.value),ast.Constant(node.attr)],keywords=[]),node)
    def visit_Import(self,node):
        if any(a.name not in ('math','random') or a.asname for a in node.names): raise ValueError('Only import math/random is supported; use include(name) for supplied modules')
        return ast.copy_location(ast.Pass(),node)
    def visit_ImportFrom(self,node):
        if node.level or node.module not in ('math','random'): raise ValueError('Only math/random imports are available')
        out=[]
        for a in node.names:
            target=a.asname or a.name
            if a.name not in (_MATH if node.module=='math' else _RANDOM) or target.startswith('_') or target in ('mc','math','random','include'): raise ValueError('Unsupported imported name')
            out.append(ast.copy_location(ast.Assign(targets=[ast.Name(id=target,ctx=ast.Store())],value=ast.Call(func=ast.Name(id='_attribute',ctx=ast.Load()),args=[ast.Name(id=node.module,ctx=ast.Load()),ast.Constant(a.name)],keywords=[])),node))
        return out

def _compile(source,name):
    if not isinstance(source,str) or len(source)>65536: raise ValueError('Each Python source is limited to 65536 characters')
    tree=ast.parse(source,filename=name)
    if sum(1 for n in ast.walk(tree))>16384: raise ValueError('Python syntax tree is too large')
    return compile(ast.fix_missing_locations(Guard().visit(tree)),name,'exec')

def _main():
    if sys.version_info<(3,10): raise RuntimeError('MineAgent requires CPython 3.10 or newer')
    job=_memory_limit()
    mc=Modelling(REQUEST['context']); captured=[]; printed=0
    def output(*args,sep=' ',end='\n'):
        nonlocal printed
        text=sep.join(str(a) for a in args)+end; printed+=len(text)
        if printed>16384: raise ValueError('Printed output exceeds 16384 characters')
        captured.append(text)
    safe={name:getattr(builtins,name) for name in ('abs','all','any','bool','dict','enumerate','filter','float','int','len','list','max','min','range','reversed','round','set','sorted','str','sum','tuple','zip','pow','divmod')}
    safe['print']=output
    namespace={'__builtins__':safe,'_attribute':_attribute,'mc':mc,'math':math,'random':random,'blocks':mc.blocks,'sandbox':REQUEST['context']['bounds']}
    for name in _PURE:
        if name in globals() and callable(globals()[name]): namespace[name]=globals()[name]
        elif hasattr(mc,name): namespace[name]=getattr(mc,name)
    for name in _METHODS: namespace[name]=getattr(mc,name)
    def approximate_noise(name):
        def evaluate(*args,**kwargs):
            mc.warnings.append(name+': uses a MineAgent Python substitute; the upstream implementation depends on closed-source Axiom and numerical equivalence is not claimed.')
            return globals()[name](*args,**kwargs)
        return evaluate
    for name in ('get_metaball_noise','get_splatter_noise'): namespace[name]=approximate_noise(name)
    for alias,name in _ALIASES.items(): namespace[alias]=namespace[name]
    namespace.update(REQUEST['context'].get('player',{}))
    namespace['activeBlockState']=REQUEST['context'].get('active_block_state','minecraft:stone')
    namespace['gizmo_points']=REQUEST.get('points',[]); namespace['gizmo_count']=len(namespace['gizmo_points'])
    modules={item['name']:_compile(item['code'],'module:'+item['name']) for item in REQUEST.get('modules',[])}
    imported=set()
    def include(name):
        if name=='*':
            for key in sorted(modules): include(key)
            return
        if name not in modules: raise ValueError('Unknown supplied Python module: '+str(name))
        if name not in imported:
            imported.add(name); exec(modules[name],namespace,namespace)
    namespace['include']=include
    def api_help(name=None):
        signatures={key:str(inspect.signature(globals().get(_ALIASES.get(key,key),namespace[key]))) for key in sorted(_PURE | _METHODS | set(_ALIASES)) if key in namespace and callable(namespace[key])}
        signatures['include']='(name): execute one supplied module once, or all with include("*")'
        if name is None: return signatures
        if name not in signatures: raise ValueError('Unknown API function: '+str(name))
        return signatures[name]
    namespace['api_help']=api_help
    compiled=_compile(REQUEST['code'],'mineagent-script')
    random.seed(REQUEST.get('seed',0))
    deadline=time.monotonic()+10; events=0
    def trace(frame,event,arg):
        nonlocal events
        if event=='line':
            events+=1
            if events>2000000 or (events%1024==0 and time.monotonic()>deadline): raise RuntimeError('Python computation exceeded its instruction/time budget')
        return trace
    sys.settrace(trace)
    try:
        exec(compiled,namespace,namespace)
        if REQUEST.get('mode','once')=='per_block':
            if not callable(namespace.get('generate')): raise ValueError('per_block mode requires def generate(x,y,z) returning a block state or None')
            cells=REQUEST['context'].get('world',{})
            if not cells: raise ValueError('per_block mode requires read_bounds')
            for i,key in enumerate(cells):
                x,y,z=mc.coord(key); namespace.update(x=x,y=y,z=z,index=i)
                value=namespace['generate'](x,y,z)
                if value is not None: mc.set_block(x,y,z,value)
        plan=mc.finish()
    finally: sys.settrace(None)
    return {'ok':True,'operations':plan,'stdout':''.join(captured),'warnings':list(dict.fromkeys(mc.warnings)),'python_version':sys.version.split()[0]}

if 'REQUEST' in globals():
    try: _result=_main()
    except BaseException as error:
        sys.settrace(None)
        _result={'ok':False,'error':type(error).__name__+': '+str(error)[:4096]}
    sys.stdout.write(json.dumps(_result,allow_nan=False,separators=(',',':'))+'\n')
