# Italiano y chino en toda la app, mas textos que estaban fijos en ingles (patched).
import os, re, glob

HERE = os.path.dirname(os.path.abspath(__file__))
LANGS = ["es", "de", "fr", "it", "ja", "pt", "pt-rBR", "zh"]

# Ajustes del APK base que faltaban: nombre | italiano | chino ("-" = ya traducido)
STRINGS = """
str_drastic_channel_description|Mostra una notifica in background per la ripresa rapida dell'emulazione|显示后台通知,用于快速恢复模拟
str_drastic_channel_name|Notifica in background|后台通知
str_err_install|DraStic non ha potuto scrivere in\\n$path$.\\nControlla lo spazio libero nella memoria interna e che la cartella abbia il permesso di scrittura.\\nProva anche a riavviare il dispositivo.|-
str_err_norumble_controller|Il controller selezionato non dispone della vibrazione. Se sei certo che abbia i motori di vibrazione e vedi questo messaggio, aggiungi una stella a questo problema di Android perché Google lo risolva: https://issuetracker.google.com/issues/128314303|当前所选手柄没有震动功能。如果确定手柄带有震动马达却看到此消息,请为此 Android 问题加星,促使 Google 解决:https://issuetracker.google.com/issues/128314303
str_err_norumble_internal|Questo dispositivo non ha un motore di vibrazione interno. La vibrazione non funzionerà come previsto.|此设备没有内置震动马达。震动功能无法正常工作。
str_hm_changelog|Novità|-
str_perm_mic_rationale|DraStic deve accedere al microfono per le ROM che lo richiedono. È facoltativo, ma i giochi che ne hanno bisogno potrebbero non funzionare.|部分 ROM 需要 DraStic 访问麦克风。此权限可选,但需要麦克风的游戏可能无法运行。
str_perm_mic_warn|Il supporto del microfono reale nei giochi è disattivato. Puoi riattivarlo nelle Opzioni.|游戏的真实麦克风支持已关闭。可在选项中重新开启。
str_perm_stor_error|Per continuare è necessario il permesso di accesso alla memoria esterna. Chiusura.|需要外部存储权限才能继续。即将退出。
str_perm_stor_rationale|DraStic deve accedere alla memoria esterna per caricare le ROM e salvare i dati. L'app non può continuare senza questo permesso.|DraStic 需要访问外部存储以载入 ROM 并保存数据。没有此权限应用无法继续。
str_set_analogtouch|Modalità levetta destra|-
str_set_analogtouch_title|Modalità levetta destra|-
str_set_analogtriggers|Attiva grilletti analogici|-
str_set_blend|Fusione tra fotogrammi|帧间混合
str_set_btnmod|Modificatore area touch dei pulsanti azione|-
str_set_cpu_load_value|Stabilizzatore dei fotogrammi|帧率稳定器
str_set_deadzone|Zona morta levetta destra|-
str_set_dpadmod|Modificatore area touch della croce|-
str_set_ffwdtoggle|Avanzamento veloce a interruttore|-
str_set_fs|Salto fotogrammi|-
str_set_fs_safe|Salto fotogrammi sicuro|安全跳帧
str_set_gl_sleep|Pausa nel thread di rendering|-
str_set_haptic|Feedback aptico|-
str_set_nodiagonals|Nessuna diagonale sulla croce su schermo|-
str_set_preload|Precarica in RAM i giochi decompressi|将解压的游戏预载入内存
str_set_rawsavformat|Usa formato .sav grezzo (senza footer)|使用原始 .sav 格式(无尾部信息)
str_set_rumble_dev|Dispositivo di vibrazione|震动设备
str_set_rumble_dev_title|Scegli il dispositivo di vibrazione|选择震动设备
str_set_scaling|Modalità di ridimensionamento|-
str_set_slot2_type|Tipo di cartuccia Slot2|Slot2 卡带类型
str_set_slot2_type_title|Cartuccia Slot2|Slot2 卡带
str_set_smartedit|Aggancio e ridimensionamento automatici nell'editor|-
str_set_threaded|Rendering 3D multi-thread|-
str_set_wifi|Multigiocatore/Wi-Fi|-
str_set_btn_custom|Personalizzazione|个性化
str_lang_system|Lingua di sistema|系统语言
str_set_btn_lang|Lingua|语言
app_notification_text|-|任天堂 DS 模拟器
search_menu_title|-|搜索
"""

