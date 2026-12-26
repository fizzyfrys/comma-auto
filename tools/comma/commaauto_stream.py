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
    python3 /tmp/commaauto_stream.py network auto on     experimental: the comma broadcasts a private Wi-Fi
                                                     network for each drive ("auto off" to stop)
    python3 /tmp/commaauto_stream.py network on      turn that network on now ("off", "status")
    python3 /tmp/commaauto_stream.py cable on        experimental: let a phone connect with a USB cable ("off" to stop)
    python3 /tmp/commaauto_stream.py bluetooth on    experimental: send stats over Bluetooth, never video ("off" to stop)

How it stays out of openpilot's way:
  - It edits no openpilot files, and runs outside openpilot, so a crash in it cannot make
    openpilot disengage.
  - It reads openpilot's messages through a read-only view of memory. It never subscribes:
    openpilot has a fixed number of subscriber slots, and taking one can disrupt driving.
  - It uses only spare CPU time, has a memory limit, and is first to go if memory runs out.
  - If the comma gets hot, it stops for the rest of the drive, before openpilot has to.

It keeps the access key in /data/commaauto.key, and a small file beside it if you allow the
driver camera or microphone, or use the private network, the cable or Bluetooth. "autostart on" also keeps a copy of
this script in /data and adds one line to /data/continue.sh, the comma's startup file.

Only phones that have the access key can connect. The key itself is never sent: each side
signs its messages with it, which also protects the keys that encrypt the video. Even then:
  - the driver camera and the microphone are refused, unless you allowed them with the commands
    above. That can only be done here on the comma, never from a phone or over the network.
  - a phone can pick the camera and picture quality, nothing else
  - only the data CommaAuto displays

The private network lets a phone connect straight to the comma, with no phone hotspot and no mobile
data. It has its own name and random password. It is off after a reboot, and nothing of it stays in
the comma's Wi-Fi settings once it is turned off. The built-in hotspot and your saved networks are not changed.
  - The comma has one Wi-Fi radio, so it leaves your home Wi-Fi while this network is on.
  - "network auto on" turns it on when the car starts, and off once the car has been off for 5
    minutes. It works while streaming is ready, so turn on autostart as well to keep it after a reboot.
  - Phones on it still need the access key.

The USB cable works with the phone's USB tethering, on the comma's spare USB port. This script gives the cable
an address and blocks everything the comma itself tries to send through it, so its uploads cannot use the
phone's mobile data. The block is there before the cable gets an address. If it cannot be made, the cable is
turned off instead. All of this is gone after a reboot.
  - It works only while streaming is ready. Without it, some versions use the cable for the internet by themselves.
    With "autostart on" the block is also there while autostart waits, is paused or could not start.

