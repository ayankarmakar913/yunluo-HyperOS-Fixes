#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <jni.h>
#include <link.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

extern "C" {
#include "../libopenaptx/openaptx.h"
#define this dec_ctx
#include "../libldacdec/ldacdec.h"
#undef this
#include "../lhdc_v5_dec/decoder/lhdc_dec.h"
}

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AptxSinkExp", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AptxSinkExp", __VA_ARGS__)

static const uint8_t EXPECTED_BUILD_ID[16] = {
    0x7c, 0xf4, 0xaa, 0x83, 0xcc, 0x2d, 0x47, 0x95,
    0x83, 0x25, 0xc5, 0x9d, 0x44, 0x9d, 0xd3, 0x60
};

// Offsets verified against BuildId 7cf4aa83cc2d47958325c59d449dd360
static constexpr uintptr_t OFF_A2DP_CODECS_INIT           = 0x8f9120;
static constexpr uintptr_t OFF_APTX_CTOR                  = 0x914570;
static constexpr uintptr_t OFF_APTX_HD_CTOR               = 0x918a60;
static constexpr uintptr_t OFF_LDAC_CTOR                  = 0x91cbf0;
static constexpr uintptr_t OFF_OPUS_SINK_CTOR             = 0x92e5a0;
static constexpr uintptr_t OFF_LHDCV5_CTOR                = 0x936820;
static constexpr uintptr_t OFF_APTX_INIT_CODEC_CFG        = 0x914540;
static constexpr uintptr_t OFF_LDAC_SINK_INIT_CODEC_CFG   = 0x91cbc0;
static constexpr uintptr_t OFF_INIT_CODEC_CONFIG_WRAPPER  = 0x8fccd0;
static constexpr uintptr_t OFF_IS_EXT_CODEC               = 0x877ba0;
static constexpr uintptr_t OFF_IS_EXT_CODEC_IMPL          = 0x878ce0;
static constexpr uintptr_t OFF_IS_EXT_CODEC_GLOBAL_PTR    = 0xec9ae0;
static constexpr uintptr_t OFF_EXT_CODEC_CTOR             = 0x9037e0;
static constexpr uintptr_t OFF_VENDOR_IS_SINK_SUPPORTED   = 0x911fd0;
static constexpr uintptr_t OFF_VENDOR_CODEC_0x912060      = 0x912060;
static constexpr uintptr_t OFF_VENDOR_GET_SINK_CH_TYPE    = 0x912360;
static constexpr uintptr_t OFF_VENDOR_GET_DECODER_IFACE   = 0x912710;
static constexpr uintptr_t OFF_VENDOR_SINK_CODEC_INDEX    = 0x912a10;
static constexpr uintptr_t OFF_GET_TRACK_BITS_PER_SAMPLE  = 0x8fbcd0;
static constexpr uintptr_t OFF_AVDT_SCB_HDL_PKT_NO_FRAG   = 0x967340;
static constexpr uintptr_t OFF_AUDIO_TRACK_CREATE         = 0x7c4c30;
static constexpr uintptr_t OFF_LHDCV5_SRC_CAPS_BSS        = 0xed7170; // a2dp_lhdcv5_source_caps (.bss)
static constexpr uintptr_t OFF_AVDT_DISC_LHDC_SKIP        = 0x960390; // disable {} LHDC codec gate
static constexpr uintptr_t OFF_AVDT_DISC_LHDC_WL_SKIP     = 0x9604dc; // whitelist/blacklist skip branch
static constexpr uintptr_t OFF_SBC_SINK_MAX_BP            = 0x9067d4; // A2DP_InitCodecConfigSbcSink max_bitpool (0x35 -> 0x4c)
static constexpr uintptr_t OFF_SBC_MATCH_MAX_BP_LOG       = 0x904530; // A2DP_CodecInfoMatchesCapabilitySbc cap log (0x35 -> 0x4c)
static constexpr uintptr_t OFF_SBC_MATCH_MAX_BP_CMP       = 0x9045a8; // A2DP_CodecInfoMatchesCapabilitySbc cmp (0x35 -> 0x4c)
static constexpr uintptr_t OFF_SBC_ADJUST_MAX_BP          = 0x906e78; // A2DP_AdjustCodecSbc max_bitpool (0x35 -> 0x4c)
static constexpr uintptr_t OFF_SBC_ADJUST_MAX_BP_CMP      = 0x906e8c; // A2DP_AdjustCodecSbc cmp (0x35 -> 0x4c)
static constexpr uintptr_t OFF_CREATE_CODEC_JTAB_SLOT19   = 0x152afe + 19;
static constexpr uintptr_t OFF_INIT_CODEC_CFG_JTAB_SLOT19 = 0x152c50 + 17; // idx 19 (SINK_LDAC) - 2
static constexpr uintptr_t OFF_APTX_IS_SRC_SUPPORTED      = 0x913330;
static constexpr uintptr_t OFF_APTX_HD_IS_SRC_SUPPORTED   = 0x917b60;

static constexpr uint32_t CODEC_INDEX_SINK_APTX_HD = 19; // unused SINK_LDAC slot
static constexpr uint32_t CODEC_INDEX_SINK_APTX    = 21; // ext slot 21 (leaves slot 20 Opus Sink untouched)
static constexpr uint32_t CODEC_INDEX_SINK_LDAC    = 22; // ext slot 22
static constexpr uint32_t CODEC_INDEX_SINK_LHDCV5  = 23; // ext slot 23 (13/13 AvdtScb slots used in Dual mode)
static constexpr int32_t  CODEC_PRIO_SINK_LHDCV5   = 8003; // matches HyperOS 4 codecConfigPriorities
static constexpr int32_t  CODEC_PRIO_SINK_LDAC     = 5001;
static constexpr int32_t  CODEC_PRIO_SINK_APTX_HD  = 4001;
static constexpr int32_t  CODEC_PRIO_SINK_OPUS     = 3501; // > aptX Classic(3001) > AAC(2001) > SBC(1001)
static constexpr int32_t  CODEC_PRIO_SINK_APTX     = 3001;

struct BT_HDR {
    uint16_t event;
    uint16_t len;
    uint16_t offset;
    uint16_t layer_specific;
    uint8_t data[];
};

using decoded_data_callback_t = void (*)(uint8_t* p_buf, uint32_t len);

struct tA2DP_DECODER_INTERFACE {
    bool (*decoder_init)(decoded_data_callback_t decode_callback);
    void (*decoder_cleanup)();
    bool (*decoder_decode_packet)(BT_HDR* p_buf);
    void (*decoder_start)();
    void (*decoder_suspend)();
    void (*decoder_configure)(const uint8_t* p_codec_info);
};

// ---- State ----
static uintptr_t g_bt_base = 0;
static bool g_installed = false;
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static thread_local bool t_in_codecs_init = false;
static thread_local int t_aptx_hd_ctor_seen = 0;

// ---- Decoder state ----
static pthread_mutex_t g_dec_lock = PTHREAD_MUTEX_INITIALIZER;
static struct aptx_context* g_aptx_ctx = nullptr;
static int g_dec_is_hd = 1;
static decoded_data_callback_t g_decode_cb = nullptr;
static uint32_t g_pkt_count = 0;
static uint64_t g_total_in = 0;
static uint64_t g_total_out = 0;
static uint64_t g_total_dropped = 0;
static uint16_t g_aptx_seq = 0;
static bool g_avdt_bypass_logged = false;
static uint8_t  g_pcm24_buf[16384];
static int32_t  g_pcm32_buf[16384 / 3 + 16];

// ---- Originals ----
using fn_codecs_init_t = bool (*)(void*);
using fn_aptx_hd_ctor_t = void (*)(void*, int32_t);
using fn_ext_ctor_t = void (*)(void*, uint32_t, uint8_t);
using fn_is_ext_t = bool (*)(uint32_t);
using fn_init_codec_cfg_t = bool (*)(uint32_t, void*);
using fn_vinit_t = bool (*)(void*);
using fn_u8_info_t = bool (*)(const uint8_t*);
using fn_i32_info_t = int32_t (*)(const uint8_t*);
using fn_ptr_info_t = const void* (*)(const uint8_t*);
using fn_avdt_hdl_pkt_t = void (*)(void*, void*);
using fn_avdt_media_cb_t = void (*)(uint8_t, BT_HDR*, uint32_t, uint8_t);
using fn_audio_track_create_t = void* (*)(int, int, int);
using fn_aaudio_get_i32_t = int32_t (*)(void*);

static fn_codecs_init_t orig_codecs_init = nullptr;
static fn_aptx_hd_ctor_t orig_aptx_hd_ctor = nullptr;
static fn_aptx_hd_ctor_t orig_opus_sink_ctor = nullptr;
static fn_aptx_hd_ctor_t fn_aptx_ctor = nullptr;
static fn_aptx_hd_ctor_t fn_ldac_ctor = nullptr;
static fn_aptx_hd_ctor_t fn_lhdcv5_ctor = nullptr;
static fn_u8_info_t fn_aptx_init_codec_cfg = nullptr;
static fn_u8_info_t fn_ldac_sink_init_codec_cfg = nullptr;
static fn_ext_ctor_t orig_ext_ctor = nullptr;
static fn_init_codec_cfg_t orig_init_codec_cfg = nullptr;
static fn_avdt_hdl_pkt_t orig_avdt_hdl_pkt = nullptr;
static fn_audio_track_create_t orig_audio_track_create = nullptr;
static fn_aaudio_get_i32_t pfn_aaudio_get_cap = nullptr;
static fn_aaudio_get_i32_t pfn_aaudio_get_size = nullptr;
static fn_aaudio_get_i32_t pfn_aaudio_get_burst = nullptr;
static fn_u8_info_t orig_vendor_is_sink_supported = nullptr;
static fn_i32_info_t orig_vendor_0x912060 = nullptr;
static fn_i32_info_t orig_vendor_get_sink_ch_type = nullptr;
static fn_ptr_info_t orig_vendor_get_decoder_iface = nullptr;
static fn_i32_info_t orig_vendor_sink_codec_index = nullptr;
static fn_i32_info_t orig_get_track_bits = nullptr;
static fn_u8_info_t aptx_is_src_supported = nullptr;
static fn_u8_info_t aptx_hd_is_src_supported = nullptr;

