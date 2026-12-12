import json, sys

path = r"C:\Users\aniki\AppData\Local\Doubao\User Data\Default\.doubao\agent_mode\workspace\.sessions\38460072742990594\agents\m_0cwrrrg7SDG\system\trajectory.jsonl"
lines = open(path, encoding='utf-8', errors='replace').read().splitlines()
print("total", len(lines))
for ln in lines[-40:]:
    try:
        o = json.loads(ln)
    except Exception:
        print("BAD", ln[:80]); continue
    role = o.get('role') or o.get('type') or o.get('event')
    txt = json.dumps(o, ensure_ascii=False)
    print("---", role, len(txt))
    print(txt[:600])