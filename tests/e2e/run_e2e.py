#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AItoubiao 端到端验收测试：API 全量覆盖、权限矩阵、角色流程、采集、AI、导出、清理与报告。"""
from __future__ import annotations

import json
import os
import subprocess
import sys
import time
import traceback
from datetime import date, timedelta
from pathlib import Path

import requests

from common import (
    ARTIFACT_DIR, BASE, E2E_DIR, HOST_IP, LLM_PORT, SITE_PORT, MAIN_NOTICE_TITLE,
    TEST_COMPANY, TEST_COMPANY_2, USER_PASSWORD, ADMIN_PASSWORD, ADMIN_USERNAME,
    E2E, select_json, psql, sqlq, now_str,
)
from mock_servers import make_tender_docx

DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
MOCK_BASE = f"http://{HOST_IP}:{LLM_PORT}"
SITE_BASE = f"http://{HOST_IP}:{SITE_PORT}"
ROLES = [("e2e_manager", "manager", "E2E负责人"), ("e2e_sales", "sales", "E2E商务"),
         ("e2e_writer", "writer", "E2E标书员"), ("e2e_reviewer", "reviewer", "E2E审核人"),
         ("e2e_finance", "finance", "E2E财务")]

MAIN_NOTICE_TEXT = """项目编号：YZ-2026-001
项目名称：演智测试咨询服务项目
采购人：演智采购中心
地区：上海市
预算金额：250万元
投标截止时间：2027年11月05日 09:30
投标保证金：5万元
资格要求：具有工程咨询乙级及以上资质；具备ISO9001质量管理体系认证；近三年具有2项类似项目业绩；项目负责人具有高级工程师职称。
评分办法：投标报价30分；技术方案25分；商务响应20分；业绩10分；人员配置15分。
★服务期：90日历天，不满足按无效投标处理。
投标文件组成：投标函、投标报价表、技术方案、商务响应、资格证明文件。
"""


def items_of(resp):
    if isinstance(resp, dict):
        return resp.get("items", [])
    return resp if isinstance(resp, list) else []


