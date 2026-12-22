import { build } from "esbuild";
import { readFile, writeFile } from "node:fs/promises";
const result = await build({
  entryPoints: ["scripts/video.mjs"],
  bundle: true,
  minify: true,
  format: "esm",
  target: "es2020",
  outfile: "web/vidstack.js",
  metafile: true,
  legalComments: "inline",
});
const packages = new Set(
  Object.keys(result.metafile.inputs)
    .map((key) => key.match(/^node_modules\/((?:@[^/]+\/)?[^/]+)/)?.[1])
    .filter(Boolean),
);
const notices = [];
for (const name of packages) {
  const base = "node_modules/" + name + "/";
  const { version, license } = JSON.parse(
    await readFile(base + "package.json", "utf8"),
  );
  let text;
  for (const file of ["LICENSE", "LICENSE.md", "LICENSE.txt", "LICENSE-MIT"]) {
    try {
      text = await readFile(base + file, "utf8");
      break;
    } catch {}
  }
  if (!text) throw Error("Missing license for " + name);
  notices.push(name + " " + version + " " + license + "\n" + text);
}
await writeFile("web/vidstack.LICENSE", notices.join("\n\n"));
