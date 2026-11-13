import importlib.util, pathlib, unittest, sys, tempfile, json, io, contextlib, subprocess
from types import SimpleNamespace
from unittest.mock import patch
sys.path.insert(0,str(pathlib.Path(__file__).parents[1]/'tools'))
spec=importlib.util.spec_from_file_location('launcher',pathlib.Path(__file__).parents[1]/'tools/device_probe.py')
m=importlib.util.module_from_spec(spec); spec.loader.exec_module(m)
from probe_results import CommandResult, HostReason, OutputState
from summarize_results import summarize
class LauncherTest(unittest.TestCase):
 def test_modes(self):
  for mode in ('diagnose','capture','inject','duplex'):
   cmds=m.plan('TEST123',mode,5,True)
   self.assertEqual(cmds[0][0:3],['adb','-s','TEST123'])
   self.assertNotIn('pm grant',' '.join(cmds[1]))
   self.assertNotIn('su ',' '.join(cmds[1]))
 def test_consent(self):
  for mode in ('capture','inject','duplex'):
   with self.assertRaises(ValueError): m.plan('TEST',mode,5,False)
 def test_duration(self):
  for duration in (-1,0,11,100):
   with self.assertRaises(ValueError): m.plan('TEST','duplex',duration,True)
 def test_injection_drain_margin(self):
  for mode in ('inject','duplex'):
   for duration in (1,2):
    with self.assertRaises(ValueError): m.plan('TEST',mode,duration,True)
 def test_serial_injection(self):
  for serial in ('','a;rm','a b','$(id)','a\nfoo'):
   with self.assertRaises(ValueError): m.plan(serial,'diagnose',5,False)
 def test_cleanup_scoped(self): self.assertEqual(m.plan('TEST','remove',5,False),[['adb','-s','TEST','shell','rm',m.REMOTE]])
 def test_repeated_tone(self):
  self.assertIn('--repeat-tone',m.plan('TEST','inject',8,True,True)[1][-1])
  for mode,seconds,consent in [('capture',8,True),('diagnose',8,False),('remove',8,False),('inject',6,True),('inject',8,False)]:
   with self.assertRaises(ValueError): m.plan('TEST',mode,seconds,consent,True)
