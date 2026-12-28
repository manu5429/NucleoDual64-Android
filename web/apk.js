const te=new TextEncoder();
const cat=(...a)=>{const o=new Uint8Array(a.reduce((n,x)=>n+x.length,0));let p=0;for(const x of a){o.set(x,p);p+=x.length}return o};
const unir=a=>{const o=new Uint8Array(a.reduce((n,x)=>n+x.length,0));let p=0;for(const x of a){o.set(x,p);p+=x.length}return o};
const u16=n=>new Uint8Array([n,n>>8]), u32=n=>new Uint8Array([n,n>>8,n>>16,n>>24]), u64=n=>cat(u32(n),u32(0));
const lp=(...a)=>{const b=cat(...a);return cat(u32(b.length),b)};
const sha=async b=>new Uint8Array(await crypto.subtle.digest('SHA-256',b));
const hex=b=>[...b].map(x=>x.toString(16).padStart(2,'0')).join('');
const pipe=async(b,s)=>new Uint8Array(await new Response(new Blob([b]).stream().pipeThrough(s)).arrayBuffer());
const T=(()=>{const t=new Uint32Array(256);for(let i=0;i<256;i++){let c=i;for(let k=0;k<8;k++)c=c&1?0xedb88320^(c>>>1):c>>>1;t[i]=c}return t})();
const crc=b=>{let c=-1;for(let i=0;i<b.length;i++)c=T[(c^b[i])&255]^(c>>>8);return(c^-1)>>>0};

