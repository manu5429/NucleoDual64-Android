import sys,zipfile,re
src,dst=sys.argv[1:3]
with zipfile.ZipFile(src) as a, zipfile.ZipFile(dst,'w') as b:
    for i in a.infolist():
        if re.match(r'META-INF/.*\.(SF|RSA|DSA|EC|MF)$',i.filename): continue
        n=zipfile.ZipInfo(i.filename,i.date_time); n.compress_type=i.compress_type; n.external_attr=i.external_attr
        d=a.read(i)
        if i.compress_type==zipfile.ZIP_STORED:
            al=16384 if i.filename.endswith('.so') else 4
            start=b.fp.tell()+30+len(i.filename.encode())
            pad=(-(start+6))%al
            n.extra=b'\x35\xd9'+(pad+2).to_bytes(2,'little')+al.to_bytes(2,'little')+b'\0'*pad
        b.writestr(n,d)
