"""Run with: python3 tools/comma/test_commaauto_stream.py (any computer, no comma needed)."""
import hmac
import http.client
import json
import os
import shutil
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
    self.shm = base / "shm"
    self.shm.mkdir()
    (self.shm / "msgq_deviceState").touch()  # openpilot is running
    with socket.socket() as s:
      s.bind(("127.0.0.1", 0))
      self.port = s.getsockname()[1]
    self.env = {**os.environ, "COMMAAUTO_ROOT": str(self.root), "COMMAAUTO_PARAMS": str(self.params),
                "COMMAAUTO_KEY": str(base / "key"), "COMMAAUTO_PORT": str(self.port),
                "COMMAAUTO_INSTALLED": str(base / "commaauto_stream.py"), "COMMAAUTO_CONTINUE": str(base / "continue.sh"),
                "COMMAAUTO_BOOT_DELAY": "0", "COMMAAUTO_SHM": str(self.shm), "COMMAAUTO_MAX_MEMORY": "101",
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

  def boot_after_update(self, **env):
    """Boots with autostart on, the cable allowed and a phone plugged in. Returns how often the cable was set up."""
    base = Path(self.tmp.name)
    (base / "key").write_text("K" * 16)
    (base / "key.cable").write_text("on")
    (base / "continue.sh").write_text("# CommaAuto autostart\n")
    (base / "interfaces").mkdir(exist_ok=True)
    self.phone = self.plug_in("usb0", "rndis_host", 5)
    self.env |= {"COMMAAUTO_INTERFACES": str(base / "interfaces"), "COMMAAUTO_BOOT_RETRY": "1", **env}
    # as at boot, nothing waits for it, and it is not a child that stays behind when it ends
    subprocess.run(["bash", "-c", f"({sys.executable} {SCRIPT} boot > /dev/null 2>&1 &)"], env=self.env, timeout=10)
    return lambda: sum("cable-helper" in line for line in self.lines("sudo"))

  def test_autostart_waits_while_openpilot_compiles(self):
    encoder = self.root / "openpilot/system/loggerd/encoderd"
    (self.shm / "msgq_deviceState").unlink()
    self.onroad(True)  # left over from before the reboot
    blocked = self.boot_after_update()
    self.wait(lambda: "still waiting: openpilot is not running yet" in self.command("status").stdout)
    self.assertTrue(self.command("status").stdout.startswith("Not streaming.\nAutostart is on.\n"))
    self.assertEqual(blocked(), 1)
    self.assertNotIn("not blocked", self.command("status").stdout)

    encoder.rename(encoder.with_suffix(".later"))
    (self.shm / "msgq_deviceState").touch()
    self.wait(lambda: "once the car is off" in self.command("status").stdout)  # it may be moving by now
    self.assertEqual(self.lines("encoded"), [])
    self.onroad(False)
    self.wait(lambda: "encoder was not found" in self.command("status").stdout)
    encoder.with_suffix(".later").rename(encoder)
    self.wait(lambda: "Streaming is ready" in self.command("status").stdout)
    self.assertNotIn("waiting", self.command("status").stdout)
    self.onroad(True)
    self.wait(lambda: len(self.lines("encoded")) == 1)

  def test_start_takes_over_from_a_waiting_autostart(self):
    (self.shm / "msgq_deviceState").unlink()
    self.onroad(False)
    self.boot_after_update()
    self.wait(lambda: "still waiting" in self.command("status").stdout)
    waiting = (self.run / "commaauto_stream.pid").read_text()
    self.assertIn("Ready.", self.command("start").stdout)
    self.assertNotEqual((self.run / "commaauto_stream.pid").read_text(), waiting)
    self.assertFalse(Path(f"/proc/{waiting}").exists())
    self.assertIn("Streaming is ready", self.command("status").stdout)

  def test_the_cable_stays_blocked_when_autostart_does_not_stream(self):
    encoder = self.root / "openpilot/system/loggerd/encoderd"
    encoder.rename(encoder.with_suffix(".later"))
    self.onroad(False)
    blocked = self.boot_after_update(COMMAAUTO_BOOT_TRIES="1")
    self.wait(lambda: "Autostart did not start: the video encoder was not found." in self.command("status").stdout)
    self.assertNotIn("not blocked", self.command("status").stdout)
    (self.phone / "ifindex").write_text("6")
    self.wait(lambda: blocked() == 2)
    encoder.with_suffix(".later").rename(encoder)
    self.command("start")
    self.wait(lambda: len(self.children()) == 1)  # the guard ends, and the stream guards the cable
    self.assertNotIn("Autostart did not", self.command("status").stdout)
    self.command("stop")
    self.assertIn("USB cable: on\nThe comma's uploads over the cable are not blocked", self.command("status").stdout)

    shutil.rmtree(self.phone)
    (Path(self.tmp.name) / "key.streaming").touch()  # restarted in the middle of a drive
    before = blocked()
    self.boot_after_update()
    self.wait(lambda: blocked() == before + 1)
    status = self.command("status").stdout
    self.assertIn("Not streaming", status)
    self.assertIn("paused", status)
    self.assertNotIn("not blocked", status)
    self.command("cable", "off")
    self.wait(lambda: self.children() == [])

  def test_an_older_version_is_told_apart_by_its_content(self):
    base = Path(self.tmp.name)
    copy = base / "copy/commaauto_stream.py"
    copy.parent.mkdir()
    shutil.copyfile(SCRIPT, copy)
    os.utime(copy, (time.time() + 1000,) * 2)
    self.onroad(False)
    self.command("start")
    cable_on = lambda: subprocess.run([sys.executable, str(copy), "cable", "on"], env=self.env, capture_output=True, text=True, timeout=60).stdout
    self.assertNotIn("another version", cable_on())
    with open(copy, "a") as f:
      f.write("# newer\n")
    os.utime(copy, (1, 1))
    self.assertIn("another version", cable_on())

  def test_heat_keeps_streaming_off_for_the_drive(self):
    (self.root / "openpilot/cereal/messaging.py").write_text(STATS_MESSAGING)
    self.env |= {"COMMAAUTO_HOT_SECONDS": "2", "COMMAAUTO_NETWORK_OFF_AFTER": "4"}
    self.temperature = 89.0
    header, size = (3 + 3 * 15) * 8, 65536
    path = self.shm / "msgq_deviceState"
    path.write_bytes(bytes(header + size))
    stop = threading.Event()

    def publish():
      offset = 0
      with open(path, "r+b", buffering=0) as f:
        while not stop.wait(0.2):
          raw = json.dumps({"deviceState": {"maxTempC": self.temperature}, "valid": True, "logMonoTime": 1}).encode()
          os.pwrite(f.fileno(), struct.pack("<q", len(raw)) + raw, header + offset)
          offset = (offset + 8 + len(raw) + 7) & ~7
          os.pwrite(f.fileno(), struct.pack("<Q", offset), 8)

    thread = threading.Thread(target=publish)
    thread.start()
    self.addCleanup(thread.join)
    self.addCleanup(stop.set)
    self.onroad(False)
    self.command("start")
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) == 1)
    time.sleep(4)
    self.assertNotIn("hot", self.command("status").stdout)
    self.temperature = 90.0
    self.wait(lambda: "because the comma got hot" in self.command("status").stdout)
    self.wait(lambda: len(self.children()) == 1)
    self.temperature = 60.0
    self.onroad(False)  # openpilot itself can stop for a moment because of heat
    time.sleep(1.5)
    self.onroad(True)
    time.sleep(2.5)
    self.assertEqual(len(self.lines("encoded")), 1)
    self.assertEqual((self.run / "commaauto_stream.log").read_text().count("getting hot"), 1)
    self.onroad(False)
    self.wait(lambda: "hot" not in self.command("status").stdout)
    self.onroad(True)
    self.wait(lambda: len(self.lines("encoded")) == 2)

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
    old_name = Path(self.tmp.name) / "deviceState"  # as openpilot release3 calls it
    old_name.write_bytes(bytes((3 + 3 * slots) * 8 + size))
    self.assertTrue(c.PassiveQueue("deviceState", slots).open())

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
    served = len(self.lines("served"))  # a drive of two seconds can end before the service is up
    self.onroad(True)
    self.wait(lambda: len(self.lines("served")) > served)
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

  def test_car_details_can_be_sent_as_json(self):
    c = self.script()
    master = c.passive_sub_master(None, 15, c.SERVICES)([])
    message = lambda **fields: type("Message", (), {"to_dict": lambda self: fields})()
    master.data = {"carParams": message(brand="honda", carVin="secret", carFw=[{"fwVersion": b"\xff"}]),
                   "carControlSP": message(mads={"enabled": True}, params=[{"value": b"\xff"}]), "carState": 1}
    self.assertEqual(json.loads(json.dumps(master["carParams"])), {"brand": "honda"})
    self.assertEqual(json.loads(json.dumps(master["carControlSP"])), {"mads": {"enabled": True}})
    self.assertEqual(master["carState"], 1)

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


