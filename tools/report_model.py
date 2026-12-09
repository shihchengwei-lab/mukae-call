"""Validated evidence is authoritative; all status views are derived here."""
import re
from enum import Enum
from dataclasses import dataclass


class ProbePhase(str, Enum):
    PREPARING = 'preparing'
    ACTIVE = 'active'
    CLEANING = 'cleaning'
    FAILED = 'failed'
    FINISHED = 'finished'
    EXPIRED = 'expired'


RESOURCES = {'diagnose': (), 'remove': (), 'capture': ('AudioRecord',), 'inject': ('AudioTrack',), 'duplex': ('AudioRecord', 'AudioTrack')}
OPERATIONS = {'AudioRecord': ('stop', 'release'), 'AudioTrack': ('pause', 'flush', 'stop', 'release')}
EVENT_FIELDS = {
    'metrics': ('capture_bytes', 'peak', 'inject_bytes'), 'playback_frames': ('frames',),
    'test_started': ('mode',), 'audio_cleanup': ('resource', 'operation', 'result'),
    'audio_released_state': ('resource', 'state'), 'probe_finished': ('exit_code',),
    'call_mode_lost': ('audio_mode',), 'blocked': ('error_type',), 'watchdog_timeout': (),
}


def _require(condition, message):
    if not condition: raise ValueError(message)


@dataclass(frozen=True)
class ProbeOperation:
    mode: str
    seconds: int
    repeat_tone: bool = False

    def __post_init__(self):
        _require(isinstance(self.mode, str) and self.mode in RESOURCES, 'Invalid mode')
        _require(type(self.seconds) is int and 1 <= self.seconds <= 10, 'Invalid duration')
        plays_audio = 'AudioTrack' in RESOURCES[self.mode]
        _require(not plays_audio or self.seconds >= 3, 'Insufficient injection drain time')
        _require(type(self.repeat_tone) is bool and
                 (not self.repeat_tone or plays_audio and self.seconds >= 7), 'Invalid repeated tone mode/duration')


def validate_report(report):
    _require(isinstance(report, dict) and report.get('schema') == 2, 'Expected evidence schema 2; legacy cached verdicts are not accepted')
    fields = {'schema', 'source', 'mode', 'seconds', 'artifact_sha256', 'execution', 'process_state', 'events', 'human_verification', 'repeat_tone', 'remote_artifact'}
    _require(set(report) == fields, 'Unexpected or missing report fields')
    _require(report['source'] in ('device_execution', 'offline_simulation'), 'Invalid source')
    mode = report['mode']
    ProbeOperation(mode, report['seconds'], report['repeat_tone'])
    digest = report['artifact_sha256']
    _require(digest is None if mode == 'remove' else isinstance(digest, str) and re.fullmatch('[0-9a-f]{64}', digest) is not None, 'Invalid artifact digest')
    execution = report['execution']
    _require(isinstance(execution, dict) and set(execution) == {'returncode', 'reason', 'output_state'}, 'Invalid execution evidence')
    _require(execution['returncode'] is None or type(execution['returncode']) is int, 'Invalid return code')
    _require(execution['reason'] in ('completed', 'timeout', 'interrupted', 'host_error'), 'Invalid host reason')
    _require(execution['reason'] != 'completed' or execution['returncode'] is not None, 'Completed process without exit evidence')
    _require(execution['output_state'] in ('complete', 'truncated', 'failed'), 'Invalid output state')
    _require(report['process_state'] in ('ended', 'running', 'unknown'), 'Invalid process state')
    _require(report['remote_artifact'] in ('absent', 'present', 'unknown') if mode == 'remove' else report['remote_artifact'] is None, 'Invalid artifact observation')
    human = report['human_verification']
    _require(isinstance(human, dict) and set(human) == {'remote_heard', 'local_no_tone', 'normal_voice_after'}, 'Invalid human evidence')
    _require(all(v is None or type(v) is bool for v in human.values()), 'Invalid human observation')
    _require(isinstance(report['events'], list), 'Invalid event stream')
    for event in report['events']:
        _require(isinstance(event, dict) and isinstance(event.get('event'), str) and event['event'] in EVENT_FIELDS, 'Unknown event')
        required = {'event', *EVENT_FIELDS[event['event']]}
        _require(required <= set(event) <= required | {'elapsed_ms'}, 'Invalid event fields')
        for key in ('elapsed_ms', 'capture_bytes', 'peak', 'inject_bytes', 'frames', 'exit_code', 'audio_mode'):
            if key in event: _require(type(event[key]) is int and event[key] >= 0, 'Invalid numeric event field')
        if 'peak' in event: _require(event['peak'] <= 32768, 'Invalid PCM16 peak')
        if 'resource' in event: _require(event['resource'] in OPERATIONS, 'Invalid resource')
        if event['event'] == 'audio_cleanup':
            _require(event['operation'] in OPERATIONS[event['resource']], 'Invalid cleanup operation')
            _require(isinstance(event['result'], str) and (event['result'] == 'ok' or re.fullmatch('[A-Za-z]+(?:Exception|Error)', event['result'])), 'Invalid cleanup outcome')
        if event['event'] == 'audio_released_state': _require(event['state'] in ('0', '1', 'unknown'), 'Invalid release state')
        if event['event'] == 'test_started': _require(event['mode'] in ('capture', 'inject', 'duplex'), 'Invalid started mode')
        if event['event'] == 'blocked': _require(isinstance(event['error_type'], str) and (event['error_type'] == 'unknown' or re.fullmatch('[A-Za-z]+(?:Exception|Error)', event['error_type'])), 'Invalid error type')