static inline bool is_aptx_hd(const uint8_t* p) {
    if (!p || p[0] < 9 || p[1] > 0x0f || p[2] != 0xff) return false;
    uint32_t vid = (uint32_t)p[3] | ((uint32_t)p[4] << 8) | ((uint32_t)p[5] << 16) | ((uint32_t)p[6] << 24);
    uint16_t cid = (uint16_t)p[7] | ((uint16_t)p[8] << 8);
    return vid == 0x000000d7u && cid == 0x0024u;
}

static inline bool is_aptx_classic(const uint8_t* p) {
    if (!p || p[0] < 9 || p[1] > 0x0f || p[2] != 0xff) return false;
    uint32_t vid = (uint32_t)p[3] | ((uint32_t)p[4] << 8) | ((uint32_t)p[5] << 16) | ((uint32_t)p[6] << 24);
    uint16_t cid = (uint16_t)p[7] | ((uint16_t)p[8] << 8);
    return vid == 0x0000004fu && cid == 0x0001u;
}

static inline bool is_ldac(const uint8_t* p) {
    if (!p || p[0] < 10 || p[1] > 0x0f || p[2] != 0xff) return false;
    uint32_t vid = (uint32_t)p[3] | ((uint32_t)p[4] << 8) | ((uint32_t)p[5] << 16) | ((uint32_t)p[6] << 24);
    uint16_t cid = (uint16_t)p[7] | ((uint16_t)p[8] << 8);
    return vid == 0x0000012du && cid == 0x00aau;
}

static inline bool is_lhdcv5(const uint8_t* p) {
    if (!p || p[0] < 13 || p[1] > 0x0f || p[2] != 0xff) return false;
    uint32_t vid = (uint32_t)p[3] | ((uint32_t)p[4] << 8) | ((uint32_t)p[5] << 16) | ((uint32_t)p[6] << 24);
    uint16_t cid = (uint16_t)p[7] | ((uint16_t)p[8] << 8);
    return vid == 0x0000053au && cid == 0x4c35u;
}

static inline bool is_any_aptx(const uint8_t* p) {
    return is_aptx_hd(p) || is_aptx_classic(p);
}

static inline bool is_any_custom_sink(const uint8_t* p) {
    return is_aptx_hd(p) || is_aptx_classic(p) || is_ldac(p) || is_lhdcv5(p);
}

static inline const char* custom_codec_name(const uint8_t* p) {
    if (is_lhdcv5(p)) return "LHDC-V5";
    if (is_ldac(p)) return "LDAC";
    if (is_aptx_hd(p)) return "aptX-HD";
    if (is_aptx_classic(p)) return "aptX-Classic";
    return "?";
}

static void log_codec_bytes(const char* tag, const uint8_t* p) {
    if (!p) {
        LOGI("%s(null)", tag);
        return;
    }
    char hex[64] = {0};
    int n = p[0] + 1;
    if (n < 10) n = 10;
    if (n > 18) n = 18;
    int pos = 0;
    for (int i = 0; i < n && pos < 60; i++) {
        pos += snprintf(hex + pos, sizeof(hex) - pos, "%02x ", p[i]);
    }
    LOGI("%s len=%u bytes=[%s]", tag, p[0], hex);
}

// ---- aptX HD Decoder Interface ----
static bool aptx_dec_init_common(decoded_data_callback_t cb, int hd) {
    pthread_mutex_lock(&g_dec_lock);
    if (g_aptx_ctx) {
        aptx_finish(g_aptx_ctx);
        g_aptx_ctx = nullptr;
    }
    g_dec_is_hd = hd;
    g_aptx_ctx = aptx_init(hd);
    g_decode_cb = cb;
    g_pkt_count = 0;
    g_total_in = 0;
    g_total_out = 0;
    g_total_dropped = 0;
    bool ok = (g_aptx_ctx != nullptr);
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("decoder_init(hd=%d) ok=%d cb=%p", hd, ok, (void*)cb);
    return ok;
}

static bool aptx_hd_dec_init(decoded_data_callback_t cb) {
    return aptx_dec_init_common(cb, 1);
}

static bool aptx_classic_dec_init(decoded_data_callback_t cb) {
    return aptx_dec_init_common(cb, 0);
}

static void aptx_hd_dec_cleanup() {
    pthread_mutex_lock(&g_dec_lock);
    if (g_aptx_ctx) {
        aptx_finish(g_aptx_ctx);
        g_aptx_ctx = nullptr;
    }
    g_decode_cb = nullptr;
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("decoder_cleanup packets=%u in=%llu out=%llu dropped=%llu",
         g_pkt_count, (unsigned long long)g_total_in,
         (unsigned long long)g_total_out, (unsigned long long)g_total_dropped);
}

static void aptx_hd_dec_configure(const uint8_t* p_codec_info) {
    if (!p_codec_info) return;
    char hex[64] = {0};
    int n = p_codec_info[0] + 1;
    if (n > 18) n = 18;
    int pos = 0;
    for (int i = 0; i < n && pos < 60; i++) {
        pos += snprintf(hex + pos, sizeof(hex) - pos, "%02x ", p_codec_info[i]);
    }
    LOGI("decoder_configure len=%d bytes=[%s]", n, hex);
}

static void aptx_hd_dec_start() {
    LOGI("decoder_start");
}

static void aptx_hd_dec_suspend() {
    pthread_mutex_lock(&g_dec_lock);
    if (g_aptx_ctx) aptx_reset(g_aptx_ctx);
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("decoder_suspend packets=%u dropped=%llu", g_pkt_count, (unsigned long long)g_total_dropped);
}

static bool aptx_hd_dec_decode_packet(BT_HDR* p_buf) {
    if (!p_buf || p_buf->len == 0) return false;
    pthread_mutex_lock(&g_dec_lock);
    if (!g_aptx_ctx || !g_decode_cb) {
        pthread_mutex_unlock(&g_dec_lock);
        return false;
    }

    const uint8_t* payload = p_buf->data + p_buf->offset;
    size_t plen = p_buf->len;

    if (g_pkt_count < 5) {
        char hex[96] = {0};
        size_t show = plen < 24 ? plen : 24;
        int pos = 0;
        for (size_t i = 0; i < show && pos < 90; i++) {
            pos += snprintf(hex + pos, sizeof(hex) - pos, "%02x ", payload[i]);
        }
        LOGI("pkt#%u len=%zu off=%u hdr=[%s]", g_pkt_count, plen, p_buf->offset, hex);
    }

    // bta_av already strips aptX HD's 12-byte RTP header; aptX classic has no RTP header.
    if (g_dec_is_hd && plen > 12 && (payload[0] & 0xc0) == 0x80 && (plen - 12) % 6 == 0 && (plen % 6 != 0)) {
        payload += 12;
        plen -= 12;
    }

    size_t total_written = 0;
    size_t pos_in = 0;
    int synced = 0;
    size_t dropped = 0;
    size_t exp_ratio = g_dec_is_hd ? 4 : 6; // HD: 6B->24B (4x), Classic: 4B->24B (6x)
    while (pos_in < plen) {
        size_t chunk_in = plen - pos_in;
        size_t max_in = (sizeof(g_pcm24_buf) - 24) / exp_ratio;
        if (chunk_in > max_in) chunk_in = max_in;
        size_t written = 0;
        size_t dropped_c = 0;
        size_t processed = aptx_decode_sync(
            g_aptx_ctx, payload + pos_in, chunk_in,
            g_pcm24_buf, sizeof(g_pcm24_buf),
            &written, &synced, &dropped_c);
        dropped += dropped_c;
        if (written >= 3) {
            size_t n_samples = written / 3;
            for (size_t i = 0; i < n_samples; i++) {
                const uint8_t* s = g_pcm24_buf + i * 3;
                g_pcm32_buf[i] = (int32_t)(((uint32_t)s[0] << 8) | ((uint32_t)s[1] << 16) | ((uint32_t)s[2] << 24));
            }
            g_decode_cb((uint8_t*)g_pcm32_buf, (uint32_t)(n_samples * 4));
            total_written += written;
        }
        if (processed == 0) break;
        pos_in += processed;
    }

    g_total_in += plen;
    g_total_out += total_written;
    g_total_dropped += dropped;
    if (g_pkt_count < 5 || (g_pkt_count % 500) == 0) {
        LOGI("pkt#%u decoded in=%zu out24=%zu synced=%d drop=%zu total_drop=%llu",
             g_pkt_count, plen, total_written, synced, dropped, (unsigned long long)g_total_dropped);
    }
    g_pkt_count++;
    pthread_mutex_unlock(&g_dec_lock);
    return true;
}

static tA2DP_DECODER_INTERFACE g_aptx_hd_decoder_iface = {
    aptx_hd_dec_init,
    aptx_hd_dec_cleanup,
    aptx_hd_dec_decode_packet,
    aptx_hd_dec_start,
    aptx_hd_dec_suspend,
    aptx_hd_dec_configure,
};