# --- Bluetooth ---

STATS_MESSAGING = MESSAGING.replace("def log_from_bytes(data): raise ValueError", """
import json, types
class Enum:
  def __init__(self, name): self.name = name
  def __str__(self): return self.name
class List:  # like the ones of openpilot, which have no __iter__
  def __init__(self, items): self.items = list(items)
  def __len__(self): return len(self.items)
  def __getitem__(self, i): return self.items[i]
def build(value):
  if isinstance(value, dict): return Enum(value["enum"]) if "enum" in value else types.SimpleNamespace(**{k: build(v) for k, v in value.items()})
  return List(build(v) for v in value) if isinstance(value, list) else value
def log_from_bytes(data): return build(json.loads(data))
""")
SYSTEMCTL = """#!/bin/sh
cd "$COMMAAUTO_RUN"
echo "$*" >> systemctl.log
case "$1" in
  is-active) [ -e "$2.service" ] && echo active || echo inactive ;;
  start) [ -e broken ] && exit 1; [ -e slow ] && sleep 2; touch "$2.service" bluetooth.service ;;
  stop) rm -f "$2.service" ;;
esac
"""
SUDO = """#!/bin/sh
echo sudo $* >> "$COMMAAUTO_RUN/sudo"
[ "$2" = timeout ] || exit 0
shift 3
exec "$@"
"""
KEY = "ABCDEFGHJKMNPQRS"
PHONE_NONCE, COMMA_NONCE = bytes(range(16)), bytes(range(16, 32))
VECTORS = {
  "hello": "0101000102030405060708090a0b0c0d0e0f",
  "challenge": "0201101112131415161718191a1b1c1d1e1f9a85d60b9e2f0396e50d2b4bed6adc7bc03ebeec4b8ba7bd9d27c545dd564806",
  "proof": "03630d24dd0a5cd8b0aecda11acbfb747f31f6b37538fc506a443eaf4bc1c89493",
  "data": ["100000000086f25d030a1cd4ca33519166da8fad72c823637492e2b10a3da65bbc1eea60ccf46d97acf56ec255425ecba065f2fd600480de99c1cfe8134edfdbf077",
           "10000000015f377ef48d6e656a7430014b0e8154dba11331dd9b6e68d2c924b36e4da15a5695ae95585af48345a1",
           "100000000235300ed7745c1ada30e8972f98b6817dd6c124ec159b2701f3b229efc1104d1cedf8882ea781744cd6"],
}
VECTORS = {name: bytes.fromhex(v) if isinstance(v, str) else [bytes.fromhex(f) for f in v] for name, v in VECTORS.items()}


