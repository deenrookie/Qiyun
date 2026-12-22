import "vidstack/player";
import "vidstack/player/ui";
import "vidstack/player/layouts/default";
import "vidstack/player/styles/default/theme.css";
import "vidstack/player/styles/default/layouts/video.css";

const translations = {
  Announcements: "语音提示",
  Accessibility: "辅助功能",
  Audio: "音频",
  Auto: "自动",
  Boost: "增强",
  Captions: "字幕",
  "Caption Styles": "字幕样式",
  "Captions look like this": "字幕预览",
  Chapters: "章节",
  "Closed-Captions Off": "关闭字幕",
  "Closed-Captions On": "打开字幕",
  Connected: "已连接",
  Continue: "继续",
  Connecting: "正在连接",
  Default: "默认",
  Disabled: "禁用",
  Disconnected: "已断开",
  "Display Background": "显示背景",
  Download: "下载",
  "Enter Fullscreen": "进入全屏",
  "Exit Fullscreen": "退出全屏",
  "Enter PiP": "进入画中画",
  "Exit PiP": "退出画中画",
  Font: "字体",
  Family: "字体系列",
  Fullscreen: "全屏",
  "Keyboard Animations": "键盘操作提示",
  LIVE: "直播",
  Loop: "循环播放",
  Mute: "静音",
  Normal: "正常",
  Off: "关",
  Pause: "暂停",
  Play: "播放",
  Playback: "播放",
  PiP: "画中画",
  Quality: "画质",
  Replay: "重播",
  Reset: "重置",
  "Seek Backward": "快退",
  "Seek Forward": "快进",
  Seek: "跳转",
  Settings: "设置",
  "Skip To Live": "返回直播",
  Speed: "倍速",
  Size: "大小",
  Color: "颜色",
  Opacity: "不透明度",
  Shadow: "阴影",
  Text: "文字",
  "Text Background": "文字背景",
  Track: "音轨",
  Unmute: "取消静音",
  Volume: "音量",
};

export function mount(screen, src, name, onError) {
  const player = document.createElement("media-player");
  const provider = document.createElement("media-provider");
  const layout = document.createElement("media-video-layout");
  const type =
    { webm: "video/webm", mov: "video/quicktime", mkv: "video/x-matroska" }[
      name.split(".").pop().toLowerCase()
    ] || "video/mp4";
  Object.assign(player, {
    title: name,
    viewType: "video",
    playsInline: true,
    fullscreenOrientation:
      matchMedia("(pointer: coarse)").matches && window.screen.orientation?.lock
        ? "landscape"
        : "none",
    autoPlay: true,
    keyTarget: "player",
  });
  if (document.documentElement.lang.startsWith("zh")) layout.translations = translations;
  // Keep popovers inside the modal top layer.
  layout.menuContainer = screen;
  player.append(provider, layout);
  screen.replaceChildren(player);
  player.addEventListener("error", onError, { once: true });
  player.src = { src, type };
  player.focus({ preventScroll: true });
}