static tA2DP_DECODER_INTERFACE g_aptx_classic_decoder_iface = {
    aptx_classic_dec_init,
    aptx_hd_dec_cleanup,
    aptx_hd_dec_decode_packet,
    aptx_hd_dec_start,
    aptx_hd_dec_suspend,
    aptx_hd_dec_configure,
};

// ---- LDAC Decoder Interface (hegdi/libldacdec, full float -> s32 PCM) ----
static ldacdec_t g_ldac_ctx;
static bool g_ldac_ready = false;
static uint32_t g_ldac_pkt_count = 0;
static uint64_t g_ldac_frames_ok = 0;
static uint64_t g_ldac_frames_bad = 0;
static uint64_t g_ldac_bytes_in = 0;
static uint8_t  g_ldac_frag_buf[4096];
static size_t   g_ldac_frag_len = 0;
static int16_t  g_ldac_tmp16[MAX_FRAME_SAMPLES * 2];
static int32_t  g_ldac_pcm32[MAX_FRAME_SAMPLES * 2];
static uint64_t g_ldac_last_pkt_ns = 0;
static uint32_t g_ldac_gaps = 0;

static uint64_t mono_ns() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static bool ldac_dec_init(decoded_data_callback_t cb) {
    pthread_mutex_lock(&g_dec_lock);
    memset(&g_ldac_ctx, 0, sizeof(g_ldac_ctx));
    ldacdecInit(&g_ldac_ctx);
    g_ldac_ready = true;
    g_decode_cb = cb;
    g_ldac_pkt_count = 0;
    g_ldac_frames_ok = 0;
    g_ldac_frames_bad = 0;
    g_ldac_bytes_in = 0;
    g_ldac_frag_len = 0;
    g_ldac_last_pkt_ns = 0;
    g_ldac_gaps = 0;
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("LDAC decoder_init ok=1 cb=%p (stock latency)", (void*)cb);
    return true;
}

static void ldac_dec_cleanup() {
    pthread_mutex_lock(&g_dec_lock);
    g_ldac_ready = false;
    g_ldac_frag_len = 0;
    g_decode_cb = nullptr;
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("LDAC decoder_cleanup pkts=%u ok=%llu bad=%llu in=%llu",
         g_ldac_pkt_count, (unsigned long long)g_ldac_frames_ok,
         (unsigned long long)g_ldac_frames_bad, (unsigned long long)g_ldac_bytes_in);
}

static void ldac_dec_configure(const uint8_t* p_codec_info) {
    log_codec_bytes("LDAC decoder_configure", p_codec_info);
}

static void ldac_dec_start() {
    pthread_mutex_lock(&g_dec_lock);
    g_ldac_frag_len = 0;
    g_ldac_last_pkt_ns = 0;
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("LDAC decoder_start (stock latency)");
}

static void ldac_dec_suspend() {
    pthread_mutex_lock(&g_dec_lock);
    g_ldac_frag_len = 0;
    g_ldac_last_pkt_ns = 0;
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("LDAC decoder_suspend pkts=%u ok=%llu bad=%llu gaps=%u",
         g_ldac_pkt_count, (unsigned long long)g_ldac_frames_ok,
         (unsigned long long)g_ldac_frames_bad, g_ldac_gaps);
}

static void ldac_emit_pcm_locked(int32_t* samples_buf, size_t total_samples, int, int) {
    if (!g_decode_cb || total_samples == 0) return;
    g_decode_cb((uint8_t*)samples_buf, (uint32_t)(total_samples * sizeof(int32_t)));
}

static int ldac_decode_one_frame_locked(const uint8_t* ptr, size_t avail, int* out_total, int* out_sr, int* out_ch, int* out_samples) {
    if (avail < 3 || ptr[0] != 0xaa) return -1;
    int sr_id = (ptr[1] >> 5) & 0x07;
    int ch_cfg = (ptr[1] >> 3) & 0x03;
    int frame_len = (((int)(ptr[1] & 0x07) << 6) | ((int)(ptr[2] >> 2))) + 1;
    int total = frame_len + 3;
    if (sr_id > 3 || ch_cfg > 2 || total <= 3 || (size_t)total > avail) return -1;

    int bytes_used = 0;
    int ret = ldacDecode(&g_ldac_ctx, (uint8_t*)ptr, g_ldac_tmp16, &bytes_used);
    if (ret < 0) return -1;

    int samples = g_ldac_ctx.frame.frameSamples;
    int ch_count = g_ldac_ctx.frame.channelCount;
    if (samples <= 0 || samples > MAX_FRAME_SAMPLES || ch_count < 1 || ch_count > 2) return -1;

    int idx = 0;
    for (int s = 0; s < samples; s++) {
        for (int c = 0; c < ch_count; c++) {
            double v = (double)g_ldac_ctx.frame.channels[c].pcm[s] * 65536.0;
            if (v > 2147483520.0) v = 2147483520.0;
            else if (v < -2147483648.0) v = -2147483648.0;
            g_ldac_pcm32[idx++] = (int32_t)(v >= 0.0 ? (v + 0.5) : (v - 0.5));
        }
    }
    int sr = ldacdecGetSampleRate(&g_ldac_ctx);
    ldac_emit_pcm_locked(g_ldac_pcm32, (size_t)idx, sr, ch_count);
    *out_total = total;
    *out_sr = sr;
    *out_ch = ch_count;
    *out_samples = samples;
    return 0;
}

static bool ldac_dec_decode_packet(BT_HDR* p_buf) {
    if (!p_buf || p_buf->len < 2) return false;
    pthread_mutex_lock(&g_dec_lock);
    if (!g_ldac_ready || !g_decode_cb) {
        pthread_mutex_unlock(&g_dec_lock);
        return false;
    }

    uint64_t now = mono_ns();
    if (g_ldac_last_pkt_ns != 0 && now > g_ldac_last_pkt_ns) {
        uint64_t gap_ms = (now - g_ldac_last_pkt_ns) / 1000000ULL;
        if (gap_ms > 120) {
            g_ldac_gaps++;
            if (g_ldac_gaps <= 10 || (g_ldac_gaps % 20) == 0) {
                LOGI("LDAC packet gap=%llums (total_gaps=%u)", (unsigned long long)gap_ms, g_ldac_gaps);
            }
        }
    }
    g_ldac_last_pkt_ns = now;

    const uint8_t* payload = p_buf->data + p_buf->offset;
    size_t plen = p_buf->len;

    if (g_ldac_pkt_count < 5) {
        char hex[96] = {0};
        size_t show = plen < 24 ? plen : 24;
        int pos = 0;
        for (size_t i = 0; i < show && pos < 90; i++) {
            pos += snprintf(hex + pos, sizeof(hex) - pos, "%02x ", payload[i]);
        }
        LOGI("LDAC pkt#%u len=%zu off=%u hdr=[%s]", g_ldac_pkt_count, plen, p_buf->offset, hex);
    }

    uint8_t mh = payload[0];
    const uint8_t* data = payload + 1;
    size_t dlen = plen - 1;
    int last_total = 0, last_sr = 0, last_ch = 0, last_samples = 0;
    int decoded_here = 0;

    if (mh & 0x80) { // fragmented LDAC frame
        if (mh & 0x40) g_ldac_frag_len = 0; // start fragment
        if (g_ldac_frag_len + dlen <= sizeof(g_ldac_frag_buf)) {
            memcpy(g_ldac_frag_buf + g_ldac_frag_len, data, dlen);
            g_ldac_frag_len += dlen;
        } else {
            g_ldac_frag_len = 0;
            g_ldac_frames_bad++;
        }
        if ((mh & 0x20) && g_ldac_frag_len >= 3) { // last fragment
            if (ldac_decode_one_frame_locked(g_ldac_frag_buf, g_ldac_frag_len,
                                             &last_total, &last_sr, &last_ch, &last_samples) == 0) {
                g_ldac_frames_ok++;
                decoded_here = 1;
            } else {
                g_ldac_frames_bad++;
            }
            g_ldac_frag_len = 0;
        }
    } else {
        g_ldac_frag_len = 0;
        int nframes = mh & 0x0f;
        if (nframes == 0) nframes = 16;
        size_t off = 0;
        for (int f = 0; f < nframes && off + 3 <= dlen; f++) {
            int total = 0;
            if (ldac_decode_one_frame_locked(data + off, dlen - off,
                                             &total, &last_sr, &last_ch, &last_samples) == 0 && total > 0) {
                last_total = total;
                g_ldac_frames_ok++;
                decoded_here++;
                off += (size_t)total;
            } else {
                g_ldac_frames_bad++;
                break;
            }
        }
    }

    g_ldac_bytes_in += dlen;
    if (g_ldac_pkt_count < 5 || (g_ldac_pkt_count % 500) == 0) {
        int est_kbps = (last_samples > 0 && last_total > 0)
            ? (int)((int64_t)last_total * 8 * last_sr / last_samples / 1000) : 0;
        LOGI("LDAC pkt#%u mh=0x%02x in=%zu dec=%d frame=%dB sr=%d ch=%d samp=%d est=%dkbps ok=%llu bad=%llu gaps=%u",
             g_ldac_pkt_count, mh, dlen, decoded_here, last_total, last_sr, last_ch, last_samples,
             est_kbps, (unsigned long long)g_ldac_frames_ok, (unsigned long long)g_ldac_frames_bad, g_ldac_gaps);
    }
    g_ldac_pkt_count++;
    pthread_mutex_unlock(&g_dec_lock);
    return true;
}

static tA2DP_DECODER_INTERFACE g_ldac_decoder_iface = {
    ldac_dec_init,
    ldac_dec_cleanup,
    ldac_dec_decode_packet,
    ldac_dec_start,
    ldac_dec_suspend,
    ldac_dec_configure,
};