class TestPhone:
  """Follows the phone's rules, so that it accepts nothing that the app would refuse."""

  def __init__(self, c, key):
    self.c, self.key, self.nonce, self.keys = c, key, os.urandom(16), None
    self.counter, self.text, self.messages = 0, b"", []
    self.hello = b"\x01\x01" + self.nonce

  def read(self, frame):
    """Returns what the phone writes next, if anything."""
    if frame[0] == 2 and self.keys is None:
      nonces = self.nonce, frame[2:18]
      if frame[18:].hex() == self.c.sign(self.key, "bt1 comma", *nonces):
        self.keys = [self.c.sign(self.key, label, *nonces) for label in ("bt1 encrypt", "bt1 authenticate")]
        return b"\x03" + bytes.fromhex(self.c.sign(self.key, "bt1 phone", *nonces))
    elif frame[0] == 0x10 and self.keys:
      assert frame[1:5] == struct.pack("!I", self.counter), "a frame is missing"
      assert bytes.fromhex(self.c.sign(self.keys[1], frame[:5], frame[5:-16]))[:16] == frame[-16:], "changed on the way"
      # sealing twice gives the text back
      more, _ = head = struct.unpack("!BI", self.xor(frame)[:5])
      self.text += self.xor(frame)[5:]
      self.counter += 1
      if not more:
        self.messages.append((time.monotonic(), head[1], self.parse(self.text)))
        self.text = b""
    return None

  def xor(self, frame):
    stream = b"".join(hmac.digest(self.keys[0].encode(), frame[1:5] + struct.pack("!I", i), "sha256") for i in range(17))
    return bytes(a ^ b for a, b in zip(frame[5:-16], stream))

  @staticmethod
  def parse(text):
    found, text, at = {}, text.decode(), 0
    while at < len(text):
      part, at = json.JSONDecoder().raw_decode(text, at)
      found[part["type"]] = part["data"]
    return found


class BluetoothRulesTest(unittest.TestCase):
  def setUp(self):
    sys.path.insert(0, str(SCRIPT.parent))
    import commaauto_stream as c
    self.c, self.sent, self.dropped = c, [], []
    self.link = c.BluetoothLink(KEY, self.sent.append, self.dropped.append)
    old, c.secrets.token_bytes = c.secrets.token_bytes, lambda n: COMMA_NONCE
    self.addCleanup(setattr, c.secrets, "token_bytes", old)

  def write(self, value, device="/a", offset=0, mtu=517, now=0.0):
    self.link.on_write(device, value, offset, mtu, now)

  def pair(self, mtu=517):
    self.write(VECTORS["hello"], mtu=mtu)
    self.link.on_confirm(0)
    self.write(VECTORS["proof"], mtu=mtu)
    self.assertEqual(self.link.phone, "/a")
    self.sent.clear()

  def test_the_agreed_bytes(self):
    self.write(VECTORS["hello"])
    self.assertEqual(self.sent, [VECTORS["challenge"]])
    self.link.on_confirm(0)
    self.write(VECTORS["proof"])
    text = b'{"type":"carState","data":{"vEgo":12.5}}'
    self.link.send_text(text, 0.25)
    self.link.on_confirm(0.3)
    self.link.piece = 20
    self.link.send_text(text, 0.45)
    self.assertEqual(self.sent[1:], VECTORS["data"][:2])  # the third waits for the phone to confirm
    self.link.on_confirm(0.5)
    self.assertEqual(self.sent[1:], VECTORS["data"])
    self.assertEqual(self.dropped, [])

  def test_everything_else_a_phone_says_ends_the_connection(self):
    hello, proof = VECTORS["hello"], VECTORS["proof"]
    comma_proof = b"\x03" + VECTORS["challenge"][18:]
    flipped = proof[:-1] + bytes([proof[-1] ^ 1])
    for writes in ([b""], [hello[:-1]], [hello + b"\0"], [b"\x01\x02" + hello[2:]], [b"\x07" + hello[1:]], [proof], [hello, hello], [hello, proof[:-1]],
                   [hello, comma_proof], [hello, flipped], [hello, proof, proof], [hello, proof, hello], [hello, proof, b"x"]):
      self.setUp()
      for value in writes:
        self.assertEqual(self.dropped, [])
        self.write(value)
      self.assertEqual((self.dropped, self.link.phone), (["/a"], None), writes)
      sent = len(self.sent)
      self.write(hello, now=5)  # no second try before it is really gone
      self.link.on_confirm(5)
      self.write(proof, now=5)
      self.assertEqual((len(self.sent), self.link.phone), (sent, None))
      self.link.gone("/a")
      self.write(hello, now=6)
      self.assertEqual(len(self.sent), sent + 1)
      self.doCleanups()
    for wrong in ({"offset": 1}, {"mtu": 127}, {"mtu": 0}):
      self.setUp()
      self.write(hello, **wrong)
      self.assertEqual((self.dropped, self.sent), (["/a"], []))
      self.doCleanups()

  def test_an_old_proof_is_worth_nothing(self):
    self.pair()
    self.link.gone("/a")
    self.c.secrets.token_bytes = os.urandom
    self.write(VECTORS["hello"], now=2)
    self.write(VECTORS["proof"], now=2)
    self.assertEqual((self.link.phone, self.dropped), (None, ["/a"]))

  def test_one_hello_a_second_and_one_phone_at_a_time(self):
    for i in range(20):
      self.write(b"\x01\x01" + os.urandom(16), device=f"/{i}", now=i * 0.1)
    self.assertEqual([d for d, v in self.link.visitors.items() if v.nonces], ["/0", "/10"])
    self.assertEqual(self.dropped, [])
    self.setUp()
    self.link.seen("/quiet", 0)
    self.pair()
    self.assertEqual(self.dropped, ["/quiet"])
    self.link.seen("/late", 1)
    self.write(VECTORS["hello"], device="/later", now=2)
    self.assertEqual((set(self.dropped), self.link.phone), ({"/quiet", "/late", "/later"}, "/a"))

  def test_a_silent_phone_is_let_go(self):
    self.link.seen("/quiet", 0)
    self.link.tick(9.9)
    self.assertEqual(self.dropped, [])
    self.link.tick(10.1)
    self.assertEqual(self.dropped, ["/quiet"])
    self.pair()
    self.link.send_text(b"x" * 2000, 1)
    self.assertEqual(len(self.sent), 1)  # never more than one on its way
    self.assertTrue(self.link.is_busy())
    self.link.tick(3.9)
    self.assertEqual(self.link.phone, "/a")
    self.link.tick(4.1)
    self.assertEqual((self.link.phone, self.dropped[-1], self.link.is_busy()), (None, "/a", False))

  def test_frames_fit_every_connection(self):
    for mtu, longest in ((128, 125), (185, 182), (517, 512)):
      self.setUp()
      self.pair(mtu)
      self.link.send_text(b"x" * 1500, 1)
      while self.link.is_busy():
        self.link.on_confirm(1)
      self.assertEqual(max(map(len, self.sent)), longest)
      self.assertEqual(sum(len(f) - 26 for f in self.sent), 1500)


