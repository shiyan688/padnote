"""Start the installed assistant normally and verify its management and pinned TLS endpoints."""
from contextlib import ExitStack
import hashlib
import http.client
import json
import re
from pathlib import Path
import socket
import ssl
import subprocess
import sys
import tempfile
import time


def main(install_root):
    with ExitStack() as reservations:
        ports = []
        for _ in range(3):
            sock = reservations.enter_context(socket.socket())
            sock.bind(("127.0.0.1", 0))
            ports.append(sock.getsockname()[1])
    admin, api, lan = ports
    with tempfile.TemporaryDirectory(prefix="padnote-installed-smoke-") as tmp:
        root = Path(tmp)
        state = root / "state"
        log = root / "startup.log"
        with log.open("wb") as output:
            child = subprocess.Popen(
                [install_root / "runtime/python.exe", install_root / "start.py",
                 "--no-browser", "--lan", "--state-dir", state,
                 "--admin-port", str(admin), "--api-port", str(api), "--lan-port", str(lan)],
                stdout=output, stderr=output)
            try:
                deadline = time.monotonic() + 40
                while time.monotonic() < deadline and child.poll() is None:
                    try:
                        client = http.client.HTTPConnection("127.0.0.1", admin, timeout=1)
                        try:
                            client.request("GET", "/")
                            reply = client.getresponse()
                            if reply.status == 200 and b"PadNote" in reply.read():
                                break
                        finally:
                            client.close()
                    except OSError:
                        pass
                    time.sleep(.25)
                else:
                    records = [line for line in log.read_text(errors="replace").splitlines()
                               if line.startswith("PADNOTE_STARTUP_ERROR ")]
                    for line in records:
                        row = json.loads(line.split(" ", 1)[1])
                        print({k:row.get(k) for k in ("phase","category","exception","errno","winerror")})
                    if any('"lan-identity"' in line for line in records):
                        subprocess.run([install_root / "runtime/python.exe", Path(__file__).resolve(),
                                        str(install_root), "--diagnose-lan"], check=False)
                    raise RuntimeError(f"Installed assistant failed to start (exit {child.poll()})")
                pem = (state / "lan-cert.pem").read_text(encoding="ascii")
                # A LAN QR pins this exact certificate. Verify that pin before sending any HTTP.
                ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
                ctx.check_hostname = False
                ctx.verify_mode = ssl.CERT_NONE
                with socket.create_connection(("127.0.0.1", lan), timeout=4) as raw:
                    with ctx.wrap_socket(raw, server_hostname="localhost") as tls:
                        expected = ssl.PEM_cert_to_DER_cert(pem)
                        if hashlib.sha256(tls.getpeercert(binary_form=True)).digest() != hashlib.sha256(expected).digest():
                            raise RuntimeError("Installed service presented another certificate")
                        tls.sendall(b"GET /padnote/v1/missing HTTP/1.0\r\nHost: localhost\r\n\r\n")
                        if not tls.recv(256).startswith(b"HTTP/"):
                            raise RuntimeError("Device service failed to answer on the pinned TLS channel")
            finally:
                if child.poll() is None:
                    child.terminate()
                child.wait(timeout=10)
    print("Verified installed assistant management page and pinned LAN TLS service")


def diagnose_lan(install_root):
    # Only inspect a second, empty CI state. Print known operation names, never command/data.
    sys.path.insert(0, str(install_root))
    from padnote_assistant import lan
    run = subprocess.run

    def inspect_powershell(command, **options):
        if Path(command[0]).name.lower() != "powershell.exe":
            return run(command, **options)
        options["stderr"] = subprocess.PIPE
        try:
            return run(command, **options)
        except subprocess.CalledProcessError as error:
            detail = error.stderr or ""
            for pattern in (r"FullyQualifiedErrorId\s*:\s*([A-Za-z0-9_.:,]+)",
                            r"At line:(\d+)", r"PADNOTE_ACL_([A-Z_]+)"):
                match = re.search(pattern, detail)
                if match:
                    print("Windows ACL diagnostic", match.group(1))
            for label in ("unexpected explicit ACE", "owner mismatch", "DACL is not protected",
                          "unexpected ACE count", "access is denied", "unauthorized",
                          "Cannot find an overload", "not recognized", "privilege"):
                if label.lower() in detail.lower():
                    print("Windows ACL diagnostic", label)
            raise

    subprocess.run = inspect_powershell
    with tempfile.TemporaryDirectory(prefix="padnote-lan-ci-") as tmp:
        try:
            lan.load_or_create_identity(Path(tmp))
        except Exception as error:
            while error is not None:
                print("LAN cause", type(error).__name__)
                if isinstance(error, subprocess.CalledProcessError):
                    print("LAN command", Path(error.cmd[0]).name, "exit", error.returncode,
                          [x for x in error.cmd if x in ("/setowner", "/grant:r", "/inheritance:r", "/reset")])
                elif isinstance(error, ImportError):
                    print("LAN import", error.name)
                else:
                    for label in ("certificate support", "private key", "missing user SID", "ACL verification"):
                        if label in str(error):
                            print("LAN check", label)
                error = error.__cause__
            raise SystemExit(1)


if __name__ == "__main__":
    dest = Path(sys.argv[1])
    if "--diagnose-lan" in sys.argv:
        diagnose_lan(dest)
    else:
        main(dest)