// ---- LHDC V5 Decoder Interface (WillyBilly06/LHDC-V5-Decoder, 44.1-192kHz, s32 PCM) ----
static void* g_lhdcv5_ws = nullptr;
static lhdc_decoder_t* g_lhdcv5_dec = nullptr;
static uint32_t g_lhdcv5_pkt_count = 0;
static uint64_t g_lhdcv5_frames_ok = 0;
static uint64_t g_lhdcv5_frames_bad = 0;
static uint64_t g_lhdcv5_bytes_in = 0;
static uint8_t  g_lhdcv5_frag_buf[4096];
static size_t   g_lhdcv5_frag_len = 0;
static uint8_t  g_lhdcv5_frag_cnt = 0;
static int32_t  g_lhdcv5_pcm[1920 * 2];
static int32_t  g_lhdcv5_pcm32[1920 * 2];
static uint64_t g_lhdcv5_last_pkt_ns = 0;
static uint32_t g_lhdcv5_gaps = 0;

static bool lhdcv5_reinit_locked(const lhdc_dec_config_t* cfg) {
    if (!g_lhdcv5_ws) {
        size_t need = lhdc_dec_get_workspace_size((uint32_t)cfg->sample_rate, (uint8_t)cfg->frame_duration);
        g_lhdcv5_ws = calloc(1, need);
        if (!g_lhdcv5_ws) {
            LOGE("LHDC-V5 calloc(%zu) failed", need);
            return false;
        }
    }
    g_lhdcv5_dec = lhdc_dec_init(g_lhdcv5_ws, cfg);
    if (!g_lhdcv5_dec) {
        LOGE("LHDC-V5 lhdc_dec_init failed (sr=%d depth=%d)", (int)cfg->sample_rate, (int)cfg->bit_depth);
        return false;
    }
    return true;
}

static bool lhdcv5_dec_init(decoded_data_callback_t cb) {
    pthread_mutex_lock(&g_dec_lock);
    g_decode_cb = cb;
    g_lhdcv5_pkt_count = 0;
    g_lhdcv5_frames_ok = 0;
    g_lhdcv5_frames_bad = 0;
    g_lhdcv5_bytes_in = 0;
    g_lhdcv5_frag_len = 0;
    g_lhdcv5_frag_cnt = 0;
    g_lhdcv5_last_pkt_ns = 0;
    g_lhdcv5_gaps = 0;
    lhdc_dec_config_t cfg = {
        .sample_rate = LHDC_DEC_SR_48000,
        .bit_depth = LHDC_DEC_BITDEPTH_24,
        .frame_duration = LHDC_DEC_FRAME_5MS,
        .channels = 2,
        .max_frame_bytes = sizeof(g_lhdcv5_frag_buf),
        .lossless_enable = 0,
    };
    bool ok = lhdcv5_reinit_locked(&cfg);
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("LHDC-V5 decoder_init ok=%d cb=%p", ok, (void*)cb);
    return ok;
}

static void lhdcv5_dec_cleanup() {
    pthread_mutex_lock(&g_dec_lock);
    if (g_lhdcv5_dec) {
        lhdc_dec_deinit(g_lhdcv5_dec);
        g_lhdcv5_dec = nullptr;
    }
    if (g_lhdcv5_ws) {
        free(g_lhdcv5_ws);
        g_lhdcv5_ws = nullptr;
    }
    g_lhdcv5_frag_len = 0;
    g_lhdcv5_frag_cnt = 0;
    g_decode_cb = nullptr;
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("LHDC-V5 decoder_cleanup pkts=%u ok=%llu bad=%llu in=%llu",
         g_lhdcv5_pkt_count, (unsigned long long)g_lhdcv5_frames_ok,
         (unsigned long long)g_lhdcv5_frames_bad, (unsigned long long)g_lhdcv5_bytes_in);
}

static void lhdcv5_dec_configure(const uint8_t* p) {
    log_codec_bytes("LHDC-V5 decoder_configure", p);
    if (!p || p[0] < 13) return;
    uint8_t sr_b = p[9] & 0x35;
    uint8_t fmt_b = p[10] & 0x07;
    lhdc_dec_config_t cfg = {
        .sample_rate = LHDC_DEC_SR_48000,
        .bit_depth = LHDC_DEC_BITDEPTH_24,
        .frame_duration = LHDC_DEC_FRAME_5MS,
        .channels = 2,
        .max_frame_bytes = sizeof(g_lhdcv5_frag_buf),
        .lossless_enable = 0,
    };
    if (sr_b & 0x01) cfg.sample_rate = LHDC_DEC_SR_192000;
    else if (sr_b & 0x04) cfg.sample_rate = LHDC_DEC_SR_96000;
    else if (sr_b & 0x10) cfg.sample_rate = LHDC_DEC_SR_48000;
    else if (sr_b & 0x20) cfg.sample_rate = LHDC_DEC_SR_44100;
    if (fmt_b & 0x03) cfg.bit_depth = LHDC_DEC_BITDEPTH_24;
    else cfg.bit_depth = LHDC_DEC_BITDEPTH_16;
    pthread_mutex_lock(&g_dec_lock);
    g_lhdcv5_frag_len = 0;
    g_lhdcv5_frag_cnt = 0;
    bool ok = lhdcv5_reinit_locked(&cfg);
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("LHDC-V5 configured ok=%d sr=%d depth=%d (sr_b=0x%02x fmt_b=0x%02x ver_fr=0x%02x feat=0x%02x)",
         ok, (int)cfg.sample_rate, (int)cfg.bit_depth, sr_b, fmt_b, p[11], p[12]);
}

static void lhdcv5_dec_start() {
    pthread_mutex_lock(&g_dec_lock);
    g_lhdcv5_frag_len = 0;
    g_lhdcv5_frag_cnt = 0;
    g_lhdcv5_last_pkt_ns = 0;
    if (g_lhdcv5_dec) lhdc_dec_flush(g_lhdcv5_dec);
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("LHDC-V5 decoder_start");
}

static void lhdcv5_dec_suspend() {
    pthread_mutex_lock(&g_dec_lock);
    g_lhdcv5_frag_len = 0;
    g_lhdcv5_frag_cnt = 0;
    g_lhdcv5_last_pkt_ns = 0;
    if (g_lhdcv5_dec) lhdc_dec_flush(g_lhdcv5_dec);
    pthread_mutex_unlock(&g_dec_lock);
    LOGI("LHDC-V5 decoder_suspend pkts=%u ok=%llu bad=%llu gaps=%u",
         g_lhdcv5_pkt_count, (unsigned long long)g_lhdcv5_frames_ok,
         (unsigned long long)g_lhdcv5_frames_bad, g_lhdcv5_gaps);
}

