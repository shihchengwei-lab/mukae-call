import array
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


def debug_config(output):
    config = Path(output) / "BuildConfig.java"
    config.write_text("package dev.pixelprobe.mobile; final class BuildConfig { static final boolean DEBUG = true; }")
    return config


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

    def test_fixed_prompt_audio_assets(self):
        directory = ROOT / "app/src/main/assets/pickup-prompts"
        assets = {p.stem: p for p in directory.glob("*.pcm")}
        self.assertEqual(set(assets), {"place_and_time", "place", "time", "callback", "pickup_details", "thanks"})
        for name, path in assets.items():
            with self.subTest(name=name):
                raw = path.read_bytes()
                self.assertEqual(len(raw) % 2, 0)
                self.assertLessEqual(len(raw), 240000)
                frames = array.array("h", raw)
                self.assertGreater(max(map(abs, frames), default=0), 2000)

    def test_simulation_and_call_order(self):
        javac, java = java_tool("javac"), java_tool("java")
        if not javac or not java:
            self.skipTest("Java 17+ is required for the Android call flow test")
        app_sources = [MOBILE / (name + ".java") for name in
                       ("PickupCallFlow", "PickupConversation", "ArrivalSimulation", "ArrivalRoute", "KeypadAudio", "LivePlayback", "FixedPrompt")]
        sources = [ROOT / "tests/mobile/PickupCallTest.java", ROOT / "tests/mobile/PostPlaybackHarness.java", *app_sources,
                   *sorted(MOBILE.parent.glob("*.java"))]
        with tempfile.TemporaryDirectory() as output:
            sources.append(debug_config(output))
            subprocess.run([javac, "-encoding", "UTF-8", "-d", output, *map(str, sources)], check=True)
            subprocess.run([java, "-cp", output, "dev.pixelprobe.mobile.PickupCallTest"], check=True)

    def test_live_turn_assessment_and_persistence(self):
        javac, java = java_tool("javac"), java_tool("java")
        if not javac or not java:
            self.skipTest("Java 17+ is required")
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
        with tempfile.TemporaryDirectory() as pure:
            rules = [MOBILE / (name + ".java") for name in
                     ("PickupFacts", "PickupConversation", "JapaneseSpeech", "ReplyWindow", "FixedPrompt")]
            classpath = os.pathsep.join(map(str, [pure, dependencies[0]]))
            subprocess.run([javac, "-encoding", "UTF-8", "-cp", classpath, "-d", pure,
                            *map(str, [ROOT / "tests/mobile/PickupRulesTest.java", *rules])], check=True)
            subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", classpath,
                            "dev.pixelprobe.mobile.PickupRulesTest"], check=True)
        sources = [ROOT / "tests/mobile/PickupLiveTest.java", ROOT / "tests/mobile/PostPlaybackHarness.java",
                   *[MOBILE / (name + ".java") for name in (
                       "HotelReplyNotes", "LiveDialogue", "OpenAiLive", "OpenAiApi", "PickupConversation", "PickupFacts",
                       "LivePlayback", "FixedPrompt", "ReplyWindow", "PickupResultStore", "ArrivalSimulation", "ArrivalRoute", "PickupCallFlow",
                       "PickupCalls", "LiveProgress", "PickupContact", "PickupForm", "StayBook", "ArrivalRoutes", "Stay", "CallReports", "DebugKeyInput", "KeypadAudio", "JapaneseSpeech", "PickupReportDelivery")],
                   *sorted(MOBILE.parent.glob("*.java"))]
        with tempfile.TemporaryDirectory() as output:
            classpath = os.pathsep.join(map(str, [output, *dependencies, platform]))
            sources += [debug_config(output), ROOT / "tests/mobile/PickupFormRequestTest.java", ROOT / "tests/mobile/CarrierHandoffTest.java", *form_stubs(output), *phone_stubs(output)]
            subprocess.run([javac, "-encoding", "UTF-8", "-cp", classpath, "-d", output, *map(str, sources)], check=True)
            for test in ("CarrierHandoffTest", "PickupFormRequestTest", "PickupLiveTest"):
                subprocess.run([java, "-Dfile.encoding=UTF-8", "-cp", classpath, f"dev.pixelprobe.mobile.{test}"], cwd=ROOT, check=True)
