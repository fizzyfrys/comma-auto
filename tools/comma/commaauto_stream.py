#!/usr/bin/env python3
"""Streams the comma's road cameras to CommaAuto, without changing openpilot.

Copy this file to /tmp on the comma, then:

    python3 /tmp/commaauto_stream.py check           see if this version is supported; starts nothing
    python3 /tmp/commaauto_stream.py start           stream whenever the car is on, until the next reboot
    python3 /tmp/commaauto_stream.py stop            stop streaming now
    python3 /tmp/commaauto_stream.py status
    python3 /tmp/commaauto_stream.py autostart on    also start after every reboot ("off" to undo)
    python3 /tmp/commaauto_stream.py newkey          replace the access key; paired phones must enter the new one
    python3 /tmp/commaauto_stream.py driver-camera on    let paired phones view the driver camera ("off" to stop)
    python3 /tmp/commaauto_stream.py microphone on       let paired phones listen to the microphone ("off" to stop)

How it stays out of openpilot's way:
  - It edits no openpilot files, and runs outside openpilot, so a crash in it cannot make
    openpilot disengage.
  - It reads openpilot's messages through a read-only view of memory. It never subscribes:
    openpilot has a fixed number of subscriber slots, and taking one can disrupt driving.
  - It uses only spare CPU time, has a memory limit, and is first to go if memory runs out.

It keeps the access key in /data/commaauto.key, and a small file beside it if you allow the
driver camera or microphone. "autostart on" also keeps a copy of
this script in /data and adds one line to /data/continue.sh, the comma's startup file.

Only phones that have the access key can connect. The key itself is never sent: each side
signs its messages with it, which also protects the keys that encrypt the video. Even then:
  - the driver camera and the microphone are refused, unless you allowed them with the commands
    above. That can only be done here on the comma, never from a phone or over the network.
  - a phone can pick the camera and picture quality, nothing else
  - only the data CommaAuto displays
"""
import base64
import ctypes
import hmac
import http.client
import importlib
import json
import mmap
import os
import re
import secrets
import shutil
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
from collections import OrderedDict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = os.environ.get("COMMAAUTO_ROOT", "/data/openpilot")
PARAMS = os.environ.get("COMMAAUTO_PARAMS", "/data/params/d")
RUN_DIR = os.environ.get("COMMAAUTO_RUN", "/tmp")
PID_FILE = os.path.join(RUN_DIR, "commaauto_stream.pid")
LOG_FILE = os.path.join(RUN_DIR, "commaauto_stream.log")
KEY_FILE = os.environ.get("COMMAAUTO_KEY", "/data/commaauto.key")
PORT = int(os.environ.get("COMMAAUTO_PORT", "5001"))
INTERNAL_PORT = PORT + 10  # openpilot's own service, reachable from this device only
MAX_RESTARTS_PER_DRIVE = 5
MAX_MEMORY_MB = 500
MAX_SYSTEM_MEMORY_PERCENT = int(os.environ.get("COMMAAUTO_MAX_MEMORY", "80"))  # openpilot disengages above 90
MAX_LOG_BYTES = 1024 * 1024
SHM = os.environ.get("COMMAAUTO_SHM", "/dev/shm")
INSTALLED = os.environ.get("COMMAAUTO_INSTALLED", "/data/commaauto_stream.py")
CONTINUE = os.environ.get("COMMAAUTO_CONTINUE", "/data/continue.sh")
STREAMING_FLAG = KEY_FILE + ".streaming"
BOOT_DELAY = float(os.environ.get("COMMAAUTO_BOOT_DELAY", "90"))
# openpilot's control loops, camera and car connection run on cores 3 to 7. What it runs on 0 to 2
# has real-time priority, so it always goes ahead of this.
SPARE_CORES = {0, 1, 2} & os.sched_getaffinity(0)

CAMERAS = {"road", "wideRoad"}
MICROPHONE = "rawAudioData"
ALLOWED_FILE = KEY_FILE + ".allowed"
PERMISSIONS = {"driver-camera": "driver camera", "microphone": "microphone"}
SERVICES = {
  "carControl", "carControlSP", "carOutput", "carParams", "carParamsSP", "carState", "carStateSP",
  "controlsState", "deviceState", "driverMonitoringState", "extrinsicsCalibration", "gpsLocation",
  "gpsLocationExternal", "gpsLocationSP", "liveCalibration", "liveMapDataSP", "liveParameters",
  "longitudinalPlan", "longitudinalPlanSP", "modelDataV2SP", "modelManagerSP", "modelV2",
  "narrowRoadCameraState", "navInstruction", "navRoute", "onroadEvents", "radarState",
  "roadCameraState", "selfdriveState", "selfdriveStateSP", "vehicleParameters",
}


