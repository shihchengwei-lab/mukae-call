#!/usr/bin/env python3
"""Explicit, serial-pinned device handoff. Never enables debugging or grants permissions."""
import argparse, hashlib, pathlib, re, shutil, subprocess
ROOT = pathlib.Path(__file__).resolve().parents[1]
REMOTE = '/data/local/tmp/pixel-call-probe.jar'
def plan(serial, mode, seconds, consent):
 if not re.fullmatch(r'[A-Za-z0-9_.:-]+', serial): raise ValueError('Invalid serial')
 if mode not in ('diagnose','capture','inject','duplex','remove'): raise ValueError('Invalid mode')
 if not 1 <= seconds <= 10: raise ValueError('seconds must be 1..10')
 if mode in ('inject','duplex') and seconds < 3: raise ValueError('Injection requires 3..10 seconds')
 if mode not in ('diagnose','remove') and not consent: raise ValueError('Confirm a consenting controlled test call first')
 adb = ['adb','-s',serial]
 if mode == 'remove': return [adb+['shell','rm',REMOTE]]
 args = [mode] if mode == 'diagnose' else [mode,'--seconds',str(seconds),'--consenting-test-call']
 command = 'CLASSPATH='+REMOTE+' app_process /system/bin dev.pixelprobe.Main '+' '.join(args)
 return [adb+['push',str(ROOT/'dist/pixel-call-probe.jar'),REMOTE], adb+['shell',command]]
def main():
 p = argparse.ArgumentParser(description=__doc__)
 p.add_argument('mode', choices=['diagnose','capture','inject','duplex','remove'])
 p.add_argument('--serial', required=True); p.add_argument('--seconds',type=int,default=5)
 p.add_argument('--consenting-test-call',action='store_true')
 p.add_argument('--execute',action='store_true',help='Run only after the owner has approved phone setup/install/test steps')
 a = p.parse_args()
 try: commands=plan(a.serial,a.mode,a.seconds,a.consenting_test_call)
 except ValueError as e: p.error(str(e))
 for command in commands: print('PLAN:',repr(command))
 if not a.execute:
  print('Dry run only. No adb invocation. Stop here until owner connects phone and approves setup.'); return
 if not shutil.which('adb'): p.error('Android platform-tools adb is required; not installed automatically')
 state=subprocess.run(['adb','-s',a.serial,'get-state'],capture_output=True,text=True,timeout=10,check=True)
 if state.stdout.strip()!='device': p.error('Selected device is not authorized and ready')
 if a.mode!='remove':
  artifact=ROOT/'dist/pixel-call-probe.jar'
  expected=(ROOT/'dist/SHA256SUMS').read_text().split()[0]
  if hashlib.sha256(artifact.read_bytes()).hexdigest()!=expected: p.error('Probe artifact checksum mismatch')
 for command in commands:
  # Device-side watchdog is independent of this host timeout.
  subprocess.run(command,check=True,timeout=a.seconds+25)
if __name__=='__main__': main()
