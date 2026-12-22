const lib = require("lucide"),
  fs = require("node:fs");
const icons = {};
for (const name of "Cloud CloudUpload CloudDownload Files Folder FolderOpen FolderPlus FolderInput Star Image Images Film Music FileText File Archive Trash2 Trash RotateCcw Clock3 Users UserPlus UserRound Settings LogOut ChevronRight ChevronLeft ChevronDown X Plus Search Grid2X2 List Ellipsis MoreHorizontal ArrowUpDown Check CircleCheck CircleAlert HardDrive Laptop Smartphone Upload Download Share2 Pencil Info Eye EyeOff ArrowLeft ArrowRight ArrowUpRight Menu RefreshCw Play Pause Headphones Clipboard Copy ShieldCheck LockKeyhole Camera Monitor PlayCircle Server House Wifi ExternalLink FolderHeart Album Heart Compass PanelLeft LayoutDashboard GalleryHorizontalEnd Map MapPin Grid3X3 LayoutGrid Columns3 Lock LockOpen Shield CheckCheck Database Activity Terminal Radio SlidersHorizontal CircleUserRound Globe PanelsTopLeft Calendar Clock Hash ImagePlus Maximize2 Minimize2 ZoomIn ZoomOut Layers Package Scan SearchCheck ImageOff Link2 KeyRound Tag MoveHorizontal CheckSquare Square ArrowDown MoreVertical Timer Aperture Command Sun Moon ListFilter CircleHelp PlusCircle Route LifeBuoy CircleDot FolderClosed FileArchive Gauge ImageUp Expand Gauge TreePalm Sparkles CloudCog".split(
  " ",
)) {
  const [, , elements] = lib[name];
  icons[name] = elements
    .map(
      ([tag, attrs]) =>
        "<" +
        tag +
        " " +
        Object.entries(attrs)
          .filter(([k]) => k !== "key")
          .map(([k, v]) => k + '="' + v + '"')
          .join(" ") +
        "/>",
    )
    .join("");
}
fs.writeFileSync(
  "web/icons.js",
  "const icons=" + JSON.stringify(icons) + ";\n",
);


