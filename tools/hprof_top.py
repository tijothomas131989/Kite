#!/usr/bin/env python3
"""What fills an app's heap, from a .hprof dump (`adb shell am dumpheap`).

Prints, for the objects the growth limit counts (Android's "app" heap), the classes that take
most, and the biggest objects with the chain that keeps each one alive. Used by
tools/crash_hunt.sh, because an OutOfMemoryError's own trace shows only the last straw.
Usage: tools/hprof_top.py FILE [rows]
"""
import struct
import sys
from collections import Counter, deque

SIZES = {4: 1, 5: 2, 6: 4, 7: 8, 8: 1, 9: 2, 10: 4, 11: 8}
PRIMS = {4: "boolean", 5: "char", 6: "float", 7: "double", 8: "byte", 9: "short", 10: "int", 11: "long"}
# Heap-dump sub-records that are a root: tag -> bytes after the object id (ids counted apart).
ROOTS = {0xFF: (0, 0), 0x01: (0, 1), 0x02: (8, 0), 0x03: (8, 0), 0x04: (4, 0), 0x05: (0, 0),
         0x06: (4, 0), 0x07: (0, 0), 0x08: (8, 0), 0x89: (0, 0), 0x8A: (0, 0), 0x8B: (0, 0),
         0x8C: (0, 0), 0x8D: (0, 0), 0x8E: (8, 0), 0x90: (0, 0)}


def read(path):
    data = memoryview(open(path, "rb").read())
    pos = bytes(data[:64]).index(0) + 1
    ids = struct.unpack_from(">I", data, pos)[0]
    pos += 12
    fmt = ">I" if ids == 4 else ">Q"

    def ref(p):
        return struct.unpack_from(fmt, data, p)[0]

    strings, class_name, classes, objects, roots = {}, {}, {}, {}, []
    app = True
    while pos + 9 <= len(data):
        tag, _, length = struct.unpack_from(">BII", data, pos)
        pos += 9
        end = pos + length
        if tag == 0x01:
            strings[ref(pos)] = bytes(data[pos + ids:end]).decode("utf-8", "replace")
        elif tag == 0x02:
            class_name[ref(pos + 4)] = strings.get(ref(pos + 8 + ids), "?").replace("/", ".")
        elif tag in (0x0C, 0x1C):
            p = pos
            while p < end:
                sub = data[p]
                p += 1
                if sub in ROOTS:
                    extra, more = ROOTS[sub]
                    roots.append(ref(p))
                    p += ids + extra + more * ids
                elif sub == 0xFE:  # HEAP_DUMP_INFO: which heap the next objects are in
                    app = strings.get(ref(p + 4), "") == "app"
                    p += 4 + ids
                elif sub == 0x20:
                    cid = ref(p)
                    sup = ref(p + ids + 4)
                    size = struct.unpack_from(">I", data, p + 7 * ids + 4)[0]
                    p += 7 * ids + 8
                    n = struct.unpack_from(">H", data, p)[0]
                    p += 2
                    for _ in range(n):
                        t = data[p + 2]
                        p += 3 + SIZES.get(t, ids)
                    n = struct.unpack_from(">H", data, p)[0]
                    p += 2
                    statics = []
                    for _ in range(n):
                        name, t = ref(p), data[p + ids]
                        p += ids + 1
                        if t == 2:
                            statics.append((strings.get(name, "?"), ref(p)))
                        p += SIZES.get(t, ids)
                    n = struct.unpack_from(">H", data, p)[0]
                    p += 2
                    fields = []
                    for _ in range(n):
                        fields.append((strings.get(ref(p), "?"), data[p + ids]))
                        p += ids + 1
                    classes[cid] = (sup, size, fields, statics)
                elif sub == 0x21:
                    oid, cid = ref(p), ref(p + ids + 4)
                    n = struct.unpack_from(">I", data, p + 2 * ids + 4)[0]
                    start = p + 2 * ids + 8
                    objects[oid] = ("i", cid, start, n, app)
                    p = start + n
                elif sub == 0x22:
                    oid = ref(p)
                    n = struct.unpack_from(">I", data, p + ids + 4)[0]
                    cid = ref(p + ids + 8)
                    start = p + 2 * ids + 8
                    objects[oid] = ("a", cid, start, n, app)
                    p = start + n * ids
                elif sub in (0x23, 0xC3):
                    oid = ref(p)
                    n = struct.unpack_from(">I", data, p + ids + 4)[0]
                    t = data[p + ids + 8]
                    objects[oid] = ("p", t, 0, n, app)
                    p += ids + 9 + (n * SIZES[t] if sub == 0x23 else 0)
                else:
                    raise ValueError(f"unknown heap record 0x{sub:02x}")
        pos = end
    return data, ids, ref, class_name, classes, objects, roots