static bool lhdcv5_dec_decode_packet(BT_HDR* p_buf) {
    if (!p_buf || p_buf->len < 3) return false;
    pthread_mutex_lock(&g_dec_lock);
    if (!g_lhdcv5_dec || !g_decode_cb) {
        pthread_mutex_unlock(&g_dec_lock);
        return false;
    }

    uint64_t now = mono_ns();
    if (g_lhdcv5_last_pkt_ns != 0 && now > g_lhdcv5_last_pkt_ns) {
        uint64_t gap_ms = (now - g_lhdcv5_last_pkt_ns) / 1000000ULL;
        if (gap_ms > 120) {
            g_lhdcv5_gaps++;
            if (g_lhdcv5_gaps <= 10 || (g_lhdcv5_gaps % 20) == 0) {
                LOGI("LHDC-V5 packet gap=%llums (total_gaps=%u)", (unsigned long long)gap_ms, g_lhdcv5_gaps);
            }
        }
    }
    g_lhdcv5_last_pkt_ns = now;

    const uint8_t* payload = p_buf->data + p_buf->offset;
    size_t plen = p_buf->len;

    if (g_lhdcv5_pkt_count < 8) {
        char hex[96] = {0};
        size_t show = plen < 24 ? plen : 24;
        int pos = 0;
        for (size_t i = 0; i < show && pos < 90; i++) {
            pos += snprintf(hex + pos, sizeof(hex) - pos, "%02x ", payload[i]);
        }
        LOGI("LHDC-V5 pkt#%u len=%zu off=%u hdr=[%s]", g_lhdcv5_pkt_count, plen, p_buf->offset, hex);
    }

    uint8_t mh = payload[0];
    const uint8_t* data = payload + 1;
    size_t dlen = plen - 1;
    const uint8_t* stream = data;
    size_t slen = dlen;

    if (mh & 0x80) { // fragmented AVDTP payload
        uint8_t fcnt = mh & 0x0f;
        if (mh & 0x40) {
            g_lhdcv5_frag_len = 0;
        } else if (fcnt + 1 != g_lhdcv5_frag_cnt) {
            g_lhdcv5_frag_len = 0;
            g_lhdcv5_frag_cnt = 0;
            g_lhdcv5_frames_bad++;
            pthread_mutex_unlock(&g_dec_lock);
            return false;
        }
        g_lhdcv5_frag_cnt = fcnt;
        if (g_lhdcv5_frag_len + dlen <= sizeof(g_lhdcv5_frag_buf)) {
            memcpy(g_lhdcv5_frag_buf + g_lhdcv5_frag_len, data, dlen);
            g_lhdcv5_frag_len += dlen;
        } else {
            g_lhdcv5_frag_len = 0;
            g_lhdcv5_frag_cnt = 0;
            g_lhdcv5_frames_bad++;
            pthread_mutex_unlock(&g_dec_lock);
            return false;
        }
        if (!(mh & 0x20) && fcnt > 1) {
            g_lhdcv5_bytes_in += dlen;
            g_lhdcv5_pkt_count++;
            pthread_mutex_unlock(&g_dec_lock);
            return true;
        }
        stream = g_lhdcv5_frag_buf;
        slen = g_lhdcv5_frag_len;
        g_lhdcv5_frag_len = 0;
        g_lhdcv5_frag_cnt = 0;
    } else {
        g_lhdcv5_frag_len = 0;
        g_lhdcv5_frag_cnt = 0;
    }

    // Skip the 1-byte LHDC V5 seq/marker byte that follows the AVDTP media payload header (mh).
    size_t off = (slen >= 1) ? 1 : 0;
    int decoded_here = 0;
    uint32_t last_sr = 0, last_samp = 0, last_eb = 0;
    uint8_t last_ch = 0, last_bits = 0;
    while (off + 2 <= slen) {
        size_t consumed = 0;
        uint32_t generated = 0;
        lhdc_dec_frame_info_t info;
        lhdc_dec_ret_t ret = lhdc_dec_decode_frame(
            g_lhdcv5_dec, stream + off, slen - off,
            g_lhdcv5_pcm, 1920, &consumed, &generated, &info);
        if (ret != LHDC_DEC_OK || consumed == 0) {
            g_lhdcv5_frames_bad++;
            if (g_lhdcv5_frames_bad <= 10 || (g_lhdcv5_frames_bad % 100) == 0) {
                LOGE("LHDC-V5 decode ret=%d (%s) off=%zu/%zu mh=0x%02x pkt#%u bad=%llu",
                     (int)ret, lhdc_dec_strerror(ret), off, slen, mh,
                     g_lhdcv5_pkt_count, (unsigned long long)g_lhdcv5_frames_bad);
            }
            break;
        }
        if (generated > 0 && info.channels >= 1 && info.channels <= 2) {
            size_t n_words = (size_t)generated * (size_t)info.channels;
            if (info.bit_depth == 16) {
                const int16_t* s16 = (const int16_t*)g_lhdcv5_pcm;
                for (size_t i = 0; i < n_words; i++) {
                    g_lhdcv5_pcm32[i] = (int32_t)s16[i] << 16;
                }
                g_decode_cb((uint8_t*)g_lhdcv5_pcm32, (uint32_t)(n_words * sizeof(int32_t)));
            } else {
                g_decode_cb((uint8_t*)g_lhdcv5_pcm, (uint32_t)(n_words * sizeof(int32_t)));
            }
        }
        last_sr = info.sample_rate;
        last_samp = info.samples_per_channel;
        last_eb = info.encoded_frame_bytes;
        last_ch = info.channels;
        last_bits = info.bit_depth;
        g_lhdcv5_frames_ok++;
        decoded_here++;
        off += consumed;
    }

    g_lhdcv5_bytes_in += dlen;
    if (g_lhdcv5_pkt_count < 8 || (g_lhdcv5_pkt_count % 500) == 0) {
        int est_kbps = (last_samp > 0 && last_eb > 0)
            ? (int)((int64_t)(last_eb + 2) * 8 * last_sr / last_samp / 1000) : 0;
        LOGI("LHDC-V5 pkt#%u mh=0x%02x in=%zu dec=%d frame=%uB sr=%u bits=%u ch=%u samp=%u est=%dkbps ok=%llu bad=%llu gaps=%u",
             g_lhdcv5_pkt_count, mh, slen, decoded_here, last_eb, last_sr, last_bits, last_ch, last_samp,
             est_kbps, (unsigned long long)g_lhdcv5_frames_ok, (unsigned long long)g_lhdcv5_frames_bad, g_lhdcv5_gaps);
    }
    g_lhdcv5_pkt_count++;
    pthread_mutex_unlock(&g_dec_lock);
    return decoded_here > 0;
}

static tA2DP_DECODER_INTERFACE g_lhdcv5_decoder_iface = {
    lhdcv5_dec_init,
    lhdcv5_dec_cleanup,
    lhdcv5_dec_decode_packet,
    lhdcv5_dec_start,
    lhdcv5_dec_suspend,
    lhdcv5_dec_configure,
};

static void rewrite_codec_slot_and_prio(void* self, uint32_t idx, int32_t prio) {
    *(uint32_t*)((uint8_t*)self + 0x30)  = idx;
    *(int32_t*)((uint8_t*)self + 0x58)   = prio;
    *(uint32_t*)((uint8_t*)self + 0x60)  = idx;
    *(int32_t*)((uint8_t*)self + 0x64)   = prio;
    *(uint32_t*)((uint8_t*)self + 0xe0)  = idx;
    *(int32_t*)((uint8_t*)self + 0xe4)   = prio;
    *(uint32_t*)((uint8_t*)self + 0x120) = idx;
    *(int32_t*)((uint8_t*)self + 0x124)  = prio;
    *(uint32_t*)((uint8_t*)self + 0x160) = idx;
}

static bool hook_is_ext_codec(uint32_t idx) {
    if (t_in_codecs_init && (idx == CODEC_INDEX_SINK_APTX || idx == CODEC_INDEX_SINK_LDAC || idx == CODEC_INDEX_SINK_LHDCV5)) {
        return true;
    }
    uintptr_t ptr = *(uintptr_t*)(g_bt_base + OFF_IS_EXT_CODEC_GLOBAL_PTR);
    if (ptr && *(uint8_t*)(ptr + 0x28) == 2) {
        return ((fn_is_ext_t)(g_bt_base + OFF_IS_EXT_CODEC_IMPL))(idx);
    }
    return false;
}

static void hook_ext_ctor(void* self, uint32_t idx, uint8_t is_source) {
    if (idx == CODEC_INDEX_SINK_APTX && fn_aptx_ctor) {
        fn_aptx_ctor(self, CODEC_PRIO_SINK_APTX);
        rewrite_codec_slot_and_prio(self, CODEC_INDEX_SINK_APTX, CODEC_PRIO_SINK_APTX);
        fn_vinit_t vinit = (fn_vinit_t)(*(void***)self)[0x48 / 8];
        bool init_ok = vinit ? vinit(self) : false;
        LOGI("Created aptX-Classic SINK config at slot %u (self=%p, prio=%d, init_ok=%d)",
             CODEC_INDEX_SINK_APTX, self, CODEC_PRIO_SINK_APTX, init_ok);
        return;
    }
    if (idx == CODEC_INDEX_SINK_LDAC && fn_ldac_ctor) {
        fn_ldac_ctor(self, CODEC_PRIO_SINK_LDAC);
        rewrite_codec_slot_and_prio(self, CODEC_INDEX_SINK_LDAC, CODEC_PRIO_SINK_LDAC);
        fn_vinit_t vinit = (fn_vinit_t)(*(void***)self)[0x48 / 8];
        bool init_ok = vinit ? vinit(self) : false;
        LOGI("Created LDAC SINK config at slot %u (self=%p, prio=%d, init_ok=%d)",
             CODEC_INDEX_SINK_LDAC, self, CODEC_PRIO_SINK_LDAC, init_ok);
        return;
    }
    if (idx == CODEC_INDEX_SINK_LHDCV5 && fn_lhdcv5_ctor) {
        fn_lhdcv5_ctor(self, CODEC_PRIO_SINK_LHDCV5);
        rewrite_codec_slot_and_prio(self, CODEC_INDEX_SINK_LHDCV5, CODEC_PRIO_SINK_LHDCV5);
        fn_vinit_t vinit = (fn_vinit_t)(*(void***)self)[0x48 / 8];
        bool init_ok = vinit ? vinit(self) : false;
        LOGI("Created LHDC-V5 SINK config at slot %u (self=%p, prio=%d, init_ok=%d)",
             CODEC_INDEX_SINK_LHDCV5, self, CODEC_PRIO_SINK_LHDCV5, init_ok);
        return;
    }
    orig_ext_ctor(self, idx, is_source);
}

static bool hook_init_codec_cfg(uint32_t idx, void* p_cfg) {
    // Free unused/legacy Source SEPs in Dual mode so aptX Classic (21), LDAC (22), and LHDC-V5 (23)
    // Sink fit inside bt.so's 13-entry per-peer AvdtScb pool (keeps SBC, AAC, aptX, aptX HD, LDAC, Opus Source).
    if (idx == 12 || idx == 13 || idx == 15 || idx == 16) {
        LOGI("InitCodecConfig(slot %u) skipped to free AvdtScb slot", idx);
        return false;
    }
    if (idx == CODEC_INDEX_SINK_APTX && fn_aptx_init_codec_cfg) {
        bool ok = orig_init_codec_cfg(CODEC_INDEX_SINK_APTX_HD, p_cfg);
        if (ok) {
            ok = fn_aptx_init_codec_cfg((const uint8_t*)p_cfg);
            memset((uint8_t*)p_cfg + 10, 0, 4);
        }
        LOGI("InitCodecConfig(slot %u aptX-Classic) -> %d", idx, ok);
        return ok;
    }
    if (idx == CODEC_INDEX_SINK_LDAC && fn_ldac_sink_init_codec_cfg) {
        bool ok = orig_init_codec_cfg(CODEC_INDEX_SINK_APTX_HD, p_cfg);
        if (ok) {
            ok = fn_ldac_sink_init_codec_cfg((const uint8_t*)p_cfg);
            // Force STEREO only (0x01): libldacdec does not separate dual-channel mono blocks.
            ((uint8_t*)p_cfg)[10] = 0x01;
            memset((uint8_t*)p_cfg + 11, 0, 3);
        }
        LOGI("InitCodecConfig(slot %u LDAC stereo) -> %d", idx, ok);
        return ok;
    }
    if (idx == CODEC_INDEX_SINK_LHDCV5) {
        bool ok = orig_init_codec_cfg(CODEC_INDEX_SINK_APTX_HD, p_cfg);
        if (ok) {
            static const uint8_t kLhdcV5SinkCaps[14] = {
                0x0d, 0x00, 0xff,
                0x3a, 0x05, 0x00, 0x00, // Savitech vendor ID 0x0000053a
                0x35, 0x4c,             // LHDC V5 codec ID 0x4c35
                0x35,                   // 44.1 / 48 / 96 / 192 kHz
                0x06,                   // 24-bit | 16-bit, max 1000k, min 64k
                0x11,                   // ver 1 | 5 ms frame
                0x00, 0x00              // standard features (no LL 2.5ms / lossless raw)
            };
            memcpy(p_cfg, kLhdcV5SinkCaps, sizeof(kLhdcV5SinkCaps));
        }
        LOGI("InitCodecConfig(slot %u LHDC-V5) -> %d", idx, ok);
        return ok;
    }
    bool ok = orig_init_codec_cfg(idx, p_cfg);
    if (idx >= 12) {
        LOGI("InitCodecConfig(slot %u) -> %d", idx, ok);
    }
    return ok;
}

