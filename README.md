# NúcleoDual64

Este es un proyecto hecho para seguir disfrutando los juegos de Nintendo DS en teléfonos Android de 64 y 32 bits, con multijugador y varias mejoras.

**Versión actual: 2.7.2 BETA para 64 y 32 bits.** La app ahora se llama **DraStic+**. La de 32 bits ya tiene 2da instancia, Wi-Fi local, WFC y firmware/BIOS, pero no las funciones de infrarrojo ni el Pokéwalker.

Antes de seguir, algo importante: **no es una versión oficial de DraStic**. No tengo relación con sus creadores y ellos no dan soporte a este proyecto. Aquí tampoco encontrarás juegos, BIOS ni el APK de DraStic: cada persona usa su propia copia.

## «Conflicto con un paquete»: cómo arreglarlo

Este error sale cuando la versión instalada tiene otra firma. Hay que desinstalar la versión anterior antes de instalar la nueva. Importante: haz una copia de tus partidas antes de desinstalar, o podrías perderlas.

1. Abre la versión anterior y exporta tus partidas y estados guardados fuera de la carpeta de la app.
2. Comprueba que los archivos copiados estén ahí.
3. Desinstala la versión anterior: Ajustes → Apps → DraStic → Desinstalar. Esto puede borrar los datos de la app.
4. Instala la versión nueva, ábrela e importa tus partidas.

## Qué necesitas

- Para la versión de 64 bits: Android 7.0 o superior y un teléfono que admita apps de 64 bits (arm64-v8a). Usa el motor SeedlessDS-Core, reconstruido a partir de DraStic. Algunos teléfonos de 64 bits también admiten apps de 32 bits.
- Para la versión de 32 bits: Android 7.0 o superior y un teléfono que admita apps de 32 bits.
- Tu propia copia de DraStic r2.6.0.4a.

Si algo falla, cuéntalo en la pestaña *Issues*: di qué teléfono usas, tu versión de Android, el juego y qué estabas haciendo. Con eso es mucho más fácil encontrar el problema.

2ª instancia (32 y 64 bits): se recomiendan 4 GB de RAM (mínimo estimado: 3 GB).

## Qué hay de nuevo

por: ぐ manuel ゞ  
Última modificación: 30/12/2026

### Versión 2.7.2 (64 Bits) (unofficial)

- El nombre de la app cambió de DraStic a DraStic+.
- El infrarrojo entre teléfonos ahora pide confirmación y muestra quién está conectado con quién.
- Se agregó el botón Desconectar para el infrarrojo entre teléfonos.
- Se agregó infrarrojo entre las dos instancias: en 5ª gen funciona con el Metro Batalla, combates y otras funciones; en 4ª gen (HeartGold y SoulSilver), con el Pokéwalker.
- Ahora se puede usar el infrarrojo entre dos teléfonos por Wi-Fi local y ZeroTier.
- Se corrigió que dos teléfonos con el mismo apodo quedaran con la misma MAC en una sala.
- Con el infrarrojo entre teléfonos, los trucos solo funcionan si el anfitrión de la sala los permite.
- En el infrarrojo entre teléfonos, ahora cada jugador elige manualmente con quién conectarse dentro de la sala.
- Se agregaron las opciones del Pokéwalker.
- Se corrigieron fallos visuales de sprites en HeartGold y Platino.
- Se arregló la conectividad de Inazuma Eleven.
- Ahora el Wi-Fi local y ZeroTier funcionan entre dispositivos de 32 y 64 bits.

### Versión 2.7.2 (32 Bits) (unofficial)

- El nombre de la app cambió de DraStic a DraStic+.
- Se agregó soporte para una segunda instancia.
- Se agregó conectividad Wi-Fi local y WFC.
- Se agregó soporte para firmware y BIOS.
- Se agregó soporte para direcciones MAC.
- Se arregló la conectividad de Inazuma Eleven.
- Ahora el Wi-Fi local y ZeroTier funcionan entre dispositivos de 32 y 64 bits.

### Versión 2.7.1 Beta (64 y 32 Bits) (unofficial)
- Se agregó el sistema de actualizaciones.
- Se arreglaron algunos fallos gráficos (HeartGold, SoulSilver y Platino).
- Se añadieron más textos traducidos.
- Ahora el apagado del firmware DS cierra el emulador y regresa a la lista de juegos.

