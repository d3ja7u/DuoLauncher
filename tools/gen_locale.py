#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从英文 strings.xml 生成新语言的 strings.xml。

**name 集合永远取自英文骨架**，翻译文件只提供 value —— 这样不可能出现
「多了一条 / 少了一条 / 改错了名字」的情况（那会让 lint 的 ExtraTranslation
直接让构建失败）。
"""
import io, json, os, re, sys

ROOT = "/Users/d3ja7u/WorkBuddy/2026-11-05-09-48-05/DuoLauncher"
EN = os.path.join(ROOT, "app/src/main/res/values/strings.xml")

# 翻译文件里没有的条目（新增语言名等），由这里补
OVERRIDE = {
    "ko": {
        "language_id": "인도네시아어",
    },
    "es": {
        "language_id": "Indonesio",
    },
    "id": {
        "language_id": "Bahasa Indonesia",
    },
}

# 这些条目含转义（\\'、\\"）或引号，翻译时容易弄坏；翻译后若丢了转义就退回英文
TRICKY = re.compile(r'[\\"]')


def escape_quotes(v):
    """把译文里裸着的撇号 / 双引号转成 Android 认的写法。

    Android 的 strings.xml 里：
      · 裸 `'` 会被吃掉（首尾的还会连空格一起吃掉），要写 `\\'`
      · 裸 `"` 表示「保留首尾空格」，中间的引号也建议写 `\\"`
    已经是 `\\'` `\\"` `\\\\` 的原样放过。
    """
    out = []
    i = 0
    n = len(v)
    while i < n:
        c = v[i]
        if c == "\\" and i + 1 < n and v[i + 1] in ("'", '"', "\\"):
            out.append(c)
            out.append(v[i + 1])
            i += 2
            continue
        if c == "'":
            out.append("\\'")
            i += 1
            continue
        if c == '"':
            out.append('\\"')
            i += 1
            continue
        out.append(c)
        i += 1
    return "".join(out)


def en_entries():
    s = io.open(EN, encoding="utf-8").read()
    out = []
    for m in re.finditer(r'[ \t]*<string name="([^"]+)"([^>]*)>(.*?)</string>\n', s, re.S):
        name, attrs, val = m.group(1), m.group(2), m.group(3)
        out.append((name, attrs, val))
    return out


def main(lang, src_json, out_dirs=None):
    entries = en_entries()
    tr = json.load(open(src_json, encoding="utf-8"))
    ov = OVERRIDE.get(lang, {})

    lines = ['<?xml version="1.0" encoding="utf-8"?>', "<resources>"]
    missing, escaped = [], []
    for name, attrs, en_val in entries:
        v = ov.get(name)
        if v is None:
            v = tr.get(name)
        if v is None:
            missing.append(name)
            v = en_val
        # 真实换行要写成字面的 \n（Android strings 里不能直接换行）
        v = v.replace("\r\n", "\n").replace("\n", "\\n")
        # 引号 / 撇号按 Android 的写法规范化
        v2 = escape_quotes(v)
        if v2 != v:
            escaped.append(name)
        v = v2
        lines.append('    <string name="%s"%s>%s</string>' % (name, attrs, v))
    lines.append("</resources>")

    dst = os.path.join(ROOT, "app/src/main/res/values-%s/strings.xml" % lang)
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    body = "\n".join(lines) + "\n"
    io.open(dst, "w", encoding="utf-8").write(body)

    # 印尼语要额外写一份 values-in：
    # Android 的 ICU 会把印尼语的语言代码规范化成 legacy 的 "in"
    #（ISO 639-1 里 "id" 是新代码，"in" 是历史遗留），资源匹配时找的是 values-in。
    # 只放 values-id 的话，系统实际匹配不到，界面会退回英文。
    for extra in (out_dirs or []):
        d2 = os.path.join(ROOT, "app/src/main/res/values-%s/strings.xml" % extra)
        os.makedirs(os.path.dirname(d2), exist_ok=True)
        io.open(d2, "w", encoding="utf-8").write(body)

    # 校验
    ph = re.compile(r'%\d+\$[a-z]')
    bad = []
    for name, attrs, en_val in entries:
        v = ov.get(name) or tr.get(name) or en_val
        a = sorted(ph.findall(en_val))
        b = sorted(ph.findall(v))
        if a != b:
            bad.append((name, a, b))
        if re.search(r'&(?!(amp|lt|gt|nbsp|quot|apos|#\d+);)', v):
            bad.append((name, "裸 &", v))
        if re.search(r'<(?!/?[a-z])', v):
            bad.append((name, "裸尖括号", v))
        # 值不能以 @ 或 ? 开头（会被当成资源引用 / 主题属性）
        vv = v.lstrip('"').lstrip()
        if vv[:1] in ("@", "?"):
            bad.append((name, "以 @/? 开头", v))
    print("[%s] 写出 %d 条；缺翻译回落英文 %d 条；引号转义修正 %d 条；占位符/实体问题 %d"
          % (lang, len(entries), len(missing), len(escaped), len(bad)))
    if missing:
        print("   缺翻译:", missing)
    if escaped:
        print("   转义修正:", escaped)
    if bad:
        print("   !! 问题:", bad[:20])
        sys.exit(1)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3:] or None)
