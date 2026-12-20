"""Add a fully animated stress rig to an isolated copy of a compiled vesper catalog."""

import json, math, pathlib, sys

path = pathlib.Path(sys.argv[1])
catalog = json.loads(path.read_text())
parts = catalog["models"]["vesper"]["parts"]
bones, geometry, tracks = [], [], []
for i in range(64):
    angle = math.tau * (i // 8) / 8
    bones.append(
        dict(
            name="link" + str(i),
            parent=i - 1 if i % 8 else -1,
            offset=[7, 0, 0] if i % 8 else [0, 44, 0],
            rotation=[0, 0, 0 if i % 8 else math.degrees(angle)],
        )
    )
    matrix = [4.5, 0, 0, 0, 0, 4.5, 0, 0, 0, 0, 4.5, 0, 0, 0, 0, 1]
    geometry.append(
        dict(parts[0 if i % 8 == 7 else 6], bone=i, local=matrix, bright=True)
    )
    for k, amp in enumerate((0.35, 12, 0.045)):
        values = [
            round(
                (1 if k == 2 else 0)
                + amp * math.sin(math.tau * t * (axis + 1) / 80 + i * 0.57 + k * 0.2),
                6,
            )
            for t in range(81)
            for axis in range(3)
        ]
        tracks.append(dict(bone=i, kind=k, values=values))
clip = dict(
    ticks=80, period=80, weights=[1] * 81, delay=0, replace=False, tracks=tracks
)
catalog["models"]["stress64"] = dict(
    bones=bones, parts=geometry, sockets={}, clips=dict(idle=clip)
)
path.write_text(json.dumps(catalog, separators=(",", ":")))
