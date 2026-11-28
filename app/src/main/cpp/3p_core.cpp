#include "3p_core.h"

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <string>
#include <thread>
#include <vector>

static constexpr uint32_t MAGIC_3P      = 0x33504332U; // "3PC2"
static constexpr uint32_t SEG_SIZE_DEF  = 262144U;     // 256 KiB random-access segments
static constexpr uint32_t RANS_BITS     = 12U;
static constexpr uint32_t RANS_SCALE    = 1U << RANS_BITS;
static constexpr uint32_t RANS_LOW      = 1U << 23;

#pragma pack(push, 1)
struct FileHeader3P {
    uint32_t magic;
    uint8_t  mode;
    uint8_t  orig_ext_len;
    uint16_t flags;
    uint64_t orig_size;
    uint64_t comp_size;
    uint32_t crc32;
    uint32_t segment_size;
    uint32_t num_segments;
};
#pragma pack(pop)

static uint32_t g_crc_table[256];
static std::atomic<bool> g_crc_ready{false};

static void ensure_crc_table() {
    if (g_crc_ready.load(std::memory_order_acquire)) return;
    for (uint32_t i = 0; i < 256; ++i) {
        uint32_t c = i;
        for (int k = 0; k < 8; ++k) {
            c = (c & 1U) ? (0xEDB88320U ^ (c >> 1)) : (c >> 1);
        }
        g_crc_table[i] = c;
    }
    g_crc_ready.store(true, std::memory_order_release);
}

static uint32_t compute_crc32(const uint8_t* data, size_t len) {
    ensure_crc_table();
    uint32_t c = 0xFFFFFFFFU;
    for (size_t i = 0; i < len; ++i) {
        c = g_crc_table[(c ^ data[i]) & 0xFFU] ^ (c >> 8);
    }
    return c ^ 0xFFFFFFFFU;
}

static bool is_likely_incompressible(const uint8_t* data, size_t len) {
    if (len < 4096) return false;
    uint32_t freq[256] = {0};
    size_t sample_len = std::min<size_t>(len, 32768);
    size_t step = std::max<size_t>(1, len / sample_len);
    uint32_t count = 0;
    for (size_t i = 0; i < len && count < sample_len; i += step) {
        freq[data[i]]++;
        count++;
    }
    uint64_t expected = std::max<uint64_t>(1, count / 256);
    uint64_t sum_sq_diff = 0;
    uint32_t distinct = 0;
    for (int i = 0; i < 256; ++i) {
        if (freq[i] > 0) distinct++;
        int64_t diff = static_cast<int64_t>(freq[i]) - static_cast<int64_t>(expected);
        sum_sq_diff += static_cast<uint64_t>(diff * diff);
    }
    return (distinct >= 250) && (sum_sq_diff < expected * 420ULL);
}

static void apply_audio_lms_forward(std::vector<uint8_t>& buf) {
    size_t start = 0;
    if (buf.size() >= 44 && std::memcmp(buf.data(), "RIFF", 4) == 0 && std::memcmp(buf.data() + 8, "WAVE", 4) == 0) {
        start = 44;
    }
    size_t n = buf.size();
    if (n <= start + 8) return;
    for (size_t i = n - 1; i >= start + 4; --i) {
        buf[i] = static_cast<uint8_t>(buf[i] - buf[i - 4]);
    }
}

static void apply_audio_lms_inverse(std::vector<uint8_t>& buf) {
    size_t start = 0;
    if (buf.size() >= 44 && std::memcmp(buf.data(), "RIFF", 4) == 0 && std::memcmp(buf.data() + 8, "WAVE", 4) == 0) {
        start = 44;
    }
    size_t n = buf.size();
    if (n <= start + 8) return;
    for (size_t i = start + 4; i < n; ++i) {
        buf[i] = static_cast<uint8_t>(buf[i] + buf[i - 4]);
    }
}

static void apply_image_delta_forward(std::vector<uint8_t>& buf) {
    size_t n = buf.size();
    if (n <= 3) return;
    for (size_t i = n - 1; i >= 3; --i) {
        buf[i] = static_cast<uint8_t>(buf[i] - buf[i - 3]);
    }
}

static void apply_image_delta_inverse(std::vector<uint8_t>& buf) {
    size_t n = buf.size();
    if (n <= 3) return;
    for (size_t i = 3; i < n; ++i) {
        buf[i] = static_cast<uint8_t>(buf[i] + buf[i - 3]);
    }
}