Bluetooth works only where the comma's own system has it, and only while sunnypilot's own Bluetooth is off. It runs
while the car is on. One phone at a time gets the stats, after it proved that it has the access key, and they are
encrypted. The phone cannot send anything but that proof. Afterwards the radio is put back as it was.
"""
import base64
import ctypes
import fcntl
import hashlib
import hmac
import http.client
import importlib
import json
import math
import mmap
import os
import re
import secrets
import select
import shutil
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
from collections import OrderedDict
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = os.environ.get("COMMAAUTO_ROOT", "/data/openpilot")
PARAMS = os.environ.get("COMMAAUTO_PARAMS", "/data/params/d")
RUN_DIR = os.environ.get("COMMAAUTO_RUN", "/tmp")
PID_FILE = os.path.join(RUN_DIR, "commaauto_stream.pid")
LOG_FILE = os.path.join(RUN_DIR, "commaauto_stream.log")
HASH_FILE = os.path.join(RUN_DIR, "commaauto_stream.sha256")  # of the script that is running
WAITING_FILE = os.path.join(RUN_DIR, "commaauto_stream.waiting")  # why autostart has not started streaming
GUARD_FILE = os.path.join(RUN_DIR, "commaauto_stream.guard")  # the process that only guards the cable
HOT_FILE = os.path.join(RUN_DIR, "commaauto_stream.hot")  # exists while streaming is off because of heat
KEY_FILE = os.environ.get("COMMAAUTO_KEY", "/data/commaauto.key")
PORT = int(os.environ.get("COMMAAUTO_PORT", "5001"))
INTERNAL_PORT = PORT + 10  # openpilot's own service, reachable from this device only
MAX_RESTARTS_PER_DRIVE = 5
MAX_MEMORY_MB = 500
MAX_SYSTEM_MEMORY_PERCENT = int(os.environ.get("COMMAAUTO_MAX_MEMORY", "80"))  # openpilot disengages above 90
MAX_TEMPERATURE = 90  # openpilot disengages above 96 C, or 100 C on the comma four
HOT_SECONDS = float(os.environ.get("COMMAAUTO_HOT_SECONDS", "5"))
TOO_HOT = 75  # exit code of the streaming service
MAX_LOG_BYTES = 1024 * 1024
SHM = os.environ.get("COMMAAUTO_SHM", "/dev/shm")
INSTALLED = os.environ.get("COMMAAUTO_INSTALLED", "/data/commaauto_stream.py")
CONTINUE = os.environ.get("COMMAAUTO_CONTINUE", "/data/continue.sh")
STREAMING_FLAG = KEY_FILE + ".streaming"
NETWORK_AUTO_FILE = KEY_FILE + ".network-auto"  # exists while the automatic network is allowed
NETWORK_MARKER = os.path.join(RUN_DIR, "commaauto_stream.network")  # which network the automatic switch turned on
NETWORK_DELAY = float(os.environ.get("COMMAAUTO_NETWORK_DELAY", "3"))
NETWORK_OFF_AFTER = float(os.environ.get("COMMAAUTO_NETWORK_OFF_AFTER", "300"))
NETWORK_RETRY = float(os.environ.get("COMMAAUTO_NETWORK_RETRY", "60"))
NETWORK_MAX_TRIES = 3
NETWORK_HELPER_LIMIT = float(os.environ.get("COMMAAUTO_NETWORK_LIMIT", "90"))  # longer than all its own timeouts together
NETWORK_FILE = KEY_FILE + ".network"  # name and password of the private network
NETWORK_AUTO_FILE = KEY_FILE + ".network-auto"  # exists while it may turn itself on for drives
NETWORK_ADDRESS = "192.168.43.1"
CABLE_FILE = KEY_FILE + ".cable"  # exists while phones may connect with a USB cable
CABLE_RETRY = float(os.environ.get("COMMAAUTO_CABLE_RETRY", "10"))
CABLE_MAX_TRIES = 5
INTERFACES = os.environ.get("COMMAAUTO_INTERFACES", "/sys/class/net")
BLUETOOTH_FILE = KEY_FILE + ".bluetooth"  # exists while stats may go over Bluetooth
BLUETOOTH_FOUND = KEY_FILE + ".bluetooth-found"  # how the radio was before; exists while it is in use
BLUETOOTH_LOCK = os.path.join(RUN_DIR, "commaauto_stream.bluetooth")
BLUETOOTH_RETRY = float(os.environ.get("COMMAAUTO_BLUETOOTH_RETRY", "30"))
BLUETOOTH_START_LIMIT = float(os.environ.get("COMMAAUTO_BLUETOOTH_LIMIT", "45"))
BLUETOOTH_MAX_TRIES = 3
SYSTEM = os.environ.get("COMMAAUTO_SYSTEM", "/")
BOOT_DELAY = float(os.environ.get("COMMAAUTO_BOOT_DELAY", "90"))
BOOT_RETRY = float(os.environ.get("COMMAAUTO_BOOT_RETRY", "60"))
BOOT_MAX_TRIES = int(os.environ.get("COMMAAUTO_BOOT_TRIES", "45"))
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


class NetworkError(Exception):
  """Its text is shown and logged, so it must never hold the password."""


class Thinned(str):
  """The name of a service that is sent less often, because nobody watches video next to it."""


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
  # sound is the exception: it needs every message in time
  name = Thinned if not body.cameras and MICROPHONE not in body.bridge_services_out else str
  body.bridge_services_out = [name(s) for s in body.bridge_services_out if s in services]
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


def queue_path(service):
  path = os.path.join(SHM, f"msgq_{service}")
  return path if os.path.exists(path) else os.path.join(SHM, service)  # the name in openpilot release3


class PassiveQueue:
  """Reads the newest message of a msgq queue from a read-only mapping. The writer cannot notice it."""

  def __init__(self, service, slots):
    self.service = service
    self.header = (3 + 3 * slots) * 8
    self.view = None
    self.size = 0
    self.position = None

  def open(self):
    try:
      fd = os.open(queue_path(self.service), os.O_RDONLY)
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
    THINNED_INTERVAL = 0.195  # five times a second is enough for stats without video

    def __init__(self, services, *_args, **_kwargs):
      self.queues = {s: PassiveQueue(s, slots) for s in services if s in services_allowed}
      self.updated = dict.fromkeys(self.queues, False)
      self.valid = dict.fromkeys(self.queues, False)
      self.logMonoTime = dict.fromkeys(self.queues, 0)
      self.data = {}
      self.next_update = 0.0
      self.interval = self.THINNED_INTERVAL if any(isinstance(s, Thinned) for s in services) else self.INTERVAL

    def __getitem__(self, service):
      message = self.data[service]
      if service in ("carParams", "carControlSP"):
        # The raw bytes in these can't be sent as JSON: the whole update would be lost. The VIN is nobody's business.
        return {k: v for k, v in message.to_dict().items() if k not in ("carFw", "carVin", "params")}
      return message

    def update(self, _timeout=0):
      self.updated = dict.fromkeys(self.queues, False)
      now = time.monotonic()
      if now < self.next_update:
        return
      self.next_update = now + self.interval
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
  default_route_ip = getattr(webrtcd, "_default_route_ip", None)
  if default_route_ip:  # newer versions would send the stream out over the comma's SIM instead of back to the phone
    webrtcd._default_route_ip = lambda: GateHandler.reached_at or default_route_ip()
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


def print_key(key, network=None):
  link = f"commaauto://pair?k={key}" + (f"&n={network[0]}&p={network[1]}" if network else "")
  modules = qr_modules(link)
  if modules:
    print("Scan this with your phone's camera, or type the key in CommaAuto on the Device tab:")
    print_qr(modules)
  else:
    print("Enter this key in CommaAuto on the Device tab:")
  print(f"Access key: {'-'.join(key[i:i + 4] for i in range(0, 16, 4))}")
  if network:
    print(f"Network name: {network[0]}")
    print(f"Network password: {network[1]}")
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
  reached_at = None  # the comma's address on the network that the last paired phone came from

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
    GateHandler.reached_at = self.connection.getsockname()[0]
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


def running_pid(path=PID_FILE):
  try:
    with open(path) as f:
      pid = int(f.read())
    with open(f"/proc/{pid}/cmdline", "rb") as f:
      return pid if b"commaauto_stream.py" in f.read() else None
  except (FileNotFoundError, ProcessLookupError, ValueError):
    return None


def script_hash():
  with open(__file__, "rb") as f:
    return hashlib.sha256(f.read()).hexdigest()


def remember_running(pid):
  with open(PID_FILE, "w") as f:
    f.write(str(pid))
  with open(HASH_FILE, "w") as f:
    f.write(script_hash())


def read_note(path):
  """Returns what a small file in RUN_DIR says, or nothing if it is not there."""
  try:
    with open(path) as f:
      return f.read()
  except FileNotFoundError:
    return ""


def discard(path):
  try:
    os.remove(path)
  except FileNotFoundError:
    pass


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


# --- a private network just for CommaAuto ---

def read_network():
  """Returns the name and password of the private network, or None before it was first used."""
  try:
    with open(NETWORK_FILE) as f:
      name, password = f.read().split("\n")
      return (name, password) if name.startswith("CommaAuto-") and len(password) == 16 else None
  except (OSError, ValueError):
    return None


def create_network():
  name = "CommaAuto-" + "".join(secrets.choice(KEY_ALPHABET) for _ in range(4))
  password = "".join(secrets.choice(KEY_ALPHABET) for _ in range(16))
  save_choice(NETWORK_FILE, f"{name}\n{password}")
  return name, password


class PrivateNetwork:
  """A Wi-Fi network made with NetworkManager, in the way openpilot makes its hotspot, but separate from it.

  It is made as a temporary one, but openpilot saves every Wi-Fi connection it sees. So this also deletes
  the saved copy, and copies left behind by a power cut.
  """
  ID = "CommaAuto"
  BUS = "org.freedesktop.NetworkManager"
  PATH = "/org/freedesktop/NetworkManager"
  ACTIVATED, FINISHED = 2, 4

  def __init__(self):
    try:
      import jeepney
      from jeepney.io.blocking import open_dbus_connection
    except ImportError:
      raise NetworkError("this version of openpilot is not supported") from None
    self.jeepney = jeepney
    try:
      self.bus = open_dbus_connection(bus="SYSTEM")
    except Exception:
      raise NetworkError("the comma's network service did not answer") from None

  def call(self, path, interface, method, signature=None, body=(), timeout=5):
    address = self.jeepney.DBusAddress(path, bus_name=self.BUS, interface=interface)
    try:
      reply = self.bus.send_and_get_reply(self.jeepney.new_method_call(address, method, signature, body), timeout=timeout)
    except Exception:
      raise NetworkError("the comma's network service did not answer") from None
    if reply.header.message_type == self.jeepney.MessageType.error:
      raise NetworkError("the comma's network service refused")  # its own text could quote the settings
    return reply.body

  def get(self, path, interface, name):
    return self.call(path, "org.freedesktop.DBus.Properties", "Get", "ss", (interface, name))[0][1]

  def active(self):
    """Returns NetworkManager's name for the running private network, which is new every time, or None."""
    for path in self.get(self.PATH, self.BUS, "ActiveConnections"):
      try:
        if self.get(path, self.BUS + ".Connection.Active", "Id") == self.ID:
          return path
      except NetworkError:
        continue  # it ended in the meantime
    return None

  def state(self, path):
    return self.get(path, self.BUS + ".Connection.Active", "State")

  def is_wanted(self):
    return self.active() is not None

  def is_on(self):
    path = self.active()
    return path is not None and self.state(path) == self.ACTIVATED

  identity = active

  def delete_saved(self):
    """Deletes saved copies of this network, and nothing that could be anything else."""
    settings = self.BUS + ".Settings"
    for path in self.call(self.PATH + "/Settings", settings, "ListConnections")[0]:
      try:
        saved = self.call(path, settings + ".Connection", "GetSettings")[0]
        ours = (saved["connection"]["id"][1] == self.ID and saved["802-11-wireless"]["mode"][1] == "ap" and
                bytes(saved["802-11-wireless"]["ssid"][1]).startswith(b"CommaAuto-"))
        if ours:
          self.call(path, settings + ".Connection", "Delete")
      except (NetworkError, KeyError, IndexError, TypeError):
        continue  # not a Wi-Fi network, or already gone

  def builtin_hotspot_is_on(self):
    for path in self.get(self.PATH, self.BUS, "ActiveConnections"):
      try:
        if self.get(path, self.BUS + ".Connection.Active", "Id") == "Hotspot":
          return True
      except NetworkError:
        continue
    return False

  def turn_on(self):
    if self.builtin_hotspot_is_on():
      raise NetworkError("the comma's own hotspot is on, so it was left alone")
    self.delete_saved()
    name, password = read_network() or create_network()
    profile = {
      "connection": {"type": ("s", "802-11-wireless"), "id": ("s", self.ID), "autoconnect": ("b", False), "interface-name": ("s", "wlan0")},
      "802-11-wireless": {"mode": ("s", "ap"), "band": ("s", "bg"), "ssid": ("ay", name.encode())},
      "802-11-wireless-security": {
        "key-mgmt": ("s", "wpa-psk"), "proto": ("as", ["rsn"]), "pairwise": ("as", ["ccmp"]), "group": ("as", ["ccmp"]), "psk": ("s", password),
      },
      # "shared" is what gives phones an address. Internet sharing is turned off again below.
      "ipv4": {
        "method": ("s", "shared"), "never-default": ("b", True),
        "address-data": ("aa{sv}", [{"address": ("s", NETWORK_ADDRESS), "prefix": ("u", 24)}]),
      },
      "ipv6": {"method": ("s", "ignore")},
    }
    device = self.call(self.PATH, self.BUS, "GetDeviceByIpIface", "s", ("wlan0",))[0]
    # volatile: NetworkManager itself does not save it, and forgets it once it is turned off
    self.finish_turning_on(self.call(self.PATH, self.BUS, "AddAndActivateConnection2", "a{sa{sv}}ooa{sv}",
                                     (profile, device, "/", {"persist": ("s", "volatile")}), timeout=15)[1])

  def finish_turning_on(self, path):
    end = time.monotonic() + 25
    while time.monotonic() < end:
      try:
        state = self.state(path)
      except NetworkError:
        break  # it failed and was forgotten
      if state == self.ACTIVATED:
        self.stop_internet_sharing()
        return
      if state >= self.FINISHED:
        break
      time.sleep(0.5)
    if self.is_wanted():
      self.turn_off()
    raise NetworkError("the private network did not start")

  @staticmethod
  def stop_internet_sharing():
    try:  # openpilot turns sharing off for its own hotspot like this
      done = subprocess.run(["sudo", "-n", "sysctl", "net.ipv4.ip_forward=0"], stdin=subprocess.DEVNULL, capture_output=True, timeout=5, check=False)
      if done.returncode == 0:
        return
    except (OSError, subprocess.TimeoutExpired):
      pass
    print("the private network is on, but the comma may share its internet with paired phones", flush=True)

  def turn_off(self):
    path = self.active()
    if path is not None:
      self.call(self.PATH, self.BUS, "DeactivateConnection", "o", (path,), timeout=15)
    self.delete_saved()


def automatic_network():
  return os.path.exists(NETWORK_AUTO_FILE)


PENDING = "pending"


def read_marker():
  try:
    with open(NETWORK_MARKER) as f:
      return f.read().strip() or None
  except (OSError, ValueError):
    return None


def clear_marker():
  if os.path.exists(NETWORK_MARKER):
    os.remove(NETWORK_MARKER)


def write_marker(text):
  with open(NETWORK_MARKER, "w") as f:
    f.write(text)


def automatic_on():
  network = PrivateNetwork()
  if not network.is_wanted():
    if car_state() != "on":
      raise NetworkError("the car was turned off")
    # noted before switching: if the answer is late or never comes, the network is still known to be ours
    write_marker(PENDING)
    network.turn_on()
  elif read_marker() == PENDING:
    network.finish_turning_on(network.identity())  # the last try got no answer, but it did come up
  identity = network.identity()
  if not identity:
    raise NetworkError("the private network could not be recognised")
  if read_marker() == PENDING:
    write_marker(identity)
  elif read_marker() != identity:
    clear_marker()  # the owner turned this one on


def automatic_off():
  network = PrivateNetwork()
  # a different one means that the owner has switched it since, so it is no longer ours to turn off
  if network.is_wanted() and read_marker() in (PENDING, network.identity()):
    if car_state() != "off":
      raise NetworkError("the car was started")
    network.turn_off()
  clear_marker()


