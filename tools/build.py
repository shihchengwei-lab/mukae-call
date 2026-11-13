#!/usr/bin/env python3
"""Offline after first run. Downloads pinned compiler artifacts from official registries."""
import hashlib, pathlib, shutil, subprocess, sys, urllib.request, zipfile
ROOT = pathlib.Path(__file__).resolve().parents[1]
TOOLS = ROOT / '.build-tools'
ARTIFACTS = {
 'ecj.jar': ('https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.40.0/ecj-3.40.0.jar', '05cc22a24e7982970f63a405fc6c820bc80b806f27f3c5a6236fc475f8f7152b'),
 'r8.jar': ('https://dl.google.com/android/maven2/com/android/tools/r8/8.8.34/r8-8.8.34.jar', '84f28f3934f983af27939460e6b7b5e617530bcf8d61d9f72bb035b6819ec900'),
}
def run(args): subprocess.run(args, check=True, cwd=ROOT)
def build():
 java = shutil.which('java')
 if not java: raise SystemExit('Install Java 17+ first; no installation performed by this script.')
 TOOLS.mkdir(exist_ok=True)
 for name, (url, digest) in ARTIFACTS.items():
  path = TOOLS / name
  if not path.exists():
   with urllib.request.urlopen(url, timeout=60) as response: data = response.read()
   if hashlib.sha256(data).hexdigest() != digest: raise SystemExit('Download checksum mismatch: '+name)
   path.write_bytes(data)
  if hashlib.sha256(path.read_bytes()).hexdigest() != digest: raise SystemExit('Local checksum mismatch: '+name)
 classes = ROOT / 'build/classes'
 if classes.exists(): shutil.rmtree(classes)
 classes.mkdir(parents=True)
 sources = sorted(str(p) for p in (ROOT/'src').rglob('*.java'))
 run([java, '-jar', str(TOOLS/'ecj.jar'), '-8', '-encoding', 'UTF-8', '-d', str(classes), *sources])
 testclasses = ROOT / 'build/testclasses'
 if testclasses.exists(): shutil.rmtree(testclasses)
 testclasses.mkdir(exist_ok=True)
 run([java, '-jar', str(TOOLS/'ecj.jar'), '-8', '-cp', str(classes), '-d', str(testclasses), *sorted(str(p) for p in (ROOT/'tests').glob('*.java'))])
 for suite in ('CoreTest', 'dev.pixelprobe.LifecycleTest'):
  run([java, '-cp', str(classes)+(';' if sys.platform=='win32' else ':')+str(testclasses), suite])
 dex = ROOT/'build/dex'
 if dex.exists(): shutil.rmtree(dex)
 dex.mkdir(exist_ok=True)
 run([java, '-cp', str(TOOLS/'r8.jar'), 'com.android.tools.r8.D8', '--min-api', '31', '--output', str(dex), *sorted(str(p) for p in classes.rglob('*.class'))])
 output = ROOT/'dist/pixel-call-probe.jar'; output.parent.mkdir(exist_ok=True)
 with zipfile.ZipFile(output, 'w', zipfile.ZIP_DEFLATED) as bundle:
  for p in sorted(dex.glob('*.dex')): bundle.write(p, p.name)
 (output.parent/'SHA256SUMS').write_text(hashlib.sha256(output.read_bytes()).hexdigest()+'  '+output.name+'\n', encoding='ascii', newline='\n')
 print('Built '+str(output)+'; Android runtime/device tests have NOT run.')
if __name__ == '__main__': build()
