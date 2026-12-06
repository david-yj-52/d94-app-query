"""ESP32 → infra 브리지.
- smartfarm/esp32/{id}/telemetry → POST /ingest/esp32-{id}  (장비당 MIN_INTERVAL_SEC 에 1번)
- smartfarm/esp32/{id}/status "offline"(LWT, retained) → POST /ingest/esp32-{id}/offline  (제한 없이 즉시)
  "online" 은 버린다 — 펌웨어가 접속 직후 telemetry 를 바로 보내고, 그 적재가 ONLINE 을 남긴다.

env: INFRA_URL, INFRA_TOKEN (agent.py 와 같음), MQTT_HOST(기본 192.168.1.74), MQTT_PORT(1883),
     MQTT_USERNAME/MQTT_PASSWORD (브로커는 익명 불가 — 읽기 전용 계정 d94-infra-bridge),
     MQTT_TOPIC(기본 smartfarm/esp32/+/telemetry), STATUS_TOPIC(기본 smartfarm/esp32/+/status),
     MIN_INTERVAL_SEC(장비당 최소 전송 간격, 기본 30 — 보고 주기 60초보다 짧아야 지터에 안 버려진다)

telemetry 본문(JSON) 예: {"free_heap": 182344, "heap_total": 327680, "rssi": -61, "uptime": 3600,
                         "rst": 1, "modules": {"pump1": {"ok": true, "on": false}}}
heap_total 이 있으면 heap 사용률을 memPct 로 보낸다(ESP32 는 CPU% 가 없다).
rst·modules 는 extra.reset_reason·extra.modules 로 올려 서버가 REBOOT·MODULE_ERROR 를 판단한다.
"""
import json
import os
import time
import urllib.error
import urllib.request

import paho.mqtt.client as mqtt

URL = os.environ.get("INFRA_URL", "https://api.tongsung.site/tsh/api/v1/infra").rstrip("/")
TOKEN = os.environ["INFRA_TOKEN"]
MIN_INTERVAL = int(os.environ.get("MIN_INTERVAL_SEC", "30"))
_last = {}


def to_ingest(device, t):
    heap = t.get("free_heap")
    total = t.get("heap_total")
    return {
        "name": f"ESP32-C3 {device}",
        "nodeType": "MCU",
        "location": "HOME_LAN",
        "specs": {
            "osInfo": "FreeRTOS / ESP-IDF (Arduino)",
            "cpuModel": "ESP32-C3 32-bit RISC-V (160MHz)",
            "cpuCores": 1,
            "memoryTotalMb": 1,  # 400 KB SRAM (~0.39 MB) — 정수 MB 컬럼이라 1로 표기
        },
        "uptimeSec": t.get("uptime"),
        "memPct": round((total - heap) * 100 / total, 1) if heap is not None and total else None,
        "extra": {"free_heap_kb": round(heap / 1024, 1) if heap is not None else None,
                  "wifi_rssi": t.get("rssi"), "sram_kb": 400, "rom_kb": 384, "flash_mb": 4,
                  "reset_reason": t.get("rst"), "modules": t.get("modules"), "raw": t},
        "processes": [],
    }


def post(path, body=None):
    req = urllib.request.Request(
        f"{URL}/ingest/{path}", data=json.dumps(body or {}).encode(), method="POST",
        headers={"Authorization": f"Bearer {TOKEN}", "Content-Type": "application/json"})
    urllib.request.urlopen(req, timeout=20).close()


def on_message(_c, _u, msg):
    parts = msg.topic.split("/")
    if len(parts) < 4:
        return
    device, kind = parts[2], parts[3]
    try:
        if kind == "status":
            if msg.payload.decode(errors="replace").strip().lower() == "offline":
                post(f"esp32-{device}/offline")
                _last.pop(device, None)  # 재접속 직후 telemetry 는 간격 제한 없이 바로 ONLINE
            return
        now = time.time()
        if now - _last.get(device, 0) < MIN_INTERVAL:
            return
        post(f"esp32-{device}", to_ingest(device, json.loads(msg.payload)))
        _last[device] = now
    except urllib.error.HTTPError as e:
        if not (kind == "status" and e.code == 404):  # 한 번도 보고 안 한 장비의 retained offline 은 무시
            print("forward failed:", device, kind, e, flush=True)
    except Exception as e:  # noqa: BLE001
        print("forward failed:", device, kind, e, flush=True)


def on_connect(cl, _u, _f, rc, _p):
    print("mqtt connect:", rc, flush=True)  # 인증 실패면 "Not authorized"
    if rc == 0:
        cl.subscribe([(os.environ.get("MQTT_TOPIC", "smartfarm/esp32/+/telemetry"), 0),
                      (os.environ.get("STATUS_TOPIC", "smartfarm/esp32/+/status"), 1)])


def main():
    c = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id="d94-infra-bridge")
    if os.environ.get("MQTT_USERNAME"):
        c.username_pw_set(os.environ["MQTT_USERNAME"], os.environ.get("MQTT_PASSWORD"))
    c.on_connect = on_connect
    c.on_message = on_message
    c.connect(os.environ.get("MQTT_HOST", "192.168.1.74"), int(os.environ.get("MQTT_PORT", "1883")))
    print("d94-infra-bridge listening", flush=True)
    c.loop_forever(retry_first_connection=True)


if __name__ == "__main__":
    main()
