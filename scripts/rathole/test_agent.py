import errno
import io
import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from urllib.error import URLError

import agent


class AgentResponseTest(unittest.TestCase):
    def test_only_success_can_provide_configuration(self):
        data = {"mode": "client", "state": "WAITING"}
        for envelope in ({"code": 10000}, {"success": True}):
            with self.subTest(envelope=envelope):
                self.assertEqual(agent.read_config(io.StringIO(json.dumps({**envelope, "data": data})), "client"), data)
        for envelope in ({"code": 40000, "success": True}, {"code": "10000"}, {"success": False}):
            with self.subTest(envelope=envelope), self.assertRaises(ValueError):
                agent.read_config(io.StringIO(json.dumps({**envelope, "data": data})), "client")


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


class AgentOfflineTest(unittest.TestCase):
    def test_pushed_configuration_survives_summer_shutdown_for_both_roles(self):
        for role in ("server", "client"):
            with self.subTest(role=role), TemporaryDirectory() as directory, patch(
                "agent.subprocess.Popen"
            ) as start, patch("agent.time.monotonic", return_value=0) as clock:
                start.return_value.poll.return_value = None
                config = Path(directory) / "rathole.toml"
                runtime = agent.PushRuntime("rathole", role, config)
                runtime.apply(1, {"state": "READY", "mode": role, "toml": "last configuration"})

                clock.return_value = 120
                runtime.tick()
                self.assertIs(runtime.process, start.return_value)
                self.assertEqual(config.read_text(encoding="utf-8"), "last configuration")
                start.return_value.terminate.assert_not_called()

                runtime.apply(2, {"state": "DISABLED", "mode": role})
                start.return_value.terminate.assert_called_once()
                self.assertFalse(config.exists())

    def test_polling_keeps_last_configuration_while_summer_is_unreachable(self):
        class EndPolling(Exception):
            pass

        with TemporaryDirectory() as directory, patch("agent.subprocess.Popen") as start, patch(
            "agent.build_opener"
        ) as opener, patch("agent.time.monotonic", return_value=0) as clock:
            start.return_value.poll.return_value = None
            config = Path(directory) / "rathole.toml"
            desired = {"state": "READY", "mode": "client", "toml": "last configuration"}
            opener.return_value.open.side_effect = [
                io.BytesIO(json.dumps({"code": 10000, "data": desired}).encode()),
                URLError(TimeoutError()),
            ]

            def sleep(_):
                if clock.return_value == 0:
                    clock.return_value = 120
                    return
                self.assertEqual(config.read_text(encoding="utf-8"), "last configuration")
                start.return_value.terminate.assert_not_called()
                raise EndPolling

            with patch("agent.time.sleep", side_effect=sleep), self.assertRaises(EndPolling):
                agent.run(SimpleNamespace(summer="https://summer.example.test", rathole="rathole"),
                          "test-token", "client", config)


if __name__ == "__main__":
    unittest.main()