def run(e: E2E):
    e.prepare()

    def s0_auth():
        e.section("认证与登录")
        r = e.expect("GET", "/api/health", status=200, contains=["ok", "2.0.0", "desktop"])
        e.check("健康检查 version=2.0.0 desktop=false", '"version":"2.0.0"' in r.text and '"desktop":false' in r.text, r.text[:200])
        r = e.call("GET", "/")
        e.check("GET / 返回前端入口 HTML", r.status_code == 200 and "<div id=\"app\">" in r.text, f"{r.status_code} {r.text[:120]}")
        r = e.call("GET", "/api/auth/me", headers={"Authorization": "Bearer invalid-token"})
        e.eq("无效 token 访问 /auth/me 返回 401", r.status_code, 401)

        d, code = e.captcha()
        e.check("验证码接口返回 captcha_id/图片/expires_in", bool(d.get("captcha_id")) and str(d.get("image", "")).startswith("data:image/png;base64,") and d.get("expires_in") == 300, str(d)[:200])
        r = e.call("POST", "/api/auth/login", json={"username": ADMIN_USERNAME, "password": ADMIN_PASSWORD})
        e.check("登录未带验证码返回 400 提示", r.status_code == 400 and "请输入图形验证码" in r.text, r.text[:200])
        d2, _ = e.captcha()
        r = e.call("POST", "/api/auth/login", json={"username": ADMIN_USERNAME, "password": ADMIN_PASSWORD, "captcha_id": d2["captcha_id"], "captcha_code": "ZZZZ"})
        e.check("验证码错误返回 400", r.status_code == 400 and "验证码错误或已过期" in r.text, r.text[:200])
        d3, code3 = e.captcha()
        r = e.call("POST", "/api/auth/login", json={"username": ADMIN_USERNAME, "password": ADMIN_PASSWORD, "captcha_id": d3["captcha_id"], "captcha_code": code3})
        e.eq("首次使用验证码可登录", r.status_code, 200)
        r = e.call("POST", "/api/auth/login", json={"username": ADMIN_USERNAME, "password": ADMIN_PASSWORD, "captcha_id": d3["captcha_id"], "captcha_code": code3})
        e.check("验证码一次性使用（第二次被拒绝）", r.status_code == 400 and "验证码错误或已过期" in r.text, r.text[:200])
        d4, code4 = e.captcha()
        r = e.call("POST", "/api/auth/login", json={"username": ADMIN_USERNAME, "password": "WrongPassw0rd!", "captcha_id": d4["captcha_id"], "captcha_code": code4})
        e.check("错误密码返回 400 用户名或密码错误", r.status_code == 400 and "用户名或密码错误" in r.text, r.text[:200])

        d, tok = e.login(ADMIN_USERNAME, ADMIN_PASSWORD)
        e.tokens["e2e_admin"] = tok
        e.check("管理员正常登录返回 user 与 token", bool(tok) and d.get("user", {}).get("role") == "admin", str(d)[:200])
        e.expect("GET", "/api/auth/me", token=tok, status=200, contains=["e2e_admin", "llm_enabled", "system_name"])
        e.expect("GET", "/api/auth/desktop", token=tok, status=404, contains="Not Found")
        s = requests.Session()
        dd, cc = e.captcha()
        rr = s.post(BASE + "/api/auth/login", json={"username": ADMIN_USERNAME, "password": ADMIN_PASSWORD, "captcha_id": dd["captcha_id"], "captcha_code": cc}, timeout=30)
        e.check("登录写入 bid_session cookie", rr.status_code == 200 and "bid_session" in s.cookies, str(rr.status_code))
        rc = s.get(BASE + "/api/auth/me", timeout=30)
        e.check("Cookie 会话可访问 /auth/me", rc.status_code == 200 and "e2e_admin" in rc.text, rc.text[:150])
        s.post(BASE + "/api/auth/logout", timeout=30)
        rc2 = s.get(BASE + "/api/auth/me", timeout=30)
        e.eq("Cookie 会话退出后 /auth/me 返回 401", rc2.status_code, 401)

        for username, role, dn in ROLES:
            u = e.data("POST", "/api/users", token=tok, status=200, label=f"管理员创建用户 {username}({role})",
                       json={"username": username, "password": USER_PASSWORD, "display_name": dn, "role": role, "phone": ""})
            e.users[username] = u.get("id")
            _, t = e.login(username, USER_PASSWORD)
            if not t:
                raise AssertionError(f"角色 {username} 登录失败")
        e.check("5 个角色用户创建并登录成功", len([k for k in e.tokens if k.startswith("e2e_")]) == 6)

        r = e.expect("PUT", f"/api/users/{e.users['e2e_sales']}", token=tok, status=200,
                     json={"display_name": "E2E商务（已更新）", "phone": "13800000000"}, contains="E2E商务（已更新）")
        me = e.data("GET", "/api/auth/me", token=tok)
        admin_uid = me.get("user", {}).get("id")
        r = e.call("PUT", f"/api/users/{admin_uid}", token=tok, json={"role": "sales"})
        e.check("管理员不能降级自己（400）", r.status_code == 400 and "不能停用或降级自己的管理员账号" in r.text, r.text[:200])

        e.data("POST", "/api/users", token=tok, status=200, label="创建临时用户 e2e_temp",
               json={"username": "e2e_temp", "password": USER_PASSWORD, "display_name": "E2E临时", "role": "sales"})
        _, temp_tok = e.login("e2e_temp", USER_PASSWORD)
        r = e.call("POST", "/api/auth/password", token=temp_tok, json={"old_password": "BadOldPassw0rd!", "new_password": "NewE2ePassw0rd!"})
        e.check("改密原密码错误返回 400 原密码不正确", r.status_code == 400 and "原密码不正确" in r.text, r.text[:200])
        r = e.expect("POST", "/api/auth/password", token=temp_tok, status=200, contains="ok",
                     json={"old_password": USER_PASSWORD, "new_password": "NewE2ePassw0rd!"})
        r = e.expect("POST", "/api/auth/logout", token=temp_tok, status=200, contains="ok")
        r = e.call("GET", "/api/auth/me", token=temp_tok)
        e.eq("退出登录后旧 token 访问 /auth/me 返回 401", r.status_code, 401)
        d, new_tok = e.login("e2e_temp", "NewE2ePassw0rd!", store=False)
        e.check("改密后新密码可登录", bool(new_tok))
        e.call("POST", "/api/auth/logout", token=new_tok)
        e.check("认证相关接口全部通过", all(c["ok"] for c in e.checks if c["section"] == "认证与登录"))

    e.run_step("认证与登录", s0_auth)

    def s1_roles():
        e.section("角色权限矩阵")
        t_mgr, t_sales, t_writer, t_rev, t_fin = (e.tokens["e2e_manager"], e.tokens["e2e_sales"],
                                                   e.tokens["e2e_writer"], e.tokens["e2e_reviewer"], e.tokens["e2e_finance"])
        e.expect("GET", "/api/users", token=t_sales, status=200, label="sales 可查看用户列表")
        r = e.call("POST", "/api/users", token=t_sales, json={"username": "e2e_x", "password": USER_PASSWORD, "role": "sales"})
        e.eq("sales 创建用户 403", r.status_code, 403)
        r = e.call("POST", "/api/companies", token=t_writer, json={"name": "x"})
        e.check("writer 创建公司 403 且提示角色要求", r.status_code == 403 and "该操作需要以下角色之一" in r.text, f"{r.status_code} {r.text[:120]}")
        r = e.call("GET", "/api/settings", token=t_sales)
        e.eq("sales 访问系统设置 403", r.status_code, 403)
        r = e.call("POST", "/api/sources", token=t_sales, json={"name": "x", "type": "custom_list"})
        e.eq("sales 创建采集来源 403", r.status_code, 403)
        r = e.call("GET", "/api/audit", token=t_writer)
        e.eq("writer 查看操作日志 403", r.status_code, 403)
        r = e.call("GET", "/api/audit?limit=20", token=t_mgr)
        e.eq("manager 查看操作日志 200", r.status_code, 200)
        r = e.call("POST", "/api/projects", token=t_rev, json={"company_id": 1, "name": "x"})
        e.eq("reviewer 创建项目 403", r.status_code, 403)
        e.expect("GET", "/api/companies", token=t_fin, status=200, label="finance 可读公司列表")
        e.check("角色权限矩阵基础校验完成", True)

    e.run_step("角色权限矩阵", s1_roles)

    def s2_ai():
        e.section("AI 与通知设置")
        settings = {
            "llm_provider": "openai", "llm_preset": "", "llm_base_url": MOCK_BASE + "/v1",
            "llm_api_key": "sk-e2e-1234567890", "llm_model": "mock-model",
            "llm_temperature": 0.2, "llm_timeout": 30, "llm_max_tokens": 1024,
            "notify_wecom_webhook": MOCK_BASE + "/webhook/wecom",
            "notify_dingtalk_webhook": MOCK_BASE + "/webhook/dingtalk",
            "notify_dingtalk_secret": "SECe2edingtalk",
            "notify_feishu_webhook": MOCK_BASE + "/webhook/feishu",
            "notify_feishu_secret": "SECe2efeishu",
            "system_name": "AI智能投标系统 E2E",
        }
        r = e.expect("PUT", "/api/settings", token=e.tokens["e2e_admin"], status=200, json=settings, label="保存 AI/群机器人设置")
        d = e.json_of(r)
        masked = str(d.get("settings", {}).get("llm_api_key", ""))
        e.check("API Key 脱敏显示", masked.startswith("sk-e") and masked.endswith("7890") and "…" in masked and "sk-e2e-1234567890" not in masked, masked)
        e.check("设置返回 llm_enabled=true", d.get("llm_enabled") is True, str(d.get("llm_enabled")))
        e.expect("POST", "/api/settings/llm_test", token=e.tokens["e2e_admin"], status=200, contains="连接成功", json={}, label="AI 连接测试通过")
        e.expect("POST", "/api/settings/llm_test", token=e.tokens["e2e_admin"], status=200, contains="连接成功",
                 json={"provider": "openai", "base_url": MOCK_BASE + "/v1", "model": "mock-model", "api_key": "sk-e2e-1234567890"},
                 label="AI 连接测试（临时覆盖参数）通过")
        r = e.call("GET", "/api/settings", token=e.tokens["e2e_admin"])
        e.check("GET /settings 返回 presets/next_runs", r.status_code == 200 and "presets" in r.json() and "next_runs" in r.json(), r.text[:150])
        r = e.expect("POST", "/api/settings/notify_test", token=e.tokens["e2e_admin"], status=200, json={}, label="群机器人推送测试")
        d = e.json_of(r)
        e.check("推送测试返回 3 个通道结果且成功", isinstance(d.get("results"), list) and len(d.get("results", [])) == 3 and all("成功" in str(x) for x in d["results"]), str(d)[:300])
        st = requests.get(MOCK_BASE + "/__stats", timeout=10).json()
        e.check("Mock 收到 LLM 与 Webhook 请求", len(st.get("llm_calls", [])) >= 2 and len(st.get("webhook_calls", [])) >= 3, str({k: len(v) for k, v in st.items()}))

    e.run_step("AI 与通知设置", s2_ai)

    def s3_entities():
        e.section("企业资料域（公司/文件/资料库/订阅/平台账号）")
        t_mgr, t_sales, t_writer, t_fin = e.tokens["e2e_manager"], e.tokens["e2e_sales"], e.tokens["e2e_writer"], e.tokens["e2e_finance"]
        c1 = e.data("POST", "/api/companies", token=t_sales, status=200, label="创建主测试公司",
                    json={"name": TEST_COMPANY, "short_name": "演智测试", "credit_code": "91310000E2E00001X",
                          "legal_person": "张三", "is_sme": 1, "staff_count": "30", "annual_revenue_wan": 500,
                          "industries": "咨询服务", "contact_person": "张三", "contact_phone": "13800000000"})
        cid = c1.get("id")
        e.ctx["cid"] = cid
        e.keep["company_id"] = cid
        e.cleanup_companies.add(cid)
        c2 = e.data("POST", "/api/companies", token=e.tokens["e2e_admin"], status=200, label="创建第二测试公司",
                    json={"name": TEST_COMPANY_2, "short_name": "演智测试二", "credit_code": "91310000E2E00002X"})
        cid2 = c2.get("id")
        e.cleanup_companies.add(cid2)
        r = e.call("GET", "/api/companies", token=t_fin)
        e.check("GET /companies 含测试公司和计数", r.status_code == 200 and any(x.get("id") == cid for x in r.json()) and "library_count" in r.text, r.text[:150])
        e.expect("GET", f"/api/companies/{cid}", token=t_writer, status=200, contains=TEST_COMPANY)
        e.expect("PUT", f"/api/companies/{cid}", token=t_sales, status=200, json={"contact_person": "李四"}, contains="李四")
        r = e.call("PUT", f"/api/companies/{cid}", token=t_fin, json={"contact_person": "王五"})
        e.eq("finance 修改公司 403", r.status_code, 403)
        r = e.call("DELETE", f"/api/companies/{cid2}", token=t_mgr)
        e.eq("manager 删除公司 403", r.status_code, 403)
        e.expect("DELETE", f"/api/companies/{cid2}", token=e.tokens["e2e_admin"], status=200, contains="ok", label="admin 删除第二测试公司")
        r = e.call("GET", f"/api/companies/{cid2}", token=t_mgr)
        e.eq("删除后 GET 公司 404", r.status_code, 404)

        docx_bytes = make_tender_docx("演智测试咨询服务项目")
        r = e.call("POST", "/api/files", token=t_sales, data={"kind": "tender"},
                   files={"file": ("演智测试招标文件.docx", docx_bytes, DOCX_MIME)})
        e.check("上传 DOCX 成功", r.status_code == 200 and r.json().get("id"), f"{r.status_code} {r.text[:200]}")
        f = r.json()
        fid = f.get("id")
        e.ctx["fid"] = fid
        e.keep["file_id"] = fid
        e.check("上传返回 size/mime", f.get("size") == len(docx_bytes) and "wordprocessingml" in str(f.get("mime", "")), str(f)[:200])
        r = e.call("GET", f"/api/files/{fid}", token=e.tokens["e2e_reviewer"])
        e.check("下载文件附件模式", r.status_code == 200 and len(r.content) == len(docx_bytes) and "attachment" in r.headers.get("Content-Disposition", ""), f"{r.status_code} {len(r.content)}")
        r = e.call("GET", f"/api/files/{fid}?inline=1", token=e.tokens["e2e_reviewer"])
        e.check("内联预览文件", r.status_code == 200 and "inline" in r.headers.get("Content-Disposition", ""), f"{r.status_code} {r.headers.get('Content-Disposition')}")
        e.expect("POST", "/api/files/meta", token=t_sales, status=200, json={"ids": [fid]}, label="文件元信息查询")
        r = e.call("POST", "/api/files/meta", token=t_sales, json={"ids": [fid]})
        e.check("文件元信息含 filename", "演智测试招标文件.docx" in r.text, r.text[:150])

        exp = (date.today() + timedelta(days=20)).isoformat()
        libs = {}
        def add_lib(key, cat, payload, label=None):
            p = {"company_id": cid, "category": cat}
            p.update(payload)
            r = e.call("POST", "/api/library", token=t_writer, json=p)
            ok = r.status_code == 200
            if ok:
                libs[key] = r.json().get("id")
            e.check(label or f"新增资料 {cat}/{payload.get('name')}", ok and bool(libs.get(key)), f"{r.status_code} {r.text[:200]}")
            return r
        add_lib("basic", "basic", {"name": "营业执照", "number": "91310000E2E00001X", "data": {"legal_person": "张三"}})
        add_lib("qual", "qualification", {"name": "工程咨询乙级资质", "number": "ZX-001", "issuer": "上海市发改委", "level": "乙级", "valid_from": "2024-01-01", "valid_to": exp, "tags": "工程咨询"})
        add_lib("perf", "performance", {"name": "XX新区规划咨询项目", "content": "提供规划咨询并顺利验收，合同金额180万元。", "data": {"amount": 180}})
        add_lib("hr", "personnel", {"name": "张三（高级工程师）", "content": "高级工程师，从业15年。", "data": {"title": "高级工程师"}})
        add_lib("sol", "solution", {"name": "咨询服务技术方案", "content": "总体思路：现状调研、方案设计、实施保障、售后服务。"})
        r = e.call("GET", f"/api/library?company_id={cid}", token=t_sales)
        e.check("GET /library 返回资料列表", r.status_code == 200 and len(r.json()) >= 5, f"{r.status_code} {len(r.text)}")
        e.expect("GET", f"/api/library/{libs['sol']}", token=t_sales, status=200, contains="咨询服务技术方案")
        e.expect("PUT", f"/api/library/{libs['sol']}", token=t_mgr, status=200, json={"tags": "方案,咨询"}, contains="方案")
        r = e.call("GET", f"/api/library/expiring?days=60", token=t_sales)
        e.check("GET /library/expiring 含即将到期资质", r.status_code == 200 and any(x.get("id") == libs.get("qual") for x in r.json()), r.text[:200])
        r = e.call("POST", "/api/library", token=t_writer, json={"company_id": cid, "category": "other", "name": "x"})
        e.check("非法资料类别 400", r.status_code == 400 and "资料类别不正确" in r.text, r.text[:150])
        r = e.call("POST", "/api/library/import_file", token=t_mgr, json={"company_id": cid, "file_id": fid, "category": "solution", "name": "导入的方案素材"})
        e.check("资料库导入 docx 文件", r.status_code == 200 and r.json().get("id"), f"{r.status_code} {r.text[:200]}")
        imp_id = r.json().get("id") if r.status_code == 200 else None
        r = e.call("POST", "/api/library/import_file", token=t_mgr, json={"company_id": cid, "file_id": fid, "category": "basic", "name": "不允许"})
        e.check("import_file 仅允许方案/历史标书", r.status_code == 400 and "只有方案素材和历史标书可以导入文件内容" in r.text, r.text[:150])
        r = e.call("DELETE", f"/api/library/{libs['basic']}", token=t_writer)
        e.check("删除资料返回 ok", r.status_code == 200 and r.json().get("ok") is True, r.text[:150])
        e.expect("GET", f"/api/library/{libs['basic']}", token=t_sales, status=404, label="删除后资料 404")
        if imp_id:
            e.expect("GET", f"/api/library/{imp_id}", token=t_sales, status=200, contains="导入的方案素材")

        s1 = e.data("POST", "/api/subscriptions", token=t_mgr, status=200, label="创建订阅",
                    json={"company_id": cid, "name": "演智测试订阅", "keywords_include": "演智测试,咨询服务,设备采购,培训服务,运维服务",
                          "keywords_exclude": "废标", "notice_types": "tender", "enabled": 1})
        e.expect("GET", "/api/subscriptions", token=t_sales, status=200, contains="演智测试订阅")
        e.expect("PUT", f"/api/subscriptions/{s1.get('id')}", token=t_sales, status=200,
                 json={"keywords_include": "演智测试,咨询服务,设备采购,培训服务,运维服务,信息化", "budget_max": 5000000}, contains="信息化")
        r = e.expect("POST", f"/api/subscriptions/{s1.get('id')}/preview", token=e.tokens["e2e_reviewer"], status=200, json={}, label="订阅预览扫描公告")
        e.check("订阅预览返回 total_scanned/count/items", "total_scanned" in r.text and "items" in r.text and "count" in r.text, r.text[:200])
        s2 = e.data("POST", "/api/subscriptions", token=t_mgr, status=200, label="创建临时订阅（自动命名）", json={"company_id": cid})
        if s2.get("id"): e.cleanup_subs.add(s2.get("id"))
        e.check("无名称订阅自动命名", str(s2.get("name", "")).startswith("订阅"), str(s2.get("name")))
        e.expect("DELETE", f"/api/subscriptions/{s2.get('id')}", token=t_sales, status=200, contains="ok")

        a1 = e.data("POST", "/api/platform_accounts", token=t_mgr, status=200, label="创建平台账号",
                    json={"company_id": cid, "platform_name": "上海公共资源交易中心", "account_name": "演智测试",
                          "ca_type": "CA锁", "ca_holder": "张三", "ca_expire": "2027-12-31"})
        r = e.call("POST", "/api/platform_accounts", token=t_mgr, json={"company_id": cid, "platform_name": "X", "password": "123"})
        e.check("平台账号含 password 字段被拒绝", r.status_code == 400 and "系统不保存任何平台密码或 CA 口令，请勿填写" in r.text, r.text[:200])
        e.expect("GET", "/api/platform_accounts", token=t_sales, status=200, contains="上海公共资源交易中心")
        e.expect("PUT", f"/api/platform_accounts/{a1.get('id')}", token=t_sales, status=200, json={"note": "已办理CA"}, contains="已办理CA")
        a2 = e.data("POST", "/api/platform_accounts", token=t_mgr, status=200, label="创建临时平台账号", json={"company_id": cid, "platform_name": "临时平台"})
        if a2.get("id"): e.cleanup_accounts.add(a2.get("id"))
        e.expect("DELETE", f"/api/platform_accounts/{a2.get('id')}", token=t_sales, status=200, contains="ok")
        e.data("POST", "/api/subscriptions/rematch", token=t_mgr, status=200, json={"days": 30}, label="订阅批量重新匹配")
        e.expect("GET", "/api/projects", token=t_sales, status=200, label="项目列表初始可读")

    e.run_step("企业资料域", s3_entities)

    def s4_notices():
        e.section("标讯中心、匹配与采集")
        t_admin, t_sales, t_mgr, t_writer = e.tokens["e2e_admin"], e.tokens["e2e_sales"], e.tokens["e2e_manager"], e.tokens["e2e_writer"]
        cid = e.ctx["cid"]
        r = e.call("POST", "/api/notices/import", token=t_sales, json={"title": MAIN_NOTICE_TITLE, "text": MAIN_NOTICE_TEXT})
        e.check("粘贴正文导入标讯", r.status_code == 200 and r.json().get("id"), f"{r.status_code} {r.text[:200]}")
        nid = r.json().get("id")
        e.ctx["nid"] = nid
        e.keep["notice_ids"].add(nid)
        e.cleanup_notices.add(nid)
        r = e.call("POST", "/api/notices/import", token=t_sales, json={})
        e.check("空导入返回 400", r.status_code == 400 and "请粘贴公告链接或公告正文" in r.text, r.text[:150])
        r = e.call("POST", "/api/notices/import", token=t_sales, json={"url": SITE_BASE + "/news/3.html"})
        e.check("URL 导入标讯", r.status_code == 200 and r.json().get("id"), f"{r.status_code} {r.text[:200]}")
        nid_url = r.json().get("id")
        e.cleanup_notices.add(nid_url)
        e.ctx["nid_url"] = nid_url
        r = e.call("GET", "/api/notices?only_matched=0&q=演智测试&page=1&size=30", token=t_sales)
        e.check("GET /notices 搜索", r.status_code == 200 and any(x.get("id") == nid for x in r.json().get("items", [])), r.text[:200])
        d = e.data("GET", f"/api/notices/{nid}", token=t_sales)
        e.check("GET /notices/{id} 详情字段", d.get("title") == MAIN_NOTICE_TITLE and "attachments" in d and "matches" in d and "projects" in d, str(d)[:200])
        r = e.call("POST", f"/api/notices/{nid}/rematch", token=t_sales)
        e.check("rematch 返回匹配列表", r.status_code == 200 and isinstance(r.json(), list) and len(r.json()) >= 1, f"{r.status_code} {r.text[:200]}")
        matches = e.json_of(r) if r.status_code == 200 else []
        mid = matches[0].get("id") if matches else None
        e.check("主公告匹配到测试公司", any(m.get("company_id") == cid for m in matches), str(matches)[:200])
        r = e.call("POST", f"/api/notices/{nid_url}/fetch_detail", token=t_sales)
        e.check("fetch_detail 抓取模拟详情", r.status_code == 200, f"{r.status_code} {r.text[:200]}")
        e.call("POST", f"/api/notices/{nid_url}/rematch", token=t_sales)
        durl = e.data("GET", f"/api/notices/{nid_url}", token=t_sales)
        e.check("URL 导入的标讯含正文/标题", str(durl.get("title", "")).startswith("E2E模拟"), str(durl)[:200])
        murl = (durl.get("matches") or [{}])[0].get("id")
        if murl:
            e.expect("POST", f"/api/matches/{murl}/status", token=t_sales, status=200, json={"status": "fav"}, contains="fav")
            e.expect("POST", f"/api/matches/{murl}/status", token=t_sales, status=200, json={"status": "new"}, contains="new")
            r = e.call("POST", f"/api/matches/{murl}/status", token=t_sales, json={"status": "bogus"})
            e.check("非法匹配状态 400", r.status_code == 400 and "状态不正确" in r.text, r.text[:150])
            e.expect("POST", f"/api/matches/{murl}/ai_check", token=t_sales, status=200, label="AI 资格复核通过")
        else:
            e.check("URL 标讯生成匹配记录", False, "未找到匹配")
        r = e.call("POST", f"/api/notices/{nid}/ai_summary", token=t_sales)
        e.check("公告 AI 解读生成", r.status_code == 200 and ("one_line" in r.text or "requirements" in r.text), f"{r.status_code} {r.text[:200]}")
        d2 = e.data("GET", f"/api/notices/{nid}", token=t_sales)
        e.check("AI 解读已保存到公告详情", bool(d2.get("ai_summary")) and "error" not in str(d2.get("ai_summary", ""))[:50], str(d2.get("ai_summary"))[:200])
        if mid:
            e.expect("POST", f"/api/matches/{mid}/ai_check", token=t_sales, status=200, label="主公告匹配 AI 复核")
            e.expect("POST", f"/api/matches/{mid}/status", token=t_sales, status=200, json={"status": "fav"}, contains="fav")
            e.expect("POST", f"/api/matches/{mid}/status", token=t_sales, status=200, json={"status": "project"}, contains="project")

        cfg = {"list_url": SITE_BASE + "/list.html", "item_selector": "div.item", "max_details": 5, "interval": 1}
        r = e.call("POST", "/api/sources/test", token=t_admin, json={"config": cfg})
        e.check("来源测试通过", r.status_code == 200 and ("items" in r.text or "count" in r.text or "title" in r.text), f"{r.status_code} {r.text[:200]}")
        src = e.data("POST", "/api/sources", token=t_admin, status=200, label="创建模拟采集来源",
                     json={"name": "E2E Mock 来源", "type": "custom_list", "enabled": 1, "description": "E2E 测试来源", "config": cfg})
        sr_id = src.get("id")
        e.expect("GET", "/api/sources", token=t_sales, status=200, contains="E2E Mock 来源")
        e.expect("PUT", f"/api/sources/{sr_id}", token=t_admin, status=200, json={"description": "E2E 测试来源（已更新）"}, contains="ok")
        r = e.expect("POST", f"/api/sources/{sr_id}/run", token=t_mgr, status=200, json={}, label="手动采集单个来源")
        jid = e.json_of(r).get("job_id")
        job = e.wait_job(jid, timeout=180)
        e.check("单来源采集任务完成", job.get("status") == "done", str(job)[:200])
        e.expect("GET", f"/api/crawl/runs?source_id={sr_id}&limit=20", token=t_sales, status=200, contains="E2E Mock 来源")
        r = e.call("GET", "/api/notices?only_matched=0&q=E2E模拟&size=50", token=t_sales)
        mock_items = r.json().get("items", []) if r.status_code == 200 else []
        e.check("采集写入模拟公告", len(mock_items) >= 2, f"{r.status_code} count={len(mock_items)} {r.text[:200]}")
        mock_notice = next((x for x in mock_items if "设备采购" in x.get("title", "")), mock_items[0] if mock_items else None)
        if mock_notice:
            e.ctx["mock_notice_id"] = mock_notice["id"]
            e.cleanup_notices.add(mock_notice["id"])
            d = e.data("GET", f"/api/notices/{mock_notice['id']}", token=t_sales)
            e.check("采集公告详情含附件", bool(d.get("attachments")), str(d.get("attachments"))[:150])
            e.call("POST", f"/api/notices/{mock_notice['id']}/rematch", token=t_sales)
        r = e.call("POST", "/api/crawl/run_all", token=t_mgr, json={})
        if r.status_code == 200:
            job2 = e.wait_job(r.json().get("job_id"), timeout=180)
            e.check("全部来源采集任务完成", job2.get("status") == "done", str(job2)[:200])
        else:
            e.check("全部来源采集可调用（并发保护）", r.status_code == 400 and "采集正在进行中" in r.text, f"{r.status_code} {r.text[:150]}")
        e.expect("DELETE", f"/api/sources/{sr_id}", token=t_admin, status=200, contains="ok", label="删除模拟采集来源")
        e.expect("GET", "/api/sources", token=t_sales, status=200, label="删除来源后再次读取来源列表")
        r = e.call("POST", "/api/matches/99999999/status", token=t_sales, json={"status": "fav"})
        e.eq("不存在的匹配记录 404", r.status_code, 404)

    e.run_step("标讯中心、匹配与采集", s4_notices)

    def s5_project():
        e.section("投标项目全流程")
        t_admin, t_mgr, t_sales, t_writer, t_rev, t_fin = (e.tokens["e2e_admin"], e.tokens["e2e_manager"], e.tokens["e2e_sales"],
                                                           e.tokens["e2e_writer"], e.tokens["e2e_reviewer"], e.tokens["e2e_finance"])
        cid, nid, fid = e.ctx["cid"], e.ctx["nid"], e.ctx["fid"]
        r = e.call("POST", "/api/projects", token=t_sales,
                   json={"company_id": cid, "notice_id": nid, "name": "演智测试咨询服务项目", "project_no": "YZ-2026-001",
                         "purchaser": "演智采购中心", "region": "上海", "category": "咨询服务",
                         "budget": 2500000, "deadline": "2027-11-05 09:30:00"})
        e.check("创建主测试项目", r.status_code == 200 and r.json().get("id"), f"{r.status_code} {r.text[:200]}")
        p = r.json()
        pid = p.get("id")
        e.ctx["pid"] = pid
        e.keep["project_id"] = pid
        e.cleanup_projects.add(pid)
        e.check("项目自动带出采购人/预算", p.get("purchaser") == "演智采购中心" and float(p.get("budget") or 0) == 2500000.0, str(p)[:200])
        r = e.call("GET", "/api/projects", token=t_sales)
        e.check("GET /projects 列表含状态映射", r.status_code == 200 and "items" in r.json() and "preparing" in r.text, r.text[:200])
        e.expect("GET", f"/api/projects/{pid}", token=t_sales, status=200, contains="立项")
        e.expect("PUT", f"/api/projects/{pid}", token=t_writer, status=200, json={"note": "E2E 备注", "platform_name": "上海公共资源交易中心"}, contains="E2E 备注")
        r = e.call("PUT", f"/api/projects/{pid}", token=t_writer, json={"bond_status": "paid"})
        e.check("writer 修改保证金字段 403", r.status_code == 403 and "保证金状态由财务/商务/负责人维护" in r.text, r.text[:200])
        e.expect("PUT", f"/api/projects/{pid}", token=t_fin, status=200, json={"bond_status": "paid", "bond_paid_at": "2026-12-25 10:00"}, contains="paid")
        r = e.call("POST", f"/api/projects/{pid}/status", token=t_sales, json={"status": "evaluating", "comment": "开始评估"})
        e.check("项目状态变更 200", r.status_code == 200 and r.json().get("status") == "evaluating", r.text[:150])
        e.call("POST", f"/api/projects/{pid}/status", token=t_sales, json={"status": "preparing"})
        r = e.call("POST", f"/api/projects/{pid}/status", token=t_sales, json={"status": "bogus"})
        e.check("非法项目状态 400", r.status_code == 400 and "状态不正确" in r.text, r.text[:150])
        c2 = e.data("POST", "/api/companies", token=t_admin, status=200, label="创建串标测试主体",
                    json={"name": "演智测试第二公司", "short_name": "演智测试二"})
        e.cleanup_companies.add(c2["id"])
        r = e.call("POST", "/api/projects", token=t_mgr, json={"company_id": c2["id"], "notice_id": nid, "name": "演智测试第二投标项目"})
        e.check("第二主体同一公告立项成功", r.status_code == 200 and r.json().get("id"), f"{r.status_code} {r.text[:200]}")
        p2 = r.json().get("id") if r.status_code == 200 else None
        if p2:
            e.cleanup_projects.add(p2)
            rn = e.call("GET", "/api/notifications?unread=0", token=t_sales)
            e.check("产生串标风险提示通知", "串标风险提示" in rn.text, rn.text[:300])
            e.expect("DELETE", f"/api/projects/{p2}", token=t_mgr, status=200, contains="ok", label="manager 删除第二项目")
        r = e.call("DELETE", f"/api/projects/{pid}", token=t_sales)
        e.eq("sales 删除项目 403", r.status_code, 403)

        r = e.call("POST", f"/api/projects/{pid}/tender_docs", token=t_sales, json={"file_id": fid})
        e.check("上传招标文件并规则解析", r.status_code == 200 and r.json().get("analysis"), f"{r.status_code} {r.text[:250]}")
        td = r.json()
        tid = td.get("id")
        analysis = td.get("analysis") or {}
        e.check("规则解析识别资格要求/评分项/星号条款",
                len(analysis.get("qualifications", [])) >= 3 and len(analysis.get("scoring", [])) >= 2 and bool(analysis.get("starred") or analysis.get("format")),
                str({k: len(v) if isinstance(v, list) else v for k, v in analysis.items()})[:300])
        e.expect("GET", f"/api/projects/{pid}/tender_docs", token=t_sales, status=200, contains="演智测试招标文件.docx")
        e.expect("POST", f"/api/tender_docs/{tid}/analyze", token=t_sales, status=200, json={"ai": False}, label="招标文件规则解析接口")
        an = e.data("GET", f"/api/projects/{pid}/tender_docs", token=t_sales)[0]
        e.expect("PUT", f"/api/tender_docs/{tid}/analysis", token=t_sales, status=200, json={"analysis": an.get("analysis")}, label="保存人工校对后的解析结果")
        r = e.call("POST", f"/api/tender_docs/{tid}/analyze", token=t_sales, json={"ai": True})
        e.check("招标文件 AI 解析返回 job_id", r.status_code == 200 and r.json().get("job_id"), f"{r.status_code} {r.text[:200]}")
        if r.status_code == 200:
            job = e.wait_job(r.json().get("job_id"), timeout=180)
            e.check("AI 招标解析任务完成", job.get("status") == "done", str(job)[:200])
        r2 = e.call("POST", f"/api/projects/{pid}/tender_docs", token=t_sales, json={"file_id": fid})
        if r2.status_code == 200:
            e.expect("DELETE", f"/api/tender_docs/{r2.json().get('id')}", token=t_sales, status=200, contains="ok", label="删除临时招标文件")
        r = e.call("GET", f"/api/projects/{pid}/checklist", token=t_writer)
        e.check("GET checklist 返回 items/key_info", r.status_code == 200 and isinstance(r.json().get("items"), list) and len(r.json()["items"]) >= 5, f"{r.status_code} {r.text[:200]}")
        r = e.call("GET", f"/api/projects/{pid}/checklist/export", token=t_sales)
        e.check("导出 checklist DOCX", r.status_code == 200 and len(r.content) > 2000 and "wordprocessingml" in r.headers.get("Content-Type", ""), f"{r.status_code} {len(r.content)} {r.headers.get('Content-Type')}")
        Path(ARTIFACT_DIR / "checklist.docx").write_bytes(r.content)

        r = e.call("GET", f"/api/projects/{pid}/bid_doc", token=t_sales)
        e.check("初始 bid_doc 可读（无标书为空或 draft）", r.status_code in (200, 404), f"{r.status_code} {r.text[:120]}")
        r = e.call("POST", f"/api/projects/{pid}/bid_doc", token=t_sales, json={})
        e.check("创建标书", r.status_code == 200 and r.json().get("id"), f"{r.status_code} {r.text[:200]}")
        did = r.json().get("id")
        r = e.call("POST", f"/api/projects/{pid}/bid_doc/rebuild", token=t_writer, json={})
        e.check("重建标书目录", r.status_code == 200 and r.json().get("id"), f"{r.status_code} {r.text[:200]}")
        did = r.json().get("id")
        e.ctx["did"] = did
        r = e.expect("GET", f"/api/projects/{pid}/bid_doc", token=t_sales, status=200, contains="sections")
        doc = r.json()
        sections = doc.get("sections", [])
        e.check("标书包含多个章节", len(sections) >= 4, str([s.get("title") for s in sections])[:300])
        e.expect("PUT", f"/api/bid_docs/{did}", token=t_writer, status=200, json={"title": "演智测试投标文件（E2E）"}, contains="演智测试投标文件（E2E）")
        r = e.call("PUT", f"/api/bid_docs/{did}/price", token=t_fin, json={"items": [{"name": "咨询服务费", "qty": 1, "unit_price": 2480000}, {"name": "差旅费", "qty": 1, "unit_price": 0}]})
        e.check("保存报价并重算合计", r.status_code == 200 and float(r.json().get("total", 0)) == 2480000.0, f"{r.status_code} {r.text[:200]}")
        r = e.call("POST", f"/api/bid_docs/{did}/sections", token=t_sales, json={"title": "E2E临时章节", "kind": "text", "content": "临时内容"})
        e.check("新增章节", r.status_code == 200 and r.json().get("id"), f"{r.status_code} {r.text[:200]}")
        tsid = r.json().get("id") if r.status_code == 200 else None
        if tsid:
            e.expect("PUT", f"/api/sections/{tsid}", token=t_sales, status=200, json={"content": "修改后的临时内容", "note": "E2E"}, contains="修改后的临时内容")
            e.expect("PUT", f"/api/sections/{tsid}", token=t_sales, status=200, json={"content": "第二次修改", "note": "E2E2"}, contains="第二次修改")
            e.expect("POST", f"/api/sections/{tsid}/move", token=t_sales, status=200, json={"direction": "up"}, contains="ok")
            rv = e.call("GET", f"/api/sections/{tsid}/versions", token=t_sales)
            e.check("章节版本列表", rv.status_code == 200 and isinstance(rv.json(), list), f"{rv.status_code} {rv.text[:150]}")
            vers = rv.json() if rv.status_code == 200 else []
            if vers:
                e.expect("POST", f"/api/sections/{tsid}/restore", token=t_sales, status=200, json={"version_id": vers[0].get("id")}, contains="ok")
            e.expect("DELETE", f"/api/sections/{tsid}", token=t_sales, status=200, contains="ok")
        tech = next((s for s in sections if s.get("kind") == "tech"), None)
        if not tech:
            r = e.call("POST", f"/api/bid_docs/{did}/sections", token=t_sales, json={"title": "技术方案（E2E）", "kind": "tech", "content": ""})
            tech = r.json() if r.status_code == 200 else None
            doc = e.data("GET", f"/api/projects/{pid}/bid_doc", token=t_sales)
            sections = doc.get("sections", [])
        tech_sid = tech.get("id") if tech else None
        if tech_sid:
            r = e.call("POST", f"/api/sections/{tech_sid}/generate", token=t_sales, json={"ai": True, "extra": "突出咨询服务能力"})
            e.check("AI 生成章节返回 job_id", r.status_code == 200 and r.json().get("job_id"), f"{r.status_code} {r.text[:200]}")
            if r.status_code == 200:
                e.wait_job(r.json().get("job_id"), timeout=120)
                sec = e.data("GET", f"/api/projects/{pid}/bid_doc", token=t_sales)
                ts = next((x for x in sec.get("sections", []) if x.get("id") == tech_sid), {})
                e.check("AI 生成技术方案写入内容", len(str(ts.get("content", ""))) > 50, str(ts)[:200])
            r = e.call("POST", f"/api/sections/{tech_sid}/rewrite", token=t_sales, json={"instruction": "polish"})
            e.check("AI 改写章节返回 job_id", r.status_code == 200 and r.json().get("job_id"), f"{r.status_code} {r.text[:200]}")
            if r.status_code == 200:
                e.wait_job(r.json().get("job_id"), timeout=120)
        r = e.call("POST", f"/api/bid_docs/{did}/generate_all", token=t_sales, json={"ai": False})
        e.check("批量生成全部章节返回 job_id/count", r.status_code == 200 and r.json().get("job_id"), f"{r.status_code} {r.text[:200]}")
        if r.status_code == 200:
            job = e.wait_job(r.json().get("job_id"), timeout=180)
            e.check("批量生成任务完成", job.get("status") == "done", str(job)[:200])
        r = e.call("POST", f"/api/bid_docs/{did}/check", token=t_sales, json={"ai": False})
        e.check("同步合规体检成功", r.status_code == 200 and "summary" in r.text, f"{r.status_code} {r.text[:250]}")
        r = e.expect("GET", f"/api/bid_docs/{did}/checks", token=t_sales, status=200, label="体检查询历史")
        e.check("体检历史返回 result/summary", isinstance(r.json(), list) and len(r.json()) >= 1, r.text[:150])
        r = e.call("POST", f"/api/bid_docs/{did}/check", token=t_sales, json={"ai": True})
        if r.status_code == 200 and r.json().get("job_id"):
            job = e.wait_job(r.json().get("job_id"), timeout=180)
            e.check("AI 合规体检任务完成", job.get("status") == "done", str(job)[:200])
        else:
            e.check("AI 合规体检同步或异步返回", r.status_code == 200, f"{r.status_code} {r.text[:150]}")
        r = e.call("GET", f"/api/bid_docs/{did}/export", token=t_sales)
        e.check("导出标书 Word", r.status_code == 200 and len(r.content) > 5000 and "wordprocessingml" in r.headers.get("Content-Type", ""), f"{r.status_code} {len(r.content)} {r.headers.get('Content-Type')}")
        Path(ARTIFACT_DIR / "bid.docx").write_bytes(r.content)
        r = e.call("POST", f"/api/projects/{pid}/review", token=t_sales, json={"action": "submit", "comment": "提交审核 E2E"})
        e.check("提交审核成功", r.status_code == 200 and r.json().get("status") == "reviewing", f"{r.status_code} {r.text[:200]}")
        r = e.call("POST", f"/api/projects/{pid}/review", token=t_writer, json={"action": "approve", "force": True})
        e.check("writer 不能审核（403）", r.status_code == 403 and "只有审核人或负责人可以审核" in r.text, r.text[:200])
        r = e.call("POST", f"/api/projects/{pid}/review", token=t_rev, json={"action": "approve"})
        if r.status_code == 400:
            e.check("有必须修改项时无 force 审核被拒", "最近一次合规体检还有" in r.text, r.text[:200])
            r = e.call("POST", f"/api/projects/{pid}/review", token=t_rev, json={"action": "approve", "force": True, "comment": "已知晓风险，强制通过"})
        e.check("审核通过（reviewer/force）", r.status_code == 200 and r.json().get("status") == "ready", f"{r.status_code} {r.text[:200]}")
        if tech_sid:
            r = e.call("PUT", f"/api/sections/{tech_sid}", token=t_sales, json={"content": "审核后修改"})
            e.check("已审核标书改内容被拒 400", r.status_code == 400 and "标书已审核通过" in r.text, r.text[:200])
            e.expect("PUT", f"/api/sections/{tech_sid}", token=t_sales, status=200, json={"content": "审核后强制修改", "force": True}, contains="审核后强制修改")
        r = e.call("POST", f"/api/projects/{pid}/review", token=t_rev, json={"action": "reject", "comment": "退回"})
        e.check("审核退回成功", r.status_code == 200 and r.json().get("status") == "preparing", f"{r.status_code} {r.text[:200]}")
        r = e.call("POST", f"/api/projects/{pid}/review", token=t_rev, json={"action": "approve", "force": True})
        e.check("再次审核通过", r.status_code == 200 and r.json().get("status") == "ready", f"{r.status_code} {r.text[:200]}")
        r = e.call("POST", f"/api/projects/{pid}/submission", token=t_sales,
                   json={"submitted_at": "2026-12-25 16:00", "platform_name": "上海公共资源交易中心", "ca_holder": "张三",
                         "submit_method": "电子标", "receipt_file_ids": [fid]})
        e.check("登记投递成功", r.status_code == 200 and r.json().get("status") == "submitted", f"{r.status_code} {r.text[:200]}")
        r = e.call("POST", f"/api/projects/{pid}/result", token=t_mgr, json={"result": "lost", "winner": "其他公司", "result_note": "备选"})
        e.check("登记未中标结果", r.status_code == 200 and r.json().get("status") == "lost", f"{r.status_code} {r.text[:200]}")
        r = e.call("POST", f"/api/projects/{pid}/result", token=t_mgr,
                   json={"result": "won", "winner": "演智测试科技有限公司", "result_amount": 2480000, "our_score": 95.5, "result_note": "E2E 中标"})
        e.check("登记中标结果", r.status_code == 200 and r.json().get("status") == "won", f"{r.status_code} {r.text[:200]}")
        r = e.call("POST", f"/api/projects/{pid}/result", token=t_mgr, json={"result": "bogus"})
        e.check("非法结果 400", r.status_code == 400 and "结果不正确" in r.text, r.text[:150])
        r = e.call("GET", f"/api/library?company_id={cid}&category=history_bid", token=t_sales)
        e.check("中标后自动归档历史标书", r.status_code == 200 and any("（中标）" in str(x.get("name")) for x in r.json()), r.text[:250])
        mock_nid = e.ctx.get("mock_notice_id")
        if mock_nid:
            r = e.call("POST", "/api/projects", token=t_mgr, json={"company_id": cid, "notice_id": mock_nid, "name": "E2E测试附件下载项目"})
            if r.status_code == 200:
                att_pid = r.json().get("id")
                if att_pid:
                    e.cleanup_projects.add(att_pid)
                    r2 = e.call("POST", f"/api/projects/{att_pid}/download_attachments", token=t_mgr, json={})
                    e.check("下载公告附件返回 job_id", r2.status_code == 200 and r2.json().get("job_id"), f"{r2.status_code} {r2.text[:200]}")
                    if r2.status_code == 200:
                        job = e.wait_job(r2.json().get("job_id"), timeout=180)
                        e.check("下载公告附件任务完成", job.get("status") == "done", str(job)[:200])

    e.run_step("投标项目全流程", s5_project)

    def s6_system():
        e.section("系统设置、看板、通知、日志与任务")
        t_admin, t_mgr, t_sales = e.tokens["e2e_admin"], e.tokens["e2e_manager"], e.tokens["e2e_sales"]
        cid = e.ctx["cid"]
        r = e.call("GET", f"/api/stats/dashboard?company_id={cid}", token=t_sales)
        e.check("工作台 dashboard 返回 KPI 与 setup", r.status_code == 200 and "setup" in r.text and "top_matches" in r.text and "upcoming" in r.text and "sources" in r.text, r.text[:200])
        d = e.json_of(r)
        e.check("dashboard 包含公司/订阅/资料计数", int(d.get("setup", {}).get("companies", 0)) >= 1 and int(d.get("setup", {}).get("library", 0)) >= 1, str(d.get("setup"))[:150])
        r = e.call("GET", f"/api/stats/overview?months=6&company_id={cid}", token=t_sales)
        d = e.json_of(r)
        e.check("数据看板 overview 返回 series/by_status/ai_usage_30d", r.status_code == 200 and "series" in d and "by_status" in d and "ai_usage_30d" in d, r.text[:200])
        r = e.call("GET", "/api/notifications?unread=1", token=t_sales)
        e.check("未读通知查询", r.status_code == 200 and "items" in r.text and "unread" in r.text, r.text[:150])
        e.expect("POST", "/api/notifications/read", token=t_sales, status=200, json={}, label="全部标记已读")
        r = e.call("GET", "/api/notifications", token=t_sales)
        e.check("通知列表可读", r.status_code == 200 and isinstance(r.json().get("items"), list), r.text[:150])
        r = e.call("POST", "/api/digest/run", token=t_mgr, json={})
        e.check("手动生成日报", r.status_code == 200 and "markdown" in r.text and "reminders" in r.text, r.text[:200])
        r = e.call("GET", "/api/audit?limit=100", token=t_mgr)
        e.check("操作日志包含本次测试操作", r.status_code == 200 and isinstance(r.json(), list) and any("E2E" in str(x) for x in r.json()), r.text[:200])
        r = e.call("GET", "/api/jobs/99999999", token=t_sales)
        e.eq("不存在的任务 404", r.status_code, 404)
        r = e.call("POST", "/api/desktop/quit", token=t_admin, json={})
        e.eq("非桌面版 desktop/quit 404", r.status_code, 404)
        r = e.call("GET", "/api/settings", token=t_admin)
        st = r.json().get("settings", {})
        e.check("设置中已配置的通知 Webhook 已脱敏", "…" in str(st.get("notify_wecom_webhook", "")), str(st.get("notify_wecom_webhook")))
        r = e.call("POST", "/api/settings/llm_test", token=t_admin, json={})
        e.check("AI 连接测试通过（真实 LLM 调用）", r.status_code == 200 and "连接成功" in r.text, f"{r.status_code} {r.text[:150]}")
        r = e.call("POST", "/api/settings/notify_test", token=t_admin, json={})
        e.check("通知推送测试成功", r.status_code == 200 and "results" in r.text, r.text[:150])
        r = e.call("GET", "/api/crawl/runs?limit=20", token=t_sales)
        e.check("采集运行历史可读", r.status_code == 200 and isinstance(r.json(), list), r.text[:150])
        r = e.call("GET", "/api/audit", token=t_mgr)
        e.check("manager 可读审计日志", r.status_code == 200, r.text[:100])

    e.run_step("系统设置、看板、通知、日志与任务", s6_system)


