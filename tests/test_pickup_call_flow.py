import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from pickup_form_stubs import form_stubs
from pickup_phone_stubs import phone_stubs


ROOT = Path(__file__).resolve().parents[1]
MOBILE = ROOT / "app/src/main/java/dev/pixelprobe/mobile"


def java_tool(name):
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        suffix = ".exe" if os.name == "nt" else ""
        tool = Path(java_home) / "bin" / (name + suffix)
        if tool.is_file():
            return str(tool)
    return shutil.which(name)


def kotlin_compiler():
    """The Kotlin compiler and its standard library, from KOTLIN_HOME or kotlinc on PATH."""
    home = os.environ.get("KOTLIN_HOME")
    if not home:
        found = shutil.which("kotlinc")
        home = found and Path(found).resolve().parent.parent
    if not home:
        return None, None
    suffix = ".bat" if os.name == "nt" else ""
    compiler, stdlib = Path(home) / "bin" / ("kotlinc" + suffix), Path(home) / "lib/kotlin-stdlib.jar"
    return (str(compiler), stdlib) if compiler.is_file() and stdlib.is_file() else (None, None)


def compile_mixed(javac, kotlinc, stdlib, output, sources, classpath=()):
    """Kotlin first, reading the Java sources it refers to, then Java against the Kotlin classes."""
    kotlin = [str(path) for path in sources if str(path).endswith(".kt")]
    java = [str(path) for path in sources if str(path).endswith(".java")]
    path = os.pathsep.join(map(str, [output, *classpath, stdlib]))
    if kotlin:
        subprocess.run([kotlinc, "-jvm-target", "17", "-nowarn", "-cp", path, "-d", output, *kotlin, *java],
                       check=True)
    subprocess.run([javac, "-encoding", "UTF-8", "-cp", path, "-d", output, *java], check=True)
    return path


def debug_config(output):
    config = Path(output) / "BuildConfig.java"
    config.write_text("package dev.pixelprobe.mobile; final class BuildConfig { static final boolean DEBUG = true; }")
    return config


def rejected_lines(test, kotlinc, output, sources, header, illegal):
    """Compile one illegal line per row and assert the compiler rejects every row."""
    probe = Path(output) / "Illegal.kt"
    probe.write_text(header + "".join(f"    {line}\n" for line in illegal) + "}\n", encoding="utf-8")
    compiled = subprocess.run([kotlinc, "-jvm-target", "17", "-nowarn", "-d", str(Path(output) / "illegal"),
                               str(probe), *map(str, sources)],
                              capture_output=True, text=True, encoding="utf-8")
    test.assertNotEqual(compiled.returncode, 0, "An illegal transition compiled")
    rejected = {int(line.split(":")[1]) for line in compiled.stderr.splitlines()
                if line.startswith(str(probe)) and ": error:" in line}
    first = header.count("\n") + 1
    for number, line in enumerate(illegal, start=first):
        test.assertIn(number, rejected, f"Compiled an illegal transition: {line}")


