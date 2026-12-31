#!/usr/bin/env python3
# Copyright (c) 2026 Hugo Drumond Jacob
# SPDX-License-Identifier: MIT
"""
Host-only Mock ONVIF Camera Server for BabyCam E2E verification.
Standard-library Python 3 HTTP server (ThreadingHTTPServer) supporting:
  - GetSystemDateAndTime, GetServices & GetCapabilities (trt, tr2, tptz, tev)
  - WS-Security UsernameToken (SHA-1 digest) + HTTP Digest authentication
  - GetProfiles (Tapo C200 3-profile layout: H264 HD, H264 SD, plus lower-bitrate JPEG/MJPEG
    profile_3 -> stream8) & GetStreamUri (configurable RTSP host/port/paths)
  - GetConfigurationOptions, ContinuousMove (mirrors Tapo C200 SOAP Fault rejection of
    <tptz:Timeout> by default), Stop (returns SOAP Fault on ANY preset/home/tour action E2)
  - PullPoint: CreatePullPointSubscription (mirrors Tapo C200 127.0.0.1 loopback
    SubscriptionReference by default, verifying verbatim wsa:To on PullMessages),
    PullMessages (PropertyOperation="Initialized" first, then "Changed" IsMotion="true" on trigger),
    Renew, Unsubscribe
  - Test control endpoints:
      POST /_test/trigger_motion
      POST /_test/reset_stats
      GET  /_test/stats
      GET  /healthz
"""

from __future__ import annotations

import argparse
import base64
import datetime as dt
import hashlib
import json
import os
import re
import secrets
import sys
import threading
import urllib.parse
import xml.etree.ElementTree as ET
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any, Dict, List, Optional, Tuple


PRESET_OR_TOUR_ACTIONS = (
    "GotoPreset",
    "SetPreset",
    "RemovePreset",
    "GetPresets",
    "GotoHomePosition",
    "SetHomePosition",
    "GetPresetTours",
    "OperatePresetTour",
)


def local_name(tag: str) -> str:
    if "}" in tag:
        return tag.split("}", 1)[1]
    if ":" in tag:
        return tag.split(":", 1)[1]
    return tag


def utc_now_iso() -> str:
    return dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def utc_future_iso(seconds: int) -> str:
    return (dt.datetime.now(dt.timezone.utc) + dt.timedelta(seconds=seconds)).strftime("%Y-%m-%dT%H:%M:%SZ")


def parse_iso_duration_seconds(raw: Optional[str], default: float = 2.0) -> float:
    if not raw:
        return default
    m = re.fullmatch(r"PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?", raw.strip())
    if not m:
        return default
    h = float(m.group(1) or 0.0)
    mins = float(m.group(2) or 0.0)
    s = float(m.group(3) or 0.0)
    total = h * 3600.0 + mins * 60.0 + s
    return total if total > 0 else default


def parse_digest_auth_header(header_value: str) -> Dict[str, str]:
    params: Dict[str, str] = {}
    if not header_value:
        return params
    trimmed = header_value.strip()
    if not trimmed.lower().startswith("digest "):
        return params
    rest = trimmed[7:]
    # Parse key="val" or key=val pairs
    for match in re.finditer(r'([A-Za-z0-9_-]+)\s*=\s*(?:"([^"]*)"|([^,\s]+))', rest):
        key = match.group(1).lower()
        val = match.group(2) if match.group(2) is not None else match.group(3)
        params[key] = val
    return params


class PullPointSubscription:
    def __init__(self, sub_id: str, ttl_seconds: int = 120) -> None:
        self.sub_id = sub_id
        self.ttl_seconds = ttl_seconds
        self.initialized_sent = False
        self.last_motion_state = False
        self.pending_motion_count = 0
        self.active = True


