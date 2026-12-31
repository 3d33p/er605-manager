#!/usr/bin/env python3
"""A pretend ER605 for testing the app: python mock_router.py [port]

Sign in with admin / test-password. The next port up is a pretend ONT, with the password `ont-password !`. All names and addresses are made up.
"""
import base64, hashlib, http.server, json, re, ssl, subprocess, sys, tempfile, threading, time
from urllib.parse import parse_qs, quote

BOOT = time.time() - 718000
USER, PASSWORD = "admin", "test-password"
N = P = None


def prime(start):
    n = start | 1
    while not all(pow(a, n - 1, n) == 1 for a in (2, 3, 5, 7)):
        n += 2
    return n


p, q = prime(2 ** 512 + 98765), prime(2 ** 511 + 43210)
N, D = p * q, pow(65537, -1, (p - 1) * (q - 1))


def mac(n):
    return "02-00-00-00-00-%02X" % n


def lan(cid, name, net, lease, first, last, dns):
    return {"cid": cid, "name": name, "ipaddr": net + ".1", "netmask": "255.255.255.0", "vlanid": str(cid),
            "enable": "on", "leasetime": lease, "maxleases": 1024, "pri_dns": dns, "mode": "normal",
            "dhcp_mode": "dhcp_server", "dhcp_opts": {}, "relay_enable": "off", "default": int(cid == 1),
            "ipRangePool": [{"start": net + "." + first, "end": net + "." + last}]}


def reservation(i, n, ip, note, port):
    return {"id": str(i), "mac": mac(n), "ip": ip, "note": quote(note), "bind": "1", "ip_bind": "on",
            "dhcp_option_bind": "off", "enable": "on", "interface": port}


def fake_key(seed):
    return base64.b64encode(hashlib.sha256(seed.encode()).digest()).decode()


def peer(i, name, host):
    return {"id": str(i), "sid": str(1000 + i), "client_name": name, "localIp": "10.1.0.%d" % host, "status": "on", "type": "auto",
            "index": str(i - 1), "public_key": fake_key("pub" + name), "private_key": fake_key(name), "preshared_key": ""}


