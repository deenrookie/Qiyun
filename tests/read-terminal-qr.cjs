// Pipe tests/first-pair.py here. Never print grants or raw QR data.
const jsQR = require("jsqr");
const pixels = require("fs").readFileSync(0, "utf8").trim();
const n = Math.sqrt(pixels.length);
if(!Number.isInteger(n) || n<21) throw Error("Invalid terminal dimensions");
const size=n*6;
const data = new Uint8ClampedArray(size*size*4).fill(255);
for(let y=0;y<size;y++) for(let x=0;x<size;x++){
  if(pixels[Math.floor(y/6)*n+Math.floor(x/6)]==="1"){
    const i=(y*size+x)*4;
    data.fill(0,i,i+3);
  }
}
if(!/^QY1\|https:\/\/test\.example\|[a-f0-9]{64}$/.test(jsQR(data,size,size)?.data)) throw Error("Invalid first QR");
console.log("First-start terminal QR decoded. No repeat on restart.");