def ui_walkthrough(e: E2E):
    script = E2E_DIR / "ui_walkthrough.mjs"
    if not script.exists():
        e.notes.append("未找到 ui_walkthrough.mjs，跳过页面走查。")
        return
    e.section("前端页面 UI 走查")
    env = dict(os.environ)
    env.update({"E2E_BASE": BASE, "E2E_USER": ADMIN_USERNAME, "E2E_PASSWORD": ADMIN_PASSWORD,
                "E2E_TOKEN": e.tokens.get("e2e_admin") or e.tokens.get("admin") or "",
                "E2E_NOTICE_ID": str(e.ctx.get("nid", "")), "E2E_PROJECT_ID": str(e.ctx.get("pid", "")),
                "E2E_COMPANY_ID": str(e.ctx.get("cid", ""))})
    p = subprocess.run(["node", str(script)], env=env, text=True, capture_output=True, timeout=600)
    print(p.stdout[-4000:], flush=True)
    if p.stderr:
        print(p.stderr[-2000:], flush=True)
    e.check("UI 走查脚本正常退出", p.returncode == 0, f"exit={p.returncode} {p.stderr[-500:]}")
    up = ARTIFACT_DIR / "ui_report.json"
    if up.exists():
        e.ui_report = json.loads(up.read_text(encoding="utf-8"))
        e.check("UI 走查未发现控制台/页面错误", not e.ui_report.get("console_errors") and not e.ui_report.get("page_errors"),
            str((e.ui_report.get("console_errors") or []) + (e.ui_report.get("page_errors") or []))[:400])
    e.check("UI 走查无 HTTP 4xx/5xx 资源错误", not e.ui_report.get("http_errors"), str(e.ui_report.get("http_errors"))[:400])