def main(path, rows=25):
    data, ids, ref, class_name, classes, objects, roots = read(path)

    def name(oid):
        if oid in classes:
            return "class " + class_name.get(oid, "?")
        kind, cid, _, _, _ = objects[oid]
        if kind == "p":
            return PRIMS[cid] + "[]"
        return class_name.get(cid, "?")

    def size(oid):
        kind, cid, _, n, _ = objects[oid]
        if kind == "i":
            return classes.get(cid, (0, 8))[1]
        return 12 + n * (ids if kind == "a" else SIZES[cid])

    def edges(oid):
        if oid in classes:
            yield from classes[oid][3]
            return
        kind, cid, start, n, _ = objects[oid]
        if kind == "a":
            for i in range(n):
                yield f"[{i}]", ref(start + i * ids)
        elif kind == "i":
            p, c = start, cid
            while c in classes and p < start + n:
                sup, _, fields, _ = classes[c]
                for field, t in fields:
                    if t == 2:
                        yield field, ref(p)
                    p += SIZES.get(t, ids)
                c = sup

    count, total = Counter(), Counter()
    for oid, o in objects.items():
        if o[4]:
            count[name(oid)] += 1
            total[name(oid)] += size(oid)
    print(f"App heap: {sum(total.values()) / 1048576:.1f} MB in {sum(count.values())} objects")
    for cls, bytes_ in total.most_common(rows):
        print(f"  {bytes_ / 1024:8.0f} KB  {count[cls]:7d}  {cls}")

    print("Kite objects held more than once:")
    for cls, n in sorted(count.items(), key=lambda kv: -kv[1]):
        if cls.startswith("app.kite") and (cls.endswith(("Activity", "View", "Index", "Pack", "Scene", "Draw"))) and n > 1:
            print(f"  {n} x {cls}")

    # Breadth first from the roots and the classes' statics: the shortest chain to each object.
    parent = {r: None for r in roots if r in objects or r in classes}
    for cid in classes:
        parent.setdefault(cid, None)
    queue = deque(parent)
    while queue:
        oid = queue.popleft()
        for field, target in edges(oid):
            if target and target not in parent and (target in objects or target in classes):
                parent[target] = (oid, field)
                queue.append(target)

    def chain(oid):
        steps = []
        while parent.get(oid) and len(steps) < 14:
            oid, field = parent[oid]
            steps.append(f"{name(oid).split('.')[-1]}.{field}")
        return " <- ".join(steps) or "a root"

    print("Activities and views, and what holds them:")
    screens = [oid for oid, o in objects.items() if o[4] and o[0] == "i" and name(oid).startswith("app.kite")
               and name(oid).endswith(("Activity", "View"))]
    for oid in screens[:12]:
        print(f"  {name(oid)} <- {chain(oid) if oid in parent else 'nothing (garbage)'}")

    print("Biggest objects and what holds them:")
    live = [oid for oid, o in objects.items() if o[4] and oid in parent]
    for oid in sorted(live, key=size, reverse=True)[:rows]:
        print(f"  {size(oid) / 1024:8.0f} KB  {name(oid)} <- {chain(oid)}")


if __name__ == "__main__":
    main(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 25)
