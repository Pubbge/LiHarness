import re, sys, os, unicodedata
d = sys.argv[1]
files = sorted(f for f in os.listdir(d) if re.match(r'\d\d-.*\.md$', f))
by_num = {f[:2]: f for f in files}
titles = {}
for f in files:
    titles[f] = open(os.path.join(d, f)).readline().lstrip('# ').strip()

def slug(text, seen):
    s = text.strip().lower()
    s = re.sub(r'`', '', s)
    out = []
    for ch in s:
        cat = unicodedata.category(ch)
        if ch in ' -_' or cat[0] in 'LN' or cat in ('Mn', 'Mc'):
            out.append(ch)
    s = ''.join(out).replace(' ', '-')
    base, n = s, seen.get(s, 0)
    seen[base] = n + 1
    return base if n == 0 else f'{base}-{n}'

def link_refs(line):
    parts = re.split(r'(`[^`]*`)', line)
    for i in range(0, len(parts), 2):
        def rep(m):
            nums = re.findall(r'\d\d', m.group(1))
            if all(n in by_num for n in nums):
                if len(nums) == 1:
                    return f'[第 {nums[0]} 章]({by_num[nums[0]]})'
                return '第 ' + '、'.join(f'[{n}]({by_num[n]})' for n in nums) + ' 章'
            return m.group(0)
        parts[i] = re.sub(r'(?<!\[)第 ((?:\d\d)(?:、\d\d)*) 章', rep, parts[i])
    return ''.join(parts)

START, END = '<!-- nav:start -->', '<!-- nav:end -->'
for idx, f in enumerate(files):
    p = os.path.join(d, f)
    text = open(p).read()
    text = re.sub(re.escape(START) + r'.*?' + re.escape(END) + r'\n*', '', text, flags=re.S)
    lines = text.split('\n')
    title, body = lines[0], lines[1:]
    prev_ = files[idx-1] if idx > 0 else None
    next_ = files[idx+1] if idx + 1 < len(files) else None
    nav = ['[目录](README.md)']
    if prev_: nav.append(f'上一章：[{titles[prev_]}]({prev_})')
    if next_: nav.append(f'下一章：[{titles[next_]}]({next_})')
    navline = ' · '.join(nav)
    new_body, toc, seen, fence = [], [], {}, False
    for line in body:
        if line.startswith('```'):
            fence = not fence
            new_body.append(line); continue
        if fence:
            new_body.append(line); continue
        m = re.match(r'(#{2,3}) (.+)$', line)
        if m:
            s = slug(m.group(2), seen)
            indent = '' if len(m.group(1)) == 2 else '  '
            toc.append(f'{indent}- [{m.group(2)}](#{s})')
            new_body.append(line)
        else:
            new_body.append(link_refs(line))
    while new_body and new_body[-1] == '':
        new_body.pop()
    head = [title, '']
    while new_body and new_body[0] == '':
        new_body.pop(0)
    tail = ['', START, '---', '', navline, END, '']
    open(p, 'w').write('\n'.join(head + new_body + tail))
print('done', len(files))
