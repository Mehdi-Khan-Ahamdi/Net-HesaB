import socket
import time

MODEM_IP = "192.168.1.1"
MODEM_PORT = 23
USERNAME = "admin"
PASSWORD = "admin"  # رمز پنل مودم خودت


def send_telnet_commands(commands):
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.settimeout(5)
    s.connect((MODEM_IP, MODEM_PORT))

    def read_until(delay=0.5):
        time.sleep(delay)
        try:
            return s.recv(8192).decode("utf-8", errors="ignore")
        except (socket.timeout, ConnectionResetError, OSError):
            return ""

    read_until(0.7)
    s.sendall((USERNAME + "\r\n").encode())
    read_until(0.4)
    s.sendall((PASSWORD + "\r\n").encode())
    read_until(0.7)
    s.sendall(b"sh\r\n")
    read_until(0.7)

    output = ""
    for cmd in commands:
        try:
            s.sendall((cmd + "\r\n").encode())
            output += read_until(0.7)
        except OSError:
            break

    s.close()
    return output


def allow_mac(mac: str):
    mac_12 = mac.replace(":", "").lower()
    send_telnet_commands(["configuration", f"wlan acladdr {mac_12}", "wlan restart", "end"])


def block_mac(mac: str):
    mac_12 = mac.replace(":", "").lower()
    send_telnet_commands(["configuration", f"no wlan acladdr {mac_12}", "wlan restart", "end"])