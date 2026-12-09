"""Allowlisted per-run evidence. Never interprets mechanical success as audio-route success."""
import json
import re
import subprocess
import threading
from dataclasses import dataclass
from enum import Enum
from report_model import derive_report


class StopReason(str, Enum):
    TIMEOUT = 'timeout'
    INTERRUPTED = 'interrupted'
    HOST_ERROR = 'host_error'


class OutputState(str, Enum):
    COMPLETE = 'complete'
    TRUNCATED = 'truncated'
    FAILED = 'failed'


class _CaptureState(str, Enum):
    COLLECTING = 'collecting'
    COMPLETE = 'complete'
    TRUNCATED = 'truncated'
    FAILED = 'failed'


@dataclass(frozen=True)
class _CommandOutput:
    output: str
    output_state: OutputState

    def __post_init__(self):
        if not isinstance(self.output_state, OutputState):
            raise ValueError('Typed output state required')
        if not isinstance(self.output, str):
            raise ValueError('Captured output must be text')

    def evidence(self):
        return {'returncode': self.returncode, 'reason': self.reason, 'output_state': self.output_state.value}


@dataclass(frozen=True)
class CompletedCommand(_CommandOutput):
    returncode: int
    reason = 'completed'

    def __post_init__(self):
        super().__post_init__()
        if type(self.returncode) is not int:
            raise ValueError('Completed process requires an integer return code')

    @property
    def exit_code(self):
        if self.returncode == 0 and self.output_state != OutputState.COMPLETE:
            return 125
        return self.returncode


@dataclass(frozen=True)
class StoppedCommand(_CommandOutput):
    stop: StopReason
    returncode: int | None = None

    def __post_init__(self):
        super().__post_init__()
        if not isinstance(self.stop, StopReason):
            raise ValueError('Typed stop reason required')
        if self.returncode is not None and type(self.returncode) is not int:
            raise ValueError('Invalid return code')

    @property
    def reason(self):
        return self.stop.value

    @property
    def exit_code(self):
        return {StopReason.TIMEOUT: 124, StopReason.INTERRUPTED: 130, StopReason.HOST_ERROR: 1}[self.stop]


class _Capture:
    """Freeze once: late readers can never mutate a returned execution snapshot."""
    def __init__(self):
        self.lock = threading.Lock()
        self.chunks = []
        self.state = _CaptureState.COLLECTING

    def append(self, line):
        with self.lock:
            if self.state == _CaptureState.COLLECTING: self.chunks.append(line)

    def finish(self, state):
        with self.lock:
            if self.state == _CaptureState.COLLECTING: self.state = _CaptureState(state.value)

    def freeze(self):
        with self.lock:
            if self.state == _CaptureState.COLLECTING: self.state = _CaptureState.TRUNCATED
            return ''.join(self.chunks), OutputState(self.state.value)


def run_command(command, timeout, drain_timeout=2):
    """Process exit and output EOF are independent facts; no presentation callbacks."""
    if timeout <= 0 or drain_timeout < 0: raise ValueError('Invalid execution/drain timeout')
    process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
    capture = _Capture()
    def read_output():
        try:
            for line in process.stdout: capture.append(line)
            capture.finish(OutputState.COMPLETE)
        except Exception:
            capture.finish(OutputState.FAILED)
        finally:
            process.stdout.close()
    reader = threading.Thread(target=read_output, daemon=True)
    reader.start()
    reason = None
    try:
        process.wait(timeout=timeout)
    except (subprocess.TimeoutExpired, KeyboardInterrupt) as failure:
        reason = StopReason.TIMEOUT if isinstance(failure, subprocess.TimeoutExpired) else StopReason.INTERRUPTED
        # Only the local adb client is terminated. Android watchdog is independent.
        try:
            process.kill()
            process.wait(timeout=5)
        except (OSError, subprocess.TimeoutExpired): pass
    except OSError:
        reason = StopReason.HOST_ERROR
    try: reader.join(timeout=drain_timeout)
    except KeyboardInterrupt: reason = StopReason.INTERRUPTED
    output, output_state = capture.freeze()
    if reason is None:
        return CompletedCommand(output, output_state, process.returncode)
    return StoppedCommand(output, output_state, reason, process.returncode)


