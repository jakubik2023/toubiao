#!/usr/bin/env python3
"""E2E 模拟服务：OpenAI/Anthropic 兼容 LLM、企业微信/钉钉/飞书 Webhook、模拟招标站点。

默认监听 0.0.0.0:18999（LLM + Webhook）与 0.0.0.0:18998（招标站点）。
在 Docker 容器内访问宿主机请使用网关地址（当前环境 172.26.0.1）。
"""
from __future__ import annotations

import io
import json
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

from docx import Document

LLM_PORT = 18999
SITE_PORT = 18998
STATE = {
    "llm_calls": [],
    "webhook_calls": [],
    "site_requests": [],
}
LOCK = threading.Lock()


def _record(bucket, item):
    with LOCK:
        STATE[bucket].append(item)


def make_tender_docx(title: str = "演智测试咨询服务项目") -> bytes:
    d = Document()
    d.add_heading("第一章 招标公告", 1)
    d.add_paragraph("项目编号：YY-2026-001")
    d.add_paragraph("项目名称：" + title)
    d.add_paragraph("采购人：演智测试采购中心")
    d.add_paragraph("提交投标文件截止时间：2027年11月05日 09点30分（北京时间）")
    d.add_paragraph("投标保证金：人民币伍万元整（￥50000元）")
    d.add_paragraph("投标有效期：90日历天")
    d.add_heading("第二章 投标人资格要求", 1)
    d.add_paragraph("1. 具备工程咨询单位乙级及以上资信证书；")
    d.add_paragraph("2. 具有ISO9001质量管理体系认证证书；")
    d.add_paragraph("3. 具有安全生产许可证；")
    d.add_paragraph("4. 近三年具有类似咨询服务业绩不少于2项；")
    d.add_paragraph("5. 项目负责人具有高级工程师职称。")
    d.add_heading("第三章 评标办法", 1)
    t = d.add_table(rows=3, cols=3)
    rows = [["评审因素", "分值", "评分标准"], ["投标报价", "30", "价格最低"], ["技术方案", "25", "方案完整可行"]]
    for i, row in enumerate(rows):
        for j, v in enumerate(row):
            t.cell(i, j).text = v
    d.add_heading("第四章 投标须知", 1)
    d.add_paragraph("★ 投标人须承诺服务期不超过90日历天，否则投标无效。")
    d.add_paragraph("投标文件未按规定加盖公章的，作无效投标处理。")
    d.add_heading("第五章 投标文件格式", 1)
    for x in ["一、投标函", "二、开标一览表", "三、法定代表人身份证明", "四、授权委托书",
              "五、资格证明文件", "六、技术方案", "七、技术偏离表"]:
        d.add_paragraph(x)
    buf = io.BytesIO()
    d.save(buf)
    return buf.getvalue()


def _q(text, key, default=""):
    try:
        data = json.loads(text)
        if isinstance(data, dict):
            v = data.get(key)
            return default if v is None else str(v)
    except Exception:
        pass
    return default


def _notice_page(title, project_no, budget, deadline, body_extra="", attachment=True):
    filler = ("本项目面向演智测试场景，要求投标人提供完整的设备供货、安装调试、培训与售后服务方案，"
              "确保按期交付并通过验收。投标人应充分理解采购需求，配置经验丰富的项目团队，"
              "制定详细实施计划和质量保障措施，并对项目全过程负责。")
    att = '<p>附件：<a href="/files/tender.docx">招标文件.docx</a></p>' if attachment else ""
    return f"""<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><title>{title}</title></head>
<body>
<h1>{title}</h1>
<div class="info">发布时间：2026-12-25 10:00 来源：演智测试采购中心</div>
<div class="content">
<p>项目编号：{project_no}</p>
<p>项目名称：{title}</p>
<p>预算金额：{budget}</p>
<p>采购人：演智测试采购中心</p>
<p>提交投标文件截止时间：{deadline}</p>
<p>投标保证金：人民币5万元</p>
<p>项目概况：{filler * 4}</p>
<p>{body_extra}</p>
<p>★投标人须具备相应行业资质，未按要求响应的作无效投标处理。</p>
{att}
</div>
</body></html>"""


def _list_page():
    items = [
        ("E2E模拟招标公告：演智测试设备采购项目", "/news/1.html", "2026-12-25 10:00"),
        ("E2E模拟招标公告：演智测试培训服务项目", "/news/2.html", "2026-12-25 09:00"),
    ]
    rows = "\n".join(
        f'<div class="item"><a href="{href}" title="{title}">{title}</a>'
        f'<span>发布时间：{pub}</span></div>'
        for title, href, pub in items
    )
    return f"<!doctype html><html><head><meta charset='utf-8'><title>E2E模拟招标网</title></head><body><h1>招标公告</h1>{rows}</body></html>"


