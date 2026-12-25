from pathlib import Path
import os,subprocess,sys,uuid
from directory_parity import verify
ROOT=Path(__file__).resolve().parents[4]
HERE=Path(__file__).resolve().parent
JAVA=ROOT/'bridge/jsb/android/src/com/cocos/game'
OUT=ROOT/'work/v5-runtime';OUT.mkdir(parents=True,exist_ok=True)
JDK=Path(os.environ.get('RM64_HOST_JDK','C:/Program Files/Microsoft/jdk-21.0.10.7-hotspot'))/'bin'
LIBS=Path(os.environ.get('RM64_HOST_JARS','work/host-jars'))
SDK=Path(os.environ.get('RM64_ANDROID_JAR','work/p0-tools/android-sdk/platforms/android-34/android.jar'))
NAMES=['Rm64LibrarySchema','Rm64LibrarySettings','Rm64LibraryLocation','Rm64LibraryImport','Rm64LibraryOverview','Rm64ClassicLibrary','Rm64PapaLibrary','Rm64RunHistory',
       'Rm64LegacyLibraryDatabase','Rm64LegacyImportStage','Rm64LegacyLibraryDirectory','Rm64LocalRun']
cp=os.pathsep.join(str(x) for x in LIBS.glob('*.jar'))
production=[JAVA/(n+'.java') for n in NAMES]
def run(cmd,label):
 p=subprocess.run(list(map(str,cmd)),capture_output=True,text=True,encoding='gbk',errors='replace',cwd=ROOT)
 (OUT/(label+'.txt')).write_text(p.stdout+p.stderr,encoding='utf8')
 print(p.stdout,p.stderr);p.check_returncode()
 return p
run([JDK/'javac.exe','-encoding','UTF-8','-source','8','-target','8','-cp',SDK,'-d',OUT/'sdk',*production,*list((HERE/'host/com').rglob('*.java'))],'sdk-compile')
run([JDK/'javac.exe','-encoding','UTF-8','-cp',cp,'-d',OUT/'classes',*production,HERE/'RuntimeHost.java',
     HERE/'LegacyDirectoryHost.java',*list((HERE/'host').rglob('*.java'))],'host-compile')
tmp=OUT/('tmp-'+str(uuid.uuid4()));tmp.mkdir()
classpath=str(OUT/'classes')+os.pathsep+cp
run([JDK/'java.exe','-Djava.io.tmpdir='+str(tmp),'-cp',classpath,'com.cocos.game.RuntimeHost',tmp/'run',ROOT/'bridge/jsb/android/assets',*sys.argv[1:]],'host-runtime')
verify(run, JDK/'java.exe', classpath, tmp)
print('PASS_V5_ANDROID_SDK_AND_RUNTIME')
