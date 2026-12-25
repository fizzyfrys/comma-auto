"""Run with: python3 tools/comma/test_commaauto_stream.py (any computer, no comma needed)."""
import http.client
import json
import os
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("commaauto_stream.py")

WEBRTCD = """
import os, time
from dataclasses import dataclass, field
from openpilot.cereal import messaging
@dataclass
class StreamRequestBody:
  cameras: list
  bridge_services_in: list = field(default_factory=list)
  bridge_services_out: list = field(default_factory=list)
def webrtcd_thread(host, port):
  from http.server import BaseHTTPRequestHandler, HTTPServer
  open(os.environ["COMMAAUTO_RUN"] + "/served", "a").write(f"{host}\\n")
  class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
      body = self.rfile.read(int(self.headers["Content-Length"]))
      self.send_response(200); self.end_headers(); self.wfile.write(b"answer to " + body)
  HTTPServer((host, port), Handler).serve_forever()
"""
MESSAGING = """
class SubMaster: pass
def sub_sock(name): return name
def pub_sock(name): return name
def log_from_bytes(data): raise ValueError
"""
VIDEO = """
class LiveStreamVideoStreamTrack:
  camera_to_sock_mapping = {"driver": "d", "wideRoad": "w", "road": "r"}
"""


# Stands in for the library and for NetworkManager, with its state in a file. Nothing touches real Wi-Fi.
JEEPNEY = """
import json, os, time, types
FILE = os.environ["COMMAAUTO_RUN"] + "/nm.json"
def load(): return json.load(open(FILE)) if os.path.exists(FILE) else {"active": {}, "made": 0, "profiles": []}
class MessageType: error, method_return = "error", "return"
class DBusAddress:
  def __init__(self, path, bus_name=None, interface=None): self.path, self.interface = path, interface
def new_method_call(address, method, signature=None, body=()): return address, method, body
class Bus:
  def send_and_get_reply(self, message, timeout=None):
    (address, method, body), nm = message, load()
    kind, answer = "return", ()
    if nm.get("hang"): time.sleep(60)
    if method == "Get":
      name = body[1]
      if name == "ActiveConnections": answer = (("ao", list(nm["active"])),)
      elif address.path not in nm["active"]: kind = "error"
      else: answer = (("x", nm["active"][address.path][name]),)
    elif method == "GetDeviceByIpIface": answer = ("/device/wlan0",)
    elif method == "AddAndActivateConnection2":
      nm["made"] += 1
      path = f"/active/{nm['made']}"
      profile, _, _, options = body
      nm["profiles"].append([profile["connection"], str(profile["802-11-wireless"]["ssid"][1]), profile["802-11-wireless-security"]["psk"][1], options])
      nm["active"][path] = {"Id": profile["connection"]["id"][1], "State": 2}
      # openpilot saves every connection that comes up, so it outlives being turned off
      nm.setdefault("saved", {})[f"/settings/{nm['made']}"] = [profile["connection"]["id"][1], "ap", list(profile["802-11-wireless"]["ssid"][1])]
      answer = (f"/settings/{nm['made']}", path, {})
      if nm.pop("late", False): kind = "error"
    elif method == "DeactivateConnection": nm["active"].pop(body[0], None)
    elif method == "ListConnections": answer = (list(nm.get("saved", {})),)
    elif method == "GetSettings":
      name, mode, ssid = nm["saved"][address.path]
      answer = ({"connection": {"id": ("s", name)}, "802-11-wireless": {"mode": ("s", mode), "ssid": ("ay", bytes(ssid))}},)
    elif method == "Delete": del nm["saved"][address.path]
    else: kind = "error"
    with open(FILE + ".tmp", "w") as f: json.dump(nm, f)
    os.replace(FILE + ".tmp", FILE)
    return types.SimpleNamespace(header=types.SimpleNamespace(message_type=kind), body=answer)
"""


