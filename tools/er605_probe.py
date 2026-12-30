#!/usr/bin/env python3
"""Read-only format check for a TP-Link ER605 in standalone mode.

Run:  python er605_probe.py            (router at 192.168.0.1)
      python er605_probe.py 10.0.0.1   (another address)

It signs in once, reads settings and the router's own web page code, and saves
er605-probe.zip next to this script. It never changes a setting; it only signs in, reads and signs out.
Your password is only sent to the router and is not saved. Passwords, keys,
account names, public IPs and MAC addresses are masked before saving.
Needs Python 3.8+ and nothing else.
"""
import getpass, hashlib, http.client, ipaddress, json, re, ssl, sys, zipfile
from pathlib import Path
from urllib.parse import urlencode

READS = """
admin/firmware upgrade|admin/interface status2|admin/interface_wan status|admin/online online
admin/online state|admin/online interface|admin/ipv6 wanv6_status_info
admin/sys_status all_usage|admin/sys_status cpu_usage|admin/sys_status mem_usage|admin/sys_status cpu_num
admin/status temperature|admin/time settings|admin/traffic status|admin/traffic lists
admin/ipstats list|admin/ipstats setting|admin/balance line_backup|admin/balance balance_basic
admin/dhcps setting|admin/dhcps server|admin/dhcps lan|admin/dhcps client|admin/dhcps reservation
admin/nat vs|admin/nat setting|admin/nat dmz
admin/wireguard wireguard|admin/wireguard peers
admin/ddns provider|admin/ddns tplink|admin/ddns noip|admin/ddns dyndns|admin/tpddns tpddns
admin/noipddns noipddns|admin/dynddns dynddns|admin/cmxddns cmxddns|admin/phddns phddns
admin/ifstat list|admin/ifstat switch|admin/switch state|admin/switch statistic|admin/imb arp_list
admin/customddns customddns|admin/reboot_schedule reboot_schedule|admin/menu advanced_menu
admin/access_ctl acl_inner|admin/mac_filter mode|admin/mac_filter black_list|admin/mac_filter white_list
admin/upnp upnp_global|admin/upnp server_rule|admin/mdns mdns|admin/mdns rules|admin/nat one_nat|admin/nat pt|admin/nat alg
admin/route config|admin/policy_route policy_route|admin/qos_ctl status|admin/qos_ctl bandwidth
admin/session_limits status|admin/session_limits rule_list|admin/session_limits monitor
admin/dnsproxy_security doh_global|admin/dnsproxy_security doh_servers|admin/dnsproxy_security dot_global
admin/dnsproxy_security dot_servers|admin/dnsproxy_security cache_setup|admin/dnsproxy_security dns_override
admin/remote_mngt remote_mngt|admin/imb setting|admin/imb bind_list|admin/arplist getlist
admin/url_filter enable|admin/url_filter url_list|admin/webfilter webfilter_global|admin/webfilter webfilter_list
admin/vlansetting vlansettinglist|admin/vlansetting portsettinglist|admin/vpn_server vpn_server|admin/vpn_client client
admin/time_mngt timeobj_list|admin/ipgroup group|admin/firmware config
"""

SECRET = re.compile(r"pass|pwd|psk|secret|token|user|account|email|domain|private|public_?key|"
                    r"pre_?shared|_key$|^sn$|serial|device_?id", re.I)
MAC = re.compile(r"\b(?:[0-9A-Fa-f]{2}([-:]))(?:[0-9A-Fa-f]{2}\1){4}[0-9A-Fa-f]{2}\b")
IP = re.compile(r"(?<![\d.])\d{1,3}(?:\.\d{1,3}){3}(?![\d.])")
IP6 = re.compile(r"(?<![\w:])[23][0-9A-Fa-f]{3}:[0-9A-Fa-f:]+")
KEY44 = re.compile(r"[A-Za-z0-9+/]{43}=")
macs = {}


