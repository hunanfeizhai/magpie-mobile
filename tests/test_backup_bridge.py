"""Run with Python 3, cryptography and a JDK: python tests/test_backup_bridge.py.

Set JAVA_HOME and ANDROID_JSON_JAR to use a local JDK and Android org.json jar.
Otherwise this uses the project's Windows JDK and Android JSON from Maven Central.
"""

import base64
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from urllib.request import urlretrieve

from cryptography.hazmat.primitives.ciphers.aead import AESGCM


ROOT = Path(__file__).resolve().parents[1]
PAYLOAD = ROOT / "app/src/main/java/app/magpie/mobile/BackupPayload.java"
JSON_JAR_URL = ("https://repo.maven.apache.org/maven2/com/vaadin/external/google/"
                "android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar")
PASSWORD = "synthetic-test-password"
HARNESS = """package app.magpie.mobile;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
public final class ImportFixture {
    public static void main(String[] args) throws Exception {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));
        char[] password = "synthetic-test-password".toCharArray();
        BackupPayload payload = BackupPayload.open(new File(args[0]), password);
        File output = new File(args[1]), phone = new File(args[2]);
        if (args.length == 3) payload.writeMobile(output, password, phone);
        else payload.writeMobile(output, password, phone, args[3]);
        System.out.println(payload.summary());
    }
}
"""
PLUGIN = {"spec": "@magpie-community/opencode-workbuddy-auth@1.0.0"}


def crypto(envelope):
    salt = base64.b64decode(envelope["salt"])
    nonce = base64.b64decode(envelope["nonce"])
    rounds = envelope["iterations"]
    key = hashlib.pbkdf2_hmac("sha256", PASSWORD.encode(), salt, rounds, dklen=32)
    aad = f"magpie-backup/{envelope['version']}/pbkdf2-sha256/{rounds}/{salt.hex()}"
    return AESGCM(key), nonce, aad.encode("ascii")


def seal(bundle, version=2):
    envelope = {"format": "magpie-backup", "version": version, "kdf": "pbkdf2-sha256",
                "iterations": 100000, "salt": base64.b64encode(os.urandom(16)).decode(),
                "nonce": base64.b64encode(os.urandom(12)).decode()}
    cipher, nonce, aad = crypto(envelope)
    envelope["data"] = base64.b64encode(cipher.encrypt(nonce, json.dumps(bundle).encode(), aad)).decode()
    return json.dumps(envelope)


def unseal(envelope):
    cipher, nonce, aad = crypto(envelope)
    return json.loads(cipher.decrypt(nonce, base64.b64decode(envelope["data"]), aad))


def binary(command):
    for directory in (os.getenv("JAVA17_HOME"), os.getenv("JAVA_HOME"), r"C:\android-toolchain\jdk17"):
        if directory and (program := shutil.which(command, path=str(Path(directory) / "bin"))):
            return program
    program = shutil.which(command)
    if not program:
        raise RuntimeError(f"Missing {command}; set JAVA_HOME to a JDK")
    return program


class BackupBridgeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temporary.cleanup)
        cls.directory = Path(temporary.name)
        jar = os.getenv("ANDROID_JSON_JAR")
        if not jar:
            jar = str(cls.directory / "android-json.jar")
            urlretrieve(JSON_JAR_URL, jar)
        harness = cls.directory / "ImportFixture.java"
        harness.write_text(HARNESS, encoding="utf-8")
        subprocess.run([binary("javac"), "-J-Duser.language=en", "-encoding", "UTF-8", "-cp", jar, "-d",
                        str(cls.directory), str(PAYLOAD), str(harness)], check=True)
        cls.command = [binary("java"), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join([str(cls.directory), jar]),
                       "app.magpie.mobile.ImportFixture"]

    def restore(self, bundle, host=None, phone=None, version=2, mobile_version=1):
        with tempfile.TemporaryDirectory() as folder:
            directory = Path(folder)
            incoming, outgoing, local = [directory / name for name in ("incoming.magpie-backup", "mobile.enc", "phone.json")]
            incoming.write_text(seal(bundle, version), encoding="utf-8")
            if phone is not None:
                local.write_text(json.dumps({"providers": phone}), encoding="utf-8")
            args = self.command + [str(incoming), str(outgoing), str(local)]
            if host is not None:
                args.append(host)
            result = subprocess.run(args, capture_output=True, text=True, encoding="utf-8")
            if result.returncode:
                raise RuntimeError(result.stderr.strip())
            envelope = json.loads(outgoing.read_text(encoding="utf-8"))
            self.assertEqual(envelope["version"], mobile_version)
            return unseal(envelope), result.stdout.strip()

    def test_default_preserves_local_endpoints(self):
        row = {"id": "desktop-bridge", "chat": "http://127.0.0.1:8132/v1", "models": ["alpha"]}
        data, summary = self.restore({"providers": [row], "plugins": []}, version=1)
        self.assertEqual(data["providers"], [row])
        self.assertIn("保留 1 个回环地址", summary)

    def test_all_provider_endpoints_and_credentials(self):
        # Keep raw URL components intact, including references to localhost in the path and query.
        hosts = {"chat": "127.0.0.1", "responses": "127.1.2.3", "anthropic": "[::1]",
                 "gemini": "[0:0:0:0:0:0:0:1]", "decide": "localhost", "mediaURL": "LOCALHOST",
                 "modelsURL": "127.255.255.254", "balanceURL": "localhost"}
        suffix = ":8443/host/localhost/%2F?v=127.0.0.1%3A1&target=%2f#result"
        row = {"id": "bridge", "models": ["alpha"], "key": "synthetic-key",
               "headers": {"X-Test": "http://localhost:9000/keep"}}
        for field, name in hosts.items():
            row[field] = "https://test%20user:demo@" + name + suffix
        other = {"id": "second-bridge", "chat": "http://localhost/v1"}
        remote = {"id": "public", "chat": "http://localhost.example.org/v1",
                  "responses": "http://127.0.0.1.example/v1", "gemini": "http://0.0.0.0/v1",
                  "modelsURL": "https://api.example.test/localhost", "balanceURL": "http://128.0.0.1/quota"}
        social = {"plugins": {"workbuddy#test": {"token": "synthetic-login", "callback": "http://localhost/session"}}}
        bundle = {"providers": [row, other, remote], "plugins": [PLUGIN], "signIns": social, "keys": True}
        data, summary = self.restore(bundle, host="2001:db8::25")
        expected = dict(row)
        for field in hosts:
            expected[field] = "https://test%20user:demo@[2001:db8::25]" + suffix
        self.assertEqual(data["providers"], [expected, {**other, "chat": "http://[2001:db8::25]/v1"}, remote])
        self.assertEqual(data["plugins"], bundle["plugins"])
        self.assertEqual(data["signIns"], bundle["signIns"])
        self.assertIn("改写 9 个回环地址", summary)

    def test_rewrite_before_merge_and_preserve_phone_config(self):
        imported = {"id": "custom-bridge", "chat": "http://localhost:8020/v1",
                    "models": ["desktop-model"], "key": "synthetic"}
        phone = {**imported, "chat": "http://bridge.example.test:8020/v1", "models": ["phone-model"],
                 "name": "Existing phone connection"}
        data, _ = self.restore({"providers": [imported], "keys": True}, host="bridge.example.test", phone=[phone])
        self.assertEqual(data["providers"], [{**phone, "models": ["phone-model", "desktop-model"]}])

    def test_mobile_gateway_and_plugin_are_outside_rewrite_scope(self):
        original = {"providers": [], "plugins": [PLUGIN], "settings": {"gateway": "http://127.0.0.1:3425"}}
        data, summary = self.restore(original, host="192.0.2.40")
        self.assertNotIn("settings", data)
        self.assertEqual(data["providers"], [])
        self.assertEqual(data["plugins"], [PLUGIN])
        self.assertIn("WorkBuddy", summary)

        with_login = {**original, "signIns": {"plugins": {"workbuddy-ai#example": {"access": "synthetic"}}}}
        data, summary = self.restore(with_login, host="192.0.2.40")
        self.assertEqual(data["signIns"], with_login["signIns"])
        self.assertNotIn("可迁移登录未随备份提供", summary)

    def test_invalid_hosts_are_rejected(self):
        bundle = {"providers": [{"id": "test", "chat": "http://localhost/v1"}]}
        for bad in ("https://bridge.example", "bridge.example:8080", "bridge.example/path", "user@bridge.example",
                    "bridge.example?group=1", "bridge.example#fragment"):
            with self.subTest(host=bad), self.assertRaisesRegex(RuntimeError, "IP 地址或主机名"):
                self.restore(bundle, host=bad)

    def test_moved_workbuddy_sign_in_keeps_version_three(self):
        moved = {"workbuddy": {"type": "oauth", "access": "synthetic-workbuddy-access",
                              "refresh": "synthetic-workbuddy-refresh", "expires": 5000}}
        sign_ins = {"moved": moved}
        bundle = {"providers": [], "plugins": [PLUGIN], "signIns": sign_ins}
        data, summary = self.restore(bundle, version=3, mobile_version=3)
        self.assertEqual(data["signIns"], sign_ins)
        self.assertEqual(data["plugins"], [PLUGIN])
        self.assertIn("1 个登录记录", summary)
        self.assertNotIn("可迁移登录未随备份提供", summary)


if __name__ == "__main__":
    unittest.main(verbosity=2)