static std::vector<uint8_t> lz77_encode(const uint8_t* src, size_t len) {
    static constexpr uint32_t HASH_BITS = 15;
    static constexpr uint32_t HASH_SIZE = 1U << HASH_BITS;
    static constexpr uint32_t WIN_MASK  = 32767U;
    static constexpr uint32_t MAX_DIST  = 32767U;
    static constexpr uint32_t MAX_MATCH = 131U;

    std::vector<int32_t> head(HASH_SIZE, -1);
    std::vector<int32_t> prev(WIN_MASK + 1, -1);

    auto hash4 = [](const uint8_t* p) -> uint32_t {
        uint32_t v = static_cast<uint32_t>(p[0]) |
                     (static_cast<uint32_t>(p[1]) << 8) |
                     (static_cast<uint32_t>(p[2]) << 16) |
                     (static_cast<uint32_t>(p[3]) << 24);
        return (v * 2654435761U) >> (32 - HASH_BITS);
    };

    std::vector<uint8_t> out;
    out.reserve(len + 64);

    size_t i = 0;
    size_t lit_start = 0;

    auto flush_literals = [&](size_t end_pos) {
        while (lit_start < end_pos) {
            size_t chunk = std::min<size_t>(128, end_pos - lit_start);
            out.push_back(static_cast<uint8_t>(chunk - 1));
            out.insert(out.end(), src + lit_start, src + lit_start + chunk);
            lit_start += chunk;
        }
    };

    while (i + 4 <= len) {
        uint32_t h = hash4(src + i);
        int32_t cur = head[h];
        prev[i & WIN_MASK] = cur;
        head[h] = static_cast<int32_t>(i);

        uint32_t best_len = 0;
        uint32_t best_dist = 0;
        int chain_limit = 32;

        while (cur >= 0 && chain_limit-- > 0) {
            uint32_t dist = static_cast<uint32_t>(i - static_cast<size_t>(cur));
            if (dist == 0 || dist > MAX_DIST) break;
            if (src[cur + best_len] == src[i + best_len] &&
                src[cur] == src[i] && src[cur + 1] == src[i + 1] &&
                src[cur + 2] == src[i + 2] && src[cur + 3] == src[i + 3]) {
                uint32_t m = 4;
                uint32_t max_m = static_cast<uint32_t>(std::min<size_t>(MAX_MATCH, len - i));
                while (m < max_m && src[cur + m] == src[i + m]) ++m;
                if (m > best_len) {
                    best_len = m;
                    best_dist = dist;
                    if (best_len == max_m) break;
                }
            }
            int32_t nxt = prev[static_cast<size_t>(cur) & WIN_MASK];
            if (nxt >= cur) break;
            cur = nxt;
        }

        if (best_len >= 4) {
            flush_literals(i);
            out.push_back(static_cast<uint8_t>(0x80U | (best_len - 4U)));
            out.push_back(static_cast<uint8_t>(best_dist & 0xFFU));
            out.push_back(static_cast<uint8_t>((best_dist >> 8) & 0x7FU));

            size_t end_match = i + best_len;
            for (size_t k = i + 1; k < end_match && k + 4 <= len; ++k) {
                uint32_t hk = hash4(src + k);
                prev[k & WIN_MASK] = head[hk];
                head[hk] = static_cast<int32_t>(k);
            }
            i = end_match;
            lit_start = i;
        } else {
            ++i;
        }
    }
    flush_literals(len);
    return out;
}

static bool lz77_decode(const uint8_t* src, size_t src_len, std::vector<uint8_t>& dst, size_t expected_len) {
    dst.clear();
    dst.reserve(expected_len);
    size_t p = 0;
    while (p < src_len) {
        uint8_t tok = src[p++];
        if (tok & 0x80U) {
            if (p + 2 > src_len) return false;
            size_t mlen = static_cast<size_t>(tok & 0x7FU) + 4U;
            size_t dist = static_cast<size_t>(src[p]) | (static_cast<size_t>(src[p + 1] & 0x7FU) << 8);
            p += 2;
            if (dist == 0 || dist > dst.size()) return false;
            size_t base = dst.size() - dist;
            for (size_t k = 0; k < mlen; ++k) {
                dst.push_back(dst[base + k]);
            }
        } else {
            size_t llen = static_cast<size_t>(tok & 0x7FU) + 1U;
            if (p + llen > src_len) return false;
            dst.insert(dst.end(), src + p, src + p + llen);
            p += llen;
        }
    }
    return dst.size() == expected_len;
}