def mask_text(text):
    def mac(m):
        n = macs.setdefault(re.sub("[-:]", "", m[0]).lower(), len(macs) + 1)
        return m[1].join(["02", "00", "00", "00", "%02X" % (n >> 8), "%02X" % (n & 255)])

    def ip(m):
        try:
            a = ipaddress.ip_address(m[0])
        except ValueError:
            return m[0]
        return "203.0.113.1" if a.is_global else m[0]

    text = KEY44.sub("<key>", text)
    text = MAC.sub(mac, text)
    return IP6.sub("2001:db8::1", IP.sub(ip, text))


def mask(value, name=""):
    if isinstance(value, dict):
        return {k: mask(v, k) for k, v in value.items()}
    if isinstance(value, list):
        return [mask(v, name) for v in value]
    if isinstance(value, (str, int)) and not isinstance(value, bool) and SECRET.search(name):
        # Keep on/off-style values: they show the format and give nothing away.
        if str(value).lower() in ("", "0", "1", "on", "off", "--", "none"):
            return value
        return "<masked, %d characters>" % len(str(value))
    return mask_text(value) if isinstance(value, str) else value


class Router:
    def __init__(self, host, port=443):
        self.host, self.port = host, port
        self.stok, self.cookie, self.pin = "", None, None
        # The router signs its own certificate, so there is no authority to check
        # it against. Every connection must show the same one as the first did.
        self.tls = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        self.tls.check_hostname = False
        self.tls.verify_mode = ssl.CERT_NONE
        try:
            self.tls.set_ciphers("DEFAULT:@SECLEVEL=0")  # routers often use small keys
        except ssl.SSLError:
            pass

    def request(self, method, path, body=None):
        c = http.client.HTTPSConnection(self.host, self.port, timeout=15, context=self.tls)
        try:
            c.connect()
            pin = hashlib.sha256(c.sock.getpeercert(binary_form=True)).hexdigest()
            if self.pin is None:
                self.pin = pin
            elif self.pin != pin:
                raise RuntimeError("The router's certificate changed midway, so I stopped.")
            headers = {"Referer": "https://%s/webpages/login.html" % self.host,
                       "X-Requested-With": "XMLHttpRequest"}
            if body is not None:
                headers["Content-Type"] = "application/x-www-form-urlencoded; charset=UTF-8"
            if self.cookie:
                headers["Cookie"] = self.cookie
            c.request(method, path, body, headers)
            r = c.getresponse()
            cookie = r.getheader("Set-Cookie")
            if cookie:
                self.cookie = cookie.split(";")[0]
            return r.status, r.read()
        finally:
            c.close()

    def call(self, path, form, payload):
        raw = payload if isinstance(payload, str) else urlencode({"data": json.dumps(payload)})
        status, data = self.request(
            "POST", "/cgi-bin/luci/;stok=%s/%s?form=%s" % (self.stok, path, form), raw)
        try:
            return json.loads(data)
        except ValueError:
            return {"http_status": status, "not_json": data[:200].decode("utf-8", "replace")}

    def login(self, user, password):
        first = self.call("login", "login", {"method": "get"})
        try:
            n, e = (int(x, 16) for x in first["result"]["password"][:2])
        except (KeyError, TypeError, ValueError):
            sys.exit("The sign-in page isn't in the format I expected. Send me this line:\n%s"
                     % json.dumps(first)[:600])
        up = first["result"].get("uptime")
        if up is None:
            up = (self.call("locale", "lang", "operation=read").get("result") or {}).get("uptime")
        if up is None:
            # A wrong guess would count as a failed sign-in, so stop instead.
            sys.exit("The router didn't report its uptime, which sign-in needs. I didn't try.")
        width = (n.bit_length() + 7) // 8
        secret = ("%s_%s" % (password, up)).encode()
        if len(secret) > width:
            sys.exit("That password is too long for the router's sign-in.")
        cipher = pow(int.from_bytes(secret.ljust(width, b"\0"), "big"), e, n)
        answer = self.call("login", "login", {"method": "login", "params": {
            "username": user, "password": format(cipher, "0%dx" % (width * 2))}})
        if str(answer.get("error_code")) == "710":
            sys.exit("Someone is already signed in to the router. Sign out of its web page, or wait "
                     "about 10 minutes for the old session to end, then run this again.")
        if str(answer.get("error_code")) != "0":
            sys.exit("The router refused the sign-in (code %s; 700 means a wrong username or "
                     "password).\nRepeated failures can lock the account, so check the password on "
                     "the router's web page before you retry." % answer.get("error_code"))
        self.stok = answer["result"]["stok"]


