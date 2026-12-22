import subprocess, sys, pathlib
zig = pathlib.Path(__file__).resolve().parents[1]/".buildtools"/"ziglang"/"zig.exe"
sys.exit(subprocess.call([str(zig),"cc","-target",sys.argv[1]]+[s for s in sys.argv[2:] if not s.startswith("--target=")]))