### Versión 2.7 (64 y 32 Bits) (unofficial)
> En 32 bits, el multijugador, la 2ª instancia, el firmware/BIOS, la MAC y la transferencia de Pokémon no estaban en la 2.7 ni en la 2.7.1; todo esto llegó en la 2.7.2.
- IMPORTANTE: esta NO es una versión oficial de DraStic. Es una versión no oficial y modificada, sin relación ni soporte de sus desarrolladores originales.
- Se agregó la selección de 6 idiomas: español, inglés, japonés, alemán, francés y portugués (Brasil).
- Se agregó un modo oscuro y claro.
- Se añadió una opción para importar directamente skins (fondos y controles).
- Se incorporó la opción de importar y exportar partidas guardadas en los formatos (.sav / .dsv).
- Se añadió la opción de importar y exportar Save States.
- Se agregó un administrador para gestionar los Save States y las partidas guardadas.
- Se añadió la posibilidad de descargar carátulas para los juegos, utilizar iconos personalizados y restaurar los iconos originales.
- Se incorporó la opción de añadir un cartucho de GBA y una partida guardada en formato (.sav) dentro de un juego. Esta función es compatible con títulos como Pokémon Platino, Diamante y Perla.
- Se agregó la posibilidad de utilizar configuraciones individuales para cada juego o mantener la configuración general del emulador.
- Se mejoró la personalización de los joysticks, permitiendo cambiar su tamaño, posición en pantalla y visibilidad.
- Se añadieron botones de Auto-Run, que permiten simular la pulsación continua de un botón táctil en pantalla. Esta función resulta útil en juegos como New Super Mario Bros. DS y Super Mario 64 DS.
- Se arregló el problema de guardado de partida de Pokémon Blanco/Negro 1 y 2.
- Se agregó la opción de elegir el formato de la partida (.sav / .dsv) a la hora de guardar.
- Se añadió en Opciones > Audio una opción para silenciar la música del juego mientras se usa el Modo Rápido.
- Se cambió la interfaz general del emulador.
- Ahora se mantendrá visible la barra de estado del sistema.
- Ahora puedes jugar con tus amigos en la misma red Wi-Fi (Ajustes > Multijugador/wifi): crea una sala, busca salas o entra con la IP del anfitrión. También funciona con ZeroTier.
- También puedes jugar por Internet con Nintendo WFC. Eliges un DNS por slot, lo pruebas y lo revisas o lo borras cuando quieras.
- La app busca salas sola en tu red (tarda unos 12 segundos) y te avisa cuando alguien crea una cerca. En Estado ves quién está conectado, tu IP y datos para resolver problemas. Para esto pide los permisos de Wi-Fi que necesita.
- Dentro de una sala hay un icono de chat para hablar con los demás mientras juegan.
- El anfitrión decide si se pueden usar trucos en la sala. Con WFC activado, los trucos y el avance rápido se apagan.
- Mientras estás en una sala o usas WFC no se pueden usar los estados guardados (tampoco desde la rueda de botones), y la app te explica por qué.
- «Sala activa» ahora sale en una tarjeta azul arriba de la ventana Local, justo encima de «Crear sala», para que se vea bien.
- Nuevo «Más opciones» en la lista de juegos (los 3 puntos): juegos con configuración propia, descargar todas las carátulas, restaurar los iconos originales y Usar Firmware y Bios: SÍ / NO.
- Nuevas opciones de MAC: la generada, generar una nueva o la del firmware.
- Ahora puedes abrir una 2da instancia y tener dos juegos a la vez en pantalla dividida. Tiene sus propios ajustes, guardados, usuario («instancia2») y MAC, y si cierras un juego ahí, la instancia 1 sigue abierta.
- En la lista de usuarios, toca «instancia2» para configurarla o borrarla, y mantén pulsado otro usuario para borrarlo.
- Antes no se podía cargar el firmware del DS. Ahora sí: en Ajustes > Firmware y BIOS eliges la carpeta con tus archivos y la app los copia sola, sin tocar los originales.
- Los juegos ya pueden arrancar desde el firmware y la BIOS del DS, algo necesario para el modo Descarga DS. Tu nombre, cumpleaños, idioma y color favorito de DraStic pasan al firmware, y lo que cambies en el menú del DS se guarda aparte. Necesitas 3 archivos de tu propia consola: nds_bios_arm7.bin, nds_bios_arm9.bin y nds_firmware.bin (también acepta bios7.bin, bios9.bin y firmware.bin).
- Ya se pueden pasar Pokémon entre generaciones: de GBA a 4ª gen con Pal Park, y de 4ª a 5ª gen con Poké Transfer (es experimental).
- Antes de pasar Pokémon, haz una copia de tus guardados («Exportar guardado» en la pantalla del juego): los Pokémon que pasas salen del juego de origen y no se pueden devolver.
- Todavía están en prueba el arranque desde firmware, Pal Park, Poké Transfer y el juego por WFC (que depende de servidores de la comunidad y a veces fallan). Pueden fallar según el juego.
- Créditos: el núcleo del motor de 64 bits es SeedlessDS-Core (GPL-3.0 o posterior). El Wi-Fi local y el WFC usan código de melonDS y ENet. Los detalles están en Ayuda > Licencias y créditos y en Acerca de.
- La Ayuda tiene un icono en cada fila, una fila nueva de «Licencias y créditos» y tres secciones nuevas en Instrucciones (la 9, la 10 y la 11).
- El registro de cambios ahora se muestra en tu idioma.
- «Sala activa» ahora también sale en azul dentro de la tarjeta «Local» del menú Multijugador, para saber a simple vista que hay una sala abierta. El botón flotante 1/2 se recoloca solo si cambia el tamaño de la ventana (pantalla dividida o girar el teléfono).
- Si tocas «2da Instancia» sin estar en pantalla dividida, ahora sale un aviso que explica cómo ponerla; puedes cancelar o abrir igual.
- Con las 2 instancias activas, «Detener multijugador» aparece desactivado para no romper la conexión entre ellas.
- Con las 2 instancias activas, «Cerrar sala» y «Salir de la sala» (ventana de sala y panel del chat) también quedan desactivados para no romper la conexión entre ellas.
- El DNS elegido en «Servidor DNS» ahora se aplica en cuanto guardas y reinicias el juego (antes solo al cerrar y volver a abrir el juego).
- En «Servidor DNS», «Slot 1/2/3» ahora se llama «Conexión 1/2/3», y el aviso dice «Cierra el emulador o reinicia el juego por completo para que se aplique».
- DNS personalizado: ahora puedes ponerle un nombre (opcional) a cada conexión; los avisos de error dicen si falla el DNS 1 o el DNS 2 y recuerdan que cada número va de 0 a 255. Los campos solo aceptan números y puntos, y «Conexión» ya no se parte en dos líneas.
- DNS: nueva opción «Vacío» (arriba de «Ninguno») que deja la conexión solo con el nombre Drastic y todo lo demás en blanco, y una X junto a cada conexión para ponerla en Vacío.
- DNS: al cambiar una conexión de un DNS elegido a «Ninguno», el DNS que la app puso dentro del juego se borra al reiniciar el juego. «Vacío» y «Ninguno» se aplican al guardar y reiniciar el juego o el emulador.
- DNS: los servidores de la lista ya elegidos en una conexión se desactivan en las otras. «Vacío» ahora dice «Vacío (sin datos)» y «Ninguno» dice «Ninguno (usa la conexión dentro del juego)»: tienes que poner el DNS dentro del juego.
- Wi-Fi local y ZeroTier: ahora los dos jugadores deben tener la misma versión de la app (se ve en Local y en Estado). Las salas de otra versión no aparecen en la búsqueda y, si te unes por IP, el aviso «Versión distinta» te dice que uses la misma versión o actualices la app con la otra persona.
- Ayuda: el paso 3 de WFC ahora explica «Vacío», «Ninguno», la X y los servidores desactivados, y hay viñetas nuevas sobre «Borrar DNS dentro del juego», cuándo se aplica «Vacío» y qué hacer si el juego no tiene ninguna conexión configurada.
- Versión distinta: el aviso ahora muestra también la versión del anfitrión, y el anfitrión recibe un aviso corto cuando alguien con otra versión intenta entrar a su sala.