GRIDS = {
    "admin/dhcps?form=lan": [lan(1, "LAN", "192.168.0", "1440", "100", "199", "192.168.0.1"),
                             lan(2, "IoT", "192.168.1", "120", "50", "199", "1.1.1.1")],
    "admin/dhcps?form=reservation": [
        reservation(1, 1, "192.168.0.2", "Access point", "LAN1"),
        reservation(2, 2, "192.168.0.5", "Home server", "LAN1"),
        reservation(3, 3, "192.168.1.21", "Porch camera", "LAN2"),
        reservation(4, 9, "192.168.1.31", "Desk plug", "LAN2")],
    "admin/nat?form=vs": [
        {"name": "Game_server", "external_port": "25565", "internal_port": "25565", "ipaddr": "192.168.0.5",
         "protocol": "TCP", "interface": ["WAN1", "WAN2"], "enable": "on", "wan_ip": ""},
        {"name": "Camera", "external_port": "8000-8010", "internal_port": "8000-8010", "ipaddr": "192.168.1.21",
         "protocol": "ALL", "interface": ["WAN1"], "enable": "off", "wan_ip": ""}],
    "admin/wireguard?form=wireguard": [
        {"id": "1", "sid": "22", "name": "Home", "local_ipaddr": "10.1.0.1", "listen_port": "51820", "status": "on",
         "private_key": "not-a-real-key", "rx": "16.4 KiB", "tx": "22.4 MiB"}],
    "admin/wireguard?form=peers": [],
    "admin/vpn_server?form=vpn_server": [
        {"sid": "11", "name": "Old_server", "vpn_type": "l2tp", "status": "off", "users": ["a"]},
        {"sid": "22", "name": "Home", "vpn_type": "wireguard", "status": "on", "listen_port_wireguard": "51820",
         "private_key": "not-a-real-key", "public_key": fake_key("server"), "bindif": "WAN1", "mtu": "1420", "ip_pool": "10.1.0.0/24",
         "local_ipaddr": "10.1.0.1", "networktype": "local_network", "local_network": "LAN", ".type": "hidden",
         "peers": [peer(1, "Phone", 2), peer(2, "Laptop", 3)]}],
    "admin/qos?form=rule": [],
    "admin/ipgroup?form=ipscope_reservation": [{"flag": "system", "name": "IP_LAN", "type": "mask", "scope_mask": "192.168.0.0/24"},
                                              {"flag": "user", "name": "Desktop", "type": "range", "scope": "192.168.0.6-192.168.0.6", "comment": ""},
                                              {"flag": "user", "name": "ONTs", "type": "range", "scope": "192.168.10.1-192.168.11.1", "comment": ""},
                                              {"flag": "user", "name": "IP_IOT", "type": "mask", "scope_mask": "192.168.1.0/24", "comment": ""}],
    "admin/ipgroup?form=ipgroup_reservation": [{"flag": "system", "name": "IPGROUP_ANY", "rule_scope": ["IP_LAN"]},
                                              {"flag": "user", "name": "IPGROUP_ADMIN", "rule_scope": ["Desktop"], "comment": ""},
                                              {"flag": "user", "name": "IPGROUP_ONT", "rule_scope": ["ONTs"], "comment": ""},
                                              {"flag": "user", "name": "IPGROUP_IOT", "rule_scope": ["IP_IOT"], "comment": ""}],
    "admin/access_ctl?form=acl_inner": [
        {"iptype": "ipv4", "zone": ["LAN"], "flag": "1", "policy": "DROP", "src": "IPGROUP_ADMIN_REV", "time": "Any", "dest": "IPGROUP_ONT",
         "v6flag": "0", "is_dst": "ipgroup", "user": "1", "is_src": "ipgroup", "dst_domain": {}, "service": "ALL", "name": "ONT_Access_Control",
         "srcIf": "", "destIf": "", "t_label": ["LAN"], "states": ["new", "established", "invalid", "related"]}],
    "admin/service?form=service": [{"name": "ALL"}, {"name": "FTP"}, {"name": "HTTPS"}],
    "admin/balance?form=line_backup": [
        {"state": "off", "slave_iface": "WAN1", "t_master_label": ["WAN/LAN2"], "master_iface": ["WAN2"], "t_slave_label": "WAN1",
         "timeobj": "--", "mode": "fault_all", "submode": "all"}],
    "admin/reboot_schedule?form=reboot_schedule": [],
    "admin/mac_filter?form=black_list": [],
    "admin/customddns?form=customddns": [
        {"name": "home", "domain": "home.example.com", "interface": "WAN1", "t_label": "WAN1",
         "connState": "Online", "enable": "on", "passwd": "x"}],
}
# Fields each page doesn't know about, so must never send back, and how it names entries.
HIDDEN = {
    "admin/dhcps?form=lan": ("vlanid", {"maxleases", "allowInternetAccess"}),
    "admin/dhcps?form=reservation": ("id", {"id"}),
    "admin/vpn_server?form=vpn_server": ("key", {".type", "local_ipaddr"}),
    "admin/balance?form=line_backup": ("key", {"submode"}),
    "admin/reboot_schedule?form=reboot_schedule": ("id", {"id"}),
    "admin/access_ctl?form=acl_inner": ("key", {"flag", "v6flag"}),
}
LEASES = [(1, "ap", "192.168.0.2"), (2, "server", "192.168.0.5"), (4, "Pixel-9", "192.168.0.118"),
          (5, "Work-laptop", "192.168.0.101"), (3, "C210", "192.168.1.21"), (6, "Living-room-TV", "192.168.1.60"),
          (7, "", "192.168.1.61")]


def cpu(k):
    return [abs((i * 7 + k * 5) % 9) + (50 - 4 * abs(i - 42) if abs(i - 42) < 12 else 0) for i in range(60)]


