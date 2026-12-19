const {gzipSync}=require("node:zlib"),{createHash}=require("node:crypto");
function frames(file) {
  if (!Buffer.isBuffer(file)||file.length>8388608) throw Error("Invalid input");
  JSON.parse(file.toString("utf8").replace(/^\uFEFF/,""));
  const id=createHash("sha256").update(file).digest("hex"),zip=gzipSync(file),n=Math.ceil(zip.length/720);
  if(n>4096)throw Error("Too many frames");
  return Array.from({length:n},(_,i)=>["KGD1",id,i+1,n,zip.subarray(720*i,720*i+720).toString("base64url")].join(":"));
}
module.exports=frames;
if(require.main===module)console.log(frames(require("node:fs").readFileSync(process.argv[2])).join("\n"));