class Unsupported(Exception):
  pass


# --- what the stream may contain ---

def read_permissions():
  """What the owner allowed with a command on this device. Anything unclear counts as not allowed."""
  try:
    with open(ALLOWED_FILE) as f:
      return frozenset(f.read().split()) & PERMISSIONS.keys()
  except (OSError, ValueError):
    return frozenset()


def restrict(body, allowed=frozenset()):
  cameras = CAMERAS | {"driver"} if "driver-camera" in allowed else CAMERAS
  services = SERVICES | {MICROPHONE} if "microphone" in allowed else SERVICES
  if not set(body.cameras) <= cameras:
    raise ValueError("that camera is not allowed on this device")
  body.bridge_services_in = []
  if getattr(body, "raw", False):
    raise ValueError("raw streaming is disabled on this device")
  body.bridge_services_out = [s for s in body.bridge_services_out if s in services]
  return body


def no_audio(*_args, **_kwargs):
  raise RuntimeError("audio streaming is disabled on this device")


# --- reading openpilot's messages without subscribing ---

def reader_slots():
  """The subscriber table is part of each queue's header, so its size decides where the data starts."""
  for relative in ("msgq_repo/msgq/msgq.h", "msgq/msgq.h"):
    try:
      with open(os.path.join(ROOT, relative)) as f:
        match = re.search(r"#define NUM_READERS (\d+)", f.read())
    except FileNotFoundError:
      continue
    if match and int(match.group(1)) in (15, 25):  # the two layouts this reader is tested with
      return int(match.group(1))
  raise Unsupported("the message format is not recognised")


class PassiveQueue:
  """Reads the newest message of a msgq queue from a read-only mapping. The writer cannot notice it."""

  def __init__(self, service, slots):
    self.path = os.path.join(SHM, f"msgq_{service}")
    self.header = (3 + 3 * slots) * 8
    self.view = None
    self.size = 0
    self.position = None

  def open(self):
    try:
      fd = os.open(self.path, os.O_RDONLY)
    except FileNotFoundError:
      return False
    try:
      total = os.fstat(fd).st_size
      if total <= self.header:
        return False
      self.view = mmap.mmap(fd, 0, flags=mmap.MAP_SHARED, prot=mmap.PROT_READ)
    finally:
      os.close(fd)
    self.size = total - self.header
    return True

  def write_position(self):
    packed = struct.unpack_from("<Q", self.view, 8)[0]
    return packed >> 32, packed & 0xFFFFFFFF

  def distance(self, start, end):
    return (end[0] - start[0]) * self.size + end[1] - start[1]

  def latest(self):
    messages = self.read(newest_only=True)
    return messages[0] if messages else None

  def read(self, newest_only=False):
    """Returns the messages written since the last call, or nothing if it fell too far behind."""
    if self.view is None and not self.open():
      return []
    end = self.write_position()
    position, self.position = self.position, end
    if position is None or position == end:
      return []
    # stay well clear of data the writer may be replacing
    safe = self.size * 3 // 4
    if not 0 < self.distance(position, end) < safe:
      return []
    found = []
    while position != end:
      cycle, offset = position
      if offset + 8 > self.size:
        return []
      length = struct.unpack_from("<q", self.view, self.header + offset)[0]
      if length == -1:
        position = (cycle + 1, 0)
        continue
      following = (offset + 8 + length + 7) & ~7
      if length <= 0 or following > self.size or self.distance((cycle, following), end) < 0:
        return []
      found.append((position, offset + 8, length))
      position = (cycle, following)
    if newest_only:
      found = found[-1:]
    messages = [self.view[self.header + offset:self.header + offset + length] for _, offset, length in found]
    return messages if found and self.distance(found[0][0], self.write_position()) < safe else []


