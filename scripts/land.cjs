// Natural Earth land polygons transformed to an equirectangular offline map.
const t = require("topojson-client"),
  d = require("world-atlas/land-110m.json");
const paths = t
  .feature(d, d.objects.land)
  .features.flatMap((f) =>
    f.geometry.type === "Polygon"
      ? [f.geometry.coordinates]
      : f.geometry.coordinates,
  );
const point = ([x, y]) =>
  [Math.round((x + 180) * 10), Math.round((90 - y) * 10)].join(" ");
require("node:fs").writeFileSync(
  "web/land.js",
  "const worldPath=" +
    JSON.stringify(
      paths
        .flatMap((p) => p.map((r) => "M" + r.map(point).join("L") + "Z"))
        .join(""),
    ) +
    ";\n",
);
