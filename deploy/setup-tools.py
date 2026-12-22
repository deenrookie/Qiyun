"""Install optional 栖云 media tools beside the deployment, isolated from system Python."""
from pathlib import Path
import os, subprocess, sys, venv

root=Path(__file__).resolve().parent
env=root/".qiyun-tools"
python=env/("Scripts/python.exe" if os.name=="nt" else "bin/python")
if not python.exists():
    venv.EnvBuilder(with_pip=True).create(env)
media=["pillow>=11","pillow-heif>=0.20","rawpy>=0.24","imageio-ffmpeg>=0.6"]
subprocess.run([str(python),"-m","pip","install",*media],check=True)
subprocess.run([str(python),"-I","-c","import PIL,pillow_heif,rawpy,imageio_ffmpeg;print(imageio_ffmpeg.get_ffmpeg_exe())"],check=True)
print("QIYUN_PYTHON="+str(python))
print("Windows users can now run Start.cmd.")

if "--ai" in sys.argv:
    import hashlib, urllib.request, shutil
    subprocess.run([str(python),"-m","pip","install","onnxruntime>=1.20","rapidocr_onnxruntime==1.4.4","opencv-python==4.13.0.92","tokenizers==0.21.4"],check=True)
    base="https://huggingface.co/Xenova/chinese-clip-vit-base-patch16/resolve/f26904860903e70e050b8f48255e5f48401816e9/"
    cv="https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models/"
    packages={
        "yunet.onnx":(cv+"face_detection_yunet/face_detection_yunet_2023mar.onnx","8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"),
        "sface.onnx":(cv+"face_recognition_sface/face_recognition_sface_2021dec.onnx","0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79"),
        "clip.onnx":(base+"onnx/model_quantized.onnx","a2c2849329eafb24100acec5a9421a39f8cb445296444c5c98855b69e5e7a751"),
        "tokenizer.json":(base+"tokenizer.json","7dfbf1966ebf99d471c3796e9b457329d2b2182b817e144f1e904b957745c839"),
    }
    folder=env/"models"
    folder.mkdir(exist_ok=True)
    for name,(url,checksum) in packages.items():
        path=folder/name
        if path.exists() and hashlib.sha256(path.read_bytes()).hexdigest()==checksum:
            continue
        print("Downloading",name)
        tmp=path.with_suffix(".part")
        with urllib.request.urlopen(url,timeout=90) as src,tmp.open("wb") as dst:
            shutil.copyfileobj(src,dst)
        if hashlib.sha256(tmp.read_bytes()).hexdigest()!=checksum:
            raise ValueError("Unexpected model checksum for "+name)
        tmp.replace(path)
    subprocess.run([str(python),"-I","-c","import cv2,onnxruntime,tokenizers;from rapidocr_onnxruntime import RapidOCR"],check=True)
    print("QIYUN_MODELS="+str(folder))
