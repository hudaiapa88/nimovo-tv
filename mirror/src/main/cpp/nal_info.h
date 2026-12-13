// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
#pragma once

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Bits of the flags passed to MirrorNative.onVideo (keep in sync with MirrorNative.java). */
#define NIMOVO_MIRROR_FLAG_KEY    0x1  /* holds an IDR / IRAP picture */
#define NIMOVO_MIRROR_FLAG_CONFIG 0x2  /* starts with parameter sets (SPS/PPS, + VPS for HEVC) */
#define NIMOVO_MIRROR_FLAG_HEVC   0x4  /* H.265 rather than H.264 */

typedef struct {
    int flags;        /* NIMOVO_MIRROR_FLAG_* */
    int config_size;  /* bytes of leading parameter sets (0 when none); the picture follows */
    bool valid;       /* starts with an Annex B start code and every NAL header is sane */
} nimovo_nal_info_t;

/*
 * Scans one Annex B access unit as UxPlay's mirror thread delivers it (4-byte start codes,
 * parameter sets prepended to the first picture after a codec/size change; a first byte of 1
 * marks a unit UxPlay could not decrypt or parse).
 */
nimovo_nal_info_t nimovo_nal_scan(const uint8_t *data, int length, bool hevc);

#ifdef __cplusplus
}
#endif
