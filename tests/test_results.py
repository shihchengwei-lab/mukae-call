import io
import json
import pathlib
import subprocess
import sys
import threading
import unittest
from dataclasses import FrozenInstanceError
from types import SimpleNamespace
from unittest.mock import Mock, patch

sys.path.insert(0, str(pathlib.Path(__file__).parents[1]/'tools'))
from probe_results import parse_events, make_report, inspect_process, inspect_removed, run_command, CompletedCommand, StoppedCommand, StopReason, OutputState
from summarize_results import summarize

DIGEST = 'a' * 64


def lines(*events):
    return '\n'.join(json.dumps({'event': name, 'detail': detail, 'elapsed_ms': time}) for name, detail, time in events)


def complete_events(mode='inject'):
    capture = mode in ('capture', 'duplex')
    inject = mode in ('inject', 'duplex')
    events = [dict(event='test_started', mode=mode), dict(event='playback_frames', frames=8000 if inject else 0),
              dict(event='metrics', capture_bytes=16000 if capture else 0, peak=100 if capture else 0, inject_bytes=16000 if inject else 0)]
    for resource, operations in [('AudioRecord', ('stop', 'release')), ('AudioTrack', ('pause', 'flush', 'stop', 'release'))]:
        if (resource == 'AudioRecord' and capture) or (resource == 'AudioTrack' and inject):
            events.extend(dict(event='audio_cleanup', resource=resource, operation=op, result='ok') for op in operations)
            events.append(dict(event='audio_released_state', resource=resource, state='0'))
    events.append(dict(event='probe_finished', exit_code=0))
    return events


def evidence(events, mode='inject', result=None, process_state='ended'):
    return make_report(mode, 8, DIGEST, result or CompletedCommand('', OutputState.COMPLETE, 0), events, process_state, source='offline_simulation')


