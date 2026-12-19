// Synthetic test vectors only. Never use fixed IVs or salts in production.
const fs=require('fs'),c=require('crypto'),z=require('zlib'),raw=fs.readFileSync('example.json');
const hash=c.createHash('sha256').update(raw).digest('hex');
for(const tag of ['KGB2BE','KGB2BP','KGB2GE','KGB2GP']){
 let b=tag[4]==='B'?z.brotliCompressSync(raw):z.gzipSync(raw);
 if(tag.endsWith('E')){
 const salt=c.randomBytes(16),iv=c.randomBytes(12);
 const cipher=c.createCipheriv('aes-256-gcm',c.pbkdf2Sync('Karnegar-1234',salt,600000,32,'sha256'),iv);
 cipher.setAAD(Buffer.from(tag+':'+hash));
 b=Buffer.concat([salt,iv,cipher.update(b),cipher.final(),cipher.getAuthTag()]);
 }
 const n=Math.ceil(b.length/720);
 fs.writeFileSync(tag+'.txt',Array.from({length:n},(_,i)=>[tag,hash,i+1,n,b.subarray(i*720,(i+1)*720).toString('base64url')].join(':')).join('\n'));
}
