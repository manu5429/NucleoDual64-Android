target_sources(recon_fn PRIVATE
    ${CMAKE_CURRENT_LIST_DIR}/backup.c
    ${CMAKE_CURRENT_LIST_DIR}/cart.c
    ${CMAKE_CURRENT_LIST_DIR}/encrypt.c
    ${CMAKE_CURRENT_LIST_DIR}/ir.c
    ${CMAKE_CURRENT_LIST_DIR}/pokewalker/walker.cpp
    ${CMAKE_CURRENT_LIST_DIR}/pokewalker/PwProtocol.cpp
    ${CMAKE_CURRENT_LIST_DIR}/pokewalker/EepromStore.cpp
    ${CMAKE_CURRENT_LIST_DIR}/pokewalker/PwText.cpp
    ${CMAKE_CURRENT_LIST_DIR}/pokewalker/VirtualPokewalker.cpp
    ${CMAKE_CURRENT_LIST_DIR}/slot2.c
)