ARRAYS = {
    "set_rumble_dev": {"it": ["Nessuno", "Controller", "Interno"], "zh": ["无", "手柄", "内置"]},
    "set_rumble_dev_tv": {"it": ["Nessuno", "Controller"], "zh": ["无", "手柄"]},
    "set_slot2_cart_type": {
        "it": ["Nessuna", "Cartuccia GBA", "Cartuccia SRAM", "Rumble Pack", "Motion Pack (ufficiale)", "Motion Pack (homebrew)"],
        "zh": ["无", "GBA 卡带", "SRAM 卡带", "震动包", "体感包(官方)", "体感包(自制)"]},
    "set_sysdir_l": {"it": ["Cartella esterna predefinita", "Cartella con accesso limitato"], "zh": ["默认外部文件夹", "分区存储文件夹"]},
    "set_sysdir_q": {"it": ["Cartella interna predefinita", "Cartella con accesso limitato"], "zh": ["默认内部文件夹", "分区存储文件夹"]},
}

# Textos fijos en los layouts: ingles, es, de, fr, it, ja, pt, zh
FIXED = [
    ("System Directory", "Carpeta del sistema", "Systemverzeichnis", "Dossier système", "Cartella di sistema", "システムフォルダ", "Pasta do sistema", "系统目录"),
    ("No game folders added. Add one with the button above!", "No hay carpetas de juegos. ¡Añade una con el botón de arriba!", "Keine Spieleordner hinzugefügt. Füge oben einen hinzu!", "Aucun dossier de jeux. Ajoutez-en un avec le bouton ci-dessus !", "Nessuna cartella di giochi. Aggiungine una con il pulsante in alto!", "ゲームフォルダがありません。上のボタンで追加してください。", "Nenhuma pasta de jogos. Adicione uma com o botão acima!", "尚未添加游戏文件夹。请用上方按钮添加!"),
    ("Use This Folder", "Usar esta carpeta", "Diesen Ordner verwenden", "Utiliser ce dossier", "Usa questa cartella", "このフォルダを使う", "Usar esta pasta", "使用此文件夹"),
    ("Add Folder Path", "Añadir ruta de carpeta", "Ordnerpfad hinzufügen", "Ajouter un chemin de dossier", "Aggiungi percorso cartella", "フォルダのパスを追加", "Adicionar caminho de pasta", "添加文件夹路径"),
    ("Add Scoped Storage Directory", "Añadir carpeta (almacenamiento restringido)", "Ordner hinzufügen (Scoped Storage)", "Ajouter un dossier (stockage cloisonné)", "Aggiungi cartella (accesso limitato)", "フォルダを追加(スコープストレージ)", "Adicionar pasta (armazenamento com escopo)", "添加文件夹(分区存储)"),
    ("Open Scoped Storage File", "Abrir archivo (almacenamiento restringido)", "Datei öffnen (Scoped Storage)", "Ouvrir un fichier (stockage cloisonné)", "Apri file (accesso limitato)", "ファイルを開く(スコープストレージ)", "Abrir arquivo (armazenamento com escopo)", "打开文件(分区存储)"),
]