def passive_sub_master(messaging, slots, services_allowed):
  """Builds a stand-in for messaging.SubMaster with the few members the streaming service uses."""

  class PassiveSubMaster:
    INTERVAL = 0.045  # CommaAuto draws 20 times a second, so faster services are thinned out

    def __init__(self, services, *_args, **_kwargs):
      self.queues = {s: PassiveQueue(s, slots) for s in services if s in services_allowed}
      self.updated = dict.fromkeys(self.queues, False)
      self.valid = dict.fromkeys(self.queues, False)
      self.logMonoTime = dict.fromkeys(self.queues, 0)
      self.data = {}
      self.next_update = 0.0

    def __getitem__(self, service):
      return self.data[service]

    def update(self, _timeout=0):
      self.updated = dict.fromkeys(self.queues, False)
      now = time.monotonic()
      if now < self.next_update:
        return
      self.next_update = now + self.INTERVAL
      for service, queue in self.queues.items():
        if service == MICROPHONE:
          self.update_microphone(queue)
          continue
        raw = queue.latest()
        if raw is None:
          continue
        try:
          event = messaging.log_from_bytes(raw)
          self.data[service] = getattr(event, service)
          self.valid[service], self.logMonoTime[service] = event.valid, event.logMonoTime
          self.updated[service] = True
        except Exception:
          continue  # half-written message; the next one is moments away

    def update_microphone(self, queue):
      """Unlike the other data, sound needs every message, and as text because it travels as JSON."""
      try:
        events = [messaging.log_from_bytes(raw) for raw in queue.read()]
        if events:
          sound = b"".join(bytes(event.rawAudioData.data) for event in events)
          self.data[MICROPHONE] = {"pcm16": base64.b64encode(sound).decode(), "sampleRate": events[-1].rawAudioData.sampleRate}
          self.valid[MICROPHONE], self.logMonoTime[MICROPHONE] = True, events[-1].logMonoTime
          self.updated[MICROPHONE] = True
      except Exception:
        pass

  return PassiveSubMaster


def isolate_messaging(messaging, slots, services_allowed):
  """Makes sure the streaming service can neither subscribe to nor publish openpilot's messages."""
  subscribe = messaging.sub_sock

  def video_only(endpoint, *args, **kwargs):
    if not endpoint.startswith("livestream"):
      raise RuntimeError(f"refusing to subscribe to {endpoint}")
    return subscribe(endpoint, *args, **kwargs)  # these queues belong to this script's own encoder

  def no_publishing(*_args, **_kwargs):
    raise RuntimeError("publishing is disabled")

  messaging.SubMaster = passive_sub_master(messaging, slots, services_allowed)
  messaging.sub_sock = video_only
  messaging.pub_sock = no_publishing


def load_webrtcd(allowed=frozenset()):
  """Imports openpilot's own streaming service and applies the limits in memory."""
  sys.path.insert(0, ROOT)
  try:
    webrtcd = importlib.import_module("openpilot.system.webrtc.webrtcd")
    video = importlib.import_module("openpilot.system.webrtc.device.video")
  except ImportError as e:
    raise Unsupported(f"cannot load the streaming service: {e}") from e

  original = getattr(webrtcd, "StreamRequestBody", None)
  cameras = getattr(getattr(video, "LiveStreamVideoStreamTrack", None), "camera_to_sock_mapping", None)
  if original is None or not isinstance(cameras, dict) or not CAMERAS <= set(cameras) or not hasattr(webrtcd, "webrtcd_thread"):
    raise Unsupported("the streaming service has changed")

  if not all(hasattr(webrtcd.messaging, name) for name in ("SubMaster", "sub_sock", "pub_sock", "log_from_bytes")):
    raise Unsupported("openpilot's messaging has changed")
  slots = reader_slots()
  # every copy these modules can reach: older versions load the same package under two names
  users = [m for name, m in sys.modules.items() if ".webrtc." in name]
  packages = [getattr(m, "messaging", None) for m in users]
  packages += [sys.modules.get(name) for name in ("cereal.messaging", "openpilot.cereal.messaging")]
  for package in {id(m): m for m in packages if m is not None and hasattr(m, "sub_sock")}.values():
    isolate_messaging(package, slots, SERVICES | {MICROPHONE} if "microphone" in allowed else SERVICES)

  webrtcd.StreamRequestBody = lambda *args, **kwargs: restrict(original(*args, **kwargs), allowed)
  for name in set(cameras) - (CAMERAS | {"driver"} if "driver-camera" in allowed else CAMERAS):
    del cameras[name]  # also blocks switching to it later in a session

  if find_file("system/webrtc/device/audio.py"):  # older versions open the microphone themselves; never let them
    audio = importlib.import_module("openpilot.system.webrtc.device.audio")
    audio.AudioInputStreamTrack = no_audio
    audio.AudioOutputSpeaker = no_audio
  return webrtcd


# --- access key ---

KEY_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"  # no 0/O or 1/I/L
AUTH_HEADER = "X-CommaAuto-Auth"
NONCE = re.compile(r"[0-9a-f]{32}")
MAX_BODY = 64 * 1024
MAX_CONNECTIONS = 8
REQUEST_DEADLINE = 10
MAX_NONCES = 10_000


