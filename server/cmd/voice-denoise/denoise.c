/*
 * voice-denoise removes background noise from speech with a DPDFNet model
 * (https://github.com/ceva-ip/DPDFNet, Apache-2.0) on ONNX Runtime.
 *
 *   voice-denoise MODEL.onnx LIMIT_DB CAUTION <in.f32 >out.f32
 *
 * Input and output are mono 32-bit float PCM at 16 kHz, in the machine's byte
 * order, with the same number of samples. LIMIT_DB caps
 * how far noise is turned down: a little of it left in keeps faint words.
 * CAUTION, from 0 to below 1, holds back most where the model turns sound down
 * only partly. It does that to the starts and ends of words, while it is sure
 * about noise by itself.
 *
 * The server runs this as a child process, like FFmpeg (ADR 0022). It opens
 * no files but the model and makes no network connections.
 */
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <onnxruntime_c_api.h>

#define SAMPLE_RATE 16000
#define MAX_WINDOW 960
/* The model answers this many frames late. */
#define MODEL_DELAY 4

static const OrtApi *ort;

static void fail(const char *what) {
    fprintf(stderr, "voice-denoise: %s\n", what);
    exit(1);
}

static void check(OrtStatus *status) {
    if (status != NULL) fail(ort->GetErrorMessage(status));
}

static void *allocate(size_t count, size_t size) {
    void *memory = calloc(count, size);
    if (memory == NULL) fail("out of memory");
    return memory;
}

typedef struct {
    OrtSession *session;
    OrtMemoryInfo *memory;
    int window, bins;
    size_t state_size;
    float *state, *next_state;
} Model;

static char *metadata(const OrtModelMetadata *data, OrtAllocator *allocator, const char *key) {
    char *value = NULL;
    check(ort->ModelMetadataLookupCustomMetadataMap(data, allocator, key, &value));
    if (value == NULL) fail("the model has no streaming metadata");
    return value;
}

static long metadata_number(const OrtModelMetadata *data, OrtAllocator *allocator, const char *key) {
    char *text = metadata(data, allocator, key);
    long value = strtol(text, NULL, 10);
    check(ort->AllocatorFree(allocator, text));
    return value;
}

/* Copies a comma-separated list to state and returns how many it held. */
static size_t metadata_list(const OrtModelMetadata *data, OrtAllocator *allocator, const char *key,
                            float *state, size_t room) {
    char *text = metadata(data, allocator, key), *at = text;
    size_t count = 0;
    while (*at != '\0') {
        char *end;
        float value = strtof(at, &end);
        if (end == at || count == room) fail("the model's initial state is invalid");
        state[count++] = value;
        at = *end == ',' ? end + 1 : end;
    }
    check(ort->AllocatorFree(allocator, text));
    return count;
}

static void open_model(Model *model, const char *path) {
    OrtEnv *env;
    OrtSessionOptions *options;
    OrtModelMetadata *data;
    OrtAllocator *allocator;
    check(ort->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "voice-denoise", &env));
    check(ort->DisableTelemetryEvents(env));
    check(ort->CreateSessionOptions(&options));
    check(ort->SetIntraOpNumThreads(options, 1));
    check(ort->SetInterOpNumThreads(options, 1));
    check(ort->SetSessionGraphOptimizationLevel(options, ORT_ENABLE_ALL));
    check(ort->CreateSession(env, path, options, &model->session));
    check(ort->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &model->memory));
    check(ort->GetAllocatorWithDefaultOptions(&allocator));
    check(ort->SessionGetModelMetadata(model->session, &data));

    if (metadata_number(data, allocator, "sample_rate") != SAMPLE_RATE) fail("the model is not for 16 kHz audio");
    long window = metadata_number(data, allocator, "window_length");
    long state = metadata_number(data, allocator, "state_size");
    if (window < 2 || window > MAX_WINDOW || window % 2 != 0 || state < 1 || state > 10000000) {
        fail("the model's dimensions are unsupported");
    }
    model->window = (int)window;
    model->bins = model->window / 2 + 1;
    model->state_size = (size_t)state;
    model->state = allocate(model->state_size, sizeof(float));
    model->next_state = allocate(model->state_size, sizeof(float));
    size_t used = metadata_list(data, allocator, "erb_norm_init", model->state, model->state_size);
    metadata_list(data, allocator, "spec_norm_init", model->state + used, model->state_size - used);
}

static OrtValue *tensor(const Model *model, float *values, size_t count, const int64_t *shape, size_t rank) {
    OrtValue *value = NULL;
    check(ort->CreateTensorWithDataAsOrtValue(model->memory, values, count * sizeof(float), shape, rank,
                                             ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &value));
    return value;
}

/* Runs one frame of interleaved real and imaginary bins through the model. */
static void run(Model *model, float *spectrum, float *enhanced) {
    static const char *const inputs[] = {"spec", "state_in"};
    static const char *const outputs[] = {"spec_e", "state_out"};
    const int64_t frame[] = {1, 1, model->bins, 2};
    const int64_t state[] = {(int64_t)model->state_size};
    size_t size = (size_t)model->bins * 2;
    OrtValue *in[] = {tensor(model, spectrum, size, frame, 4), tensor(model, model->state, model->state_size, state, 1)};
    OrtValue *out[] = {tensor(model, enhanced, size, frame, 4), tensor(model, model->next_state, model->state_size, state, 1)};
    check(ort->Run(model->session, NULL, inputs, (const OrtValue *const *)in, 2, outputs, 2, out));
    for (int i = 0; i < 2; i++) {
        ort->ReleaseValue(in[i]);
        ort->ReleaseValue(out[i]);
    }
    float *swap = model->state;
    model->state = model->next_state;
    model->next_state = swap;
}

