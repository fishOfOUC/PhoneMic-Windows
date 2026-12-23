"""
局域网轻量 UDP 自动发现服务（零第三方依赖）。

安全边界：
- 仅在局域网响应手机端 UDP 广播探测（端口 12001）
- 只返回主机名、局域网 IP、端口、认证方式及公钥短指纹（前 8 位）
- 绝不广播 secret_path、完整 PC 公钥或私钥，不破坏任何 E2EE 信任模型
"""

from __future__ import annotations

import json
import logging
import socket
import threading
from typing import Callable, Optional

logger = logging.getLogger(__name__)

DISCOVERY_PORT = 12001
DISCOVER_MAGIC = "PHONEMIC_DISCOVER_V1"
REPLY_MAGIC = "PHONEMIC_HERE_V1"


class LanDiscoveryResponder:
    """后台 UDP 应答线程，供原生手机客户端一键发现局域网内的 PhoneMic 电脑。"""

    def __init__(
        self,
        lan_ip: str,
        lan_port: int,
        get_auth_method: Callable[[], str],
        get_pub_fingerprint: Callable[[], str],
        listen_port: int = DISCOVERY_PORT,
    ) -> None:
        self._lan_ip = lan_ip
        self._lan_port = lan_port
        self._get_auth_method = get_auth_method
        self._get_pub_fingerprint = get_pub_fingerprint
        self._listen_port = listen_port
        self._hostname = socket.gethostname() or "PhoneMic PC"
        self._stop_event = threading.Event()
        self._sock: Optional[socket.socket] = None
        self._thread: Optional[threading.Thread] = None

    def update_endpoint(self, lan_ip: str, lan_port: int) -> None:
        self._lan_ip = lan_ip
        self._lan_port = lan_port

    def start(self) -> bool:
        if self._thread is not None and self._thread.is_alive():
            return True
        self._stop_event.clear()
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.settimeout(0.8)
            sock.bind(("0.0.0.0", self._listen_port))
            self._sock = sock
        except OSError as e:
            logger.warning(f"LAN discovery bind failed on UDP {self._listen_port}: {e}")
            return False

        self._thread = threading.Thread(
            target=self._serve_loop,
            name="phonemic-lan-discovery",
            daemon=True,
        )
        self._thread.start()
        logger.info(f"LAN discovery responder started on UDP {self._listen_port}")
        return True

    def stop(self) -> None:
        self._stop_event.set()
        sock = self._sock
        self._sock = None
        if sock is not None:
            try:
                sock.close()
            except OSError:
                pass
        if self._thread is not None:
            self._thread.join(timeout=1.2)
            self._thread = None

    def _serve_loop(self) -> None:
        while not self._stop_event.is_set():
            sock = self._sock
            if sock is None:
                break
            try:
                data, addr = sock.recvfrom(1024)
            except socket.timeout:
                continue
            except OSError:
                break

            try:
                req = json.loads(data.decode("utf-8", errors="ignore"))
                if not isinstance(req, dict) or req.get("magic") != DISCOVER_MAGIC:
                    continue
                reply = {
                    "magic": REPLY_MAGIC,
                    "name": self._hostname,
                    "ip": self._lan_ip,
                    "port": self._lan_port,
                    "auth_method": self._get_auth_method(),
                    "pub_fp": self._get_pub_fingerprint(),
                }
                sock.sendto(json.dumps(reply, ensure_ascii=False).encode("utf-8"), addr)
            except Exception as e:
                logger.debug(f"LAN discovery reply ignored: {e}")