async function leerZip(z){
  const v=new DataView(z.buffer,z.byteOffset,z.length);let e=z.length-22;
  while(v.getUint32(e,true)!==0x06054b50)e--;
  let p=v.getUint32(e+16,true);const out=[];
  for(let i=v.getUint16(e+10,true);i>0;i--){
    const m=v.getUint16(p+10,true),cs=v.getUint32(p+20,true),nl=v.getUint16(p+28,true),lo=v.getUint32(p+42,true);
    const n=new TextDecoder().decode(z.subarray(p+46,p+46+nl));
    const s=lo+30+v.getUint16(lo+26,true)+v.getUint16(lo+28,true),raw=z.subarray(s,s+cs);
    out.push({n,d:m?await pipe(raw,new DecompressionStream('deflate-raw')):raw});
    p+=46+nl+v.getUint16(p+30,true)+v.getUint16(p+32,true);
  }
  return out;
}
const der=(tag,...a)=>{const b=cat(...a),n=b.length;const l=n<128?[n]:n<256?[0x81,n]:[0x82,n>>8,n&255];return cat(new Uint8Array([tag,...l]),b)};
const un=h=>new Uint8Array(h.match(/../g).map(x=>parseInt(x,16)));
const RSA={name:'RSASSA-PKCS1-v1_5',hash:'SHA-256',modulusLength:2048,publicExponent:new Uint8Array([1,0,1])};
async function crearClave(){
  const k=await crypto.subtle.generateKey(RSA,true,['sign','verify']);
  const spki=new Uint8Array(await crypto.subtle.exportKey('spki',k.publicKey));
  const alg=un('300d06092a864886f70d01010b0500');
  const name=der(0x30,der(0x31,der(0x30,un('0603550403'),der(0x0c,te.encode('Mi copia')))));
  const tbs=der(0x30,un('020101'),alg,name,der(0x30,der(0x17,te.encode('200101000000Z')),der(0x17,te.encode('491231235959Z'))),name,spki);
  const s=new Uint8Array(await crypto.subtle.sign(RSA.name,k.privateKey,tbs));
  const cert=der(0x30,tbs,alg,der(0x03,new Uint8Array([0]),s));
  return{jwk:await crypto.subtle.exportKey('jwk',k.privateKey),spki:hex(spki),cert:hex(cert)};
}
async function firmar(body,cd,n,clave){
  const eocd=cat(u32(0x06054b50),u32(0),u16(n),u16(n),u32(cd.length),u32(body.length),u16(0));
  const ds=[];
  for(const s of[body,cd,eocd])for(let p=0;p<s.length;p+=1048576){const c=s.subarray(p,p+1048576);ds.push(await sha(cat(new Uint8Array([0xa5]),u32(c.length),c)))}
  const top=await sha(cat(new Uint8Array([0x5a]),u32(ds.length),...ds));
  const signed=cat(lp(lp(u32(0x103),lp(top))),lp(lp(un(clave.cert))),lp());
  const sg=await clave.firmar(signed,'SHA-256');
  const val=lp(lp(lp(signed),lp(lp(u32(0x103),lp(sg))),lp(un(clave.spki))));
  const pair=cat(u64(val.length+4),u32(0x7109871a),val);
  const block=cat(u64(pair.length+24),pair,u64(pair.length+24),te.encode('APK Sig Block 42'));
  new DataView(eocd.buffer).setUint32(16,body.length+block.length,true);
  return cat(body,block,cd,eocd);
}
// Graficos del menu: se calculan desde tu APK; el parche solo trae los pixeles que cambian.
const be=n=>new Uint8Array([n>>>24,n>>>16,n>>>8,n]);
async function pngConCambios(png,cambios){
  const v=new DataView(png.buffer,png.byteOffset,png.length),idat=[];
  let p=8,w,h,color,pal,trns=new Uint8Array(0);
  while(p<png.length){
    const n=v.getUint32(p),t=String.fromCharCode(...png.subarray(p+4,p+8)),c=png.subarray(p+8,p+8+n);
    if(t==='IHDR'){w=v.getUint32(p+8);h=v.getUint32(p+12);color=c[9];if(c[8]!==8||c[12])throw new Error('PNG no soportado.')}
    else if(t==='IDAT')idat.push(c);else if(t==='PLTE')pal=c;else if(t==='tRNS')trns=c;
    p+=12+n;
  }
  const k={0:1,2:3,3:1,4:2,6:4}[color],paso=w*k;
  const crudo=await pipe(cat(...idat),new DecompressionStream('deflate'));
  const s=new Uint8Array(h*paso);
  for(let y=0;y<h;y++){
    const f=crudo[y*(paso+1)];
    for(let i=0;i<paso;i++){
      const o=y*paso+i,a=i>=k?s[o-k]:0,b=y?s[o-paso]:0,c=y&&i>=k?s[o-paso-k]:0;
      let q=0;
      if(f===1)q=a;else if(f===2)q=b;else if(f===3)q=(a+b)>>1;
      else if(f===4){const m=a+b-c,pa=Math.abs(m-a),pb=Math.abs(m-b),pc=Math.abs(m-c);q=pa<=pb&&pa<=pc?a:pb<=pc?b:c}
      s[o]=crudo[y*(paso+1)+1+i]+q;
    }
  }
  const x=await pipe(cambios,new DecompressionStream('deflate'));
  const filas=new Uint8Array(h*(w*4+1));
  for(let j=0;j<w*h;j++){
    const i=j*k,g=s[i];
    const px=color===6?s.subarray(i,i+4):color===2?[g,s[i+1],s[i+2],255]:color===0?[g,g,g,255]:color===4?[g,g,g,s[i+1]]:[pal[3*g],pal[3*g+1],pal[3*g+2],g<trns.length?trns[g]:255];
    const o=j*4+Math.floor(j/w)+1;
    for(let c=0;c<4;c++)filas[o+c]=px[c]^x[j*4+c];
  }
  // PNG sin comprimir: da los mismos bytes en cualquier navegador; el APK lo comprime despues.
  const z=[new Uint8Array([0x78,1])];
  for(let i=0;i<filas.length;i+=65535){
    const c=filas.subarray(i,i+65535);
    z.push(new Uint8Array([i+65535>=filas.length?1:0]),u16(c.length),u16(~c.length),c);
  }
  let a=1,b=0;for(const y of filas){a=(a+y)%65521;b=(b+a)%65521}
  z.push(be(((b<<16)|a)>>>0));
  const trozo=(t,c)=>{const d=cat(te.encode(t),c);return cat(be(c.length),d,be(crc(d)))};
  return cat(new Uint8Array([137,80,78,71,13,10,26,10]),trozo('IHDR',cat(be(w),be(h),new Uint8Array([8,6,0,0,0]))),trozo('IDAT',cat(...z)),trozo('IEND',new Uint8Array(0)));
}
// Iconos de Ayuda (32 bits): los apunta en la tabla de recursos de tu APK, sin traer la tabla en el parche.
function agregarRecursos(a,res){
  const g=(b,o)=>new DataView(b.buffer,b.byteOffset,b.length).getUint32(o,true);
  const s=(b,o,v)=>new DataView(b.buffer,b.byteOffset,b.length).setUint32(o,v,true);
  const trozos=(b,o,fin)=>{const r=[];while(o<fin){const n=g(b,o+4);r.push(b.slice(o,o+n));o+=n}return r};
  const cadenas=(p,nuevas)=>{ // agrega textos al final de un grupo de cadenas UTF-8 sin estilos
    const n=g(p,8),ini=g(p,20),fl=g(p,16);
    if(g(p,12)||!(fl&256))throw new Error('Tabla de recursos no esperada.');
    const datos=p.subarray(ini),mas=nuevas.map(t=>{const e=te.encode(t);return cat(new Uint8Array([t.length,e.length]),e,new Uint8Array(1))});
    const off=new Uint8Array(4*nuevas.length);let q=datos.length;
    mas.forEach((m,i)=>{s(off,4*i,q);q+=m.length});
    const o=cat(p.subarray(0,28+4*n),off,datos,...mas,new Uint8Array((4-q%4)%4));
    s(o,4,o.length);s(o,8,n+nuevas.length);s(o,16,fl&~1);s(o,20,ini+off.length);
    return{o,n};
  };
  const tabla=trozos(a,12,a.length),iGlobal=tabla.findIndex(c=>c[0]===1),iPaq=tabla.findIndex(c=>c[0]===0&&c[1]===2);
  const rutas=cadenas(tabla[iGlobal],res.lista.map(x=>x[1]));tabla[iGlobal]=rutas.o;
  const paq=tabla[iPaq],hs=paq[2]|paq[3]<<8,partes=trozos(paq,hs,paq.length),posClaves=g(paq,276);
  let p=hs,iClaves=-1;partes.forEach((c,i)=>{if(p===posClaves)iClaves=i;p+=c.length});
  const claves=cadenas(partes[iClaves],res.lista.map(x=>x[0]));partes[iClaves]=claves.o;
  const n=res.lista.length,puestos=new Set();
  for(let i=0;i<partes.length;i++){
    const c=partes[i];
    if(c[1]!==2||(c[0]!==1&&c[0]!==2)||c[8]!==res.tipo)continue;
    if(c[0]===2){ // typeSpec
      if(g(c,12)!==res.base)throw new Error('Tabla de recursos no esperada.');
      const o=cat(c,new Uint8Array(4*n));s(o,4,o.length);s(o,12,res.base+n);partes[i]=o;continue;
    }
    const cab=c[2]|c[3]<<8,num=g(c,12),ini=g(c,16),cfg=c.subarray(20,cab);
    if(c[9]||num!==res.base)throw new Error('Tabla de recursos no esperada.');
    // densidad en los bytes 14-15 de la configuracion; el resto (salvo tamano y version SDK) en cero
    const dens=cfg[14]|cfg[15]<<8,simple=cfg.every((v,j)=>j<4||j===14||j===15||j===24||j===25||!v);
    const off=new Uint8Array(4*n),ent=[];let q=c.length-ini;
    res.lista.forEach(([,,d],j)=>{
      if(!simple||d!==dens||puestos.has(j)){s(off,4*j,0xffffffff);return}
      puestos.add(j);s(off,4*j,q);q+=16;
      const e=new Uint8Array(16);e[0]=8;s(e,4,claves.n+j);e[8]=8;e[11]=3;s(e,12,rutas.n+j);ent.push(e);
    });
    const o=cat(c.subarray(0,cab+4*num),off,c.subarray(cab+4*num),...ent);
    s(o,4,o.length);s(o,12,num+n);s(o,16,ini+4*n);partes[i]=o;
  }
  if(puestos.size!==n)throw new Error('No se pudieron agregar los iconos.');
  const np=cat(paq.subarray(0,hs),...partes);s(np,4,np.length);tabla[iPaq]=np;
  const fin=cat(a.subarray(0,12),...tabla);s(fin,4,fin.length);return fin;
}
// Nombre de version dentro del codigo: mismo largo, y se recalculan la firma SHA-1 y la suma del dex.
async function cambiarTextos(d,cambios){
  const o=d.slice();
  for(const[a,b]of cambios){
    const x=te.encode(a),y=te.encode(b);let veces=0;
    if(x.length!==y.length)throw new Error('Texto de otro largo.');
    for(let i=o.indexOf(x[0]);i>=0;i=o.indexOf(x[0],i+1))
      if(o[i-1]===x.length&&o[i+x.length]===0&&x.every((c,j)=>o[i+j]===c)){o.set(y,i);veces++}
    if(veces!==1)throw new Error('No se pudo cambiar la version.');
  }
  o.set(new Uint8Array(await crypto.subtle.digest('SHA-1',o.subarray(32))),12);
  let p=1,q=0;for(let i=12;i<o.length;i++){p=(p+o[i])%65521;q=(q+p)%65521}
  new DataView(o.buffer).setUint32(8,((q<<16)|p)>>>0,true);
  return o;
}
// Firma v1 (JAR): Android 4 a 6 no entiende la v2. Usa SHA-1, que es lo que admiten esas versiones.
async function firmaV1(resumenes,clave){
  const h1=async b=>btoa(String.fromCharCode(...new Uint8Array(await crypto.subtle.digest('SHA-1',b))));
  const linea=s=>{const b=te.encode(s),r=[b.subarray(0,70)];for(let i=70;i<b.length;i+=69)r.push(te.encode('\r\n '),b.subarray(i,i+69));return cat(...r,te.encode('\r\n'))};
  const fin=te.encode('\r\n'),mf=[cat(linea('Manifest-Version: 1.0'),fin)],sf=[];
  for(const[n,h]of resumenes){
    const s=cat(linea('Name: '+n),linea('SHA1-Digest: '+h),fin);mf.push(s);
    sf.push(cat(linea('Name: '+n),linea('SHA1-Digest: '+await h1(s)),fin));
  }
  const manifest=unir(mf);
  const firmado=unir([cat(linea('Signature-Version: 1.0'),linea('SHA1-Digest-Manifest: '+await h1(manifest)),linea('X-Android-APK-Signed: 2'),fin),...sf]);
  const sg=await clave.firmar(firmado,'SHA-1');
  // PKCS#7: el emisor y el numero de serie se copian del certificado.
  const cert=un(clave.cert);
  const leer=p=>{let n=cert[p+1],c=2;if(n&128){const k=n&127;n=0;for(let i=0;i<k;i++)n=n*256+cert[p+2+i];c+=k}return{ini:p+c,fin:p+c+n}};
  let p=leer(leer(0).ini).ini;if(cert[p]===0xa0)p=leer(p).fin;
  const serie=cert.subarray(p,leer(p).fin);p=leer(leer(p).fin).fin;
  const emisor=cert.subarray(p,leer(p).fin);
  const uno=un('020101'),sha1=un('300906052b0e03021a0500'),rsa=un('300d06092a864886f70d0101010500');
  const info=der(0x30,uno,der(0x30,emisor,serie),sha1,rsa,der(0x04,sg));
  const datos=der(0x30,uno,der(0x31,sha1),der(0x30,un('06092a864886f70d010701')),der(0xa0,cert),der(0x31,info));
  const p7=der(0x30,un('06092a864886f70d010702'),der(0xa0,datos));
  return[['META-INF/MANIFEST.MF',manifest],['META-INF/CERT.SF',firmado],['META-INF/CERT.RSA',p7]];
}
// La pagina no tiene la clave privada: solo pega firmas ya calculadas con tools/firmar.mjs.
const firmante=f=>({cert:f.cert,spki:f.spki,firmar:async d=>{
  const s=f.firmas[hex(await sha(d))];
  if(!s)throw new Error('Esta version todavia no esta firmada.');
  return un(s);
}});
async function aplicar(original,parche,clave,avance=()=>{}){
  const blob=await pipe(parche,new DecompressionStream('deflate'));
  const hl=new DataView(blob.buffer).getUint32(0,true);
  const h=JSON.parse(new TextDecoder().decode(blob.subarray(4,4+hl)));
  if(hex(await sha(original))!==h.origen)throw new Error('Este no es el APK compatible. Elige DraStic r2.6.0.4a (109) sin modificaciones.');
  const sig=/^META-INF\/(MANIFEST\.MF|.*\.(SF|RSA|DSA|EC))$/;
  const src=cat(...(await leerZip(original)).filter(f=>!sig.test(f.n)).map(f=>f.d));
  let dp=4+hl,off=0,i=0;const body=[],cd=[];
  const conV1=!h.files.some(f=>f.n.startsWith('lib/arm64-v8a/')),resumenes=[];
  const meter=async(n,d,sin)=>{
    const c=sin?d:pako.deflateRaw(d,{level:9}); // no CompressionStream: cada navegador comprime distinto
    const name=te.encode(n),al=sin?(n.endsWith('.so')?16384:4):1;
    const pad=(al-(off+30+name.length)%al)%al;
    const meta=cat(u16(20),u16(0x800),u16(sin?0:8),u32(0x00210000),u32(crc(d)),u32(c.length),u32(d.length),u16(name.length));
    const loc=cat(u32(0x04034b50),meta,u16(pad),name,new Uint8Array(pad),c);
    cd.push(cat(u32(0x02014b50),u16(20),meta,u16(0),u16(0),u16(0),u16(0),u32(0),u32(off),name));
    body.push(loc);off+=loc.length;
  };
  for(const f of h.files){
    const partes=[];
    for(const[s,l,bo,bl]of f.o){
      if(s===-3){
        // Parche por diferencias: [-3, inicio, largo, pasos]
        const viejo=src.subarray(l,l+bo);let q=0;
        for(const[x,y,z]of bl){
          const t=blob.slice(dp,dp+=x);
          for(let i=0;i<x;i++)t[i]+=viejo[q+i]||0;
          partes.push(t,blob.subarray(dp,dp+=y));q+=x+z;
        }
      }
      else if(s===-2)partes.push(await pngConCambios(src.subarray(bo,bo+bl),blob.subarray(dp,dp+=l)));
      else partes.push(s<0?blob.subarray(dp,dp+=l):src.subarray(s,s+l));
    }
    let d=unir(partes);
    if(hex(await sha(d))!==f.h)throw new Error('El parche está dañado: '+f.n);
    if(h.res&&f.n==='resources.arsc')d=agregarRecursos(d,h.res);
    if(h.dex&&f.n==='classes.dex')d=await cambiarTextos(d,h.dex);
    if(h.agregar&&h.agregar[f.n])d=cat(d,te.encode(h.agregar[f.n]));
    if(conV1)resumenes.push([f.n,btoa(String.fromCharCode(...new Uint8Array(await crypto.subtle.digest('SHA-1',d))))]);
    await meter(f.n,d,f.s);avance(++i,h.files.length);
  }
  if(conV1)for(const[n,d]of await firmaV1(resumenes,clave))await meter(n,d,false);
  return firmar(cat(...body),cat(...cd),cd.length,clave);
}