def fixed():
    wan = {"t_proto": "static", "online_state": "1", "t_isup": True, "ipaddr": "203.0.113.20", "t_name": "WAN1",
           "netmask": "255.255.255.0", "gateway": "203.0.113.1", "dns1": "1.1.1.1", "dns2": "1.0.0.1",
           "macaddr": mac(200), "t_label": "WAN1"}
    ports = [{"t_name": "LAN%d" % (i + 1), "t_label": g["name"], "ipaddr": g["ipaddr"], "netmask": g["netmask"],
              "t_isup": True, "online_state": "0"} for i, g in enumerate(GRIDS["admin/dhcps?form=lan"])]
    return {
        "admin/firmware?form=upgrade": {"model": "ER605", "hardware_version": "ER605 v2.30", "firmware_version": VERSION[0]},
        "admin/interface?form=status2": {"normal": ports + [wan, {
            "t_proto": "pppoe", "online_state": "0", "t_isup": False, "macaddr": mac(201), "t_name": "WAN2", "t_label": "WAN/LAN2"}]},
        "admin/sys_status?form=all_usage": {"cpu_usage": {"core1": 7, "core2": 12}, "mem_usage": {"mem": 33},
                                            "cpu_log": {"core1": cpu(1), "core2": cpu(2)}},
        "admin/mac_filter?form=mode": FILTER,
        "admin/balance?form=interface": [{"interface": "WAN1", "t_label": "WAN1", "balance": "1"},
                                         {"interface": "WAN2", "t_label": "WAN/LAN2", "balance": "1"}],
        "admin/upnp?form=server_rule": [{"serviceName": "Game%20console", "protocal": "udp", "internalClient": "192.168.0.101",
                                         "externalPort": "3074", "internalPort": "3074"}],
        "admin/ipstats?form=list": usage(),
        **FORMS,
        "admin/switch?form=state": [{"port": str(i), "state": "connected" if i < 5 else "disconnected",
                                     "speed": {1: "1000M", 4: "100M"}.get(i, "1000M") if i < 5 else "---"} for i in range(1, 6)],
        "admin/time?form=settings": {"run": int(time.time() - BOOT)},
        "admin/dhcps?form=client": [{"macaddr": mac(n), "name": name, "ipaddr": ip, "leasetime": "%d:21:35" % (n % 2 if ip.startswith("192.168.1.") else n),
                                     "interface": "lan"} for n, name, ip in LEASES],
    }


FILTER = {"enable": "off", "filter_mode": "black", "interfaces": ["ALL"], "host_mac": mac(1)}
FORMS = {
    "admin/qos?form=global": {"qos_enable": "off", "threshold_enable": "off", "qos_threshold": "0"},
    "admin/ipstats?form=setting": {"status": "off", "ip": "0.0.0.0", "mask": "0.0.0.0"},
    "admin/balance?form=load_balance": {"global_state": "on", "special_state": "on", "weights": [
        {"is_virtual": "0", "wan_id": "1", "name": "WAN1", "weight": "1"},
        {"is_virtual": "0", "wan_id": "2", "name": "WAN/LAN2", "weight": "1"}]},
    "admin/upnp?form=upnp_global": {"state": "off", "external_iface": {}, "server_iface": ["LAN1"]},
}
SEEN = {"Phone": " 2 minutes, 4 seconds ago", "Laptop": " 3 days, 18 hours, 56 minutes, 23 seconds ago"}
VERSION = ["2.4.5 Build 20260721 Rel.1"]


def form_parts(kind, body):
    """Splits a multipart form into (name, value) pairs, keeping the order."""
    line = b"--" + kind.split("boundary=")[1].encode()
    parts = []
    for part in body.split(line)[1:-1]:
        head, _, value = part[2:-2].partition(b"\r\n\r\n")
        parts.append((re.search(rb'name="(\w+)"', head)[1].decode(), value))
    return parts


