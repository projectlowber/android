#ifndef THREE_P_CORE_H
#define THREE_P_CORE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define THREE_P_MODE_PASSTHROUGH  0
#define THREE_P_MODE_LZ77_RANS    1
#define THREE_P_MODE_AUDIO_LMS    2
#define THREE_P_MODE_IMAGE_DELTA  3

int compress_file_3p(
    const char* in_path,
    const char* out_path,
    uint64_t* out_orig_size,
    uint64_t* out_comp_size,
    int* out_mode,
    int num_threads
);

int decompress_file_3p(
    const char* archive_path,
    const char* out_path
);

void* open_3p_stream(
    const char* archive_path,
    uint64_t* out_orig_size,
    char* out_ext_buf,
    int* out_mode
);

int64_t read_3p_stream(
    void* handle,
    uint64_t offset,
    uint8_t* dst_buf,
    uint64_t bytes_to_read
);

void close_3p_stream(void* handle);

int verify_roundtrip_3p(
    const char* archive_path,
    const char* orig_path
);

int peek_3p_metadata(
    const char* archive_path,
    uint64_t* out_orig_size,
    uint64_t* out_comp_size,
    char* out_ext_buf,
    int* out_mode
);

#ifdef __cplusplus
}
#endif

#endif /* THREE_P_CORE_H */