class BluetoothStatsTest(unittest.TestCase):
  """What is sent, how often, and when nothing may be sent."""

  def setUp(self):
    sys.path.insert(0, str(SCRIPT.parent))
    import commaauto_stream as c
    self.c = c

    class SubMaster:
      def __init__(self, services):
        self.services, self.data, self.updated, self.next_update = services, {}, {}, 0.0

      def update(self):
        self.updated = {s: s in newest for s in self.services}
        self.data |= {s: newest[s] for s in self.services if s in newest}

    self.newest = newest = {}
    self.stats = c.BluetoothStats(type("messaging", (), {"SubMaster": SubMaster}))

  def publish(self, **messages):
    scope = {}
    exec(STATS_MESSAGING, scope)
    self.newest.clear()
    self.newest.update({name: scope["build"](value) for name, value in messages.items()})

  def message(self, now):
    self.stats.update(now)
    raw = self.stats.message(now)
    return TestPhone.parse(raw), len(raw)

  def everything(self, i=0):
    number, yes = 100.111 + i, True
    lead = {"present": yes, "dRel": number, "vRel": number, "yRel": number, "radar": yes}
    enum = lambda name: {"enum": name}
    return {
      "selfdriveState": {"enabled": yes, "experimentalMode": yes, "alertText1": "openpilot Unavailable", "alertText2": "Steering Temporarily Unavailable",
                         "alertSize": enum("small"), "alertStatus": enum("userPrompt"), "state": enum("overriding"), "personality": enum("aggressive")},
      "carState": {name: number for name in ("vEgo", "vEgoCluster", "vCruiseCluster", "steeringAngleDeg", "aEgo", "steeringRateDeg", "steeringTorque")} |
                  {"leftBlinker": yes, "rightBlindspot": yes, "gasPressed": yes, "gearShifter": enum("drive"), "cruiseState": {"enabled": yes}},
      "radarState": {"leadOne": lead, "leadTwo": lead},
      "carControl": {"longActive": yes, "latActive": yes, "actuators": {"accel": number, "steeringAngleDeg": number}},
      "selfdriveStateSP": {"mads": {"enabled": yes, "active": yes, "available": yes, "state": enum("softDisabling")}},
      "longitudinalPlanSP": {"vTarget": number, "longitudinalPlanSource": enum("speedLimitAssist"), "e2eAlerts": {"greenLightAlert": yes, "leadDepartAlert": yes},
                             "speedLimit": {"assist": {"state": enum("preActive")}, "resolver": {
                               "speedLimit": number, "speedLimitLast": number, "speedLimitOffset": number, "speedLimitValid": yes,
                               "speedLimitLastValid": yes, "speedLimitFinalLast": number, "source": enum("map")}}},
      "carStateSP": {"speedLimit": number}, "onroadEvents": [{"overrideLongitudinal": yes, "name": "x"}, {"overrideLongitudinal": False}],
      "liveMapDataSP": {"speedLimitAheadValid": yes, "speedLimitAhead": number, "speedLimitAheadDistance": number, "roadName": "Königstraße " * 40},
      "deviceState": {"deviceType": enum("tizi"), "maxTempC": number, "cpuTempC": [number, number + 5], "thermalStatus": enum("ok"),
                      "networkType": enum("wifi"), "memoryUsagePercent": 55, "freeSpacePercent": 0.0, "networkStrength": enum("good"),
                      "powerDrawW": number, "started": yes},
      "carParams": {"brand": "honda", "flags": 12, "maxLateralAccel": number, "openpilotLongitudinalControl": yes, "passive": yes, "dashcamOnly": yes},
    }

  def test_only_the_agreed_fields(self):
    self.publish(selfdriveState={"enabled": False, "experimentalMode": False, "alertText1": "Größe", "personality": {"enum": "relaxed"}, "secret": 1},
                 carState={"vEgo": 12.3456, "aEgo": -0.001, "vCruiseCluster": float("nan"), "leftBlinker": False, "rightBlinker": True,
                           "gearShifter": {"enum": "drive"}, "cruiseState": {"enabled": False, "speed": 5}, "canValid": True},
                 radarState={"leadOne": {"present": True, "dRel": 40.0}, "leadTwo": {"present": False}},
                 deviceState={"cpuTempC": [50.0, 61.26], "freeSpacePercent": 0.0, "started": False},
                 carParams={"brand": "nissan", "flags": 0, "openpilotLongitudinalControl": False, "carVin": "secret"})
    message, _ = self.message(10)
    self.assertEqual(message, {
      "selfdriveState": {"alertText1": "Größe", "experimentalMode": False, "personality": "relaxed"},
      "carState": {"vEgo": 12.35, "rightBlinker": True, "gearShifter": "drive", "cruiseState": {}},
      "radarState": {"leadOne": {"present": True, "dRel": 40.0}, "leadTwo": {}},
      "deviceState": {"cpuTempC": 61.26, "freeSpacePercent": 0.0, "started": False},
      "carParams": {"brand": "nissan", "flags": 0, "openpilotLongitudinalControl": False}})
    self.assertTrue(set(self.c.BLUETOOTH_FIELDS) <= self.c.SERVICES)

  def test_silence_instead_of_old_data(self):
    for missing in ("carState", "selfdriveState"):
      self.publish(carState={"vEgo": 1.0}, selfdriveState={"enabled": True})
      now = 100 if missing == "carState" else 200
      self.assertIn("carState", self.message(now)[0])
      del self.newest[missing]
      self.assertNotEqual(self.message(now + 0.9)[1], 0)
      self.assertEqual(self.message(now + 1.1)[1], 0)
    self.publish(carState={"vEgo": 1.0}, selfdriveState={"enabled": True}, radarState={"leadOne": {"present": True}})
    self.message(300)
    self.stats.new_session()
    del self.newest["radarState"]
    self.assertNotIn("radarState", self.message(304)[0])  # a new phone gets no old lead car

  def test_an_alert_and_the_speed_limit_never_wait(self):
    self.publish(**self.everything())
    last = []
    for tick in range(20):
      message = list(self.message(500 + tick * 0.2)[0])
      self.assertIn("selfdriveState", message + last)  # the phone may have dropped the last one as late
      last = message
      if "longitudinalPlanSP" in message:
        self.assertGreater(message.index("carStateSP"), message.index("longitudinalPlanSP"))

  def test_size_and_rate(self):
    for changing in (True, False):
      self.setUp()
      times, sizes, first = {}, [], self.everything()["carParams"]
      for tick in range(100):  # 20 seconds
        self.publish(**self.everything(tick if changing else 0) | {"carParams": first})
        if tick:
          del self.newest["carParams"]  # comes only once
        message, size = self.message(1000 + tick * 0.2)
        sizes.append(size)
        for name in message:
          times.setdefault(name, []).append(tick)
      self.assertEqual(set(times), set(self.c.BLUETOOTH_FIELDS))
      self.assertEqual(len(times["carState"]), 100)
      self.assertEqual(len(times["carParams"]), 1)
      self.assertLess(max(sizes), 900)
      self.assertLess(sum(sizes) / 20, 4000 if changing else 3000)
      self.assertLess(max(b - a for t in times.values() for a, b in zip(t, t[1:])), 20)  # none is left out for long
      self.assertLess(max(t[0] for t in times.values()), 10)
      if changing:
        self.assertLess(max(b - a for a, b in zip(times["radarState"], times["radarState"][1:])), 6)