static std::vector<uint8_t> rans_encode(const std::vector<uint8_t>& input) {
    const size_t n = input.size();
    std::vector<uint8_t> out;
    if (n == 0) return out;

    uint32_t counts[256] = {0};
    for (uint8_t b : input) counts[b]++;

    uint16_t freq[256] = {0};
    uint32_t total = 0;
    int max_sym = 0;
    uint32_t max_cnt = 0;

    for (int s = 0; s < 256; ++s) {
        if (counts[s] > 0) {
            uint32_t f = static_cast<uint32_t>((static_cast<uint64_t>(counts[s]) * RANS_SCALE) / n);
            if (f == 0) f = 1;
            freq[s] = static_cast<uint16_t>(f);
            total += f;
            if (counts[s] > max_cnt) {
                max_cnt = counts[s];
                max_sym = s;
            }
        }
    }
    while (total < RANS_SCALE) { freq[max_sym]++; total++; }
    while (total > RANS_SCALE) {
        int best_s = -1;
        uint16_t best_f = 0;
        for (int s = 0; s < 256; ++s) {
            if (freq[s] > 1 && freq[s] > best_f) { best_f = freq[s]; best_s = s; }
        }
        if (best_s < 0) break;
        freq[best_s]--;
        total--;
    }

    uint16_t cum[257] = {0};
    for (int s = 0; s < 256; ++s) cum[s + 1] = static_cast<uint16_t>(cum[s] + freq[s]);

    std::vector<uint8_t> stream;
    stream.reserve(n);
    uint32_t state = RANS_LOW;

    for (size_t i = n; i-- > 0;) {
        uint8_t sym = input[i];
        uint32_t f = freq[sym];
        uint32_t c = cum[sym];
        uint32_t x_max = ((RANS_LOW >> RANS_BITS) << 8) * f;
        while (state >= x_max) {
            stream.push_back(static_cast<uint8_t>(state & 0xFFU));
            state >>= 8;
        }
        state = ((state / f) << RANS_BITS) + (state % f) + c;
    }

    uint16_t active_syms = 0;
    for (int s = 0; s < 256; ++s) if (freq[s] > 0) active_syms++;

    out.reserve(10 + active_syms * 3 + stream.size());
    auto push_u32 = [&](uint32_t v) {
        out.push_back(static_cast<uint8_t>(v & 0xFFU));
        out.push_back(static_cast<uint8_t>((v >> 8) & 0xFFU));
        out.push_back(static_cast<uint8_t>((v >> 16) & 0xFFU));
        out.push_back(static_cast<uint8_t>((v >> 24) & 0xFFU));
    };
    push_u32(static_cast<uint32_t>(n));
    push_u32(state);
    out.push_back(static_cast<uint8_t>(active_syms & 0xFFU));
    out.push_back(static_cast<uint8_t>((active_syms >> 8) & 0xFFU));
    for (int s = 0; s < 256; ++s) {
        if (freq[s] > 0) {
            out.push_back(static_cast<uint8_t>(s));
            out.push_back(static_cast<uint8_t>(freq[s] & 0xFFU));
            out.push_back(static_cast<uint8_t>((freq[s] >> 8) & 0xFFU));
        }
    }
    for (size_t i = stream.size(); i-- > 0;) {
        out.push_back(stream[i]);
    }
    return out;
}

