#!/usr/bin/env python3
"""Read-only format check for the TP-Link XZ000-G7 ONT.

Run:  python ont_probe.py                              (192.168.10.1 and 192.168.11.1)
      python ont_probe.py 192.168.10.1                 (one address, or several)

For each ONT it signs in once, saves the web page's own code and the status
values, and signs out. It never changes a setting. The result is ont-probe.zip
next to this script. Your passwords are only sent to the ONTs and are not saved.
Serial numbers, MAC addresses, account names and public IPs are masked.
Needs Python 3.8+ and nothing else.
"""
import getpass, http.client, ipaddress, json, re, sys, time, zipfile
from pathlib import Path
from urllib.parse import quote

SECRET = re.compile(r"pass|pwd|psk|secret|token|user|account|email|domain|private|_key$|^key|phrase|ssid|"
                    r"^sn$|serial|loid|device_?id|onu_?id|uuid", re.I)
MAC = re.compile(r"\b(?:[0-9A-Fa-f]{2}([-:]))(?:[0-9A-Fa-f]{2}\1){4}[0-9A-Fa-f]{2}\b")
IP = re.compile(r"(?<![\d.])\d{1,3}(?:\.\d{1,3}){3}(?![\d.])")
SERIAL = re.compile(r"\bTPLG[0-9A-Fa-f]{8}\b")
TOKEN = re.compile(r"""(token\s*=\s*["'])\w+""", re.I)
AVOID = re.compile(r"logout|reboot|restart|reset|factory|restore|upgrade|softup", re.I)
WANTED = re.compile(r"PON|OPT|FIBER|CPU|MEM|PROC|TEMP|UPTIME|DEV_INFO|DEV2_TIME|DEV2_SYS|LAN_IP|DEV2_ETH_INTF|DEV2_ADT_LAN")
UNWANTED = re.compile(r"^(ACT|ERR|INCLUDE|CMM|HTTP|L)_|PASS|PWD|USER|LOGIN|WLAN|WIFI|LOID|SYSLOG|OPTION|VOICE")
STATUS_PAGE = re.compile(r"status|pon|optic|fiber", re.I)
ZERO = "0,0,0,0,0,0"
macs = {}


def mask_text(text):
    def mac(m):
        n = macs.setdefault(re.sub("[-:]", "", m[0]).lower(), len(macs) + 1)
        return m[1].join(["02", "00", "00", "00", "%02X" % (n >> 8), "%02X" % (n & 255)])

    def ip(m):
        try:
            return "203.0.113.1" if ipaddress.ip_address(m[0]).is_global else m[0]
        except ValueError:
            return m[0]

    return TOKEN.sub(r"\1masked", SERIAL.sub("TPLG00000000", IP.sub(ip, MAC.sub(mac, text))))


def mask(value, name="", strict=False):
    if isinstance(value, dict):
        return {k: mask(v, k, strict) for k, v in value.items()}
    if isinstance(value, list):
        return [mask(v, name, strict) for v in value]
    if isinstance(value, (str, int)) and not isinstance(value, bool):
        hide = SECRET.search(name) or strict and not re.search("stat|stack|error|enable|mode|type", name, re.I)
        if hide:
            return value if len(str(value)) < 3 else "<masked, %d characters>" % len(str(value))
    return mask_text(value) if isinstance(value, str) else value


class Ont:
    def __init__(self, host):
        self.host, self.cookies, self.token, self.notes = host, {}, None, []

    def request(self, method, path, body=None):
        c = http.client.HTTPConnection(self.host, 80, timeout=10)
        try:
            headers = {"Referer": "http://%s/" % self.host, "User-Agent": "Mozilla/5.0", "Accept": "*/*"}
            if self.cookies:
                headers["Cookie"] = "; ".join("%s=%s" % i for i in self.cookies.items())
            if self.token:
                headers["TokenID"] = self.token
            if body is not None:
                headers["Content-Type"] = "json"  # what its own page sends
            c.request(method, path, body or ("" if method == "POST" else None), headers)
            r = c.getresponse()
            for k, v in r.getheaders():
                if k.lower() == "set-cookie" and "=" in v:
                    name, _, value = v.split(";")[0].partition("=")
                    self.cookies[name.strip()] = value.strip()
            return r.status, r.read().decode("utf-8", "replace")
        finally:
            c.close()

    def number(self, name, text):
        m = re.search(r"\b%s\s*=\s*[\"']?(\d+)" % name, text)
        return int(m[1]) if m else None

    def login(self, password):
        """Signs in the way the page does. Returns the signed-in page, or None with a reason printed."""
        page = self.request("GET", "/")[1]
        if self.number("forbidFlag", page):
            print("  It's locked after failed sign-ins. Try again in 10 minutes.")
            return None
        failed = self.number("authTimes", page) or 0
        busy = self.request("POST", "/cgi/getBusy")[1]
        self.notes.append("getBusy: %s" % busy[:200])
        if self.number("isLogined", busy):
            print("  Someone is signed in to its web page. Continuing signs them out.")
            if input("  Continue? [y/N]: ").strip().lower() != "y":
                return None
        # The page puts the password in the address as typed, and a browser then escapes only these.
        typed = re.sub(r"""[ "#<>]|[^\x20-\x7e]""", lambda m: quote(m[0]), password)
        status, answer = self.request("POST", "/cgi/login?UserName=user&Passwd=%s&Action=1&LoginStatus=0" % typed)
        self.notes.append("login: HTTP %s, %s, cookies: %s" % (status, mask_text(answer)[:200], ", ".join(self.cookies) or "none"))
        page = self.request("GET", "/")[1]
        token = re.search(r"""\btoken\s*=\s*["'](\w+)["']""", page)
        if token:
            self.token = token[1]
            return page
        now = self.number("authTimes", page) or 0
        self.notes.append("no token afterwards, failed tries %d, then %d" % (failed, now))
        print("  It refused the password. That was the only try I made." if now > failed
              else "  The sign-in didn't take, and it isn't counted as a wrong password.")
        return None

    def read(self, oid, many):
        body = {"data": {"stack": ZERO, "pstack": ZERO}, "operation": "gl" if many else "go", "oid": oid}
        status, answer = self.request("POST", "/cgi?9", json.dumps(body, separators=(",", ":")) + "\r\n")
        try:
            return mask(json.loads(answer), strict="AUTH" in oid)
        except ValueError:
            return "HTTP %s: %s" % (status, mask_text(answer)[:200])

    def logout(self):
        body = {"data": {"stack": ZERO, "pstack": ZERO}, "operation": "cgi", "oid": "/cgi/logout"}
        self.notes.append("logout: %s" % self.request("POST", "/cgi?9", json.dumps(body, separators=(",", ":")) + "\r\n")[1][:100])


