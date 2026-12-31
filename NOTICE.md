# Avisos de licencia y creditos

Esta es una version **no oficial y modificada** de DraStic. No tiene relacion con sus desarrolladores originales.

| Componente | Origen | Licencia |
|---|---|---|
| Codigo Wi-Fi / LAN / servicio WM (carpeta `core/third_party/melonds_wifi/`) | melonDS (c) equipo de melonDS; adaptado a traves de WatermelonDS | GPL-3.0-or-later |
| Nucleo de emulacion (carpeta `core/`) | SeedlessDS-Core | GPL-3.0-or-later |
| ENet 1.3.18 (carpeta `core/third_party/enet/`) | c) Lee Salzman | MIT |
| Lua, libarchive, unarr, LZMA SDK, zlib | ver `core/third_party/LICENSES.md` | MIT / BSD / LGPL-3.0 / dominio publico / zlib |

Los textos completos estan en `core/LICENSE`, `core/third_party/melonds_wifi/LICENSE` y `core/third_party/enet/LICENSE`.

## Obligaciones al distribuir el APK

- Conservar los avisos de copyright y los textos de licencia (Ayuda > "Licencias y creditos" muestra un resumen).
- Ofrecer el codigo fuente correspondiente de las partes GPL: este proyecto, las dependencias fijadas y los parches aplicados.
- Indicar aqui la direccion donde se publica ese codigo fuente: https://github.com/manu5429/NucleoDual64-Android.
- La base de DraStic (APK en `base/`) es software de terceros con sus propios terminos; no se cubre con las licencias de arriba.

## Pokewalker virtual (core/src/cart/pokewalker/)

Protocolo y modelo (Pw*, EepromStore*, VirtualPokewalker*) tomados de silver115/WatermelonDS y
silver115/melonDS-android, rama `melonds-pokewalker`, GPL-3.0-or-later. Basados en la investigacion publica de
Dmitry Grinberg, mamba2410 (reverse-pokewalker), picowalker, melonDS-IR (DaveuRrr, Ceravia) y pret/pokeheartgold.
`walker.cpp` y `walker.h` son el enlace con este proyecto.

- Nombres de Pokemon y objetos (java/PwNames.java): datos de PokeAPI (https://github.com/PokeAPI/pokeapi), licencia BSD-3-Clause.