def read_key():
  try:
    with open(KEY_FILE) as f:
      key = f.read().strip()
      return key if len(key) == 16 else None
  except FileNotFoundError:
    return None


def create_key():
  key = "".join(secrets.choice(KEY_ALPHABET) for _ in range(16))
  tmp = KEY_FILE + ".tmp"
  with os.fdopen(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
    f.write(key)
  os.replace(tmp, KEY_FILE)
  return key


def qr_modules(text):
  """Returns the QR code as rows of booleans, using whichever encoder this openpilot ships, or None."""
  try:
    import qrcode
    code = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_L, border=0)
    code.add_data(text)
    code.make(fit=True)
    return code.get_matrix()
  except Exception:
    pass
  try:
    sys.path.insert(0, ROOT)
    from openpilot.common import qrcode as own
    data = text.encode()
    version = next(v for v in range(1, 10) if 12 + len(data) * 8 <= own._capacity(v) * 8)
    return own._Qr(version, data).modules
  except Exception:
    return None


def print_qr(modules):
  width = len(modules) + 8
  blank = [False] * width
  rows = [blank] * 4 + [[False] * 4 + list(row) + [False] * 4 for row in modules] + [blank] * 4
  if len(rows) % 2:
    rows.append(blank)
  for top, bottom in zip(rows[::2], rows[1::2], strict=True):
    # two modules per character; explicit colours so it also scans in a dark terminal
    print("\033[30;107m" + "".join(" \u2584\u2580\u2588"[2 * a + b] for a, b in zip(top, bottom, strict=True)) + "\033[0m")


def print_key(key):
  modules = qr_modules(f"commaauto://pair?k={key}")
  if modules:
    print("Scan this with your phone's camera, or type the key in CommaAuto on the Connect tab:")
    print_qr(modules)
  else:
    print("Enter this key in CommaAuto on the Connect tab:")
  print(f"Access key: {'-'.join(key[i:i + 4] for i in range(0, 16, 4))}")
  print("Treat it like a password.")


def sign(key, *parts):
  """HMAC-SHA256 over length-prefixed parts, so no two different messages share a signature."""
  mac = hmac.new(key.encode(), digestmod="sha256")
  for part in parts:
    data = part if isinstance(part, bytes) else part.encode()
    mac.update(len(data).to_bytes(8, "big") + data)
  return mac.hexdigest()


class Gate:
  """Checks request signatures and refuses to accept the same one twice."""

  def __init__(self, key, allowed=frozenset()):
    self.key = key
    self.allowed = allowed
    self.session = secrets.token_hex(8)  # requests recorded on an earlier drive stop working
    self.lock = threading.Lock()
    self.seen = OrderedDict()

  def accept(self, header, method, target, body):
    """Returns the request's nonce, or None if it is not from a paired phone."""
    nonce, _, signature = (header or "").partition(":")
    if not NONCE.fullmatch(nonce) or not signature.isascii():
      return None
    if not hmac.compare_digest(signature, sign(self.key, "request", self.session, nonce, method, target, body)):
      return None
    with self.lock:
      if nonce in self.seen:
        return None
      self.seen[nonce] = True
      if len(self.seen) > MAX_NONCES:
        self.seen.popitem(last=False)
    return nonce


