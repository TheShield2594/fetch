"""scripts/page-size-smoke.sh: a run whose tests never started must not pass."""

import os
import stat
import subprocess
import tempfile
import textwrap
import unittest

SCRIPT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "page-size-smoke.sh")
RESULTS = "app/build/outputs/androidTest-results/connected/debug"

# A fake ./gradlew that always succeeds and writes $RESULTS_XML, if any, as the test results.
FAKE_GRADLEW = textwrap.dedent(f"""\
    #!/bin/sh
    [ -n "$RESULTS_XML" ] || exit 0
    mkdir -p {RESULTS}
    printf '%s\\n' "$RESULTS_XML" > "{RESULTS}/TEST-test(AVD) - 15.xml"
    """)

# A fake adb: a 16 KB device on which the release app starts and stays up.
FAKE_ADB = textwrap.dedent("""\
    #!/bin/sh
    case "$*" in
      "shell getconf PAGE_SIZE") echo 16384 ;;
      "shell pidof"*) echo 42 ;;
      install*) touch installed ;;
    esac
    """)


def results(tests, failures=0, skipped=0, body=""):
    return (
        "<?xml version='1.0' encoding='UTF-8' ?>\n"
        f'<testsuites tests="{tests}" failures="{failures}" errors="0" skipped="{skipped}" time="0.000">\n'
        f'  <testsuite name="suite" tests="{tests}" failures="{failures}" errors="0" skipped="{skipped}">\n'
        f"{body}  </testsuite>\n</testsuites>"
    )


# What Gradle wrote when the emulator's system died as the tests were starting.
DEVICE_DIED = results(1, failures=1, body=(
    '    <testcase name="testRunFailed" classname="android-test" time="0.000">\n'
    "      <failure>Test run failed to complete. No test results. onError: commandError=true message=null</failure>\n"
    "    </testcase>\n"
))


def _executable(path, text):
    with open(path, "w") as f:
        f.write(text)
    os.chmod(path, os.stat(path).st_mode | stat.S_IEXEC)


class PageSizeSmokeTest(unittest.TestCase):
    def run_script(self, xml, stale=None):
        """(exit code, whether it went on to install the release APK, output)"""
        with tempfile.TemporaryDirectory() as work:
            bin_dir = os.path.join(work, "bin")
            os.mkdir(bin_dir)
            _executable(os.path.join(work, "gradlew"), FAKE_GRADLEW)
            _executable(os.path.join(bin_dir, "adb"), FAKE_ADB)
            _executable(os.path.join(bin_dir, "sleep"), "#!/bin/sh\n")
            if stale:
                os.makedirs(os.path.join(work, RESULTS))
                with open(os.path.join(work, RESULTS, "TEST-old.xml"), "w") as f:
                    f.write(stale)
            env = dict(os.environ, PATH=bin_dir + os.pathsep + os.environ["PATH"], RESULTS_XML=xml)
            done = subprocess.run(["bash", SCRIPT, "16384"], cwd=work, env=env, capture_output=True, text=True, timeout=60)
            return done.returncode, os.path.exists(os.path.join(work, "installed")), done.stdout + done.stderr

    def test_passing_tests_go_on_to_the_release_apk(self):
        code, installed, output = self.run_script(results(8, skipped=1))
        self.assertEqual((code, installed), (0, True), output)
        self.assertIn("Instrumented tests: 7 passed.", output)

    def test_an_emulator_that_died_before_the_first_test_fails(self):
        code, installed, output = self.run_script(DEVICE_DIED)
        self.assertEqual((code, installed), (1, False), output)
        self.assertIn("Test run failed to complete", output)

    def test_an_emulator_that_died_midway_fails(self):
        self.assertEqual(self.run_script(results(4, failures=1))[:2], (1, False))

    def test_no_results_fail(self):
        self.assertEqual(self.run_script("")[:2], (1, False))

    def test_results_of_an_earlier_run_do_not_count(self):
        self.assertEqual(self.run_script("", stale=results(8))[:2], (1, False))

    def test_only_skipped_tests_fail(self):
        self.assertEqual(self.run_script(results(8, skipped=8))[:2], (1, False))


if __name__ == "__main__":
    unittest.main()