static bool rans_decode(const uint8_t* src, size_t src_len, std::vector<uint8_t>& out) {
    if (src_len < 10) return false;
    auto read_u32 = [](const uint8_t* p) -> uint32_t {
        return static_cast<uint32_t>(p[0]) |
               (static_cast<uint32_t>(p[1]) << 8) |
               (static_cast<uint32_t>(p[2]) << 16) |
               (static_cast<uint32_t>(p[3]) << 24);
    };

    uint32_t n = read_u32(src);
    uint32_t state = read_u32(src + 4);
    uint16_t active_syms = static_cast<uint16_t>(src[8]) | (static_cast<uint16_t>(src[9]) << 8);
    size_t pos = 10;
    if (pos + static_cast<size_t>(active_syms) * 3 > src_len) return false;

    uint16_t freq[256] = {0};
    for (uint16_t k = 0; k < active_syms; ++k) {
        uint8_t s = src[pos];
        uint16_t f = static_cast<uint16_t>(src[pos + 1]) | (static_cast<uint16_t>(src[pos + 2]) << 8);
        freq[s] = f;
        pos += 3;
    }

    uint16_t cum[257] = {0};
    uint8_t lut[RANS_SCALE];
    for (int s = 0; s < 256; ++s) {
        cum[s + 1] = static_cast<uint16_t>(cum[s] + freq[s]);
        for (uint16_t j = cum[s]; j < cum[s + 1] && j < RANS_SCALE; ++j) {
            lut[j] = static_cast<uint8_t>(s);
        }
    }
    if (cum[256] != RANS_SCALE) return false;

    out.resize(n);
    for (uint32_t i = 0; i < n; ++i) {
        uint32_t slot = state & (RANS_SCALE - 1U);
        uint8_t sym = lut[slot];
        out[i] = sym;
        state = freq[sym] * (state >> RANS_BITS) + slot - cum[sym];
        while (state < RANS_LOW && pos < src_len) {
            state = (state << 8) | src[pos++];
        }
    }
    return true;
}

static std::vector<uint8_t> compress_segment_optimal(const uint8_t* src, size_t len, uint8_t file_mode) {
    std::vector<uint8_t> work(src, src + len);
    if (file_mode == THREE_P_MODE_AUDIO_LMS) {
        apply_audio_lms_forward(work);
    } else if (file_mode == THREE_P_MODE_IMAGE_DELTA) {
        apply_image_delta_forward(work);
    }

    std::vector<uint8_t> lz = lz77_encode(work.data(), work.size());
    std::vector<uint8_t> rans = rans_encode(lz);

    if (rans.size() + 1 < len && rans.size() <= lz.size()) {
        std::vector<uint8_t> res;
        res.reserve(rans.size() + 1);
        res.push_back(1);
        res.insert(res.end(), rans.begin(), rans.end());
        return res;
    } else if (lz.size() + 1 < len) {
        std::vector<uint8_t> res;
        res.reserve(lz.size() + 1);
        res.push_back(2);
        res.insert(res.end(), lz.begin(), lz.end());
        return res;
    } else {
        std::vector<uint8_t> res;
        res.reserve(len + 1);
        res.push_back(0);
        res.insert(res.end(), src, src + len);
        return res;
    }
}

static bool decompress_segment_optimal(const uint8_t* src, size_t src_len, std::vector<uint8_t>& dst, size_t expected_len, uint8_t file_mode) {
    if (src_len == 0) {
        dst.clear();
        return expected_len == 0;
    }
    uint8_t seg_type = src[0];
    if (seg_type == 0) {
        if (src_len - 1 != expected_len) return false;
        dst.assign(src + 1, src + src_len);
        return true;
    } else if (seg_type == 1) {
        std::vector<uint8_t> lz;
        if (!rans_decode(src + 1, src_len - 1, lz)) return false;
        if (!lz77_decode(lz.data(), lz.size(), dst, expected_len)) return false;
    } else if (seg_type == 2) {
        if (!lz77_decode(src + 1, src_len - 1, dst, expected_len)) return false;
    } else {
        return false;
    }

    if (file_mode == THREE_P_MODE_AUDIO_LMS) {
        apply_audio_lms_inverse(dst);
    } else if (file_mode == THREE_P_MODE_IMAGE_DELTA) {
        apply_image_delta_inverse(dst);
    }
    return dst.size() == expected_len;
}

static std::string get_ext_lower(const char* path) {
    std::string s(path);
    size_t slash = s.find_last_of("/\\");
    size_t dot = s.find_last_of('.');
    if (dot == std::string::npos || (slash != std::string::npos && dot < slash)) return "";
    std::string ext = s.substr(dot);
    for (char& c : ext) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return ext;
}

