import re, sys, io

src = sys.argv[1]
dst = sys.argv[2]
title = sys.argv[3]

md = open(src, encoding='utf-8').read().replace('\r\n', '\n')

CSSANS = """  :root{
    --ink:#111827; --ink2:#4B5563; --muted:#9CA3AF;
    --line:#E5E7EB; --bg:#FFFFFF; --soft:#F7F7F7;
    --warn:#B45309;
  }
  *{box-sizing:border-box}
  body{
    margin:0; background:var(--bg); color:var(--ink);
    font:15px/1.75 -apple-system,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;
    -webkit-font-smoothing:antialiased;
  }
  .wrap{max-width:980px; margin:0 auto; padding:56px 28px 96px}
  header{border-bottom:1px solid var(--line); padding-bottom:28px; margin-bottom:36px}
  h1{font-size:30px; line-height:1.3; letter-spacing:-.01em; margin:0 0 14px; font-weight:700}
  .meta{display:flex; flex-wrap:wrap; gap:8px 22px; font-size:13px; color:var(--ink2)}
  .meta b{color:var(--ink); font-weight:600}
  h2{font-size:19px; margin:52px 0 16px; padding-top:22px; border-top:1px solid var(--line); font-weight:700}
  h3{font-size:15.5px; margin:28px 0 10px; font-weight:650}
  p{margin:10px 0}
  ul,ol{margin:10px 0; padding-left:22px}
  li{margin:5px 0}
  code{
    font:13px/1.5 ui-monospace,"SF Mono",Consolas,monospace;
    background:var(--soft); padding:2px 5px; border-radius:4px; color:#111827;
  }
  pre{
    background:var(--soft); border:1px solid var(--line); border-radius:10px;
    padding:14px 16px; overflow:auto; font:12.5px/1.65 ui-monospace,Consolas,monospace;
  }
  pre code{background:none; padding:0}
  table{width:100%; border-collapse:collapse; margin:16px 0; font-size:13.5px}
  th,td{text-align:left; padding:9px 12px; border-bottom:1px solid var(--line); vertical-align:top}
  th{font-weight:650; color:var(--ink2); background:var(--soft)}
  td b{font-weight:650}
  blockquote{
    margin:18px 0; padding:14px 18px; background:var(--soft);
    border-left:3px solid var(--ink); border-radius:0 8px 8px 0; color:var(--ink2); font-size:14px;
  }
  blockquote b{color:var(--ink)}
  hr{border:none; border-top:1px solid var(--line); margin:36px 0}
  .note{font-size:13px; color:var(--ink2)}
"""

def inline(t):
    t = t.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
    t = re.sub(r'`([^`]+)`', r'<code>\1</code>', t)
    t = re.sub(r'\*\*([^*]+)\*\*', r'<b>\1</b>', t)
    return t

lines = md.split('\n')
out = []
i = 0
in_code = False
buf = []
list_mode = None

def flush_para():
    global buf
    if buf:
        out.append('<p>' + inline(' '.join(buf)) + '</p>')
        buf = []

def close_list():
    global list_mode
    if list_mode:
        out.append('</%s>' % list_mode)
        list_mode = None

while i < len(lines):
    ln = lines[i]
    s = ln.rstrip()

    if s.startswith('```'):
        if in_code:
            out.append('<pre><code>' + '\n'.join(cod) + '</code></pre>')
            in_code = False
        else:
            flush_para(); close_list()
            in_code = True; cod = []
        i += 1
        continue
    if in_code:
        cod.append(s.replace('&','&amp;').replace('<','&lt;').replace('>','&gt;'))
        i += 1
        continue

    if not s.strip():
        flush_para(); close_list(); i += 1; continue

    if s.startswith('# '):
        flush_para(); close_list()
        if not out:
            pass  # title handled in header
        i += 1; continue

    m = re.match(r'^(#{2,4})\s+(.*)$', s)
    if m:
        flush_para(); close_list()
        lvl = len(m.group(1))
        out.append('<h%d>%s</h%d>' % (lvl, inline(m.group(2)), lvl))
        i += 1; continue

    if re.match(r'^-{3,}$', s.strip()):
        flush_para(); close_list(); out.append('<hr>'); i += 1; continue

    if s.lstrip().startswith('|'):
        flush_para(); close_list()
        rows = []
        while i < len(lines) and lines[i].lstrip().startswith('|'):
            rows.append(lines[i].strip())
            i += 1
        cells = [[c.strip() for c in r.strip('|').split('|')] for r in rows]
        cells = [c for c in cells if not all(re.match(r'^:?-{2,}:?$', x) for x in c)]
        html = ['<table>']
        for k, row in enumerate(cells):
            tag = 'th' if k == 0 else 'td'
            html.append('<tr>' + ''.join('<%s>%s</%s>' % (tag, inline(x), tag) for x in row) + '</tr>')
        html.append('</table>')
        out.append('\n'.join(html))
        continue

    m = re.match(r'^(\d+)\.\s+(.*)$', s)
    if m:
        flush_para()
        if list_mode != 'ol':
            close_list(); out.append('<ol>'); list_mode = 'ol'
        out.append('<li>' + inline(m.group(2)) + '</li>')
        i += 1; continue

    if s.startswith('- '):
        flush_para()
        if list_mode != 'ul':
            close_list(); out.append('<ul>'); list_mode = 'ul'
        out.append('<li>' + inline(s[2:]) + '</li>')
        i += 1; continue

    buf.append(s.strip())
    i += 1

flush_para(); close_list()

body = '\n'.join(out)
html = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>%s</title>
<style>
%s</style>
</head>
<body>
<div class="wrap">
<header>
<h1>%s</h1>
<div class="meta"><span><b>版本</b> v4.8.21 / vc176</span><span><b>日期</b> 2026-11-08</span><span><b>设备</b> 小米 14 Ultra(<device>)</span></div>
</header>
%s
</div>
</body>
</html>
""" % (title, CSSANS, title, body)

open(dst, 'w', encoding='utf-8').write(html)
print('wrote', dst, len(html))
