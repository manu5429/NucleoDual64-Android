// Uso: node tools/firmar.mjs TuDrastic.apk /ruta/privada/clave-publicacion.json [carpeta_salida]
// Firma en TU computadora y deja en web/ solo las firmas. La clave nunca se sube.
import fs from 'fs';
import {createRequire} from 'module';
import {fileURLToPath} from 'url';
import path from 'path';
const web=path.join(path.dirname(fileURLToPath(import.meta.url)),'..','web');
const pako=createRequire(import.meta.url)(path.join(web,'pako_deflate.min.js'));
const M=new Function('pako',fs.readFileSync(path.join(web,'apk.js'),'utf8')+';return{aplicar,crearClave,RSA,hex,sha}')(pako);
const[apk,ruta,salida]=process.argv.slice(2);
if(!apk||!ruta)throw new Error('Uso: node tools/firmar.mjs TuDrastic.apk clave.json [salida]');
if(!fs.existsSync(ruta)){
  fs.writeFileSync(ruta,JSON.stringify(await M.crearClave()),{mode:0o600,flag:'wx'});
  console.log('Clave nueva en',ruta,'- guarda una copia y no la subas.');
}
const k=JSON.parse(fs.readFileSync(ruta,'utf8'));
for(const[v,parche]of[[32,'parche32.bin'],[64,'parche.bin']]){
  const firmas={};
  const clave={cert:k.cert,spki:k.spki,firmar:async(d,hash)=>{
    const key=await crypto.subtle.importKey('jwk',{...k.jwk,alg:hash==='SHA-1'?'RS1':'RS256'},{name:M.RSA.name,hash},false,['sign']);
    const s=new Uint8Array(await crypto.subtle.sign(M.RSA.name,key,d));
    firmas[M.hex(await M.sha(d))]=M.hex(s);return s;
  }};
  const out=await M.aplicar(new Uint8Array(fs.readFileSync(apk)),new Uint8Array(fs.readFileSync(path.join(web,parche))),clave);
  fs.writeFileSync(path.join(web,`firma${v}.json`),JSON.stringify({cert:k.cert,spki:k.spki,firmas}));
  if(salida)fs.writeFileSync(path.join(salida,`web${v}.apk`),out);
  console.log(v,'bits firmado. SHA-256 del APK:',M.hex(await M.sha(out)));
}