class MockOnvifState:
    def __init__(
        self,
        advertised_host: str,
        port: int,
        rtsp_host: str,
        rtsp_port: int,
        hd_path: str,
        sd_path: str,
        username: str,
        password: str,
        jpeg_path: str = "stream8",
        require_digest: bool = False,
        disable_media2: bool = False,
        tapo_reject_ptz_timeout: bool = True,
        tapo_loopback_subscription: bool = True,
    ) -> None:
        self.advertised_host = advertised_host
        self.port = port
        self.rtsp_host = rtsp_host
        self.rtsp_port = rtsp_port
        self.hd_path = hd_path.lstrip("/")
        self.sd_path = sd_path.lstrip("/")
        self.jpeg_path = jpeg_path.lstrip("/")
        self.username = username
        self.password = password
        self.require_digest = require_digest
        self.disable_media2 = disable_media2
        self.tapo_reject_ptz_timeout = tapo_reject_ptz_timeout
        self.tapo_loopback_subscription = tapo_loopback_subscription

        self.lock = threading.Lock()
        self.cond = threading.Condition(self.lock)

        self.realm = "BabyCamMock"
        self.valid_nonces: set[str] = set()

        self.continuous_move_calls = 0
        self.ptz_timeout_faults = 0
        self.stop_calls = 0
        self.preset_calls = 0
        self.jpeg_stream_uri_calls = 0
        self.pull_messages_calls = 0
        self.loopback_wsa_to_verified = 0
        self.motion_events_sent = 0

        self.last_pan = 0.0
        self.last_tilt = 0.0

        self.next_sub_id = 0
        self.subscriptions: Dict[str, PullPointSubscription] = {}
        self.global_pending_motion = 0

    def issue_digest_nonce(self) -> str:
        nonce = secrets.token_hex(16)
        with self.lock:
            self.valid_nonces.add(nonce)
            if len(self.valid_nonces) > 64:
                self.valid_nonces = set(list(self.valid_nonces)[-32:])
        return nonce

    def stats_dict(self) -> Dict[str, int]:
        with self.lock:
            return {
                "continuous_move_calls": self.continuous_move_calls,
                "ptz_timeout_faults": self.ptz_timeout_faults,
                "stop_calls": self.stop_calls,
                "preset_calls": self.preset_calls,
                "jpeg_stream_uri_calls": self.jpeg_stream_uri_calls,
                "pull_messages_calls": self.pull_messages_calls,
                "loopback_wsa_to_verified": self.loopback_wsa_to_verified,
                "motion_events_sent": self.motion_events_sent,
            }

    def reset_stats(self) -> None:
        with self.lock:
            self.continuous_move_calls = 0
            self.ptz_timeout_faults = 0
            self.stop_calls = 0
            self.preset_calls = 0
            self.jpeg_stream_uri_calls = 0
            self.pull_messages_calls = 0
            self.loopback_wsa_to_verified = 0
            self.motion_events_sent = 0
            self.global_pending_motion = 0
            for sub in self.subscriptions.values():
                sub.pending_motion_count = 0

    def trigger_motion(self) -> int:
        with self.cond:
            active_subs = [s for s in self.subscriptions.values() if s.active]
            if active_subs:
                for sub in active_subs:
                    sub.pending_motion_count += 1
            else:
                self.global_pending_motion += 1
            self.cond.notify_all()
            return len(active_subs)


def verify_ws_security(root: ET.Element, expected_user: str, expected_pass: str) -> Tuple[bool, bool]:
    """
    Returns (header_present, is_valid).
    """
    username_token = None
    for elem in root.iter():
        if local_name(elem.tag) == "UsernameToken":
            username_token = elem
            break
    if username_token is None:
        return (False, False)

    user_val = None
    digest_val = None
    nonce_b64 = None
    created_val = None
    pw_type = None

    for child in username_token.iter():
        name = local_name(child.tag)
        text = (child.text or "").strip()
        if name == "Username":
            user_val = text
        elif name == "Password":
            digest_val = text
            pw_type = child.attrib.get("Type", "")
        elif name == "Nonce":
            nonce_b64 = text
        elif name == "Created":
            created_val = text

    if user_val != expected_user or not digest_val:
        return (True, False)

    if "PasswordText" in (pw_type or ""):
        return (True, digest_val == expected_pass)

    if not nonce_b64 or not created_val:
        return (True, False)

    try:
        nonce_bytes = base64.b64decode(nonce_b64, validate=True)
    except Exception:
        return (True, False)

    sha1_bytes = hashlib.sha1(nonce_bytes + created_val.encode("utf-8") + expected_pass.encode("utf-8")).digest()
    expected_digest = base64.b64encode(sha1_bytes).decode("ascii")
    return (True, secrets.compare_digest(digest_val, expected_digest))


def verify_http_digest(
    auth_header: Optional[str],
    method: str,
    state: MockOnvifState,
) -> Tuple[bool, bool]:
    """
    Returns (header_present, is_valid).
    """
    if not auth_header or not auth_header.strip().lower().startswith("digest "):
        return (False, False)

    params = parse_digest_auth_header(auth_header)
    username = params.get("username")
    realm = params.get("realm")
    nonce = params.get("nonce")
    uri = params.get("uri")
    response_hex = (params.get("response") or "").lower()
    algorithm = (params.get("algorithm") or "MD5").upper()
    qop = params.get("qop")
    nc = params.get("nc")
    cnonce = params.get("cnonce")

    if username != state.username or realm != state.realm or not nonce or not uri or not response_hex:
        return (True, False)

    if algorithm in ("MD5", "MD5-SESS"):
        hash_fn = hashlib.md5
    elif algorithm in ("SHA-256", "SHA-256-SESS"):
        hash_fn = hashlib.sha256
    else:
        return (True, False)

    def h(s: str) -> str:
        return hash_fn(s.encode("utf-8")).hexdigest()

    ha1 = h(f"{state.username}:{state.realm}:{state.password}")
    if algorithm.endswith("-SESS"):
        if not cnonce:
            return (True, False)
        ha1 = h(f"{ha1}:{nonce}:{cnonce}")

    ha2 = h(f"{method}:{uri}")
    if qop == "auth":
        if not nc or not cnonce:
            return (True, False)
        expected = h(f"{ha1}:{nonce}:{nc}:{cnonce}:{qop}:{ha2}")
    else:
        expected = h(f"{ha1}:{nonce}:{ha2}")

    return (True, secrets.compare_digest(response_hex, expected))


