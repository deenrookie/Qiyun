// Generate Android vector drawables using the project's pinned Lucide set.
const lib = require("lucide"),
  fs = require("node:fs");
const path = ([tag, a]) => {
  const {
    x,
    y,
    x1,
    x2,
    y1,
    y2,
    width: w,
    height: h,
    rx = 0,
    cx,
    cy,
    r,
    points,
  } = a;
  switch (tag) {
    case "path":
      return a.d;
    case "circle":
      return `M${cx - r},${cy}a${r},${r} 0,1 1 ${r * 2},0a${r},${r} 0,1 1 -${r * 2},0`;
    case "line":
      return `M${x1},${y1} L${x2},${y2}`;
    case "rect": {
      const t = +rx,
        arc = t ? `a${t},${t} 0 0 1 ` : "";
      return t
        ? `M${+x + t},${y} h${w - 2 * t} ${arc}${t},${t} v${h - 2 * t} ${arc}-${t},${t} h-${w - 2 * t} ${arc}-${t},-${t} v-${h - 2 * t} ${arc}${t},-${t}Z`
        : `M${x},${y}h${w}v${h}h-${w}Z`;
    }
    case "polygon":
    case "polyline":
      return "M" + points + (tag === "polygon" ? "Z" : "");
    default:
      throw Error(tag);
  }
};
for (const name of "Aperture Compass Shield Search Heart Grid2X2 Grid3X3 Columns2 CloudUpload SlidersHorizontal ChevronDown ChevronRight ChevronLeft FolderOpen Folder Plus X CircleCheck Ellipsis Calendar Bookmark Images MapPin Clock3 Play Video Camera Maximize2 CircleAlert Info Settings ShieldCheck ArrowUpRight HardDrive Wifi KeyRound UserRound LogOut RefreshCw Server Sparkles ArrowRight Check CheckCheck Image Lock Layers Film Cloud Smartphone QrCode ScanLine Sun Globe2 BookImage LibraryBig CircleUserRound Laptop ArrowLeft Minus CalendarDays Eye EyeOff LayoutGrid Album Trash2 Link2 ArrowUpFromLine UploadCloud RotateCcw House ListFilter CloudOff CloudAlert Share2 Download Minimize2 PictureInPicture2 FileText FolderPlus CloudDownload SquareCheckBig".split(
  " ",
)) {
  const body = lib[name][2]
    .map(
      (e) =>
        `<path android:pathData="${path(e)}" android:strokeWidth="1.8" android:strokeColor="#ffffff" android:strokeLineCap="round" android:strokeLineJoin="round" android:fillColor="#00000000"/>`,
    )
    .join("\n");
  fs.writeFileSync(
    "android/res/drawable/i_" + name.toLowerCase() + ".xml",
    `<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">\n${body}\n</vector>\n`,
  );
}
