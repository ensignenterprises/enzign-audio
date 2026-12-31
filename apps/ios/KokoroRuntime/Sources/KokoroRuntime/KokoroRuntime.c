#include "KokoroRuntime.h"
#include <onnxruntime_c_api.h>
#include <stdlib.h>
#include <string.h>

struct KokoroSession {
    const OrtApi *api;
    OrtEnv *environment;
    OrtSession *model;
    OrtMemoryInfo *memory;
    OrtRunOptions *run;
};

static int succeeded(const OrtApi *api, OrtStatus *status) {
    if (status == NULL) return 1;
    api->ReleaseStatus(status);
    return 0;
}

static int open_model(KokoroSession *session, const char *path, OrtSessionOptions *options, int *invalid_model) {
    const OrtApi *api = session->api;
    OrtStatus *status = api->CreateSession(session->environment, path, options, &session->model);
    if (status == NULL) return 1;
    OrtErrorCode code = api->GetErrorCode(status);
    *invalid_model = code == ORT_NO_SUCHFILE || code == ORT_NO_MODEL ||
        code == ORT_INVALID_PROTOBUF || code == ORT_INVALID_GRAPH;
    api->ReleaseStatus(status);
    return 0;
}

KokoroSession *kokoro_open(const char *path, int *invalid_model) {
    *invalid_model = 0;
    const OrtApi *api = OrtGetApiBase()->GetApi(ORT_API_VERSION);
    if (api == NULL) return NULL;
    KokoroSession *session = calloc(1, sizeof(*session));
    if (session == NULL) return NULL;
    session->api = api;
    OrtSessionOptions *options = NULL;
    int ready =
        succeeded(api, api->CreateEnv(ORT_LOGGING_LEVEL_FATAL, "reader", &session->environment)) &&
        succeeded(api, api->DisableTelemetryEvents(session->environment)) &&
        succeeded(api, api->CreateSessionOptions(&options)) &&
        succeeded(api, api->SetIntraOpNumThreads(options, 4)) &&
        succeeded(api, api->SetSessionLogSeverityLevel(options, ORT_LOGGING_LEVEL_FATAL)) &&
        succeeded(api, api->AddSessionConfigEntry(options, "session.intra_op.allow_spinning", "0")) &&
        open_model(session, path, options, invalid_model) &&
        succeeded(api, api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &session->memory)) &&
        succeeded(api, api->CreateRunOptions(&session->run));
    if (options != NULL) api->ReleaseSessionOptions(options);
    if (ready) return session;
    kokoro_close(session);
    return NULL;
}

void kokoro_close(KokoroSession *session) {
    if (session == NULL) return;
    if (session->run != NULL) session->api->ReleaseRunOptions(session->run);
    if (session->memory != NULL) session->api->ReleaseMemoryInfo(session->memory);
    if (session->model != NULL) session->api->ReleaseSession(session->model);
    if (session->environment != NULL) session->api->ReleaseEnv(session->environment);
    free(session);
}

void kokoro_interrupt(KokoroSession *session) {
    succeeded(session->api, session->api->RunOptionsSetTerminate(session->run));
}

static int tensor_count(const OrtApi *api, const OrtValue *value,
                        ONNXTensorElementDataType expected, size_t *count) {
    OrtTensorTypeAndShapeInfo *info = NULL;
    if (!succeeded(api, api->GetTensorTypeAndShape(value, &info))) return 0;
    ONNXTensorElementDataType type;
    int valid = succeeded(api, api->GetTensorElementType(info, &type)) && type == expected &&
        succeeded(api, api->GetTensorShapeElementCount(info, count));
    api->ReleaseTensorTypeAndShapeInfo(info);
    return valid;
}

int kokoro_enroll(KokoroSession *session, float *pcm, size_t count, float *pack, size_t capacity) {
    const size_t values = 510 * 256;
    if (!session || !pcm || !pack || count < 80000 || count > 480000 || capacity != values) return 0;
    const OrtApi *api = session->api;
    const char *inputs[] = {"pcm"};
    const char *outputs[] = {"pack", "voiced"};
    const int64_t shape[] = {(int64_t)count};
    OrtValue *input = NULL, *output[2] = {NULL, NULL};
    if (!succeeded(api, api->CreateTensorWithDataAsOrtValue(session->memory, pcm, count * sizeof(float), shape,
                    1, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &input))) return 0;
    const OrtValue *ordered[] = {input};
    size_t length = 0, frames = 0;
    void *style = NULL, *voiced = NULL;
    int valid = succeeded(api, api->Run(session->model, NULL, inputs, ordered, 1, outputs, 2, output)) &&
        tensor_count(api, output[0], ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &length) && length == values &&
        tensor_count(api, output[1], ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &frames) && frames == 1 &&
        succeeded(api, api->GetTensorMutableData(output[0], &style)) &&
        succeeded(api, api->GetTensorMutableData(output[1], &voiced));
    if (valid) {
        if (*(float *)voiced >= 100) memcpy(pack, style, values * sizeof(float));
        else valid = -1;
    }
    api->ReleaseValue(input);
    if (output[0]) api->ReleaseValue(output[0]);
    if (output[1]) api->ReleaseValue(output[1]);
    return valid;
}

int kokoro_synthesize(KokoroSession *session, int64_t *ids, size_t count,
                      float *style, float speed, KokoroResult *result) {
    const OrtApi *api = session->api;
    const OrtMemoryInfo *memory = session->memory;
    const char *input_names[] = {"input_ids", "style", "speed"};
    const char *output_names[] = {"waveform", "duration"};
    const int64_t tokens[] = {1, (int64_t)count};
    const int64_t row[] = {1, 256};
    const int64_t rate[] = {1};
    OrtValue *input[3] = {0};
    OrtValue *output[2] = {0};
    void *samples = NULL;
    void *frames = NULL;
    int ready =
        succeeded(api, api->RunOptionsUnsetTerminate(session->run)) &&
        succeeded(api, api->CreateTensorWithDataAsOrtValue(memory, ids, count * sizeof(*ids), tokens, 2,
                                                           ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &input[0])) &&
        succeeded(api, api->CreateTensorWithDataAsOrtValue(memory, style, 256 * sizeof(*style), row, 2,
                                                           ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &input[1])) &&
        succeeded(api, api->CreateTensorWithDataAsOrtValue(memory, &speed, sizeof(speed), rate, 1,
                                                           ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &input[2]));
    const OrtValue *ordered_inputs[] = {input[0], input[1], input[2]};
    int valid = ready &&
        succeeded(api, api->Run(session->model, session->run, input_names, ordered_inputs, 3, output_names, 2, output)) &&
        tensor_count(api, output[0], ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &result->sample_count) &&
        tensor_count(api, output[1], ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &result->frame_count) &&
        result->sample_count <= 90 * 24000 && result->frame_count == count &&
        succeeded(api, api->GetTensorMutableData(output[0], &samples)) &&
        succeeded(api, api->GetTensorMutableData(output[1], &frames));

    for (int i = 0; i < 3; ++i) {
        if (input[i] != NULL) api->ReleaseValue(input[i]);
    }
    result->waveform = output[0];
    result->duration = output[1];
    if (valid) {
        result->samples = samples;
        result->frames = frames;
    } else {
        kokoro_release_result(session, result);
    }
    return valid;
}

void kokoro_release_result(KokoroSession *session, KokoroResult *result) {
    if (result->waveform != NULL) session->api->ReleaseValue(result->waveform);
    if (result->duration != NULL) session->api->ReleaseValue(result->duration);
    *result = (KokoroResult){0};
}
