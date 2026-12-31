#pragma once
/* Solo registro, igual en 32 y 64 bits: los mensajes entre los dos procesadores en los 5 s que siguen al
 * primer pedido wifi del juego, para ver en que paso se separan las dos versiones. */
#include <cstdint>
#include <cstdio>

struct WmIpcTrace
{
    uint64_t start = 0;
    unsigned lines = 0, count[2][32] = {};
    bool done = false;

    template <typename Out>
    void Add(int from7, uint32_t word, uint64_t nowMs, Out out)
    {
        const unsigned tag = word & 31u;
        if (done || (!start && (from7 || tag != 10u))) return;
        if (!start) start = nowMs;
        char text[128];
        if (nowMs - start > 5000)
        {
            done = true;
            for (int side = 0; side < 2; side++)
                for (unsigned t = 0; t < 32; t++)
                    if (count[side][t])
                    {
                        std::snprintf(text, sizeof text, "IPCTOTAL %s tag=%u veces=%u", side ? "a7>a9" : "a9>a7", t, count[side][t]);
                        out(text);
                    }
            return;
        }
        /* de cada tipo se anotan los primeros 40, para que el tactil o el sonido no tapen lo demas */
        if (++count[from7 ? 1 : 0][tag] > 40 || lines >= 600) return;
        lines++;
        std::snprintf(text, sizeof text, "IPC +%u %s tag=%u val=%08x", unsigned(nowMs - start),
                      from7 ? "a7>a9" : "a9>a7", tag, unsigned(word));
        out(text);
    }
};