def manual_switch(on):
  time.sleep(NETWORK_DELAY)  # the message about it has to arrive before the connection drops
  if car_state() != "off":
    raise NetworkError("the car was started, so the network was left as it was")
  network = PrivateNetwork()
  if on and not network.is_wanted():
    network.turn_on()
  elif not on:
    network.turn_off()
  clear_marker()


def network_helper():
  """Runs in its own process, because the comma's network service can take long or hang."""
  jobs = {"auto-on": automatic_on, "auto-off": automatic_off, "on": lambda: manual_switch(True), "off": lambda: manual_switch(False)}
  try:
    yield_to_openpilot(os.getpid())
    jobs[sys.argv[2]]()
  except Exception as e:
    if "quiet" not in sys.argv:
      print(f"network: {e if isinstance(e, NetworkError) else type(e).__name__}", flush=True)
    raise SystemExit(1) from None


def start_network_helper(*args, **kwargs):
  # its own session, so that it survives a dropped SSH connection and can be ended together with nmcli
  return subprocess.Popen([sys.executable, os.path.abspath(__file__), "network-helper", *args],
                          stdin=subprocess.DEVNULL, start_new_session=True, **kwargs)


class AutomaticNetwork:
  """Decides when to switch, and leaves the switching to a helper so that the supervisor never waits for it."""

  def __init__(self):
    self.helper = None
    self.deadline = 0.0
    self.job = None
    self.tries = 0
    self.next_try = 0.0
    self.off_since = None
    self.logged = False

  def step(self, car):
    try:
      self.decide(car, time.monotonic())
    except Exception as e:
      self.log(f"network: {type(e).__name__}")

  def log(self, message):
    if not self.logged:
      print(message, flush=True)
    self.logged = True

  def decide(self, car, now):
    if car != "off":
      self.off_since = None
    elif self.off_since is None:
      self.off_since = now
    if self.helper is not None:
      self.check_helper(now)
      return
    if self.job == {"on": "auto-off", "off": "auto-on"}.get(car):
      self.job = None  # every drive, and every stop, starts afresh
    if car == "on" and automatic_network():
      self.run("auto-on", now)
    elif car == "off":
      if now - self.off_since >= NETWORK_OFF_AFTER and os.path.exists(NETWORK_MARKER):
        self.run("auto-off", now)

  def run(self, job, now):
    if job != self.job:
      self.job, self.tries, self.next_try = job, 0, now
      if job == "auto-on":
        self.logged = False
    if self.tries >= NETWORK_MAX_TRIES or now < self.next_try:
      return
    self.tries += 1
    self.next_try = now + NETWORK_RETRY
    self.deadline = now + NETWORK_HELPER_LIMIT
    self.helper = start_network_helper(job, *(["quiet"] if self.logged else []))

  def check_helper(self, now):
    result = self.helper.poll()
    if result is None:
      if now > self.deadline:
        self.deadline = now + NETWORK_HELPER_LIMIT
        self.log("network: the comma's network service hangs")
        os.killpg(self.helper.pid, signal.SIGKILL)  # do not wait for it: a stuck process may not end
      return
    self.helper = None
    if result == 0:
      self.tries = NETWORK_MAX_TRIES  # once per drive, so a network that the owner turns off stays off
    else:
      self.logged = True


# --- a USB cable to the phone ---

CABLE = "commaauto0"  # its own name, so that these rules can never touch anything else, and nothing else sets it up
PHONE_DRIVERS = {"rndis_host", "cdc_ncm", "cdc_ether", "cdc_eem"}
CABLE_RULES = [  # the comma may answer the phone, but never start anything over the cable
  ["OUTPUT", "-o", CABLE, "-m", "conntrack", "!", "--ctstate", "ESTABLISHED", "-j", "DROP"],
  ["FORWARD", "-o", CABLE, "-j", "DROP"],
  ["FORWARD", "-i", CABLE, "-j", "DROP"],
]


def cable_allowed():
  return os.path.exists(CABLE_FILE)


def phone_interface():
  """Returns the name and number of the network a phone offers over USB, or None. Adapters are left alone."""
  try:
    names = sorted(os.listdir(INTERFACES))
  except OSError:
    return None
  for name in names:
    try:
      if os.path.basename(os.readlink(os.path.join(INTERFACES, name, "device/driver"))) in PHONE_DRIVERS:
        with open(os.path.join(INTERFACES, name, "ifindex")) as f:
          return name, int(f.read())
    except (OSError, ValueError):
      continue  # not a USB device, or it was just unplugged
  return None


def dhcp_message(kind, transaction, mac, options=()):
  """A DHCP request as a whole IP packet, because the comma has no address to send from yet."""
  body = struct.pack("!4B4s2H16x16s192x4s", 1, 1, 6, 0, transaction, 1, 0x8000, mac, b"\x63\x82\x53\x63")
  for code, data in ((53, bytes([kind])), *options, (55, bytes([1]))):  # asks for the netmask only: no router, no names
    body += bytes([code, len(data)]) + data
  body = (body + b"\xff").ljust(300, b"\0")
  udp = struct.pack("!4H", 68, 67, 8 + len(body), 0) + body
  header = struct.pack("!2B3H2BH4s4s", 0x45, 0, 20 + len(udp), 0, 0, 64, 17, 0, bytes(4), b"\xff" * 4)
  checksum = 0xffff - sum(struct.unpack("!10H", header)) % 0xffff
  return header[:10] + struct.pack("!H", checksum) + header[12:] + udp


def read_dhcp(packet, transaction):
  """Returns the kind, the offered address and the options of an answer to us, or None."""
  if len(packet) < 28 or packet[0] >> 4 != 4 or packet[9] != 17:
    return None
  udp = packet[(packet[0] & 15) * 4:]
  body = udp[8:]
  if udp[2:4] != b"\0\x44" or len(body) < 241 or body[0] != 2 or body[4:8] != transaction or body[236:240] != b"\x63\x82\x53\x63":
    return None
  options, at = {}, 240
  while at + 1 < len(body) and body[at] != 255:
    if body[at] == 0:
      at += 1
      continue
    options[body[at]] = body[at + 2:at + 2 + body[at + 1]]
    at += 2 + body[at + 1]
  return (options.get(53) or b"\0")[0], body[16:20], options


def ask_phone_for_address(name):
  """Returns the address and prefix length the phone gives us.

  shortcut: the address is never renewed. The comma is the only device on the cable, and plugging it in again
  asks again. Renew it if a phone ever hands out the address twice.
  """
  offer, request, answer = 1, 3, 5
  with open(os.path.join(INTERFACES, name, "address")) as f:
    mac = bytes.fromhex(f.read().strip().replace(":", ""))
  transaction = secrets.token_bytes(4)
  with socket.socket(socket.AF_PACKET, socket.SOCK_DGRAM, socket.htons(0x0800)) as s:
    s.bind((name, 0x0800))
    kind, options = offer, ()
    for _ in range(10):
      s.sendto(dhcp_message(kind, transaction, mac, options), (name, 0x0800, 0, 0, b"\xff" * 6))
      end = time.monotonic() + 2
      while (left := end - time.monotonic()) > 0 and select.select([s], [], [], left)[0]:
        reply = read_dhcp(s.recv(2048), transaction)
        if reply is None or not any(reply[1]):
          continue
        if reply[0] == 2 and kind == offer:
          kind, options = request, ((50, reply[1]), (54, reply[2].get(54, b"")))
          break
        if reply[0] == answer and kind == request:
          prefix = int.from_bytes(reply[2].get(1, b""), "big").bit_count() or 24
          return socket.inet_ntoa(reply[1]), prefix
  raise NetworkError("the phone gave the cable no address; turn USB tethering off and on")


def run_or_fail(problem, *command):
  if subprocess.run(command, stdin=subprocess.DEVNULL, capture_output=True, timeout=10, check=False).returncode != 0:
    raise NetworkError(problem)


def try_run(*command):
  try:
    run_or_fail("", *command)
  except (NetworkError, OSError, subprocess.TimeoutExpired):
    pass


def set_up_cable(name):
  """Runs as root. Blocks the comma's own traffic first, and only then lets the cable work."""
  run_or_fail("the cable could not be set up", "ip", "link", "set", name, "down")
  for rule in CABLE_RULES:
    if subprocess.run(["iptables", "-w", "5", "-C", *rule], capture_output=True, timeout=10, check=False).returncode != 0:
      run_or_fail("the comma's uploads could not be blocked, so the cable stays off", "iptables", "-w", "5", "-I", *rule)
  if name != CABLE:
    run_or_fail("the cable could not be set up", "ip", "link", "set", name, "name", CABLE)
  # IPv6 has rules of its own, so it is turned off here instead
  run_or_fail("the comma's uploads could not be blocked, so the cable stays off", "sysctl", "-w", f"net.ipv6.conf.{CABLE}.disable_ipv6=1")
  try_run("nmcli", "device", "set", CABLE, "managed", "no")  # some versions would add an internet route
  try_run("ip", "addr", "flush", "dev", CABLE)
  run_or_fail("the cable could not be set up", "ip", "link", "set", CABLE, "up")
  address, prefix = ask_phone_for_address(CABLE)
  # a high metric, so that a Wi-Fi network with the same addresses keeps working
  number = int.from_bytes(socket.inet_aton(address), "big") >> 32 - prefix << 32 - prefix
  run_or_fail("the cable could not be set up", "ip", "addr", "replace", f"{address}/{prefix}", "dev", CABLE, "noprefixroute")
  run_or_fail("the cable could not be set up", "ip", "route", "replace", f"{socket.inet_ntoa(number.to_bytes(4, 'big'))}/{prefix}",
              "dev", CABLE, "src", address, "metric", "700")


