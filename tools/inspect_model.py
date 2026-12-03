import collections
import onnx

m = onnx.load(r"app\src\main\assets\models\nima_mobilenetv2.onnx")
g = m.graph

print("== opsets ==")
for oi in m.opset_import:
    print(" domain=%r version=%s" % (oi.domain, oi.version))

print("\n== inputs ==")
for i in g.input:
    print(" ", i.name, i.type.tensor_type.elem_type, [d.dim_value or d.dim_param for d in i.type.tensor_type.shape.dim])

print("\n== outputs ==")
for o in g.output:
    print(" ", o.name, o.type.tensor_type.elem_type, [d.dim_value or d.dim_param for d in o.type.tensor_type.shape.dim])

counter = collections.Counter(n.op_type for n in g.node)
print("\n== node types ==")
for t, c in counter.most_common():
    print(" %-24s %d" % (t, c))

producers = {}
for n in g.node:
    for out in n.output:
        producers[out] = n

inits = {i.name for i in g.initializer}

print("\n== ConvInteger nodes detail (first 5) ==")
shown = 0
for idx, n in enumerate(g.node):
    if n.op_type != "ConvInteger":
        continue
    if shown >= 5:
        break
    shown += 1
    print("-- node #%d name=%s" % (idx, n.name))
    for inp in n.input:
        p = producers.get(inp)
        print("   in : %-40s from %s" % (inp, (p.op_type + "('" + p.name + "')") if p else ("INIT" if inp in inits else "GRAPH_INPUT")))
    for out in n.input[2:]:
        pass
    print("   attrs:", {a.name: (list(a.ints) if a.ints else a.i) for a in n.attribute})
    # consumers of the output
    for c in g.node:
        if n.output[0] in c.input:
            print("   out: %-40s -> %s('%s')" % (n.output[0], c.op_type, c.name))