class ExecutionTest(unittest.TestCase):
 def test_audio_report_to_offline_summary_and_invalid_stream(self):
  pairs=[('probe_pid','123'),('test_started','inject; 8kHz PCM16'),('playback_frames','8000'),('metrics','capture_bytes=0; peak=0; inject_bytes=16000')]
  pairs += [('audio_cleanup','android.media.AudioTrack.'+op+': ok') for op in ('pause','flush','stop','release')]
  pairs += [('audio_released_state','android.media.AudioTrack; state=0'),('probe_finished','exit=0')]
  for conflicting in (False,True):
   with self.subTest(conflicting=conflicting), tempfile.TemporaryDirectory() as directory:
    report=pathlib.Path(directory)/'run.json'
    events=pairs+([('probe_finished','exit=1')] if conflicting else [])
    output='\n'.join(json.dumps({'event':name,'detail':detail,'elapsed_ms':i}) for i,(name,detail) in enumerate(events))
    result=CommandResult(0,output,HostReason.COMPLETED,OutputState.COMPLETE)
    args=['probe','inject','--serial','TEST','--consenting-test-call','--execute','--report',str(report)]
    with patch.object(sys,'argv',args), patch.object(m.shutil,'which',return_value='adb'), patch.object(m.subprocess,'run',return_value=SimpleNamespace(stdout='device')), patch.object(m,'run_command',side_effect=[CommandResult(0,'',HostReason.COMPLETED,OutputState.COMPLETE),result]), patch.object(m,'inspect_process',return_value='ended'), contextlib.redirect_stdout(io.StringIO()):
     with self.assertRaises(SystemExit) as status: m.main()
    self.assertEqual(status.exception.code,1 if conflicting else 0)
    # Real summary CLI, reading a temporary mock report only. No ADB calls.
    cli=subprocess.run([sys.executable,str(pathlib.Path(__file__).parents[1]/'tools/summarize_results.py'),str(report)],check=True,capture_output=True,text=True)
    view=json.loads(cli.stdout)
    self.assertEqual(view['mechanical_run_completed'],not conflicting)
    self.assertEqual(view,summarize(json.loads(report.read_text())))
    self.assertEqual(view['audio_route_verdict'],'not_assessed')

 def test_remove_cannot_succeed_without_absent_readback(self):
  for observed in ('absent','present','unknown'):
   with self.subTest(observed=observed), tempfile.TemporaryDirectory() as directory:
    report=pathlib.Path(directory)/'run.json'
    args=['probe','remove','--serial','TEST','--execute','--report',str(report)]
    with patch.object(sys,'argv',args), patch.object(m.shutil,'which',return_value='adb'), patch.object(m.subprocess,'run',return_value=SimpleNamespace(stdout='device')), patch.object(m,'run_command',return_value=CommandResult(0,'',HostReason.COMPLETED,OutputState.COMPLETE)), patch.object(m,'inspect_removed',return_value=observed), contextlib.redirect_stdout(io.StringIO()):
     with self.assertRaises(SystemExit) as status: m.main()
    self.assertEqual(status.exception.code,0 if observed=='absent' else 1)

 def test_dry_run_never_uses_adb_or_writes_report(self):
  with tempfile.TemporaryDirectory() as directory:
   report=pathlib.Path(directory)/'nested/result.json'
   with patch.object(sys,'argv',['probe','diagnose','--serial','TEST','--report',str(report)]), patch.object(m.subprocess,'run') as run, patch.object(m,'run_command') as command, contextlib.redirect_stdout(io.StringIO()):
    m.main()
   run.assert_not_called(); command.assert_not_called()
   self.assertFalse(report.parent.exists())

 def test_execution_reports_success_failure_and_interrupt_without_device(self):
  for code,reason in [(0,'completed'),(1,'completed'),(124,'timeout'),(130,'interrupted')]:
   with self.subTest(code=code), tempfile.TemporaryDirectory() as directory:
    report=pathlib.Path(directory)/'run.json'
    events=[('probe_pid','123',0)]
    if code: events.append(('blocked','IllegalStateException: PRIVATE_SECRET',9))
    events.append(('probe_finished','exit='+str(0 if code==0 else 1),10))
    raw='\n'.join(json.dumps({'event':e,'detail':d,'elapsed_ms':t}) for e,d,t in events)
    args=['probe','diagnose','--serial','PRIVATE_SERIAL','--execute','--report',str(report)]
    result=CommandResult(0 if code==0 else 1,raw,HostReason(reason),OutputState.COMPLETE)
    with patch.object(sys,'argv',args), patch.object(m.shutil,'which',return_value='adb'), patch.object(m.subprocess,'run',return_value=SimpleNamespace(stdout='device\n')), patch.object(m,'run_command',side_effect=[CommandResult(0,'',HostReason.COMPLETED,OutputState.COMPLETE),result]) as command, patch.object(m,'inspect_process',return_value='ended') as inspect, contextlib.redirect_stdout(io.StringIO()):
     with self.assertRaises(SystemExit) as result: m.main()
    self.assertEqual(result.exception.code,code)
    self.assertEqual(command.call_count,2)
    inspect.assert_called_once_with('PRIVATE_SERIAL',123)
    saved=json.loads(report.read_text())
    self.assertEqual(saved['execution']['reason'],reason)
    self.assertEqual(summarize(saved)['mechanical_run_completed'],code==0)
    self.assertNotIn('PRIVATE',report.read_text())
    self.assertEqual(summarize(saved)['audio_route_verdict'],'not_assessed')

 def test_existing_report_not_overwritten_and_no_push(self):
  with tempfile.TemporaryDirectory() as directory:
   report=pathlib.Path(directory)/'run.json'; report.write_text('original')
   with patch.object(sys,'argv',['probe','diagnose','--serial','TEST','--execute','--report',str(report)]), patch.object(m.shutil,'which',return_value='adb'), patch.object(m.subprocess,'run',return_value=SimpleNamespace(stdout='device')), patch.object(m,'run_command') as command, contextlib.redirect_stdout(io.StringIO()):
    with self.assertRaises(FileExistsError): m.main()
   command.assert_not_called(); self.assertEqual(report.read_text(),'original')

if __name__=='__main__': unittest.main()
