package com.dsemu.drastic;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.os.Bundle;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.provider.Settings;
import android.text.InputType;
import android.widget.EditText;
import android.widget.TextView;

/** Menu del Pokewalker virtual (solo 64 bits: en 32 bits no existe el nativo y la fila no aparece). */
final class Pokewalker {
    private static native String nativeWalker(String command);

    static final int ROW_ID = 0x4d500077;

    static final String ICON =
            "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAOcElEQVR4nO2da6xdRRXHf+c+6AOogFaggBTRgjwEaVVAE7WJECKC"
            + "ygeDLySKoEGMqaKIAZSIAUUlaFTQBAkiEkSigA8ETSko1QAWtCAUCikUCrQFCn3de48f1vzZc6Znz579OPfewvknO+eefWbPrFlr"
            + "Zs1aa9bsC3300UcfffTRRx+vRLR6VO+Aq3vUuzcLeCswF9jffX8NMB0Y8sq1A9rC70TKxuDXN+Zo2wA8BTwKLAX+CdwFPO49N+g9"
            + "M+nRwpgv7AZ8CrgOeBLryGS/VgE3ACcDe3h90aCatPBH8UHAT4Cn6eycRt6I+xybBJdPTyiM1cClrj/CYB0m9QItspHxOozxm8g6"
            + "MeKuMXo7cpu6xjyadW8TcAmwZ5c+Tyj80XAKsJKM6M1sPUwvEoa+PwF8Nqf/4w41/mrgGl5ejC8SxNXAzIAP4wo1ui9wDy9fxscE"
            + "sRQ4MODHuECNvQ2bkmL+RDNnPC/1dxVwWMCXnkKNzAOecUT4U/OVdKnfa4BDA/4ko8xKPoBNwb2BhZgjNZrYqIjeWpBq5aj/K4F3"
            + "Ag+R8alxggYwr3UxaSN/NKHMZL/y/INuM2ExsB0lHbbUgoOOkJ8Cn3GNDuWUFWG+R7wSU1ljXpk6dnTd52MYwEIku3j3xojPCvHj"
            + "58CnyfjVCKRiPoh1PLbg+qPlHuAMbL2Y6dXjd6LV5QrLhOXCewSf3erqVm9euUHgtY7urwL/zulfeIkv73f1NbIoazrNwPSbXPfY"
            + "VHwKc1amNEHAJMA2wKnAWuJCUGjlfxi/GvGWJcVziOt9EXUn8Ebv+SEyIda9Bl19g2ypZweC35tob4At41tLiQtB/Dkr4F8lqIO7"
            + "YkEpBa/ymL8U2Nk9M0Qng6pCjK0CCaouWmSCmA0sJ18I4tEqTI0VzoK8hRSsAyPYorsj3U1OmZYbgE9gIech91wdDJB1CGBbTCe/"
            + "AzgA2B3YnozBzwEPY+vOYiyu/6L7TUyoahpqZA9hzP8kcJNHY7iujGJr3knAt6i5IE8nrvu18PzIlY8JNAVSNcI84AcYc8uYj8uA"
            + "77vnBammOlD/fka+StZa8CDGv1o4kuLpthEbleFmTFn4zx4CXMuWHdxMFioe9S7dCy20EVfPITntVKGxhcWAYrEv8euYGm0BFtuP"
            + "SboN3EH9kaVRP4RN2w10Mr3IGQoHxiidwlgPnE02gusIQQPtDvIHp4RzeY12mAb8p6CRNvBDV77qYilmzAL+5NXflBft13MLtk1a"
            + "h14J8RI6+dBtcD6MmbGVMJc4E9Tw6QFhZSDmvwG4z6u36bD2mEfvf4HXB+2Xgfp5NvkDRfSPYuq5kAHdMJcsIyCGqhaPglYzgd8B"
            + "+5BZG02HGWRKjgBvwjbdd3XtN2Gqdmtv1NV9YKxgrPE3u88i861KB2QaTgF+jTElFl9qChLCvsCVmHqo6rEWPaOBOydWKMa8PRMb"
            + "qmLjDrjnvg68h/LM960wTfdUDGHq6N3AV8hGalkUtSm+7RkrFGt4Vily0jGIMe0gbP1I3VOAzMKRJaJLUz7V2RpyZc/AksR6pYrA"
            + "9sxzEWt0e/dZNAPKTl8tVGeRWQipmx8KTWwGVgBLgEfcd4UeUmZky9EwDZuFZWZQKtSnGbFCsWnfC32shfcA4Gis46k7aoNYqOFS"
            + "4GbgMcwJHMYy2I4CTiR9RCuUcCxmANzv0ZeCVKFFzdAmpl2Z0aNR8VGMsKLOSte3MAftUOBizJR8FnPYnnffLwTejoUuUmaC4kPT"
            + "gA+7e2X4kSqo6OyONZjK2DIqaAybWUcklm9jNC7AVMUGd38bLLxwFMb0qe7+i8AXsfC51pqUNo4iE1pqf1LLVVZvD9HpVOQ5Yl9y"
            + "5YtUloQ9Gxu9fk5mt0vpjVe55zSVj8dUkX4fBe4FPuJ+H3af17nfN0XaUPvryBJxixib4oj53vBtBfXlYhnNCkC6XgG+lGsj5iWL"
            + "KafmdFLX51y5FmZllfGWjwzozIP6eQ5pAliUUlkdlJ2K07EYUzjd2953qarFWFgXYC/gArIBIRNUg2QA+C4WT1qGWUjXYE6eb+v7"
            + "KqFF5oNMpRwasZxiAkhlbOpipHK/B/5INlJkEvrtisGbybzXY7EFM/QbtIcw4n4/GrjI3TseU0ndmOW3LUFAg9kMHn256LXr3w2K"
            + "3adCOn0WmdDyMAbs5P5uke0f9AI9nwGpKEvIDljOzQhbWmG+Dt0Gy0RY5X5bTjxuI+/4Mfd9DNuX3YlMH/tl1Z423x937YUzMg+N"
            + "ZL+N5xqgvdEjgMvI1At0qgMtYFOwTY/5rsz1wPnY/vAI2Rajyg9hyV/Xe3Vei0V1Nwd0hmvPMHACFhhM9aYbwUTMgFWYrp6WUPZw"
            + "zGtegh2kW4Bl54luLb6K7ZxCdsDuUPd8i7QFdkUa+S+hkZD5eHrCKrcM8wNiJq7Mu2HMA8b9fQm2yN6OmagDmHO2EHgvZvVIOOeS"
            + "La55baj9Z7C0GkhXLb0K3r2Eh2nWD4BMTy9ky1MnMVv6/C717I9lJO/XpZ2LgudjQh4D/uCeS2Gq+qkgXi0/INZg0y652hsDbkx8"
            + "Tvr4dCxBQKHdNuZLLMLiQMIuwC+B00iP87ewHTK1N66IjdqyqqVM2auBM7EF1XfAukExnZMxb/VyzI9YgamhKVii1vuwpKndXPki"
            + "j1YW0Brgt+7euC2+KUiNBS1w5VMXdDEmltyUpy7872swIawpKFdU34UBXUUoq4JujVU23uFolW8B38ZSClPTBjUT1LEdsNG+A1mH"
            + "U0Y+ZCHuNcD3StDgoxEV3YQAyubXyHRchu2KldkE0Y6Y7H/NToUjUvuj9eFMzHFTTGnc0YQAqtSheM7FmP6tktAri6qsPS7z9irg"
            + "x1RPnk0deD2fAVXr0Og9EYt6Kluhl5D3vQg7SlQna7oRNCGAmVTzCqU6nsWSWP+OjUwtak1Ca8Qw5oN8AHiB9LhPN+xcXKQeiqwg"
            + "MepmV76qa65B8Co6X3nQxAs+/JTENuYjKEuh6uBTP2+lkw95VlDlHbEiAej+OmybsU56uv/cadiJHN/clYWTyvQwO/ppzI/o1l5Z"
            + "OlvYWekXiPOn51uSvvQVr6kT3PNDzXtjcZ91QXv++YBuV5ip/DwWvNurSxtVoP59h2KfQwK4vWpjD1IsAKUGPoflW/pEVoVvXeyD"
            + "BdW0hZkyAzZhR0u/ge0nd6u3CtSveVj2RdGsTJoBsdGwDEvjbheUk11/JxaRXO2IDTdByiB859wgcLB37Y1l7smKeRYLV9+NWVRL"
            + "vLbrvvPN3/LcGfgbNtiKkr/0++3Y2bbSeIDiGRCqojvoTEYNj5WWueR0DVNebbTcc3Xb9mfzHGyQ+aM7diVFQ2O4n3QB+EJYAXyc"
            + "bC93a8cwtoA/RbHeL62CYvq6rFOkWM1uWMRyAfAbsjxO/9ho2/s7RKjy/GkuNdIquOcjvB+qRZ+etmtvWywJYD7wIbKX9qXGmnxs"
            + "jP0YE8Baj6hUFaCYShsj+iDgm9gi/YIr46eC4H226WSGfgv3b0NIAH7eT7jp7t/z14KwX9Lb22FC8O+XNbNF69pYoZgAng4qSoWY"
            + "5idQzaAgTXsSQuq3jn8DprpyERPAIzUahU6iq1pDEwlZP1WhPj8UKxQTwL3us4l4UZ6u948X+RZIr+AbFGqzSkQ1BapzeaxQTAB3"
            + "Ue74UBmo3m51a9o3yRQxPU+4TfezTeZ/LI0VjAngAcy52Ytmz1CJuPWY03Q3llqyO+awzHblmmpT9bQw5/IfWL+mAm/Bcoe2ofk+"
            + "trAcpQfqVHQFaekjqZds41+QhS58bI+97PuJoHzd9h7FTuV0e3nGgVhGXBkbv+jSYfOr81mbho81SJiYcbpXvxY6vdhJmEMWDKwq"
            + "BD23hE7vXJl04dtTLqjZnn+JXyflszYNu5K9H7RObF4EXebqDRkutMhOwhyOqSb/LHDq5QcJlbiVF9Lw16IbA3qrXKJ1NTWP+opB"
            + "V9YkSgQ9jx0DSrF0xJCqqkFh6YtdPamnd+aRqY+qA05tX+HqrLyuiKj5xF/Wlzr6/+LqS7FupB6OC+ooK/T5pNnzsrqGyCKpdVWf"
            + "DiJG2y4Kp7aAv2IBpapp2233uZxyzk2bzBksGwJQUu5yMsYUPTPgnnnQu1cWSne5DYuBFW76Fx1TVRzlwki5VEwljRlCi7QU9m7P"
            + "gdFe5pVhoqvqa8YkeIDzyIRRRZAd0GG4W6imDjQll5IthEVqSLNkQcU2Vf4EMtUSg2iagYXTq6ggtXkTDXv0/gKlM7dlFyh15mhX"
            + "V2yvQAIfJv7GrhRmLHR1Fr2DSPScVLE9rZEbsR07aDiCoMrOdQ2W/X8BEtr92LktsE77u1XahdLIOY9qzAiF/nmvD+FLXSVoMA98"
            + "JdUsIPHj3IBfjcEn9jbqqaJ/EX+JUYvsFHqV2RaOyhEyIeThYLK34pZtT3xYhKXK9yq41/F+t6qhApV/BjtpPg9LyJqOeavHYZve"
            + "dUZ+KAT9fQOWgbcHZhDsiL1n4gLMYavTn8fIvO2eHvLQ1HoXtsVYh2j9vQIzF9fmlGlCCH59q7EY/eMRusr0Yx12VMrnT0/hv85e"
            + "L8yo4ijlvYu0Seb710hO3VVSIEX7euxNKz5fxgUy644hy16r8o98NDrr6PrxblP9fI70F3z0BBLCYVi4t+po2louP9F3GfZfpHw+"
            + "TAgk+dnAn9lyir5cLr8/15NFOSdk5Ifw/zXJl7Gop0/41jojwnVqDfCFLv2eFPBNr/2w4z/+glc2xXwimR6mto9iiWZK9O114kBl"
            + "hJHOw7EDETJX/VkRvoJ+LLhGg79jV/hs2bp8enw61wO/IvtPeTDJRn0eFMsR5gBfwxJ31zPxozx2rceOSp2Jpcbn9akx9MRldhDB"
            + "fjx8XyxdcS6WYj4Le/1AER1t8s9ztbr83a1ceH8z5pE/iWUu3IOl4txX0Ic++uijjz766KOPPmrj/7t29PLFxYSZAAAAAElFTkSu"
            + "QmCC";

    /** Textos en el orden de LANGS; otro idioma usa el ingles. */
    private static final String[] LANGS = {"es", "en", "de", "fr", "it", "ja", "pt", "zh"};
    private static final java.util.HashMap<String, String[]> TEXT = new java.util.HashMap<String, String[]>();

    private static void a(String key, String all) {
        TEXT.put(key, all.split("\\|", -1));
    }

