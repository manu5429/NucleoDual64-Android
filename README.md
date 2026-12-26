# NúcleoDual64

Este es un proyecto hecho para seguir disfrutando los juegos de Nintendo DS en teléfonos Android de 64 y 32 bits, con multijugador y varias mejoras.

**Importante:** el multijugador, el WFC, la 2da instancia y las demás funciones nuevas son solo de la versión de 64 bits (2.7.1 Beta). La de 32 bits (2.7.0 Beta) no las tiene.

Antes de seguir, algo importante: **no es una versión oficial de DraStic**. No tengo relación con sus creadores y ellos no dan soporte a este proyecto. Aquí tampoco encontrarás juegos, BIOS ni el APK de DraStic: cada persona usa su propia copia.

## Qué necesitas

- Android 8.0 o superior para la versión de 64 bits.
- Para la versión de 64 bits: procesador y sistema arm64-v8a. Usa el motor SeedlessDS-Core, reconstruido a partir de DraStic.
- Para la versión de 32 bits: Android 4.0 o superior y un teléfono que admita apps de 32 bits.
- Tu propia copia de DraStic r2.6.0.4a.

Si algo falla, cuéntalo en la pestaña *Issues*: di qué teléfono usas, tu versión de Android, el juego y qué estabas haciendo. Con eso es mucho más fácil encontrar el problema.

## Qué hay de nuevo

### Versión 2.7.1 Beta (64 Bits) (unofficial)
- Se agregó el sistema de actualizaciones.
- Se arreglaron algunos fallos gráficos (HeartGold, SoulSilver y Platino).
- Se añadieron más textos traducidos.
- Ahora el apagado del firmware DS cierra el emulador y regresa a la lista de juegos.
- Los iconos de Ayuda se ven en todos los idiomas.
- La Ayuda, el historial de cambios y «Licencias y créditos» salen en el idioma elegido.
- Los botones del menú principal también están en francés y portugués, y cambian al momento.
- Las filas de trucos y estados guardados se bloquean correctamente en cualquier idioma.

### Versión 2.7 (64 Bits) (unofficial)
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
- La app ahora funciona con un motor de 64 bits que se elige solo, y por eso se llama DraStic (64Bits).
- Esta versión solo funciona en teléfonos con procesador de 64 bits (arm64). Si tu teléfono es de 32 bits, no va a abrir.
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

por: ぐ manuel ゞ
Última modificación: 26/12/2026

## Gracias

Este proyecto se apoya en el trabajo de otras personas: DraStic es obra de Exophase y sus autores; el núcleo viene de SeedlessDS-Core; y la parte inalámbrica, de melonDS y WatermelonDS. Los créditos y licencias están en [LICENCIAS.md](LICENCIAS.md).

## Contenido

- `web/`: página que parchea tu APK para 64 o 32 bits.
- `parcheador-32bits/` y `parcheador-64bits/`: para computadora; ver `LEEME.txt`.
- `core/`, `jni/`, `java/`, `patches/`, `tools/`: código fuente; ver `COMPILAR.md`.
