mapping = r"app/build/outputs/mapping/release/mapping.txt"
names = ["c86", "tj4", "t60", "ij1", "a05", "cy5", "q", "dq", "mn0", "kc0"]

# 构建混淆名 -> 原始名索引
idx = {}
with open(mapping, encoding="utf-8", errors="ignore") as f:
    for line in f:
        if " -> " in line and line[0] != " ":
            orig, _, obf = line.partition(" -> ")
            obf = obf.split(":")[0].strip()
            if obf in names and obf not in idx:
                idx[obf] = orig.rstrip(":")

for n in names:
    print(n, "=>", idx.get(n, "?"))
