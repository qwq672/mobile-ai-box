// IPluginRuntimeInfo.aidl
package com.aibox.plugin;

/**
 * 可选运行时信息接口。
 * 返回 JSON，避免为每个后端新增 parcelable。
 */
interface IPluginRuntimeInfo {
    /** {backend, version, abi, deviceSupported, qnnVersion, htpArch, soc, memoryMb} */
    String getRuntimeInfoJson();

    /** 校验设置 JSON，返回 {ok, errors[]} */
    String validateConfigJson(in String configJson);

    /** 预检模型是否可加载，返回 {ok, reason, estimatedRamMb} */
    String probeModel(in String modelPath, in String configJson);
}