int compress_file_3p(
    const char* in_path,
    const char* out_path,
    uint64_t* out_orig_size,
    uint64_t* out_comp_size,
    int* out_mode,
    int num_threads
) {
    if (!in_path || !out_path) return -1;
    std::ifstream ifs(in_path, std::ios::binary);
    if (!ifs) return -2;

    ifs.seekg(0, std::ios::end);
    std::streamoff fsize = ifs.tellg();
    ifs.seekg(0, std::ios::beg);
    if (fsize < 0) return -3;

    std::vector<uint8_t> data(static_cast<size_t>(fsize));
    if (fsize > 0) ifs.read(reinterpret_cast<char*>(data.data()), fsize);
    ifs.close();

    uint64_t orig_size = static_cast<uint64_t>(data.size());
    uint32_t crc = compute_crc32(data.data(), data.size());
    std::string ext = get_ext_lower(in_path);

    uint32_t num_segs = (orig_size == 0) ? 0U : static_cast<uint32_t>((orig_size + SEG_SIZE_DEF - 1ULL) / SEG_SIZE_DEF);

    uint8_t mode = THREE_P_MODE_LZ77_RANS;
    if (is_likely_incompressible(data.data(), data.size())) {
        mode = THREE_P_MODE_PASSTHROUGH;
    } else if (ext == ".wav" || ext == ".pcm") {
        mode = THREE_P_MODE_AUDIO_LMS;
    } else if (ext == ".bmp" || ext == ".raw" || ext == ".tga") {
        mode = THREE_P_MODE_IMAGE_DELTA;
    }

    std::vector<std::vector<uint8_t>> segs(num_segs);
    uint64_t total_payload = 0;

    if (mode != THREE_P_MODE_PASSTHROUGH && num_segs > 0) {
        int hw = static_cast<int>(std::thread::hardware_concurrency());
        int threads = (num_threads > 0) ? num_threads : std::max(1, hw);
        threads = std::min<int>(threads, static_cast<int>(num_segs));

        if (threads <= 1) {
            for (uint32_t s = 0; s < num_segs; ++s) {
                size_t off = static_cast<size_t>(s) * SEG_SIZE_DEF;
                size_t len = std::min<size_t>(SEG_SIZE_DEF, static_cast<size_t>(orig_size - off));
                segs[s] = compress_segment_optimal(data.data() + off, len, mode);
            }
        } else {
            std::atomic<uint32_t> next_seg{0};
            std::vector<std::thread> pool;
            pool.reserve(static_cast<size_t>(threads));
            for (int t = 0; t < threads; ++t) {
                pool.emplace_back([&]() {
                    while (true) {
                        uint32_t s = next_seg.fetch_add(1, std::memory_order_relaxed);
                        if (s >= num_segs) break;
                        size_t off = static_cast<size_t>(s) * SEG_SIZE_DEF;
                        size_t len = std::min<size_t>(SEG_SIZE_DEF, static_cast<size_t>(orig_size - off));
                        segs[s] = compress_segment_optimal(data.data() + off, len, mode);
                    }
                });
            }
            for (auto& th : pool) th.join();
        }

        for (uint32_t s = 0; s < num_segs; ++s) total_payload += segs[s].size();

        if (total_payload >= orig_size) {
            mode = THREE_P_MODE_PASSTHROUGH;
        }
    }

    std::ofstream ofs(out_path, std::ios::binary);
    if (!ofs) return -4;

    FileHeader3P hdr{};
    hdr.magic = MAGIC_3P;
    hdr.mode = mode;
    hdr.orig_ext_len = static_cast<uint8_t>(std::min<size_t>(32, ext.size()));
    hdr.flags = 0;
    hdr.orig_size = orig_size;
    hdr.crc32 = crc;
    hdr.segment_size = SEG_SIZE_DEF;
    hdr.num_segments = num_segs;

    uint64_t header_bytes = sizeof(FileHeader3P) + hdr.orig_ext_len + static_cast<uint64_t>(num_segs) * sizeof(uint32_t);

    if (mode == THREE_P_MODE_PASSTHROUGH) {
        hdr.comp_size = header_bytes + orig_size;
        ofs.write(reinterpret_cast<const char*>(&hdr), sizeof(hdr));
        if (hdr.orig_ext_len > 0) ofs.write(ext.data(), hdr.orig_ext_len);
        for (uint32_t s = 0; s < num_segs; ++s) {
            uint32_t slen = static_cast<uint32_t>(std::min<uint64_t>(SEG_SIZE_DEF, orig_size - static_cast<uint64_t>(s) * SEG_SIZE_DEF));
            ofs.write(reinterpret_cast<const char*>(&slen), sizeof(uint32_t));
        }
        if (orig_size > 0) ofs.write(reinterpret_cast<const char*>(data.data()), static_cast<std::streamsize>(orig_size));
    } else {
        hdr.comp_size = header_bytes + total_payload;
        ofs.write(reinterpret_cast<const char*>(&hdr), sizeof(hdr));
        if (hdr.orig_ext_len > 0) ofs.write(ext.data(), hdr.orig_ext_len);
        for (uint32_t s = 0; s < num_segs; ++s) {
            uint32_t slen = static_cast<uint32_t>(segs[s].size());
            ofs.write(reinterpret_cast<const char*>(&slen), sizeof(uint32_t));
        }
        for (uint32_t s = 0; s < num_segs; ++s) {
            ofs.write(reinterpret_cast<const char*>(segs[s].data()), static_cast<std::streamsize>(segs[s].size()));
        }
    }
    ofs.close();

    if (out_orig_size) *out_orig_size = orig_size;
    if (out_comp_size) *out_comp_size = hdr.comp_size;
    if (out_mode) *out_mode = static_cast<int>(mode);
    return 0;
}

