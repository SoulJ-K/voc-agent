#!/usr/bin/env python3
"""Checked, opt-in local launchers; no install, signup, deployment or DNS operations."""
import argparse,hashlib,os,pathlib,shutil,subprocess,sys,uuid

BASE=pathlib.Path(__file__).resolve().parents[2]
TOOL=BASE/'tools/voc-intake'
p=argparse.ArgumentParser(description='VOC: existing Codex presentation / personal-key local API reproduction')
p.add_argument('--mode',choices=['codex','byok'],required=True)
p.add_argument('--start',action='store_true',help='Start a local service. Without this flag only offline checks run.')
p.add_argument('--model',help='Explicit model accessible to your API account; never inferred from a Codex subscription')
p.add_argument('--key-file',type=pathlib.Path,help='Private local API key file, owner-only permissions; never put a key value on the command line')
p.add_argument('--allow-paid-api',action='store_true',help='Explicit acknowledgement for future personal API usage; does not purchase credits')
p.add_argument('--calls',type=int,default=5)
p.add_argument('--minutes',type=int,default=20)
a=p.parse_args()
if not 1<=a.calls<=8 or not 1<=a.minutes<=20:p.error('Calls must be 1..8, minutes 1..20')
if a.mode=='codex' and (a.model or a.key_file or a.allow_paid_api):p.error('Codex presentation does not accept API credentials or an API model')
if a.mode=='codex' and (a.calls!=5 or a.minutes!=20):p.error('Existing Codex demo has its fixed shared 5-call / 20-minute limit')
if a.mode=='byok' and (not a.model or not a.key_file):p.error('Personal API mode needs --model and --key-file. No request was sent.')
if a.mode=='byok' and a.start and not a.allow_paid_api:p.error('Starting personal API mode requires --allow-paid-api; no request was sent')

homes=[os.environ.get('JAVA_HOME',''),'/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home']
java=next((str(pathlib.Path(h)/'bin/java') for h in homes if h and (pathlib.Path(h)/'bin/java').is_file()),shutil.which('java'))
if not java:sys.exit('Java 21 must already be installed. This launcher installs nothing.')
if a.mode=='codex' and a.start and not shutil.which('codex'):sys.exit('Existing Codex CLI login is required. This launcher does not install or subscribe.')
libs=TOOL/'lib'
expected={'gson-2.13.2.jar':'dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0',
          'error_prone_annotations-2.41.0.jar':'a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc'}
for name,digest in expected.items():
    item=libs/name
    if not item.is_file() or hashlib.sha256(item.read_bytes()).hexdigest()!=digest:
        sys.exit('Verified Java dependency missing: '+name+'. Use the existing project dependency setup; nothing was downloaded.')
javac=str(pathlib.Path(java).with_name('javac'))
if not pathlib.Path(javac).is_file():sys.exit('A Java 21 JDK with javac is required; nothing was installed.')
active=pathlib.Path(os.environ.get('HERMES_HOME',str(pathlib.Path.home()/'.hermes'))).expanduser()
run=active/'cache/scratch'/('voc-local-'+uuid.uuid4().hex)
profile=run/'profile';scratch=profile/'cache/scratch'
scratch.mkdir(parents=True,mode=0o700);run.chmod(0o700);profile.chmod(0o700)
env=os.environ.copy();env['HERMES_HOME']=str(profile)
if a.mode=='byok':
    # API uses only the explicitly supplied file; personal Codex tokens are not passed through.
    env.pop('OPENAI_API_KEY',None);env.pop('CODEX_HOME',None)
build=run/'build';build.mkdir()
source=sorted(str(x) for folder in ('src','test') for x in (TOOL/folder).glob('*.java'))
compile_cmd=[javac,'--release','21','--add-modules','jdk.httpserver','-Xlint:all','-Werror','-encoding','UTF-8','-cp',str(libs/'*'),'-d',str(build),*source]
compiled=subprocess.run(compile_cmd,cwd=BASE,capture_output=True,text=True)
(run/'compile.log').write_text(compiled.stdout+compiled.stderr)
if compiled.returncode:sys.exit('Local compile failed. See '+str(run/'compile.log')+'; no AI request was sent.')
cp=str(build)+os.pathsep+str(libs/'*')
cmd=[java,'--add-modules','jdk.httpserver','-Xmx192m','-XX:MaxMetaspaceSize=96m','-Dvoc.root='+str(BASE),'-Dvoc.tool.home='+str(TOOL),'-Dvoc.portal.salesforce=false','-cp',cp]
if a.mode=='codex':cmd+=['PublicAiPreviewFixture','--live' if a.start else '--check']+([str(run/'urls.json')] if a.start else [])
else:cmd+=['LocalApiRunner','--start' if a.start else '--check','--root',str(scratch/'service'),'--tool',str(TOOL),'--assets',str(BASE/'public/voc'),'--model',a.model,'--key-file',str(a.key_file.expanduser().absolute()),'--calls',str(a.calls),'--minutes',str(a.minutes)]
print('Saved local data:',run,flush=True)
try:sys.exit(subprocess.call(cmd,env=env,cwd=BASE))
except KeyboardInterrupt:sys.exit(130)
