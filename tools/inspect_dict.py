import io, os, collections

D = os.path.join(os.path.dirname(os.path.abspath(__file__)), "dictsrc")

def entries(path):
    out = []
    started = False
    with io.open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not started:
                if line.strip() == "...":
                    started = True
                continue
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 2:
                continue
            out.append(parts)
    return out

for name in ["8105.dict.yaml", "41448.dict.yaml", "base.dict.yaml"]:
    es = entries(os.path.join(D, name))
    print("==", name, "entries:", len(es))
    print("  sample:", es[:3])
    print("  cols dist:", collections.Counter(len(e) for e in es).most_common(5))
    weights = []
    for e in es:
        if len(e) >= 3:
            try:
                weights.append(int(e[2]))
            except ValueError:
                pass
    if weights:
        print("  weight min/max/avg:", min(weights), max(weights), sum(weights) // len(weights))
    print("  single-char count:", sum(1 for e in es if len(e[0]) == 1))