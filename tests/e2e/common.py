#!/usr/bin/env python3
"""E2E 测试公共工具：API 客户端、数据库/Redis 操作、备份恢复与清理。"""
from __future__ import annotations

import hashlib
import json
import os
import re
import secrets
import subprocess
import sys
import time
import traceback
from pathlib import Path

import requests

BASE = os.environ.get("E2E_BASE", "http://127.0.0.1:8610")
HOST_IP = os.environ.get("E2E_HOST_IP", "172.26.0.1")
LLM_PORT = 18999
SITE_PORT = 18998
DB_CONTAINER = "aitoubiao-v2-db"
REDIS_CONTAINER = "aitoubiao-v2-redis"
DB_USER = "aitoubiao"
DB_NAME = "aitoubiao"
USER_PASSWORD = "E2ePassw0rd!"
ADMIN_PASSWORD = "E2ePassw0rd!"
ADMIN_USERNAME = "e2e_admin"
E2E_DIR = Path(__file__).resolve().parent
ARTIFACT_DIR = E2E_DIR / "artifacts"
BACKUP_PATH = E2E_DIR / ".backup.json"
EXPECTED_PATH = E2E_DIR / "expected_endpoints.json"

TEST_COMPANY = "演智测试科技有限公司"
TEST_COMPANY_2 = "演智测试第二公司"
MAIN_NOTICE_TITLE = "演智测试咨询服务项目招标公告"
AWARD_NOTICE_TITLE = "演智测试咨询服务项目中标结果公告"


def host_docker(args, input_text=None, timeout=120):
    p = subprocess.run(args, input=input_text, text=True, capture_output=True, timeout=timeout)
    if p.returncode != 0:
        raise RuntimeError(f"docker 命令失败: {' '.join(args)}\nSTDOUT={p.stdout[:1000]}\nSTDERR={p.stderr[:2000]}")
    return p.stdout


def psql(sql: str) -> str:
    return host_docker(
        ["docker", "exec", "-i", DB_CONTAINER, "psql", "-U", DB_USER, "-d", DB_NAME,
         "-At", "-v", "ON_ERROR_STOP=1", "-f", "-"],
        input_text=sql, timeout=180,
    )


def redis_get(key: str) -> str:
    return host_docker(["docker", "exec", REDIS_CONTAINER, "redis-cli", "--raw", "GET", key]).strip()


def select_json(sql: str):
    out = psql("SELECT COALESCE(json_agg(t), '[]'::json) FROM (" + sql + ") t;")
    out = out.strip()
    if not out:
        return []
    return json.loads(out)


def sqlq(v) -> str:
    return "'" + str(v).replace("'", "''") + "'"


def id_list(ids) -> str:
    arr = [int(x) for x in ids if x is not None]
    return ",".join(str(x) for x in arr) if arr else "NULL"


def pbkdf2_hash(password: str) -> str:
    salt = secrets.token_hex(16)
    dk = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), bytes.fromhex(salt), 200000, dklen=32).hex()
    return "pbkdf2_sha256$200000$" + salt + "$" + dk


def canon_path(path: str) -> str:
    p = path.split("?", 1)[0]
    p = re.sub(r"/\{[^}]+\}", "/{id}", p)
    p = re.sub(r"/\d+(?=/|$)", "/{id}", p)
    return p


def canon_ep(method: str, path: str) -> str:
    return method.upper() + " " + canon_path(path)


def now_str() -> str:
    return time.strftime("%Y-%m-%d %H:%M:%S")


