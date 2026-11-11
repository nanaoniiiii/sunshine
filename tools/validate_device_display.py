"""Run silent display validation inside a temporary debug APK, then restore the release APK."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import time
import urllib.request
from host_api import HostApi

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial',action='append',required=True)
parser.add_argument('--restore-apk',type=Path,required=True)
parser.add_argument('--output',type=Path,default=Path('work/device-display-validation'))
parser.add_argument('--system-desktop',action='store_true')
parser.add_argument('--skip-build',action='store_true')
parser.add_argument('--unminified',action='store_true',help='Use debug instead of the release-equivalent validation build')
parser.add_argument('--operation',choices=['display','management','identity','capture-resize'],default='display')
args=parser.parse_args()
root=Path(__file__).resolve().parents[1]
args.output=args.output.resolve()
args.output.mkdir(parents=True,exist_ok=True)
sdk=Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or str(Path(os.environ.get('LOCALAPPDATA',''))/'Android/Sdk'))
build_tools=sdk/'build-tools/34.0.0'
suffix='.bat' if os.name=='nt' else ''
package='com.alkaidlab.sunshine'
runner='com.alkaidlab.sunshine.validation.DeviceValidationInstrumentation'

def command(argv, *, check=True, timeout=180):
    return subprocess.run(list(map(str,argv)),capture_output=True,text=True,encoding='utf-8',errors='replace',check=check,timeout=timeout,cwd=root)
def adb(serial,*argv,**kwargs):return command(['adb','-s',serial,*argv],**kwargs)
def badging(path):
    raw=command([build_tools/'aapt.exe' if os.name=='nt' else build_tools/'aapt','dump','badging',path]).stdout
    return dict(re.findall(r"\b(name|versionCode|versionName)='([^']*)'",raw.splitlines()[0]))
def signer(path):
    raw=command([build_tools/('apksigner'+suffix),'verify','--print-certs',path]).stdout
    return re.search(r'Signer #1 certificate SHA-256 digest: ([a-f0-9]+)',raw)[1]
restore=args.restore_apk.resolve()
metadata=badging(restore)
assert metadata['name']==package
manifest=command([build_tools/'aapt.exe' if os.name=='nt' else build_tools/'aapt','dump','xmltree',restore,'AndroidManifest.xml']).stdout
assert 'E: instrumentation' not in manifest, 'Restore APK must be the normal release package'
variant='debug' if args.unminified else 'validation'
if not args.skip_build:
    result=command([root/('gradlew'+suffix),'-PsunshineVersionName='+metadata['versionName'],'-PsunshineVersionCode='+metadata['versionCode'],':app:assemble'+variant.capitalize(),'--console=plain'])
    (args.output/'build.log').write_text(result.stdout+result.stderr,encoding='utf-8')
target=root/f'app/build/outputs/apk/{variant}/app-arm64-v8a-{variant}.apk'
assert badging(target)==metadata, 'Target version must match the restore APK'
assert signer(target)==signer(restore), 'All APKs must use the existing signer'
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))

for serial in args.serial:
    label=re.sub(r'[^a-zA-Z0-9_.-]','_',serial)
    report={'serial':serial,'passed':False}
    port=None
    installed=False
    original=None
    admin=None
    def api(path):
        return admin.request(path, timeout=4)
    def launch():
        adb(serial,'shell','am','start','--display','0','--activity-single-top','--activity-clear-top','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER','-n',package+'/.ui.MainActivity',timeout=15)
    def policy():
        return {name:adb(serial,'shell',*value).stdout.strip() for name,value in {
            'size':['wm','size'],'density':['wm','density'],
            'rotation':['settings','get','system','user_rotation'],
            'autoRotate':['settings','get','system','accelerometer_rotation'],
            'desktop':['settings','get','global','force_desktop_mode_on_external_displays']}.items()}
    try:
        port=adb(serial,'forward','tcp:0','tcp:47990').stdout.strip()
        admin=HostApi('adb', serial, base_url='http://127.0.0.1:'+port+'/api/')
        launch()
        deadline=time.monotonic()+30
        while True:
            try:
                original=api('service-startup')
                if original['engineReady']:break
            except (OSError,ValueError):pass
            if time.monotonic()>deadline:raise RuntimeError('Host API did not become ready; device interaction may be needed')
            time.sleep(.5)
        assert not api('runtime/sessions')['sessions'], 'Refuse to interrupt an existing stream'
        assert not api('virtual-screen')['active'], 'Refuse to replace an existing virtual display'
        assert not api('diagnostics')['audio']['capturing'], 'Audio must remain idle'
        original_policy=policy()
        report['before']={'startup':original,'displayPolicy':original_policy}
        installed=True
        adb(serial,'install','--user','0','-r','-t',target)
        try:
            result=adb(serial,'shell','am','instrument','-w','-r','-e','permitDisplay','true','-e','operation',args.operation,'-e','desktop','system' if args.system_desktop else 'sunshine',package+'/'+runner,check=False,timeout=90)
        except subprocess.TimeoutExpired:
            adb(serial,'shell','am','force-stop',package)
            raise RuntimeError('Instrumentation timed out; stopped the test-owned target process')
        (args.output/(label+'-instrumentation.log')).write_text(result.stdout+result.stderr,encoding='utf-8')
        match=re.search(r'^INSTRUMENTATION_RESULT: metrics=(.*)$',result.stdout,re.MULTILINE)
        assert match, 'Instrumentation returned no structured result'
        report['instrumentation']=json.loads(match[1])
        assert report['instrumentation']['passed'], report['instrumentation'].get('error','display validation failed')
        report['passed']=True
    except Exception as error:
        report['error']=type(error).__name__+': '+str(error)
    finally:
        try:
            if installed:
                adb(serial,'install','--user','0','-r',restore)
                launch()
                deadline=time.monotonic()+30
                capture_retry=False
                reopen_after=time.monotonic()+3
                while True:
                    try:
                        ready=api('service-startup')
                        if ready['engineReady'] and (not original['captureReady'] or ready['captureReady']):break
                        if ready['engineReady'] and original['captureReady'] and not ready['captureReady'] and not capture_retry:
                            # Normal UI reopening requests a new projection token
                            # when instant-connect is intentionally disabled.
                            launch()
                            capture_retry=True
                    except (OSError,ValueError):pass
                    if not capture_retry and time.monotonic()>=reopen_after:
                        launch()
                        capture_retry=True
                    if time.monotonic()>deadline:raise RuntimeError('Restored host not ready')
                    time.sleep(.5)
                assert policy()==original_policy, 'Display settings changed during validation'
                assert not api('diagnostics')['audio']['capturing']
                report['restored']=True
        except Exception as error:
            report['restore_error']=type(error).__name__+': '+str(error)
            report['passed']=False
        if port:adb(serial,'forward','--remove','tcp:'+port,check=False)
        (args.output/(label+'-result.json')).write_text(json.dumps(report,indent=2),encoding='utf-8')
        print(json.dumps({k:v for k,v in report.items() if k in ['serial','passed','error','restore_error','restored']},ensure_ascii=True),flush=True)
