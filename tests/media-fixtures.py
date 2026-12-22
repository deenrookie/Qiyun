"""Create original, small reproducible codec fixtures. Requires the optional media environment and tifffile."""
from pathlib import Path
import subprocess,sys
from PIL import Image
import imageio_ffmpeg, pillow_heif, numpy as np, tifffile
dest=Path(sys.argv[1])
dest.mkdir(parents=True,exist_ok=True)
photo=Image.open("web/cover.jpg").convert("RGB")
photo.thumbnail((640,480))
pillow_heif.from_pillow(photo).save(dest/"cloud.heic")
photo.save(dest/"pair.jpg")
subprocess.run([imageio_ffmpeg.get_ffmpeg_exe(),"-loglevel","error","-y","-f","lavfi","-i","testsrc2=size=640x360:rate=24","-f","lavfi","-i","sine=frequency=550:sample_rate=44100","-t","8","-c:v","libx264","-threads","2","-pix_fmt","yuv420p","-c:a","aac","-movflags","+faststart",str(dest/"pair.mov")],check=True)
jpg=(dest/"pair.jpg").read_bytes()
movie=(dest/"pair.mov").read_bytes()
tag=b'http://ns.adobe.com/xap/1.0/\x00<x:xmpmeta Camera:MotionPhoto="1" />'
(dest/"motion.jpg").write_bytes(jpg[:2]+b"\xff\xe1"+(len(tag)+2).to_bytes(2,"big")+tag+jpg[2:]+movie)
arr=np.asarray(photo.resize((512,384)),dtype=np.uint16)*250
raw=arr[:,:,1].copy()
raw[::2,::2]=arr[::2,::2,0]
raw[1::2,1::2]=arr[1::2,1::2,2]
tags=[(50706,"B",4,(1,4,0,0),False),(50707,"B",4,(1,1,0,0),False),(50708,"s",0,"Qiyun Camera",False),(271,"s",0,"Qiyun",False),(272,"s",0,"TestCam",False),(33421,"H",2,(2,2),False),(33422,"B",4,(0,1,1,2),False),(50717,"I",1,65535,False),(50721,"2i",9,(1,1,0,1,0,1,0,1,1,1,0,1,0,1,0,1,1,1),False),(50778,"H",1,21,False)]
tifffile.imwrite(dest/"raw.dng",raw,photometric=32803,extratags=tags,metadata=None)
