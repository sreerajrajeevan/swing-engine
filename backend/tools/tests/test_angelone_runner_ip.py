import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))

from angelone_readonly_probe import ProbeFailure
from angelone_runner_ip import write_public_ip


class AngelRunnerIpTests(unittest.TestCase):
    def test_exports_validated_public_ip_only(self):
        with tempfile.TemporaryDirectory() as temp:
            env_file = pathlib.Path(temp) / "github-env"
            env_file.write_text("EXISTING=value\n", encoding="utf-8")
            write_public_ip(env_file, ("10.0.0.2", "198.51.100.7", "02:00:00:00:00:01"))
            self.assertEqual(
                env_file.read_text(encoding="utf-8"),
                "EXISTING=value\nANGEL_CLIENT_PUBLIC_IP=198.51.100.7\n",
            )

    def test_rejects_invalid_or_injected_address(self):
        with tempfile.TemporaryDirectory() as temp:
            env_file = pathlib.Path(temp) / "github-env"
            for address in ("not-an-ip", "198.51.100.7\nSECRET=x"):
                with self.subTest(address=address), self.assertRaises(ProbeFailure):
                    write_public_ip(env_file, ("10.0.0.2", address, "02:00:00:00:00:01"))
            self.assertFalse(env_file.exists())


if __name__ == "__main__":
    unittest.main()
