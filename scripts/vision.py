"""Local, offline photo features. A private stdin/stdout protocol keeps paths out of shell commands."""
import sys,json,os
from pathlib import Path
import cv2, numpy as np, onnxruntime as ort
from PIL import Image, ImageOps
from tokenizers import Tokenizer

root=Path(sys.argv[1])
os.environ["TOKENIZERS_PARALLELISM"]="false"
cv2.setNumThreads(2)
options=ort.SessionOptions()
options.intra_op_num_threads=2
options.inter_op_num_threads=1
clip=ort.InferenceSession(str(root/"clip.onnx"),sess_options=options,providers=["CPUExecutionProvider"])
tokens=Tokenizer.from_file(str(root/"tokenizer.json"))
tokens.enable_truncation(max_length=52)
tokens.enable_padding(pad_id=0)
def unit(v):
    return v/max(float(np.linalg.norm(v)),1e-8)
def embed(texts,image=None):
    ids=tokens.encode_batch(texts)
    pixels=np.zeros((1,3,224,224),np.float32)
    if image is not None:
        rgb=np.float32(image.resize((224,224),Image.Resampling.BICUBIC))/255.
        rgb=(rgb-np.float32([.48145466,.4578275,.40821073]))/np.float32([.26862954,.26130258,.27577711])
        pixels[0]=rgb.transpose(2,0,1)
    out=clip.run(["image_embeds" if image is not None else "text_embeds"],{
        "pixel_values":pixels,
        "input_ids":np.int64([e.ids for e in ids]),
        "attention_mask":np.int64([e.attention_mask for e in ids]),
    })[0]
    return np.stack([unit(x) for x in out])
def read(path):
    if path.lower().endswith((".heic",".heif",".hif",".avif")):
        import pillow_heif
        pillow_heif.register_heif_opener()
    if path.lower().endswith((".dng",".raw",".arw",".nef",".cr2",".cr3",".raf",".rw2",".orf",".pef",".srw")):
        import rawpy
        with rawpy.imread(path) as raw:
            if raw.sizes.raw_width*raw.sizes.raw_height>110000000:raise ValueError("image size")
            img=Image.fromarray(raw.postprocess(half_size=True,use_camera_wb=True))
    else:
        img=Image.open(path)
        if img.width*img.height>110000000:raise ValueError("image size")
        img.draft("RGB",(1800,1800))
        img=ImageOps.exif_transpose(img).convert("RGB")
    img.thumbnail((1800,1800),Image.Resampling.LANCZOS)
    return img
CATEGORIES={"风景":"自然风景，雪山森林大海或天空","美食":"餐桌上的美食饮料","宠物":"可爱的猫狗宠物","花草":"花卉植物特写","截图":"手机应用程序或电脑屏幕截图","文档":"纸质文件、发票或书本上的文字","城市":"城市建筑和街景","人物":"人物肖像或合影","其他":"生活中的日常物品"}
def assess(img,bgr,features,text,faces):
    gray=cv2.cvtColor(bgr,cv2.COLOR_BGR2GRAY)
    tiny=cv2.resize(gray,(9,8),interpolation=cv2.INTER_AREA)
    bits=np.packbits(tiny[:,1:]>tiny[:,:-1]).tobytes()
    color=cv2.resize(bgr,(2,2),interpolation=cv2.INTER_AREA).flatten().tolist()
    small=cv2.resize(gray,(384,384),interpolation=cv2.INTER_AREA)
    clarity=float(cv2.Laplacian(small,cv2.CV_32F).var())
    clipping=float(((small<10)|(small>245)).mean())
    score=round(50*min(1.,np.log1p(clarity)/8)+30*min(1.,img.width*img.height/2500000)+20*(1.-clipping),1)
    match=categories@features
    label=list(CATEGORIES)[int(np.argmax(match))]
    if faces:label="人物"
    elif len(text)>45 and label not in ("截图","文档"):label="文档"
    return {"signature":bits.hex(),"color":color,"quality":score,"category":label,"aspect":round(img.width/img.height,3),"sharpness":round(clarity,2)}
def init():
    global detect,identify,ocr,categories
    categories=embed(list(CATEGORIES.values()))
    from rapidocr_onnxruntime import RapidOCR
    detect=cv2.FaceDetectorYN.create(str(root/"yunet.onnx"),"",(640,640),0.82,0.3,100)
    identify=cv2.FaceRecognizerSF.create(str(root/"sface.onnx"),"")
    ocr=RapidOCR(intra_op_num_threads=2,inter_op_num_threads=1,print_verbose=False)
def analyze(path):
    img=read(path)
    features=embed(["照片"],img)[0]
    rgb=np.array(img)
    bgr=cv2.cvtColor(rgb,cv2.COLOR_RGB2BGR)
    result,_=ocr(bgr)
    text=" ".join(row[1] for row in result or [] if row[2]>=0.55)[:8000]
    scale=min(1.,960/max(img.size))
    small=cv2.resize(bgr,None,fx=scale,fy=scale) if scale<1 else bgr
    h,w=small.shape[:2]
    detect.setInputSize((w,h))
    rows=detect.detect(small)[1]
    faces=[]
    if rows is not None:
        for row in rows[:32]:
            if min(row[2:4])<24:continue
            sample=identify.alignCrop(small,row)
            vec=unit(identify.feature(sample).flatten())
            faces.append({"vector":vec.tolist(),"rect":[float(row[i])/[w,h,w,h][i] for i in range(4)]})
    return {"text":text,"vector":features.tolist(),"faces":faces,"metrics":assess(img,bgr,features,text,faces)}
if __name__=="__main__":
    if sys.argv[2]=="scan":init()
    for raw in sys.stdin.buffer:
        try:
            item=json.loads(raw)
            result=analyze(item["path"]) if "path" in item else {"vector":embed([item["query"]])[0].tolist()}
            print(json.dumps(result,ensure_ascii=True,allow_nan=False),flush=True)
        except Exception as exc:
            print(json.dumps({"error":type(exc).__name__}),flush=True)