def cable_helper():
  """Runs in its own process with sudo, and ends by itself, because the supervisor may not end it."""
  signal.alarm(60)
  try:
    yield_to_openpilot(os.getpid())
    set_up_cable(sys.argv[2])
  except Exception as e:
    if phone_interface():  # unplugged is not a problem
      print(f"cable: {e if isinstance(e, NetworkError) else type(e).__name__}", flush=True)
    raise SystemExit(1) from None


class Cable:
  """Notices a phone on the USB port. Like the network, the work is done by a helper."""

  def __init__(self):
    self.helper = None
    self.number = None
    self.tries = 0
    self.next_try = 0.0

  def step(self):
    if self.helper is not None:
      result = self.helper.poll()
      if result is None:
        return
      self.helper = None
      if result == 0:
        self.tries = CABLE_MAX_TRIES
    phone = phone_interface() if cable_allowed() else None
    if phone is None:
      self.number = None
      return
    if phone[1] != self.number:  # plugged in, or tethering was turned on, since the last look
      self.number, self.tries, self.next_try = phone[1], 0, 0.0
    now = time.monotonic()
    if self.tries >= CABLE_MAX_TRIES or now < self.next_try:
      return
    self.tries += 1
    self.next_try = now + CABLE_RETRY
    try:
      self.helper = subprocess.Popen(["sudo", "-n", sys.executable, os.path.abspath(__file__), "cable-helper", phone[0]],
                                     stdin=subprocess.DEVNULL, start_new_session=True)
    except OSError as e:
      print(f"cable: {type(e).__name__}", flush=True)


# --- stats over Bluetooth ---

BLUETOOTH_SERVICE = "336c0101-ac41-47c8-9d53-014728bdb31a"
GATT_PATH = "/commaauto/gatt"
SERVICE_PATH = GATT_PATH + "/service"
RX_PATH, TX_PATH = SERVICE_PATH + "/rx", SERVICE_PATH + "/tx"
ADVERTISEMENT_PATH = "/commaauto/advertisement"
BLUEZ = "org.bluez"
CHARACTERISTIC = BLUEZ + ".GattCharacteristic1"
PROPERTIES = "org.freedesktop.DBus.Properties"
OBJECT_MANAGER = "org.freedesktop.DBus.ObjectManager"
# No name in the advertisement, and no flag that asks for encryption: that would start Android's own pairing.
GATT_OBJECTS = {
  SERVICE_PATH: {BLUEZ + ".GattService1": {"UUID": ("s", BLUETOOTH_SERVICE), "Primary": ("b", True)}},
  RX_PATH: {CHARACTERISTIC: {"UUID": ("s", BLUETOOTH_SERVICE.replace("0101", "0102", 1)), "Service": ("o", SERVICE_PATH), "Flags": ("as", ["write"])}},
  TX_PATH: {CHARACTERISTIC: {"UUID": ("s", BLUETOOTH_SERVICE.replace("0101", "0103", 1)), "Service": ("o", SERVICE_PATH), "Flags": ("as", ["indicate"])}},
}
ADVERTISEMENT = {BLUEZ + ".LEAdvertisement1": {"Type": ("s", "peripheral"), "ServiceUUIDs": ("as", [BLUETOOTH_SERVICE])}}
OUR_OBJECTS = {**GATT_OBJECTS, ADVERTISEMENT_PATH: ADVERTISEMENT}

BLUETOOTH_TICK = 0.2
BLUETOOTH_BUDGET = 550  # bytes of text in one message
NEVER = float("-inf")
ALERT_FIELDS = "enabled state alertText1 alertText2 alertSize alertStatus"
# The least number of seconds between two messages, and the fields. "!" marks those that are sent even when they are 0 or false.
BLUETOOTH_FIELDS = {
  "selfdriveState": (0, ALERT_FIELDS + " experimentalMode! personality!"),
  "carState": (0, "vEgo vEgoCluster vCruiseCluster steeringAngleDeg leftBlinker rightBlinker leftBlindspot rightBlindspot aEgo standstill "
                  "gasPressed brakePressed steeringRateDeg steeringTorque gearShifter cruiseState.enabled"),
  "radarState": (0.4, " ".join(f"{lead}.{name}" for lead in ("leadOne", "leadTwo") for name in ("status", "present", "dRel", "vRel", "yRel", "radar"))),
  "carControl": (0.4, "longActive latActive actuators.accel actuators.steeringAngleDeg"),
  "selfdriveStateSP": (1, "mads.enabled mads.active mads.available! mads.state!"),
  "longitudinalPlanSP": (1, "vTarget longitudinalPlanSource e2eAlerts.greenLightAlert e2eAlerts.leadDepartAlert speedLimit.resolver.speedLimit "
                            "speedLimit.resolver.speedLimitLast speedLimit.resolver.speedLimitOffset speedLimit.resolver.speedLimitValid "
                            "speedLimit.resolver.speedLimitLastValid speedLimit.resolver.speedLimitFinalLast speedLimit.resolver.source "
                            "speedLimit.assist.state"),
  "carStateSP": (1, "speedLimit"),
  "onroadEvents": (1, "overrideLongitudinal"),
  "liveMapDataSP": (2, "speedLimitAheadValid speedLimitAhead speedLimitAheadDistance roadName"),
  "deviceState": (2, "deviceType maxTempC cpuTempC thermalStatus networkType memoryUsagePercent freeSpacePercent! networkStrength "
                     "powerDrawW! started!"),
  "carParams": (0, "brand flags! maxLateralAccel openpilotLongitudinalControl! passive! dashcamOnly!"),
}


def bluetooth_allowed():
  return os.path.exists(BLUETOOTH_FILE)


def bluetooth_in_system():
  return all(os.path.isfile(os.path.join(SYSTEM, path)) for path in ("usr/comma/btattach.sh", "usr/lib/systemd/system/btattach.service"))


def sunnypilot_bluetooth_is_on():
  if param_is_on("BluetoothEnabled"):
    return True
  if find_file("sunnypilot/system/ble/bluetooth_manager.py") is None:
    return False
  try:
    with open(os.path.join(PARAMS, "BluetoothAllowed"), "rb") as f:
      return f.read().strip() != b"0"
  except FileNotFoundError:
    return True  # on is its default


def is_running(unit):
  """Anything unclear counts as running, so that it is left alone."""
  try:
    state = subprocess.run(["systemctl", "is-active", unit], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=5, check=False).stdout
  except (OSError, subprocess.TimeoutExpired):
    return True
  return state.strip() not in ("inactive", "failed", "unknown")


def systemctl(action, unit):
  # "timeout" runs as root too, because this script may not end what sudo started
  return subprocess.run(["sudo", "-n", "timeout", "5", "systemctl", action, unit],
                        stdin=subprocess.DEVNULL, capture_output=True, check=False).returncode == 0


def boot_id():
  with open("/proc/sys/kernel/random/boot_id") as f:
    return f.read().strip()


def read_found():
  """Returns how the comma's Bluetooth was before this script used it, or nothing if it was put back."""
  try:
    with open(BLUETOOTH_FOUND) as f:
      found = json.load(f)
      return found if isinstance(found, dict) else {}
  except (OSError, ValueError):
    return {}


def plain(value):
  if isinstance(value, (bool, int)):
    return value
  if isinstance(value, float):
    return round(value, 2) if math.isfinite(value) else 0
  if isinstance(value, str):
    return value[:200]
  if hasattr(value, "__len__"):  # openpilot's lists have no __iter__
    return max(map(plain, value), default=0)
  return str(value)


def pick(message, fields):
  """Copies the named fields. What this openpilot does not have is left out, and so is what the app fills in itself."""
  picked = {}
  for field in fields.split():
    *parents, name = field.rstrip("!").split(".")
    source, target = message, picked
    for parent in parents:
      target = target.setdefault(parent, {})  # sent even when empty, so that old values disappear
    try:
      for parent in parents:
        source = getattr(source, parent)
      value = plain(getattr(source, name))
    except Exception:
      continue
    if value or field.endswith("!"):
      target[name] = value
  return picked


class BluetoothStats:
  """Builds small messages from openpilot's newest data, in the form the app already reads over Wi-Fi."""

  def __init__(self, messaging):
    self.alerts = messaging.SubMaster(["selfdriveState"])
    self.others = messaging.SubMaster([Thinned(s) for s in BLUETOOTH_FIELDS if s != "selfdriveState"])
    self.arrived = {}
    self.new_session()

  def new_session(self):
    self.sent, self.sent_at, self.sent_alert = {}, {}, None

  def update(self, now, everything=False):
    if everything:
      self.others.next_update = 0.0
    for master in (self.alerts, self.others):
      master.update()
      self.arrived |= {service: now for service, new in master.updated.items() if new}

  def alert(self):
    return pick(self.alerts.data.get("selfdriveState"), ALERT_FIELDS)

  def text(self, service):
    message = (self.alerts if service == "selfdriveState" else self.others).data[service]
    if service == "onroadEvents":
      data = [{"overrideLongitudinal": True}] if any(event.overrideLongitudinal for event in message) else []
    else:
      data = pick(message, BLUETOOTH_FIELDS[service][1])
    return json.dumps({"type": service, "data": data}, separators=(",", ":"), ensure_ascii=False).encode("utf-8", "replace")

  def is_due(self, service, now):
    last = self.sent_at.get(service, NEVER)
    # the car's details come once in 50 seconds and never change; anything else must be fresh
    newer_than = last if service == "carParams" else max(last, now - 3)
    return self.arrived.get(service, NEVER) > newer_than and now - last >= BLUETOOTH_FIELDS[service][0] - 0.05

  def message(self, now):
    """Returns the next message, or nothing at all when speed or alerts stopped coming in: silence is safer than old data."""
    if any(now - self.arrived.get(service, NEVER) > 1 for service in ("selfdriveState", "carState")):
      return b""
    chosen = {"carState": self.text("carState")}
    alert = self.alert()
    # the one that waited longest goes first, so that none is left out for ever
    others = sorted((s for s in BLUETOOTH_FIELDS if s not in ("selfdriveState", "carState") and self.is_due(s, now)),
                    key=lambda s: self.sent_at.get(s, NEVER))
    for service in ["selfdriveState", *others]:
      text = self.text(service)
      # the phone may have dropped the last one as late, so an alert goes with every second message at least
      if text == self.sent.get(service) and now - self.sent_at[service] < (0.3 if service == "selfdriveState" else 2):
        continue
      # a long alert must not hold back the car ahead
      room = BLUETOOTH_BUDGET + (300 if alert.get("alertText1") else 0)
      fits = sum(map(len, chosen.values())) + len(text) <= room
      if fits or len(chosen) == 1:  # a big one still goes, but only next to the speed
        chosen[service] = text
    if "longitudinalPlanSP" in chosen and self.arrived.get("carStateSP", NEVER) > now - 3:
      # the app takes the speed limit from whichever came last, so the car's own always follows the plan's
      chosen.pop("carStateSP", None)
      chosen["carStateSP"] = self.text("carStateSP")
    for service, text in chosen.items():
      self.sent[service], self.sent_at[service] = text, now
    self.sent_alert = alert
    return b"".join(chosen.values())