static void* hook_audio_track_create(int track_freq, int bits_per_sample, int channel_type) {
    void* track = orig_audio_track_create(track_freq, bits_per_sample, channel_type);
    if (track) {
        void* stream = *(void**)track;
        if (stream) {
            if (!pfn_aaudio_get_cap) {
                void* aa = dlopen("libaaudio.so", RTLD_NOLOAD);
                if (!aa) aa = dlopen("libaaudio.so", RTLD_NOW);
                if (aa) {
                    pfn_aaudio_get_cap = (fn_aaudio_get_i32_t)dlsym(aa, "AAudioStream_getBufferCapacityInFrames");
                    pfn_aaudio_get_size = (fn_aaudio_get_i32_t)dlsym(aa, "AAudioStream_getBufferSizeInFrames");
                    pfn_aaudio_get_burst = (fn_aaudio_get_i32_t)dlsym(aa, "AAudioStream_getFramesPerBurst");
                }
            }
            int32_t cap = pfn_aaudio_get_cap ? pfn_aaudio_get_cap(stream) : -1;
            int32_t sz = pfn_aaudio_get_size ? pfn_aaudio_get_size(stream) : -1;
            int32_t burst = pfn_aaudio_get_burst ? pfn_aaudio_get_burst(stream) : -1;
            int cap_ms = (cap > 0 && track_freq > 0) ? (int)((int64_t)cap * 1000 / track_freq) : -1;
            int sz_ms = (sz > 0 && track_freq > 0) ? (int)((int64_t)sz * 1000 / track_freq) : -1;
            LOGI("AudioTrackCreate sr=%d bits=%d ch=%d cap=%d(%dms) size=%d(%dms) burst=%d",
                 track_freq, bits_per_sample, channel_type, cap, cap_ms, sz, sz_ms, burst);
        }
    }
    return track;
}

static void hook_avdt_hdl_pkt(void* p_scb, void* p_data) {
    if (p_scb && p_data) {
        BT_HDR* p_pkt = *(BT_HDR**)p_data;
        // aptX Classic carries raw LLRR audio with NO 12-byte RTP header.
        // Bypass avdt_scb_hdl_pkt_no_frag's RTP/CSRC/ext/padding parser per-stream.
        if (p_pkt && p_pkt->layer_specific != 2 && is_aptx_classic((const uint8_t*)p_scb)) {
            fn_avdt_media_cb_t cb = *(fn_avdt_media_cb_t*)((uint8_t*)p_scb + 0x88);
            if (cb) {
                if (!g_avdt_bypass_logged) {
                    g_avdt_bypass_logged = true;
                    LOGI("avdt raw aptX-Classic bypass active (handle=%u len=%u off=%u)",
                         *(uint8_t*)((uint8_t*)p_scb + 0x1bc), p_pkt->len, p_pkt->offset);
                }
                p_pkt->layer_specific = g_aptx_seq++;
                cb(*(uint8_t*)((uint8_t*)p_scb + 0x1bc), p_pkt, 0, 0);
                return;
            }
        }
    }
    orig_avdt_hdl_pkt(p_scb, p_data);
}

// ---- Hook Replacements ----
static bool hook_codecs_init(void* self) {
    t_in_codecs_init = true;
    t_aptx_hd_ctor_seen = 0;
    LOGI("A2dpCodecs::init ENTER self=%p", self);
    bool r = orig_codecs_init(self);
    LOGI("A2dpCodecs::init EXIT r=%d aptx_hd_ctors=%d", r, t_aptx_hd_ctor_seen);
    t_in_codecs_init = false;
    return r;
}

static void hook_aptx_hd_ctor(void* self, int32_t priority) {
    orig_aptx_hd_ctor(self, priority);
    if (t_in_codecs_init) {
        t_aptx_hd_ctor_seen++;
        if (t_aptx_hd_ctor_seen == 2) {
            // Re-purpose slot 19 (unused SINK_LDAC) instance as aptX HD SINK
            rewrite_codec_slot_and_prio(self, CODEC_INDEX_SINK_APTX_HD, CODEC_PRIO_SINK_APTX_HD);
            LOGI("Created aptX-HD SINK config at slot 19 (self=%p, prio=%d)", self, CODEC_PRIO_SINK_APTX_HD);
        } else {
            LOGI("Created aptX-HD SRC config (count=%d, prio=%d)", t_aptx_hd_ctor_seen, priority);
        }
    }
}

static void hook_opus_sink_ctor(void* self, int32_t priority) {
    (void)priority;
    orig_opus_sink_ctor(self, CODEC_PRIO_SINK_OPUS);
    LOGI("Created Opus SINK config at slot 20 (prio=%d, was=%d)", CODEC_PRIO_SINK_OPUS, priority);
}

static bool hook_vendor_is_sink_supported(const uint8_t* p) {
    log_codec_bytes("IsSinkCodecSupported", p);
    if (is_lhdcv5(p)) {
        bool ok = (p[9] & 0x35) != 0 && (p[10] & 0x06) != 0 && (p[11] & 0x01) != 0 && (p[11] & 0x10) != 0;
        LOGI("IsSinkCodecSupported(LHDC-V5) -> %d", ok);
        return ok;
    }
    if (is_aptx_hd(p)) {
        bool ok = aptx_hd_is_src_supported ? aptx_hd_is_src_supported(p) : true;
        LOGI("IsSinkCodecSupported(aptX-HD) -> %d", ok);
        return ok;
    }
    if (is_aptx_classic(p)) {
        bool ok = aptx_is_src_supported ? aptx_is_src_supported(p) : true;
        LOGI("IsSinkCodecSupported(aptX-Classic) -> %d", ok);
        return ok;
    }
    return orig_vendor_is_sink_supported(p);
}

static int32_t hook_vendor_0x912060(const uint8_t* p) {
    log_codec_bytes("VendorAdjust/0x912060", p);
    if (is_any_custom_sink(p)) {
        LOGI("VendorAdjust/0x912060(%s) -> 0", custom_codec_name(p));
        return 0;
    }
    return orig_vendor_0x912060(p);
}

static int32_t hook_vendor_get_sink_ch_type(const uint8_t* p) {
    log_codec_bytes("GetSinkTrackChannelType", p);
    if (is_lhdcv5(p)) {
        LOGI("GetSinkTrackChannelType(LHDC-V5) -> 2 (stereo)");
        return 2;
    }
    if (is_ldac(p)) {
        int32_t ch = (p[0] >= 10 && p[10] == 0x04) ? 1 : 2;
        LOGI("GetSinkTrackChannelType(LDAC) -> %d", ch);
        return ch;
    }
    if (is_any_aptx(p)) {
        LOGI("GetSinkTrackChannelType(%s) -> 2 (stereo)", is_aptx_hd(p) ? "aptX-HD" : "aptX-Classic");
        return 2;
    }
    return orig_vendor_get_sink_ch_type(p);
}

static const void* hook_vendor_get_decoder_iface(const uint8_t* p) {
    log_codec_bytes("GetDecoderInterface", p);
    if (is_lhdcv5(p)) {
        LOGI("GetDecoderInterface(LHDC-V5) -> custom LHDC-V5-Decoder");
        return &g_lhdcv5_decoder_iface;
    }
    if (is_ldac(p)) {
        LOGI("GetDecoderInterface(LDAC) -> custom libldacdec decoder");
        return &g_ldac_decoder_iface;
    }
    if (is_aptx_hd(p)) {
        LOGI("GetDecoderInterface(aptX-HD) -> custom libopenaptx decoder (hd=1)");
        return &g_aptx_hd_decoder_iface;
    }
    if (is_aptx_classic(p)) {
        LOGI("GetDecoderInterface(aptX-Classic) -> custom libopenaptx decoder (hd=0)");
        return &g_aptx_classic_decoder_iface;
    }
    return orig_vendor_get_decoder_iface(p);
}

static int32_t hook_vendor_sink_codec_index(const uint8_t* p) {
    log_codec_bytes("SinkCodecIndex", p);
    if (is_lhdcv5(p)) {
        LOGI("SinkCodecIndex(LHDC-V5) -> %u", CODEC_INDEX_SINK_LHDCV5);
        return (int32_t)CODEC_INDEX_SINK_LHDCV5;
    }
    if (is_ldac(p)) {
        LOGI("SinkCodecIndex(LDAC) -> %u", CODEC_INDEX_SINK_LDAC);
        return (int32_t)CODEC_INDEX_SINK_LDAC;
    }
    if (is_aptx_hd(p)) {
        LOGI("SinkCodecIndex(aptX-HD) -> %u", CODEC_INDEX_SINK_APTX_HD);
        return (int32_t)CODEC_INDEX_SINK_APTX_HD;
    }
    if (is_aptx_classic(p)) {
        LOGI("SinkCodecIndex(aptX-Classic) -> %u", CODEC_INDEX_SINK_APTX);
        return (int32_t)CODEC_INDEX_SINK_APTX;
    }
    return orig_vendor_sink_codec_index(p);
}

