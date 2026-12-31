// Uso: node parchear.mjs TuDrastic.apk   (Node.js 18 o superior)
// Usa el mismo codigo, parche y firma que la pagina: el APK sale identico.
import fs from 'fs';
import path from 'path';
import {webcrypto} from 'crypto';
import {createRequire} from 'module';
import {fileURLToPath} from 'url';
globalThis.crypto ??= webcrypto;
const aqui=path.dirname(fileURLToPath(import.meta.url));
const leer=n=>fs.readFileSync(path.join(aqui,n));
try{
  const apk=process.argv[2];
  if(!apk)throw new Error('Falta el APK. Uso: node parchear.mjs TuDrastic.apk');
  const v=fs.existsSync(path.join(aqui,'firma64.json'))?64:32;
  const pako=createRequire(import.meta.url)(path.join(aqui,'pako_deflate.min.js'));
  const M=new Function('pako',leer('apk.js')+';return{aplicar,firmante}')(pako);
  console.log(`Creando la version de ${v} bits, espera...`);
  const out=await M.aplicar(new Uint8Array(fs.readFileSync(apk)),new Uint8Array(leer(v===64?'parche.bin':'parche32.bin')),M.firmante(JSON.parse(leer(`firma${v}.json`))));
  const version=JSON.parse(leer('version.json')).version.split('-')[0];
  const nombre=`DraStic+_${version}-${v}bits - BETA (unofficial) - mod by ぐ manuel ゞ.apk`;
  fs.writeFileSync(path.join(path.dirname(path.resolve(apk)),nombre),out);
  console.log('Listo:',nombre,'(junto a tu APK)');
}catch(e){console.error('Error:',e.message);process.exitCode=1}