def _mock_llm(prompt: str) -> str:
    if "请只回复：连接成功" in prompt:
        return "连接成功"
    if prompt.startswith("把下面内容修正为合法 JSON"):
        return "{}"
    if "【任务】" in prompt:
        if "抽取投标人资格要求" in prompt:
            return json.dumps({
                "qualifications": [
                    {"text": "E2E模拟资格：具有独立法人资格", "type": "资质", "mandatory": True, "source": "AI模拟"},
                    {"text": "近三年类似业绩不少于2项", "type": "业绩", "mandatory": True, "source": "AI模拟"},
                ]
            }, ensure_ascii=False)
        if "抽取评分标准" in prompt:
            return json.dumps({
                "scoring": [
                    {"item": "E2E模拟技术方案", "weight": 30, "criteria": "方案完整可行", "category": "技术", "source": "AI模拟"}
                ]
            }, ensure_ascii=False)
        if "抽取会导致投标无效" in prompt:
            return json.dumps({
                "reject_clauses": [
                    {"text": "E2E模拟★条款：须提供售后服务承诺函", "starred": True, "tip": "缺少按无效投标处理", "source": "AI模拟"}
                ]
            }, ensure_ascii=False)
        if "抽取投标文件的组成目录" in prompt:
            return json.dumps({
                "format": {
                    "toc": ["投标函", "技术方案", "售后服务承诺函"],
                    "required_forms": ["投标函"],
                    "rules": ["签字盖章"],
                }
            }, ensure_ascii=False)
        if "抽取关键时间和投递信息" in prompt:
            return json.dumps({
                "key_info": {
                    "deadline": "2027-11-05 09:30", "open_time": "2027-11-05 09:30",
                    "clarify_deadline": "2027-10-25 17:00", "bond": "50000元",
                    "bond_amount": 50000, "validity": "90日历天",
                    "submit_method": "线上提交", "platform": "演智电子交易平台",
                },
                "clarify_questions": ["是否接受联合体投标"],
                "summary": "AI模拟解析摘要",
            }, ensure_ascii=False)
        return json.dumps({}, ensure_ascii=False)
    if "【公告标题】" in prompt:
        return json.dumps({
            "one_line": "E2E模拟公告：演智测试咨询服务项目，预算260万元，截止2027-11-05。",
            "requirements": ["具有独立法人资格", "具备工程咨询单位乙级及以上资信证书"],
            "scoring": ["技术方案 50分", "投标报价 40分", "商务业绩 10分"],
            "key_dates": ["2027-11-05 09:30 投标截止"],
            "risks": ["★条款需逐条响应", "投标保证金按时缴纳"],
            "suggestion": "建议由演智测试科技有限公司牵头投标，重点响应技术方案。",
        }, ensure_ascii=False)
    if "【招标公告标题】" in prompt:
        return json.dumps({
            "level": "差一项",
            "met": ["具有独立法人资格"],
            "missing": ["工程咨询单位乙级资信证书"],
            "uncertain": ["近三年业绩需人工核对"],
            "summary": "AI模拟复核：当前资料还差一项资信证书",
        }, ensure_ascii=False)
    if "下面是招标文件中的★实质性要求" in prompt:
        return json.dumps({
            "issues": [
                {"clause": "E2E模拟评审项：需提供售后服务承诺函",
                 "problem": "投标文件未发现售后服务承诺函相关内容",
                 "suggest": "在商务部分补充售后服务承诺函并加盖公章"}
            ]
        }, ensure_ascii=False)
    if "【改写要求】" in prompt:
        return "E2E模拟改写内容：本章节已按要求润色，补充了实施计划、质量保障与售后服务承诺。"
    if "【本章标题】" in prompt:
        return ("# E2E模拟生成的技术方案\n\n"
                "## 一、总体方案\n针对本项目提供完整技术方案，包含实施计划、质量保障、人员配置与售后服务承诺函。\n\n"
                "## 二、实施计划\n合同签订后 30 日内完成需求调研、方案设计与部署上线，并按里程碑节点提交成果。\n\n"
                "## 三、质量保障\n建立三级审核机制，项目经理全程负责，确保交付成果满足招标文件全部实质性要求。")
    return "E2E模拟 AI 回复"


class LlmHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def _json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _read_json(self):
        n = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(n) if n else b""
        try:
            return json.loads(raw.decode("utf-8"))
        except Exception:
            return {}

    def do_GET(self):
        path = urlparse(self.path).path
        if path == "/__stats":
            with LOCK:
                self._json(200, json.loads(json.dumps(STATE, ensure_ascii=False)))
            return
        self._json(404, {"error": "not found"})

    def do_POST(self):
        path = urlparse(self.path).path
        if path == "/__reset":
            with LOCK:
                STATE["llm_calls"].clear()
                STATE["webhook_calls"].clear()
                STATE["site_requests"].clear()
            self._json(200, {"ok": True})
            return
        body = self._read_json()
        if path == "/v1/chat/completions":
            msgs = body.get("messages") or []
            user = ""
            for m in msgs:
                if isinstance(m, dict) and m.get("role") == "user":
                    user = str(m.get("content") or "")
            reply = _mock_llm(user)
            _record("llm_calls", {"path": path, "model": body.get("model"), "prompt": user[:400], "reply": reply[:300]})
            self._json(200, {
                "id": "chatcmpl-e2e", "object": "chat.completion", "created": int(time.time()),
                "model": body.get("model") or "e2e-mock",
                "choices": [{"index": 0, "message": {"role": "assistant", "content": reply}, "finish_reason": "stop"}],
                "usage": {"prompt_tokens": 120, "completion_tokens": 60, "total_tokens": 180},
            })
            return
        if path == "/v1/messages":
            msgs = body.get("messages") or []
            user = ""
            for m in msgs:
                if isinstance(m, dict) and m.get("role") == "user":
                    c = m.get("content")
                    if isinstance(c, str):
                        user += c
                    elif isinstance(c, list):
                        user += "".join(str(x.get("text") or "") for x in c if isinstance(x, dict))
            reply = _mock_llm(user)
            _record("llm_calls", {"path": path, "model": body.get("model"), "prompt": user[:400], "reply": reply[:300]})
            self._json(200, {
                "id": "msg_e2e", "type": "message", "role": "assistant", "model": body.get("model") or "claude-mock",
                "content": [{"type": "text", "text": reply}],
                "stop_reason": "end_turn",
                "usage": {"input_tokens": 100, "output_tokens": 50},
            })
            return
        if path.startswith("/webhook/"):
            _record("webhook_calls", {"path": path, "body": body})
            if "feishu" in path:
                self._json(200, {"code": 0, "msg": "success"})
            else:
                self._json(200, {"errcode": 0, "errmsg": "ok"})
            return
        self._json(404, {"error": "not found"})


class SiteHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def _send(self, code, body: bytes, ctype="text/html; charset=utf-8"):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = urlparse(self.path).path
        _record("site_requests", {"path": path})
        if path == "/robots.txt":
            self._send(404, b"not found", "text/plain; charset=utf-8")
            return
        if path == "/list.html":
            self._send(200, _list_page().encode("utf-8"))
            return
        if path == "/news/1.html":
            self._send(200, _notice_page("E2E模拟招标公告：演智测试设备采购项目", "E2E-2026-002", "150万元",
                                         "2027年12月01日 14:00").encode("utf-8"))
            return
        if path == "/news/2.html":
            self._send(200, _notice_page("E2E模拟招标公告：演智测试培训服务项目", "E2E-2026-003", "80万元",
                                         "2027年10月15日 10:00", attachment=False).encode("utf-8"))
            return
        if path == "/news/3.html":
            self._send(200, _notice_page("E2E模拟招标公告：演智测试运维服务项目", "E2E-2026-004", "60万元",
                                         "2027年09月20日 09:30", attachment=False).encode("utf-8"))
            return
        if path == "/files/tender.docx":
            self._send(200, make_tender_docx("E2E模拟设备采购项目"),
                       "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            return
        if path == "/__stats":
            with LOCK:
                self._send(200, json.dumps(STATE, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8")
            return
        self._send(404, b"not found", "text/plain; charset=utf-8")


def serve(port, handler):
    srv = ThreadingHTTPServer(("0.0.0.0", port), handler)
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    return srv


def main():
    servers = [serve(LLM_PORT, LlmHandler), serve(SITE_PORT, SiteHandler)]
    print(f"E2E mock servers listening: llm/webhook={LLM_PORT}, site={SITE_PORT}", flush=True)
    try:
        while True:
            time.sleep(3600)
    except KeyboardInterrupt:
        pass
    finally:
        for s in servers:
            s.shutdown()


if __name__ == "__main__":
    main()
