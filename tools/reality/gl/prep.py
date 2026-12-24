# Exports the app's shaders to gl/shaders.json for the WebGL harness (run from the work folder).
import json, os, runpy
here = os.path.dirname(os.path.abspath(__file__))
src = open(os.path.join(here, 'glcheck.py')).read().split('\nH=')[0]
g = {'__file__': os.path.join(here, 'glcheck.py')}
exec(src, g)
json.dump(g['sh'], open(os.path.join(here, 'shaders.json'), 'w'))
print('ok', list(g['sh'].keys()))
