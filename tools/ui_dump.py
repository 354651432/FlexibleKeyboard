import re, sys
s = open(sys.argv[1], encoding='utf-8').read()
for m in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', s):
    t = m.group(1)
    if t:
        x1, y1, x2, y2 = map(int, m.group(2, 3, 4, 5))
        print(t, (x1 + x2) // 2, (y1 + y2) // 2)