# Nombres en listas que seguian en ingles
ARRAYS.update({
    "set_fw_colors": {
        "de": ["Helles Schiefergrau", "Rotholz", "Dunkle Kastanie", "Mittleres Lavendelmagenta", "Persisch Orange", "Holzbraun", "Dunkles Khaki", "Mantisgrün", "Viridiangrün", "Dunkles Meergrün", "Mondsteinblau", "Tufts-Blau", "Dunkles Himmelblau", "Werkzeugkasten", "Sattes Lavendel", "Maulbeere"],
        "it": ["Grigio ardesia chiaro", "Sequoia", "Castagna scuro", "Magenta lavanda medio", "Arancione persiano", "Legno chiaro", "Cachi scuro", "Verde mantide", "Verde Veronese", "Verde mare scuro", "Blu pietra di luna", "Blu Tufts", "Ceruleo scuro", "Cassetta degli attrezzi", "Lavanda intenso", "Gelso"],
        "ja": ["ライトスレートグレー", "レッドウッド", "ディープチェスナット", "ミディアムラベンダーマゼンタ", "ペルシャンオレンジ", "バーリーウッド", "ダークカーキ", "マンティス", "ビリジアン", "ダークシーグリーン", "ムーンストーンブルー", "タフツブルー", "ダークセルリアン", "ツールボックス", "リッチラベンダー", "マルベリー"]},
    "set_gm_layouts": {"de": ["Querformat 1:1", "Querformat x:1", "Hochformat 1:1", "Querformat (korrektes Seitenverhältnis)", "Querformat (Vollbild)"]},
    "set_gm_layouts_tv": {"de": ["Querformat 1:1", "Querformat x:1", "Hochformat 1:1", "Querformat (korrektes Seitenverhältnis)", "Querformat (Vollbild)", "Hochformat links gedreht", "Hochformat rechts gedreht"]},
    "set_rotation_type": {"de": ["Automatisch", "Querformat", "Querformat umgekehrt"]},
    "set_extra_funcs": {"it": ["Disattivato", "Avanzamento veloce", "Salvataggio rapido", "Caricamento rapido", "Scambia schermo superiore/inferiore", "Scambia i layout a 1 e 2 schermi", "Mostra/nascondi pulsanti virtuali", "Simula rumore del microfono", "Scorri i layout orizzontali", "Attiva/disattiva fuoco rapido"]},
})


def _help(root):
    # Preguntas frecuentes y Acerca de: el texto original seguia en ingles en fr, ja y pt
    for lang in ("fr", "ja", "pt"):
        for name, first, last in (("faq", "<b>Q: Why do cheats", None), ("about", "<c1>DraStic", "Jay Haru")):
            p = os.path.join(root, "res", "raw-" + lang, "help_%s.txt" % name)
            s = _read(p)
            new = _read(os.path.join(HERE, "i18n", "%s_%s.txt" % (name, lang))).strip("\n")
            a = s.find(first)
            if a < 0:
                continue  # ya traducido
            if last:
                b = s.index("\n", s.index(last, a))
                s = s[:a] + new + s[b:]
            else:
                s = s[:a] + new + "\n"
            _write(p, s)


def _read(p):
    return open(p, encoding="utf-8").read()


def _write(p, s):
    open(p, "w", encoding="utf-8").write(s)


def _esc(s):
    # \n del texto se deja tal cual; se escapan XML y comillas de Android
    s = s.replace("&", "&amp;").replace("<", "&lt;")
    return re.sub(r"(?<!\\)(['\"])", r"\\\1", s)


def _put(root, lang, fname, tag, name, body):
    path = os.path.join(root, "res", "values" + ("-" + lang if lang else ""), fname)
    s = _read(path) if os.path.exists(path) else '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n</resources>\n'
    os.makedirs(os.path.dirname(path), exist_ok=True)
    el = '<%s name="%s">%s</%s>' % (tag, name, body, tag)
    pat = re.compile(r'<%s name="%s"(?:\s[^>]*)?(?:/>|>.*?</%s>)' % (tag, name, tag), re.S)
    if pat.search(s):
        s = pat.sub(lambda m: el, s, count=1)
    else:
        s = s.replace("</resources>", "    " + el + "\n</resources>")
    _write(path, s)