class StreamTest(unittest.TestCase):
  def setUp(self):
    self.tmp = tempfile.TemporaryDirectory()
    self.addCleanup(self.tmp.cleanup)
    base = Path(self.tmp.name)
    self.root, self.params, self.run = base / "op", base / "params", base / "run"
    device = self.root / "openpilot/system/webrtc/device"
    device.mkdir(parents=True)
    self.params.mkdir()
    self.run.mkdir()
    (device.parent / "webrtcd.py").write_text(WEBRTCD)
    (device / "video.py").write_text(VIDEO)
    cereal = self.root / "openpilot/cereal"
    cereal.mkdir()
    (cereal / "messaging.py").write_text(MESSAGING)
    msgq = self.root / "msgq_repo/msgq/msgq.h"
    msgq.parent.mkdir(parents=True)
    msgq.write_text("#define NUM_READERS 15\n")
    encoder = self.root / "openpilot/system/loggerd/encoderd"
    encoder.parent.mkdir(parents=True)
    encoder.write_text(f"#!/bin/sh\necho x >> {self.run}/encoded\nexec sleep 60\n")
    encoder.chmod(0o755)
    with socket.socket() as s:
      s.bind(("127.0.0.1", 0))
      self.port = s.getsockname()[1]
    self.env = {**os.environ, "COMMAAUTO_ROOT": str(self.root), "COMMAAUTO_PARAMS": str(self.params),
                "COMMAAUTO_KEY": str(base / "key"), "COMMAAUTO_PORT": str(self.port),
                "COMMAAUTO_INSTALLED": str(base / "commaauto_stream.py"), "COMMAAUTO_CONTINUE": str(base / "continue.sh"),
                "COMMAAUTO_BOOT_DELAY": "0", "COMMAAUTO_MAX_MEMORY": "101",
                "COMMAAUTO_RUN": str(self.run), "PYTHONDONTWRITEBYTECODE": "1"}
    library = base / "library/jeepney"
    (library / "io").mkdir(parents=True)
    (library / "__init__.py").write_text(JEEPNEY)
    (library / "io/__init__.py").touch()
    (library / "io/blocking.py").write_text("from jeepney import Bus\ndef open_dbus_connection(bus): return Bus()\n")
    self.library = library
    self.env |= {"PYTHONPATH": str(base / "library"), "COMMAAUTO_NETWORK_DELAY": "0", "COMMAAUTO_NETWORK_OFF_AFTER": "1",
                 "COMMAAUTO_NETWORK_RETRY": "1", "PATH": f"{base}:{os.environ['PATH']}"}
    (base / "sudo").write_text(f"#!/bin/sh\necho sudo $* >> {self.run}/sudo\n")
    (base / "sudo").chmod(0o755)
    self.addCleanup(self.command, "stop")

  def wifi(self, **changes):
    path = self.run / "nm.json"
    state = json.loads(path.read_text()) if path.exists() else {"active": {}, "made": 0, "profiles": []}
    if changes:
      path.write_text(json.dumps(state | changes))
    return state

  def broadcasting(self):
    return "CommaAuto" in [c["Id"] for c in self.wifi()["active"].values()]

  def command(self, *name):
    return subprocess.run([sys.executable, str(SCRIPT), *name], env=self.env, capture_output=True, text=True, timeout=60)

  def onroad(self, on):
    (self.params / "IsOffroad").write_text("0" if on else "1")

  def lines(self, name):
    path = self.run / name
    return path.read_text().splitlines() if path.exists() else []

  def wait(self, condition, seconds=15):
    end = time.monotonic() + seconds
    while not condition() and time.monotonic() < end:
      time.sleep(0.1)
    self.assertTrue(condition())

  def snapshot(self):
    return {p: p.read_bytes() for p in self.root.rglob("*") if p.is_file()}

  def test_streams_only_while_the_car_is_on_and_edits_nothing(self):
    before = self.snapshot()
    self.onroad(False)
    self.assertEqual(self.command("start").returncode, 0)
    time.sleep(2)
    self.assertEqual(self.lines("served"), [])

    self.onroad(True)
    self.wait(lambda: self.lines("served") == ["127.0.0.1"] and len(self.lines("encoded")) == 1)
    self.onroad(False)
    time.sleep(2)
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) == 2)

    self.assertIn("Stopped", self.command("stop").stdout)
    self.assertIn("Not streaming", self.command("status").stdout)
    self.assertEqual(before, self.snapshot())

  def request(self, body, header=None, method="POST", path="/stream"):
    connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
    connection.request(method, path, body, {"X-CommaAuto-Auth": header} if header else {})
    response = connection.getresponse()
    return response.status, response.read(), response.getheader("X-CommaAuto-Auth")

  def test_only_a_paired_phone_gets_an_answer(self):
    sys.path.insert(0, str(SCRIPT.parent))
    import commaauto_stream as c
    self.onroad(False)
    shown = self.command("start").stdout
    key = (Path(self.tmp.name) / "key").read_text()
    self.assertIn("-".join(key[i:i + 4] for i in range(0, 16, 4)), shown)
    self.assertEqual((Path(self.tmp.name) / "key").stat().st_mode & 0o777, 0o600)
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) == 1)
    time.sleep(0.5)

    session = self.request(b"offer")[2].removeprefix("required:")

    def header(nonce, body, signing_key=key, session=session):
      return f"{nonce}:{c.sign(signing_key, 'request', session, nonce, 'POST', '/stream', body)}"

    self.assertEqual(self.request(b"offer")[0], 401)
    self.assertEqual(self.request(b"offer", header("d" * 32, b"offer", session="earlier drive"))[0], 401)
    self.assertEqual(self.request(b"offer", header("a" * 32, b"offer", "WRONGKEYWRONGKEY"))[0], 401)
    self.assertEqual(self.request(b"changed", header("b" * 32, b"offer"))[0], 401)
    self.assertEqual(self.request(b"{}", None, path="/notify")[0], 404)

    status, body, signature = self.request(b"offer", header("c" * 32, b"offer"))
    self.assertEqual((status, body), (200, b"answer to offer"))
    self.assertEqual(signature, c.sign(key, "response", "c" * 32, "200", body))
    self.assertEqual(self.request(b"offer", header("c" * 32, b"offer"))[0], 401)  # replayed

    self.command("newkey")
    self.assertNotEqual(key, (Path(self.tmp.name) / "key").read_text())

  def test_strangers_cannot_exhaust_the_comma(self):
    sys.path.insert(0, str(SCRIPT.parent))
    import commaauto_stream as c
    old = c.PORT, c.REQUEST_DEADLINE
    c.PORT, c.REQUEST_DEADLINE = self.port, 1
    server = c.start_gate("K" * 16)
    try:
      sockets = [socket.create_connection(("127.0.0.1", self.port), timeout=5) for _ in range(40)]
      for s in sockets:
        try:
          s.sendall(b"POST /stream HTTP/1.1\r\nContent-Length: 60000\r\nX-CommaAuto-Auth: " + b"a" * 32 + b":x\r\n\r\n")
        except OSError:
          pass  # turned away
      time.sleep(0.3)
      self.assertLessEqual(sum(t.name.startswith("Thread-") and "process_request" in t.name for t in threading.enumerate()), 8)
      time.sleep(1.5)  # slow ones are cut off, so an honest phone gets through again
      self.assertEqual(self.request(b"offer")[0], 401)
      self.assertEqual(self.request(b"", "x:y", path="/stream")[0], 401)
      for s in sockets:
        s.close()
    finally:
      server.shutdown()
      server.server_close()
      c.PORT, c.REQUEST_DEADLINE = old

  def children(self):
    found = []
    for entry in Path("/proc").glob("[0-9]*/environ"):
      try:
        if f"COMMAAUTO_RUN={self.run}".encode() in entry.read_bytes():
          found.append(int(entry.parent.name))
      except OSError:
        pass
    return found

  def test_nothing_survives_a_killed_supervisor(self):
    self.onroad(False)
    self.command("start")
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) == 1)
    self.assertGreaterEqual(len(self.children()), 3)
    os.kill(int((self.run / "commaauto_stream.pid").read_text()), signal.SIGKILL)
    self.wait(lambda: self.children() == [])

  def test_autostart(self):
    base = Path(self.tmp.name)
    original = "#!/usr/bin/env bash\n\ncd /data/openpilot\nexec ./launch_openpilot.sh\n"
    startup = base / "continue.sh"
    startup.write_text(original)
    startup.chmod(0o755)
    self.onroad(False)
    self.assertIn("Run start first", self.command("autostart", "on").stdout)
    self.assertEqual(startup.read_text(), original)
    self.command("start")
    self.command("stop")
    self.assertEqual(self.command("autostart", "on").returncode, 0)
    self.command("autostart", "on")
    lines = startup.read_text().splitlines()
    self.assertEqual(len(lines), 5)
    self.assertEqual(lines[-1], "exec ./launch_openpilot.sh")
    self.assertEqual(startup.stat().st_mode & 0o777, 0o755)

    # what the comma does at boot, with openpilot replaced by an echo
    booted = startup.read_text().replace("cd /data/openpilot", "").replace("exec ./launch_openpilot.sh", "exec echo openpilot")
    boot = subprocess.run(["bash", "-c", booted], env=self.env, capture_output=True, text=True, timeout=10)
    self.assertEqual(boot.stdout, "openpilot\n")
    self.wait(lambda: "Streaming is ready" in self.command("status").stdout)
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) == 1)
    self.onroad(False)
    self.command("stop")

    # after an unexpected restart in the middle of a drive it must stay off
    (base / "key.streaming").touch()
    subprocess.run(["bash", "-c", booted], env=self.env, capture_output=True, timeout=10)
    time.sleep(1)
    self.assertIn("paused", self.command("status").stdout)

    startup.write_text(startup.read_text() + "# added by someone else\n")
    self.assertEqual(self.command("autostart", "off").returncode, 0)
    self.assertEqual(startup.read_text(), original + "# added by someone else\n")
    self.assertNotIn("Autostart", self.command("status").stdout)
    startup.write_text(original + "echo custom\n")
    self.assertEqual(self.command("autostart", "on").returncode, 1)
    self.assertEqual(startup.read_text(), original + "echo custom\n")

  def test_messages_are_read_without_touching_the_queue(self):
    sys.path.insert(0, str(SCRIPT.parent))
    import commaauto_stream as c
    slots, size = 15, 4096
    path = Path(self.tmp.name) / "msgq_carState"
    path.write_bytes(bytes((3 + 3 * slots) * 8 + size))
    header, cycle, offset = (3 + 3 * slots) * 8, 0, 0
    c.SHM, old = self.tmp.name, c.SHM
    self.addCleanup(setattr, c, "SHM", old)
    queue = c.PassiveQueue("carState", slots)

    with open(path, "r+b") as f:
      def put(at, data):
        f.seek(at)
        f.write(data)
        f.flush()

      def send(data):  # same steps as msgq_msg_send()
        nonlocal cycle, offset
        if size - offset - ((len(data) + 15) & ~7) - 8 <= 0:
          put(header + offset, struct.pack("<q", -1))
          cycle, offset = cycle + 1, 0
          put(8, struct.pack("<Q", cycle << 32))
        put(header + offset, struct.pack("<q", len(data)) + data)
        offset = (offset + 8 + len(data) + 7) & ~7
        put(8, struct.pack("<Q", cycle << 32 | offset))

      self.assertIsNone(queue.latest())
      for i in range(500):
        for n in range(i % 4 + 1):
          send(f"{i}-{n}".encode() * (i % 60 + 1))
        self.assertEqual(queue.latest(), f"{i}-{i % 4}".encode() * (i % 60 + 1))
        self.assertIsNone(queue.latest())
      for i in range(200):
        send(b"x" * 300)
      self.assertIsNone(queue.latest())  # fell too far behind: skip, never guess
      send(b"fresh")
      self.assertEqual(queue.latest(), b"fresh")
    with self.assertRaises(TypeError):
      queue.view[0] = 1  # the mapping is read-only

  def test_low_memory_keeps_streaming_off_for_the_drive(self):
    self.env["COMMAAUTO_MAX_MEMORY"] = "0"
    self.onroad(False)
    self.command("start")
    self.onroad(True)
    self.wait(lambda: "memory is getting low" in (self.run / "commaauto_stream.log").read_text())
    time.sleep(1.5)
    self.assertEqual(self.lines("encoded"), [])
    self.assertEqual((self.run / "commaauto_stream.log").read_text().count("memory"), 1)

  def test_starting_the_car_during_the_check_changes_nothing(self):
    self.onroad(False)
    self.command("start")
    self.command("stop")
    startup = Path(self.tmp.name) / "continue.sh"
    startup.write_text("#!/usr/bin/env bash\ncd /data/openpilot\nexec ./launch_openpilot.sh\n")
    before = startup.read_text()
    webrtcd = self.root / "openpilot/system/webrtc/webrtcd.py"
    webrtcd.write_text(WEBRTCD + f"open({str(self.params / 'IsOffroad')!r}, 'w').write('0')\n")
    for command in (("autostart", "on"), ("start",)):
      self.onroad(False)
      self.assertEqual(self.command(*command).returncode, 1)
    self.assertEqual(startup.read_text(), before)
    self.assertIn("Not streaming", self.command("status").stdout)

  def test_refuses_to_start_when_the_car_state_is_unknown(self):
    self.assertEqual(self.command("start").returncode, 1)
    self.assertEqual(self.command("autostart", "on").returncode, 1)

  def test_driver_camera_and_microphone_only_open_with_a_command_here(self):
    sys.path.insert(0, str(SCRIPT.parent))
    import commaauto_stream as c
    code = (
      f"import sys; sys.path.insert(0, {str(SCRIPT.parent)!r}); import commaauto_stream as c; w = c.load_webrtcd(c.read_permissions())\n"
      "try: cameras = w.StreamRequestBody(cameras=['driver']).cameras\n"
      "except ValueError: cameras = []\n"
      "body = w.StreamRequestBody(cameras=['road'], bridge_services_out=['rawAudioData'])\n"
      "print(cameras, body.bridge_services_out, list(w.messaging.SubMaster(['rawAudioData']).queues))\n"
    )

    def reachable():
      return subprocess.run([sys.executable, "-c", code], env=self.env, capture_output=True, text=True, timeout=60).stdout.strip()

    def told():
      key, nonce = (Path(self.tmp.name) / "key").read_text(), os.urandom(16).hex()
      session = self.request(b"")[2].removeprefix("required:")
      header = f"{nonce}:{c.sign(key, 'request', session, nonce, 'GET', '/commaauto', b'')}"
      return self.request(None, header, method="GET", path="/commaauto")[1].decode()

    self.onroad(False)
    self.assertEqual(reachable(), "[] [] []")
    self.assertIn("Driver camera: off", self.command("start").stdout)
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) == 1)
    self.assertEqual(told(), '{"driverCamera": false, "microphone": false}')
    self.assertEqual(self.command("driver-camera", "on").returncode, 1)  # parked only
    self.onroad(False)
    self.assertIn("Driver camera: ON", self.command("driver-camera", "on").stdout)
    self.assertEqual(reachable(), "['driver'] [] []")
    self.command("microphone", "on")
    self.assertEqual(reachable(), "['driver'] ['rawAudioData'] ['rawAudioData']")
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) == 2)
    self.assertEqual(told(), '{"driverCamera": true, "microphone": true}')

    # switching off works while driving, and drops whoever is connected without touching the encoder
    encoders = len(self.lines("encoded"))
    self.command("driver-camera", "off")
    self.wait(lambda: len(self.lines("served")) == 3)
    self.assertEqual(len(self.lines("encoded")), encoders)
    self.assertEqual(told(), '{"driverCamera": false, "microphone": true}')
    self.command("microphone", "off")
    self.assertEqual(reachable(), "[] [] []")
    self.assertFalse((Path(self.tmp.name) / "key.allowed").exists())

    # a full disk must not keep a permission on
    self.onroad(False)
    self.command("driver-camera", "on")
    self.command("microphone", "on")
    full = subprocess.run(
      [sys.executable, "-c", "import resource, runpy, signal, sys; signal.signal(signal.SIGXFSZ, signal.SIG_IGN); "
       f"resource.setrlimit(resource.RLIMIT_FSIZE, (0, 0)); sys.argv = [{str(SCRIPT)!r}, 'microphone', 'off']; "
       f"runpy.run_path({str(SCRIPT)!r}, run_name='__main__')"], env=self.env, capture_output=True, text=True, timeout=60)
    self.assertIn("both were turned off", full.stdout, full.stderr)
    self.assertEqual(reachable(), "[] [] []")

  def test_private_network(self):
    self.onroad(True)
    self.assertEqual(self.command("network", "on").returncode, 1)
    self.onroad(False)
    self.command("start")
    self.command("stop")
    shown = self.command("network", "on").stdout
    self.wait(self.broadcasting)
    name, password = (Path(self.tmp.name) / "key.network").read_text().split("\n")
    self.assertIn(f"Network password: {password}", shown)
    self.assertEqual((Path(self.tmp.name) / "key.network").stat().st_mode & 0o777, 0o600)
    connection, ssid, psk, options = self.wifi()["profiles"][0]
    self.assertEqual((ssid, psk), (str(name.encode()), password))
    self.assertEqual(options, {"persist": ["s", "volatile"]})  # NetworkManager must never save it
    self.assertEqual(connection["autoconnect"], ["b", False])
    status = self.command("status").stdout
    self.assertIn(f"Network: on\nNetwork name: {name}\nAutomatic network: off", status)
    self.assertNotIn(password, status + (self.run / "commaauto_stream.log").read_text())
    self.command("network", "off")
    self.wait(lambda: not self.broadcasting())
    self.command("network", "on")  # the same name and password, so the phone does not need pairing again
    self.wait(self.broadcasting)
    self.assertEqual(self.wifi()["profiles"][1][1:3], [ssid, psk])

  def test_nothing_is_left_in_the_wifi_settings(self):
    others = {"/settings/a": ["Hotspot", "ap", list(b"weedle-1234")], "/settings/b": ["CommaAuto", "infrastructure", list(b"CommaAuto-HOME")],
              "/settings/c": ["Home", "infrastructure", list(b"Home")], "/settings/d": ["CommaAuto", "ap", list(b"Something")]}
    self.wifi(saved=others | {"/settings/old": ["CommaAuto", "ap", list(b"CommaAuto-OLDX")]})  # from a power cut
    self.onroad(False)
    self.command("start")
    self.command("network", "auto", "on")
    for _ in range(2):
      self.onroad(True)
      self.wait(self.broadcasting)
      self.assertNotIn("/settings/old", self.wifi()["saved"])
      self.onroad(False)
      self.wait(lambda: self.wifi()["saved"] == others)
    self.assertFalse(self.broadcasting())
    self.wifi(saved=others | {"/settings/old": ["CommaAuto", "ap", list(b"CommaAuto-OLDX")]})
    self.command("network", "off")  # also tidies up when it is off already
    self.assertEqual(self.wifi()["saved"], others)

  def test_a_late_answer_does_not_leave_the_network_on(self):
    self.wifi(late=True)
    self.onroad(False)
    self.command("start")
    self.command("network", "auto", "on")
    self.onroad(True)
    self.wait(self.broadcasting)
    self.wait(lambda: self.lines("sudo") == ["sudo -n sysctl net.ipv4.ip_forward=0"])  # and its internet is not shared
    self.onroad(False)
    self.wait(lambda: not self.broadcasting())

  def test_private_network_needs_a_key_first(self):
    self.onroad(False)
    for command in (("on",), ("auto", "on"), ("show",)):
      result = self.command("network", *command)
      self.assertEqual((result.returncode, "Run start first" in result.stdout), (1, True))
    self.assertEqual(self.wifi()["made"], 0)

  def test_private_network_leaves_the_built_in_hotspot_alone(self):
    self.wifi(active={"/active/9": {"Id": "Hotspot", "State": 2}})
    self.onroad(False)
    self.command("start")
    self.command("network", "auto", "on")
    self.onroad(True)
    log = self.run / "commaauto_stream.log"
    self.wait(lambda: "was left alone" in log.read_text())
    self.wait(lambda: len(self.lines("served")) == 1)
    self.assertEqual(list(self.wifi()["active"]), ["/active/9"])
    self.assertEqual(self.wifi()["profiles"], [])

  def test_automatic_private_network(self):
    self.onroad(False)
    self.command("start")
    self.assertIn("Automatic network: on", self.command("network", "auto", "on").stdout)
    time.sleep(1.5)
    self.assertFalse(self.broadcasting())
    self.onroad(True)
    self.wait(self.broadcasting)
    self.onroad(False)
    self.wait(lambda: not self.broadcasting())

    self.command("network", "on")  # one that the owner turned on stays on after a drive
    self.wait(self.broadcasting)
    self.onroad(True)
    time.sleep(2)
    self.onroad(False)
    time.sleep(3)
    self.assertTrue(self.broadcasting())
    self.command("network", "off")
    self.wait(lambda: not self.broadcasting())
    self.command("network", "auto", "off")
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) == 3)
    time.sleep(1)
    self.assertFalse(self.broadcasting())

  def test_network_trouble_never_affects_the_stream(self):
    self.onroad(False)
    self.command("start")
    self.command("network", "auto", "on")
    self.wifi(hang=True)
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) == 1)
    self.onroad(False)
    self.wait(lambda: len(self.children()) <= 2)  # it still notices that the car is off
    self.assertIn("Stopped", self.command("stop").stdout)

  def test_versions_without_the_library_say_so(self):
    for path in self.library.rglob("*.py"):
      path.write_text("raise ImportError\n")
    self.onroad(False)
    self.assertIn("Network: unavailable", self.command("status").stdout)
    self.assertIn("not supported", self.command("network", "on").stdout)
    self.assertEqual(self.command("network", "auto", "on").returncode, 1)

  def test_refuses_to_start_while_the_car_is_on(self):
    self.onroad(True)
    self.assertEqual(self.command("start").returncode, 1)
    self.assertIn("Not streaming", self.command("status").stdout)

  def test_children_only_use_spare_cpu_time(self):
    sys.path.insert(0, str(SCRIPT.parent))
    import commaauto_stream as c
    child = subprocess.Popen(["sleep", "30"])
    self.addCleanup(child.wait)
    self.addCleanup(child.kill)
    os.sched_setscheduler(child.pid, os.SCHED_BATCH, os.sched_param(0))  # real-time needs root; any other policy will do
    c.yield_to_openpilot(child.pid)
    self.assertEqual(os.sched_getscheduler(child.pid), os.SCHED_OTHER)
    self.assertEqual(os.getpriority(os.PRIO_PROCESS, child.pid), 19)
    self.assertLessEqual(os.sched_getaffinity(child.pid), {0, 1, 2})

  def test_unknown_version_is_left_alone(self):
    self.onroad(False)
    (self.root / "openpilot/system/webrtc/webrtcd.py").write_text("changed = True\n")
    result = self.command("start")
    self.assertEqual(result.returncode, 1)
    self.assertIn("not supported", result.stdout)
    self.assertIn("Not streaming", self.command("status").stdout)

  def test_limits(self):
    code = (
      f"import sys; sys.path.insert(0, {str(SCRIPT.parent)!r}); import commaauto_stream as c; w = c.load_webrtcd()\n"
      "b = w.StreamRequestBody(cameras=['road'], bridge_services_in=['sendcan'], bridge_services_out=['carState', 'rawAudioData'])\n"
      "assert (b.bridge_services_in, b.bridge_services_out) == ([], ['carState'])\n"
      "import openpilot.system.webrtc.device.video as v\n"
      "assert set(v.LiveStreamVideoStreamTrack.camera_to_sock_mapping) == {'road', 'wideRoad'}\n"
      "for call in (lambda: w.messaging.sub_sock('carState'), lambda: w.messaging.pub_sock('sendcan')):\n"
      "  try: call(); raise SystemExit('allowed')\n"
      "  except RuntimeError: pass\n"
      "assert w.messaging.sub_sock('livestreamRoadEncodeData')\n"
      "try: w.StreamRequestBody(cameras=['driver'])\n"
      "except ValueError: print('refused')\n"
    )
    result = subprocess.run([sys.executable, "-c", code], env=self.env, capture_output=True, text=True, timeout=60)
    self.assertEqual(result.stdout.strip(), "refused", result.stderr)


  def script(self):
    sys.path.insert(0, str(SCRIPT.parent))
    import commaauto_stream as c
    return c

  def test_stats_without_video_are_sent_less_often(self):
    c = self.script()
    body = lambda cameras, services: type("Body", (), {"cameras": cameras, "bridge_services_in": [], "bridge_services_out": services})()
    master = c.passive_sub_master(None, 15, c.SERVICES | {c.MICROPHONE})
    # newer versions copy the list before they use it
    interval = lambda cameras, services: master(list(c.restrict(body(cameras, services), {"microphone"}).bridge_services_out)).interval
    self.assertEqual(interval(["road"], ["carState"]), 0.045)
    self.assertEqual(interval([], ["carState", "modelV2"]), 0.195)
    self.assertEqual(interval([], ["carState", c.MICROPHONE]), 0.045)
    self.assertEqual(json.dumps({"type": c.restrict(body([], ["carState"])).bridge_services_out[0]}), '{"type": "carState"}')

  def test_the_stream_goes_back_the_way_the_phone_came(self):
    c = self.script()
    (self.root / "openpilot/system/webrtc/webrtcd.py").write_text(WEBRTCD + "def _default_route_ip(): return 'the SIM'\n")
    code = (f"import sys; sys.path.insert(0, {str(SCRIPT.parent)!r}); import commaauto_stream as c; w = c.load_webrtcd()\n"
            "print(w._default_route_ip()); c.GateHandler.reached_at = '192.168.43.1'; print(w._default_route_ip())")
    result = subprocess.run([sys.executable, "-c", code], env=self.env, capture_output=True, text=True, timeout=60)
    self.assertEqual(result.stdout, "the SIM\n192.168.43.1\n", result.stderr)
    self.assertIsNone(c.GateHandler.reached_at)

  def plug_in(self, name, driver, number):
    base = Path(self.tmp.name) / "interfaces" / name
    (base / "device").mkdir(parents=True)
    (base / "device/driver").symlink_to(f"/drivers/{driver}")
    (base / "ifindex").write_text(str(number))
    return base

  def test_cable_is_off_until_allowed_and_leaves_adapters_alone(self):
    interfaces = Path(self.tmp.name) / "interfaces"
    interfaces.mkdir()
    self.env |= {"COMMAAUTO_INTERFACES": str(interfaces), "COMMAAUTO_CABLE_RETRY": "0.1"}
    asked = lambda: [line.rsplit(" ", 1)[1] for line in self.lines("sudo") if "cable-helper" in line]
    self.onroad(True)
    self.assertEqual(self.command("cable", "on").returncode, 1)
    self.onroad(False)
    self.assertIn("Run start first", self.command("cable", "on").stdout)
    self.command("start")
    self.plug_in("eth0", "r8152", 4)
    phone = self.plug_in("usb0", "rndis_host", 5)
    time.sleep(2.5)
    self.assertEqual(asked(), [])
    self.assertIn("USB cable: off", self.command("status").stdout)
    self.assertEqual(self.command("cable", "on").returncode, 0)
    self.assertIn("USB cable: on", self.command("status").stdout)
    self.wait(lambda: asked() == ["usb0"])
    time.sleep(2.5)
    self.assertEqual(asked(), ["usb0"])  # once is enough
    (phone / "ifindex").write_text("6")  # tethering was turned off and on
    self.wait(lambda: asked() == ["usb0", "usb0"])
    self.assertEqual(self.command("cable", "off").returncode, 0)
    (phone / "ifindex").write_text("7")
    time.sleep(2.5)
    self.assertEqual(len(asked()), 2)

  def test_the_cable_never_works_without_the_block(self):
    c = self.script()
    tools = Path(self.tmp.name) / "tools"
    tools.mkdir()
    for tool in ("ip", "iptables", "sysctl", "nmcli"):
      # "-C" asks whether a rule is there, and it is not
      (tools / tool).write_text(f'#!/bin/sh\necho {tool} $* >> {self.run}/tools\n[ "$3" != -C ] && [ {tool} != "$BROKEN" ]\n')
      (tools / tool).chmod(0o755)
    code = (f"import sys; sys.path.insert(0, {str(SCRIPT.parent)!r}); import commaauto_stream as c\n"
            "c.ask_phone_for_address = lambda name: ('192.168.204.50', 20)\n"
            "try: c.set_up_cable('usb0')\nexcept c.NetworkError as e: print(e)")

    def attempt(broken):
      (self.run / "tools").unlink(missing_ok=True)
      env = self.env | {"PATH": f"{tools}:{os.environ['PATH']}", "BROKEN": broken}
      output = subprocess.run([sys.executable, "-c", code], env=env, capture_output=True, text=True, timeout=60).stdout
      return output, self.lines("tools")

    output, done = attempt("")
    self.assertEqual(output, "")
    up = done.index(f"ip link set {c.CABLE} up")
    blocked = [i for i, line in enumerate(done) if line.startswith("iptables -w 5 -I") or "disable_ipv6=1" in line]
    self.assertEqual(len(blocked), 4)
    self.assertLess(max(blocked), up)
    self.assertIn(f"ip route replace 192.168.192.0/20 dev {c.CABLE} src 192.168.204.50 metric 700", done)
    self.assertFalse(any("default" in line for line in done))
    for broken in ("iptables", "sysctl"):
      output, done = attempt(broken)
      self.assertIn("could not be blocked", output)
      self.assertFalse(any(line.endswith(" up") for line in done))

  def test_address_answers_are_checked(self):
    c = self.script()
    request = c.dhcp_message(1, b"abcd", bytes(6))
    self.assertEqual(sum(struct.unpack("!10H", request[:20])) % 0xffff, 0)
    self.assertIsNone(c.read_dhcp(request, b"abcd"))  # our own question
    body = bytearray(request[28:])
    body[0], body[16:20], body[242] = 2, bytes([192, 168, 204, 50]), 2
    answer = request[:20] + struct.pack("!4H", 67, 68, 8 + len(body), 0) + bytes(body)
    kind, address, _ = c.read_dhcp(answer, b"abcd")
    self.assertEqual((kind, address), (2, bytes([192, 168, 204, 50])))
    self.assertIsNone(c.read_dhcp(answer, b"else"))
    for length in range(len(answer)):
      c.read_dhcp(answer[:length], b"abcd")  # cut off anywhere, it must not fail


if __name__ == "__main__":
  unittest.main()
