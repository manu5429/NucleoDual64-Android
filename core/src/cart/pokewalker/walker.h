/* Puente entre el chip infrarrojo del cartucho (ir.c) y el Pokewalker virtual. */
#ifndef SEEDLESSDS_WALKER_H
#define SEEDLESSDS_WALKER_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
void walker_load(uint32_t game_code);        /* cartucho cargado o reiniciado */
int walker_active(void);
void walker_send(const uint8_t *data, size_t len);
int walker_poll(uint8_t *out, size_t max);
/* menu de la app: "estado", "activar", "desactivar", "pasos:N", "radar", "zahori". Devuelve texto en espanol. */
void walker_command(const char *cmd, char *out, size_t size);
void walker_saved(void);                     /* el juego escribio su memoria de guardado */
#ifdef __cplusplus
}
#endif
#endif