def simulated_bluetooth_missing():
  try:
    import jeepney  # noqa: F401
  except ImportError:
    return "needs jeepney"
  return None if shutil.which("dbus-daemon") else "needs dbus-daemon"


class SimulatedBluez:
  """The parts of BlueZ that the script uses, on a private message bus. Its radio is there while the simulated btattach runs."""

  ADAPTER = "/org/bluez/hci0"

  def __init__(self, run, address):
    import jeepney
    from jeepney.io.blocking import open_dbus_connection
    self.j, self.run = jeepney, run
    self.bus = open_dbus_connection(bus=address)
    self.lock = threading.Lock()
    self.properties = {"Name": "comma-1234abcd", "Alias": "My comma", "Powered": False, "Pairable": True}
    self.devices, self.waiting, self.log, self.refuse = {}, {}, [], set()
    self.app = self.advertiser = None
    self.phones, self.confirm = {}, True
    for method, signature, body in (("RequestName", "su", ("org.bluez", 0)), ("AddMatch", "s", ("type='signal',interface='org.freedesktop.DBus.Properties'",)),
                                    ("AddMatch", "s", ("type='signal',member='NameOwnerChanged'",))):
      self.bus.send_and_get_reply(self.call("org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus", method, signature, body), timeout=5)
    threading.Thread(target=self.serve, daemon=True).start()

  def call(self, service, path, interface, method, signature=None, body=()):
    return self.j.new_method_call(self.j.DBusAddress(path, bus_name=service, interface=interface), method, signature, body)

  def send(self, message, then=None):
    with self.lock:
      serial = next(self.bus.outgoing_serial)
      if then:
        self.waiting[serial] = then
      self.bus.send(message, serial=serial)

  def serve(self):
    fields = self.j.HeaderFields
    while True:
      try:
        message = self.bus.receive()
      except Exception:
        return
      kind, header = message.header.message_type, message.header.fields
      if kind == self.j.MessageType.method_return:
        self.waiting.pop(header[fields.reply_serial], lambda _: None)(message)
      elif kind == self.j.MessageType.signal:
        if header[fields.member] == "NameOwnerChanged" and message.body[2] == "" and message.body[0] in (self.app, self.advertiser):
          self.app = self.advertiser = None  # BlueZ forgets a program that ended
        elif header.get(fields.path) == "/commaauto/gatt/service/tx":
          self.indication(bytes(message.body[1]["Value"][1]))
      elif kind == self.j.MessageType.method_call:
        self.handle(message, header[fields.path], header[fields.member], header[fields.sender])

  def handle(self, message, path, member, sender):
    done = lambda *reply: self.send(self.j.new_method_return(message, *reply))
    if member not in ("GetManagedObjects", "Set"):
      self.log.append(member)
    if member in self.refuse:
      self.send(self.j.new_error(message, "org.bluez.Error.Failed"))
    elif member == "GetManagedObjects":
      done("a{oa{sa{sv}}}", (self.objects(),))
    elif member == "Set":
      name, value = message.body[1], message.body[2][1]
      self.log.append(f"{name}={value}")
      self.properties[name] = value if (name, value) != ("Alias", "") else self.properties["Name"]
      done()
    elif member == "RegisterApplication":
      if self.app == sender:
        self.send(self.j.new_error(message, "org.bluez.Error.AlreadyExists"))
      else:  # answered only after our objects were read, as the real one does

        def registered(reply):
          self.gatt, self.app = reply.body[0], sender
          done()
        self.send(self.call(sender, message.body[0], "org.freedesktop.DBus.ObjectManager", "GetManagedObjects"), registered)
    elif member == "RegisterAdvertisement":

      def advertised(reply):
        self.advertisement, self.advertiser = reply.body[0], sender
        done()
      self.send(self.call(sender, message.body[0], "org.freedesktop.DBus.Properties", "GetAll", "s", ("org.bluez.LEAdvertisement1",)), advertised)
    elif member == "UnregisterAdvertisement":
      self.advertiser = None
      done()
    elif member == "UnregisterApplication":
      self.app = None
      done()
    elif member == "Disconnect":
      self.leave(path)
      done()

  def objects(self):
    if not (self.run / "btattach.service").exists():
      self.properties["Powered"] = False
      return {"/org/bluez": {}}
    kinds = {str: "s", bool: "b"}
    adapter = {name: (kinds[type(value)], value) for name, value in self.properties.items()}
    return {self.ADAPTER: {"org.bluez.Adapter1": adapter, "org.bluez.GattManager1": {},
                           "org.bluez.LEAdvertisingManager1": {"ActiveInstances": ("y", int(self.advertiser is not None))}},
            **{path: {"org.bluez.Device1": {"Connected": ("b", up)}} for path, up in list(self.devices.items())}}

  def set_connected(self, device, up):
    self.devices[device] = up
    self.send(self.j.new_signal(self.j.DBusAddress(device, interface="org.freedesktop.DBus.Properties"), "PropertiesChanged", "sa{sv}as",
                                ("org.bluez.Device1", {"Connected": ("b", up)}, [])))

  def join(self, device, phone):
    self.phones[device] = phone
    self.set_connected(device, True)
    self.write(device, phone.hello)

  def leave(self, device):
    self.phones.pop(device, None)
    if self.devices.get(device):
      self.set_connected(device, False)

  def write(self, device, value, mtu=247):
    self.send(self.call(self.app, "/commaauto/gatt/service/rx", "org.bluez.GattCharacteristic1", "WriteValue", "aya{sv}",
                        (value, {"device": ("o", device), "mtu": ("q", mtu), "link": ("s", "LE")})))

  def indication(self, frame):
    for device, phone in list(self.phones.items()):  # it reaches every phone
      if (answer := phone.read(frame)) is not None:
        self.write(device, answer)
    if self.confirm and self.phones:
      message = self.call(self.app, "/commaauto/gatt/service/tx", "org.bluez.GattCharacteristic1", "Confirm")
      message.header.flags = self.j.MessageFlag.no_reply_expected
      self.send(message)


