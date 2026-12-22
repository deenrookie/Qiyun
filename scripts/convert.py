"""Invoked only by the local server, with trusted script, mode and output paths."""
import sys
import os
from pathlib import Path

def convert(kind,source,dest):
    from PIL import Image,ImageOps
    Image.MAX_IMAGE_PIXELS=110_000_000
    limit=420 if kind=="small" else 4096
    if source.lower().endswith((".heic",".heif",".hif",".avif")):
        import pillow_heif
        pillow_heif.register_heif_opener()
        img=Image.open(source)
        if img.width*img.height>Image.MAX_IMAGE_PIXELS:
            raise ValueError("image too large")
        img=ImageOps.exif_transpose(img)
    else:
        import rawpy
        with rawpy.imread(source) as raw:
            if raw.sizes.raw_width*raw.sizes.raw_height>Image.MAX_IMAGE_PIXELS:
                raise ValueError("image too large")
            img=Image.fromarray(raw.postprocess(half_size=kind=="small",use_camera_wb=True,output_bps=8))
    img.thumbnail((limit,limit),Image.Resampling.LANCZOS)
    img.convert("RGB").save(dest,format="JPEG",quality=87 if kind=="small" else 92,exif=b"")

if __name__=="__main__":
    if sys.argv[1]=="ffmpeg":
        import imageio_ffmpeg
        print(imageio_ffmpeg.get_ffmpeg_exe())
    else:
        convert(*sys.argv[1:4])