class GateHandler(BaseHTTPRequestHandler):
  protocol_version = "HTTP/1.1"
  timeout = 10
  gate = None

  def reply(self, status, body, headers=()):
    self.close_connection = True
    self.send_response(status)
    for name, value in (("Content-Length", str(len(body))), ("Connection", "close"), *headers):
      self.send_header(name, value)
    self.end_headers()
    self.wfile.write(body)

  def refuse(self):
    return self.reply(401, b'{"error":"key","message":"access key required"}', [(AUTH_HEADER, f"required:{self.gate.session}")])

  def forward(self, method, paths):
    # everything that needs no body comes first, so strangers cannot make this hold on to memory
    if self.path.partition("?")[0] not in paths:
      return self.reply(404, b"")
    if not NONCE.fullmatch((self.headers.get(AUTH_HEADER) or "").partition(":")[0]):
      return self.refuse()
    length = self.headers.get("Content-Length", "0")
    if not re.fullmatch(r"[0-9]{1,6}", length) or int(length) > MAX_BODY:
      return self.reply(413, b"")
    body = self.rfile.read(int(length))
    nonce = self.gate.accept(self.headers.get(AUTH_HEADER), method, self.path, body)
    if nonce is None:
      return self.refuse()
    self.deadline.cancel()  # the comma may take a while to answer a paired phone
    if self.path == "/commaauto":
      answer = json.dumps({"driverCamera": "driver-camera" in self.gate.allowed, "microphone": "microphone" in self.gate.allowed}).encode()
      signature = sign(self.gate.key, "response", nonce, "200", answer)
      return self.reply(200, answer, [("Content-Type", "application/json"), (AUTH_HEADER, signature)])
    try:
      upstream = http.client.HTTPConnection("127.0.0.1", INTERNAL_PORT, timeout=35)
      upstream.request(method, self.path, body, {"Content-Type": "application/json"})
      response = upstream.getresponse()
      status, answer = response.status, response.read()
      upstream.close()
    except OSError:
      status, answer = 503, b'{"error":"starting","message":"the comma is still starting its stream"}'
    signature = sign(self.gate.key, "response", nonce, str(status), answer)
    return self.reply(status, answer, [("Content-Type", "application/json"), (AUTH_HEADER, signature)])

  def setup(self):
    super().setup()
    # the socket timeout restarts with every byte, so also limit the whole request
    self.deadline = threading.Timer(REQUEST_DEADLINE, self.hang_up)
    self.deadline.daemon = True
    self.deadline.start()

  def finish(self):
    self.deadline.cancel()
    super().finish()

  def hang_up(self):
    try:
      self.connection.shutdown(socket.SHUT_RDWR)
    except OSError:
      pass

  def do_GET(self):
    self.forward("GET", ("/schema", "/commaauto"))

  def do_POST(self):
    self.forward("POST", ("/stream",))

  def log_message(self, *_args):
    pass


class GateServer(ThreadingHTTPServer):
  daemon_threads = True

  def __init__(self, *args):
    super().__init__(*args)
    self.free = threading.BoundedSemaphore(MAX_CONNECTIONS)

  def process_request(self, request, client_address):
    if not self.free.acquire(blocking=False):
      self.shutdown_request(request)
      return
    try:
      super().process_request(request, client_address)
    except Exception:
      self.free.release()
      raise

  def process_request_thread(self, request, client_address):
    try:
      super().process_request_thread(request, client_address)
    finally:
      self.free.release()

  def handle_error(self, *_args):
    pass  # a broken client is not worth a log entry


def start_gate(key, allowed=frozenset()):
  handler = type("Handler", (GateHandler,), {"gate": Gate(key, allowed)})
  server = GateServer(("0.0.0.0", PORT), handler)
  threading.Thread(target=server.serve_forever, daemon=True).start()
  return server


# --- helpers ---

def find_file(relative):
  for prefix in ("openpilot/", ""):
    path = os.path.join(ROOT, prefix + relative)
    if os.path.isfile(path):
      return path
  return None


def param_is_on(name):
  try:
    with open(os.path.join(PARAMS, name), "rb") as f:
      return f.read().strip() == b"1"
  except FileNotFoundError:
    return False


def car_state():
  """Returns "on", "off" or "unknown". IsOffroad is the one flag that every supported version writes."""
  try:
    with open(os.path.join(PARAMS, "IsOffroad"), "rb") as f:
      return {b"0": "on", b"1": "off"}.get(f.read().strip(), "unknown")
  except FileNotFoundError:
    return "unknown"


def refuse_unless_parked():
  if car_state() == "off":
    return False
  print("Turn the car off, wait for the comma's home screen, then try again.")
  return True


def running_pid():
  try:
    with open(PID_FILE) as f:
      pid = int(f.read())
    with open(f"/proc/{pid}/cmdline", "rb") as f:
      return pid if b"commaauto_stream.py" in f.read() else None
  except (FileNotFoundError, ProcessLookupError, ValueError):
    return None


def encoder_path():
  path = find_file("system/loggerd/encoderd")
  if path is None or not os.access(path, os.X_OK):
    raise Unsupported("the video encoder was not found")
  return path


def preflight():
  encoder_path()
  # load in a separate process: the check itself must not leave anything behind
  result = subprocess.run([sys.executable, os.path.abspath(__file__), "selftest"], capture_output=True, text=True, timeout=120)
  if result.returncode != 0:
    lines = (result.stdout + result.stderr).strip().splitlines()
    raise Unsupported(lines[-1] if lines else "the streaming service did not load")


def print_permissions():
  allowed = read_permissions()
  for name, label in PERMISSIONS.items():
    print(f"{label.capitalize()}: {'ON - paired phones can use it' if name in allowed else 'off'}")