def derive_report(report):
    validate_report(report)
    mode = report['mode']
    phase = ProbePhase.PREPARING
    issues = []
    metrics = None
    frames = None
    started = False
    blocked = False
    lost = None
    finished = None
    previous_ms = None
    steps = {kind: [] for kind in RESOURCES[mode]}
    released = set()
    observed_states = set()
    for event in report['events']:
        name = event['event']
        time = event.get('elapsed_ms')
        if time is not None:
            if previous_ms is not None and time < previous_ms: issues.append('non_monotonic_events')
            previous_ms = time
        if phase in (ProbePhase.FINISHED, ProbePhase.EXPIRED):
            issues.append('event_after_terminal')
            continue
        if name == 'test_started':
            if phase != ProbePhase.PREPARING or started or event['mode'] != mode: issues.append('invalid_start')
            started = True
            phase = ProbePhase.ACTIVE
        elif name in ('metrics', 'playback_frames'):
            if phase != ProbePhase.ACTIVE: issues.append('metrics_outside_active')
            if name == 'metrics':
                if metrics is not None: issues.append('duplicate_metrics')
                metrics = event
            else:
                if frames is not None: issues.append('duplicate_playback_count')
                frames = event['frames']
        elif name in ('audio_cleanup', 'audio_released_state'):
            kind = event['resource']
            if kind not in steps:
                issues.append('unexpected_resource')
                continue
            if phase != ProbePhase.FAILED: phase = ProbePhase.CLEANING
            if name == 'audio_cleanup':
                steps[kind].append((event['operation'], event['result']))
                operations = tuple(op for op, _ in steps[kind])
                if OPERATIONS[kind][:len(operations)] != operations: issues.append('invalid_cleanup_order')
            else:
                if kind in observed_states: issues.append('duplicate_release_state')
                observed_states.add(kind)
                operations = tuple(op for op, _ in steps[kind])
                if operations != OPERATIONS[kind]: issues.append('release_state_without_cleanup')
                if operations == OPERATIONS[kind] and steps[kind][-1][1] == 'ok' and event['state'] == '0': released.add(kind)
        elif name == 'blocked':
            blocked = True
            phase = ProbePhase.FAILED
        elif name == 'call_mode_lost':
            if lost is not None: issues.append('duplicate_mode_loss')
            lost = event
        elif name == 'watchdog_timeout':
            phase = ProbePhase.EXPIRED
        elif name == 'probe_finished':
            finished = event
            phase = ProbePhase.FINISHED
            if event['exit_code'] == 0:
                if blocked or lost is not None: issues.append('success_after_failure')
                if mode in ('capture', 'inject', 'duplex'):
                    if not started or metrics is None: issues.append('success_without_audio_evidence')
                    if released != set(steps): issues.append('success_without_cleanup')
                    if metrics is not None:
                        if mode in ('capture', 'duplex') and metrics['capture_bytes'] == 0: issues.append('empty_capture')
                        # The producer verifies the full tone length. Derive PCM16 drain
                        # requirements from observed writes rather than duplicating its tone plan.
                        written = metrics['inject_bytes']
                        if mode in ('inject', 'duplex') and (written <= 0 or written % 2 or frames is None or frames < written // 2): issues.append('incomplete_injection')
                        if mode == 'capture' and (written != 0 or frames != 0): issues.append('unexpected_injection')
                        if mode == 'inject' and metrics['capture_bytes'] != 0: issues.append('unexpected_capture')
    cleanup = 'not_applicable' if not steps else ('confirmed' if not issues and released == set(steps) else 'not_confirmed')
    execution = report['execution']
    host_ok = execution == {'returncode': 0, 'reason': 'completed', 'output_state': 'complete'}
    mechanical = host_ok and not issues and finished is not None and finished['exit_code'] == 0 and report['process_state'] != 'running'
    if mode == 'remove': mechanical = host_ok and not report['events'] and report['remote_artifact'] == 'absent'
    delay = None
    if not issues and lost is not None and finished is not None and 'elapsed_ms' in lost and 'elapsed_ms' in finished:
        delay = finished['elapsed_ms'] - lost['elapsed_ms']
    return {
        'source': report['source'], 'mode': mode,
        'evidence_state': 'invalid' if issues else ('terminal' if phase in (ProbePhase.FINISHED, ProbePhase.EXPIRED) else 'incomplete'),
        'evidence_issues': sorted(set(issues)),
        'mechanical_run_completed': bool(mechanical), 'cleanup': cleanup,
        'process_state': report['process_state'], 'output_state': execution['output_state'],
        'capture_bytes': metrics['capture_bytes'] if metrics else None,
        'peak': metrics['peak'] if metrics else None,
        'inject_bytes': metrics['inject_bytes'] if metrics else None,
        'mode_loss_to_exit_ms': delay,
        'remote_heard': report['human_verification']['remote_heard'],
        'audio_route_verdict': 'not_assessed',
    }