def usage():
    """Like the real router, this only sees a network's traffic properly while a limit applies to it."""
    if FORMS["admin/ipstats?form=setting"]["status"] != "on":
        return []
    t, rows = int(time.time()) % 5, []
    limited = [r["network"] for r in GRIDS["admin/qos?form=rule"] if r["enable"] == "on" and r["source_type"] == "network"]
    for ip, down, up, used in (("192.168.0.5", 340, 1210, 912), ("192.168.0.101", 9216, 210, 2480), ("192.168.0.118", 640, 45, 187),
                               ("192.168.1.21", 12, 260, 340), ("192.168.1.60", 3170, 60, 1630), ("192.168.1.61", 0, 0, 0), ("192.168.10.1", 5, 5, 1)):
        net = "LAN" if ip.startswith("192.168.0.") else "IoT"
        seen = FORMS["admin/qos?form=global"]["qos_enable"] == "on" and net in limited
        rows.append({"addr": ip, "rx_bps": str(down + t if down else 0) if seen else "1", "tx_bps": str(up) if seen else "1", "rx_pps": "1", "tx_pps": "1",
                     "rx_bytes": str((used << 20) + t if seen else 3105), "tx_bytes": str((used << 14) if seen and used else 0) if used else "---", "rx_pkts": "9", "tx_pkts": "10"})
    return rows + rows[:1]


