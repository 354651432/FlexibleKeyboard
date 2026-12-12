import gzip, sys, collections

path = sys.argv[1] if len(sys.argv) > 1 else 'app/src/main/res/raw/sogou_dict.gz'
n = 0
bad = 0
syl = set()
lens = collections.Counter()
for line in gzip.open(path, 'rt', encoding='utf-8'):
    n += 1
    parts = line.rstrip('\n').split('\t')
    if len(parts) != 3:
        bad += 1
        continue
    w, py, f = parts
    s = py.split("'")
    if len(s) != len(w):
        bad += 1
    lens[len(w)] += 1
    syl.update(s)
print('lines', n, 'bad', bad, 'distinct_syllables', len(syl))
print('word_len_dist', dict(sorted(lens.items())))
print('sample_syllables', sorted(syl)[:15])
print('has_nv', 'nv' in syl, 'has_lv', 'lv' in syl)