def soap_envelope(body_xml: str, header_xml: str = "") -> str:
    header_block = f"<s:Header>{header_xml}</s:Header>" if header_xml else ""
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"\n'
        '            xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing"\n'
        '            xmlns:tds="http://www.onvif.org/ver10/device/wsdl"\n'
        '            xmlns:trt="http://www.onvif.org/ver10/media/wsdl"\n'
        '            xmlns:tr2="http://www.onvif.org/ver20/media/wsdl"\n'
        '            xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl"\n'
        '            xmlns:tev="http://www.onvif.org/ver10/events/wsdl"\n'
        '            xmlns:wsnt="http://docs.oasis-open.org/wsn/b-2"\n'
        '            xmlns:tt="http://www.onvif.org/ver10/schema">\n'
        f"  {header_block}\n"
        "  <s:Body>\n"
        f"    {body_xml}\n"
        "  </s:Body>\n"
        "</s:Envelope>\n"
    )


def soap_fault(subcode: str, reason: str, code: str = "s:Sender") -> str:
    return soap_envelope(
        f"""<s:Fault>
      <s:Code>
        <s:Value>{code}</s:Value>
        <s:Subcode>
          <s:Value>{subcode}</s:Value>
        </s:Subcode>
      </s:Code>
      <s:Reason>
        <s:Text xml:lang="en">{reason}</s:Text>
      </s:Reason>
    </s:Fault>"""
    )


def extract_soap_action_and_body(
    root: ET.Element,
    content_type: str,
    http_soap_action: Optional[str],
) -> Tuple[str, Optional[ET.Element]]:
    body_elem = None
    wsa_action = None
    for elem in root.iter():
        lname = local_name(elem.tag)
        if lname == "Body" and body_elem is None:
            body_elem = elem
        elif lname == "Action" and wsa_action is None and elem.text:
            wsa_action = elem.text.strip()

    first_child = None
    if body_elem is not None:
        for child in list(body_elem):
            first_child = child
            break

    if first_child is not None:
        return (local_name(first_child.tag), first_child)

    for candidate in (wsa_action, http_soap_action):
        if candidate:
            return (candidate.strip('"').rstrip("/").split("/")[-1].removesuffix("Request"), None)

    m = re.search(r'action="([^"]+)"', content_type or "")
    if m:
        return (m.group(1).rstrip("/").split("/")[-1].removesuffix("Request"), None)

    return ("", None)


class MockOnvifHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "BabyCamMockOnvif/1.0"

    def log_message(self, format: str, *args: Any) -> None:
        # Quiet concise stderr logging when requested
        if getattr(self.server, "verbose", False):
            sys.stderr.write(f"[mock_onvif] {self.address_string()} - {format % args}\n")

    @property
    def state(self) -> MockOnvifState:
        return self.server.state  # type: ignore[attr-defined]

    def send_text(self, status: int, content_type: str, body: str, extra_headers: Optional[Dict[str, str]] = None) -> None:
        data = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def send_json(self, status: int, payload: Any) -> None:
        self.send_text(status, "application/json; charset=utf-8", json.dumps(payload))

    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/healthz":
            self.send_json(200, {"status": "ok"})
            return
        if parsed.path == "/_test/stats":
            self.send_json(200, self.state.stats_dict())
            return
        self.send_json(404, {"error": "not found"})

    def do_POST(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        content_len = int(self.headers.get("Content-Length") or "0")
        raw_body = self.rfile.read(content_len) if content_len > 0 else b""

        if parsed.path == "/_test/trigger_motion":
            notified_subs = self.state.trigger_motion()
            self.send_json(200, {"triggered": True, "active_subscriptions": notified_subs})
            return
        if parsed.path == "/_test/reset_stats":
            self.state.reset_stats()
            self.send_json(200, {"reset": True})
            return

        try:
            root = ET.fromstring(raw_body.decode("utf-8"))
        except Exception as exc:
            self.send_text(400, "application/soap+xml; charset=utf-8", soap_fault("s:Client", f"Malformed XML: {exc}"))
            return

        action_name, body_child = extract_soap_action_and_body(
            root,
            self.headers.get("Content-Type", ""),
            self.headers.get("SOAPAction"),
        )

        # Unauthenticated GetSystemDateAndTime
        if action_name == "GetSystemDateAndTime":
            self.handle_get_system_date_and_time()
            return

        # Authentication check (WS-Security UsernameToken OR HTTP Digest)
        digest_present, digest_valid = verify_http_digest(
            self.headers.get("Authorization"),
            "POST",
            self.state,
        )
        wsse_present, wsse_valid = verify_ws_security(root, self.state.username, self.state.password)

        authenticated = False
        if self.state.require_digest:
            authenticated = digest_present and digest_valid
        else:
            authenticated = (wsse_present and wsse_valid) or (digest_present and digest_valid)

        if not authenticated:
            nonce = self.state.issue_digest_nonce()
            headers = {
                "WWW-Authenticate": f'Digest realm="{self.state.realm}", nonce="{nonce}", qop="auth", algorithm=MD5'
            }
            if wsse_present and not wsse_valid:
                self.send_text(
                    401,
                    "application/soap+xml; charset=utf-8",
                    soap_fault("wsse:FailedAuthentication", "Invalid WS-Security credentials"),
                    headers,
                )
            else:
                self.send_text(
                    401,
                    "application/soap+xml; charset=utf-8",
                    soap_fault("wsse:FailedAuthentication", "Authentication required"),
                    headers,
                )
            return

        # Route SOAP operations
        if action_name in PRESET_OR_TOUR_ACTIONS:
            with self.state.lock:
                self.state.preset_calls += 1
            self.send_text(
                500,
                "application/soap+xml; charset=utf-8",
                soap_fault("ter:ActionNotSupported", f"Preset/tour action '{action_name}' is excluded (E2)", code="s:Receiver"),
            )
            return

        if action_name == "GetServices":
            self.handle_get_services()
        elif action_name == "GetCapabilities":
            self.handle_get_capabilities()
        elif action_name == "GetProfiles":
            self.handle_get_profiles(parsed.path)
        elif action_name == "GetStreamUri":
            self.handle_get_stream_uri(parsed.path, body_child)
        elif action_name == "GetConfigurationOptions":
            self.handle_get_configuration_options()
        elif action_name == "ContinuousMove":
            self.handle_continuous_move(body_child)
        elif action_name == "Stop":
            self.handle_stop()
        elif action_name == "CreatePullPointSubscription":
            self.handle_create_pullpoint()
        elif action_name == "PullMessages":
            self.handle_pull_messages(parsed.query, root, body_child)
        elif action_name == "Renew":
            self.handle_renew(parsed.query)
        elif action_name == "Unsubscribe":
            self.handle_unsubscribe(parsed.query)
        else:
            self.send_text(
                500,
                "application/soap+xml; charset=utf-8",
                soap_fault("ter:ActionNotSupported", f"Unsupported ONVIF action: {action_name}", code="s:Receiver"),
            )

    def handle_get_system_date_and_time(self) -> None:
        now = dt.datetime.now(dt.timezone.utc)
        body = f"""<tds:GetSystemDateAndTimeResponse>
      <tds:SystemDateAndTime>
        <tt:DateTimeType>NTP</tt:DateTimeType>
        <tt:DaylightSavings>false</tt:DaylightSavings>
        <tt:TimeZone><tt:TZ>UTC0</tt:TZ></tt:TimeZone>
        <tt:UTCDateTime>
          <tt:Time>
            <tt:Hour>{now.hour}</tt:Hour>
            <tt:Minute>{now.minute}</tt:Minute>
            <tt:Second>{now.second}</tt:Second>
          </tt:Time>
          <tt:Date>
            <tt:Year>{now.year}</tt:Year>
            <tt:Month>{now.month}</tt:Month>
            <tt:Day>{now.day}</tt:Day>
          </tt:Date>
        </tt:UTCDateTime>
        <tt:LocalDateTime>
          <tt:Time>
            <tt:Hour>{now.hour}</tt:Hour>
            <tt:Minute>{now.minute}</tt:Minute>
            <tt:Second>{now.second}</tt:Second>
          </tt:Time>
          <tt:Date>
            <tt:Year>{now.year}</tt:Year>
            <tt:Month>{now.month}</tt:Month>
            <tt:Day>{now.day}</tt:Day>
          </tt:Date>
        </tt:LocalDateTime>
      </tds:SystemDateAndTime>
    </tds:GetSystemDateAndTimeResponse>"""
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope(body))

    def handle_get_services(self) -> None:
        base = f"http://{self.state.advertised_host}:{self.state.port}/onvif"
        media2_block = ""
        if not self.state.disable_media2:
            media2_block = f"""
      <tds:Service>
        <tds:Namespace>http://www.onvif.org/ver20/media/wsdl</tds:Namespace>
        <tds:XAddr>{base}/media2_service</tds:XAddr>
        <tds:Version><tds:Major>22</tds:Major><tds:Minor>12</tds:Minor></tds:Version>
      </tds:Service>"""
        body = f"""<tds:GetServicesResponse>
      <tds:Service>
        <tds:Namespace>http://www.onvif.org/ver10/device/wsdl</tds:Namespace>
        <tds:XAddr>{base}/device_service</tds:XAddr>
        <tds:Version><tds:Major>18</tds:Major><tds:Minor>12</tds:Minor></tds:Version>
      </tds:Service>{media2_block}
      <tds:Service>
        <tds:Namespace>http://www.onvif.org/ver10/media/wsdl</tds:Namespace>
        <tds:XAddr>{base}/media_service</tds:XAddr>
        <tds:Version><tds:Major>18</tds:Major><tds:Minor>12</tds:Minor></tds:Version>
      </tds:Service>
      <tds:Service>
        <tds:Namespace>http://www.onvif.org/ver20/ptz/wsdl</tds:Namespace>
        <tds:XAddr>{base}/ptz_service</tds:XAddr>
        <tds:Version><tds:Major>18</tds:Major><tds:Minor>12</tds:Minor></tds:Version>
      </tds:Service>
      <tds:Service>
        <tds:Namespace>http://www.onvif.org/ver10/events/wsdl</tds:Namespace>
        <tds:XAddr>{base}/event_service</tds:XAddr>
        <tds:Capabilities>
          <tev:Capabilities WSSubscriptionPolicySupport="true" WSPullPointSupport="true"/>
        </tds:Capabilities>
        <tds:Version><tds:Major>18</tds:Major><tds:Minor>12</tds:Minor></tds:Version>
      </tds:Service>
    </tds:GetServicesResponse>"""
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope(body))

    def handle_get_capabilities(self) -> None:
        base = f"http://{self.state.advertised_host}:{self.state.port}/onvif"
        body = f"""<tds:GetCapabilitiesResponse>
      <tds:Capabilities>
        <tt:Events>
          <tt:XAddr>{base}/event_service</tt:XAddr>
          <tt:WSSubscriptionPolicySupport>true</tt:WSSubscriptionPolicySupport>
          <tt:WSPullPointSupport>true</tt:WSPullPointSupport>
        </tt:Events>
        <tt:Media>
          <tt:XAddr>{base}/media_service</tt:XAddr>
        </tt:Media>
        <tt:PTZ>
          <tt:XAddr>{base}/ptz_service</tt:XAddr>
        </tt:PTZ>
      </tds:Capabilities>
    </tds:GetCapabilitiesResponse>"""
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope(body))

    def handle_get_profiles(self, path: str) -> None:
        is_media2 = "media2" in path
        if is_media2:
            body = """<tr2:GetProfilesResponse>
      <tr2:Profiles token="profile_hd" fixed="true">
        <tr2:Name>mainStream</tr2:Name>
        <tr2:Configurations>
          <tr2:VideoEncoder token="ve_hd">
            <tt:Encoding>H264</tt:Encoding>
            <tt:Resolution><tt:Width>1280</tt:Width><tt:Height>720</tt:Height></tt:Resolution>
            <tt:RateControl><tt:BitrateLimit>2048</tt:BitrateLimit></tt:RateControl>
          </tr2:VideoEncoder>
          <tr2:PTZ token="ptz_cfg">
            <tt:DefaultPTZTimeout>PT2S</tt:DefaultPTZTimeout>
          </tr2:PTZ>
        </tr2:Configurations>
      </tr2:Profiles>
      <tr2:Profiles token="profile_sd" fixed="true">
        <tr2:Name>minorStream</tr2:Name>
        <tr2:Configurations>
          <tr2:VideoEncoder token="ve_sd">
            <tt:Encoding>H264</tt:Encoding>
            <tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution>
            <tt:RateControl><tt:BitrateLimit>512</tt:BitrateLimit></tt:RateControl>
          </tr2:VideoEncoder>
          <tr2:PTZ token="ptz_cfg">
            <tt:DefaultPTZTimeout>PT2S</tt:DefaultPTZTimeout>
          </tr2:PTZ>
        </tr2:Configurations>
      </tr2:Profiles>
      <tr2:Profiles token="profile_3" fixed="true">
        <tr2:Name>jpegStream</tr2:Name>
        <tr2:Configurations>
          <tr2:VideoEncoder token="ve_jpeg">
            <tt:Encoding>JPEG</tt:Encoding>
            <tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution>
            <tt:RateControl><tt:BitrateLimit>256</tt:BitrateLimit></tt:RateControl>
          </tr2:VideoEncoder>
        </tr2:Configurations>
      </tr2:Profiles>
    </tr2:GetProfilesResponse>"""
        else:
            body = """<trt:GetProfilesResponse>
      <trt:Profiles token="profile_hd" fixed="true">
        <tt:Name>mainStream</tt:Name>
        <tt:VideoEncoderConfiguration token="ve_hd">
          <tt:Encoding>H264</tt:Encoding>
          <tt:Resolution><tt:Width>1280</tt:Width><tt:Height>720</tt:Height></tt:Resolution>
          <tt:RateControl><tt:BitrateLimit>2048</tt:BitrateLimit></tt:RateControl>
        </tt:VideoEncoderConfiguration>
        <tt:PTZConfiguration token="ptz_cfg">
          <tt:DefaultPTZTimeout>PT2S</tt:DefaultPTZTimeout>
        </tt:PTZConfiguration>
      </trt:Profiles>
      <trt:Profiles token="profile_sd" fixed="true">
        <tt:Name>minorStream</tt:Name>
        <tt:VideoEncoderConfiguration token="ve_sd">
          <tt:Encoding>H264</tt:Encoding>
          <tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution>
          <tt:RateControl><tt:BitrateLimit>512</tt:BitrateLimit></tt:RateControl>
        </tt:VideoEncoderConfiguration>
        <tt:PTZConfiguration token="ptz_cfg">
          <tt:DefaultPTZTimeout>PT2S</tt:DefaultPTZTimeout>
        </tt:PTZConfiguration>
      </trt:Profiles>
      <trt:Profiles token="profile_3" fixed="true">
        <tt:Name>jpegStream</tt:Name>
        <tt:VideoEncoderConfiguration token="ve_jpeg">
          <tt:Encoding>JPEG</tt:Encoding>
          <tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution>
          <tt:RateControl><tt:BitrateLimit>256</tt:BitrateLimit></tt:RateControl>
        </tt:VideoEncoderConfiguration>
      </trt:Profiles>
    </trt:GetProfilesResponse>"""
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope(body))

    def handle_get_stream_uri(self, path: str, body_child: Optional[ET.Element]) -> None:
        token = ""
        if body_child is not None:
            for elem in body_child.iter():
                if local_name(elem.tag) == "ProfileToken" and elem.text:
                    token = elem.text.strip()
                    break

        if token == "profile_3":
            with self.state.lock:
                self.state.jpeg_stream_uri_calls += 1
            stream_path = self.state.jpeg_path
        elif token == "profile_sd":
            stream_path = self.state.sd_path
        else:
            stream_path = self.state.hd_path
        uri = f"rtsp://{self.state.rtsp_host}:{self.state.rtsp_port}/{stream_path}"

        if "media2" in path:
            body = f"""<tr2:GetStreamUriResponse>
      <tr2:Uri>{uri}</tr2:Uri>
    </tr2:GetStreamUriResponse>"""
        else:
            body = f"""<trt:GetStreamUriResponse>
      <trt:MediaUri>
        <tt:Uri>{uri}</tt:Uri>
      </trt:MediaUri>
    </trt:GetStreamUriResponse>"""
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope(body))

    def handle_get_configuration_options(self) -> None:
        body = """<tptz:GetConfigurationOptionsResponse>
      <tptz:PTZConfigurationOptions>
        <tt:Spaces>
          <tt:ContinuousPanTiltVelocitySpace>
            <tt:URI>http://www.onvif.org/ver10/tptz/PanTiltSpaces/VelocityGenericSpace</tt:URI>
            <tt:XRange><tt:Min>-1.0</tt:Min><tt:Max>1.0</tt:Max></tt:XRange>
            <tt:YRange><tt:Min>-1.0</tt:Min><tt:Max>1.0</tt:Max></tt:YRange>
          </tt:ContinuousPanTiltVelocitySpace>
        </tt:Spaces>
        <tt:PTZTimeout><tt:Min>PT1S</tt:Min><tt:Max>PT10S</tt:Max></tt:PTZTimeout>
      </tptz:PTZConfigurationOptions>
    </tptz:GetConfigurationOptionsResponse>"""
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope(body))

    def handle_continuous_move(self, body_child: Optional[ET.Element]) -> None:
        pan = 0.0
        tilt = 0.0
        has_timeout = False
        if body_child is not None:
            for elem in body_child.iter():
                lname = local_name(elem.tag)
                if lname == "PanTilt":
                    pan = float(elem.attrib.get("x", "0"))
                    tilt = float(elem.attrib.get("y", "0"))
                elif lname == "Timeout" and (elem.text or "").strip():
                    has_timeout = True
        if has_timeout and self.state.tapo_reject_ptz_timeout:
            with self.state.lock:
                self.state.ptz_timeout_faults += 1
            self.send_text(
                500,
                "application/soap+xml; charset=utf-8",
                soap_fault("ter:InvalidArgVal", "Timeout not supported on Tapo C200"),
            )
            return
        with self.state.lock:
            self.state.continuous_move_calls += 1
            self.state.last_pan = pan
            self.state.last_tilt = tilt
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope("<tptz:ContinuousMoveResponse/>"))

    def handle_stop(self) -> None:
        with self.state.lock:
            self.state.stop_calls += 1
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope("<tptz:StopResponse/>"))

    def handle_create_pullpoint(self) -> None:
        with self.state.lock:
            sub_id = str(self.state.next_sub_id)
            self.state.next_sub_id += 1
            sub = PullPointSubscription(sub_id=sub_id, ttl_seconds=120)
            if self.state.global_pending_motion > 0:
                sub.pending_motion_count += self.state.global_pending_motion
                self.state.global_pending_motion = 0
            self.state.subscriptions[sub_id] = sub

        sub_host = "127.0.0.1" if self.state.tapo_loopback_subscription else self.state.advertised_host
        sub_addr = f"http://{sub_host}:{self.state.port}/onvif/event_service?Idx={sub_id}"
        header = (
            '<wsa:Action s:mustUnderstand="1">'
            "http://www.onvif.org/ver10/events/wsdl/EventPortType/CreatePullPointSubscriptionResponse"
            "</wsa:Action>"
        )
        body = f"""<tev:CreatePullPointSubscriptionResponse>
      <tev:SubscriptionReference>
        <wsa:Address>{sub_addr}</wsa:Address>
      </tev:SubscriptionReference>
      <wsnt:CurrentTime>{utc_now_iso()}</wsnt:CurrentTime>
      <wsnt:TerminationTime>{utc_future_iso(120)}</wsnt:TerminationTime>
    </tev:CreatePullPointSubscriptionResponse>"""
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope(body, header))

    def _get_sub(self, query: str) -> Optional[PullPointSubscription]:
        qs = urllib.parse.parse_qs(query)
        idx = qs.get("Idx", ["0"])[0]
        return self.state.subscriptions.get(idx)

    def handle_pull_messages(self, query: str, root: ET.Element, body_child: Optional[ET.Element]) -> None:
        timeout_s = 2.0
        if body_child is not None:
            for elem in body_child.iter():
                if local_name(elem.tag) == "Timeout" and elem.text:
                    timeout_s = parse_iso_duration_seconds(elem.text, default=2.0)
                    break

        wsa_to = ""
        for elem in root.iter():
            if local_name(elem.tag) == "To" and elem.text:
                wsa_to = elem.text.strip()
                break

        wait_cap_s = min(max(timeout_s, 0.2), 2.0)
        messages_xml: List[str] = []

        with self.state.cond:
            self.state.pull_messages_calls += 1
            if self.state.tapo_loopback_subscription and wsa_to.startswith(f"http://127.0.0.1:{self.state.port}/"):
                self.state.loopback_wsa_to_verified += 1
            sub = self._get_sub(query)
            if sub is None or not sub.active:
                self.send_text(
                    500,
                    "application/soap+xml; charset=utf-8",
                    soap_fault("ter:NoSuchResource", "Subscription not found or expired", code="s:Receiver"),
                )
                return

            if not sub.initialized_sent:
                sub.initialized_sent = True
                sub.last_motion_state = False
                messages_xml.append(self._motion_notification_xml("Initialized", "false"))
            else:
                if sub.pending_motion_count == 0 and self.state.global_pending_motion > 0:
                    sub.pending_motion_count += self.state.global_pending_motion
                    self.state.global_pending_motion = 0

                if sub.pending_motion_count == 0:
                    self.state.cond.wait(timeout=wait_cap_s)
                    if sub.pending_motion_count == 0 and self.state.global_pending_motion > 0:
                        sub.pending_motion_count += self.state.global_pending_motion
                        self.state.global_pending_motion = 0

                if sub.pending_motion_count > 0:
                    sub.pending_motion_count -= 1
                    if sub.last_motion_state:
                        messages_xml.append(self._motion_notification_xml("Changed", "false"))
                    messages_xml.append(self._motion_notification_xml("Changed", "true"))
                    sub.last_motion_state = True
                    self.state.motion_events_sent += 1
                elif sub.last_motion_state:
                    sub.last_motion_state = False
                    messages_xml.append(self._motion_notification_xml("Changed", "false"))

        header = (
            '<wsa:Action s:mustUnderstand="1">'
            "http://www.onvif.org/ver10/events/wsdl/PullPointSubscription/PullMessagesResponse"
            "</wsa:Action>"
        )
        msgs_block = "\n".join(messages_xml)
        body = f"""<tev:PullMessagesResponse>
      <tev:CurrentTime>{utc_now_iso()}</tev:CurrentTime>
      <tev:TerminationTime>{utc_future_iso(120)}</tev:TerminationTime>
      {msgs_block}
    </tev:PullMessagesResponse>"""
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope(body, header))

    def _motion_notification_xml(self, prop_op: str, is_motion: str) -> str:
        return f"""<wsnt:NotificationMessage>
        <wsnt:Topic Dialect="http://www.onvif.org/ver10/tev/topicExpression/ConcreteSet">tns1:RuleEngine/CellMotionDetector/Motion</wsnt:Topic>
        <wsnt:Message>
          <tt:Message UtcTime="{utc_now_iso()}" PropertyOperation="{prop_op}">
            <tt:Source>
              <tt:SimpleItem Name="VideoSourceConfigurationToken" Value="vs_1"/>
              <tt:SimpleItem Name="Rule" Value="MyMotionDetectorRule"/>
            </tt:Source>
            <tt:Data>
              <tt:SimpleItem Name="IsMotion" Value="{is_motion}"/>
            </tt:Data>
          </tt:Message>
        </wsnt:Message>
      </wsnt:NotificationMessage>"""

    def handle_renew(self, query: str) -> None:
        with self.state.lock:
            sub = self._get_sub(query)
            if sub is None or not sub.active:
                self.send_text(
                    500,
                    "application/soap+xml; charset=utf-8",
                    soap_fault("ter:NoSuchResource", "Subscription not found", code="s:Receiver"),
                )
                return
        body = f"""<wsnt:RenewResponse>
      <wsnt:TerminationTime>{utc_future_iso(120)}</wsnt:TerminationTime>
      <wsnt:CurrentTime>{utc_now_iso()}</wsnt:CurrentTime>
    </wsnt:RenewResponse>"""
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope(body))

    def handle_unsubscribe(self, query: str) -> None:
        with self.state.cond:
            sub = self._get_sub(query)
            if sub is not None:
                sub.active = False
            self.state.cond.notify_all()
        self.send_text(200, "application/soap+xml; charset=utf-8", soap_envelope("<wsnt:UnsubscribeResponse/>"))


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Mock ONVIF Camera Server for BabyCam E2E tests")
    parser.add_argument("--host", default=os.environ.get("MOCK_ONVIF_BIND_HOST", "0.0.0.0"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("MOCK_ONVIF_PORT", "8088")))
    parser.add_argument("--advertised-host", default=os.environ.get("MOCK_ONVIF_ADVERTISED_HOST", "10.0.2.2"))
    parser.add_argument("--rtsp-host", default=os.environ.get("MOCK_ONVIF_RTSP_HOST", "10.0.2.2"))
    parser.add_argument("--rtsp-port", type=int, default=int(os.environ.get("MOCK_ONVIF_RTSP_PORT", "8554")))
    parser.add_argument("--hd-path", default=os.environ.get("MOCK_ONVIF_HD_PATH", "cam1_hd"))
    parser.add_argument("--sd-path", default=os.environ.get("MOCK_ONVIF_SD_PATH", "cam1_sd"))
    parser.add_argument("--jpeg-path", default=os.environ.get("MOCK_ONVIF_JPEG_PATH", "stream8"))
    parser.add_argument("--username", default=os.environ.get("MOCK_ONVIF_USER", "babycam"))
    parser.add_argument("--password", default=os.environ.get("MOCK_ONVIF_PASS", "secret123"))
    parser.add_argument("--require-digest", action="store_true")
    parser.add_argument("--disable-media2", action="store_true")
    parser.add_argument("--allow-ptz-timeout", action="store_true", help="Disable Tapo C200 <tptz:Timeout> SOAP fault quirk")
    parser.add_argument("--no-loopback-subscription", action="store_true", help="Disable Tapo C200 127.0.0.1 SubscriptionReference quirk")
    parser.add_argument("--verbose", action="store_true")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    ThreadingHTTPServer.allow_reuse_address = True
    server = ThreadingHTTPServer((args.host, args.port), MockOnvifHandler)
    actual_port = server.server_address[1]
    server.state = MockOnvifState(  # type: ignore[attr-defined]
        advertised_host=args.advertised_host,
        port=actual_port,
        rtsp_host=args.rtsp_host,
        rtsp_port=args.rtsp_port,
        hd_path=args.hd_path,
        sd_path=args.sd_path,
        jpeg_path=args.jpeg_path,
        username=args.username,
        password=args.password,
        require_digest=args.require_digest,
        disable_media2=args.disable_media2,
        tapo_reject_ptz_timeout=not args.allow_ptz_timeout,
        tapo_loopback_subscription=not args.no_loopback_subscription,
    )
    server.verbose = args.verbose  # type: ignore[attr-defined]
    print(
        f"[mock_onvif_server] Listening on {args.host}:{actual_port} "
        f"(advertised={args.advertised_host}:{actual_port}, rtsp={args.rtsp_host}:{args.rtsp_port})",
        flush=True,
    )
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