class BluetoothTest(StreamTest):
  """The whole way from openpilot's messages to a phone, with a simulated radio."""
  locals().update({name: None for name in dir(StreamTest) if name.startswith("test_")})  # only its helpers, not its tests again

  def setUp(self):
    super().setUp()
    base = Path(self.tmp.name)
    system = base / "system"
    for part in ("usr/comma/btattach.sh", "usr/lib/systemd/system/btattach.service"):
      (system / part).parent.mkdir(parents=True, exist_ok=True)
      (system / part).touch()
    self.system = system
    (self.root / "openpilot/cereal/messaging.py").write_text(STATS_MESSAGING)
    for name, text in (("systemctl", SYSTEMCTL), ("sudo", SUDO)):
      (base / name).write_text(text)
      (base / name).chmod(0o755)
    self.env |= {"COMMAAUTO_SYSTEM": str(system), "COMMAAUTO_BLUETOOTH_RETRY": "1", "COMMAAUTO_BLUETOOTH_LIMIT": "2"}
    self.marker = base / "key.bluetooth-found"
    self.log = self.run / "commaauto_stream.log"

  def start_bluez(self):
    if reason := simulated_bluetooth_missing():
      self.skipTest(reason)
    import jeepney
    daemon = subprocess.Popen(["dbus-daemon", "--session", "--nofork", "--print-address"], stdout=subprocess.PIPE, text=True)
    self.addCleanup(daemon.stdout.close)
    self.addCleanup(daemon.wait)
    self.addCleanup(daemon.terminate)
    address = daemon.stdout.readline().strip()
    # the real library instead of the stand-in for the network tests
    self.env |= {"DBUS_SYSTEM_BUS_ADDRESS": address, "PYTHONPATH": str(Path(jeepney.__file__).parent.parent)}
    self.bluez = SimulatedBluez(self.run, address)
    self.addCleanup(self.command, "stop")
    self.key = self.script().KEY_ALPHABET[:16]
    (Path(self.tmp.name) / "key").write_text(self.key)

  def publish(self):
    """openpilot, 20 times a second."""
    self.car = {"vEgo": 10.0, "gearShifter": {"enum": "drive"}, "cruiseState": {"enabled": True}}
    self.alert = ""
    self.publishing = True
    files = {}

    def send(service, data):
      raw = json.dumps({service: data, "valid": True, "logMonoTime": 1}).encode()
      if service not in files:
        files[service] = [open(Path(self.env["COMMAAUTO_SHM"]) / f"msgq_{service}", "w+b"), 0, 0]
      f, cycle, offset = files[service]
      header, size = (3 + 3 * 15) * 8, 65536

      def put(at, data):
        f.seek(at)
        f.write(data)
        f.flush()

      if f.seek(0, 2) == 0:
        put(0, bytes(header + size))
      if size - offset - ((len(raw) + 15) & ~7) - 8 <= 0:
        put(header + offset, struct.pack("<q", -1))
        cycle, offset = cycle + 1, 0
      put(header + offset, struct.pack("<q", len(raw)) + raw)
      offset = (offset + 8 + len(raw) + 7) & ~7
      put(8, struct.pack("<Q", cycle << 32 | offset))
      files[service][1:] = cycle, offset

    stop = threading.Event()

    def work():
      while not stop.wait(0.05):
        if self.publishing:
          send("carState", self.car)
          send("selfdriveState", {"enabled": True, "alertText1": self.alert, "state": {"enum": "enabled"}, "personality": {"enum": "standard"}})
          send("radarState", {"leadOne": {"present": True, "dRel": 42.0}, "leadTwo": {"present": False}})
      for f, *_ in files.values():
        f.close()

    thread = threading.Thread(target=work)
    thread.start()
    self.addCleanup(thread.join)
    self.addCleanup(stop.set)

  def assert_as_before(self):
    self.assertFalse(self.marker.exists())
    self.assertFalse((self.run / "btattach.service").exists())
    self.assertFalse((self.run / "bluetooth.service").exists())
    self.assertEqual((self.bluez.properties["Alias"], self.bluez.properties["Powered"]), ("My comma", False))

  def is_on(self):
    return (Path(self.tmp.name) / "key.bluetooth").exists()

  def test_refusals_change_nothing(self):
    def refused(text, code=1, setting="on"):
      result = self.command("bluetooth", setting)
      self.assertEqual(result.returncode, code, result.stdout + result.stderr)
      self.assertIn(text, result.stdout)
      self.assertFalse(self.is_on() or self.marker.exists())
      self.assertFalse(any(line.startswith(("start", "stop")) for line in self.lines("systemctl.log")))

    refused("Use: bluetooth on, or bluetooth off", 2, "maybe")
    self.onroad(True)
    refused("Turn the car off")
    self.onroad(False)
    refused("Run start first to get an access key.")
    (Path(self.tmp.name) / "key").write_text(KEY)
    for part in ("usr/comma/btattach.sh", "usr/lib/systemd/system/btattach.service"):
      (self.system / part).unlink()
      refused("This version of the comma's system has no Bluetooth, and this script cannot add it. sunnypilot master, staging and dev have it.")
      (self.system / part).touch()
    theirs = "sunnypilot's own Bluetooth is on. Turn it off on the comma under Settings, Bluetooth, then try again."
    (self.params / "BluetoothEnabled").write_text("1")
    refused(theirs)
    (self.params / "BluetoothEnabled").write_text("0")
    (self.run / "btattach.service").touch()
    refused("Something else on the comma is using Bluetooth, so it was left alone.")
    self.marker.write_text('{"boot": "an earlier one", "service": false}')
    self.assertIn("Something else", self.command("bluetooth", "on").stdout)
    self.marker.unlink()
    (self.run / "btattach.service").unlink()
    manager = self.root / "openpilot/sunnypilot/system/ble/bluetooth_manager.py"
    manager.parent.mkdir(parents=True)
    manager.touch()
    refused(theirs)  # its switch is on until it is turned off
    (self.params / "BluetoothAllowed").write_text("1")
    refused(theirs)
    self.assertIn("USB cable: off\nBluetooth: off\n", self.command("status").stdout)
    self.assertEqual(self.command("bluetooth", "off").stdout, "Bluetooth: off\n")

  def test_the_trial_puts_everything_back(self):
    self.start_bluez()
    self.onroad(False)
    params = {p: p.read_bytes() for p in self.params.iterdir()}
    before = self.snapshot()
    result = self.command("bluetooth", "on")
    self.assertIn("Bluetooth: on\nIt sends stats only, never video, and only while the car is on.\nPhones still need the access key. "
                  "Do not pair the phone in Android's Bluetooth settings.\n", result.stdout)
    self.assertTrue(result.stdout.endswith("This stays on until you run: bluetooth off\n"))
    self.assertTrue(self.is_on())
    self.assert_as_before()
    self.assertEqual([line for line in self.bluez.log if line != "Disconnect"], [
      "Pairable=False", "Alias=comma", "Powered=True", "RegisterApplication", "RegisterAdvertisement",
      "UnregisterAdvertisement", "UnregisterApplication", "Powered=False", "Alias=My comma"])
    self.assertEqual(self.bluez.advertisement, {"Type": ("s", "peripheral"), "ServiceUUIDs": ("as", ["336c0101-ac41-47c8-9d53-014728bdb31a"])})
    flags = {path: found["org.bluez.GattCharacteristic1"]["Flags"][1] for path, found in self.bluez.gatt.items() if path.endswith("x")}
    self.assertEqual(flags, {"/commaauto/gatt/service/rx": ["write"], "/commaauto/gatt/service/tx": ["indicate"]})
    self.assertEqual((before, params), (self.snapshot(), {p: p.read_bytes() for p in self.params.iterdir()}))
    self.command("bluetooth", "off")

    # a name that was never changed is not saved as if it were
    self.bluez.properties["Alias"] = self.bluez.properties["Name"]
    (self.run / "bluetooth.service").touch()  # this one was running before, so it keeps running
    self.assertTrue("Bluetooth: on" in self.command("bluetooth", "on").stdout)
    self.assertEqual(self.bluez.log[-1], "Alias=")
    self.assertTrue((self.run / "bluetooth.service").exists())
    self.command("bluetooth", "off")

    for step in ("broken", "RegisterApplication", "RegisterAdvertisement"):
      self.bluez.properties["Alias"] = "My comma"
      (self.run / "bluetooth.service").unlink(missing_ok=True)
      (self.run / "broken").touch() if step == "broken" else self.bluez.refuse.add(step)
      result = self.command("bluetooth", "on")
      self.assertIn("The comma's Bluetooth did not start. Nothing was turned on.", result.stdout)
      self.assertEqual((result.returncode, self.is_on()), (1, False))
      self.assert_as_before()
      (self.run / "broken").unlink(missing_ok=True)
      self.bluez.refuse.clear()

    (self.run / "slow").touch()
    trial = subprocess.Popen([sys.executable, str(SCRIPT), "bluetooth", "on"], env=self.env, stdout=subprocess.PIPE, text=True)
    self.wait(lambda: self.marker.exists())
    self.onroad(True)
    shown = trial.communicate(timeout=30)[0]
    self.assertIn("Turn the car off", shown)
    self.assertFalse(self.is_on())
    self.assert_as_before()

  def drive(self):
    self.start_bluez()
    self.publish()
    self.onroad(False)
    self.assertTrue("Bluetooth: on" in self.command("bluetooth", "on").stdout)
    self.command("start")
    self.onroad(True)
    self.wait(lambda: self.bluez.advertiser)
    time.sleep(1.2)

  def helpers(self):
    return [pid for pid in self.children() if b"bluetooth-helper" in Path(f"/proc/{pid}/cmdline").read_bytes()]

  def test_a_drive(self):
    self.drive()
    phone = TestPhone(self.script(), self.key)
    stranger = TestPhone(self.script(), "WRONGKEYWRONGKEY")
    self.bluez.set_connected("/org/bluez/hci0/quiet", True)
    self.bluez.join("/org/bluez/hci0/stranger", stranger)
    time.sleep(1.1)
    self.bluez.join("/org/bluez/hci0/phone", phone)
    self.wait(lambda: phone.messages)
    self.assertEqual(phone.messages[0][2]["carState"], {"vEgo": 10.0, "gearShifter": "drive", "cruiseState": {"enabled": True}})
    self.assertIn("selfdriveState", phone.messages[0][2])
    self.wait(lambda: self.bluez.advertiser is None and list(self.bluez.phones) == ["/org/bluez/hci0/phone"])
    self.assertFalse(self.bluez.devices["/org/bluez/hci0/quiet"])
    self.assertEqual((stranger.messages, stranger.keys), ([], None))

    start = len(phone.messages)
    time.sleep(3)
    self.assertIn(len(phone.messages) - start, range(12, 18))
    self.assertTrue(any("radarState" in message for _, _, message in phone.messages))
    ages = [arrived - sent / 1000 for arrived, sent, _ in phone.messages]
    self.assertLess(max(ages) - min(ages), 0.2)

    changed = time.monotonic()
    self.alert = "TAKE CONTROL"
    alerted = lambda: [at for at, _, message in phone.messages if message.get("selfdriveState", {}).get("alertText1")]
    self.wait(alerted)
    self.assertLess(alerted()[0] - changed, 0.35)  # with openpilot's 50 ms and a busy computer

    self.publishing = False  # openpilot stops talking: no old speed may arrive
    time.sleep(1.5)
    silent = len(phone.messages)
    time.sleep(1)
    self.assertEqual(len(phone.messages), silent)
    self.publishing = True
    self.wait(lambda: len(phone.messages) > silent)

    self.bluez.confirm = False  # the phone is out of reach
    self.wait(lambda: not self.bluez.phones, 6)
    self.wait(lambda: self.bluez.advertiser)
    self.bluez.confirm = True
    again = TestPhone(self.script(), self.key)
    self.bluez.join("/org/bluez/hci0/again", again)
    self.wait(lambda: again.messages)
    self.bluez.write("/org/bluez/hci0/again", b"set the speed")
    self.wait(lambda: not self.bluez.phones)

    self.onroad(False)
    self.wait(lambda: not self.marker.exists() and not self.helpers())
    self.assert_as_before()
    self.assertNotIn(self.key, self.log.read_text())
    self.assertNotIn("bluetooth:", self.log.read_text())

  def test_what_can_go_wrong_on_the_road(self):
    self.drive()
    served = len(self.lines("served"))
    os.kill(self.helpers()[0], signal.SIGKILL)
    self.wait(lambda: self.bluez.advertiser is None)
    self.assertTrue(self.marker.exists())
    self.wait(lambda: self.bluez.advertiser)  # it starts again, after tidying up
    self.assertEqual(json.loads(self.marker.read_text())["alias"], "My comma")

    manager = self.root / "openpilot/sunnypilot/system/ble/bluetooth_manager.py"
    manager.parent.mkdir(parents=True)
    manager.touch()  # sunnypilot's own Bluetooth takes over
    self.wait(lambda: not self.marker.exists() and self.bluez.advertiser is None)
    time.sleep(3)
    self.assert_as_before()  # its switch is on, but no phone is paired, so nobody else would turn the radio off
    self.assertEqual(self.log.read_text().count("bluetooth: sunnypilot's own Bluetooth is on"), 1)
    self.wait(lambda: self.helpers() == [])  # it tries a few times more
    self.assertEqual(len(self.lines("served")), served)  # the stream never noticed
    manager.unlink()

    self.onroad(False)
    time.sleep(2)
    self.onroad(True)
    self.wait(lambda: self.bluez.advertiser)
    enabled = self.params / "BluetoothEnabled"
    enabled.write_text("1")  # now sunnypilot really uses the radio
    self.wait(lambda: not self.marker.exists() and self.bluez.advertiser is None)
    self.assertTrue((self.run / "btattach.service").exists())
    self.assertTrue(self.bluez.properties["Powered"])
    enabled.unlink()
    (self.run / "btattach.service").unlink()
    (self.run / "bluetooth.service").unlink()
    self.bluez.properties["Alias"] = "My comma"

    self.onroad(False)
    time.sleep(2)
    self.onroad(True)
    self.wait(lambda: self.bluez.advertiser)
    self.assertEqual(self.command("bluetooth", "off").returncode, 0)  # works during a drive
    self.wait(lambda: not self.marker.exists() and not self.helpers())
    self.assert_as_before()

    self.onroad(False)
    self.command("bluetooth", "on")
    self.onroad(True)
    self.wait(lambda: self.bluez.advertiser)
    self.assertIn("Stopped", self.command("stop").stdout)
    self.wait(lambda: not self.helpers())
    self.assert_as_before()
    self.onroad(False)
    self.command("start")
    self.onroad(True)
    self.wait(lambda: self.bluez.advertiser)
    os.kill(int((self.run / "commaauto_stream.pid").read_text()), signal.SIGKILL)
    self.wait(lambda: self.children() == [])
    self.assert_as_before()

    # after a power cut the radio is off, but its name was still the neutral one
    self.onroad(False)
    self.bluez.properties["Alias"] = "comma"
    self.marker.write_text('{"boot": "an earlier one", "service": false, "alias": "My comma"}')
    self.command("bluetooth", "off")
    self.assert_as_before()


if __name__ == "__main__":
  unittest.main()