int peek_3p_metadata(
    const char* archive_path,
    uint64_t* out_orig_size,
    uint64_t* out_comp_size,
    char* out_ext_buf,
    int* out_mode
) {
    if (!archive_path) return -1;
    std::ifstream ifs(archive_path, std::ios::binary);
    if (!ifs) return -2;
    FileHeader3P hdr{};
    ifs.read(reinterpret_cast<char*>(&hdr), sizeof(FileHeader3P));
    if (!ifs || hdr.magic != MAGIC_3P) return -3;
    char ext[36] = {0};
    if (hdr.orig_ext_len > 0 && hdr.orig_ext_len <= 32) {
        ifs.read(ext, hdr.orig_ext_len);
    }
    if (out_orig_size) *out_orig_size = hdr.orig_size;
    if (out_comp_size) *out_comp_size = hdr.comp_size;
    if (out_ext_buf) std::strcpy(out_ext_buf, ext);
    if (out_mode) *out_mode = static_cast<int>(hdr.mode);
    return 0;
}

struct StreamHandle3P {
    std::ifstream ifs;
    FileHeader3P hdr{};
    char orig_ext[36]{};
    std::vector<uint32_t> seg_comp_lens;
    std::vector<uint64_t> seg_offsets;
    uint32_t cached_seg_idx = 0xFFFFFFFFU;
    std::vector<uint8_t> cached_seg_data;
};

void* open_3p_stream(
    const char* archive_path,
    uint64_t* out_orig_size,
    char* out_ext_buf,
    int* out_mode
) {
    if (!archive_path) return nullptr;
    StreamHandle3P* h = new StreamHandle3P();
    h->ifs.open(archive_path, std::ios::binary);
    if (!h->ifs) { delete h; return nullptr; }

    h->ifs.read(reinterpret_cast<char*>(&h->hdr), sizeof(FileHeader3P));
    if (!h->ifs || h->hdr.magic != MAGIC_3P) { delete h; return nullptr; }

    std::memset(h->orig_ext, 0, sizeof(h->orig_ext));
    if (h->hdr.orig_ext_len > 0 && h->hdr.orig_ext_len <= 32) {
        h->ifs.read(h->orig_ext, h->hdr.orig_ext_len);
    }

    h->seg_comp_lens.resize(h->hdr.num_segments);
    h->seg_offsets.resize(h->hdr.num_segments);
    if (h->hdr.num_segments > 0) {
        h->ifs.read(reinterpret_cast<char*>(h->seg_comp_lens.data()),
                    static_cast<std::streamsize>(h->hdr.num_segments * sizeof(uint32_t)));
    }

    uint64_t cur_off = sizeof(FileHeader3P) + h->hdr.orig_ext_len +
                       static_cast<uint64_t>(h->hdr.num_segments) * sizeof(uint32_t);
    for (uint32_t s = 0; s < h->hdr.num_segments; ++s) {
        h->seg_offsets[s] = cur_off;
        cur_off += h->seg_comp_lens[s];
    }

    if (out_orig_size) *out_orig_size = h->hdr.orig_size;
    if (out_ext_buf) std::strcpy(out_ext_buf, h->orig_ext);
    if (out_mode) *out_mode = static_cast<int>(h->hdr.mode);
    return h;
}