static float *read_all(size_t *count) {
    size_t room = 1 << 18, used = 0;
    float *samples = allocate(room, sizeof(float));
    for (;;) {
        used += fread(samples + used, sizeof(float), room - used, stdin);
        if (used < room) break;
        room *= 2;
        samples = realloc(samples, room * sizeof(float));
        if (samples == NULL) fail("out of memory");
    }
    if (ferror(stdin)) fail("could not read audio");
    for (size_t i = 0; i < used; i++) {
        if (!isfinite(samples[i])) samples[i] = 0;
    }
    *count = used;
    return samples;
}

int main(int argc, char **argv) {
    if (argc != 4) fail("usage: voice-denoise MODEL LIMIT_DB CAUTION <in.f32 >out.f32");
    char *end;
    double limit = strtod(argv[2], &end);
    if (end == argv[2] || *end != '\0' || !(limit >= 0 && limit <= 100)) fail("LIMIT_DB must be from 0 to 100");
    double caution = strtod(argv[3], &end);
    if (end == argv[3] || *end != '\0' || !(caution >= 0 && caution < 1)) fail("CAUTION must be from 0 to below 1");
    ort = OrtGetApiBase()->GetApi(ORT_API_VERSION);
    if (ort == NULL) fail("ONNX Runtime is older than its headers");
    Model model = {0};
    open_model(&model, argv[1]);

    size_t count;
    float *audio = read_all(&count);
    const int window = model.window, hop = window / 2, bins = model.bins;
    const float keep = (float)pow(10, -limit / 20);
    /* Half, because it is applied to power instead of size. */
    const float exponent = (float)(1 - caution) / 2;

    /* A direct transform is quick enough for a window this small. */
    float shape[MAX_WINDOW], cosine[MAX_WINDOW], sine[MAX_WINDOW];
    for (int i = 0; i < window; i++) {
        double rise = sin(0.5 * M_PI * (i + 0.5) / hop);
        shape[i] = (float)sin(0.5 * M_PI * rise * rise);
        cosine[i] = (float)cos(2 * M_PI * i / window);
        sine[i] = (float)sin(2 * M_PI * i / window);
    }

    /* Frames start half a window early, and the model's delay follows the end. */
    const size_t lead = (size_t)hop, delay = (size_t)hop * MODEL_DELAY;
    const size_t frames = (count + lead + delay + (size_t)hop - 1) / (size_t)hop;
    float *out = allocate((frames + 1) * (size_t)hop, sizeof(float));
    float *history = allocate((size_t)(MODEL_DELAY + 1) * (size_t)bins * 2, sizeof(float));
    float *enhanced = allocate((size_t)bins * 2, sizeof(float));
    for (size_t frame = 0; frame < frames; frame++) {
        float block[MAX_WINDOW];
        for (int i = 0; i < window; i++) {
            size_t at = frame * (size_t)hop + (size_t)i;
            block[i] = at >= lead && at - lead < count ? audio[at - lead] * shape[i] : 0;
        }
        float *spectrum = history + (frame % (MODEL_DELAY + 1)) * (size_t)bins * 2;
        for (int k = 0; k < bins; k++) {
            float re = 0, im = 0;
            for (int i = 0, turn = 0; i < window; i++) {
                re += block[i] * cosine[turn];
                im -= block[i] * sine[turn];
                turn += k;
                if (turn >= window) turn -= window;
            }
            spectrum[2 * k] = re;
            spectrum[2 * k + 1] = im;
        }
        run(&model, spectrum, enhanced);
        /* The oldest frame kept is the one this answer belongs to. */
        const float *noisy = history + ((frame + 1) % (MODEL_DELAY + 1)) * (size_t)bins * 2;
        for (int k = 0; k < bins; k++) {
            float re = noisy[2 * k], im = noisy[2 * k + 1], power = re * re + im * im;
            float left = enhanced[2 * k] * enhanced[2 * k] + enhanced[2 * k + 1] * enhanced[2 * k + 1];
            if (!isfinite(left)) fail("the model returned invalid sound");
            float gain = left < power ? keep + (1 - keep) * powf(left / power, exponent) : 1;
            enhanced[2 * k] = gain * re;
            enhanced[2 * k + 1] = gain * im;
        }
        for (int i = 0; i < window; i++) {
            float sum = enhanced[0] + (i % 2 == 0 ? enhanced[2 * (bins - 1)] : -enhanced[2 * (bins - 1)]);
            for (int k = 1, turn = i; k < bins - 1; k++) {
                sum += 2 * (enhanced[2 * k] * cosine[turn] - enhanced[2 * k + 1] * sine[turn]);
                turn += i;
                if (turn >= window) turn -= window;
            }
            out[frame * (size_t)hop + (size_t)i] += sum / (float)window * shape[i];
        }
    }
    if (fwrite(out + lead + delay, sizeof(float), count, stdout) != count || fflush(stdout) != 0) {
        fail("could not write audio");
    }
    return 0;
}
