#ifndef SEEDLESSDS_CART_IR_H
#define SEEDLESSDS_CART_IR_H
#include <stdint.h>
#include "cart.h"
/* Puerto AUXSPI del cartucho: en los juegos con infrarrojo delante de la memoria de guardado esta el chip IR. */
uint32_t cart_aux_transfer(cart_t *cart, uint32_t value);
void cart_aux_release(cart_t *cart);
#endif