int64_t read_3p_stream(
    void* handle,
    uint64_t offset,
    uint8_t* dst_buf,
    uint64_t bytes_to_read
) {
    StreamHandle3P* h = static_cast<StreamHandle3P*>(handle);
    if (!h || !dst_buf || offset >= h->hdr.orig_size || bytes_to_read == 0) return 0;

    uint64_t avail = std::min<uint64_t>(bytes_to_read, h->hdr.orig_size - offset);
    uint64_t copied = 0;

    while (copied < avail) {
        uint64_t pos = offset + copied;
        uint32_t seg_idx = static_cast<uint32_t>(pos / h->hdr.segment_size);
        size_t in_seg_off = static_cast<size_t>(pos % h->hdr.segment_size);

        if (h->cached_seg_idx != seg_idx) {
            size_t expected = static_cast<size_t>(
                std::min<uint64_t>(h->hdr.segment_size,
                                   h->hdr.orig_size - static_cast<uint64_t>(seg_idx) * h->hdr.segment_size)
            );
            std::vector<uint8_t> comp_buf(h->seg_comp_lens[seg_idx]);
            h->ifs.clear();
            h->ifs.seekg(static_cast<std::streamoff>(h->seg_offsets[seg_idx]), std::ios::beg);
            h->ifs.read(reinterpret_cast<char*>(comp_buf.data()), static_cast<std::streamsize>(comp_buf.size()));

            if (h->hdr.mode == THREE_P_MODE_PASSTHROUGH) {
                h->cached_seg_data = std::move(comp_buf);
            } else {
                if (!decompress_segment_optimal(comp_buf.data(), comp_buf.size(),
                                                h->cached_seg_data, expected, h->hdr.mode)) {
                    return -1;
                }
            }
            h->cached_seg_idx = seg_idx;
        }

        size_t chunk = static_cast<size_t>(
            std::min<uint64_t>(avail - copied, h->cached_seg_data.size() - in_seg_off)
        );
        std::memcpy(dst_buf + copied, h->cached_seg_data.data() + in_seg_off, chunk);
        copied += chunk;
    }
    return static_cast<int64_t>(copied);
}

void close_3p_stream(void* handle) {
    delete static_cast<StreamHandle3P*>(handle);
}

int decompress_file_3p(const char* archive_path, const char* out_path) {
    uint64_t orig_size = 0;
    void* h = open_3p_stream(archive_path, &orig_size, nullptr, nullptr);
    if (!h) return -1;

    StreamHandle3P* sh = static_cast<StreamHandle3P*>(h);
    uint32_t expected_crc = sh->hdr.crc32;

    std::vector<uint8_t> buf(static_cast<size_t>(orig_size));
    if (orig_size > 0) {
        int64_t got = read_3p_stream(h, 0, buf.data(), orig_size);
        if (got != static_cast<int64_t>(orig_size)) {
            close_3p_stream(h);
            return -2;
        }
    }
    close_3p_stream(h);

    uint32_t actual_crc = compute_crc32(buf.data(), buf.size());
    if (actual_crc != expected_crc) return -3;

    std::ofstream ofs(out_path, std::ios::binary);
    if (!ofs) return -4;
    if (!buf.empty()) ofs.write(reinterpret_cast<const char*>(buf.data()), static_cast<std::streamsize>(buf.size()));
    ofs.close();
    return 0;
}

int verify_roundtrip_3p(const char* archive_path, const char* orig_path) {
    uint64_t orig_size = 0;
    void* h = open_3p_stream(archive_path, &orig_size, nullptr, nullptr);
    if (!h) return 0;

    StreamHandle3P* sh = static_cast<StreamHandle3P*>(h);
    uint32_t expected_crc = sh->hdr.crc32;

    std::vector<uint8_t> restored(static_cast<size_t>(orig_size));
    if (orig_size > 0) {
        int64_t got = read_3p_stream(h, 0, restored.data(), orig_size);
        if (got != static_cast<int64_t>(orig_size)) {
            close_3p_stream(h);
            return 0;
        }
    }
    close_3p_stream(h);

    if (compute_crc32(restored.data(), restored.size()) != expected_crc) return 0;

    if (orig_path) {
        std::ifstream ifs(orig_path, std::ios::binary);
        if (!ifs) return 0;
        std::vector<uint8_t> orig_bytes((std::istreambuf_iterator<char>(ifs)), std::istreambuf_iterator<char>());
        if (orig_bytes.size() != restored.size()) return 0;
        if (std::memcmp(orig_bytes.data(), restored.data(), orig_bytes.size()) != 0) return 0;
    }
    return 1;
}