## Análisis en VirusTotal

Al escanear el APK, en la pestaña «Relations» pueden salir IP (185.199.108.153 – 185.199.111.153) marcadas por 1 de 92 motores. Son las IP de GitHub Pages, que comparten muchísimas páginas; la app se conecta a manu5429.github.io para ver si hay actualizaciones. Esa marca es de la IP, no del archivo: el resultado del APK se ve en la pestaña «Detection».

## Gracias

Este proyecto se apoya en el trabajo de otras personas: DraStic es obra de Exophase y sus autores; el núcleo viene de SeedlessDS-Core; y la parte inalámbrica, de melonDS y WatermelonDS. Los créditos y licencias están en [LICENCIAS.md](LICENCIAS.md).

## Contenido

- `web/`: página que parchea tu APK para 64 o 32 bits.
- `parcheador/`: para computadora (necesita Node.js). Crea los mismos APK que la página; ver `LEEME.txt`.
- `core/`, `jni/`, `java/`, `patches/`, `tools/`: código fuente; ver `COMPILAR.md`.

## Créditos y licencias: el proyecto del Pokéwalker

La versión de 64 bits incluye un Pokéwalker virtual para Pokémon HeartGold y SoulSilver, que se comunica por infrarrojo. No hace falta el aparato real.

El protocolo y el modelo vienen de WatermelonDS y melonDS-android (rama melonds-pokewalker) de silver115, con licencia GPL-3.0 o posterior. Se basan en la investigación pública de Dmitry Grinberg, mamba2410, picowalker, melonDS-IR (DaveuRrr y Ceravia) y pret/pokeheartgold. Los nombres de Pokémon y objetos son de PokeAPI.

- [silver115/WatermelonDS](https://github.com/silver115/WatermelonDS)
- [Código fuente de este proyecto](https://github.com/manu5429/NucleoDual64-Android) (GPL-3.0)
- Más detalles en [NOTICE.md](NOTICE.md)