def print_privacy_notes():
  notes = {
    "RecordFront": "The driver camera is RECORDED and uploaded to comma. To stop that, turn it off in the comma's Settings.",
    "RecordAudio": "The microphone is RECORDED with your drives. To stop that, turn it off in the comma's Settings.",
    "EnableCopyparty": "The copyparty file server is on. While the car is off, anyone on the Wi-Fi can download drives and edit openpilot.",
  }
  for name, note in notes.items():
    if param_is_on(name):
      print(f"PRIVACY: {note}")


# --- background program ---

def stop_children(children):
  for child in children:
    if child.poll() is None:
      child.terminate()
  for child in children:
    try:
      child.wait(timeout=5)
    except subprocess.TimeoutExpired:
      child.kill()
      child.wait()


def yield_to_openpilot(pid):
  """Takes real-time priority away from a child and keeps it off the CPU cores that drive the car.

  openpilot's encoder gives itself real-time priority on core 3, where openpilot talks to the car.
  That is right for openpilot's own recording, but this copy must only ever use spare time.
  """
  for task in os.listdir(f"/proc/{pid}/task"):
    tid = int(task)
    try:
      if os.sched_getscheduler(tid) != os.SCHED_OTHER:
        os.sched_setscheduler(tid, os.SCHED_OTHER, os.sched_param(0))
      if os.getpriority(os.PRIO_PROCESS, tid) != 19:
        os.setpriority(os.PRIO_PROCESS, tid, 19)
      if SPARE_CORES and os.sched_getaffinity(tid) != SPARE_CORES:
        os.sched_setaffinity(tid, SPARE_CORES)
    except ProcessLookupError:
      pass  # that thread just ended


def tie_to_parent():
  """Runs in a new child: if the supervisor dies for any reason, the child is killed too."""
  parent = os.getppid()
  ctypes.CDLL(None).prctl(1, signal.SIGKILL)  # PR_SET_PDEATHSIG
  if os.getppid() != parent or parent == 1:
    os._exit(1)


def first_to_go(pid):
  """If the comma runs out of memory, Linux ends this process before any of openpilot's."""
  with open(f"/proc/{pid}/oom_score_adj", "w") as f:
    f.write("1000")


def memory_mb(pid):
  with open(f"/proc/{pid}/status") as f:
    return int(re.search(r"^RssAnon:\s+(\d+) kB", f.read(), re.M).group(1)) // 1024


def memory_used_percent():
  """Memory use of the whole comma. openpilot disengages above 90%."""
  with open("/proc/meminfo") as f:
    info = dict(re.findall(r"^(\w+):\s+(\d+)", f.read(), re.M))
  return 100 - 100 * int(info["MemAvailable"]) // int(info["MemTotal"])


def set_streaming_flag(on):
  """Marks that a stream is running, so that a restart of the comma during a drive can be noticed."""
  if on:
    with open(STREAMING_FLAG, "w") as f:
      f.flush()
      os.fsync(f.fileno())
  elif os.path.exists(STREAMING_FLAG):
    os.remove(STREAMING_FLAG)


def supervise():
  """Streams while the car is on, using only spare CPU time."""
  stopping = False

  def request_stop(*_):
    nonlocal stopping
    stopping = True  # a plain flag: taking a lock in a signal handler can hang

  signal.signal(signal.SIGTERM, request_stop)
  yield_to_openpilot(os.getpid())
  first_to_go(os.getpid())

  encoder = encoder_path()
  commands = [
    ([encoder, "--stream"], os.path.dirname(encoder)),
    ([sys.executable, os.path.abspath(__file__), "serve"], ROOT),
  ]
  children = []
  restarts = 0
  quick_checks = 0
  allowed = read_permissions()

  def launch(command, cwd):
    child = subprocess.Popen(command, cwd=cwd, preexec_fn=tie_to_parent)
    first_to_go(child.pid)
    return child

  def stop_all():
    stop_children(children)
    children.clear()
    set_streaming_flag(False)

  try:
    while not stopping:
      if allowed != read_permissions():
        allowed = read_permissions()
        # Restarting the service drops anyone still watching or listening. The encoder does not read
        # the rules, so leave it alone rather than start it again during a drive.
        if len(children) == len(commands):
          stop_children(children[1:])
          children[1:] = [launch(*commands[1])]
      if car_state() != "on":
        if children:
          stop_all()
        restarts = 0
      elif memory_used_percent() > MAX_SYSTEM_MEMORY_PERCENT:
        if restarts <= MAX_RESTARTS_PER_DRIVE:
          print("memory is getting low, so streaming stays off for this drive", flush=True)
        stop_all()
        restarts = MAX_RESTARTS_PER_DRIVE + 1
      elif not children and restarts <= MAX_RESTARTS_PER_DRIVE:
        set_streaming_flag(True)
        for command, cwd in commands:
          children.append(launch(command, cwd))
        quick_checks = 200
      elif children:
        try:
          problem = "a streaming process stopped" if any(c.poll() is not None for c in children) else None
          if problem is None and sum(memory_mb(c.pid) for c in children) > MAX_MEMORY_MB:
            problem = "streaming used too much memory"
        except (FileNotFoundError, AttributeError):
          problem = "a streaming process stopped"
        if problem:
          print(problem, flush=True)
          stop_all()
          restarts += 1
          time.sleep(5)
      try:
        for child in children:
          yield_to_openpilot(child.pid)
      except FileNotFoundError:
        pass  # a child just ended; the next round notices
      except PermissionError as e:
        # never keep running at a priority that could compete with driving
        raise SystemExit(f"cannot lower the stream's priority: {e}") from e
      if os.fstat(1).st_size > MAX_LOG_BYTES:
        os.ftruncate(1, 0)
      # check often at first, because the encoder raises its priority as it starts
      time.sleep(0.05 if quick_checks > 0 else 1)
      quick_checks = max(0, quick_checks - 1)
  finally:
    stop_all()