class Router(http.server.BaseHTTPRequestHandler):
    session, used = None, 0

    def log_message(self, *args):
        pass

    def reply(self, value, status=200):
        body = value.encode() if isinstance(value, str) else json.dumps(value).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def ok(self, result=None, **more):
        self.reply({"id": 1, "error_code": "0", "result": result if result != [] else {}, **more})

    def do_form(self, page, token, parts):
        """The firmware pages send plain forms, in this exact field order."""
        names, form = [k for k, _ in parts], dict(parts)
        print(page, names, {k: len(v) for k, v in parts}, flush=True)
        if not token or token != Router.session or not page.startswith("admin/firmware?form="):
            return self.reply("Forbidden", 403)
        # Like the real router: backup and firmware uploads have separate addresses.
        if not page.endswith({b"backup": "=config", b"firmware": "=upgrade"}[form["operation"]]):
            return self.reply({"error_code": "1014"})
        if names == ["operation", "pwd"] and form["operation"] == b"backup":
            if form["pwd"] != b"0":
                plain = pow(int(form["pwd"], 16), D, N).to_bytes((N.bit_length() + 7) // 8, "big").rstrip(b"\0")
                print("backup password", plain, flush=True)
            self.send_response(200)
            self.send_header("Content-Length", "4096")
            self.end_headers()
            return self.wfile.write(b"\x01backup" + bytes(4089))
        if names == ["firmware_version", "hardware_version", "keep", "image", "operation"] and form["keep"] == b"on" \
                and form["operation"] == b"firmware" and form["image"][0x1040:].startswith(b"GOOD"):
            VERSION[0] = "2.4.11 Build 20261112 Rel.1"
            self.ok()
            Router.session = None
            return
        self.reply({"error_code": "53101"})

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        token, page = re.match(r"/cgi-bin/luci/;stok=(\w*)/(.*)", self.path).groups()
        if self.headers["Content-Type"].startswith("multipart/"):
            return self.do_form(page, token, form_parts(self.headers["Content-Type"], body))
        body = parse_qs(body.decode())
        msg = json.loads(body["data"][0]) if "data" in body else {}
        method, params = msg.get("method"), msg.get("params", {})
        if method != "get":
            print(page, json.dumps({k: v for k, v in msg.items() if "login" not in page}), flush=True)
        if page == "locale?form=lang":
            return self.ok({"uptime": int(time.time() - BOOT)})
        if page == "login?form=login":
            if method == "get":
                return self.ok({"password": ["%x" % N, "10001"]})
            # A session nobody uses closes by itself, though the real one takes longer.
            if Router.session and time.time() - Router.used < 20:
                return self.reply({"error_code": "710", "result": {"logined_ip": "192.168.0.50"}})
            plain = pow(int(params["password"], 16), D, N).to_bytes((N.bit_length() + 7) // 8, "big").rstrip(b"\0").decode()
            secret, _, up = plain.rpartition("_")
            if (params["username"], secret) != (USER, PASSWORD) or abs(int(up) - (time.time() - BOOT)) > 30:
                return self.reply({"error_code": "700"})
            Router.session, Router.used = "t%d" % time.time_ns(), time.time()
            return self.ok({"stok": Router.session})
        if not token or token != Router.session:
            return self.reply("Forbidden", 403)
        Router.used = time.time()
        if page == "admin/system?form=logout":
            Router.session = None
            return self.ok()
        if page == "admin/firmware?form=config" and method == "reboot":
            Router.session = None
            return self.ok()
        if page == "admin/vpn_server?form=private_key_client" and params.get("bindif") == "WAN1":
            return self.ok({"private_key": fake_key("new"), "public_key": fake_key("pubnew")})
        if method == "get":
            if page.endswith("form=peers"):
                server = GRIDS["admin/vpn_server?form=vpn_server"][1]
                return self.ok([dict(p, last_handshake=SEEN.get(p["client_name"], "0"), rx="1.0 KiB", tx="7.8 MiB") for p in server["peers"]])
            if page in GRIDS:
                return self.ok(GRIDS[page], others={"max_rules": 64})
            data = fixed()
            return self.ok(data[page]) if page in data else self.reply({"error_code": "1014"})
        if page == "admin/mac_filter?form=mode" and method == "set" and set(params) == {"enable", "filter_mode", "interfaces"}:
            FILTER.update(params, interfaces=[params["interfaces"]])
            return self.ok()
        if page in FORMS and method == "set":
            wanted = set(FORMS[page]) - ({"weights"} if params.get("global_state") == "off" else set())
            if set(params) != wanted:
                return self.reply({"error_code": "15101"})
            FORMS[page].update({k: [v] if k.endswith("_iface") and isinstance(v, str) else v for k, v in params.items()})
            return self.ok()
        if "vpn_server" in page and method == "add" and params["new"].get("cache") == "1":
            new = params["new"]["peers"]
            if set(new) != {"sid", "client_name", "type", "public_key", "private_key", "status", "index"}:
                return self.reply({"error_code": "15101"})
            return self.ok({"peers": dict(new, id="9", localIp="10.1.0.4", preshared_key="", allowed_address="")})
        grid = GRIDS.get(page)
        if grid is None:
            return self.reply({"error_code": "1014"})
        key, hidden = HIDDEN.get(page, ("key", set()))
        if key not in params and method != "delete":
            return self.reply({"error_code": "15101"})
        place = None
        if "access_ctl" in page and "new" in params:
            # This form also sends a position and two fixed values that its list doesn't remember.
            place = params["new"].pop("position")
            if params["new"].pop("flag") != "1" or not isinstance(params["new"]["states"], list):
                return self.reply({"error_code": "15101"})
            params["new"]["zone"] = [params["new"]["zone"]]
        if hidden & set(params.get("new", {})):
            return self.reply({"error_code": "15102"})
        if method == "add" and params["old"] == "add":
            entry = dict(params["new"])
            if "id" in params:
                entry["id"] = str(1 + max([int(e["id"]) for e in grid] or [0]))
            if "nat" in page and isinstance(entry["interface"], str):
                entry["interface"] = [entry["interface"]]
            for name in ("rule_scope", "master_iface"):
                if isinstance(entry.get(name), str):
                    entry[name] = [entry[name]]
            if "master_iface" in entry:
                entry.update(t_master_label=entry["master_iface"], t_slave_label=entry["slave_iface"])
            if "reboot" in page:
                entry["next_execute"] = "2027-01-03"
            if "qos" in page and entry["source_type"] == "ip_group" and entry["ip_group"] not in [
                    g["name"] for g in GRIDS["admin/ipgroup?form=ipgroup_reservation"]]:
                return self.reply({"error_code": "15101"})
            grid.insert(int(place) - 1 if place else params["index"], entry)
        elif method == "set" and params["old"] == {k: v for k, v in grid[params["index"]].items() if k not in hidden}:
            new = dict(params["new"])
            for name in ("ipRangePool", "interface"):  # some pages send lists as text
                if name == "ipRangePool" and name in new:
                    new[name] = json.loads(new[name])
            if isinstance(new.get("rule_scope"), str):
                new["rule_scope"] = [new["rule_scope"]]
            grid[params["index"]].update(new)
            if "vpn_server" in page:
                GRIDS["admin/wireguard?form=wireguard"][0]["status"] = new["status"]
        elif method == "delete" and params["index"].isdigit():
            grid.pop(int(params["index"]))
        else:
            return self.reply({"error_code": "15101"})
        self.ok(grid)


class Ont(http.server.BaseHTTPRequestHandler):
    """A pretend XZ000-G7. Its password is ont-password. Like the real one, it hangs up on sign-out."""
    tries, session = 0, None
    DATA = {
        "DEV2_OPTC_GPON_CFG": ("gl", [{"ponType": "GPON", "status": "0", "transceiverTemperature": "8707", "supplyVottage": "3228",
                                       "biasCurrent": "6222", "TXPower": "17654", "RXPower": "11", "ponMode": "EPON", "xponStatus": "registered"}]),
        "DEV2_DEV_INFO": ("go", {"modelName": "XZ000-G7", "softwareVersion": "0.1.0 3.0.0 v6066.0", "upTime": "744140"}),
        "DEV2_MEM_STATUS": ("go", {"total": "24360", "free": "13620"}),
        "DEV2_PROC_STATUS": ("go", {"CPUUsage": "7"})}

    def log_message(self, *args):
        pass

    def reply(self, text, cookie=None):
        self.send_response(200)
        self.send_header("Transfer-Encoding", "chunked")
        if cookie:
            self.send_header("Set-Cookie", cookie + "; path=/")
        self.end_headers()
        body = text.encode()
        self.wfile.write(b"%x\r\n%s\r\n0\r\n\r\n" % (len(body), body))

    def inside(self):
        return Ont.session and "JSESSIONID=" + Ont.session in (self.headers.get("Cookie") or "")

    def do_GET(self):
        self.reply('<script>var token="%s";</script>' % Ont.session if self.inside() else
                   'x.open("POST","/cgi/login?UserName="+name)<script> var authTimes=%d; var forbidFlag=0; '
                   'var modelName="XZ000-G7"; var adminType="user";</script>' % Ont.tries)

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"])).decode()
        print("ONT", re.sub("Passwd=[^&]*", "Passwd=...", self.path), body.strip(), flush=True)
        if self.path == "/cgi/getBusy":
            return self.reply("var isLogined=%d;\nvar isBusy=0;\n$.ret=0;" % bool(Ont.session))
        if self.path.startswith("/cgi/login"):
            if self.path == "/cgi/login?UserName=user&Passwd=ont-password%20!&Action=1&LoginStatus=0":
                Ont.tries, Ont.session = 0, "o%d" % time.time_ns()
                return self.reply("$.ret=0;", "JSESSIONID=" + Ont.session)
            Ont.tries += 1
            return self.reply("$.ret=0;")
        ask = json.loads(body)
        if not self.inside() or self.headers["TokenID"] != Ont.session:
            return self.send_error(403)
        if ask["oid"] == "/cgi/logout":
            Ont.session = None
            return self.connection.close()
        operation, data = Ont.DATA[ask["oid"]]
        self.reply(json.dumps({"success": True, "errorcode": 0, "data": data} if ask["operation"] == operation else {"success": False, "errorcode": 9003}))


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8443
    folder = tempfile.mkdtemp()
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "30", "-subj", "/CN=mock",
                    "-keyout", folder + "/k.pem", "-out", folder + "/c.pem"], check=True, capture_output=True)
    server = http.server.ThreadingHTTPServer(("", port), Router)
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(folder + "/c.pem", folder + "/k.pem")
    server.socket = tls.wrap_socket(server.socket, server_side=True)
    threading.Thread(target=http.server.ThreadingHTTPServer(("", port + 1), Ont).serve_forever, daemon=True).start()
    print("Pretend router on port", port, flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
