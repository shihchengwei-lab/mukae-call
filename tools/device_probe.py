#!/usr/bin/env python3
"""Explicit, serial-pinned device handoff. Never enables debugging or grants permissions."""
import argparse, hashlib, pathlib, re, shutil, subprocess, json, uuid
from probe_results import run_command, parse_events, inspect_process, inspect_removed, make_report, CommandResult, HostReason, OutputState
from report_model import derive_report
ROOT = pathlib.Path(__file__).resolve().parents[1]
REMOTE = '/data/local/tmp/pixel-call-probe.jar'
def plan(serial, mode, seconds, consent, repeat_tone=False):
 if not re.fullmatch(r'[A-Za-z0-9_.:-]+', serial): raise ValueError('Invalid serial')
 if mode not in ('diagnose','capture','inject','duplex','remove'): raise ValueError('Invalid mode')
 if not 1 <= seconds <= 10: raise ValueError('seconds must be 1..10')
 if mode in ('inject','duplex') and seconds < 3: raise ValueError('Injection requires 3..10 seconds')
 if mode not in ('diagnose','remove') and not consent: raise ValueError('Confirm a consenting controlled test call first')
 if repeat_tone and (mode not in ('inject','duplex') or seconds < 7): raise ValueError('Repeated tone requires inject/duplex and 7..10 seconds')
 adb = ['adb','-s',serial]
 if mode == 'remove': return [adb+['shell','rm',REMOTE]]
 args = [mode] if mode == 'diagnose' else [mode,'--seconds',str(seconds),'--consenting-test-call']
 if repeat_tone: args.append('--repeat-tone')
 command = 'CLASSPATH='+REMOTE+' app_process /system/bin dev.pixelprobe.Main '+' '.join(args)
 return [adb+['push',str(ROOT/'dist/pixel-call-probe.jar'),REMOTE], adb+['shell',command]]
def main():
 p = argparse.ArgumentParser(description=__doc__)
 p.add_argument('mode', choices=['diagnose','capture','inject','duplex','remove'])
 p.add_argument('--serial', required=True); p.add_argument('--seconds',type=int,default=5)
 p.add_argument('--consenting-test-call',action='store_true')
 p.add_argument('--repeat-tone',action='store_true',help='Three one-second tones with one-second gaps; requires --seconds 7..10')
 p.add_argument('--report',type=pathlib.Path,help='Save allowlisted JSON evidence; default .local-state/results/<unique>.json on execution')
 p.add_argument('--execute',action='store_true',help='Run only after the owner has approved phone setup/install/test steps')
 a = p.parse_args()
 try: commands=plan(a.serial,a.mode,a.seconds,a.consenting_test_call,a.repeat_tone)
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
 report_path = a.report or ROOT/'.local-state/results'/('run-'+uuid.uuid4().hex+'.json')
 report_path.parent.mkdir(parents=True,exist_ok=True)
 # Reserve without overwriting earlier evidence; fail before touching the device if unwritable.
 with report_path.open('x',encoding='utf-8') as report_file:
  digest = hashlib.sha256((ROOT/'dist/pixel-call-probe.jar').read_bytes()).hexdigest() if a.mode!='remove' else None
  result = CommandResult(None,'',HostReason.HOST_ERROR,OutputState.FAILED)
  output = ''
  console_chunks = []
  try:
   for command in commands:
    result=run_command(command,a.seconds+25)
    console_chunks.append(result.output)
    if command[3]=='shell' and a.mode!='remove': output=result.output
    if result.exit_code: break
  except OSError as failure:
   result=CommandResult(None,'',HostReason.HOST_ERROR,OutputState.FAILED)
   console_chunks.append(type(failure).__name__+': unable to launch adb\n')
  events,pid=parse_events(output)
  process_state=inspect_process(a.serial,pid) if pid else 'unknown'
  remote_artifact=inspect_removed(a.serial) if a.mode=='remove' else None
  report=make_report(a.mode,a.seconds,digest,result,events,process_state,repeat_tone=a.repeat_tone,remote_artifact=remote_artifact)
  view=derive_report(report)
  json.dump(report,report_file,ensure_ascii=False,indent=2)
  report_file.write('\n')
 # Persist authoritative evidence before any potentially blocking presentation.
 for chunk in console_chunks: print(chunk,end='',flush=True)
 print('REPORT:',report_path)
 print('Probe process:',process_state,'; audio route requires human verification')
 # A zero command exit is insufficient if postconditions or evidence failed.
 raise SystemExit(result.exit_code or (0 if view['mechanical_run_completed'] else 1))
if __name__=='__main__': main()
