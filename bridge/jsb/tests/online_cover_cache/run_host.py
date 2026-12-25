"""Compile actual HTTP/cache sources with an existing SDK and run only filesystem/cache-hit paths."""
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import tempfile

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--android-jar',type=Path,required=True)
args=parser.parse_args()
root=Path(__file__).resolve().parents[4]
work=root/'work/p1-cover-cache'
work.mkdir(parents=True,exist_ok=True)
src=root/'bridge/jsb/android/src/com/cocos/game'
production=[src/n for n in ['Rm64ClassicProbe.java','Rm64OnlineHttp.java','Rm64PkRead.java','Rm64OnlineCoverCache.java','Rm64OnlinePlayManifest.java','Rm64OnlineResultOutbox.java']]
fixture=Path(__file__).with_name('CoverCacheHost.java')
contract=json.loads(Path(__file__).with_name('retained-http.json').read_text(encoding='utf-8'))
baseline=contract['baseCommit']
new=(src/'Rm64OnlineHttp.java').read_text(encoding='utf-8')
start='final class Rm64OnlineHttp {'
regions={'apiAndDescriptorPrefix':new[new.index(start):new.index('    String fetchCover(')],
         'errorAndRemainingApiSuffix':new[new.index('    private Failure coverFailure('):]}
start='        String credential = access;'
end='        } finally { transfer.unbind(c); c.disconnect(); }'
a=new.index(start,new.index('    private String fetchCoverCached('));b=new.index(end,a)+len(end)
regions['wireLeaseAndConnection']=new[a:b]
for name,text in regions.items():
 if hashlib.sha256(text.encode('utf-8')).hexdigest()!=contract['sha256'][name]:
  raise AssertionError('HTTP source outside the approved cache extraction changed: '+name)
print('PASS_HTTP_RETAINED_SOURCE descriptor/cancellation/API/lease/connection/error-boundary unchanged')
with tempfile.TemporaryDirectory(dir=work) as scratch:
 classes=Path(scratch)/'classes';classes.mkdir()
 command=['javac','-J-Duser.language=en','-J-Dfile.encoding=UTF-8','--release','8','-encoding','UTF-8','-cp',str(args.android_jar),'-d',str(classes),*map(str,production),str(fixture)]
 compiled=subprocess.run(command,capture_output=True,text=True,encoding='utf-8')
 (work/'javac.log').write_text(compiled.stdout+compiled.stderr,encoding='utf-8')
 if compiled.returncode:raise RuntimeError((work/'javac.log').read_text())
 executed=subprocess.run(['java','-Dfile.encoding=UTF-8','-cp',str(classes)+os.pathsep+str(args.android_jar),'com.cocos.game.CoverCacheHost',str(Path(scratch)/'cache')],capture_output=True,text=True,encoding='utf-8')
 (work/'host.log').write_text(executed.stdout+executed.stderr,encoding='utf-8')
 if executed.returncode:raise RuntimeError((work/'host.log').read_text())
 print(executed.stdout,end='')
 passed=re.search(r'PASS_ONLINE_COVER_CACHE cases=(\d+)',executed.stdout)
 if not passed:raise AssertionError('host did not finish its test cases')
 (work/'receipt.json').write_text(json.dumps({'status':'PASS_P1_COVER_CACHE_HOST','javaRelease':8,'sdkJarSha256':hashlib.sha256(args.android_jar.read_bytes()).hexdigest(),'networkRequests':False,'networkGuard':'HTTP/HTTPS openConnection forbidden by host URL handler','retainedHttpSourceComparedTo':baseline,'deviceOperations':False,'cases':int(passed[1]),'sources':{p.relative_to(root).as_posix():hashlib.sha256(p.read_bytes()).hexdigest() for p in production}},indent=2)+'\n',encoding='utf-8')