    static {
        a("PANTALLA", "Ver pantalla del Pok\u00e9walker|Open screen|Bildschirm \u00f6ffnen|Ouvrir l\u2019\u00e9cran|Apri schermo|\u753b\u9762\u3092\u958b\u304f|Abrir tela|\u6253\u5f00\u5c4f\u5e55");
        a("MAS", "Desvincular o reiniciar|Unpair or reset|Entkoppeln oder zur\u00fccksetzen|Dissocier ou r\u00e9initialiser|Scollega o azzera|\u30da\u30a2\u89e3\u9664\u30fb\u521d\u671f\u5316|Desvincular ou redefinir|\u89e3\u9664\u914d\u5bf9\u6216\u91cd\u7f6e");
        a("DESVINCULAR", "Desvincular (conserva los pasos)|Unpair (keeps steps)|Entkoppeln (Schritte bleiben)|Dissocier (garde les pas)|Scollega (mantiene i passi)|\u30da\u30a2\u89e3\u9664\uff08\u6b69\u6570\u306f\u6b8b\u308b\uff09|Desvincular (mant\u00e9m passos)|\u89e3\u9664\u914d\u5bf9\uff08\u4fdd\u7559\u6b65\u6570\uff09");
        a("REINICIAR", "Reiniciar todo|Reset everything|Alles zur\u00fccksetzen|Tout r\u00e9initialiser|Azzera tutto|\u3059\u3079\u3066\u521d\u671f\u5316|Redefinir tudo|\u5168\u90e8\u91cd\u7f6e");
        a("AVISO", "Se perder\u00e1 lo que lleva el Pok\u00e9walker. Si hay un Pok\u00e9mon de paseo, puede quedar retenido en el juego. Antes haz una copia de tu carpeta backup.|What the Pok\u00e9walker carries is lost. A Pok\u00e9mon on a stroll may stay stuck in the game. Copy your backup folder first.|Der Inhalt des Pok\u00e9walkers geht verloren. Ein Pok\u00e9mon auf Spaziergang kann im Spiel festh\u00e4ngen. Sichere vorher den Ordner backup.|Le contenu du Pok\u00e9walker sera perdu. Un Pok\u00e9mon en balade peut rester bloqu\u00e9 dans le jeu. Copiez d\u2019abord le dossier backup.|Il contenuto del Pok\u00e9walker andr\u00e0 perso. Un Pok\u00e9mon a passeggio pu\u00f2 restare bloccato nel gioco. Copia prima la cartella backup.|\u6301\u3061\u7269\u306f\u5931\u308f\u308c\u307e\u3059\u3002\u304a\u3055\u3093\u307d\u4e2d\u306e\u30dd\u30b1\u30e2\u30f3\u304c\u30b2\u30fc\u30e0\u306b\u623b\u3089\u306a\u304f\u306a\u308b\u5834\u5408\u304c\u3042\u308a\u307e\u3059\u3002\u5148\u306b backup \u30d5\u30a9\u30eb\u30c0\u30fc\u3092\u30b3\u30d4\u30fc\u3057\u3066\u304f\u3060\u3055\u3044\u3002|O que o Pok\u00e9walker carrega ser\u00e1 perdido. Um Pok\u00e9mon passeando pode ficar preso no jogo. Copie antes a pasta backup.|\u8ba1\u6b65\u5668\u643a\u5e26\u7684\u5185\u5bb9\u4f1a\u4e22\u5931\u3002\u6563\u6b65\u4e2d\u7684\u5b9d\u53ef\u68a6\u53ef\u80fd\u4f1a\u6ede\u7559\u5728\u6e38\u620f\u4e2d\u3002\u8bf7\u5148\u590d\u5236 backup \u6587\u4ef6\u5939\u3002");
        a("HECHO", "Hecho.|Done.|Fertig.|Termin\u00e9.|Fatto.|\u5b8c\u4e86\u3057\u307e\u3057\u305f\u3002|Feito.|\u5b8c\u6210\u3002");
        a("NO_HECHO", "No se pudo.|It failed.|Fehlgeschlagen.|\u00c9chec.|Non riuscito.|\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002|Falhou.|\u5931\u8d25\u3002");
        a("ELIGE", "Ya tienes 3. \u00bfCu\u00e1l reemplazas?|You already have 3. Replace which one?|Du hast schon 3. Welches ersetzen?|Vous en avez d\u00e9j\u00e0 3. Lequel remplacer ?|Ne hai gi\u00e0 3. Quale sostituire?|\u3082\u30463\u3064\u3042\u308a\u307e\u3059\u3002\u3069\u308c\u3068\u5165\u308c\u66ff\u3048\u307e\u3059\u304b\uff1f|Voc\u00ea j\u00e1 tem 3. Qual substituir?|\u5df2\u6709 3 \u4e2a\u3002\u66ff\u6362\u54ea\u4e00\u4e2a\uff1f");
        a("TOCA", "\u00a1Toca la hierba con \u00ab!\u00bb!|Tap the grass with \u201c!\u201d!|Tippe auf das Gras mit \u201e!\u201c!|Touchez l\u2019herbe avec \u00ab ! \u00bb !|Tocca l\u2019erba con \u00ab!\u00bb!|\u300c\uff01\u300d\u306e\u8349\u3080\u3089\u3092\u30bf\u30c3\u30d7\uff01|Toque na grama com \u201c!\u201d!|\u70b9\u51fb\u5e26\u201c\uff01\u201d\u7684\u8349\u4e1b\uff01");
        a("SUCESOS", "Sucesos:|Events:|Ereignisse:|\u00c9v\u00e9nements :|Eventi:|\u3067\u304d\u3054\u3068:|Acontecimentos:|\u4e8b\u4ef6\uff1a");
        a("E1", "Tu Pok\u00e9mon va muy contento.|Your Pok\u00e9mon is very happy.|Dein Pok\u00e9mon ist sehr fr\u00f6hlich.|Votre Pok\u00e9mon est tout joyeux.|Il tuo Pok\u00e9mon \u00e8 molto felice.|\u30dd\u30b1\u30e2\u30f3\u306f\u3068\u3066\u3082\u3054\u304d\u3052\u3093\u3060\u3002|Seu Pok\u00e9mon est\u00e1 muito feliz.|\u5b9d\u53ef\u68a6\u975e\u5e38\u5f00\u5fc3\u3002");
        a("E2", "Tu Pok\u00e9mon se par\u00f3 a oler una flor.|Your Pok\u00e9mon stopped to smell a flower.|Dein Pok\u00e9mon roch an einer Blume.|Votre Pok\u00e9mon a hum\u00e9 une fleur.|Il tuo Pok\u00e9mon ha annusato un fiore.|\u30dd\u30b1\u30e2\u30f3\u306f\u82b1\u306e\u5302\u3044\u3092\u304b\u3044\u3060\u3002|Seu Pok\u00e9mon parou para cheirar uma flor.|\u5b9d\u53ef\u68a6\u505c\u4e0b\u6765\u95fb\u4e86\u95fb\u82b1\u3002");
        a("E3", "Tu Pok\u00e9mon oy\u00f3 algo en la hierba.|Your Pok\u00e9mon heard something in the grass.|Dein Pok\u00e9mon h\u00f6rte etwas im Gras.|Votre Pok\u00e9mon a entendu un bruit dans l\u2019herbe.|Il tuo Pok\u00e9mon ha sentito qualcosa nell\u2019erba.|\u30dd\u30b1\u30e2\u30f3\u306f\u8349\u3080\u3089\u3067\u7269\u97f3\u3092\u805e\u3044\u305f\u3002|Seu Pok\u00e9mon ouviu algo na grama.|\u5b9d\u53ef\u68a6\u542c\u5230\u8349\u4e1b\u91cc\u6709\u52a8\u9759\u3002");
        a("E4", "Tu Pok\u00e9mon tiene un poco de sue\u00f1o.|Your Pok\u00e9mon is a bit sleepy.|Dein Pok\u00e9mon ist etwas m\u00fcde.|Votre Pok\u00e9mon a un peu sommeil.|Il tuo Pok\u00e9mon ha un po\u2019 sonno.|\u30dd\u30b1\u30e2\u30f3\u306f\u5c11\u3057\u7720\u305d\u3046\u3060\u3002|Seu Pok\u00e9mon est\u00e1 com um pouco de sono.|\u5b9d\u53ef\u68a6\u6709\u70b9\u56f0\u4e86\u3002");
        a("AUTO_ON", "Activar pasos autom\u00e1ticos|Automatic steps: turn on|Automatische Schritte: ein|Pas automatiques : activer|Passi automatici: attiva|\u81ea\u52d5\u6b69\u6570: \u30aa\u30f3\u306b\u3059\u308b|Passos autom\u00e1ticos: ativar|\u81ea\u52a8\u8ba1\u6b65\uff1a\u542f\u7528");
        a("AUTO_OFF", "Desactivar pasos autom\u00e1ticos|Automatic steps: turn off|Automatische Schritte: aus|Pas automatiques : d\u00e9sactiver|Passi automatici: disattiva|\u81ea\u52d5\u6b69\u6570: \u30aa\u30d5\u306b\u3059\u308b|Passos autom\u00e1ticos: desativar|\u81ea\u52a8\u8ba1\u6b65\uff1a\u505c\u7528");
        a("SIN_SENSOR", "Este tel\u00e9fono no tiene sensor de pasos.|This phone has no step sensor.|Dieses Handy hat keinen Schrittsensor.|Ce t\u00e9l\u00e9phone n\u2019a pas de podom\u00e8tre.|Questo telefono non ha un contapassi.|\u3053\u306e\u7aef\u672b\u306b\u306f\u6b69\u6570\u30bb\u30f3\u30b5\u30fc\u304c\u3042\u308a\u307e\u305b\u3093\u3002|Este telefone n\u00e3o tem sensor de passos.|\u6b64\u624b\u673a\u6ca1\u6709\u8ba1\u6b65\u4f20\u611f\u5668\u3002");
        a("PERMISO", "Permite el acceso a la actividad f\u00edsica y luego toca otra vez \u00abActivar pasos autom\u00e1ticos\u00bb.|Allow physical activity, then tap the option again.|Erlaube k\u00f6rperliche Aktivit\u00e4t und tippe erneut.|Autorisez l\u2019activit\u00e9 physique, puis touchez \u00e0 nouveau l\u2019option.|Consenti l\u2019attivit\u00e0 fisica e tocca di nuovo.|\u8eab\u4f53\u6d3b\u52d5\u3092\u8a31\u53ef\u3057\u3066\u304b\u3089\u3001\u3082\u3046\u4e00\u5ea6\u30bf\u30c3\u30d7\u3057\u3066\u304f\u3060\u3055\u3044\u3002|Permita a atividade f\u00edsica e toque novamente.|\u8bf7\u5141\u8bb8\u8eab\u4f53\u6d3b\u52a8\u6743\u9650\u540e\u518d\u70b9\u4e00\u6b21\u3002");
        a("AUTO_LISTO", "Pasos autom\u00e1ticos activados. Se van sumando mientras el juego est\u00e1 abierto en pantalla.|On. Steps are added while the game is open on screen.|Aktiv. Schritte werden addiert, solange das Spiel sichtbar ist.|Activ\u00e9. Les pas s\u2019ajoutent tant que le jeu est \u00e0 l\u2019\u00e9cran.|Attivo. I passi si aggiungono mentre il gioco \u00e8 sullo schermo.|\u30aa\u30f3\u3067\u3059\u3002\u30b2\u30fc\u30e0\u3092\u753b\u9762\u306b\u8868\u793a\u3057\u3066\u3044\u308b\u9593\u3001\u6b69\u6570\u304c\u8ffd\u52a0\u3055\u308c\u307e\u3059\u3002|Ativado. Os passos s\u00e3o somados enquanto o jogo est\u00e1 na tela.|\u5df2\u542f\u7528\u3002\u6e38\u620f\u663e\u793a\u5728\u5c4f\u5e55\u4e0a\u65f6\u4f1a\u7d2f\u52a0\u6b65\u6570\u3002");
        a("VER", "Ver lo que llevas|View what you carry|Inventar ansehen|Voir ce que vous portez|Guarda cosa porti|\u6301\u3061\u7269\u3092\u898b\u308b|Ver o que voc\u00ea carrega|\u67e5\u770b\u643a\u5e26\u5185\u5bb9");
        a("LLEVAS", "Pok\u00e9mon: %1$s\nAtrapados: %2$s\nObjetos: %3$s\nRegalos: %4$s\n\nPasos de hoy: %5$s\nD\u00edas anteriores (desde ayer): %6$s, %7$s, %8$s, %9$s, %10$s, %11$s, %12$s\nPasos totales: %13$s|Pok\u00e9mon: %1$s\nCaught: %2$s\nItems: %3$s\nGifts: %4$s\n\nToday: %5$s\nPrevious days (from yesterday): %6$s, %7$s, %8$s, %9$s, %10$s, %11$s, %12$s\nTotal: %13$s|Pok\u00e9mon: %1$s\nGefangen: %2$s\nItems: %3$s\nGeschenke: %4$s\n\nHeute: %5$s\nFr\u00fchere Tage (ab gestern): %6$s, %7$s, %8$s, %9$s, %10$s, %11$s, %12$s\nGesamt: %13$s|Pok\u00e9mon : %1$s\nAttrap\u00e9s : %2$s\nObjets : %3$s\nCadeaux : %4$s\n\nAujourd\u2019hui : %5$s\nJours pr\u00e9c\u00e9dents (depuis hier) : %6$s, %7$s, %8$s, %9$s, %10$s, %11$s, %12$s\nTotal : %13$s|Pok\u00e9mon: %1$s\nCatturati: %2$s\nStrumenti: %3$s\nRegali: %4$s\n\nOggi: %5$s\nGiorni precedenti (da ieri): %6$s, %7$s, %8$s, %9$s, %10$s, %11$s, %12$s\nTotale: %13$s|\u30dd\u30b1\u30e2\u30f3: %1$s\n\u6355\u307e\u3048\u305f: %2$s\n\u9053\u5177: %3$s\n\u30d7\u30ec\u30bc\u30f3\u30c8: %4$s\n\n\u4eca\u65e5: %5$s\n\u904e\u53bb\u306e\u65e5\uff08\u6628\u65e5\u304b\u3089\uff09: %6$s, %7$s, %8$s, %9$s, %10$s, %11$s, %12$s\n\u5408\u8a08: %13$s|Pok\u00e9mon: %1$s\nCapturados: %2$s\nItens: %3$s\nPresentes: %4$s\n\nHoje: %5$s\nDias anteriores (desde ontem): %6$s, %7$s, %8$s, %9$s, %10$s, %11$s, %12$s\nTotal: %13$s|\u5b9d\u53ef\u68a6\uff1a%1$s\n\u6355\u6349\uff1a%2$s\n\u9053\u5177\uff1a%3$s\n\u793c\u7269\uff1a%4$s\n\n\u4eca\u5929\uff1a%5$s\n\u4e4b\u524d\u51e0\u5929\uff08\u4ece\u6628\u5929\u8d77\uff09\uff1a%6$s\u3001%7$s\u3001%8$s\u3001%9$s\u3001%10$s\u3001%11$s\u3001%12$s\n\u603b\u8ba1\uff1a%13$s");
        a("BUSCA", "Busca en la hierba. Intentos: %1$s|Search the grass. Tries: %1$s|Suche im Gras. Versuche: %1$s|Fouillez l\u2019herbe. Essais : %1$s|Cerca nell\u2019erba. Tentativi: %1$s|\u8349\u3080\u3089\u3092\u63a2\u305d\u3046\u3002\u6b8b\u308a%1$s\u56de|Procure na grama. Tentativas: %1$s|\u5728\u8349\u4e1b\u4e2d\u5bfb\u627e\u3002\u6b21\u6570\uff1a%1$s");
        a("HIERBA", "Hierba %1$s|Grass %1$s|Gras %1$s|Herbe %1$s|Erba %1$s|\u8349\u3080\u3089 %1$s|Grama %1$s|\u8349\u4e1b %1$s");
        a("CERCA", "\u00a1Est\u00e1 cerca!|It is close!|Ganz nah!|C\u2019est tout pr\u00e8s !|\u00c8 vicino!|\u8fd1\u304f\u306b\u3042\u308b\uff01|Est\u00e1 perto!|\u5c31\u5728\u9644\u8fd1\uff01");
        a("LEJOS", "Est\u00e1 lejos.|It is far.|Weit weg.|C\u2019est loin.|\u00c8 lontano.|\u9060\u3044\u3088\u3046\u3060\u3002|Est\u00e1 longe.|\u79bb\u5f97\u5f88\u8fdc\u3002");
        a("NADA", "No encontraste nada.|You found nothing.|Nichts gefunden.|Vous n\u2019avez rien trouv\u00e9.|Non hai trovato niente.|\u4f55\u3082\u898b\u3064\u304b\u3089\u306a\u304b\u3063\u305f\u3002|Voc\u00ea n\u00e3o encontrou nada.|\u4ec0\u4e48\u4e5f\u6ca1\u627e\u5230\u3002");
        a("COMBATE", "%1$s salvaje\nSus PS: %2$s   Tus PS: %3$s|Wild %1$s\nIts HP: %2$s   Yours: %3$s|Wildes %1$s\nSeine KP: %2$s   Deine: %3$s|%1$s sauvage\nSes PV : %2$s   Les v\u00f4tres : %3$s|%1$s selvatico\nSuoi PS: %2$s   I tuoi: %3$s|\u91ce\u751f\u306e%1$s\n\u76f8\u624b\u306eHP: %2$s   \u81ea\u5206: %3$s|%1$s selvagem\nPS dele: %2$s   Seus: %3$s|\u91ce\u751f\u7684%1$s\n\u5bf9\u65b9\u4f53\u529b\uff1a%2$s   \u5df1\u65b9\uff1a%3$s");
        a("ATACAR", "Atacar|Attack|Angriff|Attaquer|Attacca|\u3053\u3046\u3052\u304d|Atacar|\u653b\u51fb");
        a("ESQUIVAR", "Esquivar|Evade|Ausweichen|Esquiver|Schiva|\u304b\u308f\u3059|Desviar|\u95ea\u907f");
        a("CAPTURAR", "Atrapar|Catch|Fangen|Capturer|Cattura|\u3064\u304b\u307e\u3048\u308b|Capturar|\u6355\u6349");
        a("ESCAPO", "El Pok\u00e9mon escap\u00f3.|The Pok\u00e9mon got away.|Das Pok\u00e9mon ist entkommen.|Le Pok\u00e9mon s\u2019est enfui.|Il Pok\u00e9mon \u00e8 fuggito.|\u30dd\u30b1\u30e2\u30f3\u306f\u9003\u3052\u305f\u3002|O Pok\u00e9mon fugiu.|\u5b9d\u53ef\u68a6\u9003\u8d70\u4e86\u3002");
        a("GUARDADO", "\u00a1Conseguido! Lo recibir\u00e1s cuando tu Pok\u00e9mon vuelva del paseo.|Got it! You will receive it when the stroll ends.|Geschafft! Du erh\u00e4ltst es nach dem Spaziergang.|R\u00e9ussi ! Vous le recevrez au retour.|Fatto! Lo riceverai al ritorno.|\u3084\u3063\u305f\uff01\u304a\u3055\u3093\u307d\u304b\u3089\u623b\u308b\u3068\u53d7\u3051\u53d6\u308c\u307e\u3059\u3002|Conseguiu! Voc\u00ea receber\u00e1 ao voltar.|\u6210\u529f\uff01\u6563\u6b65\u7ed3\u675f\u540e\u9886\u53d6\u3002");
        a("RUTA", "Pok\u00e9mon de esta ruta|Pok\u00e9mon on this route|Pok\u00e9mon dieser Route|Pok\u00e9mon de cet itin\u00e9raire|Pok\u00e9mon di questo percorso|\u3053\u306e\u30b3\u30fc\u30b9\u306e\u30dd\u30b1\u30e2\u30f3|Pok\u00e9mon desta rota|\u672c\u8def\u7ebf\u7684\u5b9d\u53ef\u68a6");
        a("RUTA_HOY", "Pasos de hoy: %1$s\nProbabilidad en cada intento del Pok\u00e9 Radar:|Steps today: %1$s\nChance on each Pok\u00e9 Radar try:|Schritte heute: %1$s\nChance pro Pok\u00e9radar-Versuch:|Pas aujourd\u2019hui : %1$s\nChance \u00e0 chaque essai du Pok\u00e9 Radar :|Passi di oggi: %1$s\nProbabilit\u00e0 a ogni tentativo del Pok\u00e9 Radar:|\u4eca\u65e5\u306e\u6b69\u6570: %1$s\n\u30dd\u30b1\u30c8\u30ec1\u56de\u3054\u3068\u306e\u51fa\u73fe\u7387:|Passos de hoje: %1$s\nChance em cada tentativa do Pok\u00e9 Radar:|\u4eca\u65e5\u6b65\u6570\uff1a%1$s\n\u6bcf\u6b21\u5b9d\u53ef\u8ffd\u8e2a\u7684\u51fa\u73b0\u7387\uff1a");
        a("FALTAN_PASOS", "%1$s: faltan %2$s pasos hoy|%1$s: %2$s more steps today|%1$s: noch %2$s Schritte heute|%1$s : encore %2$s pas aujourd\u2019hui|%1$s: mancano %2$s passi oggi|%1$s: \u4eca\u65e5\u3042\u3068%2$s\u6b69|%1$s: faltam %2$s passos hoje|%1$s\uff1a\u4eca\u5929\u8fd8\u5dee %2$s \u6b65");
        a("AYUDA", "Ayuda|Help|Hilfe|Aide|Aiuto|\u30d8\u30eb\u30d7|Ajuda|\u5e2e\u52a9");
        a("AYUDA_TEXTO", "Antes de todo, haz una copia de tu carpeta DraStic.\nEn el men\u00fa principal del juego entra a \u00abConectar con Pok\u00e9walker\u00bb y, en esa pantalla, mant\u00e9n pulsados a la vez los botones.\n\n1. Si perdiste la vinculaci\u00f3n y tu Pok\u00e9mon sigue de paseo:\nArriba + Select + R\nTu Pok\u00e9mon vuelve sin experiencia. Se pierden los vatios, objetos y Pok\u00e9mon atrapados que no hayas recibido.\n\n2. Si ya recuperaste tu Pok\u00e9mon y el aviso sigue saliendo:\nAbajo + X + L\nBorra los datos del Pok\u00e9walker. \u00dasalo solo cuando tu Pok\u00e9mon ya est\u00e9 en el juego.|First, copy your DraStic folder.\nIn the game's main menu open the Pok\u00e9walker connection option and, on that screen, hold the buttons together.\n\n1. If the link is lost and your Pok\u00e9mon is still on a stroll:\nUp + Select + R\nYour Pok\u00e9mon returns without experience. Watts, items and caught Pok\u00e9mon you have not received are lost.\n\n2. If your Pok\u00e9mon is back and the warning still appears:\nDown + X + L\nErases the Pok\u00e9walker data. Use it only when your Pok\u00e9mon is already in the game.|Kopiere zuerst deinen DraStic-Ordner.\n\u00d6ffne im Hauptmen\u00fc des Spiels die Pok\u00e9walker-Verbindung und halte dort die Tasten gleichzeitig gedr\u00fcckt.\n\n1. Verbindung verloren und Pok\u00e9mon noch unterwegs:\nOben + Select + R\nDein Pok\u00e9mon kehrt ohne Erfahrung zur\u00fcck. Noch nicht erhaltene Watt, Items und gefangene Pok\u00e9mon gehen verloren.\n\n2. Pok\u00e9mon ist zur\u00fcck, die Warnung erscheint weiter:\nUnten + X + L\nL\u00f6scht die Pok\u00e9walker-Daten. Nur nutzen, wenn dein Pok\u00e9mon schon im Spiel ist.|Copiez d\u2019abord votre dossier DraStic.\nDans le menu principal du jeu, ouvrez la connexion au Pok\u00e9walker et, sur cet \u00e9cran, maintenez les boutons en m\u00eame temps.\n\n1. Lien perdu et Pok\u00e9mon encore en balade:\nHaut + Select + R\nVotre Pok\u00e9mon revient sans exp\u00e9rience. Les watts, objets et Pok\u00e9mon captur\u00e9s non re\u00e7us sont perdus.\n\n2. Pok\u00e9mon r\u00e9cup\u00e9r\u00e9 mais l\u2019avertissement revient:\nBas + X + L\nEfface les donn\u00e9es du Pok\u00e9walker. \u00c0 utiliser seulement si votre Pok\u00e9mon est d\u00e9j\u00e0 dans le jeu.|Prima copia la cartella DraStic.\nNel menu principale del gioco apri il collegamento al Pok\u00e9walker e, in quella schermata, tieni premuti insieme i tasti.\n\n1. Collegamento perso e Pok\u00e9mon ancora a passeggio:\nSu + Select + R\nIl Pok\u00e9mon torna senza esperienza. Watt, strumenti e Pok\u00e9mon catturati non ricevuti vanno persi.\n\n2. Pok\u00e9mon recuperato ma l\u2019avviso compare ancora:\nGi\u00f9 + X + L\nCancella i dati del Pok\u00e9walker. Usalo solo se il Pok\u00e9mon \u00e8 gi\u00e0 nel gioco.|\u5148\u306b DraStic \u30d5\u30a9\u30eb\u30c0\u30fc\u3092\u30b3\u30d4\u30fc\u3057\u3066\u304f\u3060\u3055\u3044\u3002\n\u30b2\u30fc\u30e0\u306e\u30e1\u30a4\u30f3\u30e1\u30cb\u30e5\u30fc\u3067\u30dd\u30b1\u30a6\u30a9\u30fc\u30ab\u30fc\u3068\u306e\u901a\u4fe1\u3092\u958b\u304d\u3001\u305d\u306e\u753b\u9762\u3067\u30dc\u30bf\u30f3\u3092\u540c\u6642\u306b\u9577\u62bc\u3057\u3057\u307e\u3059\u3002\n\n1. \u30da\u30a2\u30ea\u30f3\u30b0\u304c\u5207\u308c\u3066\u3001\u30dd\u30b1\u30e2\u30f3\u304c\u304a\u3055\u3093\u307d\u4e2d\u306e\u5834\u5408:\n\u4e0a + SELECT + R\n\u30dd\u30b1\u30e2\u30f3\u306f\u7d4c\u9a13\u5024\u306a\u3057\u3067\u623b\u308a\u307e\u3059\u3002\u307e\u3060\u53d7\u3051\u53d6\u3063\u3066\u3044\u306a\u3044\u30ef\u30c3\u30c8\u3001\u9053\u5177\u3001\u6355\u307e\u3048\u305f\u30dd\u30b1\u30e2\u30f3\u306f\u5931\u308f\u308c\u307e\u3059\u3002\n\n2. \u30dd\u30b1\u30e2\u30f3\u304c\u623b\u3063\u3066\u3082\u8b66\u544a\u304c\u51fa\u308b\u5834\u5408:\n\u4e0b + X + L\n\u30dd\u30b1\u30a6\u30a9\u30fc\u30ab\u30fc\u306e\u30c7\u30fc\u30bf\u3092\u6d88\u53bb\u3057\u307e\u3059\u3002\u30dd\u30b1\u30e2\u30f3\u304c\u30b2\u30fc\u30e0\u306b\u623b\u3063\u3066\u304b\u3089\u4f7f\u3063\u3066\u304f\u3060\u3055\u3044\u3002|Antes de tudo, copie sua pasta DraStic.\nNo menu principal do jogo, abra a conex\u00e3o com o Pok\u00e9walker e, nessa tela, segure os bot\u00f5es ao mesmo tempo.\n\n1. Se o v\u00ednculo foi perdido e o Pok\u00e9mon ainda est\u00e1 passeando:\nCima + Select + R\nSeu Pok\u00e9mon volta sem experi\u00eancia. Watts, itens e Pok\u00e9mon capturados n\u00e3o recebidos s\u00e3o perdidos.\n\n2. Se o Pok\u00e9mon j\u00e1 voltou e o aviso continua:\nBaixo + X + L\nApaga os dados do Pok\u00e9walker. Use s\u00f3 quando o Pok\u00e9mon j\u00e1 estiver no jogo.|\u8bf7\u5148\u590d\u5236 DraStic \u6587\u4ef6\u5939\u3002\n\u5728\u6e38\u620f\u4e3b\u83dc\u5355\u8fdb\u5165\u4e0e\u8ba1\u6b65\u5668\u901a\u4fe1\u7684\u9009\u9879\uff0c\u5e76\u5728\u8be5\u753b\u9762\u540c\u65f6\u6309\u4f4f\u6309\u952e\u3002\n\n1. \u914d\u5bf9\u4e22\u5931\u4e14\u5b9d\u53ef\u68a6\u4ecd\u5728\u6563\u6b65:\n\u4e0a + SELECT + R\n\u5b9d\u53ef\u68a6\u8fd4\u56de\u4f46\u4e0d\u83b7\u5f97\u7ecf\u9a8c\u3002\u5c1a\u672a\u9886\u53d6\u7684\u74e6\u7279\u3001\u9053\u5177\u548c\u6355\u6349\u7684\u5b9d\u53ef\u68a6\u4f1a\u4e22\u5931\u3002\n\n2. \u5b9d\u53ef\u68a6\u5df2\u8fd4\u56de\u4f46\u4ecd\u51fa\u73b0\u8b66\u544a:\n\u4e0b + X + L\n\u6e05\u9664\u8ba1\u6b65\u5668\u6570\u636e\u3002\u4ec5\u5728\u5b9d\u53ef\u68a6\u5df2\u56de\u5230\u6e38\u620f\u540e\u4f7f\u7528\u3002");
        a("H_AUTO_T", "Pasos autom\u00e1ticos|Automatic steps|Automatische Schritte|Pas automatiques|Passi automatici|\u81ea\u52d5\u6b69\u6570|Passos autom\u00e1ticos|\u81ea\u52a8\u8ba1\u6b65");
        a("H_PANTALLA", "Muestra el aparato con tu Pok\u00e9mon, los pasos y los vatios. Las flechas eligen y el bot\u00f3n del centro abre.|Shows the device with your Pok\u00e9mon, steps and watts. Arrows choose, the center button opens.|Zeigt das Ger\u00e4t mit Pok\u00e9mon, Schritten und Watt. Pfeile w\u00e4hlen, die Mitteltaste \u00f6ffnet.|Affiche l\u2019appareil avec votre Pok\u00e9mon, les pas et les watts. Les fl\u00e8ches choisissent, le bouton central ouvre.|Mostra il dispositivo con Pok\u00e9mon, passi e watt. Le frecce scelgono, il tasto centrale apre.|\u30dd\u30b1\u30e2\u30f3\u3001\u6b69\u6570\u3001\u30ef\u30c3\u30c8\u3092\u8868\u793a\u3057\u307e\u3059\u3002\u77e2\u5370\u3067\u9078\u3073\u3001\u4e2d\u592e\u30dc\u30bf\u30f3\u3067\u958b\u304d\u307e\u3059\u3002|Mostra o aparelho com seu Pok\u00e9mon, passos e watts. As setas escolhem e o bot\u00e3o central abre.|\u663e\u793a\u5b9d\u53ef\u68a6\u3001\u6b65\u6570\u548c\u74e6\u7279\u3002\u7bad\u5934\u9009\u62e9\uff0c\u4e2d\u95f4\u952e\u6253\u5f00\u3002");
        a("H_SUMAR", "Puedes escribir hasta 10000 pasos cada 12 horas. Cada 20 pasos dan 1 W.|You can type up to 10000 steps every 12 hours. Every 20 steps give 1 W.|Bis zu 10000 Schritte alle 12 Stunden eingeben. 20 Schritte ergeben 1 W.|Saisissez jusqu\u2019\u00e0 10000 pas toutes les 12 heures. 20 pas donnent 1 W.|Puoi scrivere fino a 10000 passi ogni 12 ore. Ogni 20 passi danno 1 W.|12\u6642\u9593\u3054\u3068\u306b10000\u6b69\u307e\u3067\u5165\u529b\u3067\u304d\u307e\u3059\u300220\u6b69\u30671 W\u306b\u306a\u308a\u307e\u3059\u3002|Digite at\u00e9 10000 passos a cada 12 horas. Cada 20 passos d\u00e3o 1 W.|\u6bcf 12 \u5c0f\u65f6\u6700\u591a\u8f93\u5165 10000 \u6b65\u3002\u6bcf 20 \u6b65\u5f97 1 W\u3002");
        a("H_AUTO", "Cuenta tus pasos con el sensor del tel\u00e9fono. Se activan o desactivan desde el men\u00fa y se suman con el juego abierto.|Counts your steps with the phone sensor. Turn it on or off in the menu; steps are added while the game is open.|Z\u00e4hlt Schritte mit dem Handysensor. Im Men\u00fc ein- oder ausschalten; addiert wird bei ge\u00f6ffnetem Spiel.|Compte vos pas avec le capteur du t\u00e9l\u00e9phone. Activez ou d\u00e9sactivez dans le menu ; ils s\u2019ajoutent quand le jeu est ouvert.|Conta i passi con il sensore del telefono. Si attiva o disattiva dal menu; si sommano con il gioco aperto.|\u7aef\u672b\u306e\u30bb\u30f3\u30b5\u30fc\u3067\u6b69\u6570\u3092\u6570\u3048\u307e\u3059\u3002\u30e1\u30cb\u30e5\u30fc\u3067\u30aa\u30f3\u30fb\u30aa\u30d5\u3067\u304d\u3001\u30b2\u30fc\u30e0\u8d77\u52d5\u4e2d\u306b\u52a0\u7b97\u3055\u308c\u307e\u3059\u3002|Conta seus passos com o sensor do telefone. Ligue ou desligue no menu; somam com o jogo aberto.|\u7528\u624b\u673a\u4f20\u611f\u5668\u8ba1\u6b65\u3002\u53ef\u5728\u83dc\u5355\u4e2d\u5f00\u542f\u6216\u5173\u95ed\uff0c\u6e38\u620f\u6253\u5f00\u65f6\u7d2f\u52a0\u3002");
        a("H_RADAR", "Cuesta 10 W. Toca a tiempo la hierba con \u00ab!\u00bb y luego ataca, esquiva o atrapa. Con menos PS es m\u00e1s f\u00e1cil atraparlo.|Costs 10 W. Tap the grass with \u201c!\u201d in time, then attack, evade or catch. Lower HP makes catching easier.|Kostet 10 W. Tippe rechtzeitig auf das Gras mit \u201e!\u201c, dann angreifen, ausweichen oder fangen. Weniger KP hilft beim Fangen.|Co\u00fbte 10 W. Touchez \u00e0 temps l\u2019herbe avec \u00ab ! \u00bb, puis attaquez, esquivez ou capturez. Moins de PV facilite la capture.|Costa 10 W. Tocca in tempo l\u2019erba con \u00ab!\u00bb, poi attacca, schiva o cattura. Con meno PS \u00e8 pi\u00f9 facile.|10 W\u5fc5\u8981\u3067\u3059\u3002\u300c\uff01\u300d\u306e\u8349\u3080\u3089\u3092\u3059\u3070\u3084\u304f\u30bf\u30c3\u30c1\u3057\u3001\u3053\u3046\u3052\u304d\u30fb\u304b\u308f\u3059\u30fb\u3064\u304b\u307e\u3048\u308b\u3092\u9078\u3073\u307e\u3059\u3002HP\u304c\u5c11\u306a\u3044\u307b\u3069\u6355\u307e\u3048\u3084\u3059\u304f\u306a\u308a\u307e\u3059\u3002|Custa 10 W. Toque a tempo na grama com \u201c!\u201d e depois ataque, desvie ou capture. Com menos PS \u00e9 mais f\u00e1cil.|\u6d88\u8017 10 W\u3002\u53ca\u65f6\u70b9\u51fb\u5e26\u201c\uff01\u201d\u7684\u8349\u4e1b\uff0c\u7136\u540e\u653b\u51fb\u3001\u95ea\u907f\u6216\u6355\u6349\u3002\u4f53\u529b\u8d8a\u4f4e\u8d8a\u5bb9\u6613\u6355\u6349\u3002");
        a("H_ZAHORI", "Cuesta 3 W. Busca un objeto en 6 hierbas; tienes 2 intentos y una pista de cerca o lejos.|Costs 3 W. Find an item in 6 patches of grass; you get 2 tries and a near or far hint.|Kostet 3 W. Suche ein Item in 6 Grasb\u00fcscheln; 2 Versuche mit Hinweis nah oder fern.|Co\u00fbte 3 W. Trouvez un objet parmi 6 herbes ; 2 essais avec un indice proche ou loin.|Costa 3 W. Cerca uno strumento in 6 ciuffi d\u2019erba; hai 2 tentativi e l\u2019indizio vicino o lontano.|3 W\u5fc5\u8981\u3067\u3059\u30026\u3064\u306e\u8349\u3080\u3089\u304b\u3089\u9053\u5177\u3092\u63a2\u3057\u307e\u3059\u30022\u56de\u307e\u3067\u6311\u6226\u3067\u304d\u3001\u8fd1\u3044\u304b\u9060\u3044\u304b\u306e\u30d2\u30f3\u30c8\u304c\u51fa\u307e\u3059\u3002|Custa 3 W. Procure um item em 6 moitas; h\u00e1 2 tentativas e uma dica de perto ou longe.|\u6d88\u8017 3 W\u3002\u5728 6 \u5904\u8349\u4e1b\u4e2d\u5bfb\u627e\u9053\u5177\uff0c\u6709 2 \u6b21\u673a\u4f1a\u5e76\u63d0\u793a\u8fdc\u8fd1\u3002");
        a("H_VER", "Muestra tu Pok\u00e9mon, lo atrapado, objetos, regalos y pasos. Puedes llevar 3 atrapados y 3 objetos.|Shows your Pok\u00e9mon, catches, items, gifts and steps. You can carry 3 catches and 3 items.|Zeigt Pok\u00e9mon, F\u00e4nge, Items, Geschenke und Schritte. Platz f\u00fcr 3 F\u00e4nge und 3 Items.|Affiche votre Pok\u00e9mon, les captures, objets, cadeaux et pas. Maximum 3 captures et 3 objets.|Mostra Pok\u00e9mon, catture, strumenti, regali e passi. Puoi portare 3 catture e 3 strumenti.|\u30dd\u30b1\u30e2\u30f3\u3001\u6355\u307e\u3048\u305f\u30dd\u30b1\u30e2\u30f3\u3001\u9053\u5177\u3001\u30d7\u30ec\u30bc\u30f3\u30c8\u3001\u6b69\u6570\u3092\u8868\u793a\u3057\u307e\u3059\u3002\u6355\u7372\u3068\u9053\u5177\u306f\u54043\u3064\u307e\u3067\u3067\u3059\u3002|Mostra seu Pok\u00e9mon, capturas, itens, presentes e passos. Leva at\u00e9 3 capturas e 3 itens.|\u663e\u793a\u5b9d\u53ef\u68a6\u3001\u6355\u6349\u3001\u9053\u5177\u3001\u793c\u7269\u548c\u6b65\u6570\u3002\u6700\u591a\u643a\u5e26 3 \u53ea\u6355\u6349\u7684\u5b9d\u53ef\u68a6\u548c 3 \u4e2a\u9053\u5177\u3002");
        a("H_RUTA", "Muestra los Pok\u00e9mon de tu paseo, su probabilidad o los pasos que faltan para que aparezcan.|Shows the Pok\u00e9mon on your stroll, their chance or the steps still needed for them to appear.|Zeigt die Pok\u00e9mon der Route, ihre Chance oder die noch n\u00f6tigen Schritte.|Affiche les Pok\u00e9mon de la balade, leur chance ou les pas encore n\u00e9cessaires.|Mostra i Pok\u00e9mon della passeggiata, la probabilit\u00e0 o i passi mancanti.|\u304a\u3055\u3093\u307d\u5148\u306e\u30dd\u30b1\u30e2\u30f3\u3068\u3001\u51fa\u73fe\u7387\u307e\u305f\u306f\u5fc5\u8981\u306a\u6b8b\u308a\u6b69\u6570\u3092\u8868\u793a\u3057\u307e\u3059\u3002|Mostra os Pok\u00e9mon do passeio, a chance ou os passos que faltam.|\u663e\u793a\u672c\u6b21\u6563\u6b65\u7684\u5b9d\u53ef\u68a6\u3001\u51fa\u73b0\u7387\u6216\u8fd8\u9700\u6b65\u6570\u3002");
        a("H_CONECTAR", "Intercambia regalos con la segunda instancia: ambas necesitan un Pok\u00e9mon de paseo. Una vez por paseo.|Trades gifts with the second instance: both need a Pok\u00e9mon on a stroll. Once per stroll.|Geschenke mit der zweiten Instanz: beide brauchen ein Pok\u00e9mon unterwegs. Einmal pro Spaziergang.|\u00c9change des cadeaux avec la seconde instance : il faut un Pok\u00e9mon en balade dans les deux. Une fois par balade.|Scambia regali con la seconda istanza: serve un Pok\u00e9mon a passeggio in entrambe. Una volta per passeggiata.|\u3082\u3046\u4e00\u65b9\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3068\u9053\u5177\u3092\u8d08\u308a\u5408\u3044\u307e\u3059\u3002\u4e21\u65b9\u3067\u304a\u3055\u3093\u307d\u4e2d\u306e\u30dd\u30b1\u30e2\u30f3\u304c\u5fc5\u8981\u3067\u3059\u30021\u56de\u306e\u304a\u3055\u3093\u307d\u306b\u3064\u304d1\u5ea6\u3067\u3059\u3002|Troca presentes com a segunda inst\u00e2ncia: ambas precisam de um Pok\u00e9mon passeando. Uma vez por passeio.|\u4e0e\u7b2c\u4e8c\u4e2a\u5b9e\u4f8b\u4e92\u8d60\u793c\u7269\uff1a\u53cc\u65b9\u90fd\u9700\u6709\u6563\u6b65\u4e2d\u7684\u5b9d\u53ef\u68a6\u3002\u6bcf\u6b21\u6563\u6b65\u4e00\u6b21\u3002");
        a("H_MAS", "Desvincular conserva los pasos; reiniciar borra todo. Haz antes una copia, porque el Pok\u00e9mon de paseo puede quedar retenido.|Unpair keeps your steps; reset erases everything. Back up first: a strolling Pok\u00e9mon may stay stuck.|Entkoppeln beh\u00e4lt die Schritte; Zur\u00fccksetzen l\u00f6scht alles. Vorher sichern: das Pok\u00e9mon kann festh\u00e4ngen.|Dissocier garde les pas ; r\u00e9initialiser efface tout. Sauvegardez avant : le Pok\u00e9mon peut rester bloqu\u00e9.|Scollega mantiene i passi; azzera cancella tutto. Fai prima una copia: il Pok\u00e9mon pu\u00f2 restare bloccato.|\u30da\u30a2\u89e3\u9664\u306f\u6b69\u6570\u3092\u6b8b\u3057\u3001\u521d\u671f\u5316\u306f\u3059\u3079\u3066\u6d88\u3057\u307e\u3059\u3002\u30dd\u30b1\u30e2\u30f3\u304c\u623b\u3089\u306a\u304f\u306a\u308b\u5834\u5408\u304c\u3042\u308b\u306e\u3067\u3001\u5148\u306b\u30d0\u30c3\u30af\u30a2\u30c3\u30d7\u3057\u3066\u304f\u3060\u3055\u3044\u3002|Desvincular mant\u00e9m os passos; redefinir apaga tudo. Fa\u00e7a uma c\u00f3pia antes: o Pok\u00e9mon pode ficar preso.|\u89e3\u9664\u914d\u5bf9\u4fdd\u7559\u6b65\u6570\uff0c\u91cd\u7f6e\u6e05\u9664\u5168\u90e8\u3002\u6563\u6b65\u4e2d\u7684\u5b9d\u53ef\u68a6\u53ef\u80fd\u6ede\u7559\uff0c\u8bf7\u5148\u5907\u4efd\u3002");
        a("H_DESACTIVAR", "Apaga el Pok\u00e9walker y los pasos autom\u00e1ticos. Tus datos se conservan.|Turns off the Pok\u00e9walker and automatic steps. Your data is kept.|Schaltet Pok\u00e9walker und automatische Schritte aus. Daten bleiben erhalten.|D\u00e9sactive le Pok\u00e9walker et les pas automatiques. Vos donn\u00e9es sont conserv\u00e9es.|Disattiva il Pok\u00e9walker e i passi automatici. I dati restano.|\u30dd\u30b1\u30a6\u30a9\u30fc\u30ab\u30fc\u3068\u81ea\u52d5\u6b69\u6570\u3092\u30aa\u30d5\u306b\u3057\u307e\u3059\u3002\u30c7\u30fc\u30bf\u306f\u6b8b\u308a\u307e\u3059\u3002|Desliga o Pok\u00e9walker e os passos autom\u00e1ticos. Seus dados s\u00e3o mantidos.|\u505c\u7528\u8ba1\u6b65\u5668\u548c\u81ea\u52a8\u8ba1\u6b65\u3002\u6570\u636e\u4f1a\u4fdd\u7559\u3002");
        a("H_VINCULO", "SI SE PIERDE LA VINCULACI\u00d3N|IF THE LINK IS LOST|WENN DIE VERBINDUNG VERLOREN GEHT|SI LE LIEN EST PERDU|SE SI PERDE IL COLLEGAMENTO|\u30da\u30a2\u30ea\u30f3\u30b0\u304c\u5207\u308c\u305f\u5834\u5408|SE O V\u00cdNCULO FOR PERDIDO|\u5982\u679c\u914d\u5bf9\u4e22\u5931");
        a("CUPO", "Disponible para escribir: %1$s pasos.\nSe renueva en: %2$s|Available to type: %1$s steps.\nRenews in: %2$s|Noch eingebbar: %1$s Schritte.\nErneuert in: %2$s|Saisie disponible : %1$s pas.\nRenouvellement dans : %2$s|Puoi scrivere ancora: %1$s passi.\nSi rinnova tra: %2$s|\u5165\u529b\u3067\u304d\u308b\u6b69\u6570: %1$s\n\u66f4\u65b0\u307e\u3067: %2$s|Dispon\u00edvel para digitar: %1$s passos.\nRenova em: %2$s|\u53ef\u8f93\u5165\u6b65\u6570\uff1a%1$s\n\u5237\u65b0\u65f6\u95f4\uff1a%2$s");
        a("SIN_CUPO", "Pasa de tu l\u00edmite. Disponible: %1$s pasos. Se renueva en: %2$s|Over your limit. Available: %1$s steps. Renews in: %2$s|Limit \u00fcberschritten. Verf\u00fcgbar: %1$s Schritte. Erneuert in: %2$s|Limite d\u00e9pass\u00e9e. Disponible : %1$s pas. Renouvellement dans : %2$s|Limite superato. Disponibili: %1$s passi. Si rinnova tra: %2$s|\u4e0a\u9650\u3092\u8d85\u3048\u3066\u3044\u307e\u3059\u3002\u6b8b\u308a: %1$s\u6b69\u3002\u66f4\u65b0\u307e\u3067: %2$s|Passa do limite. Dispon\u00edvel: %1$s passos. Renova em: %2$s|\u8d85\u8fc7\u4e0a\u9650\u3002\u5269\u4f59\uff1a%1$s \u6b65\u3002\u5237\u65b0\u65f6\u95f4\uff1a%2$s");
        a("ATRAS", "Atr\u00e1s|Back|Zur\u00fcck|Retour|Indietro|\u623b\u308b|Voltar|\u8fd4\u56de");
        a("CERRAR", "Cerrar|Close|Schlie\u00dfen|Fermer|Chiudi|\u9589\u3058\u308b|Fechar|\u5173\u95ed");
        a("CANCELAR", "Cancelar|Cancel|Abbrechen|Annuler|Annulla|\u30ad\u30e3\u30f3\u30bb\u30eb|Cancelar|\u53d6\u6d88");
        a("OK", "OK|OK|OK|OK|OK|OK|OK|\u786e\u5b9a");
        a("ACTIVAR", "Activar|Turn on|Aktivieren|Activer|Attiva|\u30aa\u30f3\u306b\u3059\u308b|Ativar|\u542f\u7528");
        a("APAGADO", "El Pok\u00e9walker est\u00e1 desactivado. Antes de activarlo, haz una copia de tu carpeta backup.|It is off. Before using it, copy your backup folder.|Ausgeschaltet. Kopiere vorher deinen Ordner backup.|D\u00e9sactiv\u00e9. Avant de l\u2019utiliser, copiez votre dossier backup.|\u00c8 disattivato. Prima di usarlo, copia la cartella backup.|\u30aa\u30d5\u3067\u3059\u3002\u4f7f\u3046\u524d\u306b backup \u30d5\u30a9\u30eb\u30c0\u30fc\u3092\u30b3\u30d4\u30fc\u3057\u3066\u304f\u3060\u3055\u3044\u3002|Est\u00e1 desligado. Antes de usar, copie sua pasta backup.|\u5f53\u524d\u5df2\u5173\u95ed\u3002\u4f7f\u7528\u524d\u8bf7\u5148\u590d\u5236 backup \u6587\u4ef6\u5939\u3002");
        a("SUMAR", "A\u00f1adir|Add|Hinzuf\u00fcgen|Ajouter|Aggiungi|\u8ffd\u52a0|Adicionar|\u6dfb\u52a0");
        a("SUMAR_PASOS", "A\u00f1adir pasos a mano|Add steps manually|Schritte manuell hinzuf\u00fcgen|Ajouter des pas \u00e0 la main|Aggiungi passi a mano|\u6b69\u6570\u3092\u624b\u52d5\u3067\u8ffd\u52a0|Adicionar passos manualmente|\u624b\u52a8\u6dfb\u52a0\u6b65\u6570");
        a("EJEMPLO", "Ejemplo: 3000|Example: 3000|Beispiel: 3000|Exemple : 3000|Esempio: 3000|\u4f8b: 3000|Exemplo: 3000|\u4f8b\u5982\uff1a3000");
        a("RADAR", "Pok\u00e9 Radar (10 W)|Pok\u00e9 Radar (10 W)|Pok\u00e9radar (10 W)|Pok\u00e9 Radar (10 W)|Pok\u00e9 Radar (10 W)|\u30dd\u30b1\u30c8\u30ec (10 W)|Pok\u00e9 Radar (10 W)|\u5b9d\u53ef\u8ffd\u8e2a\uff0810 W\uff09");
        a("ZAHORI", "Zahor\u00ed (3 W)|Dowsing (3 W)|Itemradar (3 W)|Cherch\u2019Objet (3 W)|Ricerca Strumenti (3 W)|\u30c0\u30a6\u30b8\u30f3\u30b0 (3 W)|Busca de itens (3 W)|\u63a2\u5b9d\uff083 W\uff09");
        a("CONECTAR", "Conectar con la otra instancia|Connect with the other instance|Mit der anderen Instanz verbinden|Se connecter \u00e0 l\u2019autre instance|Collega l\u2019altra istanza|\u3082\u3046\u4e00\u65b9\u306e\u30a4\u30f3\u30b9\u30bf\u30f3\u30b9\u3068\u901a\u4fe1|Conectar com a outra inst\u00e2ncia|\u4e0e\u53e6\u4e00\u4e2a\u5b9e\u4f8b\u8fde\u63a5");
        a("DESACTIVAR", "Desactivar Pok\u00e9walker|Turn off Pok\u00e9walker|Pok\u00e9walker deaktivieren|D\u00e9sactiver le Pok\u00e9walker|Disattiva Pok\u00e9walker|\u30dd\u30b1\u30a6\u30a9\u30fc\u30ab\u30fc\u3092\u30aa\u30d5\u306b\u3059\u308b|Desativar Pok\u00e9walker|\u505c\u7528\u8ba1\u6b65\u5668");
        a("ESTADO", "Pasos de hoy: %1$s\nPasos totales: %2$s\nVatios: %3$s\nPok\u00e9mon de paseo: %4$s|Steps today: %1$s\nTotal steps: %2$s\nWatts: %3$s\nPok\u00e9mon on a stroll: %4$s|Schritte heute: %1$s\nSchritte gesamt: %2$s\nWatt: %3$s\nPok\u00e9mon auf Spaziergang: %4$s|Pas aujourd\u2019hui : %1$s\nPas au total : %2$s\nWatts : %3$s\nPok\u00e9mon en balade : %4$s|Passi di oggi: %1$s\nPassi totali: %2$s\nWatt: %3$s\nPok\u00e9mon a passeggio: %4$s|\u4eca\u65e5\u306e\u6b69\u6570: %1$s\n\u5408\u8a08\u6b69\u6570: %2$s\n\u30ef\u30c3\u30c8: %3$s\n\u304a\u3055\u3093\u307d\u4e2d\u306e\u30dd\u30b1\u30e2\u30f3: %4$s|Passos de hoje: %1$s\nPassos totais: %2$s\nWatts: %3$s\nPok\u00e9mon passeando: %4$s|\u4eca\u65e5\u6b65\u6570\uff1a%1$s\n\u603b\u6b65\u6570\uff1a%2$s\n\u74e6\u7279\uff1a%3$s\n\u6563\u6b65\u4e2d\u7684\u5b9d\u53ef\u68a6\uff1a%4$s");
        a("SI", "s\u00ed|yes|ja|oui|s\u00ec|\u3042\u308a|sim|\u6709");
        a("NO", "no|no|nein|non|no|\u306a\u3057|n\u00e3o|\u65e0");
        a("SIN_JUEGO", "Abre primero HeartGold o SoulSilver.|Open HeartGold or SoulSilver first.|\u00d6ffne zuerst HeartGold oder SoulSilver.|Ouvrez d\u2019abord HeartGold ou SoulSilver.|Apri prima HeartGold o SoulSilver.|\u5148\u306b HeartGold \u304b SoulSilver \u3092\u8d77\u52d5\u3057\u3066\u304f\u3060\u3055\u3044\u3002|Abra primeiro HeartGold ou SoulSilver.|\u8bf7\u5148\u6253\u5f00\u300a\u5fc3\u91d1\u300b\u6216\u300a\u9b42\u94f6\u300b\u3002");
        a("ACTIVADO", "Pok\u00e9walker activado.|Pok\u00e9walker turned on.|Pok\u00e9walker aktiviert.|Pok\u00e9walker activ\u00e9.|Pok\u00e9walker attivato.|\u30dd\u30b1\u30a6\u30a9\u30fc\u30ab\u30fc\u3092\u30aa\u30f3\u306b\u3057\u307e\u3057\u305f\u3002|Pok\u00e9walker ativado.|\u8ba1\u6b65\u5668\u5df2\u542f\u7528\u3002");
        a("NO_ACTIVADO", "No se pudo activar.|Could not turn it on.|Aktivieren fehlgeschlagen.|Impossible de l\u2019activer.|Impossibile attivarlo.|\u30aa\u30f3\u306b\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002|N\u00e3o foi poss\u00edvel ativar.|\u65e0\u6cd5\u542f\u7528\u3002");
        a("DESACTIVADO", "Pok\u00e9walker desactivado.|Pok\u00e9walker turned off.|Pok\u00e9walker deaktiviert.|Pok\u00e9walker d\u00e9sactiv\u00e9.|Pok\u00e9walker disattivato.|\u30dd\u30b1\u30a6\u30a9\u30fc\u30ab\u30fc\u3092\u30aa\u30d5\u306b\u3057\u307e\u3057\u305f\u3002|Pok\u00e9walker desativado.|\u8ba1\u6b65\u5668\u5df2\u505c\u7528\u3002");
        a("OCUPADO", "El juego se est\u00e1 comunicando. Espera unos segundos.|The game is communicating. Wait a few seconds.|Das Spiel kommuniziert gerade. Warte ein paar Sekunden.|Le jeu communique. Patientez quelques secondes.|Il gioco sta comunicando. Attendi qualche secondo.|\u30b2\u30fc\u30e0\u304c\u901a\u4fe1\u4e2d\u3067\u3059\u3002\u6570\u79d2\u304a\u5f85\u3061\u304f\u3060\u3055\u3044\u3002|O jogo est\u00e1 se comunicando. Aguarde alguns segundos.|\u6e38\u620f\u6b63\u5728\u901a\u4fe1\uff0c\u8bf7\u7a0d\u7b49\u51e0\u79d2\u3002");
        a("RANGO", "Escribe un n\u00famero de pasos entre 1 y 10000.|Enter between 1 and 10000 steps.|Gib 1 bis 10000 Schritte ein.|Saisissez entre 1 et 10000 pas.|Inserisci da 1 a 10000 passi.|1\uff5e10000\u6b69\u3092\u5165\u529b\u3057\u3066\u304f\u3060\u3055\u3044\u3002|Digite de 1 a 10000 passos.|\u8bf7\u8f93\u5165 1 \u5230 10000 \u6b65\u3002");
        a("ERROR_PASOS", "No se pudieron a\u00f1adir los pasos.|Could not add the steps.|Schritte konnten nicht hinzugef\u00fcgt werden.|Impossible d\u2019ajouter les pas.|Impossibile aggiungere i passi.|\u6b69\u6570\u3092\u8ffd\u52a0\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002|N\u00e3o foi poss\u00edvel adicionar os passos.|\u65e0\u6cd5\u6dfb\u52a0\u6b65\u6570\u3002");
        a("SUMADOS", "Pasos a\u00f1adidos: %1$s.|Added %1$s steps.|%1$s Schritte hinzugef\u00fcgt.|%1$s pas ajout\u00e9s.|Aggiunti %1$s passi.|%1$s\u6b69\u3092\u8ffd\u52a0\u3057\u307e\u3057\u305f\u3002|%1$s passos adicionados.|\u5df2\u6dfb\u52a0 %1$s \u6b65\u3002");
        a("SIN_PASEO", "Primero env\u00eda un Pok\u00e9mon de paseo desde el juego.|First send a Pok\u00e9mon on a stroll from the game.|Schicke zuerst im Spiel ein Pok\u00e9mon auf Spaziergang.|Envoyez d\u2019abord un Pok\u00e9mon en balade depuis le jeu.|Prima manda un Pok\u00e9mon a passeggio dal gioco.|\u5148\u306b\u30b2\u30fc\u30e0\u304b\u3089\u30dd\u30b1\u30e2\u30f3\u3092\u304a\u3055\u3093\u307d\u306b\u51fa\u3057\u3066\u304f\u3060\u3055\u3044\u3002|Primeiro envie um Pok\u00e9mon para passear pelo jogo.|\u8bf7\u5148\u5728\u6e38\u620f\u4e2d\u9001\u4e00\u53ea\u5b9d\u53ef\u68a6\u53bb\u6563\u6b65\u3002");
        a("FALTAN", "No tienes suficientes vatios: cuesta %1$s y tienes %2$s.|Not enough watts: it costs %1$s and you have %2$s.|Zu wenig Watt: kostet %1$s, du hast %2$s.|Pas assez de watts : co\u00fbt %1$s, vous avez %2$s.|Watt insufficienti: costa %1$s, ne hai %2$s.|\u30ef\u30c3\u30c8\u304c\u8db3\u308a\u307e\u305b\u3093\u3002\u5fc5\u8981: %1$s\u3001\u6240\u6301: %2$s\u3002|Watts insuficientes: custa %1$s e voc\u00ea tem %2$s.|\u74e6\u7279\u4e0d\u8db3\uff1a\u9700\u8981 %1$s\uff0c\u73b0\u6709 %2$s\u3002");
        a("LLENO", "No se pudo. Puede que ya tengas 3 en este paseo.|That didn't work. You may already have 3 on this stroll.|Fehlgeschlagen. Vielleicht hast du auf diesem Spaziergang schon 3.|\u00c9chec. Vous en avez peut-\u00eatre d\u00e9j\u00e0 3 pour cette balade.|Non riuscito. Forse ne hai gi\u00e0 3 in questa passeggiata.|\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002\u3053\u306e\u304a\u3055\u3093\u307d\u3067\u306f\u3082\u30463\u3064\u3042\u308b\u304b\u3082\u3057\u308c\u307e\u305b\u3093\u3002|N\u00e3o foi poss\u00edvel. Talvez voc\u00ea j\u00e1 tenha 3 neste passeio.|\u5931\u8d25\u3002\u672c\u6b21\u6563\u6b65\u53ef\u80fd\u5df2\u7ecf\u6709 3 \u4e2a\u4e86\u3002");
        a("ATRAPADO", "Has atrapado: %1$s. Lo recibir\u00e1s cuando tu Pok\u00e9mon vuelva del paseo.|Caught: %1$s. Return from the stroll in the game to receive it.|Gefangen: %1$s. Beende den Spaziergang im Spiel, um es zu erhalten.|Attrap\u00e9 : %1$s. Faites revenir la balade dans le jeu pour le recevoir.|Catturato: %1$s. Fai tornare la passeggiata nel gioco per riceverlo.|%1$s\u3092\u6355\u307e\u3048\u307e\u3057\u305f\u3002\u30b2\u30fc\u30e0\u3067\u304a\u3055\u3093\u307d\u304b\u3089\u623b\u3059\u3068\u53d7\u3051\u53d6\u308c\u307e\u3059\u3002|Capturado: %1$s. Traga o passeio de volta no jogo para receb\u00ea-lo.|\u6355\u6349\u5230\uff1a%1$s\u3002\u5728\u6e38\u620f\u4e2d\u7ed3\u675f\u6563\u6b65\u5373\u53ef\u9886\u53d6\u3002");
        a("ENCONTRADO", "Has encontrado: %1$s. Lo recibir\u00e1s cuando tu Pok\u00e9mon vuelva del paseo.|Found: %1$s. Bring your Pok\u00e9mon back to receive it.|Gefunden: %1$s. Hole dein Pok\u00e9mon zur\u00fcck, um es zu erhalten.|Trouv\u00e9 : %1$s. Faites revenir votre Pok\u00e9mon pour le recevoir.|Trovato: %1$s. Fai tornare il Pok\u00e9mon per riceverlo.|%1$s\u3092\u898b\u3064\u3051\u307e\u3057\u305f\u3002\u30dd\u30b1\u30e2\u30f3\u3092\u623b\u3059\u3068\u53d7\u3051\u53d6\u308c\u307e\u3059\u3002|Encontrado: %1$s. Traga seu Pok\u00e9mon de volta para receber.|\u627e\u5230\uff1a%1$s\u3002\u5e26\u56de\u5b9d\u53ef\u68a6\u5373\u53ef\u9886\u53d6\u3002");
        a("SIN_OTRO", "La otra instancia a\u00fan no tiene Pok\u00e9walker. Abre all\u00ed el juego.|The other instance has no Pok\u00e9walker yet. Open the game there.|Die andere Instanz hat noch keinen Pok\u00e9walker. \u00d6ffne dort das Spiel.|L\u2019autre instance n\u2019a pas encore de Pok\u00e9walker. Ouvrez-y le jeu.|L\u2019altra istanza non ha ancora un Pok\u00e9walker. Apri l\u00ec il gioco.|\u3082\u3046\u4e00\u65b9\u306b\u306f\u307e\u3060\u30dd\u30b1\u30a6\u30a9\u30fc\u30ab\u30fc\u304c\u3042\u308a\u307e\u305b\u3093\u3002\u305d\u3061\u3089\u3067\u30b2\u30fc\u30e0\u3092\u8d77\u52d5\u3057\u3066\u304f\u3060\u3055\u3044\u3002|A outra inst\u00e2ncia ainda n\u00e3o tem Pok\u00e9walker. Abra o jogo l\u00e1.|\u53e6\u4e00\u4e2a\u5b9e\u4f8b\u8fd8\u6ca1\u6709\u8ba1\u6b65\u5668\u3002\u8bf7\u5728\u90a3\u91cc\u6253\u5f00\u6e38\u620f\u3002");
        a("FALTA_MIO", "Primero env\u00eda un Pok\u00e9mon de paseo en esta instancia.|First send a Pok\u00e9mon on a stroll in this instance.|Schicke zuerst in dieser Instanz ein Pok\u00e9mon auf Spaziergang.|Envoyez d\u2019abord un Pok\u00e9mon en balade dans cette instance.|Prima manda un Pok\u00e9mon a passeggio in questa istanza.|\u5148\u306b\u3053\u3061\u3089\u3067\u30dd\u30b1\u30e2\u30f3\u3092\u304a\u3055\u3093\u307d\u306b\u51fa\u3057\u3066\u304f\u3060\u3055\u3044\u3002|Primeiro envie um Pok\u00e9mon para passear nesta inst\u00e2ncia.|\u8bf7\u5148\u5728\u6b64\u5b9e\u4f8b\u9001\u4e00\u53ea\u5b9d\u53ef\u68a6\u53bb\u6563\u6b65\u3002");
        a("FALTA_OTRO", "Falta enviar un Pok\u00e9mon de paseo en la otra instancia.|The other instance still needs to send a Pok\u00e9mon on a stroll.|In der anderen Instanz ist noch kein Pok\u00e9mon auf Spaziergang.|Aucun Pok\u00e9mon n\u2019est encore en balade dans l\u2019autre instance.|Nell\u2019altra istanza manca un Pok\u00e9mon a passeggio.|\u3082\u3046\u4e00\u65b9\u3067\u30dd\u30b1\u30e2\u30f3\u3092\u304a\u3055\u3093\u307d\u306b\u51fa\u3057\u3066\u304f\u3060\u3055\u3044\u3002|Falta enviar um Pok\u00e9mon para passear na outra inst\u00e2ncia.|\u53e6\u4e00\u4e2a\u5b9e\u4f8b\u8fd8\u9700\u8981\u9001\u4e00\u53ea\u5b9d\u53ef\u68a6\u53bb\u6563\u6b65\u3002");
        a("YA", "Ya se conectaron durante este paseo.|Already connected during this stroll.|Auf diesem Spaziergang bereits verbunden.|D\u00e9j\u00e0 connect\u00e9s pendant cette balade.|Gi\u00e0 collegati durante questa passeggiata.|\u3053\u306e\u304a\u3055\u3093\u307d\u3067\u306f\u3082\u3046\u901a\u4fe1\u3057\u307e\u3057\u305f\u3002|J\u00e1 se conectaram neste passeio.|\u672c\u6b21\u6563\u6b65\u4e2d\u5df2\u7ecf\u8fde\u63a5\u8fc7\u4e86\u3002");
        a("ERROR_REGALO", "No se pudo guardar el regalo.|Could not save the gift.|Geschenk konnte nicht gespeichert werden.|Impossible d\u2019enregistrer le cadeau.|Impossibile salvare il regalo.|\u30d7\u30ec\u30bc\u30f3\u30c8\u3092\u4fdd\u5b58\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\u3002|N\u00e3o foi poss\u00edvel salvar o presente.|\u65e0\u6cd5\u4fdd\u5b58\u793c\u7269\u3002");
        a("CONECTADOS", "\u00a1Conectados! Cada Pok\u00e9walker recibe un objeto, que llegar\u00e1 cuando su Pok\u00e9mon vuelva del paseo.|Connected. Each Pok\u00e9walker gets an item; it arrives when the Pok\u00e9mon returns.|Verbunden. Jeder Pok\u00e9walker erh\u00e4lt ein Item; es kommt an, wenn das Pok\u00e9mon zur\u00fcckkehrt.|Connect\u00e9s. Chaque Pok\u00e9walker re\u00e7oit un objet, remis au retour du Pok\u00e9mon.|Collegati. Ogni Pok\u00e9walker riceve uno strumento, consegnato al ritorno del Pok\u00e9mon.|\u901a\u4fe1\u3057\u307e\u3057\u305f\u3002\u305d\u308c\u305e\u308c\u9053\u5177\u3092\u3082\u3089\u3044\u3001\u30dd\u30b1\u30e2\u30f3\u304c\u623b\u308b\u3068\u5c4a\u304d\u307e\u3059\u3002|Conectados. Cada Pok\u00e9walker recebe um item, entregue quando o Pok\u00e9mon voltar.|\u8fde\u63a5\u6210\u529f\u3002\u53cc\u65b9\u5404\u5f97\u4e00\u4e2a\u9053\u5177\uff0c\u5b9d\u53ef\u68a6\u8fd4\u56de\u65f6\u9001\u8fbe\u3002");
    }

