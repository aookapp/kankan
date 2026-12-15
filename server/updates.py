"""Read-only Android updates for one app, behind a local HTTPS reverse proxy."""

import argparse
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
from pathlib import Path
import re
import stat
import sys

# A client header is a compatibility filter. Only serve files approved for distribution.
UPDATE_CLIENT = re.compile(r"KankanLive/(?:[0-9]+\.[0-9]+\.[0-9]+|Android)")
PACKAGE_ID = re.compile(r"[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+")
DIR_FLAGS = os.O_RDONLY | getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0)
READ_FLAGS = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0)


def plain(info, kind):
    reparse = getattr(info, "st_file_attributes", 0) & getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0x400)
    if not kind(info.st_mode) or reparse:
        raise OSError("BAD_ENTRY")
    return info


@contextmanager
def regular_file(folder, name):
    if os.name == "nt":
        file = folder / name
        info = plain(file.lstat(), stat.S_ISREG)
        fd = os.open(file, READ_FLAGS | os.O_BINARY)
    else:
        fd = os.open(name, READ_FLAGS, dir_fd=folder)
    try:
        actual = plain(os.fstat(fd), stat.S_ISREG)
        if actual.st_size <= 0 or (os.name == "nt" and not os.path.samestat(info, actual)):
            raise OSError("NOT_READY")
        with os.fdopen(fd, "rb", closefd=False) as stream:
            yield stream, actual.st_size
    finally:
        os.close(fd)


@contextmanager
def update_asset(root, name):
    plain(root.lstat(), stat.S_ISDIR)
    folder = root if os.name == "nt" else os.open(root, DIR_FLAGS)
    try:
        with regular_file(folder, name) as value:
            yield value
    finally:
        if os.name != "nt":
            os.close(folder)


class UpdateServer(ThreadingHTTPServer):
    def __init__(self, directory, package, port=8080):
        if not PACKAGE_ID.fullmatch(package):
            raise ValueError("Invalid Android package name")
        self.root = Path(directory).absolute()
        plain(self.root.lstat(), stat.S_ISDIR)
        self.manifest = f"/updates/{package}.json"
        self.apk = re.compile(r"/updates/" + re.escape(package) + r"-([1-9][0-9]{0,9})\.apk")
        super().__init__(("127.0.0.1", port), Handler)

    def resource(self, path):
        if path == self.manifest:
            return "application/json", 32 * 1024
        match = self.apk.fullmatch(path)
        if match and int(match.group(1)) <= 2147483647:
            return "application/vnd.android.package-archive", 128 * 1024 * 1024
        return None

    def handle_error(self, request, client_address):
        print("ORIGIN_REQUEST_FAILED", file=sys.stderr)


class Handler(BaseHTTPRequestHandler):
    timeout = 15

    def log_message(self, *args):
        pass

    def reply(self, status, length=0, media=None):
        self.close_connection = True
        self.send_response_only(status)
        self.send_header("Connection", "close")
        self.send_header("Cache-Control", "private, no-store")
        if media:
            self.send_header("Content-Type", media)
            self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Length", str(length))
        if status == 405:
            self.send_header("Allow", "GET, HEAD")
        self.end_headers()

    def send_error(self, code, message=None, explain=None):
        # Never echo a path, header or method from malformed requests.
        self.reply(405 if code == 501 else code)

    def serve(self, head):
        # Reject normalized request targets and any extra path or query components.
        words = self.requestline.split()
        resource = self.server.resource(self.path)
        if len(words) != 3 or words[1] != self.path or resource is None:
            return self.reply(404)
        agents = self.headers.get_all("User-Agent", [])
        if len(agents) != 1 or not UPDATE_CLIENT.fullmatch(agents[0]):
            return self.reply(403)
        media, limit = resource
        name = self.path.rsplit("/", 1)[1]
        started = False
        try:
            # Hold the same file descriptor across a manifest replacement.
            with update_asset(self.server.root, name) as (stream, size):
                if size > limit:
                    return self.reply(404)
                started = True
                self.reply(200, size, media)
                if not head:
                    remaining = size
                    while remaining:
                        chunk = stream.read(min(64 * 1024, remaining))
                        if not chunk:
                            break
                        self.wfile.write(chunk)
                        remaining -= len(chunk)
        except (ValueError, OSError):
            if not started:
                self.reply(404)

    def do_GET(self):
        self.serve(False)

    def do_HEAD(self):
        self.serve(True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--package", required=True)
    parser.add_argument("--port", type=int, default=8080)
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("Use a port between 1 and 65535")
    try:
        with UpdateServer(args.directory, args.package, args.port) as server:
            server.serve_forever()
    except (OSError, ValueError):
        parser.error("Check the update directory, application ID and local port")
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
