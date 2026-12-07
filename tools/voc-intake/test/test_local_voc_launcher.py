"""Launcher safeguards run before compilation, key loading or external calls."""
import pathlib, subprocess, sys, unittest
SCRIPT = pathlib.Path(__file__).resolve().parents[1] / 'local-voc.py'
class LauncherTest(unittest.TestCase):
    def denied(self, *args):
        result = subprocess.run([sys.executable, str(SCRIPT), *args], capture_output=True, text=True, timeout=5)
        self.assertEqual(result.returncode, 2)
        self.assertNotIn('Saved local data:', result.stdout)
    def test_key_is_required(self):
        self.denied('--mode', 'byok')
    def test_paid_start_requires_explicit_flag(self):
        self.denied('--mode', 'byok', '--model', 'fixture-model', '--key-file', '/nonexistent/dummy', '--start')
    def test_codex_rejects_api_credentials(self):
        self.denied('--mode', 'codex', '--key-file', '/nonexistent/dummy')
    def test_call_and_time_limits(self):
        self.denied('--mode', 'byok', '--calls', '9')
        self.denied('--mode', 'codex', '--minutes', '21')
    def test_presentation_budget_is_fixed(self):
        self.denied('--mode', 'codex', '--calls', '1')
if __name__ == '__main__':
    unittest.main()