def serve():
  key = read_key()
  if key is None:
    raise Unsupported("the access key is missing; run start again")
  allowed = read_permissions()  # fixed for the life of this process; supervise() restarts it on a change
  webrtcd = load_webrtcd(allowed)
  start_gate(key, allowed)
  arg_count = webrtcd.webrtcd_thread.__code__.co_argcount
  webrtcd.webrtcd_thread(*("127.0.0.1", INTERNAL_PORT, False)[:arg_count])


# --- commands ---

def start():
  if running_pid():
    print("Already streaming.")
    print_key(read_key() or "?" * 16)
    return 0
  if refuse_unless_parked():
    return 1
  preflight()
  if refuse_unless_parked():  # the check above takes a while, and the car may have been started
    return 1
  key = read_key() or create_key()
  if os.path.exists(STREAMING_FLAG):
    print("Note: the comma restarted while it was streaming last time. If that was not you, stop using this.")
    set_streaming_flag(False)
  with open(LOG_FILE, "ab") as log:
    process = subprocess.Popen(
      [sys.executable, os.path.abspath(__file__), "supervise"],
      stdin=subprocess.DEVNULL, stdout=log, stderr=log, start_new_session=True,
    )
  with open(PID_FILE, "w") as f:
    f.write(str(process.pid))
  print("Ready. CommaAuto can connect whenever the car is on, until the comma reboots.")
  print_key(key)
  print_permissions()
  print_privacy_notes()
  return 0


def stop():
  pid = running_pid()
  if pid is None:
    print("Not streaming.")
    return 0
  os.kill(pid, signal.SIGTERM)
  for _ in range(150):
    if running_pid() is None:
      print("Stopped.")
      return 0
    time.sleep(0.1)
  print("It did not stop. Reboot the comma to stop it.")
  return 1


def check():
  preflight()
  print("This version is supported. Nothing was started or changed.")
  print_privacy_notes()
  return 0