class PickupCallTests(unittest.TestCase):
    def test_phone_audio_core_and_lifecycle(self):
        javac, java = java_tool("javac"), java_tool("java")
        if not javac or not java:
            self.skipTest("Java 17+ is required")
        with tempfile.TemporaryDirectory() as output:
            sources = [*sorted(MOBILE.parent.glob("*.java")),
                       ROOT / "tests/CoreTest.java", ROOT / "tests/LifecycleTest.java"]
            subprocess.run([javac, "-encoding", "UTF-8", "-d", output, *map(str, sources)], check=True)
            for suite in ("CoreTest", "dev.pixelprobe.LifecycleTest"):
                subprocess.run([java, "-cp", output, suite], check=True)

    def test_simulation_and_call_order(self):
        javac, java = java_tool("javac"), java_tool("java")
        kotlinc, stdlib = kotlin_compiler()
        if not javac or not java or not kotlinc:
            self.skipTest("Java 17+ and the Kotlin compiler are required for the Android call flow test")
        app_sources = [MOBILE / name for name in
                       ("PickupCallFlow.kt", "PickupConversation.java", "ArrivalSimulation.java",
                        "ArrivalRoute.java", "LivePlayback.java")]
        sources = [ROOT / "tests/mobile/PickupCallTest.java", *app_sources,
                   *sorted(MOBILE.parent.glob("*.java"))]
        with tempfile.TemporaryDirectory() as output:
            sources.append(debug_config(output))
            classpath = compile_mixed(javac, kotlinc, stdlib, output, sources)
            subprocess.run([java, "-cp", classpath, "dev.pixelprobe.mobile.PickupCallTest"], check=True)

    def test_illegal_transitions_do_not_compile(self):
        kotlinc, _ = kotlin_compiler()
        if not java_tool("javac") or not kotlinc:
            self.skipTest("Java 17+ and the Kotlin compiler are required for the call flow types")
        flow = [MOBILE / "PickupCallFlow.kt", MOBILE / "PickupConversation.java"]
        legal = """
            package dev.pixelprobe.mobile
            import dev.pixelprobe.mobile.PickupCallFlow.State
            fun legal() {
                val dialing: State.Dialing = State.Ready.dial()
                val ringing: State.Ringing = dialing.ring()
                val connected: State.Connected = ringing.connect()
                val ended: State.Ended.AfterAgent = connected.hangUp()
                val timedOut: State.Ended.TimedOut = dialing.expire().drop()
                val dropped: State.Ended.NoConnection = ringing.drop()
                val unobserved: State.Unobserved = dialing.unobserve("pending")
            }
        """
        # Each line names a transition the call flow must never take.
        illegal = [
            "State.Ready.connect()",
            "State.Ready.ring()",
            "State.Ready.unobserve(\"pending\")",
            "State.Ready.drop()",
            "State.Ready.dial().ring().ring()",
            "State.Ready.dial().connect().connect()",
            "State.Ready.dial().connect().expire()",
            "State.Ready.dial().connect().unobserve(\"pending\")",
            "State.Ready.dial().connect().drop()",
            "State.Ready.dial().expire().connect()",
            "State.Ready.dial().expire().hangUp()",
            "State.Ready.dial().unobserve(\"pending\").drop()",
            "State.Ready.dial().unobserve(\"pending\").connect()",
            "State.Ready.dial().drop().hangUp()",
            "State.Ready.dial().connect().hangUp().drop()",
            "State.Ready.dial().ring().hangUp()",
            "State.Dialing(State.Ready).connect().dial()",
            "State.Connected(State.Ready)",
            "State.Ringing(State.Ready)",
            "State.Ended.AfterAgent(State.Ready.dial())",
            "State.Ended.TimedOut(State.Ready.dial())",
            "State.Unobserved(State.Ready, \"pending\")",
        ]
        with tempfile.TemporaryDirectory() as output:
            config = debug_config(output)
            probe = Path(output) / "Probe.kt"
            probe.write_text(legal, encoding="utf-8")
            subprocess.run([kotlinc, "-jvm-target", "17", "-nowarn", "-d", output,
                            str(probe), *map(str, flow), str(config)], check=True)
            header = "package dev.pixelprobe.mobile\nimport dev.pixelprobe.mobile.PickupCallFlow.State\nfun illegal() {\n"
            rejected_lines(self, kotlinc, output, [*flow, config], header, illegal)

    def test_attempt_socket_and_worker_states(self):
        kotlinc, stdlib = kotlin_compiler()
        javac, java = java_tool("javac"), java_tool("java")
        if not javac or not java or not kotlinc:
            self.skipTest("Java 17+ and the Kotlin compiler are required for the state types")
        states = [MOBILE / name for name in ("AttemptState.kt", "LiveSession.kt", "ProbeWorker.kt", "LiveProgress.java",
                                             "KeyPad.kt", "PickupCallFlow.kt", "PickupConversation.java", "GuestRomaji.java")]
        # Every legal path, with what each state reports along the way.
        legal = """
            @file:JvmName("StateChecks")
            package dev.pixelprobe.mobile
            fun main() {
                val active: AgentState.Active = AgentState.Active
                var armed = 0L
                val deadline = StopDeadline.arm({ ms, _ -> armed = ms }, Runnable {})
                check(armed == StopDeadline.STOP_LIMIT_MS && deadline.afterMs == armed)
                val asked: AgentState.Stopping = active.stop(deadline)
                check(asked.deadline === deadline)
                val settled: AgentState.Settled = asked.end().settle()
                val ended: AgentState.Ending = active.end()
                check(ended.settle() !== settled)
                val released: AudioBinding.Released = AudioBinding.Unbound.bind().unbind().done()
                val live: LiveSession.Live = LiveSession.Opening.start()
                check(live.fail("lost").reason == "lost" && LiveSession.Opening.fail("early").reason == "early")
                // However the read thread stops, the session ends.
                val ends = listOf(ReadEnd.Returned, ReadEnd.Threw(StackOverflowError()))
                for (end in ends) for (requested in listOf(true, false)) for (from in listOf(LiveSession.Opening, live)) {
                    val after: LiveSession.Ended = from.readEnded(end, requested)
                    check((after is LiveSession.Closed) == (end == ReadEnd.Returned && requested))
                }
                val running = ProbeWorker.Idle.READY.begin()
                check(running.label == "RUNNING" && !running.cancelled)
                val stopping = running.cancel()
                check(stopping.label == "STOPPING" && stopping.cancelled)
                check(running.finish(0).label == "DONE" && !running.finish(0).cancelled)
                check(stopping.finish(0).label == "STOPPED" && stopping.finish(0).cancelled)
                check(running.finish(1).label == "ERROR" && stopping.finish(1).label == "ERROR")
                val closing: ProbeWorker.Closing = stopping.close()
                check(closing.cancelled && running.close().label == "STOPPING")
                check(stopping.finish(0).begin().label == "RUNNING")
                val agent = LiveStage.Agent(LiveStage.Idle)
                check(LiveStage.Idle.code == LiveProgress.IDLE && agent.code == LiveProgress.AGENT)
                check(agent.release().code == LiveProgress.AUDIO_RELEASED)
                check(agent.release().finish().code == LiveProgress.FINISHED)
                check(agent.fail().code == LiveProgress.AUDIO_FAILED && agent.release().fail().code == LiveProgress.AUDIO_FAILED)
                check(LiveStage.Agent(agent.fail()).code == LiveProgress.AGENT)
                // Keys are pressed one at a time in a connected call, and every request gets one answer.
                val line = PickupCallFlow.State.Ready.dial().connect()
                val keys = DialKeys.parse("\uFF11#")!!
                check(keys.text == "1#" && DialKeys.parse("12345") == null && DialKeys.parse("1a") == null
                        && DialKeys.parse("") == null && DialKeys.parse(null) == null)
                val answers = mutableListOf<String>()
                val first: KeyPad.Pressing = KeyPad.Idle.press(line, keys) { answers.add(it) }
                val second = first.next() as KeyPad.Pressing
                check(first.key == '1' && second.key == '#' && answers.isEmpty())
                val idle: KeyPad.Open = second.next()
                check(idle === KeyPad.Idle && answers == listOf(KeyOutcome.pressed(keys)))
                val cut: KeyPad.Closed = KeyPad.Idle.press(line, keys) { answers.add(it) }.next().close()
                check(answers.last() == KeyOutcome.stopped(1, keys))
                val shut: KeyPad.Closed = KeyPad.Idle.close()
                check(GuestRomaji.parse(" wei  shih-cheng ")!!.text() == "WEI SHIH-CHENG"
                        && GuestRomaji.parse("\uFF33ATO")!!.text() == "SATO" && GuestRomaji.parse("O\u2019HARA")!!.text() == "O'HARA"
                        && GuestRomaji.parse("魏士政") == null && GuestRomaji.parse("A  -B") == null
                        && GuestRomaji.parse("  ") == null && GuestRomaji.parse("A".repeat(61)) == null)
                println("ok")
            }
        """
        # Each line names a transition these states must never take.
        illegal = [
            "AgentState.Active.settle()",
            "AgentState.Active.stop()",
            "AgentState.Active.stop(d).stop(d)",
            "AgentState.Stopping(AgentState.Active)",
            "StopDeadline(10_000L)",
            "AgentState.Active.end().end()",
            "AgentState.Active.end().stop(d)",
            "AgentState.Active.end().settle().end()",
            "AgentState.Stopping(AgentState.Active.end(), d)",
            "AgentState.Settled(AgentState.Active)",
            "AudioBinding.Unbound.unbind()",
            "AudioBinding.Unbound.done()",
            "AudioBinding.Unbound.bind().bind()",
            "AudioBinding.Unbound.bind().unbind().bind()",
            "AudioBinding.Unbound.bind().unbind().done().bind()",
            "AudioBinding.Released(AudioBinding.Unbound.bind())",
            "LiveSession.Opening.start().start()",
            "LiveSession.Opening.fail(\"x\").fail(\"y\")",
            "LiveSession.Opening.fail(\"x\").start()",
            "LiveSession.Live(LiveSession.Opening.start())",
            "LiveSession.Failed(LiveSession.Opening.fail(\"x\"), \"y\")",
            "LiveSession.Opening.fail(\"x\").readEnded(ReadEnd.Returned, true)",
            "LiveSession.Closed(LiveSession.Opening.fail(\"x\"))",
            "val stillHealthy: LiveSession.Healthy = LiveSession.Opening.readEnded(ReadEnd.Returned, false)",
            "ProbeWorker.Idle.READY.cancel()",
            "ProbeWorker.Idle.READY.close()",
            "ProbeWorker.Idle.READY.finish(0)",
            "ProbeWorker.Idle.READY.begin().begin()",
            "ProbeWorker.Idle.READY.begin().cancel().cancel()",
            "ProbeWorker.Idle.READY.begin().close().finish(0)",
            "ProbeWorker.Idle.READY.begin().close().close()",
            "ProbeWorker.Idle.READY.begin().close().begin()",
            "ProbeWorker.Idle(\"DONE\", false)",
            "ProbeWorker.Idle.after(ProbeWorker.Idle.READY.begin().close(), 0)",
            "LiveStage.Idle.release()",
            "LiveStage.Idle.fail()",
            "LiveStage.Agent(LiveStage.Idle).finish()",
            "LiveStage.Agent(LiveStage.Idle).release().release()",
            "LiveStage.Agent(LiveStage.Idle).release().finish().fail()",
            "LiveStage.Agent(LiveStage.Idle).fail().fail()",
            "LiveStage.Finished(LiveStage.Agent(LiveStage.Idle))",
            "LiveStage.Failed(LiveStage.Idle)",
            "KeyPad.Idle.press(PickupCallFlow.State.Ready, k) {}",
            "KeyPad.Idle.press(PickupCallFlow.State.Ready.dial(), k) {}",
            "KeyPad.Idle.press(PickupCallFlow.State.Ready.dial().ring(), k) {}",
            "KeyPad.Idle.press(line.hangUp(), k) {}",
            "KeyPad.Idle.press(line, \"1\") {}",
            "KeyPad.Idle.press(line, k) {}.press(line, k) {}",
            "KeyPad.Idle.close().press(line, k) {}",
            "KeyPad.Idle.close().close()",
            "KeyPad.Idle.press(line, k) {}.close().next()",
            "KeyPad.Pressing(KeyPad.Idle.close(), line, k) {}",
            "KeyPad.Pressing(line, k, {}, 1)",
            "KeyPad.Closed(KeyPad.Idle.close())",
            "DialKeys(\"1\")",
            "GuestRomaji(\"SATO\")",
        ]
        with tempfile.TemporaryDirectory() as output:
            states.append(debug_config(output))
            probe = Path(output) / "StateChecks.kt"
            probe.write_text(legal, encoding="utf-8")
            path = compile_mixed(javac, kotlinc, stdlib, output, [probe, *states])
            ran = subprocess.run([java, "-cp", path, "dev.pixelprobe.mobile.StateChecks"],
                                 capture_output=True, text=True, encoding="utf-8")
            self.assertEqual(ran.returncode, 0, ran.stderr)
            self.assertEqual(ran.stdout.strip(), "ok")
            rejected_lines(self, kotlinc, output, states, "package dev.pixelprobe.mobile\nfun illegal() {\n"
                           "val d = StopDeadline.arm({ _, _ -> }, Runnable {})\n"
                           "val line = PickupCallFlow.State.Ready.dial().connect()\n"
                           "val k = DialKeys.parse(\"1\")!!\n", illegal)

    def test_duplex_audio_carrier_and_report(self):
        javac, java = java_tool("javac"), java_tool("java")
        kotlinc, stdlib = kotlin_compiler()
        if not javac or not java or not kotlinc:
            self.skipTest("Java 17+ and the Kotlin compiler are required")
        sdk_roots = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"),
                     Path.home() / "Android/Sdk", Path.home() / "AppData/Local/Android/Sdk"]
        platform = next((Path(root) / "platforms/android-36/android.jar" for root in sdk_roots
                         if root and (Path(root) / "platforms/android-36/android.jar").is_file()), None)
        cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
        dependencies = [next(cache.glob(pattern), None) for pattern in (
            "org.json/json/*/*/*.jar", "org.java-websocket/Java-WebSocket/1.6.0/*/*.jar",
            "org.slf4j/slf4j-api/2.0.13/*/*.jar",
        )]
        if not platform or any(jar is None for jar in dependencies):
            self.skipTest("Android SDK 36 and cached JVM JSON, WebSocket and SLF4J libraries are required")
        sources = [ROOT / "tests/mobile/DialogueTimingReplay.java", ROOT / "tests/mobile/LateCaptionTest.java",
                   ROOT / "tests/mobile/FuzzRegressionTest.java", ROOT / "tests/mobile/PhoneKeysTest.java",
                   *[MOBILE / (name + ".java") for name in (
                       "HotelReplyNotes", "WholeCharacters", "LiveDialogue", "OpenAiApi", "PickupConversation",
                       "LivePlayback", "PickupResultStore", "ArrivalSimulation", "ArrivalRoute",
                       "LiveProgress", "PickupContact", "PickupForm", "RememberedKey", "StayBook", "ArrivalRoutes", "Stay", "SavedStay", "GuestRomaji", "CallReports", "DebugKeyInput", "PickupReportDelivery")],
                   *[MOBILE / (name + ".kt") for name in (
                       "PickupCallFlow", "PickupCalls", "AttemptState", "LiveSocket", "LiveSession", "KeyPad", "KeyCall")],
                   *sorted(MOBILE.parent.glob("*.java"))]
        with tempfile.TemporaryDirectory() as output:
            sources += [debug_config(output), ROOT / "tests/mobile/PickupFormRequestTest.java", ROOT / "tests/mobile/CarrierHandoffTest.java", *form_stubs(output), *phone_stubs(output)]
            classpath = compile_mixed(javac, kotlinc, stdlib, output, sources, [*dependencies, platform])
            for test in ("LateCaptionTest", "FuzzRegressionTest", "PhoneKeysTest", "CarrierHandoffTest", "PickupFormRequestTest"):
                subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", classpath, f"dev.pixelprobe.mobile.{test}"], cwd=ROOT, check=True)
            fixture = os.environ.get("MUKAE_INTERRUPT_REPLAY")
            if fixture:
                subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", classpath,
                                "dev.pixelprobe.mobile.DialogueTimingReplay", fixture], cwd=ROOT, check=True)
