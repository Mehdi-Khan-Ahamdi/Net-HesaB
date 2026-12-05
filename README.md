#  Net HesaB — LAN Wi-Fi Quota & Access Control System

**Net HesaB** is a local-network (LAN) bandwidth monitoring and access control system built with **Python (FastAPI)** and **Android (Kotlin + Jetpack Compose)**. It tracks per-app Wi-Fi usage across local devices and automatically enforces data quotas via router MAC filtering without relying on cloud servers.

---

###  System Architecture
* **Windows Server & Web Dashboard (`Python / FastAPI / SQLite`):** Manages user quotas, tracks monthly billing cycles, serves the admin web panel, and handles database synchronization (`/api/sync`).
* **Zero-Config LAN Discovery (`UDP 8888 / 8889`):** Clients locate the active server automatically via UDP broadcast (`NET_HESAB_DISCOVER`), while a background Android `ForegroundService` listens on UDP port `8889` for instant usage polling (`NET_HESAB_PULL`).
* **Android Telemetry & Embedded Node (`Kotlin / Jetpack Compose`):** Extracts per-app Wi-Fi byte usage via `NetworkStatsManager` (excluding internal app traffic), binds user PINs to hardware `ANDROID_ID`, and includes a local embedded HTTP/UDP server mode.
* **Router Access Enforcement (`TCP 23`):** Automatically adds or removes client MAC addresses from the gateway router's wireless ACL (`wlan acladdr`) when monthly quotas are reached or extra bandwidth is allocated.

###  Security & Hardening Notes
* **Credential & Transport Security:** Default credentials (`admin` / `2020`) in the repository are placeholders for local testing. While the current router module interfaces with legacy D-Link firmware over Telnet (`TCP 23`), production deployment requires migrating to **SSH / HTTPS APIs** to prevent cleartext credential sniffing.
* **Device Binding:** User PINs are locked to a single `ANDROID_ID` upon first authentication to prevent unauthorized credential sharing across devices.

## System Architecture & Enforcement Flow
- **Telemetry Backend:** Python & FastAPI service monitoring active LAN sessions and ARP tables.
- **Layer-2 Isolation:** Automated MAC ACL rule enforcement on the gateway router to block unauthorized devices.
- **Mobile Client:** Native Kotlin Android application for real-time traffic auditing and access control.