def write_permissions(allowed):
  if allowed:
    tmp = ALLOWED_FILE + ".tmp"
    with os.fdopen(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
      f.write("\n".join(sorted(allowed)))
      f.flush()
      os.fsync(f.fileno())
    os.replace(tmp, ALLOWED_FILE)
  elif os.path.exists(ALLOWED_FILE):
    os.remove(ALLOWED_FILE)
  # reach the disk now, so that cutting the power cannot bring an old permission back
  directory = os.open(os.path.dirname(ALLOWED_FILE), os.O_RDONLY)
  try:
    os.fsync(directory)
  finally:
    os.close(directory)


def set_permission(name, setting):
  if setting not in ("on", "off"):
    print(f"Use: {name} on, or {name} off")
    return 2
  if setting == "on" and refuse_unless_parked():
    return 1
  allowed = read_permissions() - {name} | ({name} if setting == "on" else set())
  try:
    write_permissions(allowed)
  except OSError as e:
    if setting == "on":
      raise
    write_permissions(frozenset())  # deleting works even on a full disk
    print(f"Could not save the change ({e}), so both were turned off.")
  print_permissions()
  if setting == "on":
    print(f"This stays on until you run: {name} off")
  return 0


def newkey():
  was_running = running_pid() is not None
  if was_running and stop() != 0:
    return 1
  print_key(create_key())
  if was_running:
    print("Streaming was stopped. Run start again.")
  return 0


def status():
  print("Streaming is ready." if running_pid() else "Not streaming.")
  if startup_lines()[1]:
    paused = os.path.exists(STREAMING_FLAG) and not running_pid()
    print("Autostart is paused: the comma restarted while streaming." if paused else "Autostart is on.")
  print_permissions()
  return 0


STARTUP_LINE = "(python3 {} boot > /dev/null 2>&1 &)  # CommaAuto autostart\n"


def startup_lines():
  """Returns continue.sh without our line, and whether our line was there."""
  try:
    with open(CONTINUE) as f:
      lines = f.readlines()
  except FileNotFoundError:
    return None, False
  rest = [line for line in lines if "# CommaAuto autostart" not in line]
  return rest, len(rest) != len(lines)


def is_standard(lines):
  """True for the plain startup file that openpilot and sunnypilot install."""
  plain = [line.strip() for line in lines if line.strip()]
  return len(plain) == 3 and plain[0].startswith("#!/usr/bin/") and plain[1:] == ["cd /data/openpilot", "exec ./launch_openpilot.sh"]


def write_startup_file(lines):
  tmp = CONTINUE + ".commaauto"
  with open(tmp, "w") as f:
    f.writelines(lines)
    f.flush()
    os.fsync(f.fileno())
  shutil.copymode(CONTINUE, tmp)
  # never put a startup file in place that the shell cannot read
  if subprocess.run(["bash", "-n", tmp], check=False).returncode != 0:
    os.remove(tmp)
    raise Unsupported("could not write the startup file")
  os.replace(tmp, CONTINUE)


def autostart(setting):
  if setting not in ("on", "off"):
    print("Use: autostart on, or autostart off")
    return 2
  if refuse_unless_parked():
    return 1
  lines, was_on = startup_lines()
  if setting == "off":
    if was_on:
      write_startup_file(lines)
    was_running = running_pid() is not None
    if was_running and stop() != 0:
      return 1
    for path in (INSTALLED, STREAMING_FLAG):
      if os.path.exists(path):
        os.remove(path)
    print("Autostart is off, and streaming was stopped." if was_running else "Autostart is off.")
    return 0
  if lines is None or not is_standard(lines):
    print(f"Not changed: {CONTINUE} is not the standard startup file. You can still use 'start' after each reboot.")
    return 1
  preflight()
  if refuse_unless_parked():
    return 1
  if read_key() is None:
    print("Run start first and pair your phone, then turn autostart on.")
    return 1
  if os.path.abspath(__file__) != INSTALLED:
    shutil.copyfile(os.path.abspath(__file__), INSTALLED)
  set_streaming_flag(False)
  at = next(i for i, line in enumerate(lines) if line.strip().startswith("exec "))
  write_startup_file(lines[:at] + [STARTUP_LINE.format(INSTALLED)] + lines[at:])
  print("Autostart is on. The stream will be ready about two minutes after the comma boots.")
  return 0


def boot():
  """Started by continue.sh. Whatever goes wrong here, openpilot has already been left alone."""
  os.setsid()
  log = os.open(LOG_FILE, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
  os.dup2(log, 1)
  os.dup2(log, 2)
  if os.path.exists(STREAMING_FLAG):
    print("The comma restarted while it was streaming, so autostart stayed off. Run start to use it again.", flush=True)
    return
  with open(PID_FILE, "w") as f:
    f.write(str(os.getpid()))
  yield_to_openpilot(os.getpid())
  time.sleep(BOOT_DELAY)  # let openpilot finish starting first
  preflight()
  supervise()


def main(command):
  internal = {"selftest": load_webrtcd, "serve": serve, "supervise": supervise, "boot": boot}
  public = {"check": check, "start": start, "stop": stop, "status": status, "newkey": newkey}
  if command in internal:
    internal[command]()
    return 0
  if command == "autostart":
    return autostart(sys.argv[2] if len(sys.argv) > 2 else "")
  if command in PERMISSIONS:
    return set_permission(command, sys.argv[2] if len(sys.argv) > 2 else "")
  if command in public:
    return public[command]()
  print(__doc__)
  return 2


if __name__ == "__main__":
  try:
    sys.exit(main(sys.argv[1] if len(sys.argv) > 1 else ""))
  except Unsupported as e:
    print(f"Not started: this openpilot version is not supported ({e}).")
    sys.exit(1)