    private static String t(Activity act, String key) {
        String[] r = TEXT.get(key);
        if (r == null) return key;
        String lang = act.getResources().getConfiguration().locale.getLanguage();
        for (int i = 0; i < LANGS.length; i++) if (LANGS[i].equals(lang)) return r[i];
        return r[1];
    }

    /** Respuesta del nativo "CLAVE|dato|dato" en el idioma del telefono. */
    /** Cambia cada @s25{Pikachu} / @i17{Potion} por el nombre en el idioma del telefono. */
    private static String names(Activity act, String text) {
        String lang = act.getResources().getConfiguration().locale.getLanguage();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("@([si])(\\d+)\\{([^}]*)\\}").matcher(text);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String n = PwNames.get(lang, "s".equals(m.group(1)), Integer.parseInt(m.group(2)));
            if (n.length() == 0) n = m.group(3).length() > 0 ? m.group(3) : "-";
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(n));
        }
        return m.appendTail(out).toString();
    }

    private static String say(Activity act, String reply) {
        String[] p = reply.split("\\|", -1);
        Object[] args = new Object[p.length - 1];
        for (int i = 1; i < p.length; i++) args[i - 1] = TEXT.containsKey(p[i]) ? t(act, p[i]) : p[i];
        return names(act, String.format(t(act, p[0]), args));
    }

    /** La fila solo va en 64 bits. No se llama al nativo: antes de abrir un juego puede no estar cargado. */
    static boolean available() {
        return android.os.Build.VERSION.SDK_INT >= 23 && android.os.Process.is64Bit();
    }

    static void show(final Activity a) {
        String state;
        try {
            state = nativeWalker("estado");
        } catch (UnsatisfiedLinkError e) {
            state = "SIN_JUEGO";
        }
        final boolean off = "APAGADO".equals(state);
        final boolean noGame = "SIN_JUEGO".equals(state);
        AlertDialog.Builder b = Multiplayer.builder(a)
                .setTitle("Pok\u00E9walker")
                .setNegativeButton(t(a, "CERRAR"), null);
        if (noGame) {
            b.setMessage(say(a, state));
        } else if (off) {
            b.setMessage(t(a, "APAGADO"))
                    .setPositiveButton(t(a, "ACTIVAR"), new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) { result(a, nativeWalker("activar")); }
                    });
        } else {
            // un AlertDialog no muestra mensaje y lista a la vez: el estado va en el titulo
            TextView title = new TextView(b.getContext());
            title.setTextColor(Multiplayer.ink(a));
            title.setText("Pok\u00E9walker\n" + say(a, state));
            title.setTextSize(17);
            title.setPadding(48, 36, 48, 12);
            b.setCustomTitle(title);
            final TextView status = title;
            final boolean auto = autoOn(a);
            b.setItems(new String[] {t(a, "PANTALLA"), t(a, "SUMAR_PASOS"), t(a, auto ? "AUTO_OFF" : "AUTO_ON"), t(a, "RADAR"),
                    t(a, "ZAHORI"), t(a, "VER"), t(a, "RUTA"), t(a, "CONECTAR"), t(a, "MAS"), t(a, "AYUDA"), t(a, "DESACTIVAR")},
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int item) {
                            int i = item - 1;
                            if (item == 0) screen(a);
                            else if (i == 0) steps(a);
                            else if (i == 1) toggleAuto(a, !auto);
                            else if (i == 2) radar(a);
                            else if (i == 3) dowsing(a);
                            else if (i == 4) carried(a);
                            else if (i == 5) route(a);
                            else if (i == 6) result(a, nativeWalker("conectar"));
                            else if (i == 7) more(a);
                            else if (i == 8) help(a);
                            else {   // desactivar: tambien suelta el sensor
                                prefs(a).edit().putBoolean("auto", false).apply();
                                stopAll(a);
                                release(a);
                                result(a, nativeWalker("desactivar"));
                            }
                        }
                    });
            if (auto) { listen(a.getApplicationContext()); sync(a, status); }
        }
        Multiplayer.styled(b.create());
    }

    // ---- pasos automaticos: el contador del sensor es acumulado desde que se encendio el telefono ----
    private static SharedPreferences prefs(Context a) {
        return a.getSharedPreferences(Multiplayer.isSecond() ? "pw_2" : "pw_1", Context.MODE_PRIVATE);
    }

    /* Todo registro del sensor pasa por aqui, para poder soltarlo siempre:
     * keeper = escucha continua; reader = lectura de una vez (se suelta a los 10 s aunque no llegue nada). */
    private static SensorEventListener keeper, reader;
    private static android.os.Handler timer;

    /** Activados en esta instancia y sin un "Desactivar Pokewalker" posterior (en cualquiera de las dos). */
    private static boolean autoOn(Context c) {
        SharedPreferences p = c.getSharedPreferences(Multiplayer.isSecond() ? "pw_2" : "pw_1", Context.MODE_PRIVATE);
        return p.getBoolean("auto", false) && p.getLong("since", 0) > new java.io.File(c.getFilesDir(), "pw_stop").lastModified();
    }

    /* La otra instancia es otro proceso: se entera del apagado por este archivo. */
    private static void stopAll(Context c) {
        java.io.File f = new java.io.File(c.getFilesDir(), "pw_stop");
        try {
            new java.io.FileOutputStream(f).close();
        } catch (java.io.IOException ignored) {
        }
        f.setLastModified(System.currentTimeMillis());
    }

    private static void release(Context c) {
        SensorManager m = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        if (keeper != null) m.unregisterListener(keeper);
        if (reader != null) m.unregisterListener(reader);
        keeper = null;
        reader = null;
        if (timer != null) timer.removeCallbacksAndMessages(null);
    }

    /** La app se cerro desde recientes (lo llama KeepAlive). */
    static void stop(Context c) {
        release(c);
    }

    private static int created, started;   // pantallas existentes y visibles de este proceso
    private static boolean watching;

    /* Sin pantallas no hay sensor; visible suma al momento; minimizada pide los datos en lotes. */
    private static void watch(Application app) {
        if (watching) return;
        watching = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity a, Bundle b) { created++; }
            public void onActivityStarted(Activity a) {
                if (++started == 1) restart(a.getApplicationContext());
            }
            public void onActivityStopped(Activity a) {
                if (started > 0 && --started == 0 && !a.isChangingConfigurations()) restart(a.getApplicationContext());
            }
            public void onActivityDestroyed(Activity a) {
                if (created > 0 && --created == 0 && !a.isChangingConfigurations()) release(a.getApplicationContext());
            }
            public void onActivityResumed(Activity a) { }
            public void onActivityPaused(Activity a) { }
            public void onActivitySaveInstanceState(Activity a, Bundle b) { }
        });
    }

    private static void restart(Context c) {
        try {
            release(c);
        } catch (Throwable ignored) {
        }
        listen(c);
    }

    /* Registra el sensor solo con los pasos automaticos activados y la app abierta o minimizada.
     * Cada 15 s comprueba que siga activado. */
    static void listen(final Context c) {
        try {
            if (c instanceof Application) watch((Application) c);
            if (created == 0 || !available() || !autoOn(c)) {
                release(c);
                return;
            }
            if (keeper != null) return;
            SensorManager m = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
            Sensor sensor = m.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
            if (sensor == null) return;
            keeper = new SensorEventListener() {
                public void onSensorChanged(SensorEvent e) {
                    // minimizada no se escribe nada (salvo el punto de partida): se suma al volver
                    if (started > 0 || prefs(c).getLong("last", -1) < 0) count(c, (long) e.values[0]);
                }
                public void onAccuracyChanged(Sensor s, int accuracy) { }
            };
            // visible: sin espera; minimizada: lotes de hasta 1 minuto para gastar menos bateria
            m.registerListener(keeper, sensor, SensorManager.SENSOR_DELAY_NORMAL, started > 0 ? 0 : 60000000);
            if (timer == null) timer = new android.os.Handler(android.os.Looper.getMainLooper());
            timer.postDelayed(new Runnable() {
                public void run() {
                    if (keeper == null) return;
                    if (autoOn(c)) timer.postDelayed(this, 15000);
                    else release(c);
                }
            }, 15000);
        } catch (Throwable ignored) {
        }
    }

    /** Suma lo caminado desde la ultima lectura; si el juego no puede recibirlo, queda para la siguiente. */
    private static long count(Context c, long now) {
        try {
            if (!autoOn(c)) return 0;
            int boot = Settings.Global.getInt(c.getContentResolver(), "boot_count", 0);
            SharedPreferences p = prefs(c);
            long last = p.getLong("last", -1);
            long add = last < 0 ? 0 : boot == p.getInt("boot", boot) ? now - last : now;
            add = Math.max(0, Math.min(add, 99999));
            if (add > 0) {
                if (!nativeWalker("pasos:" + add).startsWith("SUMADOS")) return 0;
                events(c, add);
            }
            p.edit().putLong("last", now).putInt("boot", boot).apply();
            return add;
        } catch (Throwable e) {   // sin juego cargado el nativo puede no estar
            return 0;
        }
    }

    private static void toggleAuto(final Activity a, boolean on) {
        if (on) {
            SensorManager m = (SensorManager) a.getSystemService(Context.SENSOR_SERVICE);
            if (m.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) == null) { result(a, "SIN_SENSOR"); return; }
            String p = "android.permission.ACTIVITY_RECOGNITION";
            if (android.os.Build.VERSION.SDK_INT >= 29 && a.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                a.requestPermissions(new String[] {p}, 77);
                result(a, "PERMISO");
                return;
            }
        }
        // al activar se empieza a contar desde ahora
        prefs(a).edit().clear().putBoolean("auto", on).putLong("since", System.currentTimeMillis()).apply();
        listen(a.getApplicationContext());
        if (on) { sync(a, null); result(a, "AUTO_LISTO"); } else show(a);
    }

    private static void sync(final Activity a, final TextView status) {
        final SensorManager m = (SensorManager) a.getSystemService(Context.SENSOR_SERVICE);
        Sensor sensor = m.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        if (sensor == null) return;
        if (reader != null) m.unregisterListener(reader);
        reader = new SensorEventListener() {
            private boolean done;
            public void onSensorChanged(SensorEvent e) {
                if (done || !autoOn(a)) return;
                done = true;
                m.unregisterListener(this);
                // el menu ya esta a la vista: se actualizan los numeros
                if (count(a, (long) e.values[0]) > 0 && status != null) {
                    status.setText("Pok\u00E9walker\n" + say(a, nativeWalker("estado")));
                }
            }
            public void onAccuracyChanged(Sensor s, int accuracy) { }
        };
        final SensorEventListener mine = reader;
        m.registerListener(mine, sensor, SensorManager.SENSOR_DELAY_NORMAL);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            public void run() { m.unregisterListener(mine); }
        }, 10000);
    }

    // ---- minijuegos ----
    private static void dowsing(Activity a) {
        String r = nativeWalker("zahori");
        if (!r.startsWith("JUEGO|")) result(a, r);
        else grass(a, new java.util.Random().nextInt(6), 2, "");
    }

    private static void grass(final Activity a, final int hidden, final int tries, String hint) {
        String[] spots = new String[6];
        for (int i = 0; i < 6; i++) spots[i] = say(a, "HIERBA|" + (i + 1));
        TextView title = heading(a, (hint.length() > 0 ? t(a, hint) + "\n" : "") + say(a, "BUSCA|" + tries));
        Multiplayer.styled(back(a, Multiplayer.builder(a)).setCustomTitle(title).setCancelable(false)
                .setItems(spots, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) {
                        if (i == hidden) won(a, "zahori_ganar");
                        else if (tries <= 1) result(a, "NADA");
                        else grass(a, hidden, tries - 1, Math.abs(i - hidden) == 1 ? "CERCA" : "LEJOS");
                    }
                }).create());
    }

    private static void radar(Activity a) {
        String r = nativeWalker("radar");
        if (!r.startsWith("JUEGO|")) result(a, r);
        else search(a, names(a, r.substring(6)), 2);
    }

    /** Combate simplificado: cuanta menos vida tenga, mas facil atraparlo. */
    private static void battle(final Activity a, final String name, final int wild, final int you) {
        TextView title = heading(a, say(a, "COMBATE|" + name + "|" + wild + "|" + you));
        Multiplayer.styled(back(a, Multiplayer.builder(a)).setCustomTitle(title).setCancelable(false)
                .setItems(new String[] {t(a, "ATACAR"), t(a, "ESQUIVAR"), t(a, "CAPTURAR")},
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) {
                        java.util.Random random = new java.util.Random();
                        int w = wild, y = you;
                        if (i == 2) {
                            boolean caught = random.nextInt(100) < 25 + (4 - wild) * 20;
                            if (caught) won(a, "radar_ganar"); else result(a, "ESCAPO");
                            return;
                        }
                        if (i == 0) {
                            if (random.nextInt(10) < 3) y--;
                            else { w--; y--; }
                        } else if (random.nextBoolean()) {
                            w--;
                        }
                        if (w <= 0 || y <= 0) result(a, "ESCAPO");
                        else battle(a, name, w, y);
                    }
                }).create());
    }

    /** Radar: tocar el "!" en 3 segundos, "rounds" veces; despues empieza el combate. */
    private static void search(final Activity a, final String name, final int rounds) {
        final int hidden = new java.util.Random().nextInt(4);
        String[] spots = new String[4];
        for (int i = 0; i < 4; i++) spots[i] = say(a, "HIERBA|" + (i + 1)) + (i == hidden ? "  !" : "");
        final android.os.Handler handler = new android.os.Handler();
        final AlertDialog[] d = new AlertDialog[1];
        final Runnable late = new Runnable() {
            public void run() {
                if (!d[0].isShowing() || a.isFinishing()) return;
                d[0].dismiss();
                result(a, "ESCAPO");
            }
        };
        d[0] = Multiplayer.builder(a).setCustomTitle(heading(a, t(a, "TOCA"))).setCancelable(false)
                .setNegativeButton(t(a, "ATRAS"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface x, int w) {
                        handler.removeCallbacks(late);
                        show(a);
                    }
                })
                .setItems(spots, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface x, int i) {
                        handler.removeCallbacks(late);
                        if (i != hidden) result(a, "ESCAPO");
                        else if (rounds > 1) search(a, name, rounds - 1);
                        else battle(a, name, 4, 4);
                    }
                }).create();
        Multiplayer.styled(d[0]);
        handler.postDelayed(late, 3000);
    }

    /** Guarda lo ganado; con 3 ya guardados, deja elegir cual reemplazar. */
    private static void won(final Activity a, final String command) {
        String r = nativeWalker(command);
        if (!r.startsWith("ELIGE|")) { result(a, r); return; }
        String[] p = names(a, r).split("\\|");
        Multiplayer.styled(back(a, Multiplayer.builder(a)).setCustomTitle(heading(a, t(a, "ELIGE")))
                .setItems(new String[] {p[1], p[2], p[3]}, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) { result(a, nativeWalker(command + ":" + i)); }
                }).create());
    }

    private static void more(final Activity a) {
        Multiplayer.styled(back(a, Multiplayer.builder(a)).setTitle(t(a, "MAS"))
                .setItems(new String[] {t(a, "DESVINCULAR"), t(a, "REINICIAR")}, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, final int i) {
                        Multiplayer.styled(Multiplayer.builder(a).setTitle(t(a, i == 0 ? "DESVINCULAR" : "REINICIAR"))
                                .setMessage(t(a, "AVISO")).setNegativeButton(t(a, "ATRAS"), new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface x, int w) { more(a); }
                                })
                                .setPositiveButton(t(a, "OK"), new DialogInterface.OnClickListener() {
                                    public void onClick(DialogInterface x, int w) {
                                        String r = nativeWalker(i == 0 ? "desvincular" : "reiniciar");
                                        if ("HECHO".equals(r)) prefs(a).edit().remove("events").remove("pool").apply();
                                        result(a, r);
                                    }
                                }).create());
                    }
                }).create());
    }

    /* Sucesos: diario propio de la app (uno cada 500 pasos con un Pokemon de paseo); no llega al juego. */
    private static void events(Context a, long steps) {
        if (!nativeWalker("estado").endsWith("|SI")) return;
        SharedPreferences p = prefs(a);
        long pool = p.getLong("pool", 0) + steps;
        String log = p.getString("events", "");
        for (long n = Math.min(pool / 500, 5); n > 0; n--) log += "E" + (1 + new java.util.Random().nextInt(4)) + ",";
        String[] all = log.split(",");
        StringBuilder last = new StringBuilder();
        for (int i = Math.max(0, all.length - 5); i < all.length; i++) if (all[i].length() > 0) last.append(all[i]).append(',');
        p.edit().putLong("pool", pool % 500).putString("events", last.toString()).apply();
    }

    /** Los Pokemon del paseo actual: probabilidad por intento o pasos que faltan. */
    private static void route(final Activity a) {
        String r = nativeWalker("ruta");
        if (!r.startsWith("RUTA|")) { result(a, r); return; }
        String[] p = names(a, r).split("\\|");
        String text = say(a, "RUTA_HOY|" + p[1]) + "\n";
        for (int i = 2; i + 2 < p.length; i += 3) {
            text += "\n" + ("0".equals(p[i + 2]) ? p[i] + ": " + p[i + 1] + " %"
                    : say(a, "FALTAN_PASOS|" + p[i] + "|" + p[i + 2]));
        }
        Multiplayer.styled(back(a, Multiplayer.builder(a)).setTitle(t(a, "RUTA")).setMessage(text)
                .create());
    }

    private static void carried(final Activity a) {
        String r = nativeWalker("llevas");
        if (!r.startsWith("LLEVAS|")) { result(a, r); return; }
        String text = say(a, r);
        String log = prefs(a).getString("events", "");
        if (log.length() > 0 && !r.startsWith("LLEVAS|-|")) {
            text += "\n\n" + t(a, "SUCESOS");
            for (String e : log.split(",")) text += "\n" + t(a, e);
        }
        Multiplayer.styled(back(a, Multiplayer.builder(a)).setTitle(t(a, "VER")).setMessage(text)
                .create());
    }

    /** Pantalla tipo aparato: izquierda y derecha eligen, el boton del centro abre. */
    private static void screen(final Activity a) {
        String state = nativeWalker("estado");
        if (!state.startsWith("ESTADO|")) { result(a, state); return; }
        final String[] p = state.split("\\|");
        final String[] options = {t(a, "RADAR"), t(a, "ZAHORI"), t(a, "VER")};
        final int[] sprite = decode(nativeWalker("imagen"));
        final int[] at = {0, 0};          // opcion, cuadro de la animacion
        final float unit = a.getResources().getDisplayMetrics().density;
        final ImageView view = new ImageView(a);
        view.setAdjustViewBounds(true);
        final Runnable draw = new Runnable() {
            public void run() {
                view.setImageBitmap(lcd(sprite, at[1], p[3] + " W", p[1], "< " + options[at[0]] + " >"));
            }
        };
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (16 * unit), (int) (16 * unit), (int) (16 * unit), 0);
        box.addView(view, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout keys = new LinearLayout(a);
        keys.setGravity(Gravity.CENTER);
        box.addView(keys);
        final AlertDialog d = back(a, Multiplayer.builder(a)).setView(box).create();
        String[] labels = {"\u25C0", "\u25CF", "\u25B6"};
        for (int k = 0; k < 3; k++) {
            final int key = k;
            Button button = new Button(d.getContext());
            button.setText(labels[k]);
            button.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (key == 1) {
                        d.dismiss();
                        if (at[0] == 0) radar(a);
                        else if (at[0] == 1) dowsing(a);
                        else carried(a);
                        return;
                    }
                    at[0] = (at[0] + (key == 0 ? 2 : 1)) % 3;
                    draw.run();
                }
            });
            keys.addView(button);
        }
        draw.run();
        Multiplayer.styled(d);
        final android.os.Handler handler = new android.os.Handler();
        handler.postDelayed(new Runnable() {
            public void run() {
                if (!d.isShowing() || a.isFinishing()) return;
                at[1] ^= 1;
                draw.run();
                handler.postDelayed(this, 500);
            }
        }, 500);
    }

    /** Imagen del aparato: franjas de 8 filas, 2 bytes por columna; null si no hay. */
    private static int[] decode(String hex) {
        if (hex.length() != 3072) return null;
        int[] shade = {0xFFC3CFB0, 0xFF8E9A7E, 0xFF59634E, 0xFF1F2419};
        int[] out = new int[64 * 48 * 2];
        boolean any = false;
        for (int frame = 0; frame < 2; frame++)
            for (int y = 0; y < 48; y++)
                for (int x = 0; x < 64; x++) {
                    int at = (frame * 768 + (y / 8) * 128 + x * 2) * 2;
                    int high = Integer.parseInt(hex.substring(at, at + 2), 16) >> (y % 8) & 1;
                    int low = Integer.parseInt(hex.substring(at + 2, at + 4), 16) >> (y % 8) & 1;
                    any |= (high | low) != 0;
                    out[frame * 3072 + y * 64 + x] = shade[high * 2 + low];
                }
        return any ? out : null;
    }

    private static Bitmap lcd(int[] sprite, int frame, String watts, String steps, String option) {
        Bitmap b = Bitmap.createBitmap(384, 256, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        canvas.drawColor(0xFFC3CFB0);
        if (sprite != null) {
            Bitmap small = Bitmap.createBitmap(sprite, frame * 3072, 64, 64, 48, Bitmap.Config.ARGB_8888);
            canvas.drawBitmap(Bitmap.createScaledBitmap(small, 256, 192, false), 64, 8, null);
        }
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xFF1F2419);
        paint.setTextSize(24);
        canvas.drawText(watts, 8, 28, paint);
        paint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(steps, 376, 28, paint);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(option, 192, 238, paint);
        return b;
    }

    /** Agrega "Atras" a una pantalla; el boton y la tecla del telefono vuelven al menu. */
    private static AlertDialog.Builder back(final Activity a, AlertDialog.Builder b) {
        return b.setNegativeButton(t(a, "ATRAS"), new DialogInterface.OnClickListener() {
            public void onClick(DialogInterface d, int w) { show(a); }
        }).setOnCancelListener(new DialogInterface.OnCancelListener() {
            public void onCancel(DialogInterface d) { show(a); }
        });
    }

    private static TextView heading(Activity a, String text) {
        TextView title = new TextView(Multiplayer.builder(a).getContext());
        title.setTextColor(Multiplayer.ink(a));
        title.setText(text);
        title.setTextSize(17);
        title.setPadding(48, 36, 48, 12);
        return title;
    }

    private static void steps(final Activity a) {
        AlertDialog.Builder b = back(a, Multiplayer.builder(a));
        final EditText input = new EditText(b.getContext());   // colores de la ventana, no de la pantalla
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint(t(a, "EJEMPLO"));
        b.setTitle(t(a, "SUMAR_PASOS")).setMessage(say(a, nativeWalker("cupo"))).setView(input)
                .setPositiveButton(t(a, "SUMAR"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String n = input.getText().toString().trim();
                        String r = nativeWalker("escritos:" + n);
                        if (r.startsWith("SUMADOS")) events(a, Long.parseLong(n));
                        result(a, r);
                    }
                });
        Multiplayer.styled(b.create());
    }

    /** Resumen de cada funcion y combinaciones para cuando se pierde la vinculacion. */
    private static void help(final Activity a) {
        String[][] items = {{"PANTALLA", "H_PANTALLA"}, {"SUMAR_PASOS", "H_SUMAR"}, {"H_AUTO_T", "H_AUTO"},
                {"RADAR", "H_RADAR"}, {"ZAHORI", "H_ZAHORI"}, {"VER", "H_VER"}, {"RUTA", "H_RUTA"},
                {"CONECTAR", "H_CONECTAR"}, {"MAS", "H_MAS"}, {"DESACTIVAR", "H_DESACTIVAR"}};
        StringBuilder text = new StringBuilder();
        for (String[] item : items) text.append("\u25CF ").append(t(a, item[0])).append('\n').append(t(a, item[1])).append("\n\n");
        text.append(t(a, "H_VINCULO")).append('\n').append(t(a, "AYUDA_TEXTO"));
        Multiplayer.styled(back(a, Multiplayer.builder(a)).setTitle(t(a, "AYUDA"))
                .setMessage(text.toString()).create());
    }

    private static void result(final Activity a, String text) {
        AlertDialog.Builder b = Multiplayer.builder(a).setTitle("Pok\u00E9walker").setMessage(say(a, text));
        if (text.startsWith("DESACTIVADO")) {
            b.setPositiveButton(t(a, "OK"), new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { show(a); }
            });
        } else {
            back(a, b);
        }
        Multiplayer.styled(b.create());
    }
}
