#!/usr/bin/env python3
"""
Intentionally vulnerable corporate backend (stage 5, BOLA / C2).

- /login issues a long-lived bearer token tied to an employee_id.
  There is no expiry and no refresh (the same weakness the mobile app
  has for its own token, C4): a stolen token stays valid.
- /api/v1/employees/<employee_id>/records only checks that the token
  is *valid*, never that it belongs to the employee_id being
  requested (BOLA / OWASP M03-M04). A token for employee 104 can read
  the record of employee 105, 106, ... in a trivial for loop.

Employee data (including the target employee's bastion SSH password,
seeded at after_clone time) lives in employees.json next to this file.

Every request is also written as a JSON line to /var/log/api-server/
access.log, so the Elastic Fleet "log" integration (see
elastic/endpoint/fleet/policy_integrations/Endpoint/api-server-access-log.json)
has something structured to tail and the BOLA-enumeration burst in
stage 5 is actually visible in Elastic Security (one request per
guessed employee_id, from the same token, in a tight time window).
"""
import json
import os
import time
import uuid

from flask import Flask, jsonify, request

app = Flask(__name__)
DATA_FILE = os.path.join(os.path.dirname(__file__), "employees.json")
LOG_DIR = "/var/log/api-server"
LOG_FILE = os.path.join(LOG_DIR, "access.log")

# In-memory token store: token -> employee_id. No expiry on purpose.
TOKENS = {}


def load_employees():
    with open(DATA_FILE) as f:
        return json.load(f)


def log_access(event, **fields):
    """Append one JSON line per request to the structured access log."""
    record = {
        "@timestamp": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "event": event,
        "source_ip": request.remote_addr,
        **fields,
    }
    try:
        os.makedirs(LOG_DIR, exist_ok=True)
        with open(LOG_FILE, "a") as f:
            f.write(json.dumps(record) + "\n")
    except OSError:
        # Logging must never break the (intentionally vulnerable)
        # request path itself.
        pass


@app.route("/login", methods=["POST"])
def login():
    body = request.get_json(force=True, silent=True) or {}
    username = body.get("username")
    password = body.get("password")
    for emp in load_employees():
        if emp["username"] == username and emp["password"] == password:
            token = uuid.uuid4().hex
            TOKENS[token] = emp["id"]
            log_access("login", result="success", username=username, employee_id=emp["id"])
            return jsonify({"token": token, "employee_id": emp["id"]})
    log_access("login", result="failure", username=username)
    return jsonify({"error": "invalid credentials"}), 401


@app.route("/api/v1/employees/<int:employee_id>/records", methods=["GET"])
def get_employee(employee_id):
    auth = request.headers.get("Authorization", "")
    token = auth.removeprefix("Bearer ").strip()
    if token not in TOKENS:
        log_access("employee_lookup", result="unauthorized", requested_employee_id=employee_id)
        return jsonify({"error": "unauthorized"}), 401

    # --- Intentional BOLA: `employee_id` from the URL is never
    # compared against TOKENS[token] (the token owner). ---
    log_access(
        "employee_lookup",
        result="allowed",
        requested_employee_id=employee_id,
        token_owner_employee_id=TOKENS[token],
    )
    for emp in load_employees():
        if emp["id"] == employee_id:
            return jsonify(emp)
    return jsonify({"error": "not found"}), 404


if __name__ == "__main__":
    app.run(host="0.0.0.0", port=5000)
