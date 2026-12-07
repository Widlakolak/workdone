"""Wewnętrzne HTTP dla pojedynczej, ograniczonej inferencji."""

from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
from pathlib import Path
import re
import socket
from socketserver import ThreadingMixIn
from threading import BoundedSemaphore, Thread, Timer

from artifacts import DIMENSIONS, IntegrityError, MODEL_ID, REPRESENTATION, decode
from inference import Model, normalize, process_deadline

MAX_BODY = 32 * 1024
DEADLINE = 20
SOCKET_TIMEOUT = 1


def input_request(raw):
    value = decode(raw)
    if not isinstance(value, dict) or set(value) != {"input", "purpose", "modelId"}:
        raise ValueError("invalid schema")
    if value["modelId"] != MODEL_ID or value["purpose"] not in ("QUERY", "PASSAGE"):
        raise ValueError("invalid identity")
    text = normalize(value["input"])
    if text in ("query:", "passage:"):
        raise ValueError("invalid input")
    return text, value["purpose"]


class Server(ThreadingMixIn, HTTPServer):
    daemon_threads = True
    request_queue_size = 8

    def __init__(self, address):
        self.state = "INITIALIZING"
        self.model = None
        self.inference_slot = BoundedSemaphore(1)
        self.connections = BoundedSemaphore(8)
        super().__init__(address, Handler)

    def process_request(self, request, address):
        if not self.connections.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, address)
        except BaseException:
            self.connections.release()
            raise

    def process_request_thread(self, request, address):
        try:
            super().process_request_thread(request, address)
        finally:
            self.connections.release()

    def handle_error(self, request, client_address):
        pass

    def initialize(self, path):
        try:
            with process_deadline(60):
                model = Model(path)
            with process_deadline(DEADLINE):
                model.embed("Tworzenie usług serwerowych", "QUERY")
            self.model = model
            self.state = "READY"
        except FileNotFoundError:
            self.state = "MODEL_MISSING"
        except IntegrityError:
            self.state = "MODEL_INTEGRITY_FAILED"
        except Exception:
            self.state = "RUNTIME_UNAVAILABLE"


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(SOCKET_TIMEOUT)

    def handle(self):
        def disconnect():
            try:
                self.connection.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass

        # Ogranicza też połączenia, które przesyłają dane po jednym bajcie.
        timer = Timer(SOCKET_TIMEOUT, disconnect)
        timer.daemon = True
        self.read_deadline = timer
        timer.start()
        try:
            super().handle()
        finally:
            timer.cancel()

    def log_message(self, *_):
        pass

    def send_error(self, code, message=None, explain=None):
        self.reply(code, {"state": "INVALID_REQUEST"})

    def reply(self, status, payload):
        raw = json.dumps(payload, separators=(",", ":"), allow_nan=False).encode("ascii")
        if len(raw) > MAX_BODY:
            status, raw = 500, b'{"state":"FAILED"}'
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        self.read_deadline.cancel()
        if self.path == "/health/live":
            self.reply(200, {"state": "LIVE"})
        elif self.path == "/health/ready":
            state = self.server.state
            if state == "READY":
                self.reply(200, {"state": state, "identity": self.server.model.identity})
            else:
                self.reply(503, {"state": state})
        else:
            self.reply(404, {"state": "NOT_FOUND"})

    def do_POST(self):
        if self.path != "/v1/embeddings":
            self.reply(404, {"state": "NOT_FOUND"})
            return
        lengths = self.headers.get_all("Content-Length") or []
        if (len(lengths) != 1 or not re.fullmatch(r"[0-9]{1,10}", lengths[0])
                or "Transfer-Encoding" in self.headers
                or self.headers.get_content_type() != "application/json"):
            self.reply(400, {"state": "INVALID_REQUEST"})
            return
        length = int(lengths[0])
        if length > MAX_BODY:
            self.reply(413, {"state": "INVALID_REQUEST"})
            return
        try:
            raw = self.rfile.read(length)
            if len(raw) != length:
                raise ValueError("incomplete body")
            text, purpose = input_request(raw)
        except (ValueError, RecursionError):
            self.reply(400, {"state": "INVALID_REQUEST"})
            return
        finally:
            self.read_deadline.cancel()
        if self.server.state != "READY":
            self.reply(503, {"state": self.server.state})
            return
        if not self.server.inference_slot.acquire(blocking=False):
            self.reply(503, {"state": "BUSY"})
            return
        try:
            try:
                with process_deadline(DEADLINE):
                    result = self.server.model.embed(text, purpose)
            except Exception:
                self.server.state = "FAILED"
                self.reply(503, {"state": "FAILED"})
                return
            self.reply(200, {"modelId": MODEL_ID, "dimensions": DIMENSIONS,
                             "representationVersion": REPRESENTATION, **result})
        except OSError:
            pass
        finally:
            self.server.inference_slot.release()


if __name__ == "__main__":
    with Server(("0.0.0.0", 8090)) as server:
        Thread(target=server.initialize, args=(Path(os.getenv("WORKDONE_MODEL_DIR", "/model")),), daemon=True).start()
        server.serve_forever()