def web_code(ont, page):
    files = {"/signed-in": page}

    def names(text):
        out = []
        for name in re.findall(r"""["'(=]\s*(?:\.{0,2}/)*((?:[\w-]+/)*[\w.-]+\.(?:js|html?))\b""", text):
            out += ["/" + name] + (["/main/" + name, "/frame/" + name] if "/" not in name and not name.endswith(".js") else [])
        return out

    todo = ["/main/status.htm", "/frame/menu.htm", "/js/proxy.js", "/js/lib.js", "/js/oid_str.js"] + names(page)
    seen = set(todo)
    while todo and len(files) < 300 and len(seen) < 900:
        path = todo.pop(0)
        if AVOID.search(path):
            continue
        try:
            status, text = ont.request("GET", path)
        except (OSError, http.client.HTTPException):
            continue
        if status != 200 or not text:
            continue
        files[path] = text
        for f in names(text):
            if f not in seen:
                seen.add(f)
                todo.append(f)
        print("\r  %d page files read" % len(files), end="", flush=True)
    print()
    return files


def probe(host, password):
    ont, files, values = Ont(host), {}, {}
    try:
        page = ont.login(password)
        if page is None:
            return {"notes.txt": "\n".join(ont.notes)}, 0
        print("  Signed in. Reading its pages and values...")
        try:
            files = web_code(ont, page)
            found = set()
            for path, text in files.items():
                for n in re.findall(r"\b[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+\b", text):
                    if (WANTED.search(n) or n.startswith("DEV2_") and path.endswith(".htm") and STATUS_PAGE.search(path)) and not UNWANTED.search(n):
                        found.add(n)
            for name in sorted(found)[:120]:
                for many in (False, True):
                    try:
                        values["%s %s" % (name, "list" if many else "one")] = ont.read(name, many)
                    except (OSError, http.client.HTTPException) as e:
                        values["%s %s" % (name, "list" if many else "one")] = "failed: %s" % e
                print("\r  %d values read" % len(values), end="", flush=True)
            print()
        finally:
            try:
                ont.logout()
            except (OSError, http.client.HTTPException):
                pass
    except (OSError, http.client.HTTPException) as e:
        print("  Lost the connection: %s" % e)
        ont.notes.append("connection: %r" % e)
    out = {"web" + p: mask_text(t) for p, t in files.items()}
    out["values.json"] = json.dumps(values, indent=1)
    out["notes.txt"] = "\n".join(ont.notes).replace(password, "<password>")
    return out, sum(isinstance(v, dict) and v.get("success") is True for v in values.values())


def main():
    hosts = sys.argv[1:] or ["192.168.10.1", "192.168.11.1"]
    for host in hosts:
        try:
            if not ipaddress.ip_address(host).is_private:
                raise ValueError
        except ValueError:
            sys.exit("Use the ONT's local address, such as 192.168.10.1.")
    saved, password = {}, ""
    for host in hosts:
        print("\nONT at %s" % host)
        password = getpass.getpass("Password (hidden%s): " % (", or press Enter for the same as before" if password else "")) or password
        if not password:
            sys.exit("No password entered.")
        files, good = probe(host, password)
        saved.update({"%s/%s" % (host, k): v for k, v in files.items()})
        print("  %d status values answered." % good)
    target = Path(__file__).resolve().with_name("ont-probe.zip")
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as z:
        for name, text in saved.items():
            z.writestr(re.sub(r"[^\w./-]", "_", name), text)
    print("\nSaved %s\nOpen it to see what you'd be sharing: values.json holds what was read." % target)


if __name__ == "__main__":
    main()
