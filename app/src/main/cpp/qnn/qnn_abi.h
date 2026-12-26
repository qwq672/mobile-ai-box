// Clean-room C ABI declarations for Qualcomm AI Runtime (QAIRT) dynamic loading.
//
// This file is written from the public QNN API contract and contains no Qualcomm
// header code. At runtime libQnnHtp.so / libQnnSystem.so / libGenie.so are loaded
// with dlopen(), so the app never links against proprietary SDK libraries and
// never ships SDK binaries inside the APK.
#pragma once

#include <cstdarg>
#include <cstddef>
#include <cstdint>

namespace aq {

using ErrorHandle = uint64_t;
using ContextBinarySize = uint64_t;
using Handle = void*;

using BackendHandle = void*;
using ContextHandle = void*;
using DeviceHandle = void*;
using GraphHandle = void*;
using LogHandle = void*;
using ProfileHandle = void*;
using SignalHandle = void*;
using SystemContextHandle = void*;

constexpr ErrorHandle kSuccess = 0;

struct Version {
    uint32_t major;
    uint32_t minor;
    uint32_t patch;
};

struct ApiVersion {
    Version coreApiVersion;
    Version backendApiVersion;
};

struct ScaleOffset {
    float scale;
    int32_t offset;
};

struct QuantizeParams {
    int32_t encodingDefinition;
    int32_t quantizationEncoding;
    union {
        ScaleOffset scaleOffsetEncoding;
        uint64_t opaque[4];
    };
};

struct ClientBuffer {
    void* data;
    uint32_t dataSize;
    uint32_t reserved;
};

struct TensorV1 {
    uint32_t id;
    const char* name;
    int32_t type;
    uint32_t dataFormat;
    uint32_t dataType;
    QuantizeParams quantizeParams;
    uint32_t rank;
    const uint32_t* dimensions;
    uint32_t memType;
    ClientBuffer clientBuf;
};

struct Tensor {
    int32_t version;
    union {
        TensorV1 v1;
        uint64_t opaque[17];
    };
};

struct ContextConfig {
    uint32_t option;
    union {
        int32_t priority;
        void* customConfig;
        uint64_t customPad;
    };
};

struct HtpContextCustomConfig {
    uint32_t option;
    union {
        uint8_t weightSharingEnabled;
        uint64_t opaque[2];
    };
};

struct SignalConfig {
    uint32_t option;
    union {
        void* customConfig;
        uint64_t timeoutDurationUs;
    };
};

struct HtpPerfInfrastructure {
    Handle createPowerConfigId;
    Handle destroyPowerConfigId;
    Handle setPowerConfig;
    Handle setMemoryConfig;
};

struct HtpDeviceInfrastructure {
    int32_t infraType;
    union {
        HtpPerfInfrastructure perfInfra;
        uint64_t opaque[4];
    };
};

struct HtpDcvsV3 {
    uint32_t contextId;
    uint32_t setDcvsEnable;
    uint32_t dcvsEnable;
    uint32_t powerMode;
    uint32_t setSleepLatency;
    uint32_t sleepLatency;
    uint32_t setSleepDisable;
    uint32_t sleepDisable;
    uint32_t setBusParams;
    uint32_t busVoltageCornerMin;
    uint32_t busVoltageCornerTarget;
    uint32_t busVoltageCornerMax;
    uint32_t setCoreParams;
    uint32_t coreVoltageCornerMin;
    uint32_t coreVoltageCornerTarget;
    uint32_t coreVoltageCornerMax;
};

struct HtpPowerConfig {
    uint32_t option;
    HtpDcvsV3 dcvsV3Config;
};

// SystemContext BinaryInfo / GraphInfo layouts (LP64).
// Only the common leading fields of GraphInfoV1/V2/V3 are accessed.
struct SystemGraphInfo {
    int32_t version;
    const char* graphName;
    uint32_t numGraphInputs;
    Tensor* graphInputs;
    uint32_t numGraphOutputs;
    Tensor* graphOutputs;
    uint64_t trailingOpaque[5];
};

using GetInterfaceProvidersFn = ErrorHandle (*)(const void*** providers, uint32_t* count);
using GetSystemInterfaceProvidersFn = ErrorHandle (*)(const void*** providers, uint32_t* count);

using BackendCreateFn = ErrorHandle (*)(LogHandle logger, const void* const* config, BackendHandle* backend);
using BackendFreeFn = ErrorHandle (*)(BackendHandle backend);
using ContextCreateFromBinaryFn = ErrorHandle (*)(BackendHandle backend, DeviceHandle device,
                                                  const void* const* config, const void* binaryBuffer,
                                                  ContextBinarySize binarySize, ContextHandle* context,
                                                  ProfileHandle profile);
using ContextFreeFn = ErrorHandle (*)(ContextHandle context, ProfileHandle profile);
using GraphRetrieveFn = ErrorHandle (*)(ContextHandle context, const char* graphName, GraphHandle* graph);
using GraphExecuteFn = ErrorHandle (*)(GraphHandle graph, const Tensor* inputs, uint32_t numInputs,
                                       Tensor* outputs, uint32_t numOutputs, ProfileHandle profile,
                                       SignalHandle signal);
using LogCreateFn = ErrorHandle (*)(void* callback, int32_t maxLogLevel, LogHandle* logger);
using LogFreeFn = ErrorHandle (*)(LogHandle logger);
using DeviceGetInfrastructureFn = ErrorHandle (*)(const void* deviceInfra);
using SignalCreateFn = ErrorHandle (*)(BackendHandle backend, const void* const* config, SignalHandle* signal);
using SignalTriggerFn = ErrorHandle (*)(SignalHandle signal);
using SignalFreeFn = ErrorHandle (*)(SignalHandle signal);
using ErrorGetVerboseMessageFn = ErrorHandle (*)(ErrorHandle error, const char** message);
using ErrorFreeVerboseMessageFn = ErrorHandle (*)(const char* message);

using SystemContextCreateFn = ErrorHandle (*)(SystemContextHandle* sysCtx);
using SystemContextGetMetaDataFn = ErrorHandle (*)(SystemContextHandle sysCtx, const void* binaryBuffer,
                                                   uint64_t binaryBufferSize, const void** binaryInfo);
using SystemContextFreeFn = ErrorHandle (*)(SystemContextHandle sysCtx);

// Offsets inside QnnInterface_t / QnnSystemInterface_t (verified by static_asserts
// against QAIRT 2.51 headers at build-verification time).
constexpr size_t kInterfaceFnsOffset = 40;      // v2_XX function table pointer
constexpr size_t kInterfaceApiVersionOffset = 16;
constexpr size_t kSystemFnsOffset = 32;         // v1_XX function table pointer

// Offsets inside QnnInterface_ImplementationV2_XX_t (stable early members).
constexpr size_t kFnBackendCreate = 8;
constexpr size_t kFnBackendFree = 64;
constexpr size_t kFnContextCreateFromBinary = 104;
constexpr size_t kFnContextFree = 112;
constexpr size_t kFnGraphRetrieve = 160;
constexpr size_t kFnGraphExecute = 168;
constexpr size_t kFnLogCreate = 200;
constexpr size_t kFnLogFree = 216;
constexpr size_t kFnDeviceGetInfrastructure = 312;
constexpr size_t kFnSignalCreate = 352;
constexpr size_t kFnSignalTrigger = 368;
constexpr size_t kFnSignalFree = 376;
constexpr size_t kFnErrorGetVerboseMessage = 392;
constexpr size_t kFnErrorFreeVerboseMessage = 400;

// Offsets inside QnnSystemInterface_ImplementationV1_XX_t.
constexpr size_t kSysFnSystemContextCreate = 0;
constexpr size_t kSysFnSystemContextGetMetaData = 16;
constexpr size_t kSysFnSystemContextFree = 24;

// Enums and option values.
constexpr int32_t kTensorVersion1 = 1;
constexpr int32_t kMemTypeRaw = 0;
constexpr uint32_t kDataTypeInt8 = 0x0008;
constexpr uint32_t kDataTypeInt16 = 0x0016;
constexpr uint32_t kDataTypeInt32 = 0x0032;
constexpr uint32_t kDataTypeInt64 = 0x0064;
constexpr uint32_t kDataTypeUint8 = 0x0108;
constexpr uint32_t kDataTypeUint16 = 0x0116;
constexpr uint32_t kDataTypeUint32 = 0x0132;
constexpr uint32_t kDataTypeUint64 = 0x0164;
constexpr uint32_t kDataTypeFloat16 = 0x0216;
constexpr uint32_t kDataTypeBFloat16 = 0x0226;
constexpr uint32_t kDataTypeFloat32 = 0x0232;
constexpr uint32_t kDataTypeSFixed8 = 0x0308;
constexpr uint32_t kDataTypeSFixed16 = 0x0316;
constexpr uint32_t kDataTypeSFixed32 = 0x0332;
constexpr uint32_t kDataTypeUFixed8 = 0x0408;
constexpr uint32_t kDataTypeUFixed16 = 0x0416;
constexpr uint32_t kDataTypeBool8 = 0x0508;

constexpr int32_t kDefinitionDefined = 1;
constexpr int32_t kQuantEncodingScaleOffset = 0;
constexpr uint32_t kContextOptionPriority = 1;
constexpr int32_t kPriorityHigh = 200;
constexpr uint32_t kHtpContextWeightSharing = 1;
constexpr uint32_t kSignalOptionAbort = 1;
constexpr int32_t kGraphErrorAborted = 6031;

constexpr int32_t kHtpInfraPerf = 0;
constexpr uint32_t kPowerOptionDcvsV3 = 1;
constexpr uint32_t kPowerModePerformance = 0x10;
constexpr uint32_t kPowerModePowerSaver = 0x4;
constexpr uint32_t kVoltageCornerNom = 0x60;
constexpr uint32_t kVoltageCornerTurbo = 0x80;

// QnnLog_Level_t
constexpr int32_t kLogLevelError = 1;
constexpr int32_t kLogLevelWarn = 2;

// Genie C API types (libGenie.so, resolved via dlsym).
using GenieStatus = int32_t;
constexpr GenieStatus kGenieSuccess = 0;
constexpr GenieStatus kGenieWarningAborted = 1;
constexpr GenieStatus kGenieWarningContextExceeded = 4;
constexpr int32_t kGenieSentenceComplete = 0;
constexpr int32_t kGenieSentenceEnd = 3;
constexpr int32_t kGenieSentenceAbort = 4;
constexpr int32_t kGenieDialogActionAbort = 1;
constexpr int32_t kGenieDialogPriorityHigh = 200;

using GenieDialogConfigCreateFromJsonFn = GenieStatus (*)(const char* json, const void** configHandle);
using GenieDialogConfigFreeFn = GenieStatus (*)(const void* configHandle);
using GenieDialogCreateFn = GenieStatus (*)(const void* configHandle, const void** dialogHandle);
using GenieDialogFreeFn = GenieStatus (*)(const void* dialogHandle);
using GenieDialogResetFn = GenieStatus (*)(const void* dialogHandle);
using GenieDialogSetPriorityFn = GenieStatus (*)(const void* dialogHandle, const char* engine, int32_t priority);
using GenieDialogSetMaxNumTokensFn = GenieStatus (*)(const void* dialogHandle, uint32_t maxNumTokens);
using GenieDialogSignalFn = GenieStatus (*)(const void* dialogHandle, int32_t action);
using GenieTokenCallbackFn = void (*)(const uint32_t* tokens, uint32_t numTokens,
                                      int32_t sentenceCode, const void* userData);
using GenieDialogTokenQueryFn = GenieStatus (*)(const void* dialogHandle, const uint32_t* inputTokens,
                                                uint32_t numTokens, int32_t sentenceCode,
                                                GenieTokenCallbackFn callback, const void* userData);

}  // namespace aq
