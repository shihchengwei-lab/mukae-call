import importlib.util, pathlib, unittest
spec=importlib.util.spec_from_file_location('launcher',pathlib.Path(__file__).parents[1]/'tools/device_probe.py')
m=importlib.util.module_from_spec(spec); spec.loader.exec_module(m)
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
if __name__=='__main__': unittest.main()
