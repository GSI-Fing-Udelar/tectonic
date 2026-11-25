# The `android_byod_pivot` Scenario: Design, Attack Flow, Monitoring, and Automated Emulation

## 1. Overview

`android_byod_pivot` extends Tectonic's original Android/MultiDex RCE lab. It
does **not** introduce a new initial-access vector: the device compromise is
reused unchanged as the entry point (unencrypted HTTP update-check
interception → ZIP path traversal → insecure dynamic DEX loading). What this
scenario adds is everything that happens *after* the attacker's payload is
already executing inside the compromised app's process: theft of a corporate
session token from insecure on-device storage, abuse of a Broken
Object-Level Authorization (BOLA) flaw in a corporate backend API to
identify and leak another employee's reused SSH credentials, and a pivot
through an SSH bastion into a protected internal network where the final
objective sits.

The scenario is built as a single, coherent multi-stage attack chain and is
used to jointly exercise five of the seven categories of the paper's mobile
attack taxonomy: **C1 (Application and Binaries), C2 (Authentication and
Authorization), C3 (Communication), C4 (Data Storage), and C6 (Ecosystem and
Supply Chain)**. The original RCE-only lab covered just C1, C3, and C6.

## 2. Network Topology

| Network | Members | Role |
|---|---|---|
| `byod_net` | `smartphone`, `attacker` | Mobile-data segment. This is where the MITM between the phone and the attacker happens. |
| `perimeter_net` | `attacker`, `api-server`, `bastion` | Exposed corporate services. |
| `corp_net` | `bastion`, `internal-server` | Protected internal LAN, reachable only by authenticating on the bastion. |

## 3. Machines and Services

