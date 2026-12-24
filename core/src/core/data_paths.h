#ifndef SEEDLESS_CORE_DATA_PATHS_H
#define SEEDLESS_CORE_DATA_PATHS_H

#define DATA_SYSTEM_DIR             "DraStic"
#define DATA_USER_DIR               "User"

#define DATA_BIOS9_REAL             "nds_bios_arm9.bin"
#define DATA_BIOS9_REPLACEMENT      "drastic_bios_arm9.bin"
#define DATA_BIOS7_REAL             "nds_bios_arm7.bin"
#define DATA_BIOS7_REPLACEMENT      "drastic_bios_arm7.bin"
#define DATA_FIRMWARE_MODIFIED      "nds_firmware_modified.bin"
/* firmware boot (real DS menu): its own copy of the firmware, so changes made inside the DS menu persist
 * and never mix with the fake image used when a game boots directly */
#define DATA_FIRMWARE_BOOT          "nds_firmware_boot.bin"
#define DATA_FIRMWARE_BOOT_SYNC     "nds_firmware_boot.sync"

#define DATA_CONFIG_GLOBAL          "drastic.cfg"
#define DATA_CONFIG_PER_GAME_FMT    "%s.cfg"
#define DATA_CONFIG_ALT             "drastic.cf2"

#define SCRIPT_GLOBAL_TABLE          "drastic"

#define DATA_DLDI_IMAGE_FMT         "%s%cdrastic_dldi.img"
#define DATA_DLDI_IMAGE_ERROR       "Couldn't load drastic_dldi.img: "

#endif
