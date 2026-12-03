import sys, re
# 用法: python bounds_center.py "<bounds 或含 bounds 的整行>" [idx]
# 输出: "X Y"(bounds 中心,可指定第 idx 个匹配,默认最后一个)
line = sys.argv[1]
idx = int(sys.argv[2]) if len(sys.argv) > 2 else -1
ms = re.findall(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', line)
m = ms[idx]
x = (int(m[0]) + int(m[2])) // 2
y = (int(m[1]) + int(m[3])) // 2
print(x, y)