class ResultsTest(unittest.TestCase):
    def test_allowlist_drops_private_data(self):
        raw = lines(('probe_pid', '123', 0), ('blocked', 'SecurityException: phone=SECRET key=SECRET', 1),
                    ('unknown', 'SECRET', 2), ('metrics', 'capture_bytes=4; peak=3; inject_bytes=0', 3))
        events, pid = parse_events('not json SECRET\n'+raw+'\n[]\n42')
        report = evidence(events)
        self.assertEqual(pid, 123)
        self.assertNotIn('SECRET', json.dumps(report))
        self.assertNotIn('probe_pid', json.dumps(report))
        self.assertEqual(events[0]['error_type'], 'SecurityException')

    def test_mechanical_success_does_not_pass_audio(self):
        report = evidence(complete_events())
        view = summarize(report)
        self.assertTrue(view['mechanical_run_completed'])
        self.assertEqual(view['cleanup'], 'confirmed')
        self.assertIsNone(report['human_verification']['remote_heard'])
        self.assertEqual(view['audio_route_verdict'], 'not_assessed')

    def test_duplex_requires_both_resources(self):
        events = complete_events('duplex')
        complete = evidence(events, mode='duplex')
        self.assertTrue(summarize(complete)['mechanical_run_completed'])
        incomplete = [e for e in events if e.get('resource') != 'AudioRecord']
        view = summarize(evidence(incomplete, mode='duplex'))
        self.assertFalse(view['mechanical_run_completed'])
        self.assertEqual(view['cleanup'], 'not_confirmed')

    def test_failed_release_not_hidden_by_zero_state(self):
        events = complete_events()
        next(e for e in events if e.get('operation') == 'release')['result'] = 'IllegalStateException'
        self.assertEqual(summarize(evidence(events))['cleanup'], 'not_confirmed')

    def test_missing_state_and_missing_end_are_unknown(self):
        view = summarize(evidence([], mode='capture', process_state='unknown'))
        self.assertFalse(view['mechanical_run_completed'])
        self.assertEqual(view['cleanup'], 'not_confirmed')
        self.assertEqual(view['evidence_state'], 'incomplete')

    def test_mode_loss_timing_does_not_use_wall_clock(self):
        events, _ = parse_events(lines(('call_mode_lost', 'mode=0', 3000), ('probe_finished', 'exit=1', 3042)))
        report = evidence(events, mode='duplex', result=CompletedCommand('', OutputState.COMPLETE, 1))
        self.assertEqual(summarize(report)['mode_loss_to_exit_ms'], 42)
        self.assertEqual(summarize(report)['source'], 'offline_simulation')

    def test_conflicting_terminal_events_cannot_report_success(self):
        events = complete_events() + [dict(event='probe_finished', exit_code=1)]
        view = summarize(evidence(events))
        self.assertEqual(view['evidence_state'], 'invalid')
        self.assertFalse(view['mechanical_run_completed'])
        self.assertEqual(view['cleanup'], 'not_confirmed')
        self.assertIn('event_after_terminal', view['evidence_issues'])

    def test_exit_zero_without_audio_evidence_is_invalid(self):
        view = summarize(evidence([dict(event='probe_finished', exit_code=0)]))
        self.assertFalse(view['mechanical_run_completed'])
        self.assertIn('success_without_audio_evidence', view['evidence_issues'])

    def test_mode_constraints_and_unfinished_playback_are_not_success(self):
        for mode, field, value, issue in [('capture','inject_bytes',2,'unexpected_injection'),('inject','capture_bytes',2,'unexpected_capture'),('inject','inject_bytes',32000,'incomplete_injection')]:
            events=complete_events(mode)
            next(e for e in events if e['event']=='metrics')[field]=value
            with self.subTest(mode=mode,field=field):
                view=summarize(evidence(events,mode=mode))
                self.assertFalse(view['mechanical_run_completed'])
                self.assertIn(issue,view['evidence_issues'])

    def test_wrong_order_and_non_monotonic_events_are_invalid(self):
        events = complete_events()
        events[3], events[4] = events[4], events[3]
        self.assertIn('invalid_cleanup_order', summarize(evidence(events))['evidence_issues'])
        events = complete_events()
        events[0]['elapsed_ms'], events[-1]['elapsed_ms'] = 200, 100
        self.assertIn('non_monotonic_events', summarize(evidence(events))['evidence_issues'])

    def test_duplicate_failed_state_cannot_be_replaced_by_success(self):
        events = complete_events()
        index = next(i for i,e in enumerate(events) if e['event']=='audio_released_state')
        events.insert(index, dict(event='audio_released_state', resource='AudioTrack', state='1'))
        view = summarize(evidence(events))
        self.assertIn('duplicate_release_state',view['evidence_issues'])
        self.assertFalse(view['mechanical_run_completed'])

    def test_report_has_no_synchronized_verdict_copies(self):
        report = evidence(complete_events())
        for key in ('mechanical_run_completed', 'cleanup'):
            with self.subTest(key=key):
                self.assertNotIn(key, report)
                with self.assertRaises(ValueError): summarize({**report, key: True})
        with self.assertRaises(ValueError): summarize({'schema': 1, 'source': 'offline_simulation', 'events': [], 'cleanup': 'confirmed'})

    def test_report_rejects_invalid_boundary_facts(self):
        for key, value in [('mode', 'unknown'), ('seconds', True), ('seconds', 0), ('artifact_sha256', 'bad'), ('repeat_tone', 'yes')]:
            report = evidence(complete_events()); report[key] = value
            with self.subTest(key=key), self.assertRaises(ValueError): summarize(report)
        report = evidence(complete_events()); report['human_verification']['remote_heard'] = 'yes'
        with self.assertRaises(ValueError): summarize(report)

        for invalid_returncode in (None, True):
            report = evidence(complete_events())
            report['execution']['returncode'] = invalid_returncode
            with self.subTest(returncode=invalid_returncode), self.assertRaises(ValueError):
                summarize(report)

    def test_process_and_output_observations_can_block_completion(self):
        for state in ('running',):
            self.assertFalse(summarize(evidence(complete_events(), process_state=state))['mechanical_run_completed'])
        for output in (OutputState.TRUNCATED, OutputState.FAILED):
            report = evidence(complete_events(), result=CompletedCommand('', output, 0))
            self.assertFalse(summarize(report)['mechanical_run_completed'])

    def test_process_inspection_is_scoped_and_never_kills(self):
        run = Mock(return_value=SimpleNamespace(returncode=0, stdout=b'PROBE_ENDED\n'))
        self.assertEqual(inspect_process('TEST', 123, run), 'ended')
        command = run.call_args.args[0]
        self.assertEqual(command[:4], ['adb', '-s', 'TEST', 'shell'])
        self.assertIn('/proc/123', command[4]); self.assertNotIn('kill', command[4])
        run.return_value.stdout = b'app_process\0/system/bin\0dev.pixelprobe.Main\0capture\0'
        self.assertEqual(inspect_process('TEST', 123, run), 'running')
        run.return_value.stdout = b'different-program\0'
        self.assertEqual(inspect_process('TEST', 123, run), 'ended')

    def test_process_unreadable_disconnected_or_invalid_pid(self):
        run = Mock(return_value=SimpleNamespace(returncode=1, stdout=b''))
        self.assertEqual(inspect_process('TEST', 123, run), 'unknown')
        run.side_effect = subprocess.TimeoutExpired('adb', 5)
        self.assertEqual(inspect_process('TEST', 123, run), 'unknown')
        run.reset_mock()
        self.assertEqual(inspect_process('TEST', '123;bad', run), 'unknown'); run.assert_not_called()

    def test_removal_requires_readback(self):
        run = Mock(return_value=SimpleNamespace(returncode=0, stdout='PROBE_ABSENT\n'))
        self.assertEqual(inspect_removed('TEST', run), 'absent')
        run.return_value.stdout = 'PROBE_PRESENT\n'
        self.assertEqual(inspect_removed('TEST', run), 'present')
        run.return_value.returncode = 1
        self.assertEqual(inspect_removed('TEST', run), 'unknown')
        for state in ('absent', 'present', 'unknown'):
            report = make_report('remove', 5, None, CompletedCommand('', OutputState.COMPLETE, 0), [], 'unknown', source='offline_simulation', remote_artifact=state)
            self.assertEqual(summarize(report)['mechanical_run_completed'], state == 'absent')

    def test_timeout_and_interrupt_keep_partial_events(self):
        for failure, expected in [(subprocess.TimeoutExpired('adb', 1), 124), (KeyboardInterrupt(), 130)]:
            process = Mock(returncode=-1); process.stdout = io.StringIO('partial-event\n'); process.wait.side_effect = [failure, -1]
            with patch('probe_results.subprocess.Popen', return_value=process): result = run_command(['offline-mock'], 1)
            self.assertEqual(result.exit_code, expected); self.assertEqual(result.output, 'partial-event\n')
            process.kill.assert_called_once_with()

    def test_slow_reader_returns_frozen_truncated_snapshot(self):
        gate, ready, closed = threading.Event(), threading.Event(), threading.Event()
        class SlowOutput:
            def __iter__(self):
                yield 'first\n'
                ready.set(); gate.wait(5)
                yield 'final-event\n'
            def close(self): closed.set()
        process = Mock(returncode=0); process.stdout = SlowOutput(); process.wait.side_effect = lambda timeout: ready.wait(1)
        try:
            with patch('probe_results.subprocess.Popen', return_value=process): result = run_command(['offline-mock'], 1, drain_timeout=0.01)
            self.assertEqual(result.output, 'first\n'); self.assertEqual(result.output_state, OutputState.TRUNCATED)
            self.assertEqual(result.exit_code, 125)
            with self.assertRaises(FrozenInstanceError): result.output = 'changed'
        finally: gate.set()
        self.assertTrue(closed.wait(2)); self.assertEqual(result.output, 'first\n')

    def test_reader_exception_is_failed_not_complete(self):
        class BrokenOutput:
            def __iter__(self): raise OSError('offline failure')
            def close(self): pass
        process = Mock(returncode=0); process.stdout = BrokenOutput()
        with patch('probe_results.subprocess.Popen', return_value=process): result = run_command(['offline-mock'], 1)
        self.assertEqual(result.output_state, OutputState.FAILED); self.assertEqual(result.exit_code, 125)

    def test_process_result_boundary_accepts_only_valid_evidence(self):
        for invalid in (None, True, '0'):
            with self.subTest(returncode=invalid), self.assertRaises(ValueError):
                CompletedCommand('', OutputState.COMPLETE, invalid)
        with self.assertRaises(ValueError):
            CompletedCommand('', 'complete', 0)
        for reason, exit_code in ((StopReason.TIMEOUT, 124), (StopReason.INTERRUPTED, 130),
                                  (StopReason.HOST_ERROR, 1)):
            with self.subTest(reason=reason):
                result = StoppedCommand('partial', OutputState.TRUNCATED, reason)
                self.assertEqual(result.exit_code, exit_code)
                self.assertIsNone(result.evidence()['returncode'])
        with self.assertRaises(ValueError):
            StoppedCommand('', OutputState.COMPLETE, 'completed')

    def test_real_local_helper_capture_and_timeout(self):
        result = run_command([sys.executable, '-u', '-c', 'print("event-ready")'], 5)
        self.assertEqual(result.exit_code, 0); self.assertEqual(result.output_state, OutputState.COMPLETE)
        self.assertIn('event-ready', result.output)
        result = run_command([sys.executable, '-u', '-c', 'import time; print("started"); time.sleep(10)'], 1)
        self.assertEqual(result.exit_code, 124); self.assertEqual(result.reason, StopReason.TIMEOUT)
        self.assertIn('started', result.output)


if __name__ == '__main__': unittest.main()