def _lang_code(root):
    rows = {}
    for line in _read(os.path.join(HERE, "i18n", "lang_itzh.tsv")).split("\n"):
        if line:
            k, it, zh = line.split("\t")
            rows[k] = (it, zh)
    p = os.path.join(root, "assets", "lang_tr.txt")
    out, missing = [], []
    for line in _read(p).split("\n"):
        f = line.split("\t")
        if line and len(f) == 6:
            if f[0] in rows:
                line = "\t".join(f + list(rows[f[0]]))
            else:
                missing.append(f[0])
        out.append(line)
    _write(p, "\n".join(out))
    if missing:
        print("AVISO i18n: frases sin italiano/chino:", missing)

    p = os.path.join(root, "smali", "com", "dsemu", "drastic", "Lang.smali")
    s = _read(p)
    if '",es,en,de,fr,ja,pt,it,zh,"' in s:
        return
    def one(old, new):
        nonlocal s
        assert s.count(old) == 1, "Lang.smali: no se encontro " + old
        s = s.replace(old, new)
    one('",es,en,de,fr,ja,pt,"', '",es,en,de,fr,ja,pt,it,zh,"')
    # Lang.t: columnas 6 (it) y 7 (zh); locals 5 alcanza porque se reusan v3 y v4
    m = re.search(r"    const/4 v2, 0x5\n\s*(:cond_4)\n", s)
    assert m, "Lang.t: no se encontro la columna pt"
    extra = "    const/4 v2, 0x5\n\n    goto :goto_0\n\n    :cond_4\n"
    for code, col, nxt in (("it", 6, ":cond_it"), ("zh", 7, ":cond_zh")):
        extra += ('    const-string v3, "%s"\n\n    invoke-virtual {v3, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z\n\n'
                  "    move-result v4\n\n    if-eqz v4, %s\n\n    const/4 v2, 0x%x\n\n") % (code, nxt, col)
        if code == "it":
            extra += "    goto :goto_0\n\n    %s\n" % nxt
        else:
            extra += "    %s\n" % nxt
    s = s[:m.start()] + extra + s[m.end():]
    # selector de idioma: 7 -> 9 opciones
    one("const/4 v5, 0x7\n\n    new-array v6", "const/16 v5, 0x9\n\n    new-array v6")
    pref = "    invoke-static {p0}, Lcom/dsemu/drastic/Lang;->pref(Landroid/content/Context;)Ljava/lang/String;\n\n    move-result-object v8\n\n    const/4 v9, 0x0\n"
    items = ""
    for i, label, code in ((7, "Italiano", "it"), (8, "\\u4e2d\\u6587", "zh")):
        items += ('    const/16 v8, 0x%x\n\n    const-string v2, "%s"\n\n    aput-object v2, v6, v8\n\n'
                  '    const-string v2, "%s"\n\n    aput-object v2, v7, v8\n\n') % (i, label, code)
    one(pref, items + pref)
    _write(p, s)


def apply(root):
    _lang_code(root)
    _help(root)
    for line in STRINGS.strip().split("\n"):
        name, it, zh = line.split("|")
        for lang, val in (("it", it), ("zh", zh)):
            if val != "-":
                _put(root, lang, "strings.xml", "string", name, _esc(val))
    for name, per in ARRAYS.items():
        for lang, items in per.items():
            body = "".join("\n        <item>%s</item>" % _esc(x) for x in items) + "\n    "
            _put(root, lang, "arrays.xml", "string-array", name, body)
    layouts = glob.glob(os.path.join(root, "res", "layout*", "*.xml")) + glob.glob(os.path.join(root, "res", "menu*", "*.xml"))
    for i, row in enumerate(FIXED):
        name = "p64_fixed_%d" % i
        texts = dict(zip(["", "es", "de", "fr", "it", "ja", "pt", "zh"], row))
        texts["pt-rBR"] = texts["pt"]
        for lang, val in texts.items():
            _put(root, lang, "strings.xml", "string", name, _esc(val))
        for p in layouts:
            s = _read(p)
            n = re.sub(r'(android:(?:text|title|hint)=)"%s"' % re.escape(row[0]), r'\1"@string/%s"' % name, s)
            if n != s:
                _write(p, n)
    print("i18n: italiano, chino y textos fijos aplicados")