class E2E:
    def __init__(self):
        self.checks = []
        self.section_name = "初始化"
        self.coverage = set()
        self.tokens = {}
        self.users = {}
        self.ctx = {}
        self.keep = {"notice_ids": set()}
        self.cleanup_projects = set()
        self.cleanup_companies = set()
        self.cleanup_notices = set()
        self.cleanup_lib = set()
        self.cleanup_subs = set()
        self.cleanup_accounts = set()
        self.cleanup_extra_users = set()
        self.admin_session_token = None
        self.real_admin_id = None
        self.backup = None
        self.started = time.time()
        self.errors = []
        self.ui_report = None
        self.mock_proc = None
        self.notes = []
        ARTIFACT_DIR.mkdir(parents=True, exist_ok=True)
        self.expected = json.loads(EXPECTED_PATH.read_text(encoding="utf-8"))

    # ------------------------------------------------------------- 基础断言
    def section(self, name):
        self.section_name = name
        print(f"\n=== {name} ===", flush=True)

    def check(self, name, cond, detail=""):
        ok = bool(cond)
        self.checks.append({"section": self.section_name, "name": name, "ok": ok, "detail": str(detail)[:800]})
        mark = "PASS" if ok else "FAIL"
        line = f"[{mark}] {name}"
        if not ok and detail:
            line += f" -- {str(detail)[:500]}"
        print(line, flush=True)
        return ok

    def eq(self, name, actual, expected, detail=""):
        cond = actual == expected
        d = f"期望 {expected!r}，实际 {actual!r}"
        if detail:
            d += f"；{detail}"
        return self.check(name, cond, d)

    def need(self, key):
        v = self.ctx.get(key)
        if v is None:
            raise AssertionError(f"缺少前置上下文 {key}")
        return v

    def run_step(self, name, fn):
        self.section(name)
        t0 = time.time()
        try:
            fn()
        except Exception as e:
            self.check(f"{name} 未中断", False, f"{type(e).__name__}: {e}")
            self.errors.append({"section": name, "error": traceback.format_exc()})
            print(traceback.format_exc(), flush=True)
        print(f"--- {name} 用时 {time.time() - t0:.1f}s", flush=True)

    # ------------------------------------------------------------- HTTP
    def call(self, method, path, token=None, **kw):
        method = method.upper()
        headers = dict(kw.pop("headers", {}) or {})
        if token:
            headers["Authorization"] = "Bearer " + token
        timeout = kw.pop("timeout", 90)
        url = path if path.startswith("http") else BASE + path
        r = requests.request(method, url, headers=headers, timeout=timeout, **kw)
        self.coverage.add(canon_ep(method, path if not path.startswith("http") else path.replace(BASE, "")))
        return r

    def expect(self, method, path, token=None, status=200, contains=None, label=None, **kw):
        r = self.call(method, path, token=token, **kw)
        name = label or f"{method.upper()} {canon_path(path)} 返回 {status}"
        ok = r.status_code == status
        detail = f"实际 {r.status_code} {r.text[:400]}"
        if ok and contains is not None:
            text = r.text
            if isinstance(contains, (list, tuple)):
                ok = all(str(c) in text for c in contains)
            else:
                ok = str(contains) in text
            if not ok:
                detail = f"响应未包含 {contains!r}：{text[:400]}"
        self.check(name, ok, "" if ok else detail)
        return r

    def json_of(self, r):
        if not r.content:
            return None
        try:
            return r.json()
        except Exception:
            return {"_text": r.text[:500]}

    def data(self, method, path, token=None, status=200, contains=None, label=None, **kw):
        r = self.expect(method, path, token=token, status=status, contains=contains, label=label, **kw)
        return self.json_of(r)

    # ------------------------------------------------------------- 登录
    def captcha(self):
        r = self.call("GET", "/api/auth/captcha")
        if r.status_code != 200:
            raise RuntimeError(f"验证码接口失败 {r.status_code}: {r.text[:200]}")
        d = r.json()
        code = redis_get("aitoubiao:captcha:" + str(d.get("captcha_id")))
        return d, code

    def login_attempt(self, username, password):
        d, code = self.captcha()
        return self.call("POST", "/api/auth/login", json={
            "username": username, "password": password,
            "captcha_id": d.get("captcha_id"), "captcha_code": code,
        })

    def login(self, username, password, store=True):
        r = self.login_attempt(username, password)
        if r.status_code != 200:
            raise RuntimeError(f"登录 {username} 失败 {r.status_code}: {r.text[:300]}")
        d = r.json()
        token = d.get("token")
        if store:
            self.tokens[username] = token
        return d, token

    # ------------------------------------------------------------- 备份/恢复
    def _backup_snapshot(self):
        return {
            "settings": select_json("SELECT key, value FROM settings ORDER BY key"),
            "sources": select_json(
                "SELECT id, name, type, config_json, enabled, description, last_run_at, last_status, "
                "last_message, paused_until, created_at FROM sources ORDER BY id"),
            "max": {
                "audit_logs": select_json("SELECT COALESCE(MAX(id),0) AS m FROM audit_logs")[0]["m"],
                "notifications": select_json("SELECT COALESCE(MAX(id),0) AS m FROM notifications")[0]["m"],
                "jobs": select_json("SELECT COALESCE(MAX(id),0) AS m FROM jobs")[0]["m"],
                "ai_usage": select_json("SELECT COALESCE(MAX(id),0) AS m FROM ai_usage")[0]["m"],
                "crawl_runs": select_json("SELECT COALESCE(MAX(id),0) AS m FROM crawl_runs")[0]["m"],
                "files": select_json("SELECT COALESCE(MAX(id),0) AS m FROM files")[0]["m"],
            },
            "taken_at": now_str(),
        }

    def restore_settings_sources(self):
        b = self.backup or {}
        settings = b.get("settings") or []
        sources = b.get("sources") or []
        sql = ["BEGIN;"]
        sql.append("DELETE FROM settings;")
        if settings:
            lit = sqlq(json.dumps(settings, ensure_ascii=False))
            sql.append("INSERT INTO settings(key,value) SELECT key,value FROM json_to_recordset(" + lit +
                       "::json) AS x(key text, value text);")
        keep_src_ids = id_list([s["id"] for s in sources])
        sql.append("DELETE FROM crawl_runs WHERE source_id IS NOT NULL AND source_id NOT IN (" + keep_src_ids + ");")
        sql.append("DELETE FROM sources;")
        if sources:
            lit = sqlq(json.dumps(sources, ensure_ascii=False))
            cols = ("id bigint, name text, type text, config_json text, enabled smallint, description text, "
                    "last_run_at text, last_status text, last_message text, paused_until text, created_at text")
            sql.append("INSERT INTO sources(id,name,type,config_json,enabled,description,last_run_at,last_status,"
                       "last_message,paused_until,created_at) SELECT id,name,type,config_json,enabled,description,"
                       "last_run_at,last_status,last_message,paused_until,created_at FROM json_to_recordset(" +
                       lit + "::json) AS x(" + cols + ");")
        sql.append("SELECT setval('sources_id_seq', COALESCE((SELECT MAX(id) FROM sources), 0) + 1, false);")
        sql.append("COMMIT;")
        psql("\n".join(sql))

    def prepare(self):
        """启动模拟服务、备份真实设置/来源、复用上次失败备份、清理旧测试残留、准备管理员与用户。"""
        self.section("测试准备")
        self.start_mock_servers()
        if BACKUP_PATH.exists():
            self.backup = json.loads(BACKUP_PATH.read_text(encoding="utf-8"))
            self.notes.append("发现上次未完成的备份，先恢复设置与来源后继续。")
            self.restore_settings_sources()
        else:
            self.backup = self._backup_snapshot()
            BACKUP_PATH.write_text(json.dumps(self.backup, ensure_ascii=False, indent=2), encoding="utf-8")
        print("备份完成，settings=", len(self.backup["settings"]), "sources=", len(self.backup["sources"]), flush=True)
        self._preclean()
        # 测试期间停用全部真实来源，防止定时采集/手动 run_all 写入真实公告；清理时按备份恢复
        psql("UPDATE sources SET enabled = 0;");
        row = select_json("SELECT id FROM users WHERE username='admin' AND active=1")
        if not row:
            raise RuntimeError("未找到真实管理员 admin")
        self.real_admin_id = int(row[0]["id"])
        tok = secrets.token_urlsafe(32)
        psql("INSERT INTO sessions(token,user_id,expires_at,created_at) VALUES (" + sqlq(tok) + "," +
             str(self.real_admin_id) + "," + sqlq(time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(time.time() + 7 * 86400))) +
             "," + sqlq(now_str()) + ");")
        self.admin_session_token = tok
        self.tokens["admin"] = tok
        self.ctx["admin_id"] = self.real_admin_id
        psql("DELETE FROM sessions WHERE user_id IN (SELECT id FROM users WHERE username LIKE 'e2e_%');"
             "DELETE FROM users WHERE username LIKE 'e2e_%';")
        h = pbkdf2_hash(ADMIN_PASSWORD)
        psql("INSERT INTO users(username,password_hash,display_name,role,phone,active,created_at) VALUES (" +
             sqlq(ADMIN_USERNAME) + "," + sqlq(h) + "," + sqlq("E2E管理员") + ",'admin','',1," + sqlq(now_str()) + ");")
        self.check("准备：设置/来源已备份且测试残留已清理", True)

    def wait_job(self, jid, token=None, timeout=120):
        """轮询任务到 done/error，返回任务对象；error 时抛异常。"""
        deadline = time.time() + timeout
        last = None
        while time.time() < deadline:
            r = self.call("GET", f"/api/jobs/{jid}", token=token or self.tokens.get("admin"))
            if r.status_code == 200:
                last = r.json()
                st = last.get("status")
                if st == "done":
                    return last
                if st == "error":
                    raise AssertionError(f"任务 {jid} 失败：{str(last.get('message'))[:500]}")
            time.sleep(0.5)
        raise AssertionError(f"任务 {jid} 超时：{last}")

    def start_mock_servers(self):
        subprocess.run(["pkill", "-f", str(E2E_DIR / "mock_servers.py")], capture_output=True)
        time.sleep(0.4)
        env = dict(os.environ)
        self.mock_proc = subprocess.Popen(
            [sys.executable, str(E2E_DIR / "mock_servers.py")],
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env,
        )
        import socket
        for port in (LLM_PORT, SITE_PORT):
            deadline = time.time() + 15
            while time.time() < deadline:
                try:
                    with socket.create_connection(("127.0.0.1", port), timeout=1):
                        break
                except OSError:
                    time.sleep(0.2)
            else:
                raise RuntimeError(f"模拟服务端口 {port} 未就绪")

    def stop_mock_servers(self):
        if self.mock_proc and self.mock_proc.poll() is None:
            self.mock_proc.terminate()
            try:
                self.mock_proc.wait(timeout=5)
            except Exception:
                self.mock_proc.kill()
        subprocess.run(["pkill", "-f", str(E2E_DIR / "mock_servers.py")], capture_output=True)

    # ------------------------------------------------------------- 清理
    def _delete_projects(self, ids):
        if not ids:
            return
        lst = id_list(ids)
        psql("\n".join([
            "BEGIN;",
            "DELETE FROM section_versions WHERE section_id IN (SELECT id FROM bid_sections WHERE doc_id IN (SELECT id FROM bid_docs WHERE project_id IN (" + lst + ")));",
            "DELETE FROM checks WHERE doc_id IN (SELECT id FROM bid_docs WHERE project_id IN (" + lst + "));",
            "DELETE FROM bid_sections WHERE doc_id IN (SELECT id FROM bid_docs WHERE project_id IN (" + lst + "));",
            "DELETE FROM bid_docs WHERE project_id IN (" + lst + ");",
            "DELETE FROM tender_docs WHERE project_id IN (" + lst + ");",
            "DELETE FROM project_events WHERE project_id IN (" + lst + ");",
            "DELETE FROM projects WHERE id IN (" + lst + ");",
            "COMMIT;",
        ]))

    def _delete_companies(self, ids):
        if not ids:
            return
        lst = id_list(ids)
        psql("\n".join([
            "BEGIN;",
            "DELETE FROM matches WHERE company_id IN (" + lst + ");",
            "DELETE FROM library_items WHERE company_id IN (" + lst + ");",
            "DELETE FROM subscriptions WHERE company_id IN (" + lst + ");",
            "DELETE FROM platform_accounts WHERE company_id IN (" + lst + ");",
            "DELETE FROM companies WHERE id IN (" + lst + ");",
            "COMMIT;",
        ]))

    def _delete_notices(self, ids):
        if not ids:
            return
        lst = id_list(ids)
        psql("\n".join([
            "BEGIN;",
            "DELETE FROM matches WHERE notice_id IN (" + lst + ");",
            "DELETE FROM notices WHERE id IN (" + lst + ");",
            "COMMIT;",
        ]))

    def _preclean(self):
        maxes = self.backup.get("max", {})
        e2e_uids = [r["id"] for r in select_json("SELECT id FROM users WHERE username LIKE 'e2e_%'")]
        e2e_ul = id_list(e2e_uids)
        psql("\n".join([
            "BEGIN;",
            "DELETE FROM sessions WHERE user_id IN (" + e2e_ul + ");",
            "DELETE FROM notifications WHERE user_id IN (" + e2e_ul + ");",
            "DELETE FROM jobs WHERE created_by IN (" + e2e_ul + ");",
            "DELETE FROM users WHERE id IN (" + e2e_ul + ");",
            "DELETE FROM audit_logs WHERE username LIKE 'e2e_%';",
            "COMMIT;",
        ]))
        cids = [int(r["id"]) for r in select_json(
            "SELECT id FROM companies WHERE name IN (" + sqlq(TEST_COMPANY) + "," + sqlq(TEST_COMPANY_2) + ")")]
        pids = [int(r["id"]) for r in select_json(
            "SELECT id FROM projects WHERE company_id IN (" + id_list(cids) +
            ") OR name LIKE '演智测试%' OR name LIKE 'E2E模拟%' OR name LIKE 'E2E测试%'")]
        if pids:
            self._delete_projects(pids)
        if cids:
            self._delete_companies(cids)
            psql("DELETE FROM files WHERE filename=" + sqlq("演智测试招标文件.docx") + ";")
        nids = [int(r["id"]) for r in select_json(
            "SELECT id FROM notices WHERE title LIKE 'E2E模拟%' OR title LIKE '演智测试%' OR title LIKE 'E2E测试%' "
            "OR title LIKE 'E2E手动%' OR source_id IN (SELECT id FROM sources WHERE name LIKE 'E2E Mock%')")]
        if nids:
            self._delete_notices(nids)
        sid_rows = select_json("SELECT id FROM sources WHERE name LIKE 'E2E Mock%'")
        sids = [r["id"] for r in sid_rows]
        if sids:
            psql("DELETE FROM crawl_runs WHERE source_id IN (" + id_list(sids) + ");DELETE FROM sources WHERE id IN (" + id_list(sids) + ");")
        psql("\n".join([
            "BEGIN;",
            "DELETE FROM audit_logs WHERE id > " + str(int(maxes.get("audit_logs", 0))) + ";",
            "DELETE FROM notifications WHERE id > " + str(int(maxes.get("notifications", 0))) + ";",
            "DELETE FROM jobs WHERE id > " + str(int(maxes.get("jobs", 0))) + ";",
            "DELETE FROM ai_usage WHERE id > " + str(int(maxes.get("ai_usage", 0))) + ";",
            "DELETE FROM crawl_runs WHERE id > " + str(int(maxes.get("crawl_runs", 0))) + ";",
            "DELETE FROM files WHERE id > " + str(int(maxes.get("files", 0))) + " AND filename <> " + sqlq("演智测试招标文件.docx") + ";",
            "COMMIT;",
        ]))

    def cleanup(self):
        """清理测试副作用，保留主演示数据（演智测试科技有限公司及其项目/标书）。成功返回 True。"""
        b = self.backup or {}
        maxes = b.get("max", {})
        ok = True
        try:
            e2e_uids = [r["id"] for r in select_json("SELECT id FROM users WHERE username LIKE 'e2e_%'")]
            if e2e_uids:
                ul = id_list(e2e_uids)
                psql("\n".join([
                    "BEGIN;",
                    "DELETE FROM sessions WHERE user_id IN (" + ul + ");",
                    "DELETE FROM notifications WHERE user_id IN (" + ul + ");",
                    "DELETE FROM jobs WHERE created_by IN (" + ul + ");",
                    "DELETE FROM users WHERE id IN (" + ul + ");",
                    "COMMIT;",
                ]))
            if self.admin_session_token:
                psql("DELETE FROM sessions WHERE token=" + sqlq(self.admin_session_token) + ";")
            keep_pid = self.keep.get("project_id")
            all_test_pids = set(self.cleanup_projects)
            keep_cid = self.keep.get("company_id")
            test_cids = set(self.cleanup_companies)
            if test_cids:
                extra = select_json("SELECT id FROM projects WHERE company_id IN (" + id_list(test_cids) + ")")
                all_test_pids |= {int(r["id"]) for r in extra}
            if keep_pid:
                all_test_pids.discard(int(keep_pid))
            if all_test_pids:
                self._delete_projects(sorted(all_test_pids))
            if keep_cid:
                test_cids.discard(int(keep_cid))
            if test_cids:
                self._delete_companies(sorted(test_cids))
            if self.cleanup_lib:
                psql("DELETE FROM library_items WHERE id IN (" + id_list(self.cleanup_lib) + ");")
            if self.cleanup_subs:
                psql("DELETE FROM subscriptions WHERE id IN (" + id_list(self.cleanup_subs) + ");")
            if self.cleanup_accounts:
                psql("DELETE FROM platform_accounts WHERE id IN (" + id_list(self.cleanup_accounts) + ");")
            keep_notices = {int(x) for x in (self.keep.get("notice_ids") or set())}
            nids = {int(x) for x in self.cleanup_notices}
            extra_n = select_json("SELECT id FROM notices WHERE title LIKE 'E2E模拟%' OR title LIKE 'E2E手动%' OR title LIKE 'E2E测试%'")
            nids |= {int(r["id"]) for r in extra_n}
            if keep_cid:
                extra_n2 = select_json("SELECT id FROM notices WHERE title LIKE '演智测试%'")
                nids |= {int(r["id"]) for r in extra_n2}
            nids -= keep_notices
            if nids:
                self._delete_notices(sorted(nids))
            keep_fid = self.keep.get("file_id")
            max_files = int(maxes.get("files", 0))
            file_rows = select_json("SELECT id FROM files WHERE id > " + str(max_files))
            del_files = [int(r["id"]) for r in file_rows if not keep_fid or int(r["id"]) != int(keep_fid)]
            if del_files:
                psql("DELETE FROM files WHERE id IN (" + id_list(del_files) + ");")
            psql("\n".join([
                "BEGIN;",
                "DELETE FROM jobs WHERE id > " + str(int(maxes.get("jobs", 0))) + ";",
                "DELETE FROM ai_usage WHERE id > " + str(int(maxes.get("ai_usage", 0))) + ";",
                "DELETE FROM audit_logs WHERE id > " + str(int(maxes.get("audit_logs", 0))) + ";",
                "DELETE FROM notifications WHERE id > " + str(int(maxes.get("notifications", 0))) + ";",
                "DELETE FROM crawl_runs WHERE id > " + str(int(maxes.get("crawl_runs", 0))) + ";",
                "COMMIT;",
            ]))
            self.restore_settings_sources()
            BACKUP_PATH.unlink(missing_ok=True)
        except Exception as e:
            ok = False
            self.notes.append(f"清理失败：{type(e).__name__}: {e}")
            print(traceback.format_exc(), flush=True)
            try:
                self.restore_settings_sources()
            except Exception as e2:
                self.notes.append(f"恢复设置/来源也失败：{type(e2).__name__}: {e2}")
        return ok

    # ------------------------------------------------------------- 统计
    def coverage_report(self):
        expected = {canon_ep(e.split(" ", 1)[0], e.split(" ", 1)[1]) for e in self.expected}
        covered = set(self.coverage)
        covered_expected = expected & covered
        missing = sorted(expected - covered)
        extra = sorted(covered - expected)
        return {
            "expected_total": len(expected),
            "covered_expected": len(covered_expected),
            "missing": missing,
            "extra": extra,
            "all_covered": len(missing) == 0,
        }
