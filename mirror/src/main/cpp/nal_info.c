// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 Apadev
#include "nal_info.h"

#include <stddef.h>

/* Offset of the next 00 00 01 / 00 00 00 01 start code at or after [from], or -1. Sets
 * *code_len to its length. */
static int next_start_code(const uint8_t *d, int len, int from, int *code_len) {
    for (int i = from; i + 3 <= len; i++) {
        if (d[i] == 0 && d[i + 1] == 0) {
            if (d[i + 2] == 1) {
                *code_len = 3;
                return i;
            }
            if (i + 4 <= len && d[i + 2] == 0 && d[i + 3] == 1) {
                *code_len = 4;
                return i;
            }
        }
    }
    return -1;
}

static bool is_parameter_set(int type, bool hevc) {
    if (hevc) return type == 32 || type == 33 || type == 34;  /* VPS, SPS, PPS */
    return type == 7 || type == 8;                             /* SPS, PPS */
}

static bool is_key_picture(int type, bool hevc) {
    if (hevc) return type >= 16 && type <= 21;  /* BLA, IDR, CRA (IRAP) */
    return type == 5;                           /* IDR */
}

static bool is_picture(int type, bool hevc) {
    if (hevc) return type >= 0 && type <= 31;   /* VCL */
    return type >= 1 && type <= 5;
}

nimovo_nal_info_t nimovo_nal_scan(const uint8_t *data, int length, bool hevc) {
    nimovo_nal_info_t info = {hevc ? NIMOVO_MIRROR_FLAG_HEVC : 0, 0, false};
    if (!data || length < 5) return info;
    int code_len = 0;
    int pos = next_start_code(data, length, 0, &code_len);
    if (pos != 0) return info;  /* also rejects UxPlay's "invalid" marker (first byte 1) */
    info.valid = true;
    bool leading_config = true;
    while (pos >= 0) {
        int header = pos + code_len;
        if (header >= length) break;
        if (data[header] & 0x80) {  /* forbidden_zero_bit */
            info.valid = false;
            break;
        }
        int type = hevc ? (data[header] >> 1) & 0x3f : data[header] & 0x1f;
        if (leading_config) {
            if (is_parameter_set(type, hevc)) {
                info.flags |= NIMOVO_MIRROR_FLAG_CONFIG;
            } else {
                leading_config = false;
                if (info.flags & NIMOVO_MIRROR_FLAG_CONFIG) info.config_size = pos;
            }
        }
        if (is_key_picture(type, hevc)) info.flags |= NIMOVO_MIRROR_FLAG_KEY;
        /* Parameter sets come first: once a picture is seen nothing later changes the flags. */
        if (is_picture(type, hevc)) break;
        pos = next_start_code(data, length, header + 1, &code_len);
    }
    if (leading_config && (info.flags & NIMOVO_MIRROR_FLAG_CONFIG)) info.config_size = length;
    return info;
}