def web_code(router):
    """The router's own page code. It shows what the web page sends when saving."""
    todo = ["/webpages/pages/frame/advanced.html", "/webpages/pages/userrpm/firmware_upgrade.html",
            "/webpages/index.html", "/webpages/login.html"]
    seen, files, size = set(todo), {}, 0
    while todo and len(seen) < 900 and size < 25_000_000:
        path = todo.pop(0)
        try:
            status, data = router.request("GET", path)
        except (OSError, http.client.HTTPException):
            continue
        if status != 200 or not data:
            continue
        text = data.decode("utf-8", "replace")
        files[path] = text
        size += len(data)
        found = re.findall(r"""["'(=]\s*(?:\./|/webpages/|\.\./)*((?:[\w~.-]+/)*[\w~.-]+\.(?:js|html))\b""", text)
        if "webpack" in text or "chunk" in text:
            found += ["js/%s.%s.js" % p for p in re.findall(r'"?([\w~-]+)"?:"([0-9a-f]{8,20})"', text)]
        if path.endswith("/advanced.html"):  # the menu, which names every settings page
            found += ["pages/userrpm/" + p for p in re.findall(r'url: ?"([\w-]+\.html)"', text)]
        for f in found:
            f = "/webpages/" + f
            if f not in seen and ".." not in f:
                seen.add(f)
                todo.append(f)
        print("\r  %d page files read" % len(files), end="", flush=True)
    print()
    return files


def main():
    host, _, port = (sys.argv[1] if len(sys.argv) > 1 else "192.168.0.1").partition(":")
    try:
        if not ipaddress.ip_address(host).is_private:
            raise ValueError
    except ValueError:
        sys.exit("Use the router's local address, such as 192.168.0.1.")
    print("Router: %s   (this signs you out of its web page if it's open)" % host)
    user = input("Username [admin]: ").strip() or "admin"
    password = getpass.getpass("Password (stays hidden while you type): ")
    if not password:
        sys.exit("No password entered.")
    router = Router(host, int(port or 443))
    try:
        router.login(user, password)
    except (OSError, http.client.HTTPException) as e:
        sys.exit("Couldn't reach the router: %s" % e)
    print("Signed in. Reading settings...")
    out = {}
    try:
        for item in READS.replace("\n", "|").split("|"):
            if not item.strip():
                continue
            path, form = item.split()
            try:
                out["%s?form=%s" % (path, form)] = mask(router.call(path, form, {"method": "get"}))
            except (OSError, http.client.HTTPException) as e:
                out["%s?form=%s" % (path, form)] = {"failed": str(e)}
        code = web_code(router)
    finally:
        try:
            router.call("admin/system", "logout", {"method": "set"})
        except Exception:
            pass
    target = Path(__file__).resolve().with_name("er605-probe.zip")
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("settings.json", json.dumps(out, indent=2))
        for path, text in code.items():
            z.writestr("web" + path, text)
    good = sum(str(v.get("error_code")) == "0" for v in out.values() if isinstance(v, dict))
    pages = sum(p.startswith("/webpages/pages/userrpm/") for p in code)
    print("%d settings page files saved." % pages)
    print("%d of %d settings reads answered." % (good, len(out)))
    print("Saved %s\nOpen settings.json inside it to see what you'd be sharing." % target)


if __name__ == "__main__":
    main()