def seal(encrypt_key, sign_key, counter, sent_at, more, piece):
  number = struct.pack("!I", counter)
  text = struct.pack("!BI", more, sent_at) + piece
  stream = b"".join(hmac.digest(encrypt_key.encode(), number + struct.pack("!I", i), "sha256") for i in range(len(text) // 32 + 1))
  secret = bytes(a ^ b for a, b in zip(text, stream, strict=False))
  return b"\x10" + number + secret + bytes.fromhex(sign(sign_key, b"\x10" + number, secret))[:16]


class Visitor:
  def __init__(self, since):
    self.since = since
    self.nonces = None
    self.hello_at = None
    self.turned_away = False


class BluetoothLink:
  """Decides who gets the stats: one phone, and only after it proved that it has the access key.

  Everything sent reaches every phone that listens, so only the encryption keeps it private.
  """

  def __init__(self, key, send, disconnect):
    self.key, self.send, self.disconnect = key, send, disconnect
    self.visitors = {}
    self.phone = None  # the one that gets the stats
    self.frames = []
    self.unconfirmed = None  # which phone got the last frame, and when
    self.next_hello = NEVER

  def gone(self, device):
    self.visitors.pop(device, None)
    self.frames = [frame for frame in self.frames if frame[0] != device]
    if self.unconfirmed and self.unconfirmed[0] == device:
      self.unconfirmed = None
    if self.phone == device:
      self.phone = None

  def turn_away(self, device):
    self.gone(device)
    self.visitors[device] = Visitor(NEVER)
    self.visitors[device].turned_away = True  # until it is really gone, so that it gets no second try
    self.disconnect(device)

  def seen(self, device, now):
    visitor = self.visitors.setdefault(device, Visitor(now))
    if visitor.turned_away or self.phone not in (None, device):
      self.turn_away(device)
    return self.visitors[device]

  def on_write(self, device, value, offset, mtu, now):
    visitor = self.visitors.setdefault(device, Visitor(now))
    if visitor.turned_away:
      return
    if self.phone or offset or mtu < 128:  # after the handshake a phone has nothing left to say
      self.turn_away(device)
    elif visitor.nonces is None and len(value) == 18 and value[:2] == b"\x01\x01":
      if now >= self.next_hello:
        self.next_hello = now + 1
        visitor.nonces, visitor.hello_at = (value[2:], secrets.token_bytes(16)), now
        self.queue(device, b"\x02\x01" + visitor.nonces[1] + bytes.fromhex(sign(self.key, "bt1 comma", *visitor.nonces)), now)
    elif visitor.nonces and len(value) == 33 and hmac.compare_digest(value, b"\x03" + bytes.fromhex(sign(self.key, "bt1 phone", *visitor.nonces))):
      self.phone, self.started, self.counter = device, visitor.hello_at, 0
      self.piece = min(mtu - 3, 512) - 26
      self.keys = [sign(self.key, label, *visitor.nonces) for label in ("bt1 encrypt", "bt1 authenticate")]
      for other in set(self.visitors) - {device}:
        self.turn_away(other)
    else:
      self.turn_away(device)

  def queue(self, device, frame, now):
    self.frames.append((device, frame))
    self.push(now)

  def push(self, now):
    if self.frames and self.unconfirmed is None:
      device, frame = self.frames.pop(0)
      self.unconfirmed = device, now
      self.send(frame)

  def on_confirm(self, now):
    self.unconfirmed = None
    self.push(now)

  def is_busy(self):
    return bool(self.frames or self.unconfirmed)

  def send_text(self, text, now):
    pieces = [text[i:i + self.piece] for i in range(0, len(text), self.piece)]
    for i, piece in enumerate(pieces, 1):
      self.queue(self.phone, seal(*self.keys, self.counter, int((now - self.started) * 1000), i < len(pieces), piece), now)
      self.counter += 1

  def tick(self, now):
    if self.unconfirmed and now - self.unconfirmed[1] > 3:
      self.turn_away(self.unconfirmed[0])
    for device, visitor in list(self.visitors.items()):
      if device != self.phone and not visitor.turned_away and now - visitor.since > 10:
        self.turn_away(device)
    self.push(now)


class BluetoothRadio:
  """Uses the comma's own Bluetooth service, and puts everything back as it was."""

  def __init__(self, key=None, stats=None, parked=True):
    try:
      import jeepney
      from jeepney.io.blocking import open_dbus_connection
    except ImportError:
      raise NetworkError("this version of openpilot is not supported") from None
    self.jeepney = jeepney
    self.bus = open_dbus_connection(bus="SYSTEM")
    self.stats = stats
    self.parked = parked
    self.link = BluetoothLink(key, self.indicate, self.disconnect)
    self.stopping = False
    self.advertising = False
    self.adapter = None

  def message(self, path, interface, method, signature=None, body=(), service=BLUEZ):
    return self.jeepney.new_method_call(self.jeepney.DBusAddress(path, bus_name=service, interface=interface), method, signature, body)

  def call(self, path, interface, method, signature=None, body=(), timeout=5, service=BLUEZ):
    """Keeps answering while it waits, because the Bluetooth service reads our objects before it replies."""
    serial = next(self.bus.outgoing_serial)
    self.bus.send(self.message(path, interface, method, signature, body, service), serial=serial)
    end = time.monotonic() + timeout
    while (left := end - time.monotonic()) > 0 and not self.stopping:
      reply = self.receive(min(left, 0.05))
      if reply is None:
        continue
      if reply.header.fields.get(self.jeepney.HeaderFields.reply_serial) != serial:
        self.answer(reply)
      elif reply.header.message_type == self.jeepney.MessageType.error:
        error = reply.header.fields.get(self.jeepney.HeaderFields.error_name, "")
        if error == BLUEZ + ".Error.AlreadyExists":
          return ()
        raise NetworkError(f"the comma's Bluetooth refused {method}")
      else:
        return reply.body
    raise NetworkError(f"the comma's Bluetooth did not answer {method}")

  def receive(self, timeout):
    try:
      return self.bus.receive(timeout=timeout)
    except TimeoutError:
      return None

  def set_property(self, name, kind, value, timeout=5):
    self.call(self.adapter, PROPERTIES, "Set", "ssv", (BLUEZ + ".Adapter1", name, (kind, value)), timeout)

  def indicate(self, frame):
    address = self.jeepney.DBusAddress(TX_PATH, interface=PROPERTIES)
    self.bus.send(self.jeepney.new_signal(address, "PropertiesChanged", "sa{sv}as", (CHARACTERISTIC, {"Value": ("ay", frame)}, [])))

  def disconnect(self, device):
    self.bus.send(self.message(device, BLUEZ + ".Device1", "Disconnect"))

  def answer(self, message):
    """Handles what the Bluetooth service asks or tells us."""
    j, fields, now = self.jeepney, message.header.fields, time.monotonic()
    path, interface, member = (fields.get(name) for name in (j.HeaderFields.path, j.HeaderFields.interface, j.HeaderFields.member))
    if message.header.message_type == j.MessageType.signal:
      if member == "PropertiesChanged" and message.body[0] == BLUEZ + ".Device1" and "Connected" in message.body[1]:
        (self.link.seen(path, now) if message.body[1]["Connected"][1] else self.link.gone(path))
      return
    if message.header.message_type != j.MessageType.method_call:
      return  # a late answer
    reply = j.new_method_return(message)
    if (path, interface, member) == (GATT_PATH, OBJECT_MANAGER, "GetManagedObjects"):
      reply = j.new_method_return(message, "a{oa{sa{sv}}}", (GATT_OBJECTS,))
    elif (interface, member) == (PROPERTIES, "GetAll") and message.body[0] in OUR_OBJECTS.get(path, {}):
      reply = j.new_method_return(message, "a{sv}", (OUR_OBJECTS[path][message.body[0]],))
    elif (path, interface, member) == (RX_PATH, CHARACTERISTIC, "WriteValue"):
      value, options = message.body
      self.link.on_write(options["device"][1], bytes(value), options.get("offset", ("q", 0))[1], options.get("mtu", ("q", 0))[1], now)
    elif (path, interface, member) == (TX_PATH, CHARACTERISTIC, "Confirm"):
      self.link.on_confirm(now)
    elif (path, member) == (ADVERTISEMENT_PATH, "Release"):
      self.advertising = False
    elif (path, member) not in ((TX_PATH, "StartNotify"), (TX_PATH, "StopNotify")):
      reply = j.new_error(message, "org.freedesktop.DBus.Error.UnknownMethod")
    if not message.header.flags & j.MessageFlag.no_reply_expected:
      self.bus.send(reply)

  def objects(self, timeout=1):
    try:
      return self.call("/", OBJECT_MANAGER, "GetManagedObjects", timeout=timeout)[0]
    except NetworkError:
      return {}

  @staticmethod
  def find_adapter(objects):
    return next((path for path, found in objects.items() if {BLUEZ + ".GattManager1", BLUEZ + ".LEAdvertisingManager1"} <= found.keys()), None)

  def check_allowed(self):
    if self.stopping:
      raise NetworkError("it was stopped")
    if sunnypilot_bluetooth_is_on():
      raise NetworkError("sunnypilot's own Bluetooth is on")
    if self.parked and car_state() != "off":
      raise NetworkError("the car was started")

  def attach(self):
    """Turns the radio on, after noting how it was."""
    if not bluetooth_in_system():
      raise NetworkError("this version of the comma's system has none")
    self.check_allowed()
    found = read_found()
    if is_running("btattach"):
      if found.get("boot") != boot_id():
        raise NetworkError("something else on the comma is using it, so it was left alone")
      if not self.clean_up():
        raise NetworkError("the last use could not be tidied up")
      found = {}
    if found.get("boot") != boot_id():
      found |= {"boot": boot_id(), "service": is_running("bluetooth")}
    save_choice(BLUETOOTH_FOUND, json.dumps(found))
    if not systemctl("start", "btattach"):
      raise NetworkError("the comma's Bluetooth could not be turned on")
    end = time.monotonic() + BLUETOOTH_START_LIMIT
    while (adapter := self.find_adapter(objects := self.objects())) is None:
      if time.monotonic() > end:
        raise NetworkError("the comma's Bluetooth did not start")
      self.check_allowed()
      if (message := self.receive(0.5)) is not None:
        self.answer(message)
    self.adapter = adapter
    if "alias" not in found:
      names = objects[adapter][BLUEZ + ".Adapter1"]
      found["alias"] = "" if names["Alias"][1] == names["Name"][1] else names["Alias"][1]
      save_choice(BLUETOOTH_FOUND, json.dumps(found))

  def start(self):
    self.attach()
    self.set_property("Pairable", "b", False)
    self.set_property("Alias", "s", "comma")  # before power: the default name holds the serial number
    self.set_property("Powered", "b", True)
    rule = f"type='signal',sender='{BLUEZ}',interface='{PROPERTIES}',member='PropertiesChanged',arg0='{BLUEZ}.Device1'"
    self.call("/org/freedesktop/DBus", "org.freedesktop.DBus", "AddMatch", "s", (rule,), service="org.freedesktop.DBus")
    self.advertise()

  def advertise(self):
    self.call(self.adapter, BLUEZ + ".GattManager1", "RegisterApplication", "oa{sv}", (GATT_PATH, {}))
    self.call(self.adapter, BLUEZ + ".LEAdvertisingManager1", "RegisterAdvertisement", "oa{sv}", (ADVERTISEMENT_PATH, {}))
    self.advertising = True

  def attempt(self, call, *args, **kwargs):
    try:
      call(*args, **kwargs)
      return True
    except (NetworkError, OSError):
      return False

  def stop_advertising(self, timeout=1):
    self.advertising = False
    self.attempt(self.call, self.adapter, BLUEZ + ".LEAdvertisingManager1", "UnregisterAdvertisement", "o", (ADVERTISEMENT_PATH,), timeout=timeout)

  def clean_up(self):
    """Returns whether everything is back as it was. The note stays if not, so that the next one tries again."""
    found = read_found()
    if found.get("boot") != boot_id():
      return True  # this script did not touch the radio
    objects = self.objects()
    self.adapter = self.find_adapter(objects)
    if self.adapter:
      self.stop_advertising()
      self.attempt(self.call, self.adapter, BLUEZ + ".GattManager1", "UnregisterApplication", "o", (GATT_PATH,), timeout=1)
      for path, interfaces in objects.items():
        if interfaces.get(BLUEZ + ".Device1", {}).get("Connected", ("b", False))[1]:
          self.attempt(self.call, path, BLUEZ + ".Device1", "Disconnect", timeout=1)
    done = True
    # sunnypilot sets this when it takes the radio; its switch alone, without a paired phone, starts nothing
    if not param_is_on("BluetoothEnabled"):
      if self.adapter:
        done = self.attempt(self.set_property, "Powered", "b", False, timeout=1)
      if "alias" in found:
        done = bool(self.adapter) and self.attempt(self.set_property, "Alias", "s", found["alias"], timeout=1) and done
      done = systemctl("stop", "btattach") and done
      if not found.get("service", True):
        done = systemctl("stop", "bluetooth") and done
    if done:
      save_choice(BLUETOOTH_FOUND, "")
    return done

  def clean_leftovers(self):
    found = read_found()
    if found.get("boot") != boot_id() and ("alias" not in found or sunnypilot_bluetooth_is_on() or not bluetooth_in_system()):
      save_choice(BLUETOOTH_FOUND, "")  # nothing is left, or nothing can be done
      return
    if "alias" in found and not is_running("btattach") and car_state() == "off":
      self.attach()  # the name can only be put back while the radio is there

  def check(self, now):
    """Once a second."""
    self.check_allowed()
    objects = self.objects()
    if not objects:
      return  # no answer says nothing about the radio
    adapter = objects.get(self.adapter, {})
    if not adapter.get(BLUEZ + ".Adapter1", {}).get("Powered", ("b", False))[1]:
      raise NetworkError("the comma's Bluetooth stopped")
    connected = {path for path, found in objects.items() if found.get(BLUEZ + ".Device1", {}).get("Connected", ("b", False))[1]}
    for device in set(self.link.visitors) - connected:
      self.link.gone(device)
    for device in connected:
      self.link.seen(device, now)
    active = adapter.get(BLUEZ + ".LEAdvertisingManager1", {}).get("ActiveInstances", ("y", 0))[1]
    if not connected and not (self.advertising and active):
      self.attempt(self.advertise)  # if it fails, the next check tries again

  def run(self):
    next_check = next_tick = 0.0
    phone = None
    while not self.stopping:
      message = self.receive(max(0, min(0.05, next_tick - time.monotonic())))
      if message is not None:
        self.answer(message)
      now = time.monotonic()
      if now >= next_check:
        next_check = now + 1
        self.check(now)
        now = time.monotonic()
      self.link.tick(now)
      if self.link.phone != phone:
        phone, next_tick = self.link.phone, now
        self.stats.new_session()
        if phone:
          self.stop_advertising()  # another phone finds nothing meanwhile
          continue
      if not phone:
        if now >= next_tick:  # often enough to have the newest data ready
          next_tick = now + 1
          self.stats.update(now)
        continue
      self.stats.update(now)
      changed = self.stats.alert() != self.stats.sent_alert
      if not changed and now < next_tick:
        continue
      if now >= next_tick:
        next_tick = max(next_tick + BLUETOOTH_TICK, now)
      if self.link.is_busy():
        continue  # the next message is made from newer data
      if changed:
        self.stats.update(now, everything=True)
      if text := self.stats.message(now):
        self.link.send_text(text, now)


def load_bluetooth_stats():
  sys.path.insert(0, ROOT)
  for name in ("openpilot.cereal.messaging", "cereal.messaging"):
    try:
      messaging = importlib.import_module(name)
      break
    except ImportError:
      continue
  else:
    raise NetworkError("this version of openpilot is not supported")
  isolate_messaging(messaging, reader_slots(), BLUETOOTH_FIELDS.keys())
  return BluetoothStats(messaging)


def bluetooth_helper():
  """Runs in its own process: "run" during a drive, "trial" and "clean" to try it and to tidy up."""
  job = sys.argv[2]
  radio = None
  problem = None
  try:
    yield_to_openpilot(os.getpid())
    stats = load_bluetooth_stats() if job != "clean" else None
    lock = open(BLUETOOTH_LOCK, "w")  # held until this process ends
    end = time.monotonic() + 60
    while True:
      try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        break
      except BlockingIOError:
        if time.monotonic() > end:
          raise NetworkError("the last use did not end") from None
        time.sleep(0.2)
    key = read_key()
    if key is None and job != "clean":
      raise NetworkError("the access key is missing")
    radio = BluetoothRadio(key, stats, parked=job != "run")

    def request_stop(*_):
      radio.stopping = True

    signal.signal(signal.SIGTERM, request_stop)
    if job == "clean":
      radio.clean_leftovers()
    else:
      radio.start()
    if job == "run":
      radio.run()
  except Exception as e:
    if radio is None or not radio.stopping:
      problem = str(e) if isinstance(e, (NetworkError, Unsupported)) else type(e).__name__
  if radio is not None:
    signal.signal(signal.SIGTERM, lambda *_: None)  # nothing may interrupt the tidying up
    radio.stopping = False
    try:
      done = radio.clean_up()
    except Exception:
      done = False
    if not done:
      problem = problem or "it could not be turned off completely"
  if problem:
    if "quiet" not in sys.argv:
      print(f"bluetooth: {problem}", flush=True)
    raise SystemExit(1)


def start_bluetooth_helper(*args, **kwargs):
  child = subprocess.Popen([sys.executable, os.path.abspath(__file__), "bluetooth-helper", *args], stdin=subprocess.DEVNULL,
                           preexec_fn=lambda: tie_to_parent(signal.SIGTERM), **kwargs)
  first_to_go(child.pid)
  return child


class Bluetooth:
  """Keeps the helper running while the car is on. Its trouble never touches the stream."""

  def __init__(self):
    self.helper = None
    self.kill_at = None
    self.tries = 0
    self.next_try = 0.0
    self.cleaned = False
    self.logged = False

  def step(self, car):
    try:
      self.decide(car, time.monotonic())
    except Exception as e:
      if not self.logged:
        print(f"bluetooth: {type(e).__name__}", flush=True)
      self.logged = True
      if self.helper is not None:
        self.helper.terminate()
        self.kill_at = self.kill_at or time.monotonic() + 12

  def is_leftover(self, car):
    found = read_found()
    return bool(found) and (found.get("boot") == boot_id() or (car == "off" and not bluetooth_allowed()))

  def decide(self, car, now):
    if car == "off":
      self.tries, self.next_try, self.logged = 0, 0.0, False
    wanted = car == "on" and bluetooth_allowed() and memory_used_percent() <= MAX_SYSTEM_MEMORY_PERCENT
    if self.helper is not None and self.helper.poll() is None:
      if self.kill_at is None and not wanted:
        self.helper.terminate()
        self.kill_at = now + 12
      elif self.kill_at is not None and now > self.kill_at:
        self.helper.kill()
      try:
        yield_to_openpilot(self.helper.pid)
      except FileNotFoundError:
        pass  # it just ended
      return
    if self.helper is not None and self.helper.returncode > 0:
      self.logged = True  # it wrote the reason itself
    elif self.helper is not None and self.helper.returncode < 0 and self.kill_at is None:
      print("bluetooth: it was stopped from outside", flush=True)
    self.helper = self.kill_at = None
    if wanted and self.tries < BLUETOOTH_MAX_TRIES:
      if now >= self.next_try:
        self.tries += 1
        self.next_try = now + BLUETOOTH_RETRY
        self.cleaned = False
        self.helper = start_bluetooth_helper("run", *(["quiet"] if self.logged else []), cwd=ROOT)
    elif not self.cleaned and self.is_leftover(car):
      self.cleaned = True
      self.helper = start_bluetooth_helper("clean", cwd=ROOT)
      self.kill_at = now + 150  # longer than all its own timeouts together

  def end(self):
    """Asks the helper to tidy up. wait() then gives it a moment for that."""
    self.kill_at = time.monotonic() + 8
    try:
      if self.helper is not None and self.helper.poll() is None:
        self.helper.terminate()
      elif self.is_leftover("on"):
        self.helper = start_bluetooth_helper("clean", cwd=ROOT)
    except Exception as e:
      print(f"bluetooth: {type(e).__name__}", flush=True)

  def wait(self):
    try:
      if self.helper is not None:
        self.helper.wait(max(0, self.kill_at - time.monotonic()))
    except subprocess.TimeoutExpired:
      pass  # it goes on by itself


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


def tie_to_parent(sent=signal.SIGKILL):
  """Runs in a new child: if the supervisor dies for any reason, the child is killed too, or gets another signal."""
  parent = os.getppid()
  ctypes.CDLL(None).prctl(1, sent)  # PR_SET_PDEATHSIG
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


def supervise(cable=None):
  """Streams while the car is on, using only spare CPU time."""
  cable = cable or Cable()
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
  too_hot = False
  discard(HOT_FILE)
  quick_checks = 0
  allowed = read_permissions()
  network = AutomaticNetwork()
  bluetooth = Bluetooth()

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
      car = car_state()
      network.step(car)
      cable.step()
      bluetooth.step(car)
      # openpilot also reports "off" when it stops because of heat, so only a longer stop ends the drive
      if too_hot and network.off_since is not None and time.monotonic() - network.off_since >= NETWORK_OFF_AFTER:
        too_hot = False
        discard(HOT_FILE)
      if car != "on":
        if children:
          stop_all()
        restarts = 0
      elif memory_used_percent() > MAX_SYSTEM_MEMORY_PERCENT:
        if restarts <= MAX_RESTARTS_PER_DRIVE:
          print("memory is getting low, so streaming stays off for this drive", flush=True)
        stop_all()
        restarts = MAX_RESTARTS_PER_DRIVE + 1
      elif too_hot:
        pass
      elif not children and restarts <= MAX_RESTARTS_PER_DRIVE:
        set_streaming_flag(True)
        for command, cwd in commands:
          children.append(launch(command, cwd))
        quick_checks = 200
      elif any(c.poll() == TOO_HOT for c in children):
        print("the comma is getting hot, so streaming stays off for this drive", flush=True)
        stop_all()
        too_hot = True
        with open(HOT_FILE, "w"):
          pass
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
    bluetooth.end()
    stop_all()
    bluetooth.wait()
    discard(HOT_FILE)


def stop_when_hot(stats):
  """Ends the streaming service when the comma stays hot. supervise() then stops the encoder too."""
  hot_since = None
  while True:
    time.sleep(1)
    stats.update()
    if not stats.updated["deviceState"]:
      continue
    if stats["deviceState"].maxTempC < MAX_TEMPERATURE:
      hot_since = None
      continue
    hot_since = hot_since or time.monotonic()
    if time.monotonic() - hot_since >= HOT_SECONDS:
      os._exit(TOO_HOT)


def serve():
  key = read_key()
  if key is None:
    raise Unsupported("the access key is missing; run start again")
  allowed = read_permissions()  # fixed for the life of this process; supervise() restarts it on a change
  webrtcd = load_webrtcd(allowed)
  threading.Thread(target=stop_when_hot, args=(webrtcd.messaging.SubMaster(["deviceState"]),), daemon=True).start()
  start_gate(key, allowed)
  arg_count = webrtcd.webrtcd_thread.__code__.co_argcount
  webrtcd.webrtcd_thread(*("127.0.0.1", INTERNAL_PORT, False)[:arg_count])


# --- commands ---

def start():
  if running_pid() and not read_note(WAITING_FILE):
    print("Already streaming.")
    print_key(read_key() or "?" * 16)
    return 0
  if refuse_unless_parked():
    return 1
  preflight()
  if refuse_unless_parked():  # the check above takes a while, and the car may have been started
    return 1
  if running_pid() and stop() != 0:  # autostart was still waiting, and this takes over
    return 1
  discard(WAITING_FILE)
  key = read_key() or create_key()
  if os.path.exists(STREAMING_FLAG):
    print("Note: the comma restarted while it was streaming last time. If that was not you, stop using this.")
    set_streaming_flag(False)
  with open(LOG_FILE, "ab") as log:
    process = subprocess.Popen(
      [sys.executable, os.path.abspath(__file__), "supervise"],
      stdin=subprocess.DEVNULL, stdout=log, stderr=log, start_new_session=True,
    )
  remember_running(process.pid)
  print("Ready. CommaAuto can connect whenever the car is on, until the comma reboots.")
  print_key(key)
  print_permissions()
  print_privacy_notes()
  return 0


def stop():
  pid = running_pid()
  if pid is None:
    print("Not streaming.")
    print_network_left_on()
    return 0
  os.kill(pid, signal.SIGTERM)
  for _ in range(150):
    if running_pid() is None:
      discard(WAITING_FILE)
      print("Stopped.")
      print_network_left_on()
      return 0
    time.sleep(0.1)
  print("It did not stop. Reboot the comma to stop it.")
  return 1


def check():
  preflight()
  print("This version is supported. Nothing was started or changed.")
  print_privacy_notes()
  return 0


def save_choice(path, text):
  """Keeps what the owner allowed in a small file, or deletes the file if there is nothing to keep."""
  if text:
    tmp = path + ".tmp"
    with os.fdopen(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as f:
      f.write(text)
      f.flush()
      os.fsync(f.fileno())
    os.replace(tmp, path)
  elif os.path.exists(path):
    os.remove(path)
  # reach the disk now, so that cutting the power cannot bring an old permission back
  directory = os.open(os.path.dirname(path), os.O_RDONLY)
  try:
    os.fsync(directory)
  finally:
    os.close(directory)


def write_permissions(allowed):
  save_choice(ALLOWED_FILE, "\n".join(sorted(allowed)))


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


def print_network_left_on():
  if os.path.exists(NETWORK_MARKER):
    print("The private network may still be on. To go back to your home Wi-Fi, run: network off")


def print_network():
  try:
    print(f"Network: {'on' if PrivateNetwork().is_on() else 'off'}")
  except NetworkError:
    print("Network: unavailable")
  if saved := read_network():
    print(f"Network name: {saved[0]}")
  print(f"Automatic network: {'on' if automatic_network() else 'off'}")
  print(f"USB cable: {'on' if cable_allowed() else 'off'}")
  if cable_allowed() and running_pid() is None and running_pid(GUARD_FILE) is None:
    print("The comma's uploads over the cable are not blocked while streaming is not ready. Unplug the phone.")
  print(f"Bluetooth: {'on' if bluetooth_allowed() else 'off'}")


def print_network_pairing():
  """The phone needs the network and the access key, so one code carries both."""
  name, password = read_network() or create_network()
  print_key(read_key(), network=(name, password))


def network_command(setting, value=""):
  if setting == "status":
    print_network()
    return 0
  if setting == "show":
    if read_key() is None:
      print("Run start first to get an access key.")
      return 1
    print_network_pairing()
    return 0
  if setting == "auto" and value in ("on", "off"):
    return set_automatic_network(value == "on")
  if setting not in ("on", "off"):
    print("Use: network on, off, status, show, auto on, or auto off")
    return 2
  if refuse_unless_parked():
    return 1
  try:
    wanted = PrivateNetwork().is_wanted()
  except NetworkError as e:
    return print_not_changed(e)
  if setting == "on" and read_key() is None:
    print("Run start first to get an access key.")
    return 1
  if wanted == (setting == "on"):
    if setting == "off":
      try:
        PrivateNetwork().delete_saved()
      except NetworkError as e:
        return print_not_changed(e)
    clear_marker()  # the owner asked for it, so the automatic switch no longer turns it off
    print(f"The private network is already {setting}.")
    return 0
  if setting == "on":
    print_network_pairing()
  with open(LOG_FILE, "ab") as log:
    start_network_helper(setting, stdout=log, stderr=log)
  if setting == "on":
    print("The private network turns on in a few seconds, until you run network off or the comma reboots.")
    print("The comma leaves your home Wi-Fi meanwhile. If you are connected over Wi-Fi, this session drops now.")
  else:
    print("The private network turns off in a few seconds, and the comma goes back to your home Wi-Fi.")
    print("If you are connected over it, this session drops now.")
  print(f"To see if it worked, connect again and run: network status. Problems are listed in {LOG_FILE}")
  return 0


def print_not_changed(error):
  print(f"The private network cannot be used on this comma: {error}.")
  return 1


def set_automatic_network(on):
  if not on:
    save_choice(NETWORK_AUTO_FILE, "")
    print("Automatic network: off")
    if os.path.exists(NETWORK_MARKER):
      print("The one from this drive goes off once the car has been off for 5 minutes. To do that sooner, park and run: network off")
    return 0
  if refuse_unless_parked():
    return 1
  try:
    PrivateNetwork().is_wanted()  # changes nothing, but shows that it can work here
  except NetworkError as e:
    return print_not_changed(e)
  if read_key() is None:
    print("Run start first to get an access key.")
    return 1
  save_choice(NETWORK_AUTO_FILE, "on")
  print_network_pairing()
  print("Automatic network: on")
  print("It turns on when the car does, and off once the car has been off for 5 minutes.")
  print("The comma leaves your home Wi-Fi while it is on.")
  print_older_version_notes()
  if not startup_lines()[1]:
    print("To keep this after a reboot, also run: autostart on")
  print("This stays on until you run: network auto off")
  return 0


def set_cable(setting):
  if setting not in ("on", "off"):
    print("Use: cable on, or cable off")
    return 2
  if setting == "off":
    save_choice(CABLE_FILE, "")
    print("USB cable: off")
    print("Now unplug the phone, or turn off its USB tethering.")
    return 0
  if refuse_unless_parked():
    return 1
  if read_key() is None:
    print("Run start first to get an access key.")
    return 1
  save_choice(CABLE_FILE, "on")
  print("USB cable: on")
  print("Use the comma's spare USB port, not the one its car cable is in. Then turn on USB tethering on the phone.")
  print("The comma cannot use the phone's mobile data over the cable while streaming is ready.")
  print_older_version_notes()
  if not startup_lines()[1]:
    print("After a reboot, run start before you plug the phone in, or use: autostart on")
  print("This stays on until you run: cable off")
  return 0


def set_bluetooth(setting):
  if setting not in ("on", "off"):
    print("Use: bluetooth on, or bluetooth off")
    return 2
  if setting == "off":
    save_choice(BLUETOOTH_FILE, "")
    print("Bluetooth: off")
    if running_pid() is None and read_found():
      tidy_up_bluetooth()
    return 0
  if refuse_unless_parked():
    return 1
  problem = None
  if read_key() is None:
    problem = "Run start first to get an access key."
  elif not bluetooth_in_system():
    problem = ("This version of the comma's system has no Bluetooth, and this script cannot add it. "
               "sunnypilot master, staging and dev have it.")
  elif sunnypilot_bluetooth_is_on():
    problem = "sunnypilot's own Bluetooth is on. Turn it off on the comma under Settings, Bluetooth, then try again."
  elif is_running("btattach") and read_found().get("boot") != boot_id():
    problem = "Something else on the comma is using Bluetooth, so it was left alone."
  if problem:
    print(problem)
    return 1
  print("Trying the comma's Bluetooth. This can take a minute.", flush=True)
  works = run_bluetooth_helper("trial", 60)
  if refuse_unless_parked():
    return 1
  if not works:
    print("The comma's Bluetooth did not start. Nothing was turned on.")
    print(f"The reason is in {LOG_FILE}")
    if read_found():
      print("Reboot the comma to be sure that its Bluetooth is off.")
    return 1
  save_choice(BLUETOOTH_FILE, "on")
  print("Bluetooth: on")
  print("It sends stats only, never video, and only while the car is on.")
  print("Phones still need the access key. Do not pair the phone in Android's Bluetooth settings.")
  print_older_version_notes()
  if not startup_lines()[1]:
    print("To keep this after a reboot, also run: autostart on")
  print("This stays on until you run: bluetooth off")
  return 0


def run_bluetooth_helper(job, seconds):
  """Returns whether it worked. Reasons are in the log."""
  with open(LOG_FILE, "ab") as log:
    helper = start_bluetooth_helper(job, stdout=log, stderr=log, start_new_session=True)
  try:
    return helper.wait(seconds) == 0
  except subprocess.TimeoutExpired:
    helper.terminate()
  try:
    helper.wait(20)
  except subprocess.TimeoutExpired:
    helper.kill()
  return False


def tidy_up_bluetooth():
  if car_state() != "off":
    print("The comma's Bluetooth was not tidied up after the last use. Park, then run this again.")
    return
  print("Tidying up after the last use. This can take a minute.", flush=True)
  run_bluetooth_helper("clean", 90)
  if read_found():
    print("That did not work completely. Reboot the comma to be sure that its Bluetooth is off.")


def print_older_version_notes():
  pid = running_pid()
  if pid is None:
    print("It works only while streaming is ready, so also run: start")
  elif read_note(HASH_FILE) != script_hash():
    print("Streaming was started with another version of this file. Run stop, then start, to use this version.")
  if startup_lines()[1] and not same_file_content(INSTALLED, os.path.abspath(__file__)):
    print("Autostart uses another version of this file. To update it, run: autostart on")


def same_file_content(first, second):
  try:
    with open(first, "rb") as a, open(second, "rb") as b:
      return a.read() == b.read()
  except OSError:
    return False


def newkey():
  was_running = running_pid() is not None
  if was_running and stop() != 0:
    return 1
  print_key(create_key())
  if was_running:
    print("Streaming was stopped. Run start again.")
  return 0


def status():
  pid, waiting = running_pid(), read_note(WAITING_FILE)
  print("Streaming is ready." if pid and not waiting else "Not streaming.")
  if pid and os.path.exists(HOT_FILE):
    print("It is off for the rest of this drive, because the comma got hot.")
  if startup_lines()[1]:
    paused = os.path.exists(STREAMING_FLAG) and not pid
    print("Autostart is paused: the comma restarted while streaming." if paused else "Autostart is on.")
    if waiting:
      print(f"Autostart {'is still waiting' if pid else 'did not start'}: {waiting}.")
  print_permissions()
  print_network()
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


def guard_cable(cable):
  """Keeps the comma's uploads off the cable while nothing streams. It ends when start takes over."""
  with open(GUARD_FILE, "w") as f:
    f.write(str(os.getpid()))
  while cable_allowed() and running_pid() is None:
    cable.step()
    time.sleep(1)


def wait_for_openpilot(cable):
  """Returns whether streaming can start. After an update, openpilot can first compile for a long time."""
  def wait(seconds):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
      cable.step()  # a phone that is already plugged in must not wait for its block
      time.sleep(1)

  def note(reason):
    print(f"autostart: {reason}", flush=True)
    with open(WAITING_FILE, "w") as f:
      f.write(reason)

  note("openpilot is still starting")
  wait(BOOT_DELAY)  # let openpilot finish starting first
  # openpilot creates this queue once it runs, which is after compiling. Until then, only look for that file.
  late = not os.path.exists(queue_path("deviceState"))
  if late:
    note("openpilot is not running yet. After an update it may first compile")
    while not os.path.exists(queue_path("deviceState")):
      wait(1)
    wait(BOOT_DELAY)
  for _ in range(BOOT_MAX_TRIES):
    if late and car_state() != "off":  # by now the car may be moving
      note("it starts once the car is off")
      while car_state() != "off":
        wait(1)
    with ThreadPoolExecutor(1) as pool:
      check = pool.submit(preflight)
      while not check.done():
        wait(1)
    try:
      check.result()
      if not late or car_state() == "off":
        return True
      continue
    except Unsupported as e:
      note(str(e))
    except subprocess.TimeoutExpired:
      note("the check of this openpilot version took too long")
    late = True
    wait(BOOT_RETRY)
  return False


def boot():
  """Started by continue.sh. Whatever goes wrong here, openpilot has already been left alone."""
  os.setsid()
  log = os.open(LOG_FILE, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
  os.dup2(log, 1)
  os.dup2(log, 2)
  yield_to_openpilot(os.getpid())
  first_to_go(os.getpid())
  cable = Cable()
  if os.path.exists(STREAMING_FLAG):
    print("The comma restarted while it was streaming, so autostart stayed off. Run start to use it again.", flush=True)
    guard_cable(cable)
    return
  remember_running(os.getpid())
  if wait_for_openpilot(cable):
    discard(WAITING_FILE)
    supervise(cable)
  else:
    discard(PID_FILE)
    guard_cable(cable)


def main(command):
  internal = {"selftest": load_webrtcd, "serve": serve, "supervise": supervise, "boot": boot, "network-helper": network_helper,
              "cable-helper": cable_helper, "bluetooth-helper": bluetooth_helper}
  public = {"check": check, "start": start, "stop": stop, "status": status, "newkey": newkey}
  if command in internal:
    internal[command]()
    return 0
  if command == "autostart":
    return autostart(sys.argv[2] if len(sys.argv) > 2 else "")
  if command == "network":
    return network_command(*[*sys.argv[2:4], ""][:2])
  if command == "cable":
    return set_cable(sys.argv[2] if len(sys.argv) > 2 else "")
  if command == "bluetooth":
    return set_bluetooth(sys.argv[2] if len(sys.argv) > 2 else "")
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