def parse_events(output):
    events = []
    pid = None
    for line in output.splitlines():
        try:
            raw = json.loads(line)
        except (ValueError, TypeError):
            continue
        if not isinstance(raw, dict):
            continue
        name, detail = raw.get('event'), raw.get('detail')
        if not isinstance(detail, str):
            continue
        if name == 'probe_pid' and re.fullmatch(r'[1-9][0-9]{0,9}', detail):
            pid = int(detail)  # Used transiently to inspect only this probe. Not persisted.
        event = {'event': name}
        if name == 'metrics':
            match = re.fullmatch(r'capture_bytes=(\d+); peak=(\d+); inject_bytes=(\d+)', detail)
            if not match:
                continue
            event.update(zip(('capture_bytes', 'peak', 'inject_bytes'), map(int, match.groups())))
        elif name == 'playback_frames' and detail.isdecimal():
            event['frames'] = int(detail)
        elif name == 'test_started' and detail.split(';')[0] in ('capture', 'inject', 'duplex'):
            event['mode'] = detail.split(';')[0]
        elif name == 'audio_cleanup':
            match = re.fullmatch(r'android.media.(AudioRecord|AudioTrack)\.(stop|pause|flush|release): (ok|[A-Za-z]+Exception|[A-Za-z]+Error)', detail)
            if not match:
                continue
            event.update(zip(('resource', 'operation', 'result'), match.groups()))
        elif name == 'audio_released_state':
            match = re.fullmatch(r'android.media.(AudioRecord|AudioTrack); state=(0|1|unknown)', detail)
            if not match:
                continue
            event['resource'], event['state'] = match.groups()
        elif name == 'probe_finished' and re.fullmatch(r'exit=[0-9]+', detail):
            event['exit_code'] = int(detail[5:])
        elif name == 'call_mode_lost' and re.fullmatch(r'mode=[0-9]+', detail):
            event['audio_mode'] = int(detail[5:])
        elif name == 'blocked':
            match = re.match(r'^([A-Za-z]+(?:Exception|Error)):', detail)
            event['error_type'] = match[1] if match else 'unknown'
        elif name == 'watchdog_timeout':
            pass
        else:
            continue  # No arbitrary exception messages, serials, transcripts, or raw log lines.
        elapsed = raw.get('elapsed_ms')
        if type(elapsed) is int and elapsed >= 0:
            event['elapsed_ms'] = elapsed
        events.append(event)
    return events, pid


def inspect_process(serial, pid, run=subprocess.run):
    if type(pid) is not int or not 0 < pid <= 2147483647:
        return 'unknown'
    # Read only the known PID; never enumerate or kill other processes.
    command = f'if [ ! -d /proc/{pid} ]; then echo PROBE_ENDED; elif [ -r /proc/{pid}/cmdline ]; then cat /proc/{pid}/cmdline; else echo PROBE_UNKNOWN; fi'
    try:
        result = run(['adb', '-s', serial, 'shell', command], capture_output=True, timeout=5)
        if result.returncode:
            return 'unknown'
        output = result.stdout
        if isinstance(output, str):
            output = output.encode()
        if output.strip() == b'PROBE_ENDED':
            return 'ended'
        if b'dev.pixelprobe.Main' in output.replace(b'\0', b' ').split():
            return 'running'
        if output and output.strip() != b'PROBE_UNKNOWN':
            return 'ended'  # PID was reused by a different program.
    except (OSError, subprocess.TimeoutExpired):
        pass
    return 'unknown'


def inspect_removed(serial, run=subprocess.run):
    command = 'if [ ! -x /data/local/tmp ]; then echo PROBE_UNKNOWN; elif [ -e /data/local/tmp/pixel-call-probe.jar ]; then echo PROBE_PRESENT; else echo PROBE_ABSENT; fi'
    try:
        result = run(['adb', '-s', serial, 'shell', command], capture_output=True, text=True, timeout=5)
        if result.returncode == 0:
            return {'PROBE_ABSENT': 'absent', 'PROBE_PRESENT': 'present'}.get(result.stdout.strip(), 'unknown')
    except (OSError, subprocess.TimeoutExpired):
        pass
    return 'unknown'


def make_report(mode, seconds, digest, result, events, process_state, source='device_execution', repeat_tone=False, remote_artifact=None):
    report = {
        'schema': 2, 'source': source, 'mode': mode, 'seconds': seconds,
        'artifact_sha256': digest, 'execution': result.evidence(),
        'process_state': process_state, 'events': events,
        'human_verification': {'remote_heard': None, 'local_no_tone': None, 'normal_voice_after': None},
        'repeat_tone': repeat_tone, 'remote_artifact': remote_artifact,
    }
    derive_report(report)  # Validate boundary data before persistence; do not store derived views.
    return report
