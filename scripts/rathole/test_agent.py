import errno
import io
import hashlib
import unittest
from unittest.mock import patch
from urllib.error import URLError

import agent


class AgentLogTest(unittest.TestCase):
    def test_repeated_failure_is_summarized_and_recovery_logged(self):
        log = agent.RetryLog("拉取 Summer 配置")
        with self.assertLogs("rathole-agent", level="INFO") as records, patch(
            "agent.time.monotonic", side_effect=(1, 2, 31)
        ):
            log.failed("连接被拒绝")
            log.failed("连接被拒绝")
            log.failed("连接被拒绝")
            log.recovered()
        self.assertEqual(len(records.output), 3)
        self.assertIn("连续失败 3 次，省略重复 1 条", records.output[1])
        self.assertIn("恢复（此前连续失败 3 次）", records.output[2])

    def test_network_diagnostics_do_not_echo_exception_contents(self):
        reason = agent.network_cause(URLError(ConnectionRefusedError(errno.ECONNREFUSED, "token")))
        self.assertIn("连接被拒绝", reason)
        self.assertNotIn("token", reason)

    def test_malformed_configuration_response_does_not_crash_the_poll_loop(self):
        with self.assertRaises(ValueError):
            agent.read_config(io.BytesIO(b'[]'), "server")


class AgentManagementPasswordTest(unittest.TestCase):
    def test_password_is_accepted_for_both_roles_and_removed_before_starting_rathole(self):
        password = " 管理密码 with spaces "
        for role in ("server", "client"):
            with self.subTest(role=role), patch.dict("agent.os.environ", {"RATHOLE_MANAGEMENT_PASSWORD": password}), patch(
                "agent.sys.argv", ["agent.py", "--manage-listen", "0.0.0.0:8234", "--mode", role]
            ), patch("agent.signal.signal"), patch("agent.serve_management") as start:
                agent.main()
                self.assertNotIn("RATHOLE_MANAGEMENT_PASSWORD", agent.os.environ)
                material = ("summer-rathole-management-password:" + role + ":" + password).encode("utf-8")
                self.assertEqual(start.call_args.args[1:3], (role[0] + "_" + hashlib.sha256(material).hexdigest(), role))

    def test_password_without_role_or_with_token_file_is_rejected(self):
        for extra in ([], ["--mode", "client", "--token-file", "unused"]):
            with self.subTest(extra=extra), patch.dict("agent.os.environ", {"RATHOLE_MANAGEMENT_PASSWORD": "test-password-123"}), patch(
                "agent.sys.argv", ["agent.py", "--manage-listen", "0.0.0.0:8234", *extra]
            ), patch("agent.sys.stderr", new_callable=io.StringIO), self.assertRaises(SystemExit) as error:
                agent.main()
            self.assertEqual(error.exception.code, 2)


if __name__ == "__main__":
    unittest.main()