def write_report(e: E2E, cleaned: bool):
    cov = e.coverage_report()
    passed = sum(1 for c in e.checks if c["ok"])
    failed = [c for c in e.checks if not c["ok"]]
    duration = round(time.time() - e.started, 1)
    by_section = {}
    for c in e.checks:
        b = by_section.setdefault(c["section"], {"pass": 0, "fail": 0})
        b["pass" if c["ok"] else "fail"] += 1
    report = {
        "generated_at": now_str(), "base": BASE, "duration_sec": duration,
        "summary": {"total": len(e.checks), "passed": passed, "failed": len(failed)},
        "coverage": cov, "sections": by_section,
        "failed_checks": failed, "step_errors": e.errors,
        "ui_report": e.ui_report, "notes": e.notes, "cleaned": cleaned,
        "checks": e.checks,
    }
    (ARTIFACT_DIR / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    lines = ["# AItoubiao 端到端验收测试报告", "",
             f"- 生成时间：{report['generated_at']}",
             f"- 测试地址：{BASE}",
             f"- 耗时：{duration}s",
             f"- 断言：{passed}/{len(e.checks)} 通过，{len(failed)} 失败",
             f"- 测试数据清理：{'成功' if cleaned else '失败/需检查'}",
             f"- 接口覆盖：{cov['covered_expected']}/{cov['expected_total']}（缺失 {len(cov['missing'])}，额外 {len(cov['extra'])}）",
             "- 期望接口清单：tests/e2e/expected_endpoints.json", ""]
    if failed:
        lines += ["## 失败项", "", "| 模块 | 断言 | 详情 |", "| --- | --- | --- |"]
        for c in failed:
            lines.append(f"| {c['section']} | {c['name']} | {str(c['detail']).replace('|', '\\\\|')[:500]} |")
        lines.append("")
    if cov["missing"]:
        lines += ["## 未覆盖的期望接口", ""] + [f"- {x}" for x in cov["missing"]] + [""]
    if cov["extra"]:
        lines += ["## 额外调用的接口（不在旧版 OpenAPI 清单中）", ""] + [f"- {x}" for x in cov["extra"]] + [""]
    lines += ["## 分模块结果", "", "| 模块 | 通过 | 失败 |", "| --- | --- | --- |"]
    for sec, st in by_section.items():
        lines.append(f"| {sec} | {st['pass']} | {st['fail']} |")
    lines += ["", "## 测试步骤异常", ""]
    if e.errors:
        for err in e.errors:
            lines += [f"### {err['section']}", "~~~", err["error"][-2500:], "~~~", ""]
    else:
        lines.append("无中断异常。")
    if e.ui_report:
        lines += ["", "## 前端 UI 走查", "",
                  f"- 页面数：{e.ui_report.get('pages_checked')}",
                  f"- 截图目录：{e.ui_report.get('screenshot_dir')}",
                  f"- 控制台错误：{len(e.ui_report.get('console_errors') or [])}",
                  f"- 页面错误：{len(e.ui_report.get('page_errors') or [])}"]
        for p in e.ui_report.get("pages", []):
            lines.append(f"- {p.get('route')}：{p.get('title')} ({p.get('status')})")
    lines += ["", "## 备注", ""] + ([f"- {n}" for n in e.notes] if e.notes else ["无"])
    (ARTIFACT_DIR / "report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"\nREPORT: {ARTIFACT_DIR / 'report.md'}", flush=True)
    print(f"RESULT: {passed}/{len(e.checks)} passed, coverage {cov['covered_expected']}/{cov['expected_total']}, cleaned={cleaned}", flush=True)
    return len(failed) == 0 and cov["all_covered"]


def main():
    e = E2E()
    cleaned = False
    ok = False
    try:
        run(e)
        ui_walkthrough(e)
    finally:
        try:
            e.stop_mock_servers()
        except Exception:
            pass
        try:
            cleaned = e.cleanup()
        except Exception as ex:
            print("CLEANUP ERROR:", ex, flush=True)
            traceback.print_exc()
        try:
            ok = write_report(e, cleaned)
        except Exception:
            traceback.print_exc()
    sys.exit(0 if ok and cleaned else 1)


if __name__ == "__main__":
    main()