| Machine | Network(s) | Services | Role in the chain |
|---|---|---|---|
| `smartphone` | `byod_net` | Android emulator (Xvfb + x11vnc + ADB + `logcat` capture); the vulnerable corporate app | Victim device. |
| `attacker` | `byod_net`, `perimeter_net` | `mitmproxy`, token-exfiltration listener, BOLA enumeration tooling, SSH client | Entry point. Source of the MITM, the BOLA abuse, and the SSH pivot. |
| `api-server` | `perimeter_net` | REST API with an intentional BOLA vulnerability | Leaks another employee's SSH credentials as collateral damage from the stolen token. |
| `bastion` | `perimeter_net`, `corp_net` | `sshd` with `PasswordAuthentication yes` and `AllowTcpForwarding yes` | Jump host; the only crossing point into `corp_net`. |
| `internal-server` | `corp_net` | Target resource (`/srv/internal/quarterly_report.txt`, containing the instance's flag) | Final impact. |

The target employee record and the instance's flag are parameter-randomized
per clone (`ansible/parameters/target_employee.ndjson`,
`ansible/parameters/flags.ndjson`): each deployment seeds one of several
candidate employees (with name, username, and plaintext password) as the
privileged record, and one of several candidate flag strings, so the BOLA
leak and the final objective differ between instances of the same scenario.

## 4. Attack Flow

The chain runs end to end in seven stages:

| Stage | What happens | Taxonomy categories |
|---|---|---|
| 1 | Unencrypted HTTP interception of the app's update ZIP (MITM via `mitmproxy` on `attacker:8080`) | C3 |
| 2 | ZIP Slip (CWE-22) path traversal during extraction; a malicious `.dex` ends up in the app's `secondary-dexes` directory instead of the intended quarantine directory | C1, C6 |
| 3 | The app restarts; its `PluginLoader` scans `secondary-dexes` and loads the planted DEX via `DexClassLoader`, reflectively invoking it with no signature or integrity check | C1, C6 |
| 4 | The loaded payload reads the app's plaintext session token from `shared_prefs/auth.xml` and exfiltrates it to the attacker | C4 |
| 5 | The stolen token is replayed against `api-server`, which only validates that the bearer token is *valid* — never that it belongs to the `employee_id` being requested (BOLA). The attacker walks the `employee_id` range to find the one record carrying a `notes` field (the marker for bastion/SSH access), then reads that record's username and plaintext password | C2 |
| 6 | Login to `bastion` with the leaked corporate credentials; from that session, a second, nested SSH hop into `internal-server` | Mobile-to-corporate pivot hinge |
| 7 | Read of the objective file on `internal-server` (the same corporate account is valid there too) | Final impact |


**App-side components involved:**
- `UpdateChecker` fetches `http://update.corp-app.internal/update/latest.zip` over plain HTTP; the hostname never resolves on the wire (it is only ever answered by the MITM), so `mitmproxy`'s addon (`mitm_inject.py`) intercepts any request whose path contains `/update/` and serves a pre-built malicious ZIP directly from `/opt/attacker-tools/update_package.zip`, without ever contacting an upstream server. Every other request type (crucially, the login call) is forwarded upstream unmodified.
- The malicious ZIP is built once, at base-image time, by `build_update_zip.py`, from a secondary DEX compiled from `apps/malicious-payload`. It contains two entries: a benign `version.txt` and the traversal payload `../secondary-dexes/plugin.dex`.
- `TokenStore` persists the corporate session as a plaintext Android `SharedPreferences` file named `auth` (i.e., `auth.xml`), with keys `token` and `employee_id` — no encryption, no expiry.
- The malicious payload's `Entry.run(Context)` reads `auth.xml` and POSTs `{"token": ..., "employee_id": ...}` directly to `http://attacker:8000/` (no relay needed: `attacker` sits on the same `byod_net` segment as `smartphone`). `attacker` runs a minimal listener (`exfil_listener.py`) that logs the POST body to `/opt/attacker-tools/exfiltrated_tokens.log`.
- `api-server` (`app.py`, Flask) exposes `/login` (issues a `uuid4().hex` bearer token with no expiry, mapped in-memory to an `employee_id`) and `/api/v1/employees/<id>/records` (the BOLA endpoint: checks only that the bearer token is present in its token table, never that its owner matches the requested `<id>`). Both endpoints write structured JSON access-log entries to `/var/log/api-server/access.log`.
- `bola_enum.sh` automates stage 5 by hand (`bola_enum.sh <stolen_token> <api_server_host> [first_id] [last_id]`, default range 100–160), looping over candidate `employee_id` values and printing any `200` response.

## 5. Assumptions and Preconditions

The scenario's automation (and a student working the chain manually)
assumes the following are already true by the time stage 4 begins — these
are deliberately provisioned by the scenario's Ansible playbooks, not left
to chance:

- **The device is already compromised with a proxy in place.** `after_clone.yml` waits for the emulator to finish booting and then runs `adb shell settings put global http_proxy attacker:8080`, pointing all of the device's HTTP traffic — including the corporate login and the update check — at `mitmproxy` on `attacker`. This is the same mechanism the original RCE lab already used; it is provisioned once, per clone, before the corporate app is even installed.
- **The app restarts periodically, on its own, without attacker device-control.** Since corp-app only re-runs its update check (and therefore the Zip Slip/plugin-loading chain) on process start, and a real external attacker has no ADB access to the victim's phone, this is simulated locally: `base_config.yml` installs a `corp_app_relaunch.service` (a oneshot unit running `adb shell am force-stop com.corp.lab.app` followed by `adb shell monkey -p com.corp.lab.app -c android.intent.category.LAUNCHER 1`) driven by a `corp_app_relaunch.timer` with `OnBootSec=5min` and `OnUnitActiveSec=5min` — i.e., the app is force-stopped and relaunched roughly every 5 minutes for the lifetime of the instance. This is deliberately modeled as guest-local behavior simulating ordinary use, not as a Caldera ability, and is why Caldera's adversary profile only automates stages 4–7.
- **A corporate session is already logged in.** The app's normal login flow (`POST http://api-server:5000/login`) is expected to have already run at least once as ordinary use before the automation begins, leaving a valid bearer token and `employee_id` sitting in plaintext in `auth.xml`. This login action is simulated in `after_clone.yml`, and an `auth.xml` file with valid values ​​is already generated.
- **Decoy and target employee records already exist on `api-server`**, generated at clone time (`after_clone.yml`): 60 decoy records (ids 100–160, excluding the target) with randomly generated passwords and departments, plus exactly one target record carrying a `notes` field ("Remote bastion/SSH access granted") that is both the BOLA's payoff and the signal the enumeration uses to stop walking ids.
- **The target employee's corporate account already exists on `bastion` and `internal-server`**, created in `after_clone.yml` with a password hash derived from the same per-instance parameter used to seed `api-server`'s record — so the leaked credential is guaranteed to be valid for both the jump host and the final target.
- **The objective file already exists on `internal-server`**, seeded in `after_clone.yml` with the instance's randomized flag.

## 6. Elastic Security Monitoring

Monitoring uses Fleet-managed endpoint agents *inside* each guest
(`monitor: yes` with `monitor_type: endpoint`), not host-level network
capture (e.g. Packetbeat), because the signals that matter — encrypted SSH
auth, structured application logs, file access, and `logcat` — are invisible
from outside the guest.

Two custom Fleet "Custom Logs" integrations were added, both under
`elastic/endpoint/fleet/policy_integrations/Endpoint/`:

- **`api-server-access-log.json`** — tails `/var/log/api-server/access.log` on `api-server`, publishing to the `api_server.access` dataset, with a `decode_json_fields` processor so the structured JSON log lines become queryable fields.
- **`android-logcat.json`** — tails `/var/log/android/logcat.log` on `smartphone` (itself populated by an `android_logcat.service` unit running `adb logcat -v threadtime "CorpApp:V" "*:E"`), publishing to the `android.logcat` dataset, with a multiline pattern that re-joins wrapped `logcat` entries by their timestamp prefix.


SSH authentication events on `bastion`/`internal-server` need no custom
integration at all: Fleet's built-in **System** integration is added
automatically to every agent policy (including Tectonic's default
*Endpoint* policy), and already covers `auth.log`.

Network telemetry between the `smartphone` and the `attacker` does not require 
a custom integration. The **Elastic Defend** integration is added automatically 
to every agent policy (including Tectonic's default *Endpoint* policy)

### Detection rules (`elastic/endpoint/kibana/security_rules/rules_export.ndjson`, 5 rules)

| # | Rule name | Stage | Type | Index | ATT&CK |
|---|---|---|---|---|---|
| 1 | **smartphone Connecting to Attacker Infrastructure (Proxy / Exfil Ports)** | 3 | KQL query | `logs-*` | Command and Control — TA0011 (Non-Standard Port) |
| 2 | **corp-app Loaded an Unverified Plugin via DexClassLoader** | 3 | KQL query | `logs-android.logcat-*` | Execution — T1407 (Download New Code at Runtime) |
| 3 | **corp-app Execute an Unverified Plugin** | 3 | KQL query | `logs-android.logcat-*` | Execution — T1407 (Download New Code at Runtime) |
| 4 | **BOLA Enumeration Against Employee Records API** | 5 | EQL sequence | `logs-api_server.access-*` | Credential Access — T1087 (Account Discovery / T1087.002) |
| 5 | **SSH Login With Harvested Corporate Credentials (Bastion / Internal Server)** | 6 | KQL query | `logs-system.auth-*` | Initial Access — T1078 (Valid Accounts) |


## 7. Automated Adversary Emulation with Caldera

Caldera automates **stages 4–7 only** — from harvesting the exfiltrated
token through reading the objective file — run from `attacker`, the one
guest with `red_team_agent: yes`. Stages 1–3 (the RCE chain itself) are not
modeled as Caldera abilities: a real external attacker has no ADB access to
the victim's phone, so the periodic app relaunch that re-triggers them is
instead simulated locally on `smartphone` by the systemd timer described in
Section 5.

**Adversary profile** — `caldera/adversaries/4088147a-e054-4614-8074-fa9395d323c6.yml`, named **"BYOD Pivot"** (`adversary_id: 4088147a-e054-4614-8074-fa9395d323c6`), with an `atomic_ordering` of 7 abilities, each gated on facts produced by the previous one via `paw_provenance`/`relationship_match` requirements:

| # | Ability | Tactic | Technique | Fact produced | Ability ID |
|---|---|---|---|---|---|
| 1 | Harvest exfiltrated token | credential-access | T1552 (Unsecured Credentials) | `corp.token` | `70a495b5-f235-491a-ad01-43bb9a28931a` |
| 2 | Enumerate employees for BOLA (find target) | discovery | T1087 (Account Discovery) | `corp.target_employee_id` | `98d5748e-bac1-40e5-ac71-a2b7c6ac2186` |
| 3 | Leak bastion username | credential-access | T1552 | `bastion.user` | `8e80c88d-0058-4133-ae5a-58552b944f39` |
| 4 | Leak bastion password | credential-access | T1552 | `bastion.password` | `7456467a-b82f-469f-9be8-db1e438d5e25` |
| 5 | Authenticate to bastion | lateral-movement | T1078 (Valid Accounts) | — (validates the login) | `df1c3913-5fda-4fec-a70c-e9058f0581c5` |
| 6 | Pivot to internal-server | lateral-movement | T1078 | — (nested SSH, no `ProxyJump`) | `fbb82467-8110-4ef0-8d80-956026148bdf` |
| 7 | Read objective file on internal-server | collection | T1005 (Data from Local System) | `corp.flag` | `d90b0e98-2597-4c33-bac9-27b4dd3efbe8` |

## 8. Taxonomy Coverage Comparison

| | C1 | C2 | C3 | C4 | C5 | C6 | C7 |
|---|---|---|---|---|---|---|---|
| Original paper (RCE lab alone) | ✅ | — | ✅ | — | — | ✅ | — |
| `android_byod_pivot` | ✅ | ✅ | ✅ | ✅ | — | ✅ | — |