static int32_t hook_get_track_bits(const uint8_t* p) {
    if (is_any_custom_sink(p)) {
        // Route through case 32 (signed scvtf) instead of buggy case 24 (unsigned ucvtf)
        LOGI("GetTrackBitsPerSample(%s) -> 32 (lossless s32)", custom_codec_name(p));
        return 32;
    }
    return orig_get_track_bits(p);
}

// ---- Minimal ARM64 inline hooker ----
static size_t g_page_size = 4096;
static uint8_t* g_tramp_page = nullptr;
static size_t g_tramp_off = 0;

static void write_abs_jump(uint8_t* dst, uintptr_t target) {
    // ldr x16, #8; br x16; .quad target
    uint32_t ins0 = 0x58000050u; // LDR X16, +8
    uint32_t ins1 = 0xd61f0200u; // BR X16
    memcpy(dst + 0, &ins0, 4);
    memcpy(dst + 4, &ins1, 4);
    memcpy(dst + 8, &target, 8);
}

static bool patch_rw(uintptr_t addr, const void* data, size_t len, bool restore_rx) {
    uintptr_t start = addr & ~(g_page_size - 1);
    uintptr_t end = (addr + len + g_page_size - 1) & ~(g_page_size - 1);
    size_t sz = end - start;
    if (mprotect((void*)start, sz, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        if (mprotect((void*)start, sz, PROT_READ | PROT_WRITE) != 0) {
            LOGE("mprotect(RW) failed at 0x%lx len=%zu errno=%d (%s)",
                 (unsigned long)start, sz, errno, strerror(errno));
            return false;
        }
    }
    memcpy((void*)addr, data, len);
    __builtin___clear_cache((char*)addr, (char*)addr + len);
    if (restore_rx) {
        mprotect((void*)start, sz, PROT_READ | PROT_EXEC);
    } else {
        mprotect((void*)start, sz, PROT_READ);
    }
    return true;
}

static bool install_hook(const char* name, uintptr_t off, void* replacement, void** out_orig) {
    uintptr_t target = g_bt_base + off;
    uint32_t p0 = *(uint32_t*)target;
    uint32_t p1 = *(uint32_t*)(target + 4);
    if (p0 != 0xd503233fu || p1 != 0xf800865eu) {
        LOGE("Prologue mismatch for %s @ 0x%lx: %08x %08x", name, (unsigned long)off, p0, p1);
        return false;
    }
    if (!g_tramp_page) {
        g_tramp_page = (uint8_t*)mmap(nullptr, g_page_size,
                                      PROT_READ | PROT_WRITE | PROT_EXEC,
                                      MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (g_tramp_page == MAP_FAILED) {
            LOGE("mmap tramp page failed errno=%d (%s)", errno, strerror(errno));
            g_tramp_page = nullptr;
            return false;
        }
    }
    uint8_t* tramp = g_tramp_page + g_tramp_off;
    g_tramp_off += 32;
    memcpy(tramp, (void*)target, 16);
    write_abs_jump(tramp + 16, target + 16);
    __builtin___clear_cache((char*)tramp, (char*)tramp + 32);
    *out_orig = tramp;

    uint8_t patch[16];
    write_abs_jump(patch, (uintptr_t)replacement);
    if (!patch_rw(target, patch, 16, true)) {
        return false;
    }
    LOGI("Hooked %s @ +0x%lx -> %p (orig=%p)", name, (unsigned long)off, replacement, tramp);
    return true;
}

static bool install_raw_replace(const char* name, uintptr_t off, uint32_t expect_p0, void* replacement) {
    uintptr_t target = g_bt_base + off;
    uint32_t p0 = *(uint32_t*)target;
    if (p0 != expect_p0) {
        LOGE("Prologue mismatch for %s @ 0x%lx: %08x (expected %08x)", name, (unsigned long)off, p0, expect_p0);
        return false;
    }
    uint8_t patch[16];
    write_abs_jump(patch, (uintptr_t)replacement);
    if (!patch_rw(target, patch, 16, true)) {
        return false;
    }
    LOGI("Replaced %s @ +0x%lx -> %p", name, (unsigned long)off, replacement);
    return true;
}

struct PhdrCtx {
    uintptr_t base;
    bool build_id_ok;
};

static bool check_build_id(uintptr_t base, const Elf64_Phdr* phdr, uint16_t phnum) {
    for (int i = 0; i < phnum; i++) {
        if (phdr[i].p_type != PT_NOTE) continue;
        const uint8_t* p = (const uint8_t*)(base + phdr[i].p_vaddr);
        const uint8_t* end = p + phdr[i].p_memsz;
        while (p + 12 <= end) {
            uint32_t namesz, descsz, type;
            memcpy(&namesz, p, 4);
            memcpy(&descsz, p + 4, 4);
            memcpy(&type, p + 8, 4);
            p += 12;
            const uint8_t* name = p;
            p += (namesz + 3u) & ~3u;
            const uint8_t* desc = p;
            p += (descsz + 3u) & ~3u;
            if (p > end) break;
            if (type == 3 && namesz == 4 && memcmp(name, "GNU", 4) == 0 && descsz == 16) {
                return memcmp(desc, EXPECTED_BUILD_ID, 16) == 0;
            }
        }
    }
    return false;
}

static int phdr_cb(struct dl_phdr_info* info, size_t, void* data) {
    if (!info->dlpi_name || !strstr(info->dlpi_name, "libbluetooth_jni.so")) return 0;
    PhdrCtx* ctx = (PhdrCtx*)data;
    ctx->base = (uintptr_t)info->dlpi_addr;
    ctx->build_id_ok = check_build_id(ctx->base, info->dlpi_phdr, info->dlpi_phnum);
    LOGI("Found %s base=0x%lx build_id_ok=%d", info->dlpi_name, (unsigned long)ctx->base, ctx->build_id_ok);
    return 1;
}

static bool find_bt_via_maps(PhdrCtx* ctx) {
    FILE* f = fopen("/proc/self/maps", "r");
    if (!f) {
        LOGE("fopen /proc/self/maps failed errno=%d", errno);
        return false;
    }
    char line[512];
    while (fgets(line, sizeof(line), f)) {
        if (!strstr(line, "/libbluetooth_jni.so")) continue;
        unsigned long start = 0, end = 0, off = 0;
        char perms[8] = {0};
        if (sscanf(line, "%lx-%lx %7s %lx", &start, &end, perms, &off) == 4 && off == 0) {
            fclose(f);
            const uint8_t* mem = (const uint8_t*)start;
            if (mem[0] != 0x7f || mem[1] != 'E' || mem[2] != 'L' || mem[3] != 'F') {
                LOGE("maps match at 0x%lx has no ELF magic", start);
                return false;
            }
            const Elf64_Ehdr* eh = (const Elf64_Ehdr*)mem;
            if (eh->e_phoff == 0 || eh->e_phnum == 0) return false;
            const Elf64_Phdr* ph = (const Elf64_Phdr*)(mem + eh->e_phoff);
            ctx->base = (uintptr_t)start;
            ctx->build_id_ok = check_build_id(ctx->base, ph, eh->e_phnum);
            LOGI("Found libbluetooth_jni.so via /proc/self/maps base=0x%lx build_id_ok=%d (%s)",
                 (unsigned long)ctx->base, ctx->build_id_ok, perms);
            return true;
        }
    }
    fclose(f);
    LOGI("libbluetooth_jni.so not present in /proc/self/maps yet");
    return false;
}

static bool do_install() {
    pthread_mutex_lock(&g_lock);
    if (g_installed) {
        pthread_mutex_unlock(&g_lock);
        return true;
    }
    g_page_size = (size_t)sysconf(_SC_PAGESIZE);
    PhdrCtx ctx = {0, false};
    dl_iterate_phdr(phdr_cb, &ctx);
    if (!ctx.base) {
        find_bt_via_maps(&ctx);
    }
    if (!ctx.base || !ctx.build_id_ok) {
        pthread_mutex_unlock(&g_lock);
        LOGE("libbluetooth_jni.so missing or BuildId mismatch (base=0x%lx ok=%d)",
             (unsigned long)ctx.base, ctx.build_id_ok);
        return false;
    }
    g_bt_base = ctx.base;
    fn_aptx_ctor = (fn_aptx_hd_ctor_t)(g_bt_base + OFF_APTX_CTOR);
    fn_ldac_ctor = (fn_aptx_hd_ctor_t)(g_bt_base + OFF_LDAC_CTOR);
    fn_lhdcv5_ctor = (fn_aptx_hd_ctor_t)(g_bt_base + OFF_LHDCV5_CTOR);
    fn_aptx_init_codec_cfg = (fn_u8_info_t)(g_bt_base + OFF_APTX_INIT_CODEC_CFG);
    fn_ldac_sink_init_codec_cfg = (fn_u8_info_t)(g_bt_base + OFF_LDAC_SINK_INIT_CODEC_CFG);
    aptx_is_src_supported = (fn_u8_info_t)(g_bt_base + OFF_APTX_IS_SRC_SUPPORTED);
    aptx_hd_is_src_supported = (fn_u8_info_t)(g_bt_base + OFF_APTX_HD_IS_SRC_SUPPORTED);

    // Flip createCodec jump table slot 19 (SINK_LDAC) from 0 (skip) -> 121 (A2dpCodecConfigAptxHd)
    uint8_t* jtab_slot = (uint8_t*)(g_bt_base + OFF_CREATE_CODEC_JTAB_SLOT19);
    if (*jtab_slot != 0) {
        LOGE("Unexpected jtab[19]=%u (expected 0)", *jtab_slot);
        pthread_mutex_unlock(&g_lock);
        return false;
    }
    uint8_t new_val = 121;
    if (!patch_rw((uintptr_t)jtab_slot, &new_val, 1, false)) {
        pthread_mutex_unlock(&g_lock);
        return false;
    }
    LOGI("Patched createCodec jtab[19]: 0 -> 121 (A2dpCodecConfigAptxHd)");

    // Flip A2DP_InitCodecConfig jump table slot 19 (SINK_LDAC) from 42 (LDAC caps) -> 10 (aptX HD caps)
    uint8_t* cfg_slot = (uint8_t*)(g_bt_base + OFF_INIT_CODEC_CFG_JTAB_SLOT19);
    if (*cfg_slot != 42) {
        LOGE("Unexpected initCodecCfg jtab[19]=%u (expected 42)", *cfg_slot);
        pthread_mutex_unlock(&g_lock);
        return false;
    }
    uint8_t new_cfg = 10;
    if (!patch_rw((uintptr_t)cfg_slot, &new_cfg, 1, false)) {
        pthread_mutex_unlock(&g_lock);
        return false;
    }
    LOGI("Patched initCodecCfg jtab[19]: 42 (LDAC) -> 10 (aptX HD)");

    bool ok = true;
    ok &= install_raw_replace("IsExtCodec",        OFF_IS_EXT_CODEC,              0xd503245fu, (void*)hook_is_ext_codec);
    ok &= install_hook("A2dpCodecs::init",         OFF_A2DP_CODECS_INIT,          (void*)hook_codecs_init,              (void**)&orig_codecs_init);
    ok &= install_hook("ExtCodecCtor",             OFF_EXT_CODEC_CTOR,            (void*)hook_ext_ctor,                 (void**)&orig_ext_ctor);
    ok &= install_hook("InitCodecConfig",          OFF_INIT_CODEC_CONFIG_WRAPPER, (void*)hook_init_codec_cfg,           (void**)&orig_init_codec_cfg);
    ok &= install_hook("AptxHdCtor",               OFF_APTX_HD_CTOR,              (void*)hook_aptx_hd_ctor,             (void**)&orig_aptx_hd_ctor);
    ok &= install_hook("OpusSinkCtor",             OFF_OPUS_SINK_CTOR,            (void*)hook_opus_sink_ctor,           (void**)&orig_opus_sink_ctor);
    ok &= install_hook("VendorIsSinkSupported",    OFF_VENDOR_IS_SINK_SUPPORTED,  (void*)hook_vendor_is_sink_supported, (void**)&orig_vendor_is_sink_supported);
    ok &= install_hook("Vendor0x912060",           OFF_VENDOR_CODEC_0x912060,     (void*)hook_vendor_0x912060,          (void**)&orig_vendor_0x912060);
    ok &= install_hook("VendorGetSinkChType",      OFF_VENDOR_GET_SINK_CH_TYPE,   (void*)hook_vendor_get_sink_ch_type,  (void**)&orig_vendor_get_sink_ch_type);
    ok &= install_hook("VendorGetDecoderIface",    OFF_VENDOR_GET_DECODER_IFACE,  (void*)hook_vendor_get_decoder_iface, (void**)&orig_vendor_get_decoder_iface);
    ok &= install_hook("VendorSinkCodecIndex",     OFF_VENDOR_SINK_CODEC_INDEX,   (void*)hook_vendor_sink_codec_index,  (void**)&orig_vendor_sink_codec_index);
    ok &= install_hook("GetTrackBitsPerSample",    OFF_GET_TRACK_BITS_PER_SAMPLE, (void*)hook_get_track_bits,           (void**)&orig_get_track_bits);
    ok &= install_hook("AvdtScbHdlPktNoFrag",      OFF_AVDT_SCB_HDL_PKT_NO_FRAG,  (void*)hook_avdt_hdl_pkt,             (void**)&orig_avdt_hdl_pkt);
    ok &= install_hook("AudioTrackCreate",         OFF_AUDIO_TRACK_CREATE,        (void*)hook_audio_track_create,       (void**)&orig_audio_track_create);

    // Seed a2dp_lhdcv5_source_caps (.bss) because skipping Source slot 15 left
    // version byte (+9, 0xed7179) == 0, causing is_codec_version_supported() to
    // reject peer LHDC V5 caps ("versoin unsupported! peer:1 local:0").
    {
        uint8_t* lhdcv5_caps = (uint8_t*)(g_bt_base + OFF_LHDCV5_SRC_CAPS_BSS);
        uint8_t prev_ver = lhdcv5_caps[9];
        static const uint8_t kSeedCaps[24] = {
            0x3a, 0x05, 0x00, 0x00, // vendorId 0x0000053a
            0x35, 0x4c,             // codecId 0x4c35
            0x35,                   // sampleRate: 44.1|48|96|192
            0x06,                   // bitsPerSample: 24|16
            0x01,                   // channelMode
            0x01,                   // version = 1 (0xed7179)
            0x10,                   // frameLenType = 5ms
            0x00,                   // reserved
            0x00,                   // maxTargetBitrate (1000k)
            0x00,                   // minTargetBitrate (64k)
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        };
        memcpy(lhdcv5_caps, kSeedCaps, sizeof(kSeedCaps));
        LOGI("Seeded a2dp_lhdcv5_source_caps @ +0x%lx (ver %u -> %u)",
             (unsigned long)OFF_LHDCV5_SRC_CAPS_BSS, prev_ver, lhdcv5_caps[9]);
    }

    // Bypass Xiaomi/MediaTek AVDT_DiscoverRsp filters that hide LHDCv5 SEPs
    // ("disable {} LHDC codec" via 0xea8788==0 and LHDC whitelist skip).
    {
        uint32_t* p_disc = (uint32_t*)(g_bt_base + OFF_AVDT_DISC_LHDC_SKIP);
        if (*p_disc == 0x90002a48u) {
            uint32_t br = 0x1400000eu; // b +0x38 -> 0x9603c8
            if (patch_rw((uintptr_t)p_disc, &br, 4, true)) {
                LOGI("Patched AVDT_DiscoverRsp LHDC enable gate @ +0x%lx -> b 0x9603c8",
                     (unsigned long)OFF_AVDT_DISC_LHDC_SKIP);
            }
        } else {
            LOGE("Unexpected AVDT_DISC_LHDC_SKIP ins: %08x", *p_disc);
        }
        uint32_t* p_wl = (uint32_t*)(g_bt_base + OFF_AVDT_DISC_LHDC_WL_SKIP);
        if (*p_wl == 0x3707ef99u) {
            uint32_t nop_ins = 0xd503201fu; // nop
            if (patch_rw((uintptr_t)p_wl, &nop_ins, 4, true)) {
                LOGI("Patched AVDT_DiscoverRsp LHDC whitelist skip @ +0x%lx -> nop",
                     (unsigned long)OFF_AVDT_DISC_LHDC_WL_SKIP);
            }
        } else {
            LOGE("Unexpected AVDT_DISC_LHDC_WL_SKIP ins: %08x", *p_wl);
        }
    }

    // Extend SBC Sink max_bitpool from 53 (0x35) to 76 (0x4c) for SBC-XQ compatibility
    // (Dual Channel 44.1/48 kHz <= 871/948 kbps and Joint Stereo up to 452/492 kbps).
    // Leaves A2DP_InitCodecConfigSbc (Source @ 0x906790) untouched at 53.
    {
        struct SbcBpPatch { uintptr_t off; uint32_t exp; uint32_t rep; const char* name; };
        const SbcBpPatch kSbcPatches[] = {
            { OFF_SBC_SINK_MAX_BP,       0x528006a9u, 0x52800989u, "SBC_SINK_MAX_BP" },
            { OFF_SBC_MATCH_MAX_BP_LOG,  0x528006a8u, 0x52800988u, "SBC_MATCH_MAX_BP_LOG" },
            { OFF_SBC_MATCH_MAX_BP_CMP,  0x7100d51fu, 0x7101311fu, "SBC_MATCH_MAX_BP_CMP" },
            { OFF_SBC_ADJUST_MAX_BP,     0x528006aau, 0x5280098au, "SBC_ADJUST_MAX_BP" },
            { OFF_SBC_ADJUST_MAX_BP_CMP, 0x7100d79fu, 0x7101339fu, "SBC_ADJUST_MAX_BP_CMP" },
        };
        int sbc_ok = 0;
        for (const auto& p : kSbcPatches) {
            uint32_t* ptr = (uint32_t*)(g_bt_base + p.off);
            if (*ptr == p.exp) {
                if (patch_rw((uintptr_t)ptr, &p.rep, 4, true)) sbc_ok++;
            } else {
                LOGE("Unexpected %s ins @ +0x%lx: %08x (expected %08x)",
                     p.name, (unsigned long)p.off, *ptr, p.exp);
            }
        }
        LOGI("SBC-XQ Sink max_bitpool=76 (0x4c) patches applied: %d/5", sbc_ok);
    }

    g_installed = ok;
    pthread_mutex_unlock(&g_lock);
    LOGI("Install complete: ok=%d", ok);
    return ok;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_yunluo_aptxsinkexp_AptxSinkExpHook_nativeInstall(JNIEnv*, jclass) {
    return do_install() ? JNI_TRUE : JNI_FALSE;
}
